package com.iso.map;

import net.neoforged.neoforge.common.ModConfigSpec;

/** Server settings, saved per world in serverconfig/isomap-server.toml. Only used when the server has Iso Map. */
public final class IsoMapServerConfig {

    private static final ModConfigSpec.Builder BUILDER = new ModConfigSpec.Builder();

    static {
        BUILDER.comment("Multiplayer features.")
                .translation("isomap.configuration.multiplayer")
                .push("multiplayer");
    }

    public static final ModConfigSpec.BooleanValue SHARE_PLAYER_POSITIONS = BUILDER
            .comment("Show players on each other's maps, even beyond render distance.")
            .translation("isomap.configuration.sharePlayerPositions")
            .define("sharePlayerPositions", true);

    public static final ModConfigSpec.IntValue PLAYER_RANGE = BUILDER
            .comment("Only show players within this many blocks of each other. 0 = anywhere in the same dimension.")
            .translation("isomap.configuration.playerRange")
            .defineInRange("playerRange", 0, 0, 1000000);

    public static final ModConfigSpec.BooleanValue HIDE_SNEAKING = BUILDER
            .comment("Players who are sneaking don't show on other players' maps.")
            .translation("isomap.configuration.hideSneaking")
            .define("hideSneaking", true);

    public static final ModConfigSpec.BooleanValue SHARE_ALL_ZONES = BUILDER
            .comment("Every zone a player draws on their map is shown to everyone, without them choosing to share it.")
            .translation("isomap.configuration.shareAllZones")
            .define("shareAllZones", false);

    static {
        BUILDER.pop();
    }

    public static final ModConfigSpec SPEC = BUILDER.build();

    private IsoMapServerConfig() {}
}