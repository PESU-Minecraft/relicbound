package com.relicbound.perf;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Bounded LRU caches for the server-side recipe lookup fast path.
 *
 * <p>The caches are intentionally keyed by plain {@link Object}s so this class
 * can be unit-tested without bootstrapping Minecraft registries. The mixins
 * pass the exact vanilla lookup components:</p>
 *
 * <ul>
 *   <li>single-input recipes: {@code (RecipeType, Item)}</li>
 *   <li>crafting grids (up to 3x3): {@code (RecipeType, width, height, Item[])}
 *       with empty slots normalized to {@code null}</li>
 *   <li>stonecutter selectable recipes: one bounded map per
 *       {@code SelectableRecipe.SingleInputSet} instance, keyed by {@code Item}
 *       and collected weakly once the recipe reload replaces the instance</li>
 * </ul>
 *
 * <p>A negative hit is stored as {@link #MISS} so repeated misses do not walk
 * the full recipe stream. Callers must not store hits for special recipes.
 * All mutating/reading operations are synchronized on a private lock because
 * the cache is shared by client/server logical sides in the same JVM; real
 * gameplay traffic still only reaches it from the server thread.</p>
 */
public final class RecipeLookupCache {
    /** Sentinel stored for cached negative lookups (no matching recipe). */
    public static final Object MISS = new Object();

    public static final int SINGLE_INPUT_CACHE_MAX = 4096;
    public static final int CRAFTING_CACHE_MAX = 1024;
    public static final int STONECUTTER_CACHE_MAX = 512;

    private static final Object LOCK = new Object();

    private static final Map<SingleKey, Object> SINGLE_INPUT_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<SingleKey, Object> eldest) {
                    return size() > SINGLE_INPUT_CACHE_MAX;
                }
            };

    private static final Map<CraftingKey, Object> CRAFTING_CACHE =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<CraftingKey, Object> eldest) {
                    return size() > CRAFTING_CACHE_MAX;
                }
            };

    private static final List<WeakReference<Map<Object, Object>>> STONECUTTER_CACHES =
            new ArrayList<>();

    private RecipeLookupCache() {
    }

    /** Clears every cached lookup after a recipe reload. */
    public static void clearAll() {
        synchronized (LOCK) {
            SINGLE_INPUT_CACHE.clear();
            CRAFTING_CACHE.clear();
            for (Iterator<WeakReference<Map<Object, Object>>> iterator =
                         STONECUTTER_CACHES.iterator(); iterator.hasNext(); ) {
                Map<Object, Object> cache = iterator.next().get();
                if (cache == null) {
                    iterator.remove();
                    continue;
                }
                synchronized (cache) {
                    cache.clear();
                }
            }
        }
    }

    public static int singleInputCacheSize() {
        synchronized (LOCK) {
            return SINGLE_INPUT_CACHE.size();
        }
    }

    public static int craftingCacheSize() {
        synchronized (LOCK) {
            return CRAFTING_CACHE.size();
        }
    }

    public static int stonecutterCacheSize() {
        synchronized (LOCK) {
            int total = 0;
            for (Iterator<WeakReference<Map<Object, Object>>> iterator =
                         STONECUTTER_CACHES.iterator(); iterator.hasNext(); ) {
                Map<Object, Object> cache = iterator.next().get();
                if (cache == null) {
                    iterator.remove();
                    continue;
                }
                synchronized (cache) {
                    total += cache.size();
                }
            }
            return total;
        }
    }

    public static Object getSingle(Object recipeType, Object item) {
        synchronized (LOCK) {
            return SINGLE_INPUT_CACHE.get(new SingleKey(recipeType, item));
        }
    }

    public static void putSingle(Object recipeType, Object item, Object value) {
        if (value == null) return;
        synchronized (LOCK) {
            SINGLE_INPUT_CACHE.put(new SingleKey(recipeType, item), value);
        }
    }

    public static Object getCrafting(Object recipeType, int width, int height, Object[] items) {
        Object[] normalized = items == null ? new Object[0] : items;
        synchronized (LOCK) {
            return CRAFTING_CACHE.get(
                    new CraftingKey(recipeType, width, height, normalized, false));
        }
    }

    public static void putCrafting(Object recipeType, int width, int height,
                                  Object[] items, Object value) {
        if (value == null) return;
        Object[] normalized = items == null ? new Object[0] : items;
        synchronized (LOCK) {
            CRAFTING_CACHE.put(
                    new CraftingKey(recipeType, width, height, normalized, true), value);
        }
    }

    /**
     * Creates and registers a bounded per-instance stonecutter selection map.
     * The returned map is an access-order LRU capped at
     * {@link #STONECUTTER_CACHE_MAX} entries.
     */
    public static Map<Object, Object> newStonecutterCache() {
        Map<Object, Object> cache = new LinkedHashMap<>(16, 0.75f, true) {
            @Override
            protected boolean removeEldestEntry(Map.Entry<Object, Object> eldest) {
                return size() > STONECUTTER_CACHE_MAX;
            }
        };
        synchronized (LOCK) {
            purgeDeadStonecutterCachesLocked();
            STONECUTTER_CACHES.add(new WeakReference<>(cache));
        }
        return cache;
    }

    private static void purgeDeadStonecutterCachesLocked() {
        for (Iterator<WeakReference<Map<Object, Object>>> iterator =
                     STONECUTTER_CACHES.iterator(); iterator.hasNext(); ) {
            if (iterator.next().get() == null) {
                iterator.remove();
            }
        }
    }

    private static final class SingleKey {
        private final Object recipeType;
        private final Object item;
        private final int hash;

        private SingleKey(Object recipeType, Object item) {
            this.recipeType = recipeType;
            this.item = item;
            this.hash = 31 * Objects.hashCode(recipeType) + Objects.hashCode(item);
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof SingleKey key)) return false;
            return Objects.equals(recipeType, key.recipeType)
                    && Objects.equals(item, key.item);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class CraftingKey {
        private final Object recipeType;
        private final int width;
        private final int height;
        private final Object[] items;
        private final int hash;

        private CraftingKey(Object recipeType, int width, int height,
                            Object[] items, boolean copyItems) {
            this.recipeType = recipeType;
            this.width = width;
            this.height = height;
            this.items = copyItems ? items.clone() : items;
            int result = Objects.hashCode(recipeType);
            result = 31 * result + width;
            result = 31 * result + height;
            result = 31 * result + Arrays.hashCode(this.items);
            this.hash = result;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) return true;
            if (!(other instanceof CraftingKey key)) return false;
            return width == key.width
                    && height == key.height
                    && Objects.equals(recipeType, key.recipeType)
                    && Arrays.equals(items, key.items);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }
}
