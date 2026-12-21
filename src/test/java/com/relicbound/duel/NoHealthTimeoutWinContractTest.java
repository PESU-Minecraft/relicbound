package com.relicbound.duel;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;

/**
 * Guards the PvP timeout policy: neither duels nor tournament bracket bouts
 * may declare a winner by remaining health, damage tiebreak or coin flip.
 */
class NoHealthTimeoutWinContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/java/com/relicbound/", relative));
    }

    @Test
    void duelHasNoHealthTimeoutWinner() throws Exception {
        String duel = read("duel/DuelMatch.java");
        assertFalse(duel.contains("higherHealthTeam"),
                "DuelMatch must not pick the higher-health team at timeout");
        assertFalse(duel.contains("matchTimeoutTicks"),
                "DuelMatch must not finish a live duel on a countdown");
        assertFalse(duel.contains("duelMaxDurationSeconds"),
                "DuelMatch must not read a duration-based health-winner timeout");
    }

    @Test
    void tournamentBracketHasNoTimeoutWinner() throws Exception {
        String tournament = read("tournament/TournamentManager.java");
        assertFalse(tournament.contains("BOUT_MAX_TICKS"),
                "PvP bracket must not hard-cap bouts with a health-winner timeout");
        assertFalse(tournament.contains("chooseTimeoutWinner"),
                "PvP bracket must not choose a timeout winner by HP/damage/flip");
        assertFalse(tournament.contains("Bout timed out"),
                "PvP bracket must not resolve bouts via timeout");
        assertFalse(tournament.contains("recordBoutDamage"),
                "remove the orphaned timeout damage tiebreak hook");
    }
}
