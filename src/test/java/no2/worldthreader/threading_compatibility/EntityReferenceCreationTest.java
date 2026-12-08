package no2.worldthreader.threading_compatibility;

import com.mojang.datafixers.util.Either;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.UniquelyIdentifyable;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Every {@code EntityReference} creation path in MC 26.2 must seed Worldthreader's mirror cache;
 * the cache itself must never publish or return {@code null}.
 */
class EntityReferenceCreationTest {

    private static final UUID ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @Timeout(20)
    void constructorViaOfStoredEntitySeedsCache() {
        FakeEntity stored = new FakeEntity(ID);
        EntityReference<FakeEntity> reference = EntityReference.of(stored);

        assertCacheMatchesVanilla(reference);
    }

    @Test
    @Timeout(20)
    void constructorViaOfUuidSeedsCache() {
        EntityReference<FakeEntity> reference = EntityReference.of(ID);

        assertCacheMatchesVanilla(reference);
    }

    @Test
    @Timeout(20)
    void codecDecodeSeedsCache() {
        Tag encoded = UUIDUtil.CODEC.encodeStart(NbtOps.INSTANCE, ID).getOrThrow();
        EntityReference<FakeEntity> reference = EntityReference.<FakeEntity>codec()
                .parse(NbtOps.INSTANCE, encoded)
                .getOrThrow();

        assertCacheMatchesVanilla(reference);
    }

    @Test
    @Timeout(20)
    void readSeedsCache() {
        TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
        EntityReference<FakeEntity> original = EntityReference.of(ID);
        output.store("owner", EntityReference.<FakeEntity>codec(), original);
        ValueInput input = valueInput(output);

        EntityReference<FakeEntity> reference = EntityReference.read(input, "owner");

        assertCacheMatchesVanilla(reference);
    }

    @Test
    @Timeout(20)
    void readWithOldOwnerConversionSeedsCache() {
        TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
        output.store("owner", UUIDUtil.CODEC, ID);
        ValueInput input = valueInput(output);

        EntityReference<FakeEntity> reference = EntityReference.readWithOldOwnerConversion(input, "owner", null);

        assertCacheMatchesVanilla(reference);
    }

    @Test
    @Timeout(20)
    void streamCodecDecodeSeedsCache() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            EntityReference.<FakeEntity>streamCodec().encode(buffer, EntityReference.of(ID));
            EntityReference<FakeEntity> reference = EntityReference.<FakeEntity>streamCodec().decode(buffer);

            assertCacheMatchesVanilla(reference);
        } finally {
            buffer.release();
        }
    }

    @Test
    @Timeout(20)
    void snapshotFallsBackToVanillaEntityWhenCacheEmpty() throws ReflectiveOperationException {
        EntityReference<FakeEntity> reference = EntityReference.of(ID);
        Either<UUID, ?> vanilla = vanillaEntity(reference);
        clearPublished(reference);

        Object cache = readField(EntityReference.class, reference, "worldthreader$entityCache");
        Object snapshot = cache.getClass().getMethod("snapshot").invoke(cache);

        assertNotNull(snapshot);
        assertEquals(vanilla, snapshot);
    }

    @Test
    @Timeout(20)
    void projectileGetOwnerStyleAccessOnFreshlyCreatedReference() throws ReflectiveOperationException {
        FakeEntity stored = new FakeEntity(ID);
        EntityReference<FakeEntity> ownerReference = EntityReference.of(stored); // freshly created, as for Projectile.owner

        runCheckCrossDimensionAccess(ownerReference); // Projectile.getOwner -> EntityReference.getEntity(level, clazz); checkCrossDimensionAccess runs at HEAD
        assertSame(stored, vanillaEntity(ownerReference).right().orElseThrow(), "vanilla already-resolved right value returned for Projectile.getOwner");
    }

    @Test
    @Timeout(30)
    void concurrentCreationAndResolutionNeverObserveNull() throws Exception {
        int threads = 8;
        int roundsPerThread = 1_000;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(threads);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(threads);
        java.util.concurrent.atomic.AtomicInteger failures = new java.util.concurrent.atomic.AtomicInteger();

        try {
            for (int i = 0; i < threads; i++) {
                pool.execute(() -> {
                    try {
                        start.await();
                        for (int round = 0; round < roundsPerThread; round++) {
                            FakeEntity stored = new FakeEntity(ID);
                            boolean storedConstructor = (round & 1) == 0;
                            EntityReference<FakeEntity> reference = storedConstructor ? EntityReference.of(stored) : EntityReference.of(ID);
                            Object cache = readField(EntityReference.class, reference, "worldthreader$entityCache");
                            Object snapshot = cache.getClass().getMethod("snapshot").invoke(cache);
                            if (snapshot == null) {
                                failures.incrementAndGet();
                            }
                            runCheckCrossDimensionAccess(reference); // Projectile.getOwner-style injected check on either constructor path
                            if (storedConstructor) {
                                java.lang.reflect.Method resolve = EntityReference.class.getMethod(
                                        "worldthreader$getEntitySameDimension", Level.class, Class.class);
                                FakeEntity returned = (FakeEntity) resolve.invoke(reference, (Level) null, FakeEntity.class);
                                if (returned != stored) {
                                    failures.incrementAndGet();
                                }
                            }
                        }
                    } catch (RuntimeException | ReflectiveOperationException e) {
                        failures.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failures.incrementAndGet();
                    } finally {
                        done.countDown();
                    }
                });
            }
            start.countDown();
            if (!done.await(20, java.util.concurrent.TimeUnit.SECONDS)) {
                failures.incrementAndGet();
            }
        } finally {
            pool.shutdownNow();
            if (!pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) {
                failures.incrementAndGet();
            }
        }

        assertEquals(0, failures.get(), "no concurrent creation/resolution may observe null or lose the freshly created value");
    }

    @Test
    @Timeout(20)
    @SuppressWarnings("unchecked")
    void checkCrossDimensionAccessWarningIsEmittedOnceRateLimited() throws ReflectiveOperationException {
        FakeEntity stored = new FakeEntity(ID);
        EntityReference<FakeEntity> reference = EntityReference.of(stored);
        poisonPublished(reference, Either.<UUID, FakeEntity>right(null));

        java.lang.reflect.Field warnedField = EntityReference.class.getDeclaredField("worldthreader$snapshotWarned");
        warnedField.setAccessible(true);
        java.util.concurrent.atomic.AtomicBoolean warned = (java.util.concurrent.atomic.AtomicBoolean) warnedField.get(null);
        warned.set(false);

        java.lang.reflect.Field sinkField = EntityReference.class.getDeclaredField("worldthreader$warnSink");
        sinkField.setAccessible(true);
        java.util.function.Consumer<String> originalSink = (java.util.function.Consumer<String>) sinkField.get(null);
        java.util.List<String> messages = new java.util.ArrayList<>();
        String message = "Worldthreader EntityReference cache snapshot unusable; falling back to vanilla access";
        try {
            sinkField.set(null, (java.util.function.Consumer<String>) messages::add);
            runCheckCrossDimensionAccess(reference);
            runCheckCrossDimensionAccess(reference); // second failure: rate-limited
        } finally {
            sinkField.set(null, originalSink);
        }

        assertEquals(java.util.List.of(message), messages, "exactly one rate-limited warning must be logged");
    }

    @Test
    @Timeout(20)
    void checkCrossDimensionAccessContainmentFallsBackToVanillaWhenSnapshotUnusable() throws ReflectiveOperationException {
        FakeEntity stored = new FakeEntity(ID);
        EntityReference<FakeEntity> reference = EntityReference.of(stored); // vanilla value remains safe
        poisonPublished(reference, Either.<UUID, FakeEntity>right(null)); // only Worldthreader mirror is unusable

        runCheckCrossDimensionAccess(reference); // must not throw; injected check returns, vanilla then runs

        assertSame(stored, vanillaEntity(reference).right().orElseThrow(), "unusable mirror must not replace vanilla-safe access");
    }

    private static void runCheckCrossDimensionAccess(EntityReference<?> reference) throws ReflectiveOperationException {
        java.lang.reflect.Method check = null;
        for (java.lang.reflect.Method method : EntityReference.class.getDeclaredMethods()) {
            if (method.getName().endsWith("$worldthreader_reforked$checkCrossDimensionAccess")) {
                check = method;
                break;
            }
        }
        if (check == null) {
            throw new AssertionError("checkCrossDimensionAccess mixin injection not applied");
        }
        check.setAccessible(true);
        try {
            check.invoke(reference, (Level) null, FakeEntity.class, null); // callback result is unused by checkCrossDimensionAccess
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new ReflectiveOperationException(cause);
        }
    }

    private static ValueInput valueInput(TagValueOutput output) {
        CompoundTag tag = output.buildResult();
        return TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, tag);
    }

    private static void assertCacheMatchesVanilla(EntityReference<?> reference) {
        try {
            Either<UUID, ?> vanilla = vanillaEntity(reference);
            Object cache = readField(EntityReference.class, reference, "worldthreader$entityCache");
            Object snapshot = cache.getClass().getMethod("snapshot").invoke(cache);

            assertNotNull(snapshot, "mixin-applied creation path must not leave an empty cache");
            assertEquals(vanilla, snapshot, "cache snapshot must equal vanilla EntityReference.entity");
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new AssertionError(cause);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static Either<UUID, ?> vanillaEntity(EntityReference<?> reference) throws ReflectiveOperationException {
        return (Either<UUID, ?>) readField(EntityReference.class, reference, "entity");
    }

    private static Object readField(Class<?> owner, Object target, String name) throws ReflectiveOperationException {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(target);
    }

    @SuppressWarnings("unchecked")
    private static void clearPublished(EntityReference<?> reference) throws ReflectiveOperationException {
        Object cache = readField(EntityReference.class, reference, "worldthreader$entityCache");
        Field published = cache.getClass().getDeclaredField("published");
        published.setAccessible(true);
        ((AtomicReference<Either<UUID, ?>>) published.get(cache)).set(null);
    }

    @SuppressWarnings("unchecked")
    private static void poisonPublished(EntityReference<?> reference, Either<UUID, ?> poisoned) throws ReflectiveOperationException {
        Object cache = readField(EntityReference.class, reference, "worldthreader$entityCache");
        Field published = cache.getClass().getDeclaredField("published");
        published.setAccessible(true);
        ((AtomicReference<Either<UUID, ?>>) published.get(cache)).set(poisoned);
    }

    private static final class FakeEntity implements UniquelyIdentifyable {
        private final UUID uuid;
        private volatile boolean removed;

        private FakeEntity(UUID uuid) {
            this.uuid = uuid;
        }

        @Override
        public UUID getUUID() {
            return this.uuid;
        }

        @Override
        public boolean isRemoved() {
            return this.removed;
        }
    }


}
