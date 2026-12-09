package com.iso.map.fabric.mixin;

import com.iso.map.client.ClientHooks;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Fabric has no "frame starting" event: tells ClientHooks before each frame is drawn (mob icons are made here). */
@Mixin(GameRenderer.class)
public abstract class FrameStartMixin {
    @Inject(method = "render", at = @At("HEAD"))
    private void isomap$onFrameStart(DeltaTracker deltaTracker, boolean renderLevel, CallbackInfo ci) {
        ClientHooks.onFrameStart();
    }
}
