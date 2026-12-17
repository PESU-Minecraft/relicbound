package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record RelicboundHudPayload(
        String eventTitle,
        String eventSubtitle,
        String relicName,
        String ability1Name,
        int ability1Cd,
        int ability1Max,
        String ability2Name,
        int ability2Cd,
        int ability2Max,
        String status,
        String eventKind
) implements CustomPacketPayload {

    public static final Type<RelicboundHudPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "hud"));

    public static final StreamCodec<RegistryFriendlyByteBuf, RelicboundHudPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::eventTitle,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::eventSubtitle,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::relicName,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::ability1Name,
            ByteBufCodecs.VAR_INT, RelicboundHudPayload::ability1Cd,
            ByteBufCodecs.VAR_INT, RelicboundHudPayload::ability1Max,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::ability2Name,
            ByteBufCodecs.VAR_INT, RelicboundHudPayload::ability2Cd,
            ByteBufCodecs.VAR_INT, RelicboundHudPayload::ability2Max,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::status,
            ByteBufCodecs.STRING_UTF8, RelicboundHudPayload::eventKind,
            RelicboundHudPayload::new
    );

    public RelicboundHudPayload {
        eventTitle = eventTitle == null ? "" : eventTitle;
        eventSubtitle = eventSubtitle == null ? "" : eventSubtitle;
        relicName = relicName == null ? "" : relicName;
        ability1Name = ability1Name == null ? "" : ability1Name;
        ability2Name = ability2Name == null ? "" : ability2Name;
        status = status == null ? "" : status;
        eventKind = eventKind == null ? "" : eventKind;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
