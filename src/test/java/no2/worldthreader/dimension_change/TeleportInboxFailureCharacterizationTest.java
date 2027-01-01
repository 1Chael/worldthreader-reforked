package no2.worldthreader.dimension_change;

import net.minecraft.SharedConstants;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import no2.worldthreader.common.dimension_change.TeleportInbox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.lang.reflect.Field;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Verifies that an ambiguous arrival failure preserves unvisited transfers. */
class TeleportInboxFailureCharacterizationTest {
    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void failedArrivalIsNotRetriedAndUnvisitedArrivalsArePreserved() {
        TeleportInbox<Integer> inbox = new TeleportInbox<>();
        ResourceKey<Level> source = Level.OVERWORLD;
        inbox.add(source, 1);
        inbox.add(source, 2);
        inbox.add(source, 3);

        List<Integer> batch = inbox.drain(source);
        List<Integer> attempts = new java.util.ArrayList<>();
        assertThrows(IllegalStateException.class, () -> inbox.processDrained(source, batch, value -> {
            attempts.add(value);
            if (value == 1) {
                inbox.add(source, 4); // a newer transfer arrives while the drained batch is processing
                throw new IllegalStateException("simulated ambiguous arrival failure");
            }
        }));

        assertEquals(List.of(1), attempts, "processing stops at the ambiguous failed arrival");
        assertEquals(List.of(2, 3, 4), inbox.drain(source), "older unvisited arrivals stay ahead of later arrivals");
        assertEquals(List.of(), inbox.drain(source), "the failed arrival is not requeued");
    }

    @Test
    @SuppressWarnings({"unchecked", "rawtypes"})
    void concurrentEnqueueCannotSplitFailureSuffix() throws Exception {
        TeleportInbox<Integer> inbox = new TeleportInbox<>();
        ResourceKey<Level> source = Level.OVERWORLD;
        inbox.add(source, 1);
        inbox.add(source, 2);
        inbox.add(source, 3);
        List<Integer> batch = inbox.drain(source);

        CountDownLatch firstFrontInsert = new CountDownLatch(1);
        CountDownLatch producerFinished = new CountDownLatch(1);
        AtomicBoolean blockFirst = new AtomicBoolean(true);
        ConcurrentLinkedDeque<Object> hookedQueue = new ConcurrentLinkedDeque<>() {
            @Override public void addFirst(Object entry) {
                super.addFirst(entry);
                if (blockFirst.compareAndSet(true, false)) {
                    firstFrontInsert.countDown();
                    try {
                        if (!producerFinished.await(5, TimeUnit.SECONDS)) throw new AssertionError("producer timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new AssertionError(e);
                    }
                }
            }
        };
        Field incomingField = TeleportInbox.class.getDeclaredField("incoming");
        incomingField.setAccessible(true);
        Map queues = (Map) incomingField.get(inbox);
        queues.put(source, hookedQueue);

        Thread producer = new Thread(() -> {
            try {
                if (!firstFrontInsert.await(5, TimeUnit.SECONDS)) throw new AssertionError("requeue did not start");
                inbox.add(source, 4);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            } finally {
                producerFinished.countDown();
            }
        });
        producer.start();
        assertThrows(IllegalStateException.class, () -> inbox.processDrained(source, batch, value -> {
            if (value == 1) throw new IllegalStateException("simulated arrival failure");
        }));
        producer.join(5000);

        assertEquals(List.of(2, 3, 4), inbox.drain(source), "the complete older suffix must precede concurrent arrivals");
    }
}
