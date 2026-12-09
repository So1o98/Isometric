package com.iso.map.client.screen;

import com.iso.map.IsoMapConfig;
import com.iso.map.IsoMapConfig.Preset;
import com.iso.map.client.GenerationPresets;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

/**
 * The "Performance preset" button in the settings screen. Clicking it picks the next preset and fills in
 * the threads, memory and other values below it straight away, so you can see what each preset does.
 */
public final class PresetButton {
    private PresetButton() {}

    public static AbstractWidget create(@Nullable Component name, @Nullable Component tooltip) {
        CycleButton<Preset> button = CycleButton.<Preset>builder(p -> Component.literal(p.name()))
                .withValues(Preset.values())
                .withInitialValue(IsoMapConfig.PRESET.get())
                .displayOnlyValue()
                .create(0, 0, 150, 20, name != null ? name : Component.literal("Performance preset"),
                        (b, preset) -> {
                            GenerationPresets.choose(preset);
                            // Redraw the settings page (after this click is finished) so the new values show.
                            Minecraft mc = Minecraft.getInstance();
                            mc.tell(() -> {
                                Screen screen = mc.screen;
                                if (screen != null) screen.resize(mc, screen.width, screen.height);
                            });
                        });
        if (tooltip != null) button.setTooltip(Tooltip.create(tooltip));
        return button;
    }
}
