package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ExclusiveAccessResetFailureTerminationTest {
    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void terminationAfterResetCallbackFailureClearsLeaseAndRejectsLateRequest() {
        Thread requester = Thread.currentThread();
        AtomicReference<Thread> publishedOwner = new AtomicReference<>();
        AtomicBoolean throwOnReset = new AtomicBoolean(true);
        AtomicInteger resetCalls = new AtomicInteger();
        ExclusiveAccess access = new ExclusiveAccess(() -> 0, t -> false, t -> true,
                new ExclusiveAccess.Ownership() {
                    @Override public void setOwner(Thread owner) { publishedOwner.set(owner); }
                    @Override public void resetOwnership() {
                        resetCalls.incrementAndGet();
                        if (throwOnReset.getAndSet(false)) throw new IllegalStateException("injected reset failure");
                        publishedOwner.set(null);
                    }
                });

        access.waitForExclusiveWorldAccess(false);
        assertSame(requester, access.exclusiveHolder());
        assertSame(requester, publishedOwner.get());
        assertEquals(1, access.threadsRequestingExclusiveWorldAccess());

        assertThrows(IllegalStateException.class, access::tryGiveAwayExclusiveWorldAccess);
        // A throwing ownership callback must not be interpreted as a completed release.
        assertSame(requester, access.exclusiveHolder());
        assertSame(requester, publishedOwner.get());
        assertEquals(1, access.threadsRequestingExclusiveWorldAccess());

        // This is the manager's crash-path action. It poisons the protocol without
        // restoring ownership while worker code may still be unwinding.
        access.terminate(false);
        assertNull(access.exclusiveHolder());
        assertEquals(0, access.threadsRequestingExclusiveWorldAccess());
        assertSame(requester, publishedOwner.get());
        assertEquals(1, resetCalls.get());
        assertThrows(CancellationException.class, () -> access.waitForExclusiveWorldAccess(false));
    }
}
