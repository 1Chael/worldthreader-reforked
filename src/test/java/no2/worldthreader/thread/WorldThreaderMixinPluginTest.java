package no2.worldthreader.thread;

import no2.worldthreader.WorldThreaderMixinPlugin;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorldThreaderMixinPluginTest {

    @Test
    void declared68_and_scoreboardScoreAccessMixinNamed() {
        WorldThreaderMixinPlugin p = new WorldThreaderMixinPlugin();
        p.onLoad("no2.worldthreader.mixin");
        // knownMixins() holds both forms (short + FQN); declared count /2 = 68 on 26.4
        // (OptionalDispenseItemBehaviorMixin and both dedicated_server_console mixins removed:
        // 26.4 replaced their targets - dispense results are returned values, console source
        // is created and null-checked by vanilla handleConsoleInputs).
        assertEquals(68 * 2, p.knownMixins().size());
        assertTrue(p.knownMixins().contains("threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin"));
        assertTrue(p.knownMixins().contains("no2.worldthreader.mixin.threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin"));
    }

    @Test
    void watchSummaryClassifiesAppliedSkippedUnknown() {
        var known = java.util.Set.of(
                "dimension_change.player.instance_swap.ServerGamePacketListenerImplMixin",
                "threadsafe_scoreboard.PlayerScoresMixin",
                "threadsafe_scoreboard.atomic_arithmetic.OperationArgument$SimpleOperationMixin",
                "threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin");
        var applied = java.util.List.of("no2.worldthreader.mixin.threadsafe_scoreboard.PlayerScoresMixin");
        var skipped = java.util.List.of("dimension_change.player.instance_swap.ServerGamePacketListenerImplMixin");
        var lines = WorldThreaderMixinPlugin.watchSummary(applied, skipped, known, "no2.worldthreader.mixin");
        assertEquals(4, lines.size());
        assertTrue(lines.get(0).contains("SKIPPED"), lines.toString());
        assertTrue(lines.get(1).contains("APPLIED"), lines.toString());
        assertTrue(lines.get(2).contains("UNKNOWN"), lines.toString());
        assertTrue(lines.get(3).contains("UNKNOWN"), lines.toString());
    }

    @Test
    void forcedApplyErrorIsRecorded_neverAutoFails_neverAutoDisables() {
        WorldThreaderMixinPlugin.mixinApplyErrors.clear();
        try {
            WorldThreaderMixinPlugin.recordMixinApplyError(
                    "no2.worldthreader.mixin.threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin",
                    new RuntimeException("forced apply failure (test)"));
            assertEquals(1, WorldThreaderMixinPlugin.mixinApplyErrors.size(), "mixinApplyErrors recorded");
            assertTrue(WorldThreaderMixinPlugin.mixinApplyErrors.get(0).contains("Scoreboard$ScoreAccessMixin"));
            assertTrue(WorldThreaderMixinPlugin.mixinApplyErrors.get(0).contains("forced apply failure"));
            // never auto-disables: shouldApplyMixin still true; no auto-fallback
            WorldThreaderMixinPlugin p = new WorldThreaderMixinPlugin();
            p.onLoad("no2.worldthreader.mixin");
            assertTrue(p.shouldApplyMixin("net.minecraft.world.scores.Scoreboard$1",
                    "no2.worldthreader.mixin.threadsafe_scoreboard.atomic_arithmetic.Scoreboard$ScoreAccessMixin"),
                    "apply-error does NOT auto-disable the mixin");
            assertTrue(p.mixinApplyErrors() == WorldThreaderMixinPlugin.mixinApplyErrors);
        } finally {
            WorldThreaderMixinPlugin.mixinApplyErrors.clear();
        }
    }
}
