package com.mcmt.multithreading;

import com.mcmt.multithreading.async.AsyncPathService;
import com.mcmt.multithreading.command.MultithreadingCommand;
import com.mcmt.multithreading.compat.ModCompatibility;
import com.mcmt.multithreading.config.MultithreadingConfig;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Entry point of Multithreading.
 *
 * <p>The mod owns a small pool of worker threads and moves self-contained work off the
 * server thread. Today that is vanilla mob A* pathfinding (see {@link AsyncPathService});
 * other mods can submit their own independent work through
 * {@link com.mcmt.multithreading.api.Multithreading}.
 *
 * <p>The pool is created when a server starts and torn down when it stops, so singleplayer
 * worlds, dedicated servers and repeated world loads all get a fresh pool with the thread
 * count from the config.
 */
@Mod(MultithreadingMod.MOD_ID)
public final class MultithreadingMod {

    public static final String MOD_ID = "multithreading";
    public static final Logger LOGGER = LoggerFactory.getLogger("Multithreading");

    public MultithreadingMod(IEventBus modEventBus, ModContainer container) {
        container.registerConfig(ModConfig.Type.COMMON, MultithreadingConfig.SPEC);

        IEventBus gameBus = NeoForge.EVENT_BUS;
        gameBus.addListener(ServerStartedEvent.class, event -> {
            ModCompatibility.reportOverlappingMods();
            AsyncPathService.start(event.getServer());
        });
        gameBus.addListener(ServerStoppingEvent.class, event -> AsyncPathService.stop());
        gameBus.addListener(ServerTickEvent.Post.class, event -> AsyncPathService.onServerTick(event.getServer()));
        gameBus.addListener(RegisterCommandsEvent.class, MultithreadingCommand::register);
    }
}
