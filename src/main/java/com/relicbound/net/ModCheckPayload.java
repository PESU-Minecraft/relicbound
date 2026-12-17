package com.relicbound.net;
import com.relicbound.RelicboundMod;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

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
    public static final int MAX_LIST_SIZE = 1024;
    public static final int MAX_STRING_LENGTH = 512;
    /**
     * {@code jarOwners} packs every JiJ-nested mod id for one top-level JAR
     * into a single comma-separated entry. Mega-JARs such as Fabric API and
     * Fabric Language Kotlin exceed the normal 512-character mod-id bound
     * (1,084 and 596 characters respectively in the shipped pack). Minecraft's
     * {@code ServerboundCustomPayloadPacket} already enforces the hard
     * 32,767-byte total packet cap, so a separate owner bound has no DoS risk.
     */
    public static final int MAX_OWNER_STRING_LENGTH = 4096;

    /** Fabric API module ids end in an API version, e.g. fabric-networking-api-v1. */
    private static final Pattern FABRIC_API_MODULE =
            Pattern.compile("^fabric-[a-z0-9][a-z0-9-]*-v\\d+$");

    public static final StreamCodec<ByteBuf, List<String>> STRING_LIST_CODEC =
            ByteBufCodecs.stringUtf8(MAX_STRING_LENGTH).apply(ByteBufCodecs.list(MAX_LIST_SIZE));
    public static final StreamCodec<ByteBuf, List<String>> OWNER_LIST_CODEC =
            ByteBufCodecs.stringUtf8(MAX_OWNER_STRING_LENGTH).apply(ByteBufCodecs.list(MAX_LIST_SIZE));

    public static final StreamCodec<RegistryFriendlyByteBuf, ModCheckPayload> CODEC = StreamCodec.composite(
            STRING_LIST_CODEC, ModCheckPayload::modIds,
            STRING_LIST_CODEC, ModCheckPayload::jarHashes,
            OWNER_LIST_CODEC, ModCheckPayload::jarOwners,
            STRING_LIST_CODEC, ModCheckPayload::jarNames,
            ModCheckPayload::new
    );

    public ModCheckPayload {
        modIds = clampList(modIds, MAX_STRING_LENGTH);
        jarHashes = clampList(jarHashes, MAX_STRING_LENGTH);
        jarOwners = clampList(jarOwners, MAX_OWNER_STRING_LENGTH);
        jarNames = clampList(jarNames, MAX_STRING_LENGTH);
    }

    /**
     * Null-safe, codec-bounded copy used by valid client construction and
     * direct callers. Hostile oversized network inputs are already rejected by
     * {@link ByteBufCodecs#stringUtf8(int)} / {@link ByteBufCodecs#list(int)}
     * while decoding, before this constructor runs. Parallel lists all share
     * {@link #MAX_LIST_SIZE}, so equal-length {@code jarHashes}/{@code jarOwners}/
     * {@code jarNames} arrays remain exactly aligned.
     */
    private static List<String> clampList(List<String> values, int maxStringLength) {
        if (values == null || values.isEmpty()) return List.of();
        int limit = Math.min(values.size(), MAX_LIST_SIZE);
        List<String> out = new ArrayList<>(limit);
        for (int i = 0; i < limit; i++) {
            String value = values.get(i);
            if (value == null) {
                value = "";
            } else if (value.length() > maxStringLength) {
                value = value.substring(0, maxStringLength);
            }
            out.add(value);
        }
        return List.copyOf(out);
    }

    /**
     * Deterministically formats the mod ids loaded from one top-level JAR into
     * the comma-separated {@code jarOwners} wire string. Null/blank entries are
     * dropped and the rest are sorted.
     *
     * <p>Fabric API's own {@code fabric-*-vN} module ids are redundant once
     * {@code fabric-api} identifies the JAR (the server auto-allows those
     * module ids and the full list still travels in {@link #modIds()}), so
     * omitting them cuts Fabric API's owner string from 1,084 to 10 characters
     * and saves more than 1 KB of the 32,767-byte packet budget. Every other
     * owner — including any non-Fabric-module id bundled next to Fabric API —
     * is preserved.</p>
     *
     * <p>The joined result is clamped at {@link #MAX_OWNER_STRING_LENGTH} on a
     * comma boundary so a synthetic mega-JAR can never trigger an encoder
     * failure. A single token too long for the whole bound is omitted instead
     * of being cut mid-token.</p>
     */
    public static String formatJarOwners(Collection<String> owners) {
        if (owners == null || owners.isEmpty()) return "";
        Set<String> sorted = new TreeSet<>();
        for (String owner : owners) {
            if (owner == null) continue;
            String trimmed = owner.trim();
            if (!trimmed.isEmpty()) sorted.add(trimmed);
        }
        if (sorted.isEmpty()) return "";
        boolean hasFabricApi = false;
        for (String owner : sorted) {
            if (owner.equalsIgnoreCase("fabric-api")) {
                hasFabricApi = true;
                break;
            }
        }
        StringBuilder out = new StringBuilder();
        for (String owner : sorted) {
            if (hasFabricApi
                    && FABRIC_API_MODULE.matcher(owner.toLowerCase(Locale.ROOT)).matches()) {
                continue;
            }
            if (owner.length() > MAX_OWNER_STRING_LENGTH) continue;
            int extra = owner.length() + (out.length() == 0 ? 0 : 1);
            if (out.length() + extra > MAX_OWNER_STRING_LENGTH) break;
            if (out.length() > 0) out.append(',');
            out.append(owner);
        }
        return out.toString();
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
