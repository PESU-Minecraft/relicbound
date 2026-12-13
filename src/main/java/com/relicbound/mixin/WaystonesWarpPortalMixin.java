package com.relicbound.mixin;

import com.relicbound.util.WaystoneGuard;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.InsideBlockEffectApplier;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Optional hook for the auto-teleporting Warp Portal block. */
@Pseudo
@Mixin(targets = "net.blay09.mods.waystones.block.WarpPortalBlock")
public class WaystonesWarpPortalMixin {
    @Inject(method = "entityInside", at = @At("HEAD"), require = 0, cancellable = true)
    private void relicbound$blockWarpPortal(BlockState state, Level level, BlockPos pos,
                                               Entity entity, InsideBlockEffectApplier applier,
                                               boolean bl, CallbackInfo ci) {
        if (WaystoneGuard.shouldCancelWarp(entity)) ci.cancel();
    }
}
