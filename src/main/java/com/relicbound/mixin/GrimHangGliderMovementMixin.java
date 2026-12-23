package com.relicbound.mixin;

import com.relicbound.compat.GrimGliderCompat;

import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Lets Hang Glider movement through GrimAC without disabling unrelated
 * combat checks. While the player is actually gliding, the existing
 * "exempt elytra + gliding" branch in Grim's movement runner accepts the
 * hand-computed glider motion as a known movement mode. All other ticks keep
 * normal Grim prediction and setbacks.
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.predictionengine.MovementCheckRunner", remap = false)
public class GrimHangGliderMovementMixin {
    @Redirect(
            method = "check(Lac/grim/grimac/utils/anticheat/update/PositionUpdate;)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lac/grim/grimac/player/GrimPlayer;isExemptElytra()Z"
            ),
            require = 0,
            remap = false
    )
    private boolean relicbound$hangGliderExemptElytra(@Coerce Object grimPlayer) {
        return GrimGliderCompat.isExemptElytraOrHangGliding(grimPlayer);
    }

    @Redirect(
            method = "check(Lac/grim/grimac/utils/anticheat/update/PositionUpdate;)V",
            at = @At(
                    value = "FIELD",
                    target = "Lac/grim/grimac/player/GrimPlayer;isGliding:Z",
                    opcode = Opcodes.GETFIELD,
                    ordinal = 1
            ),
            require = 0,
            remap = false
    )
    private boolean relicbound$hangGliderIsGliding(@Coerce Object grimPlayer) {
        return GrimGliderCompat.isGlidingOrHangGliding(grimPlayer);
    }
}
