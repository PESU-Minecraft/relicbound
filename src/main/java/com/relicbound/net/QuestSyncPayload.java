package com.relicbound.net;
import com.relicbound.RelicboundMod;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

import java.util.List;

public record QuestSyncPayload(boolean open, List<QuestEntry> entries) implements CustomPacketPayload {
    public record QuestEntry(
            String id,
            int chapter, // 0 Guide, 1..5 chapters, 6 Daily
            String title,
            String desc,
            String rewardText,
            int progress,
            int target,
            boolean claimed,
            boolean infoOnly,
            String iconId // registry id of the 3D icon shown by the Codex
    ) {
        /** Default icon used whenever a quest or server-side caller leaves it blank. */
        public static final String DEFAULT_ICON = "minecraft:book";

        public QuestEntry {
            // Null-safe: the codec always reads a UTF string, but old callers or
            // hand-edited payloads must never hand the screen a null id.
            if (iconId == null || iconId.isBlank()) iconId = DEFAULT_ICON;
        }

        public static final StreamCodec<RegistryFriendlyByteBuf, QuestEntry> CODEC = StreamCodec.composite(
                ByteBufCodecs.STRING_UTF8, QuestEntry::id,
                ByteBufCodecs.VAR_INT, QuestEntry::chapter,
                ByteBufCodecs.STRING_UTF8, QuestEntry::title,
                ByteBufCodecs.STRING_UTF8, QuestEntry::desc,
                ByteBufCodecs.STRING_UTF8, QuestEntry::rewardText,
                ByteBufCodecs.VAR_INT, QuestEntry::progress,
                ByteBufCodecs.VAR_INT, QuestEntry::target,
                ByteBufCodecs.BOOL, QuestEntry::claimed,
                ByteBufCodecs.BOOL, QuestEntry::infoOnly,
                ByteBufCodecs.STRING_UTF8, QuestEntry::iconId,
                QuestEntry::new
        );
    }

    public static final Type<QuestSyncPayload> TYPE =
            new Type<>(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "quest_sync"));

    public static final StreamCodec<RegistryFriendlyByteBuf, QuestSyncPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.BOOL, QuestSyncPayload::open,
            QuestEntry.CODEC.apply(ByteBufCodecs.list()), QuestSyncPayload::entries,
            QuestSyncPayload::new
    );

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
