package com.relicbound.duel;

import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Fast, registry-free tests for the pure duel model logic. Item-specific tests
 * use the generic slot core so they never need a bootstrapped Minecraft server.
 */
class DuelCoreModelsTest {

    // ------------------------------------------------------------------
    // Elo + leaderboards
    // ------------------------------------------------------------------

    @Test
    void eloEqualRatingsAwardsSixteen() {
        assertEquals(16, DuelStatsStore.computeEloDelta(1400, 1400, 32));
    }

    @Test
    void eloUpsetAwardsMoreThanEvenMatch() {
        int even = DuelStatsStore.computeEloDelta(1400, 1400, 32);
        int upset = DuelStatsStore.computeEloDelta(1100, 1700, 32);
        assertTrue(upset > even, "upset win should be worth more than an even match");
    }

    @Test
    void overwhelmingFavouriteStillGainsAtLeastOne() {
        assertEquals(1, DuelStatsStore.computeEloDelta(3000, 100, 32));
    }

    @Test
    void loserRatingIsFlooredAtOneHundred() {
        DuelStatsStore store = new DuelStatsStore();
        DuelStatsStore.PlayerStats winner = store.getOrCreate(UUID.randomUUID(), "Winner");
        DuelStatsStore.PlayerStats loser = store.getOrCreate(UUID.randomUUID(), "Loser");
        winner.ratings.put("sword", 100);
        loser.ratings.put("sword", 105);

        int[] deltas = store.recordMatch(winner, loser, "sword", true,
                1_000L, 90, 12.5);

        assertEquals(100, loser.ratings.get("sword"));
        assertTrue(deltas[1] > -deltas[0], "floor must reduce the loser's deduction");
    }

    @Test
    void matchRecordingUpdatesStreaksAndHistory() {
        DuelStatsStore store = new DuelStatsStore();
        DuelStatsStore.PlayerStats winner = store.getOrCreate(UUID.randomUUID(), "Winner");
        DuelStatsStore.PlayerStats loser = store.getOrCreate(UUID.randomUUID(), "Loser");

        store.recordMatch(winner, loser, "sword", true, 10L, 60, 20.0);
        store.recordMatch(winner, loser, "sword", true, 20L, 60, 20.0);

        assertEquals(2, winner.wins);
        assertEquals(2, winner.currentStreak);
        assertEquals(2, winner.bestStreak);
        assertEquals(2, loser.losses);
        assertEquals(0, loser.currentStreak);
        assertEquals(2, winner.recentMatches.size());
        assertTrue(winner.recentMatches.get(0).won());
    }

    @Test
    void leaderboardSortsByKitRatingThenWins() {
        DuelStatsStore store = new DuelStatsStore();
        DuelStatsStore.PlayerStats alice = store.getOrCreate(UUID.randomUUID(), "Alice");
        DuelStatsStore.PlayerStats bob = store.getOrCreate(UUID.randomUUID(), "Bob");
        DuelStatsStore.PlayerStats cara = store.getOrCreate(UUID.randomUUID(), "Cara");
        alice.ratings.put("sword", 1500);
        bob.ratings.put("sword", 1700);
        cara.ratings.put("sword", 1700);
        cara.wins = 5;

        List<DuelStatsStore.PlayerStats> board = store.topByRating("sword", 10);

        assertEquals(List.of("Cara", "Bob", "Alice"),
                board.stream().map(stats -> stats.name).toList());
        assertEquals("Cara", store.topByWins(10).get(0).name);
    }

    // ------------------------------------------------------------------
    // Layout permutations
    // ------------------------------------------------------------------

    @Test
    void validPermutationIsAnExactBijection() {
        int[] identity = identityPermutation();
        assertTrue(DuelLayoutStore.isValidPermutation(identity));

        int[] reversed = new int[41];
        for (int i = 0; i < reversed.length; i++) reversed[i] = 40 - i;
        assertTrue(DuelLayoutStore.isValidPermutation(reversed));

        assertFalse(DuelLayoutStore.isValidPermutation(null));
        assertFalse(DuelLayoutStore.isValidPermutation(new int[40]));

        int[] duplicate = identity.clone();
        duplicate[1] = duplicate[0];
        assertFalse(DuelLayoutStore.isValidPermutation(duplicate));

        int[] outOfRange = identity.clone();
        outOfRange[0] = 41;
        assertFalse(DuelLayoutStore.isValidPermutation(outOfRange));
    }

    @Test
    void applyPermutationReordersSlots() {
        String[] base = emptySlots();
        base[0] = "sword";
        base[1] = "apple";
        int[] swap = identityPermutation();
        swap[0] = 1;
        swap[1] = 0;

        String[] result = DuelLayoutStore.applyPermutation(base, swap, "",
                String::new);

        assertEquals("apple", result[0]);
        assertEquals("sword", result[1]);
        assertEquals(41, result.length);
    }

    @Test
    void applyPermutationFallsBackWhenPermutationIsInvalid() {
        String[] base = emptySlots();
        base[7] = "totem";

        String[] result = DuelLayoutStore.applyPermutation(base, null, "",
                String::new);

        assertEquals("totem", result[7]);
    }

    @Test
    void computePermutationAcceptsAValidRearrange() {
        String[] base = emptySlots();
        base[0] = "sword#1";
        base[1] = "apple#16";
        String[] edited = emptySlots();
        edited[0] = "apple#16";
        edited[1] = "sword#1";

        int[] perm = DuelLayoutStore.computePermutation(base, edited,
                value -> value == null || value.isEmpty(), String::equals);

        assertNotNull(perm);
        assertTrue(DuelLayoutStore.isValidPermutation(perm));
        for (int slot = 0; slot < 41; slot++) {
            assertEquals(edited[slot], base[perm[slot]]);
        }
    }

    @Test
    void computePermutationRejectsAddedRemovedAndDuplicatedItems() {
        String[] base = emptySlots();
        base[0] = "sword#1";
        base[1] = "apple#16";
        var empty = (java.util.function.Predicate<String>) value ->
                value == null || value.isEmpty();

        String[] added = emptySlots();
        added[0] = "sword#1";
        added[1] = "apple#16";
        added[2] = "pearl#4";
        assertNull(DuelLayoutStore.computePermutation(base, added, empty, String::equals));

        String[] removed = emptySlots();
        removed[0] = "sword#1";
        assertNull(DuelLayoutStore.computePermutation(base, removed, empty, String::equals));

        String[] duplicated = emptySlots();
        duplicated[0] = "sword#1";
        duplicated[1] = "sword#1";
        assertNull(DuelLayoutStore.computePermutation(base, duplicated, empty, String::equals));

        String[] modifiedCount = emptySlots();
        modifiedCount[0] = "sword#1";
        modifiedCount[1] = "apple#15";
        assertNull(DuelLayoutStore.computePermutation(base, modifiedCount, empty, String::equals));
    }

    @Test
    void itemStackEntryPointHandlesEmptyArraysWithoutARegistry() {
        // Arrays of null slots are empty without touching ItemStack's static
        // initializer, so this stays a pure unit test.
        assertNull(DuelLayoutStore.computePermutationFromEdited(null, null));
        assertNull(DuelLayoutStore.computePermutationFromEdited(
                new ItemStack[40], new ItemStack[41]));

        int[] perm = DuelLayoutStore.computePermutationFromEdited(
                new ItemStack[41], new ItemStack[41]);
        assertNotNull(perm);
        assertTrue(DuelLayoutStore.isValidPermutation(perm));
    }

    // ------------------------------------------------------------------
    // Kit metadata
    // ------------------------------------------------------------------

    @Test
    void characteristicMetadataIsComplete() {
        for (DuelCharacteristic characteristic : DuelCharacteristic.values()) {
            assertNotNull(characteristic.displayName());
            assertFalse(characteristic.displayName().isBlank());
            assertNotNull(characteristic.description());
            assertFalse(characteristic.description().isBlank());
            assertNotNull(characteristic.iconId());
            assertTrue(characteristic.iconId().startsWith("minecraft:"),
                    "icon must be a vanilla item id: " + characteristic.iconId());
        }
    }

    @Test
    void kitArenaBindingAndTogglesBehave() {
        DuelKit kit = new DuelKit("sumo", "Sumo", "minecraft:slime_ball");
        kit.normalize();
        assertTrue(kit.isArenaAllowed("anything"), "unbound kit is allowed everywhere");

        kit.arenaSpecific = true;
        assertTrue(kit.isArenaAllowed("anything"), "arena-specific without bindings is unrestricted");

        kit.boundArenas.add("sumo_ring");
        assertTrue(kit.isArenaAllowed("sumo_ring"));
        assertFalse(kit.isArenaAllowed("nether_pit"));

        assertFalse(kit.hasCharacteristic(DuelCharacteristic.SUMO));
        assertTrue(kit.toggleCharacteristic(DuelCharacteristic.SUMO));
        assertTrue(kit.hasCharacteristic(DuelCharacteristic.SUMO));
        assertFalse(kit.toggleCharacteristic(DuelCharacteristic.SUMO));
        assertFalse(kit.hasCharacteristic(DuelCharacteristic.SUMO));
    }

    @Test
    void kitNormalizeRepairsShortEncodedArrays() {
        DuelKit kit = new DuelKit();
        kit.id = "  My Kit!  ";
        kit.encodedItems = new String[]{"one"};

        kit.normalize();

        assertEquals("my_kit_", kit.id);
        assertEquals(DuelKit.SLOT_COUNT, kit.encodedItems.length);
        assertEquals("one", kit.encodedItems[0]);
        assertEquals("", kit.encodedItems[40]);
    }

    // ------------------------------------------------------------------
    // Party manager
    // ------------------------------------------------------------------

    @Test
    void inviteAndAcceptFormsAParty() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        assertTrue(manager.invite(leader, target, 1_000L));
        assertNull(manager.getParty(target));
        assertTrue(manager.acceptInvite(target, 1_001L));

        assertEquals(2, manager.getParty(leader).size());
        assertTrue(manager.areTeammates(leader, target));
        assertTrue(manager.isLeader(leader));
    }

    @Test
    void partyCapsAtTenMembers() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        long now = 0L;
        for (int i = 0; i < DuelPartyManager.MAX_SIZE - 1; i++) {
            UUID member = UUID.randomUUID();
            assertTrue(manager.invite(leader, member, now++));
            assertTrue(manager.acceptInvite(member, now++));
        }
        assertEquals(DuelPartyManager.MAX_SIZE, manager.getParty(leader).size());

        UUID eleventh = UUID.randomUUID();
        assertFalse(manager.invite(leader, eleventh, now));
    }

    @Test
    void friendlyFireAndLeadershipTransfer() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        manager.invite(leader, member, 0L);
        manager.acceptInvite(member, 1L);

        assertTrue(manager.areTeammates(leader, member));
        assertFalse(manager.isFriendlyFireEnabled(leader));
        assertTrue(manager.toggleFriendlyFire(leader, 2L));
        // Friendly fire changes damage permission only; membership stays intact.
        assertTrue(manager.areTeammates(leader, member),
                "enabling friendly fire must not dissolve the party relationship");
        assertTrue(manager.isFriendlyFireEnabled(leader));
        assertTrue(manager.isFriendlyFireEnabled(member));
        assertFalse(manager.toggleFriendlyFire(leader, 3L));
        assertTrue(manager.areTeammates(leader, member));
        assertFalse(manager.isFriendlyFireEnabled(leader));

        assertTrue(manager.transfer(leader, member, 4L));
        assertTrue(manager.isLeader(member));
        assertFalse(manager.isLeader(leader));
    }

    @Test
    void disconnectedLeaderTransfersLeadership() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        manager.invite(leader, member, 0L);
        manager.acceptInvite(member, 1L);

        manager.onPlayerDisconnect(leader, 2L);

        assertNull(manager.getParty(leader));
        DuelPartyManager.DuelParty party = manager.getParty(member);
        assertNotNull(party);
        assertEquals(member, party.leader);
    }

    @Test
    void invitesExpireAndDisabledInvitesAreRejected() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID target = UUID.randomUUID();

        assertTrue(manager.invite(leader, target, 0L));
        assertFalse(manager.acceptInvite(target,
                DuelPartyManager.INVITE_TIMEOUT_MS + 1L));

        UUID quiet = UUID.randomUUID();
        assertFalse(manager.toggleInvites(quiet));
        assertFalse(manager.invite(leader, quiet, 100L));
    }

    @Test
    void idlePartiesDisband() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        manager.invite(leader, member, 0L);
        manager.acceptInvite(member, 1L);

        manager.tick(DuelPartyManager.IDLE_DISBAND_MS + 1L);

        assertNull(manager.getParty(leader));
        assertNull(manager.getParty(member));
    }

    @Test
    void kickAndDisbandRemoveMembers() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID leader = UUID.randomUUID();
        UUID member = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        manager.invite(leader, member, 0L);
        manager.acceptInvite(member, 1L);
        manager.invite(leader, other, 2L);
        manager.acceptInvite(other, 3L);

        assertTrue(manager.kick(leader, member, 4L));
        assertNull(manager.getParty(member));
        assertEquals(2, manager.getParty(leader).size());

        assertTrue(manager.disband(leader, 5L));
        assertNull(manager.getParty(leader));
        assertNull(manager.getParty(other));
    }

    @Test
    void partyManagerUsesUuidIdentityOnly() {
        DuelPartyManager manager = new DuelPartyManager();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        assertNotEquals(a, b);
        assertFalse(manager.isLeader(a));
        assertFalse(manager.areTeammates(a, b));
        assertTrue(manager.acceptsInvites(a));
    }

    private static int[] identityPermutation() {
        int[] perm = new int[41];
        for (int i = 0; i < perm.length; i++) perm[i] = i;
        return perm;
    }

    private static String[] emptySlots() {
        String[] slots = new String[41];
        Arrays.fill(slots, "");
        return slots;
    }
}
