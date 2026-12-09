package com.iso.map.client.compat;

import com.iso.map.IsoMap;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/** Starts the Open Parties and Claims support, only if that mod is installed. */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class OpacHook {
    private static Boolean loaded;

    private OpacHook() {}

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (loaded == null) loaded = ModList.get().isLoaded("openpartiesandclaims");
        if (loaded) OpacCompat.tick(Minecraft.getInstance());
    }
}