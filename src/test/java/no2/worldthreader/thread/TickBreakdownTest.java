package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DimensionStats;
import no2.worldthreader.common.thread.DimensionStatsRenderer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class TickBreakdownTest {

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void detailedTickBreakdownNeverNegativeOther() {
        DimensionStats d = new DimensionStats("minecraft:overworld", "t");
        // total 100ms: cpu 40, barrier points 10+5, exclusive 20, other = 25
        d.recordTickDetailed(100_000_000L, 40_000_000L, new long[] {10_000_000L, 5_000_000L},
                20_000_000L, 3_000_000L);
        // cpu over-counts (GC/accounting): other clamps to 0, never negative
        d.recordTickDetailed(10_000_000L, 50_000_000L, new long[] {10_000_000L},
                10_000_000L, 0L);
        var snap = d.snapshot("TICK", 0);
        assertEquals(55_000_000L, snap.total().mean());
        assertEquals(45_000_000L, snap.cpu().mean());
        assertEquals(12_500_000L, snap.other().mean()); // (25ms + 0) / 2
        assertEquals(10_000_000L, snap.barrierPoints()[0].mean());
        assertEquals(2_500_000L, snap.barrierPoints()[1].mean());
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void rendererShowsBreakdownAndAcquisitionsPerTickBySource() {
        DimensionStats d = new DimensionStats("minecraft:overworld", "t");
        d.recordTickDetailed(100_000_000L, 40_000_000L, new long[] {10_000_000L, 5_000_000L},
                20_000_000L, 3_000_000L);
        d.recordAcquisition("example.Getter.method");
        d.recordAcquisition("example.Getter.method");
        d.recordAcquisition("example.Other.method");
        String out = DimensionStatsRenderer.render(List.of(d.snapshot("TICK", 0)), null, null, -1.0D);
        assertTrue(out.contains("tickBreakdown totalMs=100.000 cpuMs=40.000 barrierMs=15.000 exclusiveMs=20.000 otherMs=25.000"), out);
        assertTrue(out.contains("barrier0Ms=10.000"), out);
        assertTrue(out.contains("barrier1Ms=5.000"), out);
        assertTrue(out.contains("acquisitionsPerTick example.Getter.method=2.000"), out);
        assertTrue(out.contains("example.Other.method=1.000"), out);
    }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void oldRecordTickStillWorksWithDerivedBreakdown() {
        DimensionStats d = new DimensionStats("minecraft:overworld", "t");
        d.recordTick(30_000_000L, 10_000_000L, 5_000_000L, 6_000_000L);
        var snap = d.snapshot("TICK", 0);
        assertEquals(45_000_000L, snap.total().mean());
        assertEquals(30_000_000L, snap.cpu().mean());
        assertEquals(0L, snap.other().mean());
        assertEquals(Map.of(), snap.acquisitionsBySource());
    }
}
