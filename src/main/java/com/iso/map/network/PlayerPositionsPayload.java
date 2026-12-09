package com.iso.map.network;

import com.iso.map.IsoMap;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.UUID;

/** Server -> game: where the other players in your dimension are right now (sent about twice a second). */
public record PlayerPositionsPayload(List<Entry> players) implements CustomPacketPayload {

    /** One player: who, where, and which way they're facing. */
    public record Entry(UUID id, String name, double x, double y, double z, float yaw) {
        public static final StreamCodec<ByteBuf, Entry> STREAM_CODEC = StreamCodec.composite(
                UUIDUtil.STREAM_CODEC, Entry::id,
                ByteBufCodecs.STRING_UTF8, Entry::name,
                ByteBufCodecs.DOUBLE, Entry::x,
                ByteBufCodecs.DOUBLE, Entry::y,
                ByteBufCodecs.DOUBLE, Entry::z,
                ByteBufCodecs.FLOAT, Entry::yaw,
                Entry::new);
    }

    public static final Type<PlayerPositionsPayload> TYPE =
            new Type<>(ResourceLocation.fromNamespaceAndPath(IsoMap.MODID, "player_positions"));

    public static final StreamCodec<ByteBuf, PlayerPositionsPayload> STREAM_CODEC = StreamCodec.composite(
            Entry.STREAM_CODEC.apply(ByteBufCodecs.list()), PlayerPositionsPayload::players,
            PlayerPositionsPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}