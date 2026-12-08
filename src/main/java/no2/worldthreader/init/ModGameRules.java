package no2.worldthreader.init;

import net.fabricmc.fabric.api.gamerule.v1.GameRuleBuilder;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleCategory;
import no2.worldthreader.WorldThreaderMod;
import org.jetbrains.annotations.NotNull;

public class ModGameRules {

    /**
     * Deprecated migration-only registration. Kept so existing worlds can load; never read except
     * when `config/worldthreader_reforked.json` is absent. Setting it has no effect; use `/worldthreader active`.
     */
    @Deprecated public static GameRule<@NotNull Boolean> ACTIVE;
    /** Deprecated read-only compatibility registration; old worlds load, value ignored. */
    @Deprecated public static GameRule<@NotNull Boolean> LEGACY_DEBUG;
    /** Deprecated read-only compatibility registration; old worlds load, value ignored. */
    @Deprecated public static GameRule<@NotNull Integer> LEGACY_BOUNDED_WAIT_SECONDS;

    public static final boolean INITIAL_TRUE = true;
    public static final boolean INITIAL_FALSE = false;
    public static GameRule<@NotNull Boolean> TELEPORTED_ENTITY_ADDITIONAL_TICK;

    public static void registerGameRules() {
        ACTIVE = GameRuleBuilder.forBoolean(INITIAL_TRUE).category(GameRuleCategory.MISC)
                .buildAndRegister(Identifier.fromNamespaceAndPath("worldthreader", "active"));
        TELEPORTED_ENTITY_ADDITIONAL_TICK = GameRuleBuilder.forBoolean(INITIAL_FALSE).category(GameRuleCategory.MISC)
                .buildAndRegister(Identifier.fromNamespaceAndPath("worldthreader", "additional_entity_tick_after_teleport"));
        LEGACY_DEBUG = GameRuleBuilder.forBoolean(INITIAL_FALSE).category(GameRuleCategory.MISC)
                .buildAndRegister(Identifier.fromNamespaceAndPath("worldthreader", "debug"));
        LEGACY_BOUNDED_WAIT_SECONDS = GameRuleBuilder.forInteger(60).category(GameRuleCategory.MISC)
                .buildAndRegister(Identifier.fromNamespaceAndPath("worldthreader", "bounded_wait_seconds"));
    }
}
