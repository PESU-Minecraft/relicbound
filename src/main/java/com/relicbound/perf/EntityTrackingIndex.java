package com.relicbound.perf;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;

import java.util.ArrayList;
import java.util.List;

/**
 * Per-{@code ChunkMap} index of online players keyed by packed chunk position.
 *
 * <p>Every {@code ChunkMap} owns one instance, so dimensions never share
 * player buckets. The index is rebuilt from {@code level.players()} at the
 * head of each {@code ChunkMap.tick()} (a tiny pass for normal SMP player
 * counts). Rebuilding every tick guarantees there is no stale state after a
 * teleport, respawn, dimension change or disconnect. Bucket lists and the
 * active-key lists are reused between ticks so steady-state rebuilds do not
 * allocate.</p>
 */
public final class EntityTrackingIndex {
    /** Constant target avoids a vanilla string target appearing in mixin source. */
    public static final String TRACKED_ENTITY_TARGET =
            "net.minecraft.server.level.ChunkMap$TrackedEntity";

    private final Long2ObjectOpenHashMap<ObjectArrayList<ServerPlayer>> playersByChunk =
            new Long2ObjectOpenHashMap<>();
    private final ObjectArrayList<ObjectArrayList<ServerPlayer>> activeBuckets =
            new ObjectArrayList<>();
    private final LongArrayList activeChunkKeys = new LongArrayList();
    private final ObjectArrayList<ServerPlayer> flatPlayers = new ObjectArrayList<>();
    private final ArrayList<ObjectArrayList<ServerPlayer>> freeBuckets = new ArrayList<>();
    private boolean built;

    /**
     * Rebuilds all buckets from the current level player list.
     * Must only be called on the server thread.
     */
    public void rebuild(List<ServerPlayer> players) {
        for (int i = 0, size = this.activeBuckets.size(); i < size; i++) {
            ObjectArrayList<ServerPlayer> bucket = this.activeBuckets.get(i);
            bucket.clear();
            this.freeBuckets.add(bucket);
        }
        this.playersByChunk.clear();
        this.activeBuckets.clear();
        this.activeChunkKeys.clear();
        this.flatPlayers.clear();

        for (int i = 0, size = players.size(); i < size; i++) {
            ServerPlayer player = players.get(i);
            if (player == null) continue;
            int chunkX = SectionPos.blockToSectionCoord(player.getX());
            int chunkZ = SectionPos.blockToSectionCoord(player.getZ());
            long packed = ChunkPos.pack(chunkX, chunkZ);
            ObjectArrayList<ServerPlayer> bucket = this.playersByChunk.get(packed);
            if (bucket == null) {
                int freeSize = this.freeBuckets.size();
                if (freeSize > 0) {
                    bucket = this.freeBuckets.remove(freeSize - 1);
                    bucket.clear();
                } else {
                    bucket = new ObjectArrayList<>();
                }
                this.playersByChunk.put(packed, bucket);
                this.activeBuckets.add(bucket);
                this.activeChunkKeys.add(packed);
            }
            bucket.add(player);
            this.flatPlayers.add(player);
        }
        this.built = true;
    }

    public boolean isBuilt() {
        return this.built;
    }

    public int bucketCount() {
        return this.activeBuckets.size();
    }

    public long chunkKeyAt(int index) {
        return this.activeChunkKeys.getLong(index);
    }

    public ObjectArrayList<ServerPlayer> bucketAt(int index) {
        return this.activeBuckets.get(index);
    }

    /** Direct bucket lookup for callers that prefer to scan a chunk square. */
    public ObjectArrayList<ServerPlayer> playersInChunk(int chunkX, int chunkZ) {
        return this.playersByChunk.get(ChunkPos.pack(chunkX, chunkZ));
    }

    public int flatPlayerCount() {
        return this.flatPlayers.size();
    }

    public ServerPlayer flatPlayerAt(int index) {
        return this.flatPlayers.get(index);
    }
}
