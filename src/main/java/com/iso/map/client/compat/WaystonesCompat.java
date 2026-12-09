package com.iso.map.client.compat;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.waypoint.Waypoint;
import com.iso.map.client.waypoint.Waypoints;
import net.blay09.mods.balm.api.Balm;
import net.blay09.mods.waystones.api.Waystone;
import net.blay09.mods.waystones.api.event.WaystonesListReceivedEvent;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;
import com.iso.map.client.waypoint.WaypointSharing;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Waystones by BlayTheNinth: every waystone (and sharestone) you've activated becomes a waypoint in
 * the "Waystones" group, with its real name and its own block as the icon. Kept in step with the mod:
 * renamed waystones are renamed, broken ones removed. Only loaded when Waystones is installed.
 */
public final class WaystonesCompat {
    public static final String GROUP = "Waystones";
    private static final int COLOUR = 0xB48CFF;
    private static final String DEFAULT_ICON = "item:waystones:waystone";
    /** How often (ticks) waypoints are checked against the waystone lists (also catches dimension changes). */
    private static final int CHECK_EVERY_TICKS = 40;

    /** What we keep from a waystone (copied straight away, so nothing of the other mod is held on to). */
    private record Info(String uid, String name, ResourceKey<Level> dimension, BlockPos pos, String type) {}

    /** The latest list from the Waystones mod for each kind (waystones, sharestones). */
    private static final Map<String, List<Info>> LISTS = new HashMap<>();
    private static int ticks = 0;

    private WaystonesCompat() {}

    public static void register() {
        Balm.getEvents().onEvent(WaystonesListReceivedEvent.class, WaystonesCompat::onList);
        NeoForge.EVENT_BUS.addListener(WaystonesCompat::onTick);
        NeoForge.EVENT_BUS.addListener(WaystonesCompat::onLogout);
    }

    /** The Waystones mod sent the list of waystones you can use (on joining, and whenever it changes). */
    private static void onList(WaystonesListReceivedEvent event) {
        String path = event.getWaystoneType().getPath();
        if (!path.contains("waystone") && !path.contains("sharestone")) return; // not warp plates etc.
        String listType = event.getWaystoneType().toString();

        List<Info> infos = new ArrayList<>();
        for (Waystone w : event.getWaystones()) {
            if (w == null || w.isTransient()) continue; // picked-up (silk-touched) waystones
            String name = w.getEffectiveName().getString();
            infos.add(new Info(w.getWaystoneUid().toString(), name.isBlank() ? "Waystone" : name,
                    w.getDimension(), w.getPos().immutable(), w.getWaystoneType().toString()));
        }
        Minecraft.getInstance().execute(() -> {
            boolean announce = LISTS.containsKey(listType); // not the first list after joining
            LISTS.put(listType, infos);
            apply(announce);
        });
    }

    private static void onTick(ClientTickEvent.Post event) {
        if (++ticks % CHECK_EVERY_TICKS != 0 || LISTS.isEmpty()) return;
        apply(false);
    }

    private static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        LISTS.clear();
    }

    /** Brings this dimension's waystone waypoints in line with the latest lists. */
    private static void apply(boolean announce) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || !IsoMapConfig.WAYSTONE_WAYPOINTS.get() || !Waypoints.canSave()) return;
        ResourceKey<Level> here = mc.level.dimension();

        // The waystones in this dimension, and which list each came from.
        Map<String, Info> wanted = new HashMap<>();
        Map<String, String> listOf = new HashMap<>();
        for (Map.Entry<String, List<Info>> list : LISTS.entrySet()) {
            for (Info info : list.getValue()) {
                if (!info.dimension().equals(here)) continue;
                wanted.put(info.uid(), info);
                listOf.put(info.uid(), list.getKey());
            }
        }

        // Update or remove the waypoints we already have.
        boolean changed = false;
        for (Waypoint w : new ArrayList<>(Waypoints.list())) {
            if (w.waystone == null) continue;
            Info info = wanted.remove(w.waystone);
            if (info == null) {
                // Only remove it if its list has arrived and it isn't in it (the waystone was broken).
                if (w.waystoneList != null && LISTS.containsKey(w.waystoneList)) Waypoints.remove(w);
                continue;
            }
            int y = info.pos().getY() + 2; // on top of the two-block-tall waystone
            if (!info.name().equals(w.name) || w.x != info.pos().getX() || w.y != y || w.z != info.pos().getZ()) {
                w.name = info.name();
                w.x = info.pos().getX();
                w.y = y;
                w.z = info.pos().getZ();
                changed = true;
            }
        }
        if (changed) Waypoints.changed();

        // Waystones without a waypoint yet (unless you deleted it before).
        String added = null;
        int count = 0;
        for (Info info : wanted.values()) {
            if (!Waypoints.markStructureFound("waystone:" + info.uid())) continue;
            Waypoint w = new Waypoint(info.name(), info.pos().getX(), info.pos().getY() + 2, info.pos().getZ(),
                    COLOUR, iconFor(info.type()));
            w.marker = "flag";
            boolean inWorld = IsoMapConfig.AUTO_WAYPOINTS_IN_WORLD.get();
            w.inWorld = inWorld;
            w.iconInWorld = inWorld;
            w.group = GROUP;
            w.waystone = info.uid();
            w.waystoneList = listOf.get(info.uid());
            Waypoints.add(w);
            // Only ones activated while playing; not the whole list that arrives when you join.
            if (announce && IsoMapConfig.AUTO_SHARE_WAYSTONES.get()) WaypointSharing.share(w);
            added = info.name();
            count++;
        }

        if (announce && count == 1 && mc.player != null) {
            mc.player.displayClientMessage(Component.literal("Waystone added: ")
                    .withStyle(ChatFormatting.GRAY)
                    .append(Component.literal(added).withStyle(s -> s.withColor(COLOUR))), true);
        }
    }

    /** The waystone's own block as the icon (mossy, sandy...), or the standard waystone. */
    private static String iconFor(String type) {
        ResourceLocation id = ResourceLocation.tryParse(type);
        if (id != null && BuiltInRegistries.ITEM.containsKey(id)) return "item:" + id;
        return DEFAULT_ICON;
    }
}