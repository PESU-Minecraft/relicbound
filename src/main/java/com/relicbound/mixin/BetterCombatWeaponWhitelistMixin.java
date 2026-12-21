package com.relicbound.mixin;

import com.relicbound.compat.BetterCombatWeaponWhitelist;

import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Relicbound-only Better Combat whitelist.
 *
 * <p>Better Combat treats an item with {@code null} weapon attributes as a
 * normal vanilla item: its attack interactor returns false and vanilla
 * handles the swing/animation/hitbox. Both the lookup and the registration
 * hook are filtered so vanilla axes/other modded fallback weapons cannot be
 * animated even through Better Combat's compatibility fallback.</p>
 */
@Pseudo
@Mixin(targets = "net.bettercombat.logic.WeaponRegistry", remap = false)
public class BetterCombatWeaponWhitelistMixin {
    @Inject(
            method = "getAttributes(Lnet/minecraft/world/item/ItemStack;)"
                    + "Lnet/bettercombat/api/WeaponAttributes;",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void relicbound$filterNonRelicWeaponLookup(
            ItemStack stack,
            CallbackInfoReturnable<Object> callbackInfo) {
        if (BetterCombatWeaponWhitelist.shouldFilterItem(stack)) {
            callbackInfo.setReturnValue(null);
        }
    }

    @Inject(
            method = "resolveAndRegisterAttributes("
                    + "Lnet/minecraft/resources/Identifier;"
                    + "Lnet/bettercombat/api/AttributesContainer;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void relicbound$filterNonRelicWeaponRegistration(
            Identifier id,
            @Coerce Object attributesContainer,
            CallbackInfo callbackInfo) {
        if (BetterCombatWeaponWhitelist.shouldFilterIdentifier(id)) {
            callbackInfo.cancel();
        }
    }
}
