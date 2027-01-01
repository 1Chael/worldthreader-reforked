package no2.worldthreader.thread;

import no2.worldthreader.common.thread.ShutdownChunkRequests;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.jupiter.api.Assertions.*;

class ShutdownChunkRequestsTest {
    @Test void closeCancelsQueuedAndRejectsLaterRequests() {
        var requests = new ShutdownChunkRequests();
        var tasks = new ArrayList<Runnable>();
        var pending = requests.submit(() -> 7, tasks::add);
        requests.close();
        assertThrows(CancellationException.class, pending::join);
        assertThrows(CompletionException.class, () -> requests.submit(() -> 8, tasks::add).join());
        tasks.forEach(Runnable::run);
        assertTrue(pending.isCancelled());
    }
    @Test void cancelPendingLeavesCacheOpenForSaving() {
        var requests = new ShutdownChunkRequests();
        var tasks = new ArrayList<Runnable>();
        var pending = requests.submit(() -> 7, tasks::add);
        requests.cancelPending();
        assertThrows(CancellationException.class, pending::join);
        assertEquals(9, requests.submit(() -> 9, Runnable::run).join());
    }
    @Test void cancelPendingAndSubmissionHaveAtomicCutoff() throws Exception {
        var requests = new ShutdownChunkRequests();
        var enteredExecutor = new CountDownLatch(1);
        var releaseExecutor = new CountDownLatch(1);
        var cancelStarted = new CountDownLatch(1);
        var submitted = new AtomicReference<java.util.concurrent.CompletableFuture<Integer>>();
        Thread requester = new Thread(() -> submitted.set(requests.submit(() -> 7, task -> {
            enteredExecutor.countDown();
            try { if (!releaseExecutor.await(3, TimeUnit.SECONDS)) throw new AssertionError("timeout"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        })), "chunk-request-submit");
        Thread canceler = new Thread(() -> { cancelStarted.countDown(); requests.cancelPending(); }, "chunk-request-cancel");
        try {
            requester.start();
            assertTrue(enteredExecutor.await(1, TimeUnit.SECONDS));
            canceler.start();
            assertTrue(cancelStarted.await(1, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
            while (canceler.getState() != Thread.State.BLOCKED && System.nanoTime() < deadline) Thread.sleep(1L);
            assertEquals(Thread.State.BLOCKED, canceler.getState(), "cancel must wait for submit's synchronized cutoff");
        } finally {
            releaseExecutor.countDown();
            requester.join(1000);
            if (canceler.isAlive()) canceler.join(1000);
        }
        assertFalse(requester.isAlive());
        assertFalse(canceler.isAlive());
        assertTrue(submitted.get().isCancelled());
        assertEquals(9, requests.submit(() -> 9, Runnable::run).join(), "cancelPending must leave the cache open for saving");
    }
    @Test void closeAndSubmissionHaveAtomicCutoff() throws Exception {
        var requests = new ShutdownChunkRequests();
        var submitted = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var result = new AtomicReference<java.util.concurrent.CompletableFuture<Integer>>();
        Thread requester = new Thread(() -> result.set(requests.submit(() -> 7, task -> {
            submitted.countDown();
            try { if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("timeout"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
        })));
        Thread closer = new Thread(requests::close);
        try {
            requester.start();
            assertTrue(submitted.await(3, TimeUnit.SECONDS));
            closer.start();
        } finally {
            release.countDown();
            requester.join(3000);
            closer.join(3000);
        }
        assertFalse(requester.isAlive());
        assertFalse(closer.isAlive());
        assertTrue(result.get().isCancelled());
        assertThrows(CompletionException.class, () -> requests.submit(() -> 9, Runnable::run).join());
    }
}
