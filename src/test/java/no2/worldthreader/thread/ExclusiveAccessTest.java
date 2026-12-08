package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real extracted exclusive-access protocol; no Minecraft types. Hard timeout + daemon threads. */
class ExclusiveAccessTest {

    private static final ExclusiveAccess.Ownership NOOP_OWNERSHIP = new ExclusiveAccess.Ownership() {
        @Override public void setOwner(Thread owner) {}
        @Override public void resetOwnership() {}
    };

    private final Thread[] main = new Thread[1];
    private ExclusiveAccess access;

    private void makeAccess() {
        this.access = new ExclusiveAccess(
                () -> 1,
                t -> t.getName().equals("worldthreader_world"),
                t -> t == this.main[0] || t.getName().equals("worldthreader_world"),
                NOOP_OWNERSHIP);
        this.main[0] = Thread.currentThread();
    }

    @AfterEach
    void cleanup() {
        if (this.access != null) this.access.terminate(); // Fix B test hygiene: no test leaves a parked daemon
    }

    /**
     * DOCUMENTED CHARACTERIZATION OF THE UNCHANGED CORE (not Fix A).
     * PROVEN real hang shape (evidence dumps removed in public-clean; retained analysis):
     * a NON-PARTICIPANT holder holds exclusive access and never calls any safe point,
     * a world thread parks in reacquireLevel. Core has no participant policy here ->
     * world thread cannot progress. Hard timeout; daemon threads; not a JDK deadlock claim.
     * Fix A is in ExclusiveAccessPolicy + MinecraftServerMixin, NOT in this core.
     */
    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void nonParticipantHolderCannotStrandWorldThreadInReacquire_characterizationOfUnchangedCore() throws Exception {
        // CHARACTERIZATION (green): asserts the UNCHANGED core's real behavior. Fix A is in
        // ExclusiveAccessPolicy + MinecraftServerMixin, NOT here; core must stay faithful.
        makeAccess();

        CountDownLatch worldReleased = new CountDownLatch(1);
        CountDownLatch nonParticipantAcquired = new CountDownLatch(1);
        CountDownLatch idle = new CountDownLatch(1);
        CountDownLatch proceedReacquire = new CountDownLatch(1);
        CountDownLatch worldDone = new CountDownLatch(1);
        CountDownLatch releaseIdle = new CountDownLatch(1);
        AtomicReference<Throwable> worldError = new AtomicReference<>();

        Thread world = new Thread(() -> {
            try {
                access.releaseLevel();
                worldReleased.countDown();
                if (!proceedReacquire.await(1, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("test ordering: proceedReacquire not signalled");
                }
                access.reacquireLevel();
                worldDone.countDown();
            } catch (Throwable t) {
                worldError.set(t);
                worldDone.countDown();
            }
        }, "worldthreader_world");
        world.setDaemon(true);

        Thread nonParticipant = new Thread(() -> {
            access.waitForExclusiveWorldAccess(false); // no safe point on this thread
            nonParticipantAcquired.countDown();
            idle.countDown();
            try {
                releaseIdle.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
            // deliberately never releases; real-world leak shape
        }, "DefaultDispatcher-test");
        nonParticipant.setDaemon(true);

        try {
            world.start();
            assertTrue(worldReleased.await(500, TimeUnit.MILLISECONDS), "world thread must release its level first");
            nonParticipant.start();
            assertTrue(nonParticipantAcquired.await(500, TimeUnit.MILLISECONDS), "non-participant acquisition call must return");
            assertTrue(idle.await(500, TimeUnit.MILLISECONDS), "non-participant is idle, not inside a Worldthreader call");

            proceedReacquire.countDown();
            assertFalse(worldDone.await(250, TimeUnit.MILLISECONDS),
                    "characterization: UNCHANGED core strands world in reacquireLevel when holder is a non-participant");
            assertTrue(access.isExclusiveHeld(), "non-participant holds exclusive in unchanged core");
            assertTrue(access.hasUnreleasedExclusiveRequests(), "exclusive request not released in unchanged core");
        } finally {
            releaseIdle.countDown();
            proceedReacquire.countDown();
            access.terminate(); // Fix B also releases parked threads now
            nonParticipant.interrupt();
            world.interrupt();
        }
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void worldParticipantStillGetsExclusiveAccessExactlyAsBefore() throws Exception {
        makeAccess();
        CountDownLatch done = new CountDownLatch(1);
        Thread world = new Thread(() -> {
            access.waitForExclusiveWorldAccess(false);
            done.countDown();
        }, "worldthreader_world");
        world.setDaemon(true);
        world.start();
        assertTrue(done.await(500, TimeUnit.MILLISECONDS));
        assertSame(world, access.exclusiveHolder());
        assertTrue(access.isExclusiveHeld());
        world.interrupt();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void mainParticipantStillGetsExclusiveAccessExactlyAsBefore() throws Exception {
        Thread main = Thread.currentThread();
        this.main[0] = main;
        ExclusiveAccess access = new ExclusiveAccess(
                () -> 1,
                t -> t.getName().equals("worldthreader_world"),
                t -> t == main || t.getName().equals("worldthreader_world"),
                NOOP_OWNERSHIP);
        this.access = access;

        CountDownLatch worldReleased = new CountDownLatch(1);
        CountDownLatch proceedReacquire = new CountDownLatch(1);
        CountDownLatch worldReacquired = new CountDownLatch(1);
        Thread world = new Thread(() -> {
            access.releaseLevel();
            worldReleased.countDown();          // signal only; don't race main to reacquire
            try {
                proceedReacquire.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            access.reacquireLevel();
            worldReacquired.countDown();
        }, "worldthreader_world");
        world.setDaemon(true);
        world.start();

        assertTrue(worldReleased.await(500, TimeUnit.MILLISECONDS));
        access.waitForExclusiveWorldAccess(false);   // main participant acquires, as today
        assertSame(main, access.exclusiveHolder());
        access.tryGiveAwayExclusiveWorldAccess();    // give away, as a safe point does
        proceedReacquire.countDown();
        assertTrue(worldReacquired.await(500, TimeUnit.MILLISECONDS));
        world.interrupt();
    }

    @Test
    @Timeout(value = 2, unit = TimeUnit.SECONDS)
    void reentrancyIsUnchangedForWorldParticipant() throws Exception {
        makeAccess();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> error = new AtomicReference<>();
        Thread world = new Thread(() -> {
            try {
                access.waitForExclusiveWorldAccess(false);
                access.waitForExclusiveWorldAccess(false); // nested; must not add a second request
                assertSame(Thread.currentThread(), access.exclusiveHolder());
                if (access.threadsRequestingExclusiveWorldAccess() != 1) {
                    throw new AssertionError("reentrant acquisition must not add a second request, got "
                            + access.threadsRequestingExclusiveWorldAccess());
                }
                // same ordering as WorldThreadingManager.barrier(): give away, release own level, reacquire
                access.tryGiveAwayExclusiveWorldAccess();
                access.releaseLevel();
                access.reacquireLevel();
                if (access.isExclusiveHeld()) {
                    throw new AssertionError("exclusive access must be given away once");
                }
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        }, "worldthreader_world");
        world.setDaemon(true);
        world.start();
        assertTrue(done.await(500, TimeUnit.MILLISECONDS), "world thread must not block");
        assertNull(error.get(), "no reentrancy/accounting failure");
        world.interrupt();
    }
}
