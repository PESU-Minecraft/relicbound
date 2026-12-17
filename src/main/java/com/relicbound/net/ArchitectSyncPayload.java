package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Server -> client snapshot of the Architect's Scepter configuration.
 * Sent when the menu opens and after every builder action so the real
 * client GUI (and the ghost preview) always matches the server state.
 */
public record ArchitectSyncPayload(
        String materialId,
        int materialCount,
        int shapeOrdinal,
        int size,
        int modeOrdinal,
        boolean preview,
        String fillA,
        String fillB,
        boolean open,
        String status
) implements CustomPacketPayload {

    public static final Type<ArchitectSyncPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "architect_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, ArchitectSyncPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, ArchitectSyncPayload::materialId,
            ByteBufCodecs.VAR_INT, ArchitectSyncPayload::materialCount,
            ByteBufCodecs.VAR_INT, ArchitectSyncPayload::shapeOrdinal,
            ByteBufCodecs.VAR_INT, ArchitectSyncPayload::size,
            ByteBufCodecs.VAR_INT, ArchitectSyncPayload::modeOrdinal,
            ByteBufCodecs.BOOL, ArchitectSyncPayload::preview,
            ByteBufCodecs.STRING_UTF8, ArchitectSyncPayload::fillA,
            ByteBufCodecs.STRING_UTF8, ArchitectSyncPayload::fillB,
            ByteBufCodecs.BOOL, ArchitectSyncPayload::open,
            ByteBufCodecs.STRING_UTF8, ArchitectSyncPayload::status,
            ArchitectSyncPayload::new
    );

    public ArchitectSyncPayload {
        materialId = materialId == null ? "" : materialId;
        fillA = fillA == null ? "" : fillA;
        fillB = fillB == null ? "" : fillB;
        status = status == null ? "" : status;
    }

    public static ArchitectSyncPayload empty() {
        return new ArchitectSyncPayload("", 0, 0, 3, 0, true, "", "", false, "");
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
