package no2.worldthreader.thread;

import no2.worldthreader.common.thread.FaultInjection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 4C-0: fault injection is inert in production. It must do nothing without
 * {@code worldthreader.faultInjection.enabled=true}, and `ENABLED` is a `static final boolean`
 * read at class init so the JIT can remove the checks. No per-tick state.
 */
class FaultInjectionTest {

    @Test
    @Timeout(value = 5, unit = TimeUnit.SECONDS)
    void disabledHookDoesNothing() {
        // The test JVM never sets worldthreader.faultInjection.enabled.
        assertFalse(FaultInjection.ENABLED, "injection must be inactive without the system property");

        // No throw, no hang, no state mutation.
        FaultInjection.maybeThrow("before-first-barrier", "minecraft:overworld");
        FaultInjection.maybeThrow("in-release-level", "worldthreader_x");
        FaultInjection.maybeHang("inject-hang", "minecraft:overworld");
        FaultInjection.maybeHang(FaultInjection.HANG_PHASE, "minecraft:overworld");
    }

    @Test
    void enabledIsStaticFinal() throws Exception {
        var field = FaultInjection.class.getDeclaredField("ENABLED");
        assertTrue(java.lang.reflect.Modifier.isStatic(field.getModifiers()));
        assertTrue(java.lang.reflect.Modifier.isFinal(field.getModifiers()));
    }
}
