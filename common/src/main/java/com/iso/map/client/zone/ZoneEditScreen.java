package com.iso.map.client.zone;

import com.iso.map.client.waypoint.WaypointEditScreen;
import com.iso.map.network.ZoneData;
import com.iso.map.zone.ZoneShape;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** Naming a zone and picking its colour (and whether it's shared), after drawing it or from the right-click menu. */
public class ZoneEditScreen extends Screen {
    private static final int[] COLOURS = WaypointEditScreen.COLOURS;
    private static final int SWATCH = 13;
    private static final int ROW_NAME = 40, ROW_COLOUR = 68, ROW_SHARE = 90, ROW_INFO = 116;

    private final Screen parent;
    private final Zone original; // null when making a new one
    private final Zone z;        // the copy being edited
    private boolean share;
    private EditBox nameBox;
    private int left, cx;

    /** Edit an existing zone. parent = screen to go back to. */
    public ZoneEditScreen(Screen parent, Zone existing) {
        this(parent, existing, existing.copy(), "Edit zone");
    }

    private ZoneEditScreen(Screen parent, Zone original, Zone working, String title) {
        super(Component.literal(title));
        this.parent = parent;
        this.original = original;
        this.z = working;
        this.share = working.isShared();
    }

    /**
     * A new zone from a drawn outline (corner points x0, z0, x1, z1, ...) and each corner's height,
     * with a random colour.
     */
    public static ZoneEditScreen create(Screen parent, int[] outline, int[] heights) {
        Zone zone = new Zone();
        zone.name = "Zone";
        zone.colour = COLOURS[3 + (int) (Math.random() * (COLOURS.length - 3))]; // skip the greys
        zone.points = outline;
        zone.heights = heights;
        return new ZoneEditScreen(parent, null, zone, "New zone");
    }

    @Override
    protected void init() {
        left = this.width / 2 - 120;
        cx = left + 48;

        nameBox = new EditBox(this.font, cx, ROW_NAME, 170, 18, Component.literal("Name"));
        nameBox.setMaxLength(ZoneData.MAX_NAME);
        nameBox.setValue(z.name);
        nameBox.setResponder(s -> z.name = s);
        addRenderableWidget(nameBox);

        // Sharing: only when the server can take shared zones.
        Zones.Sharing sharing = Zones.sharing();
        if (sharing == Zones.Sharing.OPTIONAL) {
            addRenderableWidget(Button.builder(shareLabel(), b -> {
                share = !share;
                b.setMessage(shareLabel());
            }).bounds(cx, ROW_SHARE, 170, 20).build());
        } else if (sharing == Zones.Sharing.ALWAYS) {
            Button b = Button.builder(Component.literal("Shared with everyone"), x -> {})
                    .bounds(cx, ROW_SHARE, 170, 20).build();
            b.active = false; // the server's setting decides
            addRenderableWidget(b);
        }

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
    }

    private Component shareLabel() {
        return Component.literal(share ? "Shared with everyone: ON" : "Shared with everyone: OFF");
    }

    private void save() {
        String name = z.name == null ? "" : z.name.trim();
        z.name = name.isEmpty() ? "Zone" : name;
        if (original == null) {
            Zones.add(z, share);
        } else {
            Zones.update(original, z, share);
        }
        onClose();
    }

    private void confirmDelete() {
        this.minecraft.setScreen(new ConfirmScreen(yes -> {
            if (yes) {
                Zones.remove(original);
                this.minecraft.setScreen(parent);
            } else {
                this.minecraft.setScreen(this);
            }
        }, Component.literal("Delete zone?"),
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
        g.drawCenteredString(this.font, this.title, this.width / 2, 14, 0xFFFFFF);

        int label = 0xA0A0A0;
        g.drawString(this.font, "Name", left, ROW_NAME + 5, label);
        g.drawString(this.font, "Colour", left, ROW_COLOUR + 3, label);

        for (int k = 0; k < COLOURS.length; k++) {
            int x = cx + k * SWATCH, y = ROW_COLOUR;
            boolean selected = (z.colour & 0xFFFFFF) == COLOURS[k];
            boolean hover = inside(mouseX, mouseY, x, y, SWATCH - 1);
            if (selected) g.fill(x - 1, y - 1, x + SWATCH, y + SWATCH, 0xFFFFFFFF);
            else if (hover) g.fill(x - 1, y - 1, x + SWATCH, y + SWATCH, 0xFF808080);
            g.fill(x, y, x + SWATCH - 1, y + SWATCH - 1, 0xFF000000 | COLOURS[k]);
        }

        Zones.Sharing sharing = Zones.sharing();
        if (sharing != Zones.Sharing.NONE) g.drawString(this.font, "Sharing", left, ROW_SHARE + 6, label);

        // How big it is, and who drew it (for someone else's shared zone).
        ZoneShape shape = z.shape();
        String info = shape == null ? "" : String.format("%,d blocks", shape.blockCount());
        if (z.isShared() && z.ownerName != null && !z.ownerName.isEmpty()) info += "   Drawn by " + z.ownerName;
        g.drawString(this.font, info, cx, ROW_INFO, label);
        if (sharing == Zones.Sharing.NONE) {
            g.drawString(this.font, "Only you can see this zone.", cx, ROW_INFO + 12, label);
        }
    }

    // ---------------------------------------------------------------- input

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (super.mouseClicked(mouseX, mouseY, button)) return true;
        if (button != 0) return false;
        for (int k = 0; k < COLOURS.length; k++) {
            if (inside(mouseX, mouseY, cx + k * SWATCH, ROW_COLOUR, SWATCH - 1)) {
                z.colour = COLOURS[k];
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if ((keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) && nameBox.isFocused()) {
            save();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static boolean inside(double mx, double my, int x, int y, int size) {
        return mx >= x && my >= y && mx < x + size && my < y + size;
    }
}
