package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.behavior.InsideBrownianWalk;
import net.minecraft.world.entity.ai.behavior.declarative.MemoryAccessor;
import net.minecraft.world.entity.ai.memory.WalkTarget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Zero-stream replacement for the {@code InsideBrownianWalk} behavior trigger
 * lambda.
 *
 * <p>Verified MC 26.2 bytecode of {@code lambda$create$2}: returns false under
 * open sky, collects the 3x3x3 closed block cube mapped to immutable
 * positions, shuffles with {@code Collections.shuffle}, filters by
 * {@code !level.canSeeSky(pos)}, {@code level.loadedAndEntityCanStandOn(pos,
 * mob)} and {@code level.noCollision(mob)}, then sets the first match as a
 * {@code WalkTarget(pos, speed, 0)} and returns true. The cube iteration order
 * matches {@code BlockPos.betweenClosedStream}: x fastest, then y, then z.</p>
 */
@Mixin(InsideBrownianWalk.class)
public class InsideBrownianWalkPerfMixin {
    @Inject(
            method = "lambda$create$2(Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "FLnet/minecraft/server/level/ServerLevel;"
                    + "Lnet/minecraft/world/entity/PathfinderMob;J)Z",
            at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastBrownianWalk(
            MemoryAccessor walkTarget,
            float speed,
            ServerLevel level,
            PathfinderMob mob,
            long gameTime,
            CallbackInfoReturnable<Boolean> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;

        BlockPos center = mob.blockPosition();
        if (level.canSeeSky(center)) {
            cir.setReturnValue(false);
            return;
        }

        List<BlockPos> candidates = new ArrayList<>(27);
        for (int z = center.getZ() - 1; z <= center.getZ() + 1; z++) {
            for (int y = center.getY() - 1; y <= center.getY() + 1; y++) {
                for (int x = center.getX() - 1; x <= center.getX() + 1; x++) {
                    candidates.add(new BlockPos(x, y, z));
                }
            }
        }
        Collections.shuffle(candidates);

        for (int i = 0, size = candidates.size(); i < size; i++) {
            BlockPos pos = candidates.get(i);
            if (level.canSeeSky(pos)) continue;
            if (!level.loadedAndEntityCanStandOn(pos, mob)) continue;
            if (!level.noCollision(mob)) continue;
            walkTarget.set(new WalkTarget(pos, speed, 0));
            break;
        }
        cir.setReturnValue(true);
    }
}
