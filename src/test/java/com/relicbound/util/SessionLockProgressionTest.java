package com.relicbound.util;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Null-safe / pure branches of {@link SessionLock} and the progression helper
 * that backs the exclusive-session lockdown. Live per-mode session state is
 * covered by the playtest GameTests; these run without a Minecraft server.
 */
class SessionLockProgressionTest {

    @Test
    void nullPlayersAreNeverInAnExclusiveSession() {
        assertFalse(SessionLock.hasExclusiveSession(null));
        assertFalse(SessionLock.isProtectedTemporaryInventory(null));
        assertNull(SessionLock.activeSessionName(null));
        assertNotNull(SessionLock.canEnterExclusiveSession(null, false, "a duel"));
        assertNotNull(SessionLock.canEnterExclusiveSession(null, true, "practice"));
    }

    @Test
    void progressionGuardHelpersHandleNullAndParkourDimensionIds() {
        assertFalse(ProgressionGuard.isInTestRange(null));
        assertFalse(ProgressionGuard.isInBuildChallenge(null));
        assertFalse(ProgressionGuard.shouldSuppressProgression(null));
        assertFalse(ProgressionGuard.isActionLocked(null));
        assertFalse(ProgressionGuard.isDropLocked(null));
        assertDoesNotThrow(() -> ProgressionGuard.syncInventory(null));

        assertTrue(ProgressionGuard.isParkourDimension(
                Identifier.fromNamespaceAndPath("relicbound", "parkour")));
        assertFalse(ProgressionGuard.isParkourDimension(
                Identifier.fromNamespaceAndPath("minecraft", "overworld")));
        assertFalse(ProgressionGuard.isParkourDimension((Identifier) null));
    }

    @Test
    void progressionSuppressionCombinesEveryExclusiveMode() {
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                true, false, false, false, false, false, "minecraft:overworld"));
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, true, "minecraft:overworld"));
        assertTrue(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, false, "relicbound:parkour"));
        assertFalse(ProgressionGuard.evaluateProgressionSuppression(
                false, false, false, false, false, false, "minecraft:overworld"));
        assertTrue(ProgressionGuard.evaluateActionLock(
                false, false, false, true), "duel countdowns lock actions");
        assertTrue(ProgressionGuard.evaluateActionLock(
                true, false, false, false), "kit edit locks actions");
        assertFalse(ProgressionGuard.evaluateActionLock(
                false, false, false, false));
    }
}
