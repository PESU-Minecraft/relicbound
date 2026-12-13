package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.List;

/**
 * During a Build Challenge match (build phase and voting phase), explosions
 * are disabled for block damage near the active build plots only. Players are
 * in Creative, so this keeps TNT/creeper/bed griefing from crossing plot
 * boundaries while still leaving the visual/entity explosion.
 */
@Mixin(ServerExplosion.class)
public class ServerExplosionMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private Vec3 center;

    @Inject(method = "calculateExplodedPositions", at = @At("HEAD"), cancellable = true)
    private void relicbound$disableBuildExplosionBlocks(CallbackInfoReturnable<List<BlockPos>> cir) {
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isBuildExplosionProtected(level, center)) {
            // Must be mutable: vanilla callers sort/mutate this list afterwards.
            cir.setReturnValue(new ArrayList<>());
        }
    }

    @Inject(method = "calculateExplodedPositions", at = @At("RETURN"), cancellable = true)
    private void relicbound$protectEventTerrain(CallbackInfoReturnable<List<BlockPos>> cir) {
        List<BlockPos> positions = cir.getReturnValue();
        if (positions == null || positions.isEmpty()) return;
        List<BlockPos> filtered = new ArrayList<>(positions);
        boolean removed = filtered.removeIf(pos -> {
            // TNT/creeper griefing must not remove the KOTH pad or meteor core
            // while the event is live; the loot chest itself stays breakable.
            if (RelicboundMod.EVENTS != null
                    && RelicboundMod.EVENTS.isProtectedEventBlock(pos)) {
                return true;
            }
            // Duel arenas: outer shell is always protected; buildable combat
            // blocks may explode and are recorded for round/arena rollback.
            if (RelicboundMod.DUELS != null
                    && RelicboundMod.DUELS.shouldProtectExplosionBlock(level, center, pos)) {
                return true;
            }
            // The HEAD check only rejects explosions whose centre is inside a
            // plot. An explosion just outside the border can still include
            // plot blocks in its position list, so filter each block too.
            return RelicboundMod.TOURNAMENTS != null
                    && (RelicboundMod.TOURNAMENTS.isBuildProtectedBlock(level, pos)
                        || RelicboundMod.TOURNAMENTS.isPvpArenaProtectedBlock(level, pos));
        });
        if (RelicboundMod.DUELS != null) {
            for (BlockPos pos : filtered) {
                if (RelicboundMod.DUELS.shouldProtectExplosionBlock(level, center, pos)) continue;
                RelicboundMod.DUELS.onExplosionBlockBroken(pos, level.getBlockState(pos));
            }
        }
        if (removed) cir.setReturnValue(filtered);
    }
}
