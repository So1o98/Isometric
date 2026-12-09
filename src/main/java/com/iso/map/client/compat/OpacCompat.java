package com.iso.map.client.compat;

import com.iso.map.api.IsoMapAPI;
import com.mojang.logging.LogUtils;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import xaero.pac.client.api.OpenPACClientAPI;
import net.minecraft.resources.ResourceLocation;
import xaero.pac.client.claims.api.IClientClaimsManagerAPI;
import xaero.pac.client.claims.api.IClientDimensionClaimsManagerAPI;
import xaero.pac.client.claims.api.IClientRegionClaimsAPI;
import xaero.pac.common.claims.player.api.IPlayerChunkClaimAPI;

/** Hooks Open Parties and Claims into the map (only ever used when that mod is installed). */
public final class OpacCompat {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static boolean registered;
    private static boolean failed;

    private OpacCompat() {}

    /** Every client tick: registers once a world is open, then keeps the overlay up to date. */
    public static void tick(Minecraft mc) {
        if (failed) return;
        if (!registered) {
            if (mc.level == null) return;
            try {
                OpacOverlay overlay = new OpacOverlay();
                OpenPACClientAPI.get().getClaimsManager().getTracker().register(overlay); // tells us when claims change
                IsoMapAPI.registerOverlay(overlay);
                registered = true;
                LOGGER.info("IsoMap: Open Parties and Claims support enabled");
            } catch (Throwable t) {
                failed = true;
                LOGGER.warn("IsoMap: couldn't hook into Open Parties and Claims; claims won't show on the map", t);
            }
            return;
        }
        OpacOverlay.tick();
    }


    // ---------------------------------------------------------------- claiming from the map

    public static final int NO_ACTION = 0, CAN_CLAIM = 1, CAN_UNCLAIM = 2;

    /** What you can do with a chunk from the map: claim it (unclaimed), unclaim it (yours), or nothing. */
    public static int claimAction(Minecraft mc, int chunkX, int chunkZ) {
        if (!registered || mc.level == null || mc.player == null) return NO_ACTION;
        try {
            IPlayerChunkClaimAPI claim = claimAt(mc.level.dimension().location(), chunkX, chunkZ);
            if (claim == null) return CAN_CLAIM;
            return claim.getPlayerId().equals(mc.player.getUUID()) ? CAN_UNCLAIM : NO_ACTION;
        } catch (Throwable t) {
            return NO_ACTION;
        }
    }

    /** Asks the server to claim a chunk (in your current claiming mode). Returns a problem to show, or null. */
    public static String claim(Minecraft mc, int chunkX, int chunkZ) {
        String tooFar = tooFar(mc, chunkX, chunkZ);
        if (tooFar != null) return tooFar;
        try {
            OpenPACClientAPI.get().getClaimsManager().requestClaim(mc.level.dimension().location(), chunkX, chunkZ, null);
            return null;
        } catch (Throwable t) {
            LOGGER.warn("IsoMap: claim request failed", t);
            return "Couldn't send the claim request";
        }
    }

    /** Asks the server to unclaim one of your chunks. Returns a problem to show, or null. */
    public static String unclaim(Minecraft mc, int chunkX, int chunkZ) {
        String tooFar = tooFar(mc, chunkX, chunkZ);
        if (tooFar != null) return tooFar;
        try {
            OpenPACClientAPI.get().getClaimsManager().requestUnclaim(mc.level.dimension().location(), chunkX, chunkZ, null);
            return null;
        } catch (Throwable t) {
            LOGGER.warn("IsoMap: unclaim request failed", t);
            return "Couldn't send the unclaim request";
        }
    }

    /** A message if the chunk is further away than the server lets you claim, else null. */
    private static String tooFar(Minecraft mc, int chunkX, int chunkZ) {
        if (mc.player == null || mc.level == null) return "Not in a world";
        int max = OpenPACClientAPI.get().getClaimsManager().getMaxClaimDistance();
        int dist = Math.max(Math.abs(chunkX - (mc.player.getBlockX() >> 4)), Math.abs(chunkZ - (mc.player.getBlockZ() >> 4)));
        if (max > 0 && dist > max) return "Too far away: you can claim up to " + max + " chunks from you";
        return null;
    }

    private static IPlayerChunkClaimAPI claimAt(ResourceLocation dimension, int cx, int cz) {
        IClientClaimsManagerAPI manager = OpenPACClientAPI.get().getClaimsManager();
        IClientDimensionClaimsManagerAPI dim = manager.getDimension(dimension);
        if (dim == null) return null;
        IClientRegionClaimsAPI region = dim.getRegion(cx >> 5, cz >> 5);
        return region == null ? null : region.get(cx & 31, cz & 31);
    }
}