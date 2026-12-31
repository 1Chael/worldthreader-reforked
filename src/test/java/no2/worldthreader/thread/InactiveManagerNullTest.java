package no2.worldthreader.thread;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerLevel;
import no2.worldthreader.common.thread.WorldThreadingManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;

class InactiveManagerNullTest {
    @BeforeAll static void bootstrap() { SharedConstants.tryDetectVersion(); Bootstrap.bootStrap(); }

    @Test @Timeout(value = 10, unit = TimeUnit.SECONDS)
    void nullManagerMeansVanillaBehavior() throws Exception {
        Unsafe u = unsafe();
        ServerLevel level = (ServerLevel) u.allocateInstance(ServerLevel.class);
        Object server = java.lang.reflect.Proxy.newProxyInstance(
                getClass().getClassLoader(),
                new Class<?>[] {no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended.class},
                (proxy, method, args) -> null);
        put(u, level, "server", server);
        // allocated MinecraftServer has null threading manager (inactive): must not throw, must be false
        assertFalse(WorldThreadingManager.shouldAvoidOtherDimensionAccess(level));
    }

    private static Unsafe unsafe() throws Exception {
        Field f = Unsafe.class.getDeclaredField("theUnsafe"); f.setAccessible(true); return (Unsafe) f.get(null);
    }
    private static void put(Unsafe u, Object target, String name, Object value) throws Exception {
        Class<?> c = target.getClass();
        while (c != null) {
            try { Field f = c.getDeclaredField(name); u.putObject(target, u.objectFieldOffset(f), value); return; }
            catch (NoSuchFieldException e) { c = c.getSuperclass(); }
        }
        throw new IllegalStateException("no field " + name);
    }
}
