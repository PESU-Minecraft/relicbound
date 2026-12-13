package com.relicbound.mixin;

import com.relicbound.util.ProgressionGuard;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stat;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Collection;
import java.util.List;

/**
 * Server-side lockdown for vanilla {@link ServerPlayer} progression and drop
 * paths.
 *
 * <p>Recipes and statistics are suppressed for every vault-backed session.
 * Drops are cancelled only while the action lock is active (kit editor,
 * betting, spectating, duel countdown/endgame), and the full inventory is
 * resynchronised immediately so a client-side predicted Q-drop can never make
 * an item vanish from the visible inventory.</p>
 */
@Mixin(ServerPlayer.class)
public abstract class ServerPlayerLockdownMixin {

    @Inject(method = "awardRecipes(Ljava/util/Collection;)I",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$suppressRecipes(Collection<RecipeHolder<?>> recipes,
                                            CallbackInfoReturnable<Integer> callbackInfo) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (ProgressionGuard.shouldSuppressProgression(self)) {
            callbackInfo.setReturnValue(0);
        }
    }

    @Inject(method = "awardRecipesByKey(Ljava/util/List;)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$suppressRecipesByKey(List<ResourceKey<Recipe<?>>> keys,
                                                 CallbackInfo callbackInfo) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (ProgressionGuard.shouldSuppressProgression(self)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "awardStat(Lnet/minecraft/stats/Stat;I)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$suppressStat(Stat<?> stat, int amount, CallbackInfo callbackInfo) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (ProgressionGuard.shouldSuppressProgression(self)) {
            callbackInfo.cancel();
        }
    }

    @Inject(method = "drop(Z)V", at = @At("HEAD"), cancellable = true)
    private void relicbound$blockDropAll(boolean dropAll, CallbackInfo callbackInfo) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (ProgressionGuard.isActionLocked(self)) {
            ProgressionGuard.syncInventory(self);
            callbackInfo.cancel();
        }
    }

    @Inject(method = "drop(Lnet/minecraft/world/item/ItemStack;ZZ)"
            + "Lnet/minecraft/world/entity/item/ItemEntity;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$blockDropStack(ItemStack stack, boolean dropAround, boolean traceItem,
                                           CallbackInfoReturnable<ItemEntity> callbackInfo) {
        ServerPlayer self = (ServerPlayer) (Object) this;
        if (ProgressionGuard.isActionLocked(self)) {
            ProgressionGuard.syncInventory(self);
            callbackInfo.setReturnValue(null);
        }
    }
}
