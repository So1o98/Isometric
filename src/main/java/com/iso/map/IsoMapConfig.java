package com.iso.map;

import net.neoforged.neoforge.common.ModConfigSpec;

import java.util.List;

/** Settings, saved in config/isomap-client.toml and editable in-game. */
public final class IsoMapConfig {

    public enum TextureMode { OFF, ZOOMED_IN, ALWAYS }

    public enum TextureResolution {
        AUTO(0), X16(16), X32(32), X64(64);

        /** 0 = match the resource pack. */
        public final int pixels;

        TextureResolution(int pixels) {
            this.pixels = pixels;
        }
    }

    public enum DayNightTint { OFF, SUBTLE, FULL }

    public enum CloudMode { OFF, PARTIAL, FULL }

    public enum Preset { AUTO, LOW, MEDIUM, HIGH, ULTRA, CUSTOM }


    public enum DistanceFormat { AUTO, METRES, OFF }

    public enum BeamStyle { NORMAL, THIN, OFF }


    public enum MinimapShape { SQUARE, ROUND }

    public enum MinimapCorner { TOP_RIGHT, TOP_LEFT, BOTTOM_RIGHT, BOTTOM_LEFT }


    public enum EntityIconStyle { MODEL, TEXTURE }

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    // ---------------------------------------------------------------- Appearance: how the map looks

    static {
        BUILDER.comment("How the map looks.")
                .translation("isomap.configuration.appearance")
                .push("appearance");
    }

    public static final ModConfigSpec.EnumValue<TextureMode> TEXTURES = BUILDER
            .comment("When to draw real block textures. ZOOMED_IN = only when zoomed in.")
            .translation("isomap.configuration.textures")
            .defineEnum("textures", TextureMode.ZOOMED_IN);

    public static final ModConfigSpec.EnumValue<TextureResolution> MAX_TEXTURE_RESOLUTION = BUILDER
            .comment("Highest texture detail. Never goes sharper than your resource pack can use.",
                    "Lower zoom levels automatically use less detail to save memory.")
            .translation("isomap.configuration.maxTextureResolution")
            .defineEnum("maxTextureResolution", TextureResolution.X64);

    public static final ModConfigSpec.BooleanValue SHOW_SMALL_BLOCKS = BUILDER
            .comment("Draw flowers, grass, torches and other small blocks when textures are on.")
            .translation("isomap.configuration.showSmallBlocks")
            .define("showSmallBlocks", true);

    public static final ModConfigSpec.BooleanValue FANCY_LEAVES = BUILDER
            .comment("Draw leaves see-through like Fancy graphics. Off = solid leaves like Fast graphics.")
            .translation("isomap.configuration.fancyLeaves")
            .define("fancyLeaves", true);

    public static final ModConfigSpec.BooleanValue SHOW_BLOCKS_ABOVE_GROUND = BUILDER
            .comment("Draw trees, buildings and other blocks above the ground. Turn off for a flatter, faster map.")
            .translation("isomap.configuration.showBlocksAboveGround")
            .define("showBlocksAboveGround", true);

    public static final ModConfigSpec.BooleanValue SLOPE_SHADING = BUILDER
            .comment("Shade slopes lighter or darker so hills are easier to read.")
            .translation("isomap.configuration.slopeShading")
            .define("slopeShading", true);

    public static final ModConfigSpec.BooleanValue CLOUDS = BUILDER
            .comment("Drifting clouds over unexplored areas and around the edges of the map.")
            .translation("isomap.configuration.clouds")
            .define("clouds", true);

    public static final ModConfigSpec.EnumValue<DayNightTint> DAY_NIGHT = BUILDER
            .comment("How much the map darkens at night. SUBTLE keeps it easy to read.")
            .translation("isomap.configuration.dayNight")
            .defineEnum("dayNight", DayNightTint.SUBTLE);

    public static final ModConfigSpec.EnumValue<CloudMode> MAP_CLOUDS = BUILDER
            .comment("The game's real clouds drifting over the map, with shadows on the land.",
                    "PARTIAL = see-through so the map stays easy to read. FULL = solid like in-game.")
            .translation("isomap.configuration.mapClouds")
            .defineEnum("mapClouds", CloudMode.PARTIAL);

    public static final ModConfigSpec.BooleanValue NIGHT_LIGHTS = BUILDER
            .comment("Torches, lanterns, lava and other lights glow on the map at night.")
            .translation("isomap.configuration.night_lights")
            .define("nightLights", true);


    public static final ModConfigSpec.BooleanValue MOD_OVERLAYS = BUILDER
            .comment("Show areas other mods draw on the map and minimap (claims, zones...).")
            .translation("isomap.configuration.modOverlays")
            .define("modOverlays", true);

    // ---------------------------------------------------------------- Map generation: how the map is made

    static {
        BUILDER.pop();
        BUILDER.comment("How the map is recorded, drawn and saved. Affects speed, memory and disk space.")
                .translation("isomap.configuration.generation")
                .push("generation");
    }

    public static final ModConfigSpec.EnumValue<Preset> PRESET = BUILDER
            .comment("Quick setup for your computer. AUTO picks one from your CPU and memory.",
                    "LOW / MEDIUM / HIGH / ULTRA set the threads, memory, texture detail and recording speed below.",
                    "Changing any of those yourself switches this to CUSTOM.")
            .translation("isomap.configuration.preset")
            .defineEnum("preset", Preset.AUTO);

    public static final ModConfigSpec.IntValue BAKE_THREADS = BUILDER
            .comment("Background threads used to draw map tiles. More = faster map, more CPU use.",
                    "A good value is about half your CPU's cores.")
            .translation("isomap.configuration.bakeThreads")
            .defineInRange("bakeThreads",
                    Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors() / 2)), 1, 16);

    public static final ModConfigSpec.IntValue TILE_MEMORY_MB = BUILDER
            .comment("Most memory (MB) used by drawn map tiles before old ones are unloaded.")
            .translation("isomap.configuration.tileMemoryMB")
            .defineInRange("tileMemoryMB", 1024, 64, 4096);

    public static final ModConfigSpec.BooleanValue SAVE_TILES = BUILDER
            .comment("Save drawn map tiles to disk so the map appears almost instantly after restarting.",
                    "Uses extra disk space: roughly 50-500 MB for a well-explored world, more with",
                    "high-resolution textures. Saved tiles are updated automatically when the world changes.")
            .translation("isomap.configuration.saveTilesToDisk")
            .define("saveTilesToDisk", true);

    public static final ModConfigSpec.IntValue RECORDS_PER_TICK = BUILDER
            .comment("Most chunks recorded per game tick. Lower this if exploring causes lag.")
            .translation("isomap.configuration.chunksRecordedPerTick")
            .defineInRange("chunksRecordedPerTick", 32, 4, 128);

    public static final ModConfigSpec.IntValue AUTOSAVE_SECONDS = BUILDER
            .comment("How often explored map data is saved, in seconds.")
            .translation("isomap.configuration.autosaveSeconds")
            .defineInRange("autosaveSeconds", 60, 10, 600);

    public static final ModConfigSpec.BooleanValue BACKGROUND_GENERATION = BUILDER
            .comment("Keep drawing the map around you in the background while you play,",
                    "so it's ready the moment you open it. Uses a little spare CPU.")
            .translation("isomap.configuration.backgroundGeneration")
            .define("backgroundGeneration", true);


    /** Not a real setting: in the settings screen it's shown as the button that opens the saved maps screen. */
    public static final ModConfigSpec.ConfigValue<String> MAP_CLEANUP_MENU = BUILDER
            .comment("Not used. In the settings screen this is the button that opens the saved maps screen.")
            .translation("isomap.configuration.mapCleanupMenu")
            .define("mapCleanupMenu", "");

    // ---------------------------------------------------------------- Waypoints

    static {
        BUILDER.pop();
        BUILDER.comment("Waypoints on the map and in the world.")
                .translation("isomap.configuration.waypoints")
                .push("waypoints");
    }

    public static final ModConfigSpec.BooleanValue SHOW_WAYPOINTS_ON_MAP = BUILDER
            .comment("Show waypoints (beam, icon and name) on the map.")
            .translation("isomap.configuration.showWaypointsOnMap")
            .define("showWaypointsOnMap", true);

    public static final ModConfigSpec.BooleanValue WORLD_BEAMS = BUILDER
            .comment("Show waypoint beams and names in the world. Each waypoint can also be hidden on its own.")
            .translation("isomap.configuration.waypointBeamsInWorld")
            .define("waypointBeamsInWorld", true);

    public static final ModConfigSpec.BooleanValue DEATH_WAYPOINTS = BUILDER
            .comment("Automatically make a waypoint where you die (only the latest one is kept).")
            .translation("isomap.configuration.deathWaypoints")
            .define("deathWaypoints", true);


    public static final ModConfigSpec.IntValue DEATH_WAYPOINT_COUNT = BUILDER
            .comment("How many of your most recent deaths keep a waypoint.")
            .translation("isomap.configuration.deathWaypointCount")
            .defineInRange("deathWaypointCount", 3, 1, 10);

    public static final ModConfigSpec.BooleanValue DEATH_AUTO_TRACK = BUILDER
            .comment("Track your newest death waypoint straight away, so the compass leads you back.")
            .translation("isomap.configuration.deathAutoTrack")
            .define("deathAutoTrack", true);

    public static final ModConfigSpec.BooleanValue DEATH_REMOVE_ON_ARRIVAL = BUILDER
            .comment("Remove a death waypoint once you get back to it.")
            .translation("isomap.configuration.deathRemoveOnArrival")
            .define("deathRemoveOnArrival", true);

    public static final ModConfigSpec.BooleanValue ICON_FRAME_ON_MAP = BUILDER
            .comment("Draw a coloured frame around waypoint icons on the map.")
            .translation("isomap.configuration.iconFrameOnMap")
            .define("iconFrameOnMap", true);


    public static final ModConfigSpec.IntValue MAP_MARKER_SIZE = BUILDER
            .comment("Size of waypoint flags and beams on the map, in percent.")
            .translation("isomap.configuration.mapMarkerSize")
            .defineInRange("mapMarkerSize", 100, 50, 200);

    public static final ModConfigSpec.BooleanValue ICON_FRAME_IN_WORLD = BUILDER
            .comment("Draw a coloured frame around waypoint icons in the world.")
            .translation("isomap.configuration.iconFrameInWorld")
            .define("iconFrameInWorld", true);

    public static final ModConfigSpec.BooleanValue OFFSCREEN_ARROWS = BUILDER
            .comment("Show arrows around the edge of the map pointing to waypoints that are off screen.")
            .translation("isomap.configuration.offscreenArrows")
            .define("offscreenArrows", true);

    public static final ModConfigSpec.BooleanValue OTHER_DIMENSION_WAYPOINTS = BUILDER
            .comment("In the Nether, show your Overworld waypoints at their matching Nether spot (divided by 8),",
                    "and in the Overworld show your Nether waypoints (times 8). Handy for lining up portals.")
            .translation("isomap.configuration.otherDimensionWaypoints")
            .define("otherDimensionWaypoints", true);

    public static final ModConfigSpec.BooleanValue AUTO_STRUCTURE_WAYPOINTS = BUILDER
            .comment("Automatically make a waypoint the first time you walk into a structure",
                    "(villages, temples, outposts, modded structures...). They go in the \"Structures\" group.",
                    "Works in singleplayer, and on servers that have this mod installed.")
            .translation("isomap.configuration.autoStructureWaypoints")
            .define("autoStructureWaypoints", true);

    public static final ModConfigSpec.BooleanValue AUTO_WAYPOINTS_IN_WORLD = BUILDER
            .comment("Also show new automatic structure waypoints in the world (marker and icon).",
                    "Off = only on the map. You can still turn each one on in its editor.")
            .translation("isomap.configuration.autoWaypointsInWorld")
            .define("autoWaypointsInWorld", false);

    public static final ModConfigSpec.ConfigValue<List<? extends String>> IGNORED_STRUCTURES = BUILDER
            .comment("Structures that never get an automatic waypoint.",
                    "Use the full id (minecraft:mineshaft), a whole mod (somemod:*), or just the name (mineshaft).")
            .translation("isomap.configuration.ignoredStructures")
            .defineListAllowEmpty("ignoredStructures",
                    List.of("minecraft:mineshaft", "minecraft:mineshaft_mesa",
                            "minecraft:buried_treasure", "minecraft:nether_fossil"),
                    () -> "",
                    o -> o instanceof String);


    public static final ModConfigSpec.BooleanValue WAYSTONE_WAYPOINTS = BUILDER
            .comment("With the Waystones mod: make a waypoint for every waystone you've activated,",
                    "in the \"Waystones\" group, kept up to date when they're renamed or broken.")
            .translation("isomap.configuration.waystoneWaypoints")
            .define("waystoneWaypoints", true);


    public static final ModConfigSpec.BooleanValue AUTO_SHARE_STRUCTURES = BUILDER
            .comment("Post each new structure you discover in chat, so other players can add it.")
            .translation("isomap.configuration.autoShareStructures")
            .define("autoShareStructures", false);

    public static final ModConfigSpec.BooleanValue AUTO_SHARE_WAYSTONES = BUILDER
            .comment("Post each new waystone you activate in chat, so other players can add it.")
            .translation("isomap.configuration.autoShareWaystones")
            .define("autoShareWaystones", false);


    public static final ModConfigSpec.IntValue WORLD_MAX_DISTANCE = BUILDER
            .comment("Waypoints further away than this (blocks) aren't shown in the world (still on the map).",
                    "0 = no limit. A tracked waypoint is always shown.")
            .translation("isomap.configuration.worldMaxDistance")
            .defineInRange("worldMaxDistance", 2000, 0, 100000);

    public static final ModConfigSpec.IntValue WORLD_ICON_SIZE = BUILDER
            .comment("Size of waypoint icons in the world (GUI pixels). 16 = normal.")
            .translation("isomap.configuration.worldIconSize")
            .defineInRange("worldIconSize", 16, 8, 32);

    public static final ModConfigSpec.BooleanValue NAMES_NEAR_CROSSHAIR = BUILDER
            .comment("Only show waypoint names and distances when you look towards them (they fade in and out).")
            .translation("isomap.configuration.namesNearCrosshair")
            .define("namesNearCrosshair", true);

    public static final ModConfigSpec.EnumValue<DistanceFormat> DISTANCE_FORMAT = BUILDER
            .comment("How distances are shown in the world. AUTO = metres up close, km further away.")
            .translation("isomap.configuration.distanceFormat")
            .defineEnum("distanceFormat", DistanceFormat.AUTO);

    public static final ModConfigSpec.EnumValue<BeamStyle> BEAM_STYLE = BUILDER
            .comment("How beams of light look in the world. Flags aren't affected.")
            .translation("isomap.configuration.beamStyle")
            .defineEnum("beamStyle", BeamStyle.NORMAL);

    public static final ModConfigSpec.BooleanValue COMPASS = BUILDER
            .comment("A compass bar at the top of the screen showing directions and your waypoints.")
            .translation("isomap.configuration.compass")
            .define("compass", false);

    // ---------------------------------------------------------------- Entities

    static {
        BUILDER.pop();
        BUILDER.comment("Mobs, players and items shown on the map.")
                .translation("isomap.configuration.entities")
                .push("entities");
    }

    public static final ModConfigSpec.BooleanValue SHOW_ENTITIES = BUILDER
            .comment("Show mobs, other players and items on the map.")
            .translation("isomap.configuration.showEntities")
            .define("showEntities", true);

    public static final ModConfigSpec.BooleanValue SHOW_HOSTILE = BUILDER
            .comment("Show hostile mobs (red) and neutral mobs like wolves and endermen (yellow).")
            .translation("isomap.configuration.showHostileMobs")
            .define("showHostileMobs", true);

    public static final ModConfigSpec.BooleanValue SHOW_PASSIVE = BUILDER
            .comment("Show passive mobs: animals, villagers and so on (green).")
            .translation("isomap.configuration.showPassiveMobs")
            .define("showPassiveMobs", true);

    public static final ModConfigSpec.BooleanValue SHOW_PLAYERS = BUILDER
            .comment("Show other players (white).")
            .translation("isomap.configuration.showPlayers")
            .define("showPlayers", true);

    public static final ModConfigSpec.BooleanValue SHOW_ITEMS = BUILDER
            .comment("Show dropped items, boats and minecarts (grey).")
            .translation("isomap.configuration.showItemsAndVehicles")
            .define("showItemsAndVehicles", true);


    public static final ModConfigSpec.IntValue ENTITY_ICON_SIZE = BUILDER
            .comment("Size of mob, player and item icons on the map (GUI pixels). 14 = normal.")
            .translation("isomap.configuration.entityIconSize")
            .defineInRange("entityIconSize", 10, 8, 32);


    public static final ModConfigSpec.EnumValue<EntityIconStyle> ENTITY_ICON_STYLE = BUILDER
            .comment("How mob icons look. MODEL = a small 3D head made from the mob's own model (fish from the side).",
                    "TEXTURE = the flat face cut from the mob's texture.")
            .translation("isomap.configuration.entityIconStyle")
            .defineEnum("entityIconStyle", EntityIconStyle.MODEL);

    // ---------------------------------------------------------------- Minimap

    static {
        BUILDER.pop();
        BUILDER.comment("The small map in the corner of the screen while you play.")
                .translation("isomap.configuration.minimap")
                .push("minimap");
    }

    public static final ModConfigSpec.BooleanValue MINIMAP = BUILDER
            .comment("Show the minimap.")
            .translation("isomap.configuration.minimapEnabled")
            .define("minimapEnabled", true);

    public static final ModConfigSpec.EnumValue<MinimapShape> MINIMAP_SHAPE = BUILDER
            .comment("Square or round.")
            .translation("isomap.configuration.minimapShape")
            .defineEnum("minimapShape", MinimapShape.SQUARE);

    public static final ModConfigSpec.EnumValue<MinimapCorner> MINIMAP_CORNER = BUILDER
            .comment("Which corner of the screen the minimap sits in.")
            .translation("isomap.configuration.minimapCorner")
            .defineEnum("minimapCorner", MinimapCorner.TOP_RIGHT);

    public static final ModConfigSpec.IntValue MINIMAP_SIZE = BUILDER
            .comment("Size of the minimap (GUI pixels across).")
            .translation("isomap.configuration.minimapSize")
            .defineInRange("minimapSize", 112, 64, 256);

    public static final ModConfigSpec.IntValue MINIMAP_OFFSET_X = BUILDER
            .comment("Distance from the side of the screen (GUI pixels).")
            .translation("isomap.configuration.minimapOffsetX")
            .defineInRange("minimapOffsetX", 6, 0, 1000);

    public static final ModConfigSpec.IntValue MINIMAP_OFFSET_Y = BUILDER
            .comment("Distance from the top or bottom of the screen (GUI pixels).")
            .translation("isomap.configuration.minimapOffsetY")
            .defineInRange("minimapOffsetY", 6, 0, 1000);

    public static final ModConfigSpec.BooleanValue MINIMAP_NORTH_LOCK = BUILDER
            .comment("Keep north at the top instead of turning with you.")
            .translation("isomap.configuration.minimapNorthLock")
            .define("minimapNorthLock", false);

    public static final ModConfigSpec.BooleanValue MINIMAP_ENTITIES = BUILDER
            .comment("Show mobs, players and items on the minimap (uses the Entities settings for which kinds).")
            .translation("isomap.configuration.minimapEntities")
            .define("minimapEntities", true);

    public static final ModConfigSpec.BooleanValue MINIMAP_WAYPOINTS = BUILDER
            .comment("Show waypoints on the minimap.")
            .translation("isomap.configuration.minimapWaypoints")
            .define("minimapWaypoints", true);

    /** Not a real setting: in the settings screen it's shown as the button that opens the info lines menu. */
    public static final ModConfigSpec.ConfigValue<String> INFO_LINES_MENU = BUILDER
            .comment("Not used. In the settings screen this is the button that opens the info lines menu.")
            .translation("isomap.configuration.infoLinesMenu")
            .define("infoLinesMenu", "");

    public static final ModConfigSpec.BooleanValue INFO_BACKGROUND = BUILDER
            .comment("Draw a dark background behind each info line, so it's readable on any background.")
            .translation("isomap.configuration.infoBackground")
            .define("infoBackground", true);


    // ---------------------------------------------------------------- Caves

    static {
        BUILDER.pop();
        BUILDER.comment("Seeing caves on the minimap and map.")
                .translation("isomap.configuration.caves")
                .push("caves");
    }

    public static final ModConfigSpec.BooleanValue CAVE_VIEW = BUILDER
            .comment("When you're underground, the minimap and map show the caves around you instead of the surface.",
                    "The Nether always uses cave view.")
            .translation("isomap.configuration.caveView")
            .define("caveView", true);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private IsoMapConfig() {}
}