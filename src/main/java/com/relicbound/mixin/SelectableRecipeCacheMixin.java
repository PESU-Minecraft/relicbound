package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.perf.RecipeLookupCache;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.SelectableRecipe;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Map;

/**
 * Per-instance cache for the stonecutter's {@code selectByInput(ItemStack)}
 * filter pass.
 *
 * <p>MC 26.2 constructs a fresh {@code SelectableRecipe.SingleInputSet} during
 * {@code RecipeManager.finalizeRecipeLoading}; the cache map lives on that
 * instance (a bounded LRU capped at
 * {@link RecipeLookupCache#STONECUTTER_CACHE_MAX}) so it is garbage-collected
 * on recipe reload together with the obsolete set. Only plain items without a
 * component patch are cached because
 * {@code SingleInputSet.selectByInput} filters by {@code Ingredient.test},
 * which for default stacks depends only on the item.</p>
 */
@Mixin(SelectableRecipe.SingleInputSet.class)
public class SelectableRecipeCacheMixin {
    @Unique
    private Map<Object, Object> relicbound$selectCache;

    @SuppressWarnings("unchecked")
    @Inject(method = "selectByInput", at = @At("HEAD"), cancellable = true)
    private void relicbound$useCachedSelection(ItemStack stack,
                                               CallbackInfoReturnable<SelectableRecipe.SingleInputSet<?>> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.enableRecipeLookupCache) return;
        if (!relicbound$isCacheableInput(stack)) return;

        Map<Object, Object> cache = this.relicbound$selectCache;
        if (cache == null) return;
        Object hit;
        synchronized (cache) {
            hit = cache.get(stack.getItem());
        }
        if (hit instanceof SelectableRecipe.SingleInputSet<?> cached) {
            cir.setReturnValue((SelectableRecipe.SingleInputSet) cached);
        }
    }

    @Inject(method = "selectByInput", at = @At("RETURN"))
    private void relicbound$storeCachedSelection(ItemStack stack,
                                                 CallbackInfoReturnable<SelectableRecipe.SingleInputSet<?>> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.enableRecipeLookupCache) return;
        if (!relicbound$isCacheableInput(stack)) return;

        SelectableRecipe.SingleInputSet<?> result = cir.getReturnValue();
        if (result == null) return;

        Map<Object, Object> cache = this.relicbound$selectCache;
        if (cache == null) {
            cache = RecipeLookupCache.newStonecutterCache();
            this.relicbound$selectCache = cache;
        }
        synchronized (cache) {
            cache.put(stack.getItem(), result);
        }
    }

    private static boolean relicbound$isCacheableInput(ItemStack stack) {
        return stack != null && !stack.isEmpty() && stack.getComponentsPatch().isEmpty();
    }
}
