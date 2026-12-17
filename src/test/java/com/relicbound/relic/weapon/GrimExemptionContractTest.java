package com.relicbound.relic.weapon;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contracts pinning the critical ordering: GrimAC exemptions must be
 * granted BEFORE server-authored velocity/teleport mutations and PvP knockbacks.
 */
class GrimExemptionContractTest {
    private static final String SRC = "src/main/java/com/relicbound/";

    @Test
    void bloodfangGrantsBeforeVaultLaunchRefreshesAirborneAndExemptsSlamVictims()
            throws Exception {
        String src = read("relic/weapon/BloodfangMaceWeapon.java");
        int grantLaunch = src.indexOf(
                "ctx.grantGrimExemption(sp, (long) tunedI(\"vault.grim_exemption_millis\", false));");
        int launchVelocity = src.indexOf("sp.setDeltaMovement(launch);");
        assertTrue(grantLaunch >= 0, "vault launch must grant the GrimAC exemption");
        assertTrue(launchVelocity > grantLaunch,
                "vault exemption must be granted BEFORE setDeltaMovement(launch)");

        int airborne = src.indexOf("// AIRBORNE");
        int dropVault = src.indexOf("private void dropVault(");
        assertTrue(airborne >= 0 && dropVault > airborne);
        assertTrue(src.substring(airborne, dropVault).contains("ctx.grantGrimExemption(sp, 1000L);"),
                "airborne vault ticks must keep refreshing a 1000ms exemption");

        int slamStart = src.indexOf("private boolean slam(");
        int victimGrant = src.indexOf("ctx.grantGrimExemption(victimPlayer, 1200L);", slamStart);
        int victimVelocity = src.indexOf("e.setDeltaMovement(dir.x * push, lift, dir.z * push);", slamStart);
        assertTrue(victimGrant > slamStart && victimVelocity > victimGrant,
                "slam must exempt PvP victims before applying knockback");
        assertTrue(src.indexOf("if (e instanceof ServerPlayer victimPlayer)", slamStart) < victimGrant);
    }

    @Test
    void soulreaperRepulseExemptsPlayerVictimsBeforeVelocity() throws Exception {
        String src = read("relic/weapon/SoulreaperBowWeapon.java");
        int grant = src.indexOf("ctx.grantGrimExemption(victimPlayer, 1200L);");
        int velocity = src.indexOf("e.setDeltaMovement(push.x * repulsePushHorizontal(),");
        assertTrue(grant >= 0 && velocity > grant,
                "Soul Repulse must exempt PvP victims BEFORE setDeltaMovement");
    }

    @Test
    void blightReturningPullExemptsPlayerVictimsBeforeVelocity() throws Exception {
        String src = read("relic/weapon/BlightScytheWeapon.java");
        int grant = src.indexOf("ctx.grantGrimExemption(victimPlayer, 1200L);");
        int velocity = src.indexOf("e.setDeltaMovement(pull.x, tune(\"returning.pull_lift\", 0.10), pull.z);");
        assertTrue(grant >= 0 && velocity > grant,
                "Returning Pull must exempt PvP victims BEFORE setDeltaMovement");
    }

    @Test
    void eventManagerExemptsPlayersBeforeBossShockwavePush() throws Exception {
        String src = read("event/EventManager.java");
        int pushes = 0;
        for (int idx = src.indexOf("p.push("); idx >= 0; idx = src.indexOf("p.push(", idx + 1)) {
            pushes++;
            int grant = src.lastIndexOf("GrimExemption.grantForMillis(p, 1200L);", idx);
            assertTrue(grant >= 0 && idx - grant < 200,
                    "every Boss Raid p.push must be preceded by a 1200ms exemption");
        }
        assertTrue(pushes >= 2, "expected shockwave and enrage pushes");
    }

    @Test
    void whisperwindGrantsBeforeEveryPlayerVelocityMutation() throws Exception {
        String src = read("relic/weapon/WhisperwindWeapon.java");
        int mutations = 0;
        for (int idx = src.indexOf("sp.setDeltaMovement("); idx >= 0;
             idx = src.indexOf("sp.setDeltaMovement(", idx + 1)) {
            mutations++;
            int grant = src.lastIndexOf("ctx.grantGrimExemption(sp,", idx);
            assertTrue(grant >= 0 && idx - grant < 4000,
                    "Whisperwind setDeltaMovement at offset " + idx + " must follow a grant");
        }
        assertTrue(mutations >= 5, "expected cancel/timeout/arrival/flight/interrupt mutations");
    }

    @Test
    void relicWeaponContextTeleportGrantsExemptionInternally() throws Exception {
        String src = read("relic/weapon/RelicWeaponContext.java");
        int grant = src.indexOf("GrimExemption.grant(sp);", src.indexOf("public void teleport("));
        int teleport = src.indexOf("sp.teleportTo(sl, pos.x, pos.y, pos.z", grant);
        assertTrue(grant >= 0 && teleport > grant,
                "RelicWeaponContext.teleport must grant before teleportTo");
    }

    @Test
    void relicManagerExemptsBlackhandSmashAndZephyrMoves() throws Exception {
        String src = read("relic/RelicManager.java");
        int maceBlock = src.indexOf(
                "if (mainHand.is(RelicboundItems.BLOODFANG_MACE) || mainHand.is(RelicboundItems.MYTHIC_BLACKHAND))");
        int smashGrant = src.indexOf("GrimExemption.grantForMillis(sp, 1000L);", maceBlock);
        int fallCap = src.indexOf("float fallCap = (float) BLOODFANG.d(\"fall_cap\");", maceBlock);
        assertTrue(maceBlock >= 0 && smashGrant > maceBlock && fallCap > smashGrant,
                "Blackhand falling smash must grant BEFORE fall-distance clamp/vanilla smash");

        int count = 0;
        for (int idx = src.indexOf("sp.setDeltaMovement(", maceBlock); idx >= 0;
             idx = src.indexOf("sp.setDeltaMovement(", idx + 1)) {
            count++;
            int grant = src.lastIndexOf(
                    "GrimExemption.grantForMillis(sp, Math.max(RelicboundMod.CONFIG.grimExemptionMillis, 2000L));",
                    idx);
            assertTrue(grant >= 0 && idx - grant < 500,
                    "Zephyr setDeltaMovement at offset " + idx + " must follow a >=2000ms grant");
        }
        assertTrue(count >= 2, "expected Zephyr dash and updraft velocity sites");
        assertFalse(src.contains("GrimExemption.grant(sp);\n        Vec3 look"));
        assertFalse(src.contains("GrimExemption.grant(sp);\n        sp.setDeltaMovement(0, ZEPHYR"));
    }

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of(SRC + relative), StandardCharsets.UTF_8);
    }
}
