package no2.worldthreader.common.dimension_change;

import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ConcurrentMap;

/**
 * Thread-safe hand-off of teleported entities from source dimension threads to the destination
 * dimension thread. Multiple source threads may enqueue entities for the same destination during
 * one WORLD_TICK phase; only the destination thread drains it in RECEIVE_TELEPORTS, after the
 * within-tick barrier.
 *
 * <p>The outer map is concurrent and each per-source queue is a lock-free MPSC queue. A plain
 * {@code ArrayList} value loses entries when two source threads add concurrently (R-02).
 */
public final class TeleportInbox<T> {

    private final ConcurrentMap<ResourceKey<Level>, ConcurrentLinkedQueue<T>> incoming = new ConcurrentHashMap<>();

    public void add(ResourceKey<Level> source, T teleportedEntity) {
        this.incoming.computeIfAbsent(source, key -> new ConcurrentLinkedQueue<>()).add(teleportedEntity);
    }

    /**
     * Removes and returns everything queued from {@code source}, preserving enqueue order.
     * Only the destination dimension thread may call this.
     */
    public List<T> drain(ResourceKey<Level> source) {
        ConcurrentLinkedQueue<T> queued = this.incoming.remove(source);
        return queued == null ? List.of() : new ArrayList<>(queued);
    }
}
