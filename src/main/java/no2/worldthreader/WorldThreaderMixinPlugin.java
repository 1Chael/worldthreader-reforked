package no2.worldthreader;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Soft-failure mixin plugin. Reads {@code config/worldthreader_reforked-compat.json}:
 * {@code {"disabledMixinGroups": []}}. Default = current behavior; auto-disables NOTHING.
 * Unknown group names are logged as warnings. {@code shouldApplyMixin} only returns false for
 * explicitly disabled groups. The plugin never changes behavior otherwise.
 */
public class WorldThreaderMixinPlugin implements IMixinConfigPlugin {

    public static final Logger LOGGER = LoggerFactory.getLogger("worldthreader_reforked");
    public static final String CONFIG_NAME = "worldthreader_reforked-compat.json";

    private final Set<String> disabledMixinGroups = new LinkedHashSet<>();
    private final List<String> appliedMixins = new ArrayList<>();
    private final List<String> skippedMixins = new ArrayList<>();
    private final List<String> unknownDisabledGroups = new ArrayList<>();
    private String mixinPackage = "";

    /** Mixin errors recorded if a caller hooks here. Not auto-failing. */
    public static final List<String> mixinApplyErrors = new ArrayList<>();
    public static WorldThreaderMixinPlugin activePlugin;

    @Override
    public void onLoad(String mixinPackage) {
        activePlugin = this;
        this.mixinPackage = mixinPackage;
        this.disabledMixinGroups.clear();
        this.unknownDisabledGroups.clear();

        Path config = configPath();
        if (Files.exists(config)) {
            try (Reader reader = Files.newBufferedReader(config)) {
                JsonElement root = JsonParser.parseReader(reader);
                if (root.isJsonObject()) {
                    JsonObject obj = root.getAsJsonObject();
                    JsonElement groups = obj.get("disabledMixinGroups");
                    if (groups != null && groups.isJsonArray()) {
                        for (JsonElement g : groups.getAsJsonArray()) {
                            if (g.isJsonPrimitive()) {
                                this.disabledMixinGroups.add(g.getAsString());
                            }
                        }
                    }
                }
            } catch (Exception e) {
                LOGGER.warn("Worldthreader: failed to read {}; using default (no disabled mixins): {}", config, e.toString());
            }
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        String group = mixinGroup(mixinClassName);
        if (this.disabledMixinGroups.contains(group)) {
            LOGGER.info("Worldthreader: disabling mixin group {} for {} (worldthreader_reforked-compat)", group, targetClassName);
            this.skippedMixins.add(mixinClassName);
            return false;
        }
        return true;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {}

    @Override
    public List<String> getMixins() {
        // validate unknown disabled names against worldthreader_reforked.mixins.json
        Set<String> known = knownGroups();
        for (String g : this.disabledMixinGroups) {
            if (!known.contains(g) && !known.contains("no2.worldthreader.mixin." + g)) {
                LOGGER.warn("Worldthreader: unknown disabledMixinGroup '{}' in {}", g, CONFIG_NAME);
                this.unknownDisabledGroups.add(g);
            }
        }
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {}

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        this.appliedMixins.add(mixinClassName);
    }

    public List<String> appliedMixins() { return this.appliedMixins; }

    /** Mixins watched by the dev audit: short names as declared in mixins.json. */
    public static final List<String> WATCH_MIXINS = List.of(
            "dimension_change.player.instance_swap.ServerGamePacketListenerImplMixin",
            "threadsafe_scoreboard.PlayerScoresMixin",
            "threadsafe_scoreboard.atomic_arithmetic.OperationArgument$SimpleOperationMixin",
            "threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin");

    /** Per-watch-mixin status line. UNKNOWN = target class not loaded yet (lazy apply), not skipped. */
    public List<String> watchMixinSummary() {
        return watchSummary(this.appliedMixins, this.skippedMixins, knownGroups(), this.mixinPackage);
    }

    public static List<String> watchSummary(List<String> applied, List<String> skipped,
                                            Set<String> known, String pkg) {
        List<String> out = new ArrayList<>();
        for (String watch : WATCH_MIXINS) {
            String fqn = pkg == null || pkg.isEmpty() ? watch : pkg + "." + watch;
            String status;
            if (applied.contains(fqn) || applied.contains(watch)) status = "APPLIED";
            else if (skipped.contains(fqn) || skipped.contains(watch)) status = "SKIPPED";
            else if (known.contains(watch) || known.contains(fqn)) status = "UNKNOWN (declared, target not loaded yet)";
            else status = "NOT-DECLARED";
            out.add(watch + " -> " + status);
        }
        return out;
    }
    public List<String> skippedMixins() { return this.skippedMixins; }
    public List<String> mixinApplyErrors() { return mixinApplyErrors; }
    public List<String> unknownDisabledGroups() { return this.unknownDisabledGroups; }
    public Set<String> disabledMixinGroups() { return this.disabledMixinGroups; }
    public Set<String> knownMixins() { return knownGroups(); }

    private String mixinGroup(String mixinClassName) {
        if (!this.mixinPackage.isEmpty() && mixinClassName.startsWith(this.mixinPackage + ".")) {
            return mixinClassName.substring(this.mixinPackage.length() + 1);
        }
        return mixinClassName;
    }

    private static Path configPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(CONFIG_NAME);
        } catch (Throwable ignored) {
            return Path.of("config", CONFIG_NAME);
        }
    }

    private Set<String> knownGroups() {
        Set<String> known = new LinkedHashSet<>();
        try (java.io.InputStream in = WorldThreaderMixinPlugin.class.getClassLoader().getResourceAsStream("worldthreader_reforked.mixins.json")) {
            if (in != null) {
                JsonObject obj = JsonParser.parseReader(new java.io.InputStreamReader(in)).getAsJsonObject();
                JsonArray arr = obj.getAsJsonArray("mixins");
                for (JsonElement e : arr) {
                    known.add(e.getAsString());
                    known.add("no2.worldthreader.mixin." + e.getAsString());
                }
            }
        } catch (Exception ignored) { }
        return known;
    }

    /** Records a mixin apply error for the startup report; never fails the build. */
    public static void recordMixinApplyError(String mixinClassName, Throwable error) {
        mixinApplyErrors.add(mixinClassName + ": " + error);
    }
}
