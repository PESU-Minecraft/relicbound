package com.relicbound.relic.weapon;

import com.relicbound.relic.weapon.StormcallerAxeWeapon.ArcBand;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-math tests for the Arcanite Reaper redesign. No Minecraft server or
 * world is required: every rule exercised here lives in a deterministic
 * static helper on {@link StormcallerAxeWeapon}.
 */
class StormcallerAxeWeaponTest {

    private static final double EPS = 1.0E-4;
    private static final long NO_TICK = Long.MIN_VALUE;

    // ------------------------------------------------------------------
    // Storm Charge gain / cap / decay
    // ------------------------------------------------------------------

    @Test
    void chargeCapsAreFiveBaseAndSixMythic() {
        assertEquals(5, StormcallerAxeWeapon.chargeCap(false, 5, 6));
        assertEquals(6, StormcallerAxeWeapon.chargeCap(true, 5, 6));
        assertEquals(5, StormcallerAxeWeapon.BASE_CHARGE_CAP);
        assertEquals(6, StormcallerAxeWeapon.MYTHIC_CHARGE_CAP);
    }

    @Test
    void addChargesClampsToCapAndNeverGoesNegative() {
        assertEquals(1, StormcallerAxeWeapon.addCharges(0, 1, false, 5, 6));
        assertEquals(5, StormcallerAxeWeapon.addCharges(5, 1, false, 5, 6));
        assertEquals(6, StormcallerAxeWeapon.addCharges(5, 1, true, 5, 6));
        assertEquals(6, StormcallerAxeWeapon.addCharges(6, 2, true, 5, 6));
        assertEquals(0, StormcallerAxeWeapon.addCharges(0, -3, false, 5, 6));
        assertEquals(0, StormcallerAxeWeapon.addCharges(-2, 0, false, 5, 6));
        assertEquals(1, StormcallerAxeWeapon.addCharges(-2, 1, false, 5, 6));
    }

    @Test
    void qualifyingHitGrantsOneChargeOrTwoWhenConductiveProcIsReady() {
        assertEquals(1, StormcallerAxeWeapon.grantMeleeCharge(
                0, false, false, false, 1, 1, 5, 6));
        assertEquals(2, StormcallerAxeWeapon.grantMeleeCharge(
                0, false, true, true, 1, 1, 5, 6));
        // Conductive on the target but its 1s per-target ICD is still ticking.
        assertEquals(3, StormcallerAxeWeapon.grantMeleeCharge(
                2, false, true, false, 1, 1, 5, 6));
        // Cap clamps the double gain.
        assertEquals(5, StormcallerAxeWeapon.grantMeleeCharge(
                4, false, true, true, 1, 1, 5, 6));
        assertEquals(6, StormcallerAxeWeapon.grantMeleeCharge(
                5, true, true, true, 1, 1, 5, 6));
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
    void chargeDecaysOnePerFortyTicksAfterOneHundredSixtyIdleTicks() {
        long last = 1000L;
        assertEquals(4, StormcallerAxeWeapon.decayCharges(4, last, last + 159, 160, 40));
        assertEquals(3, StormcallerAxeWeapon.decayCharges(4, last, last + 160, 160, 40));
        assertEquals(3, StormcallerAxeWeapon.decayCharges(4, last, last + 199, 160, 40));
        assertEquals(2, StormcallerAxeWeapon.decayCharges(4, last, last + 200, 160, 40));
        assertEquals(0, StormcallerAxeWeapon.decayCharges(2, last, last + 400, 160, 40));
        assertEquals(0, StormcallerAxeWeapon.decayCharges(0, last, last + 500, 160, 40));
        // No combat timestamp means no decay.
        assertEquals(4, StormcallerAxeWeapon.decayCharges(4, NO_TICK, last + 9999, 160, 40));
        // A clock before the combat timestamp cannot decay anything.
        assertEquals(4, StormcallerAxeWeapon.decayCharges(4, last, last - 5, 160, 40));
    }

    // ------------------------------------------------------------------
    // Conductive
    // ------------------------------------------------------------------

    @Test
    void conductiveExpiryAndPerTargetIcdWork() {
        assertTrue(StormcallerAxeWeapon.isConductive(120, 119));
        assertFalse(StormcallerAxeWeapon.isConductive(120, 120));
        assertFalse(StormcallerAxeWeapon.isConductive(120, 121));

        assertEquals(160L, StormcallerAxeWeapon.conductiveExpiry(100, 60));

        assertTrue(StormcallerAxeWeapon.conductiveProcReady(true, 100, NO_TICK, 20));
        assertTrue(StormcallerAxeWeapon.conductiveProcReady(true, 120, 100, 20));
        assertFalse(StormcallerAxeWeapon.conductiveProcReady(true, 119, 100, 20));
        assertFalse(StormcallerAxeWeapon.conductiveProcReady(false, 120, NO_TICK, 20));
    }

    @Test
    void conductiveBonusIsTenPercentOfBaseWeaponHit() {
        assertEquals(1.1f, StormcallerAxeWeapon.conductiveBonusDamage(11.0f, 0.10), EPS);
        assertEquals(1.2f, StormcallerAxeWeapon.conductiveBonusDamage(12.0f, 0.10), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.conductiveBonusDamage(11.0f, 0.0), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.conductiveBonusDamage(-5.0f, 0.10), EPS);
    }

    // ------------------------------------------------------------------
    // Stormcaller's Arc geometry and charges
    // ------------------------------------------------------------------

    @Test
    void arcBandClassificationMatchesInnerAndOuterBoundaries() {
        assertEquals(ArcBand.INNER,
                StormcallerAxeWeapon.classifyArcBand(0.0, 2.2, 4.0));
        assertEquals(ArcBand.INNER,
                StormcallerAxeWeapon.classifyArcBand(2.2, 2.2, 4.0));
        assertEquals(ArcBand.OUTER,
                StormcallerAxeWeapon.classifyArcBand(2.2001, 2.2, 4.0));
        assertEquals(ArcBand.OUTER,
                StormcallerAxeWeapon.classifyArcBand(4.0, 2.2, 4.0));
        assertEquals(ArcBand.NONE,
                StormcallerAxeWeapon.classifyArcBand(4.0001, 2.2, 4.0));
        assertEquals(ArcBand.OUTER,
                StormcallerAxeWeapon.classifyArcBand(4.5, 2.2, 4.5));
        assertEquals(ArcBand.NONE,
                StormcallerAxeWeapon.classifyArcBand(-1.0, 2.2, 4.0));
    }

    @Test
    void arcRangeExtendsTo4_5OnlyAtFullSixMythicCharges() {
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(3, false, 6, 4.0, 4.5), EPS);
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(5, false, 6, 4.0, 4.5), EPS);
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(3, true, 6, 4.0, 4.5), EPS);
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(5, true, 6, 4.0, 4.5), EPS);
        assertEquals(4.5, StormcallerAxeWeapon.arcRange(6, true, 6, 4.0, 4.5), EPS);
        // Base relic never reaches the mythic full-charge override.
        assertEquals(4.0, StormcallerAxeWeapon.arcRange(6, false, 6, 4.0, 4.5), EPS);
    }

    @Test
    void arcDamageBonusesMatchTenAndFortyPercentValues() {
        assertEquals(1.1f, StormcallerAxeWeapon.arcBonusDamage(
                ArcBand.INNER, false, 1.1, 1.2, 4.4, 4.8), EPS);
        assertEquals(1.2f, StormcallerAxeWeapon.arcBonusDamage(
                ArcBand.INNER, true, 1.1, 1.2, 4.4, 4.8), EPS);
        assertEquals(4.4f, StormcallerAxeWeapon.arcBonusDamage(
                ArcBand.OUTER, false, 1.1, 1.2, 4.4, 4.8), EPS);
        assertEquals(4.8f, StormcallerAxeWeapon.arcBonusDamage(
                ArcBand.OUTER, true, 1.1, 1.2, 4.4, 4.8), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.arcBonusDamage(
                ArcBand.NONE, true, 1.1, 1.2, 4.4, 4.8), EPS);
    }

    @Test
    void frontalArcIs120DegreesAndRangeInclusive() {
        double cone = Math.toRadians(120.0);
        // Facing +X.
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
        // Full Mythic 6-charge range reaches 4.5b.
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 1, 0, 4.5, 0.0, 4.5, cone));
        // Unnormalised look direction still works.
        assertTrue(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 5, 0, 2.0, 0.0, 4.0, cone));
        // Degenerate look fails closed.
        assertFalse(StormcallerAxeWeapon.inFrontalCone(
                0, 0, 0, 0, 2.0, 0.0, 4.0, cone));
    }

    @Test
    void arcChargeSpendingRefundsOuterSweetspotAndChargesOnlyOneOnWhiff() {
        assertEquals(0, StormcallerAxeWeapon.resolveArcChargeCost(
                3, true, false, 3, 1, 1));
        assertEquals(1, StormcallerAxeWeapon.resolveArcChargeCost(
                3, true, true, 3, 1, 1));
        assertEquals(3, StormcallerAxeWeapon.resolveArcChargeCost(
                5, true, true, 3, 1, 1));
        assertEquals(2, StormcallerAxeWeapon.resolveArcChargeCost(
                3, false, false, 3, 1, 1));
        assertEquals(0, StormcallerAxeWeapon.resolveArcChargeCost(
                0, false, false, 3, 1, 1));
        assertEquals(2, StormcallerAxeWeapon.resolveArcChargeCost(
                5, true, false, 3, 1, 1));
    }

    @Test
    void aimLineNotificationOnlyHitsTargetsNearTheAimLine() {
        assertTrue(StormcallerAxeWeapon.nearAimLine(
                0, 0, 1, 0, 8.0, 1.5, 10.0, 2.0));
        assertFalse(StormcallerAxeWeapon.nearAimLine(
                0, 0, 1, 0, 8.0, 2.5, 10.0, 2.0));
        assertFalse(StormcallerAxeWeapon.nearAimLine(
                0, 0, 1, 0, -1.0, 0.0, 10.0, 2.0));
        assertFalse(StormcallerAxeWeapon.nearAimLine(
                0, 0, 1, 0, 11.0, 0.0, 10.0, 2.0));
    }

    // ------------------------------------------------------------------
    // Chain Tempest scaling and 60% chain falloff
    // ------------------------------------------------------------------

    @Test
    void tempestPrimaryScalesTwoPlusOnePointFourPerBankedCharge() {
        assertEquals(2.0f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 0), EPS);
        assertEquals(3.4f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 1), EPS);
        assertEquals(6.2f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 3), EPS);
        assertEquals(9.0f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 5), EPS);
        assertEquals(10.4f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 6), EPS);
        // Negative banked charges are treated as zero.
        assertEquals(2.0f, StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, -4), EPS);
    }

    @Test
    void tempestTargetCountIsOnePlusHalfChargesCappedAtThreeOrFour() {
        assertEquals(1, StormcallerAxeWeapon.tempestMaxTargets(0, false, 3, 4));
        assertEquals(1, StormcallerAxeWeapon.tempestMaxTargets(1, false, 3, 4));
        assertEquals(2, StormcallerAxeWeapon.tempestMaxTargets(2, false, 3, 4));
        assertEquals(2, StormcallerAxeWeapon.tempestMaxTargets(3, false, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.tempestMaxTargets(4, false, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.tempestMaxTargets(5, false, 3, 4));
        assertEquals(4, StormcallerAxeWeapon.tempestMaxTargets(6, true, 3, 4));
        assertEquals(3, StormcallerAxeWeapon.tempestMaxTargets(6, false, 3, 4));
        assertEquals(1, StormcallerAxeWeapon.tempestMaxTargets(0, true, 3, 4));
    }

    @Test
    void tempestChainsDealSixtyPercentOfPrimaryDamage() {
        float primary = StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 6);
        assertEquals(6.24f, StormcallerAxeWeapon.tempestChainDamage(primary, 0.60), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.tempestChainDamage(-1.0f, 0.60), EPS);
        // Falloff is clamped to [0, 1].
        assertEquals(10.4f, StormcallerAxeWeapon.tempestChainDamage(primary, 2.0), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.tempestChainDamage(primary, -0.5), EPS);
    }

    @Test
    void tempestWhiffPreservesChargesAndMythicAtLeastTwo() {
        assertEquals(4, StormcallerAxeWeapon.chargesAfterTempestWhiff(4, false, 2));
        assertEquals(1, StormcallerAxeWeapon.chargesAfterTempestWhiff(1, false, 2));
        assertEquals(0, StormcallerAxeWeapon.chargesAfterTempestWhiff(0, false, 2));
        assertEquals(5, StormcallerAxeWeapon.chargesAfterTempestWhiff(5, true, 2));
        assertEquals(2, StormcallerAxeWeapon.chargesAfterTempestWhiff(1, true, 2));
        assertEquals(0, StormcallerAxeWeapon.chargesAfterTempestWhiff(0, true, 2));
    }

    // ------------------------------------------------------------------
    // Mythic Afterstorm window / damage
    // ------------------------------------------------------------------

    @Test
    void afterstormWindowLastsFortyTicksFromLanding() {
        long end = StormcallerAxeWeapon.afterstormWindowEnd(100, 40);
        assertEquals(140L, end);
        assertTrue(StormcallerAxeWeapon.afterstormActive(end, 100));
        assertTrue(StormcallerAxeWeapon.afterstormActive(end, 101));
        assertTrue(StormcallerAxeWeapon.afterstormActive(end, 139));
        assertFalse(StormcallerAxeWeapon.afterstormActive(end, 140));
        assertFalse(StormcallerAxeWeapon.afterstormActive(end, 141));
    }

    @Test
    void afterstormDealsFiftyPercentOfChainTempestPrimary() {
        float primary = StormcallerAxeWeapon.tempestPrimaryDamage(2.0, 1.4, 5);
        assertEquals(4.5f, StormcallerAxeWeapon.afterstormDamage(primary, 0.50), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.afterstormDamage(0.0f, 0.50), EPS);
        assertEquals(0.0f, StormcallerAxeWeapon.afterstormDamage(primary, 0.0), EPS);
    }

    // ------------------------------------------------------------------
    // Status line
    // ------------------------------------------------------------------

    @Test
    void statusLineShowsPipsChargesPrimedFullAndAfterstormReady() {
        String zero = StormcallerAxeWeapon.formatStatus(0, false, 5, 6, false);
        assertTrue(zero.contains("0/5"));
        assertFalse(zero.contains("PRIMED"));
        assertFalse(zero.contains("STORM FULL"));
        assertFalse(zero.contains("Afterstorm"));

        String primed = StormcallerAxeWeapon.formatStatus(3, false, 5, 6, false);
        assertTrue(primed.contains("3/5"));
        assertTrue(primed.contains("PRIMED"));
        assertFalse(primed.contains("STORM FULL"));

        String full = StormcallerAxeWeapon.formatStatus(5, false, 5, 6, false);
        assertTrue(full.contains("5/5"));
        assertTrue(full.contains("PRIMED"));
        assertTrue(full.contains("STORM FULL"));

        String mythic = StormcallerAxeWeapon.formatStatus(6, true, 5, 6, true);
        assertTrue(mythic.contains("6/6"));
        assertTrue(mythic.contains("PRIMED"));
        assertTrue(mythic.contains("STORM FULL"));
        assertTrue(mythic.contains("Afterstorm READY"));

        // Base relic never shows the Mythic recast tag.
        String baseWithFlag = StormcallerAxeWeapon.formatStatus(5, false, 5, 6, true);
        assertFalse(baseWithFlag.contains("Afterstorm READY"));
    }
}
