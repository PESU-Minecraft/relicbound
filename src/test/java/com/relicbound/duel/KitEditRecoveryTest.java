package com.relicbound.duel;

import org.junit.jupiter.api.Test;

import java.util.HashMap;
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
