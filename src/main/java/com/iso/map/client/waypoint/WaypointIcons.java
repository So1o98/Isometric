package com.iso.map.client.waypoint;

import com.iso.map.IsoMap;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.HashMap;
import java.util.Map;
import java.util.function.DoubleUnaryOperator;

/** Waypoint icons: any item, or one of the built-in symbols (drawn in the waypoint's colour). */
public final class WaypointIcons {

    public static final String[] SYMBOLS = {
            "house", "star", "skull", "heart", "flag", "gem",
            "cross", "circle", "warning", "crown", "arrow", "tree"};

    /** 12 x 12 pixel shapes, same order as SYMBOLS. A dark outline is added automatically. */
    private static final String[][] PATTERNS = {
            { // house
                    ".....##.....", "....####....", "...######...", "..########..",
                    ".##########.", "############", "..########..", "..##....##..",
                    "..##.##.##..", "..##.##.##..", "..##.##.##..", "..########.."},
            { // star
                    ".....##.....", ".....##.....", "....####....", "############",
                    ".##########.", "..########..", "...######...", "...######...",
                    "..###..###..", "..##....##..", ".##......##.", ".#........#."},
            { // skull
                    "...######...", ".##########.", "############", "############",
                    "###..##..###", "###..##..###", "############", ".#####.####.",
                    "..########..", "..##.##.##..", "..########..", "...######..."},
            { // heart
                    "............", ".###....###.", "#####..#####", "############",
                    "############", "############", ".##########.", "..########..",
                    "...######...", "....####....", ".....##.....", "............"},
            { // flag
                    ".##.........", ".########...", ".##########.", ".##########.",
                    ".##########.", ".########...", ".##.........", ".##.........",
                    ".##.........", ".##.........", ".##.........", "####........"},
            { // gem
                    "............", "...######...", "..########..", ".##########.",
                    "############", ".##########.", "..########..", "...######...",
                    "....####....", ".....##.....", "............", "............"},
            { // cross
                    "##........##", "###......###", ".###....###.", "..###..###..",
                    "...######...", "....####....", "....####....", "...######...",
                    "..###..###..", ".###....###.", "###......###", "##........##"},
            { // circle
                    "....####....", "..########..", ".##########.", ".##########.",
                    "############", "############", "############", "############",
                    ".##########.", ".##########.", "..########..", "....####...."},
            { // warning
                    ".....##.....", "....####....", "....####....", "...##..##...",
                    "...##..##...", "..###..###..", "..###..###..", ".####..####.",
                    ".##########.", "#####..#####", "############", "############"},
            { // crown
                    "............", "#....##....#", "##..####..##", "###.####.###",
                    "############", "############", "############", "############",
                    ".##########.", "............", "............", "............"},
            { // arrow
                    "....####....", "....####....", "....####....", "....####....",
                    "....####....", "############", ".##########.", "..########..",
                    "...######...", "....####....", ".....##.....", "............"},
            { // tree
                    ".....##.....", "....####....", "...######...", "..########..",
                    "...######...", "..########..", ".##########.", "############",
                    ".....##.....", ".....##.....", ".....##.....", "....####...."}
    };

    private static final int TEX = 16;
    private static final Map<String, ResourceLocation> TEXTURES = new HashMap<>();
    private static final Map<String, ItemStack> ITEMS = new HashMap<>();

    private WaypointIcons() {}

    public static String itemId(Item item) {
        return "item:" + BuiltInRegistries.ITEM.getKey(item);
    }

    /** Draws an icon with its top-left corner at (x, y), size x size GUI units (16 = normal). */
    public static void draw(GuiGraphics g, String icon, int colour, int x, int y, int size) {
        if (icon != null && icon.startsWith("item:")) {
            ItemStack stack = item(icon.substring(5));
            g.pose().pushPose();
            g.pose().translate(x, y, 0);
            float s = size / 16f;
            g.pose().scale(s, s, 1f);
            g.renderItem(stack, 0, 0);
            g.pose().popPose();
            return;
        }
        String name = icon != null && icon.startsWith("symbol:") ? icon.substring(7) : "flag";
        ResourceLocation tex = symbolTexture(name);
        float r = ((colour >> 16) & 0xFF) / 255f;
        float gr = ((colour >> 8) & 0xFF) / 255f;
        float b = (colour & 0xFF) / 255f;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.setColor(r, gr, b, 1f);
        g.blit(tex, x, y, size, size, 0, 0, TEX, TEX, TEX, TEX);
        g.setColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }

    /**
     * Like draw, but the icon ripples like cloth: each thin vertical strip is moved up or down by
     * wave(f) GUI units, where f goes from 0 at the icon's left edge to 1 at its right edge.
     */
    public static void drawWaving(GuiGraphics g, String icon, int colour, int x, int y, int size,
                                  DoubleUnaryOperator wave) {
        if (icon != null && icon.startsWith("item:")) {
            // Items: draw the whole item once per strip, each time letting only that strip show.
            ItemStack stack = item(icon.substring(5));
            int strips = 8;
            float s = size / 16f;
            for (int k = 0; k < strips; k++) {
                int sx0 = x + Math.round(k * size / (float) strips);
                int sx1 = x + Math.round((k + 1) * size / (float) strips);
                if (sx1 <= sx0) continue;
                int off = (int) Math.round(wave.applyAsDouble((k + 0.5) / strips));
                g.enableScissor(sx0, y + off - 2, sx1, y + off + size + 2);
                g.pose().pushPose();
                g.pose().translate(x, y + off, 0);
                g.pose().scale(s, s, 1f);
                g.renderItem(stack, 0, 0);
                g.pose().popPose();
                g.disableScissor();
            }
            return;
        }
        // Symbols: one strip per pixel column of the picture.
        String name = icon != null && icon.startsWith("symbol:") ? icon.substring(7) : "flag";
        ResourceLocation tex = symbolTexture(name);
        float r = ((colour >> 16) & 0xFF) / 255f;
        float gr = ((colour >> 8) & 0xFF) / 255f;
        float b = (colour & 0xFF) / 255f;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        g.setColor(r, gr, b, 1f);
        for (int k = 0; k < TEX; k++) {
            int sx0 = x + Math.round(k * size / (float) TEX);
            int sx1 = x + Math.round((k + 1) * size / (float) TEX);
            if (sx1 <= sx0) continue;
            int off = (int) Math.round(wave.applyAsDouble((k + 0.5) / TEX));
            g.blit(tex, sx0, y + off, sx1 - sx0, size, k, 0, 1, TEX, TEX, TEX);
        }
        g.setColor(1f, 1f, 1f, 1f);
        RenderSystem.disableBlend();
    }

    /** A readable name for an icon (for tooltips). */
    public static String displayName(String icon) {
        if (icon != null && icon.startsWith("item:")) return item(icon.substring(5)).getHoverName().getString();
        String name = icon != null && icon.startsWith("symbol:") ? icon.substring(7) : "flag";
        return Character.toUpperCase(name.charAt(0)) + name.substring(1);
    }

    private static ItemStack item(String id) {
        return ITEMS.computeIfAbsent(id, k -> {
            ResourceLocation rl = ResourceLocation.tryParse(k);
            Item item = rl != null ? BuiltInRegistries.ITEM.get(rl) : Items.AIR;
            return new ItemStack(item == Items.AIR ? Items.BARRIER : item); // missing item -> barrier
        });
    }

    private static int symbolIndex(String name) {
        for (int k = 0; k < SYMBOLS.length; k++) {
            if (SYMBOLS[k].equals(name)) return k;
        }
        return 4; // flag
    }

    /** Makes the picture for a symbol the first time it's needed: white shape, dark outline. */
    private static ResourceLocation symbolTexture(String name) {
        int index = symbolIndex(name);
        String key = SYMBOLS[index];
        ResourceLocation id = TEXTURES.get(key);
        if (id != null) return id;

        boolean[] fill = new boolean[TEX * TEX];
        String[] rows = PATTERNS[index];
        for (int y = 0; y < 12; y++) {
            for (int x = 0; x < 12; x++) {
                if (rows[y].charAt(x) == '#') fill[(y + 2) * TEX + (x + 2)] = true;
            }
        }
        NativeImage img = new NativeImage(TEX, TEX, true);
        for (int y = 0; y < TEX; y++) {
            for (int x = 0; x < TEX; x++) {
                int colour = 0; // see-through
                if (fill[y * TEX + x]) {
                    colour = 0xFFFFFFFF; // white, tinted by the waypoint colour when drawn
                } else if (touches(fill, x, y)) {
                    colour = 0xFF202020; // dark outline
                }
                img.setPixelRGBA(x, y, colour);
            }
        }
        id = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "waypoint_symbol_" + key);
        Minecraft.getInstance().getTextureManager().register(id, new DynamicTexture(img));
        TEXTURES.put(key, id);
        return id;
    }

    private static boolean touches(boolean[] fill, int x, int y) {
        for (int dy = -1; dy <= 1; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                int nx = x + dx, ny = y + dy;
                if (nx < 0 || ny < 0 || nx >= TEX || ny >= TEX) continue;
                if (fill[ny * TEX + nx]) return true;
            }
        }
        return false;
    }
}