package com.relicbound.event;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Balance contract for the post-playtest event fixes: original boss HP is
 * restored, Mythic boss Strength is one level lower, Blood Moon no longer
 * piles flat Strength damage onto every mob (and gives players no Resistance),
 * and event rewards are logged/paid even when an event ends silently.
 */
class EventBalanceContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void shippedBossHpAndBloodMoonTuningAreModerate() throws Exception {
        JsonObject config = JsonParser.parseString(
                read("server/config/relicbound.json")).getAsJsonObject();
        assertEquals(250.0, config.get("bossBaseHp").getAsDouble(),
                "normal boss base HP must be restored to the original value");
        assertEquals(100.0, config.get("bossHpPerNearbyPlayer").getAsDouble(),
                "normal boss per-player HP scaling must be restored");
        assertEquals(450.0, config.get("mythicBossBaseHp").getAsDouble(),
                "mythic boss base HP must be restored to the original value");
        assertEquals(150.0, config.get("mythicBossHpPerNearbyPlayer").getAsDouble(),
                "mythic boss per-player HP scaling must be restored");
        assertEquals(6, config.get("bossMaxNearbyScalingPlayers").getAsInt(),
                "boss HP scaling must be capped at 6 nearby players");
        assertEquals(55.0, config.get("bossMaxHitDamage").getAsDouble(),
                "active raid boss direct hits must be capped at 55 raw damage");

        assertEquals(-1, config.get("bloodMoonMonsterStrengthAmplifier").getAsInt(),
                "normal Blood Moon must not grant flat Strength damage");
        assertTrue(config.get("mythicBloodMoonMonsterStrengthAmplifier").getAsInt() <= 0,
                "mythic Blood Moon Strength must be capped at level I");
        assertFalse(config.has("bloodMoonPlayerResistanceAmplifier"),
                "Blood Moon must not grant players a hidden damage-resistance buff");
        assertEquals(1, config.get("mythicBloodMoonMonsterSpeedAmplifier").getAsInt(),
                "Mythic Blood Moon must keep Speed II (amplifier 1)");
    }

    @Test
    void eventManagerUsesConfigCapsResistanceAndSilentRewardSafety() throws Exception {
        String event = read("src/main/java/com/relicbound/event/EventManager.java");
        assertTrue(event.contains("int scaledPlayers = scaledBossPlayers(countNearbyEligiblePlayers(server, overworld, eventPos));"),
                "spawnWorldBoss must count eligible nearby players with the configured cap");
        assertTrue(event.contains("double maxHp = bossMaxHpFor(mythic, scaledPlayers);"),
                "spawnWorldBoss must use the shared capped HP helper");
        assertTrue(event.contains("rescaleBossToNearbyPlayers(server, overworld, boss, mythic, bossPos);"),
                "boss HP must rescale dynamically while the fight is active");
        assertTrue(event.contains("activeBossScaledPlayers = scaled;"),
                "dynamic scaling must remember the applied player count");
        assertTrue(event.contains("Math.min(Math.max(1, nearby), cap)"),
                "nearby eligible players must be clamped to the configured cap");
        assertTrue(event.contains("return capBossHitDamage(amount, cfg.bossMaxHitDamage);"),
                "active boss direct hits must be clamped to bossMaxHitDamage");
        String mixin = read("src/main/java/com/relicbound/mixin/LokaDamageMixin.java");
        assertTrue(mixin.contains("RelicboundMod.EVENTS.modifyBossIncomingDamage(victim, source, out);"),
                "LokaDamageMixin must route player damage through the active-boss hit cap");
        assertTrue(event.contains("new MobEffectInstance(MobEffects.STRENGTH, 20 * 1800, 0, false, false)"),
                "mythic boss spawn Strength must be reduced to level I");
        assertTrue(event.contains("new MobEffectInstance(MobEffects.STRENGTH, 20 * 600, 1, false, false)"),
                "boss enrage Strength must be reduced to level II");

        int buffStart = event.indexOf("private void buffNearbyMonsters(MinecraftServer server, boolean mythic)");
        int buffEnd = event.indexOf("private void applyBlackoutTeam", buffStart);
        assertTrue(buffStart >= 0 && buffEnd > buffStart,
                "EventManager must contain buffNearbyMonsters");
        String buff = event.substring(buffStart, buffEnd);
        assertTrue(buff.contains("bloodMoonMonsterStrengthAmplifier"),
                "blood moon Strength must be config-controlled");
        assertTrue(buff.contains("if (strengthAmp >= 0)"),
                "blood moon Strength must be optional/absent for normal events");
        assertFalse(buff.contains("MobEffects.RESISTANCE"),
                "Blood Moon must not give players Resistance");
        assertTrue(buff.contains("int speedAmp = mythic ? cfg.mythicBloodMoonMonsterSpeedAmplifier : cfg.bloodMoonMonsterSpeedAmplifier;"),
                "Blood Moon Speed must use separate normal/mythic amplifiers");
        assertTrue(buff.contains("MobEffects.SPEED, 60, speedAmp"),
                "Blood Moon must still apply Speed to mobs");
        assertFalse(buff.contains("MobEffects.STRENGTH, 60, amp"),
                "old always-on Strength amplifier buff must be gone");

        int finishStart = event.indexOf("public void finishCurrentEvent(");
        int finishEnd = event.indexOf("private void trackLocationAttendees", finishStart);
        assertTrue(finishStart >= 0 && finishEnd > finishStart,
                "EventManager must contain finishCurrentEvent");
        String finish = event.substring(finishStart, finishEnd);
        assertTrue(finish.contains("&& !bloodMoonKills.isEmpty())"),
                "Blood Moon top-slayer reward must not be gated on !silent");
        assertFalse(finish.contains("&& !silent && !bloodMoonKills.isEmpty()"),
                "silent event endings must still pay Blood Moon top-slayer rewards");
        assertTrue(finish.contains("[Relicbound] Blood Moon top slayer reward:"),
                "top-slayer rewards must be written to the server log");
        assertTrue(finish.contains("no credited hostile kills; no kill rewards paid"),
                "empty Blood Moon reward outcome must be logged");

        int awardStart = event.indexOf("private void awardEventParticipation(");
        assertTrue(awardStart >= 0, "EventManager must contain awardEventParticipation");
        String award = event.substring(awardStart, Math.min(event.length(), awardStart + 4500));
        assertTrue(award.contains("[Relicbound] Event participation reward:"),
                "participation rewards must be written to the server log");
        assertTrue(award.contains("only Survival players receive event rewards"),
                "skipped Creative/Spectator rewards must be explained in the log");
    }

    @Test
    void bossHitCapClampsHighHitsButLeavesNormalDamageAlone() {
        assertEquals(55.0f, EventManager.capBossHitDamage(105.0f, 55.0), 0.001f,
                "Hard-mode Lich hunting hit must be clamped to the raw cap");
        assertEquals(55.0f, EventManager.capBossHitDamage(70.0f, 55.0), 0.001f,
                "Normal Lich hunting hit must also be clamped");
        assertEquals(12.0f, EventManager.capBossHitDamage(12.0f, 55.0), 0.001f,
                "hits below the cap must be unchanged");
        assertEquals(105.0f, EventManager.capBossHitDamage(105.0f, 0.0), 0.001f,
                "a zero cap disables the clamp");
    }

    @Test
    void eventStartTellsCreativeTesterWhyRewardsAreIneligible() throws Exception {
        String event = read("src/main/java/com/relicbound/event/EventManager.java");
        assertTrue(event.contains("Event rewards are only paid to Survival players; Creative/Spectator players are ineligible."),
                "event start must tell Creative/Spectator testers that rewards require Survival");
    }
}
