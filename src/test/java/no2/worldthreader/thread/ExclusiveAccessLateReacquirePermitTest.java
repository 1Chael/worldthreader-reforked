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
 * The 13:28 stall shape: one requester, Y=3 available and one more permit arrives in
 * reacquireLevels AFTER the requester drained R (k=0). The stranded R permit must not
 * starve the requester: it should be moved/drained so the requester can acquire.
 */
class ExclusiveAccessLateReacquirePermitTest {

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void lateReacquirePermitDoesNotStarveRequester() throws Exception {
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

        CountDownLatch acquired = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread requester = new Thread(() -> {
            try {
                access.waitForExclusiveWorldAccess(false);
                acquired.countDown();
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            }
        }, "late-permit-requester");
        requester.setDaemon(true);

        try {
            requester.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (requester.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) {
                Thread.yield();
            }
            assertTrue(requester.getState() == Thread.State.TIMED_WAITING, "requester did not park");

            // Y=3 of 4 needed; the 4th permit lands in R after the one-time drain.
            yielding.release(3);
            reacquire.release(1);

            assertTrue(acquired.await(1, TimeUnit.SECONDS),
                    "requester starved by late R permit (failure=" + failure.get() + ")");
        } finally {
            access.terminate();
            requester.interrupt();
        }
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void terminateWakesAllWaiters() throws Exception {
        ExclusiveAccess access = new ExclusiveAccess(
                () -> 2,
                t -> false,
                t -> true,
                new ExclusiveAccess.Ownership() {
                    @Override public void setOwner(Thread owner) {}
                    @Override public void resetOwnership() {}
                    @Override public void onTimeout(String message) { throw new RuntimeException(message); }
                });
        access.setTimeoutNanos(TimeUnit.SECONDS.toNanos(30));
        CountDownLatch done = new CountDownLatch(2);
        for (int i = 0; i < 2; i++) {
            Thread waiter = new Thread(() -> {
                try {
                    access.waitForExclusiveWorldAccess(false);
                } catch (Throwable ignored) {
                    // exiting via timeout/success both count; the assertion is on promptness below
                } finally {
                    done.countDown();
                }
            }, "terminate-waiter-" + i);
            waiter.setDaemon(true);
            waiter.start();
        }
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (access.threadsRequestingExclusiveWorldAccess() != 2 && System.nanoTime() < deadline) Thread.yield();
        access.terminate();
        assertTrue(done.await(1, TimeUnit.SECONDS), "terminate did not wake all waiters promptly");
    }

    private static Semaphore semaphore(ExclusiveAccess access, String name) throws Exception {
        Field field = access.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Semaphore) field.get(access);
    }
}
