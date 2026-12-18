package com.relicbound.relic;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.duel.DuelArenaPool;
import com.relicbound.duel.DuelArenaSpec;
import com.relicbound.relic.weapon.RelicWeaponContext;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source/resource contract tests for relic tooltips, command copy, the
 * inactivity-reclaim policy, boss-loot attribution and KOTH ring sharing.
 * Pure JUnit 5 + file reads so they run fast in CI without booting a server.
 */
class RelicTooltipAndPolicyTest {

    private static final List<String> STALE_STRINGS = List.of(
            "Competitor quest",
            "4-Day Inactivity",
            "4 days of inactivity",
            "Every 2 hits",
            "10.5b",
            "G / Home = Party");

    private static String read(String relativePath) throws Exception {
        return Files.readString(Path.of(relativePath));
    }

    @Test
    void relicCopySourcesContainNoStaleStrings() throws Exception {
        List<String> sources = List.of(
                "src/main/java/com/relicbound/relic/RelicType.java",
                "src/main/java/com/relicbound/client/RelicGuideScreen.java",
                "src/main/java/com/relicbound/RelicboundCommands.java",
                "src/main/java/com/relicbound/quest/QuestManager.java");
        for (String path : sources) {
            String source = read(path);
            for (String stale : STALE_STRINGS) {
                assertFalse(source.contains(stale),
                        path + " still contains stale text: \"" + stale + "\"");
            }
        }
    }

    @Test
    void relicTypeReflectsReconciledInactivityMythicAndBlackhandPolicy() throws Exception {
        String type = read("src/main/java/com/relicbound/relic/RelicType.java");
        assertTrue(type.contains("10-Day Inactivity Reclaim"),
                "RelicType must show '10-Day Inactivity Reclaim' on Mythic lore");
        assertTrue(type.contains("+4.0"),
                "RelicType must show Phantom Blade Mythic Shadow Strike +4.0");
        assertTrue(type.contains("10b") || type.contains("10.0b"),
                "RelicType must show Phantom Blade Mythic Blink 10b (or 10.0b)");
        assertTrue(type.contains("7.5b"),
                "RelicType must show Phantom Blade Mythic forward Blink 7.5b");
        assertTrue(type.contains("Every 3 hits"),
                "RelicType must show Blackhand Cinder at Every 3 hits on both variants");

        JsonObject relics = JsonParser.parseString(
                read("src/main/resources/relicbound/relics.json")).getAsJsonObject();
        JsonObject phantom = relics.getAsJsonObject("phantom_blade");
        JsonObject shadowStrike = phantom.getAsJsonObject("shadow_strike");
        assertEquals(4.0, shadowStrike.get("mythic_bonus_damage").getAsDouble(), 1.0E-9,
                "relics.json Phantom Blade mythic_bonus_damage must be 4.0");
        JsonObject blink = phantom.getAsJsonObject("blink");
        assertEquals(10.0, blink.get("mythic_target_range").getAsDouble(), 1.0E-9,
                "relics.json Phantom Blade mythic_target_range must be 10.0");
        assertEquals(7.5, blink.get("mythic_forward_range").getAsDouble(), 1.0E-9,
                "relics.json Phantom Blade mythic_forward_range must be 7.5");
        JsonObject cinder = relics.getAsJsonObject("bloodfang_mace").getAsJsonObject("cinder");
        assertEquals(3, cinder.get("base_hits").getAsInt(),
                "relics.json Blackhand base Cinder hits must be 3");
        assertEquals(3, cinder.get("mythic_base_hits").getAsInt(),
                "relics.json Blackhand Mythic Cinder hits must be 3");

        JsonObject serverConfig = JsonParser.parseString(
                read("server/config/relicbound.json")).getAsJsonObject();
        assertEquals(10, serverConfig.get("relicInactivityReclaimDays").getAsInt(),
                "server/config/relicbound.json relicInactivityReclaimDays must be 10");
    }

    @Test
    void eventManagerAllAlliedUsesFullFriendlyCheckAndBossMvpGetsPrimaryLoot() throws Exception {
        String event = read("src/main/java/com/relicbound/event/EventManager.java");

        int allAlliedStart = event.indexOf("private boolean allAllied(");
        assertTrue(allAlliedStart >= 0, "EventManager must define allAllied(");
        int allAlliedEnd = event.indexOf("private void winKoth(", allAlliedStart);
        assertTrue(allAlliedEnd > allAlliedStart,
                "EventManager must define winKoth( right after allAllied(");
        String allAllied = event.substring(allAlliedStart, allAlliedEnd);
        assertTrue(allAllied.contains("isFriendly("),
                "allAllied must use the full RELICS.isFriendly check");
        assertFalse(allAllied.contains("isAlly("),
                "allAllied must not use the scoreboard-only isAlly( check");

        int bossStart = event.indexOf("Boss Raid kill");
        assertTrue(bossStart >= 0, "EventManager must contain the Boss Raid kill block");
        int bossEnd = event.indexOf("Boss Damage — Top 3", bossStart);
        assertTrue(bossEnd > bossStart,
                "EventManager must print the Boss Damage top-3 breakdown after rewards");
        String bossBlock = event.substring(bossStart, bossEnd);

        int primaryStart = bossBlock.indexOf("ServerPlayer primary");
        assertTrue(primaryStart >= 0, "boss kill block must resolve a primary reward recipient");
        int primaryEnd = bossBlock.indexOf("if (primary != null)", primaryStart);
        assertTrue(primaryEnd > primaryStart,
                "boss kill block must check primary != null after selecting the recipient");
        String primarySelection = bossBlock.substring(primaryStart, primaryEnd);
        assertTrue(primarySelection.contains("topDamager"),
                "primary reward recipient must consider topDamager (MVP): " + primarySelection);
        assertTrue(primarySelection.contains("creditedKiller"),
                "primary reward recipient must retain creditedKiller as fallback: "
                        + primarySelection);
        assertTrue(primarySelection.indexOf("topDamager")
                        < primarySelection.indexOf("creditedKiller"),
                "topDamager (MVP) must be preferred ahead of creditedKiller: " + primarySelection);
        assertTrue(bossBlock.contains("awardUnclaimedMythic(server, primary"),
                "the 1-of-1 Mythic roll must go to primary (MVP)");
        assertTrue(bossBlock.contains("giveOrDrop(primary"),
                "primary loot must go to primary (MVP)");
    }

    @Test
    void chooseRelicHonorsRelicGracePeriod() throws Exception {
        String source = read("src/main/java/com/relicbound/relic/RelicManager.java");
        int start = source.indexOf("public boolean chooseRelic(");
        assertTrue(start >= 0, "RelicManager must define chooseRelic(");
        int end = source.indexOf("public ItemStack awardSpecificRelic(", start);
        assertTrue(end > start, "RelicManager must define awardSpecificRelic( after chooseRelic(");
        String chooseRelic = source.substring(start, end);
        assertTrue(chooseRelic.contains("areRelicsUnlocked("),
                "chooseRelic must check areRelicsUnlocked() before spending a Relic Token");
        assertTrue(chooseRelic.contains("remainingGraceMinutes")
                        || chooseRelic.contains("grace period"),
                "chooseRelic must explain the grace-period gate to the player");
        int unlockCheck = chooseRelic.indexOf("areRelicsUnlocked(");
        int tokenSpend = chooseRelic.indexOf("consumePlayerTokens(");
        assertTrue(tokenSpend < 0 || unlockCheck < tokenSpend,
                "chooseRelic must check the grace period before consuming the Token");
    }

    @Test
    void twoHandedMainHandRuleCoversAllSevenCombatRelics() {
        List<RelicType> combatRelics = List.of(
                RelicType.STORMCALLER_AXE,
                RelicType.PHANTOM_BLADE,
                RelicType.BLOODFANG_MACE,
                RelicType.SOULREAPER_BOW,
                RelicType.DAWNBREAKER,
                RelicType.WHISPERWIND,
                RelicType.BLIGHT_SCYTHE);
        for (RelicType type : combatRelics) {
            assertTrue(RelicWeaponContext.isTwoHandedMainHandRelic(type),
                    type.name() + " must be covered by isTwoHandedMainHandRelic");
        }
        for (RelicType type : RelicType.values()) {
            assertEquals(combatRelics.contains(type),
                    RelicWeaponContext.isTwoHandedMainHandRelic(type),
                    type.name() + " two-handed main-hand status must cover exactly the "
                            + "7 combat relics");
        }
    }

    @Test
    void craftRelicExemptsArchitectScepterFromGracePeriod() throws Exception {
        String source = read("src/main/java/com/relicbound/relic/RelicManager.java");
        int start = source.indexOf("public boolean craftRelic(");
        assertTrue(start >= 0, "RelicManager must define craftRelic(");
        int end = source.indexOf("public boolean chooseRelic(", start);
        assertTrue(end > start, "RelicManager must define chooseRelic( after craftRelic(");
        String craftRelic = source.substring(start, end);

        int graceCheck = craftRelic.indexOf("areRelicsUnlocked(");
        assertTrue(graceCheck >= 0,
                "craftRelic must still gate normal relics on areRelicsUnlocked()");
        String guard = ifConditionAt(craftRelic, graceCheck);
        assertTrue(guard.contains("ARCHITECT_SCEPTER"),
                "craftRelic grace-period guard must exempt ARCHITECT_SCEPTER, got: " + guard);
    }

    @Test
    void defaultDuelArenaPoolSlotsFitWellInside20kInitialBorder() {
        final int halfBorder = 20_000 / 2; // worldborder set 20000 => ±10,000 radius
        final int comfortableRadius = 5_000;
        for (int slot = 0; slot < DuelArenaPool.MAX_SLOTS; slot++) {
            for (DuelArenaSpec spec : DuelArenaSpec.builtInList()) {
                BlockPos origin = DuelArenaPool.computeSlotOrigin(0, 0, slot, spec.sizeY, 320);
                int minX = origin.getX();
                int maxX = origin.getX() + spec.sizeX;
                int minZ = origin.getZ();
                int maxZ = origin.getZ() + spec.sizeZ;
                for (int x : new int[]{minX, maxX}) {
                    for (int z : new int[]{minZ, maxZ}) {
                        assertTrue(Math.abs(x) < halfBorder && Math.abs(z) < halfBorder,
                                "slot " + slot + " (" + spec.id + ") corner " + x + "," + z
                                        + " must lie inside the ±10,000 initial border");
                        double radius = Math.hypot(x, z);
                        assertTrue(radius < comfortableRadius,
                                "slot " + slot + " (" + spec.id + ") corner radius " + radius
                                        + " should sit well inside the ±10,000 initial border");
                    }
                }
            }
        }
    }

    private static String ifConditionAt(String source, int index) {
        int ifStart = source.lastIndexOf("if (", index);
        if (ifStart < 0) return "";
        int condStart = ifStart + 4;
        int depth = 0;
        for (int i = condStart; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (depth == 0) return source.substring(condStart, i);
                depth--;
            }
        }
        return source.substring(condStart);
    }
}
