package no2.worldthreader.scoreboard;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.numbers.FixedFormat;
import net.minecraft.network.chat.numbers.NumberFormat;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Score;
import net.minecraft.world.scores.ScoreAccess;
import net.minecraft.world.scores.ScoreHolder;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.ScoreboardSaveData;
import net.minecraft.world.scores.criteria.ObjectiveCriteria;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for the threadsafe_scoreboard mixins.
 *
 * <p>The mixin keeps a set of atomic mirrors next to vanilla's mutable fields. Both the
 * in-memory accessors and the persistence path must read those mirrors: {@code Score#pack()}
 * is used by {@code Scoreboard#packPlayerScores()}, which is what gets written to disk.
 * If {@code pack()} keeps reading the raw fields, a score can look correct in memory and
 * still be saved as 0/default.
 */
class ScorePersistenceTest {

    private static final ScoreHolder ALICE = ScoreHolder.forNameOnly("Alice");

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void packReadsTheThreadsafeAccessors() {
        Component display = Component.literal("shown");
        NumberFormat format = new FixedFormat(Component.literal("pts"));

        Score score = new Score();
        score.value(42);
        score.setLocked(false);
        score.display(display);
        score.numberFormat(format);

        Score.Packed packed = score.pack();

        assertEquals(42, packed.value(), "pack() must persist the atomic value");
        assertFalse(packed.locked(), "pack() must persist the atomic lock state");
        assertEquals(Optional.of(display), packed.display(), "pack() must persist the display component");
        assertEquals(Optional.of(format), packed.numberFormat(), "pack() must persist the number format");
    }

    @Test
    void scoreSurvivesSaveAndReload() {
        Component display = Component.literal("shown");
        NumberFormat format = new FixedFormat(Component.literal("pts"));

        TestScoreboard board = new TestScoreboard();
        Objective objective = board.addObjective(
                "test", ObjectiveCriteria.DUMMY, Component.literal("Test"),
                ObjectiveCriteria.RenderType.INTEGER, false, null);
        ScoreAccess access = board.getOrCreatePlayerScore(ALICE, objective);
        access.set(42);
        access.unlock();
        access.display(display);
        access.numberFormatOverride(format);

        ScoreboardSaveData saveData = ScoreboardSaveData.TYPE.constructor().get();
        saveData.setData(board.snapshot());

        // This is the same codec the server uses to write the scoreboard NBT.
        Tag encoded = ScoreboardSaveData.TYPE.codec()
                .encodeStart(NbtOps.INSTANCE, saveData)
                .getOrThrow();
        ScoreboardSaveData reloadedData = ScoreboardSaveData.TYPE.codec()
                .parse(NbtOps.INSTANCE, encoded)
                .getOrThrow();

        TestScoreboard reloaded = new TestScoreboard();
        reloaded.restore(reloadedData.getData());

        Objective reloadedObjective = reloaded.getObjective("test");
        ScoreAccess reloadedAccess = reloaded.getOrCreatePlayerScore(ALICE, reloadedObjective);

        assertEquals(42, reloadedAccess.get(), "score value must survive save and reload");
        assertFalse(reloadedAccess.locked(), "lock state must survive save and reload");
        assertEquals(display, reloadedAccess.display(), "display component must survive save and reload");
        assertEquals(format, reloaded.getPlayerScoreInfo(ALICE, reloadedObjective).numberFormat(),
                "number format must survive save and reload");
        assertTrue(reloadedAccess.get() > 0, "sanity: the reloaded score is not the default");
    }

    /**
     * Exposes the protected pack/load hooks of {@link Scoreboard} so the test can build and
     * restore the exact {@code ScoreboardSaveData.Packed} the server persists.
     */
    private static final class TestScoreboard extends Scoreboard {
        ScoreboardSaveData.Packed snapshot() {
            return new ScoreboardSaveData.Packed(
                    packObjectives(), packPlayerScores(), packDisplaySlots(), packPlayerTeams());
        }

        void restore(ScoreboardSaveData.Packed packed) {
            packed.objectives().forEach(this::loadObjective);
            packed.scores().forEach(this::loadPlayerScore);
            packed.displaySlots().forEach((slot, objectiveName) ->
                    this.setDisplayObjective(slot, this.getObjective(objectiveName)));
            packed.teams().forEach(this::loadPlayerTeam);
        }
    }
}
