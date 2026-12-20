package com.relicbound.tournament;
import com.relicbound.RelicboundMod;
import com.relicbound.duel.DuelKit;
import com.relicbound.duel.DuelKitRegistry;
import com.relicbound.util.GrimExemption;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.event.EventManager;
import com.relicbound.relic.RelicType;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.DiscordEventWebhook;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.SessionLock;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructurePlaceSettings;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

public class TournamentManager {
    public enum Mode {
        PVP("PvP Arena"),
        PVP_BRACKET("PvP Bracket Tournament"),
        PARKOUR("Parkour Race"),
        BUILD("Building Challenge");

        public final String label;
        Mode(String label) { this.label = label; }
    }

    private enum Phase { IDLE, SIGNUP, RUNNING, VOTING }

    static class PlayerSnapshot {
        final List<ItemStack> items = new ArrayList<>();
        final List<MobEffectInstance> effects = new ArrayList<>();
        final int xpLevel;
        final float xpProgress;
        final float health;
        final int foodLevel;
        final float saturation;
        final int selectedSlot;
        final GameType gameType;
        final BlockPos returnPos;
        final ResourceKey<Level> dimension;
        final float yRot;
        final float xRot;
        final ItemStack carried;
        final BackpackSupport.WornSnapshot wornBackpack;

        PlayerSnapshot(ServerPlayer p) {
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                items.add(p.getInventory().getItem(i).copy());
            }
            for (MobEffectInstance effect : p.getActiveEffects()) {
                effects.add(new MobEffectInstance(effect));
            }
            // An item on the cursor is outside the inventory and would otherwise
            // be deleted by resetTransientState/clearContent.
            ItemStack cursor = p.containerMenu.getCarried();
            this.carried = cursor.isEmpty() ? ItemStack.EMPTY : cursor.copy();
            // The worn Traveler's Backpack is an attachment, not an inventory
            // slot. Flush any open-container edits, then snapshot its contents
            // so match gear cannot be smuggled into it and tournament-issued
            // items cannot be kept after restore.
            BackpackSupport.flushWorn(p);
            this.wornBackpack = BackpackSupport.snapshotWorn(p);
            this.xpLevel = p.experienceLevel;
            this.xpProgress = p.experienceProgress;
            this.health = p.getHealth();
            this.foodLevel = p.getFoodData().getFoodLevel();
            this.saturation = p.getFoodData().getSaturationLevel();
            this.selectedSlot = p.getInventory().getSelectedSlot();
            this.gameType = p.gameMode.getGameModeForPlayer();
            this.returnPos = p.blockPosition();
            this.dimension = p.level().dimension();
            this.yRot = p.getYRot();
            this.xRot = p.getXRot();
        }

        void restore(ServerPlayer p, MinecraftServer server) {
            // Drop any fire/freeze/fall/velocity and container state from the
            // match before teleporting back to the saved position.
            GrimExemption.grant(p);
            p.clearFire();
            p.setRemainingFireTicks(0);
            p.resetFallDistance();
            p.setDeltaMovement(Vec3.ZERO);
            p.setTicksFrozen(0);
            // Clear the cursor BEFORE closing: closeContainer drops the cursor
            // stack into the arena, which would leak match gear to the player.
            p.containerMenu.setCarried(ItemStack.EMPTY);
            p.closeContainer();
            p.getInventory().clearContent();
            for (int i = 0; i < items.size() && i < p.getInventory().getContainerSize(); i++) {
                p.getInventory().setItem(i, items.get(i).copy());
            }
            // Teleport home BEFORE restoring the cursor stack: an inventory
            // overflow must drop at the player's real location, never in the
            // arena that is about to be swept.
            ServerLevel dest = server.getLevel(dimension);
            if (dest == null) dest = server.overworld();
            p.teleportTo(dest, returnPos.getX() + 0.5, returnPos.getY() + 0.5, returnPos.getZ() + 0.5,
                    Set.of(), yRot, xRot, false);
            if (!carried.isEmpty()) {
                if (!p.getInventory().add(carried.copy())) p.drop(carried.copy(), false);
            }
            BackpackSupport.restoreWorn(p, wornBackpack);
            p.getInventory().setSelectedSlot(selectedSlot);
            p.removeAllEffects();
            for (MobEffectInstance effect : effects) {
                p.addEffect(new MobEffectInstance(effect));
            }
            p.setExperienceLevels(xpLevel);
            p.setExperiencePoints(0);
            p.experienceProgress = xpProgress;
            p.setHealth(Math.max(1f, health));
            p.getFoodData().setFoodLevel(foodLevel);
            p.getFoodData().setSaturation(saturation);
            p.setGameMode(gameType);
            // A tournament participant must not stay waystone-locked after
            // the match they were tagged in has already ended.
            if (RelicboundMod.EVENTS != null) {
                RelicboundMod.EVENTS.clearCombatTag(p.getUUID());
            }
        }
    }

    private static final String[] BUILD_THEMES = {
            "Cozy Tavern", "Watchtower", "Cursed Shrine", "Hidden Bunker",
            "Floating Island", "Pirate Dock", "Wizard Tower", "Ancient Ruin",
            "Frost Keep", "Jungle Temple", "Desert Bazaar", "Sky Bridge",
            "Haunted Manor", "Clockwork Workshop", "Mushroom Village"
    };

    private Phase phase = Phase.IDLE;
    private Mode mode = Mode.PVP;
    private boolean grand = false;
    private long phaseEndTick = 0;
    private ServerBossEvent bossBar = null;

    // isParticipant() can be called from the optional Waystones listener;
    // keep the membership set safe for cross-thread contains() checks.
    private final Set<UUID> participants = Collections.synchronizedSet(new LinkedHashSet<>());
    private final Set<UUID> matchParticipants = new LinkedHashSet<>();
    private final Set<UUID> alivePvp = new LinkedHashSet<>();
    private final Map<UUID, PlayerSnapshot> snapshots = new HashMap<>();
    private final TournamentVault vault = new TournamentVault();
    private final List<BlockPos> placedArenaBlocks = new ArrayList<>();
    private final Map<BlockPos, BlockState> arenaPreviousStates = new HashMap<>();
    private final Map<BlockPos, CompoundTag> arenaPreviousBlockEntities = new HashMap<>();

    // Structure-based PvP arena state
    private BlockPos arenaSpawn = null;
    private boolean arenaPrebuilt = false;
    private boolean parkourPrebuilt = false;
    private BlockPos parkourSpawnPoint = null;
    private BlockPos parkourFinishPoint = null;
    private final List<BlockPos> parkourCheckpointPositions = new ArrayList<>();
    private boolean buildPrebuilt = false;
    private final List<BlockPos> prebuiltBuildPlotCenters = new ArrayList<>();
    private final Map<UUID, Integer> buildPlotRadii = new HashMap<>();
    private final List<PlacedStructure> placedStructures = new ArrayList<>();
    private final Map<BlockPos, BlockState> structureArenaPreviousStates = new HashMap<>();
    private final Map<BlockPos, CompoundTag> structureArenaPreviousBlockEntities = new HashMap<>();

    private record PlacedStructure(BlockPos min, int sizeX, int sizeY, int sizeZ) {}

    /** A course checkpoint converted to a world position with its facing. */
    private record CheckpointInstance(BlockPos pos, float yaw, int fallBelowY) {}

    /**
     * The custom void dimension that hosts both preloaded parkour maps
     * ({@code data/relicbound/dimension/parkour.json}).
     */
    public static final ResourceKey<Level> PARKOUR_DIMENSION = ResourceKey.create(
            Registries.DIMENSION, Identifier.fromNamespaceAndPath("relicbound", "parkour"));

    /** A non-participant's exact pre-preview spot, restored on /relics stop. */
    private record PreviewReturn(ResourceKey<Level> dimension,
                                 double x, double y, double z, float yaw, float pitch) {}

    /**
     * Live solo preview/practice run started by {@code /relics parkour <course>}.
     * Tournament matches keep their own state; this is only for Phase.IDLE.
     */
    private static final class PreviewSession {
        final String courseName;
        final ResourceKey<Level> dimension;
        final long startTick;
        int checkpointIndex = -1;
        final Set<Integer> reached = new HashSet<>();

        PreviewSession(String courseName, ResourceKey<Level> dimension, long startTick) {
            this.courseName = courseName;
            this.dimension = dimension;
            this.startTick = startTick;
        }
    }

    /** A destination that may live in a different level than the source. */
    private record EvacSpot(ServerLevel level, BlockPos pos) {}

    private BlockPos parkourFinish = null;
    private BlockPos parkourCheckpoint = null;
    private final Map<UUID, BlockPos> parkourCheckpoints = new HashMap<>();
    private final Map<UUID, Set<BlockPos>> parkourReachedCheckpoints = new HashMap<>();
    private long parkourStartTick = 0L;

    // Course-aware parkour state. activeParkourCourse is non-null only for
    // courses.json maps; procedural/legacy maps leave it null and use the
    // parkourY fallback threshold.
    private ParkourCourse activeParkourCourse = null;
    private BlockPos parkourOrigin = null;
    private float parkourSpawnYaw = 0.0f;
    private float parkourSpawnPitch = 0.0f;
    private float arenaSpawnYaw = 0.0f;
    /** The level that actually holds the active parkour course (custom dim or overworld). */
    private ServerLevel activeParkourLevel = null;
    /** True when the active course is a preloaded .mca map and must never be wiped. */
    private boolean activeCoursePlacedInDimension = false;
    private final Map<UUID, PreviewReturn> previewReturns = new HashMap<>();
    private final Map<UUID, PreviewSession> previewSessions = new HashMap<>();
    private final List<CheckpointInstance> parkourCheckpointInstances = new ArrayList<>();
    /** Per-player sequential checkpoint progress; -1 means "at spawn". */
    private final Map<UUID, Integer> parkourCheckpointIndex = new HashMap<>();
    private final Map<UUID, Long> parkourResetCooldownTick = new HashMap<>();
    /** Tick at which each racer most recently reached their current checkpoint. */
    private final Map<UUID, Long> parkourCheckpointReachedTick = new HashMap<>();
    /** Best (smallest) distance seen to the next checkpoint or the finish. */
    private final Map<UUID, Double> parkourBestDistanceToNext = new HashMap<>();
    /** Racers who actually left the spawn pad (guards the timeout winner). */
    private final Set<UUID> parkourMovedPastStart = new HashSet<>();

    /** A deferred post-teleport resync so AreaMap/ChunkMap settles first. */
    private record PendingTeleportVerify(UUID playerId, ResourceKey<Level> dimension,
                                         double x, double y, double z,
                                         float yaw, float pitch, long dueTick) {}

    private final List<PendingTeleportVerify> pendingTeleportVerifies = new ArrayList<>();
    private boolean pendingArenaCleanup = false;
    private long pendingArenaCleanupTick = 0L;
    private ResourceKey<Level> pendingArenaCleanupDimension = null;

    /**
     * A previewer's real inventory, saved before the practice tools are issued.
     * Unlike a tournament participant a previewer keeps their gear; we only
     * borrow slots 0/8 and restore everything on exit/disconnect.
     */
    private static final class PreviewInventory {
        final List<ItemStack> items = new ArrayList<>();
        final int selectedSlot;
        final ItemStack carried;
        final BackpackSupport.WornSnapshot worn;
        final GameType gameType;

        PreviewInventory(ServerPlayer p) {
            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                items.add(p.getInventory().getItem(i).copy());
            }
            ItemStack cursor = p.containerMenu.getCarried();
            this.carried = cursor.isEmpty() ? ItemStack.EMPTY : cursor.copy();
            this.selectedSlot = p.getInventory().getSelectedSlot();
            this.gameType = p.gameMode.getGameModeForPlayer();
            BackpackSupport.flushWorn(p);
            this.worn = BackpackSupport.snapshotWorn(p);
        }

        void restore(ServerPlayer p) {
            p.containerMenu.setCarried(ItemStack.EMPTY);
            p.closeContainer();
            p.getInventory().clearContent();
            for (int i = 0; i < items.size() && i < p.getInventory().getContainerSize(); i++) {
                p.getInventory().setItem(i, items.get(i).copy());
            }
            if (!carried.isEmpty()) {
                if (!p.getInventory().add(carried.copy())) p.drop(carried.copy(), false);
            }
            BackpackSupport.restoreWorn(p, worn);
            p.getInventory().setSelectedSlot(selectedSlot);
            p.setGameMode(gameType);
        }
    }

    private final Map<UUID, PreviewInventory> previewInventories = new HashMap<>();

    /** Disk-persisted preview snapshot, written before the real inventory is cleared. */
    private static final class SavedPreviewSnapshot {
        String uuid;
        String name;
        String courseName;
        String dimension;
        double x;
        double y;
        double z;
        float yRot;
        float xRot;
        int selectedSlot;
        String gameType;
        String carried;
        String backpack;
        List<String> items = new ArrayList<>();
    }

    private final Map<UUID, SavedPreviewSnapshot> persistedPreviewSnapshots = new LinkedHashMap<>();
    private static final String PREVIEW_SNAPSHOT_FILE = "relicbound_parkour_preview_snapshots.json";

    /**
     * Registers the preview cleanup hook once. Kept out of static initialisers
     * so plain JUnit tests can call the pure ranking helper without booting
     * Fabric Loader.
     */
    public TournamentManager() {
        net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents.DISCONNECT.register(
                (handler, server) -> endPreviewOnDisconnect(server, handler.player));
        // Run a synchronous teardown before the world saves on shutdown.
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents.SERVER_STOPPING.register(
                this::cancelImmediate);

        // Parkour hotbar tools must win over every block interaction on both
        // sides: on the client SUCCESS cancels BedItem.useOn prediction (so the
        // bed never places/vanishes), and on the server the click is consumed
        // after running the checkpoint/restart action.
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            InteractionResult toolUse = onParkourToolBlockUse(player, world, hand);
            if (toolUse != InteractionResult.PASS) return toolUse;
            if (!(player instanceof ServerPlayer sp) || hitResult == null) return InteractionResult.PASS;
            BlockPos clicked = hitResult.getBlockPos();
            BlockState clickedState = world.getBlockState(clicked);
            if (shouldBlockParkourBlockInteraction(sp, clicked, clickedState)) {
                sp.sendSystemMessage(Component.literal(
                        "[Parkour] That block is locked during a course run.")
                        .withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (isBuildContainerInteractionBlocked(sp, clickedState)
                    || isBuildContainerPlacementBlocked(sp, sp.getItemInHand(hand))) {
                sp.sendSystemMessage(Component.literal(
                        "[Tourney] Containers and Ender Chests are locked during the Build Challenge.")
                        .withStyle(ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
    }

    private final Map<UUID, BlockPos> buildPlotCenters = new HashMap<>();
    private UUID soloPvpBotUuid = null;
    private String lastBuildTheme = "";
    private int buildChallengeCount = 0;
    private int pendingParkourMedalShards = 0;
    private String pendingParkourMedalLabel = "";

    // ---- PvP / PvP bracket state (Phase 2D) ----
    /** Countdown before FFA PvP and before every bracket bout. */
    private static final int PVP_FREEZE_TICKS = 5 * 20;
    /** Hard cap for a single bracket bout. */
    private static final int BOUT_MAX_TICKS = 3 * 60 * 20;
    /** Short breather between bracket bouts so results can be read. */
    private static final int BOUT_BREATHER_TICKS = 3 * 20;

    private String selectedPvpKitId = "iron";
    private long lastKnownTick = 0L;
    private long pvpFreezeEndTick = 0L;
    private long boutEndTick = 0L;
    private long boutBreatherUntilTick = 0L;
    private int lastFreezeCountdownSecond = -1;
    private boolean pvpFightAnnounced = false;
    private final Map<UUID, Vec3> pvpFreezeAnchors = new HashMap<>();
    private final Map<UUID, Double> boutDamageDealt = new HashMap<>();
    private final Map<UUID, Long> combatLogForfeits = new HashMap<>();
    private final Set<BlockPos> playerPlacedArenaBlocks = new LinkedHashSet<>();
    private TournamentBracket bracket = null;
    /** Active arena box, used for block protection, boundary clamps and cleanup. */
    private BlockPos activeArenaOrigin = null;
    private Vec3i activeArenaSize = null;

    /** Blocks cleared/restored without neighbour drops (2 | 16). */
    private static final int CLEAR_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;
    /**
     * Paste flags: client sync + known shape + skip on-place hooks.  Liquids
     * and gravity blocks therefore cannot cascade while a course is pasted.
     */
    private static final int PLACE_FLAGS = Block.UPDATE_CLIENTS
            | Block.UPDATE_KNOWN_SHAPE | Block.UPDATE_SKIP_ON_PLACE;

    /** Radius derived from the actual prebuilt plot template dimensions. */
    private int prebuiltBuildPlotRadius = 9;

    // A short delayed sweep wipes strays spawned during/just after a cleanup.
    private AABB pendingItemSweepBox = null;
    private long pendingItemSweepTick = 0L;

    // Build voting
    private String buildTheme = "";
    private final Map<UUID, Map<UUID, Integer>> buildVotes = new HashMap<>(); // target -> (voter -> 1..5)

    private static final Gson MARKER_GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String MARKER_FILE = "relicbound_arena_marker.json";
    private static final String LEADERBOARD_FILE = "relicbound_tournament_stats.json";

    /** Persistent parkour best times (course id -> player UUID -> best seconds). */
    private final Map<String, Map<UUID, Double>> parkourBestSeconds = new HashMap<>();
    /** Persistent tournament win counts (player UUID -> wins). */
    private final Map<UUID, Integer> tournamentWins = new HashMap<>();
    /** Last known display names for offline leaderboard rendering. */
    private final Map<UUID, String> leaderboardNames = new HashMap<>();
    private MinecraftServer lastKnownServer = null;
    private boolean leaderboardsLoaded = false;
    private String pendingWinnerMetric = "";

    private static final class LeaderboardStats {
        Map<String, Map<String, Double>> parkourBestSeconds = new LinkedHashMap<>();
        Map<String, Integer> tournamentWins = new LinkedHashMap<>();
        Map<String, String> playerNames = new LinkedHashMap<>();
    }

    private static class ArenaMarker {
        // Version 3 records the pre-existing non-air block states, BlockEntity
        // NBT, tracked player-placed arena blocks and Build plot volumes so a
        // crash recovery only clears cells that were originally air and never
        // wipes terrain or player builds that were already in the paste volume.
        int version = 3;
        List<int[]> structures = new ArrayList<>();
        List<int[]> blocks = new ArrayList<>();
        List<int[]> playerPlacedBlocks = new ArrayList<>();
        List<int[]> buildPlotVolumes = new ArrayList<>();
        List<int[]> preexisting = new ArrayList<>();
        List<String> preexistingPalette = new ArrayList<>();
        List<MarkerBlockEntity> blockEntities = new ArrayList<>();
    }

    private static class MarkerBlockEntity {
        int x;
        int y;
        int z;
        String nbt;
    }

    public boolean isActive() {
        return phase != Phase.IDLE;
    }

    public boolean isParticipant(UUID id) {
        return participants.contains(id);
    }

    /**
     * True only while a tournament participant is actually in a live match
     * (RUNNING or VOTING). SIGNUP participants keep their own survival
     * inventory and world interactions, so gameplay locks, containers, drops,
     * waystones and relic restrictions must not treat them as match players
     * until the signup countdown ends.
     */
    public boolean isInLiveTournament(UUID id) {
        return id != null && participants.contains(id)
                && (phase == Phase.RUNNING || phase == Phase.VOTING);
    }

    /** True only for a live Build Challenge participant (not signup). */
    public boolean isInLiveBuildChallenge(UUID id) {
        return isInLiveTournament(id) && mode == Mode.BUILD;
    }

    /**
     * True while the player is in a solo parkour preview/practice session.
     * Used by SessionLock, WaystoneGuard, ProgressionGuard and RelicboundMod.
     */
    public boolean isPreviewing(UUID playerId) {
        return playerId != null && previewSessions.containsKey(playerId);
    }

    /**
     * True only while a tournament participant is actually in a live match
     * (RUNNING or VOTING). During SIGNUP participants are still regular
     * survival players and must not receive instant PvP immunity.
     */
    public boolean isPvpImmunityActive(UUID id) {
        return id != null && participants.contains(id)
                && (phase == Phase.RUNNING || phase == Phase.VOTING);
    }

    /**
     * Clears the Architect's Scepter undo/redo history for a player. The
     * RelicManager method is resolved reflectively so this module also builds
     * against revisions that only expose clearPlayer().
     */
    private void clearRelicUndoHistory(UUID id) {
        if (id == null || RelicboundMod.RELICS == null) return;
        try {
            var method = RelicboundMod.RELICS.getClass().getMethod("clearUndoHistory", UUID.class);
            method.invoke(RelicboundMod.RELICS, id);
            return;
        } catch (NoSuchMethodException ignored) {
            // Older RelicManager builds fold undo-history cleanup into clearPlayer.
        } catch (Throwable t) {
            RelicboundMod.LOGGER.warn("[Tourney] Could not clear relic undo history for {}", id, t);
            return;
        }
        RelicboundMod.RELICS.clearPlayer(id);
    }

    // ------------------------------------------------------------------
    // Public read-only leaderboard queries (used by /relics leaderboard)
    // ------------------------------------------------------------------

    /**
     * Best parkour completion times for one course id, fastest first.
     * Returns entries of (player display name, seconds), capped at {@code limit}.
     */
    public List<Map.Entry<String, Double>> topParkourBestSeconds(String courseId, int limit) {
        if (limit <= 0 || courseId == null || courseId.isBlank()) return new ArrayList<>();
        Map<UUID, Double> bests = parkourBestSeconds.get(normalizeCourseId(courseId));
        if (bests == null || bests.isEmpty()) return new ArrayList<>();
        List<Map.Entry<String, Double>> out = new ArrayList<>(bests.size());
        for (Map.Entry<UUID, Double> entry : bests.entrySet()) {
            UUID id = entry.getKey();
            Double seconds = entry.getValue();
            if (id == null || seconds == null || !Double.isFinite(seconds) || seconds < 0.0) continue;
            out.add(Map.entry(resolvePlayerName(id), seconds));
        }
        out.sort((a, b) -> {
            int cmp = Double.compare(a.getValue(), b.getValue());
            if (cmp != 0) return cmp;
            return String.CASE_INSENSITIVE_ORDER.compare(a.getKey(), b.getKey());
        });
        if (out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    /**
     * Tournament win counts, highest first.
     * Returns entries of (player display name, wins), capped at {@code limit}.
     */
    public List<Map.Entry<String, Integer>> topTournamentWins(int limit) {
        if (limit <= 0) return new ArrayList<>();
        List<Map.Entry<String, Integer>> out = new ArrayList<>();
        for (Map.Entry<UUID, Integer> entry : tournamentWins.entrySet()) {
            UUID id = entry.getKey();
            Integer wins = entry.getValue();
            if (id == null || wins == null || wins <= 0) continue;
            out.add(Map.entry(resolvePlayerName(id), wins));
        }
        out.sort((a, b) -> {
            int cmp = Integer.compare(b.getValue(), a.getValue());
            if (cmp != 0) return cmp;
            return String.CASE_INSENSITIVE_ORDER.compare(a.getKey(), b.getKey());
        });
        if (out.size() > limit) {
            return new ArrayList<>(out.subList(0, limit));
        }
        return out;
    }

    private static String normalizeCourseId(String courseId) {
        return courseId == null ? "" : courseId.trim().toLowerCase(Locale.ROOT);
    }

    private String resolvePlayerName(UUID uuid) {
        if (uuid == null) return "Unknown";
        MinecraftServer server = lastKnownServer;
        if (server != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) return online.getName().getString();
        }
        String cached = leaderboardNames.get(uuid);
        if (cached != null && !cached.isBlank()) return cached;
        try {
            if (RelicboundMod.STATE != null) {
                String name = RelicboundMod.STATE.displayName(uuid);
                if (name != null && !name.isBlank()) return name;
            }
        } catch (Throwable ignored) {
            // Pure unit tests may not have initialized the mod/state singleton.
        }
        return uuid.toString();
    }

    private void rememberPlayerName(MinecraftServer server, UUID uuid) {
        if (uuid == null) return;
        if (server != null) {
            ServerPlayer online = server.getPlayerList().getPlayer(uuid);
            if (online != null) {
                leaderboardNames.put(uuid, online.getName().getString());
                return;
            }
        }
        String resolved = resolvePlayerName(uuid);
        if (resolved != null && !resolved.isBlank() && !resolved.equals(uuid.toString())) {
            leaderboardNames.put(uuid, resolved);
        }
    }

    private void recordParkourBestScore(MinecraftServer server, String courseId,
                                        UUID playerId, double seconds) {
        if (server == null || courseId == null || courseId.isBlank() || playerId == null) return;
        if (!Double.isFinite(seconds) || seconds < 0.0) return;
        this.lastKnownServer = server;
        rememberPlayerName(server, playerId);
        String key = normalizeCourseId(courseId);
        Map<UUID, Double> bests = parkourBestSeconds.computeIfAbsent(key, k -> new HashMap<>());
        Double previous = bests.get(playerId);
        if (previous == null || seconds < previous) {
            bests.put(playerId, seconds);
            saveLeaderboards(server);
        }
    }

    private void recordTournamentWin(MinecraftServer server, UUID playerId) {
        if (server == null || playerId == null) return;
        this.lastKnownServer = server;
        rememberPlayerName(server, playerId);
        tournamentWins.merge(playerId, 1, Integer::sum);
        saveLeaderboards(server);
    }

    private String activeParkourCourseId() {
        return activeParkourCourse != null && activeParkourCourse.id() != null
                && !activeParkourCourse.id().isBlank()
                ? normalizeCourseId(activeParkourCourse.id())
                : "sky_gauntlet";
    }

    private String defaultWinnerMetric() {
        return switch (mode) {
            case PVP -> "last player standing";
            case PVP_BRACKET -> "bracket champion";
            case PARKOUR -> activeParkourCourse != null
                    ? "finished " + activeParkourCourse.name()
                    : "finished the course";
            case BUILD -> buildTheme != null && !buildTheme.isBlank()
                    ? "theme '" + buildTheme + "'"
                    : "build challenge";
        };
    }

    private static Path leaderboardStatsPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(LEADERBOARD_FILE);
    }

    private LeaderboardStats snapshotLeaderboards() {
        LeaderboardStats stats = new LeaderboardStats();
        for (Map.Entry<String, Map<UUID, Double>> course : parkourBestSeconds.entrySet()) {
            Map<String, Double> bests = new LinkedHashMap<>();
            for (Map.Entry<UUID, Double> entry : course.getValue().entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                if (!Double.isFinite(entry.getValue()) || entry.getValue() < 0.0) continue;
                bests.put(entry.getKey().toString(), entry.getValue());
            }
            if (!bests.isEmpty()) stats.parkourBestSeconds.put(course.getKey(), bests);
        }
        for (Map.Entry<UUID, Integer> entry : tournamentWins.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
            stats.tournamentWins.put(entry.getKey().toString(), entry.getValue());
        }
        for (Map.Entry<UUID, String> entry : leaderboardNames.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) continue;
            stats.playerNames.put(entry.getKey().toString(), entry.getValue());
        }
        return stats;
    }

    private void saveLeaderboards(MinecraftServer server) {
        if (server == null) return;
        try {
            JsonSaveQueue.schedule(leaderboardStatsPath(server),
                    MARKER_GSON.toJson(snapshotLeaderboards()));
        } catch (Throwable t) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to queue leaderboard save", t);
        }
    }

    private void loadLeaderboards(MinecraftServer server) {
        if (server == null || leaderboardsLoaded) return;
        leaderboardsLoaded = true;
        parkourBestSeconds.clear();
        tournamentWins.clear();
        leaderboardNames.clear();
        Path file = leaderboardStatsPath(server);
        if (!Files.exists(file)) return;
        try {
            LeaderboardStats stats = MARKER_GSON.fromJson(Files.readString(file), LeaderboardStats.class);
            if (stats == null) return;
            if (stats.playerNames != null) {
                for (Map.Entry<String, String> entry : stats.playerNames.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null || entry.getValue().isBlank()) continue;
                    try {
                        leaderboardNames.put(UUID.fromString(entry.getKey()), entry.getValue());
                    } catch (IllegalArgumentException ignored) {
                        // Skip malformed legacy UUID entries.
                    }
                }
            }
            if (stats.parkourBestSeconds != null) {
                for (Map.Entry<String, Map<String, Double>> course : stats.parkourBestSeconds.entrySet()) {
                    if (course.getKey() == null || course.getKey().isBlank() || course.getValue() == null) continue;
                    Map<UUID, Double> bests = new HashMap<>();
                    for (Map.Entry<String, Double> entry : course.getValue().entrySet()) {
                        if (entry.getKey() == null || entry.getValue() == null) continue;
                        if (!Double.isFinite(entry.getValue()) || entry.getValue() < 0.0) continue;
                        try {
                            bests.put(UUID.fromString(entry.getKey()), entry.getValue());
                        } catch (IllegalArgumentException ignored) {
                            // Skip malformed legacy UUID entries.
                        }
                    }
                    if (!bests.isEmpty()) {
                        parkourBestSeconds.put(normalizeCourseId(course.getKey()), bests);
                    }
                }
            }
            if (stats.tournamentWins != null) {
                for (Map.Entry<String, Integer> entry : stats.tournamentWins.entrySet()) {
                    if (entry.getKey() == null || entry.getValue() == null || entry.getValue() <= 0) continue;
                    try {
                        tournamentWins.put(UUID.fromString(entry.getKey()), entry.getValue());
                    } catch (IllegalArgumentException ignored) {
                        // Skip malformed legacy UUID entries.
                    }
                }
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to read {}: {}", LEADERBOARD_FILE, e.getMessage());
        }
    }

    public void startSignup(MinecraftServer server, Mode m, boolean isGrand) {
        startSignup(server, m, isGrand, null);
    }

    public void startSignup(MinecraftServer server, Mode m, boolean isGrand, String pvpKitId) {
        if (RelicboundMod.EVENTS.getActiveEvent() != EventManager.EventKind.NONE) {
            broadcast(server, "A Relicbound event is active — wait for it to end before starting a tournament.", ChatFormatting.RED);
            return;
        }
        if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.hasActiveMatches()) {
            broadcast(server, "A duel is in progress — wait for it to finish before starting a tournament.", ChatFormatting.RED);
            return;
        }
        if (phase != Phase.IDLE) cancelImmediate(server);
        this.lastKnownServer = server;
        this.pendingWinnerMetric = "";
        this.pendingParkourMedalShards = 0;
        this.pendingParkourMedalLabel = "";
        this.mode = m;
        this.grand = isGrand;
        this.selectedPvpKitId = normalizePvpKitId(m, pvpKitId);
        this.phase = Phase.SIGNUP;
        this.participants.clear();
        this.matchParticipants.clear();
        this.alivePvp.clear();
        this.snapshots.clear();
        this.buildVotes.clear();
        this.combatLogForfeits.clear();
        resetPvpRuntimeState();
        this.phaseEndTick = server.getTickCount() + RelicboundMod.CONFIG.tournamentSignupSeconds * 20L;
        this.arenaPrebuilt = false;
        this.parkourPrebuilt = false;
        this.buildPrebuilt = false;
        this.prebuiltBuildPlotCenters.clear();
        this.prebuiltBuildPlotRadius = 9;
        // Clear any previous/preview arena before a new tournament starts.
        ServerLevel ow = server.overworld();
        cleanupArena(ow);
        if (m == Mode.PVP || m == Mode.PVP_BRACKET) {
            // Pre-place the map during signup so the heavy structure paste never
            // stalls the live match.
            this.arenaPrebuilt = tryPlaceStructureArena(ow);
            if (arenaPrebuilt) {
                broadcast(server, "Arena prepared — jump in when signup ends!", ChatFormatting.GRAY);
            }
        } else if (m == Mode.PARKOUR) {
            this.parkourPrebuilt = tryPlaceParkourStructure(ow);
            if (parkourPrebuilt) {
                broadcast(server, "Parkour course prepared — jump in when signup ends!", ChatFormatting.GRAY);
            }
        } else if (m == Mode.BUILD) {
            this.buildPrebuilt = tryPlaceBuildPlots(ow);
            if (buildPrebuilt) {
                broadcast(server, "Build plots prepared — jump in when signup ends!", ChatFormatting.GRAY);
            } else {
                cleanupArena(ow);
            }
        }
        saveArenaMarker(server);
        this.bossBar = new ServerBossEvent(
                UUID.randomUUID(),
                Component.literal((grand ? "GRAND " : "") + m.label + " — Type /tourney join!"),
                grand ? BossEvent.BossBarColor.PURPLE : BossEvent.BossBarColor.BLUE,
                BossEvent.BossBarOverlay.PROGRESS
        );
        broadcast(server, (grand ? "GRAND " : "") + m.label + " starting in " + RelicboundMod.CONFIG.tournamentSignupSeconds + "s! Type /tourney join to opt in (your inventory is safely saved & restored).", ChatFormatting.AQUA);
    }

    public boolean join(MinecraftServer server, ServerPlayer p) {
        if (phase != Phase.SIGNUP) {
            p.sendSystemMessage(Component.literal("[Tourney] No tournament signup is open right now.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!participants.contains(p.getUUID())) {
            String denial = SessionLock.canEnterExclusiveSession(p, false, "the tournament");
            if (denial != null) {
                p.sendSystemMessage(Component.literal("[Tourney] " + denial).withStyle(ChatFormatting.RED));
                return false;
            }
            if (RelicboundMod.DUELS != null
                    && RelicboundMod.DUELS.isInActiveDuelOrEdit(p.getUUID())) {
                p.sendSystemMessage(Component.literal(
                        "[Tourney] Finish your duel, kit editor or betting session first.")
                        .withStyle(ChatFormatting.RED));
                return false;
            }
        }
        if (participants.add(p.getUUID())) {
            p.sendSystemMessage(Component.literal("[Tourney] You joined the " + mode.label + "! (" + participants.size() + " joined)").withStyle(ChatFormatting.GREEN));
            return true;
        }
        return false;
    }

    public boolean leave(MinecraftServer server, ServerPlayer p) {
        UUID id = p.getUUID();
        if (!participants.contains(id)) return false;

        // Combat-log / disconnect forfeit: leaving while still alive in an
        // active PvP match is an elimination, not a free inventory reset.
        boolean activePvpFighter = phase == Phase.RUNNING && isPvpMode()
                && (alivePvp.contains(id)
                    || (mode == Mode.PVP_BRACKET && bracket != null && bracket.isStillIn(id)));
        if (activePvpFighter) {
            combatLogForfeits.put(id, (long) server.getTickCount());
            alivePvp.remove(id);
            if (mode == Mode.PVP_BRACKET && bracket != null) {
                TournamentBracket.ForfeitResult result = bracket.forfeit(id);
                String opponent = result.awardedWinner() != null
                        ? nameOf(server, result.awardedWinner()) : "their opponent";
                if (result.wasActiveBout()) {
                    broadcast(server, p.getName().getString()
                            + " combat-logged — " + opponent + " advances!", ChatFormatting.RED);
                } else {
                    broadcast(server, p.getName().getString()
                            + " forfeited their bracket spot!", ChatFormatting.RED);
                }
                boutBreatherUntilTick = server.getTickCount() + BOUT_BREATHER_TICKS;
            } else {
                broadcast(server, p.getName().getString()
                        + " combat-logged and was eliminated from the PvP Arena!", ChatFormatting.RED);
            }
            p.sendSystemMessage(Component.literal(
                            "[Tourney] Leaving mid-match counts as a forfeit; restoring your inventory now.")
                    .withStyle(ChatFormatting.RED), true);
        }

        if (mode == Mode.BUILD) clearRelicUndoHistory(id);
        participants.remove(id);
        matchParticipants.remove(id);
        alivePvp.remove(id);
        parkourReachedCheckpoints.remove(id);
        parkourCheckpointIndex.remove(id);
        parkourResetCooldownTick.remove(id);
        parkourCheckpointReachedTick.remove(id);
        parkourBestDistanceToNext.remove(id);
        parkourMovedPastStart.remove(id);
        // A leaver's build votes must not keep influencing the result.
        buildVotes.remove(id);
        for (Map<UUID, Integer> votes : buildVotes.values()) {
            votes.remove(id);
        }
        PlayerSnapshot snap = snapshots.remove(id);
        if (snap != null) {
            snap.restore(p, server);
            // Drop any match-only VFX/DoT state (javelin, boomerang, sanctuary,
            // fissure sources) so a leaver cannot keep affecting the arena.
            RelicboundMod.RELICS.onPlayerDeath(p);
            vault.remove(id);
            vault.save(server);
        }
        p.sendSystemMessage(Component.literal("[Tourney] You left the tournament. Inventory restored.").withStyle(ChatFormatting.YELLOW));
        return true;
    }

    /** True when the player left an active PvP match via disconnect/forfeit. */
    public boolean wasCombatLogForfeit(UUID id) {
        return id != null && combatLogForfeits.containsKey(id);
    }

    private String nameOf(MinecraftServer server, UUID id) {
        if (id == null) return "nobody";
        if (id.equals(soloPvpBotUuid)) return "ARENA CHAMPION BOT";
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p != null ? p.getName().getString() : String.valueOf(id);
    }

    public boolean vote(ServerPlayer voter, ServerPlayer target, int score) {
        if (phase != Phase.VOTING || mode != Mode.BUILD) {
            voter.sendSystemMessage(Component.literal("[Tourney] Building voting is not active.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (voter.getUUID().equals(target.getUUID())) {
            voter.sendSystemMessage(Component.literal("[Tourney] You cannot vote for yourself!").withStyle(ChatFormatting.RED));
            return false;
        }
        if (!matchParticipants.contains(voter.getUUID()) || !matchParticipants.contains(target.getUUID())) {
            voter.sendSystemMessage(Component.literal("[Tourney] Only current builders can vote for each other!").withStyle(ChatFormatting.RED));
            return false;
        }
        int clamped = Math.max(1, Math.min(5, score));
        buildVotes.computeIfAbsent(target.getUUID(), k -> new HashMap<>()).put(voter.getUUID(), clamped);
        voter.sendSystemMessage(Component.literal("[Tourney] Voted " + clamped + "/5 for " + target.getName().getString() + "!").withStyle(ChatFormatting.GREEN));
        return true;
    }

    public BlockPos getArenaOrigin() {
        if (arenaSpawn != null) return arenaSpawn;
        return new BlockPos(RelicboundMod.CONFIG.arenaX, RelicboundMod.CONFIG.arenaY + 1, RelicboundMod.CONFIG.arenaZ);
    }

    /** Facing applied when a player is teleported to the active arena/course spawn. */
    public float getArenaSpawnYaw() {
        return arenaSpawnYaw;
    }

    /** Level that holds the current arena/course (custom parkour dim when active). */
    public ServerLevel getArenaLevel(MinecraftServer server) {
        if (activeParkourLevel != null) return activeParkourLevel;
        return server.overworld();
    }

    /** Level used by the running parkour match, falling back to the Overworld. */
    private ServerLevel parkourLevel(MinecraftServer server) {
        return activeParkourLevel != null ? activeParkourLevel : server.overworld();
    }

    /**
     * Resolves the configured course dimension. Falls back to the Overworld
     * only when the custom {@code relicbound:parkour} dimension is not loaded
     * (e.g. a lean GameTest world or a server missing the installer).
     */
    public ServerLevel resolveParkourLevel(MinecraftServer server, ParkourCourse course) {
        String raw = course != null ? course.dimension() : ParkourCourse.DEFAULT_DIMENSION;
        Identifier id = Identifier.tryParse(raw == null || raw.isBlank()
                ? ParkourCourse.DEFAULT_DIMENSION : raw);
        if (id != null) {
            ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
            if (level != null) return level;
        }
        return server.overworld();
    }

    /**
     * Records a non-participant's exact pre-teleport spot before a preview
     * {@code /relics tp}. {@code /relics stop} and every arena cleanup restore it,
     * which permanently fixes the "player gets dumped in a cave" bug.
     */
    public void recordPreviewReturn(ServerPlayer player) {
        if (player == null || isParticipant(player.getUUID())) return;
        previewReturns.putIfAbsent(player.getUUID(), new PreviewReturn(
                player.level().dimension(), player.getX(), player.getY(), player.getZ(),
                player.getYRot(), player.getXRot()));
    }

    /** Restores every recorded previewer to their exact pre-preview location. */
    private void returnPreviewers(MinecraftServer server) {
        if (server == null) return;
        Set<UUID> ids = new LinkedHashSet<>(previewReturns.keySet());
        ids.addAll(previewSessions.keySet());
        ids.addAll(previewInventories.keySet());
        ids.addAll(persistedPreviewSnapshots.keySet());
        for (UUID id : new ArrayList<>(ids)) {
            returnPreviewer(server, id);
        }
    }

    private void clearPreviewRuntimeState(UUID id) {
        if (id == null) return;
        previewSessions.remove(id);
        parkourCheckpointIndex.remove(id);
        parkourCheckpoints.remove(id);
        parkourReachedCheckpoints.remove(id);
        parkourCheckpointReachedTick.remove(id);
        parkourBestDistanceToNext.remove(id);
        parkourMovedPastStart.remove(id);
        parkourResetCooldownTick.remove(id);
    }

    /** Restores one previewer (on completion, cancel, disconnect or cleanup). */
    private void returnPreviewer(MinecraftServer server, UUID id) {
        if (id == null) return;
        ServerPlayer player = server == null ? null : server.getPlayerList().getPlayer(id);
        if (player == null) return;
        PreviewReturn spot = previewReturns.remove(id);
        PreviewInventory saved = previewInventories.remove(id);
        SavedPreviewSnapshot rec = persistedPreviewSnapshots.remove(id);
        if (spot == null && rec != null) spot = previewSpotFromRecord(rec);
        boolean hadSession = previewSessions.remove(id) != null
                || saved != null || rec != null || spot != null;
        clearPreviewRuntimeState(id);
        // Teleport home BEFORE restoring the survival inventory so any
        // overflow drops at the real location, never inside the course.
        if (spot != null) teleportPreviewerHome(server, player, spot, true);
        if (saved != null) {
            saved.restore(player);
        } else if (rec != null) {
            restorePreviewInventoryFromRecord(server, player, rec);
        }
        if (hadSession || rec != null) savePreviewSnapshots(server);
        if (hadSession) {
            player.sendSystemMessage(Component.literal(
                            "[Relicbound] Returned you to your pre-preview spot.")
                    .withStyle(ChatFormatting.AQUA));
        }
    }

    private static Path previewSnapshotPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(PREVIEW_SNAPSHOT_FILE);
    }

    private boolean savePreviewSnapshots(MinecraftServer server) {
        if (server == null) return false;
        Path file = previewSnapshotPath(server);
        if (persistedPreviewSnapshots.isEmpty()) {
            JsonSaveQueue.cancel(file);
            try {
                Files.deleteIfExists(file);
                return true;
            } catch (IOException e) {
                RelicboundMod.LOGGER.warn("[Tourney] Could not delete empty preview snapshot file", e);
                return false;
            }
        }
        try {
            boolean ok = JsonSaveQueue.writeNowChecked(file,
                    MARKER_GSON.toJson(new ArrayList<>(persistedPreviewSnapshots.values())));
            if (!ok) RelicboundMod.LOGGER.warn("[Tourney] Failed to write preview snapshot vault");
            return ok;
        } catch (Throwable t) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to write preview snapshot vault", t);
            return false;
        }
    }

    private void loadPreviewSnapshots(MinecraftServer server) {
        persistedPreviewSnapshots.clear();
        if (server == null) return;
        Path file = previewSnapshotPath(server);
        if (!Files.exists(file)) return;
        try {
            SavedPreviewSnapshot[] loaded = MARKER_GSON.fromJson(
                    Files.readString(file), SavedPreviewSnapshot[].class);
            if (loaded != null) {
                for (SavedPreviewSnapshot rec : loaded) {
                    if (rec == null || rec.uuid == null) continue;
                    try {
                        persistedPreviewSnapshots.put(UUID.fromString(rec.uuid), rec);
                    } catch (IllegalArgumentException ignored) {
                        // Skip malformed UUID entries.
                    }
                }
            }
            if (!persistedPreviewSnapshots.isEmpty()) {
                RelicboundMod.LOGGER.warn("[Tourney] Recovering {} pending parkour preview snapshot(s)",
                        persistedPreviewSnapshots.size());
                for (UUID id : new ArrayList<>(persistedPreviewSnapshots.keySet())) {
                    ServerPlayer online = server.getPlayerList().getPlayer(id);
                    if (online != null) recoverPersistedPreviewSnapshot(server, online);
                }
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to read {}", PREVIEW_SNAPSHOT_FILE, e);
        }
    }

    private boolean persistPreviewSnapshot(MinecraftServer server, ServerPlayer player,
                                           PreviewInventory saved, PreviewReturn spot,
                                           String courseName) {
        SavedPreviewSnapshot rec = new SavedPreviewSnapshot();
        rec.uuid = player.getUUID().toString();
        rec.name = player.getName().getString();
        rec.courseName = courseName;
        rec.dimension = spot.dimension().identifier().toString();
        rec.x = spot.x();
        rec.y = spot.y();
        rec.z = spot.z();
        rec.yRot = spot.yaw();
        rec.xRot = spot.pitch();
        rec.selectedSlot = saved.selectedSlot;
        rec.gameType = saved.gameType != null ? saved.gameType.getName() : GameType.SURVIVAL.getName();
        rec.carried = TournamentVault.encodeItem(server, saved.carried);
        rec.backpack = TournamentVault.encodeItem(server, BackpackSupport.wornBackpack(player));
        rec.items = new ArrayList<>();
        for (ItemStack stack : saved.items) {
            rec.items.add(TournamentVault.encodeItem(server, stack));
        }
        persistedPreviewSnapshots.put(player.getUUID(), rec);
        if (!savePreviewSnapshots(server)) {
            persistedPreviewSnapshots.remove(player.getUUID());
            return false;
        }
        return true;
    }

    private static PreviewReturn previewSpotFromRecord(SavedPreviewSnapshot rec) {
        if (rec == null) return null;
        Identifier id = Identifier.tryParse(rec.dimension == null ? "" : rec.dimension);
        ResourceKey<Level> dimension = id == null
                ? Level.OVERWORLD
                : ResourceKey.create(Registries.DIMENSION, id);
        return new PreviewReturn(dimension, rec.x, rec.y, rec.z, rec.yRot, rec.xRot);
    }

    private boolean teleportPreviewerHome(MinecraftServer server, ServerPlayer player,
                                            PreviewReturn spot, boolean notify) {
        if (server == null || player == null || spot == null) return false;
        ServerLevel dest = server.getLevel(spot.dimension());
        if (dest == null) dest = server.overworld();
        BlockPos target = BlockPos.containing(spot.x(), spot.y(), spot.z());
        dest.getChunkAt(target);
        double x = spot.x();
        double y = spot.y();
        double z = spot.z();
        // A /tp-tainted or suffocating spot (e.g. (0,0,0) inside deepslate)
        // must never be restored verbatim.
        if (!isPreviewReturnSafe(dest, target, y)) {
            EvacSpot fallback = findEvacuationSpot(dest,
                    AABB.ofSize(Vec3.atCenterOf(target), 2, 2, 2), target);
            dest = fallback.level() != null ? fallback.level() : server.overworld();
            target = fallback.pos();
            x = target.getX() + 0.5;
            y = target.getY() + 0.5;
            z = target.getZ() + 0.5;
            dest.getChunkAt(target);
            if (notify) {
                player.sendSystemMessage(Component.literal(
                                "[Relicbound] Your saved return spot was unsafe — moved you to safe ground.")
                        .withStyle(ChatFormatting.YELLOW));
            }
        }
        GrimExemption.grant(player);
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.teleportTo(dest, x, y, z, Set.of(), spot.yaw(), spot.pitch(), false);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
        player.setTicksFrozen(0);
        pendingTeleportVerifies.add(new PendingTeleportVerify(player.getUUID(), dest.dimension(),
                x, y, z, spot.yaw(), spot.pitch(), lastKnownTick + 1L));
        return true;
    }

    private void restorePreviewInventoryFromRecord(MinecraftServer server, ServerPlayer player,
                                                   SavedPreviewSnapshot rec) {
        if (server == null || player == null || rec == null) return;
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.closeContainer();
        player.getInventory().clearContent();
        BackpackSupport.clearWorn(player);
        if (rec.items != null) {
            for (int i = 0; i < rec.items.size() && i < player.getInventory().getContainerSize(); i++) {
                ItemStack stack = TournamentVault.decodeItem(server, rec.items.get(i));
                if (!stack.isEmpty()) player.getInventory().setItem(i, stack);
            }
        }
        ItemStack carried = TournamentVault.decodeItem(server, rec.carried);
        if (!carried.isEmpty() && !player.getInventory().add(carried)) {
            player.drop(carried, false);
        }
        ItemStack backpack = TournamentVault.decodeItem(server, rec.backpack);
        if (!backpack.isEmpty()) {
            BackpackSupport.restoreWornFromStack(player, backpack);
        }
        player.getInventory().setSelectedSlot(Math.max(0, Math.min(8, rec.selectedSlot)));
        GameType type = rec.gameType == null
                ? GameType.SURVIVAL : GameType.byName(rec.gameType, GameType.SURVIVAL);
        player.setGameMode(type);
    }

    private void recoverPersistedPreviewSnapshot(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        UUID id = player.getUUID();
        SavedPreviewSnapshot rec = persistedPreviewSnapshots.get(id);
        if (rec == null) return;
        previewReturns.remove(id);
        previewInventories.remove(id);
        clearPreviewRuntimeState(id);
        PreviewReturn spot = previewSpotFromRecord(rec);
        if (spot != null) teleportPreviewerHome(server, player, spot, false);
        restorePreviewInventoryFromRecord(server, player, rec);
        persistedPreviewSnapshots.remove(id);
        savePreviewSnapshots(server);
        player.sendSystemMessage(Component.literal(
                        "[Relicbound] Your pre-parkour inventory was restored from the crash-safe preview vault.")
                .withStyle(ChatFormatting.AQUA));
    }

    /** Moves leftover non-participants off a preloaded course before teardown. */
    private void evacuateParkourBystanders(MinecraftServer server) {
        if (server == null || activeParkourLevel == null) return;
        if (!activeParkourLevel.dimension().equals(PARKOUR_DIMENSION)) return;
        BlockPos center = parkourSpawnPoint;
        for (ServerPlayer player : new ArrayList<>(activeParkourLevel.players())) {
            if (isParticipant(player.getUUID())) continue;
            // Active solo previewers are returned by returnPreviewers(), and a
            // player already back in the Overworld must never be evicted again.
            if (hasPreviewSession(player.getUUID())) continue;
            if (!player.level().dimension().equals(activeParkourLevel.dimension())) continue;
            if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isInKitEdit(player)) continue;
            if (center != null && player.blockPosition().distSqr(center) > 400.0 * 400.0) continue;
            EvacSpot spot = findEvacuationSpot(activeParkourLevel,
                    AABB.ofSize(Vec3.atCenterOf(player.blockPosition()), 2, 2, 2),
                    player.blockPosition());
            GrimExemption.grant(player);
            ServerLevel dest = spot.level() != null ? spot.level() : server.overworld();
            dest.getChunkAt(spot.pos());
            player.teleportTo(dest, spot.pos().getX() + 0.5, spot.pos().getY() + 0.5,
                    spot.pos().getZ() + 0.5, Set.of(), player.getYRot(), player.getXRot(), false);
            player.setDeltaMovement(Vec3.ZERO);
            player.resetFallDistance();
        }
    }

    /** Loads every configured arena structure once at startup so bad NBT/missing files show up in the log. */
    public void validateArenaStructures(MinecraftServer server) {
        if (RelicboundMod.CONFIG.useStructureArenas
                && RelicboundMod.CONFIG.arenaStructures != null) {
            for (String raw : RelicboundMod.CONFIG.arenaStructures) {
                validateStructure(server, raw, "PvP arena");
            }
        }
        if (RelicboundMod.CONFIG.useStructureParkour) {
            List<ParkourCourse> courses = ParkourCourse.loadAll();
            if (!courses.isEmpty()) {
                for (ParkourCourse course : courses) {
                    if (course.preloaded()) {
                        ServerLevel level = resolveParkourLevel(server, course);
                        if (level.dimension().equals(PARKOUR_DIMENSION)) {
                            RelicboundMod.LOGGER.info(
                                    "[Tourney] Preloaded parkour '{}' found in {}",
                                    course.id(), course.dimension());
                        } else {
                            RelicboundMod.LOGGER.warn(
                                    "[Tourney] Preloaded parkour '{}' needs {} but it is not loaded; "
                                            + "run server/install-parkour-dimension.sh <world>.",
                                    course.id(), course.dimension());
                        }
                        if (course.fallbackStructure() != null
                                && !course.fallbackStructure().isBlank()) {
                            validateStructure(server, course.fallbackStructure(),
                                    "Parkour fallback '" + course.id() + "'");
                        }
                    } else {
                        validateStructure(server, course.structure(), "Parkour '" + course.id() + "'");
                    }
                }
            } else if (RelicboundMod.CONFIG.parkourStructure != null
                    && !RelicboundMod.CONFIG.parkourStructure.isBlank()) {
                validateStructure(server, RelicboundMod.CONFIG.parkourStructure, "Parkour");
            }
        }
        if (RelicboundMod.CONFIG.useStructureBuildPlots) {
            validateStructure(server, RelicboundMod.CONFIG.buildPlotStructure, "Build plot");
        }
    }

    private void validateStructure(MinecraftServer server, String raw, String label) {
        if (raw == null || raw.isBlank()) {
            RelicboundMod.LOGGER.warn("[Tourney] Missing {} structure id", label);
            return;
        }
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            RelicboundMod.LOGGER.warn("[Tourney] Invalid {} structure id: {}", label, raw);
            return;
        }
        var opt = server.getStructureManager().get(id);
        if (opt.isEmpty()) {
            RelicboundMod.LOGGER.warn("[Tourney] {} structure missing: {}", label, raw);
            return;
        }
        Vec3i size = opt.get().getSize();
        RelicboundMod.LOGGER.info("[Tourney] Loaded {} structure {} ({}x{}x{})",
                label, raw, size.getX(), size.getY(), size.getZ());
    }

    /**
     * Build Challenge plot protection. Only active during the Build match
     * (build + voting phases) in the Overworld:
     * <ul>
     *   <li>participants may only edit their own plot while building, and may
     *       not edit anything while voting;</li>
     *   <li>non-participants may build everywhere except inside an active
     *       plot's bounding box (no more server-wide build lockout).</li>
     * </ul>
     */
    public boolean canModifyBlock(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return true;
        // Signup is an open countdown, not a match: participants and other
        // players are still in normal survival and may place/break blocks.
        if (phase == Phase.SIGNUP) return true;
        if (player.level() instanceof ServerLevel level && isPvpArenaProtectedBlock(level, pos)) {
            return isPvpArenaBlockChangeAllowed(player, pos);
        }
        boolean buildProtected = (phase == Phase.RUNNING || phase == Phase.VOTING)
                && mode == Mode.BUILD;
        if (!buildProtected) return true;
        boolean overworld = Level.OVERWORLD.equals(player.level().dimension());

        if (isParticipant(player.getUUID())) {
            // A Build/Voting participant can never edit anything outside the
            // Overworld (no Nether/End smuggling or portal escape edits), and
            // during voting their own plot is frozen too.
            if (!overworld) return false;
            if (phase == Phase.VOTING) return false;
            BlockPos center = buildPlotCenters.get(player.getUUID());
            if (center == null) return false;
            int radius = buildPlotRadii.getOrDefault(player.getUUID(), 9);
            return insideBuildPlot(center, radius, pos);
        }

        if (!overworld) return true;
        for (Map.Entry<UUID, BlockPos> entry : buildPlotCenters.entrySet()) {
            int radius = buildPlotRadii.getOrDefault(entry.getKey(), 9);
            if (insideBuildPlotRegion(entry.getValue(), radius, pos)) return false;
        }
        for (BlockPos center : prebuiltBuildPlotCenters) {
            if (insideBuildPlotRegion(center, prebuiltBuildPlotRadius, pos)) return false;
        }
        return true;
    }

    public String getSelectedPvpKitId() {
        return selectedPvpKitId;
    }

    /** True when the selected PvP kit explicitly enables arena building. */
    public boolean pvpKitAllowsBuilding() {
        if (selectedPvpKitId == null || selectedPvpKitId.isBlank()) return false;
        if (RelicboundMod.DUELS == null) return false;
        DuelKit kit = RelicboundMod.DUELS.kits.getKit(selectedPvpKitId);
        return kit != null && kit.allowBuilding;
    }

    public boolean isPvpMode() {
        return mode == Mode.PVP || mode == Mode.PVP_BRACKET;
    }

    public boolean isPvpArenaProtectedBlock(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        if (!isPvpMode()) return false;
        if (phase != Phase.RUNNING && phase != Phase.VOTING) return false;
        if (!Level.OVERWORLD.equals(level.dimension())) return false;
        return insideActiveArena(pos.getX(), pos.getY(), pos.getZ());
    }

    /**
     * Block-change gate for the active PvP arena. Kits without build support
     * lock the whole box; a build-enabled kit may only place new blocks and
     * break blocks it placed itself. Tracked player blocks are swept between
     * bouts and at match end.
     */
    public boolean isPvpArenaBlockChangeAllowed(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return true;
        if (!isPvpMode()) return true;
        if (phase != Phase.RUNNING) return true;
        if (!(player.level() instanceof ServerLevel level)) return true;
        if (!isPvpArenaProtectedBlock(level, pos)) return true;
        if (!isParticipant(player.getUUID())) return false;
        if (!pvpKitAllowsBuilding()) return false;
        BlockState state = level.getBlockState(pos);
        if (state.isAir() || state.canBeReplaced()) {
            // Placement (or re-placing a previously broken tracked cell).
            playerPlacedArenaBlocks.add(pos.immutable());
            MinecraftServer s = level.getServer();
            if (s != null) saveArenaMarker(s);
            return true;
        }
        return playerPlacedArenaBlocks.contains(pos);
    }

    private boolean insideActiveArena(int x, int y, int z) {
        if (activeArenaOrigin == null || activeArenaSize == null) return false;
        int minX = activeArenaOrigin.getX();
        int minY = activeArenaOrigin.getY();
        int minZ = activeArenaOrigin.getZ();
        return x >= minX && x < minX + activeArenaSize.getX()
                && y >= minY && y < minY + activeArenaSize.getY()
                && z >= minZ && z < minZ + activeArenaSize.getZ();
    }

    private AABB activeArenaBox() {
        if (activeArenaOrigin == null || activeArenaSize == null) return null;
        return new AABB(
                activeArenaOrigin.getX(), activeArenaOrigin.getY(), activeArenaOrigin.getZ(),
                activeArenaOrigin.getX() + activeArenaSize.getX(),
                activeArenaOrigin.getY() + activeArenaSize.getY(),
                activeArenaOrigin.getZ() + activeArenaSize.getZ());
    }

    private void setActiveArenaBounds(BlockPos min, Vec3i size) {
        this.activeArenaOrigin = min == null ? null : min.immutable();
        this.activeArenaSize = size == null ? null : new Vec3i(size.getX(), size.getY(), size.getZ());
    }

    public BlockPos getActiveArenaOrigin() {
        return activeArenaOrigin;
    }

    public Vec3i getActiveArenaSize() {
        return activeArenaSize;
    }

    /** Editable plot volume: floor (center.y) and below are locked. */
    private static boolean insideBuildPlot(BlockPos center, int radius, BlockPos pos) {
        return Math.abs(pos.getX() - center.getX()) <= radius
                && Math.abs(pos.getZ() - center.getZ()) <= radius
                && pos.getY() >= center.getY() + 1
                && pos.getY() <= center.getY() + 28;
    }

    /** Protected plot volume including the floor layer itself. */
    private static boolean insideBuildPlotRegion(BlockPos center, int radius, BlockPos pos) {
        return Math.abs(pos.getX() - center.getX()) <= radius
                && Math.abs(pos.getZ() - center.getZ()) <= radius
                && pos.getY() >= center.getY()
                && pos.getY() <= center.getY() + 28;
    }

    /** Used by the ServerExplosion mixin to suppress block damage during Build. */
    public boolean isBuildBlockProtectionActive() {
        return (phase == Phase.SIGNUP || phase == Phase.RUNNING || phase == Phase.VOTING)
                && mode == Mode.BUILD;
    }

    /**
     * Explosion block damage is suppressed only for explosions centred near an
     * active Build plot, in the Overworld, during signup/build/voting.
     */
    public boolean isBuildExplosionProtected(ServerLevel level, Vec3 center) {
        if (!isBuildBlockProtectionActive()) return false;
        if (level == null || center == null || !Level.OVERWORLD.equals(level.dimension())) return false;
        BlockPos pos = BlockPos.containing(center);
        int margin = 4;
        for (Map.Entry<UUID, BlockPos> entry : buildPlotCenters.entrySet()) {
            int radius = buildPlotRadii.getOrDefault(entry.getKey(), 9) + margin;
            if (insideBuildPlotRegion(entry.getValue(), radius, pos)) return true;
        }
        for (BlockPos plot : prebuiltBuildPlotCenters) {
            if (insideBuildPlotRegion(plot, prebuiltBuildPlotRadius + margin, pos)) return true;
        }
        return false;
    }

    /**
     * Exact block-level protection query used by the explosion mixin.  Returns
     * true for any block inside an active Build plot plus a one-block border.
     */
    public boolean isBuildProtectedBlock(ServerLevel level, BlockPos pos) {
        if (pos == null || !isBuildBlockProtectionActive()) return false;
        if (level == null || !Level.OVERWORLD.equals(level.dimension())) return false;
        for (Map.Entry<UUID, BlockPos> entry : buildPlotCenters.entrySet()) {
            int radius = buildPlotRadii.getOrDefault(entry.getKey(), 9) + 1;
            if (insideBuildPlotRegion(entry.getValue(), radius, pos)) return true;
        }
        for (BlockPos plot : prebuiltBuildPlotCenters) {
            if (insideBuildPlotRegion(plot, prebuiltBuildPlotRadius + 1, pos)) return true;
        }
        return false;
    }

    public boolean skipSignup(MinecraftServer server) {
        if (phase != Phase.SIGNUP) return false;
        if (participants.isEmpty()) {
            // Auto-join eligible online players when an admin skips signup for
            // testing. Never pull players out of Test Range, Kit Edit, Duels,
            // Spectating, Betting, Bounty or active PvP combat.
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                if (p == null) continue;
                String denial = SessionLock.canEnterExclusiveSession(p, false, "the tournament");
                if (denial == null) {
                    participants.add(p.getUUID());
                }
            }
        }
        if (participants.isEmpty()) return false;
        beginMatch(server);
        return true;
    }

    public void tick(MinecraftServer server) {
        long tick = server.getTickCount();
        this.lastKnownTick = tick;
        this.lastKnownServer = server;
        if (!leaderboardsLoaded) loadLeaderboards(server);
        servicePendingItemSweep(server, tick);
        // Cross-dimension returns are verified and arena teardown is run on a
        // deferred tick so AreaMap/ChunkMap.move has fully settled first.
        serviceDeferredWork(server, tick);
        if (pendingArenaCleanup) return;
        if (phase == Phase.IDLE) {
            // OP preview: an active /relics parkour paste still gets its effect
            // pads and fall immunity so it can be tested without a match.
            if (parkourFinish != null) {
                for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                    if (previewSessions.containsKey(p.getUUID())) continue;
                    if (isInParkourPreview(p)) applyParkourPadEffects(p);
                }
            }
            // Solo preview/practice runs track checkpoints, recover from void
            // falls, and complete cleanly at the finish pad.
            if (!previewSessions.isEmpty()) {
                tickParkourPreviews(server, tick);
            }
            // Keep the finish pad and checkpoints glowing after /relics parkour.
            if (parkourFinish != null && tick % 10 == 0) {
                spawnParkourGuidanceParticles(parkourLevel(server), tick);
            }
            return;
        }

        if (bossBar != null && tick % 20 == 0) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) bossBar.addPlayer(p);
            long rem = Math.max(0, (phaseEndTick - tick) / 20);
            if (phase == Phase.RUNNING && mode == Mode.PVP_BRACKET) {
                rem = boutEndTick > tick ? (boutEndTick - tick) / 20 : 0;
            }
            String label = (grand ? "GRAND " : "") + mode.label;
            if (phase == Phase.RUNNING && mode == Mode.BUILD && buildTheme != null && !buildTheme.isEmpty()) {
                label = "BUILD: '" + buildTheme + "'";
            } else if (phase == Phase.RUNNING && mode == Mode.PVP_BRACKET && bracket != null) {
                int round = bracket.currentRoundIndex();
                label = (grand ? "GRAND " : "") + mode.label + " — "
                        + TournamentBracket.roundLabel(round, bracket.totalRounds());
            }
            bossBar.setName(Component.literal(label + " [" + phase.name() + "] (" + (rem / 60) + ":" + String.format("%02d", rem % 60) + ")").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        }

        if (phase == Phase.SIGNUP && tick >= phaseEndTick) {
            int minimumPlayers = mode == Mode.PVP_BRACKET ? 1 : 2;
            if (participants.size() < minimumPlayers) {
                broadcast(server, mode.label + " cancelled (need at least " + minimumPlayers + " player"
                        + (minimumPlayers == 1 ? "" : "s") + ").", ChatFormatting.GRAY);
                cancel(server);
                return;
            }
            beginMatch(server);
            return;
        }

        if (phase == Phase.RUNNING) {
            if (mode == Mode.PARKOUR && parkourFinish != null) {
                if (tick % 10 == 0) spawnParkourGuidanceParticles(parkourLevel(server), tick);
                List<BlockPos> sequence = parkourCheckpointSequence();
                ServerLevel raceLevel = parkourLevel(server);
                for (UUID id : participants) {
                    ServerPlayer p = server.getPlayerList().getPlayer(id);
                    if (p == null) continue;
                    // A rogue portal/teleport must never strand a racer in
                    // another dimension: yank them back to their checkpoint.
                    if (!p.level().dimension().equals(raceLevel.dimension())) {
                        resetParkourToCheckpoint(raceLevel, p);
                        continue;
                    }
                    // Elytra/Hang Glider shortcuts are not part of the race.
                    if (p.isFallFlying()) {
                        p.stopFallFlying();
                        p.sendSystemMessage(Component.literal("[Parkour] Gliding/elytra is disabled on the course!")
                                .withStyle(ChatFormatting.RED), true);
                    }
                    // Effect pads and red-concrete/magma hazards.  A hazard
                    // jump already resets the player, so skip the fall check.
                    if (applyParkourPadEffects(p)) continue;
                    int idx = parkourCheckpointIndex.getOrDefault(id, -1);
                    int threshold = parkourFallThreshold(idx);
                    boolean inHazard = activeParkourCourse != null
                            && ((activeParkourCourse.resetOnLava() && p.isInLava())
                                || (activeParkourCourse.resetOnWater() && p.isInWater()));
                    // Fall / hazard recovery: back to the last checkpoint (or spawn).
                    if (p.getY() < threshold || inHazard) {
                        resetParkourToCheckpoint(raceLevel, p);
                        continue;
                    }
                    // Strictly sequential, forward-only checkpoint detection:
                    // only the very next unchecked pad advances progress, so a
                    // racer cannot skip ahead to a later gate.
                    int nextIndex = idx + 1;
                    if (nextIndex >= 0 && nextIndex < sequence.size()) {
                        BlockPos cp = sequence.get(nextIndex);
                        if (ParkourCourse.isAtCheckpoint(p.getX(), p.getY(), p.getZ(), cp)) {
                            parkourCheckpointIndex.put(id, nextIndex);
                            parkourCheckpoints.put(id, cp);
                            parkourCheckpointReachedTick.put(id, tick);
                            parkourBestDistanceToNext.put(id, Double.MAX_VALUE);
                            Set<BlockPos> reached = parkourReachedCheckpoints
                                    .computeIfAbsent(id, k -> new HashSet<>());
                            reached.add(cp.immutable());
                            parkourLevel(server).playSound(null, p.blockPosition(),
                                    SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, 1.2f);
                            p.sendSystemMessage(Component.literal("[Parkour] Checkpoint "
                                            + (nextIndex + 1) + "/" + sequence.size() + " reached!")
                                    .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD), true);
                            idx = nextIndex;
                        }
                    }
                    updateParkourProgress(id, p, sequence);
                    double radius = activeParkourCourse != null
                            ? activeParkourCourse.finish().radius() : ParkourCourse.DEFAULT_FINISH_RADIUS;
                    int finalIndex = parkourCheckpointIndex.getOrDefault(id, -1);
                    boolean allCheckpointsReached = finalIndex == sequence.size() - 1;
                    if (isAtParkourFinish(p.blockPosition(), parkourFinish, radius)) {
                        if (allCheckpointsReached) {
                            double seconds = Math.max(0.0, (tick - parkourStartTick) / 20.0);
                            String courseName = activeParkourCourse != null
                                    ? activeParkourCourse.name() : "Parkour Sky Gauntlet";
                            // Never write a 0-checkpoint / practice run to the
                            // persistent leaderboard.
                            boolean validScoredRun = !sequence.isEmpty()
                                    && finalIndex == sequence.size() - 1;
                            if (validScoredRun) {
                                recordParkourBestScore(server, activeParkourCourseId(), p.getUUID(), seconds);
                            }
                            int medalShards = validScoredRun ? parkourMedalShards(seconds) : 0;
                            String medalLabel = validScoredRun ? parkourMedalLabel(seconds) : "";
                            pendingParkourMedalShards = medalShards;
                            pendingParkourMedalLabel = medalLabel;
                            pendingWinnerMetric = String.format(Locale.ROOT,
                                    "%.1fs on %s", seconds, courseName);
                            String medalSuffix = medalLabel.isEmpty()
                                    ? "" : " — " + medalLabel + " medal ("
                                            + medalShards + " Shard" + (medalShards == 1 ? "" : "s") + ")";
                            broadcast(server, p.getName().getString() + " finished " + courseName + " in "
                                    + String.format(Locale.ROOT, "%.1f", seconds) + "s!" + medalSuffix,
                                    ChatFormatting.GOLD);
                            awardWinner(server, p);
                            return;
                        }
                        if (tick % 20 == 0) {
                            int remaining = Math.max(0, sequence.size() - (finalIndex + 1));
                            p.sendSystemMessage(Component.literal("[Parkour] Reach every checkpoint in order before the finish! ("
                                            + remaining + " left)")
                                    .withStyle(ChatFormatting.YELLOW), true);
                        }
                    }
                }
            }
            if (mode == Mode.BUILD) {
                enforceBuildBounds(server, tick);
            }
            if (mode == Mode.PVP) {
                enforcePvpArenaBounds(server);
                updatePvpFreeze(server, tick);
                if (tick < pvpFreezeEndTick) return;
                // Solo test run: if the lone human died/disconnected while the
                // champion bot is still alive, end and clean up instead of
                // waiting for the full 5-minute timer.
                if (alivePvp.isEmpty()) {
                    awardWinner(server, null);
                    return;
                }
                if (soloPvpBotUuid != null) {
                    var bot = server.overworld().getEntity(soloPvpBotUuid);
                    if (bot == null || !bot.isAlive()) {
                        soloPvpBotUuid = null;
                        UUID winId = alivePvp.isEmpty() ? null : alivePvp.iterator().next();
                        awardWinner(server, winId != null ? server.getPlayerList().getPlayer(winId) : null);
                        return;
                    }
                } else if (alivePvp.size() <= 1) {
                    UUID winId = alivePvp.isEmpty() ? null : alivePvp.iterator().next();
                    ServerPlayer winner = winId != null ? server.getPlayerList().getPlayer(winId) : null;
                    awardWinner(server, winner);
                    return;
                }
            }
            if (mode == Mode.PVP_BRACKET) {
                tickBracket(server, tick);
                enforcePvpArenaBounds(server);
                return;
            }
            if (tick >= phaseEndTick) {
                if (mode == Mode.BUILD) {
                    phase = Phase.VOTING;
                    phaseEndTick = tick + RelicboundMod.CONFIG.buildVotingSeconds * 20L;
                    broadcast(server, "Time's up! Fly around and vote with /tourney vote <player> <1-5> (" + RelicboundMod.CONFIG.buildVotingSeconds + "s)!", ChatFormatting.GOLD);
                } else if (mode == Mode.PARKOUR) {
                    UUID progressWinner = pickParkourTimeoutWinner(
                            new ArrayList<>(participants), parkourCheckpointIndex,
                            parkourBestDistanceToNext, parkourCheckpointReachedTick,
                            parkourMovedPastStart);
                    if (progressWinner != null) {
                        int cp = parkourCheckpointIndex.getOrDefault(progressWinner, -1);
                        int total = parkourCheckpointSequence().size();
                        String progress = cp >= 0
                                ? "checkpoint " + (cp + 1) + "/" + total
                                : String.format(Locale.ROOT, "%.1f blocks from checkpoint 1",
                                        parkourBestDistanceToNext.getOrDefault(progressWinner,
                                                Double.MAX_VALUE));
                        pendingWinnerMetric = "furthest progress (" + progress + ")";
                        broadcast(server, "Time's up! " + nameOf(server, progressWinner)
                                + " wins by furthest progress (" + progress + ")!",
                                ChatFormatting.GOLD);
                        awardWinner(server, server.getPlayerList().getPlayer(progressWinner));
                    } else {
                        broadcast(server, mode.label + " ended in a draw — nobody made progress!",
                                ChatFormatting.GRAY);
                        creditFinished(server);
                        cancel(server);
                    }
                } else if (mode != Mode.PVP_BRACKET) {
                    broadcast(server, mode.label + " ended in a draw!", ChatFormatting.GRAY);
                    creditFinished(server);
                    cancel(server);
                }
            }
        } else if (phase == Phase.VOTING) {
            if (mode == Mode.BUILD) enforceBuildBounds(server, tick);
            if (tick >= phaseEndTick) {
                UUID best = null;
                int bestScore = 0;
                for (UUID id : matchParticipants) {
                    int sum = buildVotes.getOrDefault(id, Map.of()).values().stream().mapToInt(Integer::intValue).sum();
                    if (sum > bestScore) {
                        bestScore = sum;
                        best = id;
                    }
                }
                awardWinner(server, best != null ? server.getPlayerList().getPlayer(best) : null);
            }
        }
    }

    private void place(ServerLevel level, BlockPos pos, Block block) {
        BlockPos immutable = pos.immutable();
        // Remember the pre-arena block once, so cleanup restores the world
        // instead of carving holes in anything that was already there.
        if (!arenaPreviousStates.containsKey(immutable)) {
            arenaPreviousStates.put(immutable, level.getBlockState(immutable));
            BlockEntity be = level.getBlockEntity(immutable);
            arenaPreviousBlockEntities.put(immutable,
                    be != null ? be.saveWithFullMetadata(level.registryAccess()) : null);
        }
        level.setBlock(pos, block.defaultBlockState(), 3);
        placedArenaBlocks.add(immutable);
    }

    private void beginMatch(MinecraftServer server) {
        this.lastKnownServer = server;
        ServerLevel overworld = server.overworld();
        int y = RelicboundMod.CONFIG.arenaY;
        phase = Phase.RUNNING;
        boolean keepPrebuilt = arenaPrebuilt || parkourPrebuilt || buildPrebuilt;
        if (!keepPrebuilt) {
            placedArenaBlocks.clear();
            arenaPreviousStates.clear();
            arenaPreviousBlockEntities.clear();
            structureArenaPreviousStates.clear();
            structureArenaPreviousBlockEntities.clear();
            placedStructures.clear();
            arenaSpawn = null;
            setActiveArenaBounds(null, null);
            playerPlacedArenaBlocks.clear();
            parkourSpawnPoint = null;
            parkourFinishPoint = null;
            parkourCheckpointPositions.clear();
            parkourCheckpointInstances.clear();
            activeParkourCourse = null;
            parkourOrigin = null;
            parkourSpawnYaw = 0.0f;
            parkourSpawnPitch = 0.0f;
            arenaSpawnYaw = 0.0f;
            activeParkourLevel = null;
            activeCoursePlacedInDimension = false;
            prebuiltBuildPlotCenters.clear();
        }
        buildPlotCenters.clear();
        buildPlotRadii.clear();
        parkourCheckpoints.clear();
        parkourReachedCheckpoints.clear();
        parkourCheckpointIndex.clear();
        parkourResetCooldownTick.clear();
        parkourCheckpointReachedTick.clear();
        parkourBestDistanceToNext.clear();
        parkourMovedPastStart.clear();
        parkourCheckpoint = null;
        matchParticipants.clear();

        List<ServerPlayer> active = new ArrayList<>();
        for (UUID id : participants) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                PlayerSnapshot snapshot = new PlayerSnapshot(p);
                snapshots.put(id, snapshot);
                vault.put(server, p, snapshot);
                matchParticipants.add(id);
                active.add(p);
            }
        }
        if (!vault.save(server)) {
            broadcast(server, "Tournament aborted: the crash-safe inventory vault could not be written. Nothing was cleared.", ChatFormatting.RED);
            for (Map.Entry<UUID, PlayerSnapshot> entry : snapshots.entrySet()) {
                ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
                if (p != null) entry.getValue().restore(p, server);
                vault.remove(entry.getKey());
            }
            snapshots.clear();
            // The initial write failed; do not leave a previous on-disk vault
            // behind to be restored on the next boot.
            vault.save(server);
            cleanupArena(overworld);
            resetState();
            return;
        }
        for (ServerPlayer p : active) {
            // Drop the cursor reference before closeContainer/clearContent: the
            // stack itself is already preserved in the snapshot/vault. Letting
            // closeContainer drop it too would duplicate it.
            p.containerMenu.setCarried(ItemStack.EMPTY);
            // Any pre-match relic VFX/DoT (fissure, sanctuary, javelin) must not
            // linger into the arena.
            RelicboundMod.RELICS.onPlayerDeath(p);
            // Always clear the live inventory (Parkour included) so a match can
            // never duplicate items; the snapshot/vault restore is lossless.
            p.getInventory().clearContent();
            // The worn backpack is an attachment outside the inventory. Clear
            // it too, or match gear can be stored there and kept after restore.
            BackpackSupport.clearWorn(p);
            resetTransientState(p);
            // Fair match state: no pre-battle potions/hunger, restored after.
            p.removeAllEffects();
            p.setHealth(p.getMaxHealth());
            p.getFoodData().setFoodLevel(20);
            p.getFoodData().setSaturation(5.0f);
        }
        soloPvpBotUuid = null;
        DiscordEventWebhook.postTournamentStart(
                (grand ? "GRAND " : "") + mode.label,
                active.size() + " player" + (active.size() == 1 ? "" : "s"));

        if (mode == Mode.PVP || mode == Mode.PVP_BRACKET) {
            boolean usedStructure = arenaPrebuilt;
            arenaPrebuilt = false;
            if (!usedStructure) {
                arenaSpawn = null;
                usedStructure = tryPlaceStructureArena(overworld);
            }
            if (!usedStructure) {
                buildProceduralPvpArena(overworld,
                        RelicboundMod.CONFIG.arenaX, y, RelicboundMod.CONFIG.arenaZ);
                arenaSpawn = new BlockPos(RelicboundMod.CONFIG.arenaX, y + 1, RelicboundMod.CONFIG.arenaZ);
                setActiveArenaBounds(
                        new BlockPos(RelicboundMod.CONFIG.arenaX - 15, y, RelicboundMod.CONFIG.arenaZ - 15),
                        new Vec3i(31, 6, 31));
            }
            // Crash-safe marker first: players are teleported only after the
            // arena is fully recorded and can be cleaned up after a restart.
            saveArenaMarker(server);
            playerPlacedArenaBlocks.clear();

            if (mode == Mode.PVP) {
                phaseEndTick = server.getTickCount() + 5 * 60 * 20L;
                for (int i = 0; i < active.size(); i++) {
                    ServerPlayer p = active.get(i);
                    alivePvp.add(p.getUUID());
                    p.setGameMode(GameType.SURVIVAL);
                    teleportToArena(overworld, p, i, active.size());
                    applySelectedPvpKit(server, p);
                    p.getInventory().setSelectedSlot(0);
                }
                // Solo testing mode: spawn an armored Arena Champion Bot
                if (active.size() == 1) {
                    soloPvpBotUuid = spawnArenaChampionBot(overworld);
                }
                beginPvpFreeze(server, new ArrayList<>(alivePvp));
                broadcast(server, "PvP Arena started! Last player standing wins!", ChatFormatting.RED);
            } else {
                beginBracketMatch(server, overworld, active);
            }
        } else if (mode == Mode.PARKOUR) {
            boolean usedStructure = parkourPrebuilt;
            parkourPrebuilt = false;
            parkourStartTick = server.getTickCount();
            int parkourMinutes = Math.clamp(RelicboundMod.CONFIG.parkourDurationMinutes, 3, 30);
            phaseEndTick = server.getTickCount() + parkourMinutes * 60 * 20L;
            if (!usedStructure) {
                usedStructure = tryPlaceParkourStructure(overworld);
            }
            if (usedStructure) {
                parkourFinish = parkourFinishPoint;
                arenaSpawn = parkourSpawnPoint;
                if (activeParkourCourse != null) {
                    broadcast(server, "Parkour: " + activeParkourCourse.name()
                            + "! Reach the finish first!", ChatFormatting.GOLD);
                } else {
                    broadcast(server, "Parkour: follow the course to the finish. Checkpoints save your progress! (Inventory is kept safe)", ChatFormatting.GOLD);
                }
            } else {
                parkourSpawnPoint = buildProceduralParkour(overworld, RelicboundMod.CONFIG.parkourY);
                arenaSpawn = parkourSpawnPoint;
                activeParkourCourse = null;
                parkourOrigin = null;
                parkourSpawnYaw = 0.0f;
                parkourSpawnPitch = 0.0f;
                arenaSpawnYaw = 0.0f;
                activeParkourLevel = overworld;
                activeCoursePlacedInDimension = false;
                broadcast(server, "Parkour Sky Gauntlet started! 4 stages, 3 checkpoints, finish at the emerald gate! (Inventory is kept safe)", ChatFormatting.GOLD);
            }
            ServerLevel courseLevel = parkourLevel(server);
            // Record the course before the first teleport.
            saveArenaMarker(server);
            // Give the two reset tools AFTER the kit so they occupy slots 0/8.
            for (ServerPlayer p : active) {
                removeGliders(p);
                p.setGameMode(GameType.ADVENTURE);
                BlockPos spawn = parkourSpawnPoint != null ? parkourSpawnPoint : new BlockPos(0, y + 1, 0);
                courseLevel.getChunkAt(spawn);
                for (CheckpointInstance cp : parkourCheckpointInstances) {
                    courseLevel.getChunkAt(cp.pos());
                }
                if (parkourFinish != null) courseLevel.getChunkAt(parkourFinish);
                teleportToParkourSpot(p, courseLevel, spawn, parkourSpawnYaw, parkourSpawnPitch);
                // Optional TF2-style map needs its rocket-jump kit.
                if (activeParkourCourse == null
                        && RelicboundMod.CONFIG.parkourStructure != null
                        && RelicboundMod.CONFIG.parkourStructure.toLowerCase().contains("jump_orion")) {
                    p.getInventory().add(new ItemStack(Items.WIND_CHARGE, 64));
                    p.getInventory().add(new ItemStack(Items.MACE));
                }
                giveParkourTools(p);
            }
        } else if (mode == Mode.BUILD) {
            phaseEndTick = server.getTickCount() + RelicboundMod.CONFIG.buildChallengeMinutes * 60 * 20L;
            buildTheme = nextBuildTheme(server);
            boolean usedStructure = buildPrebuilt;
            buildPrebuilt = false;
            int spacing = Math.max(16, RelicboundMod.CONFIG.buildPlotSpacing);
            for (int i = 0; i < active.size(); i++) {
                ServerPlayer p = active.get(i);
                BlockPos center;
                if (usedStructure && i < prebuiltBuildPlotCenters.size()) {
                    center = prebuiltBuildPlotCenters.get(i);
                    buildPlotRadii.put(p.getUUID(), prebuiltBuildPlotRadius);
                } else {
                    int ox = RelicboundMod.CONFIG.arenaX + i * spacing;
                    int oz = RelicboundMod.CONFIG.arenaZ;
                    center = new BlockPos(ox, y, oz);
                    buildProceduralBuildPlot(overworld, ox, y, oz);
                    buildPlotRadii.put(p.getUUID(), 9);
                }
                buildPlotCenters.put(p.getUUID(), center);
            }
            // Record every plot before teleporting the first builder.
            saveArenaMarker(server);
            for (ServerPlayer p : active) {
                BlockPos center = buildPlotCenters.get(p.getUUID());
                if (center == null) continue;
                p.setGameMode(GameType.CREATIVE);
                GrimExemption.grant(p);
                p.teleportTo(overworld, center.getX() + 0.5, center.getY() + 1.5, center.getZ() + 0.5,
                        Set.of(), 0, 0, false);
                p.sendSystemMessage(Component.literal("[Build] Theme: '" + buildTheme + "'")
                        .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD), true);
            }
            broadcast(server, "Building Challenge started! Theme: '" + buildTheme + "' (" + RelicboundMod.CONFIG.buildChallengeMinutes + " mins)!", ChatFormatting.GREEN);
        }
        arenaPrebuilt = false;
        parkourPrebuilt = false;
        buildPrebuilt = false;
        saveArenaMarker(server);
    }

    private BlockPos buildProceduralParkour(ServerLevel level, int y) {
        parkourCheckpoint = null;
        parkourCheckpointPositions.clear();
        // Start platform
        placePlatform(level, 0, y, 0, 5, Blocks.DEEPSLATE_TILES, Blocks.GOLD_BLOCK);
        for (int[] c : new int[][]{{-2, -2}, {2, -2}, {-2, 2}, {2, 2}}) {
            place(level, new BlockPos(c[0], y + 1, c[1]), Blocks.DEEPSLATE_BRICKS);
            place(level, new BlockPos(c[0], y + 2, c[1]), Blocks.SEA_LANTERN);
        }

        // Stage 1: Deepslate + Quartz + a slime bounce
        // Every gap is <= 3 horizontal blocks (2 empty blocks) at a max +1 rise.
        placePlatform(level, 0, y, 5, 3, Blocks.DEEPSLATE_TILES, Blocks.QUARTZ_BLOCK);
        placePlatform(level, 1, y + 1, 10, 3, Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ);
        placePlatform(level, -1, y + 2, 15, 3, Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.GILDED_BLACKSTONE);
        placePlatform(level, 1, y + 2, 20, 3, Blocks.SLIME_BLOCK, Blocks.HONEY_BLOCK);
        placePlatform(level, 0, y + 3, 25, 3, Blocks.GOLD_BLOCK, Blocks.EMERALD_BLOCK);
        parkourCheckpointPositions.add(placeCheckpoint(level, 0, y + 3, 30));

        // Stage 2: Blackstone + Gold zigzag
        placePlatform(level, 1, y + 3, 35, 3, Blocks.BLACKSTONE, Blocks.POLISHED_BLACKSTONE);
        placePlatform(level, -1, y + 4, 40, 3, Blocks.POLISHED_BLACKSTONE, Blocks.GOLD_BLOCK);
        placePlatform(level, 1, y + 5, 45, 3, Blocks.GOLD_BLOCK, Blocks.GILDED_BLACKSTONE);
        placePlatform(level, -1, y + 5, 50, 3, Blocks.SLIME_BLOCK, Blocks.HONEY_BLOCK);
        placePlatform(level, 0, y + 6, 55, 3, Blocks.QUARTZ_BLOCK, Blocks.SMOOTH_QUARTZ);
        parkourCheckpointPositions.add(placeCheckpoint(level, 0, y + 6, 60));

        // Stage 3: Packed ice + Amethyst + Sea Lanterns
        placePlatform(level, 1, y + 6, 65, 3, Blocks.PACKED_ICE, Blocks.BLUE_ICE);
        placePlatform(level, -1, y + 7, 70, 3, Blocks.AMETHYST_BLOCK, Blocks.CALCITE);
        placePlatform(level, 1, y + 8, 75, 3, Blocks.SEA_LANTERN, Blocks.PRISMARINE);
        placePlatform(level, -1, y + 8, 80, 3, Blocks.AMETHYST_BLOCK, Blocks.CALCITE);
        placePlatform(level, 0, y + 9, 85, 3, Blocks.PACKED_ICE, Blocks.BLUE_ICE);
        parkourCheckpointPositions.add(placeCheckpoint(level, 0, y + 9, 90));

        // Stage 4: Prismarine precision + final ice jump
        placePlatform(level, 1, y + 9, 95, 3, Blocks.PRISMARINE, Blocks.DARK_PRISMARINE);
        placePlatform(level, -1, y + 10, 100, 3, Blocks.DARK_PRISMARINE, Blocks.PRISMARINE);
        placePlatform(level, 1, y + 11, 105, 3, Blocks.SEA_LANTERN, Blocks.PRISMARINE);
        placePlatform(level, -1, y + 11, 110, 3, Blocks.AMETHYST_BLOCK, Blocks.CALCITE);
        placePlatform(level, 0, y + 12, 115, 3, Blocks.PACKED_ICE, Blocks.BLUE_ICE);

        BlockPos finish = placeFinish(level, 0, y + 13, 121);
        parkourFinish = finish;
        parkourFinishPoint = finish;
        parkourCheckpointPositions.add(finish);
        return new BlockPos(0, y + 1, 0);
    }

    private void placePlatform(ServerLevel level, int cx, int y, int cz, int size, Block core, Block edge) {
        int half = size / 2;
        for (int x = cx - half; x <= cx + half; x++) {
            for (int z = cz - half; z <= cz + half; z++) {
                boolean border = Math.abs(x - cx) == half || Math.abs(z - cz) == half;
                place(level, new BlockPos(x, y, z), border ? edge : core);
            }
        }
    }

    private BlockPos placeCheckpoint(ServerLevel level, int cx, int y, int cz) {
        placePlatform(level, cx, y, cz, 5, Blocks.EMERALD_BLOCK, Blocks.GOLD_BLOCK);
        for (int[] c : new int[][]{{-2, -2}, {2, -2}, {-2, 2}, {2, 2}}) {
            place(level, new BlockPos(cx + c[0], y + 1, cz + c[1]), Blocks.DEEPSLATE_BRICKS);
            place(level, new BlockPos(cx + c[0], y + 2, cz + c[1]), Blocks.SEA_LANTERN);
        }
        return new BlockPos(cx, y + 1, cz);
    }

    private BlockPos placeFinish(ServerLevel level, int cx, int y, int cz) {
        placePlatform(level, cx, y, cz, 7, Blocks.DIAMOND_BLOCK, Blocks.GOLD_BLOCK);
        place(level, new BlockPos(cx, y, cz), Blocks.EMERALD_BLOCK);
        for (int[] c : new int[][]{{-3, -3}, {3, -3}, {-3, 3}, {3, 3}}) {
            place(level, new BlockPos(cx + c[0], y + 1, cz + c[1]), Blocks.DEEPSLATE_BRICKS);
            place(level, new BlockPos(cx + c[0], y + 2, cz + c[1]), Blocks.SEA_LANTERN);
            place(level, new BlockPos(cx + c[0], y + 3, cz + c[1]), Blocks.SEA_LANTERN);
        }
        for (int dx = -2; dx <= 2; dx++) {
            place(level, new BlockPos(cx + dx, y + 4, cz + 3), Blocks.GOLD_BLOCK);
        }
        return new BlockPos(cx, y + 1, cz);
    }

    private void buildProceduralBuildPlot(ServerLevel level, int ox, int y, int oz) {
        // Fallback framed 19x19 grass plot with stone brick border + corner glowstone pillars
        for (int x = ox - 9; x <= ox + 9; x++) {
            for (int z = oz - 9; z <= oz + 9; z++) {
                boolean border = Math.abs(x - ox) == 9 || Math.abs(z - oz) == 9;
                boolean corner = Math.abs(x - ox) == 9 && Math.abs(z - oz) == 9;
                BlockPos bp = new BlockPos(x, y, z);
                place(level, bp, border ? Blocks.STONE_BRICKS : Blocks.GRASS_BLOCK);
                if (corner) {
                    place(level, bp.above(1), Blocks.DEEPSLATE_BRICKS);
                    place(level, bp.above(2), Blocks.DEEPSLATE_BRICKS);
                    place(level, bp.above(3), Blocks.GLOWSTONE);
                }
            }
        }
    }

    private void buildProceduralPvpArena(ServerLevel level, int cx, int y, int cz) {
        // 31x31 Octagonal Colosseum with cover pillars, rim lighting & barrier walls
        for (int x = -15; x <= 15; x++) {
            for (int z = -15; z <= 15; z++) {
                int manhattan = Math.abs(x) + Math.abs(z);
                if (manhattan > 23) continue;
                BlockPos bp = new BlockPos(cx + x, y, cz + z);
                boolean rim = Math.abs(x) == 15 || Math.abs(z) == 15 || manhattan == 23;
                Block floor;
                if (x == 0 && z == 0) {
                    floor = Blocks.GOLD_BLOCK;
                } else if (x * x + z * z <= 16) {
                    floor = Blocks.QUARTZ_BLOCK;
                } else if (rim) {
                    floor = ((x + z) % 2 == 0) ? Blocks.GOLD_BLOCK : Blocks.GLOWSTONE;
                } else if (x == 0 || z == 0) {
                    floor = Blocks.POLISHED_DEEPSLATE;
                } else {
                    floor = Blocks.DEEPSLATE_TILES;
                }
                place(level, bp, floor);
                if (rim) {
                    place(level, bp.above(1), Blocks.DEEPSLATE_BRICKS);
                    place(level, bp.above(2), Blocks.BARRIER);
                    place(level, bp.above(3), Blocks.BARRIER);
                    place(level, bp.above(4), Blocks.BARRIER);
                }
            }
        }
        // 4 raised combat cover pillars with Sea Lantern caps
        int[][] pillars = {{6, 6}, {6, -6}, {-6, 6}, {-6, -6}};
        for (int[] c : pillars) {
            place(level, new BlockPos(cx + c[0], y + 1, cz + c[1]), Blocks.QUARTZ_PILLAR);
            place(level, new BlockPos(cx + c[0], y + 2, cz + c[1]), Blocks.QUARTZ_PILLAR);
            place(level, new BlockPos(cx + c[0], y + 3, cz + c[1]), Blocks.QUARTZ_PILLAR);
            place(level, new BlockPos(cx + c[0], y + 4, cz + c[1]), Blocks.SEA_LANTERN);
        }
    }

    /**
     * Places a bundled, themed arena structure from the MIT-licensed PVP Arena
     * pack. Falls back to the procedural colosseum if none are available.
     */
    private boolean tryPlaceStructureArena(ServerLevel level) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        if (!cfg.useStructureArenas || cfg.arenaStructures == null || cfg.arenaStructures.isEmpty()) return false;
        List<String> pool = new ArrayList<>(cfg.arenaStructures);
        Collections.shuffle(pool);
        for (String raw : pool) {
            if (tryPlaceStructureArena(level, raw)) return true;
        }
        return false;
    }

    private boolean tryPlaceStructureArena(ServerLevel level, String raw) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        StructureTemplate template = getStructureTemplate(level, raw);
        if (template == null) return false;
        Vec3i size = template.getSize();
        // Tall maps (ice.nbt is 43 blocks high) must never clip through the
        // world ceiling. Keep four blocks of headroom above the paste.
        int rawY = cfg.arenaY;
        int placeY = Math.min(rawY, level.getMaxY() - size.getY() - 4);
        placeY = Math.max(level.getMinY(), placeY);
        BlockPos min = new BlockPos(cfg.arenaX - size.getX() / 2, placeY, cfg.arenaZ - size.getZ() / 2);
        PlacedStructure placed = placeStructure(level, template, min);
        if (placed == null) return false;
        arenaSpawn = findArenaSpawn(level, placed.min(), size);
        setActiveArenaBounds(placed.min(), size);
        RelicboundMod.LOGGER.info("[Tourney] Placed structure arena {} at {} (spawn {})", raw, placed.min(), arenaSpawn);
        return true;
    }

    private StructureTemplate getStructureTemplate(ServerLevel level, String raw) {
        if (raw == null || raw.isBlank()) return null;
        Identifier id = Identifier.tryParse(raw);
        if (id == null) return null;
        return level.getServer().getStructureManager().get(id).orElse(null);
    }

    /** Force-loads every chunk covering the inclusive [min..max] box. */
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

    /** Records the pre-existing blocks, places the template, and tracks it for cleanup. */
    private PlacedStructure placeStructure(ServerLevel level, StructureTemplate template, BlockPos min) {
        Vec3i size = template.getSize();
        if (size.getX() <= 0 || size.getY() <= 0 || size.getZ() <= 0) return null;
        BlockPos max = min.offset(size.getX() - 1, size.getY() - 1, size.getZ() - 1);
        // A player standing where the paste lands must be moved before any
        // block is written, or they get sealed inside/suffocated.
        evacuateBystanders(level, new AABB(min.getX(), min.getY(), min.getZ(),
                max.getX() + 1, max.getY() + 1, max.getZ() + 1));
        // Force-load every chunk the paste touches before reading old states;
        // an unloaded chunk would otherwise report air and lose terrain.
        preloadChunks(level, min, max);
        for (BlockPos p : BlockPos.betweenClosed(min, max)) {
            BlockState old = level.getBlockState(p);
            if (!old.isAir()) {
                BlockPos ip = p.immutable();
                structureArenaPreviousStates.put(ip, old);
                BlockEntity be = level.getBlockEntity(ip);
                structureArenaPreviousBlockEntities.put(ip,
                        be != null ? be.saveWithFullMetadata(level.registryAccess()) : null);
            }
        }
        StructurePlaceSettings settings = new StructurePlaceSettings()
                .setRotation(Rotation.NONE)
                .setMirror(Mirror.NONE)
                .setIgnoreEntities(false)
                .setKnownShape(true);
        boolean placed = template.placeInWorld(level, min, min, settings, level.getRandom(), PLACE_FLAGS);
        if (!placed) {
            restoreStructurePreviousStates(level);
            return null;
        }
        PlacedStructure result = new PlacedStructure(min.immutable(), size.getX(), size.getY(), size.getZ());
        placedStructures.add(result);
        return result;
    }

    private PlacedStructure placeStructure(ServerLevel level, String raw, BlockPos min) {
        StructureTemplate template = getStructureTemplate(level, raw);
        return template == null ? null : placeStructure(level, template, min);
    }

    private boolean tryPlaceParkourStructure(ServerLevel level) {
        return tryPlaceParkourStructure(level, null);
    }

    /**
     * Places a parkour map. With {@code requestedCourseId == null} a random
     * bundled course is picked (filtered by {@code cfg.parkourCourses} when it
     * is non-empty), falling back to the legacy configured structure. An
     * explicit id can be a courses.json id or a raw structure id for custom
     * hand-built maps.
     */
    private boolean tryPlaceParkourStructure(ServerLevel level, String requestedCourseId) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        if (!cfg.useStructureParkour) return false;

        if (requestedCourseId != null && !requestedCourseId.isBlank()) {
            ParkourCourse course = ParkourCourse.findById(requestedCourseId).orElse(null);
            if (course != null) {
                return tryApplyParkourCourse(level, course);
            }
            // Direct legacy structure id, e.g. "jump_orion" or "relicbound:parkour/jump_orion".
            return placeLegacyParkourStructure(level, legacyParkourStructureId(requestedCourseId));
        }

        List<ParkourCourse> candidates = new ArrayList<>(ParkourCourse.loadAll());
        if (cfg.parkourCourses != null && !cfg.parkourCourses.isEmpty()) {
            Set<String> wanted = new HashSet<>();
            for (String raw : cfg.parkourCourses) {
                if (raw != null && !raw.isBlank()) {
                    wanted.add(raw.trim().toLowerCase(Locale.ROOT));
                }
            }
            List<ParkourCourse> filtered = new ArrayList<>();
            for (ParkourCourse course : candidates) {
                if (wanted.contains(course.id().toLowerCase(Locale.ROOT))) filtered.add(course);
            }
            candidates = filtered;
        }
        Collections.shuffle(candidates);
        for (ParkourCourse course : candidates) {
            if (tryApplyParkourCourse(level, course)) return true;
        }
        if (cfg.parkourStructure != null && !cfg.parkourStructure.isBlank()) {
            return placeLegacyParkourStructure(level, cfg.parkourStructure);
        }
        return false;
    }

    /**
     * Places or activates one course. Preloaded Option 1 courses are never
     * pasted: they are used in place in {@code relicbound:parkour}. If that
     * dimension is unavailable, the optional fallback structure is pasted into
     * the supplied level as an emergency so a lean test world still works.
     */
    private boolean tryApplyParkourCourse(ServerLevel level, ParkourCourse course) {
        if (course.preloaded()) {
            ServerLevel parkour = resolveParkourLevel(level.getServer(), course);
            if (parkour.dimension().equals(PARKOUR_DIMENSION) && tryPreloadedCourse(parkour, course)) {
                return true;
            }
            RelicboundMod.LOGGER.warn(
                    "[Tourney] Preloaded parkour '{}' is unavailable in {}; using emergency fallback",
                    course.id(), course.dimension());
            if (course.fallbackStructure() != null && !course.fallbackStructure().isBlank()) {
                return placeLegacyParkourStructure(level, course.fallbackStructure());
            }
            return false;
        }
        StructureTemplate template = getStructureTemplate(level, course.structure());
        if (template == null) {
            RelicboundMod.LOGGER.warn("[Tourney] Skipping parkour course '{}': structure {} is missing",
                    course.id(), course.structure());
            return false;
        }
        return placeParkourCourse(level, course, template);
    }

    /**
     * Option 1: the course already exists in the custom dimension. Load its
     * spawn chunk, verify solid ground, and apply the absolute metadata with a
     * zero paste origin. No block is ever written.
     */
    private boolean tryPreloadedCourse(ServerLevel level, ParkourCourse course) {
        if (level == null || !level.dimension().equals(PARKOUR_DIMENSION)) return false;
        BlockPos spawn = new BlockPos(course.spawn().x(), course.spawn().y(), course.spawn().z());
        level.getChunkAt(spawn);
        BlockState ground = level.getBlockState(spawn.below());
        if (ground.isAir()) {
            RelicboundMod.LOGGER.warn(
                    "[Tourney] Preloaded parkour '{}': no ground under spawn {} in {}",
                    course.id(), spawn, course.dimension());
            return false;
        }
        applyParkourCourse(course, BlockPos.ZERO, level);
        activeCoursePlacedInDimension = true;
        RelicboundMod.LOGGER.info(
                "[Tourney] Parkour '{}' ready in {} (spawn {}, finish {}, {} checkpoints, zero paste)",
                course.name(), course.dimension(), parkourSpawnPoint, parkourFinishPoint,
                parkourCheckpointInstances.size());
        return true;
    }

    /** Safe origin for a parkour paste that can never clip the world ceiling. */
    private BlockPos parkourMinFor(ServerLevel level, Vec3i size) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        // Level.getMaxY() is inclusive in 26.2 (minY + height - 1), so this
        // leaves two blocks of headroom above the tallest map.
        int maxSafeY = Math.max(150, level.getMaxY() - size.getY() - 2);
        int placeY = Math.min(cfg.parkourY, maxSafeY);
        return new BlockPos(cfg.parkourX - size.getX() / 2, placeY, cfg.parkourZ - size.getZ() / 2);
    }

    private boolean placeParkourCourse(ServerLevel level, ParkourCourse course, StructureTemplate template) {
        Vec3i size = template.getSize();
        BlockPos min = parkourMinFor(level, size);
        PlacedStructure placed = placeStructure(level, template, min);
        if (placed == null) return false;
        applyParkourCourse(course, placed.min(), level);
        RelicboundMod.LOGGER.info("[Tourney] Placed parkour course '{}' ({}) at {} (spawn {}, finish {}, {} checkpoints)",
                course.name(), course.structure(), placed.min(), parkourSpawnPoint, parkourFinishPoint,
                parkourCheckpointInstances.size());
        if (level.getServer() != null && phase != Phase.IDLE) {
            broadcast(level.getServer(), "Parkour: " + course.name() + "! Reach the finish first!", ChatFormatting.GOLD);
        }
        return true;
    }

    /** Converts a course's pads into world positions for the given origin/level. */
    private void applyParkourCourse(ParkourCourse course, BlockPos min, ServerLevel level) {
        parkourOrigin = min;
        activeParkourCourse = course;
        activeParkourLevel = level;
        parkourSpawnPoint = min.offset(course.spawn().x(), course.spawn().y(), course.spawn().z());
        parkourSpawnYaw = course.spawn().yaw();
        parkourSpawnPitch = course.spawn().pitch();
        arenaSpawnYaw = parkourSpawnYaw;
        parkourFinishPoint = min.offset(course.finish().x(), course.finish().y(), course.finish().z());
        parkourFinish = parkourFinishPoint;
        arenaSpawn = parkourSpawnPoint;
        parkourCheckpointInstances.clear();
        parkourCheckpointPositions.clear();
        for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
            BlockPos pos = min.offset(cp.x(), cp.y(), cp.z());
            parkourCheckpointInstances.add(new CheckpointInstance(pos, cp.yaw(), cp.fallBelowY()));
            parkourCheckpointPositions.add(pos);
        }
    }

    private boolean placeLegacyParkourStructure(ServerLevel level, String raw) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        StructureTemplate template = getStructureTemplate(level, raw);
        if (template == null) return false;
        Vec3i size = template.getSize();
        BlockPos min = parkourMinFor(level, size);
        PlacedStructure placed = placeStructure(level, template, min);
        if (placed == null) return false;
        activeParkourCourse = null;
        parkourOrigin = null;
        parkourSpawnYaw = 0.0f;
        parkourSpawnPitch = 0.0f;
        arenaSpawnYaw = 0.0f;
        activeParkourLevel = level;
        activeCoursePlacedInDimension = false;
        parkourSpawnPoint = parseRelative(cfg.parkourSpawn, min);
        parkourFinishPoint = parseRelative(cfg.parkourFinish, min);
        if (parkourSpawnPoint == null) {
            parkourSpawnPoint = min.offset(size.getX() / 2, 1, size.getZ() / 2);
        }
        if (parkourFinishPoint == null) {
            parkourFinishPoint = min.offset(size.getX() / 2, 1, Math.max(1, size.getZ() - 4));
        }
        parkourFinish = parkourFinishPoint;
        arenaSpawn = parkourSpawnPoint;
        parkourCheckpointInstances.clear();
        parkourCheckpointPositions.clear();
        for (String entry : cfg.parkourCheckpoints) {
            BlockPos p = parseRelative(entry, min);
            if (p != null) parkourCheckpointPositions.add(p);
        }
        RelicboundMod.LOGGER.info("[Tourney] Placed legacy parkour structure {} at {} (spawn {}, finish {}, {} checkpoints)",
                raw, min, parkourSpawnPoint, parkourFinishPoint, parkourCheckpointPositions.size());
        return true;
    }

    private static String legacyParkourStructureId(String raw) {
        return raw.contains(":") ? raw : "relicbound:parkour/" + raw;
    }

    private boolean isKnownParkourCourse(ServerLevel level, String courseId) {
        if (ParkourCourse.findById(courseId).isPresent()) return true;
        return getStructureTemplate(level, legacyParkourStructureId(courseId)) != null;
    }

    private boolean tryPlaceBuildPlots(ServerLevel level) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        if (!cfg.useStructureBuildPlots) return false;
        StructureTemplate template = getStructureTemplate(level, cfg.buildPlotStructure);
        if (template == null) return false;
        Vec3i size = template.getSize();
        prebuiltBuildPlotCenters.clear();
        // Protection must match the actual template footprint for both
        // participants and non-participants.
        prebuiltBuildPlotRadius = (int) Math.ceil(Math.max(size.getX(), size.getZ()) / 2.0);
        int slots = Math.max(1, cfg.buildPlotSlots);
        for (int i = 0; i < slots; i++) {
            int ox = cfg.arenaX + i * cfg.buildPlotSpacing;
            int oz = cfg.arenaZ;
            BlockPos min = new BlockPos(ox - size.getX() / 2, cfg.arenaY, oz - size.getZ() / 2);
            PlacedStructure placed = placeStructure(level, template, min);
            if (placed == null) return false;
            prebuiltBuildPlotCenters.add(new BlockPos(ox, cfg.arenaY, oz));
        }
        RelicboundMod.LOGGER.info("[Tourney] Placed {} build plot structure(s) ({}x{}x{})",
                prebuiltBuildPlotCenters.size(), size.getX(), size.getY(), size.getZ());
        return true;
    }

    private BlockPos parseRelative(String value, BlockPos origin) {
        if (value == null) return null;
        String[] parts = value.split(",");
        if (parts.length != 3) return null;
        try {
            return origin.offset(Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()), Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** OP preview helper: place a specific arena without starting a match. */
    public boolean placeArenaForPreview(MinecraftServer server, String raw) {
        if (phase != Phase.IDLE) return false;
        ServerLevel level = server.overworld();
        cleanupArena(level);
        boolean ok = tryPlaceStructureArena(level, raw);
        if (ok) saveArenaMarker(server);
        return ok;
    }

    public boolean hasPlacedArena() {
        return arenaSpawn != null || !placedStructures.isEmpty() || !placedArenaBlocks.isEmpty();
    }

    /**
     * OP preview helper: places a specific course (or a random one when
     * {@code courseId} is null) without starting a match. Returns the display
     * name of the placed map, the procedural fallback name, or {@code null}
     * when a tournament is running or the requested course is unknown.
     */
    public String previewParkourCourse(MinecraftServer server, String courseId) {
        if (phase != Phase.IDLE) return null;
        ServerLevel level = server.overworld();
        boolean explicit = courseId != null && !courseId.isBlank();
        if (explicit && !isKnownParkourCourse(level, courseId)) return null;
        cleanupArena(level);
        boolean structured = tryPlaceParkourStructure(level, courseId);
        if (!structured && !explicit) {
            parkourSpawnPoint = buildProceduralParkour(level, RelicboundMod.CONFIG.parkourY);
            parkourFinish = parkourFinishPoint;
            arenaSpawn = parkourSpawnPoint;
            parkourSpawnYaw = 0.0f;
            parkourSpawnPitch = 0.0f;
            arenaSpawnYaw = 0.0f;
            activeParkourCourse = null;
            parkourOrigin = null;
            activeParkourLevel = level;
            activeCoursePlacedInDimension = false;
            saveArenaMarker(server);
            return "Sky Gauntlet (Procedural)";
        }
        saveArenaMarker(server);
        if (!structured) return null;
        return activeParkourCourse != null ? activeParkourCourse.name() : "Structure Parkour";
    }

    /** OP preview helper: places a random structure course, or the procedural fallback. */
    public boolean previewParkour(MinecraftServer server) {
        return previewParkourCourse(server, null) != null;
    }

    public void loadVault(MinecraftServer server) {
        this.lastKnownServer = server;
        this.leaderboardsLoaded = false;
        loadLeaderboards(server);
        vault.load(server);
        loadPreviewSnapshots(server);
    }

    public void restoreVaultOnJoin(MinecraftServer server, ServerPlayer player) {
        vault.restorePending(server, player);
        recoverPersistedPreviewSnapshot(server, player);
    }

    public String vaultSelfTest(MinecraftServer server) {
        return vault.selfTest(server);
    }

    public Collection<TournamentVault.SavedPlayer> vaultEntries() {
        return vault.entries();
    }

    public List<String> structureSelfTest(MinecraftServer server) {
        List<String> out = new ArrayList<>();
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        ServerLevel customParkour = server.getLevel(PARKOUR_DIMENSION);
        out.add((customParkour != null ? "PASS" : "SKIP")
                + " parkour dimension " + PARKOUR_DIMENSION.identifier()
                + (customParkour != null ? " loaded" : " not loaded (install server/parkour-world regions)"));
        if (cfg.useStructureArenas && cfg.arenaStructures != null) {
            for (String raw : cfg.arenaStructures) out.add(checkStructure(server, raw, "PvP arena"));
        }
        if (cfg.useStructureParkour) {
            List<ParkourCourse> courses = ParkourCourse.loadAll();
            if (courses.isEmpty()) {
                if (cfg.parkourStructure != null && !cfg.parkourStructure.isBlank()) {
                    out.add(checkStructure(server, cfg.parkourStructure, "Parkour"));
                } else {
                    out.add("SKIP Parkour (no courses.json and no legacy structure configured)");
                }
            } else {
                for (ParkourCourse course : courses) out.add(checkParkourCourse(server, course));
            }
        }
        if (cfg.useStructureBuildPlots) out.add(checkStructure(server, cfg.buildPlotStructure, "Build plot"));
        return out;
    }

    /** Validates one courses.json map against its bundled NBT template. */
    private String checkParkourCourse(MinecraftServer server, ParkourCourse course) {
        String label = "Parkour '" + course.name() + "'";
        if (course.preloaded()) {
            ServerLevel level = resolveParkourLevel(server, course);
            if (!level.dimension().equals(PARKOUR_DIMENSION)) {
                String fallback = course.fallbackStructure();
                if (fallback != null && !fallback.isBlank()) {
                    return checkStructure(server, fallback,
                            "Parkour fallback '" + course.id() + "' (preloaded dim not loaded)");
                }
                return "SKIP " + label + " (preloaded " + course.dimension()
                        + " not loaded; run server/install-parkour-dimension.sh)";
            }
            BlockPos spawn = new BlockPos(course.spawn().x(), course.spawn().y(), course.spawn().z());
            level.getChunkAt(spawn);
            if (level.getBlockState(spawn.below()).isAir()) {
                return "FAIL " + label + " (no ground under preloaded spawn " + spawn + ")";
            }
            for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
                BlockPos pos = new BlockPos(cp.x(), cp.y(), cp.z());
                level.getChunkAt(pos);
                if (level.getBlockState(pos.below()).isAir()) {
                    return "FAIL " + label + " (no ground under checkpoint " + pos + ")";
                }
            }
            BlockPos finish = new BlockPos(course.finish().x(), course.finish().y(), course.finish().z());
            level.getChunkAt(finish);
            if (level.getBlockState(finish.below()).isAir()) {
                return "FAIL " + label + " (no ground under finish " + finish + ")";
            }
            return "PASS " + label + " (preloaded in " + course.dimension() + ", spawn "
                    + spawn + ", " + course.checkpoints().size() + " checkpoints, finish " + finish + ")";
        }
        label = label + " " + course.structure();
        StructureTemplate template = getStructureTemplate(server.overworld(), course.structure());
        if (template == null) return "FAIL " + label + " (missing)";
        Vec3i size = template.getSize();
        if (size.getY() > 135) {
            return "FAIL " + label + " (too tall: " + size.getY() + " > 135)";
        }
        if (!insideCourse(course.spawn().x(), course.spawn().y(), course.spawn().z(), size)) {
            return "FAIL " + label + " (spawn outside structure)";
        }
        for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
            if (!insideCourse(cp.x(), cp.y(), cp.z(), size)) {
                return "FAIL " + label + " (checkpoint outside structure)";
            }
        }
        if (!insideCourse(course.finish().x(), course.finish().y(), course.finish().z(), size)) {
            return "FAIL " + label + " (finish outside structure)";
        }
        return "PASS " + label + " (" + size.getX() + "x" + size.getY() + "x" + size.getZ()
                + ", " + course.checkpoints().size() + " checkpoints)";
    }

    private static boolean insideCourse(int x, int y, int z, Vec3i size) {
        return x >= 0 && x < size.getX()
                && y >= 0 && y < size.getY()
                && z >= 0 && z < size.getZ();
    }

    private String checkStructure(MinecraftServer server, String raw, String label) {
        StructureTemplate template = getStructureTemplate(server.overworld(), raw);
        if (template == null) return "FAIL " + label + " " + raw + " (missing)";
        Vec3i size = template.getSize();
        return "PASS " + label + " " + raw + " (" + size.getX() + "x" + size.getY() + "x" + size.getZ() + ")";
    }

    private void restoreStructurePreviousStates(ServerLevel level) {
        List<Map.Entry<BlockPos, BlockState>> entries =
                new ArrayList<>(structureArenaPreviousStates.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getKey().getY(), a.getKey().getY()));
        for (Map.Entry<BlockPos, BlockState> e : entries) {
            level.setBlock(e.getKey(), e.getValue(), CLEAR_FLAGS);
            CompoundTag tag = structureArenaPreviousBlockEntities.get(e.getKey());
            if (tag != null) {
                BlockEntity be = BlockEntity.loadStatic(e.getKey(), e.getValue(), tag, level.registryAccess());
                if (be != null) level.setBlockEntity(be);
            }
        }
        structureArenaPreviousStates.clear();
        structureArenaPreviousBlockEntities.clear();
    }

    /**
     * Finds the most common walkable floor level near the arena centre and
     * returns the air block above it. This keeps structure arenas spawnable
     * without hard-coding each map's internal height.
     */
    private BlockPos findArenaSpawn(ServerLevel level, BlockPos min, Vec3i size) {
        int cx = min.getX() + size.getX() / 2;
        int cz = min.getZ() + size.getZ() / 2;
        BlockPos center = new BlockPos(cx, min.getY(), cz);
        Map<Integer, Integer> yCounts = new HashMap<>();
        Map<Integer, BlockPos> examples = new HashMap<>();
        for (int dx = -6; dx <= 6; dx++) {
            for (int dz = -6; dz <= 6; dz++) {
                for (int y = min.getY(); y < min.getY() + size.getY() - 2; y++) {
                    BlockPos p = new BlockPos(cx + dx, y, cz + dz);
                    BlockState s = level.getBlockState(p);
                    if (!s.isAir() && s.blocksMotion()
                            && level.getBlockState(p.above()).isAir()
                            && level.getBlockState(p.above(2)).isAir()) {
                        yCounts.merge(y, 1, Integer::sum);
                        BlockPos candidate = p.above();
                        BlockPos previous = examples.get(y);
                        if (previous == null || candidate.distSqr(center) < previous.distSqr(center)) {
                            examples.put(y, candidate);
                        }
                        break;
                    }
                }
            }
        }
        if (yCounts.isEmpty()) {
            return new BlockPos(cx, min.getY() + Math.max(1, size.getY() / 2), cz);
        }
        int bestY = yCounts.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        return examples.getOrDefault(bestY, new BlockPos(cx, bestY + 1, cz));
    }

    private BlockPos findSafeSpawnNear(ServerLevel level, BlockPos fallback, int x, int y, int z) {
        for (int dy = 3; dy >= -4; dy--) {
            BlockPos p = new BlockPos(x, y + dy, z);
            BlockState s = level.getBlockState(p);
            if (!s.isAir() && s.blocksMotion()
                    && level.getBlockState(p.above()).isAir()
                    && level.getBlockState(p.above(2)).isAir()) {
                return p.above();
            }
        }
        return fallback != null ? fallback : new BlockPos(x, y, z);
    }

    private void teleportToArena(ServerLevel level, ServerPlayer p, int index, int total) {
        BlockPos base = arenaSpawn != null ? arenaSpawn
                : new BlockPos(RelicboundMod.CONFIG.arenaX, RelicboundMod.CONFIG.arenaY + 1, RelicboundMod.CONFIG.arenaZ);
        double ang = (2 * Math.PI * index) / Math.max(1, total);
        int x = base.getX() + (int) Math.round(Math.cos(ang) * 4.0);
        int z = base.getZ() + (int) Math.round(Math.sin(ang) * 4.0);
        BlockPos spawn = findSafeSpawnNear(level, base, x, base.getY(), z);
        GrimExemption.grant(p);
        p.teleportTo(level, spawn.getX() + 0.5, spawn.getY() + 0.5, spawn.getZ() + 0.5,
                Set.of(), p.getYRot(), p.getXRot(), false);
    }

    /** Parkour is on foot: temporarily pull Hang Glider items; the snapshot restores them. */
    private void removeGliders(ServerPlayer p) {
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            ItemStack s = p.getInventory().getItem(i);
            if (s.isEmpty()) continue;
            Identifier id = BuiltInRegistries.ITEM.getKey(s.getItem());
            if (id.getNamespace().equals("hangglider")
                    && (id.getPath().equals("hang_glider") || id.getPath().equals("reinforced_hang_glider"))) {
                p.getInventory().setItem(i, ItemStack.EMPTY);
            }
        }
    }

    public boolean declareWinner(MinecraftServer server, ServerPlayer winner) {
        if (phase != Phase.RUNNING && phase != Phase.VOTING) return false;
        pendingWinnerMetric = "declared by staff";
        awardWinner(server, winner);
        return true;
    }

    public boolean onPlayerWouldDie(MinecraftServer server, ServerPlayer p) {
        return onPlayerWouldDie(server, p, null);
    }

    /**
     * Cancels real deaths for active tournament modes. Parkour/Build players
     * are healed and sent back to their checkpoint/plot; PvP players are
     * eliminated and restored from their snapshot.
     */
    public boolean onPlayerWouldDie(MinecraftServer server, ServerPlayer p, net.minecraft.world.damagesource.DamageSource source) {
        if (p == null || phase == Phase.IDLE || phase == Phase.SIGNUP) return false;

        // Build/Voting deaths are always cancelled: there is no combat, real
        // death would drop Creative/build gear outside the containment rules.
        if (phase == Phase.VOTING) {
            if (mode != Mode.BUILD || !participants.contains(p.getUUID())) return false;
            p.setHealth(p.getMaxHealth());
            resetTransientState(p);
            BlockPos center = buildPlotCenters.get(p.getUUID());
            if (center != null) {
                GrimExemption.grant(p);
                p.teleportTo(server.overworld(), center.getX() + 0.5, center.getY() + 1.5, center.getZ() + 0.5,
                        Set.of(), 0, 0, false);
            }
            p.sendSystemMessage(Component.literal("[Tourney] You died — returned to your build plot.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return true;
        }
        if (phase != Phase.RUNNING) return false;

        // Countdown grace: a frozen fighter can never be eliminated before
        // FIGHT! is announced, even if an unguarded damage path slips through.
        if (isPvpMode() && isFighterFrozen(p.getUUID())) {
            p.setHealth(p.getMaxHealth());
            GrimExemption.grant(p);
            p.setDeltaMovement(Vec3.ZERO);
            return true;
        }

        if (mode == Mode.PVP_BRACKET) {
            return handleBracketDeath(server, p, source);
        }

        if (mode == Mode.PVP) {
            if (!alivePvp.remove(p.getUUID())) return false;
            // Credit the killer while the victim's inventory (and any carried
            // relic) is still present, before the snapshot restore.
            if (source != null && source.getEntity() instanceof ServerPlayer killer
                    && !killer.getUUID().equals(p.getUUID())) {
                RelicboundMod.RELICS.onEntityKilled(killer, p);
            }
            PlayerSnapshot snap = snapshots.remove(p.getUUID());
            if (snap != null) {
                snap.restore(p, server);
                // The death is cancelled, so the normal ALLOW_DEATH path never
                // runs onPlayerDeath; clear match VFX/DoT state explicitly.
                RelicboundMod.RELICS.onPlayerDeath(p);
                vault.remove(p.getUUID());
                vault.save(server);
            }
            participants.remove(p.getUUID());
            matchParticipants.remove(p.getUUID());
            RelicboundMod.QUESTS.onTournamentFinished(p);
            broadcast(server, p.getName().getString() + " was eliminated from the PvP Arena!", ChatFormatting.YELLOW);
            return true; // cancel real death
        }

        if (mode == Mode.PARKOUR) {
            if (!participants.contains(p.getUUID())) return false;
            p.setHealth(p.getMaxHealth());
            resetTransientState(p);
            resetParkourToCheckpoint(parkourLevel(server), p);
            return true; // cancel real death
        }

        if (mode == Mode.BUILD) {
            if (!participants.contains(p.getUUID())) return false;
            p.setHealth(p.getMaxHealth());
            resetTransientState(p);
            BlockPos center = buildPlotCenters.get(p.getUUID());
            if (center != null) {
                GrimExemption.grant(p);
                p.teleportTo(server.overworld(), center.getX() + 0.5, center.getY() + 1.5, center.getZ() + 0.5,
                        Set.of(), 0, 0, false);
            }
            p.sendSystemMessage(Component.literal("[Tourney] You died — returned to your build plot.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return true; // cancel real death
        }

        return false;
    }

    // ------------------------------------------------------------------
    // PvP kits, freeze countdown and damage gate
    // ------------------------------------------------------------------

    private static String normalizePvpKitId(Mode m, String kit) {
        if (m == Mode.PVP_BRACKET) {
            return kit == null || kit.isBlank() ? "sword" : kit.trim().toLowerCase(Locale.ROOT);
        }
        if (m == Mode.PVP) {
            return kit == null || kit.isBlank() ? "iron" : kit.trim().toLowerCase(Locale.ROOT);
        }
        return kit == null ? "" : kit.trim();
    }

    /**
     * Applies the selected duel kit through {@code RelicboundMod.DUELS}
     * (added by the duels module) and falls back to the classic iron loadout
     * when the kit is unknown, unavailable, or explicitly "iron".
     */
    private void applySelectedPvpKit(MinecraftServer server, ServerPlayer p) {
        String kit = selectedPvpKitId;
        if (kit != null && !kit.isBlank() && !"iron".equalsIgnoreCase(kit)
                && RelicboundMod.DUELS != null
                && RelicboundMod.DUELS.applyKitToPlayer(server, p, kit)) {
            p.getInventory().setSelectedSlot(0);
            return;
        }
        applyClassicIronKit(p);
    }

    /** The original PvP loadout, kept as the deterministic fallback kit. */
    private static void applyClassicIronKit(ServerPlayer p) {
        p.getInventory().add(new ItemStack(Items.IRON_SWORD));
        p.getInventory().add(new ItemStack(Items.BOW));
        p.getInventory().add(new ItemStack(Items.ARROW, 16));
        p.getInventory().add(new ItemStack(Items.GOLDEN_APPLE, 2));
        p.getInventory().setItem(36, new ItemStack(Items.IRON_BOOTS));
        p.getInventory().setItem(37, new ItemStack(Items.IRON_LEGGINGS));
        p.getInventory().setItem(38, new ItemStack(Items.IRON_CHESTPLATE));
        p.getInventory().setItem(39, new ItemStack(Items.IRON_HELMET));
        p.getInventory().setSelectedSlot(0);
    }

    private UUID spawnArenaChampionBot(ServerLevel overworld) {
        BlockPos base = arenaSpawn != null ? arenaSpawn : getArenaOrigin();
        BlockPos botPos = findSafeSpawnNear(overworld, base,
                base.getX() - 8, base.getY(), base.getZ());
        var bot = net.minecraft.world.entity.EntityTypes.ZOMBIE.create(
                overworld, net.minecraft.world.entity.EntitySpawnReason.EVENT);
        if (bot == null) return null;
        bot.setPos(botPos.getX() + 0.5, botPos.getY() + 0.5, botPos.getZ() + 0.5);
        bot.setCustomName(Component.literal("ARENA CHAMPION BOT")
                .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
        bot.setCustomNameVisible(true);
        bot.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, new ItemStack(Items.IRON_SWORD));
        bot.setItemSlot(net.minecraft.world.entity.EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
        bot.setItemSlot(net.minecraft.world.entity.EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
        overworld.addFreshEntity(bot);
        return bot.getUUID();
    }

    private void beginPvpFreeze(MinecraftServer server, Collection<UUID> fighters) {
        pvpFreezeEndTick = server.getTickCount() + PVP_FREEZE_TICKS;
        lastFreezeCountdownSecond = -1;
        pvpFightAnnounced = false;
        pvpFreezeAnchors.clear();
        for (UUID id : fighters) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                pvpFreezeAnchors.put(id, p.position());
                GrimExemption.grant(p);
            }
        }
    }

    private void updatePvpFreeze(MinecraftServer server, long tick) {
        if (pvpFreezeEndTick <= 0) return;
        if (tick < pvpFreezeEndTick) {
            int seconds = (int) Math.ceil((pvpFreezeEndTick - tick) / 20.0);
            seconds = Math.max(1, seconds);
            if (seconds != lastFreezeCountdownSecond) {
                lastFreezeCountdownSecond = seconds;
                Component msg = Component.literal(String.valueOf(seconds))
                        .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);
                for (UUID id : alivePvp) {
                    ServerPlayer p = server.getPlayerList().getPlayer(id);
                    if (p != null) p.sendSystemMessage(msg, true);
                }
            }
            freezeFighters(server);
            return;
        }
        if (!pvpFightAnnounced) {
            pvpFightAnnounced = true;
            pvpFreezeEndTick = 0;
            pvpFreezeAnchors.clear();
            if (mode == Mode.PVP_BRACKET) {
                // The 3-minute clock starts at FIGHT!, not during the countdown.
                boutEndTick = tick + BOUT_MAX_TICKS;
            }
            Component fight = Component.literal("FIGHT!")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD);
            for (UUID id : alivePvp) {
                ServerPlayer p = server.getPlayerList().getPlayer(id);
                if (p != null) {
                    p.sendSystemMessage(fight, true);
                    GrimExemption.grant(p);
                }
                releaseBracketFighter(server, id);
            }
        }
    }

    private void freezeFighters(MinecraftServer server) {
        for (Map.Entry<UUID, Vec3> entry : pvpFreezeAnchors.entrySet()) {
            if (entry.getKey().equals(soloPvpBotUuid)) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
            if (p == null) continue;
            GrimExemption.grant(p);
            p.setDeltaMovement(Vec3.ZERO);
            p.resetFallDistance();
            Vec3 anchor = entry.getValue();
            if (p.position().distanceToSqr(anchor) > 0.04) {
                p.teleportTo((ServerLevel) p.level(), anchor.x, anchor.y, anchor.z,
                        Set.of(), p.getYRot(), p.getXRot(), false);
            }
        }
    }

    private void releaseBracketFighter(MinecraftServer server, UUID id) {
        if (id == null || !id.equals(soloPvpBotUuid)) return;
        var entity = server.overworld().getEntity(id);
        if (entity != null) {
            entity.setInvulnerable(false);
            if (entity instanceof Mob mob) mob.setNoAi(false);
        }
    }

    /** True while the player must not move or deal/take PvP damage. */
    public boolean isFighterFrozen(UUID id) {
        if (id == null) return false;
        if (lastKnownTick >= pvpFreezeEndTick) return false;
        if (phase != Phase.RUNNING || !isPvpMode()) return false;
        if (alivePvp.contains(id)) return true;
        return bracket != null && bracket.currentBout() != null
                && bracket.currentBout().contains(id);
    }

    /**
     * Wave 2 wires the ALLOW_DAMAGE event to this gate. Damage between two
     * fighters is suppressed during the 5-second countdown.
     */
    public boolean shouldBlockPvpDamage(ServerPlayer victim,
                                        net.minecraft.world.damagesource.DamageSource source) {
        if (victim == null || phase != Phase.RUNNING || !isPvpMode()) return false;
        if (isFighterFrozen(victim.getUUID())) return true;
        return source != null && source.getEntity() instanceof ServerPlayer attacker
                && isFighterFrozen(attacker.getUUID());
    }

    /**
     * AttackEntityCallback gate for PvP tournaments. Outsiders cannot hit a
     * fighter, frozen fighters cannot swing, and bracket fighters may only hit
     * their current opponent.
     */
    public InteractionResult onAttackEntity(ServerPlayer attacker,
                                            net.minecraft.world.entity.Entity target) {
        if (attacker == null) return InteractionResult.PASS;
        // Two-way outsider protection for non-combat modes: Build/Parkour
        // participants cannot hit outsiders, and outsiders cannot hit them.
        if ((phase == Phase.RUNNING || phase == Phase.VOTING)
                && (mode == Mode.BUILD || mode == Mode.PARKOUR)) {
            boolean attackerParticipant = isParticipant(attacker.getUUID());
            if (target instanceof ServerPlayer victim) {
                boolean victimParticipant = isParticipant(victim.getUUID());
                if (attackerParticipant && !victimParticipant) return InteractionResult.FAIL;
                if (!attackerParticipant && victimParticipant) return InteractionResult.FAIL;
            } else if (attackerParticipant && target != null) {
                // Participants also cannot strike mobs, pets, item frames or
                // vehicles owned by outsiders while contained in a plot/course.
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        }
        if (phase != Phase.RUNNING || !isPvpMode()) return InteractionResult.PASS;
        if (!isParticipant(attacker.getUUID())) {
            if (target instanceof ServerPlayer victim && isParticipant(victim.getUUID())) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        }
        if (isFighterFrozen(attacker.getUUID())) return InteractionResult.FAIL;
        if (target instanceof ServerPlayer victim) {
            if (!isParticipant(victim.getUUID())) return InteractionResult.FAIL;
            if (mode == Mode.PVP_BRACKET && bracket != null) {
                TournamentBracket.Bout bout = bracket.currentBout();
                if (bout != null
                        && bout.contains(attacker.getUUID())
                        && bout.contains(victim.getUUID())) {
                    return InteractionResult.PASS;
                }
                return InteractionResult.FAIL;
            }
        }
        return InteractionResult.PASS;
    }

    // ------------------------------------------------------------------
    // Build Challenge containment helpers
    // ------------------------------------------------------------------

    private void enforceBuildBounds(MinecraftServer server, long tick) {
        if (server == null || mode != Mode.BUILD) return;
        ServerLevel overworld = server.overworld();
        for (UUID id : new ArrayList<>(participants)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) continue;
            if (p.isFallFlying()) {
                p.stopFallFlying();
                p.sendSystemMessage(Component.literal(
                                "[Build] Elytra/gliding is disabled during the Build Challenge!")
                        .withStyle(ChatFormatting.RED), true);
            }
            BlockPos center = buildPlotCenters.get(id);
            if (center == null) continue;
            int radius = buildPlotRadii.getOrDefault(id, 9);
            boolean wrongDimension = !Level.OVERWORLD.equals(p.level().dimension());
            double minX = center.getX() + 0.5 - radius;
            double maxX = center.getX() + 0.5 + radius;
            double minZ = center.getZ() + 0.5 - radius;
            double maxZ = center.getZ() + 0.5 + radius;
            double minY = center.getY() + 1.0;
            double maxY = center.getY() + 29.0;
            boolean outside = wrongDimension
                    || p.getX() < minX - 1.0e-3 || p.getX() > maxX + 1.0e-3
                    || p.getZ() < minZ - 1.0e-3 || p.getZ() > maxZ + 1.0e-3
                    || p.getY() < minY - 0.05 || p.getY() > maxY;
            if (!outside) continue;
            GrimExemption.grant(p);
            overworld.getChunkAt(center);
            p.teleportTo(overworld, center.getX() + 0.5, center.getY() + 1.0, center.getZ() + 0.5,
                    Set.of(), p.getYRot(), p.getXRot(), false);
            p.setDeltaMovement(Vec3.ZERO);
            p.resetFallDistance();
            p.stopFallFlying();
            p.setTicksFrozen(0);
            p.sendSystemMessage(Component.literal(wrongDimension
                            ? "[Tourney] Dimension escape blocked — returned to your build plot!"
                            : "[Tourney] Stay inside your assigned build plot!")
                    .withStyle(ChatFormatting.YELLOW), true);
        }
    }

    private String nextBuildTheme(MinecraftServer server) {
        List<String> pool = new ArrayList<>(Arrays.asList(BUILD_THEMES));
        if (lastBuildTheme != null && !lastBuildTheme.isBlank()) {
            pool.remove(lastBuildTheme);
        }
        if (pool.isEmpty()) pool.addAll(Arrays.asList(BUILD_THEMES));
        long seed = (server != null ? server.overworld().getSeed() : 0L) * 31L
                + (server != null ? server.getTickCount() : 0L)
                + buildChallengeCount * 7919L;
        String chosen = pool.get(new Random(seed).nextInt(pool.size()));
        lastBuildTheme = chosen;
        buildChallengeCount++;
        return chosen;
    }

    static int parkourMedalShards(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0.0) return 0;
        if (seconds < 120.0) return 3;
        if (seconds < 180.0) return 2;
        if (seconds < 300.0) return 1;
        return 0;
    }

    static String parkourMedalLabel(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0.0) return "";
        if (seconds < 120.0) return "Gold";
        if (seconds < 180.0) return "Silver";
        if (seconds < 300.0) return "Bronze";
        return "";
    }

    /** Blocks container / Ender Chest right-click interactions for Build participants. */
    public boolean isBuildContainerInteractionBlocked(ServerPlayer player, BlockState state) {
        if (player == null || state == null) return false;
        if (!((phase == Phase.RUNNING || phase == Phase.VOTING) && mode == Mode.BUILD)) return false;
        if (!isParticipant(player.getUUID())) return false;
        return isRestrictedBuildContainerState(state);
    }

    /** Blocks placing container / Ender Chest blocks for Build participants. */
    public boolean isBuildContainerPlacementBlocked(ServerPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) return false;
        if (!((phase == Phase.RUNNING || phase == Phase.VOTING) && mode == Mode.BUILD)) return false;
        if (!isParticipant(player.getUUID())) return false;
        if (!(stack.getItem() instanceof BlockItem blockItem)) return false;
        return isRestrictedBuildContainerState(blockItem.getBlock().defaultBlockState());
    }

    private static boolean isRestrictedBuildContainerState(BlockState state) {
        if (state == null || state.isAir()) return false;
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (id == null) return false;
        if ("travelersbackpack".equals(id.getNamespace())) return true;
        String path = id.getPath();
        return path.contains("ender_chest") || path.contains("chest") || path.contains("shulker")
                || path.contains("barrel") || path.contains("backpack")
                || path.contains("hopper") || path.contains("dropper") || path.contains("dispenser")
                || path.contains("furnace") || path.contains("smoker") || path.contains("brewing")
                || path.contains("enchanting") || path.contains("crafting_table")
                || path.contains("anvil") || path.contains("grindstone") || path.contains("smithing")
                || path.contains("loom") || path.contains("cartography");
    }

    /** Guards end_portal_frame interaction near the finish of a parkour course. */
    public boolean shouldBlockParkourBlockInteraction(ServerPlayer player, BlockPos pos, BlockState state) {
        if (player == null || pos == null || state == null) return false;
        if (!state.is(Blocks.END_PORTAL_FRAME)) return false;
        UUID id = player.getUUID();
        boolean previewing = isPreviewing(id);
        boolean racing = phase == Phase.RUNNING && mode == Mode.PARKOUR && isParticipant(id);
        if (!previewing && !racing) return false;
        if (parkourFinish == null) return false;
        return Math.abs(pos.getX() - parkourFinish.getX()) <= 12
                && Math.abs(pos.getZ() - parkourFinish.getZ()) <= 12
                && Math.abs(pos.getY() - parkourFinish.getY()) <= 8;
    }

    private record PlotClearBox(BlockPos min, BlockPos max) {}

    /**
     * Full clear bounds for every Build plot: plot volume plus a one-block
     * border and dynamic inter-plot gap (midpoint) cleanup so cells such as
     * {@code ox + 14} are never left dirty.
     */
    private List<PlotClearBox> buildPlotClearBoxes() {
        Set<BlockPos> centers = new LinkedHashSet<>(buildPlotCenters.values());
        centers.addAll(prebuiltBuildPlotCenters);
        if (centers.isEmpty()) return List.of();
        List<BlockPos> all = new ArrayList<>(centers);
        List<PlotClearBox> boxes = new ArrayList<>();
        for (BlockPos center : all) {
            if (center == null) continue;
            int radius = prebuiltBuildPlotCenters.contains(center)
                    ? prebuiltBuildPlotRadius : 9;
            for (Map.Entry<UUID, BlockPos> entry : buildPlotCenters.entrySet()) {
                if (entry.getValue() != null && entry.getValue().equals(center)) {
                    radius = Math.max(radius, Math.max(9, buildPlotRadii.getOrDefault(entry.getKey(), 9)));
                    break;
                }
            }
            int xRadius = radius + 1;
            int zRadius = radius + 1;
            for (BlockPos other : all) {
                if (other == null || other.equals(center)) continue;
                if (other.getZ() == center.getZ() && other.getX() != center.getX()) {
                    int half = Math.max(1, Math.abs(other.getX() - center.getX()) / 2);
                    xRadius = Math.max(xRadius, Math.min(half, radius + 16));
                }
                if (other.getX() == center.getX() && other.getZ() != center.getZ()) {
                    int half = Math.max(1, Math.abs(other.getZ() - center.getZ()) / 2);
                    zRadius = Math.max(zRadius, Math.min(half, radius + 16));
                }
            }
            boxes.add(new PlotClearBox(
                    center.offset(-xRadius, 1, -zRadius),
                    center.offset(xRadius, 28, zRadius)));
        }
        return boxes;
    }

    private void sweepBuildPlotEntities(ServerLevel level) {
        if (level == null) return;
        for (PlotClearBox box : buildPlotClearBoxes()) {
            AABB area = new AABB(
                    box.min().getX(), box.min().getY(), box.min().getZ(),
                    box.max().getX() + 1, box.max().getY() + 1, box.max().getZ() + 1);
            for (net.minecraft.world.entity.Entity entity
                    : new ArrayList<>(level.getEntitiesOfClass(net.minecraft.world.entity.Entity.class, area))) {
                if (entity == null || entity instanceof ServerPlayer) continue;
                entity.discard();
            }
        }
    }

    /** True when the active PvP kit explicitly permits relic abilities. */
    public boolean isRelicUseAllowed() {
        if (!isPvpMode()) return true;
        String kit = selectedPvpKitId == null ? "" : selectedPvpKitId.toLowerCase(Locale.ROOT);
        return kit.contains("relic") || kit.equals("own")
                || kit.equals(DuelKitRegistry.OWN_INVENTORY_ID);
    }

    /** Wave 2 may report dealt damage for the timeout tiebreak. */
    public void recordBoutDamage(UUID attacker, double amount) {
        if (attacker == null || amount <= 0.0 || phase != Phase.RUNNING || !isPvpMode()) return;
        boutDamageDealt.merge(attacker, amount, Double::sum);
    }

    // ------------------------------------------------------------------
    // PvP bracket lifecycle
    // ------------------------------------------------------------------

    public TournamentBracket getBracket() {
        return bracket;
    }

    private void beginBracketMatch(MinecraftServer server, ServerLevel level, List<ServerPlayer> active) {
        // Bracket progression is governed by boutEndTick, never the generic
        // tournament draw timer.
        phaseEndTick = Long.MAX_VALUE;
        List<UUID> ids = new ArrayList<>(active.size());
        for (ServerPlayer p : active) ids.add(p.getUUID());

        // Solo testing: run a real 1v1 bracket bout against the champion bot.
        if (ids.size() == 1) {
            soloPvpBotUuid = spawnArenaChampionBot(level);
            if (soloPvpBotUuid != null) ids.add(soloPvpBotUuid);
        }
        if (ids.size() < 2) {
            broadcast(server, "PvP Bracket cancelled (need at least 1 player).", ChatFormatting.GRAY);
            cancel(server);
            return;
        }

        bracket = new TournamentBracket(ids);
        boutDamageDealt.clear();
        for (ServerPlayer p : active) {
            p.setGameMode(GameType.SPECTATOR);
            p.getInventory().clearContent();
            p.removeAllEffects();
            p.setHealth(p.getMaxHealth());
            p.getFoodData().setFoodLevel(20);
            p.getFoodData().setSaturation(5.0f);
            teleportToArenaOverlook(level, p);
        }
        broadcast(server, "PvP Bracket Tournament started! " + ids.size() + " players, "
                + bracket.totalRounds() + " rounds, " + bracket.byeCount() + " byes.",
                ChatFormatting.RED);
        boutBreatherUntilTick = server.getTickCount();
        startNextBracketBout(server, level);
    }

    private record BoutPositions(BlockPos a, BlockPos b, float yawA, float yawB) {}

    private void startNextBracketBout(MinecraftServer server, ServerLevel level) {
        if (bracket == null) return;
        TournamentBracket.Bout bout = bracket.startNextBout();
        if (bout == null) {
            finishBracket(server);
            return;
        }
        cleanupArenaChangesBetweenBouts(level);
        alivePvp.clear();
        if (bout.playerA() != null) alivePvp.add(bout.playerA());
        if (bout.playerB() != null) alivePvp.add(bout.playerB());

        // Everyone not currently fighting watches from the arena overlook.
        for (UUID id : new ArrayList<>(matchParticipants)) {
            if (id.equals(bout.playerA()) || id.equals(bout.playerB())) continue;
            ServerPlayer spectator = server.getPlayerList().getPlayer(id);
            if (spectator == null) continue;
            spectator.setGameMode(GameType.SPECTATOR);
            spectator.getInventory().clearContent();
            spectator.removeAllEffects();
            spectator.setHealth(spectator.getMaxHealth());
            teleportToArenaOverlook(level, spectator);
        }

        BoutPositions positions = bracketBoutPositions(level);
        prepareBracketFighter(server, level, bout.playerA(), positions.a(), positions.yawA());
        prepareBracketFighter(server, level, bout.playerB(), positions.b(), positions.yawB());

        boutEndTick = server.getTickCount() + BOUT_MAX_TICKS;
        boutBreatherUntilTick = 0L;
        boutDamageDealt.clear();
        beginPvpFreeze(server, alivePvp);
        broadcast(server, TournamentBracket.roundLabel(bout.roundIndex(), bracket.totalRounds())
                        + ": " + nameOf(server, bout.playerA()) + " vs " + nameOf(server, bout.playerB()),
                ChatFormatting.GOLD);
    }

    private BoutPositions bracketBoutPositions(ServerLevel level) {
        BlockPos base = clampBlockPos(arenaSpawn != null ? arenaSpawn : getArenaOrigin());
        BlockPos a = findSafeSpawnNear(level, base, base.getX() - 6, base.getY(), base.getZ());
        BlockPos b = findSafeSpawnNear(level, base, base.getX() + 6, base.getY(), base.getZ());
        if (a.equals(b)) {
            a = findSafeSpawnNear(level, base, base.getX() - 3, base.getY(), base.getZ());
            b = findSafeSpawnNear(level, base, base.getX() + 3, base.getY(), base.getZ());
        }
        if (a.equals(b)) {
            a = base.offset(-3, 0, 0);
            b = base.offset(3, 0, 0);
        }
        a = clampBlockPos(a);
        b = clampBlockPos(b);
        return new BoutPositions(a, b, yawToward(a, b), yawToward(b, a));
    }

    private static float yawToward(BlockPos from, BlockPos to) {
        double dx = (to.getX() + 0.5) - (from.getX() + 0.5);
        double dz = (to.getZ() + 0.5) - (from.getZ() + 0.5);
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    private void prepareBracketFighter(MinecraftServer server, ServerLevel level,
                                       UUID id, BlockPos pos, float yaw) {
        if (id == null) return;
        if (id.equals(soloPvpBotUuid)) {
            var entity = level.getEntity(id);
            if (entity != null) {
                entity.setPos(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                entity.setYRot(yaw);
                entity.setDeltaMovement(Vec3.ZERO);
                entity.setInvulnerable(true);
                if (entity instanceof net.minecraft.world.entity.LivingEntity living) {
                    living.setHealth(living.getMaxHealth());
                    living.removeAllEffects();
                }
                if (entity instanceof Mob mob) mob.setNoAi(true);
            }
            return;
        }
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        if (p == null) return;
        p.setGameMode(GameType.SURVIVAL);
        p.containerMenu.setCarried(ItemStack.EMPTY);
        p.closeContainer();
        resetTransientState(p);
        p.getInventory().clearContent();
        p.removeAllEffects();
        p.setHealth(p.getMaxHealth());
        p.getFoodData().setFoodLevel(20);
        p.getFoodData().setSaturation(5.0f);
        GrimExemption.grant(p);
        p.teleportTo(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                Set.of(), yaw, 0.0f, false);
        p.resetFallDistance();
        applySelectedPvpKit(server, p);
        p.getInventory().setSelectedSlot(0);
    }

    private void tickBracket(MinecraftServer server, long tick) {
        if (bracket == null) return;
        updatePvpFreeze(server, tick);
        if (tick < pvpFreezeEndTick) return;

        TournamentBracket.Bout active = bracket.currentBout();
        if (active != null && soloPvpBotUuid != null && active.contains(soloPvpBotUuid)) {
            var bot = server.overworld().getEntity(soloPvpBotUuid);
            if (bot == null || !bot.isAlive()) {
                resolveBracketBout(server, active.opponentOf(soloPvpBotUuid),
                        "Arena Champion Bot defeated");
                return;
            }
        }
        if (active != null && tick >= boutEndTick) {
            resolveBracketBout(server, chooseTimeoutWinner(server, active), "Bout timed out");
            return;
        }
        if (active == null) {
            if (bracket.isComplete()) {
                finishBracket(server);
            } else if (tick >= boutBreatherUntilTick) {
                startNextBracketBout(server, server.overworld());
            }
        }
    }

    private UUID chooseTimeoutWinner(MinecraftServer server, TournamentBracket.Bout bout) {
        UUID a = bout.playerA();
        UUID b = bout.playerB();
        double ratioA = healthRatio(server, a);
        double ratioB = healthRatio(server, b);
        if (Math.abs(ratioA - ratioB) > 1.0e-6) return ratioA > ratioB ? a : b;
        double damageA = boutDamageDealt.getOrDefault(a, 0.0);
        double damageB = boutDamageDealt.getOrDefault(b, 0.0);
        if (Math.abs(damageA - damageB) > 1.0e-6) return damageA > damageB ? a : b;
        return (bout.roundIndex() + bout.boutIndex()) % 2 == 0 ? a : b;
    }

    private double healthRatio(MinecraftServer server, UUID id) {
        if (id == null) return -1.0;
        if (id.equals(soloPvpBotUuid)) {
            var entity = server.overworld().getEntity(id);
            if (entity instanceof net.minecraft.world.entity.LivingEntity living
                    && living.getMaxHealth() > 0.0f) {
                return living.getHealth() / living.getMaxHealth();
            }
            return -1.0;
        }
        ServerPlayer p = server.getPlayerList().getPlayer(id);
        return p != null && p.getMaxHealth() > 0.0f ? p.getHealth() / p.getMaxHealth() : -1.0;
    }

    private boolean handleBracketDeath(MinecraftServer server, ServerPlayer p,
                                       net.minecraft.world.damagesource.DamageSource source) {
        if (bracket == null) return false;
        TournamentBracket.Bout active = bracket.currentBout();
        if (active == null || !active.contains(p.getUUID())) {
            if (!participants.contains(p.getUUID())) return false;
            // An eliminated/spectating participant cannot die for real.
            p.setHealth(p.getMaxHealth());
            resetTransientState(p);
            teleportToArenaOverlook(server.overworld(), p);
            return true;
        }
        UUID winner = active.opponentOf(p.getUUID());
        if (source != null && source.getEntity() instanceof ServerPlayer killer
                && !killer.getUUID().equals(p.getUUID())) {
            RelicboundMod.RELICS.onEntityKilled(killer, p);
        }
        // Clear match gear FIRST so a lethal hit can never drop kit items.
        clearMatchGear(p);
        p.setGameMode(GameType.SPECTATOR);
        teleportToArenaOverlook(server.overworld(), p);
        alivePvp.remove(p.getUUID());
        if (winner != null) alivePvp.add(winner);
        broadcast(server, p.getName().getString() + " was eliminated from the bracket!",
                ChatFormatting.YELLOW);
        bracket.recordBoutResult(winner);
        boutBreatherUntilTick = server.getTickCount() + BOUT_BREATHER_TICKS;
        boutDamageDealt.clear();
        return true; // cancel real death
    }

    private void resolveBracketBout(MinecraftServer server, UUID winnerId, String reason) {
        if (bracket == null || winnerId == null) return;
        TournamentBracket.Bout active = bracket.currentBout();
        if (active == null || active.isResolved()) return;
        UUID loser = active.opponentOf(winnerId);
        if (loser != null) {
            if (loser.equals(soloPvpBotUuid)) {
                var bot = server.overworld().getEntity(loser);
                if (bot != null) bot.discard();
                soloPvpBotUuid = null;
            } else {
                ServerPlayer p = server.getPlayerList().getPlayer(loser);
                if (p != null) {
                    clearMatchGear(p);
                    p.setGameMode(GameType.SPECTATOR);
                    teleportToArenaOverlook(server.overworld(), p);
                }
            }
        }
        alivePvp.clear();
        alivePvp.add(winnerId);
        broadcast(server, (reason != null ? reason + " — " : "")
                + nameOf(server, winnerId) + " advances!", ChatFormatting.GOLD);
        bracket.recordBoutResult(winnerId);
        boutBreatherUntilTick = server.getTickCount() + BOUT_BREATHER_TICKS;
        boutDamageDealt.clear();
    }

    private void finishBracket(MinecraftServer server) {
        if (bracket == null) return;
        UUID champion = bracket.getChampion();
        ServerPlayer winner = champion != null ? server.getPlayerList().getPlayer(champion) : null;
        broadcast(server, "Bracket complete — champion: " + nameOf(server, champion) + "!",
                ChatFormatting.GOLD);
        awardWinner(server, winner);
    }

    private static void clearMatchGear(ServerPlayer p) {
        p.containerMenu.setCarried(ItemStack.EMPTY);
        p.closeContainer();
        p.getInventory().clearContent();
        resetTransientState(p);
        p.removeAllEffects();
        p.setHealth(p.getMaxHealth());
        p.getFoodData().setFoodLevel(20);
        p.getFoodData().setSaturation(5.0f);
    }

    private void teleportToArenaOverlook(ServerLevel level, ServerPlayer p) {
        BlockPos base = arenaSpawn != null ? arenaSpawn : getArenaOrigin();
        int targetY = base.getY() + 8;
        if (activeArenaOrigin != null && activeArenaSize != null) {
            targetY = Math.min(targetY, activeArenaOrigin.getY() + activeArenaSize.getY() - 3);
            targetY = Math.max(targetY, activeArenaOrigin.getY() + 2);
        }
        BlockPos spot = findSafeSpawnNear(level, base.above(8), base.getX(), targetY, base.getZ());
        spot = clampBlockPos(spot);
        GrimExemption.grant(p);
        p.teleportTo(level, spot.getX() + 0.5, spot.getY() + 0.5, spot.getZ() + 0.5,
                Set.of(), arenaSpawnYaw, 0.0f, false);
        p.setDeltaMovement(Vec3.ZERO);
        p.resetFallDistance();
    }

    private BlockPos clampBlockPos(BlockPos pos) {
        if (pos == null || activeArenaOrigin == null || activeArenaSize == null) return pos;
        int minX = activeArenaOrigin.getX();
        int minY = activeArenaOrigin.getY();
        int minZ = activeArenaOrigin.getZ();
        int maxX = minX + activeArenaSize.getX() - 1;
        int maxY = minY + activeArenaSize.getY() - 1;
        int maxZ = minZ + activeArenaSize.getZ() - 1;
        int x = Math.max(minX + 1, Math.min(Math.max(minX + 1, maxX - 1), pos.getX()));
        int y = Math.max(minY + 1, Math.min(Math.max(minY + 1, maxY - 1), pos.getY()));
        int z = Math.max(minZ + 1, Math.min(Math.max(minZ + 1, maxZ - 1), pos.getZ()));
        return new BlockPos(x, y, z);
    }

    // ------------------------------------------------------------------
    // Arena boundaries, outsider enforcement and between-bout cleanup
    // ------------------------------------------------------------------

    private void enforcePvpArenaBounds(MinecraftServer server) {
        if (phase != Phase.RUNNING || !isPvpMode()) return;
        AABB box = activeArenaBox();
        if (box == null) return;
        ServerLevel level = server.overworld();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!Level.OVERWORLD.equals(p.level().dimension())) continue;
            boolean inside = box.contains(p.position());
            if (isParticipant(p.getUUID())) {
                if (!inside) clampParticipantToArena(level, p, box);
            } else if (inside) {
                ejectArenaOutsider(level, p, box);
            }
        }
    }

    private void clampParticipantToArena(ServerLevel level, ServerPlayer p, AABB box) {
        double x = Math.max(box.minX + 0.5, Math.min(box.maxX - 0.5, p.getX()));
        double z = Math.max(box.minZ + 0.5, Math.min(box.maxZ - 0.5, p.getZ()));
        double y = p.getY();
        if (y < box.minY + 1.0) {
            y = arenaSpawn != null ? arenaSpawn.getY() + 0.5 : box.minY + 1.0;
        }
        y = Math.min(y, box.maxY - 0.5);
        GrimExemption.grant(p);
        p.teleportTo(level, x, y, z, Set.of(), p.getYRot(), p.getXRot(), false);
        p.setDeltaMovement(Vec3.ZERO);
        p.resetFallDistance();
    }

    private void ejectArenaOutsider(ServerLevel level, ServerPlayer p, AABB box) {
        double margin = 3.0;
        double distMinX = Math.abs(p.getX() - box.minX);
        double distMaxX = Math.abs(p.getX() - box.maxX);
        double distMinZ = Math.abs(p.getZ() - box.minZ);
        double distMaxZ = Math.abs(p.getZ() - box.maxZ);
        double x = p.getX();
        double z = p.getZ();
        if (distMinX <= distMaxX && distMinX <= distMinZ && distMinX <= distMaxZ) {
            x = box.minX - margin;
        } else if (distMaxX <= distMinZ && distMaxX <= distMaxZ) {
            x = box.maxX + margin;
        } else if (distMinZ <= distMaxZ) {
            z = box.minZ - margin;
        } else {
            z = box.maxZ + margin;
        }
        BlockPos spot = findSafeSpawnNear(level,
                new BlockPos((int) Math.floor(x), p.blockPosition().getY(), (int) Math.floor(z)),
                (int) Math.floor(x), p.blockPosition().getY(), (int) Math.floor(z));
        GrimExemption.grant(p);
        p.teleportTo(level, spot.getX() + 0.5, spot.getY() + 0.5, spot.getZ() + 0.5,
                Set.of(), p.getYRot(), p.getXRot(), false);
        p.sendSystemMessage(Component.literal(
                        "[Tourney] The PvP arena is active — stay outside the rim!")
                .withStyle(ChatFormatting.YELLOW), true);
    }

    private void cleanupArenaChangesBetweenBouts(ServerLevel level) {
        AABB box = activeArenaBox();
        if (box == null) return;
        AABB sweep = box.inflate(2.0);
        sweepDroppedEntities(level, sweep);
        for (AbstractArrow arrow : level.getEntitiesOfClass(AbstractArrow.class, sweep)) {
            arrow.discard();
        }
        for (BlockPos pos : new ArrayList<>(playerPlacedArenaBlocks)) {
            if (insideActiveArena(pos.getX(), pos.getY(), pos.getZ())
                    && !level.getBlockState(pos).isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
            }
        }
        playerPlacedArenaBlocks.clear();
    }

    /** Clears per-match PvP/bracket state without touching snapshots or vaults. */
    private void resetPvpRuntimeState() {
        bracket = null;
        pvpFreezeEndTick = 0L;
        boutEndTick = 0L;
        boutBreatherUntilTick = 0L;
        lastFreezeCountdownSecond = -1;
        pvpFightAnnounced = false;
        pvpFreezeAnchors.clear();
        boutDamageDealt.clear();
        playerPlacedArenaBlocks.clear();
        activeArenaOrigin = null;
        activeArenaSize = null;
    }

    private static void resetTransientState(ServerPlayer p) {
        GrimExemption.grant(p);
        p.clearFire();
        p.setRemainingFireTicks(0);
        p.resetFallDistance();
        p.setDeltaMovement(Vec3.ZERO);
        p.setTicksFrozen(0);
        // Clear first so a match cursor item is discarded, not dropped into the
        // arena where a leaving player could retrieve it.
        p.containerMenu.setCarried(ItemStack.EMPTY);
        p.closeContainer();
    }

    /**
     * The Y below which the player is considered to have fallen off the course.
     * Course maps use their own per-checkpoint thresholds; procedural/legacy
     * maps use the configured parkourY.
     */
    private int parkourFallThreshold(int idx) {
        if (activeParkourCourse != null && parkourOrigin != null) {
            int globalFall = activeParkourCourse.globalFallBelowY();
            if (idx >= 0 && idx < parkourCheckpointInstances.size()) {
                int cpRel = parkourCheckpointInstances.get(idx).fallBelowY();
                return parkourOrigin.getY() + Math.max(globalFall, cpRel);
            }
            return parkourOrigin.getY() + globalFall;
        }
        return RelicboundMod.CONFIG.parkourY - 6;
    }

    /** Ordered checkpoint positions for the active map (course or procedural). */
    private List<BlockPos> parkourCheckpointSequence() {
        if (!parkourCheckpointInstances.isEmpty()) {
            List<BlockPos> sequence = new ArrayList<>(parkourCheckpointInstances.size());
            for (CheckpointInstance cp : parkourCheckpointInstances) {
                sequence.add(cp.pos());
            }
            return sequence;
        }
        List<BlockPos> sequence = new ArrayList<>();
        for (BlockPos cp : parkourCheckpointPositions) {
            if (!isParkourSpawnOrFinish(cp)) sequence.add(cp);
        }
        return sequence;
    }

    /** Tracks the best distance-to-next-pad and whether a racer left spawn. */
    private void updateParkourProgress(UUID id, ServerPlayer p, List<BlockPos> sequence) {
        if (parkourSpawnPoint != null
                && p.blockPosition().distSqr(parkourSpawnPoint) > 4.0) {
            parkourMovedPastStart.add(id);
        }
        int idx = parkourCheckpointIndex.getOrDefault(id, -1);
        BlockPos target = idx + 1 < sequence.size()
                ? sequence.get(idx + 1)
                : (parkourFinish != null ? parkourFinish : null);
        if (target == null) return;
        double dist = Math.sqrt(p.blockPosition().distSqr(target));
        parkourBestDistanceToNext.merge(id, dist, Math::min);
    }

    /**
     * Pure ranking helper for a parkour timeout. Order: most checkpoints, then
     * closest to the next pad/finish, then the earliest to reach that pad.
     * Returns {@code null} when nobody made any progress, so an idle lobby is a
     * clean no-winner draw instead of awarding an AFK player.
     */
    static UUID pickParkourTimeoutWinner(Collection<UUID> candidateIds,
                                         Map<UUID, Integer> cpIndex,
                                         Map<UUID, Double> bestDistToNext,
                                         Map<UUID, Long> reachedTick,
                                         Set<UUID> movedPastStart) {
        if (candidateIds == null || candidateIds.isEmpty()) return null;
        UUID best = null;
        boolean anyProgress = false;
        int bestCp = Integer.MIN_VALUE;
        double bestDist = Double.MAX_VALUE;
        long bestTick = Long.MAX_VALUE;
        for (UUID id : candidateIds) {
            if (id == null) continue;
            int cp = cpIndex != null ? cpIndex.getOrDefault(id, -1) : -1;
            boolean moved = (movedPastStart != null && movedPastStart.contains(id)) || cp >= 0;
            if (moved) anyProgress = true;
            double dist = bestDistToNext != null
                    ? bestDistToNext.getOrDefault(id, Double.MAX_VALUE) : Double.MAX_VALUE;
            long reached = reachedTick != null
                    ? reachedTick.getOrDefault(id, Long.MAX_VALUE) : Long.MAX_VALUE;
            if (best == null
                    || cp > bestCp
                    || (cp == bestCp && dist < bestDist)
                    || (cp == bestCp && dist == bestDist && reached < bestTick)) {
                best = id;
                bestCp = cp;
                bestDist = dist;
                bestTick = reached;
            }
        }
        return anyProgress ? best : null;
    }

    /** Yaw and position for the player's current checkpoint, or the course spawn. */
    private void resetParkourToCheckpoint(ServerLevel level, ServerPlayer p) {
        UUID id = p.getUUID();
        int idx = parkourCheckpointIndex.getOrDefault(id, -1);
        BlockPos target = null;
        float yaw = 0.0f;
        String message = null;
        if (activeParkourCourse != null && idx >= 0 && idx < parkourCheckpointInstances.size()) {
            CheckpointInstance cp = parkourCheckpointInstances.get(idx);
            target = cp.pos();
            yaw = cp.yaw();
            message = "[Parkour] Back to checkpoint " + (idx + 1) + "/" + parkourCheckpointInstances.size();
        }
        if (target == null && idx >= 0) {
            // Procedural / legacy courses keep their pads in a plain list.
            List<BlockPos> sequence = parkourCheckpointSequence();
            if (idx < sequence.size()) {
                target = sequence.get(idx);
                message = "[Parkour] Back to checkpoint " + (idx + 1) + "/" + sequence.size();
            }
        }
        if (target == null && parkourSpawnPoint != null) {
            target = parkourSpawnPoint;
            yaw = parkourSpawnYaw;
            message = "[Parkour] Back to the start!";
        }
        if (target == null) {
            target = parkourCheckpoints.getOrDefault(id,
                    new BlockPos(0, RelicboundMod.CONFIG.parkourY + 1, 0));
            message = "[Parkour] Back to checkpoint!";
        }
        teleportToParkourSpot(p, level, target, yaw);
        level.playSound(null, p.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                SoundSource.PLAYERS, 0.6f, 1.2f);
        p.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.YELLOW), true);
    }

    /**
     * Generous finish detection shared by races and solo practice. A player is
     * on the pad when they are within {@code max(radius, 3.5)} blocks
     * horizontally and between two blocks below and four above the pad's
     * feet-level Y (stairs, slabs and jump landings all count).
     */
    static boolean isAtParkourFinish(BlockPos playerPos, BlockPos finish, double radius) {
        if (playerPos == null || finish == null) return false;
        return ParkourCourse.isWithinFinish(playerPos.getX(), playerPos.getY(), playerPos.getZ(),
                finish.getX(), finish.getY(), finish.getZ(), radius);
    }

    /**
     * Starts a solo preview/practice run for the player who just ran
     * {@code /relics parkour <course>}: records their return spot, teleports
     * them to the course start and tracks checkpoints until they finish.
     */
    public boolean enterParkourPreview(ServerPlayer player) {
        if (player == null || phase != Phase.IDLE) return false;
        if (parkourSpawnPoint == null || activeParkourLevel == null) return false;
        UUID id = player.getUUID();
        if (previewSessions.containsKey(id)) return true;
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        recordPreviewReturn(player);
        PreviewReturn spot = previewReturns.get(id);
        if (spot == null) return false;
        // Borrow the hotbar safely: snapshot the whole survival inventory first
        // so the bed/clock can never overwrite real items.
        PreviewInventory saved = previewInventories.computeIfAbsent(
                id, k -> new PreviewInventory(player));
        if (saved == null) return false;
        String courseName = activeParkourCourse != null ? activeParkourCourse.name() : "Parkour Course";
        // Crash-safe disk snapshot BEFORE the live survival inventory is touched.
        if (!persistPreviewSnapshot(server, player, saved, spot, courseName)) {
            previewInventories.remove(id);
            previewReturns.remove(id);
            player.sendSystemMessage(Component.literal(
                            "[Parkour] Could not save your preview inventory safely — practice aborted.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.closeContainer();
        player.getInventory().clearContent();
        BackpackSupport.clearWorn(player);
        player.setGameMode(GameType.ADVENTURE);
        previewSessions.put(id,
                new PreviewSession(courseName, activeParkourLevel.dimension(), server.getTickCount()));
        parkourCheckpointIndex.put(id, -1);
        parkourReachedCheckpoints.put(id, new HashSet<>());
        parkourCheckpointReachedTick.remove(id);
        parkourBestDistanceToNext.remove(id);
        parkourMovedPastStart.remove(id);
        teleportToParkourSpot(player, activeParkourLevel, parkourSpawnPoint,
                parkourSpawnYaw, parkourSpawnPitch);
        giveParkourTools(player);
        player.sendSystemMessage(Component.literal(
                        "[Parkour] Practice run started: " + courseName
                                + ". Checkpoints save automatically and void falls reset you — "
                                + "reach the finish pad to complete! Preview tools: slot 0 = "
                                + "Checkpoint Reset, slot 8 = Restart Course. /relics stop to leave "
                                + "(your real inventory is restored).")
                .withStyle(ChatFormatting.AQUA));
        return true;
    }

    /**
     * Safe solo parkour practice entry for external callers (Worker 3A):
     * validates session locks, places/resolves the requested course when
     * needed, disk-vaults the player's real inventory and starts an Adventure
     * practice run that never writes to the persistent leaderboard.
     */
    public boolean startParkourPractice(MinecraftServer server, ServerPlayer player, String courseId) {
        if (server == null || player == null) return false;
        if (phase != Phase.IDLE) {
            player.sendSystemMessage(Component.literal(
                            "[Parkour] Practice is unavailable while a tournament is active.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        String denial = SessionLock.canEnterExclusiveSession(player, false, "parkour practice");
        if (denial != null) {
            player.sendSystemMessage(Component.literal("[Parkour] " + denial)
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        boolean explicit = courseId != null && !courseId.isBlank();
        String requested = explicit ? courseId.trim() : null;
        boolean needPlace = parkourSpawnPoint == null || activeParkourLevel == null;
        if (explicit) {
            String activeId = activeParkourCourse != null && activeParkourCourse.id() != null
                    ? activeParkourCourse.id() : null;
            if (activeId == null || !activeId.equalsIgnoreCase(requested)) {
                needPlace = true;
            }
        }
        if (needPlace) {
            String placed = previewParkourCourse(server, requested);
            if (placed == null) {
                String known = String.join(", ", ParkourCourse.availableIds());
                player.sendSystemMessage(Component.literal(
                                "[Parkour] Unknown or unavailable course '" + (requested == null ? "" : requested)
                                        + "'." + (known.isEmpty() ? "" : " Known courses: " + known))
                        .withStyle(ChatFormatting.RED), true);
                return false;
            }
        }
        return enterParkourPreview(player);
    }

    /** True while the player has an active solo preview/practice session. */
    public boolean hasPreviewSession(UUID id) {
        return id != null && previewSessions.containsKey(id);
    }

    /** Live finish pad for the active course (used by tests/tools). */
    public BlockPos getParkourFinish() {
        return parkourFinish;
    }

    /** World-space checkpoint pad for the active course (used by tests). */
    public BlockPos getParkourCheckpoint(int index) {
        if (index < 0) return null;
        if (index < parkourCheckpointInstances.size()) {
            return parkourCheckpointInstances.get(index).pos();
        }
        if (index < parkourCheckpointPositions.size()) {
            return parkourCheckpointPositions.get(index);
        }
        return null;
    }

    /** Solo practice tick: checkpoints, hazards, rogue dimensions and finish. */
    private void tickParkourPreviews(MinecraftServer server, long tick) {
        ServerLevel level = parkourLevel(server);
        for (UUID id : new ArrayList<>(previewSessions.keySet())) {
            PreviewSession session = previewSessions.get(id);
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (session == null) {
                previewSessions.remove(id);
                continue;
            }
            if (p == null) {
                previewSessions.remove(id);
                parkourCheckpointIndex.remove(id);
                parkourReachedCheckpoints.remove(id);
                continue;
            }
            // A portal or command must never strand a practice runner in
            // another dimension; snap straight back to the checkpoint.
            if (!p.level().dimension().equals(session.dimension)) {
                p.sendSystemMessage(Component.literal(
                                "[Parkour] Prevented a dimension change — back to your checkpoint!")
                        .withStyle(ChatFormatting.RED), true);
                resetParkourToCheckpoint(level, p);
                continue;
            }
            if (p.isFallFlying()) p.stopFallFlying();
            if (applyParkourPadEffects(p)) continue;
            int idx = parkourCheckpointIndex.getOrDefault(id, -1);
            int threshold = parkourFallThreshold(idx);
            boolean inHazard = activeParkourCourse != null
                    && ((activeParkourCourse.resetOnLava() && p.isInLava())
                        || (activeParkourCourse.resetOnWater() && p.isInWater()));
            if (p.getY() < threshold || inHazard) {
                resetParkourToCheckpoint(level, p);
                continue;
            }
            List<BlockPos> sequence = parkourCheckpointSequence();
            int nextIndex = idx + 1;
            if (nextIndex >= 0 && nextIndex < sequence.size()) {
                BlockPos cp = sequence.get(nextIndex);
                if (ParkourCourse.isAtCheckpoint(p.getX(), p.getY(), p.getZ(), cp)) {
                    parkourCheckpointIndex.put(id, nextIndex);
                    parkourCheckpoints.put(id, cp);
                    Set<BlockPos> reached = parkourReachedCheckpoints
                            .computeIfAbsent(id, k -> new HashSet<>());
                    reached.add(cp.immutable());
                    session.checkpointIndex = nextIndex;
                    session.reached.add(nextIndex);
                    level.playSound(null, p.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP,
                            SoundSource.PLAYERS, 1.0f, 1.2f);
                    p.sendSystemMessage(Component.literal("[Parkour] Checkpoint "
                                    + (nextIndex + 1) + "/" + sequence.size() + " reached!")
                            .withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD), true);
                    idx = nextIndex;
                }
            }
            double radius = activeParkourCourse != null
                    ? activeParkourCourse.finish().radius() : ParkourCourse.DEFAULT_FINISH_RADIUS;
            if (isAtParkourFinish(p.blockPosition(), parkourFinish, radius)) {
                if (parkourCheckpointIndex.getOrDefault(id, -1) == sequence.size() - 1) {
                    completeParkourPreview(server, level, p, session, tick);
                } else if (tick % 20 == 0) {
                    p.sendSystemMessage(Component.literal(
                                    "[Parkour] Reach every checkpoint in order before the finish!")
                            .withStyle(ChatFormatting.YELLOW), true);
                }
            }
        }
    }

    private void completeParkourPreview(MinecraftServer server, ServerLevel level,
                                        ServerPlayer p, PreviewSession session, long tick) {
        double seconds = Math.max(0.0, (tick - session.startTick) / 20.0);
        p.sendSystemMessage(Component.literal("[Parkour] Course complete! Finished "
                        + session.courseName + " in "
                        + String.format(Locale.ROOT, "%.1f", seconds) + "s!")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        level.playSound(null, p.blockPosition(), SoundEvents.PLAYER_LEVELUP,
                SoundSource.PLAYERS, 1.0f, 1.2f);
        level.playSound(null, p.blockPosition(), SoundEvents.FIREWORK_ROCKET_BLAST,
                SoundSource.PLAYERS, 0.8f, 1.1f);
        for (int i = 0; i < 24; i++) {
            double angle = i * (Math.PI / 6.0);
            level.sendParticles(ParticleTypes.FIREWORK,
                    p.getX() + Math.cos(angle) * 1.6, p.getY() + 1.2 + (i % 4) * 0.5,
                    p.getZ() + Math.sin(angle) * 1.6, 1, 0.0, 0.12, 0.0, 0.02);
            level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING,
                    p.getX(), p.getY() + 1.0 + (i % 5) * 0.4, p.getZ(),
                    1, 0.35, 0.2, 0.35, 0.04);
        }
        // Solo preview/practice runs NEVER write to the persistent leaderboard.
        UUID id = p.getUUID();
        previewSessions.remove(id);
        parkourCheckpointIndex.remove(id);
        parkourReachedCheckpoints.remove(id);
        parkourResetCooldownTick.remove(id);
        parkourCheckpointReachedTick.remove(id);
        parkourBestDistanceToNext.remove(id);
        parkourMovedPastStart.remove(id);
        returnPreviewer(server, id);
    }

    /**
     * Teleports a racer to a course pad, facing {@code yaw}, with a clean
     * velocity/hunger/health state. Pitch is always zero so the view does not
     * inherit the fall that triggered the reset.
     */
    private void teleportToParkourSpot(ServerPlayer p, ServerLevel level, BlockPos pos, float yaw) {
        teleportToParkourSpot(p, level, pos, yaw, 0.0f);
    }

    private void teleportToParkourSpot(ServerPlayer p, ServerLevel level, BlockPos pos, float yaw, float pitch) {
        resetTransientState(p);
        p.setHealth(p.getMaxHealth());
        p.getFoodData().setFoodLevel(20);
        p.getFoodData().setSaturation(5.0f);
        level.getChunkAt(pos);
        GrimExemption.grant(p);
        p.teleportTo(level, pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5,
                Set.of(), yaw, pitch, false);
        p.resetFallDistance();
        p.setDeltaMovement(Vec3.ZERO);
    }

    /** True while an Adventure/Survival player is inside an active OP preview. */
    private boolean isInParkourPreview(ServerPlayer p) {
        if (parkourSpawnPoint == null) return false;
        if (activeParkourLevel != null) {
            if (!p.level().dimension().equals(activeParkourLevel.dimension())) return false;
        } else if (!Level.OVERWORLD.equals(p.level().dimension())) {
            return false;
        }
        GameType type = p.gameMode.getGameModeForPlayer();
        if (type != GameType.ADVENTURE && type != GameType.SURVIVAL) return false;
        return p.blockPosition().distSqr(parkourSpawnPoint) <= 180.0 * 180.0;
    }

    /**
     * Applies the colour-coded parkour pad effects and disables fall damage
     * while racing.  Returns {@code true} when a red/magma hazard already
     * teleported the player back to their checkpoint.
     */
    private boolean applyParkourPadEffects(ServerPlayer p) {
        if (!(p.level() instanceof ServerLevel level)) return false;
        BlockPos feet = p.blockPosition();
        BlockState below = level.getBlockState(feet.below());
        BlockState atFeet = level.getBlockState(feet);
        if (below.is(Blocks.CONCRETE.lime()) || atFeet.is(Blocks.CONCRETE.lime())) {
            p.addEffect(new MobEffectInstance(MobEffects.JUMP_BOOST, 50, 1, true, false));
        }
        if (below.is(Blocks.CONCRETE.lightBlue()) || atFeet.is(Blocks.CONCRETE.lightBlue())) {
            p.addEffect(new MobEffectInstance(MobEffects.SPEED, 50, 1, true, false));
        }
        if (below.is(Blocks.CONCRETE.red()) || below.is(Blocks.MAGMA_BLOCK)
                || atFeet.is(Blocks.CONCRETE.red()) || atFeet.is(Blocks.MAGMA_BLOCK)) {
            resetParkourToCheckpoint(level, p);
            return true;
        }
        // Racing is about jumps, not chip damage: a 4-10 block drop must not
        // cost hearts while the player is on the course.
        p.resetFallDistance();
        return false;
    }

    /**
     * Small packet-cheap guidance VFX: a ring over each checkpoint and a pillar
     * over the finish. Called every 10 ticks for live races and OP previews.
     */
    private void spawnParkourGuidanceParticles(ServerLevel level, long tick) {
        List<BlockPos> sequence = parkourCheckpointSequence();
        for (BlockPos cp : sequence) {
            for (int i = 0; i < 6; i++) {
                double angle = (tick % 40) * 0.15 + i * (Math.PI / 3.0);
                double x = cp.getX() + 0.5 + Math.cos(angle) * 1.2;
                double z = cp.getZ() + 0.5 + Math.sin(angle) * 1.2;
                level.sendParticles(ParticleTypes.HAPPY_VILLAGER,
                        x, cp.getY() + 1.2, z, 1, 0.0, 0.05, 0.0, 0.0);
            }
        }
        if (parkourFinish != null) {
            double x = parkourFinish.getX() + 0.5;
            double z = parkourFinish.getZ() + 0.5;
            int baseY = parkourFinish.getY();
            for (int i = 0; i < 10; i++) {
                double y = baseY + 0.4 + i * 0.55;
                level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, x, y, z, 1, 0.12, 0.05, 0.12, 0.0);
                if (i % 2 == 0) {
                    level.sendParticles(ParticleTypes.END_ROD, x, y, z, 1, 0.15, 0.05, 0.15, 0.0);
                }
            }
        }
    }

    /** True when the stack is a tagged parkour hotbar tool (bed/clock). */
    public static boolean isParkourTool(ItemStack stack) {
        return !parkourToolType(stack).isEmpty();
    }

    /** Returns {@code "checkpoint"}, {@code "restart"}, or {@code ""}. */
    public static String parkourToolType(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return "";
        String tool = data.copyTag().getStringOr("relicbound_parkour_tool", "");
        return ("checkpoint".equals(tool) || "restart".equals(tool)) ? tool : "";
    }

    /**
     * Client+server UseBlockCallback path for parkour hotbar tools. On the
     * logical client SUCCESS sends the use packet to the server and cancels
     * BedItem.useOn prediction; on the server the action runs and the block
     * interaction is always consumed/failed so a bed can never be placed.
     */
    public InteractionResult onParkourToolBlockUse(Player player, Level world, InteractionHand hand) {
        if (player == null || hand == null) return InteractionResult.PASS;
        ItemStack held = player.getItemInHand(hand);
        if (!isParkourTool(held)) return InteractionResult.PASS;
        if (world != null && world.isClientSide()) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer sp) {
            InteractionResult res = onParkourItemUse(sp, hand);
            sp.inventoryMenu.broadcastFullState();
            // Never return PASS here: even a stale tool outside a parkour
            // session must not fall through to BedItem.useOn and be placed.
            return res != InteractionResult.PASS ? InteractionResult.CONSUME : InteractionResult.FAIL;
        }
        return InteractionResult.FAIL;
    }

    /** Slots 0/8: right-click checkpoint reset and full course restart. */
    private void giveParkourTools(ServerPlayer p) {
        ItemStack checkpoint = new ItemStack(Items.BED.red());
        checkpoint.set(DataComponents.CUSTOM_NAME,
                Component.literal("Checkpoint Reset (Right-Click)").withStyle(ChatFormatting.YELLOW));
        CompoundTag checkpointTag = new CompoundTag();
        checkpointTag.putString("relicbound_parkour_tool", "checkpoint");
        checkpoint.set(DataComponents.CUSTOM_DATA, CustomData.of(checkpointTag));
        p.getInventory().setItem(0, checkpoint);

        ItemStack restart = new ItemStack(Items.CLOCK);
        restart.set(DataComponents.CUSTOM_NAME,
                Component.literal("Restart Course (Right-Click)").withStyle(ChatFormatting.GOLD));
        CompoundTag restartTag = new CompoundTag();
        restartTag.putString("relicbound_parkour_tool", "restart");
        restart.set(DataComponents.CUSTOM_DATA, CustomData.of(restartTag));
        p.getInventory().setItem(8, restart);
    }

    /**
     * Handles the two parkour hotbar tools. Returns PASS for every other item so
     * normal relic/vanilla use is unaffected.
     */
    public InteractionResult onParkourItemUse(ServerPlayer sp, InteractionHand hand) {
        if (sp == null) return InteractionResult.PASS;
        UUID id = sp.getUUID();
        boolean racing = phase == Phase.RUNNING && mode == Mode.PARKOUR && isParticipant(id);
        boolean previewing = phase == Phase.IDLE && hasPreviewSession(id);
        if (!racing && !previewing) return InteractionResult.PASS;
        ItemStack stack = sp.getItemInHand(hand);
        String tool = parkourToolType(stack);
        if (tool.isEmpty()) return InteractionResult.PASS;

        MinecraftServer server = sp.level().getServer();
        long now = server != null ? server.getTickCount() : 0L;
        Long lastTick = parkourResetCooldownTick.get(id);
        if (lastTick != null && now - lastTick < 10L) {
            // Still consume the click: otherwise the client's prediction would
            // re-fire the tool on the next tick. Keep the hotbar authoritative
            // for older clients or creative/survival edge cases.
            sp.inventoryMenu.broadcastFullState();
            return InteractionResult.SUCCESS;
        }
        parkourResetCooldownTick.put(id, now);

        ServerLevel level = (ServerLevel) sp.level();
        if (tool.equals("restart")) {
            parkourCheckpointIndex.remove(id);
            parkourCheckpoints.remove(id);
            parkourReachedCheckpoints.remove(id);
            parkourCheckpointReachedTick.remove(id);
            parkourBestDistanceToNext.remove(id);
            parkourMovedPastStart.remove(id);
            BlockPos spawn = parkourSpawnPoint != null
                    ? parkourSpawnPoint
                    : new BlockPos(0, RelicboundMod.CONFIG.parkourY + 1, 0);
            teleportToParkourSpot(sp, level, spawn, parkourSpawnYaw);
            level.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                    SoundSource.PLAYERS, 0.6f, 1.2f);
            sp.sendSystemMessage(Component.literal("[Parkour] Restarted from start!")
                    .withStyle(ChatFormatting.YELLOW), true);
        } else {
            resetParkourToCheckpoint(level, sp);
        }
        sp.inventoryMenu.broadcastFullState();
        return InteractionResult.SUCCESS;
    }

    private boolean isParkourSpawnOrFinish(BlockPos cp) {
        if (cp == null) return false;
        return (parkourSpawnPoint != null && cp.equals(parkourSpawnPoint))
                || (parkourFinish != null && cp.equals(parkourFinish))
                || (parkourFinishPoint != null && cp.equals(parkourFinishPoint));
    }

    private void creditFinished(MinecraftServer server) {
        for (UUID id : matchParticipants) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                RelicboundMod.QUESTS.onTournamentFinished(p);
            }
        }
    }

    private void awardWinner(MinecraftServer server, ServerPlayer winner) {
        // Restore everyone first; the arena teardown is deferred one tick so a
        // cross-dimension return can settle its AreaMap/ChunkMap tickets before
        // blocks are swept away.
        this.lastKnownServer = server;
        ServerLevel overworld = server.overworld();
        restoreSnapshots(server);
        creditFinished(server);
        String kind = (grand ? "GRAND " : "") + mode.label;
        String metric = pendingWinnerMetric != null && !pendingWinnerMetric.isBlank()
                ? pendingWinnerMetric : defaultWinnerMetric();
        pendingWinnerMetric = "";
        int parkourMedalShards = pendingParkourMedalShards;
        String parkourMedalLabel = pendingParkourMedalLabel;
        pendingParkourMedalShards = 0;
        pendingParkourMedalLabel = "";

        if (winner != null) {
            recordTournamentWin(server, winner.getUUID());
            ItemStack diamonds = new ItemStack(Items.DIAMOND, grand ? 12 : 6);
            ItemStack shards = RelicboundMod.RELICS.createShardStack(grand ? 3 : 2);
            if (!winner.getInventory().add(diamonds)) winner.drop(diamonds, false);
            if (!winner.getInventory().add(shards)) winner.drop(shards, false);
            // Parkour medal payout: only after restoreSnapshots put the real
            // survival inventory back, and never into a temp/vaulted inventory.
            if (parkourMedalShards > 0 && mode == Mode.PARKOUR) {
                if (!SessionLock.isProtectedTemporaryInventory(winner)) {
                    ItemStack medalShards = RelicboundMod.RELICS.createShardStack(parkourMedalShards);
                    if (!winner.getInventory().add(medalShards)) winner.drop(medalShards, false);
                    winner.sendSystemMessage(Component.literal(
                                    "[Parkour] " + parkourMedalLabel + " medal reward: +"
                                            + parkourMedalShards + " Shard"
                                            + (parkourMedalShards == 1 ? "" : "s") + "!")
                            .withStyle(ChatFormatting.GOLD), true);
                }
            }
            if (grand && RelicboundMod.STATE.areRelicsUnlocked(RelicboundMod.CONFIG)) {
                if (!RelicboundMod.STATE.getUnclaimedMythics().isEmpty()) {
                    RelicboundMod.RELICS.awardUnclaimedMythic(server, winner);
                } else if (RelicboundMod.RELICS.hasRelicAvailable()) {
                    RelicboundMod.RELICS.awardUnclaimedRelic(server, winner);
                }
            }
            broadcast(server, winner.getName().getString() + " won the " + kind + "!", ChatFormatting.GOLD);
            DiscordEventWebhook.postTournamentWinner(kind, winner.getName().getString(), metric);
        }
        if (server.isRunning()) {
            scheduleDeferredCleanup(server, overworld);
        } else {
            cleanupArena(overworld);
            resetState();
        }
    }

    /** Restores every participant snapshot and schedules a next-tick resync. */
    private void restoreSnapshots(MinecraftServer server) {
        for (UUID id : new ArrayList<>(snapshots.keySet())) {
            PlayerSnapshot snapshot = snapshots.remove(id);
            if (snapshot == null) continue;
            if (mode == Mode.BUILD) clearRelicUndoHistory(id);
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) {
                // Offline player: leave the crash-safe vault entry pending so
                // it is restored on their next join.
                continue;
            }
            snapshot.restore(p, server);
            scheduleReturnVerify(p, snapshot);
            RelicboundMod.RELICS.onPlayerDeath(p);
            vault.remove(id);
        }
        // Clear entries eagerly so a late leave()/disconnect during the
        // deferred cleanup window can never double-restore over winner rewards.
        snapshots.clear();
        vault.save(server);
    }

    /**
     * Defers the parkour teardown for a tick. If anything still needs the
     * active arena immediately (a new signup), {@link #cancelImmediate} is used
     * instead.
     */
    public void cancel(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        restoreSnapshots(server);
        if (phase == Phase.RUNNING && mode == Mode.PARKOUR && server.isRunning()) {
            scheduleDeferredCleanup(server, overworld);
        } else {
            cleanupArena(overworld);
            resetState();
        }
    }

    /** Synchronous cancel used by /relics stop, shutdown and new signups. */
    public void cancelImmediate(MinecraftServer server) {
        ServerLevel overworld = server.overworld();
        restoreSnapshots(server);
        pendingTeleportVerifies.clear();
        cleanupArena(overworld);
        resetState();
    }

    /** Queues a post-return verification one tick after the teleport. */
    private void scheduleReturnVerify(ServerPlayer p, PlayerSnapshot snapshot) {
        if (p == null) return;
        pendingTeleportVerifies.add(new PendingTeleportVerify(
                p.getUUID(), snapshot.dimension,
                snapshot.returnPos.getX() + 0.5, snapshot.returnPos.getY() + 0.5,
                snapshot.returnPos.getZ() + 0.5, snapshot.yRot, snapshot.xRot,
                lastKnownTick + 1L));
    }

    private void scheduleDeferredCleanup(MinecraftServer server, ServerLevel level) {
        pendingArenaCleanup = true;
        pendingArenaCleanupTick = server.getTickCount() + 2L;
        pendingArenaCleanupDimension = level != null ? level.dimension() : Level.OVERWORLD;
    }

    /** Runs queued cross-dimension resyncs and the deferred arena teardown. */
    private void serviceDeferredWork(MinecraftServer server, long tick) {
        if (!pendingTeleportVerifies.isEmpty()) {
            Iterator<PendingTeleportVerify> it = pendingTeleportVerifies.iterator();
            while (it.hasNext()) {
                PendingTeleportVerify verify = it.next();
                if (verify.dueTick() > tick) continue;
                it.remove();
                verifyReturnedPlayer(server, verify);
            }
        }
        if (pendingArenaCleanup && tick >= pendingArenaCleanupTick) {
            pendingArenaCleanup = false;
            ServerLevel level = pendingArenaCleanupDimension != null
                    ? server.getLevel(pendingArenaCleanupDimension) : null;
            if (level == null) level = server.overworld();
            pendingArenaCleanupDimension = null;
            cleanupArena(level);
            resetState();
        }
    }

    /**
     * Re-applies the return teleport through the connection after installing
     * chunk tickets, so VMP/AreaMap tracking cannot be left pointing at an
     * unloaded chunk. Every step is wrapped because a disconnecting player must
     * never take the server tick down.
     */
    private void verifyReturnedPlayer(MinecraftServer server, PendingTeleportVerify verify) {
        try {
            ServerPlayer p = server.getPlayerList().getPlayer(verify.playerId());
            if (p == null) return;
            ServerLevel dest = server.getLevel(verify.dimension());
            if (dest == null) dest = server.overworld();
            BlockPos pos = BlockPos.containing(verify.x(), verify.y(), verify.z());
            dest.getChunkAt(pos);
            GrimExemption.grant(p);
            if (p.level().dimension().equals(dest.dimension())) {
                dest.getChunkSource().move(p);
                p.connection.teleport(verify.x(), verify.y(), verify.z(),
                        verify.yaw(), verify.pitch());
                p.setDeltaMovement(Vec3.ZERO);
                p.resetFallDistance();
            } else if (p.level().dimension().equals(PARKOUR_DIMENSION)) {
                p.teleportTo(dest, verify.x(), verify.y(), verify.z(), Set.of(),
                        verify.yaw(), verify.pitch(), false);
            }
        } catch (Throwable t) {
            RelicboundMod.LOGGER.warn("[Tourney] Could not resync returned player {}",
                    verify.playerId(), t);
        }
    }

    private void endPreviewOnDisconnect(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        UUID id = player.getUUID();
        PreviewReturn spot = previewReturns.remove(id);
        SavedPreviewSnapshot rec = persistedPreviewSnapshots.remove(id);
        PreviewInventory saved = previewInventories.remove(id);
        boolean hadSession = previewSessions.remove(id) != null || spot != null || saved != null || rec != null;
        clearPreviewRuntimeState(id);
        if (spot == null && rec != null) spot = previewSpotFromRecord(rec);
        // Teleport back to the saved Overworld return spot BEFORE restoring
        // the real inventory so logout never strands preview tools in place.
        if (spot != null) teleportPreviewerHome(server, player, spot, false);
        if (saved != null) {
            saved.restore(player);
        } else if (rec != null) {
            restorePreviewInventoryFromRecord(server, player, rec);
        }
        if (hadSession || rec != null) savePreviewSnapshots(server);
    }

    /** Restores any inventory snapshot whose stored return spot was already gone. */
    private void restoreOrphanPreviewInventories(MinecraftServer server) {
        if (server == null) return;
        Set<UUID> ids = new LinkedHashSet<>(previewInventories.keySet());
        ids.addAll(persistedPreviewSnapshots.keySet());
        ids.addAll(previewSessions.keySet());
        for (UUID id : new ArrayList<>(ids)) {
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (p == null) continue;
            returnPreviewer(server, id);
        }
    }

    private static Path arenaMarkerPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(MARKER_FILE);
    }

    /** Encodes pre-existing non-air states into a compact marker palette. */
    private static void recordPreexisting(ArenaMarker marker,
                                          Map<String, Integer> encodedIndex,
                                          Map<BlockPos, BlockState> states) {
        for (Map.Entry<BlockPos, BlockState> entry : states.entrySet()) {
            BlockState state = entry.getValue();
            if (state == null || state.isAir()) continue;
            String encoded = NbtUtils.writeBlockState(state).toString();
            Integer idx = encodedIndex.get(encoded);
            if (idx == null) {
                idx = marker.preexistingPalette.size();
                marker.preexistingPalette.add(encoded);
                encodedIndex.put(encoded, idx);
            }
            BlockPos pos = entry.getKey();
            marker.preexisting.add(new int[]{pos.getX(), pos.getY(), pos.getZ(), idx});
        }
    }

    private void saveArenaMarker(MinecraftServer server) {
        ArenaMarker marker = new ArenaMarker();
        for (PlacedStructure ps : placedStructures) {
            marker.structures.add(new int[]{ps.min().getX(), ps.min().getY(), ps.min().getZ(),
                    ps.sizeX(), ps.sizeY(), ps.sizeZ()});
        }
        for (BlockPos p : placedArenaBlocks) {
            marker.blocks.add(new int[]{p.getX(), p.getY(), p.getZ()});
        }
        for (BlockPos p : playerPlacedArenaBlocks) {
            marker.playerPlacedBlocks.add(new int[]{p.getX(), p.getY(), p.getZ()});
        }
        for (PlotClearBox box : buildPlotClearBoxes()) {
            marker.buildPlotVolumes.add(new int[]{
                    box.min().getX(), box.min().getY(), box.min().getZ(),
                    box.max().getX(), box.max().getY(), box.max().getZ()});
        }
        // Preserve the pre-existing non-air states compactly: recovery clears
        // only cells that were originally air, then restores these states.
        Map<String, Integer> preexistingIndex = new LinkedHashMap<>();
        recordPreexisting(marker, preexistingIndex, structureArenaPreviousStates);
        recordPreexisting(marker, preexistingIndex, arenaPreviousStates);
        recordBlockEntities(marker, arenaPreviousBlockEntities);
        recordBlockEntities(marker, structureArenaPreviousBlockEntities);
        Path file = arenaMarkerPath(server);
        try {
            if (marker.structures.isEmpty() && marker.blocks.isEmpty()
                    && marker.playerPlacedBlocks.isEmpty()
                    && marker.buildPlotVolumes.isEmpty()
                    && marker.blockEntities.isEmpty()) {
                JsonSaveQueue.cancel(file);
                Files.deleteIfExists(file);
                return;
            }
            if (!JsonSaveQueue.writeNowChecked(file, MARKER_GSON.toJson(marker))) {
                RelicboundMod.LOGGER.warn("[Tourney] Failed to write arena cleanup marker");
            }
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to write arena cleanup marker", e);
        }
    }

    private static void recordBlockEntities(ArenaMarker marker, Map<BlockPos, CompoundTag> source) {
        if (source == null || source.isEmpty()) return;
        for (Map.Entry<BlockPos, CompoundTag> entry : source.entrySet()) {
            BlockPos pos = entry.getKey();
            CompoundTag tag = entry.getValue();
            if (pos == null || tag == null) continue;
            MarkerBlockEntity saved = new MarkerBlockEntity();
            saved.x = pos.getX();
            saved.y = pos.getY();
            saved.z = pos.getZ();
            saved.nbt = tag.toString();
            marker.blockEntities.add(saved);
        }
    }

    private void deleteArenaMarker(MinecraftServer server) {
        Path file = arenaMarkerPath(server);
        JsonSaveQueue.cancel(file);
        try {
            Files.deleteIfExists(file);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to delete arena cleanup marker", e);
        }
    }

    /** On startup, remove any arena left behind by a hard crash. */
    public void cleanupArenaMarker(MinecraftServer server) {
        Path file = arenaMarkerPath(server);
        if (!Files.exists(file)) return;
        try {
            ArenaMarker marker = MARKER_GSON.fromJson(Files.readString(file), ArenaMarker.class);
            ServerLevel level = server.overworld();
            boolean preserving = marker != null && marker.version >= 2;

            // Version-2 markers record every pre-existing non-air block.  We
            // restore those exactly and only clear cells that were originally
            // air, so a crash cleanup can never wipe terrain or player builds.
            Map<BlockPos, BlockState> restore = new LinkedHashMap<>();
            if (preserving && marker.preexisting != null && marker.preexistingPalette != null) {
                List<BlockState> palette = new ArrayList<>();
                for (String encoded : marker.preexistingPalette) {
                    BlockState state = Blocks.AIR.defaultBlockState();
                    try {
                        CompoundTag tag = TagParser.parseCompoundFully(encoded);
                        state = NbtUtils.readBlockState(level.holderLookup(Registries.BLOCK), tag);
                    } catch (Exception e) {
                        RelicboundMod.LOGGER.warn("[Tourney] Could not decode pre-existing arena state", e);
                    }
                    palette.add(state);
                }
                for (int[] r : marker.preexisting) {
                    if (r == null || r.length < 4) continue;
                    int idx = r[3];
                    if (idx < 0 || idx >= palette.size()) continue;
                    BlockState state = palette.get(idx);
                    if (state == null || state.isAir()) continue;
                    restore.put(new BlockPos(r[0], r[1], r[2]), state);
                }
            }

            Set<BlockPos> positions = new LinkedHashSet<>();
            if (marker != null) {
                if (marker.structures != null) {
                    for (int[] r : marker.structures) {
                        if (r == null || r.length < 6) continue;
                        BlockPos sMin = new BlockPos(r[0], r[1], r[2]);
                        BlockPos sMax = sMin.offset(r[3] - 1, r[4] - 1, r[5] - 1);
                        for (BlockPos bp : BlockPos.betweenClosed(sMin, sMax)) {
                            positions.add(bp.immutable());
                        }
                    }
                }
                if (marker.blocks != null) {
                    for (int[] p : marker.blocks) {
                        if (p == null || p.length < 3) continue;
                        positions.add(new BlockPos(p[0], p[1], p[2]));
                    }
                }
                if (marker.playerPlacedBlocks != null) {
                    for (int[] p : marker.playerPlacedBlocks) {
                        if (p == null || p.length < 3) continue;
                        positions.add(new BlockPos(p[0], p[1], p[2]));
                    }
                }
                if (marker.buildPlotVolumes != null) {
                    for (int[] r : marker.buildPlotVolumes) {
                        if (r == null || r.length < 6) continue;
                        BlockPos vMin = new BlockPos(r[0], r[1], r[2]);
                        BlockPos vMax = new BlockPos(r[3], r[4], r[5]);
                        BlockPos low = new BlockPos(Math.min(vMin.getX(), vMax.getX()),
                                Math.min(vMin.getY(), vMax.getY()),
                                Math.min(vMin.getZ(), vMax.getZ()));
                        BlockPos high = new BlockPos(Math.max(vMin.getX(), vMax.getX()),
                                Math.max(vMin.getY(), vMax.getY()),
                                Math.max(vMin.getZ(), vMax.getZ()));
                        for (BlockPos bp : BlockPos.betweenClosed(low, high)) {
                            positions.add(bp.immutable());
                        }
                    }
                }
            }
            if (preserving) {
                positions.removeAll(restore.keySet());
            }

            BlockPos min = null;
            BlockPos max = null;
            for (BlockPos pos : positions) {
                min = min == null ? pos : new BlockPos(
                        Math.min(min.getX(), pos.getX()),
                        Math.min(min.getY(), pos.getY()),
                        Math.min(min.getZ(), pos.getZ()));
                max = max == null ? pos : new BlockPos(
                        Math.max(max.getX(), pos.getX()),
                        Math.max(max.getY(), pos.getY()),
                        Math.max(max.getZ(), pos.getZ()));
            }
            for (BlockPos pos : restore.keySet()) {
                min = min == null ? pos : new BlockPos(
                        Math.min(min.getX(), pos.getX()),
                        Math.min(min.getY(), pos.getY()),
                        Math.min(min.getZ(), pos.getZ()));
                max = max == null ? pos : new BlockPos(
                        Math.max(max.getX(), pos.getX()),
                        Math.max(max.getY(), pos.getY()),
                        Math.max(max.getZ(), pos.getZ()));
            }
            if (min != null && max != null) {
                preloadChunks(level, min, max);
            }

            // Top-down, drop-safe clear of cells that were originally air.
            List<BlockPos> ordered = new ArrayList<>(positions);
            ordered.sort(Comparator.comparingInt((BlockPos pos) -> pos.getY()).reversed());
            int cleared = 0;
            for (BlockPos pos : ordered) {
                if (!level.getBlockState(pos).isAir()) {
                    level.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
                    cleared++;
                }
            }
            // Restore the original non-air blocks without neighbour drops.
            for (Map.Entry<BlockPos, BlockState> entry : restore.entrySet()) {
                level.setBlock(entry.getKey(), entry.getValue(), CLEAR_FLAGS);
            }
            // Restore saved BlockEntity NBT (chests, signs, spawners, etc.).
            if (marker != null && marker.blockEntities != null) {
                for (MarkerBlockEntity saved : marker.blockEntities) {
                    if (saved == null || saved.nbt == null || saved.nbt.isBlank()) continue;
                    BlockPos pos = new BlockPos(saved.x, saved.y, saved.z);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) continue;
                    try {
                        CompoundTag tag = TagParser.parseCompoundFully(saved.nbt);
                        BlockEntity be = BlockEntity.loadStatic(pos, state, tag, level.registryAccess());
                        if (be != null) level.setBlockEntity(be);
                    } catch (Exception e) {
                        RelicboundMod.LOGGER.warn("[Tourney] Could not restore BlockEntity at {}", pos, e);
                    }
                }
            }

            Files.deleteIfExists(file);
            if (min != null && max != null) {
                scheduleItemSweep(server, level, min, max);
            }
            RelicboundMod.LOGGER.warn(
                    "[Tourney] Cleaned up {} leftover arena block(s) after an unclean shutdown",
                    cleared);
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Tourney] Failed to clean up crashed arena marker", e);
        }
    }

    /** Bounding box around the active course markers, used for transient sweeps. */
    private AABB parkourCourseBox() {
        if (parkourSpawnPoint == null || parkourFinish == null) return null;
        int minX = parkourSpawnPoint.getX();
        int minY = parkourSpawnPoint.getY();
        int minZ = parkourSpawnPoint.getZ();
        int maxX = minX, maxY = minY, maxZ = minZ;
        List<BlockPos> points = new ArrayList<>(parkourCheckpointPositions);
        points.add(parkourSpawnPoint);
        points.add(parkourFinish);
        for (BlockPos pos : points) {
            if (pos == null) continue;
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
        }
        return new AABB(minX - 8, minY - 16, minZ - 8, maxX + 9, maxY + 24, maxZ + 9);
    }

    /**
     * Moves any non-participant standing in a temporary structure volume to
     * safe ground nearby (or world spawn) before paste/cleanup writes blocks.
     */
    private void evacuateBystanders(ServerLevel level, AABB box) {
        if (level == null || box == null) return;
        AABB padded = box.inflate(2.0);
        for (ServerPlayer player : new ArrayList<>(level.getPlayers(
                candidate -> candidate != null && padded.contains(candidate.position())))) {
            if (isParticipant(player.getUUID())) continue;
            EvacSpot spot = findEvacuationSpot(level, padded, player.blockPosition());
            ServerLevel dest = spot.level() != null ? spot.level() : level;
            GrimExemption.grant(player);
            dest.getChunkAt(spot.pos());
            player.teleportTo(dest, spot.pos().getX() + 0.5, spot.pos().getY() + 0.5,
                    spot.pos().getZ() + 0.5, Set.of(), player.getYRot(), player.getXRot(), false);
            player.setDeltaMovement(Vec3.ZERO);
            player.resetFallDistance();
            player.sendSystemMessage(Component.literal(
                            "[Relicbound] Moved you clear of a temporary arena structure.")
                    .withStyle(ChatFormatting.YELLOW));
        }
    }

    /** Evacuation sweep over every arena/parkour/build volume tracked for cleanup. */
    private void evacuateTrackedBystanders(ServerLevel level) {
        AABB active = activeArenaBox();
        if (active != null) evacuateBystanders(level, active);
        for (PlacedStructure ps : placedStructures) {
            BlockPos min = ps.min();
            BlockPos max = min.offset(ps.sizeX() - 1, ps.sizeY() - 1, ps.sizeZ() - 1);
            evacuateBystanders(level, new AABB(min.getX(), min.getY(), min.getZ(),
                    max.getX() + 1, max.getY() + 1, max.getZ() + 1));
        }
        if (!placedArenaBlocks.isEmpty()) {
            BlockPos min = null;
            BlockPos max = null;
            for (BlockPos pos : placedArenaBlocks) {
                min = min == null ? pos : new BlockPos(
                        Math.min(min.getX(), pos.getX()),
                        Math.min(min.getY(), pos.getY()),
                        Math.min(min.getZ(), pos.getZ()));
                max = max == null ? pos : new BlockPos(
                        Math.max(max.getX(), pos.getX()),
                        Math.max(max.getY(), pos.getY()),
                        Math.max(max.getZ(), pos.getZ()));
            }
            if (min != null && max != null) {
                evacuateBystanders(level, new AABB(min.getX(), min.getY(), min.getZ(),
                        max.getX() + 1, max.getY() + 1, max.getZ() + 1));
            }
        }
        for (Map.Entry<UUID, BlockPos> entry : buildPlotCenters.entrySet()) {
            BlockPos center = entry.getValue();
            if (center == null) continue;
            int radius = Math.max(9, buildPlotRadii.getOrDefault(entry.getKey(), 9));
            evacuateBystanders(level, new AABB(
                    center.getX() - radius, center.getY() - 2, center.getZ() - radius,
                    center.getX() + radius + 1, center.getY() + 29, center.getZ() + radius + 1));
        }
    }

    /**
     * Finds a sky-exposed, dry, solid column just outside the volume. It never
     * scans down through caves: it asks the heightmap for the top block and
     * only accepts a spot that can see the sky. In a void dimension, or when
     * no sky-exposed column exists, it falls back to the Overworld spawn.
     */
    private EvacSpot findEvacuationSpot(ServerLevel level, AABB padded, BlockPos around) {
        MinecraftServer server = level.getServer();
        if (server == null) return new EvacSpot(level, around.above());
        // The parkour dimension is intentionally empty; never drop players into it.
        if (level.dimension().equals(PARKOUR_DIMENSION)) {
            return overworldSpawnSpot(server);
        }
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
        // No sky-exposed dry ground around the perimeter: use the Overworld.
        return overworldSpawnSpot(server);
    }

    /** Highest solid, sky-exposed, dry block at this column, or null. */
    private static BlockPos topSolidGround(ServerLevel level, int x, int z) {
        BlockPos probe = new BlockPos(x, level.getMinY() + 1, z);
        level.getChunkAt(probe);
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

    /** Solid, non-fluid block with two dry air blocks above and open sky. */
    private static boolean isSafeGround(ServerLevel level, BlockPos pos) {
        BlockState state = level.getBlockState(pos);
        return !state.isAir() && state.blocksMotion()
                && state.getFluidState().isEmpty()
                && level.getBlockState(pos.above()).isAir()
                && level.getBlockState(pos.above(2)).isAir()
                && level.canSeeSky(pos.above());
    }

    /**
     * A stored preview return is only trusted when its feet/head are not
     * embedded in a collision shape. The saved spot itself does not need open
     * sky (bases and caves are legitimate); it only fails for suffocation or
     * out-of-world positions (the classic (0,0,0)-inside-deepslate bug).
     */
    private static boolean isPreviewReturnSafe(ServerLevel level, BlockPos feet, double exactY) {
        if (feet.getY() < level.getMinY() || feet.getY() >= level.getMaxY()) return false;
        if (isInsideCollision(level, feet, exactY)) return false;
        BlockPos head = BlockPos.containing(feet.getX() + 0.5, exactY + 1.0, feet.getZ() + 0.5);
        return !isInsideCollision(level, head, exactY + 1.0);
    }

    private static boolean isInsideCollision(ServerLevel level, BlockPos pos, double y) {
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) return false;
        net.minecraft.world.phys.shapes.VoxelShape shape =
                state.getCollisionShape(level, pos);
        if (shape.isEmpty()) return false;
        double top = pos.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
        return y < top - 1.0e-4;
    }

    private void cleanupArena(ServerLevel level) {
        MinecraftServer server = level.getServer();
        // Restore previewers before anything is cleared, then make sure nobody
        // is left standing in the custom parkour dimension after a preview.
        returnPreviewers(server);
        restoreOrphanPreviewInventories(server);
        previewInventories.clear();
        evacuateParkourBystanders(server);
        // Clear transient items only; the preloaded .mca architecture stays.
        if (activeCoursePlacedInDimension && activeParkourLevel != null) {
            AABB parkourBox = parkourCourseBox();
            if (parkourBox != null) sweepParkourTransients(activeParkourLevel, parkourBox);
        }
        // Nobody may be standing in a volume that is about to be restored or
        // cleared; move non-participants to nearby ground first.
        evacuateTrackedBystanders(level);
        if (soloPvpBotUuid != null) {
            var bot = level.getEntity(soloPvpBotUuid);
            if (bot != null) bot.discard();
            soloPvpBotUuid = null;
        }
        // Remove any build-kit blocks placed inside the PvP arena before the
        // structure/procedural cleanup restores the world underneath.
        for (BlockPos pos : new ArrayList<>(playerPlacedArenaBlocks)) {
            if (!level.getBlockState(pos).isAir()) {
                level.setBlock(pos, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
            }
        }
        playerPlacedArenaBlocks.clear();
        // Build Challenge leaves arbitrary player-placed blocks above each plot;
        // clear the whole volume and remove dropped items before restoring the
        // underlying world blocks.
        clearBuildPlotVolumes(level);
        // Restoring block states in an unloaded chunk silently writes air.
        // Force-load the union of every arena/structure volume first.
        BlockPos preMin = null;
        BlockPos preMax = null;
        for (PlacedStructure ps : placedStructures) {
            BlockPos sMin = ps.min();
            BlockPos sMax = sMin.offset(ps.sizeX() - 1, ps.sizeY() - 1, ps.sizeZ() - 1);
            preMin = preMin == null ? sMin : new BlockPos(
                    Math.min(preMin.getX(), sMin.getX()),
                    Math.min(preMin.getY(), sMin.getY()),
                    Math.min(preMin.getZ(), sMin.getZ()));
            preMax = preMax == null ? sMax : new BlockPos(
                    Math.max(preMax.getX(), sMax.getX()),
                    Math.max(preMax.getY(), sMax.getY()),
                    Math.max(preMax.getZ(), sMax.getZ()));
        }
        for (BlockPos bp : placedArenaBlocks) {
            preMin = preMin == null ? bp : new BlockPos(
                    Math.min(preMin.getX(), bp.getX()),
                    Math.min(preMin.getY(), bp.getY()),
                    Math.min(preMin.getZ(), bp.getZ()));
            preMax = preMax == null ? bp : new BlockPos(
                    Math.max(preMax.getX(), bp.getX()),
                    Math.max(preMax.getY(), bp.getY()),
                    Math.max(preMax.getZ(), bp.getZ()));
        }
        if (preMin != null && preMax != null) {
            preloadChunks(level, preMin, preMax);
        }
        BlockPos cleanupMin = null;
        BlockPos cleanupMax = null;
        if (!placedStructures.isEmpty()) {
            Set<BlockPos> positions = new LinkedHashSet<>();
            for (PlacedStructure ps : placedStructures) {
                BlockPos min = ps.min();
                BlockPos max = min.offset(ps.sizeX() - 1, ps.sizeY() - 1, ps.sizeZ() - 1);
                for (BlockPos bp : BlockPos.betweenClosed(min, max)) {
                    positions.add(bp.immutable());
                }
                cleanupMin = cleanupMin == null ? min : new BlockPos(
                        Math.min(cleanupMin.getX(), min.getX()),
                        Math.min(cleanupMin.getY(), min.getY()),
                        Math.min(cleanupMin.getZ(), min.getZ()));
                cleanupMax = cleanupMax == null ? max : new BlockPos(
                        Math.max(cleanupMax.getX(), max.getX()),
                        Math.max(cleanupMax.getY(), max.getY()),
                        Math.max(cleanupMax.getZ(), max.getZ()));
            }
            // Top-down, drop-safe clear; attached blocks never pop as items.
            List<BlockPos> ordered = new ArrayList<>(positions);
            ordered.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
            for (BlockPos ip : ordered) {
                if (!level.getBlockState(ip).isAir()) {
                    level.setBlock(ip, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
                }
            }
            restoreStructurePreviousStates(level);
            placedStructures.clear();
        }
        // ALWAYS restore placedArenaBlocks/arenaPreviousStates, even when a
        // structure was placed: overflow procedural Build plots use place()
        // and would otherwise stamp their floors permanently into the world.
        List<BlockPos> ordered = new ArrayList<>(placedArenaBlocks);
        ordered.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
        for (BlockPos bp : ordered) {
            BlockState previous = arenaPreviousStates.getOrDefault(bp, Blocks.AIR.defaultBlockState());
            level.setBlock(bp, previous, CLEAR_FLAGS);
            CompoundTag tag = arenaPreviousBlockEntities.get(bp);
            if (tag != null) {
                BlockEntity be = BlockEntity.loadStatic(bp, previous, tag, level.registryAccess());
                if (be != null) level.setBlockEntity(be);
            }
            cleanupMin = cleanupMin == null ? bp : new BlockPos(
                    Math.min(cleanupMin.getX(), bp.getX()),
                    Math.min(cleanupMin.getY(), bp.getY()),
                    Math.min(cleanupMin.getZ(), bp.getZ()));
            cleanupMax = cleanupMax == null ? bp : new BlockPos(
                    Math.max(cleanupMax.getX(), bp.getX()),
                    Math.max(cleanupMax.getY(), bp.getY()),
                    Math.max(cleanupMax.getZ(), bp.getZ()));
        }
        placedArenaBlocks.clear();
        arenaPreviousStates.clear();
        arenaPreviousBlockEntities.clear();
        structureArenaPreviousStates.clear();
        structureArenaPreviousBlockEntities.clear();
        arenaSpawn = null;
        arenaPrebuilt = false;
        parkourPrebuilt = false;
        buildPrebuilt = false;
        parkourSpawnPoint = null;
        parkourFinishPoint = null;
        parkourCheckpointPositions.clear();
        parkourCheckpointInstances.clear();
        activeParkourCourse = null;
        parkourOrigin = null;
        parkourSpawnYaw = 0.0f;
        parkourSpawnPitch = 0.0f;
        arenaSpawnYaw = 0.0f;
        activeParkourLevel = null;
        activeCoursePlacedInDimension = false;
        parkourCheckpointIndex.clear();
        parkourResetCooldownTick.clear();
        parkourCheckpointReachedTick.clear();
        parkourBestDistanceToNext.clear();
        parkourMovedPastStart.clear();
        prebuiltBuildPlotCenters.clear();
        prebuiltBuildPlotRadius = 9;
        parkourFinish = null;
        parkourCheckpoint = null;
        parkourCheckpoints.clear();
        parkourReachedCheckpoints.clear();
        buildPlotCenters.clear();
        buildPlotRadii.clear();
        if (server != null && cleanupMin != null && cleanupMax != null) {
            scheduleItemSweep(server, level, cleanupMin, cleanupMax);
        }
        resetPvpRuntimeState();
        deleteArenaMarker(server);
    }

    /**
     * Clears a 19x19x28 volume above every active/prebuilt build plot and
     * discards any ItemEntity dropped inside it. Structure plots may use a
     * larger radius, so the stored per-player radius is honoured as a minimum.
     */
    private void clearBuildPlotVolumes(ServerLevel level) {
        List<PlotClearBox> boxes = buildPlotClearBoxes();
        if (boxes.isEmpty()) return;
        MinecraftServer server = level.getServer();
        // Discard every non-player entity spawned/stashed inside the plots
        // (Creative chest minecarts, item frames, boats, mobs, etc.).
        sweepBuildPlotEntities(level);
        for (PlotClearBox clearBox : boxes) {
            BlockPos min = clearBox.min();
            BlockPos max = clearBox.max();
            preloadChunks(level, min, max);
            List<BlockPos> ordered = new ArrayList<>();
            for (BlockPos bp : BlockPos.betweenClosed(min, max)) {
                ordered.add(bp.immutable());
            }
            // Top-down, drop-safe clear so banners/torches/carpets never pop.
            ordered.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
            for (BlockPos bp : ordered) {
                if (!level.getBlockState(bp).isAir()) {
                    level.setBlock(bp, Blocks.AIR.defaultBlockState(), CLEAR_FLAGS);
                }
            }
            if (server != null) {
                scheduleItemSweep(server, level, min, max);
            } else {
                sweepDroppedEntities(level, itemSweepBox(level, min, max));
            }
        }
    }

    private void servicePendingItemSweep(MinecraftServer server, long tick) {
        if (pendingItemSweepBox == null || tick < pendingItemSweepTick) return;
        sweepDroppedEntities(server.overworld(), pendingItemSweepBox);
        pendingItemSweepBox = null;
    }

    private void scheduleItemSweep(MinecraftServer server, ServerLevel level, BlockPos min, BlockPos max) {
        AABB box = itemSweepBox(level, min, max);
        // Wipe anything that popped during this very tick...
        sweepDroppedEntities(level, box);
        // ...then re-check once more a few ticks later for stragglers.
        if (pendingItemSweepBox == null) {
            pendingItemSweepBox = box;
        } else {
            AABB p = pendingItemSweepBox;
            pendingItemSweepBox = new AABB(
                    Math.min(p.minX, box.minX), Math.min(p.minY, box.minY), Math.min(p.minZ, box.minZ),
                    Math.max(p.maxX, box.maxX), Math.max(p.maxY, box.maxY), Math.max(p.maxZ, box.maxZ));
        }
        pendingItemSweepTick = Math.max(pendingItemSweepTick, server.getTickCount() + 5L);
    }

    private static AABB itemSweepBox(ServerLevel level, BlockPos min, BlockPos max) {
        double sweepMinY = Math.max(level.getMinY(), min.getY() - 4);
        return new AABB(
                min.getX() - 2.0, sweepMinY, min.getZ() - 2.0,
                max.getX() + 3.0, max.getY() + 3.0, max.getZ() + 3.0);
    }

    private static void sweepDroppedEntities(ServerLevel level, AABB box) {
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
            item.discard();
        }
        for (FallingBlockEntity falling : level.getEntitiesOfClass(FallingBlockEntity.class, box)) {
            falling.discard();
        }
    }

    /** Items + projectiles left behind on a preloaded course; never touches blocks. */
    private static void sweepParkourTransients(ServerLevel level, AABB box) {
        sweepDroppedEntities(level, box);
        for (AbstractArrow arrow : level.getEntitiesOfClass(AbstractArrow.class, box)) {
            arrow.discard();
        }
        for (net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl pearl
                : level.getEntitiesOfClass(
                net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl.class, box)) {
            pearl.discard();
        }
    }

    private void resetState() {
        if (bossBar != null) {
            bossBar.removeAllPlayers();
            bossBar = null;
        }
        participants.clear();
        matchParticipants.clear();
        alivePvp.clear();
        snapshots.clear();
        buildVotes.clear();
        buildPlotCenters.clear();
        buildPlotRadii.clear();
        arenaSpawn = null;
        arenaPrebuilt = false;
        parkourPrebuilt = false;
        buildPrebuilt = false;
        parkourSpawnPoint = null;
        parkourFinishPoint = null;
        parkourCheckpointPositions.clear();
        parkourCheckpointInstances.clear();
        activeParkourCourse = null;
        parkourOrigin = null;
        parkourSpawnYaw = 0.0f;
        parkourSpawnPitch = 0.0f;
        arenaSpawnYaw = 0.0f;
        activeParkourLevel = null;
        activeCoursePlacedInDimension = false;
        previewReturns.clear();
        previewSessions.clear();
        previewInventories.clear();
        pendingArenaCleanup = false;
        pendingArenaCleanupDimension = null;
        parkourCheckpointIndex.clear();
        parkourResetCooldownTick.clear();
        parkourCheckpointReachedTick.clear();
        parkourBestDistanceToNext.clear();
        parkourMovedPastStart.clear();
        prebuiltBuildPlotCenters.clear();
        prebuiltBuildPlotRadius = 9;
        placedStructures.clear();
        parkourStartTick = 0L;
        parkourCheckpoints.clear();
        parkourReachedCheckpoints.clear();
        pendingWinnerMetric = "";
        pendingParkourMedalShards = 0;
        pendingParkourMedalLabel = "";
        resetPvpRuntimeState();
        phase = Phase.IDLE;
    }

    private void broadcast(MinecraftServer server, String msg, ChatFormatting color) {
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[TOURNEY] ").withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD)
                        .append(Component.literal(msg).withStyle(color)),
                false
        );
    }
}
