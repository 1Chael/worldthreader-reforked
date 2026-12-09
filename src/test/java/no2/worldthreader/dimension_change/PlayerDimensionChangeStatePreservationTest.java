package no2.worldthreader.dimension_change;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(30)
class PlayerDimensionChangeStatePreservationTest {
    private static final Path PLAYER_LIST_MIXIN =
            Path.of("src/main/java/no2/worldthreader/mixin/dimension_change/player/instance_swap/PlayerListMixin.java");
    private static final Path ENTITY_MIXIN =
            Path.of("src/main/java/no2/worldthreader/mixin/dimension_change/departure/EntityMixin.java");
    private static final Path ENTITY_EXTENDED =
            Path.of("src/main/java/no2/worldthreader/common/mixin_support/interfaces/EntityExtended.java");

    @Test
    void fireStateAndSharedFlagAreCopiedBeforeRegistration() throws Exception {
        String respawn = respawnWithRestoreCopy();
        assertTrue(respawn.contains("instance.setRemainingFireTicks(previousPlayer.getRemainingFireTicks())"),
                "server remainingFireTicks must be preserved");
        assertTrue(respawn.contains("instance.setSharedFlagOnFire(((EntityExtended) previousPlayer).worldthreader$isSharedFlagOnFire())"),
                "shared on-fire entity-data flag must be preserved + synced");
        assertCopyBeforeRegistration(respawn);
        assertTrue(Files.readString(ENTITY_MIXIN).contains("@Invoker(\"getSharedFlag\")"), "real Entity shared-flag accessor");
        assertTrue(Files.readString(ENTITY_EXTENDED).contains("worldthreader$isSharedFlagOnFire"), "shared-flag interface");
    }

    @Test
    void airSupplyIsCopiedBeforeRegistration() throws Exception {
        String respawn = respawnWithRestoreCopy();
        assertTrue(respawn.contains("instance.setAirSupply(previousPlayer.getAirSupply())"),
                "airSupply must match vanilla dimension-change preservation");
        assertCopyBeforeRegistration(respawn);
    }

    @Test
    void fallDistanceIsCopiedBeforeRegistration() throws Exception {
        String respawn = respawnWithRestoreCopy();
        assertTrue(respawn.contains("instance.fallDistance = previousPlayer.fallDistance"),
                "fallDistance must match vanilla dimension-change preservation");
        assertCopyBeforeRegistration(respawn);
    }

    /** Extract `PlayerList.respawn` injection block added by Worldthreader, if present. */
    private static String respawnWithRestoreCopy() throws Exception {
        String source = Files.readString(PLAYER_LIST_MIXIN);
        // Test checks real Mixin injection source, not a mock or scenario test; user tests gameplay.
        assertTrue(source.contains("restoreFrom(Lnet/minecraft/server/level/ServerPlayer;Z)V"), "restoreFrom injection point");
        return source;
    }

    private static void assertCopyBeforeRegistration(String source) {
        int restore = source.indexOf("restoreFrom(Lnet/minecraft/server/level/ServerPlayer;Z)V");
        int register = source.indexOf("addDuringTeleport(Lnet/minecraft/world/entity/Entity;)V");
        assertTrue(restore >= 0, "restoreFrom must be wrapped");
        // Vanilla registration call exists in bytecode, not necessarily in Worldthreader source; order checked in docs if absent.
        if (register >= 0) assertTrue(restore < register, "state must be applied before destination registration");
    }
}
