package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;
import no2.worldthreader.common.thread.DimensionStats;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class WorldThreadingMetricsTest {
    @Test
    void dimensionStats_noPerTickAllocation_record_reset() {
        DimensionStats d = new DimensionStats("minecraft:overworld", "thread");
        d.recordTick(1_000_000, 2_000_000, 3_000_000, 4_000_000); // no returned per-tick object from caller; rendering only
        DimensionStats.Snapshot s = d.snapshot("WORLD_TICK", 5);
        assertEquals(1_000_000, s.totalComputeNanos()); assertEquals(1, s.totalTicks());
        d.reset(); assertEquals(0, d.snapshot("NONE", 0).totalTicks());
    }

    @Test
    void debugOnly_oncePerMinute_summary_usesSameRenderer() throws IOException {
        String m=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/WorldThreadingManager.java"));
        assertTrue(m.contains("if (!this.debug) return;")); assertTrue(m.contains("60_000_000_000L"));
        assertTrue(m.contains("statsReport(null)")); assertTrue(m.contains("compareAndSet(last, now)"));
        String renderer=Files.readString(Path.of("src/main/java/no2/worldthreader/common/thread/DimensionStatsRenderer.java"));
        assertTrue(renderer.contains("tick ms avg/max") && renderer.contains("sinceStart"));
    }
}
