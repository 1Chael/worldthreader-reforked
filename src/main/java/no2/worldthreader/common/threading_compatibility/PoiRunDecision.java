package no2.worldthreader.common.threading_compatibility;

/** Decision for the POI compatibility mixin, extracted so tests can exercise it directly. */
public final class PoiRunDecision {

    private PoiRunDecision() {
    }

    /** Inline only on the level's owning thread; every other caller takes vanilla queueing. */
    public static boolean shouldRunInline(Thread owningThread) {
        return owningThread != null && Thread.currentThread() == owningThread;
    }
}
