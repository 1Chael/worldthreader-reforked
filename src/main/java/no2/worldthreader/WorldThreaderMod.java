package no2.worldthreader;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import no2.worldthreader.commands.WorldThreaderCommand;
import no2.worldthreader.common.StartupCompatReport;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.block.Blocks;
import no2.worldthreader.common.mixin_support.interfaces.BeforeThreadingInitialization;
import no2.worldthreader.common.mixin_support.interfaces.MinecraftServerExtended;
import no2.worldthreader.init.ModGameRules;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.slf4j.LoggerFactory;

public class WorldThreaderMod implements ModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("worldthreader_reforked");

	public static final String MOD_ID = "worldthreader_reforked";

	@Override
	public void onInitialize() {
		ModGameRules.registerGameRules();

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> WorldThreaderCommand.register(dispatcher));

        ServerLevelEvents.LOAD.register((server, world) -> ((MinecraftServerExtended) server).worldthreader$onLevelAddedOrRemoved());
        ServerLevelEvents.UNLOAD.register((server, world) -> ((MinecraftServerExtended) server).worldthreader$onLevelAddedOrRemoved());
        // Read-only startup compatibility report; never changes behavior.
        ServerLifecycleEvents.SERVER_STARTED.register(StartupCompatReport::write);
        // Dev-only mixin audit (off unless -Dworldthreader.dev.auditMixins=true).
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (!Boolean.getBoolean("worldthreader.dev.auditMixins")) return;
            try {
                MixinEnvironment.getCurrentEnvironment().audit();
            } catch (Throwable t) {
                LOGGER.warn("Worldthreader mixin audit failed: {}", t.toString());
            }
            var plugin = WorldThreaderMixinPlugin.activePlugin;
            if (plugin != null) {
                for (String line : plugin.watchMixinSummary()) LOGGER.info("Worldthreader mixin-watch {}", line);
            }
        });
	}

	public static void initializeBeforeThreading(MinecraftServer server) {
		no2.worldthreader.common.WorldThreaderConfig.syncManager(server);
		((BeforeThreadingInitialization) Blocks.CARVED_PUMPKIN).worldthreader$initBeforeThreading(server);
		((BeforeThreadingInitialization) Blocks.END_PORTAL_FRAME).worldthreader$initBeforeThreading(server);
		((BeforeThreadingInitialization) Blocks.WITHER_SKELETON_SKULL).worldthreader$initBeforeThreading(server);
		((BeforeThreadingInitialization) Blocks.REDSTONE_TORCH).worldthreader$initBeforeThreading(server);
	}
}
