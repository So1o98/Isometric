package com.iso.map.network;

import com.iso.map.IsoMap;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;

/**
 * Server -> game: the shared zones.
 * full = true: this is every shared zone (sent when you join), replacing what you had.
 * full = false: just these zones changed (added or edited), and the ids in removed were deleted.
 * shareAll = the server's "shareAllZones" setting: every zone anyone draws is shown to everyone.
 */
public record ZoneSyncPayload(boolean full, boolean shareAll, List<ZoneData> zones, List<String> removed)
        implements CustomPacketPayload {

    public static final Type<ZoneSyncPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "zone_sync"));

    public static final StreamCodec<ByteBuf, ZoneSyncPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, ZoneSyncPayload::full,
            ByteBufCodecs.BOOL, ZoneSyncPayload::shareAll,
            ZoneData.STREAM_CODEC.apply(ByteBufCodecs.list()), ZoneSyncPayload::zones,
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()), ZoneSyncPayload::removed,
            ZoneSyncPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
