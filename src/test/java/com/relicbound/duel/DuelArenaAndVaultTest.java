package com.relicbound.duel;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure/JVM unit tests for the duel arena layout and the wager state machine.
 * No Minecraft server is bootstrapped, so these run fast in the normal test
 * source set.
 */
class DuelArenaAndVaultTest {

    private static final int WORLD_MAX_Y = 320;
    private static final int WIDEST_ARENA = 85; // ice.nbt
    private static final int TALLEST_ARENA = 43;

    @Test
    void eightSkySlotsNeverOverlapEvenForTheWidestArena() {
        assertEquals(8, DuelArenaPool.MAX_SLOTS);

        BlockPos[] origins = new BlockPos[DuelArenaPool.MAX_SLOTS];
        for (int i = 0; i < DuelArenaPool.MAX_SLOTS; i++) {
            origins[i] = DuelArenaPool.computeSlotOrigin(0, 0, i, TALLEST_ARENA, WORLD_MAX_Y);
            assertEquals(1024, origins[i].getZ(), "all slots share the same Z lane");
            assertTrue(origins[i].getY() >= 80, "slot Y must clear terrain");
            assertTrue(origins[i].getY() + TALLEST_ARENA < WORLD_MAX_Y,
                    "tallest arena must stay under the world ceiling");
        }

        for (int i = 0; i < origins.length; i++) {
            AABB a = new AABB(origins[i].getX(), origins[i].getY(), origins[i].getZ(),
                    origins[i].getX() + WIDEST_ARENA, origins[i].getY() + TALLEST_ARENA,
                    origins[i].getZ() + WIDEST_ARENA);
            for (int j = i + 1; j < origins.length; j++) {
                AABB b = new AABB(origins[j].getX(), origins[j].getY(), origins[j].getZ(),
                        origins[j].getX() + WIDEST_ARENA, origins[j].getY() + TALLEST_ARENA,
                        origins[j].getZ() + WIDEST_ARENA);
                assertFalse(a.intersects(b),
                        "sky slots " + i + " and " + j + " overlap: " + a + " vs " + b);
            }
        }
    }

    @Test
    void everyBuiltInArenaFitsBelowTheWorldCeiling() {
        List<DuelArenaSpec> builtIns = DuelArenaSpec.builtInList();
        assertEquals(6, builtIns.size(), "fire, ice, plains, water, flat_practice, sumo_ring");
        for (DuelArenaSpec spec : builtIns) {
            assertNotNull(spec.id);
            assertTrue(spec.sizeX > 0 && spec.sizeY > 0 && spec.sizeZ > 0,
                    spec.id + " has an invalid size");
            BlockPos origin = DuelArenaPool.computeSlotOrigin(0, 0, 0, spec.sizeY, WORLD_MAX_Y);
            assertTrue(origin.getY() + spec.sizeY < WORLD_MAX_Y,
                    spec.id + " would breach the world ceiling: " + origin.getY()
                            + " + " + spec.sizeY);
            assertTrue(origin.getY() >= 80, spec.id + " is below the minimum sky height");
        }
    }

    @Test
    void slotOriginMatchesTheDocumentedFormula() {
        BlockPos origin = DuelArenaPool.computeSlotOrigin(1234, 4321, 3, 43, WORLD_MAX_Y);
        assertEquals(1234 + 1024 + 3 * 256, origin.getX());
        assertEquals(4321 + 1024, origin.getZ());
        assertEquals(220, origin.getY(), "Y clamps to 220 for a 43-tall arena");

        BlockPos lowCeiling = DuelArenaPool.computeSlotOrigin(0, 0, 0, 43, 200);
        assertEquals(151, lowCeiling.getY(), "Y follows worldMaxY - sizeY - 6 when below 220");
        BlockPos tinyWorld = DuelArenaPool.computeSlotOrigin(0, 0, 0, 43, 100);
        assertEquals(80, tinyWorld.getY(), "Y never drops below 80");
    }

    @Test
    void slotContainmentAndClampingKeepPlayersInsideTheArena() {
        DuelArenaSpec spec = DuelArenaSpec.builtIn(DuelArenaSpec.FLAT_PRACTICE);
        DuelArenaSlot slot = new DuelArenaSlot(0, new BlockPos(1000, 220, 2000), spec);

        assertTrue(slot.containsBlock(new BlockPos(1000, 220, 2000)));
        assertTrue(slot.containsBlock(new BlockPos(1040, 241, 2040)));
        assertFalse(slot.containsBlock(new BlockPos(1041, 220, 2000)));
        assertFalse(slot.containsBlock(new BlockPos(1000, 219, 2000)));

        assertTrue(slot.containsCombatPosition(Vec3.atCenterOf(slot.worldSpawn1())));
        assertTrue(slot.containsCombatPosition(Vec3.atCenterOf(slot.worldSpawn2())));
        assertFalse(slot.containsCombatPosition(
                new Vec3(1000 - 5, 224, 2020)), "outside X must not be combat space");

        Vec3 farOutside = new Vec3(-1.0e9, -500, 1.0e9);
        Vec3 clamped = slot.clampToBounds(farOutside);
        assertTrue(slot.containsCombatPosition(clamped),
                "clamped position must be inside the combat volume: " + clamped);
        assertTrue(clamped.x() >= slot.combatMinX() && clamped.x() < slot.combatMaxX() + 1.0);
        assertTrue(clamped.y() >= slot.combatMinY() && clamped.y() < slot.combatMaxY() + 1.0);
        assertTrue(clamped.z() >= slot.combatMinZ() && clamped.z() < slot.combatMaxZ() + 1.0);

        // Spawn geometry matches the spec's 24-block separation and facing.
        assertEquals(24.0, slot.worldSpawn2().getX() - slot.worldSpawn1().getX());
        assertEquals(-90.0f, slot.spawn1Yaw());
        assertEquals(90.0f, slot.spawn2Yaw());
        assertEquals(219, slot.worldSumoKillY(), "no kill plane means origin - 1");

        DuelArenaSpec sumo = DuelArenaSpec.builtIn(DuelArenaSpec.SUMO_RING);
        DuelArenaSlot sumoSlot = new DuelArenaSlot(1, new BlockPos(2000, 220, 2000), sumo);
        assertEquals(225, sumoSlot.worldSumoKillY(), "sumo kill plane is origin + 5");
        assertEquals(8, sumoSlot.worldSpawn2().getX() - sumoSlot.worldSpawn1().getX());
        assertFalse(sumo.allowBuilding);
        assertTrue(spec.allowBuilding);
    }

    @Test
    void wagerPayoutGrantsBothSidesToTheWinner() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<String> itemsA = List.of("a-sword", "a-pearl");
        List<String> itemsB = List.of("b-axe");

        DuelVault.escrowWagerState(state, "m1", a.toString(), itemsA, b.toString(), itemsB);
        assertEquals(1, state.escrows.size());

        List<String> won = DuelVault.payoutWagerState(state, "m1", a);
        assertEquals(List.of("a-sword", "a-pearl", "b-axe"), won);
        assertTrue(state.escrows.isEmpty(), "escrow must be removed after payout");
        assertEquals(won, DuelVault.pendingPayoutsFor(state, a));
        assertTrue(DuelVault.pendingPayoutsFor(state, b).isEmpty());
    }

    @Test
    void refundReturnsEachSidesOwnItems() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        List<String> itemsA = List.of("a-sword");
        List<String> itemsB = List.of("b-axe", "b-totem");

        DuelVault.escrowWagerState(state, "m2", a.toString(), itemsA, b.toString(), itemsB);
        assertTrue(DuelVault.refundWagerState(state, "m2"));

        assertEquals(itemsA, DuelVault.pendingPayoutsFor(state, a));
        assertEquals(itemsB, DuelVault.pendingPayoutsFor(state, b));
        assertTrue(state.escrows.isEmpty());
        assertFalse(DuelVault.refundWagerState(state, "m2"), "double refund must be a no-op");
    }

    @Test
    void crashRecoveryConvertsActiveEscrowsBackToTheirOwners() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        DuelVault.escrowWagerState(state, "crash-1", a.toString(),
                List.of("a1"), b.toString(), List.of("b1"));
        DuelVault.escrowWagerState(state, "crash-2", b.toString(),
                List.of("b2"), a.toString(), List.of("a2"));

        assertEquals(2, DuelVault.recoverEscrowsToPending(state));
        assertTrue(state.escrows.isEmpty(), "all interrupted escrows must be refunded");
        assertEquals(List.of("a1", "a2"), DuelVault.pendingPayoutsFor(state, a));
        assertEquals(List.of("b1", "b2"), DuelVault.pendingPayoutsFor(state, b));
        assertEquals(0, DuelVault.recoverEscrowsToPending(state),
                "a second recovery pass must not duplicate payouts");
    }

    @Test
    void pendingPayoutsAreClearedOnceDelivered() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID winner = UUID.randomUUID();
        DuelVault.escrowWagerState(state, "m3", winner.toString(), List.of("w1"),
                UUID.randomUUID().toString(), List.of("l1"));
        DuelVault.payoutWagerState(state, "m3", winner);

        assertEquals(List.of("w1", "l1"), DuelVault.takePendingPayouts(state, winner));
        assertTrue(DuelVault.takePendingPayouts(state, winner).isEmpty(),
                "delivered payouts must be removed");
        assertFalse(state.pendingPayouts.containsKey(winner));
    }

    @Test
    void snapshotRecordSurvivesJsonRoundTripWithInheritedFields() {
        DuelVault.SavedPlayer saved = new DuelVault.SavedPlayer();
        saved.uuid = UUID.randomUUID().toString();
        saved.name = "Tester";
        saved.dimension = "minecraft:overworld";
        saved.x = 10;
        saved.y = 64;
        saved.z = -4;
        saved.items.add("encoded-sword");
        saved.effects.add("encoded-effect");

        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        DuelVault.SavedPlayer[] back = gson.fromJson(
                gson.toJson(new DuelVault.SavedPlayer[]{saved}), DuelVault.SavedPlayer[].class);

        assertEquals(1, back.length);
        assertEquals(saved.uuid, back[0].uuid);
        assertEquals(64, back[0].y);
        assertEquals(List.of("encoded-sword"), back[0].items);
        assertEquals(List.of("encoded-effect"), back[0].effects);
    }

    @Test
    void wagerStateSurvivesJsonRoundTripIncludingUuidKeys() {
        DuelVault.WagerState state = new DuelVault.WagerState();
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        DuelVault.escrowWagerState(state, "json-1", a.toString(),
                List.of("a1"), b.toString(), List.of("b1"));
        DuelVault.payoutWagerState(state, "json-1", b);

        Gson gson = new GsonBuilder().setPrettyPrinting().create();
        String json = gson.toJson(state);
        DuelVault.WagerState back = gson.fromJson(json, DuelVault.WagerState.class);

        assertNotNull(back);
        assertTrue(back.escrows.isEmpty());
        Map<UUID, List<String>> pending = back.pendingPayouts;
        assertNotNull(pending);
        assertEquals(List.of("a1", "b1"), pending.get(b));
        assertEquals(List.of("a1", "b1"), DuelVault.pendingPayoutsFor(back, b));
    }

    @Test
    void bundledStructureArenasNeverContainPowderSnowTraps() throws Exception {
        for (DuelArenaSpec spec : DuelArenaSpec.builtInList()) {
            if (spec.isProcedural()) continue;
            String resource = "/data/relicbound/structure/" + spec.structure + ".nbt";
            try (InputStream in = DuelArenaAndVaultTest.class.getResourceAsStream(resource)) {
                assertNotNull(in, "missing bundled arena " + resource);
                CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
                assertNotNull(root, "unreadable bundled arena " + resource);
                ListTag palette = root.getListOrEmpty("palette");
                assertFalse(palette.isEmpty(), spec.id + " has an empty palette");
                for (int i = 0; i < palette.size(); i++) {
                    String name = palette.getCompoundOrEmpty(i).getStringOr("Name", "");
                    assertFalse("minecraft:powder_snow".equals(name),
                            spec.id + " must not contain powder snow: it traps fighters in pits");
                }
            }
        }
    }

    @Test
    void builtInSpecIdsAndStructureSizesMatchTheBundledMaps() {
        DuelArenaSpec fire = DuelArenaSpec.builtIn(DuelArenaSpec.FIRE);
        assertEquals("pvp_arena/fire", fire.structure);
        assertEquals("relicbound:pvp_arena/fire", fire.structureId());
        assertEquals(76, fire.sizeX);
        assertEquals(31, fire.sizeY);
        assertEquals(79, fire.sizeZ);

        DuelArenaSpec ice = DuelArenaSpec.builtIn(DuelArenaSpec.ICE);
        assertEquals(85, ice.sizeX);
        assertEquals(43, ice.sizeY);
        assertEquals(84, ice.sizeZ);

        DuelArenaSpec plains = DuelArenaSpec.builtIn(DuelArenaSpec.PLAINS);
        assertEquals(79, plains.sizeX);
        assertEquals(34, plains.sizeY);
        assertEquals(80, plains.sizeZ);

        DuelArenaSpec water = DuelArenaSpec.builtIn(DuelArenaSpec.WATER);
        assertEquals(77, water.sizeX);
        assertEquals(30, water.sizeY);
        assertEquals(70, water.sizeZ);

        DuelArenaSpec flat = DuelArenaSpec.builtIn(DuelArenaSpec.FLAT_PRACTICE);
        assertTrue(flat.isProcedural());
        assertEquals(41, flat.sizeX);
        assertEquals(22, flat.sizeY);
        assertEquals(41, flat.sizeZ);

        DuelArenaSpec sumo = DuelArenaSpec.builtIn(DuelArenaSpec.SUMO_RING);
        assertTrue(sumo.isProcedural());
        assertEquals(29, sumo.sizeX);
        assertEquals(18, sumo.sizeY);
        assertEquals(29, sumo.sizeZ);
        assertEquals(5, sumo.sumoKillRelY);
    }
}
