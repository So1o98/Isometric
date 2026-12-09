package com.iso.map.mixin;

import com.iso.map.client.screen.IsoMapScreen;
import com.mojang.logging.LogUtils;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * While the map is open it covers the whole screen, so drawing the 3D world behind it is wasted work.
 * The world keeps running as normal; it just isn't drawn until the map closes.
 */
@Mixin(GameRenderer.class)
public abstract class GameRendererMixin {

    @Unique
    private static boolean isomap$logged = false;

    @Inject(method = "renderLevel", at = @At("HEAD"), cancellable = true)
    private void isomap$skipWorldBehindMap(DeltaTracker deltaTracker, CallbackInfo ci) {
        if (Minecraft.getInstance().screen instanceof IsoMapScreen) {
            if (!isomap$logged) {
                isomap$logged = true;
                LogUtils.getLogger().info("IsoMap: map open, skipping world drawing behind it");
            }
            ci.cancel();
        }
    }
}