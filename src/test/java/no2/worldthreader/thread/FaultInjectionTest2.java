package no2.worldthreader.thread;

import no2.worldthreader.common.thread.FaultInjection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Harness bug regression: setting one phase must NOT cause any other injection point to fire. No production behavior. */
class FaultInjectionTest2 {

    @Test
    void exactMatch_noOtherInjectionPointFires() {
        // configured phase = inject-hang (CONTROL-B): maybeHang parks; maybeThrow on other phases must NOT fire.
        assertTrue(FaultInjection.shouldFire("inject-hang", true, "inject-hang", "", "d", false, FaultInjection.HANG_PHASE),
                "CONTROL-B: inject-hang + inject-hang -> park");
        assertFalse(FaultInjection.shouldFire("before-within-tick", true, "inject-hang", "", "d", false, null),
                "maybeThrow(before-within-tick) must NOT fire when phase=inject-hang");
        assertFalse(FaultInjection.shouldFire("in-exclusive-access", true, "inject-hang", "", "d", false, null),
                "maybeThrow(in-exclusive-access) must NOT fire when phase=inject-hang");
        assertFalse(FaultInjection.shouldFire("in-release-level", true, "inject-hang", "", "d", false, null));
        assertFalse(FaultInjection.shouldFire("in-reacquire-level", true, "inject-hang", "", "d", false, null));
    }

    @Test
    void externalExclusiveDoesNotTriggerMaybeHang() {
        // THE FIXED BUG: external-exclusive enabled must NOT park inject-hang.
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "external-exclusive", "", "d", false, FaultInjection.HANG_PHASE),
                "maybeHang must NOT fire when phase=external-exclusive");
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "external-exclusivegetFunctions", "", "d", false, FaultInjection.HANG_PHASE));
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "external-exclusiveoverworld", "", "d", false, FaultInjection.HANG_PHASE));
    }

    @Test
    void controlC_fakePhase_firesNothing() {
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "__fake__", "", "d", false, FaultInjection.HANG_PHASE));
        assertFalse(FaultInjection.shouldFire("external-exclusive", true, "__fake__", "", "d", false, null));
    }

    @Test
    void externalExclusiveOwnPhaseMatchesOnlyExternal() {
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "external-exclusive", "", "d", false, FaultInjection.HANG_PHASE));
        // other points do not match external-exclusive
        assertFalse(FaultInjection.shouldFire("before-within-tick", true, "external-exclusive", "", "d", false, null));
    }

    @Test
    void productionInertness_whenDisabled_nothingFires() {
        assertFalse(FaultInjection.shouldFire("inject-hang", false, "inject-hang", "", "d", false, FaultInjection.HANG_PHASE));
        assertFalse(FaultInjection.shouldFire("before-within-tick", false, "before-within-tick", "", "d", false, null));
        assertFalse(FaultInjection.shouldFire("external-exclusive", false, "external-exclusive", "", "d", false, null));
    }

    @Test
    void dimensionExactMatch() {
        assertFalse(FaultInjection.shouldFire("inject-hang", true, "inject-hang", "minecraft:overworld", "minecraft:the_nether", false, FaultInjection.HANG_PHASE));
        assertTrue(FaultInjection.shouldFire("inject-hang", true, "inject-hang", "minecraft:overworld", "minecraft:overworld", false, FaultInjection.HANG_PHASE));
    }
}
