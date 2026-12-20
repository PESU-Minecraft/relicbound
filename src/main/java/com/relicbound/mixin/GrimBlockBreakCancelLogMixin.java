package com.relicbound.mixin;

import com.relicbound.compat.ModdedBlockBreakDiagnostics;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Temporary diagnostic probe for the modded-block survival break path.
 * Logs the exact GrimAC check (caller class) that cancels a digging action.
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.utils.anticheat.update.BlockBreak", remap = false)
public class GrimBlockBreakCancelLogMixin {
    @Inject(method = "cancel()V", at = @At("HEAD"), require = 0, remap = false)
    private void relicbound$logBreakCancellation(CallbackInfo callbackInfo) {
        ModdedBlockBreakDiagnostics.logGrimCancel(this);
    }
}
