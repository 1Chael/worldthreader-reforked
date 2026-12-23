package no2.worldthreader.mixin.threading_compatibility.fixes.poi;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import no2.worldthreader.common.thread.ThreadOwnedObject;
import no2.worldthreader.common.threading_compatibility.PoiRunDecision;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ServerLevel.class)
public class ServerLevelMixin {


    //Fix for issue: Two entities using the same unlinked nether portal at the same time generates multiple nether portals in the other dimension #26
    //Cause of the issue: POIs are sent to be added on the minecraft server, not the world thread.
    //The fix: Run the POI removal / addition on the world thread. No indirection through the event loop as it requires more mixins and isn't needed, because the executor just immediately calls the runnable too.
    //Only the level's owning thread may run it inline. Every other caller (foreign world thread,
    //server thread while the level is owned elsewhere, or an off-thread worker such as C2ME
    //generation) takes vanilla server.execute, in and out of the multithreaded phase: mutating
    //the non-thread-safe fastutil POI structures inline on a foreign thread corrupts them.
    @WrapOperation(
            method = {"lambda$updatePOIOnBlockStateChange$0", "lambda$updatePOIOnBlockStateChange$2"},
            at = @At(value = "INVOKE:ALL", target = "Lnet/minecraft/server/MinecraftServer;execute(Ljava/lang/Runnable;)V")
    )
    private void useWorldThread(MinecraftServer instance, Runnable runnable, Operation<Void> original) {
        Thread owningThread = ((ThreadOwnedObject) (Object) this).worldthreader$getOwningThread();
        if (PoiRunDecision.shouldRunInline(owningThread)) {
            runnable.run();
        } else {
            original.call(instance, runnable);
        }
    }
}
