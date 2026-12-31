package no2.worldthreader.common.thread;

import java.util.ArrayList;
import java.util.List;

/** Chat/stall/debug rendering for already-captured snapshots; command-thread allocations OK. */
public final class DimensionStatsRenderer {

    public record MainSnapshot(RollingWindow.Snapshot waitingForWorldThreads, RollingWindow.Snapshot ownWork) {}

    private DimensionStatsRenderer() {}

    public static String render(List<DimensionStats.Snapshot> dimensions, MainSnapshot main, String dimensionFilter) {
        return render(dimensions, main, dimensionFilter, -1.0D);
    }

    public static String render(List<DimensionStats.Snapshot> dimensions, MainSnapshot main, String dimensionFilter, double coresBusy) {
        List<DimensionStats.Snapshot> shown = new ArrayList<>();
        for (DimensionStats.Snapshot s : dimensions) {
            if (dimensionFilter == null || dimensionFilter.equals(s.dimension())) shown.add(s);
        }
        if (shown.isEmpty()) {
            return dimensionFilter == null ? renderInactive() : "no stats for dimension " + dimensionFilter;
        }

        StringBuilder sb = new StringBuilder(512);
        sb.append("dimension | tick ms avg/max | wait ms avg | exclusive ms | idle %").append('\n');
        double sumComputeMean = 0.0D;
        double maxComputeMean = 0.0D;
        double sumBarrierMean = 0.0D;
        for (DimensionStats.Snapshot s : shown) {
            RollingWindow.Snapshot c = s.compute();
            RollingWindow.Snapshot b = s.barrierWait();
            RollingWindow.Snapshot e = s.exclusiveWait();
            double cMean = c.mean();
            double bMean = b.mean();
            double idle = cMean + bMean <= 0.0D ? 0.0D : (bMean * 100.0D / (cMean + bMean));
            sb.append(s.dimension()).append(" | ")
                    .append(fmt(ms(c.mean()))).append('/').append(fmt(ms(c.max()))).append(" | ")
                    .append(fmt(ms(b.mean()))).append(" | ").append(fmt(ms(e.mean()))).append(" | ").append(fmt(idle)).append('\n');
            // `share` + speedup derived from per-dimension means.
            sumComputeMean += cMean;
            if (cMean > maxComputeMean) maxComputeMean = cMean;
            sumBarrierMean += bMean;
        }
        double totalIdle = sumComputeMean + sumBarrierMean <= 0.0D ? 0.0D : sumBarrierMean * 100.0D / (sumComputeMean + sumBarrierMean);
        sb.append("total dimensions=").append(shown.size()).append("; coresBusy=")
                .append(coresBusy < 0.0D ? "n/a" : fmt(coresBusy))
                .append(" (avg cores, thread CPU time); idle%=").append(fmt(totalIdle));
        if (sumComputeMean > 0.0D) {
            // Print dimension shares only when caller rendered a full per-dim table? Filtered uses available shown only.
            sb.append("; share");
            for (DimensionStats.Snapshot s : shown) {
                sb.append(' ').append(s.dimension()).append('=').append(fmt(s.compute().mean() * 100.0D / sumComputeMean)).append('%');
            }
        }
        if (main != null && main.waitingForWorldThreads() != null) {
            sb.append('\n').append("main waitingAvgMs=").append(fmt(ms(main.waitingForWorldThreads().mean())))
                    .append("; mainOwnWorkAvgMs=").append(fmt(ms(main.ownWork().mean())))
                    .append("; mainSinceStartTicks=").append(main.waitingForWorldThreads().ticks());
        }
        // Since-start totals, still no allocation on tick.
        long totalTicks = 0; long totalCompute = 0; long totalBarrier = 0; long totalExclusiveWait = 0; long totalExclusiveHold = 0;
        for (DimensionStats.Snapshot s : shown) {
            totalTicks += s.totalTicks(); totalCompute += s.totalComputeNanos(); totalBarrier += s.totalBarrierWaitNanos();
            totalExclusiveWait += s.totalExclusiveWaitNanos(); totalExclusiveHold += s.totalExclusiveHoldNanos();
        }
        sb.append('\n').append("sinceStart ticks=").append(totalTicks)
                .append("; computeMs=").append(ms(totalCompute)).append("; barrierMs=").append(ms(totalBarrier))
                .append("; exclusiveWaitMs=").append(ms(totalExclusiveWait)).append("; exclusiveHoldMs=").append(ms(totalExclusiveHold));
        long[] buckets = new long[DimensionStats.WAIT_BUCKET_COUNT];
        for (DimensionStats.Snapshot s : shown) {
            long[] b = s.exclusiveWaitBuckets();
            if (b != null) {
                for (int i = 0; i < Math.min(b.length, buckets.length); i++) buckets[i] += b[i];
            }
        }
        sb.append('\n').append("exclusiveWaitBuckets <50ms=").append(buckets[0])
                .append(" <500ms=").append(buckets[1]).append(" <2s=").append(buckets[2])
                .append(" <5s=").append(buckets[3]).append(" >=5s=").append(buckets[4]);
        // Step-1 tick breakdown: averages over rolling ticks, never double-counted.
        {
            long ticks = 0; double tTot = 0, tCpu = 0, tBarrier = 0, tExcl = 0, tOther = 0;
            double[] pointAvg = new double[DimensionStats.BARRIER_POINT_COUNT];
            java.util.Map<String, Long> acq = new java.util.HashMap<>();
            for (DimensionStats.Snapshot s : shown) {
                long tk = Math.max(1L, s.total().ticks());
                ticks += tk;
                tTot += s.total().mean() * tk; tCpu += s.cpu().mean() * tk;
                tBarrier += s.barrierWait().mean() * tk; tExcl += s.exclusiveWait().mean() * tk;
                tOther += s.other().mean() * tk;
                if (s.barrierPoints() != null) for (int i = 0; i < Math.min(pointAvg.length, s.barrierPoints().length); i++) {
                    if (s.barrierPoints()[i] != null) pointAvg[i] += s.barrierPoints()[i].mean() * tk;
                }
                if (s.acquisitionsBySource() != null) s.acquisitionsBySource().forEach((k, v) -> acq.merge(k, v, Long::sum));
            }
            if (ticks > 0) {
                sb.append('\n').append("tickBreakdown totalMs=").append(fmt(ms((long)(tTot / ticks))))
                        .append(" cpuMs=").append(fmt(ms((long)(tCpu / ticks))))
                        .append(" barrierMs=").append(fmt(ms((long)(tBarrier / ticks))))
                        .append(" exclusiveMs=").append(fmt(ms((long)(tExcl / ticks))))
                        .append(" otherMs=").append(fmt(ms((long)(tOther / ticks))));
                for (int i = 0; i < pointAvg.length; i++) {
                    if (pointAvg[i] > 0) sb.append(" barrier").append(i).append("Ms=").append(fmt(ms((long)(pointAvg[i] / ticks))));
                }
                if (!acq.isEmpty()) {
                    sb.append('\n').append("acquisitionsPerTick");
                    StringBuilder out = sb;
                    long ticksFinal = ticks;
                    acq.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(5)
                            .forEach(e -> out.append(' ').append(e.getKey()).append('=').append(fmt((double) e.getValue() / (double) ticksFinal)));
                }
            }
        }
        // Rolling last ~1200 ticks (1 min) + since-start; `stats reset` clears both.
        return sb.toString();
    }

    public static String renderInactive() { return "threading inactive"; }

    private static double ms(long nanos) { return nanos / 1_000_000.0D; }
    private static String fmt(double value) { return String.format(java.util.Locale.ROOT, "%.3f", value); }
}
