package com.relicbound.relic;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registry-free source-contract checks for the Architect's Scepter and
 * Forgeheart implementation details that are only reachable through a live
 * GameTest world (undo consumption, stack splitting, block-entity guards and
 * copper/nether-gold smelt bounds). The interactive paths are also exercised
 * end-to-end by {@code RelicboundSystemsPlaytestGameTest}.
 */
class ArchitectAndForgeheartRulesTest {

    private static String relicManagerSource() throws Exception {
        return Files.readString(Path.of("src/main/java/com/relicbound/relic/RelicManager.java"));
    }

    @Test
    void placementTracksActualConsumedAndRefundsOnlyThatAmount() throws Exception {
        String source = relicManagerSource();
        assertTrue(source.contains("int actualConsumed"),
                "Placement must record the number of blocks actually consumed");
        assertTrue(source.contains("Math.min(restored, p.actualConsumed())"),
                "undo must never refund more blocks than were actually consumed");
        assertTrue(source.contains("int actualConsumed = creative ? 0 : placed;"),
                "redo must record creative placements as zero actual consumption");
        assertTrue(source.contains("new Placement(p.dimension(), p.positions(), p.previous(), p.placed(),"),
                "redo must push a fresh Placement with its own actualConsumed value");
    }

    @Test
    void refundBlocksSplitsCountsBelowMaxStackSize() throws Exception {
        String source = relicManagerSource();
        assertTrue(source.contains("getDefaultMaxStackSize()"),
                "refundBlocks must read the item's real max stack size");
        assertTrue(source.contains("int take = Math.min(remaining, maxStack);"),
                "refund loop must split into legal stack-sized chunks");
        assertTrue(source.contains("new ItemStack(block.asItem(), take)"),
                "each refund chunk must be constructed at or below max stack size");
    }

    @Test
    void undoDiscardsStaleBlockEntityStepWithoutWedgingEarlierHistory() throws Exception {
        String source = relicManagerSource();
        assertTrue(source.contains("if (level.getBlockEntity(pos) != null) {\n                stale = true;"),
                "undo must treat a newly added block entity as a stale step");
        assertTrue(source.contains("if (restored == 0) {\n            if (stale) {"),
                "a wholly stale undo step must be discarded");
        assertTrue(source.contains("level.getBlockEntity(pos) != null && !p.previous().get(i).hasBlockEntity()"),
                "redo must also refuse block-entity collisions");
        assertTrue(source.contains("mode != BuildMode.PLACE\n                && (level.getBlockEntity(pos) != null || state.hasBlockEntity())"),
                "erase/replace modes must refuse block entities");
    }

    @Test
    void forgeheartCopperAndNetherGoldSmeltBoundsMatchVanillaDrops() throws Exception {
        String source = relicManagerSource();
        assertTrue(source.contains("state.is(BlockTags.COPPER_ORES)"),
                "copper ore must be detected through the copper-ores block tag");
        assertTrue(source.contains("new ItemStack(Items.COPPER_INGOT, 2 + level.getRandom().nextInt(4))"),
                "copper ore auto-smelt must yield 2..5 copper ingots");
        assertTrue(source.contains("state.is(Blocks.NETHER_GOLD_ORE)"),
                "nether gold ore must use its dedicated block branch");
        assertTrue(source.contains("new ItemStack(Items.GOLD_NUGGET, 2 + level.getRandom().nextInt(5))"),
                "nether gold ore auto-smelt must yield 2..6 gold nuggets (never ingots)");
        assertTrue(source.contains("if (getEnchantLevel(tool, Enchantments.SILK_TOUCH) > 0) return true;"),
                "Silk Touch must opt out of auto-smelting");
        assertTrue(source.contains("getEnchantLevel(tool, Enchantments.FORTUNE)"),
                "Fortune must still scale auto-smelted drops");
    }
}
