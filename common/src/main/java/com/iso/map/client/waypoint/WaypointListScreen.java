package com.iso.map.client.waypoint;

import com.iso.map.IsoMapConfig;
import com.iso.map.client.screen.IsoMapScreen;
import net.minecraft.ChatFormatting;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** The waypoints menu: search, sort, groups, and everything you can do with a waypoint. */
public class WaypointListScreen extends Screen {
    private static final int ROW_H = 24;

    private enum Sort {
        DISTANCE("Nearest"), NAME("Name A-Z"), NEWEST("Newest");

        final String label;

        Sort(String label) {
            this.label = label;
        }
    }

    // Remembered while the game is running.
    private static Sort sort = Sort.DISTANCE;
    /** Group filter: null = all groups, "" = waypoints with no group, otherwise that group. */
    private static String groupFilter = null;
    private static String searchText = "";

    private final Screen parent;
    private Waypoint selected;
    private double scroll = 0;
    private int listTop, listBottom, listLeft, listRight;
    private EditBox searchBox;
    private Button editButton, duplicateButton, trackButton, deleteButton, viewButton, showButton, worldButton;
    private Button teleportButton, shareButton;
    private Button sortButton, groupButton, hideButton;
    private long lastClickTime;
    private Waypoint lastClicked;
    /** The waypoints shown right now (after search, group filter and sorting). */
    private final List<Waypoint> rows = new ArrayList<>();

    public WaypointListScreen(Screen parent) {
        super(Component.literal("Waypoints"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        listLeft = this.width / 2 - 160;
        listRight = this.width / 2 + 160;
        int x0 = listLeft;
        int top = 24;

        // Search, sort and group filter along the top.
        searchBox = new EditBox(this.font, x0, top, 120, 18, Component.literal("Search"));
        searchBox.setHint(Component.literal("Search...").withStyle(ChatFormatting.DARK_GRAY));
        searchBox.setValue(searchText);
        searchBox.setResponder(s -> {
            searchText = s;
            scroll = 0;
            refresh();
        });
        addRenderableWidget(searchBox);
        sortButton = addRenderableWidget(Button.builder(sortLabel(), b -> {
            sort = Sort.values()[(sort.ordinal() + 1) % Sort.values().length];
            b.setMessage(sortLabel());
            refresh();
        }).bounds(x0 + 124, top, 82, 18).build());
        groupButton = addRenderableWidget(Button.builder(groupLabel(), b -> cycleGroup())
                .bounds(x0 + 210, top, 72, 18).build());
        hideButton = addRenderableWidget(Button.builder(hideLabel(), b -> toggleGroupHidden())
                .bounds(x0 + 286, top, 34, 18).build());

        listTop = top + 24;
        listBottom = this.height - 58;

        int y1 = this.height - 52;
        int y2 = this.height - 28;
        // Row 1: six buttons, 50 wide, 4 apart.
        addRenderableWidget(Button.builder(Component.literal("New"), b -> newWaypoint())
                .bounds(x0, y1, 50, 20).build());
        editButton = addRenderableWidget(Button.builder(Component.literal("Edit"), b -> edit())
                .bounds(x0 + 54, y1, 50, 20).build());
        duplicateButton = addRenderableWidget(Button.builder(Component.literal("Duplicate"), b -> duplicate())
                .bounds(x0 + 108, y1, 50, 20).build());
        shareButton = addRenderableWidget(Button.builder(Component.literal("Share"), b -> share())
                .bounds(x0 + 162, y1, 50, 20).build());
        trackButton = addRenderableWidget(Button.builder(Component.literal("Track"), b -> toggleTrack())
                .bounds(x0 + 216, y1, 50, 20).build());
        deleteButton = addRenderableWidget(Button.builder(Component.literal("Delete"), b -> delete())
                .bounds(x0 + 270, y1, 50, 20).build());
        // Row 2: five buttons, 60 wide, 5 apart.
        viewButton = addRenderableWidget(Button.builder(Component.literal("World view"), b -> cycleWorldView())
                .bounds(x0, y2, 60, 20).build());
        showButton = addRenderableWidget(Button.builder(Component.literal("On map"), b -> showOnMap())
                .bounds(x0 + 65, y2, 60, 20).build());
        teleportButton = addRenderableWidget(Button.builder(Component.literal("Teleport"), b -> teleport())
                .bounds(x0 + 130, y2, 60, 20).build());
        worldButton = addRenderableWidget(Button.builder(worldLabel(), b -> toggleWorld())
                .bounds(x0 + 195, y2, 60, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(x0 + 260, y2, 60, 20).build());

        // A filter for a group that no longer exists falls back to "all groups".
        if (groupFilter != null && !groupFilter.isEmpty() && !containsIgnoreCase(Waypoints.groups(), groupFilter)) {
            groupFilter = null;
            groupButton.setMessage(groupLabel());
        }
        refresh();
    }

    // ---------------------------------------------------------------- the list

    /** Rebuilds the shown rows from the search, group filter and sort order. */
    private void refresh() {
        rows.clear();
        String q = searchText.trim().toLowerCase(Locale.ROOT);
        for (Waypoint w : Waypoints.list()) {
            if (groupFilter != null && !groupFilter.equalsIgnoreCase(w.groupName().trim())) continue;
            if (!q.isEmpty()
                    && !w.name.toLowerCase(Locale.ROOT).contains(q)
                    && !w.groupName().toLowerCase(Locale.ROOT).contains(q)) continue;
            rows.add(w);
        }
        LocalPlayer p = this.minecraft != null ? this.minecraft.player : null;
        if (sort == Sort.DISTANCE && p != null) {
            rows.sort(Comparator.comparingInt(w -> distance(p, w)));
        } else if (sort == Sort.NAME) {
            rows.sort(Comparator.comparing(w -> w.name.toLowerCase(Locale.ROOT)));
        } else if (sort == Sort.NEWEST) {
            rows.sort(Comparator.comparingLong((Waypoint w) -> w.created).reversed());
        }
        if (selected != null && !rows.contains(selected)) selected = null;
        clampScroll();
        updateButtons();
    }

    private void updateButtons() {
        if (editButton == null) return; // not set up yet
        boolean has = selected != null;
        editButton.active = has;
        duplicateButton.active = has;
        shareButton.active = has;
        trackButton.active = has;
        trackButton.setMessage(Component.literal(has && Waypoints.tracked() == selected ? "Untrack" : "Track"));
        deleteButton.active = has;
        viewButton.active = has;
        showButton.active = has;
        teleportButton.active = has && this.minecraft.player != null && this.minecraft.player.hasPermissions(2);
        hideButton.active = groupFilter != null && !groupFilter.isEmpty();
        hideButton.setMessage(hideLabel());
    }

    private Component sortLabel() {
        return Component.literal("Sort: " + sort.label);
    }

    private Component groupLabel() {
        String text = groupFilter == null ? "All groups" : groupFilter.isEmpty() ? "No group" : groupFilter;
        return Component.literal(this.font != null ? this.font.plainSubstrByWidth(text, 62) : text);
    }

    private Component hideLabel() {
        boolean hidden = groupFilter != null && !groupFilter.isEmpty() && Waypoints.isGroupHidden(groupFilter);
        return Component.literal(hidden ? "Show" : "Hide");
    }

    private Component worldLabel() {
        return Component.literal("World: " + (IsoMapConfig.WORLD_BEAMS.get() ? "ON" : "OFF"));
    }

    private static String worldMode(Waypoint w) {
        String marker = w.isFlag() ? "Flag" : "Beam";
        if (w.inWorld && w.iconInWorld) return marker + " + icon";
        if (w.iconInWorld) return "Icon only";
        if (w.inWorld) return marker + " only";
        return "Map only";
    }

    private static boolean containsIgnoreCase(List<String> list, String s) {
        for (String x : list) {
            if (x.equalsIgnoreCase(s)) return true;
        }
        return false;
    }

    // ---------------------------------------------------------------- actions

    /** All groups -> each group in turn -> No group -> back to All groups. */
    private void cycleGroup() {
        List<String> options = new ArrayList<>();
        options.add(null);
        options.addAll(Waypoints.groups());
        options.add("");
        int at = 0;
        for (int k = 0; k < options.size(); k++) {
            String o = options.get(k);
            if (o == null ? groupFilter == null : o.equalsIgnoreCase(groupFilter == null ? "\u0000" : groupFilter)) {
                at = k;
                break;
            }
        }
        groupFilter = options.get((at + 1) % options.size());
        groupButton.setMessage(groupLabel());
        scroll = 0;
        refresh();
    }

    private void toggleGroupHidden() {
        if (groupFilter == null || groupFilter.isEmpty()) return;
        Waypoints.setGroupHidden(groupFilter, !Waypoints.isGroupHidden(groupFilter));
        updateButtons();
    }

    private void newWaypoint() {
        LocalPlayer p = this.minecraft.player;
        if (p == null) return;
        WaypointEditScreen screen = WaypointEditScreen.create(this, p.getBlockX(), p.getBlockY(), p.getBlockZ());
        this.minecraft.setScreen(screen);
    }

    private void edit() {
        if (selected != null) this.minecraft.setScreen(new WaypointEditScreen(this, selected));
    }

    /** A copy of the selected waypoint, opened in the editor as a new one. */
    private void duplicate() {
        if (selected == null) return;
        Waypoint c = selected.copy();
        c.name = selected.name + " copy";
        c.death = false;
        c.created = 0;
        c.waystone = null;      // a copy isn't linked to the waystone
        c.waystoneList = null;
        this.minecraft.setScreen(WaypointEditScreen.createFrom(this, c));
    }


    /** Posts the selected waypoint in chat for other players to add. */
    private void share() {
        if (selected != null) WaypointSharing.share(selected);
    }

    /** Tracks the selected waypoint, or stops tracking it. */
    private void toggleTrack() {
        if (selected == null) return;
        Waypoints.setTracked(Waypoints.tracked() == selected ? null : selected);
        updateButtons();
    }

    /** Teleports you to the selected waypoint (needs permission to use /tp) and closes the menu. */
    private void teleport() {
        LocalPlayer p = this.minecraft.player;
        if (selected == null || p == null || !p.hasPermissions(2)) return;
        p.connection.sendCommand("tp @s " + (selected.x + 0.5) + " " + selected.y + " " + (selected.z + 0.5));
        this.minecraft.setScreen(null);
    }

    /** Closes the menu and glides the map to the selected waypoint. */
    private void showOnMap() {
        if (selected == null) return;
        IsoMapScreen map = parent instanceof IsoMapScreen m ? m : new IsoMapScreen();
        map.glideTo(selected.x, selected.y, selected.z);
        this.minecraft.setScreen(map);
    }

    private void delete() {
        Waypoint w = selected;
        if (w == null) return;
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                Waypoints.remove(w);
                selected = null;
            }
            this.minecraft.setScreen(this);
        }, Component.literal("Delete waypoint?"),
                Component.literal("\"" + w.name + "\" will be deleted. This can't be undone.")));
    }

    /** Beam + icon -> Icon only -> Beam only -> Map only -> back to Beam + icon. */
    private void cycleWorldView() {
        Waypoint w = selected;
        if (w == null) return;
        if (w.inWorld && w.iconInWorld) {
            w.inWorld = false;
        } else if (w.iconInWorld) {
            w.inWorld = true;
            w.iconInWorld = false;
        } else if (w.inWorld) {
            w.inWorld = false;
        } else {
            w.inWorld = true;
            w.iconInWorld = true;
        }
        Waypoints.changed();
    }

    private void toggleWorld() {
        IsoMapConfig.WORLD_BEAMS.set(!IsoMapConfig.WORLD_BEAMS.get());
        IsoMapConfig.WORLD_BEAMS.save();
        worldButton.setMessage(worldLabel());
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        if (sort == Sort.DISTANCE) refresh(); // distances change as you move
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        g.fill(listLeft, listTop, listRight, listBottom, 0x60000000);

        if (Waypoints.list().isEmpty()) {
            if (Waypoints.canSave()) {
                g.drawCenteredString(this.font, "No waypoints yet.", this.width / 2, listTop + 16, 0xA0A0A0);
                g.drawCenteredString(this.font, "Press New, right-click the map, or press B in the world.",
                        this.width / 2, listTop + 30, 0x808080);
            } else {
                g.drawCenteredString(this.font, "Load into a world first.", this.width / 2, listTop + 16, 0xA0A0A0);
            }
            return;
        }
        if (rows.isEmpty()) {
            g.drawCenteredString(this.font, "No waypoints match.", this.width / 2, listTop + 16, 0xA0A0A0);
            return;
        }

        LocalPlayer p = this.minecraft.player;
        Waypoint tracked = Waypoints.tracked();
        g.enableScissor(listLeft, listTop, listRight, listBottom);
        for (int n = 0; n < rows.size(); n++) {
            int y = listTop + 2 + n * ROW_H - (int) scroll;
            if (y + ROW_H < listTop || y > listBottom) continue;
            Waypoint w = rows.get(n);
            boolean hidden = Waypoints.isHidden(w);
            boolean hover = mouseX >= listLeft && mouseX < listRight && mouseY >= listTop && mouseY < listBottom
                    && mouseY >= y && mouseY < y + ROW_H;
            if (w == selected) g.fill(listLeft + 2, y, listRight - 2, y + ROW_H - 2, 0x50FFFFFF);
            else if (hover) g.fill(listLeft + 2, y, listRight - 2, y + ROW_H - 2, 0x25FFFFFF);

            WaypointIcons.draw(g, w.icon, w.colour, listLeft + 6, y + 3, 16);
            g.drawString(this.font, Waypoints.displayName(w), listLeft + 28, y + 3, hidden ? 0x707070 : w.colour & 0xFFFFFF);
            String info = "X " + w.x + "  Y " + w.y + "  Z " + w.z;
            if (p != null) info += "   " + distance(p, w) + " m";
            if (!w.groupName().isBlank()) info += "   [" + w.groupName().trim() + "]";
            g.drawString(this.font, info, listLeft + 28, y + 13, 0x909090);

            String tag;
            int tagColour;
            if (w == tracked) {
                tag = "Tracking";
                tagColour = 0xFFD24A;
            } else if (hidden) {
                tag = "Hidden";
                tagColour = 0x808080;
            } else {
                tag = worldMode(w);
                tagColour = (w.inWorld || w.iconInWorld) ? 0x80C080 : 0x808080;
            }
            g.drawString(this.font, tag, listRight - 8 - this.font.width(tag), y + 8, tagColour);
        }
        g.disableScissor();
    }

    public static int distance(LocalPlayer p, Waypoint w) {
        double dx = w.x + 0.5 - p.getX(), dy = w.y - p.getY(), dz = w.z + 0.5 - p.getZ();
        return (int) Math.round(Math.sqrt(dx * dx + dy * dy + dz * dz));
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button == 0 && mouseX >= listLeft && mouseX < listRight && mouseY >= listTop && mouseY < listBottom) {
            int row = (int) Math.floor((mouseY - listTop - 2 + scroll) / ROW_H);
            if (row >= 0 && row < rows.size()) {
                Waypoint w = rows.get(row);
                long now = Util.getMillis();
                if (w == selected && w == lastClicked && now - lastClickTime < 300) {
                    edit(); // double-click
                    return true;
                }
                selected = w;
                lastClicked = w;
                lastClickTime = now;
                updateButtons();
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        scroll -= scrollY * ROW_H;
        clampScroll();
        return true;
    }

    private void clampScroll() {
        int content = rows.size() * ROW_H + 4;
        int max = Math.max(0, content - (listBottom - listTop));
        scroll = Math.max(0, Math.min(max, scroll));
    }
}