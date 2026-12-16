package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/** Client -> server builder action, e.g. {@code shape:FILL} or {@code size:7}. */
public record ArchitectActionPayload(String action) implements CustomPacketPayload {

    public static final int MAX_ACTION_LENGTH = 256;

    public static final Type<ArchitectActionPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "architect_action"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ArchitectActionPayload> CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.stringUtf8(MAX_ACTION_LENGTH), ArchitectActionPayload::action,
                    ArchitectActionPayload::new
            );

    public ArchitectActionPayload {
        action = action == null ? "" : action;
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
