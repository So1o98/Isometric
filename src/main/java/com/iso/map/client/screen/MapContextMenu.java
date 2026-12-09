package com.iso.map.client.screen;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;

import java.util.List;

/** A small pop-up list of options, shown where you right-click on the map. */
public final class MapContextMenu {

    /** One option: its text, what it does, and whether it can be clicked. */
    public record Entry(String label, Runnable action, boolean enabled) {
        public Entry(String label, Runnable action) {
            this(label, action, true);
        }
    }

    private static final int ROW = 12;
    private static final int PAD = 5;

    private final String title;       // may be null
    private final int titleColour;
    private final List<Entry> entries;
    private final int x, y, w, h;

    /** Opens just below-right of the mouse, moved so it always fits inside the given area. */
    public MapContextMenu(Font font, String title, int titleColour, List<Entry> entries,
                          int mouseX, int mouseY, int minX, int minY, int maxX, int maxY) {
        this.title = title;
        this.titleColour = titleColour;
        this.entries = entries;

        int widest = title != null ? font.width(title) : 0;
        for (Entry e : entries) widest = Math.max(widest, font.width(e.label()));
        int ww = widest + PAD * 2 + 4;
        int hh = entries.size() * ROW + PAD * 2 - 2 + (title != null ? ROW + 3 : 0);

        int px = mouseX + 2, py = mouseY + 2;
        if (px + ww > maxX) px = mouseX - ww - 2;
        if (py + hh > maxY) py = maxY - hh;
        this.x = Math.max(minX, px);
        this.y = Math.max(minY, py);
        this.w = ww;
        this.h = hh;
    }

    public boolean contains(double mx, double my) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private int firstRowY() {
        return y + PAD + (title != null ? ROW + 3 : 0);
    }

    private int entryAt(double mx, double my) {
        if (!contains(mx, my)) return -1;
        int row = (int) Math.floor((my - (firstRowY() - 2)) / ROW);
        return row >= 0 && row < entries.size() ? row : -1;
    }

    public void render(GuiGraphics g, Font font, int mouseX, int mouseY) {
        g.pose().pushPose();
        g.pose().translate(0, 0, 400); // above everything else on the map, items included
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, 0xFF5A5A5A);
        g.fill(x, y, x + w, y + h, 0xF0141414);
        if (title != null) {
            g.drawString(font, title, x + PAD + 2, y + PAD, titleColour);
            g.fill(x + 3, y + PAD + ROW, x + w - 3, y + PAD + ROW + 1, 0xFF3A3A3A);
        }
        int hover = entryAt(mouseX, mouseY);
        int ry = firstRowY();
        for (int i = 0; i < entries.size(); i++) {
            Entry e = entries.get(i);
            int rowTop = ry + i * ROW - 2;
            if (i == hover && e.enabled()) g.fill(x + 2, rowTop, x + w - 2, rowTop + ROW, 0x40FFFFFF);
            g.drawString(font, e.label(), x + PAD + 2, ry + i * ROW, e.enabled() ? 0xFFFFFF : 0x707070);
        }
        g.pose().popPose();
    }

    /** Runs the option under the mouse. Returns true if one ran (so the menu should close). */
    public boolean click(double mx, double my) {
        int i = entryAt(mx, my);
        if (i < 0 || !entries.get(i).enabled()) return false;
        entries.get(i).action().run();
        return true;
    }
}