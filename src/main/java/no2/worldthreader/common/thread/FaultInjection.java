package no2.worldthreader.common.thread;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * TEST-ONLY fault injection for Step 4C hang probing. **Never active in production builds**: it
 * does nothing unless the system property {@code worldthreader.faultInjection.enabled=true} is
 * passed on the JVM command line (the probe script sets it; no production launcher does). It is
 * not on any mod API and does not mutate game state.
 */
public final class FaultInjection {

    public static final boolean ENABLED = Boolean.getBoolean("worldthreader.faultInjection.enabled");
    public static final String HANG_PHASE = "inject-hang";
    public static final String PHASE = System.getProperty("worldthreader.faultInjection.phase", "");
    public static final String DIMENSION = System.getProperty("worldthreader.faultInjection.dimension", "");
    public static final boolean ONE_SHOT = Boolean.getBoolean("worldthreader.faultInjection.oneShot");
    public static final int TARGET_INDEX = Integer.getInteger("worldthreader.faultInjection.targetIndex", 0);

    private static final AtomicBoolean fired = new AtomicBoolean(false);

    private FaultInjection() {}

    /**
     * Throws a {@code RuntimeException} at {@code phase} if injection is enabled and matches.
     * {@code location} is a stable tag; no gameplay effect when disabled.
     */
    /** Test-only CONTROL-B: parks this thread forever (no game-state change; only if enabled + phase matches). */
    public static void maybeHang(String phase, String location) {
        // FIXED harness bug: park ONLY when the configured phase IS inject-hang; never because some other injection is enabled.
        if (!shouldFire(phase, ENABLED, PHASE, DIMENSION, location, ONE_SHOT, HANG_PHASE)) return;
        logFired(phase, location);
        java.util.concurrent.locks.LockSupport.park();
    }

    /** Test-only: sleep after startAll before constructor completes (slow-construct). No production effect. */
    public static void maybeSleep(String phase, String location, long millis) {
        if (!shouldFire(phase, ENABLED, PHASE, DIMENSION, location, ONE_SHOT, null)) return;
        logFired(phase, location);
        try { Thread.sleep(Math.max(0, millis)); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    public static void maybeThrow(String phase, String location) {
        // exact match: a point fires ONLY if its own phase is the configured one.
        if (!shouldFire(phase, ENABLED, PHASE, DIMENSION, location, ONE_SHOT, null)) return;
        logFired(phase, location);
        throw new RuntimeException("Worldthreader fault injection: phase=" + phase + " location=" + location);
    }

    /**
     * Pure decision (testable; no production behavior). Returns true iff enabled AND phase matches
     * configuredPhase EXACTLY AND (requireHangPhase==null || configuredPhase equals requireHangPhase)
     * AND dimension matches (empty=any) AND one-shot not already consumed.
     */
    public static boolean shouldFire(String phase, boolean enabled, String configuredPhase,
                                     String dimension, String location, boolean oneShot, String requireConfigured) {
        if (!enabled) return false;
        if (configuredPhase == null || !configuredPhase.equals(phase)) return false;   // EXACT match; no cross-firing
        if (requireConfigured != null && !configuredPhase.equals(requireConfigured)) return false; // park only inject-hang
        if (dimension != null && !dimension.isEmpty() && !dimension.equals(location)) return false;
        if (oneShot && !fired.compareAndSet(false, true)) return false;
        return true;
    }

    /** Test-only injection logging. */
    public static void logFired(String phase, String location) {
        try {
            System.out.println("FAULT-INJECT fired phase=" + phase + " dim=" + location
                    + " thread=" + Thread.currentThread().getName());
        } catch (Throwable ignored) {}
    }

    /** Test-only production inertness check. */
    public static boolean isEnabled() { return ENABLED; }
}
