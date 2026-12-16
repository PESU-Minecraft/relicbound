package com.relicbound.duel;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure regression coverage for the wager staging / crash-recovery state
 * machine and the archival of undecodable stacks. No Minecraft server is
 * required: every method exercised here is on {@link DuelVault.WagerState}.
 */
class DuelVaultWagerTest {

    @Test
    void duplicateEscrowNeverOverwritesTheExistingWager() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        DuelVault.escrowWagerState(state, "match-1", a.toString(),
                List.of("original-a"), b.toString(), List.of("original-b"));

        IllegalStateException duplicate = assertThrows(IllegalStateException.class,
                () -> DuelVault.escrowWagerState(state, "match-1", a.toString(),
                        List.of("hijack-a"), b.toString(), List.of("hijack-b")));
        assertTrue(duplicate.getMessage().contains("match-1"), duplicate.getMessage());
        assertEquals(1, state.escrows.size());
        DuelVault.EscrowRecord record = state.escrows.get("match-1");
        assertEquals(List.of("original-a"), record.itemsA);
        assertEquals(List.of("original-b"), record.itemsB);
    }

    @Test
    void escrowRejectsInvalidIdentityWithoutMutatingState() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();

        assertThrows(IllegalArgumentException.class,
                () -> DuelVault.escrowWagerState(state, " ", a.toString(), List.of("x"),
                        b.toString(), List.of("y")));
        assertThrows(IllegalArgumentException.class,
                () -> DuelVault.escrowWagerState(state, "m", a.toString(), List.of("x"),
                        a.toString(), List.of("y")));
        assertThrows(IllegalArgumentException.class,
                () -> DuelVault.escrowWagerState(null, "m", a.toString(), List.of("x"),
                        b.toString(), List.of("y")));
        assertTrue(state.escrows.isEmpty());
    }

    @Test
    void stagedWagersAreRecoveredToTheirOriginalOwnersAndCleared() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        state.staged.put("s1", new DuelVault.StagedWager("s1", a.toString(),
                List.of("a1", "a2"), b.toString(), List.of("b1")));
        state.staged.put("s2", new DuelVault.StagedWager("s2", b.toString(),
                List.of("b2"), a.toString(), List.of("a3")));

        assertEquals(2, DuelVault.recoverStagedToPending(state));
        assertTrue(state.staged.isEmpty(), "recovered staged wagers must be removed");
        assertEquals(List.of("a1", "a2", "a3"), DuelVault.pendingPayoutsFor(state, a));
        assertEquals(List.of("b1", "b2"), DuelVault.pendingPayoutsFor(state, b));
        assertEquals(0, DuelVault.recoverStagedToPending(state),
                "second recovery pass must not duplicate pending payouts");
    }

    @Test
    void corruptStagedWagerIsPreservedForAdminsInsteadOfBeingLostOrPaidOut() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID b = UUID.randomUUID();
        state.staged.put("bad", new DuelVault.StagedWager("bad", "not-a-uuid",
                List.of("mystery"), b.toString(), List.of("b1")));

        assertEquals(0, DuelVault.recoverStagedToPending(state));
        assertTrue(state.staged.containsKey("bad"),
                "a corrupt staged record must be preserved for inspection");
        assertTrue(DuelVault.pendingPayoutsFor(state, b).isEmpty(),
                "a corrupt staging record must not partially refund either side");
        assertTrue(DuelVault.pendingPayoutsFor(state, null).isEmpty());

        // The same routine safely no-ops on empty/null state.
        assertEquals(0, DuelVault.recoverStagedToPending(null));
        assertEquals(0, DuelVault.recoverStagedToPending(new DuelVault.WagerState()));
        DuelVault.WagerState empty = new DuelVault.WagerState();
        empty.staged = null;
        assertEquals(0, DuelVault.recoverStagedToPending(empty));
    }

    @Test
    void wagerStateRoundTripsStagedEscrowsPendingAndUndecodableStacks() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        state.staged.put("staged-1", new DuelVault.StagedWager("staged-1", a.toString(),
                List.of("staged-a"), b.toString(), List.of("staged-b")));
        DuelVault.escrowWagerState(state, "match-live", a.toString(), List.of("locked-a"),
                b.toString(), List.of("locked-b"));
        DuelVault.addPending(state, a, List.of("pending-a"));
        state.undecodableStacks.computeIfAbsent(a, ignored -> new ArrayList<>())
                .add("corrupt-item-payload");

        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        DuelVault.WagerState restored = gson.fromJson(gson.toJson(state), DuelVault.WagerState.class);

        assertEquals(2, restored.version);
        assertTrue(restored.staged.containsKey("staged-1"));
        assertEquals(List.of("staged-a"), restored.staged.get("staged-1").itemsA);
        assertTrue(restored.escrows.containsKey("match-live"));
        assertEquals(List.of("locked-b"), restored.escrows.get("match-live").itemsB);
        assertEquals(List.of("pending-a"), DuelVault.pendingPayoutsFor(restored, a));
        Map<UUID, List<String>> undecodable = restored.undecodableStacks;
        assertEquals(List.of("corrupt-item-payload"), undecodable.get(a),
                "undecodable stacks must survive JSON round-trip");
    }

    @Test
    void addPendingSanitizesNullAndBlankEntriesAndKeepsOrder() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        DuelVault.addPending(state, a, java.util.Arrays.asList("first", null, " ", "second"));
        DuelVault.addPending(state, a, null);
        DuelVault.addPending(state, null, List.of("ignored"));
        DuelVault.addPending(state, a, List.of());
        assertEquals(List.of("first", "second"), DuelVault.pendingPayoutsFor(state, a));
        assertEquals(List.of("first", "second"), DuelVault.takePendingPayouts(state, a));
        assertFalse(state.pendingPayouts.containsKey(a));
    }
}
