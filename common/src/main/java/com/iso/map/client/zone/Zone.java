package com.iso.map.client.zone;

import com.iso.map.zone.ZoneShape;

/**
 * An area drawn on the map, like "Sam's farm": a name, a colour and its outline.
 * Saved in zones.json (your own, private ones) or kept by the server (shared ones).
 */
public final class Zone {
    /** A unique id (a UUID as text), so a zone can be changed or deleted on the server. */
    public String id;
    public String name = "Zone";
    /** 0xRRGGBB. */
    public int colour = 0x55FF55;
    /** The outline's corners as block positions: x0, z0, x1, z1, ... (see ZoneShape). */
    public int[] points = new int[0];
    /** The height of each corner where it was clicked (one per corner), so it's drawn on the map as drawn. */
    public int[] heights = new int[0];
    /** Who drew it (UUID as text) and their name. Empty for your own private zones. */
    public String owner = "";
    public String ownerName = "";

    /** True if it came from the server (shared with everyone), false if it's your own private one. */
    transient boolean shared;
    /** The dimension it's in (shared zones only; private ones are saved per dimension anyway). */
    transient String dimension;
    /** Which blocks it covers, worked out from the outline the first time it's needed. */
    private transient ZoneShape shape;
    private transient boolean shapeTried;

    public boolean isShared() {
        return shared;
    }

    /** The blocks it covers, or null if the outline is broken. */
    public ZoneShape shape() {
        if (!shapeTried) {
            shapeTried = true;
            shape = ZoneShape.fromOutline(points);
        }
        return shape;
    }

    /** Call after changing the outline. */
    void outlineChanged() {
        shape = null;
        shapeTried = false;
    }

    /** How many corners it has. */
    public int corners() {
        return points.length / 2;
    }

    /** The height of corner k, or fallback if it wasn't saved (zones from before heights were kept). */
    public int heightOf(int k, int fallback) {
        return heights != null && heights.length == corners() ? heights[k] : fallback;
    }

    public boolean contains(int x, int z) {
        ZoneShape s = shape();
        return s != null && s.contains(x, z);
    }

    public Zone copy() {
        Zone c = new Zone();
        c.copyFrom(this);
        return c;
    }

    /** Copies everything from another zone (used when an edited copy is saved). */
    public void copyFrom(Zone o) {
        id = o.id;
        name = o.name;
        colour = o.colour;
        if (points != o.points) {
            points = o.points;
            outlineChanged();
        }
        heights = o.heights;
        owner = o.owner;
        ownerName = o.ownerName;
        shared = o.shared;
        dimension = o.dimension;
    }
}
