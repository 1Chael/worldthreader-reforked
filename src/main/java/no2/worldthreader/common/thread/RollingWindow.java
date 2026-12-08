package no2.worldthreader.common.thread;

import java.util.Arrays;

/**
 * Single-writer fixed-size rolling numeric window. No per-tick allocation.
 * {@link #snapshot()} allocates only when a command/report reads it and accepts slight
 * inconsistency while a world thread writes. Window mean + rolling max + p95 + EWMA;
 * since-start total + ticks. Nanoseconds are converted only at rendering.
 */
public final class RollingWindow {

    public static final int DEFAULT_CAPACITY = 1200;
    private static final double EWMA_ALPHA = 0.05D;

    public record Snapshot(long last, long mean, long max, long p95, long ewma, long total, long ticks,
                           long windowTicks, long windowMean, long windowMax) {}

    private final long[] ring;
    private int count;
    private int cursor;
    private long windowSum;
    private long last;
    private long total;
    private long ticks;
    private double ewma;
    private boolean ewmaInitialized;

    public RollingWindow() { this(DEFAULT_CAPACITY); }

    public RollingWindow(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity");
        this.ring = new long[capacity];
    }

    /** Called only by this window's single writer. */
    public void add(long value) {
        long safe = Math.max(0L, value);
        if (this.count < this.ring.length) {
            this.ring[this.cursor] = safe;
            this.cursor = (this.cursor + 1) % this.ring.length;
            this.count++;
            this.windowSum += safe;
        } else {
            long evicted = this.ring[this.cursor];
            this.ring[this.cursor] = safe;
            this.cursor = (this.cursor + 1) % this.ring.length;
            this.windowSum += safe - evicted;
        }
        this.last = safe;
        this.total += safe;
        this.ticks++;
        if (this.ewmaInitialized) this.ewma = EWMA_ALPHA * safe + (1.0D - EWMA_ALPHA) * this.ewma;
        else { this.ewma = safe; this.ewmaInitialized = true; }
    }

    public Snapshot snapshot() {
        int n = this.count;
        if (n == 0) return new Snapshot(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
        long[] copy = new long[n];
        // Fill in chronological order not required for max/p95.
        int start = this.count < this.ring.length ? 0 : this.cursor;
        for (int i = 0; i < n; i++) copy[i] = this.ring[(start + i) % this.ring.length];
        Arrays.sort(copy);
        long rollingMax = 0;
        for (long v : copy) { if (v > rollingMax) rollingMax = v; }
        long p95 = copy[Math.min(n - 1, (int) Math.ceil(n * 0.95D) - 1)];
        long mean = this.windowSum / n;
        long max = rollingMax;
        long ewmaLong = (long) this.ewma;
        return new Snapshot(this.last, mean, max, p95, ewmaLong, this.total, this.ticks, n, mean, max);
    }

    public void reset() {
        Arrays.fill(this.ring, 0L);
        this.count = 0; this.cursor = 0; this.windowSum = 0; this.last = 0;
        this.total = 0; this.ticks = 0; this.ewma = 0; this.ewmaInitialized = false;
    }

    public int windowCapacity() { return this.ring.length; }
}
