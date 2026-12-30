package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DimensionStats;
import no2.worldthreader.common.thread.DimensionStatsRenderer;
import no2.worldthreader.common.thread.RollingWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class DimensionStatsRendererTest {

    @Test
    void rendersCompactTableTotals_imbalance_idle_exclusive_main_andSinceStart() {
        DimensionStats a = new DimensionStats("minecraft:overworld", "a");
        DimensionStats b = new DimensionStats("minecraft:the_nether", "b");
        a.recordTick(30_000_000, 10_000_000, 5_000_000, 6_000_000);
        b.recordTick(10_000_000, 10_000_000, 1_000_000, 2_000_000);
        List<DimensionStats.Snapshot> snaps = List.of(a.snapshot("WORLD_TICK", 0), b.snapshot("WORLD_TICK", 0));

        RollingWindow waiting = new RollingWindow(); waiting.add(5_000_000);
        RollingWindow own = new RollingWindow(); own.add(45_000_000);
        String output = DimensionStatsRenderer.render(snaps,
                new DimensionStatsRenderer.MainSnapshot(waiting.snapshot(), own.snapshot()), null, 1.5D);

        assertTrue(output.contains("dimension | tick ms avg/max | wait ms avg | exclusive ms | idle %"), output);
        assertTrue(output.contains("minecraft:overworld | 30.000/30.000 | 10.000 | 5.000"), output);
        assertTrue(output.contains("minecraft:the_nether | 10.000/10.000 | 10.000 | 1.000"), output);
        assertTrue(output.contains("coresBusy=1.500"), output);
        assertFalse(output.contains("speedupEstimate"), output);
        assertTrue(output.contains("share minecraft:overworld=75.000% minecraft:the_nether=25.000%"), output);
        assertTrue(output.contains("minecraft:overworld=75.000%"), output); // share output key
        assertTrue(output.contains("main waitingAvgMs=5.000"), output);
        assertTrue(output.contains("mainOwnWorkAvgMs=45.000"), output);
        assertTrue(output.contains("sinceStart"), output);
    }

    @Test
    void dimensionFilter_selectsOne_orReportsMissing() {
        DimensionStats a = new DimensionStats("minecraft:overworld", "a"); a.recordTick(1, 1, 1, 1);
        DimensionStats b = new DimensionStats("minecraft:the_nether", "b"); b.recordTick(1, 1, 1, 1);
        String only = DimensionStatsRenderer.render(List.of(a.snapshot("X", 0), b.snapshot("X", 0)), null, "minecraft:overworld");
        assertTrue(only.contains("minecraft:overworld"));
        assertFalse(only.contains("minecraft:the_nether"));
        assertTrue(DimensionStatsRenderer.render(List.of(), null, "minecraft:overworld").contains("no stats"));
    }
}
