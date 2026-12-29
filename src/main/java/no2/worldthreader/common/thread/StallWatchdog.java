package no2.worldthreader.common.thread;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Low-overhead stall watchdog. Additive and report-only: it reads published
 * {@link WorldThreadProgress}, a snapshot of barrier + exclusive-access state, and JDK
 * {@link ThreadMXBean}; it <b>never mutates game state, never interrupts threads, and never
 * calls into vanilla Minecraft</b>. Off the hot path; the hot path only does volatile writes in
 * {@link WorldThreadProgress#touch(String)}.
 */
public final class StallWatchdog implements Runnable {

    public record BarrierState(String name, int phase, int registeredParties, int arrivedParties,
                               int unarrivedParties, boolean terminated) {}

    public record ExclusiveState(String holder, int threadsRequesting, int yieldingPermits,
                                 int reacquirePermits, boolean holderNotParticipant, String currentStack) {
        public ExclusiveState(String holder, int threadsRequesting, int yieldingPermits, int reacquirePermits) {
            this(holder, threadsRequesting, yieldingPermits, reacquirePermits, false, null);
        }
    }

    public record Snapshot(List<WorldThreadProgress> threads, BarrierState tickBarrier,
                           BarrierState withinTickBarrier, ExclusiveState exclusive,
                           List<WorldThreadHealth> health, boolean mainThreadIdleOrPaused) {
        public Snapshot(List<WorldThreadProgress> threads, BarrierState tickBarrier,
                        BarrierState withinTickBarrier, ExclusiveState exclusive,
                        List<WorldThreadHealth> health) {
            this(threads, tickBarrier, withinTickBarrier, exclusive, health, false);
        }

        public Snapshot(List<WorldThreadProgress> threads, BarrierState tickBarrier,
                        BarrierState withinTickBarrier, ExclusiveState exclusive) {
            this(threads, tickBarrier, withinTickBarrier, exclusive, List.of(), false);
        }
    }

    @FunctionalInterface
    public interface SnapshotSource {
        Snapshot snapshot();
    }

    @FunctionalInterface
    public interface ReportSink {
        void accept(String report);
    }

    private final SnapshotSource source;
    private final ReportSink sink;
    private final java.util.function.Consumer<String> diagSink;
    private final java.util.function.Supplier<ExclusiveAccess.SlowSnapshot> slowSnapshot;
    private volatile long thresholdNanos;
    private volatile java.util.function.Supplier<DebugLevel> debugLevelSupplier = () -> DebugLevel.BASIC;
    private volatile java.util.function.LongSupplier requesterWaitSupplier = () -> 0L;
    private volatile long lastScanEndNanos;
    private final java.util.concurrent.ConcurrentHashMap<String, Long> noProgress5Reported = new java.util.concurrent.ConcurrentHashMap<>();
    private final long pollIntervalMillis;
    // Watchdog-thread-only diag dedupe state (no locks: single writer).
    private long lastSlowSeq = -1L;
    private final java.util.concurrent.ConcurrentHashMap<String, Long> diagProgressByThread =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread watchdogThread;
    // One console line per stall, at most once per 60s. Full dump always written.
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastReported =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long REPORT_INTERVAL_NANOS = 60_000_000_000L;

    public StallWatchdog(SnapshotSource source, ReportSink sink, long thresholdNanos, long pollIntervalMillis) {
        this(source, sink, thresholdNanos, pollIntervalMillis, null, null);
    }

    public StallWatchdog(SnapshotSource source, ReportSink sink, long thresholdNanos, long pollIntervalMillis,
                         java.util.function.Consumer<String> diagSink,
                         java.util.function.Supplier<ExclusiveAccess.SlowSnapshot> slowSnapshot) {
        this.source = source;
        this.sink = sink;
        this.thresholdNanos = thresholdNanos;
        this.pollIntervalMillis = pollIntervalMillis;
        this.diagSink = diagSink;
        this.slowSnapshot = slowSnapshot;
    }

    public void setThresholdNanos(long thresholdNanos) { this.thresholdNanos = Math.max(1L, thresholdNanos); }
    public void setDebugLevelSupplier(java.util.function.Supplier<DebugLevel> supplier) { if (supplier != null) this.debugLevelSupplier = supplier; }
    public void setRequesterWaitSupplier(java.util.function.LongSupplier supplier) { if (supplier != null) this.requesterWaitSupplier = supplier; }

    public void start() {
        if (this.running.compareAndSet(false, true)) {
            Thread t = new Thread(this, "worldthreader_reforked-stall-watchdog");
            t.setDaemon(true);
            this.watchdogThread = t;
            t.start();
        }
    }

    public void stop() {
        this.running.set(false);
        Thread t = this.watchdogThread;
        if (t != null) {
            t.interrupt();
        }
    }

    @Override
    public void run() {
        while (this.running.get()) {
            try {
                this.scanOnce();
                Thread.sleep(this.pollIntervalMillis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (Throwable ignored) {
                // A watchdog must never affect gameplay.
            }
        }
    }

    /**
     * One scan. Returns the report if anything is stalled/deadlocked, else {@code null}. Also
     * pushes to {@link #sink}. Package-visible for tests.
     */
    /** Bounded-wait expiry report. Read-only; drives no game state. */
    public String reportNow(String reason) {
        Snapshot snapshot = this.source.snapshot();
        if (snapshot == null) return null;
        String report = renderReport(snapshot, List.of(reason), null);
        try { this.sink.accept(report); } catch (Throwable ignored) {}
        return report;
    }

    public String scanOnce() {
        Snapshot snapshot = this.source.snapshot();
        if (snapshot == null) {
            return null;
        }
        long now = System.nanoTime();
        boolean jvmPause = HangDetector.isJvmPause(this.lastScanEndNanos, now, this.pollIntervalMillis * 1_000_000L);
        this.lastScanEndNanos = now;
        List<String> stalled = new ArrayList<>();
        List<String> stalledKeys = new ArrayList<>();
        for (WorldThreadProgress p : snapshot.threads()) {
            long elapsed = now - p.lastProgressNanos();
            boolean pausedIdleStartOfTick = snapshot.mainThreadIdleOrPaused() && p.atStartOfTickBarrier()
                    && "barrier-arrive".equals(p.phase());
            if (elapsed >= this.thresholdNanos && !p.thread().getState().equals(Thread.State.TERMINATED)
                    && !pausedIdleStartOfTick) {
                stalled.add("  world thread '" + p.thread().getName() + "' phase=" + p.phase()
                        + " no-progress-for=" + (elapsed / 1_000_000_000L) + "s state=" + p.thread().getState());
                stalledKeys.add("world:" + p.thread().getName());
            }
        }
        if (jvmPause) {
            stalled.add("  JVM pause suspected: watchdog scan gap exceeded poll interval");
            stalledKeys.add("jvm-pause");
            try { if (this.diagSink != null && this.debugLevelSupplier.get() != DebugLevel.OFF) this.diagSink.accept("WT-JVMPAUSE gapMs=" + (this.pollIntervalMillis)); } catch (Throwable ignored) {}
        }
        long requesterWait = 0L;
        try { requesterWait = this.requesterWaitSupplier.getAsLong(); } catch (Throwable ignored) {}
        for (String line : HangDetector.classify(snapshot, now, requesterWait, 0L)) {
            if (line.startsWith("no-progress")) {
                String key = "np5:" + line;
                // Dedupe by thread+lastProgress identity encoded in line elapsed bucket is unstable; use thread name map below.
                String threadName = line.contains("thread=") ? line.substring(line.indexOf("thread=") + 7, line.indexOf(" elapsedDs=")) : line;
                WorldThreadProgress match = null;
                for (WorldThreadProgress prog : snapshot.threads()) if (prog.thread().getName().equals(threadName)) match = prog;
                long lp = match == null ? 0L : match.lastProgressNanos();
                Long seenLp = this.noProgress5Reported.get(threadName);
                if (seenLp != null && seenLp.longValue() == lp) continue;
                this.noProgress5Reported.put(threadName, lp);
                stalled.add("  " + line);
                stalledKeys.add("np5:" + threadName);
            } else {
                stalled.add("  " + line);
                stalledKeys.add("hang:" + line);
            }
        }
        emitDiag(snapshot, now);
        long[] deadlocked = this.threadMXBean.findDeadlockedThreads();
        if (stalled.isEmpty() && (deadlocked == null || deadlocked.length == 0)) {
            return null;
        }

        String key;
        if (!stalledKeys.isEmpty()) key = stalledKeys.get(0); else key = "deadlocked";
        Long last = this.lastReported.get(key);
        if (last != null && now - last < REPORT_INTERVAL_NANOS) {
            // Full dump already written for this stall; console stays quiet.
            return null;
        }
        this.lastReported.put(key, now);

        String report = renderReport(snapshot, stalled, deadlocked);
        try {
            this.sink.accept(report);
        } catch (Throwable ignored) {
        }
        return report;
    }

    /** Passive diag emission, watchdog thread only. One line per slow-wait / stall episode. */
    private void emitDiag(Snapshot snapshot, long now) {
        if (this.diagSink == null || this.debugLevelSupplier.get() == DebugLevel.OFF) {
            return;
        }
        try {
            if (this.slowSnapshot != null) {
                ExclusiveAccess.SlowSnapshot slow = this.slowSnapshot.get();
                if (slow != null && slow.seq() > 0 && slow.seq() != this.lastSlowSeq) {
                    this.lastSlowSeq = slow.seq();
                    this.diagSink.accept("WT-WAIT seq=" + slow.seq()
                            + " dim=" + slow.thread()
                            + " waitMs=" + slow.waitMs()
                            + " Y=" + slow.yielding() + " R=" + slow.reacquire()
                            + " Q=" + slow.requesting() + " k=" + slow.drained()
                            + " toAcquire=" + slow.toAcquire()
                            + " holder=" + slow.holderPresent()
                            + " role=" + slow.role()
                            + " caller=" + slow.caller());
                }
            }
            for (WorldThreadProgress p : snapshot.threads()) {
                long elapsed = now - p.lastProgressNanos();
                if (elapsed < this.thresholdNanos || p.thread().getState().equals(Thread.State.TERMINATED)) {
                    continue;
                }
                Long seen = this.diagProgressByThread.get(p.thread().getName());
                if (seen != null && seen.longValue() == p.lastProgressNanos()) {
                    continue;
                }
                this.diagProgressByThread.put(p.thread().getName(), p.lastProgressNanos());
                this.diagSink.accept("WT-STALL dim=" + p.thread().getName()
                        + " phase=" + p.phase()
                        + " stuckMs=" + (elapsed / 1_000_000L)
                        + " top=" + topFrame(p.thread()));
            }
        } catch (Throwable ignored) {
            // Diagnostics must never affect the server.
        }
    }

    private static String topFrame(Thread thread) {
        try {
            for (StackTraceElement frame : thread.getStackTrace()) {
                String className = frame.getClassName();
                if (!className.startsWith("java.")) {
                    return className + "." + frame.getMethodName();
                }
            }
        } catch (Throwable ignored) {
        }
        return "unknown";
    }

    /** Orientation-safe frame rendering: class.method only, capped. ThreadInfo.toString cuts at 8. */
    public static String formatFrames(StackTraceElement[] stack, int maxDepth) {
        if (stack == null || stack.length == 0) {
            return "";
        }
        StringBuilder sb = new StringBuilder(512);
        int limit = Math.min(stack.length, Math.max(0, maxDepth));
        for (int i = 0; i < limit; i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append("    at ").append(stack[i].getClassName()).append('.').append(stack[i].getMethodName());
        }
        return sb.toString();
    }

    private String renderReport(Snapshot snapshot, List<String> stalled, long[] deadlocked) {
        StringBuilder sb = new StringBuilder(2048);
        sb.append("=== Worldthreader stall report ").append(Instant.now()).append(" ===\n");
        sb.append("threshold-nanos=").append(this.thresholdNanos).append('\n');
        sb.append("-- stalled world threads --\n");
        if (stalled.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            for (String s : stalled) sb.append(s).append('\n');
        }
        sb.append("-- per-thread health --\n");
        List<WorldThreadHealth> health = snapshot.health();
        if (health == null || health.isEmpty()) {
            sb.append("  (none)\n");
        } else {
            for (WorldThreadHealth h : health) {
                sb.append("  ").append(h.threadName()).append(" dimension=").append(h.dimension())
                        .append(" state=").append(h.state());
                if (h.lastException() != null) sb.append(" lastException=").append(h.lastException());
                sb.append('\n');
            }
        }
        sb.append("-- JDK findDeadlockedThreads --\n");
        if (deadlocked == null || deadlocked.length == 0) {
            sb.append("  (none)\n");
        } else {
            for (long id : deadlocked) sb.append("  deadlocked thread id=").append(id).append('\n');
            ThreadInfo[] infos = this.threadMXBean.getThreadInfo(deadlocked, true, true);
            for (ThreadInfo info : infos) {
                if (info != null) appendThreadInfo(sb, info);
            }
        }
        appendBarrier(sb, snapshot.tickBarrier());
        appendBarrier(sb, snapshot.withinTickBarrier());
        ExclusiveState ex = snapshot.exclusive();
        if (ex != null) {
            sb.append("-- exclusive world access --\n");
            sb.append("  holder=").append(ex.holder()).append('\n');
            sb.append("  threadsRequestingExclusiveWorldAccess=").append(ex.threadsRequesting()).append('\n');
            sb.append("  yieldingLevels.availablePermits=").append(ex.yieldingPermits()).append('\n');
            sb.append("  reacquireLevels.availablePermits=").append(ex.reacquirePermits()).append('\n');
            if (ex.holderNotParticipant()) {
                sb.append("  ! exclusive-access holder is not a participant and is not inside a Worldthreader call -> leaked lease\n");
            }
            if (ex.currentStack() != null && !ex.currentStack().isEmpty()) {
                sb.append("  current stack (holder at report time):\n").append(ex.currentStack()).append('\n');
            }
        }
        sb.append("-- per-thread state --\n");
        for (WorldThreadProgress p : snapshot.threads()) {
            sb.append("  ").append(p.thread().getName()).append(" phase=").append(p.phase())
                    .append(" lastProgressNanos=").append(p.lastProgressNanos())
                    .append(" state=").append(p.thread().getState()).append('\n');
        }
        sb.append("-- ThreadMXBean.dumpAllThreads(true,true) --\n");
        for (ThreadInfo info : this.threadMXBean.dumpAllThreads(true, true)) {
            appendThreadInfo(sb, info);
        }
        sb.append("=== end report ===\n");
        return sb.toString();
    }

    private static void appendThreadInfo(StringBuilder sb, ThreadInfo info) {
        sb.append('"').append(info.getThreadName()).append("\" ").append(info.getThreadState()).append('\n');
        String frames = formatFrames(info.getStackTrace(), 32);
        if (!frames.isEmpty()) {
            sb.append(frames).append('\n');
        }
    }

    private static void appendBarrier(StringBuilder sb, BarrierState b) {
        if (b == null) return;
        sb.append("-- barrier ").append(b.name()).append(" --\n");
        sb.append("  phase=").append(b.phase())
                .append(" registered=").append(b.registeredParties())
                .append(" arrived=").append(b.arrivedParties())
                .append(" unarrived=").append(b.unarrivedParties())
                .append(" terminated=").append(b.terminated()).append('\n');
    }
}
