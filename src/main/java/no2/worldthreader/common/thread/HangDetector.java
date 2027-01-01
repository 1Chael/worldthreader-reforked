package no2.worldthreader.common.thread;

import java.util.ArrayList;
import java.util.List;

/** Pure classification over watchdog snapshots. Report-only. */
public final class HangDetector {
    public static final long REQUESTER_WAIT_NANOS = 2_000_000_000L;
    public static final long NO_PROGRESS_NANOS = 5_000_000_000L;

    private HangDetector() {}

    public static boolean isJvmPause(long previousScanEndNanos, long nowNanos, long pollIntervalNanos) {
        if (previousScanEndNanos <= 0) return false;
        long gap = nowNanos - previousScanEndNanos;
        // Expected gap is roughly one poll interval. A much larger gap after the fact
        // means the watchdog thread itself was paused (GC/safepoint/host), not a deadlock.
        return gap > Math.max(pollIntervalNanos * 3L, pollIntervalNanos + 2_000_000_000L);
    }

    public static List<String> classify(StallWatchdog.Snapshot snapshot, long nowNanos,
                                        long requesterWaitNanos, long unused) {
        List<String> out = new ArrayList<>();
        if (snapshot == null || snapshot.threads() == null) return out;
        for (WorldThreadProgress p : snapshot.threads()) {
            long elapsed = nowNanos - p.lastProgressNanos();
            boolean pausedIdleStartOfTick = snapshot.mainThreadIdleOrPaused() && p.atStartOfTickBarrier()
                    && "barrier-arrive".equals(p.phase());
            if (elapsed >= NO_PROGRESS_NANOS && p.thread().getState() != Thread.State.TERMINATED
                    && !pausedIdleStartOfTick) {
                out.add("no-progress thread=" + p.thread().getName() + " elapsedDs=" + (elapsed / 100_000_000L)
                        + " phase=" + p.phase());
            }
        }
        if (requesterWaitNanos >= REQUESTER_WAIT_NANOS && snapshot.exclusive() != null
                && snapshot.exclusive().threadsRequesting() > 0) {
            for (WorldThreadProgress p : snapshot.threads()) {
                if (p.phase() != null && p.phase().contains("barrier")) continue;
                boolean othersAtBarrier = true;
                int others = 0;
                for (WorldThreadProgress q : snapshot.threads()) {
                    if (q == p) continue;
                    others++;
                    if (q.phase() == null || !q.phase().contains("barrier")) { othersAtBarrier = false; break; }
                }
                if (others > 0 && othersAtBarrier) {
                    long waitDs = requesterWaitNanos / 100_000_000L;
                    out.add("requester-wait thread=" + p.thread().getName()
                            + " waitDs=" + waitDs + " " + p.thread().getName() + "=" + waitDs
                            + " othersAtBarrier=" + others + " phase=" + p.phase());
                }
            }
        }
        return out;
    }
}
