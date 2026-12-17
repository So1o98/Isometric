package com.iso.map.api;

import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Coloured areas another mod draws on Iso Map's world map and minimap (claims, zones, regions...).
 * Register one with IsoMapAPI.registerOverlay(...). Everything here is called on the render thread.
 */
public interface MapOverlay {

    /** A unique id, e.g. "yourmod:zones". Registering again with the same id replaces the old one. */
    String id();

    /** A readable name. */
    default Component name() {
        return Component.literal(id());
    }

    /**
     * The colours for one chunk: 256 ARGB values (0xAARRGGBB), index z * 16 + x.
     * Alpha 0 = nothing there. Return null if nothing in this chunk is coloured.
     * The array is copied straight away, so you may reuse the same one every time.
     */
    int[] chunkColours(ResourceKey<Level> dimension, int chunkX, int chunkZ);

    /**
     * A number that changes whenever anything that affects the colours in this region changes.
     * A region is 32 x 32 chunks (regionX = chunkX >> 5). The map redraws a region's colours when it changes.
     */
    int regionVersion(ResourceKey<Level> dimension, int regionX, int regionZ);

    /** Text shown when the mouse is over this block on the world map, or null for none. */
    default Component tooltip(ResourceKey<Level> dimension, int blockX, int blockZ) {
        return null;
    }

    /**
     * True when this overlay has nothing at all to draw right now, so the map can skip it completely.
     * Optional: the default says there might be something.
     */
    default boolean isEmpty() {
        return false;
    }

    /**
     * False to show this overlay on the minimap only, not on the world map (where it draws itself).
     * Optional: the default shows it on both.
     */
    default boolean onWorldMap() {
        return true;
    }

    /**
     * On the world map, normally only flat ground and small steps are coloured. True to colour the whole
     * land in the area instead, slopes and cliff faces too. Trees always stand on top of the colour.
     * Optional: the default colours just the ground.
     */
    default boolean coversEverything() {
        return false;
    }
}