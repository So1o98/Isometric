package com.iso.map.client.waypoint;

import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.IntConsumer;

/** Making or changing a waypoint: name, position, group, colour, icon, style and what shows in the world. */
public class WaypointEditScreen extends Screen {

    /** Colours to pick from (the Minecraft text colours, plus orange and brown). */
    public static final int[] COLOURS = {
            0xFFFFFF, 0xAAAAAA, 0x555555, 0xFFFF55, 0xFFAA00, 0xFF8800, 0x8B5A2B, 0xFF5555,
            0xAA0000, 0xFF55FF, 0xAA00AA, 0x5555FF, 0x55FFFF, 0x00AAAA, 0x55FF55, 0x00AA00};
    private static final int SWATCH = 13;
    private static final int CELL = 18;
    private static final int MAX_RESULTS = 12;
    private static final int ROW_NAME = 28, ROW_POS = 52, ROW_GROUP = 76, ROW_COLOUR = 101, ROW_SYMBOLS = 118,
            ROW_SEARCH = 140, ROW_ITEMS = 162, ROW_STYLE = 184, ROW_WORLD = 206;

    private final Screen parent;
    private final Waypoint original; // null when making a new one
    private final Waypoint w;        // the copy being edited
    private EditBox nameBox, groupBox, searchBox;
    private final List<String> results = new ArrayList<>();
    private int left, cx;

    /** A group you've used before, shown as a small clickable chip next to the group box. */
    private record Chip(String name, int x, int w) {}

    /** Edit an existing waypoint. parent = screen to go back to (null = back to the game). */
    public WaypointEditScreen(Screen parent, Waypoint existing) {
        this(parent, existing, existing.copy(), "Edit waypoint");
    }

    private WaypointEditScreen(Screen parent, Waypoint original, Waypoint working, String title) {
        super(Component.literal(title));
        this.parent = parent;
        this.original = original;
        this.w = working;
    }

    /** A new waypoint at a position, with a random colour. */
    public static WaypointEditScreen create(Screen parent, int x, int y, int z) {
        int colour = COLOURS[3 + (int) (Math.random() * (COLOURS.length - 3))]; // skip the greys
        Waypoint w = new Waypoint("Waypoint", x, y, z, colour, "symbol:flag");
        return new WaypointEditScreen(parent, null, w, "New waypoint");
    }

    /** A new waypoint that starts as a copy of another (for Duplicate). */
    public static WaypointEditScreen createFrom(Screen parent, Waypoint template) {
        return new WaypointEditScreen(parent, null, template, "New waypoint");
    }

    @Override
    protected void init() {
        left = this.width / 2 - 135;
        cx = left + 48;

        nameBox = new EditBox(this.font, cx, ROW_NAME, 170, 18, Component.literal("Name"));
        nameBox.setMaxLength(32);
        nameBox.setValue(w.name);
        nameBox.setResponder(s -> w.name = s);
        addRenderableWidget(nameBox);

        coordBox(cx, w.x, v -> w.x = v);
        coordBox(cx + 58, w.y, v -> w.y = v);
        coordBox(cx + 116, w.z, v -> w.z = v);

        groupBox = new EditBox(this.font, cx, ROW_GROUP, 110, 18, Component.literal("Group"));
        groupBox.setMaxLength(24);
        groupBox.setHint(Component.literal("e.g. Bases").withStyle(ChatFormatting.DARK_GRAY));
        groupBox.setValue(w.groupName());
        groupBox.setResponder(s -> w.group = s);
        addRenderableWidget(groupBox);

        searchBox = new EditBox(this.font, cx, ROW_SEARCH, 130, 18, Component.literal("Search items"));
        searchBox.setHint(Component.literal("Search items...").withStyle(ChatFormatting.DARK_GRAY));
        searchBox.setResponder(s -> updateResults());
        addRenderableWidget(searchBox);
        addRenderableWidget(Button.builder(Component.literal("Held item"), b -> useHeldItem())
                .bounds(cx + 136, ROW_SEARCH, 80, 18).build());

        // Style: beam of light or flag.
        addRenderableWidget(Button.builder(styleLabel(), b -> {
            w.marker = w.isFlag() ? "beam" : "flag";
            b.setMessage(styleLabel());
        }).bounds(cx, ROW_STYLE, 216, 18).build());

        // What shows in the world.
        addRenderableWidget(Button.builder(markerLabel(), b -> {
            w.inWorld = !w.inWorld;
            b.setMessage(markerLabel());
        }).bounds(cx, ROW_WORLD, 106, 18).build());
        addRenderableWidget(Button.builder(iconLabel(), b -> {
            w.iconInWorld = !w.iconInWorld;
            b.setMessage(iconLabel());
        }).bounds(cx + 110, ROW_WORLD, 106, 18).build());

        int by = this.height - 26;
        if (original != null) {
            addRenderableWidget(Button.builder(Component.literal("Save"), b -> save())
                    .bounds(this.width / 2 - 154, by, 100, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Delete"), b -> confirmDelete())
                    .bounds(this.width / 2 - 50, by, 100, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                    .bounds(this.width / 2 + 54, by, 100, 20).build());
        } else {
            addRenderableWidget(Button.builder(Component.literal("Save"), b -> save())
                    .bounds(this.width / 2 - 102, by, 100, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Cancel"), b -> onClose())
                    .bounds(this.width / 2 + 2, by, 100, 20).build());
        }
        setInitialFocus(nameBox);
        updateResults();
    }

    private void coordBox(int x, int value, IntConsumer set) {
        EditBox box = new EditBox(this.font, x, ROW_POS, 54, 18, Component.literal("Coordinate"));
        box.setMaxLength(9);
        box.setFilter(s -> s.matches("-?\\d*"));
        box.setValue(Integer.toString(value));
        box.setResponder(s -> {
            try {
                set.accept(Integer.parseInt(s));
            } catch (NumberFormatException ignored) {
                // empty or just "-" while typing: keep the last good number
            }
        });
        addRenderableWidget(box);
    }

    private Component styleLabel() {
        return Component.literal(w.isFlag() ? "Flag" : "Beam of light");
    }

    private Component markerLabel() {
        return Component.literal((w.isFlag() ? "Flag" : "Beam") + ": " + (w.inWorld ? "ON" : "OFF"));
    }

    private Component iconLabel() {
        return Component.literal("Icon: " + (w.iconInWorld ? "ON" : "OFF"));
    }

    private void useHeldItem() {
        if (this.minecraft.player == null) return;
        ItemStack held = this.minecraft.player.getMainHandItem();
        if (held.isEmpty()) held = this.minecraft.player.getOffhandItem();
        if (!held.isEmpty()) w.icon = WaypointIcons.itemId(held.getItem());
    }

    /** Items whose name or id contains what's typed in the search box. */
    private void updateResults() {
        results.clear();
        if (searchBox == null) return;
        String q = searchBox.getValue().trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return;
        for (Item item : BuiltInRegistries.ITEM) {
            if (item == Items.AIR) continue;
            ResourceLocation key = BuiltInRegistries.ITEM.getKey(item);
            if (key.getPath().contains(q)
                    || item.getDescription().getString().toLowerCase(Locale.ROOT).contains(q)) {
                results.add(key.toString());
                if (results.size() >= MAX_RESULTS) break;
            }
        }
    }

    /** Groups you've used before that match what's typed, as chips that fit beside the group box. */
    private List<Chip> chips() {
        List<Chip> out = new ArrayList<>();
        String current = w.groupName().trim();
        String typed = current.toLowerCase(Locale.ROOT);
        int x = cx + 114, max = cx + 216;
        for (String name : Waypoints.groups()) {
            if (name.equalsIgnoreCase(current)) continue;
            if (!typed.isEmpty() && !name.toLowerCase(Locale.ROOT).startsWith(typed)) continue;
            int cw = this.font.width(name) + 6;
            if (x + cw > max) break;
            out.add(new Chip(name, x, cw));
            x += cw + 3;
        }
        return out;
    }

    private void save() {
        String name = w.name == null ? "" : w.name.trim();
        w.name = name.isEmpty() ? "Waypoint" : name;
        w.group = w.groupName().trim();
        if (original == null) {
            Waypoints.add(w);
        } else {
            original.copyFrom(w);
            Waypoints.changed();
        }
        onClose();
    }

    private void confirmDelete() {
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                Waypoints.remove(original);
                this.minecraft.setScreen(parent);
            } else {
                this.minecraft.setScreen(this);
            }
        }, Component.literal("Delete waypoint?"),
                Component.literal("\"" + original.name + "\" will be deleted. This can't be undone.")));
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);

        int label = 0xA0A0A0;
        g.drawString(this.font, "Name", left, ROW_NAME + 5, label);
        g.drawString(this.font, "X Y Z", left, ROW_POS + 5, label);
        g.drawString(this.font, "Group", left, ROW_GROUP + 5, label);
        g.drawString(this.font, "Colour", left, ROW_COLOUR + 2, label);
        g.drawString(this.font, "Symbol", left, ROW_SYMBOLS + 5, label);
        g.drawString(this.font, "Item", left, ROW_SEARCH + 5, label);
        g.drawString(this.font, "Style", left, ROW_STYLE + 5, label);
        g.drawString(this.font, "In world", left, ROW_WORLD + 5, label);

        // Preview next to the name.
        WaypointIcons.draw(g, w.icon, w.colour, cx + 176, ROW_NAME + 1, 16);

        String hoverText = null;

        // Group chips
        for (Chip c : chips()) {
            boolean hover = mouseX >= c.x() && mouseX < c.x() + c.w() && mouseY >= ROW_GROUP + 3 && mouseY < ROW_GROUP + 15;
            g.fill(c.x(), ROW_GROUP + 3, c.x() + c.w(), ROW_GROUP + 15, hover ? 0x90FFFFFF : 0x40FFFFFF);
            g.drawString(this.font, c.name(), c.x() + 3, ROW_GROUP + 5, 0xFFFFFF);
        }

        // Colours
        for (int k = 0; k < COLOURS.length; k++) {
            int x = cx + k * SWATCH, y = ROW_COLOUR;
            boolean selected = (w.colour & 0xFFFFFF) == COLOURS[k];
            boolean hover = inside(mouseX, mouseY, x, y, SWATCH - 1);
            if (selected) g.fill(x - 1, y - 1, x + SWATCH, y + SWATCH, 0xFFFFFFFF);
            else if (hover) g.fill(x - 1, y - 1, x + SWATCH, y + SWATCH, 0xFF808080);
            g.fill(x, y, x + SWATCH - 1, y + SWATCH - 1, 0xFF000000 | COLOURS[k]);
        }

        // Built-in symbols
        for (int k = 0; k < WaypointIcons.SYMBOLS.length; k++) {
            int x = cx + k * CELL, y = ROW_SYMBOLS;
            String id = "symbol:" + WaypointIcons.SYMBOLS[k];
            boolean hover = inside(mouseX, mouseY, x, y, CELL - 1);
            if (id.equals(w.icon)) g.fill(x, y, x + CELL - 1, y + CELL - 1, 0x70FFFFFF);
            else if (hover) g.fill(x, y, x + CELL - 1, y + CELL - 1, 0x30FFFFFF);
            WaypointIcons.draw(g, id, w.colour, x + 1, y + 1, 16);
            if (hover) hoverText = WaypointIcons.displayName(id);
        }

        // Item search results
        for (int k = 0; k < results.size(); k++) {
            int x = cx + k * CELL, y = ROW_ITEMS;
            String id = "item:" + results.get(k);
            boolean hover = inside(mouseX, mouseY, x, y, CELL - 1);
            if (id.equals(w.icon)) g.fill(x, y, x + CELL - 1, y + CELL - 1, 0x70FFFFFF);
            else if (hover) g.fill(x, y, x + CELL - 1, y + CELL - 1, 0x30FFFFFF);
            WaypointIcons.draw(g, id, w.colour, x + 1, y + 1, 16);
            if (hover) hoverText = WaypointIcons.displayName(id);
        }
        if (results.isEmpty()) {
            String msg = searchBox.getValue().isBlank() ? "Type to find any item or block" : "No items found";
            g.drawString(this.font, msg, cx, ROW_ITEMS + 5, 0x808080);
        }

        if (hoverText != null) g.renderTooltip(this.font, Component.literal(hoverText), mouseX, mouseY);
    }

    private static boolean inside(double mx, double my, int x, int y, int size) {
        return mx >= x && my >= y && mx < x + size && my < y + size;
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // Group chips first: they sit beside the group box, not inside any widget.
        if (button == 0) {
            for (Chip c : chips()) {
                if (mouseX >= c.x() && mouseX < c.x() + c.w() && mouseY >= ROW_GROUP + 3 && mouseY < ROW_GROUP + 15) {
                    w.group = c.name();
                    groupBox.setValue(c.name());
                    return true;
                }
            }
        }
        if (super.mouseClicked(mouseX, mouseY, button)) {
            rebuildLabels();
            return true;
        }
        if (button != 0) return false;
        for (int k = 0; k < COLOURS.length; k++) {
            if (inside(mouseX, mouseY, cx + k * SWATCH, ROW_COLOUR, SWATCH - 1)) {
                w.colour = COLOURS[k];
                return true;
            }
        }
        for (int k = 0; k < WaypointIcons.SYMBOLS.length; k++) {
            if (inside(mouseX, mouseY, cx + k * CELL, ROW_SYMBOLS, CELL - 1)) {
                w.icon = "symbol:" + WaypointIcons.SYMBOLS[k];
                return true;
            }
        }
        for (int k = 0; k < results.size(); k++) {
            if (inside(mouseX, mouseY, cx + k * CELL, ROW_ITEMS, CELL - 1)) {
                w.icon = "item:" + results.get(k);
                return true;
            }
        }
        return false;
    }

    /** After the style changes, the "Beam: ON" / "Flag: ON" switch needs its new name. */
    private void rebuildLabels() {
        for (var child : this.children()) {
            if (child instanceof Button b && b.getY() == ROW_WORLD && b.getX() == cx) {
                b.setMessage(markerLabel());
            }
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER)
                && (nameBox.isFocused() || groupBox.isFocused())) {
            save();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
}