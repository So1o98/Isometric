package com.iso.map.network;

import com.iso.map.zone.ZoneShape;
import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * A shared zone as it's sent between the game and the server.
 * points = the outline's corners as block positions: x0, z0, x1, z1, ... (see ZoneShape).
 * heights = the height of each corner where it was clicked (one per corner), for drawing it on the map.
 * owner = the UUID of the player who drew it (as text), ownerName = their name when they drew it.
 */
public record ZoneData(String id, String dimension, String name, int colour, String owner, String ownerName,
                       int[] points, int[] heights) {

    /** Longest name allowed. */
    public static final int MAX_NAME = 32;

    public static final StreamCodec<ByteBuf, ZoneData> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public ZoneData decode(ByteBuf buf) {
            String id = ByteBufCodecs.STRING_UTF8.decode(buf);
            String dimension = ByteBufCodecs.STRING_UTF8.decode(buf);
            String name = ByteBufCodecs.STRING_UTF8.decode(buf);
            int colour = ByteBufCodecs.INT.decode(buf);
            String owner = ByteBufCodecs.STRING_UTF8.decode(buf);
            String ownerName = ByteBufCodecs.STRING_UTF8.decode(buf);
            int count = ByteBufCodecs.VAR_INT.decode(buf);
            if (count < 0 || count > ZoneShape.MAX_POINTS * 2) {
                throw new IllegalArgumentException("IsoMap: zone has too many points (" + count + ")");
            }
            int[] deltas = new int[count];
            for (int k = 0; k < count; k++) deltas[k] = unzigzag(ByteBufCodecs.VAR_INT.decode(buf));
            int hc = ByteBufCodecs.VAR_INT.decode(buf);
            if (hc < 0 || hc > ZoneShape.MAX_POINTS) {
                throw new IllegalArgumentException("IsoMap: zone has too many heights (" + hc + ")");
            }
            int[] heights = new int[hc];
            for (int k = 0; k < hc; k++) heights[k] = unzigzag(ByteBufCodecs.VAR_INT.decode(buf));
            return new ZoneData(id, dimension, name, colour, owner, ownerName, fromDeltas(deltas), heights);
        }

        @Override
        public void encode(ByteBuf buf, ZoneData z) {
            ByteBufCodecs.STRING_UTF8.encode(buf, z.id());
            ByteBufCodecs.STRING_UTF8.encode(buf, z.dimension());
            ByteBufCodecs.STRING_UTF8.encode(buf, z.name());
            ByteBufCodecs.INT.encode(buf, z.colour());
            ByteBufCodecs.STRING_UTF8.encode(buf, z.owner());
            ByteBufCodecs.STRING_UTF8.encode(buf, z.ownerName());
            int[] deltas = toDeltas(z.points());
            ByteBufCodecs.VAR_INT.encode(buf, deltas.length);
            for (int d : deltas) ByteBufCodecs.VAR_INT.encode(buf, zigzag(d));
            int[] heights = z.heights() == null ? new int[0] : z.heights();
            ByteBufCodecs.VAR_INT.encode(buf, heights.length);
            for (int y : heights) ByteBufCodecs.VAR_INT.encode(buf, zigzag(y));
        }
    };

    // The outline is sent as the first point, then each point's step from the one before. Steps are
    // small numbers; "zigzag" turns small negative numbers into small positive ones (-1 -> 1, 1 -> 2...)
    // so they take one or two bytes each instead of five.

    static int zigzag(int v) {
        return (v << 1) ^ (v >> 31);
    }

    static int unzigzag(int v) {
        return (v >>> 1) ^ -(v & 1);
    }

    /** Each value minus the same axis of the point before (the first point stays as it is). */
    static int[] toDeltas(int[] points) {
        int[] out = new int[points.length];
        for (int k = 0; k < points.length; k++) out[k] = k < 2 ? points[k] : points[k] - points[k - 2];
        return out;
    }

    /** Undoes toDeltas. */
    static int[] fromDeltas(int[] deltas) {
        int[] out = new int[deltas.length];
        for (int k = 0; k < deltas.length; k++) out[k] = k < 2 ? deltas[k] : deltas[k] + out[k - 2];
        return out;
    }
}
