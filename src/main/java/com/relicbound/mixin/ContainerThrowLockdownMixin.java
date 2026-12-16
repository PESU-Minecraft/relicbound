package com.relicbound.mixin;

import com.relicbound.relic.RelicTestRangeManager;
import com.relicbound.util.ProgressionGuard;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks the inventory-screen delete paths for locked server players.
 *
 * <p>Vanilla removes items through {@link AbstractContainerMenu#clicked} in two
 * ways that bypass the player-drop hooks:</p>
 *
 * <ul>
 *   <li>{@link ContainerInput#THROW} — the {@code Q} key over a slot calls
 *       {@code Slot.safeTake}/{@code setCarried} and then drops the stack.</li>
 *   <li>{@code slotId == -999} — clicking outside the window drops the carried
 *       stack (button 0 drops all, button 1 splits one; vanilla accepts both
 *       {@link ContainerInput#PICKUP} and {@link ContainerInput#QUICK_MOVE}).</li>
 * </ul>
 *
 * <p>The injection sits at {@code HEAD} so the inventory is resynced and the
 * click is cancelled <em>before</em> any slot or carried stack is mutated:
 * cancelling later would leave the client and server desynced and could still
 * delete the item.</p>
 */
@Mixin(AbstractContainerMenu.class)
public class ContainerThrowLockdownMixin {

    @Inject(method = "clicked(IILnet/minecraft/world/inventory/ContainerInput;"
            + "Lnet/minecraft/world/entity/player/Player;)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockThrowAndOutsideDrop(int slotId, int button,
                                                    ContainerInput input, Player player,
                                                    CallbackInfo callbackInfo) {
        if (!(player instanceof ServerPlayer serverPlayer)) return;
        AbstractContainerMenu menu = (AbstractContainerMenu) (Object) this;

        // Drops / throws are blocked inside the test range (and action locks).
        // slotId == -999 covers every click outside the menu window: vanilla
        // doClick drops the carried stack there for both PICKUP and QUICK_MOVE.
        if ((input == ContainerInput.THROW || slotId == -999)
                && ProgressionGuard.isDropLocked(serverPlayer)) {
            ProgressionGuard.syncInventory(serverPlayer);
            callbackInfo.cancel();
            return;
        }

        // Test items may never be moved into a chest / external container.
        boolean testItemInvolved = RelicTestRangeManager.isTestItem(menu.getCarried());
        if (slotId >= 0 && slotId < menu.slots.size()) {
            Slot slot = menu.slots.get(slotId);
            if (slot != null) testItemInvolved |= RelicTestRangeManager.isTestItem(slot.getItem());
        }
        if (testItemInvolved && hasExternalContainer(menu, player)) {
            ProgressionGuard.syncInventory(serverPlayer);
            callbackInfo.cancel();
        }
    }

    private static boolean hasExternalContainer(AbstractContainerMenu menu, Player player) {
        if (menu == null || player == null) return false;
        Inventory playerInventory = player.getInventory();
        for (Slot slot : menu.slots) {
            if (slot != null && slot.container != null && slot.container != playerInventory
                    && !(slot.container instanceof Inventory)) {
                return true;
            }
        }
        return false;
    }
}
