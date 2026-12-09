package com.iso.map.client.waypoint;

import com.iso.map.IsoMapConfig;
import com.iso.map.network.StructureFoundPayload;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.ChunkPos;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Makes a waypoint the first time you walk into a structure (village, temple, modded ones...). */
public final class AutoWaypoints {
    /** The group automatic structure waypoints go in. */
    public static final String GROUP = "Structures";

    /** Icon and colour for a kind of structure. */
    private record Look(String symbol, int colour) {}

    /** Proper names for vanilla structures whose ids don't read well. */
    private static final Map<String, String> NAMES = Map.ofEntries(
            Map.entry("jungle_pyramid", "Jungle Temple"),
            Map.entry("desert_pyramid", "Desert Temple"),
            Map.entry("swamp_hut", "Witch Hut"),
            Map.entry("monument", "Ocean Monument"),
            Map.entry("fortress", "Nether Fortress"),
            Map.entry("mansion", "Woodland Mansion"),
            Map.entry("shipwreck_beached", "Shipwreck"),
            Map.entry("mineshaft_mesa", "Mineshaft"));

    private AutoWaypoints() {}

    /** The server says you just walked into a structure. */
    public static void onStructureFound(StructureFoundPayload p) {
        if (!IsoMapConfig.AUTO_STRUCTURE_WAYPOINTS.get()) return;
        if (!Waypoints.canSave()) return;
        ResourceLocation id = p.structure();
        if (isIgnored(id)) return;

        // Only ever one waypoint per structure, even if you delete it later.
        String key = id + "@" + ChunkPos.getX(p.start()) + "," + ChunkPos.getZ(p.start());
        if (!Waypoints.markStructureFound(key)) return;

        Look look = lookOf(id);
        Waypoint w = new Waypoint(nameOf(id), p.x(), p.y(), p.z(), look.colour(), "symbol:" + look.symbol());
        w.marker = "flag";
        boolean inWorld = IsoMapConfig.AUTO_WAYPOINTS_IN_WORLD.get();
        w.inWorld = inWorld;
        w.iconInWorld = inWorld;
        w.group = GROUP;
        Waypoints.add(w);
        if (IsoMapConfig.AUTO_SHARE_STRUCTURES.get()) WaypointSharing.share(w);

        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            player.displayClientMessage(Component.literal("Found " + w.name)
                    .withStyle(s -> s.withColor(look.colour()))
                    .append(Component.literal(" - waypoint added").withStyle(ChatFormatting.GRAY)), true);
        }
    }

    /**
     * True if the structure is on the ignore list. Entries can be an exact id ("minecraft:mineshaft"),
     * a whole mod ("somemod:*"), or just the name part ("mineshaft").
     */
    private static boolean isIgnored(ResourceLocation id) {
        String full = id.toString();
        for (String raw : IsoMapConfig.IGNORED_STRUCTURES.get()) {
            if (raw == null) continue;
            String e = raw.trim().toLowerCase(Locale.ROOT);
            if (e.isEmpty()) continue;
            if (e.equals(full)) return true;
            if (e.endsWith(":*") && e.substring(0, e.length() - 2).equals(id.getNamespace())) return true;
            if (!e.contains(":") && e.equals(id.getPath())) return true;
        }
        return false;
    }

    /** "village_plains" -> "Plains Village", "pillager_outpost" -> "Pillager Outpost", and so on. */
    static String nameOf(ResourceLocation id) {
        String path = id.getPath();
        int slash = path.lastIndexOf('/');
        if (slash >= 0) path = path.substring(slash + 1);

        String known = NAMES.get(path);
        if (known != null) return known;
        if (path.startsWith("ruined_portal")) return "Ruined Portal";
        if (path.startsWith("village_")) return title(path.substring(8)) + " Village";
        if (path.startsWith("ocean_ruin_")) return title(path.substring(11)) + " Ocean Ruin";
        return title(path);
    }

    /** "trail_ruins" -> "Trail Ruins". */
    private static String title(String s) {
        StringBuilder out = new StringBuilder();
        for (String word : s.split("[_\\-]")) {
            if (word.isEmpty()) continue;
            if (out.length() > 0) out.append(' ');
            out.append(Character.toUpperCase(word.charAt(0))).append(word.substring(1));
        }
        return out.length() == 0 ? "Structure" : out.toString();
    }

    /** A fitting icon and colour, guessed from the structure's name (works for many modded ones too). */
    private static Look lookOf(ResourceLocation id) {
        String p = id.getPath();
        if (p.contains("village")) return new Look("house", 0x6CCB5F);
        if (p.contains("outpost") || p.contains("mansion") || p.contains("pillager")) return new Look("warning", 0xE05A4F);
        if (p.contains("ancient_city")) return new Look("skull", 0x2FA3A8);
        if (p.contains("monument")) return new Look("gem", 0x3F9BE0);
        if (p.contains("pyramid") || p.contains("temple")) return new Look("gem", 0xE8C547);
        if (p.contains("stronghold") || p.contains("end_city")) return new Look("crown", 0xB57CF0);
        if (p.contains("fortress") || p.contains("bastion")) return new Look("crown", 0xE07A3C);
        if (p.contains("trial")) return new Look("cross", 0xE0913C);
        if (p.contains("portal")) return new Look("circle", 0xA35CE8);
        if (p.contains("shipwreck")) return new Look("arrow", 0x9C7A54);
        if (p.contains("ruin") || p.contains("fossil")) return new Look("circle", 0x9AA7B0);
        if (p.contains("hut") || p.contains("igloo") || p.contains("cabin") || p.contains("house")) {
            return new Look("house", 0xD8D8D8);
        }
        return new Look("star", 0xFFD24A);
    }
}