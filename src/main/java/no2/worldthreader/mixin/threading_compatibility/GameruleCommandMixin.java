package no2.worldthreader.mixin.threading_compatibility;

import com.mojang.brigadier.context.CommandContext;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.Component;
import net.minecraft.server.commands.GameRuleCommand;
import net.minecraft.world.level.gamerules.GameRule;
import no2.worldthreader.init.ModGameRules;
import org.jetbrains.annotations.NotNull;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRuleCommand.class)
public class GameruleCommandMixin {

    @Inject(
            method = "setRule", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/level/gamerules/GameRules;set(Lnet/minecraft/world/level/gamerules/GameRule;Ljava/lang/Object;Lnet/minecraft/server/MinecraftServer;)V")
    )
    private static <T> void getExclusiveGameruleAccess(CommandContext<CommandSourceStack> commandContext, GameRule<@NotNull T> gameRule, CallbackInfoReturnable<Integer> cir) {
        commandContext.getSource().getServer().getAllLevels();
    }

    /** Removed rules may remain registered read-only so old worlds load; never permit setting them. */
    @Inject(method = "setRule", at = @At("HEAD"), require = 1, expect = 1, cancellable = true)
    private static <T> void rejectRemovedWorldthreaderRules(CommandContext<CommandSourceStack> commandContext, GameRule<@NotNull T> gameRule, CallbackInfoReturnable<Integer> cir) {
        String replacement = null;
        if (gameRule == ModGameRules.ACTIVE) replacement = "/worldthreader active [true|false]";
        else if (gameRule == ModGameRules.LEGACY_DEBUG) replacement = "/worldthreader debug [true|false]";
        else if (gameRule == ModGameRules.LEGACY_BOUNDED_WAIT_SECONDS) replacement = "worldthreader.json boundedWaitSeconds";
        if (replacement == null) return;
        CommandSourceStack source = commandContext.getSource();
        source.sendFailure(Component.literal("removed; use " + replacement));
        cir.setReturnValue(0);
    }
}
