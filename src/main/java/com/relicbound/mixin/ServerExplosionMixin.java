package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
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

    /**
     * ServerExplosion#hurtEntities is private and takes no arguments; cancelling
     * its HEAD skips both damage and knockback for every entity in range. Build
     * Challenge runs in Creative where non-participants can still be killed by
     * TNT/creeper/end-crystal explosions placed near a plot, so suppress entity
     * damage for the same explosion zone whose block damage is protected.
     */
    @Inject(method = "hurtEntities", at = @At("HEAD"), cancellable = true)
    private void relicbound$protectBuildChallengeEntities(CallbackInfo callbackInfo) {
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isBuildExplosionProtected(level, center)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "calculateExplodedPositions", at = @At("RETURN"), cancellable = true)
    private void relicbound$protectEventTerrain(CallbackInfoReturnable<List<BlockPos>> cir) {
        List<BlockPos> positions = cir.getReturnValue();
        if (positions == null || positions.isEmpty()) return;
        List<BlockPos> filtered = new ArrayList<>(positions);
        boolean removed = filtered.removeIf(pos -> {
            // Test-range islands/floors must never be griefed by TNT, crystals
            // or creepers (the isolated island is a shared world).
            if (RelicboundMod.TEST_RANGE != null
                    && RelicboundMod.TEST_RANGE.isProtectedExplosionPos(level, pos)) {
                return true;
            }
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
            if (RelicboundMod.TOURNAMENTS != null) {
                // The HEAD check only rejects explosions whose centre is inside a
                // plot. An explosion just outside the border can still include
                // plot blocks in its position list, so filter each block too.
                if (RelicboundMod.TOURNAMENTS.isBuildProtectedBlock(level, pos)
                        || RelicboundMod.TOURNAMENTS.isPvpArenaProtectedBlock(level, pos)) {
                    return true;
                }
                // A structure arena/pasted plot is present during SIGNUP before
                // the match goes live; keep its shell protected from the start.
                if (Level.OVERWORLD.equals(level.dimension()) && insideActiveArena(pos)) {
                    return true;
                }
            }
            return false;
        });
        if (RelicboundMod.DUELS != null) {
            for (BlockPos pos : filtered) {
                if (RelicboundMod.DUELS.shouldProtectExplosionBlock(level, center, pos)) continue;
                RelicboundMod.DUELS.onExplosionBlockBroken(pos, level.getBlockState(pos));
            }
        }
        if (removed) cir.setReturnValue(filtered);
    }

    private boolean insideActiveArena(BlockPos pos) {
        BlockPos origin = RelicboundMod.TOURNAMENTS.getActiveArenaOrigin();
        Vec3i size = RelicboundMod.TOURNAMENTS.getActiveArenaSize();
        if (origin == null || size == null || pos == null) return false;
        return pos.getX() >= origin.getX() && pos.getX() < origin.getX() + size.getX()
                && pos.getY() >= origin.getY() && pos.getY() < origin.getY() + size.getY()
                && pos.getZ() >= origin.getZ() && pos.getZ() < origin.getZ() + size.getZ();
    }
}
