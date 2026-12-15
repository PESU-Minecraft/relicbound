package com.relicbound.relic.weapon;

import com.relicbound.util.CooldownMath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-logic checks for the simplified Whisperwind: Tailwind momentum,
 * single-hit bonus math, Skyward Javelin pin/zip outcomes and 10s cooldown.
 */
class WhisperwindWeaponTest {
    private static final double EPS = 1.0E-6;

    // ------------------------------------------------------------------
    // Passive Momentum (0-3) and Tailwind bonus (+0.6/stack)
    // ------------------------------------------------------------------

    @Test
    void tailwindDealsPointSixPerMomentumStack() {
        assertEquals(0.6, WhisperwindWeapon.tailwindPerStack(), EPS);
        assertEquals(0.0f, WhisperwindWeapon.tailwindBonusDamage(0), 1.0E-4f);
        assertEquals(0.6f, WhisperwindWeapon.tailwindBonusDamage(1), 1.0E-4f);
        assertEquals(1.2f, WhisperwindWeapon.tailwindBonusDamage(2), 1.0E-4f);
        assertEquals(1.8f, WhisperwindWeapon.tailwindBonusDamage(3), 1.0E-4f);
        assertFalse(WhisperwindWeapon.isCounterThrust(2));
        assertTrue(WhisperwindWeapon.isCounterThrust(3));
    }

    @Test
    void sustainedHorizontalSpeedGrantsStackAfterTwentyTicks() {
        var mom = new WhisperwindWeapon.MomentumState();
        Vec3 sprint = new Vec3(0.3, 0.0, 0.0); // 6.0 b/s
        for (int t = 0; t < 19; t++) {
            assertFalse(WhisperwindWeapon.tickMomentum(mom, t, sprint, false));
            assertEquals(0, mom.stacks);
        }
        assertTrue(WhisperwindWeapon.tickMomentum(mom, 19, sprint, false));
        assertEquals(1, mom.stacks);
    }

    @Test
    void fallingVelocityIsIgnoredForMomentumGain() {
        var mom = new WhisperwindWeapon.MomentumState();
        Vec3 fastFall = new Vec3(0.3, -0.8, 0.0); // fast horizontal but vy < -0.6
        for (int t = 0; t < 60; t++) {
            WhisperwindWeapon.tickMomentum(mom, t, fastFall, false);
        }
        assertEquals(0, mom.stacks, "falling must not build Momentum");
    }

    @Test
    void zephyrSuppressionBlocksMomentumUntilItExpires() {
        var mom = new WhisperwindWeapon.MomentumState();
        WhisperwindWeapon.suppressMomentumGain(mom, 0L); // suppressed through tick 40
        Vec3 sprint = new Vec3(0.3, 0.0, 0.0);
        for (int t = 0; t < 45; t++) {
            WhisperwindWeapon.tickMomentum(mom, t, sprint, false);
        }
        assertEquals(0, mom.stacks, "Zephyr movement must not feed Momentum");
        for (int t = 45; t < 65; t++) {
            WhisperwindWeapon.tickMomentum(mom, t, sprint, false);
        }
        assertEquals(1, mom.stacks, "after suppression ends sustained speed resumes");
    }

    @Test
    void thirtyTicksSlowOrSnareClearsMomentum() {
        var mom = new WhisperwindWeapon.MomentumState();
        mom.stacks = 2;
        for (int t = 0; t < 29; t++) {
            WhisperwindWeapon.tickMomentum(mom, t, Vec3.ZERO, false);
        }
        assertEquals(2, mom.stacks);
        WhisperwindWeapon.tickMomentum(mom, 29, Vec3.ZERO, false);
        assertEquals(0, mom.stacks);

        mom.stacks = 3;
        WhisperwindWeapon.tickMomentum(mom, 30, new Vec3(0.3, 0.0, 0.0), true);
        assertEquals(0, mom.stacks, "snare/cobweb/honey clears immediately");
    }

    @Test
    void momentumGainRespectsTenTickIcd() {
        var mom = new WhisperwindWeapon.MomentumState();
        assertTrue(WhisperwindWeapon.tryGainMomentum(mom, 100L));
        assertEquals(1, mom.stacks);
        assertFalse(WhisperwindWeapon.tryGainMomentum(mom, 105L));
        assertEquals(1, mom.stacks);
        assertTrue(WhisperwindWeapon.tryGainMomentum(mom, 110L));
        assertEquals(2, mom.stacks);
    }

    // ------------------------------------------------------------------
    // Skyward Javelin pin outcomes
    // ------------------------------------------------------------------

    @Test
    void entityPinLastsTwoSecondsAndShieldPinFallsBackToTerrain() {
        var normal = WhisperwindWeapon.resolvePinOutcome(false);
        assertEquals(WhisperwindWeapon.PinOutcome.ENTITY_PIN, normal);
        assertEquals(40, WhisperwindWeapon.pinDurationTicks(normal));
        assertTrue(WhisperwindWeapon.pinDealsDamage(normal));
        assertTrue(WhisperwindWeapon.pinAppliesSlowness(normal));

        var blocked = WhisperwindWeapon.resolvePinOutcome(true);
        assertEquals(WhisperwindWeapon.PinOutcome.SHIELD_BLOCK_TERRAIN_PIN, blocked);
        assertEquals(50, WhisperwindWeapon.pinDurationTicks(blocked));
        assertFalse(WhisperwindWeapon.pinDealsDamage(blocked));
        assertFalse(WhisperwindWeapon.pinAppliesSlowness(blocked));

        assertEquals(50, WhisperwindWeapon.pinDurationTicks(
                WhisperwindWeapon.PinOutcome.TERRAIN_PIN));
    }

    // ------------------------------------------------------------------
    // Javelin / zip cooldown outcomes
    // ------------------------------------------------------------------

    @Test
    void arrivalOutcomesMatchEntityImpaleCombatAndEscapeRules() {
        assertEquals(10, WhisperwindWeapon.fullCooldownSeconds());
        assertEquals(10, WhisperwindWeapon.fullCooldownSeconds(true));
        assertEquals(3, WhisperwindWeapon.whiffCooldownFloorSeconds());
        assertEquals(8.0, WhisperwindWeapon.combatTerrainRadius(), EPS);

        var impale = WhisperwindWeapon.classifyArrival(true, false);
        assertEquals(WhisperwindWeapon.ArrivalOutcome.ENTITY_IMPALE, impale);
        assertEquals(0.35, WhisperwindWeapon.arrivalRefundFraction(impale), EPS);
        assertEquals(3, WhisperwindWeapon.arrivalMomentumGrant(impale));
        assertEquals(3.5f, WhisperwindWeapon.arrivalDamage(impale), 1.0E-4f);
        assertEquals(15, WhisperwindWeapon.arrivalSlownessTicks(impale));

        var combat = WhisperwindWeapon.classifyArrival(false, true);
        assertEquals(WhisperwindWeapon.ArrivalOutcome.COMBAT_TERRAIN, combat);
        assertEquals(0.20, WhisperwindWeapon.arrivalRefundFraction(combat), EPS);
        assertEquals(3, WhisperwindWeapon.arrivalMomentumGrant(combat));
        assertEquals(0.0f, WhisperwindWeapon.arrivalDamage(combat), 1.0E-4f);

        var escape = WhisperwindWeapon.classifyArrival(false, false);
        assertEquals(WhisperwindWeapon.ArrivalOutcome.ESCAPE_TERRAIN, escape);
        assertEquals(0.0, WhisperwindWeapon.arrivalRefundFraction(escape), EPS);
        assertEquals(0, WhisperwindWeapon.arrivalMomentumGrant(escape));
        assertEquals(0.0f, WhisperwindWeapon.arrivalDamage(escape), 1.0E-4f);

        long now = 1_000_000L;
        long until = now + WhisperwindWeapon.fullCooldownSeconds() * 1000L;
        assertEquals(10, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(escape)), now));
        assertEquals(8, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(combat)), now));
        assertEquals(7, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(impale)), now));
    }

    @Test
    void whiffAndPinnedExpiryFloorCooldownToThreeSeconds() {
        long now = 500_000L;
        long until = now + 10_000L;
        long floored = Math.max(CooldownMath.refund(until, now, 1.0),
                now + WhisperwindWeapon.whiffCooldownFloorSeconds() * 1000L);
        assertEquals(3, CooldownMath.remainingSeconds(floored, now));
    }

    @Test
    void zipInterruptsOnSnareWallOrFourDamage() {
        assertTrue(WhisperwindWeapon.shouldInterruptZip(true, false, 0.0f));
        assertTrue(WhisperwindWeapon.shouldInterruptZip(false, true, 0.0f));
        assertTrue(WhisperwindWeapon.shouldInterruptZip(false, false, 4.0f));
        assertFalse(WhisperwindWeapon.shouldInterruptZip(false, false, 3.9f));
        assertEquals(0.5, WhisperwindWeapon.interruptRefundFraction(), EPS);
        assertEquals(20, WhisperwindWeapon.interruptFallImmunityTicks());
        assertEquals(40, WhisperwindWeapon.arrivalFallImmunityTicks());
    }

    @Test
    void zipSpeedBoundsRootedGateAndJavelinConstants() {
        assertEquals(1.6, WhisperwindWeapon.zipSpeedForDistance(0.1), EPS);
        assertEquals(2.4, WhisperwindWeapon.zipSpeedForDistance(100.0), EPS);
        assertEquals("Rooted — cannot zip!", WhisperwindWeapon.ROOTED_MESSAGE);
        assertTrue(WhisperwindWeapon.isZipBlocked(true, false));
        assertTrue(WhisperwindWeapon.isZipBlocked(false, true));
        assertFalse(WhisperwindWeapon.isZipBlocked(false, false));
        assertEquals(3, WhisperwindWeapon.windupTicks());
        assertEquals(18.0, WhisperwindWeapon.javelinRange(), EPS);
        assertEquals(8, WhisperwindWeapon.javelinFlightTicks());
        assertEquals(2.2, WhisperwindWeapon.javelinFlightSpeed(), EPS);
        assertEquals(0.45, WhisperwindWeapon.javelinSubstep(), EPS);
    }

    @Test
    void rebalancedTenSecondKitMatchesRelicTypeAndTuning() {
        assertEquals(10, com.relicbound.util.RelicTuning.abilityCooldown("whisperwind", 2, false));
        assertEquals(10, com.relicbound.util.RelicTuning.abilityCooldown("whisperwind", 2, true));
        assertEquals(3, WhisperwindWeapon.windupTicks());
        assertEquals(18.0, WhisperwindWeapon.javelinRange(), EPS);
        assertEquals(2, com.relicbound.util.RelicTuning.w("whisperwind").i("javelin.entity_pin_ticks") / 20);
        assertEquals(3.5f, WhisperwindWeapon.arrivalDamage(
                WhisperwindWeapon.classifyArrival(true, false)), 1.0E-4f);
        String details = String.join(" ", com.relicbound.relic.RelicType.WHISPERWIND.shiftDetails());
        assertTrue(details.contains("Skyward Javelin"), "Whisperwind must keep its clean Javelin name");
        assertTrue(details.contains("armor-piercing"), "Zip impale must remain armor-piercing");
        assertTrue(details.contains("Cooldown: 10s"), "Whisperwind cooldown must be 10s");
    }
}
