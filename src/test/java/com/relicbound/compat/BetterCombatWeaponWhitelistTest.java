package com.relicbound.compat;

import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BetterCombatWeaponWhitelistTest {

    @Test
    void onlyRelicboundNamespaceIsWhitelisted() {
        Identifier relic = Identifier.fromNamespaceAndPath("relicbound", "bloodfang_mace");
        Identifier diamond = Identifier.fromNamespaceAndPath("minecraft", "diamond_sword");
        Identifier other = Identifier.fromNamespaceAndPath("some_mod", "hammer");

        assertTrue(BetterCombatWeaponWhitelist.isRelicboundNamespace(relic));
        assertFalse(BetterCombatWeaponWhitelist.isRelicboundNamespace(diamond));
        assertFalse(BetterCombatWeaponWhitelist.isRelicboundNamespace(other));
        assertFalse(BetterCombatWeaponWhitelist.isRelicboundNamespace(null));

        assertFalse(BetterCombatWeaponWhitelist.shouldFilterIdentifier(relic, true));
        assertTrue(BetterCombatWeaponWhitelist.shouldFilterIdentifier(diamond, true));
        assertTrue(BetterCombatWeaponWhitelist.shouldFilterIdentifier(other, true));
        assertTrue(BetterCombatWeaponWhitelist.shouldFilterIdentifier(null, true));

        assertFalse(BetterCombatWeaponWhitelist.shouldFilterIdentifier(diamond, false));
        assertFalse(BetterCombatWeaponWhitelist.shouldFilterIdentifier(other, false));
    }
}
