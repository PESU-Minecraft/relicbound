package com.relicbound.relic.weapon;

import com.relicbound.relic.weapon.BloodfangMaceWeapon.BrandKey;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-math checks for the Bloodfang Mace / Hand of Ragnaros redesign. No
 * server, level or player is required; every assertion exercises the same
 * helper the handler calls at runtime.
 */
class BloodfangMaceWeaponTest {

    @Test
    void cinderBrandKeysAreIsolatedPerAttackerAndVictim() {
        UUID attackerA = UUID.randomUUID();
        UUID attackerB = UUID.randomUUID();
        UUID victim = UUID.randomUUID();

        BrandKey aOnVictim = new BrandKey(attackerA, victim);
        BrandKey aOnVictimAgain = new BrandKey(attackerA, victim);
        BrandKey bOnVictim = new BrandKey(attackerB, victim);
        BrandKey victimOnA = new BrandKey(victim, attackerA);

        assertEquals(aOnVictim, aOnVictimAgain);
        assertEquals(aOnVictim.hashCode(), aOnVictimAgain.hashCode());
        assertNotEquals(aOnVictim, bOnVictim, "second Blackhand must not share stacks");
        assertNotEquals(aOnVictim, victimOnA, "role swap must be a distinct key");
    }

    @Test
    void reciprocalMaimMultiplierAppliesAtTwoBrands() {
        assertEquals(1.0f, BloodfangMaceWeapon.maimMultiplier(0, 2, 1.10f), 1.0E-5f);
        assertEquals(1.0f, BloodfangMaceWeapon.maimMultiplier(1, 2, 1.10f), 1.0E-5f);
        assertEquals(1.10f, BloodfangMaceWeapon.maimMultiplier(2, 2, 1.10f), 1.0E-5f);
        assertEquals(1.10f, BloodfangMaceWeapon.maimMultiplier(3, 2, 1.10f), 1.0E-5f);
    }

    @Test
    void radialFalloffIsFullInCenterAndTapersLinearlyToHalfAtEdge() {
        double radius = 4.5;
        double fullRadius = 1.5;
        double edgeFalloff = 0.5;
        assertEquals(1.0f, BloodfangMaceWeapon.radialFalloff(0.0, radius, fullRadius, edgeFalloff), 1.0E-5f);
        assertEquals(1.0f, BloodfangMaceWeapon.radialFalloff(1.5, radius, fullRadius, edgeFalloff), 1.0E-5f);
        assertEquals(0.75f, BloodfangMaceWeapon.radialFalloff(3.0, radius, fullRadius, edgeFalloff), 1.0E-5f);
        assertEquals(0.5f, BloodfangMaceWeapon.radialFalloff(4.5, radius, fullRadius, edgeFalloff), 1.0E-5f);
        assertEquals(0.5f, BloodfangMaceWeapon.radialFalloff(9.0, radius, fullRadius, edgeFalloff), 1.0E-5f);

        // Cinder fuse radius 2.8b with the same 1.5b full-damage core -> midpoint 0.75.
        assertEquals(0.75f, BloodfangMaceWeapon.radialFalloff(2.15, 2.8, 1.5, 0.5), 1.0E-5f);
        assertEquals(0.5f, BloodfangMaceWeapon.radialFalloff(2.8, 2.8, 1.5, 0.5), 1.0E-5f);
    }

    @Test
    void detonationIcdBlocksReplaysForOnePointTwoSeconds() {
        long icd = 1200L;
        assertTrue(BloodfangMaceWeapon.detonationReady(0L, 5000L, icd), "first hit is always ready");
        assertFalse(BloodfangMaceWeapon.detonationReady(10_000L, 10_500L, icd));
        assertFalse(BloodfangMaceWeapon.detonationReady(10_000L, 11_199L, icd));
        assertTrue(BloodfangMaceWeapon.detonationReady(10_000L, 11_200L, icd));
        assertTrue(BloodfangMaceWeapon.detonationReady(10_000L, 12_000L, icd));
    }

    @Test
    void slamVerticalEnvelopeIsJumpDodgeableAtOnePointEight() {
        double casterMinY = 64.0;
        double casterMaxY = 65.8;
        double inflate = 1.8;
        assertTrue(BloodfangMaceWeapon.withinSlamVerticalEnvelope(
                64.0, 65.8, casterMinY, casterMaxY, inflate));
        // A jumping target hanging 1.5b above the caster's head is still clipped.
        assertTrue(BloodfangMaceWeapon.withinSlamVerticalEnvelope(
                67.3, 69.1, casterMinY, casterMaxY, inflate));
        // 2.0b above the caster's head is outside the 1.8b envelope (jump-dodge works).
        assertFalse(BloodfangMaceWeapon.withinSlamVerticalEnvelope(
                67.8, 69.6, casterMinY, casterMaxY, inflate));
        // The old 3.5b inflation would have caught that same target.
        assertTrue(BloodfangMaceWeapon.withinSlamVerticalEnvelope(
                67.8, 69.6, casterMinY, casterMaxY, 3.5));
        assertFalse(BloodfangMaceWeapon.withinSlamVerticalEnvelope(
                60.0, 62.1, casterMinY, casterMaxY, inflate));
    }

    @Test
    void shieldRuleHalvesDamageAndZeroesPushLiftAndFire() {
        assertEquals(2.0f, BloodfangMaceWeapon.applyShieldDamage(4.0f, true, 0.5f), 1.0E-5f);
        assertEquals(4.0f, BloodfangMaceWeapon.applyShieldDamage(4.0f, false, 0.5f), 1.0E-5f);
        assertEquals(0.0f, BloodfangMaceWeapon.applyShieldKnockback(1.2f, true), 1.0E-5f);
        assertEquals(0.0f, BloodfangMaceWeapon.applyShieldKnockback(0.35f, true), 1.0E-5f);
        assertEquals(1.2f, BloodfangMaceWeapon.applyShieldKnockback(1.2f, false), 1.0E-5f);
        assertEquals(0.35f, BloodfangMaceWeapon.applyShieldKnockback(0.35f, false), 1.0E-5f);
        assertEquals(0, BloodfangMaceWeapon.applyShieldFire(40, true));
        assertEquals(40, BloodfangMaceWeapon.applyShieldFire(40, false));
    }

    @Test
    void vaultHeadroomRequiresThreeBlocksClearance() {
        double required = 3.0;
        assertTrue(BloodfangMaceWeapon.hasHeadroom(3.0, required));
        assertTrue(BloodfangMaceWeapon.hasHeadroom(3.25, required));
        assertFalse(BloodfangMaceWeapon.hasHeadroom(2.99, required));
        assertFalse(BloodfangMaceWeapon.hasHeadroom(0.5, required));
        assertEquals(3.0, BloodfangMaceWeapon.defaultTuning().get("vault.headroom"), 1.0E-9);
    }

    @Test
    void updraftCancellationRefundsHalfVaultCooldown() {
        double refund = BloodfangMaceWeapon.defaultTuning().get("vault.updraft_refund_fraction");
        assertEquals(0.5, refund, 1.0E-9);
        assertEquals(0.5, BloodfangMaceWeapon.cancelRefundFraction(
                BloodfangMaceWeapon.VaultPhase.TELEGRAPH, refund), 1.0E-9);
        assertEquals(0.5, BloodfangMaceWeapon.cancelRefundFraction(
                BloodfangMaceWeapon.VaultPhase.AIRBORNE, refund), 1.0E-9);
        assertEquals(0.0, BloodfangMaceWeapon.cancelRefundFraction(null, refund), 1.0E-9);
    }

    @Test
    void landingRecoveryLockLastsNineTicks() {
        assertEquals(9.0, BloodfangMaceWeapon.defaultTuning().get("slam.landing_lock_ticks"), 1.0E-9);
        assertTrue(BloodfangMaceWeapon.landingRecoveryActive(109L, 100L));
        assertTrue(BloodfangMaceWeapon.landingRecoveryActive(109L, 108L));
        assertFalse(BloodfangMaceWeapon.landingRecoveryActive(109L, 109L));
    }

    @Test
    void fragmentDefaultsMatchRedesignNumbers() {
        assertEquals(14.0, BloodfangMaceWeapon.defaultTuning().get("ability2_cooldown_seconds"), 1.0E-9);
        assertEquals(12.0, BloodfangMaceWeapon.defaultTuning().get("mythic_ability2_cooldown_seconds"), 1.0E-9);
        assertEquals(0.55, BloodfangMaceWeapon.defaultTuning().get("vault.jump_forward"), 1.0E-9);
        assertEquals(0.75, BloodfangMaceWeapon.defaultTuning().get("vault.jump_up"), 1.0E-9);
        assertEquals(0.85, BloodfangMaceWeapon.defaultTuning().get("vault.mythic_jump_up"), 1.0E-9);
        assertEquals(1.8, BloodfangMaceWeapon.defaultTuning().get("slam.vertical_inflate"), 1.0E-9);
        assertEquals(1200.0, BloodfangMaceWeapon.defaultTuning().get("cinder.detonation_icd_millis"), 1.0E-9);
        assertEquals(0.0, BloodfangMaceWeapon.defaultTuning().get("fissure.fire_ticks"), 1.0E-9);
        assertEquals(4.2, BloodfangMaceWeapon.defaultTuning().get("fissure.ring_radius"), 1.0E-9);
    }
}
