package com.iso.map.api;

import com.iso.map.client.minimap.InfoDisplay;

import java.util.function.Supplier;

/**
 * For other mods. Client side only: call these from client code.
 *
 * If you'd rather not depend on Iso Map at all, send a mod-to-mod message instead (during
 * InterModEnqueueEvent):
 *   InterModComms.sendTo("isomap", "info_line:coins", () -> (Supplier<Component>) () -> Component.literal("..."));
 */
public final class IsoMapAPI {
    private IsoMapAPI() {}

    /**
     * Adds a line to the info display under the minimap. id should look like "yourmod:name".
     * The supplier is asked every frame: return a Component (colours and styles kept), a String, or
     * null to hide the line for now.
     */
    public static void addInfoLine(String id, Supplier<?> line) {
        InfoDisplay.register(id, line);
    }


    /**
     * Same, with an icon drawn in front of the text: any picture file, such as
     * ResourceLocation.fromNamespaceAndPath("yourmod", "textures/item/coin.png").
     */
    public static void addInfoLine(String id, Supplier<?> line, net.minecraft.resources.ResourceLocation icon) {
        InfoDisplay.register(id, line);
        InfoDisplay.registerIcon(id, icon);
    }

    /** Removes a line added with addInfoLine. */
    public static void removeInfoLine(String id) {
        InfoDisplay.unregister(id);
    }


    /** Adds (or replaces, by id) coloured areas drawn on the world map and minimap. Client side only. */
    public static void registerOverlay(MapOverlay overlay) {
        com.iso.map.client.overlay.Overlays.register(overlay);
    }

    /** Removes an overlay added with registerOverlay. */
    public static void removeOverlay(String id) {
        com.iso.map.client.overlay.Overlays.unregister(id);
    }
}