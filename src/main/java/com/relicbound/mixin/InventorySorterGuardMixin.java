package com.relicbound.mixin;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.AbstractContainerMenu;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Blocks Inventory Sorter's server-side sort while Relicbound owns the open
 * menu.
 *
 * <p>{@code DuelGuis$DuelMenu} (duel requests, betting, kit previews and all
 * read-only duel screens) and {@code RelicTestRangeManager$TestRangeMenu}
 * contain action icons in a backing {@code SimpleContainer}. Inventory Sorter
 * treats any {@code ChestMenu} container as sortable, which would shuffle or
 * destroy those icons and desync the GUI. The client can still send its sort
 * packet; this {@code @Pseudo} hook cancels the server-side
 * {@code ServerInventorySorter.sort(ServerPlayer, SortTarget, SortSettings)}
 * entry point (the 3-arg overload delegates to it) before any slots move and
 * tells the player why in the action bar.</p>
 *
 * <p>The two menu classes are private/package-private nested classes, so they
 * are matched by their fully qualified class name rather than a compile-time
 * reference.</p>
 */
@Pseudo
@Mixin(targets = "net.kyrptonaught.inventorysorter.inventory.ServerInventorySorter")
public class InventorySorterGuardMixin {
    private static final Set<String> RESTRICTED_MENUS = Set.of(
            "com.relicbound.duel.DuelGuis$DuelMenu",
            "com.relicbound.relic.RelicTestRangeManager$TestRangeMenu"
    );

    @Inject(
            method = "sort(Lnet/minecraft/server/level/ServerPlayer;"
                    + "Lnet/kyrptonaught/inventorysorter/SortTarget;"
                    + "Lnet/kyrptonaught/inventorysorter/network/SortSettings;)Z",
            at = @At("HEAD"),
            cancellable = true,
            require = 0
    )
    private static void relicbound$blockSortInProtectedMenu(
            ServerPlayer player,
            @Coerce Object target,
            @Coerce Object settings,
            CallbackInfoReturnable<Boolean> callbackInfo) {
        if (player == null) return;
        AbstractContainerMenu menu = player.containerMenu;
        if (menu == null) return;
        if (!RESTRICTED_MENUS.contains(menu.getClass().getName())) return;
        player.sendOverlayMessage(Component.literal(
                        "Inventory sorting is disabled in this menu.")
                .withStyle(ChatFormatting.RED));
        callbackInfo.setReturnValue(false);
    }
}
