package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ExclusiveAccessTerminationPublicationTest {
    @Test void terminationCannotReturnBeforeAnInFlightPublicationFinishes() throws Exception {
        CountDownLatch entered = new CountDownLatch(1), proceed = new CountDownLatch(1), terminated = new CountDownLatch(1);
        AtomicReference<Thread> owner = new AtomicReference<>();
        ExclusiveAccess access = new ExclusiveAccess(() -> 0, t -> false, t -> true, new ExclusiveAccess.Ownership() {
            public void setOwner(Thread thread) {
                entered.countDown();
                try { if (!proceed.await(3, TimeUnit.SECONDS)) throw new AssertionError("publication timed out"); }
                catch (InterruptedException e) { throw new AssertionError(e); }
                owner.set(thread);
            }
            public void resetOwnership() { owner.set(null); }
        });
        Thread requester = new Thread(() -> access.waitForExclusiveWorldAccess(false));
        Thread stopper = new Thread(() -> { access.terminate(); terminated.countDown(); });
        try {
            requester.start();
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            stopper.start();
            assertFalse(terminated.await(100, TimeUnit.MILLISECONDS));
        } finally {
            proceed.countDown();
            requester.join(3000);
            if (stopper.isAlive()) stopper.join(3000);
        }
        assertFalse(requester.isAlive());
        assertFalse(stopper.isAlive());
        assertNull(access.exclusiveHolder());
        assertNull(owner.get());
    }
    @Test void terminationWaitsForReleaseAndDoesNotUnderflowRequests() throws Exception {
        CountDownLatch resetting = new CountDownLatch(1), proceed = new CountDownLatch(1);
        java.util.concurrent.atomic.AtomicBoolean first = new java.util.concurrent.atomic.AtomicBoolean(true);
        ExclusiveAccess access = new ExclusiveAccess(() -> 0, t -> false, t -> true, new ExclusiveAccess.Ownership() {
            public void setOwner(Thread owner) { }
            public void resetOwnership() {
                if (first.getAndSet(false)) {
                    resetting.countDown();
                    try { if (!proceed.await(3, TimeUnit.SECONDS)) throw new AssertionError("release timed out"); }
                    catch (InterruptedException e) { throw new AssertionError(e); }
                }
            }
        });
        Thread holder = new Thread(() -> { access.waitForExclusiveWorldAccess(false); access.tryGiveAwayExclusiveWorldAccess(); });
        Thread stopper = new Thread(access::terminate);
        try {
            holder.start();
            assertTrue(resetting.await(3, TimeUnit.SECONDS));
            stopper.start();
        } finally {
            proceed.countDown();
            holder.join(3000);
            if (stopper.isAlive()) stopper.join(3000);
        }
        assertFalse(holder.isAlive());
        assertFalse(stopper.isAlive());
        assertEquals(0, access.threadsRequestingExclusiveWorldAccess());
        assertNull(access.exclusiveHolder());
    }
    @Test void terminatedAccessMustNotReturnAsIfGranted() {
        ExclusiveAccess access = new ExclusiveAccess(() -> 0, t -> false, t -> true, new ExclusiveAccess.Ownership() {
            public void setOwner(Thread owner) { fail("ownership must not be granted"); }
            public void resetOwnership() { }
        });
        access.terminate();
        assertThrows(java.util.concurrent.CancellationException.class, () -> access.waitForExclusiveWorldAccess(false));
        assertNull(access.exclusiveHolder());
    }
}
