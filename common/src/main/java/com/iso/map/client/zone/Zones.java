package com.iso.map.client.zone;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.iso.map.api.MapOverlay;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.overlay.Overlays;
import com.iso.map.network.ZoneData;
import com.iso.map.network.ZoneEditPayload;
import com.iso.map.network.ZoneSyncPayload;
import com.iso.map.platform.ClientServices;
import com.iso.map.zone.ZoneShape;
import com.mojang.logging.LogUtils;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The zones drawn on the map: your own private ones (saved in zones.json next to the waypoints, per
 * world and dimension) and the shared ones the server sends. Also draws them on the map and minimap,
 * as one of Iso Map's own map overlays. Render thread only.
 */
public final class Zones {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE = "zones.json";
    /** The most a message to the server may hold (the game's own limit is a little under 32 KB). */
    private static final int MAX_SHARE_BYTES = 30000;
    /** How see-through the colour is: inside the zone, and along its edge. */
    private static final int ALPHA_INSIDE = 0x50, ALPHA_EDGE = 0xC0;

    private static final List<Zone> LOCAL = new ArrayList<>();
    /** Shared zones from the server, all dimensions, by id. */
    private static final Map<String, Zone> SHARED = new LinkedHashMap<>();
    private static Path loadedFolder;
    /** True once the server has sent its zones (so it has Iso Map and can take shared ones). */
    private static boolean serverReady;
    /** The server's "shareAllZones" setting. */
    private static boolean serverShareAll;
    /** Changes whenever any zone changes, so the map redraws its colours. */
    private static int version = 0;

    /** What's written to the file. */
    private static final class SaveFile {
        List<Zone> zones = new ArrayList<>();
    }

    private Zones() {}

    /** Puts zones on the map and minimap (once, at start-up). */
    public static void register() {
        Overlays.registerBuiltIn(new Overlay());
    }

    // ---------------------------------------------------------------- reading

    /** Every zone in the dimension you're in (yours and shared), the ones drawn last on top. */
    public static List<Zone> visible() {
        sync();
        List<Zone> out = new ArrayList<>(LOCAL);
        String dim = currentDimension();
        if (dim != null) {
            for (Zone z : SHARED.values()) {
                if (dim.equals(z.dimension)) out.add(z);
            }
        }
        return out;
    }

    /** The zone on top at this block, or null. */
    public static Zone at(int x, int z) {
        List<Zone> list = visible();
        for (int k = list.size() - 1; k >= 0; k--) {
            if (list.get(k).contains(x, z)) return list.get(k);
        }
        return null;
    }

    /** True if you may change or delete this zone: your own private ones, and shared ones you drew. */
    public static boolean canEdit(Zone zone) {
        if (zone == null) return false;
        if (!zone.shared) return true;
        Minecraft mc = Minecraft.getInstance();
        return mc.player != null && mc.player.getUUID().toString().equals(zone.owner);
    }

    /** How sharing works here. */
    public enum Sharing {
        /** Not possible: the server hasn't got Iso Map, or you're playing on your own. */
        NONE,
        /** You choose for each zone. */
        OPTIONAL,
        /** The server shows every zone to everyone. */
        ALWAYS
    }

    public static Sharing sharing() {
        if (!serverReady || !ClientServices.CLIENT.canSendToServer(ZoneEditPayload.TYPE)) return Sharing.NONE;
        IntegratedServer local = Minecraft.getInstance().getSingleplayerServer();
        if (local != null && !local.isPublished()) return Sharing.NONE; // on your own: nobody to share with
        return serverShareAll ? Sharing.ALWAYS : Sharing.OPTIONAL;
    }

    /** True once a world is loaded (zones can be saved). */
    public static boolean canSave() {
        sync();
        return loadedFolder != null;
    }

    // ---------------------------------------------------------------- changing

    /** Adds a new zone: shared if share is true and sharing is possible, otherwise private. */
    public static void add(Zone zone, boolean share) {
        sync();
        if (zone.id == null) zone.id = UUID.randomUUID().toString();
        if (wantShared(share) && sendShared(zone)) return;
        zone.shared = false;
        zone.owner = "";
        zone.ownerName = "";
        LOCAL.add(zone);
        changed();
    }

    /**
     * Saves changes made to a copy of a zone. share = whether it should now be shared
     * (it moves between your own zones and the shared ones if that changed).
     */
    public static void update(Zone original, Zone edited, boolean share) {
        sync();
        if (!canEdit(original)) return;
        boolean nowShared = wantShared(share);
        if (original.shared && nowShared) {          // shared, still shared
            edited.shared = true;
            sendShared(edited);
        } else if (original.shared) {                // shared -> private
            sendDelete(original);
            Zone mine = edited.copy();
            mine.shared = false;
            mine.owner = "";
            mine.ownerName = "";
            LOCAL.add(mine);
            changed();
        } else if (nowShared) {                      // private -> shared
            if (sendShared(edited)) {
                LOCAL.remove(original);
            } else {
                original.copyFrom(edited);           // couldn't share it: keep the changes, still private
                original.shared = false;
            }
            changed();
        } else {                                     // private, still private
            original.copyFrom(edited);
            changed();
        }
    }

    public static void remove(Zone zone) {
        sync();
        if (!canEdit(zone)) return;
        if (zone.shared) {
            sendDelete(zone);
        } else {
            LOCAL.remove(zone);
            changed();
        }
    }

    /** The server's setting can make sharing compulsory; otherwise it's your choice (if sharing works here). */
    private static boolean wantShared(boolean share) {
        Sharing s = sharing();
        return s == Sharing.ALWAYS || (s == Sharing.OPTIONAL && share);
    }

    /** A private zone changed: save the file and redraw. */
    private static void changed() {
        version++;
        save();
    }

    // ---------------------------------------------------------------- the server

    /**
     * Sends a zone to the server to share. It shows straight away; the server's reply replaces it.
     * Returns false (and says why) if it's too big to send.
     */
    private static boolean sendShared(Zone zone) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return false;
        String dim = zone.dimension != null ? zone.dimension : currentDimension();
        ZoneData data = new ZoneData(zone.id, dim, zone.name, zone.colour,
                mc.player.getUUID().toString(), mc.player.getGameProfile().getName(), zone.points);
        if (sizeOf(data) > MAX_SHARE_BYTES) {
            mc.player.displayClientMessage(Component.literal("That zone's outline is too detailed to share, "
                    + "so it was kept as your own private zone.").withStyle(ChatFormatting.GRAY), false);
            return false;
        }
        ClientServices.CLIENT.sendToServer(new ZoneEditPayload(false, data));
        Zone shown = fromData(data);
        SHARED.put(shown.id, shown);
        version++;
        return true;
    }

    private static void sendDelete(Zone zone) {
        String dim = zone.dimension != null ? zone.dimension : "";
        ClientServices.CLIENT.sendToServer(new ZoneEditPayload(true,
                new ZoneData(zone.id, dim, "", 0, "", "", new int[0])));
        SHARED.remove(zone.id);
        version++;
    }

    /** How many bytes a zone takes in a message. */
    private static int sizeOf(ZoneData data) {
        ByteBuf buf = Unpooled.buffer();
        try {
            ZoneData.STREAM_CODEC.encode(buf, data);
            return buf.writerIndex();
        } finally {
            buf.release();
        }
    }

    /** The server sent shared zones (all of them when you join, then just the changes). */
    public static void onSync(ZoneSyncPayload payload) {
        serverReady = true;
        serverShareAll = payload.shareAll();
        if (payload.full()) SHARED.clear();
        for (ZoneData d : payload.zones()) {
            if (d == null || d.id() == null) continue;
            SHARED.put(d.id(), fromData(d));
        }
        for (String id : payload.removed()) SHARED.remove(id);
        version++;
    }

    /** Leaving a world or server: forget the server's zones. */
    public static void onLogout() {
        SHARED.clear();
        serverReady = false;
        serverShareAll = false;
        version++;
    }

    private static Zone fromData(ZoneData d) {
        Zone z = new Zone();
        z.id = d.id();
        z.name = d.name();
        z.colour = d.colour() & 0xFFFFFF;
        z.points = d.points();
        z.owner = d.owner();
        z.ownerName = d.ownerName();
        z.dimension = d.dimension();
        z.shared = true;
        return z;
    }

    private static String currentDimension() {
        Minecraft mc = Minecraft.getInstance();
        return mc.level == null ? null : mc.level.dimension().location().toString();
    }

    // ---------------------------------------------------------------- loading and saving

    /** Loads the right file whenever the world or dimension changes. */
    private static void sync() {
        Path folder = ExploredMap.mapFolder();
        if (Objects.equals(folder, loadedFolder)) return;
        loadedFolder = folder;
        LOCAL.clear();
        version++;
        if (folder == null) return;
        Path file = folder.resolve(FILE);
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            SaveFile data = GSON.fromJson(reader, SaveFile.class);
            if (data == null || data.zones == null) return;
            for (Zone z : data.zones) {
                if (z == null || !ZoneShape.isValidOutline(z.points)) continue;
                if (z.id == null) z.id = UUID.randomUUID().toString();
                if (z.name == null) z.name = "Zone";
                if (z.owner == null) z.owner = "";
                if (z.ownerName == null) z.ownerName = "";
                LOCAL.add(z);
            }
        } catch (Exception e) {
            LOGGER.error("IsoMap: couldn't read zones from {}", file, e);
        }
    }

    private static void save() {
        if (loadedFolder == null) return;
        try {
            Files.createDirectories(loadedFolder);
            SaveFile data = new SaveFile();
            data.zones = new ArrayList<>(LOCAL);
            Path file = loadedFolder.resolve(FILE);
            Path tmp = loadedFolder.resolve(FILE + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.error("IsoMap: couldn't save zones", e);
        }
    }

    // ---------------------------------------------------------------- on the map

    /** Draws the zones as a tint (stronger along the edges), with the name as the tooltip. */
    private static final class Overlay implements MapOverlay {
        private final int[] colours = new int[256];
        // The zones of the current dimension, kept until something changes (asked for many times a frame).
        private List<Zone> cached = Collections.emptyList();
        private int cachedVersion = -1;
        private String cachedDimension;

        @Override
        public String id() {
            return "isomap:zones";
        }

        @Override
        public Component name() {
            return Component.literal("Zones");
        }

        private List<Zone> zones() {
            sync(); // a new world or dimension bumps the version
            String dim = currentDimension();
            if (cachedVersion != version || !Objects.equals(cachedDimension, dim)) {
                cached = visible();
                cachedVersion = version;
                cachedDimension = dim;
            }
            return cached;
        }

        private static boolean here(ResourceKey<Level> dimension) {
            Minecraft mc = Minecraft.getInstance();
            return mc.level != null && mc.level.dimension().equals(dimension);
        }

        @Override
        public boolean isEmpty() {
            return zones().isEmpty();
        }

        @Override
        public int[] chunkColours(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
            if (!here(dimension)) return null;
            boolean any = false;
            for (Zone zone : zones()) {
                ZoneShape s = zone.shape();
                if (s == null || !s.touchesChunk(chunkX, chunkZ)) continue;
                if (!any) {
                    Arrays.fill(colours, 0);
                    any = true;
                }
                int rgb = zone.colour & 0xFFFFFF;
                for (int lz = 0; lz < 16; lz++) {
                    int z = chunkZ * 16 + lz;
                    for (int lx = 0; lx < 16; lx++) {
                        int x = chunkX * 16 + lx;
                        if (!s.contains(x, z)) continue;
                        // On the edge if any of the 8 blocks around it is outside: diagonal edges then join up
                        // into a solid line, instead of blocks only touching at their corners.
                        boolean edge = !s.contains(x - 1, z) || !s.contains(x + 1, z)
                                || !s.contains(x, z - 1) || !s.contains(x, z + 1)
                                || !s.contains(x - 1, z - 1) || !s.contains(x + 1, z - 1)
                                || !s.contains(x - 1, z + 1) || !s.contains(x + 1, z + 1);
                        colours[lz * 16 + lx] = ((edge ? ALPHA_EDGE : ALPHA_INSIDE) << 24) | rgb;
                    }
                }
            }
            return any ? colours : null;
        }

        @Override
        public int regionVersion(ResourceKey<Level> dimension, int regionX, int regionZ) {
            zones();
            return version;
        }

        @Override
        public Component tooltip(ResourceKey<Level> dimension, int blockX, int blockZ) {
            if (!here(dimension)) return null;
            List<Zone> list = zones();
            for (int k = list.size() - 1; k >= 0; k--) {
                Zone z = list.get(k);
                if (!z.contains(blockX, blockZ)) continue;
                return Component.literal(z.name);
            }
            return null;
        }
    }
}
