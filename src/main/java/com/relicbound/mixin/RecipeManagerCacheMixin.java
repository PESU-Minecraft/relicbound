package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.perf.RecipeLookupCache;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeInput;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;

/**
 * Bounded per-type caches for {@link RecipeManager#getRecipeFor}.
 *
 * <p>Verified against MC 26.2 bytecode: {@code RecipeManager} has three
 * {@code getRecipeFor} overloads:</p>
 * <ul>
 *   <li>3-arg {@code (RecipeType, RecipeInput, Level)} — shared leaf that
 *       streams {@code RecipeMap.getRecipesFor(...).findFirst()}</li>
 *   <li>4-arg {@code (RecipeType, RecipeInput, Level, ResourceKey)} — resolves
 *       the hinted recipe key to a holder and delegates to the holder overload</li>
 *   <li>4-arg {@code (RecipeType, RecipeInput, Level, RecipeHolder)} — returns
 *       the hint immediately when it matches, otherwise delegates to the 3-arg
 *       leaf</li>
 * </ul>
 *
 * <p>Only the 3-arg leaf is hooked, so vanilla's O(1) last-recipe/hint check
 * (lit furnaces, smokers, blast furnaces, campfires and the crafting menu)
 * still runs first and hint-misses fall straight through to this cached leaf.
 * Only simple, componentless single-item inputs and crafting grids up to 3x3
 * are cached. Special recipes are never stored as positive hits; misses are
 * negative-cached with {@link RecipeLookupCache#MISS}. A thread-local guard
 * prevents the cache-miss computation from recursively re-entering the
 * injector.</p>
 */
@Mixin(RecipeManager.class)
public class RecipeManagerCacheMixin {
    private static final ThreadLocal<Boolean> RELICBOUND_COMPUTING = new ThreadLocal<>();

    @Inject(method = "apply(Lnet/minecraft/world/item/crafting/RecipeMap;Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/util/profiling/ProfilerFiller;)V",
            at = @At("TAIL"))
    private void relicbound$clearCacheAfterApply(RecipeMap recipes, ResourceManager resourceManager,
                                                 ProfilerFiller profiler, CallbackInfo ci) {
        RecipeLookupCache.clearAll();
    }

    @Inject(method = "finalizeRecipeLoading(Lnet/minecraft/world/flag/FeatureFlagSet;)V",
            at = @At("TAIL"))
    private void relicbound$clearCacheAfterFinalize(FeatureFlagSet enabledFeatures, CallbackInfo ci) {
        RecipeLookupCache.clearAll();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    @Inject(method = "getRecipeFor(Lnet/minecraft/world/item/crafting/RecipeType;Lnet/minecraft/world/item/crafting/RecipeInput;Lnet/minecraft/world/level/Level;)Ljava/util/Optional;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$cachedGetRecipeFor(RecipeType type, RecipeInput input, Level level,
                                               CallbackInfoReturnable<Optional<RecipeHolder<?>>> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.enableRecipeLookupCache) return;
        if (!(level instanceof ServerLevel serverLevel)) return;
        MinecraftServer server = serverLevel.getServer();
        if (server == null || !server.isSameThread()) return;
        if (Boolean.TRUE.equals(RELICBOUND_COMPUTING.get())) return;
        if (type == null || input == null) return;

        if (input instanceof SingleRecipeInput single) {
            ItemStack stack = single.item();
            if (stack == null || stack.isEmpty() || !relicbound$hasDefaultComponents(stack)) return;
            Item item = stack.getItem();

            Object cached = RecipeLookupCache.getSingle(type, item);
            if (cached != null) {
                cir.setReturnValue(cached == RecipeLookupCache.MISS
                        ? Optional.empty()
                        : Optional.of((RecipeHolder<?>) cached));
                return;
            }

            Optional<RecipeHolder<?>> result = relicbound$compute(type, input, level);
            if (result.isEmpty()) {
                RecipeLookupCache.putSingle(type, item, RecipeLookupCache.MISS);
            } else {
                RecipeHolder<?> holder = result.get();
                if (holder != null && holder.value() != null && !holder.value().isSpecial()) {
                    RecipeLookupCache.putSingle(type, item, holder);
                }
            }
            cir.setReturnValue(result);
            return;
        }

        if (input instanceof CraftingInput crafting) {
            int size = crafting.size();
            if (size > 9) return;
            int width = crafting.width();
            int height = crafting.height();
            Object[] items = new Object[size];
            for (int i = 0; i < size; i++) {
                ItemStack stack = crafting.getItem(i);
                if (stack == null || stack.isEmpty()) {
                    items[i] = null;
                    continue;
                }
                if (!relicbound$hasDefaultComponents(stack)) return;
                items[i] = stack.getItem();
            }

            Object cached = RecipeLookupCache.getCrafting(type, width, height, items);
            if (cached != null) {
                cir.setReturnValue(cached == RecipeLookupCache.MISS
                        ? Optional.empty()
                        : Optional.of((RecipeHolder<?>) cached));
                return;
            }

            Optional<RecipeHolder<?>> result = relicbound$compute(type, input, level);
            if (result.isEmpty()) {
                RecipeLookupCache.putCrafting(type, width, height, items,
                        RecipeLookupCache.MISS);
            } else {
                RecipeHolder<?> holder = result.get();
                if (holder != null && holder.value() != null && !holder.value().isSpecial()) {
                    RecipeLookupCache.putCrafting(type, width, height, items, holder);
                }
            }
            cir.setReturnValue(result);
        }
    }

    /**
     * MC 26.2 does not expose {@code ItemStack#isComponentsPatchEmpty()}; the
     * equivalent allocation-light check is an empty component patch. Default
     * stacks return {@code DataComponentPatch.EMPTY} without allocating a
     * wrapper (verified in PatchedDataComponentMap#asPatch).
     */
    private static boolean relicbound$hasDefaultComponents(ItemStack stack) {
        return stack != null && stack.getComponentsPatch().isEmpty();
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private Optional<RecipeHolder<?>> relicbound$compute(RecipeType type, RecipeInput input,
                                                         Level level) {
        Boolean previous = RELICBOUND_COMPUTING.get();
        RELICBOUND_COMPUTING.set(Boolean.TRUE);
        try {
            RecipeManager self = (RecipeManager) (Object) this;
            return self.getRecipeFor(type, input, level);
        } finally {
            if (previous == null) {
                RELICBOUND_COMPUTING.remove();
            } else {
                RELICBOUND_COMPUTING.set(previous);
            }
        }
    }
}
