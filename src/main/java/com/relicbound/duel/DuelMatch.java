package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.GrimExemption;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One live duel instance: a 1v1 or a party NvN match on an allocated arena
 * slot.
 *
 * <p>The match owns the full lifecycle (countdown, fighting, celebration,
 * cleanup) and is deliberately ignored by the rest of the mod except through
 * {@link DuelManager}. Every player who enters a duel is first written to
 * {@link DuelVault}; the vault restore is always completed before any wager is
 * paid out, so a won item can never be clobbered by a restore.</p>
 */
public final class DuelMatch {

    public enum Phase { COUNTDOWN, FIGHTING, ENDGAME, FINISHED }

    private static final int START_COUNTDOWN_TICKS = 5 * 20;
    private static final int ROUND_COUNTDOWN_TICKS = 3 * 20;
    private static final int ENDGAME_TICKS = 5 * 20;
    /** Safety valve for a stalled match; defaults to the configured 5 minutes. */
    private static final int MATCH_TIMEOUT_TICKS = 20 * 60 * 20;

    private static int startCountdownSeconds() {
        return RelicboundMod.CONFIG == null ? 5
                : Math.max(1, Math.min(30, RelicboundMod.CONFIG.duelCountdownSeconds));
    }

    private static int matchTimeoutTicks() {
        int seconds = RelicboundMod.CONFIG == null ? 300
                : Math.max(30, Math.min(3600, RelicboundMod.CONFIG.duelMaxDurationSeconds));
        return seconds * 20;
    }

    private final DuelManager manager;
    private final MinecraftServer server;
    private final String kitId;
    private final DuelKit kit;
    private final boolean ownInventory;
    private final boolean rated;
    private final boolean partyDuel;
    private final DuelArenaSlot slot;
    private final String wagerMatchId;
    private final String matchId = UUID.randomUUID().toString();

    private final List<Fighter> fighters = new ArrayList<>();
    private final List<ServerPlayer> spectators = new ArrayList<>();
    private final Set<UUID> fighterIds = new LinkedHashSet<>();
    private final List<PostMatchSnapshot> snapshots = new ArrayList<>();

    private Phase phase = Phase.COUNTDOWN;
    private long phaseEndTick;
    private long fightStartTick;
    private int round = 1;
    private int roundWinsA;
    private int roundWinsB;
    private int countdownShown = -1;
    private int winnerTeam = -1;
    private boolean started;
    private boolean restored;
    private boolean released;
    private boolean snapshotsCaptured;
    private boolean bestOfThree;
    private long lastHungerTopUp;

    public DuelMatch(DuelManager manager, MinecraftServer server, String kitId, boolean rated,
                     boolean partyDuel, DuelArenaSlot slot,
                     List<ServerPlayer> teamA, List<ServerPlayer> teamB, String wagerMatchId) {
        this.manager = manager;
        this.server = server;
        this.kitId = kitId;
        this.kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId)
                ? null
                : manager.kits.getKitOrDefault(kitId);
        this.ownInventory = DuelKitRegistry.OWN_INVENTORY_ID.equals(kitId);
        this.rated = rated;
        this.partyDuel = partyDuel || teamA.size() > 1 || teamB.size() > 1;
        this.slot = slot;
        this.wagerMatchId = wagerMatchId;
        this.bestOfThree = kit != null && kit.hasCharacteristic(DuelCharacteristic.ROUNDS3);
        int index = 0;
        for (ServerPlayer p : teamA) {
            fighters.add(new Fighter(p, 0, index++, spawnFor(0, index - 1)));
            fighterIds.add(p.getUUID());
        }
        index = 0;
        for (ServerPlayer p : teamB) {
            fighters.add(new Fighter(p, 1, index++, spawnFor(1, index - 1)));
            fighterIds.add(p.getUUID());
        }
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    public boolean start() {
        if (started) return true;
        started = true;
        List<Fighter> backedUp = new ArrayList<>();
        try {
            for (Fighter fighter : fighters) {
                ServerPlayer player = online(fighter);
                if (player == null || player.isDeadOrDying() || player.isRemoved()) {
                    throw new IllegalStateException("fighter unavailable: " + fighterName(fighter));
                }
                // Own-inventory duels snapshot the player's real gear BEFORE the
                // vault clears it, then hand out a disposable clone for the match.
                fighter.ownGear = cloneInventory(player);
                if (!manager.vault.backupPlayerAndClear(server, player)) {
                    throw new IllegalStateException("vault snapshot failed for "
                            + player.getName().getString());
                }
                backedUp.add(fighter);
                prepareForRound(fighter);
                ServerPlayer live = online(fighter);
                if (live != null) {
                    GrimExemption.grant(live);
                    fighter.lastHealth = live.getHealth();
                }
            }
        } catch (RuntimeException e) {
            RelicboundMod.LOGGER.error("[Duel] Aborting match start: {}", e.getMessage());
            for (Fighter fighter : backedUp) {
                ServerPlayer live = online(fighter);
                if (live != null && manager.vault.isVaulted(live.getUUID())) {
                    manager.vault.restorePlayer(server, live);
                }
            }
            phase = Phase.FINISHED;
            return false;
        }
        this.phase = Phase.COUNTDOWN;
        int countdown = startCountdownSeconds();
        this.phaseEndTick = server.getTickCount() + countdown * 20L;
        this.countdownShown = -1;
        broadcastToMatch(Component.literal("Duel: " + kitName() + (rated ? " (Rated)" : ""))
                .withStyle(ChatFormatting.GOLD));
        showCountdown(Math.min(5, countdown));
        return true;
    }

    public void tick() {
        if (phase == Phase.FINISHED) return;
        long now = server.getTickCount();
        switch (phase) {
            case COUNTDOWN -> tickCountdown(now);
            case FIGHTING -> tickFighting(now);
            case ENDGAME -> tickEndgame(now);
            case FINISHED -> { }
        }
    }

    private void tickCountdown(long now) {
        for (Fighter fighter : fighters) {
            if (!fighter.left) freeze(fighter);
        }
        int remaining = Math.max(0, (int) Math.ceil((phaseEndTick - now) / 20.0));
        if (remaining != countdownShown && remaining >= 0 && remaining <= 5) {
            showCountdown(remaining);
        }
        if (now >= phaseEndTick) {
            if (round == 1) fightStartTick = now;
            phase = Phase.FIGHTING;
            for (Fighter fighter : fighters) {
                ServerPlayer p = online(fighter);
                if (p == null || fighter.left) continue;
                p.setHealth(p.getMaxHealth());
                p.getFoodData().setFoodLevel(20);
                p.getFoodData().setSaturation(5.0f);
                GrimExemption.grant(p);
                p.sendSystemMessage(Component.literal("FIGHT!").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
            }
            showTitle(Component.literal("FIGHT!").withStyle(ChatFormatting.RED, ChatFormatting.BOLD),
                    Component.literal(kitName()).withStyle(ChatFormatting.GRAY));
            playSound(SoundEvents.NOTE_BLOCK_PLING.value(), 1.0f, 1.4f);
        }
    }

    private void tickFighting(long now) {
        if (now - fightStartTick > matchTimeoutTicks()) {
            // Timeout: the team with the higher combined health percentage wins.
            finish(higherHealthTeam(), "time");
            return;
        }
        for (Fighter fighter : fighters) {
            if (fighter.eliminated) continue;
            ServerPlayer p = online(fighter);
            if (p == null || p.isRemoved() || !p.isAlive()) {
                eliminateByUuid(fighter.uuid, "died");
                return;
            }
            if (kit != null && kit.hasCharacteristic(DuelCharacteristic.HUNGER)) {
                FoodData food = p.getFoodData();
                if (food.getFoodLevel() < 20) food.setFoodLevel(20);
                if (food.getSaturationLevel() < 5.0f) food.setSaturation(5.0f);
            }
            if (kit != null && kit.hasCharacteristic(DuelCharacteristic.UHC)) {
                denyNaturalRegeneration(fighter);
            }
            if (kit != null && kit.hasCharacteristic(DuelCharacteristic.SUMO)) {
                if (isInSumoKillLiquid(p) || p.getY() < slot.worldSumoKillY()) {
                    eliminateByUuid(fighter.uuid, "sumo");
                    return;
                }
            }
        }
    }

    private void tickEndgame(long now) {
        for (Fighter fighter : fighters) {
            if (!fighter.left) freezeInPlace(fighter);
        }
        if (now % 10 == 0) {
            for (Fighter fighter : fighters) {
                if (fighter.left) continue;
                ServerPlayer p = online(fighter);
                if (p != null && p.isAlive()) {
                    p.setHealth(Math.min(p.getMaxHealth(), p.getHealth() + 1.0f));
                }
            }
        }
        if (now >= phaseEndTick) {
            finishNow();
        }
    }

    private void showCountdown(int seconds) {
        countdownShown = seconds;
        Component title = Component.literal(seconds <= 0 ? "FIGHT!" : String.valueOf(seconds))
                .withStyle(seconds <= 0 ? ChatFormatting.RED : ChatFormatting.GOLD, ChatFormatting.BOLD);
        Component subtitle = Component.literal(kitName()).withStyle(ChatFormatting.GRAY);
        showTitle(title, subtitle);
        if (seconds > 0) {
            playSound(SoundEvents.NOTE_BLOCK_HAT.value(), 0.7f, 1.0f + (5 - seconds) * 0.1f);
        }
    }

    private void showTitle(Component title, Component subtitle) {
        for (Fighter fighter : fighters) {
            if (fighter.left) continue;
            ServerPlayer p = online(fighter);
            if (p == null) continue;
            p.connection.send(new ClientboundSetTitlesAnimationPacket(0, 20, 5));
            p.connection.send(new ClientboundSetTitleTextPacket(title));
            p.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
        }
        for (ServerPlayer spectator : new ArrayList<>(spectators)) {
            ServerPlayer live = server.getPlayerList().getPlayer(spectator.getUUID());
            if (live == null) continue;
            live.connection.send(new ClientboundSetTitlesAnimationPacket(0, 20, 5));
            live.connection.send(new ClientboundSetTitleTextPacket(title));
            live.connection.send(new ClientboundSetSubtitleTextPacket(subtitle));
        }
    }

    private void playSound(net.minecraft.sounds.SoundEvent sound, float volume, float pitch) {
        ServerLevel level = slot.level() != null ? slot.level() : server.overworld();
        Vec3 at = arenaCenter();
        level.playSound(null, at.x, at.y, at.z, sound, SoundSource.PLAYERS, volume, pitch);
    }

    // ------------------------------------------------------------------
    // Round / match resolution
    // ------------------------------------------------------------------

    /**
     * Called from the ALLOW_DEATH hook. Returning {@code true} cancels the real
     * death; the match then either starts the next round or finishes.
     */
    public boolean handleFatal(ServerPlayer victim, net.minecraft.world.damagesource.DamageSource source) {
        Fighter fighter = fighter(victim.getUUID());
        if (fighter == null) return false;
        if (fighter.eliminated) return true;
        if (phase == Phase.COUNTDOWN || phase == Phase.ENDGAME) {
            victim.setHealth(victim.getMaxHealth());
            return true; // never let a countdown/celebration death through
        }
        if (phase != Phase.FIGHTING) return false;

        // Attribute the kill before any reset clears the victim's state.
        if (source != null && source.getEntity() instanceof ServerPlayer killer
                && !killer.getUUID().equals(victim.getUUID())) {
            Fighter killerFighter = fighter(killer.getUUID());
            if (killerFighter != null && killerFighter.team != fighter.team) {
                killerFighter.hits++;
                killerFighter.damageDealt += Math.max(0, victim.getMaxHealth());
                // Genuine enemy round kill: attribute ability-kill copy and the
                // clutch callout. Kill counters stay SMP-only.
                if (RelicboundMod.RELICS != null) {
                    RelicboundMod.RELICS.onPlayerPvpKill(server, killer, victim, true);
                    // Weapon handlers may reward their relic's passive on a duel
                    // elimination (no real death event fires here).
                    RelicboundMod.RELICS.onDuelElimination(killer, victim);
                }
            }
        }
        if (RelicboundMod.RELICS != null) {
            RelicboundMod.RELICS.onPlayerDeath(victim);
        }
        eliminate(victim, "died");
        return true;
    }

    /** A forfeit/disconnect, a ring-out, or a fatal hit. */
    public void eliminate(ServerPlayer victim, String reason) {
        if (victim == null) return;
        eliminateByUuid(victim.getUUID(), reason);
    }

    private void eliminateByUuid(UUID victimId, String reason) {
        Fighter fighter = fighter(victimId);
        if (fighter == null || fighter.eliminated || phase != Phase.FIGHTING) return;
        ServerPlayer victim = online(fighter);
        String victimName = fighterName(fighter);

        fighter.eliminated = true;
        if (RelicboundMod.RELICS != null && victim != null) {
            RelicboundMod.RELICS.onPlayerDeath(victim);
        }
        int winningTeam = fighter.team == 0 ? 1 : 0;
        if (aliveCount(fighter.team) > 0) {
            // A team round does not end until the whole team is out.
            makeEliminatedSpectator(fighter);
            broadcastToMatch(Component.literal(victimName
                            + " was eliminated — their team fights on!")
                    .withStyle(ChatFormatting.YELLOW));
            return;
        }

        if (isRounds3()) {
            if (winningTeam == 0) roundWinsA++; else roundWinsB++;
            String score = roundWinsA + "-" + roundWinsB;
            broadcastToMatch(Component.literal(victimName + " lost round " + round
                            + " (" + score + ")").withStyle(ChatFormatting.YELLOW));
            if (roundWinsA >= 2 || roundWinsB >= 2) {
                finish(winningTeam, reason);
                if (victim != null) victim.setHealth(victim.getMaxHealth());
                return;
            }
            startNextRound();
            return;
        }
        finish(winningTeam, reason);
        // The fatal hit was cancelled; snapshots are already captured at 0 HP,
        // so keep the loser displayable during the 5s celebration.
        if (victim != null) victim.setHealth(victim.getMaxHealth());
    }

    private int aliveCount(int team) {
        int alive = 0;
        for (Fighter fighter : fighters) {
            if (fighter.team == team && !fighter.eliminated) alive++;
        }
        return alive;
    }

    private void makeEliminatedSpectator(Fighter fighter) {
        ServerPlayer p = online(fighter);
        if (p == null) return;
        p.clearFire();
        p.setRemainingFireTicks(0);
        p.resetFallDistance();
        GrimExemption.grant(p);
        p.setDeltaMovement(Vec3.ZERO);
        p.setHealth(p.getMaxHealth());
        p.setGameMode(GameType.SPECTATOR);
        Vec3 point = spectatorPoint();
        p.teleportTo(level(), point.x, point.y, point.z, Set.of(), 0f, 0f, false);
    }

    private void startNextRound() {
        round++;
        phase = Phase.COUNTDOWN;
        phaseEndTick = server.getTickCount() + ROUND_COUNTDOWN_TICKS;
        countdownShown = -1;
        // Undo every block change this round, then clear all projectiles so a
        // pearl or arrow cannot carry into the next round.
        DuelArenaPool.resetRoundChanges(slot.level() != null ? slot.level() : server.overworld(), slot);
        clearProjectiles();
        for (Fighter fighter : fighters) {
            prepareForRound(fighter);
            ServerPlayer live = online(fighter);
            if (live != null) {
                GrimExemption.grant(live);
                fighter.lastHealth = live.getHealth();
            }
        }
        String banner = "Round " + round + "  •  " + roundWinsA + "-" + roundWinsB;
        if (roundWinsA == 1 || roundWinsB == 1) banner += "  •  MATCH POINT";
        broadcastToMatch(Component.literal(banner).withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
        showCountdown(3);
    }

    private void prepareForRound(Fighter fighter) {
        ServerPlayer p = online(fighter);
        if (p == null || fighter.left) {
            fighter.eliminated = true;
            return;
        }
        // Clear any stale relic death/VFX state for every fighter entering a
        // round, including the initial round of the match.
        if (RelicboundMod.RELICS != null) {
            RelicboundMod.RELICS.onPlayerDeath(p);
        }
        fighter.eliminated = false;
        p.clearFire();
        p.setRemainingFireTicks(0);
        p.resetFallDistance();
        GrimExemption.grant(p);
        p.setDeltaMovement(Vec3.ZERO);
        p.setTicksFrozen(0);
        p.removeAllEffects();
        p.setHealth(p.getMaxHealth());
        p.getFoodData().setFoodLevel(20);
        p.getFoodData().setSaturation(5.0f);
        p.setGameMode(GameType.SURVIVAL);
        p.containerMenu.setCarried(ItemStack.EMPTY);
        p.getInventory().clearContent();
        if (ownInventory) {
            giveOwnGearClone(p, fighter.ownGear);
        } else {
            applyServerKit(p);
        }
        teleportToSpawn(p, fighter.spawn);
        p.setHealth(p.getMaxHealth());
    }

    private int higherHealthTeam() {
        double a = 0;
        double b = 0;
        for (Fighter fighter : fighters) {
            if (fighter.eliminated || fighter.left) continue;
            ServerPlayer p = online(fighter);
            if (p == null) continue;
            double pct = p.getMaxHealth() <= 0 ? 0 : p.getHealth() / p.getMaxHealth();
            if (fighter.team == 0) a += pct; else b += pct;
        }
        return a >= b ? 0 : 1;
    }

    /** Enter the 5 second winner celebration. */
    private void finish(int team, String reason) {
        if (phase == Phase.ENDGAME || phase == Phase.FINISHED) return;
        this.winnerTeam = Math.max(0, Math.min(1, team));
        this.phase = Phase.ENDGAME;
        this.phaseEndTick = server.getTickCount() + ENDGAME_TICKS;
        clearProjectiles();
        captureSnapshots();
        Fighter winnerFighter = firstFighterOnTeam(winnerTeam);
        String winnerName = winnerFighter == null
                ? (winnerTeam == 0 ? "Team A" : "Team B") : fighterName(winnerFighter);
        broadcastToMatch(Component.literal(winnerName + " wins the duel!")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        spawnVictoryFireworks();
        playSound(SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, 1.0f, 1.0f);
    }

    /** Restore everyone, then settle wagers/stats exactly once. */
    private void finishNow() {
        if (phase == Phase.FINISHED) return;
        phase = Phase.FINISHED;
        captureSnapshots();
        Fighter winnerFighter = firstFighterOnTeam(winnerTeam);
        UUID winnerId = winnerFighter == null ? null : winnerFighter.uuid;

        // 1) Vault restores first: wager payouts must never be overwritten by
        //    the pre-duel inventory restore.
        restoreEveryone();

        // 2) Wager settlement.
        if (wagerMatchId != null) {
            if (winnerId != null) {
                manager.vault.payoutWager(server, wagerMatchId, winnerId);
            } else {
                manager.vault.refundWager(server, wagerMatchId);
            }
        }

        // 3) Stats and Elo.
        settleStats(winnerId);

        // 4) Clickable post-match inventories (10 minute cache).
        sendSnapshotLinks();

        // 5) Release the arena slot only after everyone is out.
        if (!released) {
            released = true;
            manager.arenas.releaseSlot(server, slot);
        }
        manager.onMatchFinished(this);
    }

    private void sendSnapshotLinks() {
        if (snapshots.isEmpty()) return;
        Component header = Component.literal("Final inventories:")
                .withStyle(ChatFormatting.GRAY);
        broadcastToMatch(header);
        for (PostMatchSnapshot snapshot : snapshots) {
            broadcastToMatch(Component.literal(" • ").append(snapshot.inventoryLink()));
        }
    }

    private void settleStats(UUID winnerId) {
        if (winnerTeam < 0 || winnerId == null) return;
        Fighter winnerFighter = fighter(winnerId);
        if (winnerFighter == null) return;
        ServerPlayer winner = online(winnerFighter);
        Fighter loserFighter = null;
        for (Fighter f : fighters) {
            if (f.team != winnerTeam) {
                loserFighter = f;
                break;
            }
        }
        if (loserFighter == null) return;
        ServerPlayer loser = online(loserFighter);

        long start = fightStartTick == 0 ? server.getTickCount() : fightStartTick;
        int duration = Math.max(1, (int) ((server.getTickCount() - start) / 20));
        float winnerHp = winner != null ? winner.getHealth() : 0.0f;
        for (PostMatchSnapshot snapshot : snapshots) {
            if (snapshot.playerId.equals(winnerId)) {
                winnerHp = snapshot.health;
                break;
            }
        }
        String winnerName = fighterName(winnerFighter);
        String loserName = fighterName(loserFighter);
        try {
            manager.stats.recordMatch(server,
                    winnerId, winnerName,
                    loserFighter.uuid, loserName,
                    kitId, rated, duration, winnerHp);
        } catch (RuntimeException e) {
            RelicboundMod.LOGGER.warn("[Duel] Failed to record match stats: {}", e.getMessage());
        }
    }


    private void captureSnapshots() {
        if (snapshotsCaptured) return;
        snapshotsCaptured = true;
        for (Fighter fighter : fighters) {
            if (fighter.left) continue;
            ServerPlayer p = online(fighter);
            if (p == null) continue;
            PostMatchSnapshot snapshot = PostMatchSnapshot.of(manager, p, fighter.team);
            snapshots.add(snapshot);
            manager.cacheSnapshot(snapshot);
        }
    }

    private void restoreEveryone() {
        if (restored) return;
        restored = true;
        for (Fighter fighter : fighters) {
            ServerPlayer live = online(fighter);
            if (live != null) {
                restoreOnline(live);
            } else {
                restoreOnline(fighter.player);
            }
        }
        for (ServerPlayer spectator : new ArrayList<>(spectators)) {
            ServerPlayer live = server.getPlayerList().getPlayer(spectator.getUUID());
            if (live != null) restoreOnline(live);
        }
        spectators.clear();
        clearProjectiles();
        // Any leftover firework/item entity from the celebration is removed.
        ServerLevel level = slot.level() != null ? slot.level() : server.overworld();
        AABB bounds = arenaBounds();
        for (Entity entity : level.getAllEntities()) {
            if ((entity instanceof FireworkRocketEntity || entity instanceof ItemEntity)
                    && bounds.contains(entity.position())) {
                entity.discard();
            }
        }
    }

    private void restoreOnline(ServerPlayer player) {
        if (player == null) return;
        ServerPlayer online = server.getPlayerList().getPlayer(player.getUUID());
        if (online == null) return; // restored by DuelVault.restoreOnJoin
        try {
            if (manager.vault.isVaulted(online.getUUID())) {
                manager.vault.restorePlayer(server, online);
            }
        } catch (RuntimeException e) {
            RelicboundMod.LOGGER.warn("[Duel] Vault restore failed for {}: {}",
                    online.getName().getString(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Player flow / spectators / forfeits
    // ------------------------------------------------------------------

    public boolean addSpectator(ServerPlayer player) {
        if (player == null || fighterIds.contains(player.getUUID())) return false;
        if (!spectators.contains(player)) {
            if (manager.vault.isVaulted(player.getUUID())) return false;
            if (!manager.vault.backupPlayerAndClear(server, player)) return false;
            spectators.add(player);
        }
        player.setGameMode(GameType.SPECTATOR);
        Vec3 point = spectatorPoint();
        GrimExemption.grant(player);
        player.teleportTo(level(), point.x, point.y, point.z, Set.of(), 0f, 0f, false);
        player.sendSystemMessage(Component.literal("[Duel] Spectating " + kitName()
                + ". Use /spec to stop.").withStyle(ChatFormatting.AQUA));
        return true;
    }

    public void removeSpectator(ServerPlayer player) {
        if (player == null) return;
        UUID id = player.getUUID();
        boolean removed = spectators.removeIf(s -> s.getUUID().equals(id));
        if (removed) {
            ServerPlayer live = server.getPlayerList().getPlayer(id);
            if (live != null && manager.vault.isVaulted(id)) {
                manager.vault.restorePlayer(server, live);
            }
        }
    }

    /** Called on disconnect or /duel leave for a fighter. */
    public void forfeit(ServerPlayer player) {
        if (player == null) return;
        UUID id = player.getUUID();
        ServerPlayer live = server.getPlayerList().getPlayer(id);
        ServerPlayer actor = live != null ? live : player;
        Fighter fighter = fighter(id);
        if (fighter == null) {
            removeSpectator(actor);
            return;
        }
        if (phase == Phase.FINISHED) return;
        String name = live != null ? live.getName().getString() : fighterName(fighter);
        if (fighter.eliminated) {
            // Already out of this round; restore their survival gear and let
            // the rest of the team finish without a second forfeit.
            fighter.left = true;
            restoreOnline(actor);
            broadcastToMatch(Component.literal(name
                    + " left the duel.").withStyle(ChatFormatting.GRAY));
            return;
        }
        int winningTeam = fighter.team == 0 ? 1 : 0;
        broadcastToMatch(Component.literal(name
                + " forfeited the duel.").withStyle(ChatFormatting.RED));
        // A forfeit ends the whole match immediately, even in Bo3. Do not
        // leave a combat logger in the arena for a 5 second celebration.
        finish(winningTeam, "forfeit");
        finishNow();
    }

    /** Abrupt shutdown: put everyone back without awarding anything. */
    public void cancel() {
        if (phase == Phase.FINISHED && released) return;
        phase = Phase.FINISHED;
        restoreEveryone();
        if (wagerMatchId != null) manager.vault.refundWager(server, wagerMatchId);
        if (!released) {
            released = true;
            manager.arenas.releaseSlot(server, slot);
        }
        manager.onMatchFinished(this);
    }

    // ------------------------------------------------------------------
    // Gameplay hooks (called by DuelManager)
    // ------------------------------------------------------------------

    public boolean contains(UUID id) {
        return fighterIds.contains(id);
    }

    public boolean isSpectator(UUID id) {
        for (ServerPlayer p : spectators) if (p.getUUID().equals(id)) return true;
        return false;
    }

    public boolean isFighting() {
        return phase == Phase.FIGHTING;
    }

    public boolean blocksCombat() {
        return phase == Phase.COUNTDOWN || phase == Phase.ENDGAME || phase == Phase.FINISHED;
    }

    public Fighter fighter(UUID id) {
        if (id == null) return null;
        for (Fighter f : fighters) if (f.uuid.equals(id)) return f;
        return null;
    }

    /** Always resolve the live ServerPlayer instance by UUID before acting. */
    private ServerPlayer online(Fighter fighter) {
        if (fighter == null || fighter.uuid == null) return null;
        return server.getPlayerList().getPlayer(fighter.uuid);
    }

    private String fighterName(Fighter fighter) {
        ServerPlayer live = online(fighter);
        if (live != null) return live.getName().getString();
        return fighter != null && fighter.player != null
                ? fighter.player.getName().getString() : "?";
    }

    public boolean areAllies(UUID a, UUID b) {
        Fighter fa = fighter(a);
        Fighter fb = fighter(b);
        return fa != null && fb != null && fa.team == fb.team;
    }

    public boolean canDrinkSoup(ServerPlayer player) {
        if (phase != Phase.FIGHTING || kit == null) return false;
        if (!kit.hasCharacteristic(DuelCharacteristic.SOUP)) return false;
        if (!fighterIds.contains(player.getUUID())) return false;
        return player.getHealth() < player.getMaxHealth();
    }

    /** SOUP: heal 7 and remove the bowl. Returns true when consumed. */
    public boolean consumeSoup(ServerPlayer player) {
        return consumeSoup(player, net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    public boolean consumeSoup(ServerPlayer player, net.minecraft.world.InteractionHand hand) {
        if (!canDrinkSoup(player)) return false;
        ItemStack held = player.getItemInHand(hand);
        if (!held.is(Items.MUSHROOM_STEW)) return false;
        player.setHealth(Math.min(player.getMaxHealth(), player.getHealth() + 7.0f));
        Fighter soupFighter = fighter(player.getUUID());
        if (soupFighter != null) soupFighter.allowedHeal = true;
        if (held.getCount() <= 1) {
            player.setItemInHand(hand, ItemStack.EMPTY);
        } else {
            held.shrink(1);
        }
        player.getFoodData().eat(6, 0.6f);
        player.playSound(SoundEvents.GENERIC_DRINK.value(), 0.8f, 1.0f);
        return true;
    }

    public void onPvpHit(ServerPlayer attacker, ServerPlayer victim, float amount) {
        if (phase != Phase.FIGHTING) return;
        Fighter fa = fighter(attacker.getUUID());
        Fighter fv = fighter(victim.getUUID());
        if (fa == null || fv == null || fa.team == fv.team) return;
        fa.hits++;
        fa.damageDealt += Math.max(0, amount);
        boolean crit = attacker.fallDistance > 0.0f && !attacker.onGround()
                && !attacker.onClimbable() && !attacker.isPassenger();
        if (crit) fa.crits++;
        if (kit != null && kit.hasCharacteristic(DuelCharacteristic.COMBO)) {
            // 1.8-style combo timing: two ticks of invulnerability instead of 20.
            victim.invulnerableTime = 2;
        }
    }

    public float modifyIncomingDamage(ServerPlayer victim, net.minecraft.world.damagesource.DamageSource source,
                                      float amount) {
        if (kit == null || phase != Phase.FIGHTING || source == null) return amount;
        if (source.getEntity() instanceof ServerPlayer attacker
                && !attacker.getUUID().equals(victim.getUUID())) {
            if (kit.hasCharacteristic(DuelCharacteristic.LOKA)) {
                return amount * 1.33f;
            }
        }
        return amount;
    }

    public boolean allowDamage(ServerPlayer victim, net.minecraft.world.damagesource.DamageSource source,
                               float amount) {
        if (!fighterIds.contains(victim.getUUID())) return true;
        if (blocksCombat()) return false;
        if (source == null) return true;
        if (source.getEntity() instanceof ServerPlayer attacker
                && areAllies(victim.getUUID(), attacker.getUUID())) {
            return false;
        }
        if (kit != null && kit.hasCharacteristic(DuelCharacteristic.SUMO)
                && !(source.getEntity() instanceof ServerPlayer)
                && !source.is(net.minecraft.world.damagesource.DamageTypes.LAVA)
                && !source.is(net.minecraft.world.damagesource.DamageTypes.IN_FIRE)) {
            // Sumo ignores fall/environmental damage; water/lava and ring-outs
            // are handled by the tick elimination check.
            return false;
        }
        return true;
    }

    /** Request/betting UI can force Bo3 even when the kit itself is Bo1. */
    public void forceBestOfThree(boolean value) {
        if (value) bestOfThree = true;
    }

    private boolean isRounds3() {
        return bestOfThree;
    }

    public DuelKit kit() { return kit; }
    public String kitId() { return kitId; }
    public String matchId() { return matchId; }
    public boolean isRated() { return rated; }
    public boolean isPartyDuel() { return partyDuel; }
    public Phase phase() { return phase; }
    public DuelArenaSlot slot() { return slot; }
    public List<PostMatchSnapshot> snapshots() { return Collections.unmodifiableList(snapshots); }
    public boolean isParticipant(UUID id) { return fighterIds.contains(id) || isSpectator(id); }
    public String arenaId() { return slot.arenaId(); }
    public int round() { return round; }
    public int roundWinsA() { return roundWinsA; }
    public int roundWinsB() { return roundWinsB; }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private ServerLevel level() {
        return slot.level() != null ? slot.level() : server.overworld();
    }

    private String kitName() {
        return kit == null ? "Own Inventory" : kit.displayName;
    }

    private int countTeam(int team) {
        int count = 0;
        for (Fighter f : fighters) if (f.team == team) count++;
        return count;
    }

    private Fighter firstFighterOnTeam(int team) {
        for (Fighter f : fighters) {
            if (f.team == team && !f.eliminated && !f.left) return f;
        }
        for (Fighter f : fighters) if (f.team == team) return f;
        return null;
    }

    private Vec3 spawnFor(int team, int index) {
        Vec3 base = team == 0 ? slot.spawnA() : slot.spawnB();
        if (base == null) base = arenaCenter();
        // Spread teammates slightly so a party does not spawn inside one block.
        double spread = index * 1.25;
        Vec3 offset = team == 0 ? new Vec3(spread, 0, 0) : new Vec3(-spread, 0, 0);
        return clampToArena(base.add(offset));
    }

    private Vec3 arenaCenter() {
        AABB bounds = arenaBounds();
        return new Vec3((bounds.minX + bounds.maxX) / 2.0,
                (bounds.minY + bounds.maxY) / 2.0,
                (bounds.minZ + bounds.maxZ) / 2.0);
    }

    private Vec3 spectatorPoint() {
        Vec3 point = slot.spectatorSpawn();
        if (point == null) point = arenaCenter().add(0, 6, 0);
        return clampToArena(point);
    }

    private AABB arenaBounds() {
        AABB bounds = slot.bounds();
        if (bounds != null) return bounds;
        Vec3 center = slot.spawnA() != null ? slot.spawnA() : new Vec3(0, 100, 0);
        return new AABB(center.x - 24, center.y - 8, center.z - 24,
                center.x + 24, center.y + 24, center.z + 24);
    }

    private Vec3 clampToArena(Vec3 point) {
        AABB bounds = arenaBounds();
        return new Vec3(
                Math.max(bounds.minX + 0.5, Math.min(bounds.maxX - 0.5, point.x)),
                Math.max(bounds.minY + 0.1, Math.min(bounds.maxY - 0.5, point.y)),
                Math.max(bounds.minZ + 0.5, Math.min(bounds.maxZ - 0.5, point.z)));
    }

    private void teleportToSpawn(ServerPlayer player, Vec3 spawn) {
        GrimExemption.grant(player);
        player.teleportTo(level(), spawn.x, spawn.y, spawn.z, Set.of(), 0f, 0f, false);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
        player.setTicksFrozen(0);
    }

    private void freeze(Fighter fighter) {
        ServerPlayer p = online(fighter);
        if (p == null) return;
        GrimExemption.grant(p);
        p.setDeltaMovement(Vec3.ZERO);
        p.resetFallDistance();
        if (p.position().distanceToSqr(fighter.spawn) > 0.25) {
            teleportToSpawn(p, fighter.spawn);
        }
        if (p.getHealth() < p.getMaxHealth()) p.setHealth(p.getMaxHealth());
    }

    private void freezeInPlace(Fighter fighter) {
        ServerPlayer p = online(fighter);
        if (p == null) return;
        GrimExemption.grant(p);
        p.setDeltaMovement(Vec3.ZERO);
        p.resetFallDistance();
    }

    private boolean isInSumoKillLiquid(ServerPlayer player) {
        if (player.isInWater()) return true;
        if (player.isInLava()) return true;
        return player.level().getBlockState(player.blockPosition()).is(Blocks.WATER)
                || player.level().getBlockState(player.blockPosition()).is(Blocks.LAVA)
                || player.level().getBlockState(player.blockPosition().below()).is(Blocks.WATER)
                || player.level().getBlockState(player.blockPosition().below()).is(Blocks.LAVA);
    }

    private void denyNaturalRegeneration(Fighter fighter) {
        ServerPlayer p = online(fighter);
        if (p == null) return;
        float health = p.getHealth();
        float gained = health - fighter.lastHealth;
        // Natural regeneration is a +1 HP pulse every few seconds. Instant
        // heals (soup/health potions), regeneration effects and golden apples
        // are legitimate UHC heals and must survive this clamp.
        boolean regenerationEffect = p.getEffect(MobEffects.REGENERATION) != null;
        if (!fighter.allowedHeal && !regenerationEffect && gained > 0.0f && gained < 1.5f) {
            p.setHealth(fighter.lastHealth);
            health = fighter.lastHealth;
        }
        fighter.allowedHeal = false;
        fighter.lastHealth = health;
    }

    private void applyServerKit(ServerPlayer player) {
        if (kit == null) return;
        int[] layout = manager.layouts.getLayout(player.getUUID(), kit.id);
        manager.kits.applyKit(server, player, kit, layout);
    }

    private void giveOwnGearClone(ServerPlayer player, List<ItemStack> gear) {
        player.getInventory().clearContent();
        if (gear == null) return;
        int size = Math.min(Math.min(gear.size(), DuelKit.SLOT_COUNT),
                player.getInventory().getContainerSize());
        for (int i = 0; i < size; i++) {
            player.getInventory().setItem(i, gear.get(i).copy());
        }
    }

    private List<ItemStack> cloneInventory(ServerPlayer player) {
        int slots = Math.min(player.getInventory().getContainerSize(), DuelKit.SLOT_COUNT);
        List<ItemStack> copy = new ArrayList<>(DuelKit.SLOT_COUNT);
        for (int i = 0; i < slots; i++) {
            copy.add(player.getInventory().getItem(i).copy());
        }
        while (copy.size() < DuelKit.SLOT_COUNT) copy.add(ItemStack.EMPTY);
        return copy;
    }

    private void clearProjectiles() {
        ServerLevel level = level();
        AABB bounds = arenaBounds().inflate(12.0);
        for (Entity entity : new ArrayList<>(iterableToList(level.getAllEntities()))) {
            if (entity instanceof ThrownEnderpearl pearl
                    && pearl.getOwner() != null
                    && fighterIds.contains(pearl.getOwner().getUUID())) {
                pearl.discard();
                continue;
            }
            if (entity instanceof Projectile && bounds.contains(entity.position())) {
                entity.discard();
            }
        }
    }

    private static List<Entity> iterableToList(Iterable<Entity> iterable) {
        List<Entity> out = new ArrayList<>();
        for (Entity entity : iterable) out.add(entity);
        return out;
    }

    private void spawnVictoryFireworks() {
        ServerLevel level = level();
        Vec3 center = arenaCenter();
        ItemStack rocket = new ItemStack(Items.FIREWORK_ROCKET);
        rocket.set(DataComponents.FIREWORKS, new Fireworks(2, List.of(
                new FireworkExplosion(FireworkExplosion.Shape.STAR,
                        IntList.of(0xFFD700, 0xFF5555, 0x55FFFF), IntList.of(0xFFFFFF), true, true),
                new FireworkExplosion(FireworkExplosion.Shape.BURST,
                        IntList.of(0x55FF55, 0x5555FF), IntList.of(), true, false))));
        for (int i = 0; i < 4; i++) {
            double dx = (i - 1.5) * 3.0;
            FireworkRocketEntity firework = new FireworkRocketEntity(level,
                    center.x + dx, center.y + 2.0, center.z + (i % 2 == 0 ? 2.0 : -2.0), rocket.copy());
            level.addFreshEntity(firework);
            slot.recordSpawned(firework.getUUID());
        }
        level.sendParticles(ParticleTypes.FIREWORK, center.x, center.y + 3, center.z,
                60, 3.0, 3.0, 3.0, 0.1);
    }

    public void broadcast(Component message) {
        broadcastToMatch(message);
    }

    private void broadcastToMatch(Component message) {
        for (Fighter fighter : fighters) {
            if (fighter.left) continue;
            ServerPlayer p = online(fighter);
            if (p != null) p.sendSystemMessage(message);
        }
        for (ServerPlayer spectator : new ArrayList<>(spectators)) {
            ServerPlayer live = server.getPlayerList().getPlayer(spectator.getUUID());
            if (live != null) live.sendSystemMessage(message);
        }
    }

    // ------------------------------------------------------------------
    // Snapshot
    // ------------------------------------------------------------------

    public static final class PostMatchSnapshot {
        public final String id = UUID.randomUUID().toString();
        public final UUID playerId;
        public final String playerName;
        public final int team;
        public final float health;
        public final float maxHealth;
        public final int food;
        public final float saturation;
        public final List<String> effects;
        public final int healthPotions;
        public final int goldenApples;
        public final List<ItemStack> items;
        public final long capturedAt = System.currentTimeMillis();

        private PostMatchSnapshot(UUID playerId, String playerName, int team, float health,
                                  float maxHealth, int food, float saturation,
                                  List<String> effects, int healthPotions, int goldenApples,
                                  List<ItemStack> items) {
            this.playerId = playerId;
            this.playerName = playerName;
            this.team = team;
            this.health = health;
            this.maxHealth = maxHealth;
            this.food = food;
            this.saturation = saturation;
            this.effects = effects;
            this.healthPotions = healthPotions;
            this.goldenApples = goldenApples;
            this.items = items;
        }

        static PostMatchSnapshot of(DuelManager manager, ServerPlayer player, int team) {
            List<String> effects = new ArrayList<>();
            for (MobEffectInstance effect : player.getActiveEffects()) {
                String name = effect.getEffect().value().getDisplayName().getString();
                effects.add(name + " " + (effect.getAmplifier() + 1)
                        + " (" + (effect.getDuration() / 20) + "s)");
            }
            int healthPots = 0;
            int gapples = 0;
            int slots = Math.min(player.getInventory().getContainerSize(), DuelKit.SLOT_COUNT);
            List<ItemStack> items = new ArrayList<>(DuelKit.SLOT_COUNT);
            for (int i = 0; i < slots; i++) {
                ItemStack stack = player.getInventory().getItem(i);
                items.add(stack.copy());
                if (stack.isEmpty()) continue;
                if (stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE)) {
                    gapples += stack.getCount();
                }
                PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
                if (contents != null) {
                    for (MobEffectInstance effect : contents.getAllEffects()) {
                        if (effect.getEffect().is(MobEffects.INSTANT_HEALTH)
                                || effect.getEffect().is(MobEffects.REGENERATION)) {
                            healthPots += stack.getCount();
                            break;
                        }
                    }
                }
            }
            while (items.size() < DuelKit.SLOT_COUNT) items.add(ItemStack.EMPTY);
            return new PostMatchSnapshot(player.getUUID(), player.getName().getString(), team,
                    player.getHealth(), player.getMaxHealth(),
                    player.getFoodData().getFoodLevel(), player.getFoodData().getSaturationLevel(),
                    effects, healthPots, gapples, items);
        }

        public Component inventoryLink() {
            return Component.literal("[View " + playerName + "'s Inventory]")
                    .withStyle(style -> style
                            .withColor(ChatFormatting.AQUA)
                            .withClickEvent(new ClickEvent.RunCommand("/duel _inv " + id))
                            .withHoverEvent(new HoverEvent.ShowText(Component.literal(
                                    "HP " + String.format("%.1f", health) + "/" + String.format("%.1f", maxHealth)
                                            + " • Food " + food + " • " + effects.size() + " effects"))));
        }
    }

    public static final class Fighter {
        public final UUID uuid;
        public final ServerPlayer player;
        public final int team;
        public final int spawnIndex;
        public final Vec3 spawn;
        public List<ItemStack> ownGear;
        public int hits;
        public int crits;
        public float damageDealt;
        public float lastHealth;
        public boolean allowedHeal;
        public boolean eliminated;
        public boolean left;

        Fighter(ServerPlayer player, int team, int spawnIndex, Vec3 spawn) {
            this.uuid = player.getUUID();
            this.player = player;
            this.team = team;
            this.spawnIndex = spawnIndex;
            this.spawn = spawn;
            this.lastHealth = player.getHealth();
        }
    }

    /** Kept for the queue/party display code. */
    public Map<String, Integer> scoreSummary() {
        Map<String, Integer> summary = new LinkedHashMap<>();
        summary.put("A", roundWinsA);
        summary.put("B", roundWinsB);
        return summary;
    }


}
