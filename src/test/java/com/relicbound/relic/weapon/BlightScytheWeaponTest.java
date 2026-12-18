package com.relicbound.relic.weapon;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure math and state-window checks for the simplified Blight Scythe redesign.
 */
class BlightScytheWeaponTest {

    private static final double EPS = 1.0E-4;

    // ------------------------------------------------------------------
    // Tip sweetspot: eye-to-AABB distance >= 2.0b
    // ------------------------------------------------------------------

    @Test
    void tipDistanceIsMeasuredFromEyeToClosestPointOnVictimAabb() {
        assertEquals(2.0, BlightScytheWeapon.tipMinDistance(), EPS);
        Vec3 eye = new Vec3(0.0, 1.6, 0.0);
        AABB victim = new AABB(-0.3, 0.0, 2.0, 0.3, 1.8, 2.6);

        assertEquals(2.0, BlightScytheWeapon.eyeToAabbDistance(eye, victim), EPS,
                "closest point is the near face at z=2.0, exactly 2.0 blocks from the eye");
        assertTrue(BlightScytheWeapon.isTipSweetspot(eye, victim, 2.0),
                "2.0b is inclusive (>= 2.0b)");

        AABB diagonal = new AABB(1.6, 0.0, 1.6, 2.2, 1.8, 2.2);
        assertEquals(Math.sqrt(1.6 * 1.6 + 1.6 * 1.6),
                BlightScytheWeapon.eyeToAabbDistance(eye, diagonal), EPS);
        assertTrue(BlightScytheWeapon.isTipSweetspot(eye, diagonal, 2.0));

        AABB enclosing = new AABB(-1.0, 0.0, -1.0, 1.0, 2.0, 1.0);
        assertEquals(0.0, BlightScytheWeapon.eyeToAabbDistance(eye, enclosing), EPS);
    }

    @Test
    void insideTwoBlocksIsNotASweetspot() {
        Vec3 eye = new Vec3(0.0, 1.6, 0.0);
        AABB close = new AABB(-0.3, 0.0, 1.8, 0.3, 1.8, 2.4);
        assertEquals(1.8, BlightScytheWeapon.eyeToAabbDistance(eye, close), EPS);
        assertFalse(BlightScytheWeapon.isTipSweetspot(eye, close, 2.0));

        AABB justInside = new AABB(-0.3, 0.0, 1.99, 0.3, 1.8, 2.59);
        assertEquals(1.99, BlightScytheWeapon.eyeToAabbDistance(eye, justInside), EPS);
        assertFalse(BlightScytheWeapon.isTipSweetspot(eye, justInside, 2.0));
    }

    // ------------------------------------------------------------------
    // Blight stack threshold scaling: 25% -> 29% -> 33% -> 37%
    // ------------------------------------------------------------------

    @Test
    void executeThresholdScalesFourPercentPerBlightStack() {
        assertEquals(0.25f, BlightScytheWeapon.executeThreshold(0), EPS);
        assertEquals(0.29f, BlightScytheWeapon.executeThreshold(1), EPS);
        assertEquals(0.33f, BlightScytheWeapon.executeThreshold(2), EPS);
        assertEquals(0.37f, BlightScytheWeapon.executeThreshold(3), EPS);
    }

    @Test
    void executeThresholdClampsOutOfRangeStacks() {
        assertEquals(0.25f, BlightScytheWeapon.executeThreshold(-4), EPS);
        assertEquals(0.37f, BlightScytheWeapon.executeThreshold(99), EPS);
    }

    // ------------------------------------------------------------------
    // Execute damage curve 2.5 / 3.5 / 4.5 / 5.5, boss cap 7.0, 1.5s ICD
    // ------------------------------------------------------------------

    @Test
    void executeDamageCurveMatchesStackTable() {
        assertEquals(2.5f, BlightScytheWeapon.executeDamageForStacks(0), EPS);
        assertEquals(3.5f, BlightScytheWeapon.executeDamageForStacks(1), EPS);
        assertEquals(4.5f, BlightScytheWeapon.executeDamageForStacks(2), EPS);
        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(3), EPS);
        assertEquals(2.5f, BlightScytheWeapon.executeDamageForStacks(-1), EPS);
        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(10), EPS);
    }

    @Test
    void executeDamageIsCappedAtSevenAgainstBosses() {
        assertEquals(7.0f, BlightScytheWeapon.capExecuteDamage(12.0f, true, 7.0f), EPS);
        assertEquals(7.0f, BlightScytheWeapon.capExecuteDamage(7.0f, true, 7.0f), EPS);
        assertEquals(5.5f, BlightScytheWeapon.capExecuteDamage(5.5f, true, 7.0f), EPS);
        assertEquals(12.0f, BlightScytheWeapon.capExecuteDamage(12.0f, false, 7.0f), EPS);

        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(3, true, 7.0), EPS);
        assertEquals(4.5f, BlightScytheWeapon.executeDamageForStacks(2, true, 7.0), EPS);
        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(3, false, 7.0), EPS);
    }

    @Test
    void executeIcdIsFifteenHundredMillisecondsPerTarget() {
        assertTrue(BlightScytheWeapon.executeReady(5_000L, null, 1_500L));
        assertFalse(BlightScytheWeapon.executeReady(6_499L, 5_000L, 1_500L),
                "1499ms after the last execute is still on cooldown");
        assertTrue(BlightScytheWeapon.executeReady(6_500L, 5_000L, 1_500L),
                "1500ms unlocks the per-target execute ICD");
    }

    // ------------------------------------------------------------------
    // Return-only heal: 1.5 first, +0.75 extra, capped at 4.0
    // ------------------------------------------------------------------

    @Test
    void returnHealStartsAtOnePointFiveAndAddsPointSevenFivePerExtraTarget() {
        assertEquals(1.5f, BlightScytheWeapon.returnHealAmount(true, 0.0f, 1.5, 0.75, 4.0), EPS);
        assertEquals(0.75f, BlightScytheWeapon.returnHealAmount(false, 1.5f, 1.5, 0.75, 4.0), EPS);
        assertEquals(0.75f, BlightScytheWeapon.returnHealAmount(false, 2.25f, 1.5, 0.75, 4.0), EPS);
        assertEquals(0.75f, BlightScytheWeapon.returnHealAmount(false, 3.0f, 1.5, 0.75, 4.0), EPS);
    }

    @Test
    void returnHealNeverExceedsFourPointZeroPerThrow() {
        float healed = 0.0f;
        boolean first = true;
        for (int i = 0; i < 12; i++) {
            float amount = BlightScytheWeapon.returnHealAmount(first, healed, 1.5, 0.75, 4.0);
            healed += amount;
            first = false;
        }
        assertEquals(4.0f, healed, EPS);
        assertEquals(0.0f, BlightScytheWeapon.returnHealAmount(false, 4.0f, 1.5, 0.75, 4.0), EPS);
        assertEquals(0.25f, BlightScytheWeapon.returnHealAmount(false, 3.75f, 1.5, 0.75, 4.0), EPS);
    }

    // ------------------------------------------------------------------
    // Return speed ramp: 1.4 -> 2.2 blocks/tick over max 14 ticks
    // ------------------------------------------------------------------

    @Test
    void returnSpeedAcceleratesLinearlyFromOnePointFourToTwoPointTwo() {
        assertEquals(1.4, BlightScytheWeapon.returnSpeedForTick(1, 1.4, 2.2, 14), EPS);
        assertEquals(2.2, BlightScytheWeapon.returnSpeedForTick(14, 1.4, 2.2, 14), EPS);
        assertEquals(1.4 + 0.8 * (7.0 / 13.0),
                BlightScytheWeapon.returnSpeedForTick(8, 1.4, 2.2, 14), EPS);

        double previous = Double.NEGATIVE_INFINITY;
        for (int tick = 1; tick <= 14; tick++) {
            double speed = BlightScytheWeapon.returnSpeedForTick(tick, 1.4, 2.2, 14);
            assertTrue(speed >= previous, "speed must never decrease on tick " + tick);
            assertTrue(speed >= 1.4 - EPS && speed <= 2.2 + EPS,
                    "speed must stay inside the 1.4..2.2 range on tick " + tick);
            previous = speed;
        }
        assertEquals(1.4, BlightScytheWeapon.returnSpeedForTick(0, 1.4, 2.2, 14), EPS);
        assertEquals(2.2, BlightScytheWeapon.returnSpeedForTick(99, 1.4, 2.2, 14), EPS);
    }

    // ------------------------------------------------------------------
    // Simplified boomerang timing & crisp 30% catch refund
    // ------------------------------------------------------------------

    @Test
    void boomerangUsesFourTickWindupFiveTickApex() {
        assertEquals(4, BlightScytheWeapon.windupTicksFor());
        assertEquals(5, BlightScytheWeapon.apexTicksFor());
    }

    @Test
    void flightLockCeilingCoversFullBoomerangTripPlusSafetyMargin() {
        assertEquals(4 + 9 + 5 + 14 + 10, BlightScytheWeapon.maxFlightLockTicksFor());
        assertEquals(42, BlightScytheWeapon.maxFlightLockTicksFor());
        assertEquals(30, BlightScytheWeapon.maxFlightLockTicks(1, 10, 2, 7));
        assertEquals(1, BlightScytheWeapon.maxFlightLockTicks(0, 0, 0, -50));
    }

    @Test
    void catchRefundIsFlatTwentyFivePercentWithoutAdvancingSplit() {
        assertEquals(0.25, BlightScytheWeapon.catchRefundFraction(), EPS);
    }

    @Test
    void sweptSegmentCatchGraceDetectsFastPassThrough() {
        Vec3 player = new Vec3(0.0, 1.0, 0.0);
        // Return segment passes within ~0.5b of the player even though endpoints are far.
        Vec3 a = new Vec3(-3.0, 1.0, 0.5);
        Vec3 b = new Vec3(3.0, 1.0, 0.5);
        assertEquals(0.5, BlightScytheWeapon.distancePointToSegment(player, a, b), EPS);
        assertTrue(BlightScytheWeapon.distancePointToSegment(player, a, b) <= 1.6);

        Vec3 farA = new Vec3(-3.0, 1.0, 4.0);
        Vec3 farB = new Vec3(3.0, 1.0, 4.0);
        assertEquals(4.0, BlightScytheWeapon.distancePointToSegment(player, farA, farB), EPS);
        assertFalse(BlightScytheWeapon.distancePointToSegment(player, farA, farB) <= 1.6);
    }
}
