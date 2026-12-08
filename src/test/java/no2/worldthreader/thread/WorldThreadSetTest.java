package no2.worldthreader.thread;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import no2.worldthreader.common.thread.ThreadOwnedObject;
import no2.worldthreader.common.thread.WorldThreadSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-01 regression test. The original constructor started each world thread inside the loop that
 * was still populating the (non-thread-safe, fastutil) thread maps. A newly started thread could
 * then read a partial set from {@code isWorldThread()}/{@code numberOfLevels()}.
 *
 * <p>The fix separates registration from startup. This test pins both halves of that contract:
 * registration must not start a thread, and once threads are started they must see the complete
 * set.
 */
class WorldThreadSetTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void registrationDoesNotStartThreadsAndStartupPublishesTheCompleteSet() throws Exception {
        int dimensions = 4;
        WorldThreadSet set = new WorldThreadSet();
        AtomicInteger violations = new AtomicInteger();
        CountDownLatch observed = new CountDownLatch(dimensions);
        List<Thread> threads = new ArrayList<>();

        for (int i = 0; i < dimensions; i++) {
            Thread thread = new Thread(() -> {
                if (set.size() != dimensions) {
                    violations.incrementAndGet();
                }
                if (!set.isWorldThread(Thread.currentThread())) {
                    violations.incrementAndGet();
                }
                observed.countDown();
            }, "worldthreader-test-" + i);
            set.register(thread, Level.OVERWORLD, new ThreadOwnedObject[0]);
            threads.add(thread);
        }

        // Registering must not start anything: the old code started inside this loop.
        for (Thread thread : threads) {
            assertFalse(thread.isAlive(), "thread was started during registration");
        }

        set.startAll();
        assertTrue(observed.await(10, TimeUnit.SECONDS), "world threads did not run");
        assertEquals(0, violations.get(), "a world thread observed an incomplete thread set");
    }

    @Test
    void registrationAfterStartupFailsFast() {
        WorldThreadSet set = new WorldThreadSet();
        Thread thread = new Thread(() -> {
        });
        set.register(thread, Level.OVERWORLD, new ThreadOwnedObject[0]);
        set.startAll();

        assertThrows(IllegalStateException.class,
                () -> set.register(new Thread(() -> {
                }), Level.NETHER, new ThreadOwnedObject[0]));
    }

    @Test
    void lookupUsesTheThreadIdentity() throws Exception {
        WorldThreadSet set = new WorldThreadSet();
        Thread thread = new Thread(() -> {
        });
        set.register(thread, Level.OVERWORLD, new ThreadOwnedObject[0]);
        set.startAll();
        thread.join(5000);

        assertTrue(set.isWorldThread(thread));
        assertFalse(set.isWorldThreadOf(Thread.currentThread(), Level.OVERWORLD),
                "the test thread is not a registered world thread");
    }
}
