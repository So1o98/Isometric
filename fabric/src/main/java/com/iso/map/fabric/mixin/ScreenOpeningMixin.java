package com.iso.map.fabric.mixin;

import com.iso.map.client.ClientHooks;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jetbrains.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Fabric has no "screen opening" event, so this tells ClientHooks just before a new screen is put up.
 * Runs after Minecraft has swapped "no screen" for the title or death screen, like NeoForge's event.
 */
@Mixin(Minecraft.class)
public abstract class ScreenOpeningMixin {
    @Inject(method = "setScreen",
            at = @At(value = "FIELD", target = "Lnet/minecraft/client/Minecraft;screen:Lnet/minecraft/client/gui/screens/Screen;",
                    opcode = Opcodes.PUTFIELD, ordinal = 0))
    private void isomap$onScreenOpening(@Nullable Screen screen, CallbackInfo ci) {
        ClientHooks.onScreenOpening(screen);
    }
}
