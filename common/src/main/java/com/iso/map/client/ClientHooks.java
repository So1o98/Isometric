package com.iso.map.client;

import com.iso.map.client.compat.CompatSetup;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.data.MapCleanup;
import com.iso.map.client.minimap.Minimap;
import com.iso.map.client.multiplayer.RemotePlayers;
import com.iso.map.client.render.BlockSprites;
import com.iso.map.client.render.MapExport;
import com.iso.map.client.render.TileManager;
import com.iso.map.client.screen.ModelIcons;
import com.iso.map.client.waypoint.WaypointEvents;
import com.iso.map.client.waypoint.WaypointSharing;
import com.iso.map.client.zone.Zones;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.chunk.LevelChunk;
import org.joml.Matrix4f;

import java.util.function.Consumer;

/**
 * Every game-side event IsoMap needs, in one place. Each loader (NeoForge, Fabric) listens to its own
 * events and calls these, so the rest of the mod never has to know which loader it's running on.
 */
public final class ClientHooks {
    private ClientHooks() {}

    /** Once, when the game has finished starting up (on the main thread). */
    public static void onClientSetup() {
        CompatSetup.setup();
        Zones.register();
    }

    /** Adds IsoMap's keys to the Controls menu. */
    public static void registerKeys(Consumer<KeyMapping> register) {
        register.accept(ClientModEvents.OPEN_MAP);
        register.accept(WaypointEvents.NEW_WAYPOINT);
        Minimap.registerKeys(register);
    }

    /** Resource packs changed (or F3+T): throw away old sprites and redraw the map. */
    public static void onResourceReload() {
        BlockSprites.clear();
        TileManager.requestClear();
        Minimap.onResourceReload();
    }

    /** End of every game tick. */
    public static void onClientTick() {
        ClientGameEvents.tick();
        BackgroundMapper.tick();
        GenerationPresets.tick();
        CaveView.tick();
        Minimap.tick();
        MapExport.tick();
        WaypointEvents.GameEvents.tick();
        WaypointSharing.tick();
        CompatSetup.tick();
    }

    /** Leaving a world or server. */
    public static void onLogout() {
        ClientGameEvents.onLogout();
        MapExport.onLogout();
        RemotePlayers.onLogout();
        ModelIcons.onLogout();
        WaypointSharing.onLogout();
        Zones.onLogout();
        CompatSetup.onLogout();
    }

    /** A chunk arrived from the server. */
    public static void onChunkLoad(ClientLevel level, LevelChunk chunk) {
        ClientGameEvents.onChunkLoad(level, chunk);
    }

    /** A new screen is about to open. */
    public static void onScreenOpening(Screen screen) {
        MapCleanup.onScreenOpening(screen);
        WaypointEvents.GameEvents.onScreenOpening(screen);
    }

    /** Start of every drawn frame. */
    public static void onFrameStart() {
        ModelIcons.onFrameStart();
    }

    /** Right after see-through blocks (water, glass) are drawn in the world. */
    public static void renderWorld(PoseStack poseStack, Matrix4f modelView, Matrix4f projection, Camera camera, float partial) {
        WaypointEvents.GameEvents.renderWorld(poseStack, modelView, projection, camera, partial);
    }

    /** On top of the normal HUD: waypoint icons and compass, then the minimap. */
    public static void renderHud(GuiGraphics g, float partial) {
        WaypointEvents.GameEvents.renderHud(g, partial);
        Minimap.renderHud(g, partial);
    }

    /** A chat message arrived. Returns the message to show instead (or the same one). */
    public static Component onChat(Component message) {
        return WaypointSharing.onChat(message);
    }
}
