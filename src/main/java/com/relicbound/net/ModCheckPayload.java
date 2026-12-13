package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.List;

public record ModCheckPayload(List<String> modIds, List<String> jarHashes) implements CustomPacketPayload {
    public static final Type<ModCheckPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "mod_check"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModCheckPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()), ModCheckPayload::modIds,
            ByteBufCodecs.STRING_UTF8.apply(ByteBufCodecs.list()), ModCheckPayload::jarHashes,
            ModCheckPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
