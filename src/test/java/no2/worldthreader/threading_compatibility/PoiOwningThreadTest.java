package no2.worldthreader.threading_compatibility;

import no2.worldthreader.common.threading_compatibility.PoiRunDecision;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * POI updates must run inline only on the level's owning thread. Any other thread
 * (C2ME worker, foreign world thread, server thread while that level is owned by its
 * world thread) must take vanilla {@code server.execute} instead — in and out of the
 * multithreaded phase, active or not. The decision therefore consults only the owner.
 */
class PoiOwningThreadTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void owningThreadRunsInline() {
        assertTrue(PoiRunDecision.shouldRunInline(Thread.currentThread()));
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void workerThreadDoesNotRunInline() throws Exception {
        AtomicBoolean result = new AtomicBoolean(true);
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread owningThread = Thread.currentThread();
        Thread worker = new Thread(() -> {
            try {
                result.set(PoiRunDecision.shouldRunInline(owningThread));
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        }, "poi-test-worker");
        worker.setDaemon(true);
        worker.start();
        assertTrue(done.await(4, TimeUnit.SECONDS), "worker did not finish");
        if (error.get() != null) throw new AssertionError(error.get());
        assertFalse(result.get(), "non-owner thread must not run POI inline");
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void nullOwnerDoesNotRunInline() {
        assertFalse(PoiRunDecision.shouldRunInline(null));
    }

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void mixinWiringUsesOwnerCheckAndQueuesOtherwise() throws IOException {
        String source = Files.readString(Path.of(
                "src/main/java/no2/worldthreader/mixin/threading_compatibility/fixes/poi/ServerLevelMixin.java"));
        assertTrue(source.contains("worldthreader$getOwningThread()"), "owner check missing");
        assertTrue(source.contains("original.call(instance, runnable)"), "vanilla queue branch missing");
        assertTrue(source.contains("runnable.run()"), "inline branch missing");
        assertFalse(source.contains("hasToAcquireExclusiveAccessBeforeAccessing"),
                "phase-gated check must be replaced by the owner check");
    }
}
