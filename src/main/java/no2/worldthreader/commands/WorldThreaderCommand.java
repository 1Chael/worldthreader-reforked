package no2.worldthreader.commands;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.BooleanArgument;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import no2.worldthreader.WorldThreaderMixinPlugin;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.common.StartupCompatReport;
import no2.worldthreader.common.WorldThreaderConfig;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.common.thread.DebugLevel;
import no2.worldthreader.common.thread.WorldThreadHealth;
import no2.worldthreader.common.thread.WorldThreadingManager;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** `/worldthreader` command; all reads are snapshots; never runs on world threads. */
public final class WorldThreaderCommand {

    public record DimensionThreadInfo(String dimension, String threadName, WorldThreadHealth.State state) {}

    public record InfoSnapshot(
            String version, String mcVersion, boolean active, boolean configuredActive, int boundedWaitSeconds,
            List<String> riskyLoaded, int mixinsDeclared, int mixinsApplied, int mixinsSkipped, int mixinsFailed,
            List<DimensionThreadInfo> dimensions) {}

    private WorldThreaderCommand() {}

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        LiteralArgumentBuilder<CommandSourceStack> root = Commands.literal("worldthreader")
                .requires(Commands.hasPermission(new net.minecraft.server.permissions.PermissionCheck.Require(
                        net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)))
                .executes(WorldThreaderCommand::help);

        root.then(Commands.literal("info").executes(WorldThreaderCommand::info));
        root.then(Commands.literal("help").executes(WorldThreaderCommand::help));
        root.then(Commands.literal("watchdog").executes(WorldThreaderCommand::watchdog));
        root.then(Commands.literal("active")
                .executes(WorldThreaderCommand::showActive)
                .then(Commands.argument("value", BooleanArgument.bool())
                        .suggests(net.minecraft.commands.suggestions.SuggestLiteralString.suggestLiteral("true", "false"))
                        .executes(WorldThreaderCommand::setActive)));
        root.then(Commands.literal("debug")
                .executes(WorldThreaderCommand::showDebug)
                .then(Commands.argument("value", net.minecraft.commands.arguments.StringArgument.word())
                        .suggests(net.minecraft.commands.suggestions.SuggestLiteralString.suggestLiteral("off", "basic", "detail"))
                        .executes(WorldThreaderCommand::setDebugLevel)));
        root.then(Commands.literal("reload").executes(WorldThreaderCommand::reload));
        root.then(Commands.literal("report").executes(WorldThreaderCommand::report));

        LiteralArgumentBuilder<CommandSourceStack> stats = Commands.literal("stats").executes(WorldThreaderCommand::statsAll);
        stats.then(Commands.literal("reset").executes(WorldThreaderCommand::statsReset));
        stats.then(Commands.argument("dimension", IdentifierArgument.id())
                .executes(WorldThreaderCommand::statsDimension));
        root.then(stats);

        LiteralCommandNode<CommandSourceStack> registered = dispatcher.register(root);
        // Keep a stable root; no aliases that would duplicate permission checks.
        assert registered != null;
    }

    public static String renderHelp() {
        return """
                /worldthreader info - version, mode, dimensions, waits, compatibility
                /worldthreader active [true|false] - next-start mode; never changes running mode
                /worldthreader debug [off|basic|detail] - live per-server debug level (true=detail, false=basic)
                /worldthreader reload - reread debug settings from config (active still needs restart)
                /worldthreader report - zip versions, mod list, debug folder, latest.log (IPs redacted); review before sharing
                /worldthreader stats - per-dimension timing table
                /worldthreader stats reset - clear rolling + total windows
                /worldthreader stats <dimension> - one dimension
                /worldthreader watchdog - stall threshold + last report
                /worldthreader help""";
    }

    public static String renderInactive() {
        return "threading inactive; single-threaded; no world threads";
    }

    public static String renderInfo(InfoSnapshot s) {
        StringBuilder sb = new StringBuilder(384);
        sb.append("Worldthreader Reforked ").append(s.version()).append(" | MC ").append(s.mcVersion()).append('\n');
        sb.append("mode=").append(s.active() ? "multithreaded" : "single-threaded")
                .append("; configuredNextStart=").append(s.configuredActive() ? "multithreaded" : "single-threaded");
        if (!s.active()) sb.append("; threading inactive");
        sb.append("; boundedWait=").append(s.boundedWaitSeconds()).append("s").append('\n');
        sb.append("mixins=").append(s.mixinsApplied()).append('/').append(s.mixinsDeclared()).append(" applied")
                .append("; skipped=").append(s.mixinsSkipped()).append("; failed=").append(s.mixinsFailed()).append('\n');
        sb.append("riskyLoaded=").append(s.riskyLoaded().isEmpty() ? "none" : String.join(", ", s.riskyLoaded())).append('\n');
        if (s.active()) {
            if (s.dimensions().isEmpty()) sb.append("no dimensions").append('\n');
            for (DimensionThreadInfo d : s.dimensions()) {
                sb.append(d.dimension()).append(" | ").append(d.threadName()).append(" | ").append(d.state()).append('\n');
            }
        } else {
            sb.append(renderInactive()).append('\n');
        }
        return sb.toString().trim();
    }

    public static String renderWatchdog(boolean active, int thresholdSeconds, String lastReportPath) {
        String last = lastReportPath == null || lastReportPath.isBlank() ? "none" : lastReportPath;
        String status = active ? "" : renderInactive() + "; ";
        return status + "threshold=" + thresholdSeconds + "s; lastReport=" + last;
    }

    private static int help(CommandContext<CommandSourceStack> context) {
        return reply(context, renderHelp());
    }

    private static int info(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        return reply(context, renderInfo(infoSnapshot(server)));
    }

    private static InfoSnapshot infoSnapshot(MinecraftServer server) {
        WorldThreadingManager manager = manager(server);
        boolean active = activeAtStart(server);
        List<DimensionThreadInfo> dimensions = new ArrayList<>();
        if (manager != null) {
            for (WorldThreadHealth h : manager.worldthreader$health()) {
                dimensions.add(new DimensionThreadInfo(h.dimension(), h.threadName(), h.state()));
            }
        }
        WorldThreaderMixinPlugin plugin = WorldThreaderMixinPlugin.activePlugin;
        int applied = plugin == null ? 0 : plugin.appliedMixins().size();
        int declared = plugin == null ? 0 : plugin.knownMixins().size() / 2;
        int skipped = plugin == null ? 0 : plugin.skippedMixins().size();
        int failed = plugin == null ? 0 : plugin.mixinApplyErrors().size();
        return new InfoSnapshot(worldthreaderVersion(), server.getServerVersion(), active, configuredActive(server),
                boundedWaitSeconds(server, manager), StartupCompatReport.riskyLoaded(), declared, applied, skipped, failed, dimensions);
    }

    private static int showActive(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        boolean running = activeAtStart(server);
        boolean configured = configuredActive(server);
        return reply(context, "running=" + mode(running) + "; configuredNextStart=" + mode(configured) + "; restart required to change");
    }

    private static int setActive(CommandContext<CommandSourceStack> context) {
        boolean value = BooleanArgument.getBool(context, "value");
        MinecraftServer server = context.getSource().getServer();
        boolean running = activeAtStart(server);
        if (server instanceof MinecraftServerExtended ext) {
            WorldThreaderConfig config = ext.worldthreader$getConfig();
            config.setActiveAtStart(value);
            config.save();
        }
        return reply(context, "saved; takes effect after restart; currently running as " + mode(running));
    }

    private static int showDebug(CommandContext<CommandSourceStack> context) {
        return reply(context, "debug=" + debugLevel(context.getSource().getServer()).name().toLowerCase());
    }

    private static int setDebugLevel(CommandContext<CommandSourceStack> context) {
        String value = net.minecraft.commands.arguments.StringArgument.getString(context, "value");
        DebugLevel level;
        if (value.equalsIgnoreCase("true")) level = DebugLevel.DETAIL;
        else if (value.equalsIgnoreCase("false")) level = DebugLevel.BASIC;
        else {
            var parsed = DebugLevel.parse(value);
            if (parsed.isEmpty()) return reply(context, "invalid debug level; use off, basic, or detail");
            level = parsed.get();
        }
        setDebugLevel(context.getSource().getServer(), level);
        return reply(context, "debug=" + level.name().toLowerCase() + "; live; saved for next start");
    }

    private static int reload(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        if (server instanceof MinecraftServerExtended ext) {
            var config = ext.worldthreader$reloadConfig();
            return reply(context, "reloaded; debug=" + config.debugLevel().name().toLowerCase()
                    + "; folderCapMb=" + config.debugFolderCapMb() + "; active unchanged (restart required)");
        }
        return reply(context, renderInactive());
    }

    private static CompletableFuture<Suggestions> suggestDebugLevels(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        for (String v : new String[] {"off", "basic", "detail"}) {
            if (v.startsWith(remaining)) builder.suggest(v);
        }
        return builder.buildFuture();
    }

    private static int statsAll(CommandContext<CommandSourceStack> context) {
        return stats(context, null);
    }

    private static int statsDimension(CommandContext<CommandSourceStack> context) {
        Identifier id = IdentifierArgument.getId(context, "dimension");
        return stats(context, id.toString());
    }

    private static int stats(CommandContext<CommandSourceStack> context, String dimension) {
        MinecraftServer server = context.getSource().getServer();
        WorldThreadingManager manager = manager(server);
        if (manager == null) return reply(context, renderInactive());
        return reply(context, manager.statsReport(dimension));
    }

    private static int statsReset(CommandContext<CommandSourceStack> context) {
        WorldThreadingManager manager = manager(context.getSource().getServer());
        if (manager == null) return reply(context, renderInactive());
        manager.resetStats();
        return reply(context, "stats reset; rolling + since-start windows cleared");
    }

    private static int watchdog(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        WorldThreadingManager manager = manager(server);
        int threshold = 15;
        String last = null;
        if (manager != null) {
            threshold = (int) (manager.watchdogThresholdNanos() / 1_000_000_000L);
            last = manager.lastStallReportPath();
        }
        return reply(context, renderWatchdog(manager != null, threshold, last));
    }

    private static CompletableFuture<Suggestions> suggestBooleans(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        String remaining = builder.getRemainingLowerCase();
        if ("true".startsWith(remaining)) builder.suggest("true");
        if ("false".startsWith(remaining)) builder.suggest("false");
        return builder.buildFuture();
    }

    private static CompletableFuture<Suggestions> suggestDimensions(CommandContext<CommandSourceStack> context, SuggestionsBuilder builder) {
        MinecraftServer server = context.getSource().getServer();
        String remaining = builder.getRemainingLowerCase();
        for (String id : dimensionIds(server)) {
            if (id.toLowerCase().startsWith(remaining)) builder.suggest(id);
        }
        return builder.buildFuture();
    }

    private static List<String> dimensionIds(MinecraftServer server) {
        List<String> ids = new ArrayList<>();
        if (server == null) return ids;
        for (var level : server.getAllLevels()) ids.add(level.dimension().identifier().toString());
        return ids;
    }

    private static int boundedWaitSeconds(MinecraftServer server, WorldThreadingManager manager) {
        if (manager != null) return (int) (manager.barrierWaitTimeoutNanos() / 1_000_000_000L);
        if (server instanceof MinecraftServerExtended ext) return ext.worldthreader$getConfig().boundedWaitSeconds();
        return WorldThreaderConfig.DEFAULT_BOUNDED_WAIT_SECONDS;
    }

    private static boolean configuredActive(MinecraftServer server) {
        return server instanceof MinecraftServerExtended ext && ext.worldthreader$getConfig().activeAtStart();
    }

    private static boolean activeAtStart(MinecraftServer server) {
        return server instanceof MinecraftServerExtended ext && ext.worldthreader$activeAtStart();
    }

    private static DebugLevel debugLevel(MinecraftServer server) {
        return server instanceof MinecraftServerExtended ext ? ext.worldthreader$getDebugLevel() : DebugLevel.BASIC;
    }

    private static void setDebugLevel(MinecraftServer server, DebugLevel level) {
        if (server instanceof MinecraftServerExtended ext) ext.worldthreader$setDebugLevel(level);
    }

    private static WorldThreadingManager manager(MinecraftServer server) {
        return server instanceof MinecraftServerExtended ext ? ext.worldthreader$getThreadingManager() : null;
    }

    private static String mode(boolean active) { return active ? "multithreaded" : "single-threaded"; }

    private static final java.util.regex.Pattern IPV4 = java.util.regex.Pattern.compile(
            "(?<![0-9A-Za-z])(?:(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])\\.){3}(?:25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(?![0-9A-Za-z])");
    private static final java.util.regex.Pattern IPV6 = java.util.regex.Pattern.compile(
            "(\\[[0-9a-fA-F:.]+\\](?::\\d+)?|(?<![0-9A-Fa-f:])(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?![0-9A-Fa-f:]))");

    public static String redactIps(String text) {
        if (text == null) return "";
        return IPV6.matcher(IPV4.matcher(text).replaceAll("<redacted-ip>")).replaceAll("<redacted-ip>");
    }

    /** Writes versions/mods/latest.log/debug-folder zip; text entries are IP-redacted. */
    public static void writeReport(java.nio.file.Path zip, java.nio.file.Path debugDir,
                                   java.nio.file.Path latestLog, String versionsText, String modsText) throws java.io.IOException {
        try (var out = new java.util.zip.ZipOutputStream(java.nio.file.Files.newOutputStream(zip))) {
            writeEntry(out, "versions.txt", redactIps(versionsText).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            writeEntry(out, "mods.txt", redactIps(modsText).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            if (latestLog != null && java.nio.file.Files.exists(latestLog)) {
                writeEntry(out, "logs/latest.log",
                        redactIps(java.nio.file.Files.readString(latestLog, java.nio.charset.StandardCharsets.UTF_8))
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            if (debugDir != null && java.nio.file.Files.isDirectory(debugDir)) {
                java.nio.file.Path destination = zip.toAbsolutePath().normalize();
                try (var stream = java.nio.file.Files.walk(debugDir)) {
                    for (java.nio.file.Path f : stream
                            .filter(java.nio.file.Files::isRegularFile)
                            .filter(path -> !path.toAbsolutePath().normalize().equals(destination))
                            .filter(path -> !isReportArchive(path))
                            .sorted().toList()) {
                        String name = "debug/" + debugDir.relativize(f).toString().replace('\\', '/');
                        byte[] bytes;
                        String fn = f.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
                        if (fn.endsWith(".log") || fn.endsWith(".txt")) {
                            bytes = redactIps(java.nio.file.Files.readString(f, java.nio.charset.StandardCharsets.UTF_8))
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        } else {
                            bytes = java.nio.file.Files.readAllBytes(f);
                        }
                        writeEntry(out, name, bytes);
                    }
                }
            }
        }
    }

    private static boolean isReportArchive(java.nio.file.Path path) {
        String name = path.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        return name.startsWith("report-") && name.endsWith(".zip");
    }

    private static void writeEntry(java.util.zip.ZipOutputStream out, String name, byte[] bytes) throws java.io.IOException {
        out.putNextEntry(new java.util.zip.ZipEntry(name));
        out.write(bytes);
        out.closeEntry();
    }

    private static int report(CommandContext<CommandSourceStack> context) {
        MinecraftServer server = context.getSource().getServer();
        try {
            java.nio.file.Path serverDir = server.getServerDirectory();
            java.nio.file.Path debugDir = serverDir.resolve("debug").resolve("worldthreader");
            java.nio.file.Files.createDirectories(debugDir);
            String versions = "worldthreader=" + worldthreaderVersion()
                    + " commit=" + no2.worldthreader.common.thread.BuildInfo.COMMIT + "\n"
                    + "minecraft=" + server.getServerVersion() + "\n"
                    + "java=" + System.getProperty("java.version") + "\n"
                    + "loader=" + FabricLoader.getInstance().getModContainer("fabricloader")
                            .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown") + "\n"
                    + "active=" + activeAtStart(server) + "\n";
            StringBuilder mods = new StringBuilder();
            FabricLoader.getInstance().getAllMods().stream()
                    .sorted(java.util.Comparator.comparing(c -> c.getMetadata().getId()))
                    .forEach(c -> mods.append(c.getMetadata().getId()).append('=')
                            .append(c.getMetadata().getVersion().getFriendlyString()).append('\n'));
            java.nio.file.Path zip = debugDir.resolve("report-" + System.currentTimeMillis() + ".zip");
            writeReport(zip, debugDir, serverDir.resolve("logs/latest.log"), versions, mods.toString());
            return reply(context, "Report written: " + zip + " — review it yourself before sharing (IP addresses redacted).");
        } catch (Exception e) {
            return reply(context, "Report failed: " + e.getMessage());
        }
    }

    private static String worldthreaderVersion() {
        try {
            return FabricLoader.getInstance().getModContainer(WorldThreaderMod.MOD_ID)
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("unknown");
        } catch (Throwable ignored) { return "unknown"; }
    }

    /** Colored in-game component; plain text content is identical to the input. */
    public static Component colorComponent(String message) {
        MutableComponent root = Component.empty();
        String[] lines = message.split("\n", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) root.append("\n");
            String line = lines[i];
            ChatFormatting color;
            if (line.startsWith("total dimensions=")) color = ChatFormatting.GOLD;
            else if (line.contains("stall") || line.contains("expired") || line.contains("FAILED")) color = ChatFormatting.RED;
            else if (line.contains(" | ") || line.startsWith("dimension |")) color = ChatFormatting.AQUA;
            else if (line.startsWith("sinceStart") || line.startsWith("exclusiveWaitBuckets")) color = ChatFormatting.GRAY;
            else color = ChatFormatting.WHITE;
            root.append(Component.literal(line).withStyle(color));
        }
        return root;
    }

    private static int reply(CommandContext<CommandSourceStack> context, String message) {
        CommandSourceStack source = context.getSource();
        // Colors only in game (player source); console/RCON/command-block output stays clean plain text.
        Component component = source.getEntity() instanceof net.minecraft.server.level.ServerPlayer
                ? colorComponent(message) : Component.literal(message);
        source.sendSuccess(() -> component, false);
        return Command.SINGLE_SUCCESS;
    }
}
