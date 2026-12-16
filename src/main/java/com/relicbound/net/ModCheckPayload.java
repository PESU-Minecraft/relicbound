package com.relicbound.net;
import com.relicbound.RelicboundMod;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.List;

/**
 * Client mod handshake. {@code jarHashes}, {@code jarOwners} and
 * {@code jarNames} run parallel to each other: entry {@code i} is the SHA-256
 * of the scanned {@code .jar}, the Fabric mod id(s) loaded from it
 * (comma-separated when a JAR bundles JiJ mods) and its filename. The server
 * uses the filename for the blacklist and audit report so a cheat JAR cannot
 * hide behind a harmless {@code fabric.mod.json} mod id.
 */
public record ModCheckPayload(List<String> modIds, List<String> jarHashes, List<String> jarOwners,
                              List<String> jarNames)
        implements CustomPacketPayload {
    public static final Type<ModCheckPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "mod_check"));

    /** Hard network bounds so a hostile payload cannot exhaust server memory. */
    public static final int MAX_LIST_SIZE = 512;
    public static final int MAX_STRING_LENGTH = 512;

    private static final StreamCodec<ByteBuf, List<String>> STRING_LIST_CODEC =
            ByteBufCodecs.stringUtf8(MAX_STRING_LENGTH).apply(ByteBufCodecs.list(MAX_LIST_SIZE));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModCheckPayload> CODEC = StreamCodec.composite(
            STRING_LIST_CODEC, ModCheckPayload::modIds,
            STRING_LIST_CODEC, ModCheckPayload::jarHashes,
            STRING_LIST_CODEC, ModCheckPayload::jarOwners,
            STRING_LIST_CODEC, ModCheckPayload::jarNames,
            ModCheckPayload::new
    );

    public ModCheckPayload {
        modIds = modIds == null ? List.of() : modIds;
        jarHashes = jarHashes == null ? List.of() : jarHashes;
        jarOwners = jarOwners == null ? List.of() : jarOwners;
        jarNames = jarNames == null ? List.of() : jarNames;
    }

    /** Legacy 2-arg form: no JAR owner attribution or filenames. */
    public ModCheckPayload(List<String> modIds, List<String> jarHashes) {
        this(modIds, jarHashes, List.of(), List.of());
    }

    /** Legacy 3-arg form: JAR owners, no filenames. */
    public ModCheckPayload(List<String> modIds, List<String> jarHashes, List<String> jarOwners) {
        this(modIds, jarHashes, jarOwners, List.of());
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
