package com.relicbound.event;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Source contract: boss MVP bookkeeping must use the same eligible top
 * damage dealer as primary loot, never the raw ranking head.
 */
class BossMvpEligibilityContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path));
    }

    @Test
    void bossMvpUsesEligibleTopDamagerAndEligibleKillerFallback() throws Exception {
        String event = read("src/main/java/com/relicbound/event/EventManager.java");

        int bossStart = event.indexOf("Boss Raid kill");
        assertTrue(bossStart >= 0, "EventManager must contain the Boss Raid kill block");
        int bossEnd = event.indexOf("// Bounty Hunt target killed", bossStart);
        assertTrue(bossEnd > bossStart,
                "EventManager must end the boss kill block before bounty handling");
        String bossBlock = event.substring(bossStart, bossEnd);

        int topLoopStart = bossBlock.indexOf("ServerPlayer topDamager = null;");
        int mvpStart = bossBlock.indexOf("UUID mvpUuid = null;", topLoopStart);
        assertTrue(topLoopStart >= 0 && mvpStart > topLoopStart,
                "boss block must compute topDamager before the MVP selection");
        String topLoop = bossBlock.substring(topLoopStart, mvpStart);
        assertTrue(topLoop.contains("isEligible(candidate)"),
                "topDamager must skip offline/creative/ineligible damage contributors");
        assertTrue(topLoop.contains("topDamager = candidate;"),
                "the first eligible ranking entry must become topDamager");
        assertTrue(topLoop.contains("topDamagerDamage = entry.getValue();"),
                "topDamager must retain the matching damage total");

        int primaryStart = bossBlock.indexOf("ServerPlayer primary", mvpStart);
        assertTrue(primaryStart > mvpStart,
                "boss block must resolve primary rewards after MVP selection");
        String mvpSelection = bossBlock.substring(mvpStart, primaryStart);

        assertFalse(mvpSelection.contains("ranking.get(0)"),
                "MVP must not be selected from raw ranking.get(0): " + mvpSelection);
        assertTrue(mvpSelection.contains("topDamager != null"),
                "MVP must be taken from the eligible topDamager: " + mvpSelection);
        assertTrue(mvpSelection.contains("mvpUuid = topDamager.getUUID();"),
                "MVP uuid must come from topDamager");
        assertTrue(mvpSelection.contains("mvpName = topDamager.getName().getString();"),
                "MVP name must come from topDamager");
        assertTrue(mvpSelection.contains("mvpDamage = topDamagerDamage;"),
                "MVP damage must come from topDamager's recorded damage");
        assertTrue(mvpSelection.contains("isEligible(creditedKiller)"),
                "MVP fallback must require an eligible credited killer");
        assertTrue(mvpSelection.contains("mvpUuid = creditedKiller.getUUID();"),
                "MVP fallback uuid must come from creditedKiller");
        assertTrue(mvpSelection.contains("mvpName = creditedKiller.getName().getString();"),
                "MVP fallback name must come from creditedKiller");
        assertTrue(mvpSelection.indexOf("topDamager != null")
                        < mvpSelection.indexOf("isEligible(creditedKiller)"),
                "eligible topDamager must be preferred ahead of creditedKiller fallback");

        int primaryEnd = bossBlock.indexOf("if (primary != null)", primaryStart);
        assertTrue(primaryEnd > primaryStart,
                "boss block must check primary != null after selecting the recipient");
        String primarySelection = bossBlock.substring(primaryStart, primaryEnd);
        assertTrue(primarySelection.contains("topDamager != null"),
                "primary loot recipient must use the same eligible topDamager");
        assertTrue(primarySelection.contains("isEligible(creditedKiller)"),
                "primary loot fallback must use the eligible credited killer");
        assertTrue(primarySelection.indexOf("topDamager")
                        < primarySelection.indexOf("creditedKiller"),
                "primary loot must prefer the eligible topDamager over creditedKiller");

        assertTrue(bossBlock.contains("recordBossMvp(mvpUuid, mvpName)"),
                "the recorded MVP must match the selected mvpUuid/mvpName");
        assertTrue(bossBlock.contains("\"★ BOSS MVP: \" + mvpName"),
                "the MVP announcement must match the selected mvpUuid/mvpName");
    }
}
