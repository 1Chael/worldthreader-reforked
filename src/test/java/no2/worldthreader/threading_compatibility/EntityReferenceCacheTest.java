package no2.worldthreader.threading_compatibility;

import com.mojang.datafixers.util.Either;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.entity.UniquelyIdentifyable;
import no2.worldthreader.common.mixin_support.EntityReferenceCache;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * R-03 regression tests for {@link EntityReferenceCache}, the atomic replacement for the plain
 * {@code EntityReference.entity} field.
 *
 * <p>A single {@code EntityReference} is shared by every dimension that resolves it, so the cache
 * has to stay correct when several dimension threads resolve the same UUID at once. It must never
 * hand out or publish an entity that belongs to another dimension, and it must revalidate after
 * the (potentially blocking) UUID lookup (R-06).
 */
class EntityReferenceCacheTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void emptySnapshotIsNeverNull() {
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();

        assertNotNull(cache.snapshot());
    }

    @Test
    void seedNullKeepsPreviousValue() {
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
        cache.seed(Either.left(ID));
        Either<UUID, FakeEntity> before = cache.snapshot();

        cache.seed(null);

        assertSame(before, cache.snapshot(), "seed(null) must keep the previous value, never publish null");
    }

    @Test
    void refreshNullKeepsPreviousValue() {
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
        cache.refresh(Either.left(ID));
        Either<UUID, FakeEntity> before = cache.snapshot();

        cache.refresh(null);

        assertSame(before, cache.snapshot(), "refresh(null) must keep the previous value, never publish null");
    }

    @Test
    void seedNullOnEmptyCacheStillSnapshotsNonNull() {
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();

        cache.seed(null);

        assertNotNull(cache.snapshot());
    }

    @Test
    void refreshNullOnEmptyCacheStillSnapshotsNonNull() {
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();

        cache.refresh(null);

        assertNotNull(cache.snapshot());
    }

    @Test
    void cachedEntityFromAnotherDimensionIsNotReturned() {
        FakeEntity overworld = new FakeEntity("overworld");
        FakeEntity nether = new FakeEntity("nether");
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
        cache.seed(Either.right(nether));

        FakeEntity result = cache.get(overworld::isIn, uuid -> overworld);

        assertNull(result, "a cached entity from another dimension must never be returned");
    }

    @Test
    void removedEntityIsDroppedAndResolvedAgain() {
        FakeEntity overworld = new FakeEntity("overworld");
        overworld.removed = true;
        FakeEntity replacement = new FakeEntity("overworld");
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
        cache.seed(Either.right(overworld));

        FakeEntity result = cache.get(candidate -> candidate.isIn(overworld), uuid -> replacement);

        assertSame(replacement, result, "a removed entity must be replaced through the lookup");
        assertSame(replacement, cache.snapshot().right().orElseThrow(),
                "the replacement must be published atomically");
    }

    @Test
    void entityThatMovedDuringLookupIsRejected() {
        FakeEntity overworld = new FakeEntity("overworld");
        FakeEntity nether = new FakeEntity("nether");
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();
        cache.seed(Either.left(ID));

        // The lookup observes the entity after a teleport to the nether, but the caller expects
        // the overworld. This is the R-06 check-then-act window.
        FakeEntity result = cache.get(candidate -> candidate.isIn(overworld), uuid -> nether);

        assertNull(result, "an entity that moved during the lookup must not be returned");
        assertEquals(Either.left(ID), cache.snapshot(),
                "a foreign entity must not be published into the cache");
    }

    @Test
    void concurrentResolversNeverObserveAForeignEntity() throws Exception {
        int rounds = 20_000;
        int threadsPerDimension = 4;
        FakeEntity overworld = new FakeEntity("overworld");
        FakeEntity nether = new FakeEntity("nether");
        EntityReferenceCache<FakeEntity> cache = new EntityReferenceCache<>();

        AtomicInteger foreignResults = new AtomicInteger();
        AtomicInteger nullResults = new AtomicInteger();
        AtomicInteger correctResults = new AtomicInteger();

        ExecutorService pool = Executors.newFixedThreadPool(threadsPerDimension * 2);
        try {
            for (int round = 0; round < rounds; round++) {
                cache.seed(Either.left(ID));
                CountDownLatch start = new CountDownLatch(1);
                CountDownLatch done = new CountDownLatch(threadsPerDimension * 2);

                for (int i = 0; i < threadsPerDimension * 2; i++) {
                    boolean overworldThread = i < threadsPerDimension;
                    FakeEntity expected = overworldThread ? overworld : nether;
                    pool.execute(() -> {
                        try {
                            start.await();
                            FakeEntity resolved = cache.get(expected::isIn,
                                    uuid -> expected);
                            if (resolved == null) {
                                nullResults.incrementAndGet();
                            } else if (resolved == expected) {
                                correctResults.incrementAndGet();
                            } else {
                                foreignResults.incrementAndGet();
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } finally {
                            done.countDown();
                        }
                    });
                }

                start.countDown();
                assertTrue(done.await(30, TimeUnit.SECONDS), "resolvers did not finish");
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(0, foreignResults.get(), "a resolver observed an entity from another dimension");
        assertEquals(rounds * threadsPerDimension * 2L, correctResults.get() + nullResults.get(),
                "every resolution must produce either the correct entity or null");
        assertTrue(correctResults.get() > 0, "the cache never published a resolved entity");
    }

    /**
     * Minimal {@link UniquelyIdentifyable} with a dimension tag, so the test does not need a real
     * {@code Level} or {@code Entity}.
     */
    private static final class FakeEntity implements UniquelyIdentifyable {

        private final String dimension;
        private volatile boolean removed;

        private FakeEntity(String dimension) {
            this.dimension = dimension;
        }

        private boolean isIn(FakeEntity other) {
            return this.dimension.equals(other.dimension);
        }

        @Override
        public UUID getUUID() {
            return ID;
        }

        @Override
        public boolean isRemoved() {
            return this.removed;
        }
    }
}
