package com.relicbound.relic.weapon;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure math and state-window checks for the Blight Scythe redesign.
 * No Minecraft server is needed: every exercised helper is deterministic.
 */
class BlightScytheWeaponTest {

    private static final double EPS = 1.0E-4;

    // ------------------------------------------------------------------
    // Tip sweetspot: eye-to-AABB distance >= 2.2b
    // ------------------------------------------------------------------

    @Test
    void tipDistanceIsMeasuredFromEyeToClosestPointOnVictimAabb() {
        Vec3 eye = new Vec3(0.0, 1.6, 0.0);
        // Zombie-sized box: 0.6 wide, 1.8 tall, centred at z=2.5.
        AABB victim = new AABB(-0.3, 0.0, 2.2, 0.3, 1.8, 2.8);

        assertEquals(2.2, BlightScytheWeapon.eyeToAabbDistance(eye, victim), EPS,
                "closest point is the near face at z=2.2, exactly 2.2 blocks from the eye");
        assertTrue(BlightScytheWeapon.isTipSweetspot(eye, victim, 2.2),
                "2.2b is inclusive (>= 2.2b)");

        // Diagonal test: the eye's height is inside the box, so closest corner
        // is (1.5, 1.6, 1.5) at sqrt(4.5) = 2.121b (still inside the sweetspot).
        AABB insideCorner = new AABB(1.5, 0.0, 1.5, 2.1, 1.8, 2.1);
        assertEquals(Math.sqrt(1.5 * 1.5 + 1.5 * 1.5),
                BlightScytheWeapon.eyeToAabbDistance(eye, insideCorner), EPS);
        assertFalse(BlightScytheWeapon.isTipSweetspot(eye, insideCorner, 2.2));

        // Pushed slightly further out on both horizontal axes it crosses 2.2b.
        AABB diagonal = new AABB(1.6, 0.0, 1.6, 2.2, 1.8, 2.2);
        assertEquals(Math.sqrt(1.6 * 1.6 + 1.6 * 1.6),
                BlightScytheWeapon.eyeToAabbDistance(eye, diagonal), EPS);
        assertTrue(BlightScytheWeapon.isTipSweetspot(eye, diagonal, 2.2));

        // Eye inside the bounding box clamps to distance zero.
        AABB enclosing = new AABB(-1.0, 0.0, -1.0, 1.0, 2.0, 1.0);
        assertEquals(0.0, BlightScytheWeapon.eyeToAabbDistance(eye, enclosing), EPS);
    }

    @Test
    void insideTwoPointTwoBlocksIsNotASweetspot() {
        Vec3 eye = new Vec3(0.0, 1.6, 0.0);
        AABB close = new AABB(-0.3, 0.0, 1.8, 0.3, 1.8, 2.4);
        assertEquals(1.8, BlightScytheWeapon.eyeToAabbDistance(eye, close), EPS);
        assertFalse(BlightScytheWeapon.isTipSweetspot(eye, close, 2.2));

        AABB justInside = new AABB(-0.3, 0.0, 2.19, 0.3, 1.8, 2.79);
        assertEquals(2.19, BlightScytheWeapon.eyeToAabbDistance(eye, justInside), EPS);
        assertFalse(BlightScytheWeapon.isTipSweetspot(eye, justInside, 2.2));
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
    // Execute damage curve, boss cap, and 1.5s per-target ICD
    // ------------------------------------------------------------------

    @Test
    void executeDamageCurveMatchesStackTable() {
        assertEquals(2.0f, BlightScytheWeapon.executeDamageForStacks(0), EPS);
        assertEquals(4.0f, BlightScytheWeapon.executeDamageForStacks(1), EPS);
        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(2), EPS);
        assertEquals(7.0f, BlightScytheWeapon.executeDamageForStacks(3), EPS);
        assertEquals(2.0f, BlightScytheWeapon.executeDamageForStacks(-1), EPS);
        assertEquals(7.0f, BlightScytheWeapon.executeDamageForStacks(10), EPS);
    }

    @Test
    void executeDamageIsCappedAtEightAgainstBosses() {
        assertEquals(8.0f, BlightScytheWeapon.capExecuteDamage(12.0f, true, 8.0f), EPS);
        assertEquals(8.0f, BlightScytheWeapon.capExecuteDamage(8.0f, true, 8.0f), EPS);
        assertEquals(7.0f, BlightScytheWeapon.capExecuteDamage(7.0f, true, 8.0f), EPS);
        assertEquals(12.0f, BlightScytheWeapon.capExecuteDamage(12.0f, false, 8.0f), EPS);

        assertEquals(7.0f, BlightScytheWeapon.executeDamageForStacks(3, true, 8.0), EPS);
        assertEquals(5.5f, BlightScytheWeapon.executeDamageForStacks(2, true, 8.0), EPS);
        assertEquals(7.0f, BlightScytheWeapon.executeDamageForStacks(3, false, 8.0), EPS);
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
        // 1.5 + 0.75 + 0.75 + 0.75 = 3.75, the fifth hit only tops up 0.25.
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
    // Advancing catch vs stationary catch
    // ------------------------------------------------------------------

    @Test
    void movingTowardBladeScoresAboveZeroPointZeroEightDot() {
        Vec3 toward = new Vec3(2.0, 0.0, 0.0); // non-unit length must still normalise
        double advancing = BlightScytheWeapon.horizontalTowardsDot(new Vec3(0.25, 0.0, 0.0), toward);
        assertEquals(0.25, advancing, EPS);
        assertTrue(advancing > 0.08);

        // Vertical velocity is ignored; only horizontal player velocity counts.
        double withLift = BlightScytheWeapon.horizontalTowardsDot(new Vec3(0.25, 0.8, 0.0), toward);
        assertEquals(0.25, withLift, EPS);

        double stationary = BlightScytheWeapon.horizontalTowardsDot(new Vec3(0.0, -0.1, 0.0), toward);
        assertEquals(0.0, stationary, EPS);

        double backpedal = BlightScytheWeapon.horizontalTowardsDot(new Vec3(-0.2, 0.0, 0.0), toward);
        assertEquals(-0.2, backpedal, EPS);
    }

    @Test
    void advancingCatchQueuesThirtyFivePercentAndStationaryQueuesFifteenPercent() {
        Vec3 toBlade = new Vec3(0.0, 0.1, 1.6);
        assertEquals(0.35, BlightScytheWeapon.catchRefundFraction(
                new Vec3(0.0, 0.0, 0.28), toBlade, 0.08, 0.35, 0.15), EPS,
                "walking into the returning blade queues the 35% refund");
        assertEquals(0.15, BlightScytheWeapon.catchRefundFraction(
                new Vec3(0.0, 0.0, 0.0), toBlade, 0.08, 0.35, 0.15), EPS,
                "stationary catch queues the 15% refund");
        assertEquals(0.15, BlightScytheWeapon.catchRefundFraction(
                new Vec3(0.0, 0.0, -0.28), toBlade, 0.08, 0.35, 0.15), EPS,
                "backpedaling catch queues the 15% refund");
        // Strictly greater than 0.08 is required.
        assertEquals(0.15, BlightScytheWeapon.catchRefundFraction(
                new Vec3(0.0, 0.0, 0.08), toBlade, 0.08, 0.35, 0.15), EPS);
    }

    // ------------------------------------------------------------------
    // Catch recovery window: 7 ticks, cancelled by hostile damage
    // ------------------------------------------------------------------

    @Test
    void pendingCatchResolvesAfterSevenTicks() {
        long catchTick = 100L;
        BlightScytheWeapon.PendingCatch pending =
                new BlightScytheWeapon.PendingCatch(0.35, catchTick + 7);
        assertEquals(0.0, pending.resolve(catchTick + 6), EPS,
                "refund must wait for the full recovery window");
        assertEquals(0.35, pending.resolve(catchTick + 7), EPS,
                "refund resolves on the 7th tick");
    }

    @Test
    void hostileDamageBeforeResolveTickCancelsPendingRefund() {
        BlightScytheWeapon.PendingCatch pending =
                new BlightScytheWeapon.PendingCatch(0.35, 207L);
        assertTrue(pending.interrupt(204L), "hostile damage inside the window interrupts");
        assertEquals(0.0, pending.resolve(207L), EPS,
                "an interrupted catch must never refund cooldown");
        assertFalse(pending.interrupt(205L), "already-interrupted catch cannot cancel twice");
    }

    @Test
    void damageAtOrAfterResolveTickCannotCancel() {
        BlightScytheWeapon.PendingCatch pending =
                new BlightScytheWeapon.PendingCatch(0.15, 207L);
        assertFalse(pending.interrupt(207L), "at resolveTick the catch already succeeded");
        assertEquals(0.15, pending.resolve(207L), EPS);
    }

    @Test
    void pendingCatchKeepsStationaryFifteenPercentAndAdvancingThirtyFivePercent() {
        BlightScytheWeapon.PendingCatch stationary =
                new BlightScytheWeapon.PendingCatch(0.15, 50L);
        BlightScytheWeapon.PendingCatch advancing =
                new BlightScytheWeapon.PendingCatch(0.35, 50L);
        assertEquals(0.15, stationary.resolve(50L), EPS);
        assertEquals(0.35, advancing.resolve(50L), EPS);
    }
}
