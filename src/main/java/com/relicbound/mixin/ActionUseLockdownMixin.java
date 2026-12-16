package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.util.ProgressionGuard;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Rejects item and block use while a server player is action-locked.
 *
 * <p>This is the server-authoritative backstop for splash potions, ender
 * pearls, food and any other right-click item: even if the client predicts a
 * slot decrement, {@link ServerPlayerGameMode} refuses before the stack is
 * consumed and immediately resyncs the whole inventory back to the client.
 * Relics with a weapon-action wind-up (Soul Piercer) also lock item/block use
 * for the wind-up window so right-clicking food, shields, pearls or blocks
 * cannot slip through mid-cast.</p>
 */
@Mixin(ServerPlayerGameMode.class)
public class ActionUseLockdownMixin {

    @Inject(method = "useItem(Lnet/minecraft/server/level/ServerPlayer;"
            + "Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/world/InteractionHand;)"
            + "Lnet/minecraft/world/InteractionResult;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockUseItem(ServerPlayer player, Level level, ItemStack stack,
                                         InteractionHand hand,
                                         CallbackInfoReturnable<InteractionResult> callbackInfo) {
        if (isUseLocked(player)) {
            ProgressionGuard.syncInventory(player);
            callbackInfo.setReturnValue(InteractionResult.FAIL);
        }
    }

    @Inject(method = "useItemOn(Lnet/minecraft/server/level/ServerPlayer;"
            + "Lnet/minecraft/world/level/Level;"
            + "Lnet/minecraft/world/item/ItemStack;"
            + "Lnet/minecraft/world/InteractionHand;"
            + "Lnet/minecraft/world/phys/BlockHitResult;)"
            + "Lnet/minecraft/world/InteractionResult;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockUseItemOn(ServerPlayer player, Level level, ItemStack stack,
                                           InteractionHand hand, BlockHitResult hit,
                                           CallbackInfoReturnable<InteractionResult> callbackInfo) {
        if (isUseLocked(player)) {
            ProgressionGuard.syncInventory(player);
            callbackInfo.setReturnValue(InteractionResult.FAIL);
        }
    }

    private static boolean isUseLocked(ServerPlayer player) {
        return ProgressionGuard.isActionLocked(player)
                || (RelicboundMod.RELICS != null
                    && RelicboundMod.RELICS.isWeaponActionLocked(player));
    }
}
