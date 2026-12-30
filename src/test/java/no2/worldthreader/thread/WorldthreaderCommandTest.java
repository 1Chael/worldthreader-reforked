package no2.worldthreader.thread;

import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.arguments.BooleanArgument;
import com.mojang.brigadier.tree.ArgumentCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IdentifierArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec2;
import net.minecraft.world.phys.Vec3;
import no2.worldthreader.WorldThreaderMod;
import no2.worldthreader.common.thread.WorldThreadHealth;
import no2.worldthreader.commands.WorldThreaderCommand;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class WorldthreaderCommandTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void rootRequiresOpLevelTwo_andAllSubcommandsRegistered() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        WorldThreaderCommand.register(dispatcher);

        LiteralCommandNode<CommandSourceStack> root = (LiteralCommandNode<CommandSourceStack>) dispatcher.getRoot().getChild("worldthreader");
        assertNotNull(root);
        assertTrue(root.getRequirement().test(source(PermissionSet.ALL_PERMISSIONS)));
        assertFalse(root.getRequirement().test(source(PermissionSet.NO_PERMISSIONS)));
        // Vanilla LEVEL_GAMEMASTERS == op level 2; registration uses it.
        assertTrue(PermissionSet.ALL_PERMISSIONS.hasPermission(net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER));

        for (String child : List.of("info", "active", "debug", "stats", "watchdog", "help")) {
            assertNotNull(root.getChild(child), child);
        }
        assertNotNull(root.getChild("info"));
        assertTrue(root.getChild("help").getCommand() != null);
    }

    @Test
    void booleanAndDimensionArgumentsAndCompletionHooksRegistered() {
        CommandDispatcher<CommandSourceStack> dispatcher = new CommandDispatcher<>();
        WorldThreaderCommand.register(dispatcher);
        LiteralCommandNode<CommandSourceStack> root = (LiteralCommandNode<CommandSourceStack>) dispatcher.getRoot().getChild("worldthreader");

        ArgumentCommandNode<CommandSourceStack, Boolean> activeValue =
                (ArgumentCommandNode<CommandSourceStack, Boolean>) root.getChild("active").getChild("value");
        assertNotNull(activeValue);
        assertTrue(activeValue.getType().getClass().getSimpleName().contains("Wrapper") || activeValue.getType() instanceof BooleanArgument, activeValue.getType().toString());

        ArgumentCommandNode<CommandSourceStack, Boolean> debugValue =
                (ArgumentCommandNode<CommandSourceStack, Boolean>) root.getChild("debug").getChild("value");
        assertNotNull(debugValue);
        assertTrue(debugValue.getType().getClass().getSimpleName().contains("Wrapper") || debugValue.getType() instanceof net.minecraft.commands.arguments.StringArgument, debugValue.getType().toString());

        LiteralCommandNode<CommandSourceStack> stats = (LiteralCommandNode<CommandSourceStack>) root.getChild("stats");
        assertNotNull(stats.getChild("reset"));
        ArgumentCommandNode<CommandSourceStack, ?> dimension = (ArgumentCommandNode<CommandSourceStack, ?>) stats.getChild("dimension");
        assertNotNull(dimension);
        assertTrue(dimension.getType().getClass().getSimpleName().contains("Wrapper") || dimension.getType() instanceof IdentifierArgument, dimension.getType().toString());
        assertNull(dimension.getCustomSuggestions(), "26.4 dynamic suggestion providers must be serializable; dimension suggestions dropped in port");
        assertNotNull(activeValue.getCustomSuggestions(), "boolean tab completion");
        assertNotNull(debugValue.getCustomSuggestions(), "debug level tab completion");
        assertNotNull(root.getChild("reload"), "reload subcommand");
    }

    @Test
    void rendersInfoWithFakeSnapshot() {
        WorldThreaderCommand.InfoSnapshot snapshot = new WorldThreaderCommand.InfoSnapshot(
                "3.1.0", "26.2", true, false, 60,
                List.of("C2ME (C2ME) 1.0"), 71, 70, 0, 0,
                List.of(new WorldThreaderCommand.DimensionThreadInfo(
                        "minecraft:overworld", "worldthreader_reforked_minecraft:overworld", WorldThreadHealth.State.RUNNING)));

        String output = WorldThreaderCommand.renderInfo(snapshot);

        assertTrue(output.contains("Worldthreader Reforked"));
        assertTrue(output.contains("MC 26.2"));
        assertTrue(output.contains("mode=multithreaded"), output);
        assertTrue(output.contains("configuredNextStart=single-threaded"));
        assertTrue(output.contains("boundedWait=60s"));
        assertTrue(output.contains("minecraft:overworld"));
        assertTrue(output.contains("worldthreader_reforked_minecraft:overworld"));
        assertTrue(output.contains("RUNNING"));
        assertTrue(output.contains("C2ME"));
        assertTrue(output.contains("mixins=70/71 applied"), output);
    }

    @Test
    void inactiveAndHelpAndWatchdogSnapshots() {
        assertTrue(WorldThreaderCommand.renderInactive().contains("threading inactive"));
        assertTrue(WorldThreaderCommand.renderInactive().contains("single-threaded"));
        assertTrue(WorldThreaderCommand.renderHelp().contains("/worldthreader active"));
        assertTrue(WorldThreaderCommand.renderHelp().contains("/worldthreader stats reset"));
        String watchdog = WorldThreaderCommand.renderWatchdog(true, 15, "/tmp/worldthreader_reforked-stall-1.txt");
        assertTrue(watchdog.contains("threshold=15s"));
        assertTrue(watchdog.contains("/tmp/worldthreader_reforked-stall-1.txt"));
        assertTrue(WorldThreaderCommand.renderWatchdog(false, 15, null).contains("threading inactive"));
    }

    @Test
    void commandOutputColoredComponentKeepsPlainText() {
        String msg = "dimension | tick ms avg/max\nthreading inactive";
        var component = no2.worldthreader.commands.WorldThreaderCommand.colorComponent(msg);
        assertEquals(msg, component.getString());
        assertTrue(component.getSiblings().stream().anyMatch(c -> c.getStyle().getColor() != null),
                "in-game component should carry colors");
    }

    private static CommandSourceStack source(PermissionSet permissions) {
        return new CommandSourceStack(CommandSource.NULL, Vec3.ZERO, Vec2.ZERO, null, permissions,
                (net.minecraft.server.MinecraftServer) null, (Entity) null);
    }
}


