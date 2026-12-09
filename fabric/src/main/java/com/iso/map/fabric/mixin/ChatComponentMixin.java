package com.iso.map.fabric.mixin;

import com.iso.map.client.ClientHooks;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Fabric can't change player chat messages with an event, so this does it as each line is added to chat:
 * shared waypoints get their [Add] and [Show] buttons.
 */
@Mixin(ChatComponent.class)
public abstract class ChatComponentMixin {
    @ModifyVariable(
            method = "addMessage(Lnet/minecraft/network/chat/Component;Lnet/minecraft/network/chat/MessageSignature;Lnet/minecraft/client/GuiMessageTag;)V",
            at = @At("HEAD"), argsOnly = true)
    private Component isomap$addWaypointButtons(Component message) {
        return ClientHooks.onChat(message);
    }
}
