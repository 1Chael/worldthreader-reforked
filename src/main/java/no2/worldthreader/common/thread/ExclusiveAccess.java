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
 * identity, level count, and ownership; this class owns the semaphore/lease state. No new locks.
 */
public final class ExclusiveAccess {

    private static final long SLOW_WAIT_NANOS = 5_000_000_000L;
    private static final System.Logger SLOW_WAIT_LOGGER = System.getLogger(ExclusiveAccess.class.getName());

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
    private final AtomicReference<Thread> threadWithExclusiveWorldAccess = new AtomicReference<>(null);
    private volatile StackTraceElement[] acquisitionStack = null; // diagnostics

    public StackTraceElement[] acquisitionStack() { return this.acquisitionStack; }

    public ExclusiveAccess(IntSupplier numberOfLevels, Predicate<Thread> isWorldThread,
                           Predicate<Thread> participant, Ownership ownership) {
        this(numberOfLevels, isWorldThread, participant, ownership,
                message -> SLOW_WAIT_LOGGER.log(System.Logger.Level.INFO, message));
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
        if (this.poisoned) { return; }
        Thread currentThread = Thread.currentThread();
        Thread thread = this.threadWithExclusiveWorldAccess.get();

        if (thread == currentThread) {
            return;
        }

        this.threadsRequestingExclusiveWorldAccess.getAndIncrement();
        if (isWorldThread(currentThread)) {
            this.yieldingLevels.release();
        }

        int toAcquire = numberOfLevels();
        int k = 0;
        int availableReacquirePermits = this.reacquireLevels.availablePermits();
        if (availableReacquirePermits > 0 && this.reacquireLevels.tryAcquire(availableReacquirePermits)) {
            k = availableReacquirePermits;
            toAcquire -= k;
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
        if (this.poisoned) { return; }

        this.threadWithExclusiveWorldAccess.set(currentThread);
        this.acquisitionStack = new Exception().getStackTrace(); // diagnostics
        this.exclusiveAcquisitionStartNanos = System.nanoTime();
        this.ownership.setOwner(currentThread);
    }

    private boolean acquireYielding(int toAcquire, int k, Thread currentThread) throws InterruptedException {
        long timeoutNanos = this.timeoutNanos;
        if (timeoutNanos <= SLOW_WAIT_NANOS) {
            return this.yieldingLevels.tryAcquire(toAcquire, timeoutNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
        }

        if (this.yieldingLevels.tryAcquire(toAcquire, SLOW_WAIT_NANOS, java.util.concurrent.TimeUnit.NANOSECONDS)) {
            return true;
        }
        logSlowWait(k, toAcquire, currentThread);

        long remainingNanos = timeoutNanos - SLOW_WAIT_NANOS;
        return this.yieldingLevels.tryAcquire(toAcquire, remainingNanos, java.util.concurrent.TimeUnit.NANOSECONDS);
    }

    private void logSlowWait(int k, int toAcquire, Thread currentThread) {
        String message = "Worldthreader exclusive-access slow-wait"
                + " Y=" + this.yieldingPermits()
                + " R=" + this.reacquirePermits()
                + " Q=" + this.threadsRequestingExclusiveWorldAccess.get()
                + " k=" + k
                + " toAcquire=" + toAcquire
                + " holder=" + (this.threadWithExclusiveWorldAccess.get() != null)
                + " role=" + requesterRole(currentThread);
        try { this.slowWaitLogger.accept(message); } catch (Throwable ignored) {}
    }

    private String requesterRole(Thread currentThread) {
        if (isWorldThread(currentThread)) return "world";
        if (this.participant.test(currentThread)) return "main";
        return "non-participant";
    }

    public void tryGiveAwayExclusiveWorldAccess() {
        if (this.poisoned) { return; }
        Thread thread = this.threadWithExclusiveWorldAccess.get();
        if (thread != null && thread == Thread.currentThread()) {
            this.accumulateExclusiveHold();
            this.ownership.resetOwnership();
            int threadsRequestingExclusiveAccess = this.threadsRequestingExclusiveWorldAccess.decrementAndGet();
            this.threadWithExclusiveWorldAccess.set(null);
            this.acquisitionStack = null;
            int levelsToRelease = numberOfLevels();

            if (threadsRequestingExclusiveAccess == 0) {
                if (isWorldThread(thread)) {
                    levelsToRelease--;
                }
                this.reacquireLevels.release(levelsToRelease);
            } else {
                this.yieldingLevels.release(levelsToRelease);
                if (isWorldThread(thread)) {
                    reacquireLevel();
                }
            }
        }
    }

    /** Fix B (not hot path): poison + release so parked threads wake and exit; reset request count. No bounded reclaim. */
    public void terminate() {
        this.accumulateExclusiveHold();
        this.poisoned = true;
        this.threadsRequestingExclusiveWorldAccess.set(0);
        this.threadWithExclusiveWorldAccess.set(null);
        this.acquisitionStack = null;
        this.ownership.resetOwnership();
        int wake = Math.max(1, numberOfLevels());
        this.yieldingLevels.release(wake);
        this.reacquireLevels.release(wake);
    }
}
