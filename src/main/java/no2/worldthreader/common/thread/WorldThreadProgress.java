package no2.worldthreader.common.thread;

/**
 * Per-world-thread progress, published for the stall watchdog. No locks; no allocation on the hot
 * path. `lastProgressNanos` and `phase` are `volatile`. The watchdog only reads; it never mutates
 * game state, never interrupts, and never calls into vanilla.
 */
public final class WorldThreadProgress {

    public static final int RING_CAPACITY = 512;

    private final Thread thread;
    private volatile long lastProgressNanos = System.nanoTime();
    private volatile String phase = "INIT";
    private volatile boolean startOfTickBarrier;
    // Preallocated in-memory event ring; written only into incidents, never to disk per event.
    private final long[] ringNanos = new long[RING_CAPACITY];
    private final String[] ringPhase = new String[RING_CAPACITY];
    private final String[] ringBarrier = new String[RING_CAPACITY];
    private final String[] ringSource = new String[RING_CAPACITY];
    private volatile int ringNext;
    private volatile int ringCount;

    public WorldThreadProgress(Thread thread) {
        this.thread = thread;
    }

    public Thread thread() {
        return this.thread;
    }

    public void recordEvent(String phase, String barrier, String source) {
        recordEvent(System.nanoTime(), phase, barrier, source);
    }

    public void recordEvent(long nowNanos, String phase, String barrier, String source) {
        int idx = this.ringNext;
        this.ringNanos[idx] = nowNanos;
        this.ringPhase[idx] = phase;
        this.ringBarrier[idx] = barrier;
        this.ringSource[idx] = source;
        this.ringNext = (idx + 1) % RING_CAPACITY;
        if (this.ringCount < RING_CAPACITY) this.ringCount++;
    }

    public java.util.List<String> eventRingSnapshot() {
        int count = this.ringCount;
        java.util.List<String> out = new java.util.ArrayList<>(count);
        int start = count < RING_CAPACITY ? 0 : this.ringNext;
        for (int i = 0; i < count; i++) {
            int idx = (start + i) % RING_CAPACITY;
            out.add(this.ringNanos[idx] + " phase=" + this.ringPhase[idx]
                    + " barrier=" + this.ringBarrier[idx] + " source=" + this.ringSource[idx]);
        }
        return out;
    }

    public void touch(String phase) {
        long now = System.nanoTime();
        this.phase = phase;
        this.startOfTickBarrier = false;
        this.lastProgressNanos = now;
        recordEvent(now, phase, "", phase);
    }

    public void touchBarrier(String phase, boolean startOfTick) {
        long now = System.nanoTime();
        this.phase = phase;
        this.lastProgressNanos = now;
        recordEvent(now, phase, startOfTick ? "tick" : "withinTick", phase);
        this.startOfTickBarrier = startOfTick;
    }

    public long lastProgressNanos() {
        return this.lastProgressNanos;
    }

    public String phase() {
        return this.phase;
    }

    public boolean atStartOfTickBarrier() { return this.startOfTickBarrier; }

}
