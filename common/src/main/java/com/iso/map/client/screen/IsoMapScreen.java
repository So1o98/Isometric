package com.iso.map.client.screen;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.*;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapData;
import com.iso.map.client.render.CloudRenderer;
import com.iso.map.client.render.IsoRenderer;
import com.iso.map.client.render.TileManager;
import com.iso.map.client.waypoint.*;
import com.iso.map.client.zone.Zone;
import com.iso.map.client.zone.ZoneEditScreen;
import com.iso.map.client.zone.Zones;
import com.iso.map.zone.ZoneShape;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import com.iso.map.platform.ClientServices;
import com.iso.map.platform.Services;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;
import com.iso.map.client.render.MapClouds;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.levelgen.Heightmap;
import com.iso.map.client.overlay.Overlays;
import com.iso.map.client.multiplayer.RemotePlayers;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.resources.ResourceLocation;
import com.iso.map.client.render.MapExport;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

public class IsoMapScreen extends Screen {

    /**
     * Possible zoom levels as screen pixels per block. Levels above the sharpest texture size are
     * only used at whole multiples of it, so textures never stretch unevenly.
     */
    private static final double[] ZOOM_CANDIDATES = {2, 2.5, 3, 3.5, 4, 5, 6, 7, 8, 10, 12, 14, 16,
            20, 24, 28, 32, 40, 48, 56, 64, 80, 96, 112, 128};
    private static final String[] FACING = {"north-west", "south-west", "south-east", "north-east"};
    /** How quickly the zoom animation settles (higher = faster). */
    private static final double ZOOM_SPEED = 14.0;
    /** How quickly the map glides to a spot (higher = faster). */
    private static final double GLIDE_SPEED = 10.0;
    /** Frames tiles must be missing before "Updating map..." is shown (stops it blinking). */
    private static final int BUSY_FRAMES_BEFORE_TEXT = 20;
    /** Longest a rotation waits for the new view to be ready before switching anyway. */
    private static final long ROTATE_WAIT_MAX_MS = 700;
    /** How long the old view takes to fade out after a rotation. */
    private static final double ROTATE_FADE_MS = 220;
    /** Size of the player's face icon (GUI pixels). */
    private static final int HEAD_SIZE = 10;
    /** How far in from the map's edge the off-screen arrows sit (GUI pixels). */
    private static final int ARROW_INSET = 17;
    /** How long a short message (like "Copied") stays on screen. */
    private static final long FLASH_MS = 1800;
    /** Background behind the map in cave view (instead of the sky and clouds). */
    private static final int CAVE_BACKGROUND = 0xFF0A0C10;
    /** Where the layer controls sit (top-left of the map area) and their sizes (GUI pixels). */
    private static final int LAYER_X = 6;
    private static final int LAYER_TOGGLE_W = 74;
    private static final int LAYER_ARROW_W = 20;

    // Remembered between openings.
    private static int rotation = 0;
    private static double zoomPx = 16;

    private boolean initialised = false;
    private double camX, camY; // colour-map pixel shown at the centre of the map area
    private int mapTop, mapBottom;

    // Smooth zoom
    private double displayPx = zoomPx; // current (animating) pixels per block
    private boolean zoomAnimating = false;
    private double anchorGX, anchorGY;          // map point that stays under the mouse while zooming
    private double anchorMouseX, anchorMouseY;  // where the mouse was (GUI units)
    private long lastFrameNanos = 0;
    private int busyFrames = 0;

    // Gliding to a spot (the player, a waypoint...)
    private boolean gliding = false;
    private double glideX, glideY;

    // Rotation: wait until the new view is ready, take a snapshot of the old view, switch,
    // then fade the snapshot out over the new view.
    private int pendingRot = -1;          // rotation being got ready, or -1
    private long pendingStartNanos;
    private boolean rotateNextFrame = false; // snapshot taken; switch at the start of the next frame
    private int fadeFromRot = -1;         // old rotation fading out on top, or -1
    private long fadeStartNanos;
    /** A flat picture of the old view (map and clouds) used for the rotation fade. */
    private TextureTarget snapshot;

    // Surface / cave levels: the choice made on this map (AUTO = follow the player), and its buttons.
    private int layerChoice = CaveView.AUTO;
    private Button layerButton, upButton, downButton;

    /** The waypoint (on the map) or arrow (at the edge) under the mouse this frame, or null. */
    private Waypoint hoveredWaypoint;
    private Waypoint hoveredArrow;
    /** The mob, player or item under the mouse this frame, or null. */
    private Entity hoveredEntity;
    /** A faraway player (from the server) under the mouse this frame, or null. */
    private RemotePlayers.Remote hoveredRemote;

    /** An off-screen arrow: where it's drawn and which waypoint it points to. */
    private record ArrowSpot(int x, int y, Waypoint waypoint) {}
    private final List<ArrowSpot> arrowSpots = new ArrayList<>();

    /** The right-click menu, while it's open. */
    private MapContextMenu menu;

    // Drawing a zone: the tool is switched on with Z (or the right-click menu), then each click places a
    // corner. Clicking the first corner again (or pressing Enter) closes the shape. Dragging still moves the map.
    private boolean zoneTool = false;
    /** The corners placed so far: {x, y, z} each. */
    private final List<int[]> lasso = new ArrayList<>();
    /** Height used for corners where nothing is explored yet (the last block clicked). */
    private int lassoY = 64;
    /** Where the left button went down, and whether the mouse has moved far enough since to count as a drag. */
    private double pressX, pressY;
    private boolean pressed, pressDragged;
    /** How far (GUI pixels) the mouse may move during a click before it counts as dragging the map. */
    private static final double CLICK_SLOP = 4;
    /** How close (GUI pixels) to the first corner a click must be to close the shape. */
    private static final double CLOSE_RADIUS = 8;

    /** A short message shown at the bottom of the map for a moment. */
    private String flashText;
    private long flashUntil;

    // How long each part of the map takes per frame (milliseconds, smoothed). Shown with F3 on.
    private double msTiles, msClouds, msMarks;

    public IsoMapScreen() {
        super(Component.literal("Isometric Map"));
    }


    /** The rotation the map was last left at (the background job gets tiles ready for it). */
    public static int currentRotation() {
        return rotation;
    }

    /** The zoom the map was last left at, in screen pixels per block. */
    public static double currentZoom() {
        return zoomPx;
    }

    @Override
    protected void init() {
        mapTop = 20;
        mapBottom = this.height - 32;
        CaveView.setMapOverride(layerChoice); // also when coming back from the waypoint list or settings
        if (!initialised) {
            initialised = true;
            double[] c = playerCam();
            if (c != null) {
                camX = c[0];
                camY = c[1];
            }
        }
        menu = null;
        int by = this.height - 26;
        addRenderableWidget(Button.builder(Component.literal("Centre (C)"), b -> centreOnPlayer())
                .bounds(this.width / 2 - 148, by, 96, 20)
                .build());
        addRenderableWidget(Button.builder(Component.literal("Rotate (R)"), b -> rotate())
                .bounds(this.width / 2 - 48, by, 96, 20)
                .build());
        addRenderableWidget(Button.builder(Component.literal("Waypoints"),
                        b -> this.minecraft.setScreen(new WaypointListScreen(this)))
                .bounds(this.width / 2 + 52, by, 96, 20)
                .build());
        addRenderableWidget(Button.builder(cloudsLabel(), b -> {
            IsoMapConfig.CloudMode[] modes = IsoMapConfig.CloudMode.values();
            IsoMapConfig.MAP_CLOUDS.set(modes[(IsoMapConfig.MAP_CLOUDS.get().ordinal() + 1) % modes.length]);
            IsoMapConfig.MAP_CLOUDS.save();
            b.setMessage(cloudsLabel());
        }).bounds(this.width - 180, by, 88, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Settings"), b -> openSettings())
                .bounds(this.width - 88, by, 80, 20)
                .build());

        // Surface / cave level controls, over the top-left of the map (drawn after the map, so they stay on top).
        int ly = mapTop + 4;
        layerButton = addWidget(Button.builder(Component.literal("Surface (V)"), b -> toggleLayer())
                .bounds(LAYER_X, ly, LAYER_TOGGLE_W, 20)
                .tooltip(Tooltip.create(Component.literal("Switch between the surface and the caves")))
                .build());
        upButton = addWidget(Button.builder(Component.literal("\u25B2"), b -> stepLayer(1))
                .bounds(LAYER_X + LAYER_TOGGLE_W + 2, ly, LAYER_ARROW_W, 20)
                .tooltip(Tooltip.create(Component.literal("Cave level up (Up arrow)")))
                .build());
        downButton = addWidget(Button.builder(Component.literal("\u25BC"), b -> stepLayer(-1))
                .bounds(LAYER_X + LAYER_TOGGLE_W + LAYER_ARROW_W + 4, ly, LAYER_ARROW_W, 20)
                .tooltip(Tooltip.create(Component.literal("Cave level down (Down arrow)")))
                .build());
    }

    private static Component cloudsLabel() {
        String mode = switch (IsoMapConfig.MAP_CLOUDS.get()) {
            case OFF -> "Off";
            case PARTIAL -> "Partial";
            case FULL -> "Full";
        };
        return Component.literal("Clouds: " + mode);
    }




    @Override
    public void removed() {
        super.removed();
        // The map's layer choice only lasts while it's open (also while in the waypoint list or settings,
        // which put it back in init()).
        CaveView.setMapOverride(CaveView.AUTO);
        // Free the snapshot picture's video memory when the map closes.
        if (snapshot != null) {
            snapshot.destroyBuffers();
            snapshot = null;
        }
        fadeFromRot = -1;
        if (rotateNextFrame) {
            rotateNextFrame = false;
            applyRotation();
            fadeFromRot = -1;
        }
    }

    private double guiScale() {
        return this.minecraft.getWindow().getGuiScale();
    }

    /** GUI units per colour-map pixel at the current (animating) zoom. */
    private double zoomGui() {
        return displayPx / 4.0 / guiScale();
    }

    /** Camera position that puts the player in the middle, or null if there's no player. */
    private double[] playerCam() {
        LocalPlayer p = this.minecraft.player;
        if (p == null) return null;
        int y = (int) Math.floor(markerY(p, p.getY()));
        return new double[]{
                IsoRenderer.screenX(p.getBlockX(), p.getBlockZ(), rotation),
                IsoRenderer.screenY(p.getBlockX(), p.getBlockZ(), y - 1, rotation) + 1};
    }

    /**
     * The height to show the player at. Above the ground (flying, jumping, falling) they're shown on the
     * surface right under them, because on this map height moves things up the screen and would make
     * them look like they're somewhere else. On or under the surface, their real height is used.
     */
    private static double markerY(LocalPlayer p, double y) {
        int x = p.getBlockX(), z = p.getBlockZ();
        int top = ExploredMap.columnTop(x, z);
        if (top == MapData.NONE) return y; // not recorded yet
        BlockState topState = ExploredMap.stateAt(x, top, z);
        double ground = (topState != null && !topState.isAir()) ? top + 1 : top; // standing height on top
        return y > ground ? ground : y;
    }

    /** Glides smoothly back to the player. */
    private void centreOnPlayer() {
        double[] c = playerCam();
        if (c == null) return;
        startGlide(c[0], c[1]);
    }


    /** Saves what's on the map screen right now as a PNG (in the background). */
    private void exportImage() {
        menu = null;
        double gs = guiScale();
        int cxPx = (int) Math.round(this.width / 2.0 * gs);
        int cyPx = (int) Math.round((mapTop + mapBottom) / 2.0 * gs);
        TileManager.View v = view(rotation, camX, camY, cxPx, cyPx, 0, (int) Math.round(mapTop * gs),
                (int) Math.round(this.width * gs), (int) Math.round(mapBottom * gs), minY(), maxY());
        flash(MapExport.start(v));
    }

    /** Glides smoothly to a spot in the world (x, z, and the height you'd stand at, y). */
    public void glideTo(int x, int y, int z) {
        startGlide(IsoRenderer.screenX(x, z, rotation), IsoRenderer.screenY(x, z, y - 1, rotation) + 1);
    }

    private void startGlide(double gx, double gy) {
        zoomAnimating = false;
        displayPx = zoomPx;
        glideX = gx;
        glideY = gy;
        gliding = true;
    }

    private void openSettings() {
        Minecraft.getInstance().setScreen(ClientServices.CLIENT.settingsScreen(this));
    }

    /** The world name (singleplayer) or server name (multiplayer), plus the dimension if not the Overworld. */
    private String mapTitle() {
        String name = null;
        if (this.minecraft.getSingleplayerServer() != null) {
            name = this.minecraft.getSingleplayerServer().getWorldData().getLevelName();
        } else if (this.minecraft.getCurrentServer() != null) {
            name = this.minecraft.getCurrentServer().name;
        }
        if (name == null || name.isBlank()) name = "Isometric Map";

        if (this.minecraft.level != null && !this.minecraft.level.dimension().equals(Level.OVERWORLD)) {
            String dim;
            if (this.minecraft.level.dimension().equals(Level.NETHER)) dim = "The Nether";
            else if (this.minecraft.level.dimension().equals(Level.END)) dim = "The End";
            else dim = prettify(this.minecraft.level.dimension().location().getPath());
            name += " - " + dim;
        }
        return name;
    }

    /** "deep_dark_realm" -> "Deep Dark Realm" (for modded dimensions). */
    private static String prettify(String id) {
        StringBuilder out = new StringBuilder();
        for (String word : id.split("[_/]")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.toString();
    }


    /** "minecraft:cherry_grove" -> "Cherry Grove" (in your game's language, also for modded biomes). */
    private static String biomeName(String id) {
        ResourceLocation rl = ResourceLocation.tryParse(id);
        if (rl == null) return id;
        String key = "biome." + rl.getNamespace() + "." + rl.getPath();
        return I18n.exists(key) ? I18n.get(key) : prettify(rl.getPath());
    }

    private int minY() {
        return this.minecraft.level != null ? this.minecraft.level.getMinBuildHeight() : -64;
    }

    private int maxY() {
        return this.minecraft.level != null ? this.minecraft.level.getMaxBuildHeight() : 320;
    }

    // ---------------------------------------------------------------- surface / cave levels

    private int minBand() {
        return Math.floorDiv(minY(), CaveView.BAND);
    }

    private int maxBand() {
        return Math.floorDiv(maxY() - 1, CaveView.BAND);
    }

    /** The cave level you're standing in. */
    private int playerBand() {
        int b = CaveView.currentBand();
        if (b != CaveView.SURFACE) return b;
        return this.minecraft.player != null ? Math.floorDiv(this.minecraft.player.getBlockY(), CaveView.BAND) : 4;
    }


    /** Surface <-> caves (at your level). Not in the Nether, which is always caves. */
    private void toggleLayer() {
        menu = null;
        if (CaveView.hasCeiling()) return;
        if (CaveView.mapLayer() == CaveView.SURFACE) setLayer(Math.min(playerBand(), topCaveBand()), true);
        else setLayer(CaveView.SURFACE, true);
    }

    /** One cave level up (dir = 1) or down (dir = -1). Down from the surface goes to the caves at your level. */
    /**
     * One cave level up (dir = 1) or down (dir = -1). Down from the surface goes to the caves at your level;
     * up past the highest underground level goes back to the surface.
     */
    private void stepLayer(int dir) {
        menu = null;
        int now = CaveView.mapLayer();
        if (now == CaveView.SURFACE) {
            if (dir < 0) setLayer(Math.min(playerBand(), topCaveBand()), true);
            return;
        }
        if (dir > 0 && now + 1 > topCaveBand() && !CaveView.hasCeiling()) {
            setLayer(CaveView.SURFACE, true);
            return;
        }
        int next = Math.max(minBand(), Math.min(maxBand(), now + dir));
        if (next != now) setLayer(next, false);
    }

    /**
     * The highest cave level that's still underground where you are: its cut is below the ground,
     * so it doesn't show the surface. (No limit in the Nether.)
     */
    private int topCaveBand() {
        LocalPlayer p = this.minecraft.player;
        if (CaveView.hasCeiling() || this.minecraft.level == null || p == null) return maxBand();
        int ground = this.minecraft.level.getHeight(Heightmap.Types.MOTION_BLOCKING, p.getBlockX(), p.getBlockZ());
        return Math.max(minBand(), Math.floorDiv(ground - CaveView.cutHeight(0) - 2, CaveView.BAND));
    }

    /**
     * Shows another layer. Switching between surface and caves jumps to you; stepping between cave
     * levels keeps the same spot in the middle of the screen.
     */
    private void setLayer(int layer, boolean recentre) {
        int old = CaveView.mapLayer();
        layerChoice = layer;
        CaveView.setMapOverride(layer);
        int now = CaveView.mapLayer();
        if (now == old) return;
        if (recentre || old == CaveView.SURFACE || now == CaveView.SURFACE) {
            double[] c = playerCam(); // worked out on the new layer
            if (c != null) {
                camX = c[0];
                camY = c[1];
            }
            gliding = false;
            zoomAnimating = false;
            displayPx = zoomPx;
        } else {
            // Things one level lower sit further down the screen: move the camera with them.
            double shift = 2.0 * (CaveView.focusY(old) - CaveView.focusY(now));
            camY += shift;
            if (gliding) glideY += shift;
            if (zoomAnimating) anchorGY += shift;
        }
    }

    /** Keeps the layer buttons' text and which of them can be pressed up to date. */
    private void updateLayerWidgets() {
        int layer = CaveView.mapLayer();
        boolean caves = layer != CaveView.SURFACE;
        layerButton.setMessage(Component.literal(caves ? "Caves (V)" : "Surface (V)"));
        layerButton.active = !CaveView.hasCeiling();
        upButton.active = caves && (layer < maxBand() || !CaveView.hasCeiling()); // at the top, ▲ goes back to the surface
        downButton.active = !caves || layer > minBand();
    }

    /** "Y 0 to 15" beside the arrows, in cave view. */
    private void drawLayerLabel(GuiGraphics graphics) {
        int layer = CaveView.mapLayer();
        if (layer == CaveView.SURFACE) return;
        String text = "Y " + layer * CaveView.BAND + " to " + (layer * CaveView.BAND + CaveView.BAND - 1);
        int x = LAYER_X + LAYER_TOGGLE_W + 2 * LAYER_ARROW_W + 10;
        int y = mapTop + 10;
        graphics.fill(x - 3, y - 3, x + this.font.width(text) + 3, y + 11, 0xA0000000);
        graphics.drawString(this.font, text, x, y, 0xFFFFFF);
    }

    /** The waypoints to show: in cave view, ones above the level you're looking at are hidden (except the tracked one). */
    private List<Waypoint> layerWaypoints() {
        List<Waypoint> all = Waypoints.visible();
        int layer = CaveView.mapLayer();
        if (layer == CaveView.SURFACE) return all;
        int cut = CaveView.cutHeight(layer);
        Waypoint tracked = Waypoints.tracked();
        List<Waypoint> out = new ArrayList<>();
        for (Waypoint w : all) {
            if (w.y <= cut + 1 || w == tracked) out.add(w);
        }
        return out;
    }

    // ---------------------------------------------------------------- zoom levels

    /** The zoom levels that suit the current texture settings, smallest first. */
    private static List<Double> zoomSteps() {
        int max = IsoMapConfig.TEXTURES.get() == IsoMapConfig.TextureMode.OFF ? 4 : TileManager.maxResolution();
        List<Double> steps = new ArrayList<>();
        for (double px : ZOOM_CANDIDATES) {
            if (px <= max || px % max == 0) steps.add(px);
        }
        return steps;
    }

    private static int nearestStep(List<Double> steps, double px) {
        int best = 0;
        for (int i = 1; i < steps.size(); i++) {
            if (Math.abs(Math.log(steps.get(i) / px)) < Math.abs(Math.log(steps.get(best) / px))) best = i;
        }
        return best;
    }

    // ---------------------------------------------------------------- rotation and coordinates

    // Same maths as IsoRenderer.rotI/rotJ, for decimals.
    private static double rotI(double x, double z, int rot) {
        return rot == 1 ? -z : rot == 2 ? -x : rot == 3 ? z : x;
    }

    private static double rotJ(double x, double z, int rot) {
        return rot == 1 ? x : rot == 2 ? -z : rot == 3 ? -x : z;
    }

    /** Rotated grid (i, j) -> world x. */
    private static int worldXOf(int i, int j, int rot) {
        return rot == 1 ? j : rot == 2 ? -i : rot == 3 ? -j : i;
    }

    /** Rotated grid (i, j) -> world z. */
    private static int worldZOf(int i, int j, int rot) {
        return rot == 1 ? -i : rot == 2 ? -j : rot == 3 ? i : j;
    }

    private double pivotY() {
        return this.minecraft.player != null ? this.minecraft.player.getBlockY() - 1 : 64;
    }

    /** The camera position for the same world spot, seen from another rotation. */
    private double[] convertCam(double cX, double cY, int from, int to) {
        double y = pivotY();
        double d = cX / 2.0;
        double s = cY + 2.0 * y;
        double i = (s + d) / 2.0;
        double j = (s - d) / 2.0;

        double wx, wz;
        if (from == 1) { wx = j; wz = -i; }
        else if (from == 2) { wx = -i; wz = -j; }
        else if (from == 3) { wx = -j; wz = i; }
        else { wx = i; wz = j; }

        double ni = rotI(wx, wz, to);
        double nj = rotJ(wx, wz, to);
        return new double[]{(ni - nj) * 2, (ni + nj) - 2.0 * y};
    }

    /** Where the middle of the top of the block a waypoint stands on is, on screen (GUI units). */
    private double[] waypointScreenPos(Waypoint w) {
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double zg = zoomGui();
        double i = rotI(w.x, w.z, rotation), j = rotJ(w.x, w.z, rotation);
        double gx = (i - j) * 2;
        double gy = (i + j) - 2.0 * (w.y - 1) + 1;
        return new double[]{cx + (gx - camX) * zg, cy + (gy - camY) * zg};
    }

    /** True for blocks the mouse can point at (not air, and not tiny things like grass tufts or torches). */
    private static boolean pointable(BlockState s) {
        if (s.isAir()) return false;
        if (!s.getFluidState().isEmpty()) return true;
        return IsoRenderer.kindOf(s) != MapData.KIND_NONE;
    }

    /** Which face of a block the mouse is on. */
    private static final int FACE_TOP = 0, FACE_LEFT = 1, FACE_RIGHT = 2;

    /**
     * The explored block under a point on screen (GUI units): {x, y, z, i, j, face}, or null.
     * Follows the line of sight from the camera down through the recorded blocks, layer by layer,
     * so it finds whatever you're really pointing at, and which face of it.
     */
    private int[] blockAt(double mouseX, double mouseY, int minY, int maxY) {
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double gx = camX + (mouseX - cx) / zoomGui();
        double gy = camY + (mouseY - cy) / zoomGui();
        double a = gx / 2.0;
        for (int y = maxY; y >= minY; y--) {
            // Where the line of sight passes through the top of this layer, in grid units.
            double b = gy + 2.0 * y;
            double ci = (b + a) / 2.0;
            double cj = (b - a) / 2.0;
            int fi = (int) Math.floor(ci);
            int fj = (int) Math.floor(cj);
            double fracI = ci - fi, fracJ = cj - fj;

            // Going down through this layer, the line crosses up to three blocks, nearest first.
            // The first is entered through its top; the others through a side facing the camera.
            int[] hit = check(fi, fj, y, FACE_TOP);
            if (hit != null) return hit;
            if (fracI < fracJ) {
                hit = check(fi - 1, fj, y, FACE_RIGHT);
                if (hit != null) return hit;
                hit = check(fi - 1, fj - 1, y, FACE_LEFT);
            } else if (fracJ < fracI) {
                hit = check(fi, fj - 1, y, FACE_LEFT);
                if (hit != null) return hit;
                hit = check(fi - 1, fj - 1, y, FACE_RIGHT);
            } else {
                hit = check(fi - 1, fj - 1, y, FACE_LEFT); // exactly on a corner
            }
            if (hit != null) return hit;
        }
        return null;
    }

    /** The block at grid (i, j) and height y, if it's something the mouse can point at. */
    private int[] check(int i, int j, int y, int face) {
        int wx = worldXOf(i, j, rotation);
        int wz = worldZOf(i, j, rotation);
        BlockState s = ExploredMap.stateAt(wx, y, wz);
        if (s == null || !pointable(s)) return null;
        return new int[]{wx, y, wz, i, j, face};
    }

    /** Asks for the next 90 degree view. The current view stays until the new one is ready. */
    private void rotate() {
        menu = null;
        fadeFromRot = -1; // skip any fade still running
        gliding = false;
        zoomAnimating = false;
        displayPx = zoomPx;
        pendingRot = ((pendingRot >= 0 ? pendingRot : rotation) + 1) % 4;
        if (!rotateNextFrame) pendingStartNanos = System.nanoTime();
    }

    /** Switches to the waiting rotation, keeping the spot in the middle of the screen in the middle. */
    private void applyRotation() {
        if (pendingRot < 0) return;
        double[] c = convertCam(camX, camY, rotation, pendingRot);
        fadeFromRot = rotation;
        fadeStartNanos = System.nanoTime();
        camX = c[0];
        camY = c[1];
        rotation = pendingRot;
        pendingRot = -1;
    }

    // ---------------------------------------------------------------- right-click menu actions

    /** Opens the right-click menu for the waypoint (or arrow) under the mouse, or for the block under it. */
    private void openMenu(double mouseX, double mouseY) {
        List<MapContextMenu.Entry> entries = new ArrayList<>();
        boolean canTp = canTeleport();
        Waypoint target = hoveredWaypoint != null ? hoveredWaypoint : hoveredArrow;

        if (target != null) {
            Waypoint w = target;
            if (w.linked) { // a waypoint from the other dimension: you can look, but not change it
                entries.add(new MapContextMenu.Entry("Centre map here", () -> glideTo(w.x, w.y, w.z)));
                entries.add(new MapContextMenu.Entry("Copy coordinates", () -> copyCoords(w.x, w.y, w.z)));
                if (canTp) entries.add(new MapContextMenu.Entry("Teleport here", () -> teleport(w.x, w.y, w.z)));
                menu = new MapContextMenu(this.font, w.name, w.colour & 0xFFFFFF, entries,
                        (int) mouseX, (int) mouseY, 0, mapTop, this.width, mapBottom);
                return;
            }
            boolean shown = w.inWorld || w.iconInWorld;
            entries.add(new MapContextMenu.Entry("Edit",
                    () -> this.minecraft.setScreen(new WaypointEditScreen(this, w))));
            entries.add(new MapContextMenu.Entry(shown ? "Hide in world" : "Show in world", () -> {
                w.inWorld = !shown;
                w.iconInWorld = !shown;
                Waypoints.changed();
            }));
            boolean tracking = Waypoints.tracked() == w;
            entries.add(new MapContextMenu.Entry(tracking ? "Stop tracking" : "Track",
                    () -> Waypoints.setTracked(tracking ? null : w)));
            entries.add(new MapContextMenu.Entry("Share in chat", () -> {
                WaypointSharing.share(w);
                flash("Shared " + w.name);
            }));
            entries.add(new MapContextMenu.Entry("Centre map here", () -> glideTo(w.x, w.y, w.z)));
            entries.add(new MapContextMenu.Entry("Copy coordinates", () -> copyCoords(w.x, w.y, w.z)));
            if (canTp) entries.add(new MapContextMenu.Entry("Teleport here", () -> teleport(w.x, w.y, w.z)));
            entries.add(new MapContextMenu.Entry("Delete", () -> confirmDelete(w)));
            menu = new MapContextMenu(this.font, w.name, w.colour & 0xFFFFFF, entries,
                    (int) mouseX, (int) mouseY, 0, mapTop, this.width, mapBottom);
            return;
        }

        int[] hit = blockAt(mouseX, mouseY, minY(), maxY());
        if (hit == null) return;
        int x = hit[0], y = hit[1] + 1, z = hit[2]; // standing on top of the block
        entries.add(new MapContextMenu.Entry("New waypoint here",
                () -> this.minecraft.setScreen(WaypointEditScreen.create(this, x, y, z))));
        // A zone here: change or delete it (only your own).
        Zone zone = zoneAtScreen(mouseX, mouseY);
        if (zone != null && Zones.canEdit(zone)) {
            entries.add(new MapContextMenu.Entry("Edit zone \"" + zone.name + "\"",
                    () -> this.minecraft.setScreen(new ZoneEditScreen(this, zone))));
            entries.add(new MapContextMenu.Entry("Delete zone", () -> confirmDeleteZone(zone)));
        }
        entries.add(new MapContextMenu.Entry("Draw a zone (Z)", this::startZoneTool));
        entries.add(new MapContextMenu.Entry("Centre map here", () -> glideTo(x, y, z)));
        entries.add(new MapContextMenu.Entry("Copy coordinates", () -> copyCoords(x, y, z)));
        if (Services.PLATFORM.isModLoaded("openpartiesandclaims")) addClaimEntries(entries, x, z);
        entries.add(new MapContextMenu.Entry("Export map image (P)", this::exportImage));
        if (canTp) entries.add(new MapContextMenu.Entry("Teleport here", () -> teleport(x, y, z)));
        menu = new MapContextMenu(this.font, "X " + x + "   Y " + y + "   Z " + z, 0xA0A0A0, entries,
                (int) mouseX, (int) mouseY, 0, mapTop, this.width, mapBottom);
    }


    /** "Claim chunk" or "Unclaim chunk" for the chunk under the mouse (with Open Parties and Claims). */
    private void addClaimEntries(List<MapContextMenu.Entry> entries, int x, int z) {
        int cx = x >> 4, cz = z >> 4;
        int action = com.iso.map.client.compat.OpacCompat.claimAction(this.minecraft, cx, cz);
        if (action == com.iso.map.client.compat.OpacCompat.CAN_CLAIM) {
            entries.add(new MapContextMenu.Entry("Claim chunk", () -> {
                String problem = com.iso.map.client.compat.OpacCompat.claim(this.minecraft, cx, cz);
                flash(problem != null ? problem : "Claiming chunk " + cx + ", " + cz + "...");
            }));
        } else if (action == com.iso.map.client.compat.OpacCompat.CAN_UNCLAIM) {
            entries.add(new MapContextMenu.Entry("Unclaim chunk", () -> {
                String problem = com.iso.map.client.compat.OpacCompat.unclaim(this.minecraft, cx, cz);
                flash(problem != null ? problem : "Unclaiming chunk " + cx + ", " + cz + "...");
            }));
        }
    }

    /** True if you're allowed to use /tp here (singleplayer with cheats, or op on a server). */
    private boolean canTeleport() {
        return this.minecraft.player != null && this.minecraft.player.hasPermissions(2);
    }

    private void teleport(int x, int y, int z) {
        LocalPlayer p = this.minecraft.player;
        if (p == null) return;
        p.connection.sendCommand("tp @s " + (x + 0.5) + " " + y + " " + (z + 0.5));
        onClose();
    }

    private void copyCoords(int x, int y, int z) {
        String text = x + " " + y + " " + z;
        this.minecraft.keyboardHandler.setClipboard(text);
        flash("Copied " + text);
    }

    private void confirmDelete(Waypoint w) {
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) Waypoints.remove(w);
            this.minecraft.setScreen(this);
        }, Component.literal("Delete waypoint?"),
                Component.literal("\"" + w.name + "\" will be deleted. This can't be undone.")));
    }

    private void confirmDeleteZone(Zone zone) {
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) Zones.remove(zone);
            this.minecraft.setScreen(this);
        }, Component.literal("Delete zone?"),
                Component.literal("\"" + zone.name + "\" will be deleted. This can't be undone.")));
    }

    private void flash(String text) {
        flashText = text;
        flashUntil = System.currentTimeMillis() + FLASH_MS;
    }

    // ---------------------------------------------------------------- drawing zones

    /** Switches the zone tool on: the next left-button drag draws a zone instead of moving the map. */
    private void startZoneTool() {
        menu = null;
        if (!Zones.canSave()) return;
        if (CaveView.mapLayer() != CaveView.SURFACE) {
            flash("Zones are drawn on the surface view: press V to switch back to it.");
            return;
        }
        zoneTool = true;
        lasso.clear();
        if (this.minecraft.player != null) lassoY = this.minecraft.player.getBlockY() - 1; // until it finds land
    }

    private void stopZoneTool() {
        zoneTool = false;
        lasso.clear();
        pressed = false;
    }

    /**
     * The block for a point on screen while drawing: the explored block under the mouse, or where
     * nothing is explored, the spot at the height the line was last at.
     */
    private int[] lassoBlock(double mouseX, double mouseY) {
        int[] hit = blockAt(mouseX, mouseY, minY(), maxY());
        if (hit != null) {
            lassoY = hit[1];
            return new int[]{hit[0], hit[1], hit[2]};
        }
        // Where the line of sight from the camera meets the flat level lassoY (the same maths as blockAt).
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double gx = camX + (mouseX - cx) / zoomGui();
        double gy = camY + (mouseY - cy) / zoomGui();
        double b = gy + 2.0 * lassoY;
        int i = (int) Math.floor((b + gx / 2.0) / 2.0);
        int j = (int) Math.floor((b - gx / 2.0) / 2.0);
        return new int[]{worldXOf(i, j, rotation), lassoY, worldZOf(i, j, rotation)};
    }

    /** A click while drawing a zone: closes the shape if it's on the first corner, otherwise adds a corner. */
    private void zoneClick(double mouseX, double mouseY) {
        if (nearFirstCorner(mouseX, mouseY)) {
            finishLasso();
            return;
        }
        int[] b = lassoBlock(mouseX, mouseY);
        if (!lasso.isEmpty()) {
            int[] last = lasso.get(lasso.size() - 1);
            if (last[0] == b[0] && last[2] == b[2]) return; // same block as the last corner
        }
        if (lasso.size() >= ZoneShape.MAX_POINTS) return;
        lasso.add(b);
    }

    /** Takes back the last corner (right-click or Backspace). Returns false if there was none. */
    private boolean undoCorner() {
        if (lasso.isEmpty()) return false;
        lasso.remove(lasso.size() - 1);
        return true;
    }

    /** True when there are enough corners to close the shape and the mouse is on the first one. */
    private boolean nearFirstCorner(double mouseX, double mouseY) {
        if (lasso.size() < 3) return false;
        double[] p = cornerOnScreen(lasso.get(0));
        double dx = mouseX - p[0], dy = mouseY - p[1];
        return dx * dx + dy * dy <= CLOSE_RADIUS * CLOSE_RADIUS;
    }

    /** Where a corner {x, y, z} is on screen: the middle of the block's top face (GUI units). */
    private double[] cornerOnScreen(int[] p) {
        double zg = zoomGui();
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        int i = IsoRenderer.rotI(p[0], p[2], rotation);
        int j = IsoRenderer.rotJ(p[0], p[2], rotation);
        return new double[]{cx + ((i - j) * 2 - camX) * zg, cy + (i + j - 2.0 * p[1] + 1 - camY) * zg};
    }

    /** Joins the last corner back to the first, works out the zone, and opens the window to name it. */
    private void finishLasso() {
        // The corners as clicked (with their heights), leaving out any clicked twice in a row.
        List<int[]> corners = new ArrayList<>();
        for (int[] p : lasso) {
            if (!corners.isEmpty()) {
                int[] last = corners.get(corners.size() - 1);
                if (last[0] == p[0] && last[2] == p[2]) continue;
            }
            corners.add(p);
        }
        if (corners.size() > 1) {
            int[] first = corners.get(0), last = corners.get(corners.size() - 1);
            if (first[0] == last[0] && first[2] == last[2]) corners.remove(corners.size() - 1);
        }
        stopZoneTool();
        if (corners.size() < 3) {
            flash("A zone needs at least 3 corners.");
            return;
        }
        int[] outline = new int[corners.size() * 2];
        int[] heights = new int[corners.size()];
        for (int k = 0; k < corners.size(); k++) {
            outline[2 * k] = corners.get(k)[0];
            outline[2 * k + 1] = corners.get(k)[2];
            heights[k] = corners.get(k)[1];
        }
        if (!ZoneShape.isValidOutline(outline)) {
            flash("Too big for a zone (at most " + ZoneShape.MAX_SIZE + " blocks across).");
            return;
        }
        this.minecraft.setScreen(ZoneEditScreen.create(this, outline, heights));
    }

    /** A zone as it's drawn on screen this frame: its corners (GUI units). */
    private record ZoneOnScreen(Zone zone, double[] xs, double[] ys) {}

    /** The zones drawn this frame, for finding the one under the mouse. */
    private final List<ZoneOnScreen> zonesOnScreen = new ArrayList<>();

    /**
     * Draws every zone as the shape you clicked: straight lines between its corners (each at the height
     * it was clicked), filled with its colour, over everything (trees, cliffs...), like when drawing it.
     */
    private void drawZones(GuiGraphics graphics) {
        zonesOnScreen.clear();
        if (CaveView.mapLayer() != CaveView.SURFACE) return; // zones are on the surface view
        int fallback = this.minecraft.player != null ? this.minecraft.player.getBlockY() - 1 : 64;
        for (Zone zone : Zones.visible()) {
            int n = zone.corners();
            if (n < 3) continue;
            double[] xs = new double[n], ys = new double[n];
            double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE, minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
            for (int k = 0; k < n; k++) {
                int x = zone.points[2 * k], z = zone.points[2 * k + 1];
                double[] p = cornerOnScreen(new int[]{x, zone.heightOf(k, groundGuess(x, z, fallback)), z});
                xs[k] = p[0];
                ys[k] = p[1];
                minX = Math.min(minX, p[0]);
                maxX = Math.max(maxX, p[0]);
                minY = Math.min(minY, p[1]);
                maxY = Math.max(maxY, p[1]);
            }
            if (maxX < 0 || minX > this.width || maxY < mapTop || minY > mapBottom) continue; // off screen
            zonesOnScreen.add(new ZoneOnScreen(zone, xs, ys));
            int rgb = zone.colour & 0xFFFFFF;
            int fill = (ZONE_FILL_ALPHA << 24) | rgb, edge = (ZONE_EDGE_ALPHA << 24) | rgb;
            int yFrom = Math.max(mapTop, (int) Math.floor(minY)), yTo = Math.min(mapBottom, (int) Math.ceil(maxY));
            graphics.drawManaged(() -> {
                fillPolygon(graphics, xs, ys, yFrom, yTo, fill);
                for (int k = 0; k < n; k++) {
                    int m = (k + 1) % n;
                    thickLine(graphics, new double[]{xs[k], ys[k]}, new double[]{xs[m], ys[m]}, edge);
                }
            });
        }
    }

    /** How see-through a zone's fill and outline are (0 = invisible, 255 = solid). */
    private static final int ZONE_FILL_ALPHA = 0x50, ZONE_EDGE_ALPHA = 0xE0;

    /** For zones saved before corner heights were kept: the ground of that chunk, if it's been seen. */
    private static int groundGuess(int x, int z, int fallback) {
        int g = ExploredMap.chunkGround(x >> 4, z >> 4);
        return g == MapData.NONE ? fallback : g;
    }

    /** Fills a shape (corners xs/ys, GUI units) row by row, between rows yFrom and yTo. */
    private static void fillPolygon(GuiGraphics graphics, double[] xs, double[] ys, int yFrom, int yTo, int colour) {
        int n = xs.length;
        double[] cross = new double[n];
        for (int y = yFrom; y < yTo; y++) {
            double row = y + 0.5;
            int count = 0;
            for (int k = 0; k < n; k++) {
                int m = (k + 1) % n;
                double ay = ys[k], by = ys[m];
                if ((ay <= row && by > row) || (by <= row && ay > row)) {
                    cross[count++] = xs[k] + (row - ay) / (by - ay) * (xs[m] - xs[k]);
                }
            }
            Arrays.sort(cross, 0, count);
            for (int c = 0; c + 1 < count; c += 2) {
                int xa = (int) Math.round(cross[c]), xb = (int) Math.round(cross[c + 1]);
                if (xb > xa) graphics.fill(xa, y, xb, y + 1, colour);
            }
        }
    }

    /** The zone drawn on top under a point on screen, or null. */
    private Zone zoneAtScreen(double mx, double my) {
        for (int k = zonesOnScreen.size() - 1; k >= 0; k--) {
            ZoneOnScreen z = zonesOnScreen.get(k);
            if (insidePolygon(z.xs(), z.ys(), mx, my)) return z.zone();
        }
        return null;
    }

    /** True if a point is inside a shape (the usual "count the edges crossed" rule). */
    private static boolean insidePolygon(double[] xs, double[] ys, double px, double py) {
        boolean in = false;
        for (int k = 0, m = xs.length - 1; k < xs.length; m = k++) {
            if ((ys[k] > py) != (ys[m] > py) && px < (xs[m] - xs[k]) * (py - ys[k]) / (ys[m] - ys[k]) + xs[k]) {
                in = !in;
            }
        }
        return in;
    }

    /** The corners and edges placed so far, the next edge following the mouse, and a hint while the tool is on. */
    private void drawLasso(GuiGraphics graphics, int mouseX, int mouseY) {
        if (!zoneTool) return;
        String hint = lasso.isEmpty()
                ? "Drawing a zone: click to place corners. Drag to move the map, Esc to cancel."
                : lasso.size() < 3
                ? "Keep clicking to place corners. Right-click takes the last one back."
                : "Click the first corner (or press Enter) to finish the zone.";
        graphics.drawCenteredString(this.font, hint, this.width / 2, mapBottom - 14, 0xFFFF55);
        if (lasso.isEmpty()) return;

        int n = lasso.size();
        double[][] pts = new double[n][];
        for (int k = 0; k < n; k++) pts[k] = cornerOnScreen(lasso.get(k));
        boolean closing = nearFirstCorner(mouseX, mouseY);
        // The next edge: to the first corner when closing, otherwise to the block under the mouse.
        double[] next = closing ? pts[0] : cornerOnScreen(lassoBlock(mouseX, mouseY));

        graphics.drawManaged(() -> {
            for (int k = 1; k < n; k++) thickLine(graphics, pts[k - 1], pts[k], 0xF0FFFFFF);
            thickLine(graphics, pts[n - 1], next, closing ? 0xF055FF55 : 0x90FFFFFF);
            // Corners as small squares; the first one grows and turns green when a click would close the shape.
            for (int k = n - 1; k >= 0; k--) {
                boolean first = k == 0;
                int r = first && closing ? 4 : first ? 3 : 2;
                int sx = (int) pts[k][0], sy = (int) pts[k][1];
                int fill = first ? (closing ? 0xFF55FF55 : 0xFFFFFF55) : 0xFFFFFFFF;
                graphics.fill(sx - r - 1, sy - r - 1, sx + r + 2, sy + r + 2, 0xFF000000);
                graphics.fill(sx - r, sy - r, sx + r + 1, sy + r + 1, fill);
            }
        });
    }

    /** A two-pixel-thick line between two points (GUI units). */
    private static void thickLine(GuiGraphics graphics, double[] a, double[] b, int colour) {
        line(graphics, a[0], a[1], b[0], b[1], colour);
        line(graphics, a[0] + 1, a[1], b[0] + 1, b[1], colour);
    }

    // ---------------------------------------------------------------- rotation snapshot

    /**
     * Copies the finished map area (tiles and clouds) as it is on screen right now into one flat
     * picture, so it can be faded out as a whole after rotating.
     */
    private void captureSnapshot() {
        RenderTarget main = this.minecraft.getMainRenderTarget();
        int w = main.width, h = main.height;
        if (snapshot == null) {
            snapshot = new TextureTarget(w, h, false, Minecraft.ON_OSX);
        } else if (snapshot.width != w || snapshot.height != h) {
            snapshot.resize(w, h, Minecraft.ON_OSX);
        }

        // Copy the screen's pixels into the snapshot (only the map area: the map's clip box is still on).
        GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, main.frameBufferId);
        GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, snapshot.frameBufferId);
        GlStateManager._glBlitFrameBuffer(0, 0, w, h, 0, 0, w, h, GL11.GL_COLOR_BUFFER_BIT, GL11.GL_NEAREST);

        // Make the picture fully solid, so it fades evenly everywhere.
        snapshot.bindWrite(false);
        RenderSystem.colorMask(false, false, false, true);
        RenderSystem.clearColor(0f, 0f, 0f, 1f);
        RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT, Minecraft.ON_OSX);
        RenderSystem.colorMask(true, true, true, true);
        main.bindWrite(true);
    }

    /** Draws the snapshot over the map area, see-through by the given amount (1 = solid). */
    private void drawSnapshot(GuiGraphics graphics, float alpha) {
        if (snapshot == null) return;
        graphics.flush(); // draw everything queued so far first, so the snapshot goes on top

        double gs = guiScale();
        float w = (float) (snapshot.width / gs);
        float h = (float) (snapshot.height / gs);

        RenderSystem.setShader(GameRenderer::getPositionTexShader);
        RenderSystem.setShaderTexture(0, snapshot.getColorTextureId());
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1f, 1f, 1f, alpha);

        // The picture covers the whole window pixel for pixel; the map's clip box keeps it to the map area.
        // (Pictures taken from the screen are stored upside down, hence the flipped V.)
        Matrix4f m = graphics.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
        bb.addVertex(m, 0, 0, 0).setUv(0f, 1f);
        bb.addVertex(m, 0, h, 0).setUv(0f, 0f);
        bb.addVertex(m, w, h, 0).setUv(1f, 0f);
        bb.addVertex(m, w, 0, 0).setUv(1f, 1f);
        BufferUploader.drawWithShader(bb.buildOrThrow());

        RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }

    // ---------------------------------------------------------------- animation

    /** Moves the animated zoom and the glide towards their targets. */
    private void updateAnimations() {
        long now = System.nanoTime();
        double dt = lastFrameNanos == 0 ? 0 : Math.min(0.1, (now - lastFrameNanos) / 1e9);
        lastFrameNanos = now;

        if (gliding) {
            double t = 1 - Math.exp(-dt * GLIDE_SPEED);
            camX += (glideX - camX) * t;
            camY += (glideY - camY) * t;
            if (Math.abs(glideX - camX) < 0.05 && Math.abs(glideY - camY) < 0.05) {
                camX = glideX;
                camY = glideY;
                gliding = false;
            }
        }

        if (!zoomAnimating) return;
        double target = zoomPx;
        double t = 1 - Math.exp(-dt * ZOOM_SPEED);
        double logNow = Math.log(displayPx);
        displayPx = Math.exp(logNow + (Math.log(target) - logNow) * t);
        if (Math.abs(Math.log(displayPx / target)) < 0.01) {
            displayPx = target; // settled: back to exact scaling
            zoomAnimating = false;
        }

        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        camX = anchorGX - (anchorMouseX - cx) / zoomGui();
        camY = anchorGY - (anchorMouseY - cy) / zoomGui();
    }

    private TileManager.View view(int rot, double cX, double cY, int cxPx, int cyPx,
                                  int l, int t, int r, int b, int minY, int maxY) {
        return new TileManager.View(rot, cX, cY, displayPx, cxPx, cyPx, l, t, r, b, minY, maxY);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        super.render(graphics, mouseX, mouseY, partialTick);
        updateAnimations();

        // The snapshot of the old view was taken last frame: switch to the new view now.
        if (rotateNextFrame) {
            rotateNextFrame = false;
            applyRotation();
        }

        long tTiles = System.nanoTime();
        TileManager.beginFrame();
        long tilesNs = System.nanoTime() - tTiles;
        long cloudsNs = 0;

        long now = System.nanoTime();
        double gs = guiScale();
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double time = now / 1e9;
        int minY = minY();
        int maxY = maxY();
        boolean caves = CaveView.mapLayer() != CaveView.SURFACE;
        boolean clouds = IsoMapConfig.CLOUDS.get() && !caves;
        CloudRenderer.Sky sky = this.minecraft.level != null
                ? CloudRenderer.sky(this.minecraft.level, partialTick) : null;

        int cxPx = (int) Math.round(cx * gs);
        int cyPx = (int) Math.round(cy * gs);
        int l = 0;
        int t = (int) Math.round(mapTop * gs);
        int r = (int) Math.round(this.width * gs);
        int b = (int) Math.round(mapBottom * gs);

        // A rotation waiting to happen: get its view ready. Once it is, this frame's finished
        // map is kept as a snapshot and the switch happens at the start of the next frame.
        boolean captureThisFrame = false;
        if (pendingRot >= 0) {
            long t0 = System.nanoTime();
            double[] pc = convertCam(camX, camY, rotation, pendingRot);
            TileManager.DrawStats ps = TileManager.draw(null,
                    view(pendingRot, pc[0], pc[1], cxPx, cyPx, l, t, r, b, minY, maxY), zoomPx, true);
            if (ps.missing() == 0 || (now - pendingStartNanos) / 1e6 > ROTATE_WAIT_MAX_MS) {
                captureThisFrame = true;
            }
            tilesNs += System.nanoTime() - t0;
        }

        graphics.enableScissor(0, mapTop, this.width, mapBottom);

        // 1. Behind the map: in cave view plain darkness; otherwise the sky and the cloud layer
        //    (which shows wherever nothing is explored).
        long t1 = System.nanoTime();
        if (caves) {
            graphics.fill(0, mapTop, this.width, mapBottom, CAVE_BACKGROUND);
            TileManager.setTint(1f, 1f, 1f);
        } else if (sky != null) {
            CloudRenderer.drawBackground(graphics, sky, 0, mapTop, this.width, mapBottom);
            if (clouds) {
                CloudRenderer.drawLayer(graphics, sky, 0, mapTop, this.width, mapBottom, camX, camY, zoomGui(), time);
            }
            TileManager.setTint(sky.tintR(), sky.tintG(), sky.tintB());
        } else {
            TileManager.setTint(1f, 1f, 1f);
        }
        graphics.flush();
        cloudsNs += System.nanoTime() - t1;

        // 2. The map tiles, in real screen pixels so every texture pixel lands exactly on screen pixels.
        long t2 = System.nanoTime();
        graphics.pose().pushPose();
        graphics.pose().scale((float) (1.0 / gs), (float) (1.0 / gs), 1f);
        TileManager.DrawStats stats = TileManager.draw(graphics,
                view(rotation, camX, camY, cxPx, cyPx, l, t, r, b, minY, maxY), zoomPx, true);

        if (!zoomAnimating && !gliding && pendingRot < 0 && fadeFromRot < 0) {
            prefetch(cxPx, cyPx, l, t, r, b, minY, maxY);
        }
        graphics.pose().popPose();
        TileManager.endFrame();
        graphics.flush();
        tilesNs += System.nanoTime() - t2;

        // Zones: each drawn as the shape you clicked, over the map.
        drawZones(graphics);

        // 3. Cloud puffs rolling over the edges of explored land (not in cave view).
        long t3 = System.nanoTime();
        if (sky != null && clouds) {
            CloudRenderer.drawEdgePuffs(graphics, sky, rotation, camX, camY, zoomGui(), cx, cy,
                    0, mapTop, this.width, mapBottom, minY, maxY, time);
        }

        // 3b. The game's real clouds drifting over the map, with their shadows on the land (not in cave view).
        if (!caves) {
            MapClouds.draw(graphics, rotation, camX, camY, zoomGui(), 0, mapTop, this.width, mapBottom, partialTick);
        }
        graphics.flush();
        cloudsNs += System.nanoTime() - t3;

        // Keep this finished view (map and clouds together) for the rotation fade.
        if (captureThisFrame) {
            graphics.flush();
            captureSnapshot();
            rotateNextFrame = true;
        }

        // Just rotated: the snapshot of the old view fades out on top of the new one.
        if (fadeFromRot >= 0) {
            double f = (now - fadeStartNanos) / 1e6 / ROTATE_FADE_MS;
            if (f >= 1 || snapshot == null) {
                fadeFromRot = -1;
            } else {
                drawSnapshot(graphics, (float) (1 - f * f * (3 - 2 * f)));
            }
        }

        // 4. Mobs, waypoints, arrows to off-screen waypoints, the block under the mouse, and the player.
        // While the right-click menu is open, nothing else reacts to the mouse.
        long t4 = System.nanoTime();
        int hx = menu == null ? mouseX : -10000, hy = menu == null ? mouseY : -10000;
        boolean steady = fadeFromRot < 0 && pendingRot < 0;
        boolean showWaypoints = steady && IsoMapConfig.SHOW_WAYPOINTS_ON_MAP.get();
        hoveredWaypoint = null;
        hoveredArrow = null;
        hoveredEntity = null;
        hoveredRemote = null;
        arrowSpots.clear();
        // Mobs, other players and items (under the waypoints, so waypoints stay on top).
        if (steady && IsoMapConfig.SHOW_ENTITIES.get()) {
            hoveredEntity = MapEntities.draw(graphics, rotation, camX, camY, zoomGui(), cx, cy,
                    0, mapTop, this.width, mapBottom, partialTick, hx, hy);
            // Players too far away to be loaded, from the server's positions.
            if (IsoMapConfig.SHOW_PLAYERS.get()) {
                hoveredRemote = RemotePlayers.drawOnMap(graphics, rotation, camX, camY, zoomGui(), cx, cy,
                        0, mapTop, this.width, mapBottom, hx, hy);
                if (hoveredRemote != null) hoveredEntity = null;
            }
        }
        if (showWaypoints) {
            hoveredWaypoint = drawWaypoints(graphics, hx, hy, time);
        }
        int[] hovered = null;
        if (hy >= mapTop && hy < mapBottom && steady && hoveredWaypoint == null && hoveredEntity == null
                && hoveredRemote == null) {
            hovered = blockAt(hx, hy, minY, maxY);
            if (hovered != null) drawHighlight(graphics, hovered[3], hovered[4], hovered[1], hovered[5]);
        }
        // Text from other mods' areas (e.g. "Level 10-15") for the block under the mouse.
        Component overlayTip = null;
        if (hovered != null && Overlays.any(true) && this.minecraft.level != null
                && CaveView.mapLayer() == CaveView.SURFACE) {
            overlayTip = Overlays.tooltip(this.minecraft.level.dimension(), hovered[0], hovered[2]);
        }
        if (overlayTip == null && menu == null && !zoneTool) {
            Zone underMouse = zoneAtScreen(mouseX, mouseY);
            if (underMouse != null) overlayTip = Component.literal(underMouse.name);
        }
        drawLasso(graphics, mouseX, mouseY);
        drawPlayer(graphics, partialTick);
        if (showWaypoints && IsoMapConfig.OFFSCREEN_ARROWS.get()) {
            hoveredArrow = drawOffscreenArrows(graphics, hx, hy);
            if (hoveredArrow != null) hovered = null;
        }
        drawFlash(graphics);
        graphics.flush();
        long marksNs = System.nanoTime() - t4;
        graphics.disableScissor();

        // The surface / cave level controls, on top of the map.
        updateLayerWidgets();
        layerButton.render(graphics, mouseX, mouseY, partialTick);
        upButton.render(graphics, mouseX, mouseY, partialTick);
        downButton.render(graphics, mouseX, mouseY, partialTick);
        drawLayerLabel(graphics);

        // Text on top.
        graphics.drawCenteredString(this.font, mapTitle(), this.width / 2, 6, 0xFFFFFF);
        busyFrames = stats.missing() > 0 ? busyFrames + 1 : 0;
        if (stats.drawn() == 0 && stats.missing() == 0 && pendingRot < 0 && fadeFromRot < 0) {
            graphics.drawCenteredString(this.font, "Nothing explored here yet.", this.width / 2, (int) cy + 20, 0xFFFFFF);
        }
        if (MapExport.isRunning()) {
            graphics.drawString(this.font, "Exporting image... " + MapExport.progressPercent() + "%", 8, 6, 0xFFD24A);
        } else if (busyFrames > BUSY_FRAMES_BEFORE_TEXT) {
            graphics.drawString(this.font, "Updating map...", 8, 6, 0xAAAAAA);
        }

        // With F3 on: frames per second, and how long each part of the map takes.
        msTiles = msTiles * 0.9 + tilesNs / 1e6 * 0.1;
        msClouds = msClouds * 0.9 + cloudsNs / 1e6 * 0.1;
        msMarks = msMarks * 0.9 + marksNs / 1e6 * 0.1;
        if (this.minecraft.getDebugOverlay().showDebugScreen()) {
            String perf = this.minecraft.getFps() + " FPS   tiles " + String.format("%.1f", msTiles)
                    + " ms   clouds " + String.format("%.1f", msClouds)
                    + " ms   markers " + String.format("%.1f", msMarks) + " ms";
            graphics.drawString(this.font, perf, 8, mapTop + 30, 0xFFFF55);
        }

        String zoomText = "Zoom " + Math.round(zoomPx / 16.0 * 100) + "%";
        graphics.drawString(this.font, zoomText, this.width - this.font.width(zoomText) - 8, 6, 0xAAAAAA);
        // The biome under the mouse, in the top bar next to the zoom.
        if (hovered != null) {
            String biome = ExploredMap.biomeAt(hovered[0], hovered[2]);
            if (biome != null) {
                String text = biomeName(biome);
                int x = this.width - this.font.width(zoomText) - 20 - this.font.width(text);
                graphics.drawString(this.font, text, x, 6, 0xFFFFFF);
            }
        }
        graphics.drawString(this.font, "Facing " + FACING[rotation], 8, this.height - 27, 0xAAAAAA);
        String coords = hovered != null
                ? "X " + hovered[0] + "   Y " + hovered[1] + "   Z " + hovered[2]
                : "";
        graphics.drawString(this.font, coords, 8, this.height - 15, 0xFFFFFF);

        if (menu != null) {
            menu.render(graphics, this.font, mouseX, mouseY);
        } else if (hoveredArrow != null) {
            drawWaypointTooltip(graphics, hoveredArrow, mouseX, mouseY, true);
        } else if (hoveredWaypoint != null) {
            drawWaypointTooltip(graphics, hoveredWaypoint, mouseX, mouseY, false);
        } else if (hoveredEntity != null) {
            MapEntities.drawTooltip(graphics, this.font, hoveredEntity, mouseX, mouseY);
        } else if (hoveredRemote != null) {
            RemotePlayers.drawTooltip(graphics, this.font, hoveredRemote, mouseX, mouseY);
        } else if (overlayTip != null) {
            graphics.renderTooltip(this.font, overlayTip, mouseX, mouseY);
        }
    }

    /** The short message (like "Copied ..."), fading out at the end. */
    private void drawFlash(GuiGraphics graphics) {
        if (flashText == null) return;
        long left = flashUntil - System.currentTimeMillis();
        if (left <= 0) {
            flashText = null;
            return;
        }
        float alpha = Math.min(1f, left / 400f);
        int a = Math.max(8, Math.round(alpha * 255)); // text with almost no alpha would show fully solid
        int w = this.font.width(flashText);
        int x = this.width / 2, y = mapBottom - 18;
        graphics.fill(x - w / 2 - 5, y - 4, x + w / 2 + 5, y + 12, (Math.round(alpha * 0xB0) << 24));
        graphics.drawCenteredString(this.font, flashText, x, y, (a << 24) | 0xFFFFFF);
    }

    // ---------------------------------------------------------------- waypoints on the map

    /** Draws every waypoint on screen (furthest back first). Returns the one under the mouse, or null. */
    private Waypoint drawWaypoints(GuiGraphics graphics, int mouseX, int mouseY, double time) {
        List<Waypoint> list = layerWaypoints();
        if (list.isEmpty()) return null;
        double zg = zoomGui();
        double block = zg * 4; // GUI units across one block
        int beamH = (int) Math.round(Math.max(26, Math.min(70, block * 6)));
        int poleH = (int) Math.round(Math.max(28, Math.min(64, block * 6)));
        // Markers shrink a little when zoomed far out (so groups don't pile up), times the size setting.
        float ms = (float) (Math.max(0.8, Math.min(1.0, 0.7 + block * 0.1))
                * IsoMapConfig.MAP_MARKER_SIZE.get() / 100.0);

        // {screen x, screen y, index}
        List<double[]> placed = new ArrayList<>();
        for (int n = 0; n < list.size(); n++) {
            double[] pos = waypointScreenPos(list.get(n));
            double px = pos[0], py = pos[1];
            if (px < -40 || px > this.width + 40 || py < mapTop - 20 || py > mapBottom + beamH + 40) continue;
            placed.add(new double[]{px, py, n});
        }
        placed.sort(Comparator.comparingDouble(p -> p[1])); // back to front

        Waypoint hovered = null;
        if (mouseY >= mapTop && mouseY < mapBottom) {
            for (double[] p : placed) { // the front-most one under the mouse wins
                Waypoint w = list.get((int) p[2]);
                int[] ic = iconCentre(p[0], p[1], w.isFlag() ? poleH : beamH, w.isFlag());
                double icx = p[0] + (ic[0] - p[0]) * ms, icy = p[1] + (ic[1] - p[1]) * ms;
                if (Math.abs(mouseX - icx) <= 11 * ms && Math.abs(mouseY - icy) <= 10 * ms) hovered = w;
            }
        }
        for (double[] p : placed) {
            Waypoint w = list.get((int) p[2]);
            graphics.pose().pushPose();
            graphics.pose().translate(p[0], p[1], 0);
            graphics.pose().scale(ms, ms, 1f);
            graphics.pose().translate(-p[0], -p[1], 0);
            if (w.isFlag()) drawFlagMarker(graphics, w, p[0], p[1], poleH, block, time, w == hovered);
            else drawBeamMarker(graphics, w, p[0], p[1], beamH, block, time, w == hovered);
            graphics.pose().popPose();
        }
        return hovered;
    }

    /** Where a waypoint's icon sits on screen {x, y} (its middle). Also where the mouse can pick it. */
    private static int[] iconCentre(double px, double py, int height, boolean flag) {
        int x = (int) Math.round(px), y = (int) Math.round(py);
        // Beam: just above the top of the beam. Flag: in the middle of the cloth.
        return flag ? new int[]{x + 13, y - height + 9} : new int[]{x, y - height - 10};
    }

    /** Beam style: a glow on the ground, a glowing beam, and the icon (and name) at the top. */
    private void drawBeamMarker(GuiGraphics g, Waypoint w, double px, double py, int beamH,
                                double block, double time, boolean hovered) {
        int c = w.colour & 0xFFFFFF;
        float pulse = (float) (0.8 + 0.2 * Math.sin(time * 2.5 + (w.x * 31 + w.z * 17) * 0.1));
        int x = (int) Math.round(px), y = (int) Math.round(py);

        // A soft glow on the ground: a flat diamond over the top of the block.
        int hw = (int) Math.max(3, Math.round(block * 0.75));
        int hh = Math.max(2, hw / 2);
        for (int r = -hh; r <= hh; r++) {
            int span = (int) Math.round(hw * (1 - Math.abs(r) / (double) (hh + 1)));
            if (span <= 0) continue;
            g.fill(x - span, y + r, x + span, y + r + 1, argb(c, 0.35f * pulse));
        }

        // The beam: a wide soft glow with a bright core, fading towards the top.
        int top = y - beamH;
        int glowW = (int) Math.max(2, Math.round(block * 0.3));
        int coreW = (int) Math.max(1, Math.round(block * 0.1));
        g.fillGradient(x - glowW, top, x + glowW, y, argb(c, 0.05f), argb(c, 0.4f * pulse));
        int core = mix(c, 0xFFFFFF, 0.5f);
        g.fillGradient(x - coreW, top, x + coreW, y, argb(core, 0.25f), argb(core, 0.95f));

        // The icon at the top (in a frame if that's on, or while hovered), and the name above it.
        int[] ic = iconCentre(px, py, beamH, false);
        int ix = ic[0], iy = ic[1];
        boolean frame = IsoMapConfig.ICON_FRAME_ON_MAP.get() || hovered;
        if (frame) {
            g.fill(ix - 10, iy - 10, ix + 10, iy + 10, hovered ? 0xFFFFFFFF : argb(c, 1f));
            g.fill(ix - 9, iy - 9, ix + 9, iy + 9, 0xC0101010);
        }
        WaypointIcons.draw(g, w.icon, c, ix - 8, iy - 8, 16);
        if (hovered || block >= 8) g.drawCenteredString(this.font, w.name, ix, iy - (frame ? 21 : 19), c);
    }

    /** Flag style: a pole planted on the block, with a rippling cloth carrying the icon. */
    private void drawFlagMarker(GuiGraphics g, Waypoint w, double px, double py, int poleH,
                                double block, double time, boolean hovered) {
        int c = w.colour & 0xFFFFFF;
        int x = (int) Math.round(px), y = (int) Math.round(py);

        // A small shadow where the pole stands.
        int hw = (int) Math.max(3, Math.round(block * 0.5));
        int hh = Math.max(1, hw / 2);
        for (int r = -hh; r <= hh; r++) {
            int span = (int) Math.round(hw * (1 - Math.abs(r) / (double) (hh + 1)));
            if (span <= 0) continue;
            g.fill(x - span, y + r, x + span, y + r + 1, 0x50000000);
        }

        // The pole, with a light edge and a little gold knob on top.
        int top = y - poleH;
        g.fill(x - 1, top - 2, x + 1, y + 1, 0xFF2A2A2A);
        g.fill(x - 1, top - 2, x, y + 1, 0xFF6A6A6A);
        g.fill(x - 2, top - 5, x + 2, top - 1, 0xFFD8B04A);

        // The cloth: waypoint colour, rippling gently (more towards its free end), darker along the bottom.
        // Dark outline normally; white while hovered.
        int clothW = 24, clothH = 18;
        int left = x + 1;
        int dark = mix(c, 0x000000, 0.35f);
        int border = hovered ? 0xFFFFFFFF : 0xFF101010;
        double phase = (w.x * 31 + w.z * 17) * 0.1;
        int lastTop = top;
        for (int col = 0; col < clothW; col++) {
            double amount = col / (double) clothW;
            int wave = (int) Math.round(Math.sin(time * 4 - col * 0.45 + phase) * 1.5 * amount);
            int yTop = top + wave;
            g.fill(left + col, yTop - 1, left + col + 1, yTop + clothH + 1, border);
            g.fill(left + col, yTop, left + col + 1, yTop + clothH, 0xFF000000 | c);
            g.fill(left + col, yTop + clothH - 2, left + col + 1, yTop + clothH, 0xFF000000 | dark);
            lastTop = yTop;
        }
        g.fill(left + clothW, lastTop - 1, left + clothW + 1, lastTop + clothH + 1, border);

        // The icon on the cloth (symbols in white so they show up on the coloured cloth), rippling
        // exactly with the cloth columns underneath it, and the name above.
        int[] ic = iconCentre(px, py, poleH, true);
        int iconLeftCol = ic[0] - 8 - left; // which cloth column the icon's left edge sits over
        WaypointIcons.drawWaving(g, w.icon, 0xFFFFFF, ic[0] - 8, ic[1] - 8, 16, f -> {
            int col = iconLeftCol + (int) Math.floor(f * 16);
            return Math.round(Math.sin(time * 4 - col * 0.45 + phase) * 1.5 * (col / (double) clothW));
        });
        if (hovered || block >= 8) g.drawCenteredString(this.font, w.name, ic[0], top - 15, c);
    }

    /**
     * Arrows around the edge of the map pointing towards waypoints that are off screen.
     * Returns the one under the mouse, or null.
     */
    private Waypoint drawOffscreenArrows(GuiGraphics g, int mouseX, int mouseY) {
        List<Waypoint> list = layerWaypoints();
        if (list.isEmpty()) return null;
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double left = ARROW_INSET, right = this.width - ARROW_INSET;
        double top = mapTop + ARROW_INSET, bottom = mapBottom - ARROW_INSET;

        for (Waypoint w : list) {
            double[] pos = waypointScreenPos(w);
            double px = pos[0], py = pos[1];
            if (px >= 0 && px <= this.width && py >= mapTop && py <= mapBottom) continue; // on screen
            double dx = px - cx, dy = py - cy;
            double len = Math.sqrt(dx * dx + dy * dy);
            if (len < 1e-6) continue;
            dx /= len;
            dy /= len;
            // Walk out from the middle of the map in that direction until hitting the edge band.
            double t = Double.MAX_VALUE;
            if (dx > 1e-6) t = Math.min(t, (right - cx) / dx);
            if (dx < -1e-6) t = Math.min(t, (left - cx) / dx);
            if (dy > 1e-6) t = Math.min(t, (bottom - cy) / dy);
            if (dy < -1e-6) t = Math.min(t, (top - cy) / dy);
            arrowSpots.add(new ArrowSpot((int) Math.round(cx + dx * t), (int) Math.round(cy + dy * t), w));
        }

        Waypoint hovered = null;
        for (ArrowSpot s : arrowSpots) {
            if (Math.abs(mouseX - s.x()) <= 9 && Math.abs(mouseY - s.y()) <= 9) hovered = s.waypoint();
        }
        for (ArrowSpot s : arrowSpots) {
            drawArrow(g, s, s.waypoint() == hovered, cx, cy);
        }
        return hovered;
    }

    /** One off-screen arrow: the waypoint's icon in a small box, with a pointed tip towards it. */
    private void drawArrow(GuiGraphics g, ArrowSpot s, boolean hovered, double cx, double cy) {
        Waypoint w = s.waypoint();
        int c = w.colour & 0xFFFFFF;
        double dx = s.x() - cx, dy = s.y() - cy;
        double len = Math.sqrt(dx * dx + dy * dy);
        if (len < 1e-6) return;
        dx /= len;
        dy /= len;

        // The pointed tip: a small filled triangle sticking out of the box towards the waypoint.
        double tipX = s.x() + dx * 15, tipY = s.y() + dy * 15;
        double baseX = s.x() + dx * 9, baseY = s.y() + dy * 9;
        double perpX = -dy, perpY = dx;
        int tipColour = hovered ? 0xFFFFFFFF : 0xFF000000 | c;
        for (int k = -4; k <= 4; k++) {
            line(g, baseX + perpX * k, baseY + perpY * k, tipX, tipY, tipColour);
        }

        // The box with the icon.
        g.fill(s.x() - 9, s.y() - 9, s.x() + 9, s.y() + 9, hovered ? 0xFFFFFFFF : 0xFF000000 | c);
        g.fill(s.x() - 8, s.y() - 8, s.x() + 8, s.y() + 8, 0xE0101010);
        WaypointIcons.draw(g, w.icon, c, s.x() - 8, s.y() - 8, 16);
    }

    private void drawWaypointTooltip(GuiGraphics g, Waypoint w, int mouseX, int mouseY, boolean arrow) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(w.name).withStyle(s -> s.withColor(w.colour & 0xFFFFFF)));
        lines.add(Component.literal("X " + w.x + "   Y " + w.y + "   Z " + w.z).withStyle(ChatFormatting.GRAY));
        LocalPlayer p = this.minecraft.player;
        if (p != null) {
            lines.add(Component.literal(distanceTo(p, w) + " m away").withStyle(ChatFormatting.GRAY));
        }
        if (arrow) lines.add(Component.literal("Click to go there").withStyle(ChatFormatting.DARK_GRAY));
        lines.add(Component.literal("Right-click for options").withStyle(ChatFormatting.DARK_GRAY));
        g.renderComponentTooltip(this.font, lines, mouseX, mouseY);
    }

    /** Straight-line distance from the player to a waypoint, in blocks. */
    private static int distanceTo(LocalPlayer p, Waypoint w) {
        double dx = w.x + 0.5 - p.getX(), dy = w.y - p.getY(), dz = w.z + 0.5 - p.getZ();
        return (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
    }

    private static int argb(int rgb, float alpha) {
        int a = Math.max(0, Math.min(255, Math.round(alpha * 255)));
        return (a << 24) | (rgb & 0xFFFFFF);
    }

    private static int mix(int a, int b, float t) {
        int r = Math.round(((a >> 16) & 0xFF) * (1 - t) + ((b >> 16) & 0xFF) * t);
        int g = Math.round(((a >> 8) & 0xFF) * (1 - t) + ((b >> 8) & 0xFF) * t);
        int bl = Math.round((a & 0xFF) * (1 - t) + (b & 0xFF) * t);
        return (r << 16) | (g << 8) | bl;
    }

    // ---------------------------------------------------------------- other drawing

    /** An outline around the face of the block the mouse is on (only when zoomed in enough to see it). */
    private void drawHighlight(GuiGraphics graphics, int i, int j, int y, int face) {
        double zg = zoomGui();
        if (zg * 4 < 8) return; // blocks too small on screen to outline
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        // Corners of the block on screen, from its top corner (colour-map pixels).
        double sx = (i - j) * 2;
        double sy = i + j - 2.0 * y;
        double[][] corners;
        if (face == FACE_TOP) {
            corners = new double[][]{{sx, sy}, {sx + 2, sy + 1}, {sx, sy + 2}, {sx - 2, sy + 1}};
        } else if (face == FACE_LEFT) {
            corners = new double[][]{{sx - 2, sy + 1}, {sx, sy + 2}, {sx, sy + 4}, {sx - 2, sy + 3}};
        } else {
            corners = new double[][]{{sx, sy + 2}, {sx + 2, sy + 1}, {sx + 2, sy + 3}, {sx, sy + 4}};
        }
        int colour = 0xC0FFFFFF;
        for (int k = 0; k < 4; k++) {
            double[] p0 = corners[k], p1 = corners[(k + 1) % 4];
            line(graphics,
                    cx + (p0[0] - camX) * zg, cy + (p0[1] - camY) * zg,
                    cx + (p1[0] - camX) * zg, cy + (p1[1] - camY) * zg, colour);
        }
    }

    /** A one-pixel line between two points (GUI units). */
    private static void line(GuiGraphics graphics, double x0, double y0, double x1, double y1, int colour) {
        double dx = x1 - x0, dy = y1 - y0;
        int steps = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)));
        if (steps == 0) steps = 1;
        int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
        for (int k = 0; k <= steps; k++) {
            int px = (int) Math.floor(x0 + dx * k / steps);
            int py = (int) Math.floor(y0 + dy * k / steps);
            if (px == lastX && py == lastY) continue;
            graphics.fill(px, py, px + 1, py + 1, colour);
            lastX = px;
            lastY = py;
        }
    }

    /**
     * While nothing else is happening, gets ready what you're likely to look at next, most likely first:
     * the area around the screen, the next sharper detail, the next rotation, zooming out, then
     * the other two rotations.
     */
    private void prefetch(int cxPx, int cyPx, int l, int t, int r, int b, int minY, int maxY) {
        int res = TileManager.wantsTextures(zoomPx) ? TileManager.resolutionFor(zoomPx) : 0;
        int padX = (r - l) / 2, padY = (b - t) / 2;

        // 1. Half a screen all round the view, at the current detail, so panning never shows gaps.
        TileManager.prefetch(view(rotation, camX, camY, cxPx, cyPx,
                l - padX, t - padY, r + padX, b + padY, minY, maxY), res);

        // 2. The next sharper detail for what's on screen, so zooming in doesn't pop.
        if (res > 0 && res < TileManager.maxResolution()) {
            TileManager.prefetch(view(rotation, camX, camY, cxPx, cyPx, l, t, r, b, minY, maxY), res * 2);
        } else if (res == 0 && TileManager.wantsTextures(zoomPx * 1.5)) {
            TileManager.prefetch(view(rotation, camX, camY, cxPx, cyPx, l, t, r, b, minY, maxY),
                    TileManager.resolutionFor(zoomPx * 1.5));
        }

        // 3. The next rotation (huge textures for other directions would use too much memory).
        int rotRes = res > 32 ? 0 : res;
        int next = (rotation + 1) % 4;
        double[] nc = convertCam(camX, camY, rotation, next);
        TileManager.prefetch(view(next, nc[0], nc[1], cxPx, cyPx, l, t, r, b, minY, maxY), rotRes);

        // 4. One zoom-out step's worth of area, in colour.
        TileManager.prefetch(new TileManager.View(rotation, camX, camY, Math.max(2, displayPx / 2),
                cxPx, cyPx, l, t, r, b, minY, maxY), 0);

        // 5. The other two rotations.
        for (int k = 2; k <= 3; k++) {
            int rr = (rotation + k) % 4;
            double[] c = convertCam(camX, camY, rotation, rr);
            TileManager.prefetch(view(rr, c[0], c[1], cxPx, cyPx, l, t, r, b, minY, maxY), rotRes);
        }
    }

    /** The player's face icon at their position (smoothly between ticks). */
    private void drawPlayer(GuiGraphics graphics, float partialTick) {
        LocalPlayer p = this.minecraft.player;
        if (p == null) return;
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        double zg = zoomGui();

        Vec3 pos = p.getPosition(partialTick);
        int layer = CaveView.mapLayer();
        if (layer != CaveView.SURFACE && !CaveView.inBand(layer, pos.y)) return; // you're on another level
        double fi = rotI(pos.x - 0.5, pos.z - 0.5, rotation) + 0.5;
        double fj = rotJ(pos.x - 0.5, pos.z - 0.5, rotation) + 0.5;
        double gx = (fi - fj) * 2;
        double gy = (fi + fj) - 2 * markerY(p, pos.y) + 2;
        int mx = (int) Math.round(cx + (gx - camX) * zg);
        int my = (int) Math.round(cy + (gy - camY) * zg);

        // Which way you're looking, turned the same way as the map. Drawn before the face, so the face covers its base.
        double yaw = Math.toRadians(p.getViewYRot(partialTick));
        double wdx = -Math.sin(yaw), wdz = Math.cos(yaw);
        double di = rotI(wdx, wdz, rotation), dj = rotJ(wdx, wdz, rotation);
        double sdx = (di - dj) * 2, sdy = di + dj; // on screen (the map squashes height, so this isn't a plain turn)
        double len = Math.hypot(sdx, sdy);
        if (len > 1e-6) drawFacingArrow(graphics, mx, my, sdx / len, sdy / len);

        drawHeadIcon(graphics, p, mx, my);
    }

    /** The player's face, with a thin dark outline so it stands out on any ground. */
    private void drawHeadIcon(GuiGraphics graphics, LocalPlayer p, int mx, int my) {
        int half = HEAD_SIZE / 2;
        graphics.fill(mx - half - 1, my - half - 1, mx + half + 1, my + half + 1, 0xFF202020);
        PlayerFaceRenderer.draw(graphics, p.getSkin(), mx - half, my - half, HEAD_SIZE);
    }


    /** A small arrow just outside your face icon, pointing the way you're looking. */
    private void drawFacingArrow(GuiGraphics graphics, int mx, int my, double dx, double dy) {
        graphics.flush(); // what's already drawn first; the face is drawn after, on top
        double r = HEAD_SIZE / 2.0 + 1;
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableDepthTest();
        RenderSystem.disableCull();
        Matrix4f m = graphics.pose().last().pose();
        BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION_COLOR);
        facingTriangle(bb, m, mx, my, dx, dy, r - 5.0, r + 5.5, 5.0, 0xFF202020); // dark edge
        facingTriangle(bb, m, mx, my, dx, dy, r - 4.0, r + 4.0, 3.5, 0xFFFFFFFF); // white middle
        BufferUploader.drawWithShader(bb.buildOrThrow());
        RenderSystem.enableCull();
        RenderSystem.enableDepthTest();
        RenderSystem.disableBlend();
    }

    /** A triangle pointing along (dx, dy): its base `base` out from the middle, its tip `tip` out, `half` wide each side. */
    private static void facingTriangle(BufferBuilder bb, Matrix4f m, double cx, double cy, double dx, double dy,
                                       double base, double tip, double half, int colour) {
        double nx = -dy, ny = dx; // a quarter turn from the direction
        bb.addVertex(m, (float) (cx + dx * tip), (float) (cy + dy * tip), 0).setColor(colour);
        bb.addVertex(m, (float) (cx + dx * base + nx * half), (float) (cy + dy * base + ny * half), 0).setColor(colour);
        bb.addVertex(m, (float) (cx + dx * base - nx * half), (float) (cy + dy * base - ny * half), 0).setColor(colour);
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // The right-click menu takes the click first: pick an option, or click elsewhere to close it.
        if (menu != null) {
            MapContextMenu m = menu;
            if (!m.contains(mouseX, mouseY)) {
                menu = null;
                return true;
            }
            if (m.click(mouseX, mouseY)) menu = null;
            return true;
        }
        if (super.mouseClicked(mouseX, mouseY, button)) return true;

        boolean inMap = mouseY >= mapTop && mouseY < mapBottom && fadeFromRot < 0 && pendingRot < 0;
        if (!inMap) return false;
        if (zoneTool) {
            if (button == 0) { // a corner, or the map being dragged: decided when the button comes up
                pressX = mouseX;
                pressY = mouseY;
                pressed = true;
                pressDragged = false;
            } else if (button == 1 && !undoCorner()) {
                stopZoneTool(); // right-click with no corners left: stop drawing
            }
            return true;
        }
        if (button == 0 && hoveredArrow != null) { // click an off-screen arrow: go there
            glideTo(hoveredArrow.x, hoveredArrow.y, hoveredArrow.z);
            return true;
        }
        if (button == 1) {
            openMenu(mouseX, mouseY);
            return true;
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (button == 0 && zoneTool && pressed && !pressDragged) {
            // Drawing a zone: a tiny wobble during a click still counts as a click, not a drag.
            double dx = mouseX - pressX, dy = mouseY - pressY;
            if (dx * dx + dy * dy < CLICK_SLOP * CLICK_SLOP) return true;
            pressDragged = true; // moved far enough: from now on this moves the map as usual
        }
        if (button == 0) {
            menu = null;
            if (fadeFromRot >= 0 || rotateNextFrame) return true; // hold still for the short rotation fade
            gliding = false; // dragging takes over from a glide
            double dx = dragX / zoomGui();
            double dy = dragY / zoomGui();
            camX -= dx;
            camY -= dy;
            if (zoomAnimating) { // keep the zoom anchor moving with the drag
                anchorGX -= dx;
                anchorGY -= dy;
            }
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        // Drawing a zone: a click (not a drag) places a corner, or closes the shape on the first one.
        if (button == 0 && zoneTool && pressed) {
            pressed = false;
            if (!pressDragged && mouseY >= mapTop && mouseY < mapBottom) zoneClick(mouseX, mouseY);
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (scrollY == 0) return false;
        menu = null;
        if (fadeFromRot >= 0 || rotateNextFrame) return true; // hold still for the short rotation fade
        gliding = false;
        List<Double> steps = zoomSteps();
        int index = nearestStep(steps, zoomPx);
        int newIndex = Math.max(0, Math.min(steps.size() - 1, index + (scrollY > 0 ? 1 : -1)));
        if (newIndex == index && steps.get(index) == zoomPx) return true;

        // Remember which map point is under the mouse; the animation keeps it there.
        double cx = this.width / 2.0;
        double cy = (mapTop + mapBottom) / 2.0;
        anchorMouseX = mouseX;
        anchorMouseY = mouseY;
        anchorGX = camX + (mouseX - cx) / zoomGui();
        anchorGY = camY + (mouseY - cy) / zoomGui();
        zoomPx = steps.get(newIndex);
        zoomAnimating = true;
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (menu != null && keyCode == GLFW.GLFW_KEY_ESCAPE) { // Esc closes the menu first, not the map
            menu = null;
            return true;
        }
        if (zoneTool && keyCode == GLFW.GLFW_KEY_ESCAPE) { // Esc stops drawing a zone, not the map
            stopZoneTool();
            return true;
        }
        if (zoneTool && (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)) {
            if (lasso.size() >= 3) finishLasso();
            else flash("A zone needs at least 3 corners.");
            return true;
        }
        if (zoneTool && keyCode == GLFW.GLFW_KEY_BACKSPACE) {
            undoCorner();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_Z) {
            if (zoneTool) stopZoneTool();
            else startZoneTool();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_R) {
            rotate();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_C) {
            menu = null;
            centreOnPlayer();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_P) {
            exportImage();
            return true;
        }

        if (keyCode == GLFW.GLFW_KEY_V) {
            toggleLayer();
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_UP || keyCode == GLFW.GLFW_KEY_PAGE_UP) {
            stepLayer(1);
            return true;
        }
        if (keyCode == GLFW.GLFW_KEY_DOWN || keyCode == GLFW.GLFW_KEY_PAGE_DOWN) {
            stepLayer(-1);
            return true;
        }
        if (ClientModEvents.OPEN_MAP.matches(keyCode, scanCode)) {
            onClose();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    /** The map covers the screen, so there's no blurred world behind it: just dark bars top and bottom. */
    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, this.width, mapTop, 0xFF0E1116);
        graphics.fill(0, mapBottom, this.width, this.height, 0xFF0E1116);
    }

    @Override
    public boolean isPauseScreen() {
        return false; // the world (and the clouds) keep moving while the map is open
    }
}