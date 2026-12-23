package no2.worldthreader.common.thread;

/** Per-dimension / per-world-thread timing. Single writer; readers take inconsistent snapshots. */
public final class DimensionStats {

    public record Snapshot(
            String dimension, String threadName, String phase, long timeSinceLastProgressNanos,
            RollingWindow.Snapshot compute, RollingWindow.Snapshot barrierWait,
            RollingWindow.Snapshot exclusiveWait, RollingWindow.Snapshot exclusiveHold,
            long totalTicks, long totalComputeNanos, long totalBarrierWaitNanos,
            long totalExclusiveWaitNanos, long totalExclusiveHoldNanos,
            long[] exclusiveWaitBuckets) {}

    /** Buckets: [0]<50ms [1]<500ms [2]<2s [3]<5s [4]>=5s (exclusive wait per tick). */
    public static final int WAIT_BUCKET_COUNT = 5;

    private final String dimension;
    private final String threadName;
    private final RollingWindow compute = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow barrierWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveHold = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final long[] exclusiveWaitBuckets = new long[WAIT_BUCKET_COUNT];

    public DimensionStats(String dimension, String threadName) {
        this.dimension = dimension;
        this.threadName = threadName;
    }

    /** One completed tick; called only by owning world thread. No allocation. */
    public void recordTick(long computeNanos, long barrierWaitNanos, long exclusiveWaitNanos, long exclusiveHoldNanos) {
        this.compute.add(computeNanos);
        this.barrierWait.add(barrierWaitNanos);
        this.exclusiveWait.add(exclusiveWaitNanos);
        this.exclusiveHold.add(exclusiveHoldNanos);
        this.exclusiveWaitBuckets[bucketFor(exclusiveWaitNanos)]++;
    }

    public static int bucketFor(long exclusiveWaitNanos) {
        long ms = exclusiveWaitNanos / 1_000_000L;
        if (ms < 50L) return 0;
        if (ms < 500L) return 1;
        if (ms < 2_000L) return 2;
        if (ms < 5_000L) return 3;
        return 4;
    }

    /** Tick compute excludes barrier, exclusive-acquire and reacquire waits. Never negative. */
    public static long computeNanos(long totalNanos, long barrierWaitNanos, long exclusiveWaitNanos) {
        long total = Math.max(0L, totalNanos);
        long waits = Math.max(0L, barrierWaitNanos) + Math.max(0L, exclusiveWaitNanos);
        return Math.max(0L, total - waits);
    }

    public Snapshot snapshot(String phase, long timeSinceLastProgressNanos) {
        RollingWindow.Snapshot c = this.compute.snapshot();
        RollingWindow.Snapshot b = this.barrierWait.snapshot();
        RollingWindow.Snapshot w = this.exclusiveWait.snapshot();
        RollingWindow.Snapshot h = this.exclusiveHold.snapshot();
        return new Snapshot(this.dimension, this.threadName, phase, timeSinceLastProgressNanos, c, b, w, h,
                c.ticks(), c.total(), b.total(), w.total(), h.total(), this.exclusiveWaitBuckets.clone());
    }

    public void reset() {
        this.compute.reset(); this.barrierWait.reset(); this.exclusiveWait.reset(); this.exclusiveHold.reset();
        java.util.Arrays.fill(this.exclusiveWaitBuckets, 0L);
    }

    public String dimension() { return this.dimension; }
    public String threadName() { return this.threadName; }
}
