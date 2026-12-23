package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Two requesters must not strand drained reacquire permits as private credit.
 * Setup: A drains R=2 (needs 2 more Y), B drains R=1 (needs 3 more Y), Y=1.
 * With permits pooled in Y (everyone waits for all N), one requester must acquire.
 */
class ExclusiveAccessTwoRequesterDrainTest {

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void twoRequestersWithDrainedPermitsDoNotStarve() throws Exception {
        ExclusiveAccess access = new ExclusiveAccess(
                () -> 4,
                t -> false,
                t -> true,
                new ExclusiveAccess.Ownership() {
                    @Override public void setOwner(Thread owner) {}
                    @Override public void resetOwnership() {}
                    @Override public void onTimeout(String message) { throw new RuntimeException(message); }
                });
        access.setTimeoutNanos(TimeUnit.SECONDS.toNanos(2));
        Semaphore yielding = semaphore(access, "yieldingLevels");
        Semaphore reacquire = semaphore(access, "reacquireLevels");

        CountDownLatch anyAcquired = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();

        try {
            reacquire.release(2);
            Thread a = requester(access, "requester-a", anyAcquired, failure);
            a.start();
            awaitParked(a, access, 1);

            reacquire.release(1);
            Thread b = requester(access, "requester-b", anyAcquired, failure);
            b.start();
            awaitParked(b, access, 2);

            yielding.release(1); // Y=1 total not yet returned to pool

            assertTrue(anyAcquired.await(1, TimeUnit.SECONDS),
                    "both requesters starved by privately-held drained permits (failure=" + failure.get() + ")");
        } finally {
            access.terminate();
        }
    }

    private static Thread requester(ExclusiveAccess access, String name,
                                    CountDownLatch acquired, AtomicReference<Throwable> failure) {
        Thread thread = new Thread(() -> {
            try {
                access.waitForExclusiveWorldAccess(false);
                acquired.countDown();
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        }, name);
        thread.setDaemon(true);
        return thread;
    }

    private static void awaitParked(Thread thread, ExclusiveAccess access, int expectedRequesting) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (System.nanoTime() < deadline) {
            if (thread.getState() == Thread.State.TIMED_WAITING
                    && access.threadsRequestingExclusiveWorldAccess() == expectedRequesting) {
                return;
            }
            Thread.yield();
        }
        throw new AssertionError("thread did not park: state=" + thread.getState()
                + " requesting=" + access.threadsRequestingExclusiveWorldAccess());
    }

    private static Semaphore semaphore(ExclusiveAccess access, String name) throws Exception {
        Field field = access.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Semaphore) field.get(access);
    }
}
