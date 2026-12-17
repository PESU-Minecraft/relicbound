package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.perf.ChunkMapPerfAccess;
import com.relicbound.perf.EntityTrackingIndex;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;

/**
 * Per-dimension player chunk index and tick allocation reduction for
 * {@code ChunkMap}.
 *
 * <p>Verified MC 26.2 bytecode: {@code ChunkMap.tick()V} begins by updating
 * chunk tracking for {@code playerMap.getAllPlayers()}, then allocates a
 * fresh {@code Lists.newArrayList()} for the moved-player scratch list, reads
 * {@code this.level.players()}, and loops over {@code this.entityMap.values()}.
 * The index is rebuilt from {@code level.players()} at HEAD and every
 * {@code ChunkMap} owns its own index, so dimensions never share state. The
 * moved-player list redirect reuses one cleared list per {@code ChunkMap}.</p>
 */
@Mixin(ChunkMap.class)
public abstract class ChunkMapPerfMixin implements ChunkMapPerfAccess {
    @Shadow
    @Final
    private ServerLevel level;

    @Shadow
    protected abstract int getPlayerViewDistance(ServerPlayer player);

    @Shadow
    public abstract boolean isChunkTracked(ServerPlayer player, int chunkX, int chunkZ);

    @Unique
    private EntityTrackingIndex relicbound$trackingIndex;

    @Unique
    private ArrayList<ServerPlayer> relicbound$movedPlayersScratch;

    @Override
    public EntityTrackingIndex relicbound$trackingIndex() {
        EntityTrackingIndex index = this.relicbound$trackingIndex;
        if (index == null) {
            index = new EntityTrackingIndex();
            this.relicbound$trackingIndex = index;
        }
        return index;
    }

    @Override
    public int relicbound$getPlayerViewDistance(ServerPlayer player) {
        return this.getPlayerViewDistance(player);
    }

    @Override
    public boolean relicbound$isChunkTracked(ServerPlayer player, int chunkX, int chunkZ) {
        return this.isChunkTracked(player, chunkX, chunkZ);
    }

    @Inject(method = "tick()V", at = @At("HEAD"))
    private void relicbound$rebuildTrackingIndex(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityTracking) return;
        this.relicbound$trackingIndex().rebuild(this.level.players());
    }

    @Redirect(method = "tick()V",
            at = @At(value = "INVOKE",
                    target = "Lcom/google/common/collect/Lists;newArrayList()Ljava/util/ArrayList;"))
    private ArrayList<ServerPlayer> relicbound$reuseMovedPlayersList() {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityTracking) {
            return new ArrayList<>();
        }
        ArrayList<ServerPlayer> scratch = this.relicbound$movedPlayersScratch;
        if (scratch == null) {
            scratch = new ArrayList<>();
            this.relicbound$movedPlayersScratch = scratch;
        } else {
            scratch.clear();
        }
        return scratch;
    }
}
