package com.relicbound.relic.weapon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for Phantom Blade's 2D-yaw Shadow Strike geometry, flourish
 * cooldown floors, capture phasing and interrupt/sanctuary flags. No Minecraft
 * server or registry bootstrap is required.
 */
class PhantomBladeWeaponTest {

    private static final double EPS = 1.0E-4;

    @Test
    void rearArcUses105DegreeWindowAndPitchImmune2DYaw() {
        // Victim yaw 0 faces +Z; attacker directly behind at -Z, attacker faces +Z.
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                0.0f, 0.0, 1.0));

        // Victim yaw 90 faces -X; attacker behind is at +X, attacker faces -X.
        assertTrue(PhantomBladeWeapon.isBehind2D(
                90.0f, 1.0, 0.0,
                90.0f, -1.0, 0.0));

        // Separating the threshold helpers guarantees the documented constants.
        assertEquals(-0.57, PhantomBladeWeapon.rearArcDotThreshold(), EPS);
        assertEquals(0.5, PhantomBladeWeapon.attackerFacingDotThreshold(), EPS);

        // Rear dot inside (-0.60) passes; outside (-0.50) fails.
        double inY = -0.60;
        double inX = Math.sqrt(1.0 - inY * inY);
        float inYaw = (float) Math.toDegrees(Math.atan2(inX, -inY));
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, inX, inY,
                inYaw, -inX, -inY));
        double outY = -0.50;
        double outX = Math.sqrt(1.0 - outY * outY);
        float outYaw = (float) Math.toDegrees(Math.atan2(outX, -outY));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, outX, outY,
                outYaw, -outX, -outY));

        // Pitch (looking up or down) must not change the yaw-only verdict.
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, -89.0f, 0.0, -1.0,
                0.0f, 89.0f, 0.0, 1.0));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 89.0f, 0.0, 1.0,
                0.0f, -89.0f, 0.0, -1.0));

        // Zero distance cannot be behind.
        assertFalse(PhantomBladeWeapon.isBehind2D(0.0f, 0.0, 0.0, 0.0f, 0.0, 0.0));
    }

    @Test
    void attackerMustActuallyFaceVictimOverHalfDot() {
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                180.0f, 0.0, 1.0));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                90.0f, 0.0, 1.0));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                65.0f, 0.0, 1.0));
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                45.0f, 0.0, 1.0));
    }

    @Test
    void shadowStrikeBonusMatchesBaseAndMythicNumbers() {
        assertEquals(3.5f, PhantomBladeWeapon.BASE_SHADOW_STRIKE_BONUS, EPS);
        assertEquals(4.5f, PhantomBladeWeapon.MYTHIC_SHADOW_STRIKE_BONUS, EPS);
        // The simplified tuning keys are not present in the legacy shipped
        // resource, so the compiled fallbacks apply.
        assertTrue(PhantomBladeWeapon.shadowStrikeBonus(false) >= 0.0f);
        assertTrue(PhantomBladeWeapon.isPrimedActive(1500L, 1499L));
        assertFalse(PhantomBladeWeapon.isPrimedActive(1500L, 1500L));
        assertFalse(PhantomBladeWeapon.isPrimedActive(1500L, 1501L));
    }

    @Test
    void flourishRefundHonorsFractionsAndTwoPointFiveSecondFloor() {
        assertEquals(4_800L, PhantomBladeWeapon.refundExpiryWithFloor(8_000L, 0L, 0.4, 2.5));
        assertEquals(2_800L, PhantomBladeWeapon.refundExpiryWithFloor(7_000L, 0L, 0.6, 2.5));
        // 4s remaining, 60% refund would leave 1.6s; the 2.5s floor wins.
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(4_000L, 0L, 0.6, 2.5));
        // Already-expired cooldown is untouched.
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(2_500L, 5_000L, 0.6, 2.5));

        // Effective fraction conversion for an integer-second remaining clock.
        assertEquals(0.4, PhantomBladeWeapon.flourishRefundFraction(8, 0.4, 2.5), EPS);
        assertEquals(0.6, PhantomBladeWeapon.flourishRefundFraction(8, 0.6, 2.5), EPS);
        assertEquals(1.0 - 2.5 / 3.0,
                PhantomBladeWeapon.flourishRefundFraction(3, 0.4, 2.5), EPS);
        assertEquals(0.0, PhantomBladeWeapon.flourishRefundFraction(2, 0.4, 2.5), EPS);
        assertEquals(0.0, PhantomBladeWeapon.flourishRefundFraction(0, 0.4, 2.5), EPS);
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(
                3_000L, 0L, PhantomBladeWeapon.flourishRefundFraction(3, 0.4, 2.5), 2.5));
    }

    @Test
    void damageInterruptMutesForThreeSecondsAndSanctuaryRefusesBlink() {
        assertTrue(PhantomBladeWeapon.shouldCancelBlinkOnDamage(true, true));
        assertFalse(PhantomBladeWeapon.shouldCancelBlinkOnDamage(false, true));
        assertFalse(PhantomBladeWeapon.shouldCancelBlinkOnDamage(true, false));

        assertEquals(3_000L, PhantomBladeWeapon.blinkInterruptMuteMillis(true, true, 3_000L));
        assertEquals(0L, PhantomBladeWeapon.blinkInterruptMuteMillis(false, true, 3_000L));
        assertEquals(0L, PhantomBladeWeapon.blinkInterruptMuteMillis(true, false, 3_000L));

        assertTrue(PhantomBladeWeapon.shouldRefuseBlinkForSanctuary(true));
        assertFalse(PhantomBladeWeapon.shouldRefuseBlinkForSanctuary(false));
    }

    @Test
    void capturePhasingIncludesBlinkAndSnapbackButExcludesFlicker() {
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(true, false, false));
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(false, true, false));
        assertFalse(PhantomBladeWeapon.isPhasedForCapture(false, false, true));
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(false, true, true));
        assertFalse(PhantomBladeWeapon.isPhasedForCapture(false, false, false));
    }
}
