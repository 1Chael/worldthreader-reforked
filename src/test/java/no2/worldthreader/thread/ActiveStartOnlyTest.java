package no2.worldthreader.thread;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** `worldthreader:active` is latched once at server start; runtime changes do not switch modes. */
class ActiveStartOnlyTest {

    private static final Path SERVER_MIXIN =
            Path.of("src/main/java/no2/worldthreader/mixin/core/MinecraftServerMixin.java");
    private static final Path GAMERULE_MIXIN =
            Path.of("src/main/java/no2/worldthreader/mixin/threading_compatibility/GameruleCommandMixin.java");

    @Test
    void activeIsLatchedOncePerServer_notStatic() throws IOException {
        String src = Files.readString(SERVER_MIXIN);
        assertTrue(src.contains("activeAtStart"), "per-server latched mode field");
        assertFalse(src.contains("static boolean activeAtStart"), "not static; per-server like debug");
        assertTrue(src.contains("worldthreader$activeAtStart"), "accessor reads latch");
    }

    @Test
    void noPerTickGameruleSwitch() throws IOException {
        String src = Files.readString(SERVER_MIXIN);
        assertFalse(src.contains("this.getGameRules().get(ModGameRules.ACTIVE) == (this.worldThreadingManager == null)"),
                "no per-tick active==null reconstruction check");
        assertFalse(src.contains("if (this.getGameRules().get(ModGameRules.ACTIVE)) {"),
                "construction not gated on live gamerule");
        assertTrue(src.contains("if (this.worldthreader$activeAtStart())"), "construction gated on latched mode");
    }

    @Test
    void runtimeChangeDoesNotMutateManager() throws IOException {
        String server = Files.readString(SERVER_MIXIN);
        String gamerule = Files.readString(GAMERULE_MIXIN);
        // The gamerule hook logs/messages only; it must not call mode-changing methods.
        String hook = gamerule.contains("worldthreader$onActiveGameruleChanged")
                ? gamerule.substring(gamerule.indexOf("worldthreader$onActiveGameruleChanged")) : "";
        assertFalse(hook.contains("replaceWorldThreadingManager"), "no construction on runtime change");
        assertFalse(hook.contains("terminate()"), "no termination on runtime change");
        // latch assigned once; only null-check initialization is allowed
        int occurrences = server.split("activeAtStart =", -1).length - 1;
        assertTrue(occurrences <= 2, "latch assigned at most twice (null check + value)");
    }

    @Test
    void noActiveGameruleChangeMessage_orDeprecatedHook() throws IOException {
        String gamerule = Files.readString(GAMERULE_MIXIN);
        String command = Files.readString(Path.of("src/main/java/no2/worldthreader/commands/WorldThreaderCommand.java"));
        assertFalse(gamerule.contains("worldthreader$onActiveGameruleChanged"), "active-change message removed");
        assertFalse(gamerule.contains("worldthreader:active changed"), "no active-change log");
        assertFalse(gamerule.contains("takes effect after restart; running as"), "no legacy active-change chat");
        assertTrue(command.contains("saved; takes effect after restart; currently running as"), "`/worldthreader active` reply");
    }
}
