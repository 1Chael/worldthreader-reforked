package no2.worldthreader.mixin.threading_compatibility;

import com.mojang.datafixers.util.Either;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.UniquelyIdentifyable;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.common.mixin_support.EntityReferenceCache;
import no2.worldthreader.common.mixin_support.interfaces.EntityReferenceExtended;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.UUID;

@Mixin(EntityReference.class)
public abstract class EntityReferenceMixin<StoredEntityType extends UniquelyIdentifyable> implements EntityReferenceExtended<StoredEntityType> {

    @Shadow
    private Either<UUID, StoredEntityType> entity;

    /**
     * Thread-safe mirror of {@link #entity}. Vanilla mutates the field from the owner thread;
     * this mirror is the only state our cross-dimension resolution reads or writes, so two
     * dimension threads can no longer publish a foreign-level entity into each other's cache.
     */
    @Unique
    private EntityReferenceCache<StoredEntityType> worldthreader$entityCache;

    @Shadow
    @Nullable
    protected abstract StoredEntityType resolve(@Nullable UniquelyIdentifyable entity, Class<StoredEntityType> clazz);

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void seedThreadsafeCache(CallbackInfo ci) {
        this.worldthreader$entityCache = new EntityReferenceCache<>(() -> this.entity);
        this.worldthreader$entityCache.seed(this.entity);
    }

    @Inject(
            method = "getEntity(Lnet/minecraft/world/level/entity/UUIDLookup;Ljava/lang/Class;)Lnet/minecraft/world/level/entity/UniquelyIdentifyable;",
            at = @At("RETURN")
    )
    private void refreshThreadsafeCache(CallbackInfoReturnable<StoredEntityType> cir) {
        this.worldthreader$entityCache.refresh(this.entity);
    }

    @Inject(
            method = "getEntity(Lnet/minecraft/world/level/Level;Ljava/lang/Class;)Lnet/minecraft/world/level/entity/UniquelyIdentifyable;",
            at = @At("HEAD")
    )
    private void checkCrossDimensionAccess(Level level, Class<StoredEntityType> class_, CallbackInfoReturnable<StoredEntityType> cir) {
        Optional<StoredEntityType> right;
        try {
            Either<UUID, StoredEntityType> snapshot = this.worldthreader$entityCache.snapshot();
            if (snapshot == null) {
                worldthreader$warnUnusableSnapshotOnce();
                return; // vanilla getEntity(...) proceeds without Worldthreader's optional cross-dimension hint
            }
            right = snapshot.right();
        } catch (RuntimeException exception) {
            worldthreader$warnUnusableSnapshotOnce();
            return; // containment only: vanilla access remains available
        }

        if (level instanceof ServerLevel serverLevel && right.isPresent() && right.get() instanceof Entity e && e.level() != level) {
            serverLevel.getServer().getAllLevels();
        }
    }

    @Unique
    private void worldthreader$warnUnusableSnapshotOnce() {
        if (worldthreader$snapshotWarned.compareAndSet(false, true)) {
            worldthreader$warnSink.accept("Worldthreader EntityReference cache snapshot unusable; falling back to vanilla access");
        }
    }

    @Unique
    private static final java.util.concurrent.atomic.AtomicBoolean worldthreader$snapshotWarned =
            new java.util.concurrent.atomic.AtomicBoolean();

    @Unique
    private static java.util.function.Consumer<String> worldthreader$warnSink = WorldThreaderMod.LOGGER::warn;

    @Override
    public boolean worldthreader$isEntityInSameDimension(Level level, Class<StoredEntityType> storedEntityType) {
        return this.worldthreader$getEntitySameDimension(level, storedEntityType) != null;
    }

    @Override
    public StoredEntityType worldthreader$getEntitySameDimension(Level level, Class<StoredEntityType> clazz) {
        return this.worldthreader$entityCache.get(
                storedEntity -> !(storedEntity instanceof Entity entity) || entity.level() == level,
                uuid -> this.resolve(level.getEntity(uuid), clazz)
        );
    }
}
