package com.relicbound.tournament;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure state-machine tests for the single-elimination 1v1 bracket. */
class TournamentBracketTest {

    private static List<UUID> players(int count) {
        List<UUID> out = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            out.add(new UUID(0x1000L + i, i + 1L));
        }
        return out;
    }

    private static int expectedBracketSize(int n) {
        int size = 1;
        while (size < n) size <<= 1;
        return size;
    }

    private static int expectedRounds(int n) {
        int rounds = 0;
        int size = 1;
        while (size < n) {
            size <<= 1;
            rounds++;
        }
        return rounds;
    }

    private static int pendingBouts(TournamentBracket bracket, int round) {
        int count = 0;
        for (int i = 0; i < bracket.boutCount(round); i++) {
            TournamentBracket.Bout bout = bracket.bout(round, i);
            if (!bout.isResolved() && bout.playerA() != null && bout.playerB() != null) {
                count++;
            }
        }
        return count;
    }

    @Test
    void rejectsInvalidParticipantLists() {
        assertThrows(IllegalArgumentException.class, () -> new TournamentBracket(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new TournamentBracket(List.of(UUID.randomUUID())));

        UUID duplicate = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,
                () -> new TournamentBracket(List.of(duplicate, duplicate)));
    }

    @Test
    void seedsAndByesForEverySmallBracketSize() {
        for (int n : new int[]{2, 3, 4, 5, 7, 8}) {
            List<UUID> ids = players(n);
            TournamentBracket bracket = new TournamentBracket(ids);

            assertEquals(expectedRounds(n), bracket.totalRounds(), "rounds for N=" + n);
            assertEquals(expectedBracketSize(n), bracket.bracketSize(), "bracket size for N=" + n);
            assertEquals(expectedBracketSize(n) - n, bracket.byeCount(), "byes for N=" + n);
            assertEquals(ids, bracket.participants(), "seed order preserved for N=" + n);

            // Opening round has the expected number of scheduled (non-BYE)
            // bouts, and no phantom bout is exposed as pending.
            int expectedOpeningBouts = n - expectedBracketSize(n) / 2;
            assertEquals(expectedOpeningBouts, pendingBouts(bracket, 0), "opening bouts for N=" + n);

            TournamentBracket.Bout first = bracket.nextPendingBout();
            assertNotNull(first, "a bracket with N=" + n + " must have a playable bout");
            assertEquals(0, first.roundIndex(), "opening bout first for N=" + n);
            assertFalse(first.bye(), "opening played bout is not a bye for N=" + n);
            assertFalse(bracket.isComplete(), "bracket is not complete before play for N=" + n);
            assertNull(bracket.getChampion(), "no champion before play for N=" + n);
        }
    }

    @Test
    void byesAreSpreadAcrossTheBracketAndAdvanceImmediately() {
        List<UUID> ids = players(5);
        TournamentBracket bracket = new TournamentBracket(ids);

        // Standard seeding for 5 players: seeds 1,2,3 get opening BYEs while
        // seeds 4 and 5 play the only first-round match.
        assertEquals(3, bracket.byeCount());
        assertEquals(1, pendingBouts(bracket, 0));
        // The only opening bout is seed 4 (index 3) vs seed 5 (index 4).
        assertEquals(ids.get(3), bracket.nextPendingBout().playerA());
        assertEquals(ids.get(4), bracket.nextPendingBout().playerB());

        // Seed 1 (index 0) and seed 2 (index 1) are already waiting in the
        // semifinals after their BYEs.
        assertEquals(ids.get(0), bracket.bout(1, 0).playerA());
        assertEquals(ids.get(1), bracket.bout(1, 1).playerA());
        assertEquals(ids.get(2), bracket.bout(1, 1).playerB());
        assertNull(bracket.bout(1, 0).playerB(), "winner of the 4v5 match is still pending");
    }

    @Test
    void n3AndN7PlaceExactlyOneByeInTheOpeningRound() {
        for (int n : new int[]{3, 7}) {
            TournamentBracket bracket = new TournamentBracket(players(n));
            assertEquals(1, bracket.byeCount(), "single bye for N=" + n);
            assertEquals((n - 1) / 2, pendingBouts(bracket, 0), "played opening bouts for N=" + n);
        }
    }

    @Test
    void fullProgressionReachesTheChampion() {
        List<UUID> ids = players(4);
        TournamentBracket bracket = new TournamentBracket(ids);

        assertEquals("Semifinals", TournamentBracket.roundLabel(0, bracket.totalRounds()));
        assertEquals("Finals", TournamentBracket.roundLabel(1, bracket.totalRounds()));

        int guard = 0;
        while (!bracket.isComplete() && guard++ < 16) {
            TournamentBracket.Bout bout = bracket.startNextBout();
            assertNotNull(bout, "bout should be available before completion");
            bracket.recordBoutResult(bout.playerA());
        }

        assertTrue(bracket.isComplete());
        assertEquals(ids.get(0), bracket.getChampion());
        assertEquals(bracket.totalRounds(), bracket.currentRoundIndex());
        assertNull(bracket.nextPendingBout());
    }

    @Test
    void quarterfinalsSemifinalsAndFinalsProgression() {
        List<UUID> ids = players(8);
        TournamentBracket bracket = new TournamentBracket(ids);

        assertEquals("Quarterfinals", TournamentBracket.roundLabel(0, bracket.totalRounds()));
        assertEquals("Semifinals", TournamentBracket.roundLabel(1, bracket.totalRounds()));
        assertEquals("Finals", TournamentBracket.roundLabel(2, bracket.totalRounds()));

        int guard = 0;
        while (!bracket.isComplete() && guard++ < 32) {
            TournamentBracket.Bout bout = bracket.startNextBout();
            assertNotNull(bout);
            bracket.recordBoutResult(bout.playerA());
        }

        assertTrue(bracket.isComplete());
        // Every bout is won by playerA, so the top seed wins the final.
        assertEquals(ids.get(0), bracket.getChampion());
    }

    @Test
    void activeBoutForfeitAwardsOpponentImmediately() {
        List<UUID> ids = players(4);
        TournamentBracket bracket = new TournamentBracket(ids);

        TournamentBracket.Bout opening = bracket.startNextBout();
        assertNotNull(opening);
        UUID loser = opening.playerA();
        UUID winner = opening.playerB();

        TournamentBracket.ForfeitResult result = bracket.forfeit(loser);
        assertTrue(result.applied());
        assertTrue(result.wasActiveBout());
        assertEquals(winner, result.awardedWinner());
        assertTrue(opening.isResolved());
        assertEquals(winner, opening.winnerId());
        assertNull(bracket.currentBout());

        // The other semifinal is now the next playable bout.
        TournamentBracket.Bout next = bracket.startNextBout();
        assertNotNull(next);
        assertEquals(0, next.roundIndex());
        assertEquals(1, next.boutIndex());
    }

    @Test
    void waitingPlayerForfeitGivesFutureOpponentAnAutomaticPass() {
        List<UUID> ids = players(5);
        TournamentBracket bracket = new TournamentBracket(ids);

        UUID waiting = ids.get(0); // advanced from a first-round BYE
        TournamentBracket.ForfeitResult result = bracket.forfeit(waiting);
        assertTrue(result.applied());
        assertFalse(result.wasActiveBout());

        // The sole opening bout is still played normally.
        TournamentBracket.Bout opening = bracket.startNextBout();
        assertNotNull(opening);
        assertEquals(ids.get(3), opening.playerA());
        UUID openingWinner = ids.get(3);
        bracket.recordBoutResult(openingWinner);

        // The forfeited seed must not get stuck in the semifinal: the opening
        // winner receives an automatic BYE win and advances to the final.
        TournamentBracket.Bout semifinal = bracket.bout(1, 0);
        assertTrue(semifinal.isResolved());
        assertTrue(semifinal.bye());
        assertEquals(openingWinner, semifinal.winnerId());

        TournamentBracket.Bout finalBout = bracket.bout(2, 0);
        assertEquals(openingWinner, finalBout.playerA());

        // The other semifinal, seeds 2 vs 3, is still played normally.
        TournamentBracket.Bout otherSemi = bracket.startNextBout();
        assertNotNull(otherSemi);
        assertEquals(1, otherSemi.roundIndex());
        assertEquals(1, otherSemi.boutIndex());
        bracket.recordBoutResult(otherSemi.playerA());

        assertNotNull(bracket.startNextBout());
        assertEquals(2, bracket.currentRoundIndex());
    }

    @Test
    void forfeitForAnEliminatedPlayerIsIgnored() {
        List<UUID> ids = players(4);
        TournamentBracket bracket = new TournamentBracket(ids);
        TournamentBracket.Bout opening = bracket.startNextBout();
        UUID loser = opening.playerA();
        bracket.recordBoutResult(opening.playerB());

        TournamentBracket.ForfeitResult result = bracket.forfeit(loser);
        assertFalse(result.applied());
        assertFalse(bracket.isStillIn(loser));
    }

    @Test
    void roundLabelsAndSummaryFormatting() {
        assertEquals("Round 1", TournamentBracket.roundLabel(0, 4));
        assertEquals("Quarterfinals", TournamentBracket.roundLabel(1, 4));
        assertEquals("Semifinals", TournamentBracket.roundLabel(2, 4));
        assertEquals("Finals", TournamentBracket.roundLabel(3, 4));
        assertEquals("Quarterfinals", TournamentBracket.roundLabel(0, 3));
        assertEquals("Semifinals", TournamentBracket.roundLabel(0, 2));
        assertEquals("Finals", TournamentBracket.roundLabel(0, 1));
        assertEquals("Round 1", TournamentBracket.roundLabel(0, 5));

        List<UUID> ids = players(4);
        List<String> names = List.of("Alice", "Bob", "Cara", "Dane");
        TournamentBracket bracket = new TournamentBracket(ids);

        int guard = 0;
        while (!bracket.isComplete() && guard++ < 16) {
            TournamentBracket.Bout bout = bracket.startNextBout();
            assertNotNull(bout);
            bracket.recordBoutResult(bout.playerA());
        }

        String summary = bracket.formatSummary(id -> names.get(ids.indexOf(id)));
        assertTrue(summary.contains("Semifinals"), summary);
        assertTrue(summary.contains("Finals"), summary);
        assertTrue(summary.contains("Champion: Alice"), summary);
        assertTrue(summary.contains("4 players"), summary);
    }

    @Test
    void randomConstructorOnlyPermutesParticipantsAndIsReproducible() {
        List<UUID> ids = players(7);
        TournamentBracket first = new TournamentBracket(ids, new Random(42L));
        TournamentBracket second = new TournamentBracket(ids, new Random(42L));

        assertEquals(first.participants(), second.participants());
        assertEquals(ids.size(), new java.util.HashSet<>(first.participants()).size());
        assertTrue(new java.util.HashSet<>(first.participants()).containsAll(ids));
        // Caller's list is not mutated by the shuffle.
        assertEquals(players(7), ids);
    }
}
