package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DimensionStats;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

class DimensionStatsBucketsTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void exclusiveWaitIsBucketed() {
        DimensionStats stats = new DimensionStats("minecraft:overworld", "t");
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(10), 0);      // <50ms
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(200), 0);     // <500ms
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(1500), 0);    // <2s
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(3000), 0);    // <5s
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(6000), 0);    // >=5s
        stats.recordTick(0, 0, TimeUnit.MILLISECONDS.toNanos(6000), 0);    // >=5s
        assertArrayEquals(new long[]{1, 1, 1, 1, 2}, stats.snapshot("WORLD_TICK", 0).exclusiveWaitBuckets());
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void computeExcludesBarrierAndExclusiveWaits() {
        assertEquals(400L, DimensionStats.computeNanos(1000L, 300L, 300L));
        assertEquals(0L, DimensionStats.computeNanos(1000L, 800L, 800L));
        assertEquals(1000L, DimensionStats.computeNanos(1000L, -5L, -5L));
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void resetClearsBuckets() {
        DimensionStats stats = new DimensionStats("minecraft:overworld", "t");
        stats.recordTick(0, 0, TimeUnit.SECONDS.toNanos(6), 0);
        stats.reset();
        assertArrayEquals(new long[]{0, 0, 0, 0, 0}, stats.snapshot("WORLD_TICK", 0).exclusiveWaitBuckets());
    }
}
