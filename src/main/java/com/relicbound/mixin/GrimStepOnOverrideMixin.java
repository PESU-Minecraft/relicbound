package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies modded {@code Block.stepOn} horizontal damping to GrimAC's movement
 * prediction.
 *
 * <p>Vanilla runs {@code Block.stepOn} at the start of
 * {@code Entity.applyEffectsFromBlocks}, after travel and before inside-block
 * effects. Modded blocks such as Biomes O' Plenty flesh multiply the entity's
 * horizontal delta by 0.95 every tick while stood on; without matching that
 * velocity step Grim's prediction drifts and flags/sets back players walking
 * on flesh terrain.</p>
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.utils.nmsutil.Collisions", remap = false)
public class GrimStepOnOverrideMixin {
    @Inject(
            method = "applyEffectsFromBlocks(Lac/grim/grimac/player/GrimPlayer;)V",
            at = @At("HEAD"),
            require = 0,
            remap = false
    )
    private static void relicbound$applyModdedStepOnEffect(
            @Coerce Object player,
            CallbackInfo callbackInfo) {
        GrimModdedBlockProxy.applyModdedStepOnEffect(player);
    }
}
