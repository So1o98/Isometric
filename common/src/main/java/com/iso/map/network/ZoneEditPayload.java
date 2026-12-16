package com.iso.map.network;

import com.iso.map.IsoMap;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Game -> server: share a zone (or save changes to one you shared), or stop sharing it.
 * delete = true: the zone with zone.id() is removed (the rest of zone is ignored).
 */
public record ZoneEditPayload(boolean delete, ZoneData zone) implements CustomPacketPayload {

    public static final Type<ZoneEditPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "zone_edit"));

    public static final StreamCodec<ByteBuf, ZoneEditPayload> STREAM_CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, ZoneEditPayload::delete,
            ZoneData.STREAM_CODEC, ZoneEditPayload::zone,
            ZoneEditPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
