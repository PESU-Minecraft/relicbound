package com.relicbound.mixin;

import com.relicbound.compat.GrimGliderCompat;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Mirrors BCLib's modded-elytra movement factor into GrimAC's elytra
 * prediction. Better End's Armored Elytra multiplies the final fall-flying
 * velocity by 0.97, which otherwise looks like a constant prediction offset
 * against Grim's vanilla-elytra model and causes Simulation flags/setbacks.
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.predictionengine.predictions.PredictionEngineElytra",
        remap = false)
public class GrimElytraMovementMixin {
    @Inject(
            method = "getElytraMovement("
                    + "Lac/grim/grimac/player/GrimPlayer;"
                    + "Lac/grim/grimac/utils/math/Vector3dm;"
                    + "Lac/grim/grimac/utils/math/Vector3dm;)"
                    + "Lac/grim/grimac/utils/math/Vector3dm;",
            at = @At("RETURN"),
            require = 0,
            remap = false
    )
    private static void relicbound$applyModdedElytraFactor(
            @Coerce Object player,
            @Coerce Object velocity,
            @Coerce Object look,
            CallbackInfoReturnable<Object> callbackInfo) {
        Object result = callbackInfo.getReturnValue();
        if (result != null) {
            GrimGliderCompat.applyElytraMovementFactor(player, result);
        }
    }
}
