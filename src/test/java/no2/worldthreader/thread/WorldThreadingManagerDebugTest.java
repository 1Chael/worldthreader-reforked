package no2.worldthreader.thread;

import no2.worldthreader.common.thread.WorldThreadingManager;
import org.junit.jupiter.api.Test;
import sun.misc.Unsafe;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The debug flag used to be a global static. It is now per {@link WorldThreadingManager}, so a
 * restarted integrated server or several server instances do not share debug state.
 *
 * <p>The instances are allocated without running the constructor because building a real manager
 * needs a running {@code MinecraftServer}; the flag accessors do not touch any constructor state.
 */
class WorldThreadingManagerDebugTest {

    @Test
    void debugFlagIsPerInstance() throws Exception {
        Unsafe unsafe = unsafe();
        WorldThreadingManager first = (WorldThreadingManager) unsafe.allocateInstance(WorldThreadingManager.class);
        WorldThreadingManager second = (WorldThreadingManager) unsafe.allocateInstance(WorldThreadingManager.class);

        first.setDebug(true);

        assertTrue(first.isDebug());
        assertFalse(second.isDebug(), "two server managers must not share debug state");
    }

    @Test
    void thereIsNoGlobalStaticDebugField() {
        for (Field field : WorldThreadingManager.class.getDeclaredFields()) {
            boolean isDebugField = field.getName().equals("DEBUG") || field.getName().equals("debug");
            if (isDebugField) {
                assertFalse(Modifier.isStatic(field.getModifiers()),
                        "debug flag must be per-manager, not a static field: " + field);
            }
        }
    }

    private static Unsafe unsafe() throws ReflectiveOperationException {
        Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        return (Unsafe) field.get(null);
    }
}
