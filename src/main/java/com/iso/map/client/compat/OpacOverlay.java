package com.iso.map.client.compat;

import com.iso.map.api.MapOverlay;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;
import xaero.pac.client.api.OpenPACClientAPI;
import xaero.pac.client.claims.api.IClientClaimsManagerAPI;
import xaero.pac.client.claims.api.IClientDimensionClaimsManagerAPI;
import xaero.pac.client.claims.api.IClientRegionClaimsAPI;
import xaero.pac.client.claims.player.api.IClientPlayerClaimInfoAPI;
import xaero.pac.common.claims.player.api.IPlayerChunkClaimAPI;
import xaero.pac.common.claims.tracker.api.IClaimsManagerListenerAPI;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Open Parties and Claims claims on the map: each claim tinted in its owner's claim colour, with an outline
 * around the outside of each claimed area (neighbouring chunks of the same claim join up).
 */
public final class OpacOverlay implements MapOverlay, IClaimsManagerListenerAPI {
    private static final int FILL_ALPHA = 70;
    private static final int BORDER_ALPHA = 210;
    /** Shown until the owner's claim colour has arrived from the server. */
    private static final int WAITING_COLOUR = 0xA0A0A0;
    /** How often (ticks) to redraw while some claim colours haven't arrived yet. */
    private static final int COLOUR_RECHECK_TICKS = 40;

    /** Goes up for each region (32 x 32 chunks) whenever claims in or next to it change. */
    private static final Map<Long, Integer> STAMPS = new ConcurrentHashMap<>();
    /** Goes up when everything should be redrawn (e.g. claim colours changed). */
    private static final AtomicInteger GLOBAL = new AtomicInteger();
    private static volatile boolean waitingForColours;
    private static int ticks;

    private final int[] pixels = new int[256];
    private final IPlayerChunkClaimAPI[] around = new IPlayerChunkClaimAPI[9];

    @Override
    public String id() {
        return "openpartiesandclaims:claims";
    }

    @Override
    public Component name() {
        return Component.literal("Claims (Open Parties and Claims)");
    }

    private static IClientClaimsManagerAPI manager() {
        return OpenPACClientAPI.get().getClaimsManager();
    }

    /** The claim on a chunk, or null if it's not claimed. */
    private static IPlayerChunkClaimAPI claimAt(IClientDimensionClaimsManagerAPI dim, int cx, int cz) {
        IClientRegionClaimsAPI region = dim.getRegion(cx >> 5, cz >> 5);
        return region == null ? null : region.get(cx & 31, cz & 31);
    }

    /** True if two chunks belong to the same claim (same owner and same sub-claim). */
    private static boolean same(IPlayerChunkClaimAPI a, IPlayerChunkClaimAPI b) {
        return b != null && a.getPlayerId().equals(b.getPlayerId()) && a.getSubConfigIndex() == b.getSubConfigIndex();
    }

    /** The claim's colour (its sub-claim's own colour if it has one), as 0xRRGGBB. */
    private static int colourOf(IPlayerChunkClaimAPI claim) {
        IClientPlayerClaimInfoAPI info = manager().getPlayerInfo(claim.getPlayerId());
        Integer sub = info.getClaimsColor(claim.getSubConfigIndex());
        int c = sub != null ? sub : info.getClaimsColor();
        if (c == 0) { // not arrived from the server yet
            waitingForColours = true;
            return WAITING_COLOUR;
        }
        return c & 0xFFFFFF;
    }

    @Override
    public int[] chunkColours(ResourceKey<Level> dimension, int chunkX, int chunkZ) {
        IClientDimensionClaimsManagerAPI dim = manager().getDimension(dimension.location());
        if (dim == null) return null;
        IPlayerChunkClaimAPI own = claimAt(dim, chunkX, chunkZ);
        if (own == null) return null;

        // The 8 chunks around it: an outline goes wherever the neighbour isn't the same claim.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) {
                around[(dz + 1) * 3 + (dx + 1)] = claimAt(dim, chunkX + dx, chunkZ + dz);
            }
        }
        boolean north = !same(own, around[1]), south = !same(own, around[7]);
        boolean west = !same(own, around[3]), east = !same(own, around[5]);
        boolean nw = !same(own, around[0]), ne = !same(own, around[2]);
        boolean sw = !same(own, around[6]), se = !same(own, around[8]);

        int rgb = colourOf(own);
        int fill = (FILL_ALPHA << 24) | rgb;
        int border = (BORDER_ALPHA << 24) | rgb;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                boolean edge = (z == 0 && north) || (z == 15 && south) || (x == 0 && west) || (x == 15 && east)
                        || (x == 0 && z == 0 && nw) || (x == 15 && z == 0 && ne)
                        || (x == 0 && z == 15 && sw) || (x == 15 && z == 15 && se);
                pixels[z * 16 + x] = edge ? border : fill;
            }
        }
        return pixels;
    }

    @Override
    public int regionVersion(ResourceKey<Level> dimension, int regionX, int regionZ) {
        return GLOBAL.get() * 31 + STAMPS.getOrDefault(key(regionX, regionZ), 0);
    }

    @Override
    public Component tooltip(ResourceKey<Level> dimension, int blockX, int blockZ) {
        IClientDimensionClaimsManagerAPI dim = manager().getDimension(dimension.location());
        if (dim == null) return null;
        IPlayerChunkClaimAPI claim = claimAt(dim, blockX >> 4, blockZ >> 4);
        if (claim == null) return null; // wilderness
        IClientPlayerClaimInfoAPI info = manager().getPlayerInfo(claim.getPlayerId());
        String name = info.getClaimsName(claim.getSubConfigIndex());
        if (name == null || name.isEmpty()) name = info.getClaimsName();
        int colour = colourOf(claim);
        MutableComponent text = Component.literal(name != null && !name.isEmpty() ? name : "Claimed")
                .withStyle(s -> s.withColor(colour));
        text.append(Component.literal(" - " + info.getPlayerUsername()).withStyle(ChatFormatting.GRAY));
        if (claim.isForceloadable()) text.append(Component.literal(" (forceloaded)").withStyle(ChatFormatting.GRAY));
        return text;
    }

    // ---------------------------------------------------------------- keeping up with changes

    /** Every client tick: while some claim colours haven't arrived yet, redraw now and then until they have. */
    static void tick() {
        if (++ticks % COLOUR_RECHECK_TICKS != 0 || !waitingForColours) return;
        waitingForColours = false;
        GLOBAL.incrementAndGet();
    }

    private static long key(int rx, int rz) {
        return ((long) rx << 32) | (rz & 0xFFFFFFFFL);
    }

    private static void bump(int regionX, int regionZ) {
        STAMPS.merge(key(regionX, regionZ), 1, Integer::sum);
    }

    @Override
    public void onWholeRegionChange(ResourceLocation dimension, int regionX, int regionZ) {
        // Outlines along the region's edges depend on the regions next to it too.
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) bump(regionX + dx, regionZ + dz);
        }
    }

    @Override
    public void onChunkChange(ResourceLocation dimension, int chunkX, int chunkZ, IPlayerChunkClaimAPI claim) {
        // The chunk itself, and the outlines of the chunks around it (which may sit in another region).
        for (int dz = -1; dz <= 1; dz++) {
            for (int dx = -1; dx <= 1; dx++) bump((chunkX + dx) >> 5, (chunkZ + dz) >> 5);
        }
    }

    @Override
    public void onDimensionChange(ResourceLocation dimension) {
        GLOBAL.incrementAndGet(); // e.g. someone changed their claim colour
    }
}