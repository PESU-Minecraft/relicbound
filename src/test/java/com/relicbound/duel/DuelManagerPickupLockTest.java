package com.relicbound.duel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the pure pickup-lock state predicate used by
 * {@code KitEditItemPickupMixin}. No Minecraft or world objects are needed.
 */
class DuelManagerPickupLockTest {

    @Test
    void pickupIsAllowedOutsideProtectedSessions() {
        assertFalse(DuelManager.isPickupLocked(false, false, false));
    }

    @Test
    void kitEditLocksPickupUntilEditEnds() {
        assertFalse(DuelManager.isPickupLocked(false, false, false));
        assertTrue(DuelManager.isPickupLocked(true, false, false));
        assertFalse(DuelManager.isPickupLocked(false, false, false));
    }

    @Test
    void activeBettingSessionLocksPickup() {
        assertTrue(DuelManager.isPickupLocked(false, true, false));
    }

    @Test
    void spectatingLocksPickup() {
        assertTrue(DuelManager.isPickupLocked(false, false, true));
    }

    @Test
    void anyProtectedStateKeepsPickupLocked() {
        assertTrue(DuelManager.isPickupLocked(true, true, false));
        assertTrue(DuelManager.isPickupLocked(true, false, true));
        assertTrue(DuelManager.isPickupLocked(false, true, true));
        assertTrue(DuelManager.isPickupLocked(true, true, true));
    }
}
