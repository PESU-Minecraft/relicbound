package com.relicbound.mixin;

import com.relicbound.util.ProgressionGuard;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Suppresses vanilla advancement grants while a player is in a vault-backed
 * session (kit editor, duel, betting screen, spectating, tournament, parkour
 * dimension, or an inventory swap).
 *
 * <p>Without this, restoring a pre-duel diamond/netherite inventory would pop
 * {@code Cover Me with Diamonds} (and similar inventory-change triggers) every
 * single time a player leaves an editor, which is both noisy and a free
 * progression bypass.</p>
 */
@Mixin(PlayerAdvancements.class)
public class ProgressionSuppressionMixin {

    @Shadow
    private ServerPlayer player;

    @Inject(method = "award(Lnet/minecraft/advancements/AdvancementHolder;Ljava/lang/String;)Z",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$suppressAdvancement(AdvancementHolder holder, String criterion,
                                                CallbackInfoReturnable<Boolean> callbackInfo) {
        if (ProgressionGuard.shouldSuppressProgression(this.player)) {
            callbackInfo.setReturnValue(false);
        }
    }
}
