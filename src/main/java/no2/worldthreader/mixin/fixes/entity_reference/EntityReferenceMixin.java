package no2.worldthreader.mixin.fixes.entity_reference;

import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.entity.UUIDLookup;
import net.minecraft.world.level.entity.UniquelyIdentifyable;
import no2.worldthreader.common.mixin_support.CrossDimensionLookup;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.thread.WorldThreadingManager;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

import java.util.UUID;

@Mixin(EntityReference.class)
public abstract class EntityReferenceMixin {

    @ModifyArg(
            method = "getEntity(Lnet/minecraft/world/level/Level;Ljava/lang/Class;)Lnet/minecraft/world/level/entity/UniquelyIdentifyable;",
            at = @At(
                    value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/EntityReference;getEntity(Lnet/minecraft/world/level/entity/UUIDLookup;Ljava/lang/Class;)Lnet/minecraft/world/level/entity/UniquelyIdentifyable;",
                    ordinal = 1
            )
    )
    public UUIDLookup<? extends @NotNull UniquelyIdentifyable> getEntity(UUIDLookup<? extends @NotNull UniquelyIdentifyable> uUIDLookup, @Local(argsOnly = true) Level level) {
        if (level instanceof ServerLevel serverLevel) {
            WorldThreadingManager worldThreadingManager = ((MinecraftServerExtended) serverLevel.getServer()).worldthreader$getThreadingManager();
            if (worldThreadingManager != null && worldThreadingManager.isMultiThreadedPhase()) {
                return uUID -> getEntityInAnyDimension(serverLevel, worldThreadingManager, uUID);
            }
        }

        return uUIDLookup;
    }

    /**
     * Avoids accessing the non-threadsafe level entity lookup when the entity is not available.
     * However, this means the data is outdated by up to a tick.
     */
    @Unique
    private Entity getEntityInAnyDimension(ServerLevel serverLevel, WorldThreadingManager worldThreadingManager, UUID uUID) {
        return CrossDimensionLookup.lookup(
                uUID,
                () -> serverLevel.getEntity(uUID),
                () -> {
                    ServerLevel ownerLevel = worldThreadingManager.getUUIDLevel(uUID, serverLevel);
                    if (ownerLevel == null) {
                        return null;
                    }
                    return new CrossDimensionLookup.OwnerAccess<Entity>() {
                        @Override
                        public Entity lookup(UUID uuid) {
                            return ownerLevel.getEntity(uuid);
                        }

                        @Override
                        public boolean isInOwner(Entity entity) {
                            return entity.level() == ownerLevel;
                        }
                    };
                },
                () -> worldThreadingManager.waitForExclusiveWorldAccess(false),
                Entity::isRemoved
        );
    }
}
