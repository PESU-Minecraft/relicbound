package com.relicbound.mixin;

import com.relicbound.util.ProgressionGuard;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Blocks the base {@link Player#drop(ItemStack, boolean)} path for locked
 * server players.
 *
 * <p>Some GUIs (and drag-outside-inventory handling) invoke the two-argument
 * player drop directly rather than {@code ServerPlayer.drop(boolean)}. Both
 * paths must reject the drop while the action lock is active.</p>
 */
@Mixin(Player.class)
public class PlayerDropLockdownMixin {

    @Inject(method = "drop(Lnet/minecraft/world/item/ItemStack;Z)"
            + "Lnet/minecraft/world/entity/item/ItemEntity;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockPlayerDrop(ItemStack stack, boolean dropAround,
                                            CallbackInfoReturnable<ItemEntity> callbackInfo) {
        if ((Object) this instanceof ServerPlayer serverPlayer
                && ProgressionGuard.isActionLocked(serverPlayer)) {
            ProgressionGuard.syncInventory(serverPlayer);
            callbackInfo.setReturnValue(null);
        }
    }
}
