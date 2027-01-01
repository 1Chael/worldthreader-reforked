package no2.worldthreader.common.dimension_change;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Consumer;

/**
 * Thread-safe hand-off of teleported entities from source dimension threads to the destination
 * dimension thread. Multiple source threads may enqueue entities for the same destination during
 * one WORLD_TICK phase; only the destination thread drains it in RECEIVE_TELEPORTS, after the
 * within-tick barrier.
 *
 * <p>The outer map is concurrent and each per-source queue is a lock-free MPSC queue. A plain
 * {@code ArrayList} value loses entries when two source threads add concurrently (R-02). Queue
 * instances stay in the map: removing one while a producer has obtained it but has not yet
 * enqueued would orphan that producer's later add.
 */
public final class TeleportInbox<T> {

    private record PrefixBatch<E>(List<E> entries) {}

    private final ConcurrentMap<ResourceKey<Level>, ConcurrentLinkedDeque<Object>> incoming = new ConcurrentHashMap<>();

    public void add(ResourceKey<Level> source, T teleportedEntity) {
        this.incoming.computeIfAbsent(source, key -> new ConcurrentLinkedDeque<>())
                .addLast(teleportedEntity);
    }

    /**
     * Returns and removes everything currently queued from {@code source}, preserving queue order.
     * Entries concurrently added after this poll reaches empty remain queued for the next drain.
     * Only the destination dimension thread may call this.
     */
    @SuppressWarnings("unchecked")
    public List<T> drain(ResourceKey<Level> source) {
        ConcurrentLinkedDeque<Object> queued = this.incoming.computeIfAbsent(source, key -> new ConcurrentLinkedDeque<>());
        ArrayList<T> drained = new ArrayList<>();
        Object entry;
        while ((entry = queued.pollFirst()) != null) {
            if (entry instanceof PrefixBatch<?> prefix) {
                for (Object prefixed : prefix.entries()) drained.add((T) prefixed);
            } else {
                drained.add((T) entry);
            }
        }
        return drained.isEmpty() ? List.of() : drained;
    }

    /**
     * Process a drained batch once. If an item fails, it is considered ambiguous and is not
     * retried; only later, unvisited items are returned to the inbox before the failure escapes.
     */
    public void processDrained(ResourceKey<Level> source, List<T> batch, Consumer<T> processor) {
        for (int i = 0; i < batch.size(); i++) {
            try {
                processor.accept(batch.get(i));
            } catch (RuntimeException | Error failure) {
                if (i + 1 < batch.size()) {
                    ConcurrentLinkedDeque<Object> queued = this.incoming.computeIfAbsent(source, key -> new ConcurrentLinkedDeque<>());
                    queued.addFirst(new PrefixBatch<>(List.copyOf(batch.subList(i + 1, batch.size()))));
                }
                throw failure;
            }
        }
    }
}
