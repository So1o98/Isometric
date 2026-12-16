package com.iso.map.fabric;

import com.iso.map.IsoMap;
import com.iso.map.client.ClientHooks;
import com.iso.map.client.waypoint.WaypointSharing;
import com.iso.map.fabric.compat.WaystonesCompat;
import net.fabricmc.loader.api.FabricLoader;
import com.iso.map.network.IsoMapNetwork;
import com.iso.map.network.PlayerPositionsPayload;
import com.iso.map.network.StructureFoundPayload;
import com.iso.map.network.ZoneSyncPayload;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import fuzs.forgeconfigapiport.fabric.api.neoforge.v4.client.ConfigScreenFactoryRegistry;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.HudRenderCallback;
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents;
import net.fabricmc.fabric.api.resource.ResourceManagerHelper;
import net.fabricmc.fabric.api.resource.SimpleSynchronousResourceReloadListener;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.resources.ResourceManager;

/** Fabric start-up for the game (never runs on a server): passes Fabric's events on to ClientHooks. */
public final class IsoMapFabricClient implements ClientModInitializer {
    /** True once Waystones support is running. Its classes are never touched without Waystones installed. */
    private static boolean waystones = false;

    @Override
    public void onInitializeClient() {
        // Mod Menu's config button (if Mod Menu is installed) opens the same settings screen as the map's.
        ConfigScreenFactoryRegistry.INSTANCE.register(IsoMap.MODID, (modId, parent) -> IsoMapSettings.create(parent));

        ClientHooks.registerKeys(KeyBindingHelper::registerKeyBinding);

        ResourceManagerHelper.get(PackType.CLIENT_RESOURCES).registerReloadListener(new SimpleSynchronousResourceReloadListener() {
            @Override
            public ResourceLocation getFabricId() {
                return ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "map_reload");
            }

            @Override
            public void onResourceManagerReload(ResourceManager resourceManager) {
                ClientHooks.onResourceReload();
            }
        });

        ClientLifecycleEvents.CLIENT_STARTED.register(client -> {
            ClientHooks.onClientSetup();
            if (FabricLoader.getInstance().isModLoaded("waystones")) {
                WaystonesCompat.register();
                waystones = true;
            }
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            ClientHooks.onClientTick();
            if (waystones) WaystonesCompat.tick();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            ClientHooks.onLogout();
            if (waystones) WaystonesCompat.onLogout();
        });
        ClientChunkEvents.CHUNK_LOAD.register(ClientHooks::onChunkLoad);

        WorldRenderEvents.AFTER_TRANSLUCENT.register(context -> {
            PoseStack poseStack = context.matrixStack() != null ? context.matrixStack() : new PoseStack();
            ClientHooks.renderWorld(poseStack, context.positionMatrix(), context.projectionMatrix(),
                    context.camera(), context.tickCounter().getGameTimeDeltaPartialTick(false));
        });
        HudRenderCallback.EVENT.register((graphics, deltaTracker) ->
                ClientHooks.renderHud(graphics, deltaTracker.getGameTimeDeltaPartialTick(false)));

        // Messages from the server (they arrive on the main thread).
        ClientPlayNetworking.registerGlobalReceiver(StructureFoundPayload.TYPE,
                (payload, context) -> IsoMapNetwork.onStructureFound(payload));
        ClientPlayNetworking.registerGlobalReceiver(PlayerPositionsPayload.TYPE,
                (payload, context) -> IsoMapNetwork.onPlayerPositions(payload));
        ClientPlayNetworking.registerGlobalReceiver(ZoneSyncPayload.TYPE,
                (payload, context) -> IsoMapNetwork.onZoneSync(payload));

        // The commands the shared-waypoint chat buttons run. Handled in your own game, never sent to the server.
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, buildContext) ->
                dispatcher.register(ClientCommandManager.literal(WaypointSharing.COMMAND)
                        .then(ClientCommandManager.literal("add")
                                .then(ClientCommandManager.argument("id", IntegerArgumentType.integer(0))
                                        .executes(c -> {
                                            WaypointSharing.add(IntegerArgumentType.getInteger(c, "id"));
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("show")
                                .then(ClientCommandManager.argument("id", IntegerArgumentType.integer(0))
                                        .executes(c -> {
                                            WaypointSharing.show(IntegerArgumentType.getInteger(c, "id"));
                                            return 1;
                                        })))));
    }
}
