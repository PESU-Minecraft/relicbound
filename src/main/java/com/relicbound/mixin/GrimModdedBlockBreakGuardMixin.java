package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;
import com.relicbound.compat.ModdedBlockBreakDiagnostics;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips GrimAC's block-break check listeners for modded target blocks.
 * PacketEvents cannot represent modded hardness/tool requirements, so letting
 * these checks run against a vanilla proxy would false-flag or cancel valid
 * breaks; movement and placement checks still run normally.
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.manager.CheckManager", remap = false)
public class GrimModdedBlockBreakGuardMixin {
    @Inject(
            method = "onBlockBreak(Lac/grim/grimac/utils/anticheat/update/BlockBreak;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void relicbound$skipModdedBlockBreak(
            @Coerce Object blockBreak,
            CallbackInfo callbackInfo) {
        boolean modded = GrimModdedBlockProxy.isModdedBlockBreak(blockBreak);
        ModdedBlockBreakDiagnostics.logGrimBreak(blockBreak, modded, modded);
        if (modded) {
            GrimModdedBlockProxy.markModdedBlockBreak(blockBreak);
            callbackInfo.cancel();
        }
    }

    @Inject(
            method = "onPostFlyingBlockBreak(Lac/grim/grimac/utils/anticheat/update/BlockBreak;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void relicbound$skipModdedPostFlyingBlockBreak(
            @Coerce Object blockBreak,
            CallbackInfo callbackInfo) {
        if (GrimModdedBlockProxy.consumeModdedBlockBreak(blockBreak)
                || GrimModdedBlockProxy.isModdedBlockBreak(blockBreak)) {
            callbackInfo.cancel();
        }
    }
}
