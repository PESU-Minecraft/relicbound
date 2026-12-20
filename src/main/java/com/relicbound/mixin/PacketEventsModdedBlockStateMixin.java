package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedBlockProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Replaces PacketEvents' block-state lookup for modded global state ids with
 * a marked proxy state. The injection is at HEAD so modded ids are handled
 * before PacketEvents' vanilla-only id table is consulted (which also avoids
 * its off-by-one crash on the last valid table index). Every lookup overload
 * funnels through this three-argument method.
 *
 * <p>The unique boolean field is merged into {@code WrappedBlockState}; the
 * break guard reads it through {@link GrimModdedBlockProxy} to recognize
 * modded targets without calling into a server chunk from the Netty thread.</p>
 */
@Pseudo
@Mixin(targets = "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState",
        remap = false)
public class PacketEventsModdedBlockStateMixin {
    @Unique
    private boolean relicbound$moddedProxy;

    @Unique
    private int relicbound$sourceGlobalId;

    @Inject(
            method = "getByGlobalId(Lcom/github/retrooper/packetevents/protocol/player/ClientVersion;IZ)Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void relicbound$proxyModdedBlockState(
            @Coerce Object clientVersion,
            int globalId,
            boolean copy,
            CallbackInfoReturnable<Object> callbackInfo) {
        Object proxy = GrimModdedBlockProxy.proxyModdedBlockState(
                clientVersion, globalId, null, copy);
        if (proxy != null) callbackInfo.setReturnValue(proxy);
    }

    /**
     * Keeps the original modded global state id visible to PacketEvents and
     * GrimAC. Chunk section updates write a looked-up state's id back into the
     * palette; exposing the vanilla proxy id there permanently degrades a
     * freshly placed/replaced modded block into an unmarked vanilla state.
     */
    @Inject(
            method = "getGlobalId()I",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private void relicbound$returnSourceGlobalId(
            CallbackInfoReturnable<Integer> callbackInfo) {
        if (this.relicbound$sourceGlobalId != 0) {
            callbackInfo.setReturnValue(this.relicbound$sourceGlobalId);
        }
    }

    /**
     * WrappedBlockState.clone() constructs a fresh object and loses the
     * mixin-added marker/source-id fields. Preserve them when Grim clones a
     * proxy state (for example during piston handling).
     */
    @Inject(
            method = "clone()Lcom/github/retrooper/packetevents/protocol/world/states/WrappedBlockState;",
            at = @At("RETURN"),
            require = 0,
            remap = false
    )
    private void relicbound$copyProxyIdentity(
            CallbackInfoReturnable<Object> callbackInfo) {
        Object clone = callbackInfo.getReturnValue();
        if (clone != null && clone != this && this.relicbound$moddedProxy) {
            GrimModdedBlockProxy.copyProxyIdentity(this, clone);
        }
    }
}
