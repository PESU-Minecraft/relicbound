package com.relicbound.util;

/**
 * Pure loadout rules: one combat relic + one utility relic.
 */
public final class LoadoutRules {
    public static final int MAX_COMBAT = 1;
    public static final int MAX_UTILITY = 1;

    private LoadoutRules() {
    }

    public static boolean isValid(int combatRelics, int utilityRelics) {
        return combatRelics >= 0 && utilityRelics >= 0
                && combatRelics <= MAX_COMBAT
                && utilityRelics <= MAX_UTILITY;
    }

    /**
     * The Architect's Scepter is a building tool, not a loadout slot, and never
     * counts toward the utility cap.
     */
    public static boolean countsAsUtility(boolean isUtility, boolean isArchitectScepter) {
        return isUtility && !isArchitectScepter;
    }

    public static boolean countsAsCombat(boolean isCombat) {
        return isCombat;
    }
}
