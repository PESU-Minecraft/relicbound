package com.relicbound.relic.weapon;

import com.relicbound.relic.weapon.SoulreaperBowWeapon.DrawProfile;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit checks for the Soulreaper Bow redesign: draw-timing rhythm,
 * shooter-owned mark stacking / cross-archer detonation, wall attenuation and
 * blast-resistance stopping, windup interrupt refund and Repulse cooldown.
 */
class SoulreaperBowWeaponTest {

    @Test
    void drawRhythmSnapFullPerfectOverdraw() {
        // Snap shot (< 0.85 pull): vanilla arrow only, 0 marks, 0 detonations.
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

        // Full Draw (>= 0.85 pull, outside the 18..22t perfect window): 1 stack.
        DrawProfile full23 = SoulreaperBowWeapon.drawProfile(23);
        assertTrue(full23.pull() >= 0.85f);
        assertFalse(full23.perfectDraw());
        assertFalse(full23.overdrawn());
        assertEquals(1, full23.marksToApply());
        assertTrue(full23.detonateAllowed());
        assertFalse(full23.cannotMark());
        assertEquals(1.0, full23.velocityScale(), 1.0E-9);

        DrawProfile full32 = SoulreaperBowWeapon.drawProfile(32);
        assertFalse(full32.overdrawn());
        assertFalse(full32.perfectDraw());
        assertEquals(1, full32.marksToApply());

        // Perfect Draw: 18..22 held ticks, 2 stacks.
        for (int ticks = 18; ticks <= 22; ticks++) {
            DrawProfile perfect = SoulreaperBowWeapon.drawProfile(ticks);
            assertTrue(perfect.perfectDraw(), "heldTicks=" + ticks + " must be Perfect Draw");
            assertTrue(perfect.pull() >= 0.85f, "heldTicks=" + ticks + " must be Full Draw");
            assertFalse(perfect.overdrawn());
            assertEquals(2, perfect.marksToApply(), "heldTicks=" + ticks);
            assertTrue(perfect.detonateAllowed(), "heldTicks=" + ticks);
            assertFalse(perfect.cannotMark(), "heldTicks=" + ticks);
        }

        // Overdraw (> 32 held ticks): cannotMark, 0 new stacks, 0.85x velocity.
        DrawProfile over = SoulreaperBowWeapon.drawProfile(33);
        assertTrue(over.overdrawn());
        assertFalse(over.perfectDraw());
        assertEquals(1.0f, over.pull(), 1.0E-6);
        assertEquals(0, over.marksToApply());
        assertFalse(over.detonateAllowed());
        assertTrue(over.cannotMark());
        assertEquals(0.85, over.velocityScale(), 1.0E-6);

        assertEquals(18, SoulreaperBowWeapon.PERFECT_DRAW_MIN_TICKS);
        assertEquals(22, SoulreaperBowWeapon.PERFECT_DRAW_MAX_TICKS);
        assertEquals(32, SoulreaperBowWeapon.OVERDRAW_TICKS);
        assertEquals(0.85f, SoulreaperBowWeapon.FULL_DRAW_PULL, 1.0E-6);
    }

    @Test
    void ownedMarkStackingAndDetonationMath() {
        assertEquals(2, SoulreaperBowWeapon.maxMarkStacks(false));
        assertEquals(3, SoulreaperBowWeapon.maxMarkStacks(true));

        assertEquals(1, SoulreaperBowWeapon.nextMarkStacks(0, 1, 2));
        assertEquals(2, SoulreaperBowWeapon.nextMarkStacks(1, 1, 2));
        assertEquals(2, SoulreaperBowWeapon.nextMarkStacks(2, 2, 2));
        assertEquals(3, SoulreaperBowWeapon.nextMarkStacks(2, 2, 3));

        // 2.0 per stack base, 2.5 per stack Mythic.
        assertEquals(4.0f, SoulreaperBowWeapon.markDetonationDamage(false, 2, 1.0), 1.0E-5);
        assertEquals(2.0f, SoulreaperBowWeapon.markDetonationDamage(false, 1, 1.0), 1.0E-5);
        assertEquals(7.5f, SoulreaperBowWeapon.markDetonationDamage(true, 3, 1.0), 1.0E-5);
    }

    @Test
    void crossArcherDetonationTriggersFiftyPercentOrHundredForFriendly() {
        assertEquals(0.5, SoulreaperBowWeapon.crossArcherFraction(false), 1.0E-9);
        assertEquals(1.0, SoulreaperBowWeapon.crossArcherFraction(true), 1.0E-9);
        assertEquals(2.0f, SoulreaperBowWeapon.markDetonationDamage(false, 2, 0.5), 1.0E-5);
        assertEquals(2.5f, SoulreaperBowWeapon.markDetonationDamage(true, 2, 0.5), 1.0E-5);
    }

    @Test
    void wallAttenuationChainAndBlastResistanceStop() {
        // Default WallTrace: wall 1 -> 0.55, wall 2 -> 0.3025, wall 3 stops.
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
        assertEquals(2, trace.walls(), "3rd solid block stops the beam before penultimate wall");
        assertEquals(0.3025, trace.damageMultiplier(), 1.0E-9);

        // Obsidian/anvil/netherite-level blast resistance (>= 100) stops immediately.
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

        // Base 6.0 + 2.5 per stack; through 1 wall base is 0.55x and mark bonus 50%.
        assertEquals(11.0f, SoulreaperBowWeapon.piercerDamage(false, 2, 0), 1.0E-4);
        assertEquals(5.8f, SoulreaperBowWeapon.piercerDamage(false, 2, 1), 1.0E-4);
        // Mythic: base 7.0 + 3.0 per stack.
        assertEquals(13.0f, SoulreaperBowWeapon.piercerDamage(true, 2, 0), 1.0E-4);
        assertEquals(6.85f, SoulreaperBowWeapon.piercerDamage(true, 2, 1), 1.0E-4);
    }

    @Test
    void windupInterruptRefundsHalfCooldown() {
        assertEquals(8, SoulreaperBowWeapon.windupTicksFor());
        assertEquals(4.0, SoulreaperBowWeapon.windupCancelDamageFor(), 1.0E-9);
        assertEquals(0.45, SoulreaperBowWeapon.windupSlowFractionFor(), 1.0E-9);
        assertEquals(0.5, SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);

        assertEquals(14, SoulreaperBowWeapon.piercerCooldownSecondsFor(false));
        assertEquals(12, SoulreaperBowWeapon.piercerCooldownSecondsFor(true));
        assertEquals(7.0, 14 * SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);
        assertEquals(6.0, 12 * SoulreaperBowWeapon.windupRefundFractionFor(), 1.0E-9);
    }

    @Test
    void repulseCooldownAndMythicTwistDefaults() {
        assertEquals(12, SoulreaperBowWeapon.repulseCooldownSecondsFor());
        assertEquals(13_000L, SoulreaperBowWeapon.repulseReadyAtMs(1_000L));

        assertEquals(80, SoulreaperBowWeapon.lichtDurationTicksFor());
        assertEquals(3, SoulreaperBowWeapon.lichtArrowsFor());
        assertEquals(60, SoulreaperBowWeapon.railDurationTicksFor());
        assertEquals(1.5, SoulreaperBowWeapon.railOriginRadiusFor(), 1.0E-9);
        assertEquals(15.0, SoulreaperBowWeapon.railAlignmentDegreesFor(), 1.0E-9);
        assertEquals(1.5, SoulreaperBowWeapon.railVelocityMultiplierFor(), 1.0E-9);
    }
}
