package com.iso.map.server;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.iso.map.IsoMapServerConfig;
import com.iso.map.network.ZoneData;
import com.iso.map.network.ZoneEditPayload;
import com.iso.map.network.ZoneSyncPayload;
import com.iso.map.platform.Services;
import com.iso.map.zone.ZoneShape;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The shared zones on a server, saved with the world in isomap/zones.json.
 * Players send zones they share; the server checks them, saves them, and passes them on to everyone
 * with Iso Map. Server thread only.
 */
public final class ZoneStore {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    /** Most shared zones one player can have. */
    private static final int MAX_PER_PLAYER = 200;

    private static final Map<String, ZoneData> ZONES = new LinkedHashMap<>();
    /** Players whose game already has the full list. */
    private static final Set<UUID> SYNCED = new HashSet<>();
    private static MinecraftServer loadedFor;

    /** What's written to the file. */
    private static final class SaveFile {
        List<Entry> zones = new ArrayList<>();
    }

    private static final class Entry {
        String id, dimension, name, owner, ownerName;
        int colour;
        int[] points;
        int[] heights;
    }

    private ZoneStore() {}

    // ---------------------------------------------------------------- events

    /** Every player tick: a player whose game has Iso Map, and hasn't got the zones yet, gets them all. */
    public static void onPlayerTick(ServerPlayer player) {
        if (SYNCED.contains(player.getUUID())) return;
        if (!Services.PLATFORM.canSend(player, ZoneSyncPayload.TYPE)) return;
        load(player.server);
        SYNCED.add(player.getUUID());
        Services.PLATFORM.send(player, new ZoneSyncPayload(true, shareAll(), new ArrayList<>(ZONES.values()), List.of()));
    }

    public static void onPlayerLogout(UUID player) {
        SYNCED.remove(player);
    }

    public static void onServerStopped() {
        ZONES.clear();
        SYNCED.clear();
        loadedFor = null;
    }

    /** A player shared a zone, changed one, or stopped sharing one. */
    public static void onEdit(ServerPlayer player, ZoneEditPayload payload) {
        load(player.server);
        ZoneData in = payload.zone();
        if (in == null || !isUuid(in.id())) return;
        ZoneData existing = ZONES.get(in.id());
        boolean admin = player.hasPermissions(2);
        if (existing != null && !admin && !existing.owner().equals(player.getUUID().toString())) {
            return; // only the player who drew it (or an operator) may change it
        }

        if (payload.delete()) {
            if (existing == null) return;
            ZONES.remove(in.id());
            save();
            broadcast(new ZoneSyncPayload(false, shareAll(), List.of(), List.of(in.id())));
            return;
        }

        // Check what was sent before keeping it.
        if (!ZoneShape.isValidOutline(in.points())) return;
        if (in.dimension() == null || in.dimension().isEmpty() || in.dimension().length() > 128) return;
        String name = in.name() == null ? "" : in.name().trim();
        if (name.isEmpty()) name = "Zone";
        if (name.length() > ZoneData.MAX_NAME) name = name.substring(0, ZoneData.MAX_NAME);
        if (existing == null && countOwnedBy(player.getUUID().toString()) >= MAX_PER_PLAYER) return;

        // The owner always comes from the server, never from what the game sent.
        String owner = existing != null ? existing.owner() : player.getUUID().toString();
        String ownerName = existing != null ? existing.ownerName() : player.getGameProfile().getName();
        ZoneData zone = new ZoneData(in.id(), in.dimension(), name, in.colour() & 0xFFFFFF, owner, ownerName,
                in.points().clone(), cleanHeights(in.heights(), in.points().length / 2));
        ZONES.put(zone.id(), zone);
        save();
        broadcast(new ZoneSyncPayload(false, shareAll(), List.of(zone), List.of()));
    }

    // ---------------------------------------------------------------- helpers

    private static boolean shareAll() {
        return IsoMapServerConfig.SHARE_ALL_ZONES.get();
    }

    private static int countOwnedBy(String owner) {
        int n = 0;
        for (ZoneData z : ZONES.values()) {
            if (z.owner().equals(owner)) n++;
        }
        return n;
    }

    /** One sensible height per corner, or none at all (the map then works them out from the land). */
    private static int[] cleanHeights(int[] heights, int corners) {
        if (heights == null || heights.length != corners) return new int[0];
        int[] out = new int[corners];
        for (int k = 0; k < corners; k++) out[k] = Math.max(-2048, Math.min(4096, heights[k]));
        return out;
    }

    private static boolean isUuid(String s) {
        try {
            UUID.fromString(s);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Sends a change to every player whose game has Iso Map. */
    private static void broadcast(ZoneSyncPayload payload) {
        if (loadedFor == null) return;
        for (ServerPlayer p : loadedFor.getPlayerList().getPlayers()) {
            if (SYNCED.contains(p.getUUID()) && Services.PLATFORM.canSend(p, ZoneSyncPayload.TYPE)) {
                Services.PLATFORM.send(p, payload);
            }
        }
    }

    // ---------------------------------------------------------------- loading and saving

    private static Path file() {
        return loadedFor.getWorldPath(LevelResource.ROOT).resolve("isomap").resolve("zones.json");
    }

    private static void load(MinecraftServer server) {
        if (server == loadedFor) return;
        ZONES.clear();
        SYNCED.clear();
        loadedFor = server;
        Path file = file();
        if (!Files.exists(file)) return;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            SaveFile data = GSON.fromJson(reader, SaveFile.class);
            if (data == null || data.zones == null) return;
            for (Entry e : data.zones) {
                if (e == null || !isUuid(e.id) || !ZoneShape.isValidOutline(e.points)) continue;
                ZONES.put(e.id, new ZoneData(e.id, e.dimension == null ? "minecraft:overworld" : e.dimension,
                        e.name == null ? "Zone" : e.name, e.colour & 0xFFFFFF,
                        e.owner == null ? "" : e.owner, e.ownerName == null ? "" : e.ownerName, e.points,
                        cleanHeights(e.heights, e.points.length / 2)));
            }
        } catch (Exception e) {
            LOGGER.error("IsoMap: couldn't read shared zones from {}", file, e);
        }
    }

    private static void save() {
        if (loadedFor == null) return;
        Path file = file();
        try {
            Files.createDirectories(file.getParent());
            SaveFile data = new SaveFile();
            for (ZoneData z : ZONES.values()) {
                Entry e = new Entry();
                e.id = z.id();
                e.dimension = z.dimension();
                e.name = z.name();
                e.colour = z.colour();
                e.owner = z.owner();
                e.ownerName = z.ownerName();
                e.points = z.points();
                e.heights = z.heights();
                data.zones.add(e);
            }
            Path tmp = file.resolveSibling("zones.json.tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.error("IsoMap: couldn't save shared zones", e);
        }
    }
}
