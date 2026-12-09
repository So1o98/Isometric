package com.iso.map.client.waypoint;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BeaconRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.Vec3;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.RenderGuiEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.Tesselator;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.renderer.GameRenderer;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Waypoint key, death waypoints, and waypoints in the world: beams, flags, icons with names that
 * fade in near the crosshair, the tracked waypoint's edge arrow, and the compass bar.
 */
public final class WaypointEvents {

    /** Press in the world to make a waypoint where you're standing (B by default). */
    public static final KeyMapping NEW_WAYPOINT = new KeyMapping("key.isomap.new_waypoint",
            InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_B, "key.categories.isomap");

    /** How tall beams in the world are (blocks). */
    private static final int BEAM_HEIGHT = 1024;
    /** How far above the waypoint's block the icon floats (blocks). */
    private static final double ICON_LIFT = 1.5;
    /** Flag sizes in the world (blocks). */
    private static final float FLAG_POLE_HEIGHT = 5.0f, FLAG_POLE_HALF = 0.06f;
    private static final float FLAG_LENGTH = 1.8f, FLAG_HEIGHT = 1.1f;
    private static final int FLAG_SEGMENTS = 12;
    /** Names are fully shown within this many GUI pixels of the crosshair, and gone by NAME_FADE_TO. */
    private static final double NAME_FADE_FROM = 40, NAME_FADE_TO = 120;
    /** How far in from the screen edge the tracked waypoint's arrow sits (GUI pixels). */
    private static final int ARROW_INSET = 28;
    /** Tracking stops when you're this close (blocks). */
    private static final int ARRIVE_DISTANCE = 4;
    /** You must have been at least this far from a death spot before arriving back removes it (blocks). */
    private static final int LEFT_DEATH_DISTANCE = 16;
    /** Compass bar: half its width (GUI pixels) and how many degrees each side of straight ahead it shows. */
    private static final int COMPASS_HALF_WIDTH = 110;
    private static final float COMPASS_FOV = 90f;
    private static final int TRACKED_COLOUR = 0xFFD24A;

    // The camera of the last drawn frame, so icons can be placed on screen exactly over the world.
    private static final Matrix4f VIEW = new Matrix4f();
    private static final Matrix4f PROJECTION = new Matrix4f();
    private static Vec3 cameraPos = Vec3.ZERO;
    private static boolean haveCamera = false;
    /** A see-through layer the unfocused icons are drawn onto, then laid over the screen faded. */
    private static TextureTarget fadeLayer;
    /** How solid unfocused (overlapping) icons are. */
    private static final float CROWDED_ALPHA = 0.35f;

    /** One waypoint icon on screen this frame. */
    private static final class Shown {
        Waypoint w;
        double x, y;        // screen position (GUI units)
        int dist;           // blocks away
        int size;           // icon size
        boolean onFlag;     // drawn on a flag's cloth
        double textY;       // where the name goes
        double pxPerBlock;  // cloth pixels per block (flags only)
        double focus;       // how far from the crosshair (smaller = more important)
        boolean crowded;    // overlaps a more important icon: not drawn (counted on that icon's badge)
        int hidden;         // how many crowded icons are tucked behind this one
    }

    private WaypointEvents() {}

    /** "350 m", "1.2 km", "12 km", or null if distances are switched off. */
    public static String formatDistance(int metres) {
        IsoMapConfig.DistanceFormat f = IsoMapConfig.DISTANCE_FORMAT.get();
        if (f == IsoMapConfig.DistanceFormat.OFF) return null;
        if (f == IsoMapConfig.DistanceFormat.METRES || metres < 1000) return metres + " m";
        if (metres < 10000) return String.format("%.1f km", metres / 1000.0);
        return Math.round(metres / 1000.0) + " km";
    }

    /** Close enough to show in the world (or tracked, which always shows). */
    private static boolean inRange(Waypoint w, int dist, Waypoint tracked) {
        if (w == tracked) return true;
        int max = IsoMapConfig.WORLD_MAX_DISTANCE.get();
        return max <= 0 || dist <= max;
    }

    @EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
    public static final class ModEvents {
        @SubscribeEvent
        public static void registerKeys(RegisterKeyMappingsEvent event) {
            event.register(NEW_WAYPOINT);
        }
    }

    @EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
    public static final class GameEvents {

        @SubscribeEvent
        public static void onTick(ClientTickEvent.Post event) {
            Minecraft mc = Minecraft.getInstance();
            while (NEW_WAYPOINT.consumeClick()) {
                LocalPlayer p = mc.player;
                if (p != null && mc.screen == null) {
                    mc.setScreen(WaypointEditScreen.create(null, p.getBlockX(), p.getBlockY(), p.getBlockZ()));
                }
            }

            // Reached the tracked waypoint: stop tracking it. Back at a death spot: remove it.
            LocalPlayer p = mc.player;
            if (p != null && mc.level != null && !p.isDeadOrDying() && Waypoints.canSave()) {
                Waypoint t = Waypoints.tracked();
                if (t != null && WaypointListScreen.distance(p, t) <= ARRIVE_DISTANCE) {
                    Waypoints.setTracked(null);
                    p.displayClientMessage(Component.literal("Arrived at ").withStyle(ChatFormatting.GRAY)
                            .append(Component.literal(t.name).withStyle(s -> s.withColor(t.colour & 0xFFFFFF))), true);
                }
                if (IsoMapConfig.DEATH_REMOVE_ON_ARRIVAL.get()) {
                    for (Waypoint w : new ArrayList<>(Waypoints.list())) {
                        if (!w.death) continue;
                        int d = WaypointListScreen.distance(p, w);
                        if (d > LEFT_DEATH_DISTANCE) w.leftDeathArea = true;
                        else if (d <= ARRIVE_DISTANCE && w.leftDeathArea) Waypoints.remove(w);
                    }
                }
            }
        }

        /** The death screen opening means you just died: mark the spot. */
        @SubscribeEvent
        public static void onScreenOpening(ScreenEvent.Opening event) {
            if (!(event.getNewScreen() instanceof DeathScreen)) return;
            if (!IsoMapConfig.DEATH_WAYPOINTS.get()) return;
            LocalPlayer p = Minecraft.getInstance().player;
            if (p != null) Waypoints.setDeath(p.getBlockX(), p.getBlockY(), p.getBlockZ());
        }

        /** Remembers the camera for the icons, and draws the beams and flags. */
        @SubscribeEvent
        public static void onRenderLevel(RenderLevelStageEvent event) {
            if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
            Camera camera = event.getCamera();
            VIEW.set(event.getModelViewMatrix());
            PROJECTION.set(event.getProjectionMatrix());
            cameraPos = camera.getPosition();
            haveCamera = true;

            if (!IsoMapConfig.WORLD_BEAMS.get()) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null) return;
            List<Waypoint> list = Waypoints.visible();
            if (list.isEmpty()) return;
            Waypoint tracked = Waypoints.tracked();

            Vec3 cam = cameraPos;
            PoseStack ps = event.getPoseStack();
            MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
            float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            long gameTime = mc.level.getGameTime();
            float time = (gameTime + partial) / 20f;
            double viewDist = mc.options.getEffectiveRenderDistance() * 16;
            // Beams further away than this are drawn at this distance, in the right direction,
            // so the fog and the edge of the view don't hide them.
            double maxBeamDist = Math.max(24, viewDist * 0.7);
            IsoMapConfig.BeamStyle style = IsoMapConfig.BEAM_STYLE.get();
            float beamRadius = style == IsoMapConfig.BeamStyle.THIN ? 0.05f : 0.15f;
            float glowRadius = style == IsoMapConfig.BeamStyle.THIN ? 0.08f : 0.2f;

            boolean any = false;
            for (Waypoint w : list) {
                if (!w.inWorld) continue;
                if (!inRange(w, WaypointListScreen.distance(mc.player, w), tracked)) continue;
                double dx = w.x + 0.5 - cam.x, dz = w.z + 0.5 - cam.z, dy = w.y - cam.y;
                double flat = Math.sqrt(dx * dx + dz * dz);

                if (w.isFlag()) {
                    if (flat > viewDist) continue; // a flag is a real object: only within view distance
                    ps.pushPose();
                    ps.translate(dx, dy, dz);
                    VertexConsumer vc = buffers.getBuffer(RenderType.debugQuads());
                    drawFlag(vc, ps.last().pose(), w.colour & 0xFFFFFF, time, (w.x * 31 + w.z * 17) * 0.1);
                    ps.popPose();
                } else {
                    if (style == IsoMapConfig.BeamStyle.OFF) continue;
                    if (flat <= 2.0) continue; // not when you're standing right in it
                    double k = flat > maxBeamDist ? maxBeamDist / flat : 1.0;
                    ps.pushPose();
                    ps.translate(dx * k - 0.5, dy, dz * k - 0.5);
                    BeaconRenderer.renderBeaconBeam(ps, buffers, BeaconRenderer.BEAM_LOCATION, partial, 1f,
                            gameTime, 0, BEAM_HEIGHT, 0xFF000000 | (w.colour & 0xFFFFFF), beamRadius, glowRadius);
                    ps.popPose();
                }
                any = true;
            }
            if (any) buffers.endBatch();
        }

        /** Icons, names and distances over the world; the tracked waypoint's arrow; the compass bar. */
        @SubscribeEvent
        public static void onRenderGui(RenderGuiEvent.Post event) {
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null || mc.player == null || mc.options.hideGui) return;
            GuiGraphics g = event.getGuiGraphics();
            float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
            Waypoint tracked = Waypoints.canSave() ? Waypoints.tracked() : null;

            if (haveCamera) {
                float time = (mc.level.getGameTime() + partial) / 20f;
                drawIcons(g, mc, tracked, time);
                if (tracked != null) drawTrackedArrow(g, mc, tracked);
            }
            if (IsoMapConfig.COMPASS.get()) drawCompass(g, mc, partial, tracked);
        }

        // ------------------------------------------------------------ icons over the world

        /**
         * On a flag in view, the icon sits on the cloth (sized to fit it); otherwise it floats above.
         * Icons nearest the crosshair are solid with their name; ones overlapping them are see-through.
         */
        private static void drawIcons(GuiGraphics g, Minecraft mc, Waypoint tracked, float time) {
            boolean allShown = IsoMapConfig.WORLD_BEAMS.get();
            int sw = g.guiWidth(), sh = g.guiHeight();
            LocalPlayer p = mc.player;
            double viewDist = mc.options.getEffectiveRenderDistance() * 16;
            int iconSize = IsoMapConfig.WORLD_ICON_SIZE.get();

            List<Shown> shown = new ArrayList<>();
            for (Waypoint w : Waypoints.visible()) {
                boolean isTracked = w == tracked;
                if (!isTracked && (!allShown || !w.iconInWorld)) continue;
                int dist = WaypointListScreen.distance(p, w);
                if (!inRange(w, dist, tracked)) continue;
                double bx = w.x + 0.5 - cameraPos.x, by = w.y - cameraPos.y, bz = w.z + 0.5 - cameraPos.z;
                boolean flagShown = allShown && w.isFlag() && w.inWorld && Math.sqrt(bx * bx + bz * bz) <= viewDist;

                Shown s = new Shown();
                s.w = w;
                s.dist = dist;
                if (flagShown) {
                    // The middle of the cloth, and its top and bottom edges on screen.
                    float clothTop = FLAG_POLE_HEIGHT - 0.05f, clothBottom = clothTop - FLAG_HEIGHT;
                    double midX = bx + FLAG_POLE_HALF + FLAG_LENGTH / 2;
                    double[] a = project(midX, by + clothTop, bz, sw, sh);
                    double[] b = project(midX, by + clothBottom, bz, sw, sh);
                    if (a != null && b != null) {
                        double clothPx = b[1] - a[1];
                        if (clothPx >= 8) { // big enough to carry the icon
                            s.x = (a[0] + b[0]) / 2;
                            s.y = (a[1] + b[1]) / 2;
                            s.size = (int) Math.round(Math.min(32, clothPx * 0.75));
                            s.onFlag = true;
                            s.textY = b[1] + 4;
                            s.pxPerBlock = clothPx / FLAG_HEIGHT;
                        }
                    }
                }
                if (!s.onFlag) {
                    // Floating icon: above the flag if there is one, else a little above the ground.
                    double lift = flagShown ? FLAG_POLE_HEIGHT + 0.8 : ICON_LIFT;
                    double[] pos = project(bx, by + lift, bz, sw, sh);
                    if (pos == null) continue;
                    s.x = pos[0];
                    s.y = pos[1];
                    s.size = iconSize;
                    s.textY = pos[1] + iconSize / 2.0 + 5;
                }
                s.focus = isTracked ? -1 : Math.hypot(s.x - sw / 2.0, s.y - sh / 2.0);
                shown.add(s);
            }
            if (shown.isEmpty()) return;

            // Most important first (tracked, then nearest the crosshair); later ones that overlap are crowded.
            shown.sort(Comparator.comparingDouble(s -> s.focus));
            List<Shown> placed = new ArrayList<>();
            List<Shown> crowded = new ArrayList<>();
            for (Shown s : shown) {
                if (!s.onFlag) {
                    double r = s.size / 2.0 + 2;
                    for (Shown o : placed) {
                        double ro = o.size / 2.0 + 2;
                        if (Math.abs(s.x - o.x) < r + ro && Math.abs(s.y - o.y) < r + ro) {
                            s.crowded = true;
                            break;
                        }
                    }
                }
                if (s.crowded) crowded.add(s);
                else placed.add(s);
            }

            Font font = mc.font;
            boolean frame = IsoMapConfig.ICON_FRAME_IN_WORLD.get();
            boolean fadeNames = IsoMapConfig.NAMES_NEAR_CROSSHAIR.get();

            // 1. Overlapping ones: see-through, behind the rest, no text.
            if (!crowded.isEmpty()) {
                crowded.sort(Comparator.comparingInt((Shown s) -> s.dist).reversed());
                drawFaded(g, mc, () -> {
                    for (Shown s : crowded) drawIcon(g, s, tracked, frame, time);
                });
            }

            // 2. The rest: solid, far to near (near on top), with names fading away from the crosshair.
            placed.sort(Comparator.comparingInt((Shown s) -> s.dist).reversed());
            for (Shown s : placed) {
                drawIcon(g, s, tracked, frame, time);
                Waypoint w = s.w;
                float alpha = 1f;
                if (fadeNames && w != tracked) {
                    double off = Math.hypot(s.x - sw / 2.0, s.y - sh / 2.0);
                    alpha = (float) Mth.clamp(1 - (off - NAME_FADE_FROM) / (NAME_FADE_TO - NAME_FADE_FROM), 0, 1);
                }
                if (alpha < 0.05f) continue;
                int a = Math.max(4, Math.round(alpha * 255)) << 24;
                int x = (int) Math.round(s.x);
                int ty = (int) Math.round(s.textY);
                g.drawCenteredString(font, Waypoints.displayName(w), x, ty, a | (w.colour & 0xFFFFFF));
                String d = formatDistance(s.dist);
                if (d != null) g.drawCenteredString(font, d, x, ty + 10, a | 0xD0D0D0);
            }
        }

        /** One waypoint's icon: on its flag's cloth (rippling with it), or floating in its frame. */
        private static void drawIcon(GuiGraphics g, Shown s, Waypoint tracked, boolean frame, float time) {
            Waypoint w = s.w;
            int c = w.colour & 0xFFFFFF;
            int x = (int) Math.round(s.x), y = (int) Math.round(s.y);
            int size = s.size;
            if (s.onFlag) {
                // Ripple in time with the 3D cloth: work out which part of the cloth each strip
                // of the icon is over, and move it by that part's wave (turned into screen pixels).
                double pxPerBlock = s.pxPerBlock;
                double phase = (w.x * 31 + w.z * 17) * 0.1;
                double span = Math.min(1.0, size / (pxPerBlock * FLAG_LENGTH)); // share of the cloth the icon covers
                double start = 0.5 - span / 2;
                WaypointIcons.drawWaving(g, w.icon, 0xFFFFFF, x - size / 2, y - size / 2, size, f -> {
                    double along = start + f * span;
                    return wave((float) along, time, phase) * pxPerBlock * 0.6;
                });
                return;
            }
            int h = size / 2;
            boolean isTracked = w == tracked;
            if (frame || isTracked) {
                int fc = isTracked ? 0xFF000000 | TRACKED_COLOUR : 0xFF000000 | c;
                g.fill(x - h - 2, y - h - 2, x + h + 2, y + h + 2, fc);
                g.fill(x - h - 1, y - h - 1, x + h + 1, y + h + 1, 0xB0101010);
            }
            WaypointIcons.draw(g, w.icon, c, x - h, y - h, size);
        }

        /**
         * Draws whatever `draw` draws onto a separate see-through layer, then lays that layer over the
         * screen at CROWDED_ALPHA, so everything in it (symbols, items, frames) fades evenly together.
         */
        private static void drawFaded(GuiGraphics g, Minecraft mc, Runnable draw) {
            g.flush();
            RenderTarget main = mc.getMainRenderTarget();
            if (fadeLayer == null) {
                fadeLayer = new TextureTarget(main.width, main.height, true, Minecraft.ON_OSX);
            } else if (fadeLayer.width != main.width || fadeLayer.height != main.height) {
                fadeLayer.resize(main.width, main.height, Minecraft.ON_OSX);
            }
            fadeLayer.setClearColor(0f, 0f, 0f, 0f);
            fadeLayer.clear(Minecraft.ON_OSX);
            fadeLayer.bindWrite(true);
            draw.run();
            g.flush();
            main.bindWrite(true);

            // Lay the layer over the whole screen. (Pictures from a layer are stored upside down, hence the flipped V.)
            RenderSystem.setShader(GameRenderer::getPositionTexShader);
            RenderSystem.setShaderTexture(0, fadeLayer.getColorTextureId());
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1f, 1f, 1f, CROWDED_ALPHA);
            float w = g.guiWidth(), h = g.guiHeight();
            Matrix4f m = g.pose().last().pose();
            BufferBuilder bb = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX);
            bb.addVertex(m, 0, 0, 0).setUv(0f, 1f);
            bb.addVertex(m, 0, h, 0).setUv(0f, 0f);
            bb.addVertex(m, w, h, 0).setUv(1f, 0f);
            bb.addVertex(m, w, 0, 0).setUv(1f, 1f);
            BufferUploader.drawWithShader(bb.buildOrThrow());
            RenderSystem.setShaderColor(1f, 1f, 1f, 1f);
            RenderSystem.disableBlend();
        }

        // ------------------------------------------------------------ tracked waypoint arrow

        /** When the tracked waypoint is off screen or behind you: its icon at the screen edge, pointing to it. */
        private static void drawTrackedArrow(GuiGraphics g, Minecraft mc, Waypoint w) {
            int sw = g.guiWidth(), sh = g.guiHeight();
            double dx = w.x + 0.5 - cameraPos.x, dy = w.y + ICON_LIFT - cameraPos.y, dz = w.z + 0.5 - cameraPos.z;
            double[] on = project(dx, dy, dz, sw, sh);
            if (on != null && on[0] >= 0 && on[0] <= sw && on[1] >= 0 && on[1] <= sh) return; // on screen already

            // Which way it is from the middle of the screen (right = +x, down = +y).
            Vector4f v = new Vector4f((float) dx, (float) dy, (float) dz, 1f);
            VIEW.transform(v);
            double ax = v.x, ay = -v.y;
            double len = Math.sqrt(ax * ax + ay * ay);
            if (len < 1e-4) {
                ax = 0;
                ay = 1;
                len = 1;
            }
            ax /= len;
            ay /= len;

            // Walk out from the middle until reaching the band just inside the screen edge.
            double cx = sw / 2.0, cy = sh / 2.0;
            double tx = Math.abs(ax) > 1e-6 ? (cx - ARROW_INSET) / Math.abs(ax) : Double.MAX_VALUE;
            double ty = Math.abs(ay) > 1e-6 ? (cy - ARROW_INSET) / Math.abs(ay) : Double.MAX_VALUE;
            double t = Math.min(tx, ty);
            int x = (int) Math.round(cx + ax * t), y = (int) Math.round(cy + ay * t);

            // The pointer, then the framed icon.
            int gold = 0xFF000000 | TRACKED_COLOUR;
            double tipX = x + ax * 17, tipY = y + ay * 17;
            double baseX = x + ax * 10, baseY = y + ay * 10;
            for (int k = -4; k <= 4; k++) {
                line(g, baseX - ay * k, baseY + ax * k, tipX, tipY, gold);
            }
            g.fill(x - 10, y - 10, x + 10, y + 10, gold);
            g.fill(x - 9, y - 9, x + 9, y + 9, 0xC0101010);
            WaypointIcons.draw(g, w.icon, w.colour & 0xFFFFFF, x - 8, y - 8, 16);

            String d = formatDistance(WaypointListScreen.distance(mc.player, w));
            if (d != null) {
                int textY = y > cy ? y - 22 : y + 13;
                g.drawCenteredString(mc.font, d, x, textY, 0xFFFFFFFF);
            }
        }

        // ------------------------------------------------------------ compass bar

        /** Directions and waypoints along a bar at the top of the screen; the tracked one highlighted. */
        private static void drawCompass(GuiGraphics g, Minecraft mc, float partial, Waypoint tracked) {
            LocalPlayer p = mc.player;
            Font font = mc.font;
            int cx = g.guiWidth() / 2;
            int half = COMPASS_HALF_WIDTH;
            int top = 3;
            g.fill(cx - half - 4, top, cx + half + 4, top + 13, 0x80000000);
            float yaw = p.getViewYRot(partial);

            // Letters every 90 degrees, ticks every 15 (Minecraft: 0 = south, 90 = west, 180 = north, 270 = east).
            String[] letters = {"S", "W", "N", "E"};
            for (int deg = 0; deg < 360; deg += 15) {
                float diff = Mth.wrapDegrees(deg - yaw);
                if (Math.abs(diff) > COMPASS_FOV) continue;
                int x = cx + Math.round(diff / COMPASS_FOV * half);
                if (deg % 90 == 0) {
                    String l = letters[deg / 90];
                    g.drawCenteredString(font, l, x, top + 3, l.equals("N") ? 0xFFFF5555 : 0xFFFFFFFF);
                } else if (deg % 45 == 0) {
                    g.fill(x, top + 4, x + 1, top + 10, 0xFFB0B0B0);
                } else {
                    g.fill(x, top + 6, x + 1, top + 9, 0xFF808080);
                }
            }

            // Waypoints within range, as small icons at their direction.
            for (Waypoint w : Waypoints.visible()) {
                if (w == tracked) continue;
                if (!inRange(w, WaypointListScreen.distance(p, w), tracked)) continue;
                float diff = bearing(p, w, yaw);
                if (Math.abs(diff) > COMPASS_FOV) continue;
                int x = cx + Math.round(diff / COMPASS_FOV * half);
                WaypointIcons.draw(g, w.icon, w.colour & 0xFFFFFF, x - 4, top + 2, 8);
            }

            // The tracked one: always on the bar (held at the end when it's behind you), with its name and distance.
            if (tracked != null) {
                float diff = Mth.clamp(bearing(p, tracked, yaw), -COMPASS_FOV, COMPASS_FOV);
                int x = cx + Math.round(diff / COMPASS_FOV * half);
                g.fill(x - 6, top - 1, x + 6, top + 14, 0xFF000000 | TRACKED_COLOUR);
                g.fill(x - 5, top, x + 5, top + 13, 0xE0101010);
                WaypointIcons.draw(g, tracked.icon, tracked.colour & 0xFFFFFF, x - 4, top + 2, 8);
                String d = formatDistance(WaypointListScreen.distance(p, tracked));
                String name = Waypoints.displayName(tracked);
                String label = d == null ? name : name + "  " + d;
                g.drawCenteredString(font, label, cx, top + 17, 0xFF000000 | (tracked.colour & 0xFFFFFF));
            }
        }

        /** How many degrees to the right (+) or left (-) of where you're facing a waypoint is. */
        private static float bearing(LocalPlayer p, Waypoint w, float yaw) {
            double dx = w.x + 0.5 - p.getX(), dz = w.z + 0.5 - p.getZ();
            float target = (float) Math.toDegrees(Math.atan2(dz, dx)) - 90f;
            return Mth.wrapDegrees(target - yaw);
        }

        // ------------------------------------------------------------ helpers

        /** Where a point (relative to the camera) lands on screen, in GUI units; null if behind you or off screen. */
        private static double[] project(double dx, double dy, double dz, int sw, int sh) {
            Vector4f v = new Vector4f((float) dx, (float) dy, (float) dz, 1f);
            VIEW.transform(v);
            PROJECTION.transform(v);
            if (v.w <= 0.05f) return null;
            float nx = v.x / v.w, ny = v.y / v.w;
            if (nx < -1.1f || nx > 1.1f || ny < -1.1f || ny > 1.1f) return null;
            return new double[]{(nx * 0.5 + 0.5) * sw, (1 - (ny * 0.5 + 0.5)) * sh};
        }

        /** A one-pixel line between two points (GUI units). */
        private static void line(GuiGraphics g, double x0, double y0, double x1, double y1, int colour) {
            double dx = x1 - x0, dy = y1 - y0;
            int steps = (int) Math.ceil(Math.max(Math.abs(dx), Math.abs(dy)));
            if (steps == 0) steps = 1;
            int lastX = Integer.MIN_VALUE, lastY = Integer.MIN_VALUE;
            for (int k = 0; k <= steps; k++) {
                int px = (int) Math.floor(x0 + dx * k / steps);
                int py = (int) Math.floor(y0 + dy * k / steps);
                if (px == lastX && py == lastY) continue;
                g.fill(px, py, px + 1, py + 1, colour);
                lastX = px;
                lastY = py;
            }
        }
    }

    // ---------------------------------------------------------------- 3D flag

    /** A flag on a pole standing on the waypoint's block, its cloth waving. Origin = middle of the block's top. */
    private static void drawFlag(VertexConsumer vc, Matrix4f m, int colour, float time, double phase) {
        float h = FLAG_POLE_HALF, top = FLAG_POLE_HEIGHT;
        // Pole and a gold knob on top.
        box(vc, m, -h, 0f, -h, h, top, h, 0x3A3A3A);
        box(vc, m, -0.09f, top, -0.09f, 0.09f, top + 0.16f, 0.09f, 0xD8B04A);

        // Cloth: thin strips, each a little further along the wave, shaded by how it's turned.
        float clothTop = top - 0.05f, clothBottom = clothTop - FLAG_HEIGHT, hem = clothBottom + 0.1f;
        int dark = shade(colour, 0.65f);
        for (int s = 0; s < FLAG_SEGMENTS; s++) {
            float a0 = s / (float) FLAG_SEGMENTS, a1 = (s + 1) / (float) FLAG_SEGMENTS;
            float x0 = h + FLAG_LENGTH * a0, x1 = h + FLAG_LENGTH * a1;
            float z0 = wave(a0, time, phase), z1 = wave(a1, time, phase);
            float slope = (z1 - z0) / (x1 - x0);
            int c = shade(colour, 0.85f + 0.15f * Math.max(-1f, Math.min(1f, slope * 4f)));
            quad(vc, m, x0, hem, z0, x1, hem, z1, x1, clothTop, z1, x0, clothTop, z0, c);
            quad(vc, m, x0, clothBottom, z0, x1, clothBottom, z1, x1, hem, z1, x0, hem, z0, dark);
        }
    }

    /** How far the cloth is pushed sideways at a point along it (0 = at the pole, 1 = free end). */
    private static float wave(float along, float time, double phase) {
        return (float) (Math.sin(time * 3.0 - along * 5.0 + phase) * 0.12 * along);
    }

    /** A solid box, slightly shaded per side. */
    private static void box(VertexConsumer vc, Matrix4f m, float x0, float y0, float z0,
                            float x1, float y1, float z1, int rgb) {
        int top = rgb, side1 = shade(rgb, 0.8f), side2 = shade(rgb, 0.65f), bottom = shade(rgb, 0.5f);
        quad(vc, m, x0, y1, z0, x0, y1, z1, x1, y1, z1, x1, y1, z0, top);
        quad(vc, m, x0, y0, z0, x1, y0, z0, x1, y0, z1, x0, y0, z1, bottom);
        quad(vc, m, x0, y0, z0, x0, y1, z0, x1, y1, z0, x1, y0, z0, side1);
        quad(vc, m, x0, y0, z1, x1, y0, z1, x1, y1, z1, x0, y1, z1, side1);
        quad(vc, m, x0, y0, z0, x0, y0, z1, x0, y1, z1, x0, y1, z0, side2);
        quad(vc, m, x1, y0, z0, x1, y1, z0, x1, y1, z1, x1, y0, z1, side2);
    }

    /** One flat four-cornered face, drawn from both sides so it never disappears when seen from behind. */
    private static void quad(VertexConsumer vc, Matrix4f m,
                             float ax, float ay, float az, float bx, float by, float bz,
                             float cx, float cy, float cz, float dx, float dy, float dz, int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        vc.addVertex(m, ax, ay, az).setColor(r, g, b, 255);
        vc.addVertex(m, bx, by, bz).setColor(r, g, b, 255);
        vc.addVertex(m, cx, cy, cz).setColor(r, g, b, 255);
        vc.addVertex(m, dx, dy, dz).setColor(r, g, b, 255);
        vc.addVertex(m, dx, dy, dz).setColor(r, g, b, 255);
        vc.addVertex(m, cx, cy, cz).setColor(r, g, b, 255);
        vc.addVertex(m, bx, by, bz).setColor(r, g, b, 255);
        vc.addVertex(m, ax, ay, az).setColor(r, g, b, 255);
    }

    private static int shade(int rgb, float f) {
        int r = Math.min(255, Math.round(((rgb >> 16) & 0xFF) * f));
        int g = Math.min(255, Math.round(((rgb >> 8) & 0xFF) * f));
        int b = Math.min(255, Math.round((rgb & 0xFF) * f));
        return (r << 16) | (g << 8) | b;
    }
}