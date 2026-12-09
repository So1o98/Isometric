package com.iso.map.client.render;

import com.iso.map.IsoMapConfig;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.util.ObfuscationReflectionHelper;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.lang.reflect.Field;

/**
 * The game's real clouds, drawn over the map at their real height, drifting exactly like the sky,
 * with a soft shadow on the land below. Uses the game's own cloud picture (resource packs included).
 */
public final class MapClouds {

    private static final ResourceLocation CLOUDS = ResourceLocation.withDefaultNamespace("textures/environment/clouds.png");
    /** Blocks per cloud-picture pixel (the same as the game). */
    private static final double CELL = 12.0;
    /** How thick clouds are, in blocks (the same as the game's Fancy clouds). */
    private static final double THICKNESS = 4.0;
    /** How far clouds drift per game tick, in blocks (the same as the game). */
    private static final double DRIFT_PER_TICK = 0.03;

    private static Field ticksField;
    private static boolean ticksLookedUp = false;

    private MapClouds() {}

    /**
     * Draws the clouds over the map area (GUI units). Call after the map tiles.
     * rot, camX, camY and zoomGui are the map's current view.
     */
    public static void draw(GuiGraphics g, int rot, double camX, double camY, double zoomGui,
                            int left, int top, int right, int bottom, float partialTick) {
        IsoMapConfig.CloudMode mode = IsoMapConfig.MAP_CLOUDS.get();
        if (mode == IsoMapConfig.CloudMode.OFF) return;
        Minecraft mc = Minecraft.getInstance();
        ClientLevel level = mc.level;
        if (level == null) return;
        float height = level.effects().getCloudHeight();
        if (Float.isNaN(height)) return; // no clouds here (Nether, End)

        Vec3 colour = level.getCloudColor(partialTick);
        float r = (float) colour.x, gr = (float) colour.y, b = (float) colour.z;
        float alpha = mode == IsoMapConfig.CloudMode.FULL ? 0.85f : 0.4f;
        double drift = (rendererTicks(mc, level) + partialTick) * DRIFT_PER_TICK;

        g.flush(); // everything queued so far goes underneath the clouds

        // The cloud picture: sharp pixels, and repeating forever in both directions.
        AbstractTexture tex = mc.getTextureManager().getTexture(CLOUDS);
        tex.setFilter(false, false);
        RenderSystem.bindTexture(tex.getId());
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL11.GL_REPEAT);
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL11.GL_REPEAT);
        int id = tex.getId();

        // 1. Soft shadows on the land (at sea level, so they sit roughly on the ground).
        layer(g, id, rot, camX, camY, zoomGui, left, top, right, bottom,
                level.getSeaLevel(), drift, 0f, 0f, 0f, alpha * 0.22f);
        // 2. The darker underside, then the lighter top a few blocks higher: a thick, slab-like cloud.
        layer(g, id, rot, camX, camY, zoomGui, left, top, right, bottom,
                height, drift, r * 0.78f, gr * 0.78f, b * 0.82f, alpha);
        layer(g, id, rot, camX, camY, zoomGui, left, top, right, bottom,
                height + THICKNESS, drift, r, gr, b, alpha);
    }

    /**
     * One flat cloud layer at a height. The map's view of a flat layer is just a stretched and
     * slanted picture, so the whole map area is one rectangle whose corners are given the right
     * spots on the cloud picture; the graphics card fills in the rest exactly.
     */
    private static void layer(GuiGraphics g, int texId, int rot, double camX, double camY, double zoomGui,
                              int left, int top, int right, int bottom, double height, double drift,
                              float r, float gr, float b, float a) {
        double cx = (left + right) / 2.0, cy = (top + bottom) / 2.0;
        int[][] corners = {{left, top}, {left, bottom}, {right, bottom}, {right, top}};
        double[] u = new double[4], v = new double[4];
        for (int k = 0; k < 4; k++) {
            // Screen corner -> map position -> the world spot at this height under that corner.
            double gx = camX + (corners[k][0] - cx) / zoomGui;
            double gy = camY + (corners[k][1] - cy) / zoomGui;
            double d = gx / 2.0, s = gy + 2.0 * height;
            double i = (s + d) / 2.0, j = (s - d) / 2.0;
            double wx, wz;
            if (rot == 1) { wx = j; wz = -i; }
            else if (rot == 2) { wx = -i; wz = -j; }
            else if (rot == 3) { wx = -j; wz = i; }
            else { wx = i; wz = j; }
            // Which cloud-picture pixel is over that spot (the same sums the game uses).
            u[k] = (wx + drift) / CELL;
            v[k] = wz / CELL + 0.33;
        }
        // Keep the numbers small (the picture repeats every 256 pixels anyway) so far-away worlds stay sharp.
        double baseU = Math.floor(u[0] / 256.0) * 256.0, baseV = Math.floor(v[0] / 256.0) * 256.0;

        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, texId);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(r, gr, b, a);
        Matrix4f m = g.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        for (int k = 0; k < 4; k++) {
            bb.addVertex(m, corners[k][0], corners[k][1], 0)
                    .setUv((float) ((u[k] - baseU) / 256.0), (float) ((v[k] - baseV) / 256.0));
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }

    /** The sky's own tick counter (so the clouds line up with the real ones); game time if it can't be read. */
    private static double rendererTicks(Minecraft mc, ClientLevel level) {
        if (!ticksLookedUp) {
            ticksLookedUp = true;
            try {
                ticksField = ObfuscationReflectionHelper.findField(LevelRenderer.class, "ticks");
            } catch (Throwable e) {
                ticksField = null;
            }
        }
        if (ticksField != null) {
            try {
                return ticksField.getInt(mc.levelRenderer);
            } catch (Throwable ignored) {
                // fall through
            }
        }
        return level.getGameTime();
    }
}