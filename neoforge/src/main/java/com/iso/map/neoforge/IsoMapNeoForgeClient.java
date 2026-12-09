package com.iso.map.neoforge;

import com.iso.map.IsoMap;
import com.iso.map.client.ClientHooks;
import com.iso.map.client.minimap.InfoDisplay;
import com.iso.map.client.waypoint.WaypointSharing;
import com.iso.map.neoforge.compat.WaystonesCompat;
import net.neoforged.fml.ModList;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.level.chunk.LevelChunk;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;
import net.neoforged.fml.event.lifecycle.InterModProcessEvent;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.level.ChunkEvent;

/** NeoForge start-up for the game (never runs on a server): passes NeoForge's events on to ClientHooks. */
@Mod(value = IsoMap.MODID, dist = Dist.CLIENT)
public final class IsoMapNeoForgeClient {
    /** True once Waystones support is running. Its classes are never touched without Waystones installed. */
    private static boolean waystones = false;

    public IsoMapNeoForgeClient(IEventBus modEventBus, ModContainer container) {
        // The Mods list's Config button opens the same settings screen as the map's Settings button.
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (mc, parent) -> IsoMapSettings.create(container, parent));

        // Start-up events.
        modEventBus.addListener(IsoMapNeoForgeClient::onClientSetup);
        modEventBus.addListener(IsoMapNeoForgeClient::registerKeys);
        modEventBus.addListener(IsoMapNeoForgeClient::registerReloadListeners);
        modEventBus.addListener(IsoMapNeoForgeClient::onImc);

        // In-game events.
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onClientTick);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onLogout);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onChunkLoad);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onScreenOpening);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onFrameStart);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onRenderLevel);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onRenderGui);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::onChat);
        NeoForge.EVENT_BUS.addListener(IsoMapNeoForgeClient::registerCommands);
    }

    // ---------------------------------------------------------------- start-up

    private static void onClientSetup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientHooks.onClientSetup();
            if (ModList.get().isLoaded("waystones")) {
                WaystonesCompat.register();
                waystones = true;
            }
        });
    }

    private static void registerKeys(RegisterKeyMappingsEvent event) {
        ClientHooks.registerKeys(event::register);
    }

    private static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) resourceManager -> ClientHooks.onResourceReload());
    }

    /** Info lines and icons other mods sent with InterModComms during start-up. */
    private static void onImc(InterModProcessEvent event) {
        event.getIMCStream(InfoDisplay::isInfoMessage).forEach(msg ->
                InfoDisplay.receiveMessage(msg.senderModId(), msg.method(), msg.messageSupplier().get()));
    }

    // ---------------------------------------------------------------- in game

    private static void onClientTick(ClientTickEvent.Post event) {
        ClientHooks.onClientTick();
        if (waystones) WaystonesCompat.tick();
    }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientHooks.onLogout();
        if (waystones) WaystonesCompat.onLogout();
    }

    private static void onChunkLoad(ChunkEvent.Load event) {
        if (event.getLevel() instanceof ClientLevel level && event.getChunk() instanceof LevelChunk chunk) {
            ClientHooks.onChunkLoad(level, chunk);
        }
    }

    private static void onScreenOpening(ScreenEvent.Opening event) {
        ClientHooks.onScreenOpening(event.getNewScreen());
    }

    private static void onFrameStart(RenderFrameEvent.Pre event) {
        ClientHooks.onFrameStart();
    }

    private static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        ClientHooks.renderWorld(event.getPoseStack(), event.getModelViewMatrix(), event.getProjectionMatrix(),
                event.getCamera(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
    }

    private static void onRenderGui(RenderGuiEvent.Post event) {
        ClientHooks.renderHud(event.getGuiGraphics(), event.getPartialTick().getGameTimeDeltaPartialTick(false));
    }

    private static void onChat(ClientChatReceivedEvent event) {
        Component message = event.getMessage();
        Component changed = ClientHooks.onChat(message);
        if (changed != message) event.setMessage(changed);
    }

    /** The commands the shared-waypoint chat buttons run. Handled in your own game, never sent to the server. */
    private static void registerCommands(RegisterClientCommandsEvent event) {
        event.getDispatcher().register(Commands.literal(WaypointSharing.COMMAND)
                .then(Commands.literal("add").then(Commands.argument("id", IntegerArgumentType.integer(0))
                        .executes(c -> {
                            WaypointSharing.add(IntegerArgumentType.getInteger(c, "id"));
                            return 1;
                        })))
                .then(Commands.literal("show").then(Commands.argument("id", IntegerArgumentType.integer(0))
                        .executes(c -> {
                            WaypointSharing.show(IntegerArgumentType.getInteger(c, "id"));
                            return 1;
                        }))));
    }
}
