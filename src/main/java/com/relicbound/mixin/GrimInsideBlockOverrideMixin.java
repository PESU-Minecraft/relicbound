package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Applies exact modded entityInside movement effects to GrimAC's prediction.
 *
 * <p>PacketEvents vanilla proxies cannot carry arbitrary modded
 * {@code Block.entityInside} behaviour. For cobweb-style
 * {@code makeStuckInBlock} blocks (for example Biomes O' Plenty hanging
 * cobweb) the exact per-tick x/y/z stuck-speed multiplier is swapped into
 * Grim's stuck-speed field. For {@code setDeltaMovement(delta.multiply(...))}
 * blocks (high grass, stringy cobweb, webbing) the proxy is non-air so Grim
 * visits it, and this hook multiplies Grim's post-move velocity vector by the
 * exact factor, matching vanilla's block-effects pass after movement.</p>
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.utils.nmsutil.Collisions", remap = false)
public class GrimInsideBlockOverrideMixin {
    @Inject(
            method = "onInsideBlock("
                    + "Lac/grim/grimac/player/GrimPlayer;"
                    + "Lac/grim/grimac/utils/math/Vector3dm;"
                    + "Z"
                    + "Lcom/github/retrooper/packetevents/protocol/world/states/type/StateType;"
                    + "Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;"
                    + "IIIZ)V",
            at = @At("RETURN"),
            require = 0,
            remap = false
    )
    private static void relicbound$overrideModdedInsideEffect(
            @Coerce Object player,
            @Coerce Object velocity,
            boolean inside,
            @Coerce Object stateType,
            @Coerce Object wrappedState,
            int x,
            int y,
            int z,
            boolean collided,
            CallbackInfo callbackInfo) {
        GrimModdedBlockProxy.InsideEffect effect =
                GrimModdedBlockProxy.insideEffectForProxy(wrappedState);
        if (effect == null) return;
        if (effect.stuck()) {
            GrimModdedBlockProxy.applyCustomStuckSpeed(player, effect.speed());
        } else {
            GrimModdedBlockProxy.multiplyVelocity(velocity, effect.speed());
        }
    }
}
