package no2.worldthreader.common.thread;

/**
 * Per-world-thread progress, published for the stall watchdog. No locks; no allocation on the hot
 * path. `lastProgressNanos` and `phase` are `volatile`. The watchdog only reads; it never mutates
 * game state, never interrupts, and never calls into vanilla.
 */
public final class WorldThreadProgress {

    private final Thread thread;
    private volatile long lastProgressNanos = System.nanoTime();
    private volatile String phase = "INIT";

    public WorldThreadProgress(Thread thread) {
        this.thread = thread;
    }

    public Thread thread() {
        return this.thread;
    }

    public void touch(String phase) {
        this.phase = phase;
        this.lastProgressNanos = System.nanoTime();
    }

    public long lastProgressNanos() {
        return this.lastProgressNanos;
    }

    public String phase() {
        return this.phase;
    }

}
