package no2.worldthreader.common.thread;

/** Per-world-thread read-only health. No per-tick allocation; updates only on lifecycle/failure. */
public record WorldThreadHealth(String threadName, String dimension, State state, String lastException) {
    public enum State { RUNNING, FAILED, TERMINATED }

    public static WorldThreadHealth running(String name, String dimension) { return new WorldThreadHealth(name, dimension, State.RUNNING, null); }
    public static WorldThreadHealth failed(String name, String dimension, Throwable e, String lastException) {
        return new WorldThreadHealth(name, dimension, State.FAILED, lastException);
    }
    public static WorldThreadHealth terminated(String name, String dimension, String lastException) {
        return new WorldThreadHealth(name, dimension, State.TERMINATED, lastException);
    }
}
