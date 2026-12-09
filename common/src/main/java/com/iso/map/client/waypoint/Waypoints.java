package com.iso.map.client.waypoint;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.iso.map.IsoMapConfig;
import com.iso.map.client.data.ExploredMap;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.Comparator;

/**
 * The waypoints of the world and dimension you're in. Saved as waypoints.json next to the map data,
 * so every world, server and dimension has its own. Render thread only.
 */
public final class Waypoints {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE = "waypoints.json";
    private static final String OVERWORLD = "minecraft_overworld";
    private static final String NETHER = "minecraft_the_nether";

    private static final List<Waypoint> LIST = new ArrayList<>();
    /** Groups that are hidden on the map and in the world. */
    private static final Set<String> HIDDEN_GROUPS = new HashSet<>();
    /** Structures that already got an automatic waypoint (so a deleted one doesn't come back). */
    private static final Set<String> FOUND_STRUCTURES = new HashSet<>();
    /** Read-only copies of the other dimension's waypoints, moved to the matching spot here. */
    private static final List<Waypoint> LINKED = new ArrayList<>();
    private static Path loadedFolder;

    /** What's written to the file. */
    public static final class SaveFile {
        public List<Waypoint> waypoints = new ArrayList<>();
        public List<String> hiddenGroups = new ArrayList<>();
        public List<String> foundStructures = new ArrayList<>();
    }

    private Waypoints() {}

    /** This dimension's own waypoints (read-only list; use add/remove/changed). For the waypoints menu. */
    public static List<Waypoint> list() {
        sync();
        return Collections.unmodifiableList(LIST);
    }

    /**
     * What to draw on the map and in the world: this dimension's waypoints that aren't in a hidden
     * group, plus the other dimension's (moved to the matching spot) if that setting is on.
     */
    public static List<Waypoint> visible() {
        sync();
        List<Waypoint> out = new ArrayList<>();
        for (Waypoint w : LIST) {
            if (!isHidden(w)) out.add(w);
        }
        if (IsoMapConfig.OTHER_DIMENSION_WAYPOINTS.get()) {
            for (Waypoint w : LINKED) {
                if (!isHidden(w)) out.add(w);
            }
        }
        return out;
    }

    /** True once a world is loaded (waypoints can be saved). */
    public static boolean canSave() {
        sync();
        return loadedFolder != null;
    }

    public static void add(Waypoint w) {
        sync();
        if (w.created == 0) w.created = System.currentTimeMillis();
        LIST.add(w);
        save();
    }

    public static void remove(Waypoint w) {
        sync();
        LIST.remove(w);
        save();
    }

    /** Call after changing a waypoint's details. */
    public static void changed() {
        save();
    }

    /** Adds a death waypoint here, keeping only your most recent few, and tracks it if that's on. */
    public static void setDeath(int x, int y, int z) {
        sync();
        Waypoint w = new Waypoint("Death", x, y, z, 0xFF5555, "symbol:skull");
        w.death = true;
        w.created = System.currentTimeMillis();
        LIST.add(w);

        // Keep only the newest few deaths.
        int keep = IsoMapConfig.DEATH_WAYPOINT_COUNT.get();
        List<Waypoint> deaths = new ArrayList<>();
        for (Waypoint o : LIST) {
            if (o.death) deaths.add(o);
        }
        deaths.sort(Comparator.comparingLong((Waypoint o) -> o.created).reversed());
        for (int k = keep; k < deaths.size(); k++) LIST.remove(deaths.get(k));

        if (IsoMapConfig.DEATH_AUTO_TRACK.get()) {
            for (Waypoint o : LIST) o.tracked = false;
            w.tracked = true;
        }
        save();
    }

    /** The name to show: death waypoints also say how long ago, like "Death (5 min ago)". */
    public static String displayName(Waypoint w) {
        if (!w.death || w.created <= 0) return w.name;
        long mins = (System.currentTimeMillis() - w.created) / 60000;
        String ago = mins < 1 ? "just now"
                : mins < 60 ? mins + " min ago"
                : mins < 1440 ? (mins / 60) + " h ago"
                : (mins / 1440) + " d ago";
        return w.name + " (" + ago + ")";
    }


    /** The waypoint being tracked, or null. */
    public static Waypoint tracked() {
        sync();
        for (Waypoint w : LIST) {
            if (w.tracked) return w;
        }
        return null;
    }

    /** Tracks this waypoint (null = stop tracking). Only one is tracked at a time. */
    public static void setTracked(Waypoint w) {
        sync();
        for (Waypoint o : LIST) o.tracked = false;
        if (w != null && LIST.contains(w)) w.tracked = true;
        save();
    }

    /**
     * Remembers that a structure got its automatic waypoint. Returns false if it already had one.
     * (Saved together with the waypoint that's added straight after.)
     */
    public static boolean markStructureFound(String key) {
        sync();
        return FOUND_STRUCTURES.add(key);
    }

    // ---------------------------------------------------------------- groups

    /** Every group used by this dimension's waypoints, A to Z. */
    public static List<String> groups() {
        sync();
        TreeSet<String> names = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Waypoint w : LIST) {
            if (!w.groupName().isBlank()) names.add(w.groupName().trim());
        }
        return new ArrayList<>(names);
    }

    public static boolean isGroupHidden(String group) {
        sync();
        return group != null && HIDDEN_GROUPS.contains(group.toLowerCase(Locale.ROOT));
    }

    public static void setGroupHidden(String group, boolean hidden) {
        sync();
        if (group == null || group.isBlank()) return;
        String key = group.trim().toLowerCase(Locale.ROOT);
        if (hidden) HIDDEN_GROUPS.add(key);
        else HIDDEN_GROUPS.remove(key);
        save();
    }

    /** True if the waypoint's group is hidden. */
    public static boolean isHidden(Waypoint w) {
        String g = w.groupName().trim();
        return !g.isEmpty() && HIDDEN_GROUPS.contains(g.toLowerCase(Locale.ROOT));
    }

    // ---------------------------------------------------------------- loading and saving

    /** Loads the right file whenever the world or dimension changes. */
    private static void sync() {
        Path folder = ExploredMap.mapFolder();
        if (Objects.equals(folder, loadedFolder)) return;
        loadedFolder = folder;
        LIST.clear();
        HIDDEN_GROUPS.clear();
        FOUND_STRUCTURES.clear();
        LINKED.clear();
        if (folder == null) return;

        SaveFile data = read(folder.resolve(FILE));
        if (data != null) {
            if (data.waypoints != null) {
                for (Waypoint w : data.waypoints) {
                    if (w == null) continue;
                    tidy(w);
                    LIST.add(w);
                }
            }
            if (data.hiddenGroups != null) {
                for (String g : data.hiddenGroups) {
                    if (g != null && !g.isBlank()) HIDDEN_GROUPS.add(g.trim().toLowerCase(Locale.ROOT));
                }
            }
            if (data.foundStructures != null) {
                for (String s : data.foundStructures) {
                    if (s != null && !s.isBlank()) FOUND_STRUCTURES.add(s);
                }
            }
        }
        loadLinked(folder);
    }

    /**
     * In the Overworld, loads the Nether's waypoints (x8); in the Nether, the Overworld's (/8).
     * They become read-only copies at the matching spot, named after where they came from.
     */
    private static void loadLinked(Path folder) {
        Path name = folder.getFileName();
        if (name == null || folder.getParent() == null) return;
        String here = name.toString();
        String other;
        double scale;
        String label;
        boolean toNether;
        if (here.equals(OVERWORLD)) {
            other = NETHER;
            scale = 8.0;
            label = "Nether";
            toNether = false;
        } else if (here.equals(NETHER)) {
            other = OVERWORLD;
            scale = 1.0 / 8.0;
            label = "Overworld";
            toNether = true;
        } else {
            return; // only the Overworld and the Nether are linked
        }

        SaveFile data = read(folder.getParent().resolve(other).resolve(FILE));
        if (data == null || data.waypoints == null) return;
        for (Waypoint o : data.waypoints) {
            if (o == null) continue;
            tidy(o);
            Waypoint c = o.copy();
            c.x = (int) Math.floor(o.x * scale);
            c.z = (int) Math.floor(o.z * scale);
            if (toNether) c.y = Math.max(1, Math.min(120, c.y)); // stay under the Nether's roof
            c.name = o.name + " (" + label + ")";
            c.colour = greyed(o.colour);
            c.linked = true;
            LINKED.add(c);
        }
    }

    /** Fills in anything missing from older or hand-edited files. */
    private static void tidy(Waypoint w) {
        if (w.name == null) w.name = "Waypoint";
        if (w.icon == null) w.icon = "symbol:flag";
        if (w.marker == null) w.marker = "beam";
        if (w.group == null) w.group = "";
    }

    /** A colour mixed a little towards grey, so copies from the other dimension look slightly faded. */
    private static int greyed(int rgb) {
        int r = (rgb >> 16) & 0xFF, g = (rgb >> 8) & 0xFF, b = rgb & 0xFF;
        r = Math.round(r * 0.65f + 0x80 * 0.35f);
        g = Math.round(g * 0.65f + 0x80 * 0.35f);
        b = Math.round(b * 0.65f + 0x80 * 0.35f);
        return (r << 16) | (g << 8) | b;
    }

    private static SaveFile read(Path file) {
        if (!Files.exists(file)) return null;
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return GSON.fromJson(reader, SaveFile.class);
        } catch (Exception e) {
            LOGGER.error("IsoMap: couldn't read waypoints from {}", file, e);
            return null;
        }
    }

    private static void save() {
        if (loadedFolder == null) return;
        try {
            Files.createDirectories(loadedFolder);
            SaveFile data = new SaveFile();
            data.waypoints = new ArrayList<>(LIST);
            data.hiddenGroups = new ArrayList<>(HIDDEN_GROUPS);
            data.foundStructures = new ArrayList<>(FOUND_STRUCTURES);
            Path file = loadedFolder.resolve(FILE);
            Path tmp = loadedFolder.resolve(FILE + ".tmp");
            try (Writer writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8)) {
                GSON.toJson(data, writer);
            }
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            LOGGER.error("IsoMap: couldn't save waypoints", e);
        }
    }
}