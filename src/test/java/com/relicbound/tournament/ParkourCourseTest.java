package com.relicbound.tournament;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Validates the bundled parkour manifest against the structures it references.
 * The checks run against whatever courses.json + .nbt files are present at
 * build time, so map changes are covered automatically without editing tests.
 */
class ParkourCourseTest {

    private static final Path STRUCTURE_ROOT =
            Path.of("src/main/resources/data/relicbound/structure");

    private static final Path PARKOUR_DIMENSION_JSON =
            Path.of("src/main/resources/data/relicbound/dimension/parkour.json");
    private static final Path PARKOUR_DIMENSION_TYPE_JSON =
            Path.of("src/main/resources/data/relicbound/dimension_type/parkour.json");

    private static final int MAX_SIZE_X = 140;
    private static final int MAX_SIZE_Z = 140;
    private static final int MAX_SIZE_Y = 130;

    /** Command/structure blocks are never allowed in an adventure map. */
    private static final Set<String> FORBIDDEN_BLOCKS = Set.of(
            "command_block",
            "chain_command_block",
            "repeating_command_block",
            "structure_block",
            "structure_void",
            "jigsaw",
            "moving_piston");

    private static final Set<String> GRAVITY_BLOCKS = Set.of(
            "sand", "red_sand", "gravel", "suspicious_sand", "suspicious_gravel",
            "anvil", "chipped_anvil", "damaged_anvil");

    /** Truly passable blocks; anything else in the palette is solid. */
    private static final Set<String> PASSABLE = Set.of(
            "air", "cave_air", "void_air", "water", "lava", "light",
            "short_grass", "fern", "dead_bush", "torch", "wall_torch",
            "soul_torch", "redstone_wire", "tripwire", "ladder", "rail",
            "powered_rail", "detector_rail", "activator_rail", "lever",
            "stone_button", "oak_button", "vine", "snow", "string");

    @Test
    void parkourDimensionUsesOverworldTypeAndShipsNoCustomDimensionType() throws IOException {
        assertTrue(Files.isRegularFile(PARKOUR_DIMENSION_JSON),
                "data/relicbound/dimension/parkour.json must exist");

        JsonObject json = JsonParser.parseString(Files.readString(PARKOUR_DIMENSION_JSON))
                .getAsJsonObject();
        assertEquals("minecraft:overworld", json.get("type").getAsString(),
                "parkour must reuse the vanilla overworld dimension_type (-64..320) so "
                        + "PacketEvents/GrimAC never see an unknown relicbound dimension_type entry");

        JsonObject generator = json.getAsJsonObject("generator");
        assertNotNull(generator, "parkour dimension must declare a generator");
        assertEquals("minecraft:flat", generator.get("type").getAsString());
        JsonObject settings = generator.getAsJsonObject("settings");
        assertEquals("minecraft:the_void", settings.get("biome").getAsString());
        assertFalse(settings.get("features").getAsBoolean(), "flat features must stay off");
        assertFalse(settings.get("lakes").getAsBoolean(), "flat lakes must stay off");
        assertEquals(1, settings.getAsJsonArray("layers").size(),
                "the void floor must be a single air layer");
        JsonObject layer = settings.getAsJsonArray("layers").get(0).getAsJsonObject();
        assertEquals("minecraft:air", layer.get("block").getAsString());
        assertEquals(1, layer.get("height").getAsInt());

        assertFalse(Files.exists(PARKOUR_DIMENSION_TYPE_JSON),
                "data/relicbound/dimension_type/parkour.json must be deleted (zero custom "
                        + "dimension_type registrations)");
        assertNull(ParkourCourseTest.class.getResourceAsStream(
                        "/data/relicbound/dimension_type/parkour.json"),
                "no relicbound:parkour dimension_type may ship on the classpath");
    }

    @Test
    void manifestShipsAtLeastTwoUniqueCourses() {
        List<ParkourCourse> courses = ParkourCourse.loadAll();
        assertTrue(courses.size() >= 2,
                "expected at least 2 bundled parkour courses, found " + courses.size());
        assertTrue(ids(courses).containsAll(Set.of("line", "spiral")),
                "expected line and spiral, found " + ids(courses));

        Set<String> ids = new HashSet<>();
        Set<String> names = new HashSet<>();
        for (ParkourCourse course : courses) {
            assertNotNull(course.id(), "course id must not be null");
            assertFalse(course.id().isBlank(), "course id must not be blank");
            assertTrue(ids.add(course.id().toLowerCase(Locale.ROOT)),
                    "duplicate parkour course id: " + course.id());

            assertNotNull(course.name(), "course name must not be null for " + course.id());
            assertFalse(course.name().isBlank(), "course name must not be blank for " + course.id());
            assertTrue(names.add(course.name().toLowerCase(Locale.ROOT)),
                    "duplicate parkour course name: " + course.name());

            assertTrue(course.structure().startsWith("relicbound:"),
                    "course '" + course.id() + "' must use a relicbound: structure id");
            assertTrue(course.finish().radius() > 0.0,
                    "course '" + course.id() + "' has a non-positive finish radius");
            assertNotNull(course.dimension(), "course '" + course.id() + "' needs a dimension");
            assertEquals(ParkourCourse.DEFAULT_DIMENSION, course.dimension(),
                    "course '" + course.id() + "' must use the void parkour dimension");
            assertTrue(course.preloaded(),
                    "course '" + course.id() + "' must be a preloaded .mca course");
            assertFalse(course.fallbackStructure().isBlank(),
                    "course '" + course.id() + "' must keep an emergency fallback structure");
            assertTrue(course.checkpoints().size() >= 4 && course.checkpoints().size() <= 6,
                    "course '" + course.id() + "' must declare 4-6 checkpoints, found "
                            + course.checkpoints().size());
        }
    }

    @Test
    void everyCourseMatchesItsStructureFile() throws IOException {
        List<ParkourCourse> courses = ParkourCourse.loadAll();
        assertFalse(courses.isEmpty(), "no parkour courses were loaded from the manifest");

        for (ParkourCourse course : courses) {
            // Preloaded maps keep an emergency fallback NBT so a lean world
            // can still show something; validate that file as a normal
            // structure, then validate the absolute preloaded markers.
            String structure = course.preloaded() ? course.fallbackStructure() : course.structure();
            String path = structurePath(structure);
            InputStream raw = openStructure(path);
            assertNotNull(raw, "missing structure " + path + " for course '" + course.id() + "'");
            try (InputStream in = raw) {
                CompoundTag root = NbtIo.readCompressed(in, NbtAccounter.unlimitedHeap());
                assertNotNull(root, "unreadable structure " + path);

                int[] size = readSize(root, path);
                assertTrue(size[0] <= MAX_SIZE_X,
                        "course '" + course.id() + "' is " + size[0] + " blocks wide (max "
                                + MAX_SIZE_X + ")");
                assertTrue(size[2] <= MAX_SIZE_Z,
                        "course '" + course.id() + "' is " + size[2] + " blocks deep (max "
                                + MAX_SIZE_Z + ")");
                assertTrue(size[1] <= MAX_SIZE_Y,
                        "course '" + course.id() + "' is " + size[1]
                                + " blocks tall (max " + MAX_SIZE_Y + " to stay under the world ceiling)");

                List<String> palette = readPalette(root);
                assertNoForbiddenBlocks(palette, course);

                if (!course.preloaded()) {
                    Map<String, String> blocks = readBlocks(root, palette, path);
                    assertNoFloatingGravityBlocks(blocks, course);
                    assertNoOuterFaceLiquids(blocks, size, course);

                    ParkourCourse.Point spawn = course.spawn();
                    assertMarkerSupported(blocks, size, spawn.x(), spawn.y(), spawn.z(),
                            "spawn", course);
                    int index = 0;
                    for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
                        assertMarkerSupported(blocks, size, cp.x(), cp.y(), cp.z(),
                                "checkpoint[" + index + "]", course);
                        assertTrue(cp.fallBelowY() < cp.y(),
                                "course '" + course.id() + "' checkpoint[" + index + "] fallBelowY "
                                        + cp.fallBelowY() + " must be below its y " + cp.y());
                        index++;
                    }
                    assertTrue(index >= 5,
                            "course '" + course.id() + "' has " + index + " checkpoints (need 5)");
                    ParkourCourse.Finish finish = course.finish();
                    assertMarkerSupported(blocks, size, finish.x(), finish.y(), finish.z(),
                            "finish", course);
                }
            }
        }
    }

    @Test
    void preloadedCourseMetadataFitsTheDimension() {
        for (ParkourCourse course : ParkourCourse.loadAll()) {
            if (!course.preloaded()) continue;
            // relicbound:parkour is min_y=-64, height=384 (max build y 319).
            ParkourCourse.Point spawn = course.spawn();
            assertTrue(spawn.y() > -64 && spawn.y() < 320,
                    "course '" + course.id() + "' spawn y " + spawn.y()
                            + " must fit relicbound:parkour");
            assertTrue(course.checkpoints().size() >= 4 && course.checkpoints().size() <= 6,
                    "course '" + course.id() + "' must declare 4-6 checkpoints");
            int index = 0;
            for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
                assertTrue(cp.y() > -64 && cp.y() < 320,
                        "course '" + course.id() + "' checkpoint[" + index + "] y "
                                + cp.y() + " must fit relicbound:parkour");
                assertTrue(cp.fallBelowY() < cp.y(),
                        "course '" + course.id() + "' checkpoint[" + index
                                + "] fallBelowY must sit below the checkpoint");
                index++;
            }
            ParkourCourse.Finish finish = course.finish();
            assertTrue(finish.y() > -64 && finish.y() < 320,
                    "course '" + course.id() + "' finish y " + finish.y()
                            + " must fit relicbound:parkour");
            assertTrue(course.globalFallBelowY() < spawn.y(),
                    "course '" + course.id() + "' global fall limit must be below spawn");
        }
    }

    private static Set<String> ids(List<ParkourCourse> courses) {
        Set<String> out = new HashSet<>();
        for (ParkourCourse course : courses) {
            out.add(course.id().toLowerCase(Locale.ROOT));
        }
        return out;
    }

    private static String structurePath(String structure) {
        String path = structure.trim();
        String namespace = "relicbound:";
        return path.startsWith(namespace) ? path.substring(namespace.length()) : path;
    }

    private static InputStream openStructure(String path) throws IOException {
        Path file = STRUCTURE_ROOT.resolve(path + ".nbt");
        if (Files.isRegularFile(file)) return Files.newInputStream(file);
        return ParkourCourse.class.getResourceAsStream(
                "/data/relicbound/structure/" + path + ".nbt");
    }

    private static int[] readSize(CompoundTag root, String path) {
        // Vanilla saves TAG_List<TAG_Int>; accept an int-array for map tools that
        // emit the older/lower-level form.
        int[] array = root.getIntArray("size").orElse(null);
        if (array != null && array.length == 3) {
            return new int[]{array[0], array[1], array[2]};
        }
        ListTag sizeTag = root.getListOrEmpty("size");
        assertEquals(3, sizeTag.size(), "structure " + path + " has a malformed size tag");
        return new int[]{
                sizeTag.getIntOr(0, 0),
                sizeTag.getIntOr(1, 0),
                sizeTag.getIntOr(2, 0)
        };
    }

    private static List<String> readPalette(CompoundTag root) {
        ListTag palette = root.getListOrEmpty("palette");
        if (palette.size() == 0) {
            ListTag palettes = root.getListOrEmpty("palettes");
            if (palettes.size() > 0) palette = palettes.getListOrEmpty(0);
        }
        List<String> names = new ArrayList<>();
        for (Tag entry : palette) {
            if (entry instanceof CompoundTag compound) {
                names.add(compound.getStringOr("Name", ""));
            } else {
                names.add("");
            }
        }
        return names;
    }

    private static Map<String, String> readBlocks(CompoundTag root, List<String> palette, String path) {
        Map<String, String> blocks = new HashMap<>();
        ListTag list = root.getListOrEmpty("blocks");
        for (Tag entry : list) {
            if (!(entry instanceof CompoundTag compound)) continue;
            ListTag pos = compound.getListOrEmpty("pos");
            assertEquals(3, pos.size(), "structure " + path + " has a malformed block pos");
            int x = pos.getIntOr(0, 0);
            int y = pos.getIntOr(1, 0);
            int z = pos.getIntOr(2, 0);
            int state = compound.getIntOr("state", 0);
            String name = state >= 0 && state < palette.size() ? palette.get(state) : "";
            blocks.put(key(x, y, z), name);
        }
        return blocks;
    }

    private static String key(int x, int y, int z) {
        return x + ":" + y + ":" + z;
    }

    private static String bare(String name) {
        if (name == null) return "";
        int idx = name.indexOf(':');
        return idx >= 0 ? name.substring(idx + 1) : name;
    }

    private static boolean passable(String name) {
        return PASSABLE.contains(bare(name));
    }

    private static boolean gravity(String name) {
        String bare = bare(name);
        return GRAVITY_BLOCKS.contains(bare) || bare.endsWith("_concrete_powder");
    }

    private static boolean liquid(String name) {
        String bare = bare(name);
        return bare.equals("water") || bare.equals("lava");
    }

    private static void assertMarkerSupported(Map<String, String> blocks, int[] size,
                                               int x, int y, int z,
                                               String label, ParkourCourse course) {
        assertTrue(x >= 0 && x <= size[0] - 1,
                "course '" + course.id() + "' " + label + " x=" + x
                        + " outside [0.." + (size[0] - 1) + "]");
        assertTrue(y >= 1 && y <= size[1] - 2,
                "course '" + course.id() + "' " + label + " y=" + y
                        + " outside [1.." + (size[1] - 2) + "]");
        assertTrue(z >= 0 && z <= size[2] - 1,
                "course '" + course.id() + "' " + label + " z=" + z
                        + " outside [0.." + (size[2] - 1) + "]");

        String under = blocks.get(key(x, y - 1, z));
        assertNotNull(under, "course '" + course.id() + "' " + label
                + " has no block below (" + x + "," + (y - 1) + "," + z + ")");
        assertFalse(passable(under), "course '" + course.id() + "' " + label
                + " has non-solid ground " + under);

        String feet = blocks.get(key(x, y, z));
        assertTrue(feet == null || passable(feet), "course '" + course.id() + "' " + label
                + " feet are blocked by " + feet);
        String head = blocks.get(key(x, y + 1, z));
        assertTrue(head == null || passable(head), "course '" + course.id() + "' " + label
                + " head is blocked by " + head);
    }

    private static void assertNoOuterFaceLiquids(Map<String, String> blocks, int[] size,
                                                  ParkourCourse course) {
        for (Map.Entry<String, String> entry : blocks.entrySet()) {
            if (!liquid(entry.getValue())) continue;
            String[] parts = entry.getKey().split(":");
            int x = Integer.parseInt(parts[0]);
            int y = Integer.parseInt(parts[1]);
            int z = Integer.parseInt(parts[2]);
            assertTrue(x > 0 && x < size[0] - 1,
                    "course '" + course.id() + "' has liquid on an outer X face at "
                            + entry.getKey());
            assertTrue(y > 0 && y < size[1] - 1,
                    "course '" + course.id() + "' has liquid on an outer Y face at "
                            + entry.getKey());
            assertTrue(z > 0 && z < size[2] - 1,
                    "course '" + course.id() + "' has liquid on an outer Z face at "
                            + entry.getKey());
        }
    }

    private static void assertNoFloatingGravityBlocks(Map<String, String> blocks,
                                                       ParkourCourse course) {
        for (Map.Entry<String, String> entry : blocks.entrySet()) {
            if (!gravity(entry.getValue())) continue;
            String[] parts = entry.getKey().split(":");
            int x = Integer.parseInt(parts[0]);
            int y = Integer.parseInt(parts[1]);
            int z = Integer.parseInt(parts[2]);
            String under = blocks.get(key(x, y - 1, z));
            assertNotNull(under, "course '" + course.id() + "' gravity block "
                    + entry.getValue() + " at " + entry.getKey() + " has no support");
            assertFalse(passable(under), "course '" + course.id() + "' gravity block "
                    + entry.getValue() + " at " + entry.getKey() + " rests on " + under);
            assertFalse(gravity(under), "course '" + course.id() + "' gravity block "
                    + entry.getValue() + " at " + entry.getKey() + " rests on gravity block "
                    + under);
        }
    }

    private static void assertNoForbiddenBlocks(List<String> palette, ParkourCourse course) {
        for (String name : palette) {
            assertFalse(FORBIDDEN_BLOCKS.contains(bare(name)),
                    "course '" + course.id() + "' palette contains forbidden block " + name);
        }
    }
}
