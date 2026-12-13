package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LoadoutRulesTest {
    @Test
    void oneCombatAndOneUtilityIsLegal() {
        assertTrue(LoadoutRules.isValid(0, 0));
        assertTrue(LoadoutRules.isValid(1, 0));
        assertTrue(LoadoutRules.isValid(0, 1));
        assertTrue(LoadoutRules.isValid(1, 1));
    }

    @Test
    void excessRelicsAreIllegal() {
        assertFalse(LoadoutRules.isValid(2, 0));
        assertFalse(LoadoutRules.isValid(0, 2));
        assertFalse(LoadoutRules.isValid(1, 2));
        assertFalse(LoadoutRules.isValid(2, 1));
        assertFalse(LoadoutRules.isValid(-1, 0));
        assertFalse(LoadoutRules.isValid(0, -1));
    }

    @Test
    void architectScepterNeverConsumesUtilitySlot() {
        assertFalse(LoadoutRules.countsAsUtility(true, true));
        assertTrue(LoadoutRules.countsAsUtility(true, false));
        assertFalse(LoadoutRules.countsAsUtility(false, false));
    }
}
