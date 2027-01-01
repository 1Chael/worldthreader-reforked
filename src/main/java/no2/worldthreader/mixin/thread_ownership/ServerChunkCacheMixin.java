package no2.worldthreader.mixin.thread_ownership;

import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.world.level.chunk.ChunkSource;
import no2.worldthreader.common.thread.ThreadOwnedObject;
import no2.worldthreader.common.thread.ShutdownChunkRequests;
import no2.worldthreader.common.mixin_support.interfaces.ShutdownChunkRequestsOwner;
import net.minecraft.world.level.chunk.ChunkAccess;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;

@Mixin(value = ServerChunkCache.class)
public abstract class ServerChunkCacheMixin extends ChunkSource implements ThreadOwnedObject, ShutdownChunkRequestsOwner {

    @Unique private final ShutdownChunkRequests worldthreader$chunkRequests = new ShutdownChunkRequests();

    @Redirect(method = "getChunk", at = @At(value = "INVOKE", target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"), require = 1)
    private CompletableFuture<ChunkAccess> worldthreader$trackChunkRequest(Supplier<ChunkAccess> supplier, Executor executor) {
        return this.worldthreader$chunkRequests.submit(supplier, executor);
    }

    @Override public void worldthreader$cancelPendingChunkRequests() { this.worldthreader$chunkRequests.cancelPending(); }

    @Override public void worldthreader$closeChunkRequests() { this.worldthreader$chunkRequests.close(); }

    @Mutable
    @Shadow
    @Final
    Thread mainThread;

    @Override
    public Thread worldthreader$getOwningThread() {
        return this.mainThread;
    }

    @Override
    public void worldthreader$setOwningThread(Thread thread) {
        this.mainThread = thread;
    }
}
