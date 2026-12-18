package com.relicbound.util;

import net.minecraft.world.entity.player.Player;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure checks for the Blight Scythe flight-lock client guard.
 */
class BlightScytheSwingGuardTest {
    @Test
    void blocksOnlyScytheSwingsWhileVanillaFlightCooldownIsActive() {
        assertTrue(BlightScytheSwingGuard.shouldBlockSwing(true, true));
        assertFalse(BlightScytheSwingGuard.shouldBlockSwing(true, false),
                "scythe without flight cooldown must swing normally");
        assertFalse(BlightScytheSwingGuard.shouldBlockSwing(false, true),
                "other held items are never blocked by the scythe lock");
        assertFalse(BlightScytheSwingGuard.shouldBlockSwing(false, false));
    }

    @Test
    void nullPlayerIsSafe() {
        assertFalse(BlightScytheSwingGuard.shouldBlockSwing((Player) null));
    }
}
