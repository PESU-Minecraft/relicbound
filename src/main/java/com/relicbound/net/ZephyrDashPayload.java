package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

public record ZephyrDashPayload() implements CustomPacketPayload {
    public static final Type<ZephyrDashPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "zephyr_dash"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ZephyrDashPayload> CODEC =
            StreamCodec.unit(new ZephyrDashPayload());

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
