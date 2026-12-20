package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Returns the exact precomputed modded collision shape for marked proxy block
 * states instead of GrimAC's approximate vanilla-proxy collision shape.
 *
 * <p>Movement collision gathering calls the six-argument overload; block
 * placement checks use the three-argument overload. Both are covered here.
 * Unmarked/vanilla states and unregistered dynamic shapes fall through to
 * GrimAC's normal collision data.</p>
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.utils.collisions.CollisionData", remap = false)
public class GrimCollisionDataOverrideMixin {
    @Inject(
            method = "getMovementCollisionBox("
                    + "Lac/grim/grimac/player/GrimPlayer;"
                    + "Lcom/github/retrooper/packetevents/protocol/player/ClientVersion;"
                    + "Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;"
                    + "III)"
                    + "Lac/grim/grimac/utils/collisions/datatypes/CollisionBox;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void relicbound$exactModdedCollision(
            @Coerce Object player,
            @Coerce Object clientVersion,
            @Coerce Object state,
            int x,
            int y,
            int z,
            CallbackInfoReturnable<Object> callbackInfo) {
        Object exact = GrimModdedBlockProxy.exactCollisionBox(state, x, y, z);
        if (exact != null) callbackInfo.setReturnValue(exact);
    }

    @Inject(
            method = "getMovementCollisionBox("
                    + "Lac/grim/grimac/player/GrimPlayer;"
                    + "Lcom/github/retrooper/packetevents/protocol/player/ClientVersion;"
                    + "Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;)"
                    + "Lac/grim/grimac/utils/collisions/datatypes/CollisionBox;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void relicbound$exactModdedCollisionLocal(
            @Coerce Object player,
            @Coerce Object clientVersion,
            @Coerce Object state,
            CallbackInfoReturnable<Object> callbackInfo) {
        Object exact = GrimModdedBlockProxy.exactCollisionBox(state, 0, 0, 0);
        if (exact != null) callbackInfo.setReturnValue(exact);
    }
}
