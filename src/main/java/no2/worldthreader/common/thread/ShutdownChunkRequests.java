package no2.worldthreader.common.thread;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;

/** Tracks the futures on which off-thread getChunk callers wait. */
public final class ShutdownChunkRequests {
    private final Set<CompletableFuture<?>> pending = new HashSet<>();
    private boolean closed;

    public synchronized <T> CompletableFuture<T> submit(Supplier<T> supplier, Executor executor) {
        if (closed) {
            return CompletableFuture.failedFuture(new IllegalStateException("Server chunk cache has stopped"));
        }
        CompletableFuture<T> future = CompletableFuture.supplyAsync(supplier, executor);
        pending.add(future);
        future.whenComplete((value, error) -> remove(future));
        return future;
    }

    private synchronized void remove(CompletableFuture<?> future) { pending.remove(future); }

    /** Unblock callers already queued while leaving the cache open for shutdown saving. */
    public void cancelPending() {
        ArrayList<CompletableFuture<?>> outstanding;
        synchronized (this) {
            outstanding = new ArrayList<>(pending);
            pending.clear();
        }
        outstanding.forEach(future -> future.cancel(false));
    }

    /** Reject later submissions and unblock pending callers; never invoke callbacks under the lock. */
    public void close() {
        ArrayList<CompletableFuture<?>> outstanding;
        synchronized (this) {
            if (closed) return;
            closed = true;
            outstanding = new ArrayList<>(pending);
            pending.clear();
        }
        outstanding.forEach(future -> future.cancel(false));
    }
}
