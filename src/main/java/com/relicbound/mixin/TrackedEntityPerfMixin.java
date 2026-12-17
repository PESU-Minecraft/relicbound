package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.perf.ChunkMapPerfAccess;
import com.relicbound.perf.EntityTrackingIndex;
import net.minecraft.core.SectionPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerPlayerConnection;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Set;

/**
 * Chunk-bucketed entity tracking and allocation-free distance math for
 * {@code ChunkMap$TrackedEntity}.
 *
 * <p>Verified MC 26.2 bytecode for {@code updatePlayers(List)} iterates every
 * supplied player and calls {@code updatePlayer(ServerPlayer)}.
 * {@code updatePlayer} allocates a {@code Vec3} via
 * {@code player.position().subtract(entity.position())} every call and has no
 * other side effects than pairing/unpairing and debug synchronizers. This
 * mixin queries the per-dimension chunk index for the full
 * {@code level.players()} pass and keeps the exact VMP-compatible pairing
 * semantics in a direct double-only reimplementation of {@code updatePlayer}.
 * The web of currently tracked connections is snapshotted so leaving/other-
 * dimension players are still passed to {@code updatePlayer} for clean
 * {@code removePairing} handling.</p>
 */
@Pseudo
@Mixin(targets = EntityTrackingIndex.TRACKED_ENTITY_TARGET)
public abstract class TrackedEntityPerfMixin {
    @Shadow
    @Final
    private Entity entity;

    @Shadow
    @Final
    private Set<ServerPlayerConnection> seenBy;

    @Shadow
    @Final
    private ServerEntity serverEntity;

    @Shadow
    protected abstract int getEffectiveRange();

    @Shadow
    public abstract void removePlayer(ServerPlayer player);

    @Shadow
    public abstract void updatePlayer(ServerPlayer player);

    @Unique
    private ServerPlayerConnection[] relicbound$seenSnapshot;

    @Unique
    private int relicbound$cachedEffectiveRange;

    @Unique
    private int relicbound$effectiveRangeTick;

    @Unique
    private boolean relicbound$hasCachedEffectiveRange;

    /**
     * Tick-scoped cache of {@code getEffectiveRange()} mirroring VMP's
     * entity-tracker redirect so passenger range scans stay once-per-tick
     * even though this fast path handles the call itself.
     */
    private int relicbound$effectiveRange() {
        int ticks = -1;
        if (this.entity.level() instanceof ServerLevel serverLevel) {
            MinecraftServer server = serverLevel.getServer();
            if (server != null) ticks = server.getTickCount();
        }
        if (ticks >= 0
                && this.relicbound$hasCachedEffectiveRange
                && ticks == this.relicbound$effectiveRangeTick) {
            return this.relicbound$cachedEffectiveRange;
        }
        int range = this.getEffectiveRange();
        if (ticks >= 0) {
            this.relicbound$cachedEffectiveRange = range;
            this.relicbound$effectiveRangeTick = ticks;
            this.relicbound$hasCachedEffectiveRange = true;
        }
        return range;
    }

    private int relicbound$snapshotSeenBy() {
        int size = this.seenBy.size();
        if (size == 0) return 0;
        ServerPlayerConnection[] snapshot = this.relicbound$seenSnapshot;
        if (snapshot == null || snapshot.length != size) {
            snapshot = new ServerPlayerConnection[size];
            this.relicbound$seenSnapshot = snapshot;
        }
        this.seenBy.toArray(snapshot);
        return size;
    }

    @Inject(method = "updatePlayers(Ljava/util/List;)V", at = @At("HEAD"), cancellable = true)
    private void relicbound$chunkBucketedUpdatePlayers(List<ServerPlayer> players, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityTracking) return;
        if (!(this.entity.level() instanceof ServerLevel serverLevel)) return;
        ChunkMapPerfAccess access = (ChunkMapPerfAccess) (Object) serverLevel.getChunkSource().chunkMap;
        EntityTrackingIndex index = access.relicbound$trackingIndex();
        if (index == null || !index.isBuilt()) return;
        // Only replace the full level.players() pass. The ChunkMap tick's
        // second pass passes the small movedPlayers scratch list; keep
        // vanilla semantics there.
        if (players != serverLevel.players()) return;

        int snapshotSize = this.relicbound$snapshotSeenBy();

        int centerChunkX = SectionPos.blockToSectionCoord(this.entity.getX());
        int centerChunkZ = SectionPos.blockToSectionCoord(this.entity.getZ());
        int effectiveRange = Math.max(0, this.relicbound$effectiveRange());
        int chunkRadius = (effectiveRange + 15) / 16 + 1;

        for (int i = 0, buckets = index.bucketCount(); i < buckets; i++) {
            long key = index.chunkKeyAt(i);
            int chunkX = ChunkPos.getX(key);
            int chunkZ = ChunkPos.getZ(key);
            if (Math.abs(chunkX - centerChunkX) > chunkRadius
                    || Math.abs(chunkZ - centerChunkZ) > chunkRadius) {
                continue;
            }
            var bucket = index.bucketAt(i);
            for (int j = 0, size = bucket.size(); j < size; j++) {
                this.updatePlayer(bucket.get(j));
            }
        }

        // Ensure players that are still paired but are now outside the
        // candidate chunk square (or changed dimension) are unpair-processed.
        for (int i = 0; i < snapshotSize; i++) {
            ServerPlayerConnection connection = this.relicbound$seenSnapshot[i];
            if (connection == null) continue;
            ServerPlayer player = connection.getPlayer();
            if (player == null) continue;
            if (player.level() == serverLevel) {
                int px = SectionPos.blockToSectionCoord(player.getX());
                int pz = SectionPos.blockToSectionCoord(player.getZ());
                if (Math.abs(px - centerChunkX) <= chunkRadius
                        && Math.abs(pz - centerChunkZ) <= chunkRadius) {
                    continue;
                }
            }
            this.updatePlayer(player);
        }
        ci.cancel();
    }

    @Inject(method = "updatePlayer(Lnet/minecraft/server/level/ServerPlayer;)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$fastUpdatePlayer(ServerPlayer player, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityTracking) return;
        if (player == null) return;
        if ((Object) player == (Object) this.entity) {
            ci.cancel();
            return;
        }
        if (!(this.entity.level() instanceof ServerLevel serverLevel)) return;
        ChunkMapPerfAccess access = (ChunkMapPerfAccess) (Object) serverLevel.getChunkSource().chunkMap;

        double dx = player.getX() - this.entity.getX();
        double dz = player.getZ() - this.entity.getZ();
        int viewDistance = access.relicbound$getPlayerViewDistance(player);
        double range = (double) Math.min(this.relicbound$effectiveRange(), viewDistance * 16);
        double distanceSquared = dx * dx + dz * dz;
        double rangeSquared = range * range;
        ChunkPos chunkPos = this.entity.chunkPosition();
        boolean sameLevel = player.level() == serverLevel;
        boolean tracked = sameLevel
                && distanceSquared <= rangeSquared
                && this.entity.broadcastToPlayer(player)
                && access.relicbound$isChunkTracked(player, chunkPos.x(), chunkPos.z());

        if (tracked) {
            if (this.seenBy.add(player.connection)) {
                this.serverEntity.addPairing(player);
                if (this.seenBy.size() == 1) {
                    serverLevel.debugSynchronizers().registerEntity(this.entity);
                }
                serverLevel.debugSynchronizers().startTrackingEntity(player, this.entity);
            }
        } else {
            this.removePlayer(player);
        }
        ci.cancel();
    }
}
