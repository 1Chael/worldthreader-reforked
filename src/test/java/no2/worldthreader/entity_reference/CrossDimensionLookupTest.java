package no2.worldthreader.entity_reference;

import no2.worldthreader.common.mixin_support.CrossDimensionLookup;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * R-06 regression tests: the cross-dimension entity lookup must re-resolve the owner level and
 * revalidate the entity after acquiring exclusive world access, because the entity can teleport
 * while the lookup waits for that access.
 */
class CrossDimensionLookupTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Test
    void sameLevelHitDoesNotAcquireExclusiveAccess() {
        FakeEntity local = new FakeEntity("overworld", false);
        AtomicInteger acquisitions = new AtomicInteger();
        AtomicInteger ownerQueries = new AtomicInteger();

        FakeEntity result = CrossDimensionLookup.lookup(
                ID,
                () -> local,
                () -> {
                    ownerQueries.incrementAndGet();
                    return null;
                },
                acquisitions::incrementAndGet,
                FakeEntity::removed);

        assertSame(local, result);
        assertEquals(0, acquisitions.get(), "a same-level hit must not acquire exclusive access");
        assertEquals(0, ownerQueries.get());
    }

    @Test
    void noOwnerAnywhereDoesNotAcquireExclusiveAccess() {
        AtomicInteger acquisitions = new AtomicInteger();

        FakeEntity result = CrossDimensionLookup.lookup(
                ID,
                () -> null,
                () -> null,
                acquisitions::incrementAndGet,
                FakeEntity::removed);

        assertNull(result);
        assertEquals(0, acquisitions.get(),
                "exclusive access is only needed if another dimension claims the UUID");
    }

    @Test
    void ownerIsReResolvedAfterAcquiringExclusiveAccess() {
        FakeEntity stale = new FakeEntity("overworld", false);
        FakeEntity moved = new FakeEntity("nether", false);
        AtomicInteger ownerQueries = new AtomicInteger();
        AtomicInteger acquisitions = new AtomicInteger();

        CrossDimensionLookup.OwnerLookup<FakeEntity> findOwner = () -> {
            // Before exclusive access the snapshot points at the overworld; while we wait, the
            // entity teleports to the nether.
            if (ownerQueries.getAndIncrement() == 0) {
                return new FakeOwner("overworld", stale);
            }
            return new FakeOwner("nether", moved);
        };

        FakeEntity result = CrossDimensionLookup.lookup(
                ID, () -> null, findOwner, acquisitions::incrementAndGet, FakeEntity::removed);

        assertSame(moved, result, "the owner must be re-resolved after exclusive access");
        assertEquals(1, acquisitions.get());
        assertEquals(2, ownerQueries.get());
    }

    @Test
    void ownerThatDisappearsWhileWaitingYieldsNull() {
        FakeEntity stale = new FakeEntity("overworld", false);
        AtomicInteger ownerQueries = new AtomicInteger();

        CrossDimensionLookup.OwnerLookup<FakeEntity> findOwner = () ->
                ownerQueries.getAndIncrement() == 0 ? new FakeOwner("overworld", stale) : null;

        FakeEntity result = CrossDimensionLookup.lookup(
                ID, () -> null, findOwner, () -> {
                }, FakeEntity::removed);

        assertNull(result);
        assertEquals(2, ownerQueries.get());
    }

    @Test
    void removedEntityIsRejectedAfterExclusiveAccess() {
        FakeEntity removed = new FakeEntity("overworld", true);

        FakeEntity result = CrossDimensionLookup.lookup(
                ID,
                () -> null,
                () -> new FakeOwner("overworld", removed),
                () -> {
                },
                FakeEntity::removed);

        assertNull(result);
    }

    @Test
    void entityThatLeftTheOwnerLevelIsRejected() {
        // The lookup returns an entity whose level is no longer the owner level (for example it
        // moved again between the exclusive-access acquisition and the lookup).
        FakeEntity moved = new FakeEntity("nether", false);

        FakeEntity result = CrossDimensionLookup.lookup(
                ID,
                () -> null,
                () -> new FakeOwner("overworld", moved),
                () -> {
                },
                FakeEntity::removed);

        assertNull(result, "an entity outside the revalidated owner level must not be returned");
    }

    private static final class FakeEntity {

        private final String dimension;
        private final boolean removed;

        private FakeEntity(String dimension, boolean removed) {
            this.dimension = dimension;
            this.removed = removed;
        }

        private boolean removed() {
            return this.removed;
        }
    }

    private static final class FakeOwner implements CrossDimensionLookup.OwnerAccess<FakeEntity> {

        private final String dimension;
        private final FakeEntity entity;

        private FakeOwner(String dimension, FakeEntity entity) {
            this.dimension = dimension;
            this.entity = entity;
        }

        @Override
        public FakeEntity lookup(UUID uuid) {
            return this.entity;
        }

        @Override
        public boolean isInOwner(FakeEntity entity) {
            return entity.dimension.equals(this.dimension);
        }
    }
}
