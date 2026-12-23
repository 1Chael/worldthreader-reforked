package no2.worldthreader.threading_compatibility;

import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import no2.worldthreader.common.thread.ThreadOwnedObject;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real applied-mixin test on an allocated (constructor-free) ServerLevel: a worker-thread
 * caller must take vanilla server.execute (queued), never run the POI runnable inline.
 */
class PoiRealMixinTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void workerCallerQueuesInsteadOfRunningInline() throws Exception {
        Unsafe unsafe = unsafe();
        ServerLevel level = (ServerLevel) unsafe.allocateInstance(ServerLevel.class);
        DedicatedServer server = (DedicatedServer) unsafe.allocateInstance(DedicatedServer.class);
        Thread owningThread = Thread.currentThread();
        Thread dummyServerThread = new Thread("probe-server-thread");

        putField(unsafe, level, Level.class, "thread", owningThread);
        putField(unsafe, level, ServerLevel.class, "server", server);
        putField(unsafe, server, server.getClass().getSuperclass(), "serverThread", dummyServerThread);
        @SuppressWarnings("unchecked")
        java.util.Queue<Runnable> pending =
                (java.util.Queue<Runnable>) getField(unsafe, findField(server.getClass(), "pendingRunnables"), server);
        if (pending == null) {
            pending = new ArrayDeque<>();
            putField(unsafe, server, findField(server.getClass(), "pendingRunnables").getDeclaringClass(),
                    "pendingRunnables", pending);
        }

        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Thread worker = new Thread(() -> {
            try {
                level.updatePOIOnBlockStateChange(BlockPos.ZERO,
                        Blocks.AIR.defaultBlockState(), Blocks.LECTERN.defaultBlockState());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        }, "poi-real-mixin-worker");
        worker.setDaemon(true);
        worker.start();

        assertTrue(done.await(5, TimeUnit.SECONDS), "worker did not finish");
        assertNull(error.get(), "worker caller must queue via server.execute, not run inline");
        assertEquals(1, pending.size(), "POI runnable should be queued exactly once");
        assertTrue(((ThreadOwnedObject) level).worldthreader$getOwningThread() == owningThread);
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                current = current.getSuperclass();
            }
        }
        throw new IllegalStateException("field not found: " + name);
    }

    private static void putField(Unsafe unsafe, Object target, Class<?> declaring, String name, Object value) {
        Field field = findField(declaring, name);
        unsafe.putObject(target, unsafe.objectFieldOffset(field), value);
    }

    private static Object getField(Unsafe unsafe, Field field, Object target) {
        return unsafe.getObject(target, unsafe.objectFieldOffset(field));
    }

    private static Unsafe unsafe() throws Exception {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }
}
