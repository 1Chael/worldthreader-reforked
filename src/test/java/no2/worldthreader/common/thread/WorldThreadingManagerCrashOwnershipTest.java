package no2.worldthreader.common.thread;

import net.minecraft.CrashReport;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Phaser;

import static org.junit.jupiter.api.Assertions.*;

/** Crash-path ownership test. C2ME checks are test-only mimics, not C2ME reproduction. */
class WorldThreadingManagerCrashOwnershipTest {
    private static final sun.misc.Unsafe UNSAFE;
    static {
        try {
            Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            UNSAFE = (sun.misc.Unsafe) f.get(null);
        } catch (ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    private static final class Owned implements ThreadOwnedObject {
        private volatile Thread owner;
        Owned(Thread owner) { this.owner = owner; }
        @Override public Thread worldthreader$getOwningThread() { return this.owner; }
        @Override public void worldthreader$setOwningThread(Thread thread) { this.owner = thread; }
    }

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private Thread serverThread;
    private Thread worldThread;
    private Owned level;
    private Owned chunkCache;
    private WorldThreadingManager manager;

    @BeforeEach
    void setUp() throws ReflectiveOperationException {
        this.serverThread = Thread.currentThread();
        this.worldThread = new Thread(() -> { }, "test-world-thread");
        this.level = new Owned(this.serverThread);
        this.chunkCache = new Owned(this.serverThread);
        this.manager = (WorldThreadingManager) UNSAFE.allocateInstance(WorldThreadingManager.class);

        WorldThreadSet worlds = new WorldThreadSet();
        worlds.register(this.worldThread, null, new ThreadOwnedObject[]{this.level, this.chunkCache});
        setField("worldThreadSet", worlds);
        setField("tickBarrier", new Phaser());
        setField("withinTickBarrier", new Phaser());
        setField("healthByThread", new ConcurrentHashMap<>());
        setField("crashReport", null);

        setField("serverThread", this.serverThread);

        ExclusiveAccess exclusive = new ExclusiveAccess(() -> 1, t -> t == this.worldThread, t -> true, this.manager);
        setField("exclusiveAccess", exclusive);
    }

    private void setField(String name, Object value) throws ReflectiveOperationException {
        Field f = WorldThreadingManager.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(this.manager, value);
    }

    private void leaveOwnedObjectsOnWorldThread() {
        this.level.worldthreader$setOwningThread(this.worldThread);
        this.chunkCache.worldthreader$setOwningThread(this.worldThread);
    }

    private void assertOwnedObjectsOnServerThread() {
        assertSame(this.serverThread, this.level.worldthreader$getOwningThread(), "Level.thread");
        assertSame(this.serverThread, this.chunkCache.worldthreader$getOwningThread(), "ServerChunkCache.mainThread");
    }

    @Test
    void terminateRestoresServerThreadOwnership() {
        leaveOwnedObjectsOnWorldThread();
        this.manager.terminate();
        assertOwnedObjectsOnServerThread();
        c2meStyleMimicMainThreadSave(this.chunkCache); // test-only mimic
    }

    @Test
    void shutdownDoesNotRestoreOwnershipUntilWorkersHaveStopped() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            parked.countDown();
            try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "test-shutdown-world-thread");
        WorldThreadSet worlds = new WorldThreadSet();
        worlds.register(worker, null, new ThreadOwnedObject[]{this.level, this.chunkCache});
        setField("worldThreadSet", worlds);
        leaveOwnedObjectsOnWorldThread();
        worker.start();
        assertTrue(parked.await(1, java.util.concurrent.TimeUnit.SECONDS));

        this.manager.terminateForShutdown();
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread(),
                "server ownership must not be published while worker is still alive");
        assertFalse(this.manager.awaitStoppedWorldThreads(25));
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread());

        release.countDown();
        worker.join(1000);
        assertTrue(this.manager.awaitStoppedWorldThreads(100));
        assertOwnedObjectsOnServerThread();
    }

    @Test
    void handleCrashDefersOwnershipUntilWorkersHaveStopped() {
        leaveOwnedObjectsOnWorldThread();
        this.manager.handleCrash(CrashReport.forThrowable(new Exception("test"), "test"));
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread(),
                "crash handling must not restore server ownership before the join path");
        assertTrue(this.manager.awaitStoppedWorldThreads(100));
        assertOwnedObjectsOnServerThread();
        c2meStyleMimicMainThreadSave(this.chunkCache); // test-only mimic
    }

    @Test
    void crashDoesNotRestoreOwnershipWhileWorkerIsAlive() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            parked.countDown();
            try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "test-crashing-world-thread");
        WorldThreadSet worlds = new WorldThreadSet();
        worlds.register(worker, null, new ThreadOwnedObject[]{this.level, this.chunkCache});
        setField("worldThreadSet", worlds);
        leaveOwnedObjectsOnWorldThread();
        worker.start();
        assertTrue(parked.await(1, java.util.concurrent.TimeUnit.SECONDS));

        this.manager.handleCrash(CrashReport.forThrowable(new Exception("test"), "test"));
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread());
        assertFalse(this.manager.awaitStoppedWorldThreads(25));
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread());

        release.countDown();
        worker.join(1000);
        assertTrue(this.manager.awaitStoppedWorldThreads(100));
        assertOwnedObjectsOnServerThread();
    }

    @Test
    void crashReportWaitKeepsOwnershipAwayFromServerWhenWorkerWillNotStop() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            parked.countDown();
            try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "test-unresponsive-crash-world-thread");
        WorldThreadSet worlds = new WorldThreadSet();
        worlds.register(worker, null, new ThreadOwnedObject[]{this.level, this.chunkCache});
        setField("worldThreadSet", worlds);
        leaveOwnedObjectsOnWorldThread();
        worker.start();
        assertTrue(parked.await(1, java.util.concurrent.TimeUnit.SECONDS));

        this.manager.handleCrash(CrashReport.forThrowable(new Exception("test"), "test"));
        assertThrows(net.minecraft.ReportedException.class, this.manager::throwCrashIfPresent);
        assertTrue(worker.isAlive());
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread(),
                "crash report path must not grant server ownership while the worker remains alive");

        release.countDown();
        worker.join(1000);
        assertTrue(this.manager.awaitStoppedWorldThreads(100));
        assertOwnedObjectsOnServerThread();
    }

    @Test
    void barrierExpiredDefersOwnershipUntilWorkersHaveStopped() throws ReflectiveOperationException {
        leaveOwnedObjectsOnWorldThread();
        Method barrierExpired = WorldThreadingManager.class.getDeclaredMethod("barrierExpired", Phaser.class, String.class);
        barrierExpired.setAccessible(true);
        try {
            barrierExpired.invoke(this.manager, new Phaser(), "test");
            fail("barrierExpired should throw");
        } catch (InvocationTargetException expected) {
            assertInstanceOf(RuntimeException.class, expected.getCause());
        }
        assertSame(this.worldThread, this.chunkCache.worldthreader$getOwningThread(),
                "barrier timeout must not publish server ownership before workers stop");
        assertTrue(this.manager.awaitStoppedWorldThreads(100));
        assertOwnedObjectsOnServerThread();
        c2meStyleMimicMainThreadSave(this.chunkCache); // test-only mimic
    }

    @Test
    void normalTickEndRestoresServerThreadOwnership() {
        ThreadOwnedObject[] owned = {this.level, this.chunkCache};
        ThreadHelper.swapOnMultithreadTickStart(this.serverThread, this.worldThread, owned);
        ThreadHelper.swapOnMultithreadTickEnd(this.serverThread, this.worldThread, owned);
        assertOwnedObjectsOnServerThread();
        c2meStyleMimicMainThreadSave(this.chunkCache); // test-only mimic
    }

    @Test
    void shutdownWaitFailsClosedWhenWorkerRemainsAlive() throws Exception {
        CountDownLatch parked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            parked.countDown();
            try { release.await(); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }, "test-hung-world-thread");
        WorldThreadSet worlds = new WorldThreadSet();
        worlds.register(worker, null, new ThreadOwnedObject[]{this.level, this.chunkCache});
        setField("worldThreadSet", worlds);
        worker.start();
        assertTrue(parked.await(1, java.util.concurrent.TimeUnit.SECONDS));

        long start = System.nanoTime();
        assertFalse(this.manager.awaitStoppedWorldThreads(25), "a live worker must block save recovery");
        long elapsedMillis = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        assertTrue(elapsedMillis < 500, "timeout should be bounded; elapsed=" + elapsedMillis + " ms");
        assertTrue(worker.isAlive());

        release.countDown();
        worker.join(1000);
        assertFalse(worker.isAlive());
    }

    /** Test-only C2ME `Thread.currentThread() == mainThread` mimic for a main-thread save. */
    private static void c2meStyleMimicMainThreadSave(Owned ownedMainThread) {
        if (Thread.currentThread() != ownedMainThread.worldthreader$getOwningThread()) {
            throw new java.util.ConcurrentModificationException("Async update chunks (test-only C2ME mimic)");
        }
    }
}
