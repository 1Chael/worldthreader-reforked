package no2.worldthreader.common.thread;

import it.unimi.dsi.fastutil.objects.Reference2ReferenceLinkedOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2ReferenceOpenHashMap;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Predicate;

/**
 * The set of dimension threads and their owned objects.
 *
 * <p>Registration and startup are deliberately separate: the maps are fully populated before any
 * thread is started. Starting a thread while the maps are still being mutated is a data race
 * (the fastutil maps are not thread-safe) and can make that thread observe an incomplete set
 * (R-01). {@link Thread#start()} provides the happens-before edge that publishes the completed
 * maps to the world threads.
 */
public final class WorldThreadSet {

    private final Reference2ReferenceLinkedOpenHashMap<Thread, ResourceKey<Level>> worldThreads =
            new Reference2ReferenceLinkedOpenHashMap<>();
    private final Reference2ReferenceOpenHashMap<Thread, ThreadOwnedObject[]> ownedObjects =
            new Reference2ReferenceOpenHashMap<>();
    private final List<Thread> pending = new ArrayList<>();
    private boolean started;

    public void register(Thread thread, ResourceKey<Level> dimension, ThreadOwnedObject[] owned) {
        if (this.started) {
            throw new IllegalStateException("Worldthreader: Cannot register a thread after startup!");
        }
        this.pending.add(thread);
        this.ownedObjects.put(thread, owned);
        //Insert the worlds in ticking order
        this.worldThreads.put(thread, dimension);
    }

    /**
     * Publishes the completed set and starts every registered thread. Call this exactly once,
     * after all registrations.
     */
    public void startAll() {
        if (this.started) {
            throw new IllegalStateException("Worldthreader: Threads were already started!");
        }
        this.started = true;
        for (Thread thread : this.pending) {
            thread.start();
        }
        // TEST-ONLY. No effect unless worldthreader.faultInjection.enabled + phase=slow-construct.
        FaultInjection.maybeSleep("slow-construct", "WorldThreadSet.startAll",
                Long.getLong("worldthreader.faultInjection.slowConstructMs", 50L));
    }

    public int size() {
        return this.worldThreads.size();
    }

    public boolean isWorldThread(Thread thread) {
        return this.worldThreads.containsKey(thread);
    }

    public boolean isWorldThreadOf(Thread thread, ResourceKey<Level> dimension) {
        return dimension.equals(this.worldThreads.get(thread));
    }

    public boolean isEmpty() {
        return this.worldThreads.isEmpty();
    }

    public void forEach(BiConsumer<Thread, ResourceKey<Level>> consumer) {
        this.worldThreads.forEach(consumer);
    }

    public void forEachOwned(BiConsumer<Thread, ThreadOwnedObject[]> consumer) {
        this.ownedObjects.forEach(consumer);
    }

    /**
     * Removes threads matching {@code predicate}. Used by the crash path after joining threads.
     */
    public void removeIf(Predicate<Thread> predicate) {
        this.worldThreads.keySet().removeIf(predicate);
    }
}
