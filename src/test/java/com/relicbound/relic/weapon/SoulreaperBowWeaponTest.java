package com.relicbound.relic.weapon;

import com.relicbound.relic.weapon.SoulreaperBowWeapon.DrawProfile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.List;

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

    // ------------------------------------------------------------------
    // Fix 2: Soul Piercer sweet-spot radius + exact 3D cylinder beam hits
    // ------------------------------------------------------------------

    private static AABB pointBox(Vec3 p) {
        return new AABB(p.x, p.y, p.z, p.x, p.y, p.z);
    }

    private static Vec3 perpendicular(Vec3 dir) {
        Vec3 perp = dir.cross(new Vec3(0.0, 1.0, 0.0));
        if (perp.lengthSqr() < 1.0E-8) perp = dir.cross(new Vec3(1.0, 0.0, 0.0));
        return perp.normalize();
    }

    @Test
    void piercerSweetSpotDimensionsMatchShippedTuning() {
        assertEquals(1.35, SoulreaperBowWeapon.piercerHitboxRadius(false), 1.0E-9);
        assertEquals(1.70, SoulreaperBowWeapon.piercerHitboxRadius(true), 1.0E-9);

        // Normal: core 1.05 / sheath 2.35 (1.25x flare -> 2.9375b), ring 1.15.
        assertEquals(1.05f, SoulreaperBowWeapon.ceroCoreWidthFor(false), 1.0E-6f);
        assertEquals(2.35f, SoulreaperBowWeapon.ceroSheathWidthFor(false), 1.0E-6f);
        assertEquals(1.15, SoulreaperBowWeapon.ceroShockwaveRadiusFor(false), 1.0E-9);
        // Mythic: core 1.35 / sheath 2.95 (1.25x flare -> 3.6875b), ring 1.45.
        assertEquals(1.35f, SoulreaperBowWeapon.ceroCoreWidthFor(true), 1.0E-6f);
        assertEquals(2.95f, SoulreaperBowWeapon.ceroSheathWidthFor(true), 1.0E-6f);
        assertEquals(1.45, SoulreaperBowWeapon.ceroShockwaveRadiusFor(true), 1.0E-9);

        // Wall-penetrated segments stay readable at >= 55% width.
        assertEquals(1.0, SoulreaperBowWeapon.beamWidthFactor(0), 1.0E-9);
        assertEquals(0.55, SoulreaperBowWeapon.beamWidthFactor(1), 1.0E-9);
        assertEquals(0.55, SoulreaperBowWeapon.beamWidthFactor(2), 1.0E-9);
    }

    @Test
    void beamCylinderHitsCenterAndTrueOuterEdge() {
        Vec3 start = new Vec3(0.0, 1.0, 0.0);
        Vec3 dir = new Vec3(0.0, 0.0, 1.0);
        double radius = 1.35;

        AABB body = new AABB(-0.3, 0.1, 9.0, 0.3, 1.8, 9.6);
        SoulreaperBowWeapon.BeamHit center =
                SoulreaperBowWeapon.testBeamCylinderHit(start, dir, 30.0, radius, body);
        assertTrue(center.hit(), "beam through the body center must hit");
        assertEquals(0.0, center.distanceSquared(), 1.0E-9);
        assertEquals(9.0, center.alongDistance(), 1.0E-6,
                "alongDistance must be the front face entry along the beam");

        // Exact outer edge: radius - 0.05 hits, radius + 0.15 misses.
        Vec3 nearEdge = new Vec3(radius - 0.05, 1.0, 12.0);
        SoulreaperBowWeapon.BeamHit edgeHit = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 30.0, radius, pointBox(nearEdge));
        assertTrue(edgeHit.hit(), "radius - 0.05 must hit the sweet spot");
        assertEquals((radius - 0.05) * (radius - 0.05), edgeHit.distanceSquared(), 1.0E-6);
        assertEquals(12.0, edgeHit.alongDistance(), 1.0E-6);

        Vec3 outside = new Vec3(radius + 0.15, 1.0, 12.0);
        SoulreaperBowWeapon.BeamHit edgeMiss = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 30.0, radius, pointBox(outside));
        assertFalse(edgeMiss.hit(), "radius + 0.15 must miss the sweet spot");
        assertEquals((radius + 0.15) * (radius + 0.15), edgeMiss.distanceSquared(), 1.0E-6);
    }

    @Test
    void beamCylinderIsRotationInvariantForYawAndPitch() {
        double radius = 1.35;
        double length = 24.0;
        double along = 10.5;
        Vec3 start = new Vec3(1.5, 2.0, 3.5);
        double pitch = Math.toRadians(35.0);
        double yaw = Math.toRadians(45.0);
        List<Vec3> dirs = List.of(
                new Vec3(1.0, 0.0, 1.0).normalize(),
                new Vec3(0.0, Math.sin(pitch), Math.cos(pitch)).normalize(),
                new Vec3(0.0, -Math.sin(pitch), Math.cos(pitch)).normalize(),
                new Vec3(Math.sin(yaw) * Math.cos(pitch), Math.sin(pitch),
                        Math.cos(yaw) * Math.cos(pitch)).normalize());

        for (Vec3 dir : dirs) {
            Vec3 origin = start.add(dir.scale(along));
            Vec3 perp = perpendicular(dir);

            double hitOffset = radius - 0.05;
            Vec3 hitPoint = origin.add(perp.scale(hitOffset));
            SoulreaperBowWeapon.BeamHit hit = SoulreaperBowWeapon.testBeamCylinderHit(
                    start, dir, length, radius, pointBox(hitPoint));
            assertTrue(hit.hit(), "diagonal/pitched beam must hit at radius - 0.05 for dir=" + dir);
            assertEquals(hitOffset * hitOffset, hit.distanceSquared(), 1.0E-5,
                    "distance must be rotation-invariant for dir=" + dir);
            assertEquals(along, hit.alongDistance(), 1.0E-5,
                    "alongDistance must be rotation-invariant for dir=" + dir);

            double missOffset = radius + 0.15;
            Vec3 missPoint = origin.add(perp.scale(missOffset));
            SoulreaperBowWeapon.BeamHit miss = SoulreaperBowWeapon.testBeamCylinderHit(
                    start, dir, length, radius, pointBox(missPoint));
            assertFalse(miss.hit(), "diagonal/pitched beam must miss at radius + 0.15 for dir=" + dir);
            assertEquals(missOffset * missOffset, miss.distanceSquared(), 1.0E-5);
        }
    }

    @Test
    void beamCylinderHandlesCloseRangeOutOfRangeAndRadiusDifference() {
        Vec3 start = new Vec3(0.0, 1.0, 0.0);
        Vec3 dir = new Vec3(0.0, 0.0, 1.0);

        // Close-range hit at along = 0.5.
        Vec3 close = start.add(dir.scale(0.5));
        SoulreaperBowWeapon.BeamHit closeHit = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 20.0, 1.35, pointBox(close));
        assertTrue(closeHit.hit(), "close-range target at 0.5b must hit");
        assertEquals(0.5, closeHit.alongDistance(), 1.0E-6);
        assertEquals(0.0, closeHit.distanceSquared(), 1.0E-9);

        // Target beyond effectiveDist / segment end must miss.
        Vec3 beyond = start.add(dir.scale(25.0));
        SoulreaperBowWeapon.BeamHit beyondMiss = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 20.0, 1.35, pointBox(beyond));
        assertFalse(beyondMiss.hit(), "target beyond effectiveDist must miss");
        assertEquals(20.0, beyondMiss.alongDistance(), 1.0E-6,
                "closest segment point clamps to the beam end");

        // Normal (1.35) vs Mythic (1.70): 1.50b offset misses normal, hits Mythic.
        Vec3 offsetPoint = new Vec3(1.50, 1.0, 10.0);
        SoulreaperBowWeapon.BeamHit normal = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 28.0, SoulreaperBowWeapon.piercerHitboxRadius(false),
                pointBox(offsetPoint));
        SoulreaperBowWeapon.BeamHit mythic = SoulreaperBowWeapon.testBeamCylinderHit(
                start, dir, 34.0, SoulreaperBowWeapon.piercerHitboxRadius(true),
                pointBox(offsetPoint));
        assertFalse(normal.hit(), "Normal radius 1.35 must miss a 1.50b offset");
        assertTrue(mythic.hit(), "Mythic radius 1.70 must hit a 1.50b offset");
        assertEquals(1.50 * 1.50, normal.distanceSquared(), 1.0E-6);
        assertEquals(1.50 * 1.50, mythic.distanceSquared(), 1.0E-6);
    }

    @Test
    void wallCountAtUsesExactAlongDistanceWithEpsilonAndCap() {
        List<Double> walls = List.of(6.0, 14.5);
        assertEquals(0, SoulreaperBowWeapon.wallCountAt(walls, 5.999, 2));
        assertEquals(1, SoulreaperBowWeapon.wallCountAt(walls, 6.0 + 5.0E-5, 2));
        assertEquals(2, SoulreaperBowWeapon.wallCountAt(walls, 14.5, 2));
        assertEquals(1, SoulreaperBowWeapon.wallCountAt(walls, 20.0, 1));
        assertEquals(0, SoulreaperBowWeapon.wallCountAt(null, 20.0, 2));
    }
}
