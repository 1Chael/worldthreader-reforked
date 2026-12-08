package no2.worldthreader.common;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.Version;
import net.fabricmc.loader.api.metadata.ModDependency;
import net.fabricmc.loader.api.metadata.ModMetadata;
import net.minecraft.server.MinecraftServer;
import no2.worldthreader.WorldThreaderMixinPlugin;
import no2.worldthreader.WorldThreaderMod;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Read-only startup compatibility report. Writes to log and
 * {@code logs/worldthreader_reforked-startup.txt}. <b>Never changes behavior.</b> Reports Worldthreader +
 * Minecraft versions, `active`/`debug`, loaded mods in a configurable risky list, mods whose
 * declared Minecraft dependency does not include the running version, and mixins that failed to
 * apply. Auto-disables nothing.
 */
public final class StartupCompatReport {

    public static final String DEFAULT_RISKY = "C2ME,ScalableLux,VMP,Lithium,servercore,alternate-current,Ledger,antixray,Krypton,FerriteCore";

    private StartupCompatReport() {}

    /** Risky mods loaded; reuses configured risky list + matching. Read-only. */
    public static List<String> riskyLoaded() {
        List<String> risky = riskyList();
        List<ModContainer> loaded = new ArrayList<>(FabricLoader.getInstance().getAllMods());
        List<String> out = new ArrayList<>();
        for (ModContainer mod : loaded) {
            ModMetadata md = mod.getMetadata();
            String id = md.getId();
            String name = md.getName();
            if (matchesRisky(risky, id, name)) out.add(id + " (" + name + ") " + md.getVersion().getFriendlyString());
        }
        return out;
    }

    public static void write(MinecraftServer server) {
        try {
            StringBuilder sb = new StringBuilder(4096);
            String mcVersion = safeMinecraftVersion(server);
            String wtVersion = worldthreaderVersion();
            sb.append("=== Worldthreader startup compatibility report ===\n");
            sb.append("minecraft=").append(mcVersion).append('\n');
            sb.append("worldthreader=").append(wtVersion).append('\n');
            boolean effective = active(server);
            boolean saved = savedActive(server);
            sb.append("active=").append(effective).append('\n');
            sb.append("effectiveMode=").append(effective).append('\n');
            sb.append("savedGameruleDiffers=").append(effective != saved).append('\n');
            if (effective != saved) {
                sb.append("note=saved activeAtStart differs from effective start-time mode; effective wins, restart to apply\n");
            }
            sb.append("activeSemantics=activeAtStart read once at server start; runtime changes take effect after restart\n");
            sb.append("debug=").append(debug(server)).append('\n');

            // Risky mods
            List<String> risky = riskyList();
            sb.append("riskyMods=").append(risky).append('\n');
            List<ModContainer> loaded = new ArrayList<>(FabricLoader.getInstance().getAllMods());
            sb.append("loadedModCount=").append(loaded.size()).append('\n');
            List<String> riskyLoaded = new ArrayList<>();
            for (ModContainer mod : loaded) {
                String id = mod.getMetadata().getId();
                String name = mod.getMetadata().getName();
                if (matchesRisky(risky, id, name)) riskyLoaded.add(id + " (" + name + ") " + mod.getMetadata().getVersion().getFriendlyString());
            }
            sb.append("riskyLoaded=").append(riskyLoaded).append('\n');

            // Minecraft dependency mismatch
            List<String> mismatch = new ArrayList<>();
            Version mc = parseVersion(mcVersion);
            for (ModContainer mod : loaded) {
                ModMetadata md = mod.getMetadata();
                for (ModDependency dep : md.getDepends()) {
                    if ("minecraft".equals(dep.getModId())) {
                        boolean ok = false;
                        try { ok = mc != null && dep.matches(mc); } catch (Throwable ignored) {}
                        if (!ok) mismatch.add(md.getId() + " requires " + dep.getVersionRequirements() + " running=" + mcVersion);
                    }
                }
            }
            sb.append("minecraftDependencyMismatch=").append(mismatch).append('\n');

            // Mixin apply state
            WorldThreaderMixinPlugin plugin = worldthreaderPlugin();
            int applied = plugin == null ? 0 : plugin.appliedMixins().size();
            int skipped = plugin == null ? 0 : plugin.skippedMixins().size();
            int failed = plugin == null ? 0 : plugin.mixinApplyErrors().size();
            List<String> missing = new ArrayList<>();
            if (plugin != null) {
                for (String declared : plugin.knownMixins()) {
                    if (declared.startsWith("no2.worldthreader.mixin.")) {
                        String mixinClassName = declared;
                        if (!plugin.appliedMixins().contains(mixinClassName)
                                && !plugin.skippedMixins().contains(mixinClassName)) {
                            missing.add(mixinClassName);
                        }
                    }
                }
            }
            sb.append("worldthreaderMixinsDeclared=").append(plugin == null ? 0 : plugin.knownMixins().size() / 2).append('\n');
            sb.append("worldthreaderMixinsApplied=").append(applied).append('\n');
            sb.append("worldthreaderMixinsSkipped=").append(skipped).append('\n');
            sb.append("worldthreaderMixinsFailed=").append(failed).append('\n');
            sb.append("worldthreaderMixinsNotYetLoadedOrMissing=").append(missing).append('\n');
            sb.append("worldthreaderMixinApplyErrors=").append(plugin == null ? List.of() : plugin.mixinApplyErrors()).append('\n');
            sb.append("disabledMixinGroups=").append(plugin == null ? List.of() : plugin.disabledMixinGroups()).append('\n');
            sb.append("unknownDisabledMixinGroups=").append(plugin == null ? List.of() : plugin.unknownDisabledGroups()).append('\n');
            sb.append("=== end report (no behavior changed) ===\n");

            String report = sb.toString();
            // Quiet console: one line. Full report persists to `logs/worldthreader_reforked-startup.txt`.
            int riskyCount = 0;
            for (ModContainer mod : loaded) { if (matchesRisky(risky, mod.getMetadata().getId(), mod.getMetadata().getName())) riskyCount++; }
            StringBuilder riskyNames = new StringBuilder();
            for (ModContainer mod : loaded) {
                if (matchesRisky(risky, mod.getMetadata().getId(), mod.getMetadata().getName())) {
                    if (riskyNames.length() > 0) riskyNames.append(',');
                    riskyNames.append(mod.getMetadata().getId());
                }
            }
            WorldThreaderMod.LOGGER.info("Worldthreader startup: minecraft={} worldthreader={} active={} riskyLoaded={}[{}]",
                    mcVersion, wtVersion, effective, riskyCount, riskyNames);
            writeFile(server, report);
        } catch (Throwable ignored) {
            // startup report must never affect gameplay
        }
    }

    private static boolean active(MinecraftServer server) {
        try {
            if (server instanceof no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended ext) {
                return ext.worldthreader$activeAtStart();
            }
            if (server instanceof no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended ext) {
                return ext.worldthreader$getConfig().activeAtStart();
            }
            return false;
        } catch (Throwable ignored) { return false; }
    }

    private static boolean savedActive(MinecraftServer server) {
        try {
            return server instanceof no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended ext
                    && ext.worldthreader$getConfig().activeAtStart();
        } catch (Throwable ignored) { return false; }
    }

    private static boolean debug(MinecraftServer server) {
        try {
            return server instanceof no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended ext
                    && ext.worldthreader$isDebug();
        } catch (Throwable ignored) { return false; }
    }

    private static String safeMinecraftVersion(MinecraftServer server) {
        try { return server.getServerVersion(); } catch (Throwable ignored) { return "unknown"; }
    }

    private static String worldthreaderVersion() {
        try {
            return FabricLoader.getInstance().getModContainer(WorldThreaderMod.MOD_ID)
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        } catch (Throwable ignored) { return "unknown"; }
    }

    private static Version parseVersion(String s) {
        try { return Version.parse(s); } catch (Throwable ignored) { return null; }
    }

    private static boolean matchesRisky(List<String> risky, String id, String name) {
        String idL = id.toLowerCase();
        String nameL = name == null ? "" : name.toLowerCase();
        for (String r : risky) {
            String rl = r.toLowerCase();
            if (idL.contains(rl) || nameL.contains(rl)) return true;
        }
        return false;
    }

    private static List<String> riskyList() {
        Set<String> risky = new LinkedHashSet<>(List.of(DEFAULT_RISKY.split(",")));
        try {
            Path config = FabricLoader.getInstance().getConfigDir().resolve(WorldThreaderMixinPlugin.CONFIG_NAME);
            if (Files.exists(config)) {
                try (Reader reader = Files.newBufferedReader(config, StandardCharsets.UTF_8)) {
                    JsonObject obj = JsonParser.parseReader(reader).getAsJsonObject();
                    JsonElement el = obj.get("riskyMods");
                    if (el != null && el.isJsonArray()) {
                        risky.clear();
                        JsonArray arr = el.getAsJsonArray();
                        for (JsonElement e : arr) if (e.isJsonPrimitive()) risky.add(e.getAsString());
                    }
                }
            }
        } catch (Throwable ignored) {}
        return new ArrayList<>(risky);
    }

    private static WorldThreaderMixinPlugin worldthreaderPlugin() {
        return WorldThreaderMixinPlugin.activePlugin;
    }

    private static void writeFile(MinecraftServer server, String report) {
        try {
            Path dir = server.getServerDirectory().resolve("logs");
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("worldthreader_reforked-startup.txt"), report, StandardCharsets.UTF_8);
        } catch (Throwable ignored) {}
    }
}
