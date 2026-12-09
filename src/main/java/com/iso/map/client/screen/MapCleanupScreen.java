package com.iso.map.client.screen;

import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.data.MapCleanup;
import net.minecraft.Util;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/** Every saved map (servers and single-player worlds), how much space each uses, and a way to delete them. */
public class MapCleanupScreen extends Screen {
    private static final int ROW_H = 24;
    private static final int DELETE_W = 52;

    /** One saved map. size = -1 while it's still being counted. */
    private static final class Entry {
        final Path folder;
        final String name;
        final String kind;
        final boolean inUse;
        volatile long size = -1;

        Entry(Path folder, String name, String kind, boolean inUse) {
            this.folder = folder;
            this.name = name;
            this.kind = kind;
            this.inUse = inUse;
        }
    }

    private final Screen parent;
    private final List<Entry> entries = new ArrayList<>();
    private boolean scanned = false;
    private int listTop, listBottom, listLeft, listRight;
    private double scroll = 0;

    public MapCleanupScreen(Screen parent) {
        super(Component.literal("Saved maps"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        listLeft = this.width / 2 - 160;
        listRight = this.width / 2 + 160;
        listTop = 32;
        listBottom = this.height - 44;
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(this.width / 2 - 50, this.height - 28, 100, 20).build());
        if (!scanned) {
            scanned = true;
            scan();
        }
    }

    /** Lists the map folders, and counts their sizes in the background. */
    private void scan() {
        entries.clear();
        Path maps = this.minecraft.gameDirectory.toPath().resolve("isomap");
        if (!Files.isDirectory(maps)) return;
        Path current = ExploredMap.mapFolder(); // .../isomap/<world>/<dimension>, or null
        Path currentWorld = current != null && current.getParent() != null
                ? current.getParent().toAbsolutePath().normalize() : null;

        try (DirectoryStream<Path> stream = Files.newDirectoryStream(maps)) {
            for (Path p : stream) {
                if (!Files.isDirectory(p)) continue;
                String folder = p.getFileName().toString();
                String name, kind;
                if (folder.startsWith("sp_")) {
                    name = folder.substring(3).replace('_', ' ');
                    kind = "Single-player";
                } else if (folder.startsWith("mp_")) {
                    name = folder.substring(3);
                    kind = "Server";
                } else {
                    name = folder;
                    kind = "Other";
                }
                boolean inUse = currentWorld != null && currentWorld.equals(p.toAbsolutePath().normalize());
                entries.add(new Entry(p, name, kind, inUse));
            }
        } catch (IOException e) {
            return;
        }
        entries.sort(Comparator.comparing((Entry e) -> e.kind).thenComparing(e -> e.name.toLowerCase(Locale.ROOT)));
        for (Entry e : entries) {
            Util.ioPool().execute(() -> e.size = folderSize(e.folder));
        }
    }

    private static long folderSize(Path folder) {
        try (Stream<Path> walk = Files.walk(folder)) {
            return walk.filter(Files::isRegularFile).mapToLong(p -> {
                try {
                    return Files.size(p);
                } catch (IOException e) {
                    return 0;
                }
            }).sum();
        } catch (IOException e) {
            return 0;
        }
    }

    private static String formatSize(long bytes) {
        if (bytes < 0) return "counting...";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%.2f GB", bytes / (1024.0 * 1024 * 1024));
    }

    private void confirmDelete(Entry e) {
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                entries.remove(e);
                Util.ioPool().execute(() -> MapCleanup.deleteFolder(e.folder));
                clampScroll();
            }
            this.minecraft.setScreen(this);
        }, Component.literal("Delete saved map?"),
                Component.literal("The map of \"" + e.name + "\" (" + formatSize(e.size)
                        + ") will be deleted. Your waypoints for it go too. This can't be undone.")));
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }

    // ---------------------------------------------------------------- drawing

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, 12, 0xFFFFFF);
        g.fill(listLeft, listTop, listRight, listBottom, 0x60000000);

        if (entries.isEmpty()) {
            g.drawCenteredString(this.font, "No saved maps.", this.width / 2, listTop + 16, 0xA0A0A0);
        }

        long total = 0;
        boolean counting = false;
        g.enableScissor(listLeft, listTop, listRight, listBottom);
        for (int n = 0; n < entries.size(); n++) {
            Entry e = entries.get(n);
            if (e.size < 0) counting = true;
            else total += e.size;
            int y = listTop + 2 + n * ROW_H - (int) scroll;
            if (y + ROW_H < listTop || y > listBottom) continue;

            g.drawString(this.font, this.font.plainSubstrByWidth(e.name, 200), listLeft + 8, y + 3, 0xFFFFFF);
            g.drawString(this.font, e.kind + "   " + formatSize(e.size), listLeft + 8, y + 13, 0x909090);

            int bx = listRight - DELETE_W - 6, by = y + 3;
            if (e.inUse) {
                g.drawString(this.font, "In use", bx + (DELETE_W - this.font.width("In use")) / 2, by + 5, 0x80C080);
            } else {
                boolean hover = mouseX >= bx && mouseX < bx + DELETE_W && mouseY >= by && mouseY < by + 16
                        && mouseY >= listTop && mouseY < listBottom;
                g.fill(bx, by, bx + DELETE_W, by + 16, hover ? 0xFFB03030 : 0xFF6A2020);
                g.drawCenteredString(this.font, "Delete", bx + DELETE_W / 2, by + 4, 0xFFFFFF);
            }
        }
        g.disableScissor();

        String totalText = "Total: " + formatSize(total) + (counting ? " (still counting)" : "");
        g.drawString(this.font, totalText, listLeft, listBottom + 4, 0xA0A0A0);
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0 || mouseY < listTop || mouseY >= listBottom) return false;
        int bx = listRight - DELETE_W - 6;
        if (mouseX < bx || mouseX >= bx + DELETE_W) return false;
        for (int n = 0; n < entries.size(); n++) {
            int by = listTop + 2 + n * ROW_H - (int) scroll + 3;
            if (mouseY >= by && mouseY < by + 16) {
                Entry e = entries.get(n);
                if (!e.inUse) confirmDelete(e);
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
        int content = entries.size() * ROW_H + 4;
        int max = Math.max(0, content - (listBottom - listTop));
        scroll = Math.max(0, Math.min(max, scroll));
    }
}