package com.relicbound.net;

import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * Server-to-client request to open the Relic Codex screen, optionally focused
 * on one relic and carrying the server's pre-formatted leaderboard lines.
 */
public record RelicGuideOpenPayload(String initialRelicId, boolean initialMythic,
                                    List<String> leaderboardLines)
        implements CustomPacketPayload {
    public static final int MAX_LEADERBOARD_LINES = 64;

    public static final Type<RelicGuideOpenPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "relic_guide_open"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RelicGuideOpenPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, RelicGuideOpenPayload::initialRelicId,
            ByteBufCodecs.BOOL, RelicGuideOpenPayload::initialMythic,
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()), RelicGuideOpenPayload::leaderboardLines,
            RelicGuideOpenPayload::new
    );

    public RelicGuideOpenPayload {
        initialRelicId = initialRelicId == null ? "" : initialRelicId;
        List<String> clean = new ArrayList<>();
        if (leaderboardLines != null) {
            for (String line : leaderboardLines) {
                if (clean.size() >= MAX_LEADERBOARD_LINES) break;
                clean.add(line == null ? "" : line);
            }
        }
        leaderboardLines = List.copyOf(clean);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
