package com.relicbound.perf;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for the bounded recipe lookup caches. No Minecraft
 * registries or server are needed because the cache keys are plain objects.
 */
class RecipeLookupCacheTest {
    private static final Object SMELTING = new Object();
    private static final Object CRAFTING = new Object();

    @BeforeEach
    void resetCaches() {
        RecipeLookupCache.clearAll();
    }

    @Test
    void singleInputHitMissAndNegativeSentinel() {
        Object holder = new Object();
        Object item = new Object();

        assertNull(RecipeLookupCache.getSingle(SMELTING, item),
                "empty cache must miss");
        RecipeLookupCache.putSingle(SMELTING, item, holder);
        assertSame(holder, RecipeLookupCache.getSingle(SMELTING, item),
                "stored holder must be returned");
        assertSame(holder, RecipeLookupCache.getSingle(SMELTING, item),
                "hits must be stable");

        Object missingItem = new Object();
        RecipeLookupCache.putSingle(SMELTING, missingItem, RecipeLookupCache.MISS);
        assertSame(RecipeLookupCache.MISS, RecipeLookupCache.getSingle(SMELTING, missingItem),
                "negative hits must use the MISS sentinel");
        assertNull(RecipeLookupCache.getSingle(CRAFTING, missingItem),
                "caches must be keyed by recipe type");
        assertNull(RecipeLookupCache.getSingle(SMELTING, new Object()),
                "unknown items must miss");
        assertEquals(2, RecipeLookupCache.singleInputCacheSize());

        RecipeLookupCache.putSingle(SMELTING, new Object(), null);
        assertEquals(2, RecipeLookupCache.singleInputCacheSize(),
                "null values must not enter the cache");
    }

    @Test
    void singleInputCacheEvictsEldestAt4096LruBound() {
        for (int i = 0; i < RecipeLookupCache.SINGLE_INPUT_CACHE_MAX; i++) {
            RecipeLookupCache.putSingle(SMELTING, "item-" + i, "holder-" + i);
        }
        assertEquals(4096, RecipeLookupCache.SINGLE_INPUT_CACHE_MAX);
        assertEquals(4096, RecipeLookupCache.singleInputCacheSize());

        // Touch the oldest entry so LRU order protects it on the next insert.
        assertNotNull(RecipeLookupCache.getSingle(SMELTING, "item-0"));
        RecipeLookupCache.putSingle(SMELTING, "item-new", "holder-new");

        assertEquals(4096, RecipeLookupCache.singleInputCacheSize(),
                "single-input cache must stay bounded at 4096");
        assertNotNull(RecipeLookupCache.getSingle(SMELTING, "item-0"),
                "recently used entry must survive LRU eviction");
        assertNull(RecipeLookupCache.getSingle(SMELTING, "item-1"),
                "least recently used entry must be evicted");
        assertNotNull(RecipeLookupCache.getSingle(SMELTING, "item-new"));
    }

    @Test
    void craftingLookupNormalizesWidthHeightSlotsAndCopiesInputArray() {
        Object holder = new Object();
        Object[] grid = {"oak", "oak", "oak", "oak"};
        RecipeLookupCache.putCrafting(CRAFTING, 2, 2, grid, holder);

        // Mutating the caller's array after put must not corrupt the key.
        grid[0] = "mutated";

        assertSame(holder, RecipeLookupCache.getCrafting(CRAFTING, 2, 2,
                        new Object[]{"oak", "oak", "oak", "oak"}),
                "equivalent 2x2 grids must hit");
        assertNull(RecipeLookupCache.getCrafting(CRAFTING, 3, 2,
                        new Object[]{"oak", "oak", "oak", "oak"}),
                "width must be part of the key");
        assertNull(RecipeLookupCache.getCrafting(CRAFTING, 2, 3,
                        new Object[]{"oak", "oak", "oak", "oak"}),
                "height must be part of the key");
        assertNull(RecipeLookupCache.getCrafting(CRAFTING, 2, 2,
                        new Object[]{"oak", "oak", "oak", null}),
                "slot contents must be part of the key");
        assertNull(RecipeLookupCache.getCrafting(SMELTING, 2, 2,
                        new Object[]{"oak", "oak", "oak", "oak"}),
                "recipe type must be part of the key");

        Object[] withEmpty = {null, "oak", null, "oak"};
        Object emptyHolder = new Object();
        RecipeLookupCache.putCrafting(CRAFTING, 2, 2, withEmpty, emptyHolder);
        assertSame(emptyHolder, RecipeLookupCache.getCrafting(CRAFTING, 2, 2,
                        new Object[]{null, "oak", null, "oak"}),
                "normalized null slots must round-trip");
        assertNull(RecipeLookupCache.getCrafting(CRAFTING, 2, 2,
                        new Object[]{"oak", null, "oak", null}),
                "slot order must be preserved");

        RecipeLookupCache.putCrafting(CRAFTING, 1, 1, new Object[]{"x"}, RecipeLookupCache.MISS);
        assertSame(RecipeLookupCache.MISS,
                RecipeLookupCache.getCrafting(CRAFTING, 1, 1, new Object[]{"x"}),
                "crafting negative hits must use the MISS sentinel");
        assertEquals(3, RecipeLookupCache.craftingCacheSize());
    }

    @Test
    void craftingCacheEvictsEldestAt1024LruBound() {
        for (int i = 0; i < RecipeLookupCache.CRAFTING_CACHE_MAX; i++) {
            RecipeLookupCache.putCrafting(CRAFTING, 1, 1,
                    new Object[]{"item-" + i}, "holder-" + i);
        }
        assertEquals(1024, RecipeLookupCache.CRAFTING_CACHE_MAX);
        assertEquals(1024, RecipeLookupCache.craftingCacheSize());

        RecipeLookupCache.putCrafting(CRAFTING, 1, 1,
                new Object[]{"item-new"}, "holder-new");

        assertEquals(1024, RecipeLookupCache.craftingCacheSize(),
                "crafting cache must stay bounded at 1024");
        assertNull(RecipeLookupCache.getCrafting(CRAFTING, 1, 1, new Object[]{"item-0"}),
                "oldest crafting entry must be evicted");
        assertNotNull(RecipeLookupCache.getCrafting(CRAFTING, 1, 1, new Object[]{"item-1"}));
        assertNotNull(RecipeLookupCache.getCrafting(CRAFTING, 1, 1, new Object[]{"item-new"}));
    }

    @Test
    void stonecutterCachesAreBoundedLruAndWeakRegisteredForClearAll() {
        Map<Object, Object> first = RecipeLookupCache.newStonecutterCache();
        Map<Object, Object> second = RecipeLookupCache.newStonecutterCache();

        for (int i = 0; i < RecipeLookupCache.STONECUTTER_CACHE_MAX; i++) {
            first.put("key-" + i, "value-" + i);
        }
        assertEquals(512, RecipeLookupCache.STONECUTTER_CACHE_MAX);
        assertEquals(512, first.size(),
                "stonecutter cache must stay bounded at 512 entries");

        // Touch the oldest key so LRU order refreshes it.
        assertNotNull(first.get("key-0"));
        first.put("key-new", "value-new");
        assertEquals(512, first.size());
        assertNotNull(first.get("key-0"), "recently used stonecutter entry must survive");
        assertNull(first.get("key-1"), "least recently used stonecutter entry must be evicted");

        second.put("other", "value");
        assertEquals(513, RecipeLookupCache.stonecutterCacheSize(),
                "stonecutter size must sum all live weak-registered caches");

        RecipeLookupCache.clearAll();
        assertTrue(first.isEmpty(), "clearAll must clear every live stonecutter cache");
        assertTrue(second.isEmpty(), "clearAll must clear all registered stonecutter caches");
        assertEquals(0, RecipeLookupCache.stonecutterCacheSize());
    }
}
