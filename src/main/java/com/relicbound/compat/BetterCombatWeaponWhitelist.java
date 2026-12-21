package com.relicbound.compat;

import com.relicbound.RelicboundMod;

import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

/**
 * Whitelist policy for Better Combat weapon attributes.
 *
 * <p>The server and client both read {@code betterCombatOnlyRelicWeapons}
 * (default true). When enabled, only {@code relicbound:*} items resolve Better
 * Combat weapon attributes; every other held item returns {@code null} so
 * Better Combat's client handler falls through to the vanilla attack,
 * animation, cooldown and hitbox path. Relicbound's eleven weapon attribute
 * files are untouched and keep their custom animations/arcs.</p>
 */
public final class BetterCombatWeaponWhitelist {
    private BetterCombatWeaponWhitelist() {
    }

    /** True unless an operator explicitly opted back into all-weapon Better Combat. */
    public static boolean onlyRelicWeaponsEnabled() {
        try {
            return RelicboundMod.CONFIG == null || RelicboundMod.CONFIG.betterCombatOnlyRelicWeapons;
        } catch (Throwable ignored) {
            return true;
        }
    }

    public static boolean isRelicboundNamespace(Identifier id) {
        return id != null && RelicboundMod.MOD_ID.equals(id.getNamespace());
    }

    /** Pure policy helper: should this item stack be hidden from Better Combat? */
    public static boolean shouldFilterItem(ItemStack stack, boolean onlyRelicWeapons) {
        if (!onlyRelicWeapons || stack == null || stack.isEmpty()) return false;
        return !isRelicboundNamespace(BuiltInRegistries.ITEM.getKey(stack.getItem()));
    }

    /** Pure policy helper: should this item id's attributes not be registered/synced? */
    public static boolean shouldFilterIdentifier(Identifier id, boolean onlyRelicWeapons) {
        return onlyRelicWeapons && !isRelicboundNamespace(id);
    }

    public static boolean shouldFilterItem(ItemStack stack) {
        return shouldFilterItem(stack, onlyRelicWeaponsEnabled());
    }

    public static boolean shouldFilterIdentifier(Identifier id) {
        return shouldFilterIdentifier(id, onlyRelicWeaponsEnabled());
    }
}
