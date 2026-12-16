package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.util.ProgressionGuard;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks vanilla ground-item pickup while a player is inside a protected
 * server-side session.
 *
 * <p>During {@code /kit edit <kit>} the player's survival inventory is vaulted
 * and replaced with the kit contents. Vanilla {@link ItemEntity#playerTouch}
 * would still let that player hoover nearby drops into the editor inventory,
 * which both mutates the kit layout and lets a player steal another player's
 * dropped items. The same lock covers the item-betting screen (where the
 * cursor/inventory must stay stable), duel/tournament spectating, and active
 * Build Challenge participants (who play in Creative and must not hoover up
 * non-participants' death loot or plot drops).</p>
 *
 * <p>{@code DuelManager.isPickupLocked} is deliberately pure state inspection
 * (no world access), so cancelling at {@code HEAD} is safe for every entity
 * tick and does not affect players outside those sessions.</p>
 */
@Mixin(ItemEntity.class)
public class KitEditItemPickupMixin {

    @Inject(method = "playerTouch(Lnet/minecraft/world/entity/player/Player;)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockLockedPickup(Player player, CallbackInfo callbackInfo) {
        if (player instanceof ServerPlayer serverPlayer
                && ((RelicboundMod.DUELS != null
                        && RelicboundMod.DUELS.isPickupLocked(serverPlayer))
                    || (RelicboundMod.TOURNAMENTS != null
                        && RelicboundMod.TOURNAMENTS.isBuildBlockProtectionActive()
                        && RelicboundMod.TOURNAMENTS.isParticipant(serverPlayer.getUUID()))
                    || ProgressionGuard.isInTestRange(serverPlayer.getUUID()))) {
            callbackInfo.cancel();
        }
    }
}
