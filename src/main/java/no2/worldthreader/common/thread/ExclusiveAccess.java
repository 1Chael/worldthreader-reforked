package no2.worldthreader.common.thread;

import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * Exclusive-access protocol, extracted without Minecraft types. The manager supplies participant
 * identity, level count, and ownership; this class owns the semaphore/lease state.
 */
public final class ExclusiveAccess {

    private static final long SLOW_WAIT_NANOS = 5_000_000_000L;

    /** Passive slow-wait snapshot: written by the waiting thread, read by the watchdog thread. */
    public record SlowSnapshot(long seq, String thread, String role, long waitMs,
                               int yielding, int reacquire, int requesting, int drained,
                               int toAcquire, boolean holderPresent, String caller) {}

    public interface Ownership {
        void setOwner(Thread owner);
        void resetOwnership();
        /** Bounded-wait expiry. Implementations drive existing crash + watchdog. */
        default void onTimeout(String message) { throw new RuntimeException(message); }
    }

    private final IntSupplier numberOfLevels;
    private final Predicate<Thread> isWorldThread;
    private final Predicate<Thread> participant;
    private final Ownership ownership;
    private final Consumer<String> slowWaitLogger;
    private volatile long timeoutNanos = 60_000_000_000L; // default 60s; configurable

    private final AtomicInteger threadsRequestingExclusiveWorldAccess = new AtomicInteger();
    // Read-only metrics; no new locks.
    private final AtomicLong exclusiveHoldNanos = new AtomicLong();
    private volatile long exclusiveAcquisitionStartNanos = 0L;
    private final Semaphore yieldingLevels = new Semaphore(0);
    private final Semaphore reacquireLevels = new Semaphore(0);
    private volatile boolean poisoned = false; // Fix B
    private final Object publicationLock = new Object();
    private final AtomicReference<Thread> threadWithExclusiveWorldAccess = new AtomicReference<>(null);
    private volatile String acquisitionSource = null; // cheap source name only; no retained stack
    // Passive slow-wait snapshot (volatile fields only; watchdog reads, requester writes).
    private final AtomicLong slowWaitSeq = new AtomicLong();
    private volatile String slowThread;
    private volatile String slowRole;
    private volatile long slowWaitMs;
    private volatile int slowYielding;
    private volatile int slowReacquire;
    private volatile int slowRequesting;
    private volatile int slowDrained;
    private volatile int slowToAcquire;
    private volatile boolean slowHolderPresent;
    private volatile String slowCaller;
    private volatile long requesterStartNanos;
    private volatile String requesterName;

    public String acquisitionSource() { return this.acquisitionSource; }

    private static String cheapSourceName() {
        try {
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
                    .walk(frames -> frames
                            .filter(f -> f.getDeclaringClass() != ExclusiveAccess.class
                                    && f.getDeclaringClass() != WorldThreadingManager.class
                                    && !f.getClassName().startsWith("java.lang.Thread"))
                            .findFirst()
                            .map(f -> f.getClassName() + "." + f.getMethodName())
                            .orElse("unknown"));
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public long currentRequesterWaitNanos() {
        long started = this.requesterStartNanos;
        return started <= 0L ? 0L : Math.max(0L, System.nanoTime() - started);
    }

    public String currentRequesterName() { return this.requesterName; }

    public SlowSnapshot slowSnapshot() {
        return new SlowSnapshot(this.slowWaitSeq.get(), this.slowThread, this.slowRole, this.slowWaitMs,
                this.slowYielding, this.slowReacquire, this.slowRequesting, this.slowDrained,
                this.slowToAcquire, this.slowHolderPresent, this.slowCaller);
    }

    public ExclusiveAccess(IntSupplier numberOfLevels, Predicate<Thread> isWorldThread,
                           Predicate<Thread> participant, Ownership ownership) {
        this(numberOfLevels, isWorldThread, participant, ownership, message -> { });
    }

    ExclusiveAccess(IntSupplier numberOfLevels, Predicate<Thread> isWorldThread,
                    Predicate<Thread> participant, Ownership ownership, Consumer<String> slowWaitLogger) {
        this.numberOfLevels = numberOfLevels;
        this.isWorldThread = isWorldThread;
        this.participant = participant;
        this.ownership = ownership;
        this.slowWaitLogger = slowWaitLogger;
    }

    public boolean isParticipant(Thread thread) {
        return this.participant.test(thread);
    }

    private void accumulateExclusiveHold() {
        long started = this.exclusiveAcquisitionStartNanos;
        if (started > 0L) {
            this.exclusiveHoldNanos.addAndGet(System.nanoTime() - started);
            this.exclusiveAcquisitionStartNanos = 0L;
        }
    }

    public void setTimeoutNanos(long timeoutNanos) { this.timeoutNanos = Math.max(1L, timeoutNanos); }
    public long timeoutNanos() { return this.timeoutNanos; }

    private void expired(String where) {
        String message = "Worldthreader bounded wait expired at " + where
                + " after " + (this.timeoutNanos / 1_000_000_000L) + "s";
        this.ownership.onTimeout(message); // must drive existing crash; never return to continue
        throw new RuntimeException(message); // never continue silently
    }

    public boolean isWorldThread(Thread thread) {
        return this.isWorldThread.test(thread);
    }

    public Thread exclusiveHolder() {
        return this.threadWithExclusiveWorldAccess.get();
    }

    public boolean isExclusiveHeld() {
        return exclusiveHolder() != null;
    }

    public boolean hasUnreleasedExclusiveRequests() {
        return this.threadsRequestingExclusiveWorldAccess.get() != 0;
    }

    public int threadsRequestingExclusiveWorldAccess() {
        return this.threadsRequestingExclusiveWorldAccess.get();
    }

    /** Total accumulated exclusive hold + currently-held interval; measurement only. */
    public long exclusiveHoldNanos() {
        long total = this.exclusiveHoldNanos.get();
        long started = this.exclusiveAcquisitionStartNanos;
        if (started > 0L) total += System.nanoTime() - started;
        return total;
    }

    public int yieldingPermits() {
        return this.yieldingLevels.availablePermits();
    }

    public int reacquirePermits() {
        return this.reacquireLevels.availablePermits();
    }

    public int numberOfLevels() {
        return this.numberOfLevels.getAsInt();
    }

    public void releaseLevel() {
        FaultInjection.maybeThrow("in-release-level", Thread.currentThread().getName());
        if (this.poisoned) { return; }
        if (!isWorldThread(Thread.currentThread())) {
            throw new IllegalCallerException("Only level threads can release their level for other threads!");
        }
        this.yieldingLevels.release();
    }

    public void reacquireLevel() {
        FaultInjection.maybeThrow("in-reacquire-level", Thread.currentThread().getName());
        if (this.poisoned) { return; }
        if (!isWorldThread(Thread.currentThread())) {
            throw new IllegalCallerException("Only level threads can release reacquire their level after yielding!");
        }
        if (this.threadsRequestingExclusiveWorldAccess.get() == 0) {
            boolean b = this.yieldingLevels.tryAcquire();
            if (b) {
                return;
            }
        }
        boolean acquired;
        try {
            acquired = this.reacquireLevels.tryAcquire(1, this.timeoutNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            expired("reacquireLevel interrupted"); return;
        }
        if (!acquired) { expired("reacquireLevel"); return; }
        if (this.poisoned) { return; } // wake-then-check on poison
    }

    public void waitForExclusiveWorldAccess(boolean noDebug) {
        FaultInjection.maybeThrow("in-exclusive-access", Thread.currentThread().getName());
        if (this.poisoned) { throw new java.util.concurrent.CancellationException("Worldthreader exclusive access has terminated"); }
        Thread currentThread = Thread.currentThread();
        Thread thread = this.threadWithExclusiveWorldAccess.get();

        if (thread == currentThread) {
            return;
        }

        synchronized (this.publicationLock) {
            if (this.poisoned) { throw new java.util.concurrent.CancellationException("Worldthreader exclusive access has terminated"); }
            this.threadsRequestingExclusiveWorldAccess.getAndIncrement();
            this.requesterStartNanos = System.nanoTime();
            this.requesterName = currentThread.getName();
        }
        if (isWorldThread(currentThread)) {
            this.yieldingLevels.release();
        }

        int toAcquire = numberOfLevels();
        // Drained reacquire permits go back into the shared yielding pool. Keeping them as
        // private credit (toAcquire -= k) strands permits: two requesters can each hold part
        // of N as credit with nobody able to reach its reduced threshold.
        int k = drainReacquirePermits();
        if (k > 0) {
            this.yieldingLevels.release(k);
        }

        if (toAcquire > 0) {
            boolean acquired;
            try {
                acquired = acquireYielding(toAcquire, k, currentThread);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                expired("waitForExclusiveWorldAccess interrupted"); return;
            }
            if (!acquired) { expired("waitForExclusiveWorldAccess"); return; }
        }
        synchronized (this.publicationLock) {
            if (this.poisoned) { throw new java.util.concurrent.CancellationException("Worldthreader exclusive access has terminated"); }
            this.requesterStartNanos = 0L;
            this.requesterName = null;
            this.threadWithExclusiveWorldAccess.set(currentThread);
            this.acquisitionSource = cheapSourceName();
            this.exclusiveAcquisitionStartNanos = System.nanoTime();
            this.ownership.setOwner(currentThread);
        }
    }

    private boolean acquireYielding(int toAcquire, int k, Thread currentThread) throws InterruptedException {
        // Sliced wait (50 ms): between slices, permits that landed in reacquireLevels after the
        // initial drain are drained and pooled back into yieldingLevels, so a late R permit cannot
        // strand this requester while barrier peers wait for its arrival. Every requester waits
        // for all N permits. Total timeout preserved; 5 s slow-wait line fires exactly once.
        long timeoutNanos = this.timeoutNanos;
        long startNanos = System.nanoTime();
        long deadlineNanos = startNanos + timeoutNanos;
        int drained = k;
        int needed = toAcquire;
        boolean slowLogged = false;
        while (true) {
            if (needed <= 0 || this.poisoned) {
                return true;
            }
            long remainingNanos = deadlineNanos - System.nanoTime();
            if (remainingNanos <= 0) {
                return false;
            }
            if (!slowLogged && timeoutNanos > SLOW_WAIT_NANOS
                    && System.nanoTime() - startNanos >= SLOW_WAIT_NANOS) {
                logSlowWait(drained, needed, currentThread, System.nanoTime() - startNanos);
                slowLogged = true;
            }
            long sliceNanos = Math.min(50_000_000L, remainingNanos);
            if (this.yieldingLevels.tryAcquire(needed, sliceNanos, java.util.concurrent.TimeUnit.NANOSECONDS)) {
                return true;
            }
            if (this.poisoned) {
                return true;
            }
            int moved = drainReacquirePermits();
            if (moved > 0) {
                drained += moved;
                this.yieldingLevels.release(moved); // pooled: every requester waits for all N
            }
        }
    }

    /** Drains whatever reacquire permits are currently present; returns how many were taken. */
    private int drainReacquirePermits() {
        int total = 0;
        int available;
        while ((available = this.reacquireLevels.availablePermits()) > 0
                && this.reacquireLevels.tryAcquire(available)) {
            total += available;
        }
        return total;
    }

    private void logSlowWait(int k, int toAcquire, Thread currentThread, long elapsedNanos) {
        // Passive snapshot first (volatile writes only); watchdog emits the WT-WAIT line.
        this.slowThread = currentThread.getName();
        this.slowRole = requesterRole(currentThread);
        this.slowWaitMs = elapsedNanos / 1_000_000L;
        this.slowYielding = this.yieldingPermits();
        this.slowReacquire = this.reacquirePermits();
        this.slowRequesting = this.threadsRequestingExclusiveWorldAccess.get();
        this.slowDrained = k;
        this.slowToAcquire = toAcquire;
        this.slowHolderPresent = this.threadWithExclusiveWorldAccess.get() != null;
        this.slowCaller = firstExternalCaller();
        this.slowWaitSeq.incrementAndGet();

        String message = "Worldthreader exclusive-access slow-wait"
                + " Y=" + this.slowYielding
                + " R=" + this.slowReacquire
                + " Q=" + this.slowRequesting
                + " k=" + k
                + " toAcquire=" + toAcquire
                + " holder=" + this.slowHolderPresent
                + " role=" + this.slowRole;
        try { this.slowWaitLogger.accept(message); } catch (Throwable ignored) {}
    }

    private String firstExternalCaller() {
        for (StackTraceElement frame : Thread.currentThread().getStackTrace()) {
            String className = frame.getClassName();
            if (className.startsWith("no2.worldthreader.") || className.startsWith("java.")) {
                continue;
            }
            return className + "." + frame.getMethodName();
        }
        return "unknown";
    }

    private String requesterRole(Thread currentThread) {
        if (isWorldThread(currentThread)) return "world";
        if (this.participant.test(currentThread)) return "main";
        return "non-participant";
    }

    public void tryGiveAwayExclusiveWorldAccess() {
        boolean reacquire = false;
        synchronized (this.publicationLock) {
            if (this.poisoned) { return; }
            Thread thread = this.threadWithExclusiveWorldAccess.get();
            if (thread == null || thread != Thread.currentThread()) { return; }
            this.accumulateExclusiveHold();
            this.ownership.resetOwnership();
            int requesting = this.threadsRequestingExclusiveWorldAccess.decrementAndGet();
            this.threadWithExclusiveWorldAccess.set(null);
            this.requesterStartNanos = 0L;
            this.requesterName = null;
            this.acquisitionSource = null;
            int levelsToRelease = numberOfLevels();
            if (requesting == 0) {
                if (isWorldThread(thread)) { levelsToRelease--; }
                this.reacquireLevels.release(levelsToRelease);
                if (this.threadsRequestingExclusiveWorldAccess.get() > 0) {
                    int moved = drainReacquirePermits();
                    if (moved > 0) { this.yieldingLevels.release(moved); }
                }
            } else {
                this.yieldingLevels.release(levelsToRelease);
                reacquire = isWorldThread(thread);
            }
        }
        // Never hold the publication lock while waiting for another participant.
        if (reacquire) { reacquireLevel(); }
    }

    /** Fix B (not hot path): poison + release so parked threads wake and exit; reset request count. No bounded reclaim. */
    public void terminate() {
        terminate(true);
    }

    /** Poison and wake participants without transferring ownership while workers may still be alive. */
    public void terminate(boolean resetOwnership) {
        synchronized (this.publicationLock) {
            this.accumulateExclusiveHold();
            this.poisoned = true;
            this.threadsRequestingExclusiveWorldAccess.set(0);
            this.threadWithExclusiveWorldAccess.set(null);
            this.acquisitionSource = null;
            if (resetOwnership) this.ownership.resetOwnership();
        }
        int wake = Math.max(1, numberOfLevels());
        this.yieldingLevels.release(wake);
        this.reacquireLevels.release(wake);
    }
}
