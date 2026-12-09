package com.iso.map.mixin;

import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Lets the map read the game's cloud timer, so map clouds drift in step with the sky. */
@Mixin(LevelRenderer.class)
public interface LevelRendererAccessor {
    @Accessor("ticks")
    int isomap$ticks();
}
