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
        assertFalse(config.has("bossMaxNearbyScalingPlayers"),
                "boss HP scaling must be uncapped again");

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
        assertFalse(event.contains("bossMaxNearbyScalingPlayers"),
                "spawnWorldBoss must not cap nearby-player HP scaling anymore");
        assertTrue(event.contains("cfg.mythicBossBaseHp + cfg.mythicBossHpPerNearbyPlayer * Math.max(1, nearby)"),
                "mythic boss HP must use the original uncapped nearby player count");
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
    void eventStartTellsCreativeTesterWhyRewardsAreIneligible() throws Exception {
        String event = read("src/main/java/com/relicbound/event/EventManager.java");
        assertTrue(event.contains("Event rewards are only paid to Survival players; Creative/Spectator players are ineligible."),
                "event start must tell Creative/Spectator testers that rewards require Survival");
    }
}
