package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.TrapDoorBlock;
import net.minecraft.world.level.block.WallBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * High-operator test course for shape-aware modded block proxies.
 */
public final class ModdedBlockTestCourse {
    private static final int FLAG_CLIENT_ONLY = 2;
    private static final Map<UUID, Snapshot> SNAPSHOTS = new ConcurrentHashMap<>();

    private record Snapshot(ResourceKey<Level> dimension, Map<BlockPos, BlockState> previous) {
    }

    public record BuildResult(int placed, List<String> categories, List<String> missing,
                              String error) {
        static BuildResult refused(String error) {
            return new BuildResult(0, List.of(), List.of(), error);
        }
    }

    private record Selection(String category, Identifier id, BlockState state) {
    }

    private record AuditSample(String kind, double mismatch, Identifier id, String proxy) {
    }

    private ModdedBlockTestCourse() {
    }

    public static BuildResult build(ServerLevel level, ServerPlayer player) {
        if (SNAPSHOTS.containsKey(player.getUUID()) && !restoreLast(player)) {
            return BuildResult.refused("Could not restore your previous test lane; choose a clear area or restart the server to auto-restore it.");
        }
        BlockPos base = player.blockPosition().relative(player.getDirection(), 4);
        Direction forward = player.getDirection();
        Direction right = forward.getClockWise();
        BlockPos conflict = findBlockEntity(level, base, forward, right);
        if (conflict != null) {
            return BuildResult.refused("Refusing to overwrite a block entity at "
                    + conflict.toShortString() + "; choose a clear area first.");
        }

        Map<String, Selection> selected = selectBlocks();
        Map<BlockPos, BlockState> previous = new LinkedHashMap<>();

        for (int f = 1; f <= 9; f++) {
            for (int r = -5; r <= 5; r++) {
                place(level, previous, pos(base, forward, right, f, r, -1),
                        Blocks.STONE.defaultBlockState());
                for (int up = 0; up <= 5; up++) {
                    place(level, previous, pos(base, forward, right, f, r, up),
                            Blocks.AIR.defaultBlockState());
                }
            }
        }

        List<String> categories = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        int placedBlocks = 0;

        Selection slab = selected.get("slab");
        if (slab != null) {
            categories.add("slab: " + slab.id);
            BlockState s = slab.state;
            put(level, previous, pos(base, forward, right, 2, -4, 0), s);
            put(level, previous, pos(base, forward, right, 2, -2, 0), prop(s, "type", "top"));
            put(level, previous, pos(base, forward, right, 2, 0, 0), prop(s, "type", "double"));
            placedBlocks += 3;
        } else missing.add("slab");

        Selection stairs = selected.get("stairs");
        if (stairs != null) {
            categories.add("stairs: " + stairs.id);
            BlockState s = stairs.state;
            String[] facings = {"north", "east", "south", "west", "north", "north", "north", "north", "north"};
            String[] halves = {"bottom", "bottom", "bottom", "bottom", "top", "bottom", "bottom", "bottom", "bottom"};
            String[] shapes = {"straight", "straight", "straight", "straight", "straight", "inner_left", "outer_left", "inner_right", "outer_right"};
            for (int i = 0; i < facings.length; i++) {
                BlockState v = prop(prop(prop(s, "facing", facings[i]), "half", halves[i]), "shape", shapes[i]);
                put(level, previous, pos(base, forward, right, 3, -5 + i, 0), v);
                placedBlocks++;
            }
        } else missing.add("stairs");

        Selection wall = selected.get("wall");
        if (wall != null) {
            categories.add("wall: " + wall.id);
            BlockState s = wall.state;
            put(level, previous, pos(base, forward, right, 4, -4, 0), s);
            put(level, previous, pos(base, forward, right, 4, -2, 0),
                    prop(prop(s, "north", "low"), "south", "low"));
            put(level, previous, pos(base, forward, right, 4, 0, 0),
                    prop(prop(prop(s, "north", "low"), "east", "tall"), "south", "none"));
            put(level, previous, pos(base, forward, right, 4, 2, 0),
                    prop(prop(prop(prop(s, "north", "tall"), "east", "tall"), "south", "tall"), "west", "tall"));
            placedBlocks += 4;
        } else missing.add("wall");

        Selection fence = selected.get("fence");
        if (fence != null) {
            categories.add("fence: " + fence.id);
            BlockState s = fence.state;
            put(level, previous, pos(base, forward, right, 5, -5, 0), s);
            put(level, previous, pos(base, forward, right, 5, -3, 0),
                    prop(prop(s, "north", "true"), "south", "true"));
            put(level, previous, pos(base, forward, right, 5, -1, 0),
                    prop(prop(prop(prop(s, "north", "true"), "east", "true"), "south", "true"), "west", "true"));
            placedBlocks += 3;
        } else missing.add("fence");

        Selection gate = selected.get("fence_gate");
        if (gate != null) {
            categories.add("fence_gate: " + gate.id);
            BlockState s = gate.state;
            put(level, previous, pos(base, forward, right, 5, 1, 0),
                    prop(prop(prop(s, "facing", "north"), "open", "false"), "in_wall", "false"));
            put(level, previous, pos(base, forward, right, 5, 2, 0),
                    prop(prop(prop(s, "facing", "east"), "open", "true"), "in_wall", "false"));
            placedBlocks += 2;
        } else missing.add("fence_gate");

        Selection pane = selected.get("pane");
        if (pane != null) {
            categories.add("pane/bars: " + pane.id);
            BlockState s = pane.state;
            put(level, previous, pos(base, forward, right, 5, 4, 0),
                    prop(prop(prop(prop(s, "north", "true"), "east", "true"), "south", "true"), "west", "true"));
            placedBlocks++;
        } else missing.add("pane");

        Selection trapdoor = selected.get("trapdoor");
        if (trapdoor != null) {
            categories.add("trapdoor: " + trapdoor.id);
            BlockState s = trapdoor.state;
            put(level, previous, pos(base, forward, right, 6, -4, 0),
                    prop(prop(prop(s, "facing", "north"), "half", "bottom"), "open", "false"));
            put(level, previous, pos(base, forward, right, 6, -2, 0),
                    prop(prop(prop(s, "facing", "north"), "half", "bottom"), "open", "true"));
            put(level, previous, pos(base, forward, right, 6, 0, 0),
                    prop(prop(prop(s, "facing", "east"), "half", "top"), "open", "false"));
            placedBlocks += 3;
        } else missing.add("trapdoor");

        Selection door = selected.get("door");
        if (door != null) {
            categories.add("door: " + door.id);
            BlockState s = door.state;
            BlockState lower = prop(prop(prop(prop(s, "facing", "north"), "half", "lower"), "hinge", "left"), "open", "false");
            BlockState upper = prop(prop(prop(prop(s, "facing", "north"), "half", "upper"), "hinge", "left"), "open", "false");
            put(level, previous, pos(base, forward, right, 6, 4, 0), lower);
            put(level, previous, pos(base, forward, right, 6, 4, 1), upper);
            BlockState lowerOpen = prop(prop(prop(prop(s, "facing", "east"), "half", "lower"), "hinge", "right"), "open", "true");
            BlockState upperOpen = prop(prop(prop(prop(s, "facing", "east"), "half", "upper"), "hinge", "right"), "open", "true");
            put(level, previous, pos(base, forward, right, 6, 5, 0), lowerOpen);
            put(level, previous, pos(base, forward, right, 6, 5, 1), upperOpen);
            placedBlocks += 4;
        } else missing.add("door");

        int customIndex = 0;
        for (String category : List.of("custom1", "custom2", "custom3", "custom4")) {
            Selection custom = selected.get(category);
            if (custom == null) continue;
            categories.add("custom: " + custom.id);
            int row = 7 + customIndex / 5;
            int col = -4 + (customIndex % 5) * 2;
            put(level, previous, pos(base, forward, right, row, col, 0), custom.state);
            customIndex++;
            placedBlocks++;
        }

        SNAPSHOTS.put(player.getUUID(), new Snapshot(level.dimension(), previous));
        return new BuildResult(placedBlocks, categories, missing, null);
    }

    public static boolean undo(ServerPlayer player) {
        return restoreLast(player);
    }

    /** Restores every active test lane; used on server shutdown before world save. */
    public static void restoreAll(MinecraftServer server) {
        if (server == null) {
            SNAPSHOTS.clear();
            return;
        }
        for (UUID uuid : new ArrayList<>(SNAPSHOTS.keySet())) {
            Snapshot snapshot = SNAPSHOTS.get(uuid);
            if (snapshot == null) continue;
            ServerLevel level = server.getLevel(snapshot.dimension);
            if (level != null) {
                for (Map.Entry<BlockPos, BlockState> entry : snapshot.previous.entrySet()) {
                    level.setBlock(entry.getKey(), entry.getValue(), FLAG_CLIENT_ONLY);
                }
            }
            SNAPSHOTS.remove(uuid, snapshot);
        }
    }

    private static boolean restoreLast(ServerPlayer player) {
        if (player == null) return false;
        UUID uuid = player.getUUID();
        Snapshot snapshot = SNAPSHOTS.get(uuid);
        if (snapshot == null) return false;
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        ServerLevel level = server.getLevel(snapshot.dimension);
        if (level == null) return false;
        for (Map.Entry<BlockPos, BlockState> entry : snapshot.previous.entrySet()) {
            level.setBlock(entry.getKey(), entry.getValue(), FLAG_CLIENT_ONLY);
        }
        SNAPSHOTS.remove(uuid, snapshot);
        return true;
    }

    private static BlockPos findBlockEntity(ServerLevel level, BlockPos base,
                                            Direction forward, Direction right) {
        for (int f = 1; f <= 9; f++) {
            for (int r = -5; r <= 5; r++) {
                for (int up = -1; up <= 5; up++) {
                    BlockPos pos = pos(base, forward, right, f, r, up);
                    if (!level.isLoaded(pos)) continue;
                    if (level.getBlockEntity(pos) != null) return pos;
                }
            }
        }
        return null;
    }

    public static List<String> report() {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, AuditSample> uncovered = new LinkedHashMap<>();
        int total = 0;
        int blocks = 0;
        int exactCollision = 0;
        int emptyStates = 0;
        int dynamicStates = 0;
        boolean overrideActive = GrimModdedBlockProxy.isExactCollisionOverrideActive();
        List<Identifier> ids = new ArrayList<>();
        for (Identifier id : BuiltInRegistries.BLOCK.keySet()) {
            if (!"minecraft".equals(id.getNamespace())) ids.add(id);
        }
        ids.sort(Comparator.comparing(Identifier::toString));

        for (Identifier id : ids) {
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            if (block == null) continue;
            boolean anyModded = false;
            for (BlockState state : block.getStateDefinition().getPossibleStates()) {
                GrimModdedBlockProxy.ProxyAudit audit = GrimModdedBlockProxy.auditBlockState(state);
                if (!audit.moddedProxy()) continue;
                anyModded = true;
                total++;
                counts.merge(audit.kind(), 1, Integer::sum);
                if ("EMPTY".equals(audit.kind())) {
                    emptyStates++;
                    continue;
                }
                if ("DYNAMIC".equals(audit.kind())) dynamicStates++;
                if (GrimModdedBlockProxy.hasExactCollisionBox(state)) {
                    exactCollision++;
                    continue;
                }
                if (overrideActive && !"DYNAMIC".equals(audit.kind())) {
                    // Static shape without exact boxes indicates warmup failed.
                    continue;
                }
                String proxy = audit.proxyDisplay() == null ? "<none>" : audit.proxyDisplay();
                AuditSample sample = new AuditSample(audit.kind(), audit.mismatch(), id, proxy);
                String key = audit.kind() + "|" + proxy;
                AuditSample existing = uncovered.get(key);
                if (existing == null || sample.mismatch() > existing.mismatch()
                        || (sample.mismatch() == existing.mismatch()
                        && sample.id.toString().compareTo(existing.id.toString()) < 0)) {
                    uncovered.put(key, sample);
                }
            }
            if (anyModded) blocks++;
        }
        List<AuditSample> worst = new ArrayList<>(uncovered.values());
        worst.sort(Comparator.comparingDouble(AuditSample::mismatch).reversed()
                .thenComparing(sample -> sample.id.toString()));

        List<String> lines = new ArrayList<>();
        lines.add("[BlockTest] Modded blocks: " + blocks + " states: " + total
                + " | exactCollision=" + exactCollision
                + " empty=" + emptyStates
                + " dynamic=" + dynamicStates
                + " uncovered=" + (total - exactCollision - emptyStates)
                + " | proxyExact=" + counts.getOrDefault("EXACT", 0)
                + " proxyApprox=" + (counts.getOrDefault("NEAREST", 0)
                + counts.getOrDefault("FALLBACK_FULL", 0)));
        if (!overrideActive) {
            lines.add("[BlockTest] WARNING: GrimAC exact-collision override is NOT active; movement uses approximate proxy shapes.");
        } else if (total - exactCollision - emptyStates <= dynamicStates) {
            lines.add("[BlockTest] Exact collision boxes cover every non-empty static modded block state; only dynamic states use the proxy fallback.");
        } else {
            lines.add("[BlockTest] WARNING: " + (total - exactCollision - emptyStates - dynamicStates)
                    + " non-empty states have neither exact boxes nor a dynamic fallback record.");
        }
        int shown = 0;
        for (AuditSample sample : worst) {
            if (shown++ >= 8) break;
            lines.add("[BlockTest] uncovered " + sample.kind + " mismatch="
                    + String.format(Locale.ROOT, "%.2f", sample.mismatch)
                    + " " + sample.id + " -> " + sample.proxy);
        }
        if (worst.isEmpty()) {
            lines.add("[BlockTest] No uncovered non-empty modded block states.");
        }
        return lines;
    }

    private static Map<String, Selection> selectBlocks() {
        List<Selection> candidates = new ArrayList<>();
        List<Identifier> ids = new ArrayList<>();
        for (Identifier id : BuiltInRegistries.BLOCK.keySet()) {
            if (!"minecraft".equals(id.getNamespace())) ids.add(id);
        }
        ids.sort(Comparator.comparing(Identifier::toString));

        for (Identifier id : ids) {
            Block block = BuiltInRegistries.BLOCK.getValue(id);
            if (block == null) continue;
            BlockState state = block.defaultBlockState();
            if (state.isAir()) continue;
            SelectionProbe probe = new SelectionProbe();
            VoxelShape shape = state.getCollisionShape(probe, BlockPos.ZERO);
            if (probe.dynamic || shape == null || shape.isEmpty()) continue;
            candidates.add(new Selection(categoryOf(block), id, state));
        }

        candidates.sort(Comparator
                .comparingInt((Selection s) -> namespacePriority(s.id))
                .thenComparing(s -> s.id.toString()));
        Map<String, Selection> selected = new LinkedHashMap<>();
        for (String category : List.of("stairs", "slab", "wall", "fence", "fence_gate", "pane", "trapdoor", "door")) {
            candidates.stream().filter(c -> category.equals(c.category)).findFirst()
                    .ifPresent(c -> selected.put(category, c));
        }

        Map<String, Boolean> seenShapes = new LinkedHashMap<>();
        int custom = 0;
        for (Selection candidate : candidates) {
            if (!"custom".equals(candidate.category)) continue;
            SelectionProbe probe = new SelectionProbe();
            VoxelShape shape = candidate.state.getCollisionShape(probe, BlockPos.ZERO);
            if (probe.dynamic || shape == null || shape.isEmpty() || isFullCube(shape)) continue;
            String proxyKey = GrimModdedBlockProxy.auditBlockState(candidate.state).proxyDisplay();
            if (proxyKey == null || seenShapes.putIfAbsent(proxyKey, Boolean.TRUE) != null) continue;
            selected.put("custom" + (++custom), candidate);
            if (custom >= 4) break;
        }
        return selected;
    }

    private static String categoryOf(Block block) {
        if (block instanceof StairBlock) return "stairs";
        if (block instanceof SlabBlock) return "slab";
        if (block instanceof WallBlock) return "wall";
        if (block instanceof FenceGateBlock) return "fence_gate";
        if (block instanceof FenceBlock) return "fence";
        if (block instanceof IronBarsBlock) return "pane";
        if (block instanceof TrapDoorBlock) return "trapdoor";
        if (block instanceof DoorBlock) return "door";
        return "custom";
    }

    private static int namespacePriority(Identifier id) {
        if ("betterend".equals(id.getNamespace())) return 0;
        if ("betternether".equals(id.getNamespace())) return 1;
        return 2;
    }

    private static boolean isFullCube(VoxelShape shape) {
        AABB bounds = shape.bounds();
        return bounds.minX <= 1e-4 && bounds.minY <= 1e-4 && bounds.minZ <= 1e-4
                && bounds.maxX >= 1.0 - 1e-4 && bounds.maxY >= 1.0 - 1e-4
                && bounds.maxZ >= 1.0 - 1e-4;
    }

    private static BlockPos pos(BlockPos base, Direction forward, Direction right,
                                int f, int r, int up) {
        return base.relative(forward, f).relative(right, r).above(up);
    }

    private static void put(ServerLevel level, Map<BlockPos, BlockState> previous,
                            BlockPos pos, BlockState state) {
        place(level, previous, pos, state);
    }

    private static void place(ServerLevel level, Map<BlockPos, BlockState> previous,
                              BlockPos pos, BlockState state) {
        previous.putIfAbsent(pos, level.getBlockState(pos));
        // Client-only updates avoid neighbor/block-update side effects outside
        // the snapshotted lane; states are written explicitly with their
        // intended properties so the shapes stay as placed.
        level.setBlock(pos, state, FLAG_CLIENT_ONLY);
    }

    private static final class SelectionProbe implements BlockGetter {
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

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static BlockState prop(BlockState state, String propertyName, String valueName) {
        Property property = null;
        for (Property<?> candidate : state.getProperties()) {
            if (candidate.getName().equals(propertyName)) {
                property = candidate;
                break;
            }
        }
        if (property == null) return state;
        var parsed = property.getValue(valueName);
        if (parsed.isEmpty()) return state;
        return state.setValue(property, (Comparable) parsed.get());
    }
}
