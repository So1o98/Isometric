package com.iso.map.client.minimap;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.render.CloudRenderer;
import com.iso.map.client.render.MiniTiles;
import com.iso.map.client.screen.IsoMapScreen;
import com.iso.map.client.screen.MapEntities;
import com.iso.map.client.waypoint.Waypoint;
import com.iso.map.client.waypoint.WaypointIcons;
import com.iso.map.client.waypoint.Waypoints;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.mojang.blaze3d.vertex.VertexSorting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import org.joml.Matrix4f;
import org.joml.Matrix4fStack;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.overlay.MiniOverlays;
import com.iso.map.client.multiplayer.RemotePlayers;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * The minimap: a top-down map in a corner of the screen, turning with you (or north up),
 * square or round, with a thin border a resource pack can replace.
 */
public final class Minimap {

    public static final KeyMapping TOGGLE = new KeyMapping("key.isomap.minimap_toggle",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_UNKNOWN, "key.categories.isomap");
    public static final KeyMapping ZOOM_IN = new KeyMapping("key.isomap.minimap_zoom_in",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_EQUAL, "key.categories.isomap");
    public static final KeyMapping ZOOM_OUT = new KeyMapping("key.isomap.minimap_zoom_out",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_MINUS, "key.categories.isomap");

    /** Zoom levels: GUI pixels per block. */
    private static final double[] ZOOMS = {0.5, 1, 1.5, 2, 3, 4};
    private static int zoomIndex = 1;

    /** Border pictures a resource pack can provide. */
    private static final ResourceLocation SQUARE_BORDER =
            ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "textures/gui/minimap/square_border.png");
    private static final ResourceLocation ROUND_BORDER =
            ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "textures/gui/minimap/round_border.png");
    /** Share of a square border picture (on each side) that is the frame; the rest is stretched. */
    private static final float CORNER = 0.125f;
    /** Thickness of the built-in frame (GUI pixels). */
    private static final int THIN_BORDER = 3;
    private static final int ROUND_SEGMENTS = 72;
    private static final int TRACKED_COLOUR = 0xFFD24A;
    /** Inside size of mob icons on the minimap (GUI pixels). */
    private static final int ENTITY_ICON = 10;
    /** Most mobs drawn as faces at once (the nearest); the rest are dots. */
    private static final int MAX_ENTITY_ICONS = 40;
    /** Each face a little nearer the screen than the one before (item icons are 3D). */
    private static final int Z_STEP = 50;

    private static Boolean hasSquareBorder, hasRoundBorder;
    /** The map is drawn here first, then put on screen as a square or a circle. */
    private static TextureTarget layer;

    /** Where the minimap is and how it's turned, for placing things on it. */
    private record View(double cx, double cy, int size, boolean round, double zoom,
                        double px, double pz, double fx, double fz, double rx, double rz) {
        /** A world spot -> offset from the minimap's middle (GUI units). */
        double[] offset(double wx, double wz) {
            double dx = wx - px, dz = wz - pz;
            return new double[]{(dx * rx + dz * rz) * zoom, -(dx * fx + dz * fz) * zoom};
        }

        /** True if an offset is inside the map, at least `margin` in from its edge. */
        boolean inside(double ox, double oy, double margin) {
            double half = size / 2.0 - margin;
            return round ? Math.hypot(ox, oy) <= half : Math.abs(ox) <= half && Math.abs(oy) <= half;
        }

        /** The spot on a line `extra` outside the map's edge, in the direction of an offset. */
        double[] toEdge(double[] o, double extra) {
            double half = size / 2.0 + extra;
            double len = round ? Math.hypot(o[0], o[1]) : Math.max(Math.abs(o[0]), Math.abs(o[1]));
            if (len < 1e-6) return new double[]{0, -half};
            return new double[]{o[0] * half / len, o[1] * half / len};
        }
    }

    private Minimap() {}

    @EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
    public static final class ModEvents {
        @SubscribeEvent
        public static void registerKeys(RegisterKeyMappingsEvent event) {
            event.register(TOGGLE);
            event.register(ZOOM_IN);
            event.register(ZOOM_OUT);
        }

        /** Resource packs changed: look for border pictures again. */
        @SubscribeEvent
        public static void registerReload(RegisterClientReloadListenersEvent event) {
            event.registerReloadListener((ResourceManagerReloadListener) manager -> {
                hasSquareBorder = null;
                hasRoundBorder = null;
            });
        }
    }

    @EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
    public static final class GameEvents {
        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post event) {
            while (TOGGLE.consumeClick()) {
                InfoDisplay.tick(Minecraft.getInstance());
                IsoMapConfig.MINIMAP.set(!IsoMapConfig.MINIMAP.get());
                IsoMapConfig.MINIMAP.save();
            }
            while (ZOOM_IN.consumeClick()) zoomIndex = Math.min(ZOOMS.length - 1, zoomIndex + 1);
            while (ZOOM_OUT.consumeClick()) zoomIndex = Math.max(0, zoomIndex - 1);
        }

        @SubscribeEvent
        public static void onRenderGui(RenderGuiEvent.Post event) {
            Minecraft mc = Minecraft.getInstance();
            if (!IsoMapConfig.MINIMAP.get()) return;
            if (mc.level == null || mc.player == null || mc.options.hideGui) return;
            if (mc.getDebugOverlay().showDebugScreen() || mc.screen instanceof IsoMapScreen) return;
            draw(event.getGuiGraphics(), mc, event.getPartialTick().getGameTimeDeltaPartialTick(false));
        }
    }

    // ---------------------------------------------------------------- the whole minimap

    private static void draw(GuiGraphics g, Minecraft mc, float partial) {
        LocalPlayer p = mc.player;
        int size = IsoMapConfig.MINIMAP_SIZE.get();
        boolean round = IsoMapConfig.MINIMAP_SHAPE.get() == IsoMapConfig.MinimapShape.ROUND;
        boolean textured = hasBorder(round);
        int border = textured ? Math.max(THIN_BORDER, Math.round(size / 16f)) : THIN_BORDER;
        int outer = size + border * 2;

        // Where it goes.
        IsoMapConfig.MinimapCorner corner = IsoMapConfig.MINIMAP_CORNER.get();
        boolean leftSide = corner == IsoMapConfig.MinimapCorner.TOP_LEFT || corner == IsoMapConfig.MinimapCorner.BOTTOM_LEFT;
        boolean topSide = corner == IsoMapConfig.MinimapCorner.TOP_LEFT || corner == IsoMapConfig.MinimapCorner.TOP_RIGHT;
        int offX = IsoMapConfig.MINIMAP_OFFSET_X.get(), offY = IsoMapConfig.MINIMAP_OFFSET_Y.get();
        int bx = leftSide ? offX : g.guiWidth() - offX - outer;
        int by = topSide ? offY : g.guiHeight() - offY - outer;
        int x0 = bx + border, y0 = by + border;

        // How it's turned: "forward" (up on the minimap) and "right", as world directions.
        Vec3 pos = p.getPosition(partial);
        boolean northUp = IsoMapConfig.MINIMAP_NORTH_LOCK.get();
        double yaw = Math.toRadians(northUp ? 180.0 : p.getViewYRot(partial));
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        View v = new View(x0 + size / 2.0, y0 + size / 2.0, size, round, ZOOMS[zoomIndex],
                pos.x, pos.z, fx, fz, rx, rz);

        double gs = mc.getWindow().getGuiScale();
        int px = Math.max(16, (int) Math.round(size * gs)); // real pixels across
        CloudRenderer.Sky sky = CloudRenderer.sky(mc.level, partial);

        if (!round && !textured) drawSquareFrame(g, x0, y0, size);
        renderLayer(g, mc, px, ZOOMS[zoomIndex] * gs, v, sky);
        drawLayerOnScreen(g, x0, y0, size, round, v);
        if (textured) drawTexturedBorder(g, round, bx, by, outer, x0, y0, size);
        else if (round) drawRoundFrame(g, v.cx(), v.cy(), size / 2.0, border);

        if (IsoMapConfig.MINIMAP_ENTITIES.get() && IsoMapConfig.SHOW_ENTITIES.get()) drawEntities(g, mc, v, partial);
        drawNorth(g, mc, v, border);
        if (IsoMapConfig.MINIMAP_WAYPOINTS.get()) drawWaypoints(g, v, border);

        // Your arrow: points up when turning with you, or the way you face when north is locked.
        double py = Math.toRadians(p.getViewYRot(partial));
        double[] dir = v.offset(pos.x - Math.sin(py), pos.z + Math.cos(py));
        double len = Math.hypot(dir[0], dir[1]);
        if (len < 1e-6) dir = new double[]{0, -1};
        else dir = new double[]{dir[0] / len, dir[1] / len};
        drawArrow(g, v.cx(), v.cy(), dir[0], dir[1]);
        InfoDisplay.draw(g, mc, bx, by, outer, topSide);
    }

    // ---------------------------------------------------------------- the map picture

    /** Draws the tiles around you, turned and zoomed, into the off-screen layer. */
    private static void renderLayer(GuiGraphics g, Minecraft mc, int px, double pxPerBlock, View v,
                                    CloudRenderer.Sky sky) {
        g.flush();
        RenderTarget main = mc.getMainRenderTarget();
        if (layer == null) layer = new TextureTarget(px, px, false, Minecraft.ON_OSX);
        else if (layer.width != px || layer.height != px) layer.resize(px, px, Minecraft.ON_OSX);
        layer.setClearColor(0.07f, 0.07f, 0.08f, 1f);
        layer.clear(Minecraft.ON_OSX);
        layer.bindWrite(true);

        RenderSystem.backupProjectionMatrix();
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0, px, px, 0, -1000, 1000), VertexSorting.ORTHOGRAPHIC_Z);
        Matrix4fStack mv = RenderSystem.getModelViewStack();
        mv.pushMatrix();
        mv.identity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderColor(sky.tintR(), sky.tintG(), sky.tintB(), 1f);

        MiniTiles.beginFrame();
        MiniOverlays.beginFrame();
        double half = px / 2.0;
        double reach = half * 1.415 / pxPerBlock + 2; // blocks from the middle to a corner
        int t0x = Math.floorDiv((int) Math.floor(v.px() - reach), MiniTiles.SIZE);
        int t1x = Math.floorDiv((int) Math.floor(v.px() + reach), MiniTiles.SIZE);
        int t0z = Math.floorDiv((int) Math.floor(v.pz() - reach), MiniTiles.SIZE);
        int t1z = Math.floorDiv((int) Math.floor(v.pz() + reach), MiniTiles.SIZE);
        for (int tz = t0z; tz <= t1z; tz++) {
            for (int tx = t0x; tx <= t1x; tx++) {
                ResourceLocation id = MiniTiles.texture(tx, tz);
                if (id == null) continue;
                double wx0 = tx * MiniTiles.SIZE, wz0 = tz * MiniTiles.SIZE;
                double wx1 = wx0 + MiniTiles.SIZE, wz1 = wz0 + MiniTiles.SIZE;
                RenderSystem.setShaderTexture(0, id);
                BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
                corner(bb, v, half, pxPerBlock, wx0, wz0, 0f, 0f);
                corner(bb, v, half, pxPerBlock, wx0, wz1, 0f, 1f);
                corner(bb, v, half, pxPerBlock, wx1, wz1, 1f, 1f);
                corner(bb, v, half, pxPerBlock, wx1, wz0, 1f, 0f);
                BufferUploader.drawWithShader(bb.buildOrThrow());

                // Areas from other mods (claims, zones...) over the tile, in their own colours.
                ResourceLocation overlay = MiniOverlays.texture(tx, tz);
                if (overlay != null) {
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
                    RenderSystem.setShaderTexture(0, overlay);
                    BufferBuilder ob = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
                    corner(ob, v, half, pxPerBlock, wx0, wz0, 0f, 0f);
                    corner(ob, v, half, pxPerBlock, wx0, wz1, 0f, 1f);
                    corner(ob, v, half, pxPerBlock, wx1, wz1, 1f, 1f);
                    corner(ob, v, half, pxPerBlock, wx1, wz0, 1f, 0f);
                    BufferUploader.drawWithShader(ob.buildOrThrow());
                    RenderSystem.setShaderColor(sky.tintR(), sky.tintG(), sky.tintB(), 1f);
                }
            }
        }
        MiniTiles.endFrame();

        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        mv.popMatrix();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.restoreProjectionMatrix();
        main.bindWrite(true);
    }

    /** One corner of a tile, placed in the layer (real pixels). */
    private static void corner(BufferBuilder bb, View v, double half, double pxPerBlock,
                               double wx, double wz, float u, float vv) {
        double dx = wx - v.px(), dz = wz - v.pz();
        float sx = (float) (half + (dx * v.rx() + dz * v.rz()) * pxPerBlock);
        float sy = (float) (half - (dx * v.fx() + dz * v.fz()) * pxPerBlock);
        bb.addVertex(sx, sy, 0f).setUv(u, vv);
    }

    /** Puts the layer on screen: a square, or a circle. (Layer pictures are stored upside down.) */
    private static void drawLayerOnScreen(GuiGraphics g, int x0, int y0, int size, boolean round, View v) {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, layer.getColorTextureId());
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        Matrix4f m = g.pose().last().pose();
        if (!round) {
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            bb.addVertex(m, x0, y0, 0).setUv(0f, 1f);
            bb.addVertex(m, x0, y0 + size, 0).setUv(0f, 0f);
            bb.addVertex(m, x0 + size, y0 + size, 0).setUv(1f, 0f);
            bb.addVertex(m, x0 + size, y0, 0).setUv(1f, 1f);
            BufferUploader.drawWithShader(bb.buildOrThrow());
        } else {
            float r = size / 2f;
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_FAN, DefaultVertexFormat.POSITION_TEX);
            bb.addVertex(m, (float) v.cx(), (float) v.cy(), 0).setUv(0.5f, 0.5f);
            for (int i = 0; i <= ROUND_SEGMENTS; i++) {
                double a = Math.PI * 2 * i / ROUND_SEGMENTS;
                float cos = (float) Math.cos(a), sin = (float) Math.sin(a);
                bb.addVertex(m, (float) v.cx() + cos * r, (float) v.cy() + sin * r, 0)
                        .setUv(0.5f + 0.5f * cos, 0.5f - 0.5f * sin);
            }
            BufferUploader.drawWithShader(bb.buildOrThrow());
        }
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
    }

    // ---------------------------------------------------------------- borders

    /** True if a resource pack (or the mod) provides a border picture for this shape. */
    private static boolean hasBorder(boolean round) {
        Minecraft mc = Minecraft.getInstance();
        if (round) {
            if (hasRoundBorder == null) hasRoundBorder = mc.getResourceManager().getResource(ROUND_BORDER).isPresent();
            return hasRoundBorder;
        }
        if (hasSquareBorder == null) hasSquareBorder = mc.getResourceManager().getResource(SQUARE_BORDER).isPresent();
        return hasSquareBorder;
    }

    /** The built-in thin square frame: outline, a grey line lit from the top-left, dark inner line. */
    private static void drawSquareFrame(GuiGraphics g, int x0, int y0, int size) {
        int x1 = x0 + size, y1 = y0 + size;
        g.fill(x0 - 3, y0 - 3, x1 + 3, y1 + 3, 0xFF000000);  // outline
        g.fill(x0 - 2, y0 - 2, x1 + 2, y1 + 2, 0xFF8B8B8B);  // grey (shadow side)
        g.fill(x0 - 2, y0 - 2, x1 + 2, y0 - 1, 0xFFE6E6E6);  // light top edge
        g.fill(x0 - 2, y0 - 2, x0 - 1, y1 + 2, 0xFFE6E6E6);  // light left edge
        g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFF373737);  // dark line around the map
    }

    /** The built-in thin round frame: dark inner line, a grey ring lit from the top-left, outline. */
    private static void drawRoundFrame(GuiGraphics g, double cx, double cy, double r, int border) {
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        Matrix4f m = g.pose().last().pose();
        ring(m, cx, cy, r - 0.5, r + 1, 0xFF373737, 0xFF373737);
        ring(m, cx, cy, r + 1, r + border - 1, 0xFFE6E6E6, 0xFF8B8B8B);
        ring(m, cx, cy, r + border - 1, r + border, 0xFF000000, 0xFF000000);
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    /** A ring between two radii, lighter towards the top-left. */
    private static void ring(Matrix4f m, double cx, double cy, double r0, double r1, int light, int dark) {
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLE_STRIP, DefaultVertexFormat.POSITION_COLOR);
        for (int i = 0; i <= ROUND_SEGMENTS; i++) {
            double a = Math.PI * 2 * i / ROUND_SEGMENTS;
            double cos = Math.cos(a), sin = Math.sin(a);
            float k = (float) ((1 + Math.cos(a + Math.PI * 0.75)) / 2); // 1 at the top-left, 0 at the bottom-right
            int c = mix(dark, light, k);
            bb.addVertex(m, (float) (cx + cos * r1), (float) (cy + sin * r1), 0).setColor(c);
            bb.addVertex(m, (float) (cx + cos * r0), (float) (cy + sin * r0), 0).setColor(c);
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
    }

    /**
     * A border picture from a resource pack, drawn over the map's edge. Square: the outer eighth on
     * each side is the frame (corners stay sharp, edges stretch). Round: drawn over the whole minimap.
     */
    private static void drawTexturedBorder(GuiGraphics g, boolean round, int bx, int by, int outer,
                                           int x0, int y0, int size) {
        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, round ? ROUND_BORDER : SQUARE_BORDER);
        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        Matrix4f m = g.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        if (round) {
            quad(bb, m, bx, by, bx + outer, by + outer, 0f, 0f, 1f, 1f);
        } else {
            float[] xs = {bx, x0, x0 + size, bx + outer};
            float[] ys = {by, y0, y0 + size, by + outer};
            float[] us = {0f, CORNER, 1f - CORNER, 1f};
            for (int j = 0; j < 3; j++) {
                for (int i = 0; i < 3; i++) {
                    if (i == 1 && j == 1) continue; // the middle is the map
                    quad(bb, m, xs[i], ys[j], xs[i + 1], ys[j + 1], us[i], us[j], us[i + 1], us[j + 1]);
                }
            }
        }
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    private static void quad(BufferBuilder bb, Matrix4f m, float x0, float y0, float x1, float y1,
                             float u0, float v0, float u1, float v1) {
        bb.addVertex(m, x0, y0, 0).setUv(u0, v0);
        bb.addVertex(m, x0, y1, 0).setUv(u0, v1);
        bb.addVertex(m, x1, y1, 0).setUv(u1, v1);
        bb.addVertex(m, x1, y0, 0).setUv(u1, v0);
    }

    // ---------------------------------------------------------------- things on the map

    /** Mobs, players and items: their faces (like the big map); far-away extras as dots. */
    private static void drawEntities(GuiGraphics g, Minecraft mc, View v, float partial) {
        LocalPlayer me = mc.player;
        record Spot(Entity e, double x, double y, double dist) {}
        List<Spot> spots = new ArrayList<>();
        int margin = ENTITY_ICON / 2 + 1;
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e == me || !e.isAlive() || e.isInvisibleTo(me) || !MapEntities.isShown(e)) continue;
            Vec3 ep = e.getPosition(partial);
            int layer = CaveView.minimapLayer();
            if (layer != CaveView.SURFACE) {
                if (!CaveView.inBand(layer, ep.y)) continue; // cave view: only your cave level
            } else if (!(e instanceof Player) && Math.abs(ep.y - me.getY()) > 32) {
                continue; // far above or below you
            }
            double[] o = v.offset(ep.x, ep.z);
            if (!v.inside(o[0], o[1], margin)) continue;
            spots.add(new Spot(e, v.cx() + o[0], v.cy() + o[1], e.distanceToSqr(me)));
        }
        // Players too far away to be loaded, from the server's positions (drawn first, so nearby things go on top).
        if (IsoMapConfig.SHOW_PLAYERS.get()) {
            long now = System.currentTimeMillis();
            int caveLayer = CaveView.minimapLayer();
            for (RemotePlayers.Remote r : RemotePlayers.toDraw()) {
                double[] rp = r.position(now);
                if (caveLayer != CaveView.SURFACE && !CaveView.inBand(caveLayer, rp[1])) continue;
                double[] o = v.offset(rp[0], rp[2]);
                if (!v.inside(o[0], o[1], margin)) continue;
                double sx = v.cx() + o[0], sy = v.cy() + o[1];
                int ix = (int) Math.floor(sx), iy = (int) Math.floor(sy);
                g.pose().pushPose();
                g.pose().translate(sx - ix, sy - iy, 0); // exact spot, so they glide with the map
                RemotePlayers.drawFace(g, r, ix, iy, ENTITY_ICON, false);
                g.pose().popPose();
            }
        }
        if (spots.isEmpty()) return;
        spots.sort(Comparator.comparingDouble(Spot::dist).reversed()); // far first, so near ones end up on top

        int faces = Math.min(MAX_ENTITY_ICONS, spots.size());
        int firstFace = spots.size() - faces; // the nearest ones (at the end) get faces
        for (int i = 0; i < spots.size(); i++) {
            Spot s = spots.get(i);
            // Draw at the exact spot (including fractions of a pixel), so icons glide with the map
            // instead of hopping from pixel to pixel.
            int ix = (int) Math.floor(s.x()), iy = (int) Math.floor(s.y());
            g.pose().pushPose();
            g.pose().translate(s.x() - ix, s.y() - iy, Z_STEP * (i + 1));
            if (i >= firstFace) {
                MapEntities.drawIconAt(g, s.e(), ix, iy, ENTITY_ICON);
            } else {
                g.fill(ix - 1, iy - 1, ix + 2, iy + 2, 0xFF000000);
                g.fill(ix, iy, ix + 1, iy + 1, 0xFFFFFFFF);
            }
            g.pose().popPose();
        }
        // Item icons leave depth behind; clear it so what's drawn after shows on top as normal.
        g.flush();
        RenderSystem.clear(GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
    }

    /** Waypoint icons: on the map where they are, or on the border when they're further away. Tracked on top. */
    private static void drawWaypoints(GuiGraphics g, View v, int border) {
        Waypoint tracked = Waypoints.canSave() ? Waypoints.tracked() : null;
        // In cave view, waypoints above your cave level (on the surface) are hidden; the tracked one always shows.
        int layer = CaveView.minimapLayer();
        int cut = layer != CaveView.SURFACE ? CaveView.cutHeight(layer) : Integer.MAX_VALUE;
        for (Waypoint w : Waypoints.visible()) {
            if (w != tracked && w.y <= cut + 1) drawWaypoint(g, v, w, false, border);
        }
        if (tracked != null) drawWaypoint(g, v, tracked, true, border);
    }

    private static void drawWaypoint(GuiGraphics g, View v, Waypoint w, boolean tracked, int border) {
        double[] o = v.offset(w.x + 0.5, w.z + 0.5);
        if (!v.inside(o[0], o[1], 4)) o = v.toEdge(o, border / 2.0); // sits on the border
        double sx = v.cx() + o[0], sy = v.cy() + o[1];
        int x = (int) Math.floor(sx), y = (int) Math.floor(sy);
        g.pose().pushPose();
        g.pose().translate(sx - x, sy - y, 0); // exact spot, so it glides with the map
        if (tracked) {
            g.fill(x - 6, y - 6, x + 6, y + 6, 0xFF000000 | TRACKED_COLOUR);
            g.fill(x - 5, y - 5, x + 5, y + 5, 0xE0101010);
        }
        WaypointIcons.draw(g, w.icon, w.colour & 0xFFFFFF, x - 4, y - 4, 8);
        g.pose().popPose();
    }

    /** A red "N" on the border, where north is. */
    private static void drawNorth(GuiGraphics g, Minecraft mc, View v, int border) {
        double[] o = v.toEdge(new double[]{-v.rz(), v.fz()}, border / 2.0); // north (0, -1) turned onto the minimap
        int x = (int) Math.round(v.cx() + o[0]), y = (int) Math.round(v.cy() + o[1]);
        g.drawCenteredString(mc.font, "N", x, y - 4, 0xFFFF5555);
    }

    /** Your arrow in the middle: white with a dark edge, pointing along (dx, dy). */
    private static void drawArrow(GuiGraphics g, double cx, double cy, double dx, double dy) {
        g.flush();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        Matrix4f m = g.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        arrowShape(bb, m, cx, cy, dx, dy, 1.45f, 0xFF000000);
        arrowShape(bb, m, cx, cy, dx, dy, 1.0f, 0xFFFFFFFF);
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    private static void arrowShape(BufferBuilder bb, Matrix4f m, double cx, double cy, double dx, double dy,
                                   float scale, int colour) {
        // Arrow drawn pointing up (-y), then turned to face (dx, dy). "Right" is a quarter turn from that.
        double rx = -dy, ry = dx;
        double[][] pts = {{0, -5}, {-3.5, 4}, {0, 2}, {3.5, 4}}; // tip, left, notch, right
        float[][] s = new float[4][2];
        for (int i = 0; i < 4; i++) {
            double lx = pts[i][0] * scale, ly = pts[i][1] * scale;
            s[i][0] = (float) (cx + lx * rx - ly * dx);
            s[i][1] = (float) (cy + lx * ry - ly * dy);
        }
        bb.addVertex(m, s[0][0], s[0][1], 0).setColor(colour);
        bb.addVertex(m, s[1][0], s[1][1], 0).setColor(colour);
        bb.addVertex(m, s[2][0], s[2][1], 0).setColor(colour);
        bb.addVertex(m, s[0][0], s[0][1], 0).setColor(colour);
        bb.addVertex(m, s[2][0], s[2][1], 0).setColor(colour);
        bb.addVertex(m, s[3][0], s[3][1], 0).setColor(colour);
    }

    private static int mix(int a, int b, float t) {
        int aa = (a >>> 24) & 0xFF, ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int ba = (b >>> 24) & 0xFF, br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        int oa = Math.round(aa + (ba - aa) * t), or = Math.round(ar + (br - ar) * t);
        int og = Math.round(ag + (bg - ag) * t), ob = Math.round(ab + (bb - ab) * t);
        return (oa << 24) | (or << 16) | (og << 8) | ob;
    }
}