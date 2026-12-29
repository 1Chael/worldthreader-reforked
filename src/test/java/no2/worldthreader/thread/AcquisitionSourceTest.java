package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import no2.worldthreader.common.thread.StallWatchdog;
import no2.worldthreader.common.thread.WorldThreadProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class AcquisitionSourceTest {

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void acquisitionStoresCheapSourceNameOnly() throws Exception {
        ExclusiveAccess access = new ExclusiveAccess(() -> 1,
                t -> t.getName().equals("worldthreader_world"), t -> true,
                new ExclusiveAccess.Ownership() {
                    @Override public void setOwner(Thread o) {}
                    @Override public void resetOwnership() {}
                    @Override public void onTimeout(String m) { throw new RuntimeException(m); }
                });
        access.setTimeoutNanos(TimeUnit.SECONDS.toNanos(2));
        Thread world = new Thread(() -> {
            access.releaseLevel();
            access.waitForExclusiveWorldAccess(false);
            assertNotNull(access.acquisitionSource());
            assertTrue(access.acquisitionSource().contains("AcquisitionSourceTest"), access.acquisitionSource());
            access.tryGiveAwayExclusiveWorldAccess();
            assertNull(access.acquisitionSource());
        }, "worldthreader_world");
        world.setDaemon(true);
        world.start();
        world.join(3000);
        assertFalse(world.isAlive(), "world thread stuck");
        for (Field f : ExclusiveAccess.class.getDeclaredFields()) {
            assertNotEquals(StackTraceElement[].class, f.getType(), "must not retain acquisition stack: " + f);
        }
    }

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void stallReportLabelsCurrentStack() {
        Thread t = Thread.currentThread();
        var p = new WorldThreadProgress(t);
        // Backdate progress by not touching: lastProgress is construction time; threshold 1ns forces stall.
        var snap = new StallWatchdog.Snapshot(List.of(p), null, null,
                new StallWatchdog.ExclusiveState(t.getName(), 0, 0, 0, false, "source=example.Source.method"),
                List.of(), false);
        var wd = new StallWatchdog(() -> snap, r -> {}, 1L, 1000L);
        String report = wd.scanOnce();
        assertNotNull(report);
        assertTrue(report.contains("current stack"), report);
        assertFalse(report.contains("acquisition stack"), report);
    }
}
