package com.iso.map.client.data;

import com.iso.map.IsoMap;
import com.iso.map.IsoMapConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;

/**
 * Decides when the maps show caves instead of the surface, and which height the cave view is cut at.
 *
 * The world is split into 16-block-high bands. In cave view everything above the cut height of your
 * band (a little above your head) is taken away, and the map shows the cave floors below it.
 * The band only changes once you've moved a few blocks past its edge, so it doesn't flick back and forth.
 */
@EventBusSubscriber(modid = IsoMap.MODID, value = Dist.CLIENT)
public final class CaveView {
    /** "Not a cave band": the normal surface view. */
    public static final int SURFACE = Integer.MIN_VALUE;
    /** Height of one cave band (blocks). */
    public static final int BAND = 16;
    /** "No choice made": the world map follows you automatically. */
    public static final int AUTO = Integer.MAX_VALUE;
    /** How far above the top of a band the cut is made. */
    private static final int HEADROOM = 2;
    /** How many blocks past a band's edge you can go before the band changes. */
    private static final int BAND_SLACK = 3;
    /** Ticks you must be underground before cave view starts (20 = 1 second). */
    private static final int ENTER_TICKS = 20;
    /** Ticks you must be outside before the surface view comes back. */
    private static final int LEAVE_TICKS = 10;
    /** At least this many blocks of ground above your head to count as underground. */
    private static final int MIN_COVER = 5;
    /** At most this much daylight where you are to count as underground. */
    private static final int MAX_SKY_LIGHT = 4;

    private static boolean underground;
    private static int counter;
    private static int band = SURFACE;
    private static boolean ceiling;
    private static ResourceKey<Level> dimension;
    /** The world map's own choice (SURFACE or a cave band), or AUTO to follow you. */
    private static int mapOverride = AUTO;

    private CaveView() {}

    @SubscribeEvent
    public static void onTick(ClientTickEvent.Post event) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer p = mc.player;
        ClientLevel level = mc.level;
        if (p == null || level == null) {
            underground = false;
            counter = 0;
            band = SURFACE;
            dimension = null;
            return;
        }
        if (!level.dimension().equals(dimension)) { // new world or dimension: start fresh
            dimension = level.dimension();
            underground = false;
            counter = 0;
            band = SURFACE;
        }
        ceiling = level.dimensionType().hasCeiling();

        // Which band you're in (only changes once you're a few blocks past its edge).
        int feet = p.getBlockY();
        if (band == SURFACE || feet < band * BAND - BAND_SLACK || feet > band * BAND + BAND + HEADROOM) {
            band = Math.floorDiv(feet, BAND);
        }

        // Underground = plenty of ground above your head and (almost) no daylight.
        BlockPos head = BlockPos.containing(p.getX(), p.getEyeY(), p.getZ());
        int groundTop = level.getHeight(Heightmap.Types.WORLD_SURFACE, head.getX(), head.getZ());
        boolean want = groundTop >= head.getY() + MIN_COVER
                && level.getBrightness(LightLayer.SKY, head) <= MAX_SKY_LIGHT;
        if (want == underground) {
            counter = 0;
        } else if (++counter >= (want ? ENTER_TICKS : LEAVE_TICKS)) {
            underground = want;
            counter = 0;
        }
    }

    /** The cave band being recorded right now, or SURFACE when caves aren't being recorded. */
    public static int recordBand() {
        if (band == SURFACE) return SURFACE;
        if (ceiling) return band; // the Nether: always caves (its surface is just the bedrock roof)
        return IsoMapConfig.CAVE_VIEW.get() && underground ? band : SURFACE;
    }

    /** What the minimap shows: SURFACE or a cave band. */
    public static int minimapLayer() {
        return recordBand();
    }

    /** What the world map shows: SURFACE or a cave band (its own choice, or following you). */
    public static int mapLayer() {
        if (mapOverride != AUTO && !(mapOverride == SURFACE && ceiling)) return mapOverride;
        return recordBand();
    }

    /** The world map's choice of layer, or AUTO to follow you. */
    public static void setMapOverride(int layer) {
        mapOverride = layer;
    }

    /** The cave band you're in right now (SURFACE before the first tick). */
    public static int currentBand() {
        return band;
    }

    /** True in dimensions with a roof (the Nether), which always use cave view. */
    public static boolean hasCeiling() {
        return ceiling;
    }

    /** True when you count as underground (in the Overworld and similar). */
    public static boolean isUnderground() {
        return underground;
    }

    /** The height a cave band is cut at: nothing above this is shown in that band's cave view. */
    public static int cutHeight(int band) {
        return band * BAND + BAND + HEADROOM;
    }

    /** The height shown brightest in a band's cave view (about where you'd be standing). */
    public static int focusY(int band) {
        return band * BAND + 7;
    }


    /** True if a height (e.g. a mob's feet) is within a cave level: from a little below its bottom up to its cut. */
    public static boolean inBand(int band, double y) {
        return y >= band * BAND - 4 && y <= cutHeight(band);
    }
}