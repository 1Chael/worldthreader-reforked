package no2.worldthreader.common;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.thread.DebugLevel;
import no2.worldthreader.common.thread.WorldThreadingManager;
import net.minecraft.server.MinecraftServer;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** One place for persistent Worldthreader settings. Active is latched per server at start. */
public final class WorldThreaderConfig {

    public static final String CONFIG_NAME = "worldthreader_reforked.json";
    public static final boolean DEFAULT_ACTIVE_AT_START = true;
    public static final boolean DEFAULT_DEBUG = false;
    public static final int DEFAULT_BOUNDED_WAIT_SECONDS = 60;
    public static final int DEFAULT_WATCHDOG_THRESHOLD_SECONDS = 15;
    public static final int DEFAULT_DEBUG_FOLDER_CAP_MB = 20;

    private boolean activeAtStart = DEFAULT_ACTIVE_AT_START;
    private boolean debug = DEFAULT_DEBUG;
    private DebugLevel debugLevel = DebugLevel.BASIC;
    private int debugFolderCapMb = DEFAULT_DEBUG_FOLDER_CAP_MB;
    private int boundedWaitSeconds = DEFAULT_BOUNDED_WAIT_SECONDS;
    private int watchdogThresholdSeconds = DEFAULT_WATCHDOG_THRESHOLD_SECONDS;

    public static WorldThreaderConfig defaults() { return new WorldThreaderConfig(); }

    public static WorldThreaderConfig read(Path path) { return read(path, null); }

    /** @param legacyActiveAtStart read only when no config file exists; {@code null} means default. */
    public static WorldThreaderConfig read(Path path, Boolean legacyActiveAtStart) {
        WorldThreaderConfig config = defaults();
        if (path == null || !Files.exists(path)) {
            if (legacyActiveAtStart != null) config.activeAtStart = legacyActiveAtStart;
            return config;
        }
        try {
            JsonElement rootElement = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8));
            if (!rootElement.isJsonObject()) throw new IllegalArgumentException("root must be object");
            JsonObject root = rootElement.getAsJsonObject();
            config.activeAtStart = bool(root, "activeAtStart", config.activeAtStart);
            config.debug = bool(root, "debug", config.debug);
            config.debugLevel = debugLevel(root, config.debug);
            config.debugFolderCapMb = positiveInt(root, "debugFolderCapMb", config.debugFolderCapMb);
            config.boundedWaitSeconds = positiveInt(root, "boundedWaitSeconds", config.boundedWaitSeconds);
            config.watchdogThresholdSeconds = positiveInt(root, "watchdogThresholdSeconds", config.watchdogThresholdSeconds);
        } catch (Exception e) {
            warnInvalid(path, e);
            return defaults(); // invalid file falls back to defaults with ONE warning
        }
        return config;
    }

    public void write(Path path) {
        try {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            Files.writeString(path, toJson(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            WorldThreaderMod.LOGGER.warn("Worldthreader: failed to write {}; setting applies this run only: {}", path, e.toString());
        }
    }

    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("activeAtStart", this.activeAtStart);
        root.addProperty("debug", this.debugLevel == DebugLevel.DETAIL);
        root.addProperty("debugLevel", this.debugLevel.name().toLowerCase(java.util.Locale.ROOT));
        root.addProperty("debugFolderCapMb", this.debugFolderCapMb);
        root.addProperty("boundedWaitSeconds", this.boundedWaitSeconds);
        root.addProperty("watchdogThresholdSeconds", this.watchdogThresholdSeconds);
        return root.toString();
    }

    public boolean activeAtStart() { return this.activeAtStart; }
    public boolean debug() { return this.debugLevel == DebugLevel.DETAIL; }
    public DebugLevel debugLevel() { return this.debugLevel; }
    public int debugFolderCapMb() { return this.debugFolderCapMb; }
    public int boundedWaitSeconds() { return this.boundedWaitSeconds; }
    public int watchdogThresholdSeconds() { return this.watchdogThresholdSeconds; }
    public void setActiveAtStart(boolean value) { this.activeAtStart = value; }
    public void setDebug(boolean value) { setDebugLevel(DebugLevel.fromLegacyBoolean(value)); }
    public void setDebugLevel(DebugLevel value) { this.debugLevel = value == null ? DebugLevel.BASIC : value; this.debug = this.debugLevel == DebugLevel.DETAIL; }
    public void setDebugFolderCapMb(int value) { this.debugFolderCapMb = Math.max(1, value); }
    public void setBoundedWaitSeconds(int value) { this.boundedWaitSeconds = Math.max(1, value); }
    public void setWatchdogThresholdSeconds(int value) { this.watchdogThresholdSeconds = Math.max(1, value); }

    public static Path configPath() {
        try { return FabricLoader.getInstance().getConfigDir().resolve(CONFIG_NAME); }
        catch (Throwable ignored) { return Path.of("config", CONFIG_NAME); }
    }

    public void save() { write(configPath()); }

    /** Lazy per-server load. Legacy `worldthreader:active` is read only when no new config exists. */
    public static WorldThreaderConfig load(MinecraftServer server) {
        Path path = configPath();
        Boolean legacy = null;
        if (!Files.exists(path) && server instanceof MinecraftServerExtended) {
            try {
                if (no2.worldthreader.init.ModGameRules.ACTIVE != null) {
                    legacy = server.getGameRules().get(no2.worldthreader.init.ModGameRules.ACTIVE);
                }
            } catch (Throwable ignored) { /* unknown/unreadable old rule -> default true */ }
        }
        return read(path, legacy);
    }

    public static void syncManager(MinecraftServer server) {
        WorldThreadingManager manager = server instanceof MinecraftServerExtended ext ? ext.worldthreader$getThreadingManager() : null;
        if (manager == null) return;
        WorldThreaderConfig config = server instanceof MinecraftServerExtended ext ? ext.worldthreader$getConfig() : defaults();
        manager.setDebugLevel(config.debugLevel());
        manager.setDebugFolderCapMb(config.debugFolderCapMb());
        manager.setBarrierWaitTimeoutSeconds(config.boundedWaitSeconds());
        manager.setWatchdogThresholdSeconds(config.watchdogThresholdSeconds());
    }

    private static boolean bool(JsonObject root, String key, boolean fallback) {
        JsonElement el = root.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isBoolean()) throw new IllegalArgumentException(key + " must be boolean");
        return el.getAsBoolean();
    }

    private static DebugLevel debugLevel(JsonObject root, boolean legacyDebug) {
        JsonElement el = root.get("debugLevel");
        if (el == null || el.isJsonNull()) return DebugLevel.fromLegacyBoolean(legacyDebug);
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("debugLevel must be string");
        return DebugLevel.parse(el.getAsString()).orElseThrow(() -> new IllegalArgumentException("debugLevel invalid"));
    }

    private static int positiveInt(JsonObject root, String key, int fallback) {
        JsonElement el = root.get(key);
        if (el == null || el.isJsonNull()) return fallback;
        if (!el.isJsonPrimitive() || !el.getAsJsonPrimitive().isNumber()) throw new IllegalArgumentException(key + " must be number");
        int value = el.getAsInt();
        if (value <= 0) throw new IllegalArgumentException(key + " must be positive");
        return value;
    }

    private static void warnInvalid(Path path, Exception e) {
        WorldThreaderMod.LOGGER.warn("Worldthreader: invalid config {}; using defaults with one warning: {}", path, e.toString());
    }
}
