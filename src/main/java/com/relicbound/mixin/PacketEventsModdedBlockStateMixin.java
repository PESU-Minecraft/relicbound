package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces PacketEvents' AIR fallback for modded block-state ids with a
 * collision-equivalent vanilla proxy. Every lookup overload funnels through
 * this three-argument method, so chunk palettes, block updates and GrimAC's
 * server-world fallback all see the same proxy.
 */
@Pseudo
@Mixin(targets = "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState",
        remap = false)
public class PacketEventsModdedBlockStateMixin {
    @Inject(
            method = "getByGlobalId(Lcom/github/retrooper/packetevents/protocol/player/ClientVersion;IZ)Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;",
            at = @At("RETURN"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void relicbound$proxyModdedBlockState(
            @Coerce Object clientVersion,
            int globalId,
            boolean copy,
            CallbackInfoReturnable<Object> callbackInfo) {
        Object mapped = callbackInfo.getReturnValue();
        Object proxy = GrimModdedBlockProxy.proxyModdedBlockState(
                clientVersion, globalId, mapped, copy);
        if (proxy != mapped) callbackInfo.setReturnValue(proxy);
    }
}
