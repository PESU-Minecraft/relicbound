package com.relicbound.util;

import com.relicbound.RelicboundCommands;
import com.relicbound.RelicboundCommands.RelicLeaderboard;
import com.relicbound.relic.RelicType;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelicUxAndLeaderboardTest {

    private static final List<String> FORBIDDEN_SECRET_RESKINS = List.of(
            "gae bolg", "yamato", "ginrei", "kojak", "seele",
            "radiance", "crescent rose", "sulfuras", "gorehowl"
    );

    @Test
    void defaultRelicStringsNeverLeakSecretAnvilReskins() {
        for (RelicType type : RelicType.values()) {
            List<String> playerFacing = new ArrayList<>();
            playerFacing.add(type.displayName);
            playerFacing.add(type.flavor);
            playerFacing.add(type.description);
            playerFacing.add(type.description());
            playerFacing.add(type.lore());
            playerFacing.add(type.tradeoff);
            playerFacing.add(type.roleSummary());
            playerFacing.add(type.passiveSummary());
            playerFacing.add(type.activeSummary());
            playerFacing.add(type.mythicSummary());
            playerFacing.add(type.mythicPerkLine());
            playerFacing.add(type.ability1Name);
            playerFacing.add(type.ability2Name);
            playerFacing.addAll(type.shiftDetails());
            playerFacing.addAll(type.defaultLoreLines());
            playerFacing.addAll(type.mythicLoreLines());
            playerFacing.addAll(type.compactTooltipLines(true, false));
            playerFacing.addAll(type.compactTooltipLines(true, true));

            String joined = String.join("\n", playerFacing).toLowerCase(java.util.Locale.ROOT);
            for (String forbidden : FORBIDDEN_SECRET_RESKINS) {
                assertFalse(joined.contains(forbidden),
                        type.name() + " leaks secret reskin name: " + forbidden);
            }
        }

        String whisperwind = String.join(" ",
                RelicType.WHISPERWIND.description,
                RelicType.WHISPERWIND.mythicPerkLine(),
                String.join(" ", RelicType.WHISPERWIND.shiftDetails()));
        assertTrue(whisperwind.contains("Skyward Javelin"),
                "Whisperwind should use the clean Skyward Javelin name");
    }

    @Test
    void baseRelicTooltipsContainZeroVoiceOrMythicText() {
        for (RelicType type : RelicType.values()) {
            List<String> baseTooltip = new ArrayList<>();
            baseTooltip.addAll(type.compactTooltipLines(false, false));
            baseTooltip.addAll(type.compactTooltipLines(false, true));
            baseTooltip.addAll(type.defaultLoreLines());
            String joined = String.join("\n", baseTooltip).toLowerCase(Locale.ROOT);
            assertFalse(joined.contains("voice"),
                    type.name() + " base tooltip leaks global voice keybind");
            assertFalse(joined.contains("mythic"),
                    type.name() + " base tooltip leaks Mythic stats/text");
        }
    }

    @Test
    void welcomeCardOmitsRelicActiveAndAdvertisesTestRange() {
        List<Component> card = RelicboundCommands.buildWelcomeCard("Tester");
        assertEquals(4, card.size(), "welcome card must stay 4 lines");
        List<String> lines = card.stream().map(Component::getString).toList();
        String joined = String.join("\n", lines);
        assertFalse(joined.contains("Relic Active"),
                "welcome card must not advertise the removed [R] Relic Active bind");
        assertTrue(joined.contains("/relics test"),
                "welcome card must point players at /relics test");
        assertEquals("[PESU MC S4] Welcome, Tester!", lines.get(0));
        assertEquals("[J] Quests  •  [M] Map & Claims  •  [V] Voice", lines.get(1));
        assertEquals("Relicbound: [/relics guide]  [/relics leaderboard]", lines.get(2));
        assertEquals("Want to test every weapon safely? Try [/relics test]", lines.get(3));
    }

    @Test
    void onlyTheFourRealMythicsExposeMythicSummaries() {
        List<RelicType> realMythics = List.of(
                RelicType.STORMCALLER_AXE,
                RelicType.PHANTOM_BLADE,
                RelicType.BLOODFANG_MACE,
                RelicType.SOULREAPER_BOW
        );
        for (RelicType type : RelicType.values()) {
            boolean expected = realMythics.contains(type);
            assertEquals(expected, type.hasRealMythic(), type.name() + " hasRealMythic");
            if (expected) {
                assertFalse(type.mythicSummary().isBlank(),
                        type.name() + " must have a mythic summary");
                assertFalse(type.mythicPerkLine().isBlank(),
                        type.name() + " must keep its mythic perk line");
                assertTrue(type.mythicLoreLines().size() >= 6,
                        type.name() + " mythic lore must stay multi-line");
                assertTrue(type.mythicLoreLines().get(0).contains("1-of-1"),
                        type.name() + " mythic lore must advertise 1-of-1");
            } else {
                assertEquals("", type.mythicSummary(),
                        type.name() + " must have no mythic summary");
                assertEquals("", type.mythicPerkLine(),
                        type.name() + " must have no dead mythic perk line");
            }
        }
    }

    @Test
    void summariesAreConciseAndTooltipCoreStaysCompact() {
        for (RelicType type : RelicType.values()) {
            assertFalse(type.roleSummary().isBlank(), type.name() + " role");
            assertFalse(type.passiveSummary().isBlank(), type.name() + " passive");
            assertFalse(type.activeSummary().isBlank(), type.name() + " active");
            assertTrue(type.passiveSummary().length() <= 65,
                    type.name() + " passive too long: " + type.passiveSummary().length());
            assertTrue(type.activeSummary().length() <= 65,
                    type.name() + " active too long: " + type.activeSummary().length());
            assertTrue(type.mythicSummary().length() <= 65,
                    type.name() + " mythic too long: " + type.mythicSummary().length());
            assertFalse(type.shiftDetails().isEmpty(), type.name() + " shift details");

            List<String> collapsed = type.compactTooltipLines(false, false);
            assertEquals(3, collapsed.size(),
                    type.name() + " collapsed normal tooltip should be 3 core lines");
            assertTrue(collapsed.get(1).startsWith("Passive: "));
            assertTrue(collapsed.get(2).startsWith("Press R: "));

            List<String> collapsedMythic = type.compactTooltipLines(true, false);
            if (type.hasRealMythic()) {
                assertEquals(4, collapsedMythic.size(),
                        type.name() + " collapsed mythic tooltip should be 4 core lines");
                assertEquals("MYTHIC • 1-of-1", collapsedMythic.get(0));
                assertTrue(collapsedMythic.get(3).startsWith("Mythic: "));
            } else {
                assertEquals(3, collapsedMythic.size(),
                        type.name() + " has no misleading mythic tooltip row");
            }

            List<String> expanded = type.compactTooltipLines(false, true);
            assertEquals(1 + type.shiftDetails().size(), expanded.size());
            assertFalse(RelicType.HOLD_SHIFT_HINT.isBlank());
        }
    }

    @Test
    void leaderboardSortingIsDeterministicWithTieBreakers() {
        Map<String, Integer> scores = new LinkedHashMap<>();
        scores.put("Bob", 5);
        scores.put("alice", 5);
        scores.put("Cara", 7);
        scores.put("dave", 5);
        List<Map.Entry<String, Integer>> desc = RelicLeaderboard.sortDesc(scores);
        assertEquals(List.of("Cara", "alice", "Bob", "dave"),
                desc.stream().map(Map.Entry::getKey).toList());

        Map<String, Double> times = new LinkedHashMap<>();
        times.put("slow", 30.0);
        times.put("zeta", 15.0);
        times.put("Alpha", 15.0);
        times.put("fast", 12.5);
        List<Map.Entry<String, Double>> asc = RelicLeaderboard.sortAsc(times);
        assertEquals(List.of("fast", "Alpha", "zeta", "slow"),
                asc.stream().map(Map.Entry::getKey).toList());
    }

    @Test
    void titleAssignmentIsDeterministicAcrossAllFiveBoards() {
        List<Map.Entry<String, Double>> spiral = List.of(
                Map.entry("Speedy", 22.5), Map.entry("Champ", 25.0));
        List<Map.Entry<String, Double>> line = List.of(
                Map.entry("Champ", 18.0), Map.entry("Speedy", 19.0));
        List<Map.Entry<String, Integer>> duels = List.of(
                Map.entry("Runner", 12), Map.entry("Champ", 9));
        List<Map.Entry<String, Integer>> bosses = List.of(
                Map.entry("Champ", 8), Map.entry("Runner", 4));
        List<Map.Entry<String, Integer>> tournaments = List.of(
                Map.entry("Champ", 3), Map.entry("Runner", 1));
        List<Map.Entry<String, Integer>> quests = List.of(
                Map.entry("Champ", 20), Map.entry("Speedy", 15));

        assertEquals(List.of("[Parkour King]", "[Boss Slayer]", "[Grand Champion]", "[Quest Master]"),
                RelicLeaderboard.earnedTitlesForPlayer("Champ", spiral, line,
                        duels, bosses, tournaments, quests));
        assertEquals(List.of("[Parkour King]"),
                RelicLeaderboard.earnedTitlesForPlayer("Speedy", spiral, line,
                        duels, bosses, tournaments, quests));
        assertEquals(List.of("[Duel Champion]"),
                RelicLeaderboard.earnedTitlesForPlayer("runner", spiral, line,
                        duels, bosses, tournaments, quests));
        assertTrue(RelicLeaderboard.earnedTitlesForPlayer("Nobody", spiral, line,
                duels, bosses, tournaments, quests).isEmpty());

        // Zero-score boards never award a title.
        List<Map.Entry<String, Integer>> emptyScores = List.of(Map.entry("Ghost", 0));
        assertTrue(RelicLeaderboard.earnedTitlesForPlayer("Ghost", new ArrayList<>(),
                new ArrayList<>(), emptyScores, emptyScores, emptyScores, emptyScores).isEmpty());

        // Map-based convenience overload matches the list-based helper.
        Map<String, Double> parkour = Map.of("Speedy", 19.0, "Champ", 18.0);
        Map<String, Integer> duelMap = Map.of("Runner", 12, "Champ", 9);
        Map<String, Integer> bossMap = Map.of("Champ", 8);
        Map<String, Integer> tourneyMap = Map.of("Champ", 3);
        Map<String, Integer> questMap = Map.of("Champ", 20);
        assertEquals(
                RelicLeaderboard.earnedTitlesForPlayer("Champ", spiral, line,
                        duels, bosses, tournaments, quests),
                RelicLeaderboard.earnedTitlesForPlayer("Champ", parkour,
                        duelMap, bossMap, tourneyMap, questMap));
    }
}
