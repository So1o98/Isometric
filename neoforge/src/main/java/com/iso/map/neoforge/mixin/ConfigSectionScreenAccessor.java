package com.iso.map.neoforge.mixin;

import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Lets the preset button redraw a settings page (its rebuild() is protected) so new values show at once. */
@Mixin(value = ConfigurationScreen.ConfigurationSectionScreen.class, remap = false)
public interface ConfigSectionScreenAccessor {
    @Invoker(value = "rebuild", remap = false)
    ConfigurationScreen.ConfigurationSectionScreen isomap$rebuild();
}
