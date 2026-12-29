package no2.worldthreader.common.mixin_support.interfaces;

import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.timers.TimerQueue;
import no2.worldthreader.common.WorldThreaderConfig;
import no2.worldthreader.common.thread.WorldThreadingManager;
import org.jetbrains.annotations.Nullable;
import org.spongepowered.asm.mixin.Unique;

public interface MinecraftServerExtended {
    @Unique
    void worldthreader$onLevelAddedOrRemoved();

    boolean worldthreader$isTickMultithreaded();

    /** Effective mode, read once at server start; runtime gamerule changes do not alter it. */
    boolean worldthreader$activeAtStart();

    /** Per-server debug flag; independent when threading is inactive. */
    boolean worldthreader$isDebug();
    void worldthreader$setDebug(boolean debug);

    /** Per-server persistent settings; loaded once. */
    WorldThreaderConfig worldthreader$getConfig();

    default no2.worldthreader.common.thread.DebugLevel worldthreader$getDebugLevel() { return worldthreader$getConfig().debugLevel(); }
    default void worldthreader$setDebugLevel(no2.worldthreader.common.thread.DebugLevel level) { worldthreader$setDebug(level == no2.worldthreader.common.thread.DebugLevel.DETAIL); }
    default WorldThreaderConfig worldthreader$reloadConfig() { return worldthreader$getConfig(); }

    @Nullable
    WorldThreadingManager worldthreader$getThreadingManager();

    boolean worldthreader$shouldKeepTickingThreaded();

    ServerLevel worldthreader$getLevelUnsynchronized(ResourceKey<Level> key);

    TimerQueue<MinecraftServer> worldthreader$getScheduledEventsUnsafe();
}
