package no2.worldthreader.common.thread;

/** Per-dimension / per-world-thread timing. Single writer; readers take inconsistent snapshots. */
public final class DimensionStats {

    public record Snapshot(
            String dimension, String threadName, String phase, long timeSinceLastProgressNanos,
            RollingWindow.Snapshot compute, RollingWindow.Snapshot barrierWait,
            RollingWindow.Snapshot exclusiveWait, RollingWindow.Snapshot exclusiveHold,
            long totalTicks, long totalComputeNanos, long totalBarrierWaitNanos,
            long totalExclusiveWaitNanos, long totalExclusiveHoldNanos,
            long[] exclusiveWaitBuckets,
            RollingWindow.Snapshot total, RollingWindow.Snapshot cpu, RollingWindow.Snapshot other,
            RollingWindow.Snapshot[] barrierPoints,
            java.util.Map<String, Long> acquisitionsBySource) {}

    /** In-tick barrier sync points tracked per tick (withinTickBarrier calls, in order). */
    public static final int BARRIER_POINT_COUNT = 8;

    /** Buckets: [0]<50ms [1]<500ms [2]<2s [3]<5s [4]>=5s (exclusive wait per tick). */
    public static final int WAIT_BUCKET_COUNT = 5;

    private final String dimension;
    private final String threadName;
    private final RollingWindow compute = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow barrierWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveHold = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow total = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow cpu = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow other = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow[] barrierPoints = new RollingWindow[BARRIER_POINT_COUNT];
    private final java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.LongAdder> acquisitionsBySource =
            new java.util.concurrent.ConcurrentHashMap<>();

    {
        for (int i = 0; i < BARRIER_POINT_COUNT; i++) barrierPoints[i] = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    }
    private final long[] exclusiveWaitBuckets = new long[WAIT_BUCKET_COUNT];

    public DimensionStats(String dimension, String threadName) {
        this.dimension = dimension;
        this.threadName = threadName;
    }

    /** other = total - cpu - barrier - exclusive, clamped at 0 (never double-counted, never negative). */
    public static long otherNanos(long totalNanos, long cpuNanos, long barrierNanos, long exclusiveNanos) {
        return Math.max(0L, totalNanos - cpuNanos - barrierNanos - exclusiveNanos);
    }

    /**
     * Detailed tick accounting (Step 1 measurement): total excludes start/end tick-barrier
     * idle waits; barrierPoints are the in-tick sync-point waits in call order.
     */
    public void recordTickDetailed(long totalNanos, long cpuNanos, long[] barrierPointNanos,
                                   long exclusiveWaitNanos, long exclusiveHoldNanos) {
        long barrier = 0L;
        for (int i = 0; i < BARRIER_POINT_COUNT; i++) {
            long v = barrierPointNanos != null && i < barrierPointNanos.length ? Math.max(0L, barrierPointNanos[i]) : 0L;
            this.barrierPoints[i].add(v);
            barrier += v;
        }
        long exclusive = Math.max(0L, exclusiveWaitNanos);
        this.compute.add(Math.max(0L, totalNanos - barrier - exclusive));
        this.barrierWait.add(barrier);
        this.exclusiveWait.add(exclusive);
        this.exclusiveHold.add(Math.max(0L, exclusiveHoldNanos));
        this.total.add(Math.max(0L, totalNanos));
        this.cpu.add(Math.max(0L, cpuNanos));
        this.other.add(otherNanos(totalNanos, cpuNanos, barrier, exclusive));
        this.exclusiveWaitBuckets[bucketFor(exclusive)]++;
    }

    /** One completed tick; called only by owning world thread. No allocation. */
    public void recordTick(long computeNanos, long barrierWaitNanos, long exclusiveWaitNanos, long exclusiveHoldNanos) {
        recordTickDetailed(Math.max(0L, computeNanos) + Math.max(0L, barrierWaitNanos) + Math.max(0L, exclusiveWaitNanos),
                Math.max(0L, computeNanos), new long[] {Math.max(0L, barrierWaitNanos)},
                exclusiveWaitNanos, exclusiveHoldNanos);
    }

    public void recordAcquisition(String source) {
        this.acquisitionsBySource.computeIfAbsent(source == null ? "unknown" : source,
                k -> new java.util.concurrent.atomic.LongAdder()).increment();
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
        RollingWindow.Snapshot[] points = new RollingWindow.Snapshot[BARRIER_POINT_COUNT];
        for (int i = 0; i < BARRIER_POINT_COUNT; i++) points[i] = this.barrierPoints[i].snapshot();
        java.util.Map<String, Long> acquisitions = new java.util.HashMap<>();
        this.acquisitionsBySource.forEach((k, v) -> acquisitions.put(k, v.sum()));
        return new Snapshot(this.dimension, this.threadName, phase, timeSinceLastProgressNanos, c, b, w, h,
                c.ticks(), c.total(), b.total(), w.total(), h.total(), this.exclusiveWaitBuckets.clone(),
                this.total.snapshot(), this.cpu.snapshot(), this.other.snapshot(), points, acquisitions);
    }

    public void reset() {
        this.compute.reset(); this.barrierWait.reset(); this.exclusiveWait.reset(); this.exclusiveHold.reset();
        this.total.reset(); this.cpu.reset(); this.other.reset();
        for (RollingWindow w : this.barrierPoints) w.reset();
        this.acquisitionsBySource.clear();
        java.util.Arrays.fill(this.exclusiveWaitBuckets, 0L);
    }

    public String dimension() { return this.dimension; }
    public String threadName() { return this.threadName; }
}
