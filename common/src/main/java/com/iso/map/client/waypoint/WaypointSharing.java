package com.iso.map.client.waypoint;

import com.iso.map.client.screen.IsoMapScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.util.StringUtil;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Sharing waypoints in chat. A shared waypoint is a normal, readable chat line, so it works on any server
 * and players without the mod can still read it. Players with the mod get [Add] and [Show] buttons on it.
 */
public final class WaypointSharing {
    private static final Pattern SHARED = Pattern.compile(
            "\\[Iso Map] Waypoint \"(.{1,64}?)\" at (-?\\d{1,9}) (-?\\d{1,9}) (-?\\d{1,9}) in ([a-z0-9_.\\-]+:[a-z0-9_./\\-]+)"
                    + " \\(#([0-9A-Fa-f]{6})(?:, ((?:symbol|item):[a-z0-9_.:/\\-]+))?\\)");
    public static final String COMMAND = "isomapshare";
    /** Ticks between sent shares (chat sent too fast gets you kicked for spam). */
    private static final int SEND_GAP_TICKS = 30;
    private static final int MAX_REMEMBERED = 200;

    /** A waypoint someone shared in chat. */
    private record Shared(String name, int x, int y, int z, String dimension, int colour, String icon) {}

    /** Shared waypoints seen in chat, by a number the [Add] / [Show] buttons refer to. */
    private static final Map<Integer, Shared> RECEIVED = new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, Shared> eldest) {
            return size() > MAX_REMEMBERED;
        }
    };
    private static final Queue<String> OUTBOX = new ArrayDeque<>();
    private static int nextId = 0;
    private static int cooldown = 0;

    private WaypointSharing() {}

    // ---------------------------------------------------------------- sending

    /** Posts a waypoint in chat (queued, so several in a row are spaced out). */
    public static void share(Waypoint w) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || w == null || w.linked) return;
        String name = StringUtil.filterText(w.name).replace('"', '\'');
        if (name.isBlank()) name = "Waypoint";
        if (name.length() > 64) name = name.substring(0, 64);
        String dim = mc.level.dimension().location().toString();
        String text = String.format(Locale.ROOT, "[Iso Map] Waypoint \"%s\" at %d %d %d in %s (#%06X, %s)",
                name, w.x, w.y, w.z, dim, w.colour & 0xFFFFFF, w.icon);
        if (text.length() > 256) { // chat lines can't be longer: leave the icon out
            text = String.format(Locale.ROOT, "[Iso Map] Waypoint \"%s\" at %d %d %d in %s (#%06X)",
                    name, w.x, w.y, w.z, dim, w.colour & 0xFFFFFF);
        }
        OUTBOX.add(text);
    }

    /** Every client tick: sends the next queued share. */
    public static void tick() {
        if (cooldown > 0) cooldown--;
        if (cooldown > 0 || OUTBOX.isEmpty()) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) {
            OUTBOX.clear();
            return;
        }
        mc.player.connection.sendChat(OUTBOX.poll());
        cooldown = SEND_GAP_TICKS;
    }

    /** Leaving a world or server. */
    public static void onLogout() {
        OUTBOX.clear();
        RECEIVED.clear();
    }

    // ---------------------------------------------------------------- receiving

    /**
     * A chat line with a shared waypoint in it gets [Add] and [Show] buttons.
     * Returns the message to show instead, or the same message if it isn't a shared waypoint.
     */
    public static Component onChat(Component message) {
        Matcher m = SHARED.matcher(message.getString());
        if (!m.find()) return message;
        Shared s;
        try {
            String icon = m.group(7) != null ? m.group(7) : "symbol:flag";
            s = new Shared(m.group(1), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    Integer.parseInt(m.group(4)), m.group(5), Integer.parseInt(m.group(6), 16), icon);
        } catch (NumberFormatException e) {
            return message;
        }
        int id = nextId++;
        RECEIVED.put(id, s);

        MutableComponent out = message.copy();
        out.append(Component.literal(" "));
        out.append(button("[Add]", ChatFormatting.GREEN, "/" + COMMAND + " add " + id,
                "Add \"" + s.name() + "\" to your waypoints"));
        out.append(Component.literal(" "));
        out.append(button("[Show]", ChatFormatting.AQUA, "/" + COMMAND + " show " + id,
                "Show it on the map"));
        return out;
    }

    private static Component button(String label, ChatFormatting colour, String command, String hover) {
        return Component.literal(label).withStyle(st -> st.withColor(colour)
                .withClickEvent(new ClickEvent(ClickEvent.Action.RUN_COMMAND, command))
                .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, Component.literal(hover))));
    }

    // The buttons run "/isomapshare add <id>" and "/isomapshare show <id>". Each loader registers that
    // command in your own game (it's never sent to the server) and calls add() or show().

    /** [Add]: opens the editor filled in with the shared waypoint, ready to save. */
    public static void add(int id) {
        Minecraft mc = Minecraft.getInstance();
        Shared s = checked(mc, id);
        if (s == null) return;
        Waypoint w = new Waypoint(s.name(), s.x(), s.y(), s.z(), s.colour(), s.icon());
        mc.tell(() -> mc.setScreen(WaypointEditScreen.createFrom(null, w)));
    }

    /** [Show]: opens the map and glides to the spot. */
    public static void show(int id) {
        Minecraft mc = Minecraft.getInstance();
        Shared s = checked(mc, id);
        if (s == null) return;
        mc.tell(() -> {
            IsoMapScreen map = new IsoMapScreen();
            map.glideTo(s.x(), s.y(), s.z());
            mc.setScreen(map);
        });
    }

    /** The shared waypoint, if it's still remembered and in the dimension you're in (else says why not). */
    private static Shared checked(Minecraft mc, int id) {
        if (mc.player == null || mc.level == null) return null;
        Shared s = RECEIVED.get(id);
        if (s == null) {
            mc.player.displayClientMessage(Component.literal("That shared waypoint has expired.")
                    .withStyle(ChatFormatting.GRAY), false);
            return null;
        }
        if (!mc.level.dimension().location().toString().equals(s.dimension())) {
            mc.player.displayClientMessage(Component.literal("That waypoint is in " + s.dimension()
                    + ": go there to use it.").withStyle(ChatFormatting.GRAY), false);
            return null;
        }
        return s;
    }
}