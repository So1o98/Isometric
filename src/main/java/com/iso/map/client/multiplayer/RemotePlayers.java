package com.iso.map.client.multiplayer;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.CaveView;
import com.iso.map.network.PlayerPositionsPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.PlayerFaceRenderer;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Other players' positions sent by the server (so they show even beyond render distance).
 * Players close enough to be loaded in your world are drawn as normal entities instead.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class RemotePlayers {
    /** Time between updates from the server; positions glide over this long. */
    private static final long GLIDE_MS = 500;
    /** Forget a player if nothing has been heard about them for this long. */
    private static final long FORGET_MS = 3000;
    /** Moved further than this between updates (teleport): jump straight there. */
    private static final double SNAP_DISTANCE = 64;

    /** One other player: where they were, where they're going, and when that move started. */
    public static final class Remote {
        public final UUID id;
        String name = "";
        double fx, fy, fz, tx, ty, tz;
        float yaw;
        long t0, lastSeen;

        Remote(UUID id) {
            this.id = id;
        }

        public String name() {
            return name;
        }

        /** Where they are now {x, y, z}, gliding between the last two updates. */
        public double[] position(long now) {
            double t = Math.min(1.0, Math.max(0.0, (now - t0) / (double) GLIDE_MS));
            return new double[]{fx + (tx - fx) * t, fy + (ty - fy) * t, fz + (tz - fz) * t};
        }
    }

    private static final Map<UUID, Remote> PLAYERS = new HashMap<>();

    private RemotePlayers() {}

    /** A new list from the server: anyone not in it has left (or gone out of range). */
    public static void update(PlayerPositionsPayload payload) {
        long now = System.currentTimeMillis();
        Set<UUID> seen = new HashSet<>();
        for (PlayerPositionsPayload.Entry e : payload.players()) {
            seen.add(e.id());
            Remote r = PLAYERS.get(e.id());
            if (r == null) {
                r = new Remote(e.id());
                r.fx = r.tx = e.x();
                r.fy = r.ty = e.y();
                r.fz = r.tz = e.z();
                PLAYERS.put(e.id(), r);
            } else {
                double[] p = r.position(now);
                boolean jump = Math.abs(e.x() - p[0]) > SNAP_DISTANCE || Math.abs(e.z() - p[2]) > SNAP_DISTANCE
                        || Math.abs(e.y() - p[1]) > SNAP_DISTANCE;
                r.fx = jump ? e.x() : p[0];
                r.fy = jump ? e.y() : p[1];
                r.fz = jump ? e.z() : p[2];
                r.tx = e.x();
                r.ty = e.y();
                r.tz = e.z();
            }
            r.t0 = now;
            r.lastSeen = now;
            r.name = e.name();
            r.yaw = e.yaw();
        }
        PLAYERS.keySet().retainAll(seen);
    }

    /**
     * Players to draw from the server's positions: recently heard from, and not loaded in your world
     * (those are drawn like any other entity, which is smoother).
     */
    public static List<Remote> toDraw() {
        List<Remote> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || PLAYERS.isEmpty()) return out;
        long now = System.currentTimeMillis();
        for (Remote r : PLAYERS.values()) {
            if (now - r.lastSeen > FORGET_MS) continue;
            if (mc.level.getPlayerByUUID(r.id) != null) continue;
            out.add(r);
        }
        return out;
    }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        PLAYERS.clear();
    }

    // ---------------------------------------------------------------- drawing

    /** Their skin (or the default one if they're not in the player list yet). */
    private static PlayerSkin skinOf(Remote r) {
        Minecraft mc = Minecraft.getInstance();
        PlayerInfo info = mc.getConnection() != null ? mc.getConnection().getPlayerInfo(r.id) : null;
        return info != null ? info.getSkin() : DefaultPlayerSkin.get(r.id);
    }

    /** Their face centred on (cx, cy): in a white frame (world map) or with a thin black outline (minimap). */
    public static void drawFace(GuiGraphics g, Remote r, int cx, int cy, int size, boolean frame) {
        int h = size / 2;
        int x0 = cx - h, y0 = cy - h, x1 = cx + h, y1 = cy + h;
        if (frame) {
            g.fill(x0 - 1, y0 - 1, x1 + 1, y1 + 1, 0xFFFFFFFF);
            g.fill(x0, y0, x1, y1, 0xE0181818);
        } else {
            g.fill(x0, y0, x1, y1, 0xFF000000);
        }
        PlayerFaceRenderer.draw(g, skinOf(r), x0 + 1, y0 + 1, size - 2);
    }

    /**
     * Draws them on the world map (same placement as mobs). Returns the one under the mouse, or null.
     */
    public static Remote drawOnMap(GuiGraphics g, int rot, double camX, double camY, double zoomGui,
                                   double cx, double cy, int left, int top, int right, int bottom,
                                   int mouseX, int mouseY) {
        List<Remote> list = toDraw();
        if (list.isEmpty()) return null;
        int size = Math.max(8, IsoMapConfig.ENTITY_ICON_SIZE.get() / 2 * 2);
        long now = System.currentTimeMillis();
        int layer = CaveView.mapLayer();
        Remote hovered = null;
        for (Remote r : list) {
            double[] p = r.position(now);
            if (layer != CaveView.SURFACE && !CaveView.inBand(layer, p[1])) continue; // on another cave level
            double fi = rotI(p[0] - 0.5, p[2] - 0.5, rot) + 0.5;
            double fj = rotJ(p[0] - 0.5, p[2] - 0.5, rot) + 0.5;
            double gx = (fi - fj) * 2;
            double gy = (fi + fj) - 2 * p[1] + 2;
            int x = (int) Math.round(cx + (gx - camX) * zoomGui);
            int y = (int) Math.round(cy + (gy - camY) * zoomGui);
            if (x < left - size || x > right + size || y < top - size || y > bottom + size) continue;
            drawFace(g, r, x, y, size, true);
            if (mouseY >= top && mouseY < bottom
                    && Math.abs(mouseX - x) <= size / 2 + 1 && Math.abs(mouseY - y) <= size / 2 + 1) {
                hovered = r;
            }
        }
        return hovered;
    }

    /** Name and distance for the one under the mouse. */
    public static void drawTooltip(GuiGraphics g, Font font, Remote r, int mouseX, int mouseY) {
        List<Component> lines = new ArrayList<>();
        lines.add(Component.literal(r.name()));
        LocalPlayer me = Minecraft.getInstance().player;
        if (me != null) {
            double[] p = r.position(System.currentTimeMillis());
            double dx = p[0] - me.getX(), dy = p[1] - me.getY(), dz = p[2] - me.getZ();
            lines.add(Component.literal(Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz)) + " m away")
                    .withStyle(ChatFormatting.GRAY));
        }
        g.renderComponentTooltip(font, lines, mouseX, mouseY);
    }

    // Same maths as IsoRenderer.rotI/rotJ, for decimals.
    private static double rotI(double x, double z, int rot) {
        return rot == 1 ? -z : rot == 2 ? -x : rot == 3 ? z : x;
    }

    private static double rotJ(double x, double z, int rot) {
        return rot == 1 ? x : rot == 2 ? -z : rot == 3 ? -x : z;
    }
}