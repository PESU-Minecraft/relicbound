package com.relicbound.relic;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.relicbound.RelicboundMod;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.tournament.TournamentVault;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.SessionLock;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Per-player isolated void test ranges for {@code /relics test}.
 *
 * <p>Each tester gets the lowest free slot in an isolated 25x25 void island
 * generated in {@code relicbound:parkour} (or the Overworld at Y=280 when the
 * parkour dimension is unavailable). Islands are 1,024 blocks apart and stay
 * thousands of blocks away from the parkour courses and duel kit-edit chamber.</p>
 *
 * <p>The player's live state is snapshotted atomically to
 * {@code world/data/relicbound_test_snapshots.json} before the live inventory
 * is swapped for test gear, then restored on leave, disconnect or boot
 * recovery. Every spawned item is tagged {@code relicbound_test_item=true} so
 * leaked test gear can be stripped by RelicManager/pickup/restore hooks.</p>
 */
public class RelicTestRangeManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(RelicTestRangeManager.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final String SNAPSHOT_FILE = "relicbound_test_snapshots.json";
    public static final String TEST_ITEM_KEY = "relicbound_test_item";
    public static final String TEST_UTILITY_KEY = "relicbound_test_utility";
    public static final String TEST_DUMMY_TAG = "relicbound_test_dummy";

    public static final int PARKOUR_BASE_Y = 200;
    public static final int OVERWORLD_FALLBACK_BASE_Y = 280;
    public static final int ORIGIN_X = 4096;
    public static final int ORIGIN_Z = 4096;
    public static final int SLOT_STRIDE = 1024;
    public static final int ISLAND_RADIUS = 12;
    public static final int CLEAR_RADIUS = 13;
    public static final int BUILD_MAX_RADIUS = ISLAND_RADIUS;
    public static final int BUILD_MAX_HEIGHT = 16;
    public static final int EXPLOSION_PROTECT_RADIUS = CLEAR_RADIUS + 2;
    public static final int EXPLOSION_PROTECT_BELOW = 16;
    public static final int EXPLOSION_PROTECT_ABOVE = Math.max(CLEAR_RADIUS + 6, BUILD_MAX_HEIGHT + 6);
    public static final int DUMMY_MAX_HEALTH = 200;
    public static final int DUMMY_HEAL_TICKS = 60;
    public static final long DPS_WINDOW_MS = 5000L;
    public static final long FEEDBACK_THROTTLE_MS = 150L;
    public static final int LOW_ARROW_THRESHOLD = 16;

    public static final int SELECTOR_SIZE = 27;
    private static final int SET_FLAGS = 2;
    private static final int DUMMY_CLEAN_RADIUS = 4;
    private static final int MAX_SCAN_DEPTH = 16;
    private static final int MAX_SCAN_STACKS = 4096;

    private static final Set<UUID> DUMMY_REGISTRY = ConcurrentHashMap.newKeySet();

    private static final List<RelicType> BASE_COMBAT_RELICS = List.of(
            RelicType.STORMCALLER_AXE,
            RelicType.PHANTOM_BLADE,
            RelicType.BLOODFANG_MACE,
            RelicType.SOULREAPER_BOW,
            RelicType.DAWNBREAKER,
            RelicType.WHISPERWIND,
            RelicType.BLIGHT_SCYTHE
    );

    private static final List<RelicType> MYTHIC_RELICS = List.of(
            RelicType.STORMCALLER_AXE,
            RelicType.PHANTOM_BLADE,
            RelicType.BLOODFANG_MACE,
            RelicType.SOULREAPER_BOW
    );

    private final Map<UUID, Session> sessions = new LinkedHashMap<>();
    private final Map<UUID, SavedPlayer> pending = new LinkedHashMap<>();
    private boolean loaded;

    // ------------------------------------------------------------------
    // Crash-safe snapshot shape
    // ------------------------------------------------------------------

    /** Same JSON shape as the duel/tournament vault, plus arena cleanup hints. */
    public static class SavedPlayer {
        public String uuid;
        public String name;
        public String dimension;
        public int x, y, z;
        public float yRot, xRot;
        public int xpLevel;
        public float xpProgress;
        public float health;
        public int foodLevel;
        public float saturation;
        public int selectedSlot;
        public String gameType;
        public String carried;
        public String backpack;
        public List<String> effects = new ArrayList<>();
        public List<String> items = new ArrayList<>();
        public Map<String, Long> savedCooldowns = new LinkedHashMap<>();
        public int slot = -1;
        public String arenaDimension;
        public int arenaBaseY;
    }

    /** One damage event in a dummy's rolling window. */
    public static final class HitSample {
        public final long timestampMs;
        public final double amount;

        public HitSample(long timestampMs, double amount) {
            this.timestampMs = timestampMs;
            this.amount = amount;
        }

        public long timestampMs() {
            return timestampMs;
        }

        public long timeMs() {
            return timestampMs;
        }

        public double amount() {
            return amount;
        }
    }

    private static final class DummySpec {
        final String name;
        final String label;
        final double x, y, z;
        final boolean armored;

        DummySpec(String name, String label, double x, double y, double z, boolean armored) {
            this.name = name;
            this.label = label;
            this.x = x;
            this.y = y;
            this.z = z;
            this.armored = armored;
        }
    }

    private static final class DummyState {
        final DummySpec spec;
        UUID entityId;
        Entity entity;
        final Deque<HitSample> samples = new ArrayDeque<>();
        long lastDamageTick = Long.MIN_VALUE;
        long lastFeedbackMs;
        float lastHealth;

        DummyState(DummySpec spec) {
            this.spec = spec;
        }
    }

    private static final class Session {
        final UUID playerId;
        final int slot;
        final int centerX;
        final int baseY;
        final int centerZ;
        final String dimensionId;
        final List<DummyState> dummies = new ArrayList<>();
        final Map<String, Long> savedCooldowns = new LinkedHashMap<>();
        boolean enchantsOn;

        Session(UUID playerId, int slot, int centerX, int baseY, int centerZ, String dimensionId) {
            this.playerId = playerId;
            this.slot = slot;
            this.centerX = centerX;
            this.baseY = baseY;
            this.centerZ = centerZ;
            this.dimensionId = dimensionId;
        }
    }

    private record Destination(ServerLevel level, int baseY) {
    }

    // ------------------------------------------------------------------
    // Pure helpers (unit-testable without a running server)
    // ------------------------------------------------------------------

    /**
     * Arena origin for a slot: {@code x = 4096 + slot * 1024, y = baseY, z = 4096}.
     * A 1,024-block stride guarantees players can never see, hear, hit or
     * trigger abilities on another player's island.
     */
    public static int[] slotOrigin(int slot, int baseY) {
        return new int[] { ORIGIN_X + slot * SLOT_STRIDE, baseY, ORIGIN_Z };
    }

    /**
     * Editable interior bounds on a player's own island. The floor layer
     * ({@code y <= baseY}) is protected; only the air volume above it up to
     * 16 blocks high inside the 25x25 footprint may be built in/cleared.
     */
    public static boolean isInsideBuildBounds(BlockPos pos, int centerX, int baseY, int centerZ) {
        if (pos == null) return false;
        int dx = Math.abs(pos.getX() - centerX);
        int dz = Math.abs(pos.getZ() - centerZ);
        int y = pos.getY();
        return dx <= BUILD_MAX_RADIUS && dz <= BUILD_MAX_RADIUS
                && y > baseY && y <= baseY + BUILD_MAX_HEIGHT;
    }

    /**
     * 5-second rolling DPS over a list of timestamped hit samples. Samples
     * outside {@code [nowMs - windowMs, nowMs]} (including future timestamps)
     * are ignored.
     */
    public static double rollingDps(List<HitSample> samples, long nowMs, long windowMs) {
        if (samples == null || samples.isEmpty() || windowMs <= 0L) return 0.0;
        double total = 0.0;
        for (HitSample sample : samples) {
            if (sample == null) continue;
            long age = nowMs - sample.timestampMs;
            if (age < 0L || age > windowMs) continue;
            if (Double.isFinite(sample.amount) && sample.amount > 0.0) {
                total += sample.amount;
            }
        }
        return total / (windowMs / 1000.0);
    }

    /** True when the stack was created by the test range (safe to strip). */
    public static boolean isTestItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return false;
        return data.copyTag().getBooleanOr(TEST_ITEM_KEY, false);
    }

    /** Tags an item stack with the test-item leak marker, preserving other data. */
    public static void stampTestItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data != null ? data.copyTag() : new CompoundTag();
        tag.putBoolean(TEST_ITEM_KEY, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** True for one of this manager's spawned test dummies. */
    public static boolean isTestDummy(Entity entity) {
        if (entity == null) return false;
        return DUMMY_REGISTRY.contains(entity.getUUID())
                || entity.entityTags().contains(TEST_DUMMY_TAG);
    }

    /** Utility id ({@code selector}, {@code leave}) stored on hotbar tools. */
    public static String testUtilityId(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        if (data == null) return "";
        return data.copyTag().getStringOr(TEST_UTILITY_KEY, "");
    }

    /** True for the test-range selector/leave utility items. */
    public static boolean isTestUtilityItem(ItemStack stack) {
        return isTestItem(stack) && !testUtilityId(stack).isEmpty();
    }

    // ------------------------------------------------------------------
    // Lifecycle / persistence
    // ------------------------------------------------------------------

    public void onServerStarted(MinecraftServer server) {
        if (server == null) return;
        for (Session stale : new ArrayList<>(sessions.values())) {
            ServerLevel level = resolveLevel(server, stale.dimensionId);
            if (level != null) {
                cleanupIsland(level, stale.centerX, stale.baseY, stale.centerZ, stale);
            }
        }
        sessions.clear();
        DUMMY_REGISTRY.clear();
        loaded = false;
        load(server);
        for (SavedPlayer saved : new ArrayList<>(pending.values())) {
            cleanupIslandForSnapshot(server, saved);
        }
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            if (player != null && (pending.containsKey(player.getUUID()) || hasLeakedTestItem(player))) {
                onPlayerJoin(server, player);
            }
        }
    }

    public void onServerStopping(MinecraftServer server) {
        if (server == null) return;
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player != null) {
                leave(server, player);
            } else {
                Session session = sessions.remove(id);
                if (session != null) {
                    ServerLevel level = resolveLevel(server, session.dimensionId);
                    if (level != null) {
                        cleanupIsland(level, session.centerX, session.baseY, session.centerZ, session);
                    }
                }
            }
        }
        for (Session session : new ArrayList<>(sessions.values())) {
            ServerLevel level = resolveLevel(server, session.dimensionId);
            if (level != null) {
                cleanupIsland(level, session.centerX, session.baseY, session.centerZ, session);
            }
        }
        sessions.clear();
        DUMMY_REGISTRY.clear();
        saveSnapshots(server);
    }

    public void onPlayerJoin(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        ensureLoaded(server);
        UUID id = player.getUUID();
        SavedPlayer saved = pending.get(id);
        if (saved == null) {
            if (hasLeakedTestItem(player)) {
                ProgressionGuard.beginInventorySwap(id);
                try {
                    stripTestItems(player);
                } finally {
                    ProgressionGuard.endInventorySwap(id);
                }
                clearTestRelicState(player);
            }
            return;
        }
        Session stale = sessions.remove(id);
        if (stale != null) {
            ServerLevel staleLevel = resolveLevel(server, stale.dimensionId);
            if (staleLevel != null) {
                cleanupIsland(staleLevel, stale.centerX, stale.baseY, stale.centerZ, stale);
            }
        }
        try {
            restorePlayerState(server, player, saved, true);
            cleanupIslandForSnapshot(server, saved);
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Your pre-test inventory and location were restored from the crash-safe vault.")
                    .withStyle(ChatFormatting.AQUA));
        } catch (Exception e) {
            LOGGER.error("[Test Range] Failed to restore snapshot for {}",
                    player.getName().getString(), e);
        }
    }

    public void onPlayerDisconnect(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        if (sessions.containsKey(player.getUUID()) || pending.containsKey(player.getUUID())) {
            leave(server, player);
        }
    }

    public void load(MinecraftServer server) {
        pending.clear();
        loaded = true;
        if (server == null) return;
        Path file = snapshotPath(server);
        if (!Files.exists(file)) return;
        try {
            SavedPlayer[] saved = GSON.fromJson(Files.readString(file), SavedPlayer[].class);
            if (saved != null) {
                for (SavedPlayer entry : saved) {
                    if (entry == null || entry.uuid == null) continue;
                    try {
                        UUID id = UUID.fromString(entry.uuid);
                        if (entry.items == null) entry.items = new ArrayList<>();
                        if (entry.effects == null) entry.effects = new ArrayList<>();
                        pending.put(id, entry);
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            if (!pending.isEmpty()) {
                LOGGER.warn("[Test Range] Recovered {} pending test-range snapshot(s)", pending.size());
            }
        } catch (Exception e) {
            LOGGER.error("[Test Range] Failed to load test-range snapshots", e);
            backupCorrupt(file);
        }
    }

    public boolean saveSnapshots(MinecraftServer server) {
        if (server == null) return false;
        Path file = snapshotPath(server);
        if (pending.isEmpty()) {
            JsonSaveQueue.cancel(file);
            deleteQuietly(file);
            return true;
        }
        return JsonSaveQueue.writeNowChecked(file,
                GSON.toJson(new ArrayList<>(pending.values())));
    }

    private void ensureLoaded(MinecraftServer server) {
        if (!loaded && server != null) load(server);
    }

    private static Path snapshotPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(SNAPSHOT_FILE);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("[Test Range] Failed to delete {}", path, e);
        }
    }

    private static void backupCorrupt(Path path) {
        try {
            if (!Files.exists(path)) return;
            Path backup = path.resolveSibling(path.getFileName() + ".bak");
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.warn("[Test Range] Backed up unreadable file to {}", backup);
        } catch (IOException e) {
            LOGGER.warn("[Test Range] Failed to back up unreadable file {}", path, e);
        }
    }

    // ------------------------------------------------------------------
    // Enter / leave / tick
    // ------------------------------------------------------------------

    public boolean enter(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        ensureLoaded(server);
        UUID id = player.getUUID();
        if (sessions.containsKey(id)) {
            player.sendSystemMessage(Component.literal("[Test Range] You are already in the test range.")
                    .withStyle(ChatFormatting.YELLOW));
            return false;
        }
        String denial = SessionLock.canEnterExclusiveSession(player, false, "test range");
        if (denial != null) {
            player.sendSystemMessage(Component.literal(denial).withStyle(ChatFormatting.RED));
            return false;
        }
        if (pending.containsKey(id)) {
            SavedPlayer old = pending.get(id);
            try {
                restorePlayerState(server, player, old, true);
                cleanupIslandForSnapshot(server, old);
            } catch (Exception e) {
                LOGGER.error("[Test Range] Could not recover prior snapshot before re-entry", e);
                return false;
            }
        }
        Destination destination = resolveDestination(server);
        if (destination == null) return false;
        int slot = allocateSlot();
        int[] origin = slotOrigin(slot, destination.baseY());
        int centerX = origin[0];
        int baseY = origin[1];
        int centerZ = origin[2];

        // Dismount / stop elytra before snapshotting so the saved position is
        // the player's own standing location and nothing carries over.
        player.stopRiding();
        if (player.isFallFlying()) player.stopFallFlying();
        // Close any open container/menu (including the 2x2 inventory crafting
        // grid) so grid/cursor items return to the inventory BEFORE capture.
        player.closeContainer();

        SavedPlayer saved;
        try {
            saved = capture(server, player, slot, destination);
        } catch (Exception e) {
            LOGGER.error("[Test Range] Failed to snapshot {}",
                    player.getName().getString(), e);
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Could not snapshot your inventory; try again.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        pending.put(id, saved);
        if (!saveSnapshots(server)) {
            pending.remove(id);
            LOGGER.error("[Test Range] Aborting entry for {}: snapshot write failed",
                    player.getName().getString());
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Could not save your snapshot; inventory left untouched.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }

        Session session = new Session(id, slot, centerX, baseY, centerZ,
                destination.level().dimension().identifier().toString());
        if (saved.savedCooldowns != null) {
            session.savedCooldowns.putAll(saved.savedCooldowns);
        }
        sessions.put(id, session);
        // Freeze survival cooldowns (already captured in the snapshot) so test
        // abilities start ready and can never leak cooldown changes back.
        restoreCooldowns(id, Map.of());
        initDummyStates(session);
        try {
            buildIsland(destination.level(), centerX, baseY, centerZ);
            spawnAllDummies(server, destination.level(), session);
            ProgressionGuard.beginInventorySwap(id);
            try {
                clearLiveState(player);
                giveStarterKit(player, session);
                player.inventoryMenu.sendAllDataToRemote();
                if (player.containerMenu != null) player.containerMenu.sendAllDataToRemote();
            } finally {
                ProgressionGuard.endInventorySwap(id);
            }
            if (RelicboundMod.RELICS != null) {
                RelicboundMod.RELICS.clearTradeoffModifiers(player);
            }
            player.setGameMode(GameType.SURVIVAL);
            player.setHealth(player.getMaxHealth());
            player.getFoodData().setFoodLevel(20);
            player.getFoodData().setSaturation(5.0f);
            player.removeAllEffects();
            player.clearFire();
            player.setRemainingFireTicks(0);
            teleportToSpawn(player, destination.level(), session);
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Entered your isolated test island. Use the Relic Selector (slot 8) "
                                    + "or Leave Test Range (slot 9) in your hotbar.")
                    .withStyle(ChatFormatting.AQUA));
            return true;
        } catch (Exception e) {
            LOGGER.error("[Test Range] Failed to enter range for {}",
                    player.getName().getString(), e);
            sessions.remove(id);
            try {
                restorePlayerState(server, player, saved, true);
            } catch (Exception ignored) {
            }
            cleanupIsland(destination.level(), centerX, baseY, centerZ, session);
            try {
                saveSnapshots(server);
            } catch (Exception ignored) {
            }
            return false;
        }
    }

    public boolean leave(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        ensureLoaded(server);
        UUID id = player.getUUID();
        Session session = sessions.remove(id);
        SavedPlayer saved = pending.get(id);
        if (saved == null) {
            if (session != null) {
                restoreCooldowns(id, new LinkedHashMap<>(session.savedCooldowns));
                clearTestRelicState(player);
                ServerLevel level = resolveLevel(server, session.dimensionId);
                if (level != null) {
                    cleanupIsland(level, session.centerX, session.baseY, session.centerZ, session);
                }
            }
            return false;
        }
        boolean restored = false;
        try {
            restorePlayerState(server, player, saved, true);
            restored = true;
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Left test range — inventory and location restored.")
                    .withStyle(ChatFormatting.GREEN));
        } catch (Exception e) {
            LOGGER.error("[Test Range] Failed to leave test range for {}",
                    player.getName().getString(), e);
        } finally {
            if (!restored) {
                clearTestRelicState(player);
                restoreSavedCooldowns(player, saved);
            }
            if (session != null) {
                ServerLevel level = resolveLevel(server, session.dimensionId);
                if (level != null) {
                    cleanupIsland(level, session.centerX, session.baseY, session.centerZ, session);
                }
            } else {
                cleanupIslandForSnapshot(server, saved);
            }
            saveSnapshots(server);
        }
        return restored;
    }

    public void tick(MinecraftServer server) {
        if (server == null || sessions.isEmpty()) return;
        long nowTick = server.getTickCount();
        for (UUID id : new ArrayList<>(sessions.keySet())) {
            Session session = sessions.get(id);
            if (session == null) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) {
                ServerLevel level = resolveLevel(server, session.dimensionId);
                if (level != null) {
                    cleanupIsland(level, session.centerX, session.baseY, session.centerZ, session);
                }
                sessions.remove(id);
                continue;
            }
            ServerLevel level = resolveLevel(server, session.dimensionId);
            if (level == null) level = server.overworld();
            if (player.level() != level) {
                teleportToSpawn(player, level, session);
            } else {
                double spawnX = session.centerX + 0.5;
                double spawnZ = session.centerZ + 0.5;
                if (player.getY() < session.baseY - 12.0) {
                    teleportToSpawn(player, level, session);
                    player.sendSystemMessage(Component.literal(
                                    "[Test Range] Void rescue — returned to your island.")
                            .withStyle(ChatFormatting.YELLOW), true);
                } else if (Math.abs(player.getX() - spawnX) > 80.0
                        || Math.abs(player.getZ() - spawnZ) > 80.0) {
                    teleportToSpawn(player, level, session);
                }
            }
            if (player.gameMode() != GameType.SURVIVAL) {
                player.setGameMode(GameType.SURVIVAL);
            }
            if (nowTick % 10L == 0L) {
                ensureArrows(player);
            }
            tickDummies(server, level, session, nowTick);
        }
    }

    private void ensureArrows(ServerPlayer player) {
        int arrows = 0;
        Inventory inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (!stack.isEmpty() && stack.is(Items.ARROW)) {
                arrows += stack.getCount();
            }
        }
        if (arrows < LOW_ARROW_THRESHOLD) {
            ensureMaterial(player, Items.ARROW, 1, 64);
        }
    }

    // ------------------------------------------------------------------
    // Arena rendering
    // ------------------------------------------------------------------

    private void buildIsland(ServerLevel level, int centerX, int baseY, int centerZ) {
        preloadChunks(level, centerX, centerZ);
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = baseY + CLEAR_RADIUS + 4; y >= baseY - 1; y--) {
            for (int x = centerX - CLEAR_RADIUS; x <= centerX + CLEAR_RADIUS; x++) {
                for (int z = centerZ - CLEAR_RADIUS; z <= centerZ + CLEAR_RADIUS; z++) {
                    level.setBlock(new BlockPos(x, y, z), air, SET_FLAGS);
                }
            }
        }

        BlockState blackstone = Blocks.POLISHED_BLACKSTONE_BRICKS.defaultBlockState();
        BlockState tiles = Blocks.DEEPSLATE_TILES.defaultBlockState();
        BlockState gold = Blocks.GOLD_BLOCK.defaultBlockState();
        BlockState cyanWool = Blocks.WOOL.cyan().defaultBlockState();
        BlockState cyanConcrete = Blocks.CONCRETE.cyan().defaultBlockState();
        BlockState lantern = Blocks.SEA_LANTERN.defaultBlockState();
        BlockState quartz = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState polishedDeepslate = Blocks.POLISHED_DEEPSLATE.defaultBlockState();
        BlockState stoneBricks = Blocks.STONE_BRICKS.defaultBlockState();
        BlockState obsidian = Blocks.OBSIDIAN.defaultBlockState();

        for (int dx = -ISLAND_RADIUS; dx <= ISLAND_RADIUS; dx++) {
            for (int dz = -ISLAND_RADIUS; dz <= ISLAND_RADIUS; dz++) {
                int ax = Math.abs(dx);
                int az = Math.abs(dz);
                BlockState floor;
                if (isLampSpot(dx, dz)) {
                    floor = lantern;
                } else if (ax == ISLAND_RADIUS || az == ISLAND_RADIUS) {
                    floor = gold;
                } else if (dz >= 5 && dz <= 11 && ax <= 3) {
                    floor = quartz; // south 7x7 quartz build pad (centered at z+8)
                } else if (dz == -7 && ax <= 3) {
                    floor = cyanWool; // dummy lane inlay
                } else if (dx == 0 && dz == 0) {
                    floor = gold; // spawn pedestal center
                } else if (ax <= 1 && az <= 1) {
                    floor = (ax == 1 && az == 1) ? cyanConcrete : lantern;
                } else if (ax == 11 || az == 11) {
                    floor = tiles;
                } else if ((ax == 6 && az <= 4) || (az == 6 && ax <= 4)) {
                    floor = cyanConcrete;
                } else if (((dx + dz) & 1) == 0) {
                    floor = blackstone;
                } else {
                    floor = tiles;
                }
                level.setBlock(new BlockPos(centerX + dx, baseY, centerZ + dz), floor, SET_FLAGS);
            }
        }

        // East wallbang lane: 2-block-thick 3-tall wall + one obsidian pillar.
        for (int y = baseY + 1; y <= baseY + 3; y++) {
            for (int z = centerZ - 1; z <= centerZ + 1; z++) {
                boolean even = ((y + z) & 1) == 0;
                level.setBlock(new BlockPos(centerX + 8, y, z),
                        even ? polishedDeepslate : stoneBricks, SET_FLAGS);
                level.setBlock(new BlockPos(centerX + 9, y, z),
                        even ? stoneBricks : polishedDeepslate, SET_FLAGS);
            }
            level.setBlock(new BlockPos(centerX + 7, y, centerZ + 2), obsidian, SET_FLAGS);
        }

        // West mobility station: 3.5-block-clearance overhead arch.
        BlockState topSlab = Blocks.POLISHED_DEEPSLATE_SLAB.defaultBlockState()
                .setValue(SlabBlock.TYPE, SlabType.TOP);
        for (int dz = -3; dz <= 3; dz++) {
            BlockPos pos = new BlockPos(centerX - 8, baseY + 4, centerZ + dz);
            if (Math.abs(dz) == 3) {
                for (int y = baseY + 1; y <= baseY + 4; y++) {
                    level.setBlock(new BlockPos(centerX - 8, y, centerZ + dz),
                            polishedDeepslate, SET_FLAGS);
                }
            } else {
                level.setBlock(pos, topSlab, SET_FLAGS);
            }
        }

        // Elevated +5y platform/pillar ~10 blocks west.
        int platformY = baseY + 5;
        for (int dx = -11; dx <= -9; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                BlockState platform;
                if (dx == -10 && dz == 0) {
                    platform = lantern;
                } else if ((dx == -11 || dx == -9) && Math.abs(dz) == 1) {
                    platform = cyanConcrete;
                } else {
                    platform = quartz;
                }
                level.setBlock(new BlockPos(centerX + dx, platformY, centerZ + dz),
                        platform, SET_FLAGS);
            }
        }
        for (int y = baseY + 1; y < platformY; y++) {
            level.setBlock(new BlockPos(centerX - 10, y, centerZ),
                    polishedDeepslate, SET_FLAGS);
        }
    }

    private static boolean isLampSpot(int dx, int dz) {
        int ax = Math.abs(dx);
        int az = Math.abs(dz);
        if (ax == 12 && az == 12) return true;
        if ((ax == 12 && az == 0) || (az == 12 && ax == 0)) return true;
        if (ax == 6 && az == 6) return true;
        return ax == 11 && az == 7 || ax == 7 && az == 11;
    }

    private static void preloadChunks(ServerLevel level, int centerX, int centerZ) {
        if (level == null) return;
        int minCX = (centerX - CLEAR_RADIUS) >> 4;
        int maxCX = (centerX + CLEAR_RADIUS) >> 4;
        int minCZ = (centerZ - CLEAR_RADIUS) >> 4;
        int maxCZ = (centerZ + CLEAR_RADIUS) >> 4;
        for (int cx = minCX; cx <= maxCX; cx++) {
            for (int cz = minCZ; cz <= maxCZ; cz++) {
                level.getChunk(cx, cz);
            }
        }
    }

    private void cleanupIsland(ServerLevel level, int centerX, int baseY, int centerZ,
                               Session session) {
        if (level == null) return;
        preloadChunks(level, centerX, centerZ);
        AABB box = new AABB(
                centerX - CLEAR_RADIUS - 1.0, baseY - 2.0, centerZ - CLEAR_RADIUS - 1.0,
                centerX + CLEAR_RADIUS + 2.0, baseY + CLEAR_RADIUS + 6.0,
                centerZ + CLEAR_RADIUS + 2.0);
        for (Entity entity : level.getEntities((Entity) null, box,
                e -> !(e instanceof ServerPlayer))) {
            DUMMY_REGISTRY.remove(entity.getUUID());
            entity.discard();
        }
        if (session != null) {
            for (DummyState state : session.dummies) {
                if (state.entityId != null) DUMMY_REGISTRY.remove(state.entityId);
                state.entityId = null;
                state.entity = null;
                state.samples.clear();
            }
        }
        BlockState air = Blocks.AIR.defaultBlockState();
        for (int y = baseY + CLEAR_RADIUS + 4; y >= baseY - 1; y--) {
            for (int x = centerX - CLEAR_RADIUS; x <= centerX + CLEAR_RADIUS; x++) {
                for (int z = centerZ - CLEAR_RADIUS; z <= centerZ + CLEAR_RADIUS; z++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    if (!level.getBlockState(pos).isAir()) {
                        level.setBlock(pos, air, SET_FLAGS);
                    }
                }
            }
        }
    }

    private void cleanupIslandForSnapshot(MinecraftServer server, SavedPlayer saved) {
        if (server == null || saved == null || saved.slot < 0) return;
        ServerLevel level = resolveLevel(server, saved.arenaDimension);
        if (level == null) return;
        int baseY = saved.arenaBaseY > 0
                ? saved.arenaBaseY
                : resolveDestination(server).baseY();
        int[] origin = slotOrigin(saved.slot, baseY);
        cleanupIsland(level, origin[0], origin[1], origin[2], null);
    }

    // ------------------------------------------------------------------
    // Dummies
    // ------------------------------------------------------------------

    private void initDummyStates(Session session) {
        session.dummies.clear();
        double spawnY = session.baseY + 1.0;
        session.dummies.add(new DummyState(new DummySpec(
                "Unarmored", "Unarmored",
                session.centerX - 3.5, spawnY, session.centerZ - 7.5, false)));
        session.dummies.add(new DummyState(new DummySpec(
                "Prot IV Netherite", "Prot IV",
                session.centerX + 3.5, spawnY, session.centerZ - 7.5, true)));
        session.dummies.add(new DummyState(new DummySpec(
                "Wallbang", "Wallbang",
                session.centerX + 11.0, spawnY, session.centerZ + 0.5, false)));
    }

    private void spawnAllDummies(MinecraftServer server, ServerLevel level, Session session) {
        for (DummyState state : session.dummies) {
            spawnDummy(server, level, state);
        }
    }

    private void spawnDummy(MinecraftServer server, ServerLevel level, DummyState state) {
        if (level == null || state == null) return;
        LivingEntity living = null;
        try {
            Entity created = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
            if (created instanceof Mob mob) {
                living = mob;
            }
        } catch (Throwable ignored) {
        }
        if (living == null) {
            try {
                living = new Husk(EntityTypes.HUSK, level);
            } catch (Throwable t) {
                LOGGER.warn("[Test Range] Could not create dummy {}: {}",
                        state.spec.name, t.getMessage());
                return;
            }
        }
        if (!(living instanceof Mob mob)) return;

        DummySpec spec = state.spec;
        mob.setPos(spec.x, spec.y, spec.z);
        mob.setYRot(0.0f);
        mob.setXRot(0.0f);
        mob.setYHeadRot(0.0f);
        mob.setYBodyRot(0.0f);
        mob.setNoAi(true);
        mob.setSilent(true);
        mob.setPersistenceRequired();
        mob.setCanPickUpLoot(false);
        mob.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        mob.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
        mob.addTag(TEST_DUMMY_TAG);
        mob.setCustomName(Component.literal("Dummy [" + spec.name + "]"));
        mob.setCustomNameVisible(true);
        mob.setAbsorptionAmount(0.0f);

        AttributeInstance maxHealth = mob.getAttribute(Attributes.MAX_HEALTH);
        if (maxHealth != null) {
            maxHealth.setBaseValue(DUMMY_MAX_HEALTH);
        }
        if (spec.armored) {
            mob.setItemSlot(EquipmentSlot.HEAD, enchantedArmor(server, Items.NETHERITE_HELMET));
            mob.setItemSlot(EquipmentSlot.CHEST, enchantedArmor(server, Items.NETHERITE_CHESTPLATE));
            mob.setItemSlot(EquipmentSlot.LEGS, enchantedArmor(server, Items.NETHERITE_LEGGINGS));
            mob.setItemSlot(EquipmentSlot.FEET, enchantedArmor(server, Items.NETHERITE_BOOTS));
        }
        EquipmentSlot[] dropSlots = {
                EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.HEAD,
                EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET
        };
        for (EquipmentSlot slot : dropSlots) {
            mob.setDropChance(slot, 0.0f);
        }
        mob.setHealth((float) DUMMY_MAX_HEALTH);
        state.samples.clear();
        state.lastDamageTick = Long.MIN_VALUE;
        state.lastFeedbackMs = 0L;
        if (!level.addFreshEntity(mob)) {
            mob.discard();
            state.entityId = null;
            state.entity = null;
            return;
        }
        state.entityId = mob.getUUID();
        state.entity = mob;
        state.lastHealth = mob.getHealth();
        DUMMY_REGISTRY.add(mob.getUUID());
    }

    private static ItemStack enchantedArmor(MinecraftServer server, Item item) {
        ItemStack stack = new ItemStack(item);
        if (server == null) return stack;
        try {
            Holder<Enchantment> protection = server.registryAccess()
                    .lookupOrThrow(Registries.ENCHANTMENT)
                    .getOrThrow(Enchantments.PROTECTION);
            ItemEnchantments.Mutable mutable =
                    new ItemEnchantments.Mutable(ItemEnchantments.EMPTY);
            mutable.set(protection, 4);
            stack.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
        } catch (Throwable t) {
            LOGGER.warn("[Test Range] Could not enchant dummy armor: {}", t.getMessage());
        }
        return stack;
    }

    private void tickDummies(MinecraftServer server, ServerLevel level, Session session,
                             long nowTick) {
        for (DummyState state : session.dummies) {
            Entity entity = state.entity;
            if (entity == null && state.entityId != null) entity = level.getEntity(state.entityId);
            if (!(entity instanceof LivingEntity living)
                    || !living.isAlive() || living.isDeadOrDying() || living.isRemoved()) {
                if (entity != null) {
                    DUMMY_REGISTRY.remove(entity.getUUID());
                    entity.discard();
                }
                if (state.entityId != null) DUMMY_REGISTRY.remove(state.entityId);
                cleanupDummyDrops(level, state.spec);
                state.entityId = null;
                state.entity = null;
                state.samples.clear();
                state.lastDamageTick = Long.MIN_VALUE;
                state.lastFeedbackMs = 0L;
                spawnDummy(server, level, state);
                continue;
            }
            if (living.getHealth() < living.getMaxHealth()
                    && (state.lastDamageTick == Long.MIN_VALUE
                    || nowTick - state.lastDamageTick >= DUMMY_HEAL_TICKS)) {
                living.setHealth(living.getMaxHealth());
                living.removeAllEffects();
                living.clearFire();
                living.setRemainingFireTicks(0);
                living.invulnerableTime = 0;
                state.lastHealth = living.getHealth();
            }
        }
    }

    private static void cleanupDummyDrops(ServerLevel level, DummySpec spec) {
        if (level == null || spec == null) return;
        AABB box = new AABB(
                spec.x - DUMMY_CLEAN_RADIUS, spec.y - 2.0, spec.z - DUMMY_CLEAN_RADIUS,
                spec.x + DUMMY_CLEAN_RADIUS, spec.y + 4.0, spec.z + DUMMY_CLEAN_RADIUS);
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class, box)) {
            item.discard();
        }
        for (ExperienceOrb orb : level.getEntitiesOfClass(ExperienceOrb.class, box)) {
            orb.discard();
        }
    }

    public boolean resetDummies(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        Session session = sessions.get(player.getUUID());
        if (session == null) return false;
        ServerLevel level = resolveLevel(server, session.dimensionId);
        if (level == null) level = server.overworld();
        for (DummyState state : session.dummies) {
            Entity entity = state.entity;
            if (entity == null && state.entityId != null) entity = level.getEntity(state.entityId);
            if (entity != null) {
                DUMMY_REGISTRY.remove(entity.getUUID());
                entity.discard();
            }
            if (state.entityId != null) DUMMY_REGISTRY.remove(state.entityId);
            state.entityId = null;
            state.entity = null;
            cleanupDummyDrops(level, state.spec);
            state.samples.clear();
            state.lastDamageTick = Long.MIN_VALUE;
            state.lastFeedbackMs = 0L;
            spawnDummy(server, level, state);
        }
        player.sendSystemMessage(Component.literal("[Test Range] All 3 dummies reset to 200 HP.")
                .withStyle(ChatFormatting.GREEN), true);
        return true;
    }

    public void onDummyDamaged(ServerPlayer attacker, LivingEntity dummy, float amount) {
        if (dummy == null || amount <= 0.0f) return;
        long nowMs = System.currentTimeMillis();
        DummyState state = null;
        for (Session session : sessions.values()) {
            for (DummyState candidate : session.dummies) {
                if (dummy.getUUID().equals(candidate.entityId)) {
                    state = candidate;
                    break;
                }
            }
            if (state != null) break;
        }
        if (state == null) return;
        long tick = 0L;
        MinecraftServer server = dummy.level().getServer();
        if (server != null) tick = server.getTickCount();
        state.lastDamageTick = tick;
        state.lastHealth = dummy.getHealth();
        state.samples.addLast(new HitSample(nowMs, amount));
        long cutoff = nowMs - 10_000L;
        while (!state.samples.isEmpty()
                && state.samples.peekFirst().timestampMs < cutoff) {
            state.samples.removeFirst();
        }
        if (state.samples.size() > 256) {
            state.samples.removeFirst();
        }
        if (attacker == null) return;
        if (nowMs - state.lastFeedbackMs < FEEDBACK_THROTTLE_MS) return;
        state.lastFeedbackMs = nowMs;
        double dps = rollingDps(new ArrayList<>(state.samples), nowMs, DPS_WINDOW_MS);
        float maxHealth = dummy.getMaxHealth();
        String message = String.format(Locale.ROOT,
                "Dummy [%s] • Hit: %.1f • 5s DPS: %.1f/s • HP: %d/%d",
                state.spec.label, amount, dps,
                Math.round(Math.max(0.0f, dummy.getHealth())),
                Math.round(maxHealth));
        attacker.sendSystemMessage(Component.literal(message)
                .withStyle(ChatFormatting.AQUA), true);
    }

    // ------------------------------------------------------------------
    // Protection hooks / item usage
    // ------------------------------------------------------------------

    public boolean isInTestRange(UUID id) {
        return id != null && sessions.containsKey(id);
    }

    public boolean isInTestRange(ServerPlayer player) {
        return player != null && sessions.containsKey(player.getUUID());
    }

    /** Live dummies belonging to this player's current test-range session. */
    public List<Entity> activeTestDummies(ServerPlayer player) {
        if (player == null) return List.of();
        Session session = sessions.get(player.getUUID());
        if (session == null) return List.of();
        ServerLevel level = resolveLevel(player.level().getServer(), session.dimensionId);
        if (level == null) level = player.level() instanceof ServerLevel sl ? sl : null;
        if (level == null) return List.of();
        List<Entity> out = new ArrayList<>();
        for (DummyState state : session.dummies) {
            Entity entity = state.entity;
            if (entity == null && state.entityId != null) entity = level.getEntity(state.entityId);
            if (entity != null && !entity.isRemoved()) out.add(entity);
        }
        return out;
    }

    public boolean isAllowedBlockEdit(ServerPlayer player, BlockPos pos) {
        if (player == null || pos == null) return false;
        Session session = sessions.get(player.getUUID());
        if (session == null) return true;
        if (!(player.level() instanceof ServerLevel level)) return false;
        if (!level.dimension().identifier().toString().equals(session.dimensionId)) {
            return false;
        }
        return isInsideBuildBounds(pos, session.centerX, session.baseY, session.centerZ);
    }

    public boolean isProtectedExplosionPos(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        String dimId = level.dimension().identifier().toString();
        for (Session session : sessions.values()) {
            if (session == null || !dimId.equals(session.dimensionId)) continue;
            if (isInsideExplosionProtection(pos, session.centerX, session.baseY,
                    session.centerZ)) {
                return true;
            }
        }
        for (SavedPlayer saved : pending.values()) {
            if (saved == null || saved.slot < 0 || saved.arenaBaseY <= 0) continue;
            if (saved.arenaDimension == null || !dimId.equals(saved.arenaDimension)) continue;
            int[] origin = slotOrigin(saved.slot, saved.arenaBaseY);
            if (isInsideExplosionProtection(pos, origin[0], origin[1], origin[2])) {
                return true;
            }
        }
        return false;
    }

    private static boolean isInsideExplosionProtection(BlockPos pos, int centerX, int baseY,
                                                       int centerZ) {
        if (pos == null) return false;
        int dx = Math.abs(pos.getX() - centerX);
        int dz = Math.abs(pos.getZ() - centerZ);
        int y = pos.getY();
        return dx <= EXPLOSION_PROTECT_RADIUS
                && dz <= EXPLOSION_PROTECT_RADIUS
                && y >= baseY - EXPLOSION_PROTECT_BELOW
                && y <= baseY + EXPLOSION_PROTECT_ABOVE;
    }

    public boolean shouldCancelLethalDamage(ServerPlayer player, float amount) {
        if (player == null) return false;
        Session session = sessions.get(player.getUUID());
        if (session == null) return false;
        if (!(amount > 0.0f) || amount < player.getHealth()) return false;
        GrimExemption.grant(player);
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.resetFallDistance();
        player.setDeltaMovement(Vec3.ZERO);
        player.setHealth(Math.max(1.0f, Math.min(20.0f, player.getMaxHealth())));
        MinecraftServer server = player.level().getServer();
        ServerLevel level = resolveLevel(server, session.dimensionId);
        if (level == null && player.level() instanceof ServerLevel sl) level = sl;
        if (level != null && (player.level() != level
                || player.getY() < session.baseY - 12.0)) {
            teleportToSpawn(player, level, session);
        }
        player.sendSystemMessage(Component.literal(
                        "[Test Range] Lethal damage cancelled — restored to 20 HP.")
                .withStyle(ChatFormatting.YELLOW), true);
        return true;
    }

    public InteractionResult handleUseItem(ServerPlayer player, ItemStack stack) {
        if (player == null || stack == null || stack.isEmpty()) return InteractionResult.PASS;
        if (!isInTestRange(player) || !isTestItem(stack)) return InteractionResult.PASS;
        String utility = testUtilityId(stack);
        if ("selector".equals(utility)) {
            openSelectorGui(player);
            return InteractionResult.SUCCESS;
        }
        if ("leave".equals(utility)) {
            MinecraftServer server = player.level().getServer();
            if (server != null) leave(server, player);
            return InteractionResult.SUCCESS;
        }
        return InteractionResult.PASS;
    }

    public void stripTestItems(ServerPlayer player) {
        if (player == null) return;
        int[] visited = {0};
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack == null || stack.isEmpty()) continue;
            if (isTestItem(stack)) {
                inventory.setItem(i, ItemStack.EMPTY);
            } else if (stripNestedTestItems(stack, 0, visited)) {
                inventory.setItem(i, stack);
            }
        }
        var ender = player.getEnderChestInventory();
        for (int i = 0; i < ender.getContainerSize(); i++) {
            ItemStack stack = ender.getItem(i);
            if (stack == null || stack.isEmpty()) continue;
            if (isTestItem(stack)) {
                ender.setItem(i, ItemStack.EMPTY);
            } else if (stripNestedTestItems(stack, 0, visited)) {
                ender.setItem(i, stack);
            }
        }
        if (player.containerMenu != null) {
            ItemStack carried = player.containerMenu.getCarried();
            if (isTestItem(carried)) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
            } else if (!carried.isEmpty() && stripNestedTestItems(carried, 0, visited)) {
                player.containerMenu.setCarried(carried);
            }
        }
        BackpackSupport.scanWorn(player, stack -> {
            if (isTestItem(stack)) return BackpackSupport.REMOVE;
            return stripNestedTestItems(stack, 0, visited)
                    ? BackpackSupport.CHANGED : BackpackSupport.KEEP;
        });
    }

    private static boolean stripNestedTestItems(ItemStack stack, int depth, int[] visited) {
        if (stack == null || stack.isEmpty() || depth > MAX_SCAN_DEPTH) return false;
        if (visited[0] >= MAX_SCAN_STACKS) return false;
        visited[0]++;
        boolean changed = false;

        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            List<ItemStack> items = new ArrayList<>(container.allItemsCopyStream().toList());
            boolean listChanged = false;
            for (int i = 0; i < items.size(); i++) {
                ItemStack inner = items.get(i);
                if (inner == null || inner.isEmpty()) continue;
                if (isTestItem(inner)) {
                    items.set(i, ItemStack.EMPTY);
                    listChanged = true;
                } else if (stripNestedTestItems(inner, depth + 1, visited)) {
                    listChanged = true;
                }
            }
            if (listChanged) {
                stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
                changed = true;
            }
        }

        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> items = new ArrayList<>(bundle.itemCopyStream().toList());
            boolean listChanged = false;
            ListIterator<ItemStack> it = items.listIterator();
            while (it.hasNext()) {
                ItemStack inner = it.next();
                if (inner == null || inner.isEmpty()) continue;
                if (isTestItem(inner)) {
                    it.remove();
                    listChanged = true;
                } else if (stripNestedTestItems(inner, depth + 1, visited)) {
                    listChanged = true;
                }
            }
            if (listChanged) {
                stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(
                        items.stream()
                                .filter(inner -> inner != null && !inner.isEmpty())
                                .map(ItemStackTemplate::fromNonEmptyStack)
                                .toList()));
                changed = true;
            }
        }

        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            List<ItemStack> items = new ArrayList<>(slot.items());
            boolean listChanged = false;
            for (int i = 0; i < items.size(); i++) {
                ItemStack inner = items.get(i);
                if (inner == null || inner.isEmpty()) continue;
                if (isTestItem(inner)) {
                    items.set(i, ItemStack.EMPTY);
                    listChanged = true;
                } else if (stripNestedTestItems(inner, depth + 1, visited)) {
                    listChanged = true;
                }
            }
            if (listChanged) {
                BackpackSupport.write(stack, slot, items);
                changed = true;
            }
        }
        return changed;
    }

    private static boolean hasLeakedTestItem(ServerPlayer player) {
        if (player == null) return false;
        int[] visited = {0};
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            if (containsTestItem(inventory.getItem(i), 0, visited)) return true;
        }
        var ender = player.getEnderChestInventory();
        for (int i = 0; i < ender.getContainerSize(); i++) {
            if (containsTestItem(ender.getItem(i), 0, visited)) return true;
        }
        if (player.containerMenu != null
                && containsTestItem(player.containerMenu.getCarried(), 0, visited)) {
            return true;
        }
        boolean[] found = {false};
        BackpackSupport.scanWorn(player, stack -> {
            if (containsTestItem(stack, 0, visited)) found[0] = true;
            return BackpackSupport.KEEP;
        });
        return found[0];
    }

    private static boolean containsTestItem(ItemStack stack, int depth, int[] visited) {
        if (stack == null || stack.isEmpty() || depth > MAX_SCAN_DEPTH) return false;
        if (visited[0] >= MAX_SCAN_STACKS) return false;
        visited[0]++;
        if (isTestItem(stack)) return true;
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStack inner : container.nonEmptyItemCopyStream().toList()) {
                if (containsTestItem(inner, depth + 1, visited)) return true;
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStack inner : bundle.itemCopyStream().toList()) {
                if (containsTestItem(inner, depth + 1, visited)) return true;
            }
        }
        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            for (ItemStack inner : slot.items()) {
                if (containsTestItem(inner, depth + 1, visited)) return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Test hotbar / relic selection / enchants
    // ------------------------------------------------------------------

    private void giveStarterKit(ServerPlayer player, Session session) {
        ItemStack starter = createTestRelicStack(RelicType.STORMCALLER_AXE, false);
        applyEnchantsToStack(player, starter, session.enchantsOn);
        player.getInventory().setItem(0, starter);
        player.getInventory().setItem(1, testStack(new ItemStack(Items.ARROW, 64)));
        player.getInventory().setItem(2, testStack(new ItemStack(Items.POLISHED_DEEPSLATE, 64)));
        player.getInventory().setItem(7, createUtilityItem(Items.NETHER_STAR, "selector",
                "Relic Selector",
                "Right-click to choose a test relic."));
        player.getInventory().setItem(8, createUtilityItem(Items.DYE.red(), "leave",
                "Leave Test Range",
                "Right-click to exit and restore your inventory."));
        player.getInventory().setSelectedSlot(0);
    }

    public boolean giveTestRelic(ServerPlayer player, RelicType type, boolean mythic) {
        if (player == null || type == null) return false;
        Session session = sessions.get(player.getUUID());
        if (session == null) return false;
        ProgressionGuard.beginInventorySwap(player.getUUID());
        try {
            if (type.isCombat) {
                clearTestRelics(player, true);
                ItemStack offhand = player.getOffhandItem();
                if (isTestItem(offhand)) {
                    player.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                }
                ItemStack stack = createTestRelicStack(type, mythic);
                applyEnchantsToStack(player, stack, session.enchantsOn);
                player.getInventory().setItem(0, stack);
                player.getInventory().setSelectedSlot(0);
            } else {
                clearTestRelics(player, false);
                ItemStack offhand = player.getOffhandItem();
                if (isTestItem(offhand)) {
                    player.setItemSlot(EquipmentSlot.OFFHAND, ItemStack.EMPTY);
                }
                ItemStack stack = createTestRelicStack(type, mythic);
                applyEnchantsToStack(player, stack, session.enchantsOn);
                if (type == RelicType.ZEPHYR_BOOTS) {
                    player.setItemSlot(EquipmentSlot.FEET, stack);
                    player.getInventory().setItem(3, ItemStack.EMPTY);
                } else if (type == RelicType.ARCHITECT_SCEPTER) {
                    player.getInventory().setItem(3, stack);
                    ItemStack blocks = new ItemStack(Items.POLISHED_DEEPSLATE, 64);
                    stampTestItem(blocks);
                    player.setItemSlot(EquipmentSlot.OFFHAND, blocks);
                    player.getInventory().setSelectedSlot(3);
                } else {
                    player.getInventory().setItem(3, stack);
                    player.getInventory().setSelectedSlot(3);
                }
            }
            player.inventoryMenu.sendAllDataToRemote();
            if (player.containerMenu != null) player.containerMenu.sendAllDataToRemote();
            return true;
        } finally {
            ProgressionGuard.endInventorySwap(player.getUUID());
        }
    }

    private static void clearTestRelics(ServerPlayer player, boolean combatRole) {
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (stack.isEmpty() || !isTestItem(stack)) continue;
            RelicType type = relicTypeOf(stack);
            if (type == null) continue;
            boolean utility = type.isUtility || type == RelicType.ARCHITECT_SCEPTER;
            if ((combatRole && type.isCombat) || (!combatRole && utility)) {
                inventory.setItem(i, ItemStack.EMPTY);
            }
        }
        if (!combatRole) {
            ItemStack feet = player.getItemBySlot(EquipmentSlot.FEET);
            if (!feet.isEmpty() && isTestItem(feet)) {
                RelicType type = relicTypeOf(feet);
                if (type != null && (type.isUtility || type == RelicType.ARCHITECT_SCEPTER)) {
                    player.setItemSlot(EquipmentSlot.FEET, ItemStack.EMPTY);
                }
            }
        }
    }

    private static RelicType relicTypeOf(ItemStack stack) {
        return RelicboundMod.RELICS != null
                ? RelicboundMod.RELICS.getRelicType(stack)
                : RelicType.fromStack(stack);
    }

    private static ItemStack createTestRelicStack(RelicType type, boolean mythic) {
        ItemStack stack;
        if (RelicboundMod.RELICS != null) {
            if (mythic && RelicboundMod.RELICS.getMythicItem(type) != null) {
                stack = RelicboundMod.RELICS.createMythicStack(type, UUID.randomUUID().toString());
            } else {
                stack = RelicboundMod.RELICS.createRelicStack(type);
            }
        } else {
            stack = new ItemStack(type.getItem());
        }
        stampTestItem(stack);
        return stack;
    }

    public boolean toggleEnchants(ServerPlayer player) {
        if (player == null) return false;
        Session session = sessions.get(player.getUUID());
        if (session == null) return false;
        session.enchantsOn = !session.enchantsOn;
        boolean on = session.enchantsOn;
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack stack = inventory.getItem(i);
            if (!stack.isEmpty() && isTestItem(stack)) {
                applyEnchantsToStack(player, stack, on);
            }
        }
        player.sendSystemMessage(Component.literal(
                        on ? "[Test Range] Enchants ON — Sharpness V / Power V"
                                : "[Test Range] Enchants OFF")
                .withStyle(on ? ChatFormatting.GREEN : ChatFormatting.YELLOW), true);
        return on;
    }

    private static void applyEnchantsToStack(ServerPlayer player, ItemStack stack, boolean on) {
        if (player == null || stack == null || stack.isEmpty()) return;
        RelicType type = relicTypeOf(stack);
        if (type == null || type == RelicType.ZEPHYR_BOOTS
                || type == RelicType.ARCHITECT_SCEPTER) {
            return;
        }
        ItemEnchantments current = stack.getOrDefault(DataComponents.ENCHANTMENTS,
                ItemEnchantments.EMPTY);
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(current);
        mutable.removeIf(holder -> holder.is(Enchantments.SHARPNESS)
                || holder.is(Enchantments.POWER));
        if (on) {
            boolean bow = type == RelicType.SOULREAPER_BOW
                    || stack.is(RelicboundItems.SOULREAPER_BOW)
                    || stack.is(RelicboundItems.MYTHIC_SOULREAPER_BOW);
            ResourceKey<Enchantment> key = bow ? Enchantments.POWER : Enchantments.SHARPNESS;
            try {
                Holder<Enchantment> holder = player.level().registryAccess()
                        .lookupOrThrow(Registries.ENCHANTMENT)
                        .getOrThrow(key);
                mutable.set(holder, 5);
            } catch (Throwable ignored) {
            }
        }
        stack.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
    }

    public void resetCooldowns(ServerPlayer player) {
        if (player == null) return;
        if (!isInTestRange(player)) return;
        if (RelicboundMod.RELICS != null) {
            for (RelicType type : RelicType.values()) {
                refundCooldown(player, type.ability1CooldownKey);
                refundCooldown(player, type.ability2CooldownKey);
            }
        }
        player.sendSystemMessage(Component.literal("[Test Range] Relic cooldowns cleared.")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private static void refundCooldown(ServerPlayer player, String key) {
        if (RelicboundMod.RELICS != null && key != null && !key.isEmpty()) {
            RelicboundMod.RELICS.refundAbility(player, key, 1.0);
        }
    }

    private void refillSupplies(ServerPlayer player) {
        ensureMaterial(player, Items.ARROW, 1, 64);
        ensureMaterial(player, Items.POLISHED_DEEPSLATE, 2, 64);
        player.sendSystemMessage(Component.literal(
                        "[Test Range] Supplies refilled: 64 arrows, 64 polished deepslate.")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private static void ensureMaterial(ServerPlayer player, Item item, int preferredSlot,
                                       int count) {
        if (player == null || item == null) return;
        Inventory inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            ItemStack existing = inventory.getItem(i);
            if (!existing.isEmpty() && existing.is(item)) {
                existing.setCount(count);
                stampTestItem(existing);
                return;
            }
        }
        ItemStack stack = new ItemStack(item, count);
        stampTestItem(stack);
        if (preferredSlot >= 0 && preferredSlot < inventory.getContainerSize()
                && inventory.getItem(preferredSlot).isEmpty()) {
            inventory.setItem(preferredSlot, stack);
            return;
        }
        if (!inventory.add(stack)) {
            player.drop(stack, false);
        }
    }

    private static ItemStack testStack(ItemStack stack) {
        stampTestItem(stack);
        return stack;
    }

    private static ItemStack createUtilityItem(Item item, String utilityId, String name,
                                               String... loreLines) {
        ItemStack stack = new ItemStack(item);
        stampTestItem(stack);
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data != null ? data.copyTag() : new CompoundTag();
        tag.putString(TEST_UTILITY_KEY, utilityId);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal(name).withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        if (loreLines != null && loreLines.length > 0) {
            List<Component> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (line != null) {
                    lore.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
                }
            }
            if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore));
        }
        return stack;
    }

    // ------------------------------------------------------------------
    // Selector GUI
    // ------------------------------------------------------------------

    public void openSelectorGui(ServerPlayer player) {
        if (player == null) return;
        Session session = sessions.get(player.getUUID());
        if (session == null) {
            player.sendSystemMessage(Component.literal("[Test Range] Enter the test range first.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        SimpleContainer container = new SimpleContainer(SELECTOR_SIZE);
        Map<Integer, Consumer<ServerPlayer>> actions = new LinkedHashMap<>();
        ItemStack filler = icon(Items.STAINED_GLASS_PANE.gray(), " ",
                ChatFormatting.DARK_GRAY);
        for (int i = 0; i < SELECTOR_SIZE; i++) {
            container.setItem(i, filler.copy());
        }

        for (int i = 0; i < BASE_COMBAT_RELICS.size() && i <= 6; i++) {
            RelicType type = BASE_COMBAT_RELICS.get(i);
            ItemStack display = new ItemStack(type.getItem());
            display.set(DataComponents.CUSTOM_NAME,
                    Component.literal(type.displayName)
                            .withStyle(type.color, ChatFormatting.BOLD));
            display.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            List<Component> lore = new ArrayList<>();
            lore.add(Component.literal("Base Combat Relic").withStyle(ChatFormatting.GRAY));
            lore.add(Component.literal("Click to equip in slot 1")
                    .withStyle(ChatFormatting.YELLOW));
            display.set(DataComponents.LORE, new ItemLore(lore));
            container.setItem(i, display);
            actions.put(i, sp -> {
                giveTestRelic(sp, type, false);
                player.sendSystemMessage(Component.literal(
                                "[Test Range] Equipped " + type.displayName + ".")
                        .withStyle(ChatFormatting.AQUA), true);
            });
        }

        for (int i = 0; i < MYTHIC_RELICS.size() && 9 + i <= 12; i++) {
            int guiSlot = 9 + i;
            RelicType type = MYTHIC_RELICS.get(i);
            Item mythicItem = RelicboundMod.RELICS == null
                    ? null : RelicboundMod.RELICS.getMythicItem(type);
            ItemStack display = new ItemStack(mythicItem != null ? mythicItem : type.getItem());
            display.set(DataComponents.CUSTOM_NAME,
                    Component.literal("MYTHIC " + type.displayName)
                            .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
            display.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            List<Component> lore = new ArrayList<>();
            lore.add(Component.literal("Mythic test copy — no ownership claimed")
                    .withStyle(ChatFormatting.GRAY));
            if (!type.mythicPerkLine().isBlank()) {
                lore.add(Component.literal(type.mythicPerkLine())
                        .withStyle(ChatFormatting.LIGHT_PURPLE));
            }
            display.set(DataComponents.LORE, new ItemLore(lore));
            container.setItem(guiSlot, display);
            actions.put(guiSlot, sp -> {
                giveTestRelic(sp, type, true);
                player.sendSystemMessage(Component.literal(
                                "[Test Range] Equipped MYTHIC " + type.displayName + ".")
                        .withStyle(ChatFormatting.LIGHT_PURPLE), true);
            });
        }

        container.setItem(14, enchantToggleIcon(session.enchantsOn));
        actions.put(14, sp -> {
            toggleEnchants(sp);
            Session current = sessions.get(sp.getUUID());
            boolean on = current != null && current.enchantsOn;
            container.setItem(14, enchantToggleIcon(on));
            resyncSelector(sp);
        });

        container.setItem(15, icon(Items.ZOMBIE_HEAD, "Reset Dummies", ChatFormatting.GREEN,
                "Respawns and heals all 3 dummies to 200 HP."));
        actions.put(15, sp -> {
            MinecraftServer server = sp.level().getServer();
            if (server != null) resetDummies(server, sp);
            resyncSelector(sp);
        });

        container.setItem(16, icon(Items.CLOCK, "Reset Cooldowns", ChatFormatting.AQUA,
                "Clears all relic ability cooldowns."));
        actions.put(16, sp -> {
            resetCooldowns(sp);
            resyncSelector(sp);
        });

        container.setItem(18, icon(RelicboundItems.FORGEHEART, "Forgeheart",
                ChatFormatting.YELLOW,
                "Utility relic — fells trees and auto-smelts ores."));
        actions.put(18, sp -> {
            giveTestRelic(sp, RelicType.FORGEHEART, false);
            player.sendSystemMessage(Component.literal("[Test Range] Equipped Forgeheart.")
                    .withStyle(ChatFormatting.YELLOW), true);
        });

        container.setItem(19, icon(RelicboundItems.ZEPHYR_BOOTS, "Zephyr Boots",
                ChatFormatting.GREEN,
                "Utility relic — equipped to boots.",
                "Speed I, no fall damage, Wind Dash / Updraft."));
        actions.put(19, sp -> {
            giveTestRelic(sp, RelicType.ZEPHYR_BOOTS, false);
            player.sendSystemMessage(Component.literal("[Test Range] Equipped Zephyr Boots.")
                    .withStyle(ChatFormatting.GREEN), true);
        });

        container.setItem(20, icon(RelicboundItems.ARCHITECTS_SCEPTER,
                "Architect's Scepter", ChatFormatting.AQUA,
                "Builder tool — gives 64x Polished Deepslate offhand.",
                "Build inside your island; floor is protected."));
        actions.put(20, sp -> {
            giveTestRelic(sp, RelicType.ARCHITECT_SCEPTER, false);
            player.sendSystemMessage(Component.literal(
                            "[Test Range] Equipped Architect's Scepter + 64x Polished Deepslate.")
                    .withStyle(ChatFormatting.AQUA), true);
        });

        container.setItem(22, icon(Items.ARROW, "Refill Supplies", ChatFormatting.GOLD,
                "64x Arrows + 64x Polished Deepslate."));
        actions.put(22, sp -> {
            refillSupplies(sp);
            resyncSelector(sp);
        });

        container.setItem(26, icon(Items.DYE.red(), "Leave Test Range", ChatFormatting.RED,
                "Restores your inventory and location."));
        actions.put(26, sp -> {
            MinecraftServer server = sp.level().getServer();
            if (server != null) leave(server, sp);
        });

        Component title = Component.literal("Relic Test Range — Select Relic")
                .withStyle(ChatFormatting.DARK_AQUA, ChatFormatting.BOLD);
        player.openMenu(new SimpleMenuProvider(
                (containerId, inv, p) -> new TestRangeMenu(containerId, inv, title, container, actions),
                title));
    }

    private static ItemStack enchantToggleIcon(boolean on) {
        return icon(Items.ENCHANTED_BOOK, "Enchants: " + (on ? "ON" : "OFF"),
                on ? ChatFormatting.GREEN : ChatFormatting.GRAY,
                "Sharpness V (melee) / Power V (bow)",
                "Click to toggle on your test relics.");
    }

    private static ItemStack icon(Item item, String name, ChatFormatting color,
                                  String... loreLines) {
        ItemStack stack = new ItemStack(item == null ? Items.STONE : item);
        stack.set(DataComponents.CUSTOM_NAME,
                Component.literal(name == null ? " " : name).withStyle(color));
        if (loreLines != null && loreLines.length > 0) {
            List<Component> lore = new ArrayList<>();
            for (String line : loreLines) {
                if (line != null) {
                    lore.add(Component.literal(line).withStyle(ChatFormatting.GRAY));
                }
            }
            if (!lore.isEmpty()) stack.set(DataComponents.LORE, new ItemLore(lore));
        }
        return stack;
    }

    private static void resyncSelector(ServerPlayer player) {
        if (player != null && player.containerMenu instanceof TestRangeMenu menu) {
            menu.resync();
        }
    }

    private static final class TestRangeMenu extends ChestMenu {
        private final SimpleContainer container;
        private final Map<Integer, Consumer<ServerPlayer>> actions;

        TestRangeMenu(int containerId, Inventory inventory, Component title,
                      SimpleContainer container, Map<Integer, Consumer<ServerPlayer>> actions) {
            super(MenuType.GENERIC_9x3, containerId, inventory, container, 3);
            this.container = container;
            this.actions = actions == null ? Map.of() : actions;
        }

        @Override
        public void clicked(int slotId, int button, ContainerInput input, Player player) {
            if (!(player instanceof ServerPlayer serverPlayer)) {
                super.clicked(slotId, button, input, player);
                return;
            }
            if (slotId < 0) {
                resyncIfOpen(player);
                return;
            }
            if (slotId >= SELECTOR_SIZE) {
                super.clicked(slotId, button, input, player);
                return;
            }
            resyncIfOpen(player);
            if (input == ContainerInput.PICKUP && button == 0) {
                Consumer<ServerPlayer> action = actions.get(slotId);
                if (action != null) action.accept(serverPlayer);
            }
            resyncIfOpen(player);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            resyncIfOpen(player);
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        void resync() {
            sendAllDataToRemote();
        }

        void resyncIfOpen(Player player) {
            if (player instanceof ServerPlayer serverPlayer
                    && serverPlayer.containerMenu == this) {
                sendAllDataToRemote();
            }
        }
    }

    // ------------------------------------------------------------------
    // Vault capture / restore
    // ------------------------------------------------------------------

    private SavedPlayer capture(MinecraftServer server, ServerPlayer player, int slot,
                                Destination destination) {
        BackpackSupport.flushWorn(player);
        SavedPlayer saved = new SavedPlayer();
        saved.uuid = player.getUUID().toString();
        saved.name = player.getName().getString();
        saved.dimension = player.level().dimension().identifier().toString();
        saved.x = player.blockPosition().getX();
        saved.y = player.blockPosition().getY();
        saved.z = player.blockPosition().getZ();
        saved.yRot = player.getYRot();
        saved.xRot = player.getXRot();
        saved.xpLevel = player.experienceLevel;
        saved.xpProgress = player.experienceProgress;
        saved.health = player.getHealth();
        saved.foodLevel = player.getFoodData().getFoodLevel();
        saved.saturation = player.getFoodData().getSaturationLevel();
        saved.selectedSlot = player.getInventory().getSelectedSlot();
        saved.gameType = player.gameMode().getName();
        saved.slot = slot;
        saved.arenaDimension = destination.level().dimension().identifier().toString();
        saved.arenaBaseY = destination.baseY();

        for (var effect : player.getActiveEffects()) {
            String encoded = TournamentVault.encodeEffect(server, effect);
            if (!encoded.isEmpty()) saved.effects.add(encoded);
        }
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            saved.items.add(TournamentVault.encodeItem(server, player.getInventory().getItem(i)));
        }
        saved.carried = TournamentVault.encodeItem(server,
                player.containerMenu == null ? ItemStack.EMPTY : player.containerMenu.getCarried());
        saved.backpack = TournamentVault.encodeItem(server, BackpackSupport.wornBackpack(player));
        saved.savedCooldowns = snapshotCooldowns(player.getUUID());
        return saved;
    }

    private static void clearLiveState(ServerPlayer player) {
        player.getInventory().clearContent();
        if (player.containerMenu != null) {
            player.containerMenu.setCarried(ItemStack.EMPTY);
        }
        player.closeContainer();
        BackpackSupport.clearWorn(player);
        player.removeAllEffects();
        player.clearFire();
        player.setRemainingFireTicks(0);
        GrimExemption.grant(player);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
    }

    private static void resetTransient(ServerPlayer player) {
        GrimExemption.grant(player);
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.resetFallDistance();
        player.setDeltaMovement(Vec3.ZERO);
        player.setTicksFrozen(0);
        if (player.containerMenu != null) {
            player.containerMenu.setCarried(ItemStack.EMPTY);
        }
        player.closeContainer();
    }

    private void restorePlayerState(MinecraftServer server, ServerPlayer player,
                                    SavedPlayer saved, boolean removePending) {
        if (server == null || player == null || saved == null) return;
        UUID id = player.getUUID();
        ProgressionGuard.beginInventorySwap(id);
        try {
            resetTransient(player);
            if (RelicboundMod.RELICS != null) {
                RelicboundMod.RELICS.clearTradeoffModifiers(player);
            }
            Identifier dimId = Identifier.tryParse(saved.dimension == null ? "" : saved.dimension);
            ResourceKey<Level> dimension = dimId == null
                    ? Level.OVERWORLD
                    : ResourceKey.create(Registries.DIMENSION, dimId);
            ServerLevel destination = server.getLevel(dimension);
            if (destination == null) destination = server.overworld();
            GrimExemption.grant(player);
            player.teleportTo(destination, saved.x + 0.5, saved.y + 0.5, saved.z + 0.5,
                    Set.of(), saved.yRot, saved.xRot, false);
            player.setDeltaMovement(Vec3.ZERO);
            player.resetFallDistance();

            List<ItemStack> items = new ArrayList<>();
            if (saved.items != null) {
                for (String encoded : saved.items) {
                    ItemStack stack = TournamentVault.decodeItem(server, encoded);
                    if (isTestItem(stack)) stack = ItemStack.EMPTY;
                    items.add(stack);
                }
            }
            player.getInventory().clearContent();
            int containerSize = player.getInventory().getContainerSize();
            for (int i = 0; i < items.size() && i < containerSize; i++) {
                player.getInventory().setItem(i, items.get(i));
            }

            if (saved.carried != null) {
                ItemStack carried = TournamentVault.decodeItem(server, saved.carried);
                if (isTestItem(carried)) carried = ItemStack.EMPTY;
                if (!carried.isEmpty() && !player.getInventory().add(carried)) {
                    player.drop(carried, false);
                }
            }
            if (saved.backpack != null) {
                ItemStack backpack = TournamentVault.decodeItem(server, saved.backpack);
                if (!backpack.isEmpty() && !isTestItem(backpack)) {
                    BackpackSupport.restoreWornFromStack(player, backpack);
                }
            }
            player.getInventory().setSelectedSlot(
                    Math.max(0, Math.min(8, saved.selectedSlot)));

            player.removeAllEffects();
            if (saved.effects != null) {
                for (String encoded : saved.effects) {
                    var effect = TournamentVault.decodeEffect(server, encoded);
                    if (effect != null) player.addEffect(effect);
                }
            }

            player.setExperienceLevels(saved.xpLevel);
            player.setExperiencePoints(0);
            player.experienceProgress = saved.xpProgress;
            player.setHealth(Math.max(1.0f,
                    Math.min(player.getMaxHealth(), saved.health)));
            player.getFoodData().setFoodLevel(saved.foodLevel);
            player.getFoodData().setSaturation(saved.saturation);
            GameType type = saved.gameType == null
                    ? GameType.SURVIVAL
                    : GameType.byName(saved.gameType, GameType.SURVIVAL);
            player.setGameMode(type);
            stripTestItems(player);
            // Clear any test-dummy combat state / builder history and restore
            // the exact survival cooldown snapshot captured on entry.
            clearTestRelicState(player);
            restoreSavedCooldowns(player, saved);

            if (removePending) {
                pending.remove(id);
                saveSnapshots(server);
            }
        } finally {
            ProgressionGuard.endInventorySwap(id);
        }
    }

    private static Map<String, Long> snapshotCooldowns(UUID id) {
        if (id == null || RelicboundMod.RELICS == null) return new LinkedHashMap<>();
        Map<String, Long> snapshot = RelicboundMod.RELICS.snapshotCooldowns(id);
        return snapshot == null ? new LinkedHashMap<>() : new LinkedHashMap<>(snapshot);
    }

    private static void restoreCooldowns(UUID id, Map<String, Long> snapshot) {
        if (id == null || RelicboundMod.RELICS == null) return;
        RelicboundMod.RELICS.restoreCooldowns(id,
                snapshot == null ? new LinkedHashMap<>() : new LinkedHashMap<>(snapshot));
    }

    private static void restoreSavedCooldowns(ServerPlayer player, SavedPlayer saved) {
        if (player == null || saved == null) return;
        restoreCooldowns(player.getUUID(), saved.savedCooldowns);
    }

    private static void clearTestRelicState(ServerPlayer player) {
        if (player == null || RelicboundMod.RELICS == null) return;
        RelicboundMod.RELICS.onPlayerDeath(player);
        RelicboundMod.RELICS.clearUndoHistory(player.getUUID());
    }

    private static void teleportToSpawn(ServerPlayer player, ServerLevel level, Session session) {
        if (player == null || level == null || session == null) return;
        GrimExemption.grant(player);
        player.teleportTo(level, session.centerX + 0.5, session.baseY + 1.0,
                session.centerZ + 0.5, Set.of(), 180.0f, 0.0f, false);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
        player.clearFire();
        player.setRemainingFireTicks(0);
    }

    private int allocateSlot() {
        Set<Integer> used = new HashSet<>();
        for (Session session : sessions.values()) {
            if (session != null && session.slot >= 0) used.add(session.slot);
        }
        // Crash snapshots are persisted before the player joins; an offline
        // crashed player's slot must stay reserved until they recover.
        for (SavedPlayer saved : pending.values()) {
            if (saved != null && saved.slot >= 0) used.add(saved.slot);
        }
        int slot = 0;
        while (used.contains(slot)) slot++;
        return slot;
    }

    private static Destination resolveDestination(MinecraftServer server) {
        if (server == null) return null;
        ServerLevel parkour = server.getLevel(TournamentManager.PARKOUR_DIMENSION);
        if (parkour != null) return new Destination(parkour, PARKOUR_BASE_Y);
        ServerLevel overworld = server.overworld();
        return overworld == null ? null : new Destination(overworld, OVERWORLD_FALLBACK_BASE_Y);
    }

    private static ServerLevel resolveLevel(MinecraftServer server, String dimensionId) {
        if (server == null) return null;
        Identifier id = Identifier.tryParse(dimensionId == null ? "" : dimensionId);
        if (id != null) {
            ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, id);
            ServerLevel level = server.getLevel(key);
            if (level != null) return level;
        }
        return server.overworld();
    }

}
