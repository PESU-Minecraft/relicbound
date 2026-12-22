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
 * Balance contract for the post-playtest event fixes: boss HP is capped/lowered,
 * Blood Moon no longer piles huge flat Strength damage onto every mob (players
 * get Resistance instead), and event rewards are logged/paid even when an event
 * ends silently.
 */
class EventBalanceContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void shippedBossHpAndBloodMoonTuningAreModerate() throws Exception {
        JsonObject config = JsonParser.parseString(
                read("server/config/relicbound.json")).getAsJsonObject();
        assertTrue(config.get("bossBaseHp").getAsDouble() <= 200.0,
                "normal boss base HP must stay moderate");
        assertTrue(config.get("bossHpPerNearbyPlayer").getAsDouble() <= 60.0,
                "normal boss per-player HP scaling must stay moderate");
        assertTrue(config.get("mythicBossBaseHp").getAsDouble() <= 320.0,
                "mythic boss base HP must stay moderate");
        assertTrue(config.get("mythicBossHpPerNearbyPlayer").getAsDouble() <= 100.0,
                "mythic boss per-player HP scaling must stay moderate");
        int cap = config.get("bossMaxNearbyScalingPlayers").getAsInt();
        assertTrue(cap >= 1 && cap <= 8,
                "boss nearby-player scaling must be capped to a small party, got " + cap);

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
        assertTrue(event.contains("int scaledPlayers = Math.min(Math.max(1, nearby), Math.max(1, cfg.bossMaxNearbyScalingPlayers));"),
                "spawnWorldBoss must cap nearby-player HP scaling");
        assertTrue(event.contains("cfg.mythicBossBaseHp + cfg.mythicBossHpPerNearbyPlayer * scaledPlayers"),
                "mythic boss HP must use the capped player scale");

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
