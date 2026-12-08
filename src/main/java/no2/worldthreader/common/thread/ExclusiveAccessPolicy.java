package no2.worldthreader.common.thread;

/**
 * Pure participant policy for exclusive world access. No Minecraft types.
 *
 * <p>A <b>participant</b> is a Worldthreader world thread or the main server thread
 * ({@code MinecraftServer}, i.e. the thread that passes through {@code tickBarrier} which gives
 * access away). Only participants can be granted exclusive world access and reach a release
 * (safe-point / barrier / scoreboard release) point. Any other thread (Kotlin
 * {@code DefaultDispatcher-*}, other mod pools, C2ME/worker threads) can never reach a release
 * point, so acquiring exclusive access would leak a lease and strand everyone.
 */
public final class ExclusiveAccessPolicy {

    private ExclusiveAccessPolicy() {
    }

    /** Participant = world thread OR main server thread. */
    public static boolean isParticipant(boolean isWorldThread, boolean isMainServerThread) {
        return isWorldThread || isMainServerThread;
    }
}
