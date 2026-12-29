package no2.worldthreader.common.thread;

import java.util.Optional;

public enum DebugLevel {
    OFF, BASIC, DETAIL;

    public static Optional<DebugLevel> parse(String s) {
        if (s == null) return Optional.empty();
        return switch (s.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "off" -> Optional.of(OFF);
            case "basic" -> Optional.of(BASIC);
            case "detail" -> Optional.of(DETAIL);
            default -> Optional.empty();
        };
    }

    public static DebugLevel fromLegacyBoolean(boolean debug) {
        return debug ? DETAIL : BASIC;
    }

    public boolean atLeast(DebugLevel other) { return ordinal() >= other.ordinal(); }
}
