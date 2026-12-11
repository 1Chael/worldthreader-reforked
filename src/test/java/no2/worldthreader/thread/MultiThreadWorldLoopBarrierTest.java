package no2.worldthreader.thread;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedPlayerList;
import net.minecraft.server.dedicated.DedicatedServer;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.thread.WorldThreadingManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Barrier failure must not poison subsequent level add/remove notifications. */
class MultiThreadWorldLoopBarrierTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void eitherBarrierExpiryClearsMultiThreadedPhaseAndLevelRemovedDoesNotThrow() throws Exception {
        for (int barrierToThrow = 1; barrierToThrow <= 2; barrierToThrow++) {
            Unsafe unsafe = unsafe();
            MinecraftServer server = (MinecraftServer) unsafe.allocateInstance(DedicatedServer.class);
            BarrierFailureWorldThreadingManager manager =
                    (BarrierFailureWorldThreadingManager) unsafe.allocateInstance(BarrierFailureWorldThreadingManager.class);
            manager.barrierToThrow = barrierToThrow;

            DedicatedPlayerList playerList = (DedicatedPlayerList) unsafe.allocateInstance(DedicatedPlayerList.class);
            setField(playerList, "players", new ArrayList<>());
            setField(server, "playerList", playerList);
            setField(server, "levels", new HashMap<>());
            setField(server, "activeAtStart", Boolean.TRUE);
            setField(server, "worldThreadingManager", manager);

            RuntimeException thrown = assertThrows(RuntimeException.class, () -> invokeMultiThreadWorldLoop(server));
            assertTrue(thrown.getMessage().contains("barrier expiry"), "unexpected barrier failure");
            assertTrue(manager.barrierCalls == barrierToThrow, "wrong barrier reached");
            assertFalse(((MinecraftServerExtended) server).worldthreader$isTickMultithreaded(),
                    "multi-thread phase still set after barrier " + barrierToThrow);

            ((MinecraftServerExtended) server).worldthreader$onLevelAddedOrRemoved();
        }
    }

    public static final class BarrierFailureWorldThreadingManager extends WorldThreadingManager {
        private BarrierFailureWorldThreadingManager() { super(null); }

        private int barrierCalls;
        private int barrierToThrow;
        private boolean multiThreaded;

        @Override
        public int tickBarrier(boolean startOfTick) {
            this.barrierCalls++;
            if (this.barrierCalls == this.barrierToThrow) {
                throw new RuntimeException("barrier expiry");
            }
            return this.barrierCalls;
        }

        @Override
        public void updateThreadsafePlayerInfos(java.util.Collection<net.minecraft.server.level.ServerPlayer> players) {}

        @Override
        public void updateThreadsafeUUIDInfos(Iterable<net.minecraft.server.level.ServerLevel> allLevels) {}

        @Override
        public void setMultiThreadedPhase(boolean value) { this.multiThreaded = value; }

        @Override
        public boolean isMultiThreadedPhase() { return this.multiThreaded; }

        @Override
        public void terminate() {}
    }

    private static void invokeMultiThreadWorldLoop(MinecraftServer server) {
        try {
            Method method = findMethod(MinecraftServer.class, "multiThreadWorldLoop");
            method.invoke(server, server);
        } catch (InvocationTargetException invocationFailure) {
            Throwable cause = invocationFailure.getCause();
            if (cause instanceof RuntimeException runtimeException) throw runtimeException;
            if (cause instanceof Error error) throw error;
            throw new RuntimeException(cause);
        } catch (ReflectiveOperationException reflectionFailure) {
            throw new RuntimeException(reflectionFailure);
        }
    }

    private static Method findMethod(Class<?> type, String name) {
        for (Method method : type.getDeclaredMethods()) {
            if (method.getName().equals(name) || method.getName().endsWith(name)) {
                method.setAccessible(true);
                return method;
            }
        }
        throw new IllegalStateException("method not found: " + name);
    }

    private static void setField(Object target, String name, Object value) throws ReflectiveOperationException {
        Field field = findField(target.getClass(), name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Field findField(Class<?> type, String name) {
        Class<?> current = type;
        while (current != null) {
            for (Field field : current.getDeclaredFields()) {
                String fieldName = field.getName();
                if (fieldName.equals(name) || fieldName.endsWith("$" + name) || fieldName.endsWith(name)) {
                    return field;
                }
            }
            current = current.getSuperclass();
        }
        throw new IllegalStateException("field not found: " + name);
    }

    private static Unsafe unsafe() throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }
}
