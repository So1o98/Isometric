package com.iso.map.neoforge;

import com.iso.map.client.minimap.InfoLinesScreen;
import com.iso.map.client.screen.MapCleanupScreen;
import com.iso.map.client.screen.PresetButton;
import com.iso.map.neoforge.mixin.ConfigSectionScreenAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.ConfigurationScreen.ConfigurationSectionScreen;

/**
 * The normal NeoForge settings screen, except that two placeholder entries are buttons:
 * "Info lines" (Minimap section) opens the drag menu, "Saved maps" (Map generation section) opens the cleanup screen.
 */
public final class IsoMapSettings {

    /** Swaps the placeholder settings' text boxes for buttons. Everything else is untouched. */
    public static final ConfigurationSectionScreen.Filter FILTER = (context, key, original) -> {
        if (original == null) return original;
        if ("preset".equals(key)) {
            // Picking a preset fills in the values below straight away.
            return new ConfigurationSectionScreen.Element(original.name(), original.tooltip(),
                    PresetButton.create(original.name(), original.tooltip(), IsoMapSettings::refresh), false);
        }
        if ("infoLinesMenu".equals(key)) {
            Button button = Button.builder(Component.literal("Edit..."), b -> {
                Minecraft mc = Minecraft.getInstance();
                mc.setScreen(new InfoLinesScreen(mc.screen)); // Done brings you back to the Minimap section
            }).width(150).build();
            return new ConfigurationSectionScreen.Element(original.name(), original.tooltip(), button, false);
        }
        if ("mapCleanupMenu".equals(key)) {
            Button button = Button.builder(Component.literal("Manage..."), b -> {
                Minecraft mc = Minecraft.getInstance();
                mc.setScreen(new MapCleanupScreen(mc.screen)); // Done brings you back to this section
            }).width(150).build();
            return new ConfigurationSectionScreen.Element(original.name(), original.tooltip(), button, false);
        }
        return original;
    };

    private IsoMapSettings() {}

    /** Redraws a settings page with the current values. */
    private static void refresh(Screen screen) {
        if (screen instanceof ConfigurationSectionScreen section) {
            ((ConfigSectionScreenAccessor) section).isomap$rebuild();
        }
    }

    /** The settings screen, for any parent screen. */
    public static Screen create(ModContainer container, Screen parent) {
        return new ConfigurationScreen(container, parent, FILTER);
    }
}
