package no2.worldthreader.thread;

import no2.worldthreader.common.thread.DimensionStats;
import no2.worldthreader.common.thread.RollingWindow;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.management.ManagementFactory;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class RollingWindowTest {

    @Test
    void rollingWindow_evicts_oldest_keeps_sinceStart_max_last() {
        RollingWindow w = new RollingWindow(4);
        w.add(1); w.add(2); w.add(3); w.add(4); w.add(5);
        RollingWindow.Snapshot s = w.snapshot();
        assertEquals(5, s.last());
        assertEquals(3, s.mean()); // rolling values 2,3,4,5
        assertEquals(5, s.max());
        assertEquals(15, s.total(), "since-start total");
        assertEquals(5, s.ticks());
        assertEquals(4, s.windowTicks());
        assertEquals(4, w.windowCapacity());
    }

    @Test
    void p95_fixedSizePercentile_andEwmaMath() {
        RollingWindow p = new RollingWindow(32);
        for (int i = 1; i <= 20; i++) p.add(i);
        assertEquals(19, p.snapshot().p95()); // ceil(20*.95)-1 == 18 zero-based

        RollingWindow e = new RollingWindow(4);
        e.add(100);
        assertEquals(100, e.snapshot().ewma());
        e.add(50);
        assertEquals(97, e.snapshot().ewma()); // alpha=.05
        assertEquals(75, e.snapshot().mean()); // last two values
    }

    @Test
    void reset_clearsRollingAndSinceStart_andDimensionStats() {
        RollingWindow w = new RollingWindow(4); w.add(3); w.reset();
        RollingWindow.Snapshot empty = w.snapshot();
        assertEquals(0, empty.ticks()); assertEquals(0, empty.total()); assertEquals(0, empty.max());
        DimensionStats d = new DimensionStats("minecraft:overworld", "thread");
        d.recordTick(1, 2, 3, 4); d.reset();
        DimensionStats.Snapshot snap = d.snapshot("NONE", 0);
        assertEquals(0, snap.totalTicks()); assertEquals(0, snap.totalComputeNanos()); assertEquals(0, snap.compute().ticks());
    }

    @Test
    void add_isAllocationFree() {
        com.sun.management.ThreadMXBean mx = (com.sun.management.ThreadMXBean) ManagementFactory.getThreadMXBean();
        RollingWindow w = new RollingWindow(1200);
        for (int i = 0; i < 1200; i++) w.add(i); // warm ring
        long threadId = Thread.currentThread().threadId();
        long before = mx.getThreadAllocatedBytes(threadId);
        for (int i = 0; i < 1200; i++) w.add(i + 1);
        long after = mx.getThreadAllocatedBytes(threadId);
        assertEquals(before, after, "RollingWindow.add must not allocate per tick");
    }
}
