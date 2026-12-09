package com.iso.map.client.compat;

import com.iso.map.IsoMap;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

/** Turns on support for other mods, only when they're installed (so nothing breaks without them). */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class CompatSetup {
    private CompatSetup() {}

    @SubscribeEvent
    public static void onClientSetup(FMLClientSetupEvent event) {
        if (ModList.get().isLoaded("waystones")) {
            event.enqueueWork(WaystonesCompat::register);
        }
    }
}