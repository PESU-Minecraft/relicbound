package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Server -> client acknowledgement that the mod-check handshake was received
 * and accepted. The client retries {@link ModCheckPayload} every couple of
 * seconds until this arrives, which makes the handshake survive EasyAuth
 * dropping serverbound custom payloads until the player has authenticated.
 */
public record ModCheckAckPayload(boolean verified) implements CustomPacketPayload {
    public static final Type<ModCheckAckPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "mod_check_ack"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModCheckAckPayload> CODEC =
            StreamCodec.composite(
                    ByteBufCodecs.BOOL, ModCheckAckPayload::verified,
                    ModCheckAckPayload::new
            );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
