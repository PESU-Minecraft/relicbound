package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record QuestActionPayload(String action) implements CustomPacketPayload {
    public static final int MAX_ACTION_LENGTH = 256;

    public static final Type<QuestActionPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "quest_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, QuestActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.stringUtf8(MAX_ACTION_LENGTH), QuestActionPayload::action,
            QuestActionPayload::new
    );

    public QuestActionPayload {
        action = action == null ? "" : action;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
