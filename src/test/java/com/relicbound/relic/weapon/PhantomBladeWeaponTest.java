package com.relicbound.relic.weapon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for Phantom Blade's 2D-yaw geometry, turn-out yaw wrapping,
 * Focus/Sever stack math, refund floors and interrupt/sanctuary flags. No
 * Minecraft server or registry bootstrap is required.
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

        // Rear dot inside (-0.60) passes; outside (-0.50) fails, while the
        // attacker is made to face the victim cleanly in both cases.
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
        // Behind the victim, but attacker facing away (yaw 180): dot = -1.
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                180.0f, 0.0, 1.0));
        // Attacker perpendicular to victim (dot = 0) fails the > 0.5 check.
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                90.0f, 0.0, 1.0));
        // 65 degrees off (dot ~0.423 < 0.5) fails the facing check.
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                65.0f, 0.0, 1.0));
        // 45 degrees off (dot ~0.707 > 0.5) passes.
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                45.0f, 0.0, 1.0));
    }

    @Test
    void turnOutYawDeltaWrapsAcrossPlusMinus180() {
        assertEquals(20.0, PhantomBladeWeapon.yawDeltaDegrees(170.0f, -170.0f), EPS);
        assertEquals(-20.0, PhantomBladeWeapon.yawDeltaDegrees(-170.0f, 170.0f), EPS);
        assertEquals(0.0, PhantomBladeWeapon.yawDeltaDegrees(-180.0f, 180.0f), EPS);
        assertEquals(180.0, Math.abs(PhantomBladeWeapon.yawDeltaDegrees(80.0f, -100.0f)), EPS);

        assertFalse(PhantomBladeWeapon.isTurnOutYawDelta(170.0f, -170.0f, 135.0));
        assertFalse(PhantomBladeWeapon.isTurnOutYawDelta(179.0f, -179.0f, 135.0));
        assertFalse(PhantomBladeWeapon.isTurnOutYawDelta(0.0f, 134.9f, 135.0));
        assertTrue(PhantomBladeWeapon.isTurnOutYawDelta(0.0f, 135.0f, 135.0));
        assertTrue(PhantomBladeWeapon.isTurnOutYawDelta(0.0f, -135.0f, 135.0));
        assertTrue(PhantomBladeWeapon.isTurnOutYawDelta(170.0f, -20.0f, 135.0));
    }

    @Test
    void focusBuildsToThreeConsumesAndDecaysPer160Ticks() {
        int focus = 0;
        focus = PhantomBladeWeapon.gainFocusStacks(focus, 3);
        assertEquals(1, focus);
        focus = PhantomBladeWeapon.gainFocusStacks(focus, 3);
        assertEquals(2, focus);
        assertFalse(PhantomBladeWeapon.shouldConsumeFocus(focus, 3));
        focus = PhantomBladeWeapon.gainFocusStacks(focus, 3);
        assertEquals(3, focus);
        assertTrue(PhantomBladeWeapon.shouldConsumeFocus(focus, 3));
        // Stacks cap at 3 and consume resets to 0.
        assertEquals(3, PhantomBladeWeapon.gainFocusStacks(3, 3));
        focus = 0;
        assertEquals(0, focus);

        // Decay: 1 stack per 8s (160t) out of combat.
        assertEquals(3, PhantomBladeWeapon.decayFocusStacks(3, 159L, 160L));
        assertEquals(2, PhantomBladeWeapon.decayFocusStacks(3, 160L, 160L));
        assertEquals(1, PhantomBladeWeapon.decayFocusStacks(3, 320L, 160L));
        assertEquals(0, PhantomBladeWeapon.decayFocusStacks(3, 480L, 160L));
        assertEquals(0, PhantomBladeWeapon.decayFocusStacks(3, 999L, 160L));
        assertEquals(1, PhantomBladeWeapon.decayFocusStacks(1, 159L, 160L));
        assertEquals(0, PhantomBladeWeapon.decayFocusStacks(1, 160L, 160L));
    }

    @Test
    void refundMathHonorsFractionsAndThreeSecondFloor() {
        // 8s remaining at t=0: base kill 25% -> 6s, mythic kill 50% -> 4s.
        assertEquals(6_000L, PhantomBladeWeapon.refundExpiryWithFloor(8_000L, 0L, 0.25, 3));
        assertEquals(4_000L, PhantomBladeWeapon.refundExpiryWithFloor(8_000L, 0L, 0.50, 3));
        // 4s remaining, 50% refund would leave 2s; the 3s floor wins.
        assertEquals(3_000L, PhantomBladeWeapon.refundExpiryWithFloor(4_000L, 0L, 0.50, 3));
        // An already-expired cooldown is untouched.
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(2_500L, 5_000L, 0.50, 3));

        // Perfect Cut "-4s to 3s floor" fraction conversion.
        assertEquals(0.5, PhantomBladeWeapon.refundFractionForSeconds(8, 4.0), EPS);
        assertEquals(0.8, PhantomBladeWeapon.refundFractionForSeconds(5, 4.0), EPS);
        assertEquals(1.0, PhantomBladeWeapon.refundFractionForSeconds(2, 4.0), EPS);
        assertEquals(0.0, PhantomBladeWeapon.refundFractionForSeconds(0, 4.0), EPS);
        // 5s remaining, remove 4s -> refunded 1s, floor raises it to 3s.
        assertEquals(3_000L, PhantomBladeWeapon.refundExpiryWithFloor(
                5_000L, 0L, PhantomBladeWeapon.refundFractionForSeconds(5, 4.0), 3));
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
}
