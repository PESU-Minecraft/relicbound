package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.InteractWithDoor;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * Zero-stream replacement for
 * {@code InteractWithDoor.areOtherMobsComingThroughDoor}.
 *
 * <p>Verified MC 26.2 bytecode: returns false for an empty optional, otherwise
 * streams the optional list with three filters in order: (1) matching entity
 * type ({@code candidate.getType() == mob.getType()}), (2) door closer than
 * 2.0 blocks ({@code door.closerToCenterThan(candidate.position(), 2.0)}),
 * (3) {@code isMobComingThroughDoor(candidate.getBrain(), door)}; anyMatch
 * short-circuits. The rewrite uses the same short-circuit indexed loop and
 * inlines {@code isMobComingThroughDoor} with identical path-node checks.</p>
 */
@Mixin(InteractWithDoor.class)
public class InteractWithDoorPerfMixin {
    @Inject(
            method = "areOtherMobsComingThroughDoor(Lnet/minecraft/world/entity/LivingEntity;"
                    + "Lnet/minecraft/core/BlockPos;"
                    + "Ljava/util/Optional;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastAreOtherMobsComingThroughDoor(
            LivingEntity mob,
            BlockPos doorPos,
            Optional<List<LivingEntity>> otherMobs,
            CallbackInfoReturnable<Boolean> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;
        if (otherMobs.isEmpty()) {
            cir.setReturnValue(false);
            return;
        }
        List<LivingEntity> livingEntities = otherMobs.get();
        for (int i = 0, size = livingEntities.size(); i < size; i++) {
            LivingEntity candidate = livingEntities.get(i);
            if (candidate == null) continue;
            if (candidate.getType() != mob.getType()) continue;
            if (!doorPos.closerToCenterThan(candidate.position(), 2.0)) continue;
            if (relicbound$isMobComingThroughDoor(candidate.getBrain(), doorPos)) {
                cir.setReturnValue(true);
                return;
            }
        }
        cir.setReturnValue(false);
    }

    private static boolean relicbound$isMobComingThroughDoor(Brain<?> brain, BlockPos doorPos) {
        if (!brain.hasMemoryValue(MemoryModuleType.PATH)) return false;
        Path path = brain.getMemory(MemoryModuleType.PATH).get();
        if (path.isDone()) return false;
        Node previous = path.getPreviousNode();
        if (previous == null) return false;
        Node next = path.getNextNode();
        return doorPos.equals(previous.asBlockPos()) || doorPos.equals(next.asBlockPos());
    }
}
