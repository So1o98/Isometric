package com.iso.map.client.overlay;

import com.iso.map.IsoMap;
import com.iso.map.client.data.CaveView;
import com.iso.map.client.data.ExploredMap;
import com.iso.map.client.render.MiniTiles;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Other mods' coloured areas on the minimap: one picture per minimap tile, over explored land only. */
public final class MiniOverlays {
    private static final int SIZE = MiniTiles.SIZE;
    private static final int MAX_BUILDS_PER_FRAME = 2;
    private static final int MAX_ENTRIES = 256;

    private record Key(int tx, int tz, int layer) {}

    private static final class Entry {
        final Key key;
        final ResourceLocation id;
        DynamicTexture texture;
        int version;
        boolean hasVersion;
        long lastUsed;

        Entry(Key key) {
            this.key = key;
            String l = key.layer() == CaveView.SURFACE ? "s" : "c" + key.layer();
            this.id = ResourceLocation.fromNamespaceAndPath(IsoMap.MODID,
                    "mini_overlay_" + l + "_" + key.tx() + "_" + key.tz());
        }
    }

    private static final Map<Key, Entry> ENTRIES = new HashMap<>();
    private static long frame;
    private static int builds;

    private MiniOverlays() {}

    /** Once per minimap frame. */
    public static void beginFrame() {
        frame++;
        builds = 0;
        if (ENTRIES.size() > MAX_ENTRIES) evict();
    }

    /** The overlay picture for minimap tile (tx, tz), or null if there's nothing to draw there. */
    public static ResourceLocation texture(int tx, int tz) {
        Minecraft mc = Minecraft.getInstance();
        if (!Overlays.any() || mc.level == null || CaveView.minimapLayer() != CaveView.SURFACE) return null; // not in cave view
        int layer = CaveView.minimapLayer();
        Entry e = ENTRIES.computeIfAbsent(new Key(tx, tz, layer), Entry::new);
        e.lastUsed = frame;

        // Which of the tile's chunks are explored (colours only show over explored land).
        int per = SIZE / 16;
        int explored = 0;
        for (int cz = 0; cz < per; cz++) {
            for (int cx = 0; cx < per; cx++) {
                if (ExploredMap.isExplored(tx * per + cx, tz * per + cz, layer)) explored |= 1 << (cz * per + cx);
            }
        }
        int version = Overlays.version(mc.level.dimension(), tx * per, tz * per,
                tx * per + per - 1, tz * per + per - 1) * 31 + explored;
        if ((!e.hasVersion || e.version != version) && builds < MAX_BUILDS_PER_FRAME) {
            builds++;
            build(e, mc, tx, tz, explored);
            e.version = version;
            e.hasVersion = true;
        }
        return e.texture != null ? e.id : null;
    }

    /** True if a block's neighbour (inside this piece) has no colour or a different one. */
    private static boolean onBorder(int[] c, int x, int z, int p) {
        int rgb = p & 0xFFFFFF;
        return differs(c, x - 1, z, rgb) || differs(c, x + 1, z, rgb) || differs(c, x, z - 1, rgb) || differs(c, x, z + 1, rgb);
    }

    private static boolean differs(int[] c, int x, int z, int rgb) {
        if (x < 0 || z < 0 || x >= SIZE || z >= SIZE) return false;
        int o = c[z * SIZE + x];
        return (o >>> 24) == 0 || (o & 0xFFFFFF) != rgb;
    }

    private static void build(Entry e, Minecraft mc, int tx, int tz, int explored) {
        int[] c = explored == 0 ? null : Overlays.colours(mc.level.dimension(), tx * SIZE, tz * SIZE, SIZE, SIZE);
        NativeImage img = null;
        if (c != null) {
            int per = SIZE / 16;
            int[] px = new int[SIZE * SIZE];
            boolean any = false;
            for (int z = 0; z < SIZE; z++) {
                for (int x = 0; x < SIZE; x++) {
                    int p = c[z * SIZE + x];
                    if ((p >>> 24) == 0) continue;
                    if ((explored & (1 << ((z >> 4) * per + (x >> 4)))) == 0) continue;
                    // The minimap is too small for thin lines: a block on its area's border is just stronger.
                    if (onBorder(c, x, z, p)) p = (0xE0 << 24) | (p & 0xFFFFFF);
                    px[z * SIZE + x] = p;
                    any = true;
                }
            }
            if (any) {
                OverlayTiles.bleed(px, SIZE, SIZE); // no dark lines along zone edges when smoothed
                img = new NativeImage(SIZE, SIZE, true);
                for (int z = 0; z < SIZE; z++) {
                    for (int x = 0; x < SIZE; x++) {
                        int p = px[z * SIZE + x];
                        if (p == 0) continue;
                        img.setPixelRGBA(x, z, (p & 0xFF00FF00) | ((p & 0xFF) << 16) | ((p >> 16) & 0xFF)); // ARGB -> ABGR
                    }
                }
            }
        }
        if (img == null) {
            release(e);
            return;
        }
        DynamicTexture tex = new DynamicTexture(img);
        mc.getTextureManager().register(e.id, tex); // also frees the old one
        // Smooth and not wrapping, like the minimap's own tiles.
        tex.setFilter(true, false);
        RenderSystem.bindTexture(tex.getId());
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_S, GL12.GL_CLAMP_TO_EDGE);
        RenderSystem.texParameter(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_WRAP_T, GL12.GL_CLAMP_TO_EDGE);
        e.texture = tex;
    }

    /** Forgets everything (world or dimension change). */
    public static void clear() {
        for (Entry e : ENTRIES.values()) release(e);
        ENTRIES.clear();
    }

    private static void release(Entry e) {
        if (e.texture == null) return;
        Minecraft.getInstance().getTextureManager().release(e.id);
        e.texture = null;
    }

    private static void evict() {
        List<Entry> old = new ArrayList<>();
        for (Entry e : ENTRIES.values()) {
            if (e.lastUsed < frame) old.add(e);
        }
        old.sort(Comparator.comparingLong(e -> e.lastUsed));
        for (Entry e : old) {
            if (ENTRIES.size() <= MAX_ENTRIES * 3 / 4) break;
            release(e);
            ENTRIES.remove(e.key);
        }
    }
}