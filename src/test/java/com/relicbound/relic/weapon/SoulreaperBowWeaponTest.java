package com.relicbound.relic.weapon;

import com.relicbound.relic.weapon.SoulreaperBowWeapon.DrawProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit checks for the simplified 5-second-rule Soulreaper Bow:
 * snap vs full draw, single-stack mark detonation, cross-archer detonation,
 * wall attenuation / blast stopping, Piercer telegraph and Licht speed.
 */
class SoulreaperBowWeaponTest {

    @Test
    void snapShotsAreVanillaAndFullDrawAlwaysAppliesOneMark() {
        DrawProfile snap = SoulreaperBowWeapon.drawProfile(10);
        assertTrue(snap.pull() < 0.85f);
        assertEquals(0, snap.marksToApply());
        assertFalse(snap.detonateAllowed());
        assertTrue(snap.cannotMark());
        assertEquals(1.0, snap.velocityScale(), 1.0E-9);

        DrawProfile justBelowFull = SoulreaperBowWeapon.drawProfile(17);
        assertTrue(justBelowFull.pull() < 0.85f);
        assertEquals(0, justBelowFull.marksToApply());
        assertFalse(justBelowFull.detonateAllowed());

        // Full Draw starts at held tick 18 (pull ~0.87) and has no perfect/overdraw windows.
        for (int ticks : new int[]{18, 20, 22, 23, 32, 60}) {
            DrawProfile full = SoulreaperBowWeapon.drawProfile(ticks);
            assertTrue(full.fullDraw(), "heldTicks=" + ticks);
            assertEquals(1, full.marksToApply(), "heldTicks=" + ticks);
            assertTrue(full.detonateAllowed(), "heldTicks=" + ticks);
            assertFalse(full.cannotMark(), "heldTicks=" + ticks);
            assertEquals(1.0, full.velocityScale(), 1.0E-9);
        }
        assertEquals(0.85f, SoulreaperBowWeapon.FULL_DRAW_PULL, 1.0E-6);
    }

    @Test
    void ownedMarkDetonationIsFlatTwoPointFiveOrThreePointFiveArmorPiercing() {
        assertEquals(1, SoulreaperBowWeapon.maxMarkStacks(false));
        assertEquals(1, SoulreaperBowWeapon.maxMarkStacks(true));

        assertEquals(1, SoulreaperBowWeapon.nextMarkStacks(0, 1, 1));
        assertEquals(1, SoulreaperBowWeapon.nextMarkStacks(1, 1, 1));

        assertEquals(2.5f, SoulreaperBowWeapon.markDetonationDamage(false, 1, 1.0), 1.0E-5);
        assertEquals(3.5f, SoulreaperBowWeapon.markDetonationDamage(true, 1, 1.0), 1.0E-5);
        // Stacks are capped at the single simplified mark.
        assertEquals(2.5f, SoulreaperBowWeapon.markDetonationDamage(false, 3, 1.0), 1.0E-5);
        assertEquals(3.5f, SoulreaperBowWeapon.markDetonationDamage(true, 3, 1.0), 1.0E-5);
    }

    @Test
    void crossArcherDetonationTriggersFiftyPercentOrHundredForFriendly() {
        assertEquals(0.5, SoulreaperBowWeapon.crossArcherFraction(false), 1.0E-9);
        assertEquals(1.0, SoulreaperBowWeapon.crossArcherFraction(true), 1.0E-9);
        assertEquals(1.25f, SoulreaperBowWeapon.markDetonationDamage(false, 1, 0.5), 1.0E-5);
        assertEquals(1.75f, SoulreaperBowWeapon.markDetonationDamage(true, 1, 0.5), 1.0E-5);
    }

    @Test
    void wallAttenuationChainAndBlastResistanceStop() {
        SoulreaperBowWeapon.WallTrace trace = new SoulreaperBowWeapon.WallTrace();
        assertEquals(1.0, trace.damageMultiplier(), 1.0E-9);
        assertFalse(trace.stopped());

        trace.encounterSolidBlock(3.0f);
        assertEquals(1, trace.walls());
        assertFalse(trace.stopped());
        assertEquals(0.55, trace.damageMultiplier(), 1.0E-9);

        trace.encounterSolidBlock(3.0f);
        assertEquals(2, trace.walls());
        assertFalse(trace.stopped());
        assertEquals(0.3025, trace.damageMultiplier(), 1.0E-9);

        trace.encounterSolidBlock(3.0f);
        assertTrue(trace.stopped());
        assertEquals(2, trace.walls(), "3rd solid block stops the beam");
        assertEquals(0.3025, trace.damageMultiplier(), 1.0E-9);

        SoulreaperBowWeapon.WallTrace blast = new SoulreaperBowWeapon.WallTrace();
        blast.encounterSolidBlock(100.0f);
        assertTrue(blast.stopped());
        assertEquals(0, blast.walls());
        assertEquals(1.0, blast.damageMultiplier(), 1.0E-9);

        assertEquals(1.0, SoulreaperBowWeapon.wallDamageMultiplier(0), 1.0E-9);
        assertEquals(0.55, SoulreaperBowWeapon.wallDamageMultiplier(1), 1.0E-9);
        assertEquals(0.3025, SoulreaperBowWeapon.wallDamageMultiplier(2), 1.0E-9);
    }

    @Test
    void markBonusThroughWallIsFiftyPercent() {
        assertEquals(1.0, SoulreaperBowWeapon.markBonusWallMultiplier(0), 1.0E-9);
        assertEquals(0.5, SoulreaperBowWeapon.markBonusWallMultiplier(1), 1.0E-9);
        assertEquals(0.5, SoulreaperBowWeapon.markBonusWallMultiplier(2), 1.0E-9);

        assertEquals(9.0f, SoulreaperBowWeapon.piercerDamage(false, 2, 0), 1.0E-4);
        assertEquals(4.75f, SoulreaperBowWeapon.piercerDamage(false, 2, 1), 1.0E-4);
        assertEquals(11.0f, SoulreaperBowWeapon.piercerDamage(true, 2, 0), 1.0E-4);
        assertEquals(5.8f, SoulreaperBowWeapon.piercerDamage(true, 2, 1), 1.0E-4);
    }

    @Test
    void windupInterruptRefundsHalfCooldown() {
        assertEquals(6, SoulreaperBowWeapon.windupTicksFor());
        assertEquals(4.0, SoulreaperBowWeapon.windupCancelDamageFor(), 1.0E-9);
        assertEquals(0.45, SoulreaperBowWeapon.windupSlowFractionFor(), 1.0E-9);
        assertEquals(0.5, SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);

        assertEquals(14, SoulreaperBowWeapon.piercerCooldownSecondsFor(false));
        assertEquals(12, SoulreaperBowWeapon.piercerCooldownSecondsFor(true));
        assertEquals(7.0, 14 * SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);
        assertEquals(6.0, 12 * SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);
    }

    @Test
    void repulseCooldownAndMythicLichtDefaults() {
        assertEquals(12, SoulreaperBowWeapon.repulseCooldownSecondsFor());
        assertEquals(13_000L, SoulreaperBowWeapon.repulseReadyAtMs(1_000L));

        assertEquals(80, SoulreaperBowWeapon.lichtDurationTicksFor());
        assertEquals(3, SoulreaperBowWeapon.lichtArrowsFor());
        assertEquals(1.35, SoulreaperBowWeapon.lichtVelocityMultiplierFor(), 1.0E-9);
    }
}
