package com.relicbound.mixin;

import com.relicbound.compat.GrimModdedItemProxy;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Replaces modded native {@code ItemStack}s with vanilla-equivalent proxies
 * right before GrimAC encodes them for PacketEvents.
 *
 * <p>{@code Fabric261ConversionUtil.fromFabricItemStack} uses the vanilla
 * stream codec + PacketEvents decoder, which throws on every modded registry id
 * and falls back to {@code ItemStack.EMPTY}. The guard is a pure argument
 * substitution at HEAD; the real player inventory is never touched. Optional
 * and fail-soft: {@code require = 0} keeps boot safe if GrimAC changes the
 * method layout.</p>
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.platform.fabric.mc261.Fabric261ConversionUtil",
        remap = false)
public class GrimFabricConversionProxyMixin {
    @ModifyVariable(
            method = "fromFabricItemStack(Ljava/lang/Object;)Lcom/github/retrooper/packetevents/protocol/item/ItemStack;",
            at = @At("HEAD"),
            argsOnly = true,
            require = 0,
            remap = false
    )
    private Object relicbound$proxyModdedItemStack(Object stackObj) {
        return GrimModdedItemProxy.proxyForGrim(stackObj);
    }
}
