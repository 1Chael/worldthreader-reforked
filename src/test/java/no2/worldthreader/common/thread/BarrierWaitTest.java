package no2.worldthreader.common.thread;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(5)
class BarrierWaitTest {
    @Test
    void pausedMainThreadParkedLongerThanBoundedWaitDoesNotTimeOut() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Phaser phaser = new Phaser(2);
        int phase = phaser.getPhase();
        phaser.arrive(); // one world thread; main has not arrived
        AtomicBoolean idleOrPaused = new AtomicBoolean(true);
        Future<Integer> waiting = executor.submit(() -> BarrierWait.awaitAdvanceInterruptibly(
                phaser, phase, TimeUnit.MILLISECONDS.toNanos(50), idleOrPaused::get, true));
        try {
            Thread.sleep(150); // hard test itself is @Timeout; wait exceeds bounded wait
            assertFalse(waiting.isDone(), "paused idle main must not trigger bounded timeout");
            phaser.arrive(); // connection / tick command wakes + main arrives
            assertEquals(phase + 1, waiting.get(1, TimeUnit.SECONDS));
        } finally {
            phaser.forceTermination();
            waiting.cancel(true);
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    @Test
    void mainThreadStuckInsideTickStillTimesOut() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        Phaser phaser = new Phaser(2);
        int phase = phaser.getPhase();
        phaser.arrive();
        AtomicBoolean idleOrPaused = new AtomicBoolean(false); // main inside tick, should have arrived
        Future<Integer> waiting = executor.submit(() -> BarrierWait.awaitAdvanceInterruptibly(
                phaser, phase, TimeUnit.MILLISECONDS.toNanos(50), idleOrPaused::get, true));
        try {
            Exception failure = assertThrows(java.util.concurrent.ExecutionException.class,
                    () -> waiting.get(1, TimeUnit.SECONDS));
            assertInstanceOf(TimeoutException.class, failure.getCause());
        } finally {
            phaser.forceTermination(); waiting.cancel(true); executor.shutdownNow();
            assertTrue(executor.awaitTermination(1, TimeUnit.SECONDS));
        }
    }

    @Test
    void idleMainDoesNotSkipEndOfTickBarrier() throws Exception {
        Phaser phaser = new Phaser(2); int phase = phaser.getPhase(); phaser.arrive();
        assertThrows(TimeoutException.class, () -> BarrierWait.awaitAdvanceInterruptibly(
                phaser, phase, TimeUnit.MILLISECONDS.toNanos(50), () -> true, false));
        phaser.forceTermination();
    }

    @Test
    void watchdogSkipsOnlyPausedIdleStartOfTickBarrier() throws Exception {
        WorldThreadProgress progress = new WorldThreadProgress(Thread.currentThread());
        progress.touchBarrier("barrier-arrive", true); Thread.sleep(5);
        checkWatchdog(progress, true, true, false);   // paused + start + idle: skip
        checkWatchdog(progress, true, false, true);   // paused + start + inside: report
        checkWatchdog(progress, false, true, true);   // end + paused + idle: report
    }

    private static void checkWatchdog(WorldThreadProgress progress, boolean atStart, boolean idle, boolean expectReport) {
        progress.touchBarrier("barrier-arrive", atStart); progress.touch("barrier-arrive"); // reset age without changing kind
        // reset kind because touch clears it in intended implementation
        progress.touchBarrier("barrier-arrive", atStart);
        try { Thread.sleep(5); } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new RuntimeException(e); }
        StallWatchdog.BarrierState barrier = new StallWatchdog.BarrierState("tickBarrier", 0, 4, 3, 1, false);
        StallWatchdog.Snapshot snapshot = new StallWatchdog.Snapshot(
                java.util.List.of(progress), barrier, barrier, null, java.util.List.of(), idle);
        AtomicReference<String> report = new AtomicReference<>();
        StallWatchdog watchdog = new StallWatchdog(() -> snapshot, report::set, 1, 1000);
        String result = watchdog.scanOnce();
        assertEquals(expectReport, result != null, "watchdog result");
        assertEquals(expectReport, report.get() != null, "report sink");
    }
}
