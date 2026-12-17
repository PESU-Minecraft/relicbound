package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.ai.behavior.AnimalPanic;
import net.minecraft.world.level.BlockGetter;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Removes the stream/array allocation from {@code AnimalPanic}'s water check.
 *
 * <p>Verified MC 26.2 bytecode: {@code lookForWater} selects this predicate
 * when the mob width rounds to 2 blocks; the lambda calls
 * {@code BlockPos.squareOutSouthEast(pos).allMatch(blockGetter -> ...)} where
 * the stream yields exactly {@code pos}, {@code pos.south()},
 * {@code pos.east()} and {@code pos.south().east()} in that order, and the
 * predicate is {@code blockGetter.getFluidState(cursor).is(FluidTags.WATER)}.
 * The rewrite preserves the same order and allMatch short-circuiting without
 * the array and stream allocations.</p>
 */
@Mixin(AnimalPanic.class)
public class AnimalPanicPerfMixin {
    @Inject(
            method = "lambda$lookForWater$0(Lnet/minecraft/world/level/BlockGetter;"
                    + "Lnet/minecraft/core/BlockPos;)Z",
            at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastLookForWater(BlockGetter blockGetter,
                                                     BlockPos pos,
                                                     CallbackInfoReturnable<Boolean> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;
        if (!relicbound$isWater(blockGetter, pos)) {
            cir.setReturnValue(false);
            return;
        }
        BlockPos south = pos.south();
        if (!relicbound$isWater(blockGetter, south)) {
            cir.setReturnValue(false);
            return;
        }
        BlockPos east = pos.east();
        if (!relicbound$isWater(blockGetter, east)) {
            cir.setReturnValue(false);
            return;
        }
        cir.setReturnValue(relicbound$isWater(blockGetter, south.east()));
    }

    private static boolean relicbound$isWater(BlockGetter blockGetter, BlockPos pos) {
        return blockGetter.getFluidState(pos).is(FluidTags.WATER);
    }
}
