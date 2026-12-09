package com.iso.map.client;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import com.iso.map.IsoMapConfig.Preset;
import com.iso.map.IsoMapConfig.TextureResolution;
import com.mojang.logging.LogUtils;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.slf4j.Logger;

/**
 * Performance presets: LOW / MEDIUM / HIGH / ULTRA fill in the generation settings to suit a computer,
 * AUTO picks one from the CPU and memory, CUSTOM leaves everything alone. Changing one of those
 * settings by hand switches the preset to CUSTOM, so your change is kept.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class GenerationPresets {
    private static final Logger LOGGER = LogUtils.getLogger();

    /** The settings a preset controls. */
    private record Values(int threads, int memoryMb, TextureResolution maxTexture, int recordsPerTick,
                          boolean background) {}

    private static Preset lastPreset = null;
    private static int ticks = 0;

    private GenerationPresets() {}

    /** Checks about once a second whether the preset changed, or a setting was changed by hand. */
    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        if (++ticks % 20 != 0) return;
        try {
            check();
        } catch (IllegalStateException e) {
            // settings not loaded yet (very early in start-up): try again next second
        }
    }

    private static void check() {
        Preset p = IsoMapConfig.PRESET.get();
        if (lastPreset == null || p != lastPreset) {
            // First check after starting, or the preset was just changed: apply it.
            lastPreset = p;
            if (p != Preset.CUSTOM) apply(valuesFor(p), p);
            return;
        }
        if (p != Preset.CUSTOM && !matches(valuesFor(p))) {
            // One of the preset's settings was changed by hand: keep it, and call it CUSTOM.
            IsoMapConfig.PRESET.set(Preset.CUSTOM);
            IsoMapConfig.SPEC.save();
            lastPreset = Preset.CUSTOM;
        }
    }

    /** The preset that suits this computer, from its CPU cores and the memory Minecraft was given. */
    public static Preset detect() {
        int cores = Runtime.getRuntime().availableProcessors();
        long heapMb = Runtime.getRuntime().maxMemory() / (1024 * 1024);
        if (cores >= 12 && heapMb >= 7000) return Preset.ULTRA;
        if (cores >= 8 && heapMb >= 4500) return Preset.HIGH;
        if (cores >= 4 && heapMb >= 3000) return Preset.MEDIUM;
        return Preset.LOW;
    }

    private static Values valuesFor(Preset p) {
        if (p == Preset.AUTO) p = detect();
        int cores = Runtime.getRuntime().availableProcessors();
        return switch (p) {
            case LOW -> new Values(clamp(cores / 4, 1, 2), 256, TextureResolution.X16, 16, false);
            case MEDIUM -> new Values(clamp(cores / 3, 2, 4), 512, TextureResolution.X32, 32, true);
            case ULTRA -> new Values(clamp(cores - 2, 6, 16), 3072, TextureResolution.X64, 160, true);
            default -> new Values(clamp(cores / 2, 2, 6), 1024, TextureResolution.X64, 48, true); // HIGH
        };
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static boolean matches(Values v) {
        return IsoMapConfig.BAKE_THREADS.get() == v.threads()
                && IsoMapConfig.TILE_MEMORY_MB.get() == v.memoryMb()
                && IsoMapConfig.MAX_TEXTURE_RESOLUTION.get() == v.maxTexture()
                && IsoMapConfig.RECORDS_PER_TICK.get() == v.recordsPerTick()
                && IsoMapConfig.BACKGROUND_GENERATION.get() == v.background();
    }

    private static void apply(Values v, Preset p) {
        if (matches(v)) return;
        IsoMapConfig.BAKE_THREADS.set(v.threads());
        IsoMapConfig.TILE_MEMORY_MB.set(v.memoryMb());
        IsoMapConfig.MAX_TEXTURE_RESOLUTION.set(v.maxTexture());
        IsoMapConfig.RECORDS_PER_TICK.set(v.recordsPerTick());
        IsoMapConfig.BACKGROUND_GENERATION.set(v.background());
        IsoMapConfig.SPEC.save();
        LOGGER.info("IsoMap: applied the {} performance preset{}", p,
                p == Preset.AUTO ? " (" + detect() + " for this computer)" : "");
    }
}