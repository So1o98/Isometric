package com.iso.map.client.waypoint;

/** One waypoint. Saved as JSON, so the fields are kept simple. */
public final class Waypoint {
    public String name = "Waypoint";
    public int x, y, z;
    /** Colour of the name, marker and symbol (RGB). */
    public int colour = 0xFF5555;
    /** "symbol:house" for a built-in symbol, or "item:minecraft:diamond" for an item. */
    public String icon = "symbol:flag";
    /** "beam" for a beam of light, or "flag" for a flag on a pole. */
    public String marker = "beam";
    /** Show the marker (beam or flag) in the world. */
    public boolean inWorld = true;
    /** Show the icon, name and distance in the world. */
    public boolean iconInWorld = true;
    /** Made automatically where you died (only the latest one is kept). */
    public boolean death = false;
    /** The group it's in, like "Bases" or "Mines" ("" = no group). */
    public String group = "";
    /** When it was made (milliseconds since 1970; 0 = made before this was recorded). */
    public long created = 0;

    /** The waypoint being tracked (compass marker, edge arrow). Only one at a time; not copied by copyFrom. */
    public boolean tracked = false;
    /** Set once you've been well away from this death spot, so arriving back removes it. Not saved. */
    public transient boolean leftDeathArea = false;
    /** For waystone waypoints: the waystone's id (null for every other waypoint). */
    public String waystone = null;
    /** For waystone waypoints: which Waystones list it came from (waystones or sharestones). */
    public String waystoneList = null;

    /**
     * True for a read-only copy of a waypoint from the other dimension (Overworld <-> Nether),
     * moved to the matching spot. "transient" = never saved to the file.
     */
    public transient boolean linked = false;

    public Waypoint() {}

    public Waypoint(String name, int x, int y, int z, int colour, String icon) {
        this.name = name;
        this.x = x;
        this.y = y;
        this.z = z;
        this.colour = colour;
        this.icon = icon;
    }

    /** True if this waypoint is shown as a flag rather than a beam. */
    public boolean isFlag() {
        return "flag".equals(marker);
    }

    /** The group, never null ("" = no group). */
    public String groupName() {
        return group == null ? "" : group;
    }

    public Waypoint copy() {
        Waypoint w = new Waypoint();
        w.copyFrom(this);
        return w;
    }

    public void copyFrom(Waypoint o) {
        name = o.name;
        x = o.x;
        y = o.y;
        z = o.z;
        colour = o.colour;
        icon = o.icon;
        marker = o.marker;
        inWorld = o.inWorld;
        iconInWorld = o.iconInWorld;
        death = o.death;
        group = o.group;
        created = o.created;
        waystone = o.waystone;
        waystoneList = o.waystoneList;
    }
}