package com.iso.map.network;

import com.iso.map.IsoMap;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

/**
 * Server -> game: you just walked into a structure.
 * structure = its id (like minecraft:village_plains), x/y/z = where the waypoint goes,
 * start = the chunk the structure starts in (tells two villages of the same kind apart).
 */
public record StructureFoundPayload(ResourceLocation structure, int x, int y, int z, long start)
        implements CustomPacketPayload {

    public static final Type<StructureFoundPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "structure_found"));

    public static final StreamCodec<ByteBuf, StructureFoundPayload> STREAM_CODEC = StreamCodec.composite(
            ResourceLocation.STREAM_CODEC, StructureFoundPayload::structure,
            ByteBufCodecs.VAR_INT, StructureFoundPayload::x,
            ByteBufCodecs.VAR_INT, StructureFoundPayload::y,
            ByteBufCodecs.VAR_INT, StructureFoundPayload::z,
            ByteBufCodecs.VAR_LONG, StructureFoundPayload::start,
            StructureFoundPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}