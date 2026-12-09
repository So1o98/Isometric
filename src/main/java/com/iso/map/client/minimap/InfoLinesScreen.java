package com.iso.map.client.minimap;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Choose the minimap's info lines: drag rows between "Shown" and "Not shown", and up and down to
 * change the order. Clicking a row (without dragging) moves it to the other list.
 */
public class InfoLinesScreen extends Screen {
    private static final int COL_W = 170, GAP = 16, ROW_H = 20, TOP = 50;
    private static final int DRAG_START = 3; // pixels the mouse must move before a click becomes a drag

    private final Screen parent;
    /** [0] = shown (in order), [1] = not shown. */
    private final List<List<String>> lists = List.of(new ArrayList<>(), new ArrayList<>());
    private final double[] scroll = new double[2];
    private boolean loaded = false;

    // The row being pressed or dragged.
    private String pressed;
    private int pressedCol, pressedIndex;
    private double pressX, pressY, grabOffsetY;
    private boolean dragging;

    public InfoLinesScreen(Screen parent) {
        super(Component.literal("Minimap info lines"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        if (!loaded) {
            load();
            loaded = true;
        }
        int by = this.height - 28;
        addRenderableWidget(Button.builder(Component.literal("Reset"), b -> reset())
                .bounds(this.width / 2 - 154, by, 100, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 + 54, by, 100, 20).build());
    }

    private void load() {
        List<String> all = InfoDisplay.allIds();
        Set<String> hidden = InfoLineConfig.hidden();
        List<String> shown = lists.get(0), notShown = lists.get(1);
        shown.clear();
        notShown.clear();
        for (String id : InfoLineConfig.shown()) {
            if (all.contains(id) && !shown.contains(id)) shown.add(id);
        }
        for (String id : InfoDisplay.externalIds()) { // other mods' lines are shown until hidden
            if (!shown.contains(id) && !hidden.contains(id)) shown.add(id);
        }
        for (String id : all) {
            if (!shown.contains(id)) notShown.add(id);
        }
    }

    private void reset() {
        List<String> all = InfoDisplay.allIds();
        List<String> shown = lists.get(0), notShown = lists.get(1);
        shown.clear();
        notShown.clear();
        for (String id : InfoLineConfig.DEFAULT_SHOWN) {
            if (all.contains(id)) shown.add(id);
        }
        shown.addAll(InfoDisplay.externalIds());
        for (String id : all) {
            if (!shown.contains(id)) notShown.add(id);
        }
        scroll[0] = scroll[1] = 0;
    }

    @Override
    public void onClose() {
        InfoLineConfig.save(lists.get(0), lists.get(1));
        this.minecraft.setScreen(parent);
    }

    // ---------------------------------------------------------------- layout

    private int colX(int col) {
        return col == 0 ? this.width / 2 - GAP / 2 - COL_W : this.width / 2 + GAP / 2;
    }

    private int listBottom() {
        return this.height - 36;
    }

    private int rowY(int col, int index) {
        return TOP + index * ROW_H - (int) scroll[col];
    }

    /** Which list the mouse is over (by side of the screen), or -1 if outside the lists. */
    private int columnAt(double mx, double my) {
        if (my < TOP - 16 || my > listBottom()) return -1;
        if (mx >= colX(0) - 4 && mx <= colX(0) + COL_W + 4) return 0;
        if (mx >= colX(1) - 4 && mx <= colX(1) + COL_W + 4) return 1;
        return -1;
    }

    /** Where a dragged row would go in a list, from the mouse's height. */
    private int insertIndex(int col, double my) {
        int i = (int) Math.floor((my - TOP + scroll[col] + ROW_H / 2.0) / ROW_H);
        return Mth.clamp(i, 0, lists.get(col).size());
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 10, 0xFFFFFF);
        g.drawCenteredString(this.font, "Drag lines to reorder them, or between the lists to show or hide them.",
                this.width / 2, 24, 0xA0A0A0);

        String[] headers = {"Shown (top to bottom)", "Not shown"};
        int dropCol = dragging ? columnAt(mouseX, mouseY) : -1;
        for (int col = 0; col < 2; col++) {
            int x = colX(col);
            g.drawString(this.font, headers[col], x, TOP - 13, 0xFFFFFF);
            g.fill(x - 3, TOP - 3, x + COL_W + 3, listBottom(), 0x60000000);
            g.enableScissor(x - 3, TOP - 3, x + COL_W + 3, listBottom());
            List<String> list = lists.get(col);
            for (int i = 0; i < list.size(); i++) {
                int y = rowY(col, i);
                boolean hover = !dragging && mouseX >= x && mouseX < x + COL_W && mouseY >= y && mouseY < y + ROW_H - 2;
                drawRow(g, x, y, list.get(i), hover);
            }
            if (col == dropCol) { // where the dragged row would land
                int y = rowY(col, insertIndex(col, mouseY - grabOffsetY + ROW_H / 2.0)) - 2;
                g.fill(x, y, x + COL_W, y + 2, 0xFFFFD24A);
            }
            if (list.isEmpty()) {
                g.drawCenteredString(this.font, col == 0 ? "Nothing shown" : "Everything is shown",
                        x + COL_W / 2, TOP + 6, 0x808080);
            }
            g.disableScissor();
        }

        // The row being dragged follows the mouse, on top of everything.
        if (dragging && pressed != null) {
            g.pose().pushPose();
            g.pose().translate(0, 0, 400);
            int x = (int) Math.round(mouseX - (pressX - colX(pressedCol)));
            int y = (int) Math.round(mouseY - grabOffsetY);
            drawRow(g, x, y, pressed, true);
            g.pose().popPose();
        }
    }

    private void drawRow(GuiGraphics g, int x, int y, String id, boolean highlight) {
        g.fill(x, y, x + COL_W, y + ROW_H - 2, highlight ? 0xFF4A4A4A : 0xFF2C2C2C);
        g.renderOutline(x, y, COL_W, ROW_H - 2, 0xFF5A5A5A);
        String label = InfoDisplay.label(id);
        g.drawString(this.font, "=", x + 5, y + 5, 0xFF808080, false);
        g.drawString(this.font, label, x + 14, y + 5, 0xFFFFFFFF, false);
        Component preview = InfoDisplay.preview(id, this.minecraft);
        if (preview != null) {
            int room = COL_W - 14 - this.font.width(label) - 12;
            if (room > 10) {
                String text = this.font.plainSubstrByWidth(preview.getString(), room);
                g.drawString(this.font, text, x + COL_W - 5 - this.font.width(text), y + 5, 0xFF909090, false);
            }
        }
    }

    // ---------------------------------------------------------------- mouse

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        for (int col = 0; col < 2; col++) {
            int x = colX(col);
            if (mouseX < x || mouseX >= x + COL_W || mouseY < TOP - 3 || mouseY > listBottom()) continue;
            List<String> list = lists.get(col);
            for (int i = 0; i < list.size(); i++) {
                int y = rowY(col, i);
                if (mouseY >= y && mouseY < y + ROW_H - 2) {
                    pressed = list.get(i);
                    pressedCol = col;
                    pressedIndex = i;
                    pressX = mouseX;
                    pressY = mouseY;
                    grabOffsetY = mouseY - y;
                    dragging = false;
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (pressed != null && !dragging
                && Math.hypot(mouseX - pressX, mouseY - pressY) >= DRAG_START) {
            dragging = true;
            lists.get(pressedCol).remove(pressed); // lifted out while it's being dragged
        }
        if (dragging) return true;
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (pressed != null) {
            if (dragging) {
                int col = columnAt(mouseX, mouseY);
                if (col >= 0) {
                    lists.get(col).add(insertIndex(col, mouseY - grabOffsetY + ROW_H / 2.0), pressed);
                } else {
                    lists.get(pressedCol).add(Math.min(pressedIndex, lists.get(pressedCol).size()), pressed); // put back
                }
            } else {
                // A click: move it to the end of the other list.
                lists.get(pressedCol).remove(pressed);
                lists.get(1 - pressedCol).add(pressed);
            }
            pressed = null;
            dragging = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int col = mouseX < this.width / 2.0 ? 0 : 1;
        int content = lists.get(col).size() * ROW_H;
        int max = Math.max(0, content - (listBottom() - TOP));
        scroll[col] = Mth.clamp(scroll[col] - scrollY * ROW_H, 0, max);
        return true;
    }
}