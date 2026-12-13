package com.relicbound.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelicLootConfigTest {
    @Test
    void parsesObjectAndBareArrayForms() {
        List<RelicLootConfig.Entry> object = RelicLootConfig.parse("""
                {"loot_tables":[
                  {"loot_table":"mes:end_rare","chance":0.25,"min":1,"max":3}
                ]}
                """);
        assertEquals(1, object.size());
        assertEquals("mes:end_rare", object.get(0).lootTable());
        assertEquals(0.25, object.get(0).chance(), 1e-9);
        assertEquals(3, object.get(0).max());

        List<RelicLootConfig.Entry> array = RelicLootConfig.parse("""
                [{"table":"nova_structures:chests/end_castle/greater_loot","chance":0.5}]
                """);
        assertEquals(1, array.size());
        assertEquals("nova_structures:chests/end_castle/greater_loot", array.get(0).lootTable());
        assertEquals(1, array.get(0).min());
        assertEquals(1, array.get(0).max());
    }

    @Test
    void clampsAndDeduplicatesTables() {
        List<RelicLootConfig.Entry> entries = RelicLootConfig.sanitize(List.of(
                new RelicLootConfig.Entry("Mes:End_Rare", 2.0, 0, 999),
                new RelicLootConfig.Entry("mes:end_rare", 0.1, 1, 1),
                new RelicLootConfig.Entry("repurposed_structures:chests/dungeons/deep", -1.0, 4, 2),
                new RelicLootConfig.Entry("bad_table", 0.5, 1, 1)
        ));
        assertEquals(1, entries.size());
        RelicLootConfig.Entry kept = entries.get(0);
        assertEquals("mes:end_rare", kept.lootTable());
        assertEquals(1.0, kept.chance(), 1e-9);
        assertEquals(1, kept.min());
        assertEquals(64, kept.max());
    }

    @Test
    void defaultsAreUniqueAndRoundTripThroughTheFileFormat() {
        List<RelicLootConfig.Entry> defaults = RelicLootConfig.defaults();
        assertFalse(defaults.isEmpty());
        assertEquals(defaults.size(), defaults.stream()
                .map(RelicLootConfig.Entry::lootTable).distinct().count());
        assertTrue(defaults.stream().allMatch(e -> e.lootTable().contains(":")));
        assertTrue(defaults.stream().allMatch(e -> e.chance() > 0.0 && e.chance() <= 1.0));
        assertTrue(defaults.stream().allMatch(e -> e.min() >= 1 && e.max() >= e.min()));

        List<RelicLootConfig.Entry> parsed = RelicLootConfig.parse(RelicLootConfig.defaultJson());
        assertEquals(defaults, parsed);
    }

    @Test
    void unknownTableIsSimplyNeverMatched() {
        List<RelicLootConfig.Entry> entries = RelicLootConfig.parse("""
                {"loot_tables":[{"loot_table":"example:not_installed","chance":0.1}]}
                """);
        assertEquals(1, entries.size());
        assertTrue(entries.stream().noneMatch(e -> e.lootTable().equals("mes:end_rare")));
    }

    @Test
    void emptyOrInvalidRootIsRejected() {
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> RelicLootConfig.parse(""));
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> RelicLootConfig.parse("\"nope\""));
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class,
                () -> RelicLootConfig.parse("{}"));
    }
}
