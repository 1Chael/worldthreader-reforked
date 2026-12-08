package no2.worldthreader.common.mixin_support;

import com.mojang.datafixers.util.Either;
import net.minecraft.world.level.entity.UniquelyIdentifyable;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Thread-safe cache for {@code EntityReference.entity}.
 *
 * <p>Vanilla keeps a lazily resolved {@code Either<UUID, StoredEntityType>} in a plain field and
 * lets any caller read and write it. With worldthreader several dimension threads can resolve the
 * same reference at the same time, so the plain field is a multi-writer cache (R-03). This class
 * publishes every entry through an {@link AtomicReference} and revalidates an entry against the
 * caller's dimension both before returning a cached value and after a (possibly blocking) UUID
 * lookup, so a thread can never observe or publish an entity belonging to another dimension
 * (R-06).
 */
public final class EntityReferenceCache<T extends UniquelyIdentifyable> {

    private static final Either<UUID, ?> EMPTY = Either.left(new UUID(0L, 0L));

    private final AtomicReference<Either<UUID, T>> published = new AtomicReference<>();
    private final Supplier<Either<UUID, T>> vanillaSnapshot;

    /** Standalone cache; production uses {@link #EntityReferenceCache(Supplier)}. */
    public EntityReferenceCache() {
        this(() -> null);
    }

    /**
     * @param vanillaSnapshot reads vanilla's current field when the atomic mirror is empty
     */
    public EntityReferenceCache(Supplier<Either<UUID, T>> vanillaSnapshot) {
        this.vanillaSnapshot = vanillaSnapshot == null ? () -> null : vanillaSnapshot;
    }

    /**
     * Publishes the initial state. Called from the {@code EntityReference} constructor.
     */
    public void seed(Either<UUID, T> initial) {
        if (initial == null) {
            return; // reject null; keep any previous value
        }
        this.published.set(initial);
    }

    /**
     * Re-publishes the state after vanilla resolved it (vanilla writes its own plain field).
     */
    public void refresh(Either<UUID, T> latest) {
        if (latest == null) {
            return; // reject null; keep any previous value
        }
        this.published.set(latest);
    }

    public Either<UUID, T> snapshot() {
        Either<UUID, T> current = this.published.get();
        if (current != null) {
            return current;
        }

        Either<UUID, T> vanilla = this.vanillaSnapshot.get();
        if (vanilla != null) {
            return vanilla;
        }

        @SuppressWarnings("unchecked")
        Either<UUID, T> empty = (Either<UUID, T>) EMPTY;
        return empty; // never return null
    }

    /**
     * Resolves the reference for one dimension.
     *
     * @param inExpectedDimension whether a stored entity belongs to the caller's dimension; must
     *                            also reject removed/changed state if the caller needs that.
     * @param lookup              resolves a UUID through the caller's level entity lookup.
     * @return an entity in the caller's dimension, or {@code null}.
     */
    public T get(Predicate<? super T> inExpectedDimension, Function<? super UUID, ? extends T> lookup) {
        for (; ; ) {
            Either<UUID, T> snapshot = this.published.get();

            Optional<T> stored = snapshot.right();
            if (stored.isPresent()) {
                T storedEntity = stored.get();

                // Only return entities in the caller's dimension.
                if (!inExpectedDimension.test(storedEntity)) {
                    return null;
                }

                if (!storedEntity.isRemoved()) {
                    return storedEntity;
                }

                // Drop the stale cache entry and fall through to the UUID lookup.
                this.published.compareAndSet(snapshot, Either.left(storedEntity.getUUID()));
                continue;
            }

            Optional<UUID> uuid = snapshot.left();
            if (uuid.isPresent()) {
                T resolved = lookup.apply(uuid.get());
                // Revalidate after the lookup: the entity may have moved dimensions or been
                // removed in the meantime. Never publish a foreign-level entity.
                if (resolved != null
                        && !resolved.isRemoved()
                        && inExpectedDimension.test(resolved)) {
                    this.published.compareAndSet(snapshot, Either.right(resolved));
                    return resolved;
                }
            }

            return null;
        }
    }
}
