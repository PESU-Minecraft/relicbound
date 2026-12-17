package com.relicbound.perf;

import net.minecraft.server.level.ServerPlayer;

/**
 * Duck interface implemented on each {@code ChunkMap} by
 * {@code ChunkMapPerfMixin}. Keeps the tracking index isolated per dimension
 * and exposes the two private/instance helpers used by the tracked-entity
 * fast path.
 */
public interface ChunkMapPerfAccess {
    EntityTrackingIndex relicbound$trackingIndex();

    int relicbound$getPlayerViewDistance(ServerPlayer player);

    boolean relicbound$isChunkTracked(ServerPlayer player, int chunkX, int chunkZ);
}
