package com.iso.map.client;

import com.iso.map.IsoMap;
import com.iso.map.client.screen.IsoMapSettings;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;

@Mod(value = IsoMap.MODID, dist = Dist.CLIENT)
public class IsoMapClient {
    public IsoMapClient(ModContainer container) {
        // The Mods list's Config button opens the same settings screen as the map's Settings button.
        container.registerExtensionPoint(IConfigScreenFactory.class,
                (mc, parent) -> IsoMapSettings.create(container, parent));
    }
}