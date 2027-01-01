package no2.worldthreader.thread;

import no2.worldthreader.common.thread.HangDetector;
import no2.worldthreader.common.thread.StallWatchdog;
import no2.worldthreader.common.thread.WorldThreadProgress;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class HangDetectorTest {
    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void idlePausedStartOfTickWaitIsNotReportedAsNoProgress() {
        Thread worker = new Thread("idle-start-barrier");
        var progress = new WorldThreadProgress(worker);
        progress.touchBarrier("barrier-arrive", true);
        long now = progress.lastProgressNanos() + HangDetector.NO_PROGRESS_NANOS;
        var idle = new StallWatchdog.Snapshot(List.of(progress), null, null, null, List.of(), true);
        var active = new StallWatchdog.Snapshot(List.of(progress), null, null, null, List.of(), false);

        assertTrue(HangDetector.classify(idle, now, 0L, 0L).isEmpty());
        assertTrue(HangDetector.classify(active, now, 0L, 0L).stream()
                .anyMatch(line -> line.contains("no-progress") && line.contains("idle-start-barrier")));
    }

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void requester2sWhileOthersAtBarrier() {
        Thread a = new Thread("a"), b = new Thread("b");
        var pa = new WorldThreadProgress(a); pa.touch("exclusive-wait");
        var pb = new WorldThreadProgress(b); pb.touchBarrier("barrier-arrive", false);
        long now = System.nanoTime();
        var snap = new StallWatchdog.Snapshot(List.of(pa, pb), null, null,
                new StallWatchdog.ExclusiveState("b", 1, 0, 0), List.of(), false);
        // pa is fresh in real time, so classify must use supplied snapshot ages via reflection-free ages:
        var r = HangDetector.classify(snap, now, 2_500_000_000L, 0L);
        assertTrue(r.stream().anyMatch(s -> s.contains("requester-wait") && s.contains("a=25")), r.toString());
    }

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void jvmPauseOvershoot() {
        assertTrue(HangDetector.isJvmPause(1_000_000L, 6_000_000_000L, 1_000_000_000L));
        assertFalse(HangDetector.isJvmPause(1_000_000_000L, 2_050_000_000L, 1_000_000_000L));
    }

    @Test @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void ringKeepsLast512() {
        Thread t = new Thread("t");
        var p = new WorldThreadProgress(t);
        for (int i = 0; i < 600; i++) p.recordEvent("phase-" + i, "barrier", "source");
        var events = p.eventRingSnapshot();
        assertEquals(512, events.size());
        assertTrue(events.get(511).contains("phase-599"), events.get(511));
        assertTrue(events.get(0).contains("phase-88"), events.get(0));
    }
}
