package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.tournament.TournamentVault;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Crash-safe player snapshot vault and item-wager escrow for duels.
 *
 * <p>Two independent files live under {@code world/data}:</p>
 *
 * <ul>
 *   <li>{@code relicbound_duel_snapshots.json} — the full pre-duel state of every
 *       player currently inside a duel. Written synchronously <em>before</em>
 *       the inventory is cleared.</li>
 *   <li>{@code relicbound_duel_wagers.json} — active item escrows plus pending
 *       payouts. On boot any escrow that did not complete is converted back
 *       into a pending payout for its original owner, so wagered items can
 *       never be lost or duplicated.</li>
 * </ul>
 *
 * <p>Wager items are always delivered <em>after</em>
 * {@link #restorePlayer(MinecraftServer, ServerPlayer)} has finished, otherwise
 * the snapshot restore would overwrite the winnings.</p>
 */
public class DuelVault {

    private static final Logger LOGGER = LoggerFactory.getLogger(DuelVault.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final String SNAPSHOT_FILE = "relicbound_duel_snapshots.json";
    public static final String WAGER_FILE = "relicbound_duel_wagers.json";

    /** Same shape as the tournament vault, extended through inheritance for Gson. */
    public static class SavedPlayer extends TournamentVault.SavedPlayer {
    }

    private final Map<UUID, SavedPlayer> pending = new LinkedHashMap<>();
    private WagerState wagers = new WagerState();

    // ------------------------------------------------------------------
    // Paths / file helpers
    // ------------------------------------------------------------------

    private static Path dataFile(MinecraftServer server, String name) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(name);
    }

    private static Path snapshotPath(MinecraftServer server) {
        return dataFile(server, SNAPSHOT_FILE);
    }

    private static Path wagerPath(MinecraftServer server) {
        return dataFile(server, WAGER_FILE);
    }

    private static void deleteQuietly(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            LOGGER.warn("[DuelVault] Failed to delete {}", path, e);
        }
    }

    private static void backupCorrupt(Path path) {
        try {
            if (!Files.exists(path)) return;
            Path backup = path.resolveSibling(path.getFileName() + ".bak");
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            LOGGER.warn("[DuelVault] Backed up unreadable file to {}", backup);
        } catch (IOException e) {
            LOGGER.warn("[DuelVault] Failed to back up unreadable file {}", path, e);
        }
    }

    // ------------------------------------------------------------------
    // Snapshot lifecycle
    // ------------------------------------------------------------------

    /**
     * Captures the player's full state and clears the live inventory only after
     * the snapshot file has been written synchronously.
     *
     * @return false when the snapshot could not be persisted; the inventory is
     *         then left untouched so gear can never vanish.
     */
    public boolean backupPlayerAndClear(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        try {
            BackpackSupport.flushWorn(player);
            SavedPlayer saved = capture(server, player);
            pending.put(player.getUUID(), saved);
            if (!saveSnapshots(server)) {
                pending.remove(player.getUUID());
                LOGGER.error("[DuelVault] Aborting duel entry for {}: snapshot write failed",
                        player.getName().getString());
                return false;
            }
            clearLiveState(player);
            return true;
        } catch (Exception e) {
            LOGGER.error("[DuelVault] Failed to back up player {}", player.getName().getString(), e);
            pending.remove(player.getUUID());
            return false;
        }
    }

    private SavedPlayer capture(MinecraftServer server, ServerPlayer player) {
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

        for (MobEffectInstance effect : player.getActiveEffects()) {
            String encoded = TournamentVault.encodeEffect(server, effect);
            if (!encoded.isEmpty()) saved.effects.add(encoded);
        }
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            saved.items.add(TournamentVault.encodeItem(server, player.getInventory().getItem(i)));
        }
        saved.carried = TournamentVault.encodeItem(server, player.containerMenu.getCarried());
        saved.backpack = TournamentVault.encodeItem(server, BackpackSupport.wornBackpack(player));
        return saved;
    }

    private static void clearLiveState(ServerPlayer player) {
        player.getInventory().clearContent();
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.closeContainer();
        BackpackSupport.clearWorn(player);
        player.removeAllEffects();
    }

    private static void resetTransientState(ServerPlayer player) {
        player.clearFire();
        player.setRemainingFireTicks(0);
        player.resetFallDistance();
        player.setDeltaMovement(0.0, 0.0, 0.0);
        player.setTicksFrozen(0);
        // Clear before closing so a match cursor stack is discarded instead of
        // being dropped for the player to pick up after the restore.
        player.containerMenu.setCarried(ItemStack.EMPTY);
        player.closeContainer();
    }

    /**
     * Restores a snapshotted player. Teleports before restoring items so an
     * inventory overflow drops at the real survival location, never inside the
     * arena that is about to be swept.
     */
    public boolean restorePlayer(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        SavedPlayer saved = pending.get(player.getUUID());
        if (saved == null) return false;

        UUID swapId = player.getUUID();
        ProgressionGuard.beginInventorySwap(swapId);
        try {
            try {
                resetTransientState(player);
                if (RelicboundMod.RELICS != null) {
                    RelicboundMod.RELICS.clearTradeoffModifiers(player);
                }

                Identifier dimId = Identifier.tryParse(saved.dimension == null ? "" : saved.dimension);
                ResourceKey<Level> dimension = dimId == null
                        ? Level.OVERWORLD
                        : ResourceKey.create(Registries.DIMENSION, dimId);
                ServerLevel dest = server.getLevel(dimension);
                if (dest == null) dest = server.overworld();
                GrimExemption.grant(player);
                player.teleportTo(dest, saved.x + 0.5, saved.y + 0.5, saved.z + 0.5,
                        java.util.Set.of(), saved.yRot, saved.xRot, false);

                List<ItemStack> items = new ArrayList<>();
                if (saved.items != null) {
                    for (String encoded : saved.items) {
                        items.add(TournamentVault.decodeItem(server, encoded));
                    }
                }
                player.getInventory().clearContent();
                for (int i = 0; i < items.size() && i < player.getInventory().getContainerSize(); i++) {
                    player.getInventory().setItem(i, items.get(i));
                }

                if (saved.carried != null) {
                    ItemStack carried = TournamentVault.decodeItem(server, saved.carried);
                    if (!carried.isEmpty() && !player.getInventory().add(carried)) {
                        player.drop(carried, false);
                    }
                }
                if (saved.backpack != null) {
                    ItemStack backpack = TournamentVault.decodeItem(server, saved.backpack);
                    if (!backpack.isEmpty()) {
                        BackpackSupport.restoreWornFromStack(player, backpack);
                    }
                }
                player.getInventory().setSelectedSlot(Math.max(0, Math.min(8, saved.selectedSlot)));

                player.removeAllEffects();
                if (saved.effects != null) {
                    for (String encoded : saved.effects) {
                        MobEffectInstance effect = TournamentVault.decodeEffect(server, encoded);
                        if (effect != null) player.addEffect(effect);
                    }
                }

                player.setExperienceLevels(saved.xpLevel);
                player.setExperiencePoints(0);
                player.experienceProgress = saved.xpProgress;
                player.setHealth(Math.max(1.0f, saved.health));
                player.getFoodData().setFoodLevel(saved.foodLevel);
                player.getFoodData().setSaturation(saved.saturation);
                GameType type = saved.gameType == null
                        ? GameType.SURVIVAL
                        : GameType.byName(saved.gameType, GameType.SURVIVAL);
                player.setGameMode(type);

                pending.remove(player.getUUID());
                saveSnapshots(server);

                player.sendSystemMessage(Component.literal(
                        "[Duels] Your pre-duel inventory was restored from the crash-safe vault.")
                        .withStyle(net.minecraft.ChatFormatting.AQUA));
                LOGGER.info("[DuelVault] Restored duel snapshot for {}", player.getName().getString());
            } catch (Exception e) {
                LOGGER.error("[DuelVault] Failed to restore player {}", player.getName().getString(), e);
                return false;
            }

            // Winnings are delivered only after the snapshot restore has completed.
            deliverPendingPayouts(server, player);
            return true;
        } finally {
            ProgressionGuard.endInventorySwap(swapId);
        }
    }

    /** Boot hook: restore any player who is already online when the server starts. */
    public int restoreAllOnlineOnBoot(MinecraftServer server) {
        if (server == null) return 0;
        int restored = 0;
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            if (restorePlayer(server, player)) restored++;
        }
        for (ServerPlayer player : new ArrayList<>(server.getPlayerList().getPlayers())) {
            deliverPendingPayouts(server, player);
        }
        return restored;
    }

    /** Join hook: restore this player's snapshot, then deliver queued winnings. */
    public boolean restoreOnJoin(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        boolean restored = restorePlayer(server, player);
        if (!restored) deliverPendingPayouts(server, player);
        return restored;
    }

    public boolean hasPending(UUID id) {
        return id != null && pending.containsKey(id);
    }

    /** Alias used by match lifecycle code. */
    public boolean isVaulted(UUID id) {
        return hasPending(id);
    }

    public int pendingCount() {
        return pending.size();
    }

    public Collection<SavedPlayer> entries() {
        return Collections.unmodifiableCollection(pending.values());
    }

    // ------------------------------------------------------------------
    // Snapshot persistence
    // ------------------------------------------------------------------

    public boolean saveSnapshots(MinecraftServer server) {
        Path file = snapshotPath(server);
        if (pending.isEmpty()) {
            JsonSaveQueue.cancel(file);
            deleteQuietly(file);
            return true;
        }
        return JsonSaveQueue.writeNowChecked(file,
                GSON.toJson(new ArrayList<>(pending.values())));
    }

    public void load(MinecraftServer server) {
        if (server == null) return;
        pending.clear();
        Path file = snapshotPath(server);
        if (Files.exists(file)) {
            try {
                SavedPlayer[] saved = GSON.fromJson(Files.readString(file), SavedPlayer[].class);
                if (saved != null) {
                    for (SavedPlayer entry : saved) {
                        if (entry == null || entry.uuid == null) continue;
                        try {
                            pending.put(UUID.fromString(entry.uuid), entry);
                        } catch (IllegalArgumentException ignored) {
                        }
                    }
                }
                if (!pending.isEmpty()) {
                    LOGGER.warn("[DuelVault] Recovered {} pending duel snapshot(s)", pending.size());
                }
            } catch (Exception e) {
                LOGGER.error("[DuelVault] Failed to load duel snapshots", e);
                backupCorrupt(file);
            }
        }
        loadWagers(server);
    }

    // ------------------------------------------------------------------
    // Item wager escrow
    // ------------------------------------------------------------------

    public static class EscrowRecord {
        public String matchId;
        public String playerA;
        public List<String> itemsA = new ArrayList<>();
        public String playerB;
        public List<String> itemsB = new ArrayList<>();

        public EscrowRecord() {
        }

        public EscrowRecord(String matchId, String playerA, List<String> itemsA,
                            String playerB, List<String> itemsB) {
            this.matchId = matchId;
            this.playerA = playerA;
            this.itemsA = new ArrayList<>(itemsA);
            this.playerB = playerB;
            this.itemsB = new ArrayList<>(itemsB);
        }
    }

    /** Pure, Gson-friendly wager state. */
    public static class WagerState {
        public int version = 1;
        public Map<String, EscrowRecord> escrows = new LinkedHashMap<>();
        public Map<UUID, List<String>> pendingPayouts = new LinkedHashMap<>();
    }

    // ---- pure state machine (unit-testable) ----

    /** Adds an escrow. Throws when the same match id is escrowed twice. */
    public static EscrowRecord escrowWagerState(WagerState state, String matchId,
                                                String playerA, List<String> itemsA,
                                                String playerB, List<String> itemsB) {
        if (state == null) throw new IllegalArgumentException("state");
        if (matchId == null || matchId.isBlank()) throw new IllegalArgumentException("matchId");
        if (playerA == null || playerB == null) throw new IllegalArgumentException("players");
        if (playerA.equals(playerB)) throw new IllegalArgumentException("players must differ");
        if (state.escrows.containsKey(matchId)) {
            throw new IllegalStateException("match already escrowed: " + matchId);
        }
        EscrowRecord record = new EscrowRecord(matchId, playerA,
                nonNull(itemsA), playerB, nonNull(itemsB));
        state.escrows.put(matchId, record);
        return record;
    }

    /** Removes the escrow and queues all items for the winner. */
    public static List<String> payoutWagerState(WagerState state, String matchId, UUID winnerId) {
        if (state == null || matchId == null || winnerId == null) return List.of();
        EscrowRecord record = state.escrows.remove(matchId);
        if (record == null) return List.of();
        List<String> all = new ArrayList<>(nonNull(record.itemsA));
        all.addAll(nonNull(record.itemsB));
        addPending(state, winnerId, all);
        return all;
    }

    /** Removes the escrow and queues each side's own items back to it. */
    public static boolean refundWagerState(WagerState state, String matchId) {
        if (state == null || matchId == null) return false;
        EscrowRecord record = state.escrows.get(matchId);
        if (record == null) return false;
        UUID ownerA;
        UUID ownerB;
        try {
            ownerA = UUID.fromString(record.playerA);
            ownerB = UUID.fromString(record.playerB);
        } catch (IllegalArgumentException e) {
            return false;
        }
        state.escrows.remove(matchId);
        addPending(state, ownerA, nonNull(record.itemsA));
        addPending(state, ownerB, nonNull(record.itemsB));
        return true;
    }

    /**
     * Crash recovery: converts every still-active escrow into pending payouts
     * for the original owners. Returns the number of converted escrows.
     */
    public static int recoverEscrowsToPending(WagerState state) {
        if (state == null || state.escrows.isEmpty()) return 0;
        List<String> ids = new ArrayList<>(state.escrows.keySet());
        int converted = 0;
        for (String matchId : ids) {
            if (refundWagerState(state, matchId)) converted++;
        }
        return converted;
    }

    public static void addPending(WagerState state, UUID playerId, List<String> items) {
        if (state == null || playerId == null || items == null || items.isEmpty()) return;
        List<String> bucket = state.pendingPayouts.computeIfAbsent(playerId, ignored -> new ArrayList<>());
        for (String item : items) {
            if (item != null && !item.isBlank()) bucket.add(item);
        }
    }

    public static List<String> pendingPayoutsFor(WagerState state, UUID playerId) {
        if (state == null || playerId == null) return List.of();
        List<String> items = state.pendingPayouts.get(playerId);
        return items == null ? List.of() : new ArrayList<>(items);
    }

    /** Removes and returns queued items; an empty second call proves delivery. */
    public static List<String> takePendingPayouts(WagerState state, UUID playerId) {
        if (state == null || playerId == null) return List.of();
        List<String> items = state.pendingPayouts.remove(playerId);
        return items == null ? List.of() : new ArrayList<>(items);
    }

    private static List<String> nonNull(List<String> items) {
        return items == null ? List.of() : items;
    }

    // ---- server-backed operations ----

    /**
     * Saves an escrow synchronously before a match starts.
     *
     * <p>The caller is responsible for detaching the listed stacks from the
     * players' inventories; this method only persists the gamble.</p>
     */
    public boolean escrowWager(MinecraftServer server, String matchId, UUID playerA,
                               List<ItemStack> itemsA, UUID playerB, List<ItemStack> itemsB) {
        if (server == null || playerA == null || playerB == null) return false;
        try {
            escrowWagerState(wagers, matchId, playerA.toString(), encodeAll(server, itemsA),
                    playerB.toString(), encodeAll(server, itemsB));
        } catch (IllegalArgumentException | IllegalStateException e) {
            LOGGER.warn("[DuelVault] Cannot escrow wager {}: {}", matchId, e.getMessage());
            return false;
        }
        if (!saveWagers(server)) {
            wagers.escrows.remove(matchId);
            return false;
        }
        return true;
    }

    /** Pays both sides' wagered items to the winner. */
    public boolean payoutWager(MinecraftServer server, String matchId, UUID winnerId) {
        if (server == null || winnerId == null) return false;
        List<String> won = payoutWagerState(wagers, matchId, winnerId);
        if (won.isEmpty()) return false;
        if (!saveWagers(server)) return false;
        deliverIfRestored(server, winnerId);
        return true;
    }

    /** Returns each player's own wagered items. */
    public boolean refundWager(MinecraftServer server, String matchId) {
        if (server == null) return false;
        EscrowRecord record = wagers.escrows.get(matchId);
        if (record == null) return false;
        UUID ownerA;
        UUID ownerB;
        try {
            ownerA = UUID.fromString(record.playerA);
            ownerB = UUID.fromString(record.playerB);
        } catch (IllegalArgumentException e) {
            LOGGER.warn("[DuelVault] Corrupt player id in escrow {}", matchId);
            return false;
        }
        if (!refundWagerState(wagers, matchId)) return false;
        if (!saveWagers(server)) return false;
        deliverIfRestored(server, ownerA);
        deliverIfRestored(server, ownerB);
        return true;
    }

    /**
     * Delivers queued wager items once a player has been fully restored. Does
     * nothing while the player still has a pending duel snapshot.
     */
    public boolean deliverPendingPayouts(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return false;
        if (pending.containsKey(player.getUUID())) return false;
        List<String> items = pendingPayoutsFor(wagers, player.getUUID());
        if (items.isEmpty()) return false;
        ProgressionGuard.beginInventorySwap(player.getUUID());
        try {
            takePendingPayouts(wagers, player.getUUID());
            int given = 0;
            for (String encoded : items) {
                ItemStack stack = TournamentVault.decodeItem(server, encoded);
                if (stack.isEmpty()) continue;
                if (!player.getInventory().add(stack)) {
                    player.drop(stack, false);
                }
                given++;
            }
            saveWagers(server);
            if (given > 0) {
                player.sendSystemMessage(Component.literal(
                        "[Duels] Wager payout delivered: " + given + " item stack(s).")
                        .withStyle(net.minecraft.ChatFormatting.GOLD));
            }
            return true;
        } finally {
            ProgressionGuard.endInventorySwap(player.getUUID());
        }
    }

    public boolean hasWager(String matchId) {
        return matchId != null && wagers.escrows.containsKey(matchId);
    }

    public int wagerCount() {
        return wagers.escrows.size();
    }

    public int pendingPayoutCount() {
        return wagers.pendingPayouts.size();
    }

    private void deliverIfRestored(MinecraftServer server, UUID playerId) {
        if (playerId == null) return;
        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
        if (player == null) return;
        deliverPendingPayouts(server, player);
    }

    private static List<String> encodeAll(MinecraftServer server, List<ItemStack> items) {
        List<String> out = new ArrayList<>();
        if (items == null) return out;
        for (ItemStack stack : items) {
            String encoded = TournamentVault.encodeItem(server, stack);
            if (!encoded.isEmpty()) out.add(encoded);
        }
        return out;
    }

    // ------------------------------------------------------------------
    // Wager persistence
    // ------------------------------------------------------------------

    public boolean saveWagers(MinecraftServer server) {
        Path file = wagerPath(server);
        if (wagers.escrows.isEmpty() && wagers.pendingPayouts.isEmpty()) {
            JsonSaveQueue.cancel(file);
            deleteQuietly(file);
            return true;
        }
        return JsonSaveQueue.writeNowChecked(file, GSON.toJson(wagers));
    }

    public void loadWagers(MinecraftServer server) {
        wagers = new WagerState();
        Path file = wagerPath(server);
        if (Files.exists(file)) {
            try {
                WagerState loaded = GSON.fromJson(Files.readString(file), WagerState.class);
                if (loaded != null) {
                    wagers = loaded;
                    if (wagers.escrows == null) wagers.escrows = new LinkedHashMap<>();
                    if (wagers.pendingPayouts == null) wagers.pendingPayouts = new LinkedHashMap<>();
                }
            } catch (Exception e) {
                LOGGER.error("[DuelVault] Failed to load duel wagers", e);
                backupCorrupt(file);
                wagers = new WagerState();
            }
        }
        int recovered = recoverEscrowsToPending(wagers);
        if (recovered > 0) {
            LOGGER.warn("[DuelVault] Refunded {} interrupted wager escrow(s) to their owners",
                    recovered);
            saveWagers(server);
        }
    }
}
