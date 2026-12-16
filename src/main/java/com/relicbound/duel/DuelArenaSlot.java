package com.relicbound.duel;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One of the eight isolated sky arena instances managed by {@link DuelArenaPool}.
 *
 * <p>The slot owns the paste origin plus all per-round delta state needed to
 * roll a duel back without re-pasting an entire 60k-block structure:</p>
 *
 * <ul>
 *   <li>{@link #preexistingBlocks} — world blocks that existed before the first
 *       paste, restored when the slot is released.</li>
 *   <li>{@link #baselineBlocks} — non-air arena blocks captured immediately
 *       after the paste/build. Used to revert liquids, fire, cobble or any other
 *       dynamic change inside the combat volume.</li>
 *   <li>{@link #placedBlocks} — blocks placed by players/buckets this round.</li>
 *   <li>{@link #brokenOriginals} — arena blocks broken this round.</li>
 *   <li>{@link #spawnedEntities} — crystals, arrows, pearls, TNT, items, …</li>
 * </ul>
 */
public class DuelArenaSlot {

    public int slotIndex;
    public BlockPos origin;
    /** Level the slot was pasted into; set by {@link DuelArenaPool}. */
    public ServerLevel level;
    /** The spec currently pasted into this slot. */
    public DuelArenaSpec spec;
    /**
     * Signature of the pasted arena. Reusing the same slot for the same arena
     * id/size skips the expensive paste and only runs the delta reset.
     */
    public String pastedStructureSignature;
    /** Non-null only while a match owns this slot. */
    public String activeMatchId;

    public final Map<BlockPos, BlockState> preexistingBlocks = new LinkedHashMap<>();
    /** Block-entity NBT that belonged to pre-existing world blocks. */
    public final Map<BlockPos, CompoundTag> preexistingBlockEntities = new LinkedHashMap<>();
    /** Original non-air arena blocks, captured after the initial paste. */
    public final Map<BlockPos, BlockState> baselineBlocks = new LinkedHashMap<>();
    /** Block-entity NBT of the baseline arena blocks. */
    public final Map<BlockPos, CompoundTag> baselineBlockEntities = new LinkedHashMap<>();
    public final Set<BlockPos> placedBlocks = new LinkedHashSet<>();
    public final Map<BlockPos, BlockState> brokenOriginals = new LinkedHashMap<>();
    public final Set<UUID> spawnedEntities = new LinkedHashSet<>();

    public DuelArenaSlot() {
    }

    public DuelArenaSlot(int slotIndex, BlockPos origin, DuelArenaSpec spec) {
        this.slotIndex = slotIndex;
        this.origin = origin == null ? BlockPos.ZERO : origin.immutable();
        this.spec = spec;
    }

    public boolean isIdle() {
        return activeMatchId == null;
    }

    public ServerLevel level() {
        return level;
    }

    public String arenaId() {
        return spec == null ? null : spec.id;
    }

    public int sizeX() {
        return spec == null ? 0 : spec.sizeX;
    }

    public int sizeY() {
        return spec == null ? 0 : spec.sizeY;
    }

    public int sizeZ() {
        return spec == null ? 0 : spec.sizeZ;
    }

    // ------------------------------------------------------------------
    // Geometry
    // ------------------------------------------------------------------

    public int minX() {
        return origin.getX();
    }

    public int minY() {
        return origin.getY();
    }

    public int minZ() {
        return origin.getZ();
    }

    public int maxX() {
        return origin.getX() + sizeX() - 1;
    }

    public int maxY() {
        return origin.getY() + sizeY() - 1;
    }

    public int maxZ() {
        return origin.getZ() + sizeZ() - 1;
    }

    /** Inner playable X min (one block in from the shell). */
    public int combatMinX() {
        return sizeX() <= 2 ? minX() : minX() + 1;
    }

    public int combatMaxX() {
        return sizeX() <= 2 ? maxX() : maxX() - 1;
    }

    public int combatMinZ() {
        return sizeZ() <= 2 ? minZ() : minZ() + 1;
    }

    public int combatMaxZ() {
        return sizeZ() <= 2 ? maxZ() : maxZ() - 1;
    }

    public int combatMinY() {
        return minY();
    }

    public int combatMaxY() {
        return maxY();
    }

    public BlockPos worldSpawn1() {
        return spec == null || spec.spawn1Rel == null ? origin : origin.offset(spec.spawn1Rel);
    }

    public BlockPos worldSpawn2() {
        return spec == null || spec.spawn2Rel == null ? origin : origin.offset(spec.spawn2Rel);
    }

    public BlockPos worldSpectator() {
        return spec == null || spec.spectatorRel == null
                ? origin.above(10)
                : origin.offset(spec.spectatorRel);
    }

    /** Feet-at-bottom-centre spawn point used by match teleports. */
    public Vec3 spawnA() {
        BlockPos pos = worldSpawn1();
        return new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    public Vec3 spawnB() {
        BlockPos pos = worldSpawn2();
        return new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    public Vec3 spectatorSpawn() {
        BlockPos pos = worldSpectator();
        return new Vec3(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
    }

    /**
     * Absolute kill-plane Y for sumo arenas, or one block below the origin when
     * the spec does not define one.
     */
    public int worldSumoKillY() {
        if (spec == null || spec.sumoKillRelY < 0) return origin.getY() - 1;
        return origin.getY() + spec.sumoKillRelY;
    }

    public float spawn1Yaw() {
        return spec == null ? 0.0f : spec.spawn1Yaw;
    }

    public float spawn2Yaw() {
        return spec == null ? 0.0f : spec.spawn2Yaw;
    }

    /** Full paste volume, including the outer shell. */
    public AABB fullAABB() {
        return new AABB(minX(), minY(), minZ(),
                minX() + sizeX(), minY() + sizeY(), minZ() + sizeZ());
    }

    /** Inner playable volume, matching the clamp/containment helpers. */
    public AABB combatAABB() {
        return new AABB(combatMinX(), combatMinY(), combatMinZ(),
                combatMaxX() + 1.0, combatMaxY() + 1.0, combatMaxZ() + 1.0);
    }

    /** Public bounds alias used by match/clamp code. */
    public AABB bounds() {
        return combatAABB();
    }

    /** True when the block is inside the full paste box. */
    public boolean containsBlock(BlockPos pos) {
        if (pos == null || spec == null) return false;
        return pos.getX() >= minX() && pos.getX() <= maxX()
                && pos.getY() >= minY() && pos.getY() <= maxY()
                && pos.getZ() >= minZ() && pos.getZ() <= maxZ();
    }

    /** True when a position is inside the inner playable volume. */
    public boolean containsCombatPosition(Vec3 pos) {
        if (pos == null || spec == null) return false;
        return pos.x() >= combatMinX() && pos.x() < combatMaxX() + 1.0
                && pos.y() >= combatMinY() && pos.y() < combatMaxY() + 1.0
                && pos.z() >= combatMinZ() && pos.z() < combatMaxZ() + 1.0;
    }

    public boolean containsCombatBlock(BlockPos pos) {
        return pos != null && containsCombatPosition(Vec3.atCenterOf(pos));
    }

    /**
     * Clamps a position into the arena interior with a small margin so players,
     * spectators, pearls and crystals can never escape the computed bounds.
     */
    public Vec3 clampToBounds(Vec3 pos) {
        if (pos == null || spec == null) return pos;
        double margin = 0.35;
        double x = clamp(pos.x(), combatMinX() + margin, combatMaxX() + 1.0 - margin);
        double z = clamp(pos.z(), combatMinZ() + margin, combatMaxZ() + 1.0 - margin);
        double y = clamp(pos.y(), combatMinY() + 0.01, combatMaxY() + 0.85);
        return new Vec3(x, y, z);
    }

    private static double clamp(double value, double min, double max) {
        if (max < min) return min;
        return Math.max(min, Math.min(max, value));
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    /** Signature used to decide whether the pasted geometry can be reused. */
    public static String signatureOf(DuelArenaSpec spec) {
        if (spec == null) return "";
        if (spec.worldBound) {
            return "world:" + spec.id + ":" + spec.dimension + ":" + spec.sizeX
                    + "x" + spec.sizeY + "x" + spec.sizeZ;
        }
        return spec.id + ":" + spec.structure + ":" + spec.sizeX
                + "x" + spec.sizeY + "x" + spec.sizeZ;
    }

    public boolean isPastedFor(DuelArenaSpec other) {
        return other != null
                && pastedStructureSignature != null
                && pastedStructureSignature.equals(signatureOf(other));
    }

    /** Marks this slot as freshly pasted for the supplied spec. */
    public void markPasted(DuelArenaSpec pastedSpec) {
        this.spec = pastedSpec;
        this.pastedStructureSignature = signatureOf(pastedSpec);
        clearRoundState();
    }

    /** Clears per-round delta state, keeping the match id and pasted geometry. */
    public void clearRoundState() {
        placedBlocks.clear();
        brokenOriginals.clear();
        spawnedEntities.clear();
    }

    /** Full teardown, used when releasing the slot back to the pool. */
    public void clearAll() {
        activeMatchId = null;
        clearRoundState();
        preexistingBlocks.clear();
        preexistingBlockEntities.clear();
        baselineBlocks.clear();
        baselineBlockEntities.clear();
        pastedStructureSignature = null;
        level = null;
    }

    public void recordPlaced(BlockPos pos) {
        if (pos != null) placedBlocks.add(pos.immutable());
    }

    public void recordBroken(BlockPos pos, BlockState original) {
        if (pos == null || original == null) return;
        BlockPos key = pos.immutable();
        brokenOriginals.putIfAbsent(key, original);
    }

    public void recordSpawned(UUID entityId) {
        if (entityId != null) spawnedEntities.add(entityId);
    }

    @Override
    public String toString() {
        return "DuelArenaSlot{" + slotIndex + " @" + origin
                + ", arena=" + (spec == null ? "none" : spec.id)
                + ", match=" + activeMatchId + "}";
    }
}
