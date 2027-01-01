package no2.worldthreader.common;

import net.minecraft.CrashReport;
import net.minecraft.CrashReportCategory;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.storage.PrimaryLevelData;
import no2.worldthreader.common.mixin_support.interfaces.ServerWorldExtended;
import no2.worldthreader.common.thread.ThreadHelper;
import no2.worldthreader.common.thread.ThreadLocals;
import no2.worldthreader.common.thread.ThreadOwnedObject;
import no2.worldthreader.common.thread.FaultInjection;
import no2.worldthreader.common.thread.WorldThreadingManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.function.BooleanSupplier;

public class ServerWorldTicking {

    public static boolean isMainWorld(ServerLevel world) {
        return world.getLevelData() instanceof PrimaryLevelData;
    }


    public static void runWorldThread(MinecraftServer server, WorldThreadingManager worldThreadingManager, ServerLevel serverWorld, ThreadOwnedObject[] threadOwnedObjects) {
        Thread currentThread = Thread.currentThread();
        ThreadLocals.WORLD_THREAD_MINECRAFT_SERVER_ACCESS.set(server);
        worldThreadingManager.worldthreader$markRunning(currentThread, serverWorld.dimension().identifier().toString());
        boolean continueMultithreading = true;
        try {
            while (continueMultithreading) {
                //Start of tick barrier
                FaultInjection.maybeThrow("before-first-barrier", serverWorld.dimension().identifier().toString());
                if (worldThreadingManager.tickBarrier(true) < 0) { // start-of-tick barrier
                    continueMultithreading = false;
                } else {
                    worldThreadingManager.statsBeginTick(currentThread); // total starts leaving start-of-tick barrier; no allocation
                    Thread mainThread = ((ThreadOwnedObject) serverWorld).worldthreader$getOwningThread();
                    ThreadHelper.swapOnMultithreadTickStart(mainThread, currentThread, threadOwnedObjects);
                    try {
                        tickThreaded(server, worldThreadingManager, serverWorld);
                    } finally {
                        // Ownership is restored even when a barrier/tick fails. A
                        // failed barrier force-terminates via handleCrash; ownership
                        // reacquire in `barrier` itself is `finally`.
                        try { ThreadHelper.swapOnMultithreadTickEnd(mainThread, currentThread, threadOwnedObjects); }
                        catch (Throwable ignored) {}
                    }
                    worldThreadingManager.statsEndTick(currentThread); // total ends at end of dimension tick
                    //End of tick barrier
                    if (worldThreadingManager.tickBarrier(false) < 0) {
                        continueMultithreading = false;
                    }
                    // Scratch-only liveness probe: keep this worker alive after its barrier
                    // arrival so the main server can still process a normal stop command.
                    FaultInjection.maybeHang("after-end-barrier", serverWorld.dimension().identifier().toString());
                }
            }
        } catch (Throwable t) {
            worldThreadingManager.worldthreader$markFailed(currentThread, t);
            try {
                CrashReport crashReport = CrashReport.forThrowable(t, "Worldthreader world thread failed");
                worldThreadingManager.handleCrash(crashReport);
            } catch (Throwable ignored) {}
        } finally {
            worldThreadingManager.worldthreader$markTerminated(currentThread);
            try { worldThreadingManager.releaseLevel(); } catch (Throwable ignored) {}
            ThreadLocals.WORLD_THREAD_MINECRAFT_SERVER_ACCESS.remove();
        }
    }

    private static final java.util.concurrent.atomic.AtomicBoolean WORLDTHREADER$externalSpawned =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static void worldthreader$maybeSpawnExternalExclusive(MinecraftServer server, WorldThreadingManager worldThreadingManager) {
        try {
            if (!no2.worldthreader.common.thread.FaultInjection.ENABLED) return;
            String phase = no2.worldthreader.common.thread.FaultInjection.PHASE;
            if (phase == null || !phase.startsWith("external-exclusive")) return;
            // called while world threads are inside a tick; print gating values
            boolean active = worldThreadingManager != null;
            boolean tickMulti = active && worldThreadingManager.isMultiThreadedPhase();
            int worldThreads = active ? worldThreadingManager.numberOfLevels() : -1;
            // not gating spawn on Fix A / isTickMultithreaded; just report
            if (!WORLDTHREADER$externalSpawned.compareAndSet(false, true)) return; // oneShot
            final String which = phase.substring("external-exclusive".length());
            no2.worldthreader.common.thread.FaultInjection.logFired(phase, "unknown");
            System.out.println("FAULT-INJECT external-exclusive active=" + active + " isTickMultithreaded=" + tickMulti
                    + " worldThreads=" + worldThreads + " target=" + (which.isEmpty() ? "getAllLevels" : which));
            final MinecraftServer srv = server;
            Thread t = new Thread(() -> {
                try {
                    if (which.equals("getFunctions")) { srv.getFunctions(); }
                    else if (which.equals("overworld")) { srv.overworld(); }
                    else { srv.getAllLevels(); }
                    System.out.println("FAULT-INJECT external-exclusive returned thread=DefaultDispatcher-test");
                    java.util.concurrent.locks.LockSupport.park(); // idle, no safe point (real hang shape)
                } catch (Throwable ignored) {}
            }, "DefaultDispatcher-test");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) { /* test-only; never affects production */ }
    }

    public static void tickThreaded(MinecraftServer server, WorldThreadingManager worldThreadingManager, ServerLevel serverLevel) {
        tickThreadedTimed(server, worldThreadingManager, serverLevel);
    }

    private static void tickThreadedTimed(MinecraftServer server, WorldThreadingManager worldThreadingManager, ServerLevel serverLevel) {
        // TEST-ONLY external-exclusive probe (FaultInjection; inert unless enabled + phase=external-exclusive*).
        // Version-independent: does NOT depend on any Fix A code. No production behavior when disabled.
        worldthreader$maybeSpawnExternalExclusive(server, worldThreadingManager);
        //TODO Issues mostly with Command Blocks: Level Properties, Level Info is not threadsafe.

        final BooleanSupplier shouldKeepTicking = worldThreadingManager::shouldKeepTickingThreaded;

        String crashReason = "Exception in server world thread";
        try {
            // [VanillaCopy] MinecraftServer#tickChildren
            ProfilerFiller profilerFiller = Profiler.get();
            profilerFiller.push(() -> serverLevel + " " + serverLevel.dimension().identifier());
            profilerFiller.push("tick");

            crashReason = "Exception ticking world";
            FaultInjection.maybeThrow("before-within-tick", serverLevel.dimension().identifier().toString());
            FaultInjection.maybeHang("inject-hang", serverLevel.dimension().identifier().toString());
            worldThreadingManager.withinTickBarrier();
            ((ServerWorldExtended) serverLevel).worldthreader$setTickPhase(WorldThreaderTickPhase.WORLD_TICK);
            worldThreadingManager.worldthreader$touch("WORLD_TICK");
            serverLevel.tick(shouldKeepTicking);

            crashReason = "Exception receiving entities from other worlds";
            FaultInjection.maybeThrow("between-within-tick-barriers", serverLevel.dimension().identifier().toString());
            worldThreadingManager.withinTickBarrier();
            ((ServerWorldExtended) serverLevel).worldthreader$setTickPhase(WorldThreaderTickPhase.RECEIVE_TELEPORTS);
            worldThreadingManager.worldthreader$touch("RECEIVE_TELEPORTS");
            Collection<Entity> tickOnceMore = finishTeleportsToWorld(serverLevel);

            crashReason = "Exception ticking entities after arrival from other worlds";
            worldThreadingManager.withinTickBarrier();
            ((ServerWorldExtended) serverLevel).worldthreader$setTickPhase(WorldThreaderTickPhase.TICK_AFTER_TELEPORT);
            worldThreadingManager.worldthreader$touch("TICK_AFTER_TELEPORT");
            for (Entity entity : tickOnceMore) {
                if (entity.level() instanceof ServerLevel entityLevel && entityLevel == serverLevel && entity.isAlive()) {
                    serverLevel.tickNonPassenger(entity);
                }
            }

            crashReason = "Exception restoring entities that could not be teleported to another world";
            worldThreadingManager.withinTickBarrier();
            ((ServerWorldExtended) serverLevel).worldthreader$setTickPhase(WorldThreaderTickPhase.RECOVER_FAILED_TELEPORTS);
            worldThreadingManager.worldthreader$touch("RECOVER_FAILED_TELEPORTS");
            recoverFailedTeleports(serverLevel);

            crashReason = "Exception in server world thread";
            //Additional barrier here fixes the issue where one thread taking exclusive ownership during recoverFailedTeleports causes other threads crash due to ownership not being handed back before trying to give ownership to the main thread
            worldThreadingManager.withinTickBarrier();
            ((ServerWorldExtended) serverLevel).worldthreader$setTickPhase(WorldThreaderTickPhase.NONE);
            worldThreadingManager.worldthreader$touch("NONE");

            profilerFiller.pop();
            profilerFiller.pop();
        } catch (Throwable throwable) {
            delegateCrash(throwable, crashReason, serverLevel, worldThreadingManager);
        } finally {
            // Nothing may escape before the caller runs its barrier/final cleanup.
            worldThreadingManager.worldthreader$touch("TICK_THREADED_RETURN");
        }
    }

    private static void delegateCrash(Throwable throwable, String title, ServerLevel serverLevel, WorldThreadingManager worldThreadingManager) {
        String serverLevelOwner = ((ThreadOwnedObject) serverLevel).worldthreader$getOwningThread().getName();
        String chunkCacheOwner = ((ThreadOwnedObject) serverLevel.getChunkSource()).worldthreader$getOwningThread().getName();
        worldThreadingManager.tryGiveAwayExclusiveWorldAccess();

        CrashReport crashReport = CrashReport.forThrowable(throwable, title);
        serverLevel.fillReportDetails(crashReport);
        CrashReportCategory worldthreaderCrashInfo = crashReport.addCategory("WorldThreader");
        worldthreaderCrashInfo.setDetail("Crashing thread", Thread.currentThread().getName());
        worldthreaderCrashInfo.setDetail("Level owner", serverLevelOwner);
        worldthreaderCrashInfo.setDetail("ChunkCache owner", chunkCacheOwner);
        worldThreadingManager.handleCrash(crashReport);
    }

    /**
     * Place teleported entities in the level.
     * Returns a collection of entities that should be ticked again before the end of the tick. See {@link no2.worldthreader.init.ModGameRules#TELEPORTED_ENTITY_ADDITIONAL_TICK}
     */
    public static Collection<Entity> finishTeleportsToWorld(ServerLevel world) {
        ArrayList<Entity> entities = new ArrayList<>();
        ((ServerWorldExtended) world).worldthreader$finishReceivingTeleportedEntities(entities::add);
        return entities;
    }

    public static void recoverFailedTeleports(ServerLevel world) {
        ((ServerWorldExtended) world).worldthreader$recoverFailedTeleports();
    }
}
