package com.iso.map;

import com.iso.map.network.IsoMapNetwork;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;

@Mod(IsoMap.MODID)
public class IsoMap {
    public static final String MODID = "isomap";

    public IsoMap(IEventBus modEventBus, ModContainer modContainer) {
        modContainer.registerConfig(ModConfig.Type.CLIENT, IsoMapConfig.SPEC);
        modContainer.registerConfig(ModConfig.Type.SERVER, IsoMapServerConfig.SPEC);
        modEventBus.addListener(IsoMapNetwork::register); // server <-> game messages (structure waypoints)
    }
}