package com.relicbound.mixin;

import com.relicbound.util.BlightScytheSwingGuard;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Client-side swing lock for the thrown Blight Scythe. Registered only in the
 * {@code "client"} section of {@code relicbound.mixins.json}, so a dedicated
 * server never loads {@link Minecraft} or this class.
 *
 * <p>Runs before Better Combat's default-priority {@code MinecraftClientInject}
 * hooks at the same HEAD injection points, blocking both a fresh click
 * ({@code startAttack}) and held-attack input ({@code continueAttack}) while
 * the server-driven vanilla item cooldown is active.</p>
 */
@Mixin(value = Minecraft.class, priority = 900)
public abstract class BlightScytheSwingLockMixin {
    @Shadow
    public LocalPlayer player;

    @Inject(method = "startAttack", at = @At("HEAD"), cancellable = true)
    private void relicbound$blockScytheStartAttack(CallbackInfoReturnable<Boolean> cir) {
        if (BlightScytheSwingGuard.shouldBlockSwing(this.player)) {
            cir.setReturnValue(false);
            cir.cancel();
        }
    }

    @Inject(method = "continueAttack", at = @At("HEAD"), cancellable = true)
    private void relicbound$blockScytheContinueAttack(boolean attacking, CallbackInfo ci) {
        if (BlightScytheSwingGuard.shouldBlockSwing(this.player)) {
            ci.cancel();
        }
    }
}
