package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ContentTargetsTest {
    @Test
    void namespacesAreParsedAndMatched() {
        assertEquals("mes", ContentTargets.namespace("mes:enderkeep_courtyard"));
        assertEquals("nova_structures", ContentTargets.namespace("nova_structures:chests/end_castle/greater_loot"));
        assertEquals("", ContentTargets.namespace("no_namespace"));
        assertEquals("", ContentTargets.namespace(null));

        assertTrue(ContentTargets.isModdedStructureNamespace("mes"));
        assertTrue(ContentTargets.isModdedStructureNamespace("NOVA_STRUCTURES"));
        assertTrue(ContentTargets.isModdedStructureNamespace("repurposed_structures"));
        assertFalse(ContentTargets.isModdedStructureNamespace("minecraft"));
        assertFalse(ContentTargets.isModdedStructureNamespace(
                ContentTargets.namespace("betternether:nether_city")));
    }

    @Test
    void biomeNamespacesCoverTheInstalledPack() {
        assertTrue(ContentTargets.isModdedBiomeNamespace(
                ContentTargets.namespace("betterend:shadow_forest")));
        assertTrue(ContentTargets.isModdedBiomeNamespace(
                ContentTargets.namespace("betternether:nether_jungle")));
        assertTrue(ContentTargets.isModdedBiomeNamespace(
                ContentTargets.namespace("biomesoplenty:mystic_grove")));
        assertTrue(ContentTargets.isBetterEndBiome("betterend:lantern_woods"));
        assertFalse(ContentTargets.isBetterEndBiome("betternether:nether_jungle"));
        assertFalse(ContentTargets.isBetterEndBiome("minecraft:plains"));
    }

    @Test
    void onlyRealLootrContainersCount() {
        assertTrue(ContentTargets.isLootrContainer("lootr:chest"));
        assertTrue(ContentTargets.isLootrContainer("lootr:trapped_chest"));
        assertTrue(ContentTargets.isLootrContainer("lootr:barrel"));
        assertTrue(ContentTargets.isLootrContainer("lootr:shulker_box"));
        assertTrue(ContentTargets.isLootrContainer("lootr:copper_chest"));
        assertFalse(ContentTargets.isLootrContainer("lootr:trophy"));
        assertFalse(ContentTargets.isLootrContainer("minecraft:chest"));
        assertFalse(ContentTargets.isLootrContainer(null));
    }
}
