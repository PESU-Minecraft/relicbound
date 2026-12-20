package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Builds a compact, deterministic catalog of neutral vanilla collision shapes
 * and matches a modded block's collision {@link VoxelShape} to the closest
 * vanilla proxy state descriptor.
 *
 * <p>The grid is 16 x 24 x 16 cells over x/z [0,1] and y [0,1.5], so standard
 * 1/16-block shapes (slabs, stairs, walls, fences, panes, doors, trapdoors,
 * carpets, layers) match exactly. Shapes outside the supported extent or
 * without a good enough nearest match fall back to the plain full-cube stone
 * proxy instead of silently using a wildly wrong shape.</p>
 */
public final class ModdedBlockShapeCatalog {
    private static final double EPS = 1e-4;
    private static final int NX = 16;
    private static final int NY = 24;
    private static final int NZ = 16;
    private static final int TOTAL_BITS = NX * NY * NZ;
    private static final int WORDS = (TOTAL_BITS + 63) / 64;
    private static final int FULL_CUBE_BITS = NX * 16 * NZ;
    private static final int FULL_CUBE_WORDS = FULL_CUBE_BITS / 64;
    private static final double MAX_Y = 1.5;
    private static final double MIN_NEAREST_IOU = 0.05;

    private static final String ENUMS = "com.github.retrooper.packetevents.protocol.world.states.enums.";
    private static final String BLOCK_FACE = "com.github.retrooper.packetevents.protocol.world.BlockFace";

    /** Neutral vanilla blocks used as proxy shape donors, in priority order. */
    private static final Map<String, Integer> PALETTE = new LinkedHashMap<>();

    static {
        PALETTE.put("stone", 0);
        PALETTE.put("smooth_stone_slab", 10);
        PALETTE.put("stone_stairs", 20);
        PALETTE.put("stone_brick_wall", 30);
        PALETTE.put("oak_fence", 40);
        PALETTE.put("oak_fence_gate", 50);
        PALETTE.put("iron_bars", 60);
        PALETTE.put("oak_trapdoor", 70);
        PALETTE.put("oak_door", 80);
        PALETTE.put("white_carpet", 90);
        PALETTE.put("snow", 100);
        PALETTE.put("stone_pressure_plate", 110);
        PALETTE.put("chest", 120);
        PALETTE.put("lantern", 130);
        PALETTE.put("anvil", 140);
        PALETTE.put("hopper", 150);
        PALETTE.put("brewing_stand", 160);
        PALETTE.put("cauldron", 170);
        PALETTE.put("daylight_detector", 180);
        PALETTE.put("stonecutter", 190);
        PALETTE.put("lectern", 200);
        PALETTE.put("oak_wall_hanging_sign", 210);
        PALETTE.put("end_rod", 220);
        PALETTE.put("ladder", 230);
        PALETTE.put("lightning_rod", 240);
        PALETTE.put("dirt_path", 250);
        PALETTE.put("chorus_plant", 260);
    }

    public enum PropertyKind {
        BOOL,
        INT,
        ENUM
    }

    public record ProxyProperty(String setterName, PropertyKind kind, String enumType, String value) {
    }

    public record ProxySpec(String stateTypeField, List<ProxyProperty> properties,
                            String displayName, int priority) {
        public ProxySpec {
            properties = List.copyOf(properties);
        }
    }

    public enum MatchKind {
        EXACT,
        NEAREST,
        FALLBACK_FULL
    }

    public record Match(ProxySpec spec, MatchKind kind, double mismatch) {
    }

    public static final ProxySpec FULL_CUBE =
            new ProxySpec("STONE", List.of(), "minecraft:stone", 0);

    private static volatile Catalog catalog;

    private ModdedBlockShapeCatalog() {
    }

    private record Catalog(Map<ShapeBits, ProxySpec> exact, List<Candidate> candidates) {
    }

    private record Candidate(ShapeBits bits, ProxySpec spec) {
    }

    public static void warmUp() {
        getOrBuild();
    }

    public static Catalog getOrBuild() {
        Catalog local = catalog;
        if (local != null) return local;
        synchronized (ModdedBlockShapeCatalog.class) {
            if (catalog != null) return catalog;
            catalog = buildCatalog();
            return catalog;
        }
    }

    public static Match find(VoxelShape shape) {
        ShapeBits bits = ShapeBits.from(shape);
        if (bits == null || bits.bitCount == 0) {
            return new Match(FULL_CUBE, MatchKind.FALLBACK_FULL, 1.0);
        }
        Catalog cat = getOrBuild();
        ProxySpec exact = cat.exact.get(bits);
        if (exact != null) {
            return new Match(exact, MatchKind.EXACT, 0.0);
        }

        ProxySpec bestSpec = null;
        double bestIou = -1.0;
        for (Candidate candidate : cat.candidates) {
            int intersection = ShapeBits.intersection(bits, candidate.bits);
            if (intersection == 0) continue;
            int union = bits.bitCount + candidate.bits.bitCount - intersection;
            double iou = union <= 0 ? 0.0 : (double) intersection / (double) union;
            if (iou > bestIou || (iou == bestIou && bestSpec != null && compareSpec(candidate.spec, bestSpec) < 0)) {
                bestIou = iou;
                bestSpec = candidate.spec;
            }
        }
        // Prefer the closest neutral shape whenever it overlaps the block
        // better than a plain full cube; the full cube only occupies the 16x16x16
        // cells at y in [0,1] (not the full 24-cell-tall proxy grid).
        int fullCubeOverlap = 0;
        for (int i = 0; i < FULL_CUBE_WORDS; i++) {
            fullCubeOverlap += Long.bitCount(bits.words[i]);
        }
        int fullCubeUnion = bits.bitCount + FULL_CUBE_BITS - fullCubeOverlap;
        double fullCubeIou = fullCubeUnion <= 0 ? 0.0
                : (double) fullCubeOverlap / (double) fullCubeUnion;
        if (bestSpec != null && bestIou > fullCubeIou && bestIou >= MIN_NEAREST_IOU) {
            return new Match(bestSpec, MatchKind.NEAREST, 1.0 - bestIou);
        }
        return new Match(FULL_CUBE, MatchKind.FALLBACK_FULL, 1.0 - fullCubeIou);
    }

    private static int compareSpec(ProxySpec a, ProxySpec b) {
        int cmp = Integer.compare(a.priority, b.priority);
        if (cmp != 0) return cmp;
        return a.displayName.compareTo(b.displayName);
    }

    private static Catalog buildCatalog() {
        Map<ShapeBits, ProxySpec> exact = new LinkedHashMap<>();
        List<Map.Entry<String, Integer>> palette = new ArrayList<>(PALETTE.entrySet());
        palette.sort(Comparator.comparingInt(Map.Entry::getValue));

        for (Map.Entry<String, Integer> entry : palette) {
            String path = entry.getKey();
            int priority = entry.getValue();
            Identifier id = Identifier.fromNamespaceAndPath("minecraft", path);
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            if (block == null) continue;

            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                ProxySpec spec = specForState(path, priority, state);
                if (spec == null) continue;
                ProbeBlockGetter probe = new ProbeBlockGetter();
                VoxelShape shape;
                try {
                    shape = state.getCollisionShape(probe, BlockPos.ZERO);
                } catch (Throwable ignored) {
                    continue;
                }
                if (probe.dynamic || shape == null || shape.isEmpty()) continue;
                ShapeBits bits = ShapeBits.from(shape);
                if (bits == null || bits.bitCount == 0) continue;

                ProxySpec existing = exact.get(bits);
                if (existing == null || compareSpec(spec, existing) < 0) {
                    exact.put(bits, spec);
                }
            }
        }

        List<Candidate> candidates = new ArrayList<>(exact.size());
        for (Map.Entry<ShapeBits, ProxySpec> e : exact.entrySet()) {
            candidates.add(new Candidate(e.getKey(), e.getValue()));
        }
        candidates.sort((a, b) -> compareSpec(a.spec, b.spec));
        return new Catalog(Map.copyOf(exact), List.copyOf(candidates));
    }

    private static ProxySpec specForState(String blockPath, int priority, BlockState state) {
        List<ProxyProperty> properties = new ArrayList<>();
        List<String> displayProps = new ArrayList<>();
        List<Property<?>> stateProps = new ArrayList<>(state.getProperties());
        stateProps.sort(Comparator.comparing(Property::getName));

        for (Property<?> property : stateProps) {
            String name = property.getName();
            String valueName = propertyValueName(property, state);
            if (valueName == null) return null;
            if ("waterlogged".equals(name) && "true".equalsIgnoreCase(valueName)) {
                return null;
            }
            ProxyProperty mapped = mapProperty(name, valueName);
            if (mapped == null) return null;
            properties.add(mapped);
            displayProps.add(name + "=" + valueName);
        }

        String stateTypeField = stateTypeField(blockPath);
        if (stateTypeField == null) return null;
        String display = "minecraft:" + blockPath
                + (displayProps.isEmpty() ? "" : "[" + String.join(",", displayProps) + "]");
        return new ProxySpec(stateTypeField, properties, display, priority);
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static <T extends Comparable<T>> String propertyValueName(Property<T> property, BlockState state) {
        T value = state.getValue(property);
        if (value == null) return null;
        try {
            return property.getName(value);
        } catch (Throwable ignored) {
            return String.valueOf(value).toLowerCase(Locale.ROOT);
        }
    }

    private static ProxyProperty mapProperty(String name, String valueName) {
        String setter = setterName(name);
        if ("north".equals(name) || "south".equals(name)
                || "east".equals(name) || "west".equals(name)) {
            String cap = Character.toUpperCase(name.charAt(0)) + name.substring(1);
            return new ProxyProperty("set" + cap, PropertyKind.ENUM,
                    ENUMS + cap, valueName.toUpperCase(Locale.ROOT));
        }
        switch (name) {
            case "facing":
                return new ProxyProperty("setFacing", PropertyKind.ENUM,
                        BLOCK_FACE, valueName.toUpperCase(Locale.ROOT));
            case "half":
                return new ProxyProperty("setHalf", PropertyKind.ENUM,
                        ENUMS + "Half", valueName.toUpperCase(Locale.ROOT));
            case "shape":
                return new ProxyProperty("setShape", PropertyKind.ENUM,
                        ENUMS + "Shape", valueName.toUpperCase(Locale.ROOT));
            case "hinge":
                return new ProxyProperty("setHinge", PropertyKind.ENUM,
                        ENUMS + "Hinge", valueName.toUpperCase(Locale.ROOT));
            case "type":
                return new ProxyProperty("setTypeData", PropertyKind.ENUM,
                        ENUMS + "Type", valueName.toUpperCase(Locale.ROOT));
            case "axis":
                return new ProxyProperty("setAxis", PropertyKind.ENUM,
                        ENUMS + "Axis", valueName.toUpperCase(Locale.ROOT));
            case "attachment":
                return new ProxyProperty("setAttachment", PropertyKind.ENUM,
                        ENUMS + "Attachment", valueName.toUpperCase(Locale.ROOT));
            case "face":
                return new ProxyProperty("setFace", PropertyKind.ENUM,
                        ENUMS + "Face", valueName.toUpperCase(Locale.ROOT));
            default:
                break;
        }
        if ("true".equalsIgnoreCase(valueName) || "false".equalsIgnoreCase(valueName)) {
            return new ProxyProperty(setter, PropertyKind.BOOL, null, valueName.toLowerCase(Locale.ROOT));
        }
        if (valueName.matches("-?\\d+")) {
            return new ProxyProperty(setter, PropertyKind.INT, null, valueName);
        }
        return null;
    }

    private static String setterName(String propertyName) {
        StringBuilder sb = new StringBuilder("set");
        boolean upper = true;
        for (int i = 0; i < propertyName.length(); i++) {
            char c = propertyName.charAt(i);
            if (c == '_') {
                upper = true;
            } else if (upper) {
                sb.append(Character.toUpperCase(c));
                upper = false;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String stateTypeField(String blockPath) {
        StringBuilder sb = new StringBuilder(blockPath.length());
        for (int i = 0; i < blockPath.length(); i++) {
            char c = blockPath.charAt(i);
            sb.append(Character.isLetterOrDigit(c) ? Character.toUpperCase(c) : '_');
        }
        return sb.toString();
    }

    static final class ShapeBits {
        final long[] words;
        final int bitCount;
        private final int hash;

        private ShapeBits(long[] words, int bitCount) {
            this.words = words;
            this.bitCount = bitCount;
            this.hash = Arrays.hashCode(words);
        }

        static ShapeBits from(VoxelShape shape) {
            if (shape == null || shape.isEmpty()) return null;
            long[] words = new long[WORDS];
            int count = 0;
            try {
                for (AABB raw : shape.toAabbs()) {
                    if (!Double.isFinite(raw.minX) || !Double.isFinite(raw.minY) || !Double.isFinite(raw.minZ)
                            || !Double.isFinite(raw.maxX) || !Double.isFinite(raw.maxY) || !Double.isFinite(raw.maxZ)) {
                        return null;
                    }
                    // Clip into the supported proxy extent. Several modded
                    // blocks overhang slightly (for example a pot tray at
                    // y=-1/16); clipping still yields the closest vanilla shape
                    // instead of rejecting the entire state to a full cube.
                    double minX = Math.max(0.0, raw.minX);
                    double minY = Math.max(0.0, raw.minY);
                    double minZ = Math.max(0.0, raw.minZ);
                    double maxX = Math.min(1.0, raw.maxX);
                    double maxY = Math.min(MAX_Y, raw.maxY);
                    double maxZ = Math.min(1.0, raw.maxZ);
                    if (maxX - minX <= 1e-9 || maxY - minY <= 1e-9 || maxZ - minZ <= 1e-9) {
                        continue;
                    }

                    int x0 = Math.max(0, Math.min(NX - 1, (int) Math.floor(minX * NX)));
                    int x1 = Math.max(0, Math.min(NX - 1, (int) Math.ceil(maxX * NX) - 1));
                    int y0 = Math.max(0, Math.min(NY - 1, (int) Math.floor(minY * 16.0)));
                    int y1 = Math.max(0, Math.min(NY - 1, (int) Math.ceil(maxY * 16.0) - 1));
                    int z0 = Math.max(0, Math.min(NZ - 1, (int) Math.floor(minZ * NZ)));
                    int z1 = Math.max(0, Math.min(NZ - 1, (int) Math.ceil(maxZ * NZ) - 1));

                    boolean marked = false;
                    for (int y = y0; y <= y1; y++) {
                        double cy = (y + 0.5) / 16.0;
                        double cellMinY = y / 16.0;
                        double cellMaxY = (y + 1) / 16.0;
                        double overlapY = Math.min(maxY, cellMaxY) - Math.max(minY, cellMinY);
                        for (int z = z0; z <= z1; z++) {
                            double cz = (z + 0.5) / NZ;
                            double cellMinZ = z / (double) NZ;
                            double cellMaxZ = (z + 1) / (double) NZ;
                            double overlapZ = Math.min(maxZ, cellMaxZ) - Math.max(minZ, cellMinZ);
                            for (int x = x0; x <= x1; x++) {
                                double cx = (x + 0.5) / NX;
                                double cellMinX = x / (double) NX;
                                double cellMaxX = (x + 1) / (double) NX;
                                double overlapX = Math.min(maxX, cellMaxX) - Math.max(minX, cellMinX);
                                double volumeFraction = (overlapX / (1.0 / NX))
                                        * (overlapY / (1.0 / 16.0))
                                        * (overlapZ / (1.0 / NZ));
                                boolean centerInside = cx >= minX - EPS && cx <= maxX + EPS
                                        && cy >= minY - EPS && cy <= maxY + EPS
                                        && cz >= minZ - EPS && cz <= maxZ + EPS;
                                if (centerInside || volumeFraction >= 0.5 - EPS) {
                                    int bit = (y * NZ + z) * NX + x;
                                    words[bit >>> 6] |= 1L << (bit & 63);
                                    marked = true;
                                }
                            }
                        }
                    }
                    if (!marked) {
                        // Extremely thin sub-cell boxes may not reach half of a
                        // cell's volume; keep every grid cell the box touches so
                        // thin plates/skillets still map to carpet/snow/pressure
                        // plate style proxies instead of falling back to a cube.
                        for (int y = y0; y <= y1; y++) {
                            for (int z = z0; z <= z1; z++) {
                                for (int x = x0; x <= x1; x++) {
                                    int bit = (y * NZ + z) * NX + x;
                                    words[bit >>> 6] |= 1L << (bit & 63);
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                return null;
            }
            for (long word : words) count += Long.bitCount(word);
            return new ShapeBits(words, count);
        }

        static int intersection(ShapeBits a, ShapeBits b) {
            int total = 0;
            for (int i = 0; i < WORDS; i++) {
                total += Long.bitCount(a.words[i] & b.words[i]);
            }
            return total;
        }

        @Override
        public boolean equals(Object object) {
            if (this == object) return true;
            if (!(object instanceof ShapeBits other)) return false;
            return Arrays.equals(words, other.words);
        }

        @Override
        public int hashCode() {
            return hash;
        }
    }

    private static final class ProbeBlockGetter implements BlockGetter {
        boolean dynamic;

        @Override
        public BlockEntity getBlockEntity(BlockPos pos) {
            dynamic = true;
            return null;
        }

        @Override
        public BlockState getBlockState(BlockPos pos) {
            dynamic = true;
            return Blocks.AIR.defaultBlockState();
        }

        @Override
        public FluidState getFluidState(BlockPos pos) {
            dynamic = true;
            return Blocks.AIR.defaultBlockState().getFluidState();
        }

        @Override
        public int getHeight() {
            return 384;
        }

        @Override
        public int getMinY() {
            return -64;
        }
    }
}
