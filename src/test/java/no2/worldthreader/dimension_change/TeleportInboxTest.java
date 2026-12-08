package no2.worldthreader.dimension_change;

import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import no2.worldthreader.common.dimension_change.TeleportInbox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-02 regression test: several source dimension threads can queue teleports for the same
 * destination during one WORLD_TICK. The destination drains after the within-tick barrier,
 * so the writes are concurrent with each other (but not with the drain).
 */
class TeleportInboxTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void concurrentWritersDoNotLoseOrCorruptEntries() throws Exception {
        ResourceKey<Level> sourceA = Level.OVERWORLD;
        ResourceKey<Level> sourceB = Level.NETHER;
        int writers = 8;
        int perWriter = 20_000;

        TeleportInbox<Integer> inbox = new TeleportInbox<>();
        ExecutorService pool = Executors.newFixedThreadPool(writers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(writers);

        try {
            for (int writer = 0; writer < writers; writer++) {
                int base = writer * perWriter;
                ResourceKey<Level> source = writer % 2 == 0 ? sourceA : sourceB;
                pool.execute(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < perWriter; i++) {
                            // All writers target the same destination; the source key only
                            // separates ordering domains.
                            inbox.add(source, base + i);
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertTrue(done.await(30, TimeUnit.SECONDS), "writers did not finish");

            List<Integer> drained = new ArrayList<>();
            drained.addAll(inbox.drain(sourceA));
            drained.addAll(inbox.drain(sourceB));

            assertEquals(writers * perWriter, drained.size(), "teleports were lost");
            Set<Integer> unique = new HashSet<>(drained);
            assertEquals(writers * perWriter, unique.size(), "teleports were duplicated or corrupted");
        } finally {
            pool.shutdownNow();
        }
    }
}
