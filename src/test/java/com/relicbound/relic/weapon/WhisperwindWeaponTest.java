package com.relicbound.relic.weapon;

import com.relicbound.util.CooldownMath;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-logic checks for the redesigned Whisperwind ("Gae Bolg"): dead-zone
 * gate, horizontal-only Momentum, third-hit lunge / Counter-Thrust, pin shield
 * fallback and javelin/zip cooldown outcomes.
 */
class WhisperwindWeaponTest {
    private static final double EPS = 1.0E-6;

    private static final Vec3 FEET = new Vec3(0.0, 64.0, 0.0);
    private static final Vec3 EYE = new Vec3(0.0, 65.62, 0.0);

    // ------------------------------------------------------------------
    // 1.2b dead-zone gate + third-hit lunge
    // ------------------------------------------------------------------

    @Test
    void deadZoneGateBlocksInsideOnePointTwoAndAllowsOutside() {
        assertEquals(1.2, WhisperwindWeapon.deadZoneRadius(), EPS);
        Vec3 close = new Vec3(1.15, 65.0, 0.0);
        Vec3 edge = new Vec3(1.2, 65.0, 0.0);
        Vec3 far = new Vec3(1.25, 65.0, 0.0);
        assertTrue(WhisperwindWeapon.isInsideDeadZone(FEET, EYE, close));
        assertFalse(WhisperwindWeapon.isInsideDeadZone(FEET, EYE, edge),
                "exactly 1.2b is a valid spear point hit");
        assertTrue(WhisperwindWeapon.isOutsideDeadZone(FEET, EYE, far));
    }

    @Test
    void deadZoneHitGrantsNoBonusNoCounterAndResetsCombo() {
        var mom = new WhisperwindWeapon.MomentumState();
        mom.stacks = 3;
        var combo = new WhisperwindWeapon.ComboState();
        combo.hits = 2;
        Vec3 close = new Vec3(1.1, 65.0, 0.0);
        var plan = WhisperwindWeapon.planMeleeHit(mom, combo, 100L, FEET, EYE, close);
        assertTrue(plan.deadZone());
        assertEquals(0.0f, plan.bonusDamage());
        assertFalse(plan.counterThrust());
        assertFalse(plan.lunge());
        assertEquals(3, plan.momentumStacksAfter());
        assertEquals(0, combo.hits, "dead-zone hit must break the consecutive combo");
    }

    @Test
    void thirdConsecutiveValidHitLungesWithRecoveryAndMomentum() {
        var mom = new WhisperwindWeapon.MomentumState();
        var combo = new WhisperwindWeapon.ComboState();
        Vec3 far = new Vec3(0.0, 65.0, 3.0);
        var p1 = WhisperwindWeapon.planMeleeHit(mom, combo, 100L, FEET, EYE, far);
        assertFalse(p1.lunge());
        var p2 = WhisperwindWeapon.planMeleeHit(mom, combo, 101L, FEET, EYE, far);
        assertFalse(p2.lunge());
        var p3 = WhisperwindWeapon.planMeleeHit(mom, combo, 102L, FEET, EYE, far);
        assertTrue(p3.lunge());
        assertEquals(1.0f, p3.lungeDamage(), 1.0E-4f);
        assertEquals(4, p3.recoveryTicks());
        assertEquals(WhisperwindWeapon.thirdHitRecoveryTicks(), p3.recoveryTicks());
        // Hit 1 granted one stack; hits 2-3 were inside the 10t gain ICD; the
        // lunge itself adds its own stack.
        assertEquals(2, mom.stacks);
    }

    // ------------------------------------------------------------------
    // Passive Momentum (0-3)
    // ------------------------------------------------------------------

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
    void counterThrustConsumesThreeStacksOnNextValidHit() {
        var mom = new WhisperwindWeapon.MomentumState();
        mom.stacks = 3;
        var combo = new WhisperwindWeapon.ComboState();
        Vec3 far = new Vec3(0.0, 65.0, 3.0);
        var plan = WhisperwindWeapon.planMeleeHit(mom, combo, 200L, FEET, EYE, far);
        assertFalse(plan.deadZone());
        assertTrue(plan.counterThrust());
        assertEquals(3.5f, plan.bonusDamage(), 1.0E-4f); // 3 * 0.5 + 2.0
        assertEquals(0, mom.stacks, "Counter-Thrust consumes all 3 stacks");
        assertFalse(plan.lunge());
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
    // Javelin pin outcomes
    // ------------------------------------------------------------------

    @Test
    void shieldBlockedEntityHitFallsBackToFiftyTickTerrainPin() {
        var normal = WhisperwindWeapon.resolvePinOutcome(false);
        assertEquals(WhisperwindWeapon.PinOutcome.ENTITY_PIN, normal);
        assertEquals(30, WhisperwindWeapon.pinDurationTicks(normal));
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
        assertEquals(12, WhisperwindWeapon.fullCooldownSeconds());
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
        assertEquals(12, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(escape)), now));
        assertEquals(10, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(combat)), now));
        assertEquals(8, CooldownMath.remainingSeconds(
                CooldownMath.refund(until, now, WhisperwindWeapon.arrivalRefundFraction(impale)), now));
    }

    @Test
    void whiffAndPinnedExpiryFloorCooldownToThreeSeconds() {
        long now = 500_000L;
        long until = now + 12_000L;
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
        assertEquals(6, WhisperwindWeapon.landingRecoveryTicks());
    }

    @Test
    void zipSpeedBoundsRootedGateAndJavelinConstants() {
        assertEquals(1.6, WhisperwindWeapon.zipSpeedForDistance(0.1), EPS);
        assertEquals(2.4, WhisperwindWeapon.zipSpeedForDistance(100.0), EPS);
        assertEquals("Rooted — cannot zip!", WhisperwindWeapon.ROOTED_MESSAGE);
        assertEquals("Too close — use the point", WhisperwindWeapon.TOO_CLOSE_MESSAGE);
        assertTrue(WhisperwindWeapon.isZipBlocked(true, false));
        assertTrue(WhisperwindWeapon.isZipBlocked(false, true));
        assertFalse(WhisperwindWeapon.isZipBlocked(false, false));
        assertEquals(6, WhisperwindWeapon.windupTicks());
        assertEquals(8, WhisperwindWeapon.javelinFlightTicks());
        assertEquals(2.2, WhisperwindWeapon.javelinFlightSpeed(), EPS);
        assertEquals(0.45, WhisperwindWeapon.javelinSubstep(), EPS);
    }
}
