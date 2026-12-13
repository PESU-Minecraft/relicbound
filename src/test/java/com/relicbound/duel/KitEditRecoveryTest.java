package com.relicbound.duel;

import com.relicbound.util.RelicUidIdentity;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registry-free tests for the kit-editor ground-item recovery filter and the
 * reset/cancel session cleanup shared by DuelManager. No Minecraft server or
 * item registry is bootstrapped.
 */
class KitEditRecoveryTest {

    /** Tiny stand-in for an ItemStack: identity plus count. */
    private record TestStack(String id, int count) {
        static boolean same(TestStack a, TestStack b) {
            return a != null && b != null && a.id.equals(b.id);
        }

        static int countOf(TestStack stack) {
            return stack == null ? 0 : stack.count;
        }
    }

    private static int missing(List<TestStack> base, List<TestStack> current, TestStack probe) {
        return DuelManager.missingBaselineCount(base, current, probe,
                TestStack::same, TestStack::countOf);
    }

    private static boolean recover(List<TestStack> base, List<TestStack> current, TestStack dropped,
                                   int ageTicks, int elapsedTicks) {
        return DuelManager.shouldRecoverDroppedKitStack(base, current, dropped, ageTicks,
                elapsedTicks, TestStack::same, TestStack::countOf);
    }

    // ------------------------------------------------------------------
    // missingBaselineCount
    // ------------------------------------------------------------------

    @Test
    void missingCountIsBaselineMinusCurrentForTheSameItem() {
        List<TestStack> base = List.of(new TestStack("diamond_sword", 1),
                new TestStack("golden_apple", 5));
        List<TestStack> current = List.of(new TestStack("diamond_sword", 1),
                new TestStack("golden_apple", 2));

        assertEquals(3, missing(base, current, new TestStack("golden_apple", 1)));
        assertEquals(0, missing(base, current, new TestStack("diamond_sword", 1)));
    }

    @Test
    void foreignItemHasNoMissingBaselineCount() {
        List<TestStack> base = List.of(new TestStack("diamond_sword", 1));
        List<TestStack> current = List.of(new TestStack("diamond_sword", 1));

        assertEquals(0, missing(base, current, new TestStack("netherite_ingot", 4)));
    }

    @Test
    void extraCopiesBeyondTheBaselineNeverProduceANegativeGap() {
        List<TestStack> base = List.of(new TestStack("arrow", 8));
        List<TestStack> current = List.of(new TestStack("arrow", 12));

        assertEquals(0, missing(base, current, new TestStack("arrow", 1)));
    }

    // ------------------------------------------------------------------
    // Dropped-stack recovery filter
    // ------------------------------------------------------------------

    @Test
    void droppedBaselineStackSpawnedDuringTheSessionIsRecovered() {
        List<TestStack> base = List.of(new TestStack("golden_apple", 5));
        List<TestStack> current = List.of();

        assertTrue(recover(base, current, new TestStack("golden_apple", 5), 10, 40));
        assertTrue(recover(base, current, new TestStack("golden_apple", 2), 39, 40));
    }

    @Test
    void preExistingGroundItemIsNeverVacuumed() {
        List<TestStack> base = List.of(new TestStack("golden_apple", 5));
        List<TestStack> current = List.of();

        // Age exceeds the session's elapsed ticks: it was on the ground first.
        assertFalse(recover(base, current, new TestStack("golden_apple", 5), 41, 40));
    }

    @Test
    void foreignOrExtraDroppedStackIsRejected() {
        List<TestStack> base = List.of(new TestStack("golden_apple", 5));
        List<TestStack> current = List.of(new TestStack("golden_apple", 5));

        // Foreign item never belonged to the kit.
        assertFalse(recover(base, current, new TestStack("netherite_ingot", 1), 5, 40));
        // A kit item the player still has in full is an extra drop, not a gap.
        assertFalse(recover(base, current, new TestStack("golden_apple", 1), 5, 40));
    }

    @Test
    void recoveryIsCappedAtTheMissingBaselineCount() {
        List<TestStack> base = List.of(new TestStack("golden_apple", 5));
        List<TestStack> current = List.of(new TestStack("golden_apple", 3));
        TestStack dropped = new TestStack("golden_apple", 5);

        int missingCount = missing(base, current, dropped);
        assertEquals(2, missingCount);
        assertEquals(2, Math.min(missingCount, dropped.count));
        assertTrue(recover(base, current, dropped, 5, 40));
    }

    // ------------------------------------------------------------------
    // Relic UID normalization
    // ------------------------------------------------------------------

    /** Minimal stack stand-in carrying a custom-data tag plus a count. */
    private record TaggedStack(CompoundTag tag, int count) {
        static boolean same(TaggedStack a, TaggedStack b) {
            return a != null && b != null
                    && RelicUidIdentity.sameTagIgnoringUid(a.tag, b.tag);
        }

        static int countOf(TaggedStack stack) {
            return stack == null ? 0 : stack.count;
        }
    }

    private static CompoundTag relicTag(String uidOrNull) {
        CompoundTag tag = new CompoundTag();
        tag.putString("relicbound_relic_id", "soulreaper_bow");
        if (uidOrNull != null) tag.putString(RelicUidIdentity.UID_KEY, uidOrNull);
        return tag;
    }

    @Test
    void customDataComparisonIgnoresTheStampedRelicUid() {
        CompoundTag pristine = relicTag(null);
        CompoundTag stamped = relicTag(UUID.randomUUID().toString());
        CompoundTag otherUid = relicTag(UUID.randomUUID().toString());

        assertTrue(RelicUidIdentity.sameTagIgnoringUid(pristine, stamped),
                "an unstamped baseline must match a stamped copy");
        assertTrue(RelicUidIdentity.sameTagIgnoringUid(stamped, otherUid),
                "two stacks differing only by UID must match");
        assertFalse(RelicUidIdentity.sameTagIgnoringUid(stamped, null),
                "a relic with real custom data must not match an empty tag");
    }

    @Test
    void normalizingIsNonDestructiveAndDropsOnlyTheUidKey() {
        CompoundTag stamped = relicTag("uid-123");
        CompoundTag cleaned = RelicUidIdentity.withoutUid(stamped);

        assertFalse(cleaned.contains(RelicUidIdentity.UID_KEY));
        assertEquals("soulreaper_bow", cleaned.getStringOr("relicbound_relic_id", ""));
        assertTrue(stamped.contains(RelicUidIdentity.UID_KEY),
                "normalization must not mutate the original tag");
        assertTrue(RelicUidIdentity.withoutUid(new CompoundTag()).isEmpty());
    }

    @Test
    void droppedStackDifferingOnlyByRelicUidIsRecoveredAgainstItsBaseline() {
        List<TaggedStack> base = List.of(new TaggedStack(relicTag(null), 1));
        List<TaggedStack> current = List.of();
        TaggedStack dropped = new TaggedStack(relicTag(UUID.randomUUID().toString()), 1);

        assertEquals(1, DuelManager.missingBaselineCount(base, current, dropped,
                TaggedStack::same, TaggedStack::countOf));
        assertTrue(DuelManager.shouldRecoverDroppedKitStack(base, current, dropped, 5, 40,
                TaggedStack::same, TaggedStack::countOf),
                "a UID-stamped relic is still the same kit stack");
        assertFalse(DuelManager.shouldRecoverDroppedKitStack(
                List.of(new TaggedStack(relicTag(null), 1)),
                List.of(new TaggedStack(relicTag(UUID.randomUUID().toString()), 1)),
                dropped, 5, 40, TaggedStack::same, TaggedStack::countOf),
                "a relic already present in full is an extra drop, not a gap");
    }

    // ------------------------------------------------------------------
    // Terraspark reskin identity (EQUIPPABLE asset + model only)
    // ------------------------------------------------------------------

    /**
     * Registry-free mirror of {@code RelicUidIdentity.withoutRelicUid}: the
     * live ItemStack path is exercised end-to-end by
     * {@code RelicboundSystemsPlaytestGameTest.terrasparkReskinSwapsEquippableOnly}.
     */
    @Test
    void zephyrAndTerrasparkBootsCompareEqualAfterReskinNormalization() {
        Map<String, String> zephyr = new LinkedHashMap<>();
        zephyr.put("minecraft:item_model", "relicbound:zephyr_boots");
        zephyr.put("minecraft:equippable", "relicbound:zephyr_boots");

        Map<String, String> terraspark = new LinkedHashMap<>(zephyr);
        terraspark.put("minecraft:equippable", "relicbound:terraspark_boots");
        terraspark.put("minecraft:custom_model_data", "terraspark");

        assertFalse(zephyr.equals(terraspark),
                "the raw reskin component map really does differ");
        assertTrue(RelicUidIdentity.sameCosmeticNormalizedComponents(
                        RelicUidIdentity.withoutCosmeticReskinComponents(zephyr),
                        RelicUidIdentity.withoutCosmeticReskinComponents(terraspark)),
                "a Terraspark-reskinned Zephyr Boots is still the same kit item");
        assertTrue(RelicUidIdentity.isCosmeticReskinComponentId("minecraft:equippable"));
        assertTrue(RelicUidIdentity.isCosmeticReskinComponentId("minecraft:custom_model_data"));
        assertFalse(RelicUidIdentity.isCosmeticReskinComponentId("minecraft:lore"));
    }

    // ------------------------------------------------------------------
    // Reset / cancel state cleanup
    // ------------------------------------------------------------------

    @Test
    void forgettingAnEditSessionRemovesOnlyThatPlayer() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        Map<UUID, String> edits = new HashMap<>();
        edits.put(alice, "sword");
        edits.put(bob, "iron");

        assertTrue(DuelManager.forgetKitEditSession(edits, alice));
        assertFalse(edits.containsKey(alice));
        assertFalse(DuelManager.isPickupLocked(edits.containsKey(alice), false, false),
                "cancel/reset must release the kit-editor pickup lock");
        assertTrue(edits.containsKey(bob), "other editors must keep their session");

        assertFalse(DuelManager.forgetKitEditSession(edits, alice),
                "second reset/cancel must not claim it removed a session");
        assertFalse(DuelManager.forgetKitEditSession(null, alice));
        assertFalse(DuelManager.forgetKitEditSession(edits, null));
    }

    // ------------------------------------------------------------------
    // Isolated void chamber bounds
    // ------------------------------------------------------------------

    @Test
    void kitEditChamberKeepsTheEditorInsideItsInterior() {
        int baseY = 128;
        assertTrue(DuelManager.isInsideKitEditChamber(-995.5, baseY + 1.0, -995.5, baseY),
                "teleport centre must be inside");
        assertTrue(DuelManager.isInsideKitEditChamber(-999.0, baseY + 1.0, -993.0, baseY),
                "interior corners are valid positions");
        assertFalse(DuelManager.isInsideKitEditChamber(-1000.0, baseY + 1.0, -995.5, baseY),
                "wall block x=-1000 is outside");
        assertFalse(DuelManager.isInsideKitEditChamber(-995.5, baseY + 1.0, -992.0, baseY),
                "wall block z=-992 is outside");
        assertFalse(DuelManager.isInsideKitEditChamber(-995.5, baseY + 0.4, -995.5, baseY),
                "below the floor top is outside");
        assertFalse(DuelManager.isInsideKitEditChamber(-995.5, baseY + 6.0, -995.5, baseY),
                "above the roof is outside");
    }

    @Test
    void fallbackChamberUsesTheSameInteriorShapeAtItsOwnBaseY() {
        int baseY = 260;
        assertTrue(DuelManager.isInsideKitEditChamber(-995.5, baseY + 1.0, -995.5, baseY));
        assertFalse(DuelManager.isInsideKitEditChamber(-995.5, 129.0, -995.5, baseY),
                "a parkour-height player is not inside the fallback chamber");
    }
}
