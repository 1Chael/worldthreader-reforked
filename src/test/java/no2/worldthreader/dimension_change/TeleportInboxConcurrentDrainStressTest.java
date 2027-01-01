package no2.worldthreader.dimension_change;

import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import no2.worldthreader.common.dimension_change.TeleportInbox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TeleportInboxConcurrentDrainStressTest {
    @BeforeAll static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test void concurrentProducersAndDestinationDrainLoseNoEntries() throws Exception {
        TeleportInbox<Integer> inbox = new TeleportInbox<>();
        ResourceKey<Level> source = Level.OVERWORLD;
        int producers = 4;
        int each = 25_000;
        CountDownLatch ready = new CountDownLatch(producers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(producers);
        AtomicBoolean running = new AtomicBoolean(true);
        Set<Integer> received = java.util.concurrent.ConcurrentHashMap.newKeySet();
        for (int p = 0; p < producers; p++) {
            final int producer = p;
            new Thread(() -> {
                ready.countDown();
                try { if (!start.await(5, TimeUnit.SECONDS)) return; }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); return; }
                try { for (int i = 0; i < each; i++) inbox.add(source, producer * each + i); }
                finally { done.countDown(); }
            }).start();
        }
        Thread drainer = new Thread(() -> {
            try {
                while (running.get()) received.addAll(inbox.drain(source));
            } finally { received.addAll(inbox.drain(source)); }
        });
        drainer.start();
        assertEquals(true, ready.await(5, TimeUnit.SECONDS));
        start.countDown();
        assertEquals(true, done.await(10, TimeUnit.SECONDS));
        running.set(false);
        drainer.join(5000);
        assertEquals(producers * each, received.size());
    }
}
