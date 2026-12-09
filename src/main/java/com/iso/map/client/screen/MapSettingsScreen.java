package com.iso.map.client.screen;

import com.iso.map.IsoMap;
import com.iso.map.client.minimap.InfoLinesScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;

/** A small menu: the minimap's info lines (drag menu), or all the other settings. */
public class MapSettingsScreen extends Screen {
    private final Screen parent;

    public MapSettingsScreen(Screen parent) {
        super(Component.literal("Map Settings"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = this.width / 2 - 100;
        int y = this.height / 2 - 34;
        addRenderableWidget(Button.builder(Component.literal("Minimap info lines..."),
                        b -> this.minecraft.setScreen(new InfoLinesScreen(this)))
                .bounds(x, y, 200, 20).build());
        addRenderableWidget(Button.builder(Component.literal("All settings..."),
                        b -> ModList.get().getModContainerById(IsoMap.MODID).ifPresent(container ->
                                this.minecraft.setScreen(new ConfigurationScreen(container, this))))
                .bounds(x, y + 24, 200, 20).build());
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, b -> onClose())
                .bounds(x, y + 56, 200, 20).build());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        super.render(g, mouseX, mouseY, partialTick);
        g.drawCenteredString(this.font, this.title, this.width / 2, this.height / 2 - 56, 0xFFFFFF);
    }

    @Override
    public void onClose() {
        this.minecraft.setScreen(parent);
    }
}