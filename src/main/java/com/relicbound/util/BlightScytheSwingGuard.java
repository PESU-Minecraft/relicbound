package com.relicbound.util;

import com.relicbound.relic.RelicboundItems;

import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/**
 * Pure, mixin-safe guard for the thrown Blight Scythe swing lock.
 *
 * <p>The real {@code relicbound:blight_scythe} item is never removed from the
 * inventory (so crash/disconnect relic safety is preserved). Instead the
 * server applies a short vanilla {@code ItemCooldowns} lock while the
 * boomerang is in flight; the client blocks swing input while that lock is
 * active on the held scythe.</p>
 */
public final class BlightScytheSwingGuard {
    private BlightScytheSwingGuard() {
    }

    /** Pure decision predicate for unit tests. */
    static boolean shouldBlockSwing(boolean holdingScythe, boolean onVanillaCooldown) {
        return holdingScythe && onVanillaCooldown;
    }

    /**
     * True when the player is holding the Blight Scythe while its flight-lock
     * cooldown is active. Null-safe for transient client/logout ticks.
     */
    public static boolean shouldBlockSwing(Player player) {
        if (player == null) return false;
        ItemStack mainHand = player.getMainHandItem();
        if (mainHand == null || mainHand.isEmpty()) return false;
        if (RelicboundItems.BLIGHT_SCYTHE == null
                || !mainHand.is(RelicboundItems.BLIGHT_SCYTHE)) {
            return false;
        }
        return shouldBlockSwing(true, player.getCooldowns().isOnCooldown(mainHand));
    }
}
