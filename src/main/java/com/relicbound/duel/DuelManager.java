package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.RelicUidIdentity;
import com.relicbound.util.SessionLock;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Top-level duel coordinator. Wave 2 (commands, mod bootstrap, mixins,
 * tournament integration) talks only to this class.
 *
 * <p>All stateful stores are owned here so the lifecycle is deterministic:
 * load everything on server start, tick matches/queues/GUIs, and restore every
 * vaulted player before stopping.</p>
 */
public final class DuelManager {

    private static final long SNAPSHOT_TTL_MILLIS = 10 * 60 * 1000L;
    private static final long REQUEST_TTL_MILLIS = 60 * 1000L;
    /** Minimum completed duels required on both sides before item wagering. */
    public static final int WAGER_MIN_MATCHES = 5;
    /** Horizontal spacing between concurrent kit-edit chambers. */
    private static final int KIT_EDIT_CHAMBER_STRIDE_X = 24;

    /** Dimension used by tournament parkour; also hosts the kit-edit chamber. */
    public static final String KIT_EDIT_DIMENSION_ID = "relicbound:parkour";
    /** Chamber floor Y in the parkour dimension. */
    private static final int KIT_EDIT_CHAMBER_BASE_Y = 128;
    /** Safe fallback Y when the parkour dimension is unavailable (test runtime). */
    private static final int KIT_EDIT_FALLBACK_BASE_Y = 260;
    private static final int KIT_EDIT_MIN_XZ = -1000;
    private static final int KIT_EDIT_MAX_XZ = -992;
    private static final int KIT_EDIT_INNER_MIN_XZ = -999;
    private static final int KIT_EDIT_INNER_MAX_XZ = -993;
    private static final double KIT_EDIT_CENTER_X = -995.5;
    private static final double KIT_EDIT_CENTER_Z = -995.5;
    /** Number of barrier layers above the floor (walls + roof). */
    private static final int KIT_EDIT_WALL_HEIGHT = 5;

    // Wave 1 stores/clients.
    public final DuelKitRegistry kits = new DuelKitRegistry();
    public final DuelLayoutStore layouts = new DuelLayoutStore();
    public final DuelStatsStore stats = new DuelStatsStore();
    public final DuelPartyManager parties = new DuelPartyManager();
    public final DuelArenaPool arenas = new DuelArenaPool();
    public final DuelVault vault = new DuelVault();

    // Wave 3 components.
    public final DuelQueueManager queues = new DuelQueueManager(this);
    public final DuelGuis guis = new DuelGuis(this);

    private final List<DuelMatch> matches = new ArrayList<>();
    private final Map<UUID, DuelMatch> fighterMatch = new HashMap<>();
    private final Map<UUID, DuelRequest> requests = new HashMap<>();
    private final Map<UUID, KitEditSession> kitEdits = new HashMap<>();
    private final Map<UUID, SpectateSession> spectating = new HashMap<>();
    private final Map<String, DuelMatch.PostMatchSnapshot> snapshots = new HashMap<>();
    private final Set<String> builtKitEditChambers = new HashSet<>();
    /** Pre-chamber Overworld blocks for the fallback kit-edit location. */
    private final Map<String, Map<BlockPos, BlockState>> fallbackChamberSnapshots = new HashMap<>();
    private boolean started;
    private long lastStatsSave;

    // ==================================================================
    // Lifecycle
    // ==================================================================

    public void onServerStarted(MinecraftServer server) {
        if (started) return;
        started = true;
        matches.clear();
        fighterMatch.clear();
        kitEdits.clear();
        snapshots.clear();
        requests.clear();
        spectating.clear();
        builtKitEditChambers.clear();
        fallbackChamberSnapshots.clear();
        kits.load(server);
        layouts.load(server);
        if (RelicboundMod.CONFIG != null) {
            DuelStatsStore.configure(RelicboundMod.CONFIG.duelDefaultRating,
                    RelicboundMod.CONFIG.duelKFactor);
        }
        stats.load(server);
        vault.load(server);
        guis.clearSessions(server);
        arenas.load(server);
        queues.load(server);
        vault.restoreAllOnlineOnBoot(server);
        arenas.cleanupCrashMarkers(server);
        RelicboundMod.LOGGER.info("[Duel] Duel system ready ({} kits, {} queues, {} arenas)",
                kits.allKits().size(), queues.allQueues().size(), arenas.allArenas().size());
    }

    public void onServerStopping(MinecraftServer server) {
        if (!started) return;
        for (DuelMatch match : new ArrayList<>(matches)) {
            try {
                match.cancel();
            } catch (RuntimeException e) {
                RelicboundMod.LOGGER.warn("[Duel] Failed to cancel match on shutdown: {}", e.getMessage());
            }
        }
        matches.clear();
        fighterMatch.clear();
        for (Map.Entry<UUID, KitEditSession> entry : new ArrayList<>(kitEdits.entrySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player != null) restoreFromEdit(player);
            releaseKitEditChamber(server, entry.getValue());
        }
        kitEdits.clear();
        fallbackChamberSnapshots.clear();
        spectating.clear();
        requests.clear();
        snapshots.clear();
        guis.cancelAllSessions();
        kits.save(server);
        layouts.saveNow(server);
        stats.saveNow(server);
        queues.save(server);
        arenas.shutdownAll(server);
        started = false;
    }

    public void tick(MinecraftServer server) {
        if (!started) return;
        long now = server.getTickCount();
        if (!matches.isEmpty()) {
            for (DuelMatch match : new ArrayList<>(matches)) {
                try {
                    match.tick();
                } catch (RuntimeException e) {
                    RelicboundMod.LOGGER.error("[Duel] Match tick failed; cancelling match", e);
                    match.cancel();
                }
            }
        }
        guis.tick(server);
        queues.tick(server);
        parties.tick(server);
        tickRequests(server);
        tickKitEdits(server);
        tickSpectators(server);
        if (now % 200 == 0) cleanupSnapshots();
        if (now - lastStatsSave >= 6000) {
            lastStatsSave = now;
            if (stats.isDirty()) stats.save(server);
        }
    }

    public void onPlayerJoin(MinecraftServer server, ServerPlayer player) {
        vault.restoreOnJoin(server, player);
        vault.deliverPendingPayouts(server, player);
    }

    public void onPlayerDisconnect(MinecraftServer server, ServerPlayer player) {
        UUID id = player.getUUID();
        DuelMatch match = fighterMatch.get(id);
        if (match != null) match.forfeit(player);
        KitEditSession editSession = kitEdits.remove(id);
        if (editSession != null) releaseKitEditChamber(server, editSession);
        SpectateSession spectatorSession = spectating.remove(id);
        if (spectatorSession != null) spectatorSession.match.removeSpectator(player);
        guis.onPlayerDisconnect(id);
        queues.removePlayer(server, id);
        parties.onPlayerDisconnect(server, id);
        requests.remove(id);
        for (DuelRequest request : new ArrayList<>(requests.values())) {
            if (request.senderId.equals(id)) requests.remove(request.targetId);
        }
        fighterMatch.remove(id);
    }

    // ==================================================================
    // Combat / event / world hooks (Wave 2)
    // ==================================================================

    /**
     * Party friendly-fire guard. Applies to every damage source, including
     * arrows, tridents, splash potions and TNT (resolved to their owner below).
     */
    public boolean allowDamage(ServerPlayer victim, ServerPlayer attacker) {
        if (victim == null || attacker == null) return true;
        UUID victimId = victim.getUUID();
        UUID attackerId = attacker.getUUID();
        if (victimId.equals(attackerId)) return true;
        if (parties.areTeammates(victimId, attackerId)
                && !parties.isFriendlyFireEnabled(victimId)) {
            return false;
        }
        return true;
    }

    private static ServerPlayer resolveDamageAttacker(DamageSource source) {
        if (source == null) return null;
        if (source.getEntity() instanceof ServerPlayer player) return player;
        if (source.getDirectEntity() instanceof ServerPlayer player) return player;
        if (source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.Projectile projectile
                && projectile.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        if (source.getEntity() instanceof net.minecraft.world.entity.projectile.Projectile projectile
                && projectile.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        if (source.getDirectEntity() instanceof net.minecraft.world.entity.item.PrimedTnt tnt
                && tnt.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        if (source.getEntity() instanceof net.minecraft.world.entity.item.PrimedTnt tnt
                && tnt.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        if (source.getDirectEntity() instanceof net.minecraft.world.entity.AreaEffectCloud cloud
                && cloud.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        if (source.getEntity() instanceof net.minecraft.world.entity.AreaEffectCloud cloud
                && cloud.getOwner() instanceof ServerPlayer player) {
            return player;
        }
        return null;
    }

    public boolean allowDamage(LivingEntity victim, DamageSource source, float amount) {
        if (!(victim instanceof ServerPlayer player)) return true;
        UUID id = player.getUUID();
        if (kitEdits.containsKey(id) || guis.isInBetting(id)) return false;
        if (spectating.containsKey(id)) return false;
        ServerPlayer damageAttacker = resolveDamageAttacker(source);
        if (damageAttacker != null && !damageAttacker.getUUID().equals(id)) {
            if (!allowDamage(player, damageAttacker)) return false;
        }
        DuelMatch match = fighterMatch.get(id);
        if (match != null) {
            if (damageAttacker != null && !match.contains(damageAttacker.getUUID())) {
                return false; // no outside interference
            }
            return match.allowDamage(player, source, amount);
        }
        if (damageAttacker != null
                && (fighterMatch.containsKey(damageAttacker.getUUID())
                || kitEdits.containsKey(damageAttacker.getUUID())
                || guis.isInBetting(damageAttacker.getUUID()))) {
            return false; // duel/editor participants cannot hit the crowd
        }
        return true;
    }

    /**
     * AttackEntityCallback gate: countdown freeze, kit editors, spectators,
     * betting screens, party allies and any outsider trying to hit a duelist.
     */
    public InteractionResult onAttackEntity(ServerPlayer attacker, Entity target) {
        if (attacker == null) return InteractionResult.PASS;
        UUID id = attacker.getUUID();
        if (kitEdits.containsKey(id) || guis.isInBetting(id)
                || spectating.containsKey(id) || attacker.isSpectator()) {
            return InteractionResult.FAIL;
        }
        ServerPlayer victim = target instanceof ServerPlayer other ? other : null;
        DuelMatch match = fighterMatch.get(id);
        if (match != null) {
            if (match.blocksCombat()) return InteractionResult.FAIL;
            if (victim != null) {
                if (!match.contains(victim.getUUID())) return InteractionResult.FAIL;
                if (match.areAllies(id, victim.getUUID())) return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        }
        if (victim != null && fighterMatch.containsKey(victim.getUUID())) {
            return InteractionResult.FAIL; // crowd cannot jump into a duel
        }
        if (victim != null && !allowDamage(victim, attacker)) {
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }

    /** LOKA is applied on ServerPlayer.hurtServer exactly once (see LokaDamageMixin). */
    public float modifyLokaDamage(ServerPlayer victim, DamageSource source, float amount) {
        if (victim == null) return amount;
        DuelMatch match = fighterMatch.get(victim.getUUID());
        if (match == null) return amount;
        return match.modifyIncomingDamage(victim, source, amount);
    }

    /**
     * @return the modified amount, or {@code -1} when no duel-side modifier
     *         applies (Wave 2 can leave the original amount untouched).
     */
    public float modifyDamage(ServerPlayer victim, DamageSource source, float amount) {
        DuelMatch match = fighterMatch.get(victim.getUUID());
        if (match == null) return -1;
        float modified = match.modifyIncomingDamage(victim, source, amount);
        return modified == amount ? -1 : modified;
    }

    public boolean onPlayerWouldDie(MinecraftServer server, ServerPlayer player, DamageSource source) {
        if (kitEdits.containsKey(player.getUUID())) {
            player.clearFire();
            player.setRemainingFireTicks(0);
            player.resetFallDistance();
            player.setHealth(player.getMaxHealth());
            return true;
        }
        if (spectating.containsKey(player.getUUID())) {
            stopSpectating(server, player);
            return true;
        }
        DuelMatch match = fighterMatch.get(player.getUUID());
        if (match != null) return match.handleFatal(player, source);
        return false;
    }

    public void onAfterDamage(MinecraftServer server, ServerPlayer attacker, ServerPlayer victim, float amount) {
        if (attacker == null || victim == null) return;
        DuelMatch match = fighterMatch.get(attacker.getUUID());
        if (match == null) match = fighterMatch.get(victim.getUUID());
        if (match != null) match.onPvpHit(attacker, victim, amount);
        if (kitEdits.containsKey(attacker.getUUID()) && !kitEdits.containsKey(victim.getUUID())) {
            victim.setHealth(Math.min(victim.getMaxHealth(), victim.getHealth() + amount));
        }
    }

    public boolean canModifyBlock(ServerPlayer player, BlockPos pos) {
        UUID id = player.getUUID();
        if (player.isSpectator() || kitEdits.containsKey(id)
                || spectating.containsKey(id) || guis.isInBetting(id)) return false;
        DuelMatch match = fighterMatch.get(id);
        if (match != null && match.blocksCombat()) return false;
        if (match == null) {
            // Outsiders must never be able to edit a live arena slot.
            return arenas.findSlotContaining(pos) == null;
        }
        DuelMatch.Fighter fighter = match.fighter(id);
        if (fighter != null && fighter.eliminated) return false;
        DuelKit kit = match.kit();
        if (kit == null || !kit.allowBuilding) return false;
        return arenas.isBlockModificationAllowed(player, pos, match);
    }

    public void onBlockBroken(ServerPlayer player, BlockPos pos, BlockState state) {
        DuelArenaSlot slot = arenas.findSlotContaining(pos);
        if (slot == null) return;
        // Breaking a block placed during this round simply cancels the
        // placement; recording it as an original would leave a ghost block.
        if (slot.placedBlocks.remove(pos)) return;
        slot.recordBroken(pos, state);
    }

    public void onBlockPlaced(ServerPlayer player, BlockPos pos) {
        if (pos == null) return;
        DuelArenaSlot slot = arenas.findSlotContaining(pos);
        if (slot == null) return;
        slot.recordPlaced(pos);
        // Bucket fluid placements can also touch the clicked cell itself when
        // the target is replaceable; record both positions so rollback clears
        // any water/lava source block even in world-bound arenas.
        if (player != null && player.level() instanceof ServerLevel level) {
            BlockState state = level.getBlockState(pos);
            if (!state.getFluidState().isEmpty()) {
                for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
                    BlockPos neighbor = pos.relative(dir);
                    if (slot.containsBlock(neighbor)) slot.recordPlaced(neighbor);
                }
            }
        }
    }

    public boolean shouldProtectExplosionBlock(net.minecraft.server.level.ServerLevel level, Vec3 center, BlockPos pos) {
        DuelArenaSlot slot = arenas.findSlotContaining(pos);
        if (slot == null) return false;
        // Building-enabled kits may blow up blocks inside the playable volume;
        // the outer shell and every non-building arena stay indestructible.
        if (slot.spec == null || !slot.spec.allowBuilding) return true;
        return !slot.containsCombatBlock(pos);
    }

    /** Explosion delta rollback: remember every buildable block an explosion removes. */
    public void onExplosionBlockBroken(BlockPos pos, BlockState state) {
        DuelArenaSlot slot = arenas.findSlotContaining(pos);
        if (slot == null) return;
        if (slot.placedBlocks.remove(pos)) return;
        slot.recordBroken(pos, state);
    }

    public boolean isInKitEdit(UUID id) {
        return id != null && kitEdits.containsKey(id);
    }

    public boolean isInBetting(UUID id) {
        return id != null && guis.isInBetting(id);
    }

    public boolean isInMatch(UUID id) {
        return id != null && fighterMatch.containsKey(id);
    }

    /** Live-player overload used by {@code ProgressionGuard} and mixins. */
    public boolean isInMatch(ServerPlayer player) {
        return player != null && isInMatch(player.getUUID());
    }

    /**
     * True while the player's duel is in a phase that forbids combat/items
     * (countdown, endgame celebration or the finished cleanup window).
     */
    public boolean isInDuelCountdown(ServerPlayer player) {
        if (player == null) return false;
        DuelMatch match = fighterMatch.get(player.getUUID());
        return match != null && match.blocksCombat();
    }

    /**
     * True while the player must not pick up world items: kit editor (vaulted
     * inventory), an active item-betting screen, or duel spectating. Kept as a
     * pure map lookup so {@code ItemEntity.playerTouch} can call it safely.
     */
    public boolean isPickupLocked(ServerPlayer player) {
        // Tournament spectators are forced into GameType.SPECTATOR; locking all
        // spectators also covers them without a tournament-specific query.
        return player != null && (player.isSpectator() || isPickupLocked(player.getUUID()));
    }

    public boolean isPickupLocked(UUID id) {
        if (id == null) return false;
        return isPickupLocked(kitEdits.containsKey(id),
                guis.isInBetting(id),
                spectating.containsKey(id));
    }

    /**
     * Pure state predicate, kept separate so the lock can be unit-tested
     * without constructing a full manager/world.
     */
    static boolean isPickupLocked(boolean kitEdit, boolean betting, boolean spectating) {
        return kitEdit || betting || spectating;
    }

    public boolean isEnabled() {
        return RelicboundMod.CONFIG == null || RelicboundMod.CONFIG.duelsEnabled;
    }

    public boolean hasActiveMatches() {
        for (DuelMatch match : matches) {
            if (match.phase() != DuelMatch.Phase.FINISHED) return true;
        }
        return false;
    }

    public InteractionResult onUseItem(ServerPlayer player, InteractionHand hand) {
        DuelMatch match = fighterMatch.get(player.getUUID());
        if (match != null && match.blocksCombat()) {
            // Countdown/endgame: no item may be used. Resync immediately so a
            // predicted potion/pearl consumption never looks like a lost item.
            ProgressionGuard.syncInventory(player);
            return InteractionResult.FAIL;
        }
        if (match != null && !player.isSpectator()) {
            DuelMatch.Fighter fighter = match.fighter(player.getUUID());
            if (fighter != null && fighter.eliminated) return InteractionResult.PASS;
            if (match.consumeSoup(player, hand)) return InteractionResult.SUCCESS;
            ItemStack held = player.getItemInHand(hand);
            if (match.blocksCombat() && held.is(net.minecraft.world.item.Items.ENDER_PEARL)) {
                return InteractionResult.FAIL;
            }
        }
        if (match != null && !match.blocksCombat()) {
            // Bucket use does not route through the BlockItem placement hook;
            // record the aimed block so fluid placements are rolled back too.
            ItemStack bucket = player.getItemInHand(hand);
            if (bucket.is(net.minecraft.world.item.Items.WATER_BUCKET)
                    || bucket.is(net.minecraft.world.item.Items.LAVA_BUCKET)) {
                var hit = player.pick(5.0, 0.0f, false);
                if (hit instanceof net.minecraft.world.phys.BlockHitResult blockHit) {
                    BlockPos clicked = blockHit.getBlockPos();
                    BlockPos target = player.level().getBlockState(clicked).canBeReplaced()
                            ? clicked : clicked.relative(blockHit.getDirection());
                    if (arenas.findSlotContaining(target) != null) onBlockPlaced(player, target);
                }
            }
        }
        if ((match != null || kitEdits.containsKey(player.getUUID())
                || guis.isInBetting(player.getUUID()))
                && isBackpack(player.getItemInHand(hand))) {
            player.sendSystemMessage(Component.literal("[Duel] Backpacks cannot be used here.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        if (kitEdits.containsKey(player.getUUID())) return InteractionResult.FAIL;
        return InteractionResult.PASS;
    }

    public boolean onSignUse(ServerPlayer player, BlockPos pos) {
        MinecraftServer server = player.level().getServer();
        if (server == null) return false;
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before using duel signs.").withStyle(ChatFormatting.RED), true);
            return true;
        }
        return queues.onSignClick(server, player, pos);
    }

    public boolean addQueueSign(MinecraftServer server, ServerPlayer player, BlockPos pos, String queueName) {
        return queues.addSign(server, player, pos, queueName);
    }

    public boolean removeQueueSign(MinecraftServer server, ServerPlayer player, BlockPos pos) {
        return queues.removeSign(server, player, pos);
    }

    public void updateQueueSigns(MinecraftServer server) {
        queues.updateSigns(server);
    }

    // ==================================================================
    // Queries used by Wave 2/mod integration
    // ==================================================================

    public boolean isParticipant(UUID id) {
        DuelMatch match = fighterMatch.get(id);
        return match != null && match.contains(id);
    }

    public boolean isInActiveDuelOrEdit(UUID id) {
        return fighterMatch.containsKey(id) || spectating.containsKey(id)
                || kitEdits.containsKey(id) || guis.isInBetting(id);
    }

    public boolean areAllies(UUID a, UUID b) {
        DuelMatch match = fighterMatch.get(a);
        if (match != null && match.contains(a) && match.contains(b)) return match.areAllies(a, b);
        return parties.areTeammates(a, b);
    }

    public boolean shouldPreserveRelicLoadout(UUID playerId) {
        DuelMatch match = fighterMatch.get(playerId);
        if (match == null) return false;
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(match.kitId())) return true;
        return match.kit() != null && match.kit().relicKit;
    }

    public boolean isAllowedKit(DuelKit kit) {
        return kit != null && !DuelKitRegistry.OWN_INVENTORY_ID.equals(kit.id);
    }

    public boolean applyKitToPlayer(MinecraftServer server, ServerPlayer player, String kitId) {
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) return false;
        DuelKit kit = kits.getKit(kitId);
        if (kit == null) return false;
        int[] layout = layouts.getLayout(player.getUUID(), kit.id);
        ProgressionGuard.beginInventorySwap(player.getUUID());
        try {
            kits.applyKit(server, player, kit, layout);
            player.inventoryMenu.sendAllDataToRemote();
            player.containerMenu.sendAllDataToRemote();
        } finally {
            ProgressionGuard.endInventorySwap(player.getUUID());
        }
        return true;
    }

    public List<String> availableKitIds() {
        List<String> out = new ArrayList<>();
        for (DuelKit kit : kits.allKits()) {
            if (isAllowedKit(kit)) out.add(kit.id);
        }
        return out;
    }

    public List<String> availableArenaIds() {
        List<String> out = new ArrayList<>();
        for (DuelArenaSpec spec : arenas.allArenas()) {
            if (spec.id != null && !spec.id.isBlank()) out.add(spec.id);
        }
        return out;
    }

    public String arenaDisplayName(String arenaId) {
        if (arenaId == null) return "Any";
        DuelArenaSpec spec = arenas.getArena(arenaId);
        if (spec != null && spec.displayName != null && !spec.displayName.isBlank()) {
            return spec.displayName;
        }
        return prettify(arenaId);
    }

    public int activeMatchCount(String kitId) {
        int count = 0;
        for (DuelMatch match : matches) {
            if (match.phase() != DuelMatch.Phase.FINISHED
                    && (kitId == null || kitId.equals(match.kitId()))) count++;
        }
        return count;
    }

    public int activeMatchCount(String kitId, int teamSize) {
        int count = 0;
        for (DuelMatch match : matches) {
            if (match.phase() == DuelMatch.Phase.FINISHED) continue;
            if (kitId != null && !kitId.equals(match.kitId())) continue;
            if (teamSize > 1 && !match.isPartyDuel()) continue;
            if (teamSize <= 1 && match.isPartyDuel()) continue;
            count++;
        }
        return count;
    }

    // ==================================================================
    // Match startup
    // ==================================================================

    public DuelMatch startMatch(MinecraftServer server, String kitId, boolean rated, boolean party,
                                DuelArenaSlot slot, List<ServerPlayer> teamA, List<ServerPlayer> teamB,
                                String wagerMatchId) {
        return startMatch(server, kitId, rated, party, slot, teamA, teamB, wagerMatchId, false);
    }

    public DuelMatch startMatch(MinecraftServer server, String kitId, boolean rated, boolean party,
                                DuelArenaSlot slot, List<ServerPlayer> teamA, List<ServerPlayer> teamB,
                                String wagerMatchId, boolean bestOfThree) {
        if (server == null || slot == null || teamA == null || teamB == null
                || teamA.isEmpty() || teamB.isEmpty()) {
            if (slot != null) arenas.releaseSlot(server, slot);
            return null;
        }
        Set<UUID> seen = new HashSet<>();
        for (List<ServerPlayer> team : List.of(teamA, teamB)) {
            for (ServerPlayer player : team) {
                if (player == null || player.getUUID() == null || !seen.add(player.getUUID())) {
                    // Duplicate participants (e.g. /duels start @s @s) are invalid.
                    arenas.releaseSlot(server, slot);
                    return null;
                }
                if (!canStartMatch(player)) {
                    arenas.releaseSlot(server, slot);
                    return null;
                }
            }
        }
        boolean ownInv = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId);
        DuelKit resolvedKit = ownInv ? null : kits.getKit(kitId);
        if (ownInv && RelicboundMod.CONFIG != null && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            arenas.releaseSlot(server, slot);
            return null;
        }
        if (!ownInv) {
            if (resolvedKit == null) {
                arenas.releaseSlot(server, slot);
                return null;
            }
            for (List<ServerPlayer> team : List.of(teamA, teamB)) {
                for (ServerPlayer player : team) {
                    if (!hasKitPermission(player, resolvedKit)) {
                        arenas.releaseSlot(server, slot);
                        return null;
                    }
                }
            }
        }
        DuelMatch match = null;
        try {
            match = new DuelMatch(this, server, kitId, rated, party, slot,
                    teamA, teamB, wagerMatchId);
            match.forceBestOfThree(bestOfThree);
            slot.activeMatchId = match.matchId();
            matches.add(match);
            for (ServerPlayer player : teamA) fighterMatch.put(player.getUUID(), match);
            for (ServerPlayer player : teamB) fighterMatch.put(player.getUUID(), match);
            if (!match.start()) {
                match.cancel();
                return null;
            }
            return match;
        } catch (RuntimeException e) {
            RelicboundMod.LOGGER.error("[Duel] Failed to start match", e);
            if (match != null) match.cancel();
            else arenas.releaseSlot(server, slot);
            return null;
        }
    }

    boolean canStartMatch(ServerPlayer player) {
        if (player == null || player.isRemoved() || player.isDeadOrDying()) return false;
        if (!isEnabled()) return false;
        if (isInActiveDuelOrEdit(player.getUUID())) return false;
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) return false;
        if (vault.isVaulted(player.getUUID())) return false;
        return SessionLock.canEnterExclusiveSession(player, false, "a duel") == null;
    }

    public DuelMatch beginWagerMatch(MinecraftServer server, String wagerMatchId, String kitId,
                                     String arenaId, boolean bo3, ServerPlayer a, ServerPlayer b) {
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                ? null : kits.getKitOrDefault(kitId);
        DuelArenaSlot slot = arenas.allocateSlot(server, arenaId, kit);
        if (slot == null) return null;
        return startMatch(server, kitId, false, false, slot,
                List.of(a), List.of(b), wagerMatchId, bo3);
    }

    public void onMatchFinished(DuelMatch match) {
        matches.remove(match);
        for (UUID id : new ArrayList<>(fighterMatch.keySet())) {
            if (fighterMatch.get(id) == match) fighterMatch.remove(id);
        }
        for (UUID id : new ArrayList<>(spectating.keySet())) {
            SpectateSession session = spectating.get(id);
            if (session != null && session.match == match) spectating.remove(id);
        }
    }

    public DuelMatch matchOf(UUID playerId) {
        return fighterMatch.get(playerId);
    }

    /**
     * Sends a message to the participants + spectators of the duel this player
     * is fighting in. Returns false when the player is not in a match, so the
     * caller can fall back to a global broadcast (tournament arena, SMP).
     */
    public boolean broadcastMatchMessage(UUID playerId, Component message) {
        if (playerId == null || message == null) return false;
        DuelMatch match = fighterMatch.get(playerId);
        if (match == null) return false;
        match.broadcast(message);
        return true;
    }

    public List<DuelMatch> activeMatches() {
        return new ArrayList<>(matches);
    }

    // ==================================================================
    // Requests
    // ==================================================================

    public static final class DuelRequest {
        public final UUID senderId;
        public final String senderName;
        public final UUID targetId;
        public final String targetName;
        public final String kitId;
        public final String arenaId;
        public final boolean bo3;
        public final boolean betting;
        public final long createdAt = System.currentTimeMillis();

        DuelRequest(ServerPlayer sender, ServerPlayer target, String kitId,
                    String arenaId, boolean bo3, boolean betting) {
            this.senderId = sender.getUUID();
            this.senderName = sender.getName().getString();
            this.targetId = target.getUUID();
            this.targetName = target.getName().getString();
            this.kitId = kitId;
            this.arenaId = arenaId;
            this.bo3 = bo3;
            this.betting = betting;
        }
    }

    public void sendOrOpenDuel(MinecraftServer server, ServerPlayer sender, String targetName) {
        if (!isEnabled()) {
            sender.sendSystemMessage(Component.literal("[Duel] Duels are disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(sender.getUUID())) {
            sender.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before starting a duel.").withStyle(ChatFormatting.RED));
            return;
        }
        if (targetName == null || targetName.isBlank()) {
            openQueueGui(server, sender);
            return;
        }
        ServerPlayer target = server.getPlayerList().getPlayer(targetName);
        if (target == null) {
            sender.sendSystemMessage(Component.literal("[Duel] Player not online: " + targetName)
                    .withStyle(ChatFormatting.RED));
            return;
        }
        guis.openRequestSettingsGui(this, sender, target);
    }

    public void sendDirectRequest(MinecraftServer server, ServerPlayer sender, String targetName) {
        sendOrOpenDuel(server, sender, targetName);
    }

    public void sendDuelRequest(ServerPlayer sender, UUID targetId, String kitId,
                                String arenaId, boolean bo3, boolean betting) {
        if (sender == null) return;
        MinecraftServer server = sender.level().getServer();
        if (server == null) return;
        if (sender.isDeadOrDying()) {
            sender.sendSystemMessage(Component.literal("[Duel] You cannot duel while dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (!isEnabled()) {
            sender.sendSystemMessage(Component.literal("[Duel] Duels are disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (betting && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelItemBettingEnabled) {
            sender.sendSystemMessage(Component.literal("[Duel] Item betting is disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            sender.sendSystemMessage(Component.literal("[Duel] Own-inventory duels are disabled.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        ServerPlayer target = server.getPlayerList().getPlayer(targetId);
        if (target == null) {
            sender.sendSystemMessage(Component.literal("[Duel] That player is no longer online.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (target.getUUID().equals(sender.getUUID())) {
            sender.sendSystemMessage(Component.literal("[Duel] You cannot duel yourself.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (target.isDeadOrDying()) {
            sender.sendSystemMessage(Component.literal("[Duel] That player is dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (isInActiveDuelOrEdit(sender.getUUID()) || isInActiveDuelOrEdit(target.getUUID())) {
            sender.sendSystemMessage(Component.literal("[Duel] One of you is already busy.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(sender.getUUID())
                || RelicboundMod.TOURNAMENTS.isParticipant(target.getUUID())) {
            sender.sendSystemMessage(Component.literal(
                    "[Duel] One of you is in a tournament.").withStyle(ChatFormatting.RED));
            return;
        }
        if (!stats.acceptsRequests(target.getUUID())) {
            sender.sendSystemMessage(Component.literal("[Duel] " + target.getName().getString()
                    + " is not accepting duel requests.").withStyle(ChatFormatting.RED));
            return;
        }
        if (betting && (parties.getParty(sender.getUUID()) != null
                || parties.getParty(target.getUUID()) != null)) {
            sender.sendSystemMessage(Component.literal("[Duel] Item betting is disabled for party duels.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (betting && (!meetsWagerRequirement(sender.getUUID())
                || !meetsWagerRequirement(target.getUUID()))) {
            sender.sendSystemMessage(Component.literal(
                    "[Duel] Both players need at least " + WAGER_MIN_MATCHES
                            + " completed duels before item betting is enabled.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (!DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) {
            DuelKit kit = kits.getKit(kitId);
            if (kit == null || !hasKitPermission(sender, kit)
                    || !hasKitPermission(target, kit)) {
                sender.sendSystemMessage(Component.literal("[Duel] One of you cannot use that kit.")
                        .withStyle(ChatFormatting.RED));
                return;
            }
            if (arenaId != null && !arenaId.isBlank()) {
                DuelArenaSpec arena = arenas.getArena(arenaId);
                if (arena == null || !kit.isArenaAllowed(arena.id)) {
                    sender.sendSystemMessage(Component.literal(
                            "[Duel] That kit cannot be used in the selected arena.")
                            .withStyle(ChatFormatting.RED));
                    return;
                }
            }
        }
        DuelRequest request = new DuelRequest(sender, target, kitId, arenaId, bo3, betting);
        requests.put(target.getUUID(), request);
        sendRequestMessage(target, request);
        sender.sendSystemMessage(Component.literal("[Duel] Request sent to "
                + target.getName().getString() + ".").withStyle(ChatFormatting.GREEN));
    }

    private void sendRequestMessage(ServerPlayer target, DuelRequest request) {
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(request.kitId)
                ? null : kits.getKitOrDefault(request.kitId);
        String kitName = kit == null ? "Own Inventory" : kit.displayName;
        Component accept = Component.literal("[ACCEPT]")
                .withStyle(style -> style.withColor(ChatFormatting.GREEN)
                        .withBold(true)
                        .withClickEvent(new ClickEvent.RunCommand("/duel accept " + request.senderName))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Accept this duel"))));
        Component deny = Component.literal("[DENY]")
                .withStyle(style -> style.withColor(ChatFormatting.RED)
                        .withBold(true)
                        .withClickEvent(new ClickEvent.RunCommand("/duel deny " + request.senderName))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Decline this duel"))));
        target.sendSystemMessage(Component.literal(request.senderName + " challenges you: " + kitName
                        + (request.bo3 ? " (Bo3)" : " (Bo1)")
                        + (request.betting ? " — Winner Takes All!" : ""))
                .withStyle(ChatFormatting.GOLD));
        target.sendSystemMessage(Component.literal(" ")
                .append(accept).append(Component.literal("  ")).append(deny));
        target.sendSystemMessage(Component.literal("[Duel] Request expires in 60s.")
                .withStyle(ChatFormatting.DARK_GRAY));
    }

    public boolean acceptDuel(MinecraftServer server, ServerPlayer target, String senderNameOrNull) {
        if (server == null || target == null) return false;
        if (target.isDeadOrDying()) {
            target.sendSystemMessage(Component.literal("[Duel] You cannot duel while dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelRequest request = requests.get(target.getUUID());
        if (request == null || System.currentTimeMillis() - request.createdAt > REQUEST_TTL_MILLIS) {
            target.sendSystemMessage(Component.literal("[Duel] No pending duel request.")
                    .withStyle(ChatFormatting.RED));
            if (request != null) requests.remove(target.getUUID());
            return false;
        }
        if (senderNameOrNull != null && !senderNameOrNull.equalsIgnoreCase(request.senderName)) {
            target.sendSystemMessage(Component.literal("[Duel] That request is no longer valid.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        ServerPlayer sender = server.getPlayerList().getPlayer(request.senderId);
        if (sender == null) {
            requests.remove(target.getUUID());
            target.sendSystemMessage(Component.literal("[Duel] The challenger went offline.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        requests.remove(target.getUUID());
        if (sender.isDeadOrDying()) {
            target.sendSystemMessage(Component.literal("[Duel] The challenger is dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (isInActiveDuelOrEdit(sender.getUUID()) || isInActiveDuelOrEdit(target.getUUID())
                || vault.isVaulted(sender.getUUID()) || vault.isVaulted(target.getUUID())) {
            target.sendSystemMessage(Component.literal("[Duel] One of you is already busy.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String targetDeny = SessionLock.canEnterExclusiveSession(target, false, "a duel");
        if (targetDeny != null) {
            target.sendSystemMessage(Component.literal("[Duel] " + targetDeny)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String senderDeny = SessionLock.canEnterExclusiveSession(sender, false, "a duel");
        if (senderDeny != null) {
            String msg = "[Duel] " + senderDeny;
            target.sendSystemMessage(Component.literal(msg).withStyle(ChatFormatting.RED));
            sender.sendSystemMessage(Component.literal(msg).withStyle(ChatFormatting.RED));
            return false;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(sender.getUUID())
                || RelicboundMod.TOURNAMENTS.isParticipant(target.getUUID())) {
            target.sendSystemMessage(Component.literal(
                    "[Duel] One of you is in a tournament.").withStyle(ChatFormatting.RED));
            return false;
        }
        boolean ownInventory = DuelKitRegistry.OWN_INVENTORY_ID.equals(request.kitId);
        if (ownInventory && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            target.sendSystemMessage(Component.literal("[Duel] Own-inventory duels are disabled.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelKit kit = null;
        if (!ownInventory) {
            kit = kits.getKit(request.kitId);
            if (kit == null) {
                target.sendSystemMessage(Component.literal("[Duel] That kit no longer exists.")
                        .withStyle(ChatFormatting.RED));
                return false;
            }
            if (!hasKitPermission(sender, kit) || !hasKitPermission(target, kit)) {
                target.sendSystemMessage(Component.literal("[Duel] One of you cannot use that kit.")
                        .withStyle(ChatFormatting.RED));
                return false;
            }
        }
        if (request.betting && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelItemBettingEnabled) {
            target.sendSystemMessage(Component.literal("[Duel] Item betting is disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (request.betting && (parties.getParty(sender.getUUID()) != null
                || parties.getParty(target.getUUID()) != null)) {
            target.sendSystemMessage(Component.literal("[Duel] Item betting is disabled for party duels.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (request.betting && (!meetsWagerRequirement(sender.getUUID())
                || !meetsWagerRequirement(target.getUUID()))) {
            target.sendSystemMessage(Component.literal(
                    "[Duel] Both players need at least " + WAGER_MIN_MATCHES
                            + " completed duels before item betting is enabled.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (request.betting) {
            guis.openBettingGui(this, sender, target, request.kitId, request.arenaId, request.bo3);
            return true;
        }
        DuelArenaSlot slot = arenas.allocateSlot(server, request.arenaId, kit);
        if (slot == null) {
            target.sendSystemMessage(Component.literal("[Duel] No arena is available right now.")
                    .withStyle(ChatFormatting.RED));
            sender.sendSystemMessage(Component.literal("[Duel] No arena is available right now.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelMatch match = startMatch(server, request.kitId, false, false, slot,
                List.of(sender), List.of(target), null, request.bo3);
        if (match == null) {
            target.sendSystemMessage(Component.literal("[Duel] Could not start the duel.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        return true;
    }

    public boolean denyDuel(MinecraftServer server, ServerPlayer target, String senderNameOrNull) {
        DuelRequest request = requests.get(target.getUUID());
        if (request == null) return false;
        if (senderNameOrNull != null && !senderNameOrNull.equalsIgnoreCase(request.senderName)) return false;
        requests.remove(target.getUUID());
        ServerPlayer sender = server.getPlayerList().getPlayer(request.senderId);
        target.sendSystemMessage(Component.literal("[Duel] Request denied.").withStyle(ChatFormatting.YELLOW));
        if (sender != null) {
            sender.sendSystemMessage(Component.literal("[Duel] " + target.getName().getString()
                    + " denied your request.").withStyle(ChatFormatting.YELLOW));
        }
        return true;
    }

    public void previewIncomingRequest(MinecraftServer server, ServerPlayer player) {
        DuelRequest request = requests.get(player.getUUID());
        if (request == null) {
            player.sendSystemMessage(Component.literal("[Duel] No pending request.")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(request.kitId)
                ? null : kits.getKitOrDefault(request.kitId);
        player.sendSystemMessage(Component.literal("=== Incoming Duel ===")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        player.sendSystemMessage(Component.literal("From: " + request.senderName).withStyle(ChatFormatting.AQUA));
        player.sendSystemMessage(Component.literal("Kit: " + (kit == null ? "Own Inventory" : kit.displayName))
                .withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal("Arena: " + arenaDisplayName(request.arenaId))
                .withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal("Rounds: " + (request.bo3 ? "Best of 3" : "Single"))
                .withStyle(ChatFormatting.GRAY));
        player.sendSystemMessage(Component.literal("Betting: " + (request.betting ? "Winner Takes All" : "None"))
                .withStyle(ChatFormatting.GRAY));
    }

    public void toggleRequests(MinecraftServer server, ServerPlayer player) {
        stats.getOrCreate(player.getUUID(), player.getName().getString());
        boolean accepts = stats.toggleRequests(player.getUUID());
        stats.save(server);
        player.sendSystemMessage(Component.literal("[Duel] Requests " + (accepts ? "enabled" : "disabled") + ".")
                .withStyle(accepts ? ChatFormatting.GREEN : ChatFormatting.YELLOW));
    }

    public void forfeit(MinecraftServer server, ServerPlayer player) {
        if (kitEdits.containsKey(player.getUUID())) {
            restoreFromEdit(player);
            KitEditSession session = kitEdits.remove(player.getUUID());
            releaseKitEditChamber(server, session);
            guis.cancelAllFor(player.getUUID());
            player.sendSystemMessage(Component.literal(
                    "[Duel] Left the kit editor; your inventory was restored.")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }
        DuelMatch match = fighterMatch.get(player.getUUID());
        if (match != null) {
            match.forfeit(player);
            DuelMatch.Fighter fighter = match.fighter(player.getUUID());
            if (fighter != null && fighter.left) fighterMatch.remove(player.getUUID());
            return;
        }
        if (spectating.containsKey(player.getUUID())) {
            stopSpectating(server, player);
            return;
        }
        player.sendSystemMessage(Component.literal("[Duel] You are not in a duel.")
                .withStyle(ChatFormatting.GRAY));
    }

    public void openPostMatchInventory(MinecraftServer server, ServerPlayer player, String snapshotId) {
        guis.openInventoryViewerGui(this, player, snapshotId);
    }

    public void openPostMatchInventory(ServerPlayer player, String snapshotId) {
        openPostMatchInventory(player.level().getServer(), player, snapshotId);
    }

    public boolean onPlayerWouldDie(MinecraftServer server, ServerPlayer player) {
        return onPlayerWouldDie(server, player, null);
    }

    // ==================================================================
    // Queues / parties
    // ==================================================================

    public void openQueueGui(MinecraftServer server, ServerPlayer player) {
        if (!isEnabled()) {
            player.sendSystemMessage(Component.literal("[Duel] Duels are disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before queueing.").withStyle(ChatFormatting.RED));
            return;
        }
        guis.openQueueSelectGui(this, player);
    }

    public boolean joinQueue(MinecraftServer server, ServerPlayer player, String queueName) {
        return queues.joinQueue(server, player, queueName);
    }

    public boolean leaveQueue(MinecraftServer server, ServerPlayer player, String queueNameOrNull) {
        return queues.leaveQueue(server, player, queueNameOrNull);
    }

    public boolean canJoinQueue(ServerPlayer player, String kitId, int teamSize) {
        if (player == null) return false;
        if (player.isDeadOrDying()) {
            player.sendSystemMessage(Component.literal("[Duel] You cannot queue while dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!isEnabled()) {
            player.sendSystemMessage(Component.literal("[Duel] Duels are disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before queueing.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (isInActiveDuelOrEdit(player.getUUID()) || vault.isVaulted(player.getUUID())) {
            player.sendSystemMessage(Component.literal("[Duel] You are already in a duel or editor.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String sessionDenial = SessionLock.canEnterExclusiveSession(player, false, "the duel queue");
        if (sessionDenial != null) {
            player.sendSystemMessage(Component.literal("[Duel] " + sessionDenial)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            player.sendSystemMessage(Component.literal("[Duel] Own-inventory queues are disabled.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) {
            DuelKit kit = kits.getKit(kitId);
            if (kit == null) {
                player.sendSystemMessage(Component.literal("[Duel] That queue's kit is missing.")
                        .withStyle(ChatFormatting.RED));
                return false;
            }
            if (!hasKitPermission(player, kit)) {
                player.sendSystemMessage(Component.literal("[Duel] You do not have permission for this kit.")
                        .withStyle(ChatFormatting.RED));
                return false;
            }
        }
        return true;
    }

    public boolean canJoinQueueSilently(ServerPlayer player, String kitId) {
        if (player == null || player.isDeadOrDying() || player.isRemoved()) return false;
        if (!isEnabled()) return false;
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) return false;
        if (isInActiveDuelOrEdit(player.getUUID()) || vault.isVaulted(player.getUUID())) return false;
        if (SessionLock.canEnterExclusiveSession(player, false, "the duel queue") != null) return false;
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) return false;
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) return true;
        DuelKit kit = kits.getKit(kitId);
        return kit != null && hasKitPermission(player, kit);
    }

    /** True when the player has completed enough duels to wager items. */
    public boolean meetsWagerRequirement(UUID playerId) {
        if (playerId == null) return false;
        DuelStatsStore.PlayerStats statsRecord = stats.getStats(playerId);
        return statsRecord != null && statsRecord.totalMatches() >= WAGER_MIN_MATCHES;
    }

    static boolean hasKitPermission(ServerPlayer player, DuelKit kit) {
        if (player == null || kit == null) return false;
        String permission = kit.usePermission;
        if (permission == null || permission.isBlank()) return true;
        if (permission.contains("admin")) {
            return player.permissions().hasPermission(
                    net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)
                    || player.level().getServer() != null
                    && player.level().getServer().getPlayerList().isOp(player.nameAndId());
        }
        // Non-admin nodes must be checked through an installed permissions
        // provider (LuckPerms or Fabric Permissions API) via reflection. When
        // no provider confirms the node, deny rather than silently allowing it.
        Boolean checked = checkPermissionNode(player, permission);
        return checked != null && checked;
    }

    private static Boolean checkPermissionNode(ServerPlayer player, String node) {
        // 1) LuckPerms, if present.
        try {
            Class<?> providerClass = Class.forName("net.luckperms.api.LuckPermsProvider");
            Object luckPerms = providerClass.getMethod("get").invoke(null);
            if (luckPerms != null) {
                Object userManager = luckPerms.getClass().getMethod("getUserManager")
                        .invoke(luckPerms);
                Object futureOrUser = userManager.getClass()
                        .getMethod("getUser", UUID.class)
                        .invoke(userManager, player.getUUID());
                Object user = unwrapLuckPermsUser(futureOrUser);
                if (user != null) {
                    Object cachedData = user.getClass().getMethod("getCachedData").invoke(user);
                    Object permissionData = cachedData.getClass()
                            .getMethod("getPermissionData").invoke(cachedData);
                    Object tristate = permissionData.getClass()
                            .getMethod("checkPermission", String.class)
                            .invoke(permissionData, node);
                    if (tristate != null) {
                        Method asBoolean = tristate.getClass().getMethod("asBoolean");
                        Object result = asBoolean.invoke(tristate);
                        if (result instanceof Boolean b) return b;
                    }
                }
            }
        } catch (Throwable ignored) {
            // LuckPerms not installed or API version differs.
        }
        // 2) Fabric Permissions API via the player's PermissionContextOwner.
        try {
            Identifier id = Identifier.tryParse(
                    node.contains(":") ? node : "relicbound:" + node);
            if (id != null) {
                Class<?> ownerClass = Class.forName(
                        "net.fabricmc.fabric.api.permission.v1.PermissionContextOwner");
                Method check = ownerClass.getMethod("checkPermission",
                        Identifier.class, boolean.class);
                if (ownerClass.isInstance(player)) {
                    Object result = check.invoke(player, id, false);
                    if (result instanceof Boolean b) return b;
                }
            }
        } catch (Throwable ignored) {
            // Fabric Permissions API unavailable.
        }
        return null;
    }

    private static Object unwrapLuckPermsUser(Object futureOrUser) {
        if (futureOrUser == null) return null;
        if (futureOrUser instanceof java.util.Optional<?> optional) {
            return optional.orElse(null);
        }
        if (futureOrUser instanceof java.util.concurrent.CompletableFuture<?> future) {
            Object value = future.getNow(null);
            if (value instanceof java.util.Optional<?> optional) return optional.orElse(null);
            return value;
        }
        if (futureOrUser instanceof java.util.concurrent.Future<?> future) {
            try {
                Object value = future.get(50, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (value instanceof java.util.Optional<?> optional) return optional.orElse(null);
                return value;
            } catch (Throwable ignored) {
                return null;
            }
        }
        return futureOrUser;
    }

    public boolean partyInvite(MinecraftServer server, ServerPlayer leader, String targetName) {
        ServerPlayer target = server.getPlayerList().getPlayer(targetName);
        if (target == null) return false;
        return parties.invite(server, leader, target);
    }

    public boolean partyAccept(MinecraftServer server, ServerPlayer target, String leaderNameOrNull) {
        return parties.accept(server, target, leaderNameOrNull);
    }

    public boolean partyLeave(MinecraftServer server, ServerPlayer player) {
        boolean left = parties.leave(server, player);
        if (left && player != null) {
            // Leaving a party must also remove the player from any queue they
            // were in so their old party/team queue never strands.
            queues.leaveQueue(server, player, null);
        }
        return left;
    }

    public boolean partyKick(MinecraftServer server, ServerPlayer leader, String targetName) {
        return parties.kick(server, leader, targetName);
    }

    public boolean partyTransfer(MinecraftServer server, ServerPlayer leader, String targetName) {
        return parties.transfer(server, leader, targetName);
    }

    public boolean partyDisband(MinecraftServer server, ServerPlayer leader) {
        return parties.disband(server, leader);
    }

    public boolean partyToggleFriendlyFire(ServerPlayer leader) {
        return parties.toggleFriendlyFire(leader);
    }

    public boolean partyToggleInvites(ServerPlayer player) {
        return parties.toggleInvites(player);
    }

    // ==================================================================
    // Spectating
    // ==================================================================

    private static final class SpectateSession {
        final DuelMatch match;
        SpectateSession(DuelMatch match) { this.match = match; }
    }

    public boolean spectate(MinecraftServer server, ServerPlayer player, String targetNameOrNull) {
        if (player == null) return false;
        if (player.isDeadOrDying()) {
            player.sendSystemMessage(Component.literal("[Duel] You cannot spectate while dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before spectating.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (spectating.containsKey(player.getUUID())) {
            stopSpectating(server, player);
            return true;
        }
        if (isInActiveDuelOrEdit(player.getUUID()) || vault.isVaulted(player.getUUID())) {
            player.sendSystemMessage(Component.literal("[Duel] You cannot spectate right now.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String denial = SessionLock.canEnterExclusiveSession(player, false, "spectating a duel");
        if (denial != null) {
            player.sendSystemMessage(Component.literal("[Duel] " + denial)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelMatch selected = null;
        if (targetNameOrNull != null && !targetNameOrNull.isBlank()) {
            for (DuelMatch match : matches) {
                for (UUID id : fighterMatch.keySet()) {
                    if (fighterMatch.get(id) != match) continue;
                    ServerPlayer fighter = server.getPlayerList().getPlayer(id);
                    if (fighter != null && fighter.getName().getString().equalsIgnoreCase(targetNameOrNull)) {
                        selected = match;
                        break;
                    }
                }
                if (selected != null) break;
            }
        } else {
            for (DuelMatch match : matches) {
                if (match.phase() != DuelMatch.Phase.FINISHED) {
                    selected = match;
                    break;
                }
            }
        }
        if (selected == null) {
            player.sendSystemMessage(Component.literal("[Duel] No active duel to spectate.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!selected.addSpectator(player)) {
            player.sendSystemMessage(Component.literal("[Duel] Could not start spectating.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        spectating.put(player.getUUID(), new SpectateSession(selected));
        return true;
    }

    public boolean stopSpectating(MinecraftServer server, ServerPlayer player) {
        SpectateSession session = spectating.remove(player.getUUID());
        if (session == null) return false;
        session.match.removeSpectator(player);
        player.sendSystemMessage(Component.literal("[Duel] Spectating stopped.").withStyle(ChatFormatting.YELLOW));
        return true;
    }

    public boolean isSpectating(UUID playerId) {
        return spectating.containsKey(playerId);
    }

    /** Command-layer guard: spectators may only use /spec and /duel leave. */
    public boolean canUseCommand(ServerPlayer player, String commandRoot) {
        if (!spectating.containsKey(player.getUUID())) return true;
        return "spec".equals(commandRoot) || "duel".equals(commandRoot)
                || "duels".equals(commandRoot);
    }

    private void tickSpectators(MinecraftServer server) {
        for (UUID id : new ArrayList<>(spectating.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) {
                spectating.remove(id);
                continue;
            }
            SpectateSession session = spectating.get(id);
            if (session == null || session.match.phase() == DuelMatch.Phase.FINISHED) {
                spectating.remove(id);
                continue;
            }
            if (player.gameMode() != GameType.SPECTATOR) player.setGameMode(GameType.SPECTATOR);
        }
    }

    // ==================================================================
    // Per-player kit layout editor
    // ==================================================================

    private static final class KitEditSession {
        final String kitId;
        final List<ItemStack> base;
        final Vec3 anchor;
        final int baseY;
        final long startedAtTick;
        final int chamberIndex;
        final int offsetX;
        KitEditSession(String kitId, List<ItemStack> base, Vec3 anchor, int baseY,
                       long startedAtTick, int chamberIndex, int offsetX) {
            this.kitId = kitId;
            this.base = base;
            this.anchor = anchor;
            this.baseY = baseY;
            this.startedAtTick = startedAtTick;
            this.chamberIndex = chamberIndex;
            this.offsetX = offsetX;
        }
    }

    public boolean startKitEdit(MinecraftServer server, ServerPlayer player, String kitId) {
        if (server == null || player == null) return false;
        if (player.isDeadOrDying()) {
            player.sendSystemMessage(Component.literal("[Duel] You cannot edit a kit while dead or dying.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!isEnabled()) {
            player.sendSystemMessage(Component.literal("[Duel] Duels are disabled on this server.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] Finish your tournament before editing a kit.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)) {
            player.sendSystemMessage(Component.literal("[Duel] Own-inventory kits have no editable layout.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (kitEdits.containsKey(player.getUUID())) {
            player.sendSystemMessage(Component.literal(
                    "[Duel] You are already editing a kit — run /kit save or /kit cancel first.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (isInActiveDuelOrEdit(player.getUUID()) || vault.isVaulted(player.getUUID())) {
            player.sendSystemMessage(Component.literal("[Duel] Finish your current duel first.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        String denial = SessionLock.canEnterExclusiveSession(player, false, "the kit editor");
        if (denial != null) {
            player.sendSystemMessage(Component.literal("[Duel] " + denial)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelKit kit = kits.getKit(kitId);
        if (kit == null || !hasKitPermission(player, kit)) {
            player.sendSystemMessage(Component.literal("[Duel] Unknown kit: " + kitId)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!vault.backupPlayerAndClear(server, player)) {
            player.sendSystemMessage(Component.literal("[Duel] Could not snapshot your inventory; try again.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        KitEditDestination destination = resolveKitEditDestination(server);
        if (destination == null) {
            restoreVaultWithSwap(server, player);
            player.sendSystemMessage(Component.literal("[Duel] Could not resolve a kit editor dimension.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        int chamberIndex = allocateKitEditChamberIndex();
        int offsetX = chamberIndex * KIT_EDIT_CHAMBER_STRIDE_X;
        ensureKitEditVoidChamber(destination.level(), destination.baseY(), offsetX);
        UUID playerId = player.getUUID();
        ItemStack[] rawKit = kits.resolveKitItems(server, kit);
        List<ItemStack> base = new ArrayList<>(DuelKit.SLOT_COUNT);
        for (int i = 0; i < DuelKit.SLOT_COUNT; i++) {
            base.add(i < rawKit.length ? rawKit[i].copy() : ItemStack.EMPTY);
        }
        // Applying a kit mutates the live inventory; mark it programmatic so no
        // advancement/recipe/stat trigger fires from the temporary gear.
        ProgressionGuard.beginInventorySwap(playerId);
        try {
            kits.applyKit(server, player, kit, layouts.getLayout(playerId, kit.id));
            player.inventoryMenu.sendAllDataToRemote();
            player.containerMenu.sendAllDataToRemote();
            kitEdits.put(playerId, new KitEditSession(kit.id, base,
                    new Vec3(kitEditCenterX(offsetX), destination.baseY() + 1.0,
                            KIT_EDIT_CENTER_Z),
                    destination.baseY(), server.getTickCount(), chamberIndex, offsetX));
        } finally {
            ProgressionGuard.endInventorySwap(playerId);
        }
        player.setGameMode(GameType.SURVIVAL);
        player.setHealth(player.getMaxHealth());
        player.getFoodData().setFoodLevel(20);
        player.getFoodData().setSaturation(5.0f);
        player.removeAllEffects();
        player.clearFire();
        player.setRemainingFireTicks(0);
        teleportToKitEditChamber(player, destination, offsetX);
        player.sendSystemMessage(Component.literal(
                "[Duel] Kit editor: rearrange items, then /kit save (or /kit cancel to exit, /kit reset to reset).")
                .withStyle(ChatFormatting.AQUA));
        return true;
    }

    private int allocateKitEditChamberIndex() {
        Set<Integer> used = new HashSet<>();
        for (KitEditSession session : kitEdits.values()) {
            if (session != null) used.add(session.chamberIndex);
        }
        int index = 0;
        while (used.contains(index)) index++;
        return index;
    }

    public boolean saveKitEdit(MinecraftServer server, ServerPlayer player) {
        KitEditSession session = kitEdits.get(player.getUUID());
        if (session == null) {
            player.sendSystemMessage(Component.literal("[Duel] You are not editing a kit.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        List<ItemStack> edited = snapshotInventory(player);
        if (!sameMultiset(session.base, edited)) {
            String diff = describeKitDiff(session.base, edited);
            player.sendSystemMessage(Component.literal("[Duel] Kit contents changed"
                            + (diff.isBlank() ? "" : " (" + diff + ")")
                            + " — run /kit cancel to exit without saving, or /kit reset to reset the layout and exit.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        int[] permutation = DuelLayoutStore.computePermutationFromEdited(
                session.base.toArray(ItemStack[]::new), edited.toArray(ItemStack[]::new));
        if (permutation == null) {
            player.sendSystemMessage(Component.literal("[Duel] Could not compute a valid layout.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        layouts.saveLayout(server, player.getUUID(), session.kitId, permutation);
        kitEdits.remove(player.getUUID());
        releaseKitEditChamber(server, session);
        restoreVaultWithSwap(server, player);
        player.sendSystemMessage(Component.literal("[Duel] Kit layout saved.").withStyle(ChatFormatting.GREEN));
        return true;
    }

    public boolean resetKitEdit(MinecraftServer server, ServerPlayer player, String kitIdOrNull) {
        KitEditSession session = kitEdits.get(player.getUUID());
        String kitId = kitIdOrNull != null ? kitIdOrNull : session == null ? null : session.kitId;
        if (kitId == null) {
            player.sendSystemMessage(Component.literal("[Duel] Specify a kit to reset.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        layouts.resetLayout(server, player.getUUID(), kitId);
        if (session != null) {
            forgetKitEditSession(kitEdits, player.getUUID());
            releaseKitEditChamber(server, session);
            guis.cancelAllFor(player.getUUID());
            restoreFromEdit(player);
        }
        player.sendSystemMessage(Component.literal("[Duel] Layout reset for " + kitId + ".")
                .withStyle(ChatFormatting.YELLOW));
        return true;
    }

    /** Leaves the kit editor without saving and restores the vaulted inventory. */
    public boolean cancelKitEdit(MinecraftServer server, ServerPlayer player) {
        if (player == null) return false;
        KitEditSession session = kitEdits.get(player.getUUID());
        if (session == null) {
            player.sendSystemMessage(Component.literal("[Duel] You are not editing a kit.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        forgetKitEditSession(kitEdits, player.getUUID());
        releaseKitEditChamber(server, session);
        guis.cancelAllFor(player.getUUID());
        restoreFromEdit(player);
        player.sendSystemMessage(Component.literal(
                        "[Duel] Exited kit editor without saving — inventory restored.")
                .withStyle(ChatFormatting.YELLOW));
        return true;
    }

    public boolean isInKitEdit(ServerPlayer player) {
        return player != null && kitEdits.containsKey(player.getUUID());
    }

    private void restoreFromEdit(ServerPlayer player) {
        if (vault.isVaulted(player.getUUID())) {
            restoreVaultWithSwap(player.level().getServer(), player);
        }
    }

    /**
     * Clears transient combat state and restores the vault while marking the
     * inventory mutation as programmatic. Wrapping the restore is what stops
     * diamond/netherite gear from popping advancement toasts or recipes.
     */
    private void restoreVaultWithSwap(MinecraftServer server, ServerPlayer player) {
        if (server == null || player == null) return;
        prepareForVaultRestore(player);
        ProgressionGuard.beginInventorySwap(player.getUUID());
        try {
            vault.restorePlayer(server, player);
        } finally {
            ProgressionGuard.endInventorySwap(player.getUUID());
        }
    }

    private static void prepareForVaultRestore(ServerPlayer player) {
        // Strip relic tradeoff attributes first: the relic that granted them is
        // about to leave the player's inventory, so the modifier must not leak
        // into the restored state (or survive a cancelled kit edit).
        if (RelicboundMod.RELICS != null) {
            RelicboundMod.RELICS.clearTradeoffModifiers(player);
        }
        player.removeAllEffects();
        player.clearFire();
        player.setRemainingFireTicks(0);
        GrimExemption.grant(player);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
    }

    private void tickKitEdits(MinecraftServer server) {
        long now = server.getTickCount();
        KitEditDestination destination = resolveKitEditDestination(server);
        for (UUID id : new ArrayList<>(kitEdits.keySet())) {
            ServerPlayer player = server.getPlayerList().getPlayer(id);
            if (player == null) {
                KitEditSession removed = kitEdits.remove(id);
                releaseKitEditChamber(server, removed);
                continue;
            }
            KitEditSession session = kitEdits.get(id);
            if (session == null) continue;
            int baseY = destination == null ? session.baseY : destination.baseY();
            boolean wrongLevel = destination != null && player.level() != destination.level();
            if (wrongLevel || !isInsideKitEditChamber(player.getX(), player.getY(), player.getZ(),
                    baseY, session.offsetX)) {
                if (destination != null) {
                    teleportToKitEditChamber(player, destination, session.offsetX);
                } else {
                    GrimExemption.grant(player);
                    player.teleportTo((ServerLevel) player.level(), session.anchor.x, session.anchor.y,
                            session.anchor.z, Set.of(), player.getYRot(), player.getXRot(), false);
                    player.resetFallDistance();
                }
            }
            if (player.gameMode() != GameType.SURVIVAL) player.setGameMode(GameType.SURVIVAL);
            if (!(player.containerMenu instanceof InventoryMenu)) player.closeContainer();
            if (player.getHealth() < player.getMaxHealth()) player.setHealth(player.getMaxHealth());
            if (player.getFoodData().getFoodLevel() < 20) player.getFoodData().setFoodLevel(20);
            if (player.getFoodData().getSaturationLevel() < 5.0f) {
                player.getFoodData().setSaturation(5.0f);
            }
            // The editor is a sterile chamber: no potion/fire state may leak
            // into the kit preview or be carried back out.
            if (!player.getActiveEffects().isEmpty()) player.removeAllEffects();
            player.clearFire();
            player.setRemainingFireTicks(0);

            // Recover only gear this editor actually dropped (for example after
            // a full-inventory drop), never arbitrary ground items another
            // player or the world left nearby. Vanilla pickup is cancelled by
            // KitEditItemPickupMixin; this loop covers the same session and
            // then keeps the chamber completely clean.
            int elapsedTicks = (int) Math.max(0L, now - session.startedAtTick);
            List<ItemStack> currentInventory = snapshotInventory(player);
            AABB box = kitEditChamberBox(baseY, session.offsetX);
            for (ItemEntity item : player.level().getEntitiesOfClass(ItemEntity.class, box)) {
                // Never touch a stack another editor owns; its own session loop
                // is responsible for recovery or cleanup.
                if (item.getOwner() != null && item.getOwner() != player) continue;
                if (item.getOwner() == player) {
                    ItemStack stack = item.getItem().copy();
                    if (shouldRecoverDroppedKitStack(session.base, currentInventory, stack,
                            item.getAge(), elapsedTicks)) {
                        int missing = missingBaselineCount(session.base, currentInventory, stack);
                        int recoverCount = Math.min(missing, stack.getCount());
                        ItemStack toAdd = stack.copy();
                        toAdd.setCount(recoverCount);
                        int before = toAdd.getCount();
                        boolean fullyAdded = player.getInventory().add(toAdd);
                        int moved = before - toAdd.getCount();
                        if (moved > 0) {
                            if (fullyAdded) {
                                item.discard();
                            } else {
                                stack.setCount(stack.getCount() - moved);
                                if (stack.isEmpty()) item.discard();
                                else item.setItem(stack);
                            }
                            currentInventory = snapshotInventory(player);
                        }
                    }
                }
                if (!item.isRemoved()
                        && missingBaselineCount(session.base, snapshotInventory(player),
                        item.getItem()) <= 0) {
                    // Foreign/extra ground stack: keep the void chamber empty.
                    item.discard();
                }
            }
        }
    }

    /**
     * Isolated 9x6x9 kit-edit chamber at {@code (-1000, baseY, -1000)}.
     *
     * <p>The parkour dimension uses {@code baseY = 128} (chunk -63/-63), which
     * is far away from every parkour map. A stripped test runtime without
     * {@code relicbound:parkour} falls back to the overworld at {@code y = 260}
     * so the shell is above normal terrain.</p>
     */
    public void ensureKitEditVoidChamber(ServerLevel level) {
        ensureKitEditVoidChamber(level, KIT_EDIT_CHAMBER_BASE_Y, 0);
    }

    public void ensureKitEditVoidChamber(ServerLevel level, int baseY) {
        ensureKitEditVoidChamber(level, baseY, 0);
    }

    public void ensureKitEditVoidChamber(ServerLevel level, int baseY, int offsetX) {
        if (level == null) return;
        String cacheKey = chamberCacheKey(level, baseY, offsetX);
        if (!builtKitEditChambers.add(cacheKey)) {
            return;
        }
        if (!isKitEditDimension(level)) {
            // Overworld fallback: snapshot the real world blocks before the
            // temporary chamber overwrites them so they can be restored on exit.
            String snapshotKey = chamberSnapshotKey(level, baseY, offsetX);
            if (!fallbackChamberSnapshots.containsKey(snapshotKey)) {
                Map<BlockPos, BlockState> snapshot = new LinkedHashMap<>();
                for (int x = KIT_EDIT_MIN_XZ + offsetX; x <= KIT_EDIT_MAX_XZ + offsetX; x++) {
                    for (int z = KIT_EDIT_MIN_XZ; z <= KIT_EDIT_MAX_XZ; z++) {
                        for (int y = baseY; y <= baseY + KIT_EDIT_WALL_HEIGHT; y++) {
                            BlockPos pos = new BlockPos(x, y, z);
                            snapshot.put(pos, level.getBlockState(pos));
                        }
                    }
                }
                fallbackChamberSnapshots.put(snapshotKey, snapshot);
            }
        }
        BlockState floor = Blocks.SMOOTH_QUARTZ.defaultBlockState();
        BlockState cornerMarker = Blocks.SEA_LANTERN.defaultBlockState();
        BlockState wall = Blocks.BARRIER.defaultBlockState();
        BlockState air = Blocks.AIR.defaultBlockState();
        int minX = KIT_EDIT_MIN_XZ + offsetX;
        int maxX = KIT_EDIT_MAX_XZ + offsetX;
        for (int x = minX; x <= maxX; x++) {
            int localX = x - offsetX;
            for (int z = KIT_EDIT_MIN_XZ; z <= KIT_EDIT_MAX_XZ; z++) {
                boolean corner = (localX == KIT_EDIT_MIN_XZ || localX == KIT_EDIT_MAX_XZ)
                        && (z == KIT_EDIT_MIN_XZ || z == KIT_EDIT_MAX_XZ);
                level.setBlock(new BlockPos(x, baseY, z), corner ? cornerMarker : floor, 2);
                for (int y = baseY + 1; y <= baseY + KIT_EDIT_WALL_HEIGHT; y++) {
                    boolean perimeter = localX == KIT_EDIT_MIN_XZ || localX == KIT_EDIT_MAX_XZ
                            || z == KIT_EDIT_MIN_XZ || z == KIT_EDIT_MAX_XZ;
                    boolean roof = y == baseY + KIT_EDIT_WALL_HEIGHT;
                    level.setBlock(new BlockPos(x, y, z), perimeter || roof ? wall : air, 2);
                }
            }
        }
        clearKitEditChamberItems(level, baseY, offsetX);
    }

    private static boolean isKitEditDimension(ServerLevel level) {
        return level != null && KIT_EDIT_DIMENSION_ID.equals(
                level.dimension().identifier().toString());
    }

    private static String chamberCacheKey(ServerLevel level, int baseY, int offsetX) {
        return level.dimension().identifier() + "@" + baseY + "@" + offsetX;
    }

    private static String chamberSnapshotKey(ServerLevel level, int baseY, int offsetX) {
        return level.dimension().identifier() + "@" + baseY + "@" + offsetX;
    }

    private void releaseKitEditChamber(MinecraftServer server, KitEditSession session) {
        if (server == null || session == null) return;
        KitEditDestination destination = resolveKitEditDestination(server);
        if (destination == null) return;
        String snapshotKey = chamberSnapshotKey(destination.level(), destination.baseY(),
                session.offsetX);
        Map<BlockPos, BlockState> snapshot = fallbackChamberSnapshots.remove(snapshotKey);
        if (snapshot == null) return;
        ServerLevel level = destination.level();
        List<Map.Entry<BlockPos, BlockState>> entries = new ArrayList<>(snapshot.entrySet());
        entries.sort(Comparator.comparingInt(
                (Map.Entry<BlockPos, BlockState> e) -> e.getKey().getY()).reversed());
        for (Map.Entry<BlockPos, BlockState> entry : entries) {
            BlockState state = entry.getValue();
            level.setBlock(entry.getKey(), state == null ? Blocks.AIR.defaultBlockState() : state, 2);
        }
        clearKitEditChamberItems(level, destination.baseY(), session.offsetX);
        builtKitEditChambers.remove(chamberCacheKey(level, destination.baseY(), session.offsetX));
    }

    private static void clearKitEditChamberItems(ServerLevel level, int baseY, int offsetX) {
        if (level == null) return;
        for (ItemEntity item : level.getEntitiesOfClass(ItemEntity.class,
                kitEditChamberBox(baseY, offsetX))) {
            item.discard();
        }
    }

    private static AABB kitEditChamberBox(int baseY) {
        return kitEditChamberBox(baseY, 0);
    }

    private static AABB kitEditChamberBox(int baseY, int offsetX) {
        return new AABB(KIT_EDIT_INNER_MIN_XZ - 1.0 + offsetX, baseY + 0.5,
                KIT_EDIT_INNER_MIN_XZ - 1.0,
                KIT_EDIT_INNER_MAX_XZ + 1.0 + offsetX, baseY + KIT_EDIT_WALL_HEIGHT + 0.5,
                KIT_EDIT_INNER_MAX_XZ + 1.0);
    }

    private static double kitEditCenterX(int offsetX) {
        return KIT_EDIT_CENTER_X + offsetX;
    }

    private static void teleportToKitEditChamber(ServerPlayer player, KitEditDestination destination) {
        teleportToKitEditChamber(player, destination, 0);
    }

    private static void teleportToKitEditChamber(ServerPlayer player, KitEditDestination destination,
                                                 int offsetX) {
        if (player == null || destination == null) return;
        GrimExemption.grant(player);
        player.teleportTo(destination.level(), kitEditCenterX(offsetX), destination.baseY() + 1.0,
                KIT_EDIT_CENTER_Z, Set.of(), player.getYRot(), player.getXRot(), false);
        player.resetFallDistance();
    }

    /** Pure chamber-bound predicate (unit-tested without a server). */
    static boolean isInsideKitEditChamber(double x, double y, double z, int baseY) {
        return isInsideKitEditChamber(x, y, z, baseY, 0);
    }

    static boolean isInsideKitEditChamber(double x, double y, double z, int baseY, int offsetX) {
        return x >= KIT_EDIT_INNER_MIN_XZ + offsetX && x <= KIT_EDIT_INNER_MAX_XZ + offsetX
                && y >= baseY + 0.5 && y <= baseY + KIT_EDIT_WALL_HEIGHT
                && z >= KIT_EDIT_INNER_MIN_XZ && z <= KIT_EDIT_INNER_MAX_XZ;
    }

    private static KitEditDestination resolveKitEditDestination(MinecraftServer server) {
        if (server == null) return null;
        Identifier dimensionId = Identifier.tryParse(KIT_EDIT_DIMENSION_ID);
        ResourceKey<Level> key = ResourceKey.create(Registries.DIMENSION, dimensionId);
        ServerLevel parkour = server.getLevel(key);
        if (parkour != null) {
            return new KitEditDestination(parkour, KIT_EDIT_CHAMBER_BASE_Y);
        }
        return new KitEditDestination(server.overworld(), KIT_EDIT_FALLBACK_BASE_Y);
    }

    private record KitEditDestination(ServerLevel level, int baseY) {
    }

    // ==================================================================
    // Stats / top
    // ==================================================================

    public void showStats(MinecraftServer server, ServerPlayer viewer, ServerPlayer target) {
        ServerPlayer subject = target == null ? viewer : target;
        stats.getOrCreate(subject.getUUID(), subject.getName().getString());
        viewer.sendSystemMessage(Component.literal("=== Duel Stats: " + subject.getName().getString() + " ===")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        viewer.sendSystemMessage(Component.literal(" • Overall: "
                        + stats.getGlobalRating(subject.getUUID()) + " Elo")
                .withStyle(ChatFormatting.AQUA));
        List<String> kitIds = new ArrayList<>(availableKitIds());
        kitIds.add(DuelKitRegistry.OWN_INVENTORY_ID);
        for (String kitId : kitIds) {
            int rating = stats.getRating(subject.getUUID(), kitId);
            String placement = stats.placementBadge(subject.getUUID(), kitId);
            viewer.sendSystemMessage(Component.literal(" • " + prettify(kitId) + ": " + rating + " Elo"
                            + (placement == null ? "" : " — " + placement))
                    .withStyle(ChatFormatting.AQUA));
        }
        DuelStatsStore.PlayerStats record = stats.getStats(subject.getUUID());
        if (record != null) {
            viewer.sendSystemMessage(Component.literal("Record: " + record.wins + "W/"
                            + record.losses + "L • Streak " + record.currentStreak
                            + " (best " + record.bestStreak + ")")
                    .withStyle(ChatFormatting.GREEN));
        }
        viewer.sendSystemMessage(Component.literal("Requests: "
                        + (stats.acceptsRequests(subject.getUUID()) ? "enabled" : "disabled"))
                .withStyle(ChatFormatting.GRAY));
    }

    public void showTop(MinecraftServer server, ServerPlayer viewer, String mode) {
        String key = mode == null || mode.isBlank() ? "wins" : mode.toLowerCase(Locale.ROOT);
        if ("kit".equals(key)) key = "sword";
        List<DuelStatsStore.PlayerStats> entries;
        String title;
        if ("losses".equals(key)) {
            entries = stats.topByLosses(10);
            title = "Top Losses";
        } else if ("wins".equals(key)) {
            entries = stats.topByWins(10);
            title = "Top Wins";
        } else {
            entries = stats.topByRating(key, 10);
            title = "Top " + prettify(key) + " Elo";
        }
        viewer.sendSystemMessage(Component.literal("=== " + title + " ===")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        if (entries == null || entries.isEmpty()) {
            viewer.sendSystemMessage(Component.literal("No matches recorded yet.")
                    .withStyle(ChatFormatting.GRAY));
            return;
        }
        int index = 1;
        for (DuelStatsStore.PlayerStats entry : entries) {
            int rating = stats.getRating(entry.uuid, key);
            StringBuilder line = new StringBuilder("#").append(index).append(" ")
                    .append(entry.name == null || entry.name.isBlank() ? "?" : entry.name);
            if (!"wins".equals(key) && !"losses".equals(key)) {
                line.append(" — ").append(rating).append(" Elo");
            }
            line.append(" — ").append(entry.wins).append("W/").append(entry.losses).append("L");
            viewer.sendSystemMessage(Component.literal(line.toString())
                    .withStyle(index == 1 ? ChatFormatting.GOLD : ChatFormatting.GRAY));
            index++;
        }
    }

    // ==================================================================
    // Server-less convenience overloads for command handlers
    // ==================================================================

    public void sendOrOpenDuel(ServerPlayer sender, String targetName) {
        sendOrOpenDuel(sender.level().getServer(), sender, targetName);
    }

    public void sendDirectRequest(ServerPlayer sender, String targetName) {
        sendDirectRequest(sender.level().getServer(), sender, targetName);
    }

    public boolean acceptDuel(ServerPlayer target, String senderNameOrNull) {
        return acceptDuel(target.level().getServer(), target, senderNameOrNull);
    }

    public boolean denyDuel(ServerPlayer target, String senderNameOrNull) {
        return denyDuel(target.level().getServer(), target, senderNameOrNull);
    }

    public void forfeit(ServerPlayer player) {
        forfeit(player.level().getServer(), player);
    }

    public void previewIncomingRequest(ServerPlayer player) {
        previewIncomingRequest(player.level().getServer(), player);
    }

    public void toggleRequests(ServerPlayer player) {
        toggleRequests(player.level().getServer(), player);
    }

    public boolean joinQueue(ServerPlayer player, String queueName) {
        return joinQueue(player.level().getServer(), player, queueName);
    }

    public boolean leaveQueue(ServerPlayer player, String queueNameOrNull) {
        return leaveQueue(player.level().getServer(), player, queueNameOrNull);
    }

    public void openQueueGui(ServerPlayer player) {
        openQueueGui(player.level().getServer(), player);
    }

    public boolean spectate(ServerPlayer player, String targetNameOrNull) {
        return spectate(player.level().getServer(), player, targetNameOrNull);
    }

    public boolean stopSpectating(ServerPlayer player) {
        return stopSpectating(player.level().getServer(), player);
    }

    public boolean startKitEdit(ServerPlayer player, String kitId) {
        return startKitEdit(player.level().getServer(), player, kitId);
    }

    public boolean saveKitEdit(ServerPlayer player) {
        return saveKitEdit(player.level().getServer(), player);
    }

    public boolean resetKitEdit(ServerPlayer player, String kitIdOrNull) {
        return resetKitEdit(player.level().getServer(), player, kitIdOrNull);
    }

    public boolean cancelKitEdit(ServerPlayer player) {
        return cancelKitEdit(player.level().getServer(), player);
    }

    public void showStats(ServerPlayer viewer) {
        showStats(viewer.level().getServer(), viewer, viewer);
    }

    public void showStats(ServerPlayer viewer, ServerPlayer target) {
        showStats(viewer.level().getServer(), viewer, target);
    }

    public void showTop(ServerPlayer viewer, String mode) {
        showTop(viewer.level().getServer(), viewer, mode);
    }

    public void showTop(MinecraftServer server, ServerPlayer viewer, String mode, String kitIdOrNull) {
        showTop(server, viewer, kitIdOrNull != null && !kitIdOrNull.isBlank() ? kitIdOrNull : mode);
    }

    public boolean partyInvite(ServerPlayer leader, String targetName) {
        return partyInvite(leader.level().getServer(), leader, targetName);
    }

    public boolean partyAccept(ServerPlayer target, String leaderNameOrNull) {
        return partyAccept(target.level().getServer(), target, leaderNameOrNull);
    }

    public boolean partyLeave(ServerPlayer player) {
        return partyLeave(player.level().getServer(), player);
    }

    public boolean partyKick(ServerPlayer leader, String targetName) {
        return partyKick(leader.level().getServer(), leader, targetName);
    }

    public boolean partyTransfer(ServerPlayer leader, String targetName) {
        return partyTransfer(leader.level().getServer(), leader, targetName);
    }

    public boolean partyDisband(ServerPlayer leader) {
        return partyDisband(leader.level().getServer(), leader);
    }

    // ==================================================================
    // Snapshot cache
    // ==================================================================

    public void cacheSnapshot(DuelMatch.PostMatchSnapshot snapshot) {
        snapshots.put(snapshot.id, snapshot);
    }

    public DuelMatch.PostMatchSnapshot snapshot(String id) {
        DuelMatch.PostMatchSnapshot snapshot = snapshots.get(id);
        if (snapshot == null) return null;
        if (System.currentTimeMillis() - snapshot.capturedAt > SNAPSHOT_TTL_MILLIS) {
            snapshots.remove(id);
            return null;
        }
        return snapshot;
    }

    private void cleanupSnapshots() {
        long now = System.currentTimeMillis();
        snapshots.values().removeIf(s -> now - s.capturedAt > SNAPSHOT_TTL_MILLIS);
    }

    // ==================================================================
    // Helpers
    // ==================================================================

    private void tickRequests(MinecraftServer server) {
        long now = System.currentTimeMillis();
        for (UUID id : new ArrayList<>(requests.keySet())) {
            DuelRequest request = requests.get(id);
            if (request == null || now - request.createdAt > REQUEST_TTL_MILLIS
                    || server.getPlayerList().getPlayer(request.senderId) == null
                    || server.getPlayerList().getPlayer(id) == null) {
                requests.remove(id);
            }
        }
    }

    private static List<ItemStack> snapshotInventory(ServerPlayer player) {
        int slots = Math.min(player.getInventory().getContainerSize(), DuelKit.SLOT_COUNT);
        List<ItemStack> items = new ArrayList<>(DuelKit.SLOT_COUNT);
        for (int i = 0; i < slots; i++) {
            items.add(player.getInventory().getItem(i).copy());
        }
        while (items.size() < DuelKit.SLOT_COUNT) items.add(ItemStack.EMPTY);
        return items;
    }

    private static boolean sameMultiset(List<ItemStack> base, List<ItemStack> edited) {
        List<ItemStack> pool = new ArrayList<>();
        for (ItemStack stack : base) if (!stack.isEmpty()) pool.add(stack.copy());
        for (ItemStack stack : edited) {
            if (stack.isEmpty()) continue;
            boolean found = false;
            for (int i = 0; i < pool.size(); i++) {
                ItemStack candidate = pool.get(i);
                if (RelicUidIdentity.sameStackIgnoringUid(candidate, stack)) {
                    pool.remove(i);
                    found = true;
                    break;
                }
            }
            if (!found) return false;
        }
        return pool.isEmpty();
    }

    /**
     * Counts how many copies of {@code stack}'s item are still missing from
     * {@code current} when compared with the editor's {@code base} kit. Pure so
     * the pickup-recovery filter can be unit tested without a live server.
     */
    static int missingBaselineCount(List<ItemStack> base, List<ItemStack> current, ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0;
        return missingBaselineCount(base, current, stack,
                RelicUidIdentity::sameItemSameComponentsIgnoringUid, ItemStack::getCount);
    }

    /**
     * Registry-free core of {@link #missingBaselineCount(List, List, ItemStack)}.
     * Tests exercise this with a tiny value type so they never need to bootstrap
     * Minecraft's item registry.
     */
    static <T> int missingBaselineCount(List<T> base, List<T> current, T stack,
                                        java.util.function.BiPredicate<T, T> sameItem,
                                        java.util.function.ToIntFunction<T> countOf) {
        if (stack == null || base == null || sameItem == null || countOf == null) return 0;
        int baseline = 0;
        for (T candidate : base) {
            if (candidate != null && sameItem.test(candidate, stack)) {
                baseline += Math.max(0, countOf.applyAsInt(candidate));
            }
        }
        int present = 0;
        if (current != null) {
            for (T candidate : current) {
                if (candidate != null && sameItem.test(candidate, stack)) {
                    present += Math.max(0, countOf.applyAsInt(candidate));
                }
            }
        }
        return Math.max(0, baseline - present);
    }

    /**
     * True only for a stack the editor is allowed to vacuum back up: it must
     * have been dropped after this edit session began and must still be
     * missing from the player's current inventory relative to the kit base.
     * Foreign/extra stacks (for example a pre-existing ground item or a stack
     * the player never had) are rejected.
     */
    static boolean shouldRecoverDroppedKitStack(List<ItemStack> base, List<ItemStack> current,
                                                ItemStack dropped, int itemAgeTicks,
                                                int sessionElapsedTicks) {
        if (dropped == null || dropped.isEmpty()) return false;
        return shouldRecoverDroppedKitStack(base, current, dropped, itemAgeTicks,
                sessionElapsedTicks, RelicUidIdentity::sameItemSameComponentsIgnoringUid,
                ItemStack::getCount);
    }

    /** Registry-free core of {@link #shouldRecoverDroppedKitStack(List, List, ItemStack, int, int)}. */
    static <T> boolean shouldRecoverDroppedKitStack(List<T> base, List<T> current, T dropped,
                                                    int itemAgeTicks, int sessionElapsedTicks,
                                                    java.util.function.BiPredicate<T, T> sameItem,
                                                    java.util.function.ToIntFunction<T> countOf) {
        if (dropped == null) return false;
        if (sessionElapsedTicks < 0 || itemAgeTicks < 0 || itemAgeTicks > sessionElapsedTicks) {
            return false;
        }
        return missingBaselineCount(base, current, dropped, sameItem, countOf) > 0;
    }

    /** Removes one player's edit session; shared by reset/cancel/disconnect paths. */
    static boolean forgetKitEditSession(Map<UUID, ?> edits, UUID playerId) {
        return edits != null && playerId != null && edits.remove(playerId) != null;
    }

    /** Short human-readable diff used by /kit save when the multiset changed. */
    static String describeKitDiff(List<ItemStack> base, List<ItemStack> edited) {
        Map<String, Integer> baseline = new LinkedHashMap<>();
        Map<String, Integer> current = new LinkedHashMap<>();
        for (ItemStack stack : base) {
            if (stack.isEmpty()) continue;
            baseline.merge(stack.getHoverName().getString(), stack.getCount(), Integer::sum);
        }
        for (ItemStack stack : edited) {
            if (stack.isEmpty()) continue;
            current.merge(stack.getHoverName().getString(), stack.getCount(), Integer::sum);
        }
        Set<String> names = new LinkedHashSet<>(baseline.keySet());
        names.addAll(current.keySet());
        List<String> parts = new ArrayList<>();
        for (String name : names) {
            int diff = current.getOrDefault(name, 0) - baseline.getOrDefault(name, 0);
            if (diff > 0) parts.add("extra " + name + " x" + diff);
            else if (diff < 0) parts.add("missing " + name + " x" + (-diff));
        }
        return String.join(", ", parts);
    }

    private static boolean isBackpack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && ("travelersbackpack".equals(id.getNamespace()) || id.getPath().contains("backpack"));
    }

    private static String prettify(String id) {
        if (id == null) return "?";
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(id)) return "Own Inventory";
        String[] parts = id.split("[_\\-:]");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.isEmpty() ? id : out.toString();
    }

    // Small reflection adapters keep DuelManager decoupled from the exact
    // presentation types used by Wave 1's arena/leaderboard records.


    /** Comma-separated kit ids for command suggestions. */
    public String kitSuggestionHint() {
        return String.join(", ", availableKitIds());
    }

    /** Used by /duel status and diagnostics. */
    public String describeState() {
        return "matches=" + matches.size()
                + ", queued=" + queues.allQueues().stream().mapToInt(q -> queues.queuedCount(q.name)).sum()
                + ", editors=" + kitEdits.size()
                + ", spectators=" + spectating.size()
                + ", snapshots=" + snapshots.size();
    }

    /** Kept for API symmetry with the other Wave 3 features. */
    public Set<String> queuedQueueNames() {
        Set<String> out = new LinkedHashSet<>();
        for (DuelQueueManager.QueueConfig queue : queues.allQueues()) {
            if (queues.queuedCount(queue.name) > 0) out.add(queue.name);
        }
        return out;
    }

    /** Visible for Wave 2's `/duel _inv` command. */
    public boolean showSnapshot(MinecraftServer server, ServerPlayer player, String snapshotId) {
        if (snapshot(snapshotId) == null) return false;
        guis.openInventoryViewerGui(this, player, snapshotId);
        return true;
    }

    /** Admin `/duels reload`: refuse while a match is live to avoid data races. */
    public boolean reload(MinecraftServer server) {
        if (server == null || hasActiveMatches() || !kitEdits.isEmpty() || !spectating.isEmpty()
                || queues.hasQueuedPlayers() || guis.hasActiveBetting()) {
            return false;
        }
        // Flush pending stats before reloading them so no recent match is lost.
        stats.saveNow(server);
        kits.load(server);
        layouts.load(server);
        stats.load(server);
        arenas.load(server);
        queues.load(server);
        return true;
    }

    /**
     * `/relics selftest` block: kits, arena specs / 8-slot pool and a pure
     * vault escrow round-trip. Never touches live player state.
     */
    public String selfTest() {
        try {
            int kitCount = kits.allKits().size();
            boolean hasCoreKits = kits.getKit("sword") != null
                    && kits.getKit("iron") != null
                    && kits.getKit("relics") != null;
            int arenaCount = arenas.allArenas().size();
            boolean arenaSpecsOk = DuelArenaPool.MAX_SLOTS == 8 && arenaCount > 0;
            for (DuelArenaSpec spec : arenas.allArenas()) {
                if (spec == null || spec.id == null || spec.sizeX <= 0
                        || spec.sizeY <= 0 || spec.sizeZ <= 0) {
                    arenaSpecsOk = false;
                    break;
                }
            }

            UUID a = new UUID(1L, 1L);
            UUID b = new UUID(2L, 2L);
            DuelVault.WagerState state = new DuelVault.WagerState();
            DuelVault.escrowWagerState(state, "selftest", a.toString(), List.of("item-a"),
                    b.toString(), List.of("item-b"));
            List<String> won = DuelVault.payoutWagerState(state, "selftest", a);
            boolean payoutOk = won.equals(List.of("item-a", "item-b"))
                    && DuelVault.pendingPayoutsFor(state, a).equals(List.of("item-a", "item-b"))
                    && DuelVault.pendingPayoutsFor(state, b).isEmpty()
                    && state.escrows.isEmpty();
            List<String> delivered = DuelVault.takePendingPayouts(state, a);
            boolean cleared = delivered.equals(List.of("item-a", "item-b"))
                    && DuelVault.takePendingPayouts(state, a).isEmpty();

            DuelVault.WagerState refundState = new DuelVault.WagerState();
            DuelVault.escrowWagerState(refundState, "refund", a.toString(), List.of("x"),
                    b.toString(), List.of("y"));
            boolean refundOk = DuelVault.refundWagerState(refundState, "refund")
                    && refundState.escrows.isEmpty()
                    && DuelVault.pendingPayoutsFor(refundState, a).equals(List.of("x"))
                    && DuelVault.pendingPayoutsFor(refundState, b).equals(List.of("y"))
                    && !DuelVault.refundWagerState(refundState, "refund")
                    && DuelVault.pendingPayoutsFor(refundState, a).equals(List.of("x"))
                    && DuelVault.pendingPayoutsFor(refundState, b).equals(List.of("y"));

            boolean ok = kitCount >= 10 && hasCoreKits && arenaSpecsOk && payoutOk && cleared && refundOk;
            return (ok ? "PASS" : "FAIL") + " duel kits=" + kitCount
                    + " (sword/iron/relics=" + hasCoreKits + ")"
                    + ", arenas=" + arenaCount + " pool=" + DuelArenaPool.MAX_SLOTS
                    + " specs=" + arenaSpecsOk
                    + ", wager escrow=" + (payoutOk && cleared && refundOk);
        } catch (RuntimeException e) {
            return "FAIL duel self-test (" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : ": " + e.getMessage()) + ")";
        }
    }

}
