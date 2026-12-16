package com.relicbound.relic.weapon;

import com.relicbound.util.RelicTuning;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for Phantom Blade's 2D-yaw Shadow Strike geometry, flourish
 * cooldown floors, capture phasing and interrupt/sanctuary flags. No Minecraft
 * server or registry bootstrap is required.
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

        // Rear dot inside (-0.60) passes; outside (-0.50) fails.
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
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                180.0f, 0.0, 1.0));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                90.0f, 0.0, 1.0));
        assertFalse(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                65.0f, 0.0, 1.0));
        assertTrue(PhantomBladeWeapon.isBehind2D(
                0.0f, 0.0, -1.0,
                45.0f, 0.0, 1.0));
    }

    @Test
    void shadowStrikeBonusMatchesExactBaseAndMythicNumbers() {
        // The shipped tuning resource is authoritative for live gameplay:
        // +3.5 base and +4.0 Mythic. The compiled BASE constant mirrors it.
        assertEquals(3.5f, PhantomBladeWeapon.BASE_SHADOW_STRIKE_BONUS, EPS);
        assertEquals(3.5f, PhantomBladeWeapon.shadowStrikeBonus(false), EPS);
        assertEquals(4.0f, PhantomBladeWeapon.shadowStrikeBonus(true), EPS);
        assertTrue(PhantomBladeWeapon.isPrimedActive(1500L, 1499L));
        assertFalse(PhantomBladeWeapon.isPrimedActive(1500L, 1500L));
        assertFalse(PhantomBladeWeapon.isPrimedActive(1500L, 1501L));
    }

    @Test
    void zeroPercentChargeMeleeIsRejectedBeforeShadowStrikeDispatch() throws Exception {
        // Pure registry-free gate contract: both the manager entry point and the
        // engine mirror refuse sub-gate (0%-charge) swings before onMeleeAttack.
        assertEquals(0.85, RelicTuning.w("global").d("melee_attack_strength_gate"), 1.0E-9);
        assertEquals(8, RelicTuning.w("global").i("melee_passive_gate_ticks"));

        String manager = Files.readString(
                Path.of("src/main/java/com/relicbound/relic/RelicManager.java"));
        int managerGate = manager.indexOf("getAttackStrengthScale(0.5f)");
        int managerDispatch = manager.indexOf("weapons.onMeleeAttack", managerGate);
        assertTrue(managerGate >= 0 && managerDispatch > managerGate,
                "RelicManager must check attack charge before handing off to the weapon");
        assertTrue(manager.contains("sp.getAttackStrengthScale(0.5f) < (float) GLOBAL.d(\"melee_attack_strength_gate\")"),
                "the manager must compare attack charge against the shared 0.85 gate");

        String engine = Files.readString(
                Path.of("src/main/java/com/relicbound/relic/RelicWeaponEngine.java"));
        int engineGate = engine.indexOf("getAttackStrengthScale(0.5f)");
        int engineDispatch = engine.indexOf("h.onMeleeAttack", engineGate);
        assertTrue(engineGate >= 0 && engineDispatch > engineGate,
                "RelicWeaponEngine must mirror the 0%-charge rejection before dispatch");
    }

    @Test
    void flourishRefundHonorsFractionsAndTwoPointFiveSecondFloor() {
        assertEquals(4_800L, PhantomBladeWeapon.refundExpiryWithFloor(8_000L, 0L, 0.4, 2.5));
        assertEquals(2_800L, PhantomBladeWeapon.refundExpiryWithFloor(7_000L, 0L, 0.6, 2.5));
        // 4s remaining, 60% refund would leave 1.6s; the 2.5s floor wins.
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(4_000L, 0L, 0.6, 2.5));
        // Already-expired cooldown is untouched.
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(2_500L, 5_000L, 0.6, 2.5));

        // Effective fraction conversion for an integer-second remaining clock.
        assertEquals(0.4, PhantomBladeWeapon.flourishRefundFraction(8, 0.4, 2.5), EPS);
        assertEquals(0.6, PhantomBladeWeapon.flourishRefundFraction(8, 0.6, 2.5), EPS);
        assertEquals(1.0 - 2.5 / 3.0,
                PhantomBladeWeapon.flourishRefundFraction(3, 0.4, 2.5), EPS);
        assertEquals(0.0, PhantomBladeWeapon.flourishRefundFraction(2, 0.4, 2.5), EPS);
        assertEquals(0.0, PhantomBladeWeapon.flourishRefundFraction(0, 0.4, 2.5), EPS);
        assertEquals(2_500L, PhantomBladeWeapon.refundExpiryWithFloor(
                3_000L, 0L, PhantomBladeWeapon.flourishRefundFraction(3, 0.4, 2.5), 2.5));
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

    @Test
    void capturePhasingIncludesBlinkAndSnapbackButExcludesFlicker() {
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(true, false, false));
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(false, true, false));
        assertFalse(PhantomBladeWeapon.isPhasedForCapture(false, false, true));
        assertTrue(PhantomBladeWeapon.isPhasedForCapture(false, true, true));
        assertFalse(PhantomBladeWeapon.isPhasedForCapture(false, false, false));
    }
}
