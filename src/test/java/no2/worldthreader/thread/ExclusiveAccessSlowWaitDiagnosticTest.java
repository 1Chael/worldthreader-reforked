package no2.worldthreader.common.thread;

import no2.worldthreader.common.thread.ExclusiveAccess;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

class ExclusiveAccessSlowWaitDiagnosticTest {

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void constructedStuckWaitEmitsExactlyOneLineWithRequiredFields() throws Exception {
        List<String> lines = new CopyOnWriteArrayList<>();
        ExclusiveAccess.Ownership ownership = new ExclusiveAccess.Ownership() {
            @Override public void setOwner(Thread owner) {}
            @Override public void resetOwnership() {}
            @Override public void onTimeout(String message) { throw new RuntimeException("test timeout"); }
        };

        ExclusiveAccess access = new ExclusiveAccess(
                () -> 4,
                t -> true,
                t -> true,
                ownership,
                lines::add);
        access.setTimeoutNanos(TimeUnit.SECONDS.toNanos(30));

        Semaphore yielding = semaphore(access, "yieldingLevels");
        Semaphore reacquire = semaphore(access, "reacquireLevels");
        CountDownLatch acquired = new CountDownLatch(1);
        AtomicReference<Throwable> requesterFailure = new AtomicReference<>();

        Thread requester = new Thread(() -> {
            try {
                access.waitForExclusiveWorldAccess(false);
                acquired.countDown();
            } catch (Throwable t) {
                requesterFailure.compareAndSet(null, t);
            }
        }, "diagnostic-requester");
        requester.setDaemon(true);
        requester.start();

        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (access.threadsRequestingExclusiveWorldAccess() != 1 && System.nanoTime() < deadline) Thread.yield();
        while (requester.getState() != Thread.State.TIMED_WAITING && System.nanoTime() < deadline) Thread.yield();
        if (access.threadsRequestingExclusiveWorldAccess() != 1 || requester.getState() != Thread.State.TIMED_WAITING) {
            throw new AssertionError("requester did not reach stuck wait");
        }

        // N=4. Requester (world) released its own permit; one more Y release makes Y=2.
        // R=1 arrives after the one-time drain and is moved by the sliced wait (k=1, needed=3),
        // so the wait is genuinely stuck at Y=2 < 3 and must emit the slow-wait line at ~5s.
        yielding.release(1);
        reacquire.release(1);

        long logDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(7);
        while (lines.isEmpty() && System.nanoTime() < logDeadline) Thread.yield();

        if (lines.size() != 1) {
            throw new AssertionError("expected exactly one diagnostic line, got " + lines.size()
                    + ", requesterFailure=" + (requesterFailure.get() != null));
        }
        String line = lines.get(0);
        for (String field : List.of("Y=", "R=", "Q=", "k=", "toAcquire=", "holder=", "role=")) {
            if (!line.contains(field)) throw new AssertionError("missing field " + field + " in " + line);
        }
        if (!line.contains("Y=2")) throw new AssertionError(line);
        if (!line.contains("R=0")) throw new AssertionError(line);
        if (!line.contains("Q=1")) throw new AssertionError(line);
        if (!line.contains("k=1")) throw new AssertionError(line);
        if (!line.contains("toAcquire=3")) throw new AssertionError(line);
        if (!line.contains("holder=false")) throw new AssertionError(line);
        if (!line.contains("role=world")) throw new AssertionError(line);
        if (line.contains("\n") || line.contains("\r")) throw new AssertionError("multi-line output");
        if (acquired.await(50, TimeUnit.MILLISECONDS)) throw new AssertionError("stuck wait unexpectedly acquired");

        // No second report for the same wait.
        if (lines.size() != 1) throw new AssertionError("more than one diagnostic line");
        access.terminate();
    }

    private static Semaphore semaphore(ExclusiveAccess access, String name) throws Exception {
        Field field = access.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Semaphore) field.get(access);
    }
}
