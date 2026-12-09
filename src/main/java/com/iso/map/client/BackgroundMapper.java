package com.iso.map.client;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.render.IsoRenderer;
import com.iso.map.client.render.TileManager;
import com.iso.map.client.screen.IsoMapScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * While you play (map closed), quietly keeps drawing the map around you in the background,
 * so it's already finished when you open it. Kept gentle so it never makes the game stutter.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class BackgroundMapper {

    /** Finished tiles sent to the graphics card per tick (big tiles are the expensive part). */
    private static final int UPLOADS_PER_TICK = 1;
    /** New tiles started per tick. */
    private static final int BUILDS_PER_TICK = 4;

    private BackgroundMapper() {}

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (!IsoMapConfig.BACKGROUND_GENERATION.get()) return;
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        if (p == null || mc.level == null) return;
        if (mc.screen instanceof IsoMapScreen) return; // the open map does its own work
        if (ExploredMap.mapFolder() == null) return;   // nothing recorded yet

        TileManager.beginFrame(UPLOADS_PER_TICK, BUILDS_PER_TICK);

        // The view you'd see if you opened the map now: same rotation and zoom, centred on you.
        int rot = IsoMapScreen.currentRotation();
        double zoom = IsoMapScreen.currentZoom();
        int w = mc.getWindow().getWidth(), h = mc.getWindow().getHeight();
        int minY = mc.level.getMinBuildHeight(), maxY = mc.level.getMaxBuildHeight();
        double camX = IsoRenderer.screenX(p.getBlockX(), p.getBlockZ(), rot);
        double camY = IsoRenderer.screenY(p.getBlockX(), p.getBlockZ(), p.getBlockY() - 1, rot) + 1;
        int res = TileManager.wantsTextures(zoom) ? TileManager.resolutionFor(zoom) : 0;

        // 1. Exactly what's on screen when the map opens, at the detail it will use.
        TileManager.View here = new TileManager.View(rot, camX, camY, zoom, w / 2, h / 2, 0, 0, w, h, minY, maxY);
        TileManager.setFocus(here); // nearest to you goes first
        TileManager.prefetch(here, res);
        // 2. A much wider area in plain colour, for zooming out and panning around.
        TileManager.prefetch(new TileManager.View(rot, camX, camY, Math.max(2, zoom / 3),
                w / 2, h / 2, 0, 0, w, h, minY, maxY), 0);

        TileManager.endFrame();
    }
}