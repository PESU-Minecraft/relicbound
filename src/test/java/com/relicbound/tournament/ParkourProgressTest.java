package com.relicbound.tournament;

import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-Java tests for the checkpoint trigger shape and the parkour timeout
 * ranking helper. No server or world is created.
 */
class ParkourProgressTest {

    private static final BlockPos LINE_GATE = new BlockPos(1000, 103, 1067);

    @Test
    void lineGatePlateTriggersWithFeetOneBlockAbove() {
        // The plate block is at y=103, so a player standing on it has feet y=104.
        assertTrue(ParkourCourse.isAtCheckpoint(1000.5, 104.0, 1067.5, LINE_GATE));
        assertTrue(ParkourCourse.isAtCheckpoint(1002.4, 104.0, 1067.5, LINE_GATE),
                "2.4 blocks sideways is still on the gate pad");
        assertTrue(ParkourCourse.isAtCheckpoint(1003.4, 104.0, 1067.5, LINE_GATE),
                "3.4 blocks is inside the 3.5 radius");
    }

    @Test
    void lineGatePlateRejectsFourBlockGap() {
        assertFalse(ParkourCourse.isAtCheckpoint(1004.0, 104.0, 1067.5, LINE_GATE),
                "a four-block horizontal gap must not count");
        assertFalse(ParkourCourse.isAtCheckpoint(1000.5, 104.0, 1071.0, LINE_GATE),
                "four blocks along z must not count");
    }

    @Test
    void checkpointUsesGenerousVerticalWindow() {
        assertTrue(ParkourCourse.isAtCheckpoint(1000.5, 101.0, 1067.5, LINE_GATE),
                "two blocks below the plate still counts");
        assertFalse(ParkourCourse.isAtCheckpoint(1000.5, 100.0, 1067.5, LINE_GATE),
                "three blocks below must fail");
        assertTrue(ParkourCourse.isAtCheckpoint(1000.5, 107.0, 1067.5, LINE_GATE),
                "four blocks above still counts");
        assertFalse(ParkourCourse.isAtCheckpoint(1000.5, 108.0, 1067.5, LINE_GATE),
                "five blocks above must fail");
    }

    @Test
    void checkpointRejectsNullPad() {
        assertFalse(ParkourCourse.isAtCheckpoint(0, 0, 0, null));
    }

    @Test
    void timeoutWinnerPrefersHigherCheckpoint() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<UUID, Integer> cp = new HashMap<>();
        cp.put(a, 1);
        cp.put(b, 3);
        Map<UUID, Double> dist = new HashMap<>();
        dist.put(a, 0.5);
        dist.put(b, 8.0);
        Map<UUID, Long> tick = new HashMap<>();
        tick.put(a, 10L);
        tick.put(b, 400L);
        Set<UUID> moved = Set.of(a, b);

        assertEquals(b, TournamentManager.pickParkourTimeoutWinner(
                List.of(a, b), cp, dist, tick, moved));
    }

    @Test
    void timeoutWinnerUsesCloserDistanceAsTiebreak() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<UUID, Integer> cp = Map.of(a, 2, b, 2);
        Map<UUID, Double> dist = Map.of(a, 6.0, b, 1.25);
        Map<UUID, Long> tick = Map.of(a, 5L, b, 900L);
        Set<UUID> moved = Set.of(a, b);

        assertEquals(b, TournamentManager.pickParkourTimeoutWinner(
                List.of(a, b), cp, dist, tick, moved));
    }

    @Test
    void timeoutWinnerUsesEarlierReachedTickAsFinalTiebreak() {
        UUID early = UUID.randomUUID();
        UUID late = UUID.randomUUID();
        Map<UUID, Integer> cp = Map.of(early, 4, late, 4);
        Map<UUID, Double> dist = Map.of(early, 2.5, late, 2.5);
        Map<UUID, Long> tick = Map.of(early, 120L, late, 480L);
        Set<UUID> moved = Set.of(early, late);

        assertEquals(early, TournamentManager.pickParkourTimeoutWinner(
                List.of(late, early), cp, dist, tick, moved));
    }

    @Test
    void timeoutWinnerReturnsNullWhenNobodyMoved() {
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        Map<UUID, Integer> cp = Map.of(a, -1, b, -1);
        Map<UUID, Double> dist = Map.of(a, Double.MAX_VALUE, b, Double.MAX_VALUE);
        Map<UUID, Long> tick = Map.of(a, Long.MAX_VALUE, b, Long.MAX_VALUE);

        assertNull(TournamentManager.pickParkourTimeoutWinner(
                List.of(a, b), cp, dist, tick, Set.of()),
                "an idle lobby is a no-winner draw");
    }

    @Test
    void timeoutWinnerAcceptsARacerWhoOnlyLeftSpawn() {
        UUID mover = UUID.randomUUID();
        UUID idle = UUID.randomUUID();
        Map<UUID, Integer> cp = Map.of(mover, -1, idle, -1);
        Map<UUID, Double> dist = Map.of(mover, 12.0, idle, Double.MAX_VALUE);
        Map<UUID, Long> tick = Map.of(mover, Long.MAX_VALUE, idle, Long.MAX_VALUE);

        assertEquals(mover, TournamentManager.pickParkourTimeoutWinner(
                List.of(idle, mover), cp, dist, tick, Set.of(mover)));
    }

    @Test
    void timeoutWinnerHandlesEmptyOrNullCandidates() {
        assertNull(TournamentManager.pickParkourTimeoutWinner(
                List.of(), Map.of(), Map.of(), Map.of(), Set.of()));
        assertNull(TournamentManager.pickParkourTimeoutWinner(
                null, null, null, null, null));
    }
}
