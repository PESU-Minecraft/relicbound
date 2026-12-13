package com.relicbound.mixin;

import com.relicbound.util.WaystoneGuard;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Optional Waystones hook. Warp Plates teleport from the block entity's
 * collision callback, which no Fabric event can cancel, so a pseudo-mixin is
 * used instead. The target class is absent when Waystones is not installed;
 * {@code require = 0} also keeps the mod bootable across Waystones updates.
 */
@Pseudo
@Mixin(targets = "net.blay09.mods.waystones.block.entity.WarpPlateBlockEntity")
public class WaystonesWarpPlateMixin {
    @Inject(method = "onEntityCollision", at = @At("HEAD"), require = 0, cancellable = true)
    private void relicbound$blockWarpPlate(Entity entity, CallbackInfo ci) {
        if (WaystoneGuard.shouldCancelWarp(entity)) ci.cancel();
    }
}
