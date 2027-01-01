package no2.worldthreader.mixin.core;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.players.PlayerList;
import net.minecraft.world.level.gamerules.GameRules;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.thread.WorldThreadingManager;
import no2.worldthreader.init.ModGameRules;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Collections;

@Mixin(MinecraftServer.class)
public abstract class MinecraftServerMixin implements MinecraftServerExtended {

	@Shadow protected abstract boolean haveTime();

	@Shadow public abstract Iterable<ServerLevel> getAllLevels();

	@Shadow
	public abstract PlayerList getPlayerList();

	@Shadow
	public abstract GameRules getGameRules();

	@Unique
	private WorldThreadingManager worldThreadingManager;

	/**
	 * Effective mode, read ONCE at server start and fixed for this server's
	 * lifetime. `activeAtStart` changes at runtime do not switch modes.
	 * Per-server (not static), same pattern as the per-server debug flag.
	 */
	@Unique
	private Boolean activeAtStart;

	@Unique
	private boolean worldthreader$debug = no2.worldthreader.init.ModGameRules.INITIAL_FALSE;

	@Unique
	private no2.worldthreader.common.WorldThreaderConfig worldthreader$config;

	@Unique
	private long worldthreader$mainTickStartedNanos;
	@Unique
	private long worldthreader$mainWaitingNanos;
	@Unique
	private boolean worldthreader$mainTickMultithreaded;

	@Override
	@Unique
	public boolean worldthreader$activeAtStart() {
		if (this.activeAtStart == null) {
			this.activeAtStart = worldthreader$getConfig().activeAtStart();
		}
		return this.activeAtStart;
	}

	@Override
	@Unique
	public no2.worldthreader.common.WorldThreaderConfig worldthreader$getConfig() {
		if (this.worldthreader$config == null) {
			this.worldthreader$config = no2.worldthreader.common.WorldThreaderConfig.load((MinecraftServer) (Object) this);
		}
		return this.worldthreader$config;
	}

	@Override
	@Unique
	public boolean worldthreader$isDebug() {
		WorldThreadingManager manager = this.worldThreadingManager;
		return manager != null ? manager.isDebug() : this.worldthreader$debug;
	}

	@Override
	@Unique
	public void worldthreader$setDebug(boolean debug) {
		worldthreader$setDebugLevel(no2.worldthreader.common.thread.DebugLevel.fromLegacyBoolean(debug));
	}

	@Override
	@Unique
	public no2.worldthreader.common.thread.DebugLevel worldthreader$getDebugLevel() {
		WorldThreadingManager manager = this.worldThreadingManager;
		return manager != null ? manager.debugLevel() : worldthreader$getConfig().debugLevel();
	}

	@Override
	@Unique
	public void worldthreader$setDebugLevel(no2.worldthreader.common.thread.DebugLevel level) {
		this.worldthreader$debug = level == no2.worldthreader.common.thread.DebugLevel.DETAIL;
		WorldThreadingManager manager = this.worldThreadingManager;
		if (manager != null) manager.setDebugLevel(level);
		worldthreader$getConfig().setDebugLevel(level);
		worldthreader$getConfig().save();
	}

	@Override
	@Unique
	public no2.worldthreader.common.WorldThreaderConfig worldthreader$reloadConfig() {
		this.worldthreader$config = no2.worldthreader.common.WorldThreaderConfig.read(
				no2.worldthreader.common.WorldThreaderConfig.configPath());
		this.worldthreader$debug = this.worldthreader$config.debug();
		no2.worldthreader.common.WorldThreaderConfig.syncManager((MinecraftServer) (Object) this);
		return this.worldthreader$config;
	}


    @Inject(method = "tickChildren(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"))
    public void worldthreader$statsMainTickStart(CallbackInfo ci) {
        this.worldthreader$mainTickStartedNanos = System.nanoTime();
        this.worldthreader$mainWaitingNanos = 0L;
        this.worldthreader$mainTickMultithreaded = false;
    }

    @Inject(method = "tickChildren(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"))
    public void worldthreader$statsMainTickEnd(CallbackInfo ci) {
        if (!this.worldthreader$mainTickMultithreaded) return;
        WorldThreadingManager manager = this.worldThreadingManager;
        if (manager == null) return;
        long totalNanos = Math.max(0L, System.nanoTime() - this.worldthreader$mainTickStartedNanos);
        long waitingNanos = Math.min(totalNanos, Math.max(0L, this.worldthreader$mainWaitingNanos));
        manager.recordMainTick(waitingNanos, totalNanos - waitingNanos);
    }

    @Unique
    private int worldthreader$mainBarrier(WorldThreadingManager manager, boolean startOfTick) {
        long start = System.nanoTime();
        int result = manager.tickBarrier(startOfTick);
        this.worldthreader$mainWaitingNanos += Math.max(0L, System.nanoTime() - start);
        return result;
    }

    @Inject(method = "tickServer(Ljava/util/function/BooleanSupplier;)V", at = @At("HEAD"), require = 1)
    public void worldthreader$mainThreadTickStart(CallbackInfo ci) {
        if (this.worldThreadingManager != null) this.worldThreadingManager.setMainThreadIdleOrPaused(false);
    }

    @Inject(method = "tickServer(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"), require = 1)
    public void worldthreader$mainThreadTickReturn(CallbackInfo ci) {
        if (this.worldThreadingManager != null) this.worldThreadingManager.setMainThreadIdleOrPaused(true);
    }

    @Override
    public void worldthreader$onLevelAddedOrRemoved() {
        if (this.worldThreadingManager != null) {
            if (this.worldthreader$isTickMultithreaded()) {
                throw new IllegalStateException("Level count modified during parallel level tick!");
            }
            this.worldThreadingManager.terminate();
            this.worldThreadingManager = null;
        }
    }

    @Unique
    private void replaceWorldThreadingManager() {
		if (this.worldThreadingManager != null) {
			this.worldThreadingManager.terminate();
			this.worldThreadingManager = null;
		}

		if (this.worldthreader$activeAtStart()) {
			this.worldThreadingManager = new WorldThreadingManager((MinecraftServer) (Object) this);
			this.worldthreader$debug = worldthreader$getConfig().debugLevel() == no2.worldthreader.common.thread.DebugLevel.DETAIL;
			no2.worldthreader.common.WorldThreaderConfig.syncManager((MinecraftServer) (Object) this);
		}
	}

	@Redirect(
			method = "tickChildren(Ljava/util/function/BooleanSupplier;)V",
			at = @At(value = "INVOKE", target = "Lnet/minecraft/server/MinecraftServer;getAllLevels()Ljava/lang/Iterable;"),
			require = 1, allow = 1
	)
	private Iterable<ServerLevel> multiThreadWorldLoop(MinecraftServer instance) {
		// `activeAtStart` is read once at start. No per-tick reconstruction
		// and no runtime termination because the live gamerule changed. `terminate`
		// stays for shutdown, crash, and level add/remove.
		if (!this.worldthreader$activeAtStart()) {
			return this.getAllLevels();
		}
		if (this.worldThreadingManager == null) {
			this.replaceWorldThreadingManager();
		}

		if (this.worldThreadingManager == null) {
			return this.getAllLevels();
		}

        this.worldThreadingManager.updateThreadsafePlayerInfos(this.getPlayerList().getPlayers());
        this.worldThreadingManager.updateThreadsafeUUIDInfos(this.getAllLevels());

		//Start of tick barrier
		this.worldThreadingManager.setMultiThreadedPhase(true);
		this.worldthreader$mainTickMultithreaded = true;
		try {
			worldthreader$mainBarrier(this.worldThreadingManager, true);

			//The world threads do work here in parallel
			// See Redirect target

			//End of tick barrier
			worldthreader$mainBarrier(this.worldThreadingManager, false);
			this.worldThreadingManager.throwCrashIfPresent();
		} finally {
			this.worldThreadingManager.setMultiThreadedPhase(false);
		}

		return Collections.emptyList();
	}

	@Override
	public boolean worldthreader$isTickMultithreaded() {
		return this.worldThreadingManager != null && this.worldThreadingManager.isMultiThreadedPhase();
	}

	/**
	 * Shutdown all world threads when the server stops.
	 * Prevent server hang when stopping the server.
	 */
	@Inject(method = "stopServer()V", at = @At("HEAD"))
	public void shutdownThreading(CallbackInfo ci) {
		if (this.worldThreadingManager != null) {
			this.worldThreadingManager.terminateForShutdown();
            // Wake workers blocked on server-owned chunk requests before joining them.
            for (ServerLevel level : this.getAllLevels()) {
                ((no2.worldthreader.common.mixin_support.interfaces.ShutdownChunkRequestsOwner) level.getChunkSource())
                        .worldthreader$cancelPendingChunkRequests();
            }
            if (this.worldThreadingManager.awaitStoppedWorldThreads(3000)) {
                try {
                    for (ServerLevel level : this.getAllLevels()) {
                        ((no2.worldthreader.common.mixin_support.interfaces.ServerWorldExtended) level)
                                .worldthreader$finishReceivingTeleportedEntities(entity -> {});
                    }
                } finally {
                    for (ServerLevel level : this.getAllLevels()) {
                        ((no2.worldthreader.common.mixin_support.interfaces.ServerWorldExtended) level)
                                .worldthreader$recoverFailedTeleports();
                    }
                }
            } else {
                throw new IllegalStateException("Worldthreader: dimension threads did not stop within 3000 ms; refusing unsafe server save");
            }
		}
	}

	@Inject(method = "stopServer()V", at = @At("RETURN"))
	private void worldthreader$closeChunkRequests(CallbackInfo ci) {
		for (ServerLevel level : this.getAllLevels()) {
			((no2.worldthreader.common.mixin_support.interfaces.ShutdownChunkRequestsOwner) level.getChunkSource()).worldthreader$closeChunkRequests();
		}
	}

	@Override
	public WorldThreadingManager worldthreader$getThreadingManager() {
		return this.worldThreadingManager;
	}

	@Override
	public boolean worldthreader$shouldKeepTickingThreaded() {
		// It is fine to do this as the main thread does not work on its tasks while the world threads are ticking
		return this.haveTime();
	}
}
