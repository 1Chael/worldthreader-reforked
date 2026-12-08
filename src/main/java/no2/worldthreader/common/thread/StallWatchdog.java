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
                                 int reacquirePermits, boolean holderNotParticipant, String acquisitionStack) {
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
    private volatile long thresholdNanos;
    private final long pollIntervalMillis;
    private final ThreadMXBean threadMXBean = ManagementFactory.getThreadMXBean();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread watchdogThread;
    // One console line per stall, at most once per 60s. Full dump always written.
    private final java.util.concurrent.ConcurrentHashMap<String, Long> lastReported =
            new java.util.concurrent.ConcurrentHashMap<>();
    private static final long REPORT_INTERVAL_NANOS = 60_000_000_000L;

    public StallWatchdog(SnapshotSource source, ReportSink sink, long thresholdNanos, long pollIntervalMillis) {
        this.source = source;
        this.sink = sink;
        this.thresholdNanos = thresholdNanos;
        this.pollIntervalMillis = pollIntervalMillis;
    }

    public void setThresholdNanos(long thresholdNanos) { this.thresholdNanos = Math.max(1L, thresholdNanos); }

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
                if (info != null) sb.append(info).append('\n');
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
            if (ex.acquisitionStack() != null && !ex.acquisitionStack().isEmpty()) {
                sb.append("  acquisition stack:\n").append(ex.acquisitionStack()).append('\n');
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
            sb.append(info).append('\n');
        }
        sb.append("=== end report ===\n");
        return sb.toString();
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
