package com.relicbound.util;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Registry-free tests for the pure progression/action gates used by the
 * mixins. No Minecraft server, item registry or player instance is created.
 */
class ProgressionGuardTest {

    @Test
    void progressionIsNotSuppressedForAPlainPlayer() {
        assertFalse(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, false, "minecraft:overworld"));
    }

    @Test
    void everyProgressionSourceSuppressesOnItsOwn() {
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                true, false, false, false, false, false, "minecraft:overworld"),
                "inventory swap");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, true, false, false, false, false, "minecraft:overworld"),
                "kit edit");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, true, false, false, false, "minecraft:overworld"),
                "betting");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, true, false, false, "minecraft:overworld"),
                "spectating");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, true, false, "minecraft:overworld"),
                "duel match");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, true, "minecraft:overworld"),
                "tournament participant");
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, false,
                ProgressionGuard.PARKOUR_DIMENSION_ID),
                "parkour dimension");
    }

    @Test
    void nullDimensionIdIsTreatedAsNotParkour() {
        assertFalse(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, false, null));
        assertFalse(ProgressionGuard.isParkourDimension((String) null));
        assertFalse(ProgressionGuard.isParkourDimension(""));
        assertFalse(ProgressionGuard.isParkourDimension("minecraft:overworld"));
        assertTrue(ProgressionGuard.isParkourDimension("relicbound:parkour"));
    }

    @Test
    void actionLockIsFalseForActiveFightingAndPlainPlayers() {
        assertFalse(ProgressionGuard.evaluateActionLock(false, false, false, false));
    }

    @Test
    void everyActionLockSourceLocksOnItsOwn() {
        assertTrue(ProgressionGuard.evaluateActionLock(true, false, false, false), "kit edit");
        assertTrue(ProgressionGuard.evaluateActionLock(false, true, false, false), "betting");
        assertTrue(ProgressionGuard.evaluateActionLock(false, false, true, false), "spectating");
        assertTrue(ProgressionGuard.evaluateActionLock(false, false, false, true), "duel countdown");
    }

    @Test
    void inventorySwapMarkerIsPerPlayerAndIdempotent() {
        UUID alice = UUID.randomUUID();
        UUID bob = UUID.randomUUID();
        assertFalse(ProgressionGuard.isSwappingInventory(alice));
        ProgressionGuard.beginInventorySwap(alice);
        assertTrue(ProgressionGuard.isSwappingInventory(alice));
        assertFalse(ProgressionGuard.isSwappingInventory(bob));
        // A duplicate begin must not require two ends.
        ProgressionGuard.beginInventorySwap(alice);
        ProgressionGuard.endInventorySwap(alice);
        assertFalse(ProgressionGuard.isSwappingInventory(alice));
        assertFalse(ProgressionGuard.isSwappingInventory(bob));
        // Null is a harmless no-op.
        ProgressionGuard.beginInventorySwap(null);
        ProgressionGuard.endInventorySwap(null);
    }
}
