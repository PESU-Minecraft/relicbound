package com.relicbound.duel;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Server-free tests for the party queue planner. The planner validates every
 * online member before the queue roster is touched, so these tests cover the
 * all-or-nothing contract without booting a Minecraft server.
 */
class DuelQueueAtomicityTest {

    private static DuelPartyManager.DuelParty party(UUID leader, UUID... members) {
        DuelPartyManager.DuelParty party = new DuelPartyManager.DuelParty(leader, 0L);
        for (UUID member : members) party.members.add(member);
        return party;
    }

    @Test
    void leaderQueuesTheWholePartyAtomically() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        DuelPartyManager.DuelParty party = party(leader, mate, third);

        DuelQueueManager.PartyQueuePlan plan = DuelQueueManager.planPartyQueue(
                leader, party, List.of(leader, mate, third), 3, Set.of());

        assertTrue(plan.ok(), "the leader must be allowed to queue a legal party");
        assertEquals(List.of(leader, mate, third), plan.members());

        Map<String, List<UUID>> roster = new LinkedHashMap<>();
        roster.put("2v2_sword", new ArrayList<>(List.of(mate)));
        roster.put("unranked_sword", new ArrayList<>(List.of(leader)));

        int added = DuelQueueManager.enqueueAtomically(
                roster, "2v2_sword", plan.members());

        assertEquals(3, added, "all three party members must be enqueued at once");
        assertEquals(List.of(leader, mate, third), roster.get("2v2_sword"));
        assertTrue(roster.get("unranked_sword").isEmpty(),
                "stale solo entries must be removed in the same pass");
    }

    @Test
    void nonLeaderCannotQueueTheParty() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        DuelPartyManager.DuelParty party = party(leader, mate);

        DuelQueueManager.PartyQueuePlan plan = DuelQueueManager.planPartyQueue(
                mate, party, List.of(leader, mate), 2, Set.of());

        assertFalse(plan.ok());
        assertEquals(DuelQueueManager.PARTY_NON_LEADER_MESSAGE, plan.error());
        assertTrue(plan.members().isEmpty(), "a rejected plan must not name any member");
    }

    @Test
    void oversizePartyIsRejectedBeforeMutation() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        DuelPartyManager.DuelParty party = party(leader, mate, third);

        DuelQueueManager.PartyQueuePlan plan = DuelQueueManager.planPartyQueue(
                leader, party, List.of(leader, mate, third), 2, Set.of());

        assertFalse(plan.ok());
        assertEquals("[Queue] Party size exceeds queue team size (2).", plan.error());
        assertTrue(plan.members().isEmpty());
    }

    @Test
    void oneBlockedMemberLeavesTheWholeRosterUntouched() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        DuelPartyManager.DuelParty party = party(leader, mate);

        DuelQueueManager.PartyQueuePlan plan = DuelQueueManager.planPartyQueue(
                leader, party, List.of(leader, mate), 2, Set.of(mate));

        assertFalse(plan.ok(), "one invalid teammate must reject the whole party");
        assertNull(plan.error(), "the blocked member already received a specific reason");
        assertTrue(plan.members().isEmpty());

        Map<String, List<UUID>> roster = new LinkedHashMap<>();
        roster.put("2v2_sword", new ArrayList<>());
        if (plan.ok()) {
            DuelQueueManager.enqueueAtomically(roster, "2v2_sword", plan.members());
        }
        assertTrue(roster.get("2v2_sword").isEmpty(),
                "validation must happen before any queue mutation");
    }

    @Test
    void offlinePartyMembersAreIgnoredButTheOnlinePartyStillFits() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        UUID offline = UUID.randomUUID();
        DuelPartyManager.DuelParty party = party(leader, mate, offline);

        DuelQueueManager.PartyQueuePlan plan = DuelQueueManager.planPartyQueue(
                leader, party, List.of(leader, mate), 2, Set.of());

        assertTrue(plan.ok(), "two online members fit a 2v2 queue even with an offline third");
        assertEquals(List.of(leader, mate), plan.members());
    }

    @Test
    void leaderDequeueRemovesEveryPartyMemberFromThatQueue() {
        UUID leader = UUID.randomUUID();
        UUID mate = UUID.randomUUID();
        UUID outsider = UUID.randomUUID();

        Map<String, List<UUID>> roster = new LinkedHashMap<>();
        roster.put("2v2_sword", new ArrayList<>(List.of(leader, mate, outsider)));
        roster.put("unranked_sword", new ArrayList<>(List.of(leader)));

        Set<UUID> removed = DuelQueueManager.removeMembersAtomically(
                roster.get("2v2_sword"), List.of(leader, mate, UUID.randomUUID()));

        assertEquals(Set.of(leader, mate), removed);
        assertEquals(List.of(outsider), roster.get("2v2_sword"),
                "only the party is removed; other queuers stay");
        assertEquals(List.of(leader), roster.get("unranked_sword"),
                "other queues are untouched");
    }
}
