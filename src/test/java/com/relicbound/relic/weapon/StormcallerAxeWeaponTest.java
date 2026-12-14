package com.relicbound.relic.weapon;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-math tests for the simplified Arcanite Reaper rules. No Minecraft
 * server or world is required: every rule exercised here lives in a
 * deterministic static helper on {@link StormcallerAxeWeapon}.
 */
class StormcallerAxeWeaponTest {

    private static final double EPS = 1.0E-4;
    private static final long NO_TICK = Long.MIN_VALUE;

    @Test
    void chargeCapsAreThreeBaseAndFourMythic() {
        assertEquals(3, StormcallerAxeWeapon.chargeCap(false, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.chargeCap(true, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.BASE_CHARGE_CAP);
        assertEquals(4, StormcallerAxeWeapon.MYTHIC_CHARGE_CAP);
    }

    @Test
    void addChargesClampsToCapAndNeverGoesNegative() {
        assertEquals(1, StormcallerAxeWeapon.addCharges(0, 1, false, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.addCharges(3, 1, false, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.addCharges(3, 1, true, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.addCharges(4, 2, true, 3, 4));
        assertEquals(0, StormcallerAxeWeapon.addCharges(0, -3, false, 3, 4));
        assertEquals(0, StormcallerAxeWeapon.addCharges(-2, 0, false, 3, 4));
        assertEquals(1, StormcallerAxeWeapon.addCharges(-2, 1, false, 3, 4));
    }

    @Test
    void qualifyingMeleeRespectsStrengthGateAndEightTickWindow() {
        assertTrue(StormcallerAxeWeapon.qualifyingMeleeHit(
                0.85f, 100, NO_TICK, 0.85, 8));
        assertTrue(StormcallerAxeWeapon.qualifyingMeleeHit(
                1.0f, 100, 92, 0.85, 8));
        assertFalse(StormcallerAxeWeapon.qualifyingMeleeHit(
                0.84f, 100, NO_TICK, 0.85, 8));
        assertFalse(StormcallerAxeWeapon.qualifyingMeleeHit(
                1.0f, 100, 93, 0.85, 8));
        assertFalse(StormcallerAxeWeapon.qualifyingMeleeHit(
                Float.NaN, 100, NO_TICK, 0.85, 8));
    }

    @Test
    void chargeDecaysCleanlyAfterTenSecondsOutOfCombat() {
        long last = 1000L;
        assertEquals(3, StormcallerAxeWeapon.decayCharges(3, last, last + 199, 200));
        assertEquals(0, StormcallerAxeWeapon.decayCharges(3, last, last + 200, 200));
        assertEquals(0, StormcallerAxeWeapon.decayCharges(1, last, last + 999, 200));
        assertEquals(0, StormcallerAxeWeapon.decayCharges(0, last, last + 500, 200));
        // No combat timestamp means no decay; a backwards clock cannot decay.
        assertEquals(3, StormcallerAxeWeapon.decayCharges(3, NO_TICK, last + 9999, 200));
        assertEquals(3, StormcallerAxeWeapon.decayCharges(3, last, last - 5, 200));
    }

    @Test
    void frontalArcIs120DegreesAndRangeInclusive() {
        double cone = Math.toRadians(120.0);
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, 4.0, 0.0, 4.0, cone));
        double edgeX = Math.cos(Math.toRadians(60.0)) * 4.0;
        double edgeZ = Math.sin(Math.toRadians(60.0)) * 4.0;
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, edgeX, edgeZ, 4.0, cone));
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, edgeX, -edgeZ, 4.0, cone));
        double outsideAngle = Math.toRadians(61.0);
        assertFalse(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, Math.cos(outsideAngle) * 3.0,
                Math.sin(outsideAngle) * 3.0, 4.0, cone));
        assertFalse(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, -1.0, 0.0, 4.0, cone));
        assertFalse(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, 4.5, 0.0, 4.0, cone));
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, 4.5, 0.0, 4.5, cone));
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 5, 0, 2.0, 0.0, 4.0, cone));
        assertFalse(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 0, 0, 2.0, 0.0, 4.0, cone));
    }

    @Test
    void arcRangeExtendsTo4_5OnlyAtFullFourMythicCharges() {
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(3, false, 4, 4.0, 4.5), EPS);
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(3, true, 4, 4.0, 4.5), EPS);
        assertEquals(4.5, StormcallerAxeWeapon.arcRange(4, true, 4, 4.0, 4.5), EPS);
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(4, false, 4, 4.0, 4.5), EPS);
    }

    @Test
    void tempestPrimaryScalesThreePlusOnePointFivePerBankedCharge() {
        assertEquals(3.0f, StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 0), EPS);
        assertEquals(4.5f, StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 1), EPS);
        assertEquals(7.5f, StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 3), EPS);
        assertEquals(9.0f, StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 4), EPS);
        assertEquals(3.0f, StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, -4), EPS);
    }

    @Test
    void tempestTargetCapIsThreeBaseAndFourMythic() {
        assertEquals(3, StormcallerAxeWeapon.tempestMaxTargets(0, false, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.tempestMaxTargets(3, false, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.tempestMaxTargets(0, true, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.tempestMaxTargets(4, true, 3, 4));
    }

    @Test
    void tempestChainsDealSixtyPercentOfPrimaryDamage() {
        float primary = StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 3);
        assertEquals(4.5f, StormcallerAxeWeapon.tempestChainDamage(primary, 0.60), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.tempestChainDamage(-1.0f, 0.60), EPS);
        assertEquals(7.5f, StormcallerAxeWeapon.tempestChainDamage(primary, 2.0), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.tempestChainDamage(primary, -0.5), EPS);
    }

    @Test
    void tempestWhiffNeverMintsChargesAndClampsToCap() {
        assertEquals(1, StormcallerAxeWeapon.chargesAfterTempestWhiff(1, 4));
        assertEquals(0, StormcallerAxeWeapon.chargesAfterTempestWhiff(0, 4));
        assertEquals(4, StormcallerAxeWeapon.chargesAfterTempestWhiff(5, 4));
        assertEquals(3, StormcallerAxeWeapon.chargesAfterTempestWhiff(3, 3));
        assertEquals(0, StormcallerAxeWeapon.chargesAfterTempestWhiff(-2, 4));
    }

    @Test
    void afterstormWindowLastsThreeSecondsFromLanding() {
        long end = StormcallerAxeWeapon.afterstormWindowEnd(100, 60);
        assertEquals(160L, end);
        assertTrue(StormcallerAxeWeapon.afterstormActive(end, 100));
        assertTrue(StormcallerAxeWeapon.afterstormActive(end, 159));
        assertFalse(StormcallerAxeWeapon.afterstormActive(end, 160));
        assertFalse(StormcallerAxeWeapon.afterstormActive(end, 161));
    }

    @Test
    void afterstormDealsFiftyPercentOfChainTempestPrimary() {
        float primary = StormcallerAxeWeapon.tempestPrimaryDamage(3.0, 1.5, 4);
        assertEquals(4.5f, StormcallerAxeWeapon.afterstormDamage(primary, 0.50), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.afterstormDamage(0.0f, 0.50), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.afterstormDamage(primary, 0.0), EPS);
    }

    @Test
    void statusLineShowsPipsChargesPrimedFullAndAfterstormReady() {
        String zero = StormcallerAxeWeapon.formatStatus(0, false, 3, 4, false);
        assertTrue(zero.contains("0/3"));
        assertFalse(zero.contains("PRIMED"));
        assertFalse(zero.contains("STORM FULL"));
        assertFalse(zero.contains("Afterstorm"));

        String partial = StormcallerAxeWeapon.formatStatus(2, false, 3, 4, false);
        assertTrue(partial.contains("2/3"));
        assertFalse(partial.contains("PRIMED"));

        String full = StormcallerAxeWeapon.formatStatus(3, false, 3, 4, false);
        assertTrue(full.contains("3/3"));
        assertTrue(full.contains("PRIMED"));
        assertTrue(full.contains("STORM FULL"));

        String mythicPartial = StormcallerAxeWeapon.formatStatus(3, true, 3, 4, false);
        assertTrue(mythicPartial.contains("3/4"));
        assertFalse(mythicPartial.contains("PRIMED"));

        String mythic = StormcallerAxeWeapon.formatStatus(4, true, 3, 4, true);
        assertTrue(mythic.contains("4/4"));
        assertTrue(mythic.contains("PRIMED"));
        assertTrue(mythic.contains("STORM FULL"));
        assertTrue(mythic.contains("Afterstorm READY"));

        String baseWithFlag = StormcallerAxeWeapon.formatStatus(3, false, 3, 4, true);
        assertFalse(baseWithFlag.contains("Afterstorm READY"));
    }
}
