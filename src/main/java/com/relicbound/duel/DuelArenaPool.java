package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.GrimExemption;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Manages the eight isolated sky-arena slots, custom arena definitions and the
 * crash marker that makes pasted arenas recoverable after a hard shutdown.
 *
 * <p>The layout math is deliberately MC-free so it can be unit tested without
 * bootstrapping a server:</p>
 *
 * <pre>
 *   x = baseArenaX + 1024 + slot * 256
 *   z = baseArenaZ + 1024
 *   y = clamp(80, 220, worldMaxY - sizeY - 6)
 * </pre>
 *
 * <p>Pastes use the same flags as the tournament arenas (client sync + known
 * shape + skip on-place hooks = {@code 530}) so liquids and plants never
 * cascade while an arena is being placed.</p>
 */
public class DuelArenaPool {

    private static final Logger LOGGER = LoggerFactory.getLogger(DuelArenaPool.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final int MAX_SLOTS = 8;
    /** Custom void dimension used by preloaded parkour maps. */
    public static final ResourceKey<Level> PARKOUR_DIMENSION = ResourceKey.create(
            Registries.DIMENSION, Identifier.fromNamespaceAndPath("relicbound", "parkour"));
    public static final int SLOT_OFFSET_X = 1024;
    public static final int SLOT_OFFSET_Z = 1024;
    public static final int SLOT_STRIDE_X = 256;

    /** Client sync + known shape (2 | 16). */
    public static final int CLEAR_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    /** Client sync + skip on-place hooks (2 | 512), used for player-placed deltas. */
    public static final int REMOVE_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_SKIP_ON_PLACE;
    /** Client sync + known shape + skip on-place hooks (2 | 16 | 512 = 530). */
    public static final int PLACE_FLAGS = Block.UPDATE_CLIENTS
            | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;

    private static final String CONFIG_FILE = "duel_arenas.json";
    private static final String MARKER_FILE = "relicbound_duel_arenas_marker.json";

    private final int baseArenaX;
    private final int baseArenaZ;
    private final Map<String, DuelArenaSpec> arenas = new LinkedHashMap<>();
    private final DuelArenaSlot[] slots = new DuelArenaSlot[MAX_SLOTS];

    public DuelArenaPool() {
        this(0, 0);
    }

    public DuelArenaPool(int baseArenaX, int baseArenaZ) {
        this.baseArenaX = baseArenaX;
        this.baseArenaZ = baseArenaZ;
        resetBuiltIns();
    }

    // ------------------------------------------------------------------
    // Layout math (unit-testable)
    // ------------------------------------------------------------------

    /**
     * Computes the paste origin for one sky slot. The Y value keeps even the
     * 43-tall ice arena comfortably below the world ceiling, while the 256-block
     * X stride leaves at least 171 blocks between the widest (85-wide) maps.
     */
    public static BlockPos computeSlotOrigin(int baseArenaX, int baseArenaZ, int slotIndex,
                                             int sizeY, int worldMaxY) {
        int x = baseArenaX + SLOT_OFFSET_X + slotIndex * SLOT_STRIDE_X;
        int z = baseArenaZ + SLOT_OFFSET_Z;
        int safeY = Math.max(80, Math.min(220, worldMaxY - sizeY - 6));
        return new BlockPos(x, safeY, z);
    }

    // ------------------------------------------------------------------
    // Arena registry / CRUD
    // ------------------------------------------------------------------

    private static Path configPath() {
        return FabricLoader.getInstance().getConfigDir()
                .resolve("relicbound").resolve(CONFIG_FILE);
    }

    private void resetBuiltIns() {
        arenas.clear();
        for (DuelArenaSpec spec : DuelArenaSpec.builtInList()) {
            arenas.put(spec.id, spec);
        }
    }

    /** Loads custom arenas and enabled/building toggles from disk. */
    public void loadArenas() {
        resetBuiltIns();
        Path file = configPath();
        if (!Files.exists(file)) return;
        try {
            ArenaFile parsed = GSON.fromJson(Files.readString(file), ArenaFile.class);
            if (parsed == null) return;
            if (parsed.custom != null) {
                for (DuelArenaSpec spec : parsed.custom) {
                    if (spec == null || spec.id == null || spec.id.isBlank()) continue;
                    if (DuelArenaSpec.isBuiltInId(spec.id)) continue;
                    spec.id = spec.id.trim().toLowerCase(Locale.ROOT);
                    spec.worldBound = true;
                    if (spec.worldPos1 != null && spec.worldPos2 != null) {
                        spec.recomputeWorldBoundGeometry();
                    }
                    arenas.put(spec.id, spec);
                }
            }
            if (parsed.settings != null) {
                for (Map.Entry<String, ArenaSettings> entry : parsed.settings.entrySet()) {
                    DuelArenaSpec spec = arenas.get(entry.getKey());
                    if (spec == null || entry.getValue() == null) continue;
                    spec.enabled = entry.getValue().enabled;
                    spec.allowBuilding = entry.getValue().allowBuilding;
                }
            }
        } catch (Exception e) {
            LOGGER.warn("[Duels] Failed to read arena config {}", file, e);
        }
    }

    /** Server lifecycle alias used by {@code DuelManager}. */
    public void load(MinecraftServer server) {
        loadArenas();
    }

    /** Writes custom arenas + built-in toggles atomically. */
    public boolean saveArenas() {
        ArenaFile out = new ArenaFile();
        for (DuelArenaSpec spec : arenas.values()) {
            if (DuelArenaSpec.isBuiltInId(spec.id)) {
                DuelArenaSpec def = DuelArenaSpec.builtIn(spec.id);
                if (def != null && (def.enabled != spec.enabled
                        || def.allowBuilding != spec.allowBuilding)) {
                    out.settings.put(spec.id, new ArenaSettings(spec.enabled, spec.allowBuilding));
                }
            } else {
                out.custom.add(spec.copy());
            }
        }
        Path file = configPath();
        if (out.custom.isEmpty() && out.settings.isEmpty()) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                LOGGER.warn("[Duels] Failed to delete arena config {}", file, e);
                return false;
            }
            return true;
        }
        return JsonSaveQueue.writeNowChecked(file, GSON.toJson(out));
    }

    public List<DuelArenaSpec> allArenas() {
        List<DuelArenaSpec> out = new ArrayList<>(arenas.size());
        for (DuelArenaSpec spec : arenas.values()) out.add(spec.copy());
        return out;
    }

    public DuelArenaSpec getArena(String id) {
        DuelArenaSpec spec = rawArena(id);
        return spec == null ? null : spec.copy();
    }

    private DuelArenaSpec rawArena(String id) {
        if (id == null) return null;
        return arenas.get(id.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Arenas usable by a kit. Null kits mean "any arena". The kit contract is
     * intentionally limited to {@code isArenaAllowed(String)} so W1's DuelKit
     * can evolve independently.
     */
    public List<DuelArenaSpec> arenasForKit(DuelKit kit) {
        List<DuelArenaSpec> out = new ArrayList<>();
        for (DuelArenaSpec spec : arenas.values()) {
            if (!isReady(spec)) continue;
            if (kit == null || kit.isArenaAllowed(spec.id)) out.add(spec.copy());
        }
        return out;
    }

    /** Enabled, and for world-bound arenas both spawn points must be set. */
    public static boolean isReady(DuelArenaSpec spec) {
        if (spec == null || !spec.enabled) return false;
        return !spec.worldBound || (spec.worldPos1 != null && spec.worldPos2 != null);
    }

    /** Creates a world-bound arena that /duels set can populate. */
    public DuelArenaSpec createCustomArena(String id, String displayName) {
        String clean = sanitizeId(id);
        if (clean.isEmpty() || arenas.containsKey(clean)) return null;
        DuelArenaSpec spec = new DuelArenaSpec(clean,
                displayName == null || displayName.isBlank() ? clean : displayName,
                "minecraft:barrier", null, 64, 64, 64);
        spec.worldBound = true;
        spec.enabled = true;
        spec.allowBuilding = false;
        spec.dimension = Level.OVERWORLD.identifier().toString();
        arenas.put(clean, spec);
        saveArenas();
        return spec.copy();
    }

    /**
     * Records spawn 1 or 2 for a world-bound arena and recomputes its volume.
     */
    public boolean setArenaPos(String id, int index, BlockPos pos, float yaw) {
        return setArenaPos(id, index, null, pos, yaw);
    }

    public boolean setArenaPos(String id, int index, String dimension, BlockPos pos, float yaw) {
        DuelArenaSpec spec = rawArena(id);
        if (spec == null || !spec.worldBound || pos == null) return false;
        if (index == 1) {
            spec.worldPos1 = pos.immutable();
            spec.worldYaw1 = yaw;
        } else if (index == 2) {
            spec.worldPos2 = pos.immutable();
            spec.worldYaw2 = yaw;
        } else {
            return false;
        }
        if (dimension != null && !dimension.isBlank()) spec.dimension = dimension;
        if (spec.worldPos1 != null && spec.worldPos2 != null) {
            spec.recomputeWorldBoundGeometry();
        }
        saveArenas();
        return true;
    }

    public boolean deleteCustomArena(String id) {
        String clean = sanitizeId(id);
        if (clean.isEmpty() || DuelArenaSpec.isBuiltInId(clean)) return false;
        if (arenas.remove(clean) == null) return false;
        saveArenas();
        return true;
    }

    public boolean toggleArena(String id, boolean enabled) {
        DuelArenaSpec spec = rawArena(id);
        if (spec == null) return false;
        spec.enabled = enabled;
        saveArenas();
        return true;
    }

    public boolean setArenaBuilding(String id, boolean allowBuilding) {
        DuelArenaSpec spec = rawArena(id);
        if (spec == null) return false;
        spec.allowBuilding = allowBuilding;
        saveArenas();
        return true;
    }

    private static String sanitizeId(String id) {
        if (id == null) return "";
        return id.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
    }

    // ------------------------------------------------------------------
    // Slot allocation
    // ------------------------------------------------------------------

    public DuelArenaSlot slot(int index) {
        return index < 0 || index >= MAX_SLOTS ? null : slots[index];
    }

    public List<DuelArenaSlot> activeSlots() {
        List<DuelArenaSlot> out = new ArrayList<>();
        for (DuelArenaSlot slot : slots) {
            if (slot != null) out.add(slot);
        }
        return out;
    }

    public DuelArenaSlot activeSlotForMatch(String matchId) {
        if (matchId == null) return null;
        for (DuelArenaSlot slot : slots) {
            if (slot != null && matchId.equals(slot.activeMatchId)) return slot;
        }
        return null;
    }

    public DuelArenaSlot findSlotContaining(BlockPos pos) {
        if (pos == null) return null;
        for (DuelArenaSlot slot : slots) {
            if (slot != null && slot.containsBlock(pos)) return slot;
        }
        return null;
    }

    /**
     * Allocates an idle slot. Reusing a slot that already has the same arena
     * pasted skips the full paste and only performs the fast delta reset.
     */
    public DuelArenaSlot allocateSlot(ServerLevel level, DuelArenaSpec spec, String matchId) {
        if (level == null || !isReady(spec)) return null;

        // A world-bound arena has one physical location, so never run two
        // matches in it at the same time.
        if (spec.worldBound) {
            for (DuelArenaSlot active : slots) {
                if (active != null && !active.isIdle() && active.isPastedFor(spec)) return null;
            }
        }

        // Prefer an idle slot with the exact same pasted geometry.
        for (DuelArenaSlot slot : slots) {
            if (slot != null && slot.isIdle() && slot.isPastedFor(spec)) {
                slot.spec = spec.copy();
                slot.level = level;
                resetRoundChanges(level, slot);
                slot.activeMatchId = matchId;
                return slot;
            }
        }

        int index = -1;
        for (int i = 0; i < MAX_SLOTS; i++) {
            if (slots[i] == null) {
                index = i;
                break;
            }
        }
        if (index < 0) return null;

        DuelArenaSpec live = spec.copy();
        BlockPos origin;
        if (live.worldBound) {
            origin = live.worldBoundMin();
        } else {
            origin = computeSlotOrigin(baseArenaX, baseArenaZ, index, live.sizeY, level.getMaxY());
        }

        DuelArenaSlot slot = new DuelArenaSlot(index, origin, live);
        slot.level = level;
        if (live.worldBound) {
            slot.pastedStructureSignature = DuelArenaSlot.signatureOf(live);
            captureBaseline(level, slot,
                    new BlockPos(slot.combatMinX(), slot.combatMinY(), slot.combatMinZ()),
                    new BlockPos(slot.combatMaxX(), slot.combatMaxY(), slot.combatMaxZ()));
        } else {
            // Put the slot in the array before pasting so the crash marker can
            // include its pre-existing blocks before clearVolume() destroys them.
            slots[index] = slot;
            if (!pasteArena(level, slot)) {
                slots[index] = null;
                saveMarker(level);
                LOGGER.warn("[Duels] Could not paste arena {} into slot {}", live.id, index);
                return null;
            }
        }
        slot.activeMatchId = matchId;
        slots[index] = slot;
        saveMarker(level);
        return slot;
    }

    public DuelArenaSlot allocateSlot(ServerLevel level, DuelArenaSpec spec) {
        return allocateSlot(level, spec, null);
    }

    /**
     * Queue-friendly overload: picks a random enabled arena allowed by the kit
     * (or the named arena) and allocates it in the overworld.
     */
    public DuelArenaSlot allocateSlot(MinecraftServer server, String arenaId, DuelKit kit) {
        if (server == null) return null;
        DuelArenaSpec spec;
        if (arenaId == null || arenaId.isBlank()) {
            List<DuelArenaSpec> options = arenasForKit(kit);
            if (options.isEmpty()) {
                options = new ArrayList<>();
                for (DuelArenaSpec candidate : arenas.values()) {
                    if (isReady(candidate)
                            && (kit == null || kit.isArenaAllowed(candidate.id))) {
                        options.add(candidate.copy());
                    }
                }
            }
            if (options.isEmpty()) return null;
            spec = options.get(server.overworld().getRandom().nextInt(options.size()));
        } else {
            spec = getArena(arenaId);
            if (spec != null && kit != null && !kit.isArenaAllowed(spec.id)) return null;
        }
        if (!isReady(spec)) return null;

        ServerLevel level = spec.worldBound
                ? resolveLevel(server, spec.dimension)
                : server.overworld();
        return allocateSlot(level, spec, (String) null);
    }

    public void releaseSlot(ServerLevel level, int slotIndex) {
        releaseSlot(level, slot(slotIndex));
    }

    /** Lifecycle alias used by match code that only has the server handle. */
    public void releaseSlot(MinecraftServer server, DuelArenaSlot slot) {
        if (slot == null) return;
        ServerLevel level = slot.level;
        if (level == null && server != null) {
            level = slot.spec != null && slot.spec.worldBound
                    ? resolveLevel(server, slot.spec.dimension)
                    : server.overworld();
        }
        releaseSlot(level, slot);
    }

    public void releaseSlot(MinecraftServer server, int slotIndex) {
        releaseSlot(server, slot(slotIndex));
    }

    /** Tears down a slot and restores any pre-existing world blocks. */
    public void releaseSlot(ServerLevel level, DuelArenaSlot slot) {
        if (slot == null) return;
        if (level != null) {
            AABB slotBox = slot.fullAABB();
            evacuateBystanders(level, slotBox);
            if (slot.spec != null && slot.spec.worldBound) {
                // World-bound arenas are never cleared; just undo every round
                // delta back to the captured baseline exactly.
                resetRoundChanges(level, slot);
            } else {
                sweepEntities(level, slot, slotBox);
                if (slot.spec != null) {
                    preloadChunks(level, slot.origin, slot.origin.offset(
                            slot.sizeX() - 1, slot.sizeY() - 1, slot.sizeZ() - 1));
                    clearVolume(level, slot.origin, slot.sizeX(), slot.sizeY(), slot.sizeZ());
                    restorePreexisting(level, slot);
                }
            }
        }
        if (slot.slotIndex >= 0 && slot.slotIndex < MAX_SLOTS && slots[slot.slotIndex] == slot) {
            slots[slot.slotIndex] = null;
        }
        slot.clearAll();
        if (level != null) saveMarker(level);
    }

    /**
     * Fast per-round rollback: sweep entities, remove player-placed blocks,
     * restore broken originals and revert any dynamic liquid/fire/cobble changes
     * back to the captured arena baseline. Runs for sky and world-bound arenas.
     */
    public static void resetRoundChanges(ServerLevel level, DuelArenaSlot slot) {
        if (level == null || slot == null || slot.spec == null) return;

        sweepEntities(level, slot, slot.fullAABB());

        for (BlockPos pos : slot.placedBlocks) {
            level.setBlock(pos, Blocks.AIR.defaultBlockState(), REMOVE_FLAGS);
        }

        // Restore the arena to its exact baseline state for both sky slots and
        // world-bound arenas. The loop only touches changed cells, so a clean
        // round costs almost nothing.
        BlockPos min = new BlockPos(slot.combatMinX(), slot.combatMinY(), slot.combatMinZ());
        BlockPos max = new BlockPos(slot.combatMaxX(), slot.combatMaxY(), slot.combatMaxZ());
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            BlockState expected = slot.baselineBlocks.get(pos);
            BlockState current = level.getBlockState(pos);
            if (expected == null || expected.isAir()) {
                if (!current.isAir()) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
                }
            } else if (!current.equals(expected)) {
                level.setBlock(pos, expected, CLEAR_FLAGS);
                restoreBlockEntity(level, pos, expected, slot.baselineBlockEntities.get(pos));
            }
        }
        // Broken originals are restored last so a block that was broken and
        // replaced during the round always wins over the baseline air cell.
        for (Map.Entry<BlockPos, BlockState> entry : slot.brokenOriginals.entrySet()) {
            BlockPos pos = entry.getKey();
            level.setBlock(pos, entry.getValue(), CLEAR_FLAGS);
            restoreBlockEntity(level, pos, entry.getValue(), slot.baselineBlockEntities.get(pos));
        }

        slot.clearRoundState();
    }

    /**
     * Moves players out of a volume that is about to be pasted or cleared.
     * Duel slots are sky structures, so any player inside is a bystander (or a
     * leftover participant being torn down); suffocating or dropping them on
     * cleanup is never acceptable.
     */
    static void evacuateBystanders(ServerLevel level, AABB box) {
        if (level == null || box == null) return;
        // Exact arena volume: never move neighbours outside a world-bound arena.
        AABB exact = box;
        for (ServerPlayer player : new ArrayList<>(level.getPlayers(
                candidate -> candidate != null && exact.contains(candidate.position())))) {
            EvacSpot spot = findEvacuationSpot(level, exact, player.blockPosition());
            ServerLevel dest = spot.level() != null ? spot.level() : level;
            GrimExemption.grant(player);
            dest.getChunkAt(spot.pos());
            player.teleportTo(dest, spot.pos().getX() + 0.5, spot.pos().getY() + 0.5,
                    spot.pos().getZ() + 0.5, Set.of(), player.getYRot(), player.getXRot(), false);
            player.setDeltaMovement(0.0, 0.0, 0.0);
            player.resetFallDistance();
            player.sendSystemMessage(Component.literal(
                            "[Relicbound] Moved you clear of a temporary arena structure.")
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    private record EvacSpot(ServerLevel level, BlockPos pos) {}

    /**
     * Sky-exposed, dry ground only. Never scans down through caves: uses the
     * motion-blocking heightmap, rejects columns without open sky, and falls
     * back to the Overworld spawn in a void dimension.
     */
    private static EvacSpot findEvacuationSpot(ServerLevel level, AABB padded, BlockPos around) {
        MinecraftServer server = level.getServer();
        if (server == null) return new EvacSpot(level, around.above());
        if (level.dimension().equals(PARKOUR_DIMENSION)) return overworldSpawnSpot(server);
        double distMinX = Math.abs(around.getX() - padded.minX);
        double distMaxX = Math.abs(around.getX() - padded.maxX);
        double distMinZ = Math.abs(around.getZ() - padded.minZ);
        double distMaxZ = Math.abs(around.getZ() - padded.maxZ);
        int x = around.getX();
        int z = around.getZ();
        if (distMinX <= distMaxX && distMinX <= distMinZ && distMinX <= distMaxZ) {
            x = (int) Math.floor(padded.minX) - 4;
        } else if (distMaxX <= distMinZ && distMaxX <= distMaxZ) {
            x = (int) Math.ceil(padded.maxX) + 4;
        } else if (distMinZ <= distMaxZ) {
            z = (int) Math.floor(padded.minZ) - 4;
        } else {
            z = (int) Math.ceil(padded.maxZ) + 4;
        }
        BlockPos ground = topSolidGround(level, x, z);
        if (ground != null) return new EvacSpot(level, ground.above());
        return overworldSpawnSpot(server);
    }

    private static BlockPos topSolidGround(ServerLevel level, int x, int z) {
        level.getChunkAt(new BlockPos(x, level.getMinY() + 1, z));
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        if (top <= level.getMinY() + 1 || top >= level.getMaxY()) return null;
        BlockPos ground = new BlockPos(x, top - 1, z);
        return isSafeGround(level, ground) ? ground : null;
    }

    private static EvacSpot overworldSpawnSpot(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        BlockPos spawn = overworld.getRespawnData().pos();
        BlockPos ground = topSolidGround(overworld, spawn.getX(), spawn.getZ());
        if (ground != null) return new EvacSpot(overworld, ground.above());
        return new EvacSpot(overworld, spawn.above(2));
    }

    private static boolean isSafeGround(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && state.blocksMotion()
                && state.getFluidState().isEmpty()
                && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(pos.above(2)).isAir()
                && level.canSeeSky(pos.above());
    }

    private static void sweepEntities(ServerLevel level, DuelArenaSlot slot, AABB box) {
        if (level == null || slot == null) return;
        if (box != null) {
            // Remove every non-player entity inside the exact volume: items,
            // projectiles, TNT, crystals, boats, minecarts, armor stands, mobs,
            // falling blocks and any custom/modded entities.
            List<Entity> victims = level.getEntities((Entity) null, box,
                    entity -> entity != null && !(entity instanceof Player));
            for (Entity entity : victims) {
                entity.discard();
            }
        }
        // Also clean up any entity explicitly recorded as spawned by the match,
        // even if it drifted outside the box before cleanup.
        if (!slot.spawnedEntities.isEmpty()) {
            List<Entity> tracked = new ArrayList<>();
            for (Entity entity : level.getAllEntities()) {
                if (entity != null && slot.spawnedEntities.contains(entity.getUUID())) {
                    tracked.add(entity);
                }
            }
            for (Entity entity : tracked) {
                if (!(entity instanceof Player)) entity.discard();
            }
        }
        slot.spawnedEntities.clear();
    }

    // ------------------------------------------------------------------
    // Pasting / procedural construction
    // ------------------------------------------------------------------

    private boolean pasteArena(ServerLevel level, DuelArenaSlot slot) {
        DuelArenaSpec spec = slot.spec;
        BlockPos min = slot.origin;
        BlockPos max = min.offset(spec.sizeX - 1, spec.sizeY - 1, spec.sizeZ - 1);
        preloadChunks(level, min, max);
        evacuateBystanders(level, new AABB(min.getX(), min.getY(), min.getZ(),
                max.getX() + 1, max.getY() + 1, max.getZ() + 1));

        slot.preexistingBlocks.clear();
        slot.preexistingBlockEntities.clear();
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            BlockState old = level.getBlockState(pos);
            if (!old.isAir()) {
                BlockPos immutable = pos.immutable();
                slot.preexistingBlocks.put(immutable, old);
            }
            BlockEntity be = level.getBlockEntity(pos);
            if (be != null) {
                slot.preexistingBlockEntities.put(pos.immutable(),
                        be.saveWithFullMetadata(level.registryAccess()).copy());
            }
        }

        // Persist the crash marker before the destructive clear: if the server
        // dies mid-paste, boot cleanup can still restore the pre-existing world.
        slot.pastedStructureSignature = DuelArenaSlot.signatureOf(spec);
        saveMarker(level);
        clearVolume(level, min, spec.sizeX, spec.sizeY, spec.sizeZ);

        boolean built;
        if (spec.isProcedural()) {
            if (DuelArenaSpec.FLAT_PRACTICE.equals(spec.id)) {
                buildFlatPractice(level, min, spec);
                built = true;
            } else if (DuelArenaSpec.SUMO_RING.equals(spec.id)) {
                buildSumoRing(level, min, spec);
                built = true;
            } else {
                built = false;
            }
        } else {
            built = placeStructure(level, spec, min);
        }

        if (!built) {
            clearVolume(level, min, spec.sizeX, spec.sizeY, spec.sizeZ);
            restorePreexisting(level, slot);
            slot.pastedStructureSignature = null;
            return false;
        }

        captureBaseline(level, slot, min, max);
        slot.pastedStructureSignature = DuelArenaSlot.signatureOf(spec);
        return true;
    }

    private static void captureBaseline(ServerLevel level, DuelArenaSlot slot,
                                        BlockPos min, BlockPos max) {
        slot.baselineBlocks.clear();
        slot.baselineBlockEntities.clear();
        for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
            BlockState state = level.getBlockState(pos);
            if (!state.isAir()) {
                BlockPos immutable = pos.immutable();
                slot.baselineBlocks.put(immutable, state);
                BlockEntity be = level.getBlockEntity(pos);
                if (be != null) {
                    slot.baselineBlockEntities.put(immutable,
                            be.saveWithFullMetadata(level.registryAccess()).copy());
                }
            }
        }
    }

    private static void restoreBlockEntity(ServerLevel level, BlockPos pos, BlockState state,
                                           CompoundTag tag) {
        if (level == null || pos == null || state == null || tag == null) return;
        try {
            BlockEntity be = BlockEntity.loadStatic(pos, state, tag.copy(), level.registryAccess());
            if (be != null) level.setBlockEntity(be);
        } catch (Exception e) {
            LOGGER.warn("[Duels] Could not restore block entity at {}", pos, e);
        }
    }

    private static boolean placeStructure(ServerLevel level, DuelArenaSpec spec, BlockPos min) {
        Identifier id = Identifier.tryParse(spec.structureId());
        if (id == null) return false;
        Optional<StructureTemplate> found = level.getServer().getStructureManager().get(id);
        if (found.isEmpty()) {
            LOGGER.warn("[Duels] Missing structure {}", id);
            return false;
        }
        StructureTemplate template = found.get();
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false)
                .setKnownShape(true);
        return template.placeInWorld(level, min, min, settings, level.getRandom(), PLACE_FLAGS);
    }

    /** 41x22x41 clean quartz/deepslate duel box. */
    private static void buildFlatPractice(ServerLevel level, BlockPos origin, DuelArenaSpec spec) {
        int sx = spec.sizeX;
        int sy = spec.sizeY;
        int sz = spec.sizeZ;
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                set(level, origin, x, 0, z, Blocks.DEEPSLATE.defaultBlockState());
                set(level, origin, x, 1, z, Blocks.DEEPSLATE.defaultBlockState());
                set(level, origin, x, 2, z, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
                set(level, origin, x, 3, z, Blocks.SMOOTH_QUARTZ.defaultBlockState());
            }
        }
        // Invisible containment shell. A barrier ceiling keeps elytra/pearls in.
        int wallTop = Math.min(sy - 2, 17);
        for (int y = 4; y <= wallTop; y++) {
            for (int x = 0; x < sx; x++) {
                set(level, origin, x, y, 0, Blocks.BARRIER.defaultBlockState());
                set(level, origin, x, y, sz - 1, Blocks.BARRIER.defaultBlockState());
            }
            for (int z = 0; z < sz; z++) {
                set(level, origin, 0, y, z, Blocks.BARRIER.defaultBlockState());
                set(level, origin, sx - 1, y, z, Blocks.BARRIER.defaultBlockState());
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                set(level, origin, x, wallTop + 1, z, Blocks.BARRIER.defaultBlockState());
            }
        }
        // Subtle quarter-cover pillars near the corners.
        for (int px : new int[]{8, sx - 9}) {
            for (int pz : new int[]{8, sz - 9}) {
                for (int y = 4; y <= 6; y++) {
                    set(level, origin, px, y, pz, Blocks.POLISHED_DEEPSLATE.defaultBlockState());
                }
            }
        }
        // Flush lighting so the arena stays readable without clutter.
        int[][] lamps = {{4, 4}, {sx - 5, 4}, {4, sz - 5}, {sx - 5, sz - 5},
                {sx / 2, 4}, {sx / 2, sz - 5}, {4, sz / 2}, {sx - 5, sz / 2}};
        for (int[] lamp : lamps) {
            set(level, origin, lamp[0], 3, lamp[1], Blocks.SEA_LANTERN.defaultBlockState());
        }
    }

    /** 29x18x29 sumo ring with a shallow prismarine kill pool. */
    private static void buildSumoRing(ServerLevel level, BlockPos origin, DuelArenaSpec spec) {
        int sx = spec.sizeX;
        int sy = spec.sizeY;
        int sz = spec.sizeZ;
        int cx = sx / 2;
        int cz = sz / 2;
        int radius = 7;
        int ringTop = 8;

        // Solid barrier floor keeps the pool from leaking into the void.
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                set(level, origin, x, 0, z, Blocks.BARRIER.defaultBlockState());
            }
        }

        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                double dx = x - cx;
                double dz = z - cz;
                boolean onRing = dx * dx + dz * dz <= radius * radius;
                if (onRing) {
                    for (int y = 2; y < ringTop; y++) {
                        set(level, origin, x, y, z, Blocks.SANDSTONE.defaultBlockState());
                    }
                    set(level, origin, x, ringTop, z, Blocks.SMOOTH_QUARTZ.defaultBlockState());
                } else {
                    set(level, origin, x, 1, z, Blocks.PRISMARINE.defaultBlockState());
                    set(level, origin, x, 2, z, Blocks.WATER.defaultBlockState());
                }
            }
        }
        // Invisible containment box above the pool / ring.
        int wallTop = Math.min(sy - 2, 17);
        for (int y = 2; y <= wallTop; y++) {
            for (int x = 0; x < sx; x++) {
                set(level, origin, x, y, 0, Blocks.BARRIER.defaultBlockState());
                set(level, origin, x, y, sz - 1, Blocks.BARRIER.defaultBlockState());
            }
            for (int z = 0; z < sz; z++) {
                set(level, origin, 0, y, z, Blocks.BARRIER.defaultBlockState());
                set(level, origin, sx - 1, y, z, Blocks.BARRIER.defaultBlockState());
            }
        }
        for (int x = 0; x < sx; x++) {
            for (int z = 0; z < sz; z++) {
                set(level, origin, x, wallTop + 1, z, Blocks.BARRIER.defaultBlockState());
            }
        }
        // Ring centre marker.
        set(level, origin, cx, ringTop, cz, Blocks.CHISELED_QUARTZ_BLOCK.defaultBlockState());
    }

    private static void set(ServerLevel level, BlockPos origin, int x, int y, int z, BlockState state) {
        level.setBlock(origin.offset(x, y, z), state, PLACE_FLAGS);
    }

    private static void clearVolume(ServerLevel level, BlockPos origin, int sx, int sy, int sz) {
        // Top-down so gravity blocks and attached blocks never pop as items.
        for (int y = sy - 1; y >= 0; y--) {
            for (int x = 0; x < sx; x++) {
                for (int z = 0; z < sz; z++) {
                    BlockPos pos = origin.offset(x, y, z);
                    if (!level.getBlockState(pos).isAir()) {
                        level.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
                    }
                }
            }
        }
    }

    private static void restorePreexisting(ServerLevel level, DuelArenaSlot slot) {
        List<Map.Entry<BlockPos, BlockState>> entries = new ArrayList<>(slot.preexistingBlocks.entrySet());
        entries.sort(Comparator.comparingInt((Map.Entry<BlockPos, BlockState> e) -> e.getKey().getY()).reversed());
        for (Map.Entry<BlockPos, BlockState> entry : entries) {
            BlockPos pos = entry.getKey();
            level.setBlock(pos, entry.getValue(), CLEAR_FLAGS);
        }
        for (Map.Entry<BlockPos, BlockState> entry : entries) {
            BlockPos pos = entry.getKey();
            restoreBlockEntity(level, pos, entry.getValue(), slot.preexistingBlockEntities.get(pos));
        }
    }

    private static void preloadChunks(ServerLevel level, BlockPos min, BlockPos max) {
        int minCX = min.getX() >> 4;
        int maxCX = max.getX() >> 4;
        int minCZ = min.getZ() >> 4;
        int maxCZ = max.getZ() >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                level.getChunk(cx, cz);
            }
        }
    }

    // ------------------------------------------------------------------
    // Block protection
    // ------------------------------------------------------------------

    /**
     * Guard for W2's block event handlers. Positions outside every duel slot
     * are rejected; inside a slot only the owning match's fighter may edit a
     * building-enabled arena's inner playable volume.
     */
    public boolean isBlockModificationAllowed(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return false;
        DuelMatch match = RelicboundMod.DUELS == null
                ? null : RelicboundMod.DUELS.matchOf(player.getUUID());
        return isBlockModificationAllowed(player, pos, match);
    }

    public boolean isBlockModificationAllowed(ServerPlayer player, BlockPos pos, DuelMatch match) {
        if (player == null || pos == null || match == null) return false;
        DuelArenaSlot slot = findSlotContaining(pos);
        if (slot == null) return false;
        if (slot.activeMatchId == null || !slot.activeMatchId.equals(match.matchId())) return false;
        if (!match.contains(player.getUUID())) return false;
        if (slot.spec == null || !slot.spec.allowBuilding) return false;
        return slot.containsCombatBlock(pos);
    }

    // ------------------------------------------------------------------
    // Crash marker
    // ------------------------------------------------------------------

    private static Path markerPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(MARKER_FILE);
    }

    private void saveMarker(ServerLevel level) {
        if (level == null) return;
        MinecraftServer server = level.getServer();
        if (server == null) return;
        ArenaMarker marker = new ArenaMarker();
        for (DuelArenaSlot slot : slots) {
            if (slot == null || slot.spec == null || slot.pastedStructureSignature == null) continue;
            if (slot.spec.worldBound) continue;
            SlotMarker entry = new SlotMarker();
            entry.slotIndex = slot.slotIndex;
            entry.originX = slot.origin.getX();
            entry.originY = slot.origin.getY();
            entry.originZ = slot.origin.getZ();
            entry.sizeX = slot.sizeX();
            entry.sizeY = slot.sizeY();
            entry.sizeZ = slot.sizeZ();
            entry.arenaId = slot.spec.id;
            entry.dimension = level.dimension().identifier().toString();

            Map<String, Integer> paletteIndex = new LinkedHashMap<>();
            for (Map.Entry<BlockPos, BlockState> pre : slot.preexistingBlocks.entrySet()) {
                BlockState state = pre.getValue();
                if (state == null || state.isAir()) continue;
                String encoded = NbtUtils.writeBlockState(state).toString();
                Integer idx = paletteIndex.get(encoded);
                if (idx == null) {
                    idx = entry.palette.size();
                    entry.palette.add(encoded);
                    paletteIndex.put(encoded, idx);
                }
                BlockPos pos = pre.getKey();
                entry.preexisting.add(new int[]{pos.getX(), pos.getY(), pos.getZ(), idx});
            }
            for (Map.Entry<BlockPos, CompoundTag> beEntry : slot.preexistingBlockEntities.entrySet()) {
                CompoundTag tag = beEntry.getValue();
                if (beEntry.getKey() == null || tag == null) continue;
                BlockEntityEntry encodedBe = new BlockEntityEntry();
                encodedBe.x = beEntry.getKey().getX();
                encodedBe.y = beEntry.getKey().getY();
                encodedBe.z = beEntry.getKey().getZ();
                encodedBe.tag = tag.toString();
                entry.blockEntities.add(encodedBe);
            }
            marker.slots.add(entry);
        }

        Path file = markerPath(server);
        if (marker.slots.isEmpty()) {
            try {
                Files.deleteIfExists(file);
            } catch (IOException e) {
                LOGGER.warn("[Duels] Failed to delete arena marker {}", file, e);
            }
            return;
        }
        if (!JsonSaveQueue.writeNowChecked(file, GSON.toJson(marker))) {
            LOGGER.warn("[Duels] Failed to write arena cleanup marker");
        }
    }

    /**
     * Restores every pre-existing block recorded by a previous process and
     * removes any arena blocks left in the sky slots. Safe to call on boot
     * before the pool is used.
     */
    public static int cleanupCrashMarkers(MinecraftServer server) {
        if (server == null) return 0;
        Path file = markerPath(server);
        if (!Files.exists(file)) return 0;
        int cleaned = 0;
        try {
            ArenaMarker marker = GSON.fromJson(Files.readString(file), ArenaMarker.class);
            if (marker != null && marker.slots != null) {
                for (SlotMarker entry : marker.slots) {
                    if (entry == null) continue;
                    ServerLevel level = resolveLevel(server, entry.dimension);
                    BlockPos min = new BlockPos(entry.originX, entry.originY, entry.originZ);
                    BlockPos max = min.offset(entry.sizeX - 1, entry.sizeY - 1, entry.sizeZ - 1);
                    preloadChunks(level, min, max);
                    evacuateBystanders(level, new AABB(min.getX(), min.getY(), min.getZ(),
                            max.getX() + 1, max.getY() + 1, max.getZ() + 1));
                    clearVolume(level, min, entry.sizeX, entry.sizeY, entry.sizeZ);

                    List<BlockState> palette = new ArrayList<>();
                    for (String encoded : entry.palette) {
                        BlockState state = Blocks.AIR.defaultBlockState();
                        try {
                            CompoundTag tag = TagParser.parseCompoundFully(encoded);
                            state = NbtUtils.readBlockState(
                                    level.registryAccess().lookupOrThrow(Registries.BLOCK), tag);
                        } catch (Exception e) {
                            LOGGER.warn("[Duels] Could not decode pre-existing arena state", e);
                        }
                        palette.add(state);
                    }
                    List<int[]> rows = new ArrayList<>();
                    for (int[] row : entry.preexisting) {
                        if (row != null && row.length >= 4) rows.add(row);
                    }
                    rows.sort(Comparator.comparingInt((int[] row) -> row[1]).reversed());
                    for (int[] row : rows) {
                        if (row[3] < 0 || row[3] >= palette.size()) continue;
                        BlockState state = palette.get(row[3]);
                        if (state == null || state.isAir()) continue;
                        level.setBlock(new BlockPos(row[0], row[1], row[2]), state, CLEAR_FLAGS);
                    }
                    if (entry.blockEntities != null) {
                        for (BlockEntityEntry beEntry : entry.blockEntities) {
                            if (beEntry == null || beEntry.tag == null || beEntry.tag.isBlank()) continue;
                            BlockPos bePos = new BlockPos(beEntry.x, beEntry.y, beEntry.z);
                            try {
                                CompoundTag beTag = TagParser.parseCompoundFully(beEntry.tag);
                                BlockState beState = level.getBlockState(bePos);
                                BlockEntity be = BlockEntity.loadStatic(bePos, beState, beTag,
                                        level.registryAccess());
                                if (be != null) level.setBlockEntity(be);
                            } catch (Exception e) {
                                LOGGER.warn("[Duels] Could not restore pre-existing block entity at {}",
                                        bePos, e);
                            }
                        }
                    }
                    cleaned++;
                }
            }
            Files.deleteIfExists(file);
            if (cleaned > 0) {
                LOGGER.warn("[Duels] Cleaned up {} leftover sky arena slot(s)", cleaned);
            }
        } catch (Exception e) {
            LOGGER.warn("[Duels] Failed to clean up crashed duel arena marker", e);
        }
        return cleaned;
    }

    private static ServerLevel resolveLevel(MinecraftServer server, String dimension) {
        if (dimension != null) {
            Identifier id = Identifier.tryParse(dimension);
            if (id != null) {
                ServerLevel level = server.getLevel(
                        ResourceKey.create(Registries.DIMENSION, id));
                if (level != null) return level;
            }
        }
        return server.overworld();
    }

    /** Tears down every allocated slot on a clean shutdown. */
    public void shutdownAll(MinecraftServer server) {
        ServerLevel fallback = server == null ? null : server.overworld();
        for (int i = 0; i < MAX_SLOTS; i++) {
            DuelArenaSlot slot = slots[i];
            if (slot != null) {
                ServerLevel level = slot.level != null ? slot.level : fallback;
                releaseSlot(level, slot);
            }
        }
        if (server != null) {
            try {
                Files.deleteIfExists(markerPath(server));
            } catch (IOException e) {
                LOGGER.warn("[Duels] Failed to delete arena marker on shutdown", e);
            }
        }
    }

    // ------------------------------------------------------------------
    // Persistence records
    // ------------------------------------------------------------------

    private static class ArenaFile {
        int version = 1;
        List<DuelArenaSpec> custom = new ArrayList<>();
        Map<String, ArenaSettings> settings = new LinkedHashMap<>();
    }

    private static class ArenaSettings {
        boolean enabled = true;
        boolean allowBuilding;

        ArenaSettings() {
        }

        ArenaSettings(boolean enabled, boolean allowBuilding) {
            this.enabled = enabled;
            this.allowBuilding = allowBuilding;
        }
    }

    private static class ArenaMarker {
        int version = 1;
        List<SlotMarker> slots = new ArrayList<>();
    }

    private static class SlotMarker {
        int slotIndex;
        int originX;
        int originY;
        int originZ;
        int sizeX;
        int sizeY;
        int sizeZ;
        String arenaId;
        String dimension;
        List<String> palette = new ArrayList<>();
        List<int[]> preexisting = new ArrayList<>();
        List<BlockEntityEntry> blockEntities = new ArrayList<>();
    }

    private static class BlockEntityEntry {
        int x;
        int y;
        int z;
        String tag;
    }

}
