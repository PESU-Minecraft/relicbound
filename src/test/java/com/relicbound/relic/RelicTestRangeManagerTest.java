package com.relicbound.relic;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JVM checks for the isolated test range geometry, rolling DPS helper and
 * the rebalanced tuning files. No Minecraft server is bootstrapped.
 */
class RelicTestRangeManagerTest {

    private static final int CENTER_X = 4096;
    private static final int CENTER_Z = 4096;
    private static final int BASE_Y = 200;

    // ------------------------------------------------------------------
    // Slot geometry
    // ------------------------------------------------------------------

    @Test
    void slotOriginMatchesFormulaAndKeepsSlotsAtLeast1024BlocksApart() {
        Set<Integer> seenX = new HashSet<>();
        int previousX = Integer.MIN_VALUE;
        for (int slot = 0; slot < 16; slot++) {
            int[] origin = RelicTestRangeManager.slotOrigin(slot, BASE_Y);
            assertEquals(3, origin.length);
            assertEquals(4096 + slot * 1024, origin[0], "x for slot " + slot);
            assertEquals(BASE_Y, origin[1], "baseY for slot " + slot);
            assertEquals(4096, origin[2], "z for slot " + slot);
            assertTrue(seenX.add(origin[0]), "duplicate origin x at slot " + slot);
            if (slot > 0) {
                assertTrue(origin[0] - previousX >= 1024,
                        "slots must be >=1024 blocks apart");
            }
            previousX = origin[0];
        }

        int[] overworld = RelicTestRangeManager.slotOrigin(0, 280);
        assertEquals(4096, overworld[0]);
        assertEquals(280, overworld[1]);
        assertEquals(4096, overworld[2]);
    }

    @Test
    void testIslandsNeverOverlapOrTouchParkourAndKitEditLocations() {
        List<AABB> islands = new ArrayList<>();
        for (int slot = 0; slot < 8; slot++) {
            int[] origin = RelicTestRangeManager.slotOrigin(slot, BASE_Y);
            int cx = origin[0];
            int cz = origin[2];
            islands.add(new AABB(
                    cx - 12, origin[1] - 1, cz - 12,
                    cx + 13, origin[1] + 18, cz + 13));
            double distParkour = Math.min(
                    Math.hypot(cx - (-1600), cz - (-1600)),
                    Math.hypot(cx + 12 - (-1600), cz - (-1600)));
            double distKitEdit = Math.hypot(cx - (-995.5), cz - (-995.5));
            assertTrue(distParkour > 1024.0,
                    "slot " + slot + " too close to parkour spawn: " + distParkour);
            assertTrue(distKitEdit > 1024.0,
                    "slot " + slot + " too close to kit-edit chamber: " + distKitEdit);
        }
        for (int i = 0; i < islands.size(); i++) {
            AABB a = islands.get(i);
            assertFalse(a.contains(-1600.0, 230.0, -1600.0),
                    "island must not contain parkour spawn");
            assertFalse(a.contains(-995.5, 131.5, -995.5),
                    "island must not contain kit-edit chamber");
            for (int j = i + 1; j < islands.size(); j++) {
                assertFalse(a.intersects(islands.get(j)),
                        "islands " + i + " and " + j + " overlap");
            }
        }
    }

    // ------------------------------------------------------------------
    // Build bounds
    // ------------------------------------------------------------------

    @Test
    void buildBoundsAllowInteriorButProtectFloorAndOutside() {
        assertTrue(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y + 1, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));
        assertTrue(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X + 12, BASE_Y + 16, CENTER_Z - 12),
                CENTER_X, BASE_Y, CENTER_Z));
        assertTrue(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X - 12, BASE_Y + 16, CENTER_Z + 12),
                CENTER_X, BASE_Y, CENTER_Z));

        // Floor layer and everything below it is protected.
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y - 1, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y + 17, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));

        // Outside the 25x25 footprint is blocked.
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X + 13, BASE_Y + 1, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X - 13, BASE_Y + 1, CENTER_Z), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y + 1, CENTER_Z + 13), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(
                new BlockPos(CENTER_X, BASE_Y + 1, CENTER_Z - 13), CENTER_X, BASE_Y, CENTER_Z));
        assertFalse(RelicTestRangeManager.isInsideBuildBounds(null, CENTER_X, BASE_Y, CENTER_Z));
    }

    // ------------------------------------------------------------------
    // Rolling 5-second DPS
    // ------------------------------------------------------------------

    @Test
    void rollingDpsSumsOnlySamplesInsideFiveSecondWindow() {
        long now = 20_000L;
        List<RelicTestRangeManager.HitSample> samples = List.of(
                new RelicTestRangeManager.HitSample(15_000L, 5.0),  // exactly 5s old: included
                new RelicTestRangeManager.HitSample(16_000L, 5.0),  // included
                new RelicTestRangeManager.HitSample(18_000L, 5.0),  // included
                new RelicTestRangeManager.HitSample(14_999L, 100.0), // too old
                new RelicTestRangeManager.HitSample(20_001L, 100.0)  // future
        );
        // 15 damage over the 5s window = 3.0 DPS
        assertEquals(3.0, RelicTestRangeManager.rollingDps(samples, now, 5_000L), 1.0E-9);
    }

    @Test
    void rollingDpsHandlesEmptyNullAndDegenerateWindows() {
        assertEquals(0.0, RelicTestRangeManager.rollingDps(null, 1_000L, 5_000L), 1.0E-9);
        assertEquals(0.0, RelicTestRangeManager.rollingDps(List.of(), 1_000L, 5_000L), 1.0E-9);
        assertEquals(0.0, RelicTestRangeManager.rollingDps(
                List.of(new RelicTestRangeManager.HitSample(1_000L, 5.0)), 1_000L, 0L), 1.0E-9);
        assertEquals(0.0, RelicTestRangeManager.rollingDps(
                List.of(new RelicTestRangeManager.HitSample(1L, 5.0)), 100_000L, 5_000L), 1.0E-9);

        // A single 3.2 hit in the window is 3.2 / 5 = 0.64 DPS.
        assertEquals(0.64, RelicTestRangeManager.rollingDps(
                List.of(new RelicTestRangeManager.HitSample(9_000L, 3.2)),
                10_000L, 5_000L), 1.0E-9);
    }

    // ------------------------------------------------------------------
    // Shipped tuning JSON validation / byte identity
    // ------------------------------------------------------------------

    private static Path projectRoot() {
        Path direct = Path.of("src/main/resources/relicbound/relics.json");
        return Files.exists(direct) ? Path.of(".") : Path.of("chaos-protocol-26.2");
    }

    @Test
    void relicsJsonFilesAreValidAndShareShippedWeaponBalance() throws IOException {
        Path root = projectRoot();
        Path shipped = root.resolve("src/main/resources/relicbound/relics.json");
        Path serverCopy = root.resolve("server/config/relicbound/relics.json");
        assertTrue(Files.exists(shipped), "missing " + shipped);
        assertTrue(Files.exists(serverCopy), "missing " + serverCopy);

        byte[] a = Files.readAllBytes(shipped);
        JsonObject serverJson = assertDoesNotThrow(() -> JsonParser.parseString(
                Files.readString(serverCopy, StandardCharsets.UTF_8)).getAsJsonObject());
        assertTrue(serverJson.size() > 0, "server relics.json must be a valid non-empty object");
        for (String weapon : new String[]{"blight_scythe", "soulreaper_bow", "bloodfang_mace",
                "stormcaller_axe", "phantom_blade", "dawnbreaker", "whisperwind"}) {
            assertTrue(serverJson.has(weapon), "server relics.json missing " + weapon);
        }

        JsonObject json = assertDoesNotThrow(() -> JsonParser.parseString(
                new String(a, StandardCharsets.UTF_8)).getAsJsonObject());

        JsonObject blight = json.getAsJsonObject("blight_scythe");
        assertEquals(10, blight.get("ability2_cooldown_seconds").getAsInt());
        assertEquals(10, blight.get("mythic_ability2_cooldown_seconds").getAsInt());
        assertEquals(10, blight.get("cooldown_seconds").getAsInt());
        assertEquals(10, blight.get("mythic_cooldown_seconds").getAsInt());
        assertEquals(2.5, blight.getAsJsonObject("outbound").get("damage").getAsDouble(), 1.0E-9);
        assertEquals(1.0, blight.getAsJsonObject("apex").get("damage").getAsDouble(), 1.0E-9);
        assertEquals(3.5, blight.getAsJsonObject("returning").get("damage").getAsDouble(), 1.0E-9);
        assertEquals(0.25, blight.getAsJsonObject("catch").get("refund_fraction").getAsDouble(), 1.0E-9);
        JsonObject execute = blight.getAsJsonObject("execute");
        assertEquals(2.5, execute.get("damage_0").getAsDouble(), 1.0E-9);
        assertEquals(3.5, execute.get("damage_1").getAsDouble(), 1.0E-9);
        assertEquals(4.5, execute.get("damage_2").getAsDouble(), 1.0E-9);
        assertEquals(5.5, execute.get("damage_3").getAsDouble(), 1.0E-9);
        assertEquals(7.0, execute.get("boss_cap").getAsDouble(), 1.0E-9);

        JsonObject bow = json.getAsJsonObject("soulreaper_bow");
        assertEquals(14, bow.get("ability2_cooldown_seconds").getAsInt());
        assertEquals(12, bow.get("mythic_ability2_cooldown_seconds").getAsInt());
        JsonObject mark = bow.getAsJsonObject("mark");
        assertEquals(2.5, mark.get("detonate_per_stack").getAsDouble(), 1.0E-9);
        assertEquals(3.5, mark.get("mythic_detonate_per_stack").getAsDouble(), 1.0E-9);
        assertEquals(1.25, mark.get("ricochet_damage").getAsDouble(), 1.0E-9);
        assertEquals(1.75, mark.get("mythic_ricochet_damage").getAsDouble(), 1.0E-9);
        JsonObject piercer = bow.getAsJsonObject("piercer");
        assertEquals(14, piercer.get("cooldown_seconds").getAsInt());
        assertEquals(12, piercer.get("mythic_cooldown_seconds").getAsInt());
        assertEquals(5.0, piercer.get("base_damage").getAsDouble(), 1.0E-9);
        assertEquals(6.0, piercer.get("mythic_base_damage").getAsDouble(), 1.0E-9);
        assertEquals(2.0, piercer.get("mark_damage_per_stack").getAsDouble(), 1.0E-9);
        assertEquals(2.5, piercer.get("mythic_mark_damage_per_stack").getAsDouble(), 1.0E-9);

        JsonObject mace = json.getAsJsonObject("bloodfang_mace");
        assertEquals(4.5, mace.getAsJsonObject("cinder").get("mythic_damage").getAsDouble(), 1.0E-9);
    }

    @Test
    void weaponAttributeJsonFilesHaveBalancedSecondAttack() throws IOException {
        Path root = projectRoot();
        for (String file : new String[]{"bloodfang_mace.json", "mythic_blackhand.json"}) {
            Path path = root.resolve("src/main/resources/data/relicbound/weapon_attributes/" + file);
            assertTrue(Files.exists(path), "missing " + path);
            JsonObject rootObj = assertDoesNotThrow(() -> JsonParser.parseString(
                    Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject());
            var attacks = rootObj.getAsJsonObject("attributes").getAsJsonArray("attacks");
            assertEquals(2, attacks.size(), file);
            assertEquals(1.0, attacks.get(0).getAsJsonObject()
                    .get("damage_multiplier").getAsDouble(), 1.0E-9);
            assertEquals(1.0, attacks.get(1).getAsJsonObject()
                    .get("damage_multiplier").getAsDouble(), 1.0E-9);
        }
    }
}
