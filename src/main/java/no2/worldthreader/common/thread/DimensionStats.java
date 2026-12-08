package no2.worldthreader.common.thread;

/** Per-dimension / per-world-thread timing. Single writer; readers take inconsistent snapshots. */
public final class DimensionStats {

    public record Snapshot(
            String dimension, String threadName, String phase, long timeSinceLastProgressNanos,
            RollingWindow.Snapshot compute, RollingWindow.Snapshot barrierWait,
            RollingWindow.Snapshot exclusiveWait, RollingWindow.Snapshot exclusiveHold,
            long totalTicks, long totalComputeNanos, long totalBarrierWaitNanos,
            long totalExclusiveWaitNanos, long totalExclusiveHoldNanos) {}

    private final String dimension;
    private final String threadName;
    private final RollingWindow compute = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow barrierWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveWait = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);
    private final RollingWindow exclusiveHold = new RollingWindow(RollingWindow.DEFAULT_CAPACITY);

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
    }

    public Snapshot snapshot(String phase, long timeSinceLastProgressNanos) {
        RollingWindow.Snapshot c = this.compute.snapshot();
        RollingWindow.Snapshot b = this.barrierWait.snapshot();
        RollingWindow.Snapshot w = this.exclusiveWait.snapshot();
        RollingWindow.Snapshot h = this.exclusiveHold.snapshot();
        return new Snapshot(this.dimension, this.threadName, phase, timeSinceLastProgressNanos, c, b, w, h,
                c.ticks(), c.total(), b.total(), w.total(), h.total());
    }

    public void reset() {
        this.compute.reset(); this.barrierWait.reset(); this.exclusiveWait.reset(); this.exclusiveHold.reset();
    }

    public String dimension() { return this.dimension; }
    public String threadName() { return this.threadName; }
}
