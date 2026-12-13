package com.relicbound.tournament;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Reads the tracked preloaded parkour regions ({@code .mca} inside
 * {@code server/parkour-world/parkour-regions.tar.gz}) exactly as Minecraft
 * would and verifies that both courses are portal-free, that the sanitized
 * finish pads are solid, and that the finish coordinates in courses.json sit
 * on those pads.
 */
class PreloadedParkourRegionTest {

    private static final Path ARCHIVE =
            Path.of("server", "parkour-world", "parkour-regions.tar.gz");

    private static final Set<String> WARP_BLOCKS = Set.of(
            "minecraft:end_portal",
            "minecraft:end_gateway",
            "minecraft:nether_portal",
            "minecraft:command_block",
            "minecraft:repeating_command_block",
            "minecraft:chain_command_block",
            "minecraft:structure_block");

    private static final Set<String> PASSABLE = Set.of(
            "minecraft:air", "minecraft:cave_air", "minecraft:void_air",
            "minecraft:light", "minecraft:short_grass", "minecraft:tall_grass",
            "minecraft:moss_carpet", "minecraft:pale_moss_carpet",
            "minecraft:nether_sprouts", "minecraft:crimson_roots",
            "minecraft:warped_roots", "minecraft:firefly_bush",
            "minecraft:open_eyeblossom", "minecraft:closed_eyeblossom",
            "minecraft:twisting_vines", "minecraft:weeping_vines",
            "minecraft:redstone_wire", "minecraft:light_weighted_pressure_plate");

    private record Box(int x0, int y0, int z0, int x1, int y1, int z1) {
        boolean contains(int x, int y, int z) {
            return x >= x0 && x <= x1 && y >= y0 && y <= y1 && z >= z0 && z <= z1;
        }
    }

    private record Hit(int x, int y, int z, String name) {}

    @Test
    void trackedRegionsContainNoPortalOrCommandBlocks() throws IOException {
        Map<String, AnvilRegion> regions = loadArchive();
        assertTrue(regions.keySet().containsAll(Set.of(
                        "r.0.-1.mca", "r.0.0.mca", "r.1.1.mca", "r.1.2.mca")),
                "the archive must still ship all four course regions, got " + regions.keySet());

        List<Hit> hits = new ArrayList<>();
        for (Box box : courseBoxes()) {
            for (AnvilRegion region : regions.values()) {
                hits.addAll(region.findBlocks(box, WARP_BLOCKS));
            }
        }
        assertTrue(hits.isEmpty(),
                "warp/command blocks must never exist inside either course: " + hits);
    }

    @Test
    void portalFramesAreDisarmed() throws IOException {
        Map<String, AnvilRegion> regions = loadArchive();
        Box line = courseBoxes().get(0);
        List<Hit> frames = new ArrayList<>();
        for (AnvilRegion region : regions.values()) {
            frames.addAll(region.findBlocks(line, Set.of("minecraft:end_portal_frame")));
        }
        assertFalse(frames.isEmpty(),
                "the line course keeps its decorative end-portal trophy frame");
        for (Hit frame : frames) {
            AnvilRegion owner = regionFor(regions, frame.x(), frame.z());
            String eye = owner.property(frame.x(), frame.y(), frame.z(), "eye");
            assertEquals("false", eye,
                    "end_portal_frame at " + frame.x() + "," + frame.y() + "," + frame.z()
                            + " must have its eye disarmed");
        }
    }

    @Test
    void finishCoordinatesSitOnSolidPads() throws IOException {
        Map<String, AnvilRegion> regions = loadArchive();
        for (ParkourCourse course : ParkourCourse.loadAll()) {
            ParkourCourse.Finish finish = course.finish();
            AnvilRegion region = regionFor(regions, finish.x(), finish.z());
            assertNotNull(region, "no region loaded for " + course.id());
            String under = region.block(finish.x(), finish.y() - 1, finish.z());
            String at = region.block(finish.x(), finish.y(), finish.z());
            String head = region.block(finish.x(), finish.y() + 1, finish.z());
            assertFalse(under.equals("minecraft:air") || PASSABLE.contains(under),
                    "course '" + course.id() + "' finish " + finish
                            + " has no solid ground under it (" + under + ")");
            if (PASSABLE.contains(at)) {
                assertTrue(PASSABLE.contains(head),
                        "course '" + course.id() + "' finish head block is " + head);
            } else {
                // The finish Y may be the top surface of a solid trophy pad
                // (the line's 3x3 gold pad), so a player stands at Y+1.
                assertTrue(at.endsWith("gold_block"),
                        "course '" + course.id() + "' finish pad is " + at);
                assertTrue(PASSABLE.contains(head),
                        "course '" + course.id() + "' finish standing space is " + head);
            }
            assertTrue(ParkourCourse.isWithinFinish(finish.x(), finish.y() + 1, finish.z(),
                            finish.x(), finish.y(), finish.z(), finish.radius()),
                    "course '" + course.id() + "' finish must detect a player standing on its pad");
        }

        ParkourCourse line = ParkourCourse.findById("line").orElseThrow();
        assertEquals(new ParkourCourse.Finish(1000, 101, 1389, 3.5), line.finish(),
                "line's finish must sit on the real 3x3 gold End trophy pad");
        AnvilRegion lineRegion = regionFor(regions, line.finish().x(), line.finish().z());
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                assertEquals("minecraft:gold_block",
                        lineRegion.block(line.finish().x() + dx, line.finish().y(),
                                line.finish().z() + dz),
                        "line finish must be a 3x3 gold pad at " + (line.finish().x() + dx)
                                + "," + line.finish().y() + "," + (line.finish().z() + dz));
            }
        }

        ParkourCourse spiral = ParkourCourse.findById("spiral").orElseThrow();
        assertEquals(new ParkourCourse.Finish(36, 264, -27, 3.5), spiral.finish(),
                "spiral's finish must sit on the real summit trophy pad, not a stair below it");
        AnvilRegion spiralRegion = regionFor(regions, spiral.finish().x(), spiral.finish().z());
        assertEquals("minecraft:light_weighted_pressure_plate",
                spiralRegion.block(spiral.finish().x(), spiral.finish().y(), spiral.finish().z()),
                "spiral's summit finish must be the gold-plate trophy pad");
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                assertEquals("minecraft:gold_block",
                        spiralRegion.block(spiral.finish().x() + dx, spiral.finish().y() - 1,
                                spiral.finish().z() + dz),
                        "spiral finish must be supported by a 3x3 gold trophy pad");
            }
        }
    }

    @Test
    void checkpointCoordinatesSitOnGatePlates() throws IOException {
        Map<String, AnvilRegion> regions = loadArchive();

        ParkourCourse line = ParkourCourse.findById("line").orElseThrow();
        assertEquals(6, line.checkpoints().size(),
                "line must expose all six stage gate pressure plates");
        int[] lineGates = {1067, 1127, 1181, 1236, 1295, 1350};
        for (int i = 0; i < line.checkpoints().size(); i++) {
            ParkourCourse.Checkpoint cp = line.checkpoints().get(i);
            assertEquals(1000, cp.x());
            assertEquals(103, cp.y(), "line gate plates sit at y=103");
            assertEquals(lineGates[i], cp.z());
            AnvilRegion region = regionFor(regions, cp.x(), cp.z());
            assertEquals("minecraft:light_weighted_pressure_plate",
                    region.block(cp.x(), cp.y(), cp.z()),
                    "line checkpoint " + (i + 1) + " must be a real gate plate");
            assertFalse(region.block(cp.x(), cp.y() - 1, cp.z()).equals("minecraft:air"),
                    "line checkpoint " + (i + 1) + " must sit on the gate facade");
        }

        ParkourCourse spiral = ParkourCourse.findById("spiral").orElseThrow();
        assertEquals(5, spiral.checkpoints().size(),
                "spiral must expose all five stage gold plates");
        for (int i = 0; i < spiral.checkpoints().size(); i++) {
            ParkourCourse.Checkpoint cp = spiral.checkpoints().get(i);
            AnvilRegion region = regionFor(regions, cp.x(), cp.z());
            assertEquals("minecraft:light_weighted_pressure_plate",
                    region.block(cp.x(), cp.y(), cp.z()),
                    "spiral checkpoint " + (i + 1) + " must be a real gold plate");
            assertEquals("minecraft:gold_block",
                    region.block(cp.x(), cp.y() - 1, cp.z()),
                    "spiral checkpoint " + (i + 1) + " must sit on a gold plate");
        }
    }

    @Test
    void lineEndSectionKeepsAFloorLevelLane() throws IOException {
        Map<String, AnvilRegion> regions = loadArchive();
        AnvilRegion region = regionFor(regions, 1000, 1384);
        // The end slalom is decorative walls with narrow lanes; these surgical
        // 2-high openings keep an Adventure-mode path at feet y=101.
        int[][] arches = {{1000, 1377}, {1000, 1384}, {1001, 1386}};
        for (int[] arch : arches) {
            for (int y = 101; y <= 102; y++) {
                String block = region.block(arch[0], y, arch[1]);
                assertTrue(PASSABLE.contains(block),
                        "end arch at " + arch[0] + "," + y + "," + arch[1]
                                + " must be walkable, got " + block);
            }
        }
        // Gate 1067's bamboo approach must stay a <=1-block staircase.
        assertEquals("minecraft:bamboo_planks", region.block(1000, 101, 1064));
        assertEquals("minecraft:bamboo_block", region.block(1000, 102, 1065));
    }

    @Test
    void finishDetectionIsGenerousButBounded() {
        // 3.5-block fallback radius around (1000, 101, 1389).
        assertTrue(ParkourCourse.isWithinFinish(1003, 101, 1389, 1000, 101, 1389, 3.0));
        assertTrue(ParkourCourse.isWithinFinish(1000, 105, 1389, 1000, 101, 1389, 3.0));
        assertTrue(ParkourCourse.isWithinFinish(1000, 99, 1389, 1000, 101, 1389, 3.0));
        assertFalse(ParkourCourse.isWithinFinish(1000, 98, 1389, 1000, 101, 1389, 3.0),
                "more than two blocks below the pad must not finish");
        assertFalse(ParkourCourse.isWithinFinish(1000, 106, 1389, 1000, 101, 1389, 3.0),
                "more than four blocks above the pad must not finish");
        assertFalse(ParkourCourse.isWithinFinish(1005, 101, 1389, 1000, 101, 1389, 2.5),
                "a player six blocks away must not finish");
    }

    // ------------------------------------------------------------------ //
    private static List<Box> courseBoxes() {
        return List.of(
                new Box(985, 90, 985, 1015, 130, 1400),   // line: spawn -> End trophy pad
                new Box(-10, -64, -62, 92, 280, 25));     // spiral: tower + summit
    }

    private static AnvilRegion regionFor(Map<String, AnvilRegion> regions, int x, int z) {
        int rx = x >> 9;
        int rz = z >> 9;
        return regions.get("r." + rx + "." + rz + ".mca");
    }

    private static Map<String, AnvilRegion> loadArchive() throws IOException {
        assertTrue(Files.isRegularFile(ARCHIVE), "missing " + ARCHIVE.toAbsolutePath());
        Map<String, byte[]> files = new HashMap<>();
        try (InputStream raw = Files.newInputStream(ARCHIVE);
             GZIPInputStream gz = new GZIPInputStream(raw)) {
            byte[] header = new byte[512];
            while (true) {
                int read = gz.readNBytes(header, 0, 512);
                if (read < 512) break;
                if (header[0] == 0) break;
                String name = new String(header, 0, 100, StandardCharsets.UTF_8)
                        .replace("\u0000", "").trim();
                if (name.isEmpty()) continue;
                long size = parseOctal(header, 124, 12);
                byte type = header[156];
                byte[] content = gz.readNBytes((int) size);
                int padding = (int) ((512 - (size % 512)) % 512);
                if (padding > 0) gz.readNBytes(padding);
                if ((type == '0' || type == 0) && name.endsWith(".mca")) {
                    files.put(name, content);
                }
            }
        }
        Map<String, AnvilRegion> regions = new HashMap<>();
        for (Map.Entry<String, byte[]> e : files.entrySet()) {
            String base = e.getKey();
            String[] parts = base.split("\\.");
            regions.put(base, AnvilRegion.read(e.getValue(),
                    Integer.parseInt(parts[1]), Integer.parseInt(parts[2])));
        }
        return regions;
    }

    private static long parseOctal(byte[] buffer, int offset, int length) {
        long value = 0;
        for (int i = offset; i < offset + length; i++) {
            int c = buffer[i] & 0xFF;
            if (c == 0 || c == ' ') break;
            if (c < '0' || c > '7') continue;
            value = (value << 3) + (c - '0');
        }
        return value;
    }

    /** Minimal read-only Anvil region: chunk NBT + palette decoding. */
    private static final class AnvilRegion {
        private final Map<Long, CompoundTag> chunks = new HashMap<>();

        static AnvilRegion read(byte[] data, int rx, int rz) throws IOException {
            AnvilRegion region = new AnvilRegion();
            if (data.length < 8192) return region;
            for (int i = 0; i < 1024; i++) {
                int offset = ((data[i * 4] & 0xFF) << 16)
                        | ((data[i * 4 + 1] & 0xFF) << 8) | (data[i * 4 + 2] & 0xFF);
                if (offset == 0) continue;
                int pos = offset * 4096;
                if (pos + 5 > data.length) continue;
                int length = ((data[pos] & 0xFF) << 24) | ((data[pos + 1] & 0xFF) << 16)
                        | ((data[pos + 2] & 0xFF) << 8) | (data[pos + 3] & 0xFF);
                int compression = data[pos + 4] & 0xFF;
                int start = pos + 5;
                int end = Math.min(data.length, pos + 4 + length);
                byte[] payload = Arrays.copyOfRange(data, start, end);
                byte[] nbt;
                if (compression == 1) {
                    try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(payload))) {
                        nbt = in.readAllBytes();
                    }
                } else if (compression == 2) {
                    try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(payload))) {
                        nbt = in.readAllBytes();
                    }
                } else if (compression == 3) {
                    nbt = payload;
                } else {
                    continue;
                }
                CompoundTag root = NbtIo.read(new DataInputStream(new ByteArrayInputStream(nbt)));
                if (root == null) continue;
                int cx = root.getIntOr("xPos", rx * 32 + (i % 32));
                int cz = root.getIntOr("zPos", rz * 32 + (i / 32));
                region.chunks.put(key(cx, cz), root);
            }
            return region;
        }

        List<Hit> findBlocks(Box box, Set<String> names) {
            List<Hit> hits = new ArrayList<>();
            int cx0 = box.x0() >> 4, cx1 = box.x1() >> 4;
            int cz0 = box.z0() >> 4, cz1 = box.z1() >> 4;
            for (int cx = cx0; cx <= cx1; cx++) {
                for (int cz = cz0; cz <= cz1; cz++) {
                    CompoundTag root = chunks.get(key(cx, cz));
                    if (root == null) continue;
                    ListTag sections = root.getListOrEmpty("sections");
                    for (int s = 0; s < sections.size(); s++) {
                        CompoundTag section = sections.getCompoundOrEmpty(s);
                        int sy = section.getByteOr("Y", (byte) 0);
                        CompoundTag states = section.getCompoundOrEmpty("block_states");
                        ListTag palette = states.getListOrEmpty("palette");
                        if (palette.isEmpty()) continue;
                        long[] packed = states.getLongArray("data").orElse(new long[0]);
                        int bits = palette.size() <= 1 ? 4
                                : Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
                        int perLong = 64 / bits;
                        long mask = (1L << bits) - 1;
                        for (int index = 0; index < 4096; index++) {
                            int paletteIndex;
                            if (palette.size() == 1 && packed.length == 0) {
                                paletteIndex = 0;
                            } else {
                                int li = index / perLong;
                                if (li >= packed.length) continue;
                                paletteIndex = (int) ((packed[li] >>> ((index % perLong) * bits)) & mask);
                            }
                            if (paletteIndex >= palette.size()) continue;
                            String name = palette.getCompoundOrEmpty(paletteIndex)
                                    .getStringOr("Name", "");
                            if (!names.contains(name)) continue;
                            int x = cx * 16 + (index & 15);
                            int y = sy * 16 + ((index >> 8) & 15);
                            int z = cz * 16 + ((index >> 4) & 15);
                            if (box.contains(x, y, z)) hits.add(new Hit(x, y, z, name));
                        }
                    }
                }
            }
            return hits;
        }

        String block(int x, int y, int z) {
            int[] decoded = decode(x, y, z);
            if (decoded == null) return "minecraft:air";
            CompoundTag root = chunks.get(key(x >> 4, z >> 4));
            ListTag sections = root.getListOrEmpty("sections");
            for (int s = 0; s < sections.size(); s++) {
                CompoundTag section = sections.getCompoundOrEmpty(s);
                if (section.getByteOr("Y", (byte) 0) != (byte) (y >> 4)) continue;
                ListTag palette = section.getCompoundOrEmpty("block_states").getListOrEmpty("palette");
                return palette.getCompoundOrEmpty(decoded[0]).getStringOr("Name", "minecraft:air");
            }
            return "minecraft:air";
        }

        String property(int x, int y, int z, String property) {
            int[] decoded = decode(x, y, z);
            if (decoded == null) return "";
            CompoundTag root = chunks.get(key(x >> 4, z >> 4));
            ListTag sections = root.getListOrEmpty("sections");
            for (int s = 0; s < sections.size(); s++) {
                CompoundTag section = sections.getCompoundOrEmpty(s);
                if (section.getByteOr("Y", (byte) 0) != (byte) (y >> 4)) continue;
                ListTag palette = section.getCompoundOrEmpty("block_states").getListOrEmpty("palette");
                return palette.getCompoundOrEmpty(decoded[0])
                        .getCompoundOrEmpty("Properties").getStringOr(property, "");
            }
            return "";
        }

        /** @return {paletteIndex} for the block at x/y/z, or null if unloaded air. */
        private int[] decode(int x, int y, int z) {
            CompoundTag root = chunks.get(key(x >> 4, z >> 4));
            if (root == null) return null;
            ListTag sections = root.getListOrEmpty("sections");
            for (int s = 0; s < sections.size(); s++) {
                CompoundTag section = sections.getCompoundOrEmpty(s);
                if (section.getByteOr("Y", (byte) 0) != (byte) (y >> 4)) continue;
                CompoundTag states = section.getCompoundOrEmpty("block_states");
                ListTag palette = states.getListOrEmpty("palette");
                if (palette.isEmpty()) return null;
                long[] packed = states.getLongArray("data").orElse(new long[0]);
                if (palette.size() == 1 && packed.length == 0) return new int[]{0};
                int bits = Math.max(4, 32 - Integer.numberOfLeadingZeros(palette.size() - 1));
                int perLong = 64 / bits;
                int index = (((y & 15) * 16) + (z & 15)) * 16 + (x & 15);
                int li = index / perLong;
                if (li >= packed.length) return null;
                long mask = (1L << bits) - 1;
                return new int[]{(int) ((packed[li] >>> ((index % perLong) * bits)) & mask)};
            }
            return null;
        }

        private static long key(int cx, int cz) {
            return (((long) cx) << 32) ^ (cz & 0xFFFFFFFFL);
        }
    }

}
