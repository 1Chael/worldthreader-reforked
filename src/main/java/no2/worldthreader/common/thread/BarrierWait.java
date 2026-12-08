package no2.worldthreader.common.thread;

import java.util.concurrent.Phaser;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.BooleanSupplier;

/** Sliced bounded Phaser wait. No locks; idle/paused start-of-tick waits are not charged. */
public final class BarrierWait {
    public static final long SLICE_NANOS = 50_000_000L; // 50 ms polling slice; no per-tick allocation

    private BarrierWait() {}

    public static int awaitAdvanceInterruptibly(Phaser phaser, int phase, long timeoutNanos,
                                                 BooleanSupplier idleOrPaused, boolean skipWhileIdleOrPaused)
            throws InterruptedException, TimeoutException {
        long remainingNanos = Math.max(1L, timeoutNanos);
        while (true) {
            boolean idleAtStart = skipWhileIdleOrPaused && idleOrPaused.getAsBoolean();
            long sliceNanos = Math.min(SLICE_NANOS, idleAtStart ? SLICE_NANOS : remainingNanos);
            sliceNanos = Math.max(1L, sliceNanos);
            try {
                return phaser.awaitAdvanceInterruptibly(phase, sliceNanos, TimeUnit.NANOSECONDS);
            } catch (TimeoutException timeout) {
                boolean idleAtExpiry = skipWhileIdleOrPaused && idleOrPaused.getAsBoolean();
                if (idleAtExpiry) { remainingNanos = Math.max(1L, timeoutNanos); continue; }
                if (idleAtStart) continue; // no active bounded time elapsed inside a tick
                if (sliceNanos >= remainingNanos) throw timeout;
                remainingNanos -= sliceNanos;
                if (remainingNanos <= 0L) throw timeout;
            }
        }
    }
}
