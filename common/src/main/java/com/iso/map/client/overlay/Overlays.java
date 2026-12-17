package com.iso.map.client.overlay;

import com.iso.map.IsoMapConfig;
import com.iso.map.api.MapOverlay;
import com.mojang.logging.LogUtils;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/** The overlays other mods have added, and helpers to read them safely (a broken one is switched off, not crashed on). */
public final class Overlays {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final List<MapOverlay> LIST = new CopyOnWriteArrayList<>();
    private static final Set<String> FAILED = ConcurrentHashMap.newKeySet();
    /** Iso Map's own overlays (like player-drawn zones): shown even with other mods' overlays turned off. */
    private static final Set<String> BUILT_IN = ConcurrentHashMap.newKeySet();
    /** Changes whenever an overlay is added, removed or fails, so everything is redrawn. */
    private static volatile int listVersion = 0;

    private Overlays() {}

    public static void register(MapOverlay overlay) {
        if (overlay == null || overlay.id() == null) return;
        LIST.removeIf(o -> o.id().equals(overlay.id()));
        LIST.add(overlay);
        FAILED.remove(overlay.id());
        listVersion++;
        LOGGER.info("IsoMap: map overlay {} added", overlay.id());
    }

    /** Adds one of Iso Map's own overlays, which shows even when other mods' overlays are turned off. */
    public static void registerBuiltIn(MapOverlay overlay) {
        if (overlay == null || overlay.id() == null) return;
        BUILT_IN.add(overlay.id());
        register(overlay);
    }

    public static void unregister(String id) {
        if (LIST.removeIf(o -> o.id().equals(id))) listVersion++;
    }

    /** True if there's anything to draw on the minimap. */
    public static boolean any() {
        return any(false);
    }

    /** True if there's anything to draw (worldMap: on the world map, which leaves out minimap-only overlays). */
    public static boolean any(boolean worldMap) {
        for (MapOverlay o : LIST) {
            if (active(o, worldMap)) return true;
        }
        return false;
    }

    /**
     * Whether to use this overlay right now: not broken, not empty, and (for other mods' overlays)
     * the "Map overlays from other mods" setting is on.
     */
    private static boolean active(MapOverlay o, boolean worldMap) {
        if (FAILED.contains(o.id())) return false;
        if (worldMap && !o.onWorldMap()) return false;
        if (!BUILT_IN.contains(o.id()) && !IsoMapConfig.MOD_OVERLAYS.get()) return false;
        try {
            return !o.isEmpty();
        } catch (Throwable t) {
            fail(o, t);
            return false;
        }
    }

    private static void fail(MapOverlay o, Throwable t) {
        if (FAILED.add(o.id())) {
            LOGGER.warn("IsoMap: map overlay {} failed and was turned off", o.id(), t);
            listVersion++;
        }
    }

    /** A number that changes whenever any overlay changes anywhere in this range of chunks (inclusive). */
    public static int version(ResourceKey<Level> dim, int minCx, int minCz, int maxCx, int maxCz) {
        return version(false, dim, minCx, minCz, maxCx, maxCz);
    }

    /** version(), for the world map (worldMap = true) or the minimap. */
    public static int version(boolean worldMap, ResourceKey<Level> dim, int minCx, int minCz, int maxCx, int maxCz) {
        int h = 17 * 31 + listVersion;
        for (MapOverlay o : LIST) {
            if (!active(o, worldMap)) continue;
            try {
                for (int rz = minCz >> 5; rz <= maxCz >> 5; rz++) {
                    for (int rx = minCx >> 5; rx <= maxCx >> 5; rx++) {
                        h = h * 31 + o.regionVersion(dim, rx, rz);
                    }
                }
            } catch (Throwable t) {
                fail(o, t);
            }
        }
        return h;
    }

    /**
     * The colour of every block in an area (ARGB, row by row, w x h), all overlays mixed together
     * (later ones on top). Null if nothing in the area is coloured.
     */
    public static int[] colours(ResourceKey<Level> dim, int x0, int z0, int w, int h) {
        return colours(false, dim, x0, z0, w, h);
    }

    /** colours(), for the world map (worldMap = true) or the minimap. */
    public static int[] colours(boolean worldMap, ResourceKey<Level> dim, int x0, int z0, int w, int h) {
        return colours(worldMap, null, dim, x0, z0, w, h);
    }

    /**
     * colours(), only from overlays that colour everything (covering = true), or only those that colour
     * just the ground (false). null = all of them.
     */
    public static int[] colours(boolean worldMap, Boolean covering, ResourceKey<Level> dim, int x0, int z0, int w, int h) {
        int[] out = null;
        int cx0 = x0 >> 4, cz0 = z0 >> 4, cx1 = (x0 + w - 1) >> 4, cz1 = (z0 + h - 1) >> 4;
        for (MapOverlay o : LIST) {
            if (!active(o, worldMap)) continue;
            if (covering != null && o.coversEverything() != covering) continue;
            try {
                for (int cz = cz0; cz <= cz1; cz++) {
                    for (int cx = cx0; cx <= cx1; cx++) {
                        int[] c = o.chunkColours(dim, cx, cz);
                        if (c == null || c.length < 256) continue;
                        for (int lz = 0; lz < 16; lz++) {
                            int bz = cz * 16 + lz - z0;
                            if (bz < 0 || bz >= h) continue;
                            for (int lx = 0; lx < 16; lx++) {
                                int bx = cx * 16 + lx - x0;
                                if (bx < 0 || bx >= w) continue;
                                int src = c[lz * 16 + lx];
                                if ((src >>> 24) == 0) continue;
                                if (out == null) out = new int[w * h];
                                int k = bz * w + bx;
                                out[k] = over(out[k], src);
                            }
                        }
                    }
                }
            } catch (Throwable t) {
                fail(o, t);
            }
        }
        return out;
    }

    /** The tooltip for a block on the world map (the last overlay with something to say), or null. */
    public static Component tooltip(ResourceKey<Level> dim, int x, int z) {
        Component found = null;
        for (MapOverlay o : LIST) {
            if (!active(o, true)) continue;
            try {
                Component c = o.tooltip(dim, x, z);
                if (c != null) found = c;
            } catch (Throwable t) {
                fail(o, t);
            }
        }
        return found;
    }

    /** One see-through colour laid over another. */
    private static int over(int dst, int src) {
        int sa = src >>> 24;
        if (sa == 255 || (dst >>> 24) == 0) return src;
        float a = sa / 255f;
        float b = (dst >>> 24) / 255f * (1f - a);
        float oa = a + b;
        int r = Math.round((((src >> 16) & 0xFF) * a + ((dst >> 16) & 0xFF) * b) / oa);
        int g = Math.round((((src >> 8) & 0xFF) * a + ((dst >> 8) & 0xFF) * b) / oa);
        int bl = Math.round(((src & 0xFF) * a + (dst & 0xFF) * b) / oa);
        int alpha = Math.min(255, Math.round(oa * 255f));
        return (alpha << 24) | (r << 16) | (g << 8) | bl;
    }
}