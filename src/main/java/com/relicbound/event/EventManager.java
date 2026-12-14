package com.relicbound.event;
import com.relicbound.RelicboundMod;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.relic.RelicType;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.net.RelicboundHudPayload;
import com.relicbound.util.ContentTargets;
import com.relicbound.util.DiscordEventWebhook;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetSubtitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitleTextPacket;
import net.minecraft.network.protocol.game.ClientboundSetTitlesAnimationPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.scores.Team;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

public class EventManager {
    public enum EventKind {
        NONE,
        BLOOD_MOON,
        BLACKOUT,
        SUPPLY_DROP,
        SCAVENGER_RUSH,
        STRUCTURE_HUNT,
        BOSS_RAID,
        MYTHIC_BOSS_RAID,
        MYTHIC_BLOOD_MOON,
        MYTHIC_SUPPLY_DROP,
        KOTH,
        BOUNTY_HUNT,
        METEOR_SHOWER
    }

    private final Random random = new Random();
    // Read by the optional Waystones teleport-event listener; keep the event
    // kind and combat-tag map safe even if that library calls off-tick.
    private volatile EventKind activeEvent = EventKind.NONE;
    private long eventEndTick = 0;
    private long nextAutoEventTick = -1;
    private ServerBossEvent bossBar = null;

    /** Blocks cleared/restored without neighbour drops (2 | 16). */
    private static final int CLEAR_FLAGS = Block.UPDATE_CLIENTS | Block.UPDATE_KNOWN_SHAPE;

    // Event-specific state
    private BlockPos eventPos = null;
    private boolean mythicBossSpawned = false;
    private boolean mythicDropUnlocked = false;
    private long mythicSpawnAtTick = 0;
    private UUID activeBossUuid = null;
    private String activeBossName = "";
    private final Map<UUID, Integer> bloodMoonKills = new HashMap<>();
    private final Map<UUID, Double> bossDamageByPlayer = new HashMap<>();
    private final Map<UUID, String> bossDamagerNames = new HashMap<>();

    // Telegraphed Boss Raid phases:
    // 0 = Normal, 1 = 50% Shockwave + Minions triggered, 2 = 25% Enrage active.
    private static final double BOSS_PHASE_ONE_THRESHOLD = 0.50;
    private static final double BOSS_PHASE_TWO_THRESHOLD = 0.25;
    private static final long BOSS_SHOCKWAVE_TELEGRAPH_TICKS = 40L;
    private static final double BOSS_SHOCKWAVE_RADIUS = 6.0;
    private static final long ENRAGE_BLAST_INTERVAL_TICKS = 240L;
    private static final long ENRAGE_BLAST_TELEGRAPH_TICKS = 20L;
    private static final double ENRAGE_BLAST_RADIUS = 4.5;
    private static final DustParticleOptions SHOCKWAVE_DUST =
            new DustParticleOptions(0xFFC24A, 1.05f);
    private static final DustParticleOptions ENRAGE_DUST =
            new DustParticleOptions(0xFF2A2A, 1.25f);
    private int bossPhase = 0;
    private long shockwaveAtTick = -1L;
    private BlockPos shockwaveCenter = null;
    private long hazardBlastAtTick = -1L;
    private BlockPos hazardBlastCenter = null;
    private long nextEnrageBlastTick = 0L;

    private Item scavengerItem = null;
    private int scavengerCount = 0;

    // Structure Hunt target: exactly one modded structure or biome ID.
    private String structureHuntTarget = null;
    private boolean structureHuntBiome = false;

    // Terrain restored when the event finishes (KOTH pad / Meteor core).
    private final Map<BlockPos, BlockState> eventBlocks = new HashMap<>();
    private BlockPos eventChestPos = null;
    private final List<UUID> eventGuardUuids = new ArrayList<>();

    // A short delayed sweep wipes strays spawned during/just after a restore.
    private AABB pendingItemSweepBox = null;
    private long pendingItemSweepTick = 0L;

    // Last known boss position, used to force-load the chunk before entity
    // lookup so persistent bosses are not orphaned in unloaded chunks.
    private BlockPos lastBossPos = null;

    // Blackout restores the exact team players belonged to before the event.
    // Keyed by player UUID so the mapping can be persisted even when a player
    // is offline during an unclean shutdown. Concurrent because relic ally
    // checks can be reached from the Waystones teleport listener outside the
    // normal tick loop.
    private final Map<UUID, String> blackoutPriorTeams = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Re-entrancy guard for the Blood Moon bonus loot roll. The extra roll
     * spawns items, which must never feed back into another death handler.
     */
    private final ThreadLocal<Boolean> bonusLootRollInProgress = ThreadLocal.withInitial(() -> false);

    private static final Gson EVENT_MARKER_GSON = new GsonBuilder().create();

    // King of the Hill state
    private UUID kothHolder = null;
    private int kothCaptureSeconds = 0;

    // Bounty Hunt state
    private UUID bountyTarget = null;
    private String bountyTargetName = "";
    private long nextBountyPingTick = 0;

    /** UUID -> epoch millis when the 10s PvP combat tag expires. */
    private final Map<UUID, Long> combatTaggedUntil = new java.util.concurrent.ConcurrentHashMap<>();

    /** Synthetic nametag-hiding team; must be excluded from ally checks. */
    public static final String BLACKOUT_TEAM = "relicbound_blackout";

    public EventKind getActiveEvent() {
        return activeEvent;
    }

    /**
     * Maps a boss health fraction (0..1) to its raid phase:
     * 0 = Normal (&gt; 50%), 1 = 50% Shockwave + Minions, 2 = 25% Enrage.
     */
    public static int bossPhaseForHealthFraction(double healthFraction) {
        if (Double.isNaN(healthFraction)) return 0;
        if (healthFraction <= BOSS_PHASE_TWO_THRESHOLD) return 2;
        if (healthFraction <= BOSS_PHASE_ONE_THRESHOLD) return 1;
        return 0;
    }

    /** Current phase of the active boss (0 normal, 1 shockwave, 2 enrage). */
    public int getBossPhase() {
        return bossPhase;
    }

    /** Read-only snapshot of damage per player for the active boss. */
    public Map<UUID, Double> getBossDamageByPlayer() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(bossDamageByPlayer));
    }

    public boolean isBountyActive() {
        return activeEvent == EventKind.BOUNTY_HUNT;
    }

    /**
     * During Blackout both players are moved to the synthetic nametag team.
     * Their real scoreboard team is remembered so relic AoE still treats
     * actual teammates as allies without making every player an ally.
     */
    public boolean sameBlackoutPriorTeam(ServerPlayer a, ServerPlayer b) {
        if (a == null || b == null) return false;
        String teamA = blackoutPriorTeams.get(a.getUUID());
        String teamB = blackoutPriorTeams.get(b.getUUID());
        return teamA != null && teamA.equals(teamB);
    }

    /** Both combatants are tagged so neither can instantly waystone out. */
    public void markPvpCombat(ServerPlayer attacker, ServerPlayer victim) {
        if (attacker == null || victim == null) return;
        if (attacker.getUUID().equals(victim.getUUID())) return;
        int seconds = RelicboundMod.CONFIG != null ? RelicboundMod.CONFIG.combatTagSeconds : 10;
        long until = System.currentTimeMillis() + Math.max(1, seconds) * 1000L;
        combatTaggedUntil.put(attacker.getUUID(), until);
        combatTaggedUntil.put(victim.getUUID(), until);
    }

    public boolean isCombatTagged(UUID uuid) {
        if (uuid == null) return false;
        Long until = combatTaggedUntil.get(uuid);
        if (until == null) return false;
        if (until <= System.currentTimeMillis()) {
            combatTaggedUntil.remove(uuid);
            return false;
        }
        return true;
    }

    public long combatTagRemainingMillis(UUID uuid) {
        if (uuid == null) return 0L;
        Long until = combatTaggedUntil.get(uuid);
        return until == null ? 0L : Math.max(0L, until - System.currentTimeMillis());
    }

    public void clearCombatTag(UUID uuid) {
        if (uuid != null) combatTaggedUntil.remove(uuid);
    }

    /** Integrated-server reloads reuse this singleton; never carry tags across worlds. */
    public void clearCombatTags() {
        combatTaggedUntil.clear();
    }

    public long getTicksUntilNextEvent(MinecraftServer server) {
        if (nextAutoEventTick < 0) return -1;
        return Math.max(0, nextAutoEventTick - server.getTickCount());
    }

    public void scheduleNextEvent(MinecraftServer server) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        int minTicks = Math.max(1, cfg.minEventIntervalMinutes) * 60 * 20;
        int maxTicks = Math.max(minTicks, cfg.maxEventIntervalMinutes * 60 * 20);
        int delay = minTicks + (maxTicks > minTicks ? random.nextInt(maxTicks - minTicks + 1) : 0);
        nextAutoEventTick = server.getTickCount() + delay;
    }

    public void tick(MinecraftServer server) {
        long tick = server.getTickCount();
        servicePendingItemSweep(server, tick);
        tickPendingBlackoutRestores(server);
        tickActiveBossPhases(server, tick);
        if (nextAutoEventTick < 0) {
            scheduleNextEvent(server);
        }

        // Sync bossbar players every second
        if (bossBar != null && tick % 20 == 0) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                bossBar.addPlayer(p);
            }
        }

        // Sync client HUD every 10 ticks (0.5s)
        if (tick % 10 == 0) {
            syncClientHud(server, tick);
        }

        // Auto-trigger if idle & enough players online
        if (activeEvent == EventKind.NONE && !RelicboundMod.TOURNAMENTS.isActive() && tick >= nextAutoEventTick) {
            if (server.getPlayerList().getPlayerCount() >= RelicboundMod.CONFIG.minPlayersForAutoEvent) {
                startRandomTieredEvent(server);
            } else {
                // Retry in 5 minutes
                nextAutoEventTick = tick + 5 * 60 * 20;
            }
            return;
        }

        if (activeEvent == EventKind.NONE) return;

        // Tick active event
        if (tick % 20 == 0) {
            long remSec = Math.max(0, (eventEndTick - tick) / 20);
            if (bossBar != null) {
                switch (activeEvent) {
                    case BLOOD_MOON -> {
                        bossBar.setName(Component.literal("BLOOD MOON — 2x Mob Drops (" + formatTime(remSec) + ")").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 900f));
                        buffNearbyMonsters(server);
                    }
                    case BLACKOUT -> {
                        bossBar.setName(Component.literal("BLACKOUT — Nametags Hidden (" + formatTime(remSec) + ")").withStyle(ChatFormatting.DARK_GRAY, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 900f));
                        applyBlackoutTeam(server);
                    }
                    case SUPPLY_DROP -> {
                        bossBar.setName(Component.literal("SUPPLY DROP at " + fmtPos(eventPos) + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 600f));
                        // Beacon flare particles + auto-end when looted/emptied
                        ServerLevel ow = server.overworld();
                        if (eventPos != null && ow.isLoaded(eventPos)) {
                            ow.sendParticles(ParticleTypes.END_ROD, eventPos.getX() + 0.5, eventPos.getY() + 1.5, eventPos.getZ() + 0.5, 4, 0.2, 1.5, 0.2, 0.02);
                            if (ow.getBlockEntity(eventPos) instanceof ChestBlockEntity chest) {
                                if (chest.isEmpty()) {
                                    broadcast(server, "The Supply Drop at " + fmtPos(eventPos) + " has been looted!", ChatFormatting.GOLD);
                                    finishCurrentEvent(server, true);
                                    return;
                                }
                            } else {
                                broadcast(server, "The Supply Drop at " + fmtPos(eventPos) + " was claimed!", ChatFormatting.GOLD);
                                finishCurrentEvent(server, true);
                                return;
                            }
                        }
                    }
                    case SCAVENGER_RUSH -> {
                        bossBar.setName(Component.literal("SCAVENGER RUSH: " + scavengerCount + "x " + scavengerItem.getName(new ItemStack(scavengerItem)).getString() + " — /relic submit (" + formatTime(remSec) + ")").withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 600f));
                    }
                    case STRUCTURE_HUNT -> {
                        bossBar.setName(Component.literal("STRUCTURE HUNT: " + structureHuntLabel()
                                + " — /relic submit inside (" + formatTime(remSec) + ")")
                                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / (float) Math.max(60,
                                RelicboundMod.CONFIG.structureHuntDurationMinutes * 60)));
                    }
                    case BOSS_RAID -> {
                        tickBossBar(server, "BOSS RAID ZONE", remSec);
                    }
                    case MYTHIC_BOSS_RAID -> {
                        if (!mythicBossSpawned) {
                            long warnRem = Math.max(0, (mythicSpawnAtTick - tick) / 20);
                            bossBar.setName(Component.literal("MYTHIC BOSS INCOMING at " + fmtPos(eventPos) + " in " + formatTime(warnRem)).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
                            bossBar.setProgress(Math.min(1f, warnRem / (float) Math.max(1, RelicboundMod.CONFIG.mythicWarningSeconds)));
                            if (tick >= mythicSpawnAtTick) {
                                spawnWorldBoss(server, true);
                                mythicBossSpawned = true;
                            }
                        } else {
                            tickBossBar(server, "MYTHIC BOSS RAID", remSec);
                        }
                    }
                    case MYTHIC_BLOOD_MOON -> {
                        bossBar.setName(Component.literal("MYTHIC BLOOD MOON — Hyper-Enraged Mobs (" + formatTime(remSec) + ")").withStyle(ChatFormatting.DARK_PURPLE, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 1200f));
                        buffNearbyMonsters(server, true);
                    }
                    case KOTH -> {
                        if (tickKoth(server, remSec)) return;
                    }
                    case BOUNTY_HUNT -> {
                        ServerPlayer target = bountyTarget != null
                                ? server.getPlayerList().getPlayer(bountyTarget) : null;
                        if (target == null
                                || !target.isAlive()
                                || target.isCreative()
                                || target.isSpectator()
                                || RelicboundMod.TOURNAMENTS.isParticipant(target.getUUID())) {
                            broadcast(server, "The Bounty target is no longer eligible — the hunt is cancelled.", ChatFormatting.RED);
                            finishCurrentEvent(server, true);
                            return;
                        }
                        bossBar.setName(Component.literal("BOUNTY HUNT: " + target.getName().getString()
                                + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
                        int durSec = Math.max(1, RelicboundMod.CONFIG.bountyDurationMinutes * 60);
                        bossBar.setProgress(Math.min(1f, remSec / (float) durSec));
                        if (tick >= nextBountyPingTick) {
                            pingBounty(server, target);
                            nextBountyPingTick = tick
                                    + Math.max(1, RelicboundMod.CONFIG.bountyPingIntervalSeconds) * 20L;
                        }
                    }
                    case METEOR_SHOWER -> {
                        ServerLevel ow = server.overworld();
                        bossBar.setName(Component.literal("METEOR SHOWER at " + fmtPos(eventPos)
                                + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 600f));
                        if (eventPos != null && ow.isLoaded(eventPos)) {
                            ow.sendParticles(ParticleTypes.FLAME, eventPos.getX() + 0.5, eventPos.getY() + 1.5,
                                    eventPos.getZ() + 0.5, 8, 0.8, 1.0, 0.8, 0.03);
                            ow.sendParticles(ParticleTypes.PORTAL, eventPos.getX() + 0.5, eventPos.getY() + 1.5,
                                    eventPos.getZ() + 0.5, 6, 0.7, 1.0, 0.7, 0.05);
                            BlockPos chestPos = eventChestPos != null ? eventChestPos : eventPos.above();
                            if (ow.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
                                if (chest.isEmpty()) {
                                    broadcast(server, "The Meteor Shower at " + fmtPos(eventPos)
                                            + " has been looted!", ChatFormatting.GOLD);
                                    finishCurrentEvent(server, true);
                                    return;
                                }
                            } else {
                                broadcast(server, "The Meteor Shower at " + fmtPos(eventPos)
                                        + " was cracked open!", ChatFormatting.GOLD);
                                finishCurrentEvent(server, true);
                                return;
                            }
                        }
                    }
                    case MYTHIC_SUPPLY_DROP -> {
                        ServerLevel ow = server.overworld();
                        if (!mythicDropUnlocked) {
                            long unlockRem = Math.max(0, (mythicSpawnAtTick - tick) / 20);
                            bossBar.setName(Component.literal("MYTHIC SUPPLY DROP at " + fmtPos(eventPos) + " — Unlocks in " + formatTime(unlockRem)).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
                            bossBar.setProgress(Math.min(1f, unlockRem / 60f));
                            if (eventPos != null && ow.isLoaded(eventPos)) {
                                ow.sendParticles(ParticleTypes.WITCH, eventPos.getX() + 0.5, eventPos.getY() + 2.0, eventPos.getZ() + 0.5, 10, 0.3, 2.5, 0.3, 0.05);
                            }
                            if (tick >= mythicSpawnAtTick) {
                                spawnMythicSupplyChest(ow, eventPos);
                                mythicDropUnlocked = true;
                                writeEventMarker(server);
                                broadcast(server, "MYTHIC SUPPLY DROP UNLOCKED at " + fmtPos(eventPos) + "! Grab the loot!", ChatFormatting.LIGHT_PURPLE);
                            }
                        } else {
                            bossBar.setName(Component.literal("MYTHIC SUPPLY DROP OPEN at " + fmtPos(eventPos) + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
                            bossBar.setProgress(Math.min(1f, remSec / 720f));
                            if (eventPos != null && ow.isLoaded(eventPos)) {
                                ow.sendParticles(ParticleTypes.END_ROD, eventPos.getX() + 0.5, eventPos.getY() + 1.5, eventPos.getZ() + 0.5, 6, 0.25, 2.0, 0.25, 0.03);
                                if (ow.getBlockEntity(eventPos) instanceof ChestBlockEntity chest) {
                                    if (chest.isEmpty()) {
                                        broadcast(server, "The MYTHIC SUPPLY DROP at " + fmtPos(eventPos) + " has been looted!", ChatFormatting.LIGHT_PURPLE);
                                        finishCurrentEvent(server, true);
                                        return;
                                    }
                                } else {
                                    broadcast(server, "The MYTHIC SUPPLY DROP at " + fmtPos(eventPos) + " was claimed!", ChatFormatting.LIGHT_PURPLE);
                                    finishCurrentEvent(server, true);
                                    return;
                                }
                            }
                        }
                    }
                    default -> {}
                }
            }
        }

        // Bounty survival resolves in favour of the target when the timer expires.
        if (activeEvent == EventKind.BOUNTY_HUNT && tick >= eventEndTick) {
            finishBountySurvival(server);
            return;
        }

        if (tick >= eventEndTick) {
            finishCurrentEvent(server, false);
        }
    }

    // ------------------------------------------------------------------
    // Telegraphed Boss Raid phases
    // ------------------------------------------------------------------

    private void tickActiveBossPhases(MinecraftServer server, long tick) {
        if (activeBossUuid == null) return;
        if (activeEvent != EventKind.BOSS_RAID && activeEvent != EventKind.MYTHIC_BOSS_RAID) return;
        ServerLevel overworld = server.overworld();
        if (!(overworld.getEntity(activeBossUuid) instanceof LivingEntity boss) || !boss.isAlive()) {
            return;
        }

        float maxHp = Math.max(1.0f, boss.getMaxHealth());
        double healthFraction = Math.max(0.0, Math.min(1.0, boss.getHealth() / (double) maxHp));
        int wantedPhase = bossPhaseForHealthFraction(healthFraction);
        if (bossPhase < 1 && wantedPhase >= 1) {
            triggerBossPhaseOne(server, overworld, boss, tick);
        }
        if (bossPhase < 2 && wantedPhase >= 2) {
            triggerBossPhaseTwo(server, overworld, boss, tick);
        }

        if (bossPhase >= 2 && tick % 8L == 0L) {
            emitEnragePulse(overworld, boss);
        }

        // Phase 1: 40t expanding warning ring (r = 6.0b, pulse every 4t),
        // then a jumpable shockwave plus 3 thematic minions.
        if (shockwaveCenter != null && shockwaveAtTick > 0L) {
            long remaining = shockwaveAtTick - tick;
            if (remaining > 0L) {
                if (remaining % 4L == 0L) {
                    double progress = 1.0 - remaining / (double) BOSS_SHOCKWAVE_TELEGRAPH_TICKS;
                    double innerRadius = Math.max(1.0, BOSS_SHOCKWAVE_RADIUS
                            * Math.max(0.0, Math.min(1.0, progress)));
                    spawnWarningRing(overworld, shockwaveCenter, BOSS_SHOCKWAVE_RADIUS,
                            SHOCKWAVE_DUST, 32);
                    spawnWarningRing(overworld, shockwaveCenter, innerRadius,
                            SHOCKWAVE_DUST, 16);
                }
            } else {
                resolveBossShockwave(server, overworld, shockwaveCenter, tick);
                shockwaveCenter = null;
                shockwaveAtTick = -1L;
            }
        }

        // Phase 2: every 12s (240t), a 20t-telegraphed 4.5b ground hazard blast.
        if (bossPhase >= 2) {
            if (nextEnrageBlastTick <= 0L) {
                nextEnrageBlastTick = tick + ENRAGE_BLAST_INTERVAL_TICKS;
            }
            if (hazardBlastCenter == null
                    && tick >= nextEnrageBlastTick - ENRAGE_BLAST_TELEGRAPH_TICKS) {
                hazardBlastAtTick = nextEnrageBlastTick;
                hazardBlastCenter = pickEnrageBlastCenter(server, overworld, boss).immutable();
                overworld.playSound(null, hazardBlastCenter, SoundEvents.BEACON_POWER_SELECT,
                        SoundSource.HOSTILE, 0.9f, 0.65f);
                overworld.sendParticles(ENRAGE_DUST, hazardBlastCenter.getX() + 0.5,
                        hazardBlastCenter.getY() + 0.3, hazardBlastCenter.getZ() + 0.5,
                        24, ENRAGE_BLAST_RADIUS * 0.35, 0.1, ENRAGE_BLAST_RADIUS * 0.35, 0.02);
            }
            if (hazardBlastCenter != null) {
                long remaining = hazardBlastAtTick - tick;
                if (remaining > 0L) {
                    if (remaining % 4L == 0L) {
                        spawnWarningRing(overworld, hazardBlastCenter, ENRAGE_BLAST_RADIUS,
                                ENRAGE_DUST, 28);
                    }
                } else {
                    resolveEnrageBlast(server, overworld, hazardBlastCenter);
                    hazardBlastCenter = null;
                    hazardBlastAtTick = -1L;
                    nextEnrageBlastTick = tick + ENRAGE_BLAST_INTERVAL_TICKS;
                }
            }
        }
    }

    private void triggerBossPhaseOne(MinecraftServer server, ServerLevel level,
                                     LivingEntity boss, long tick) {
        bossPhase = 1;
        shockwaveCenter = boss.blockPosition().immutable();
        shockwaveAtTick = tick + BOSS_SHOCKWAVE_TELEGRAPH_TICKS;
        broadcast(server, "⚠ Mythic Boss gathers destructive energy — move back!", ChatFormatting.RED);
        level.playSound(null, boss.blockPosition(), SoundEvents.WITHER_SPAWN,
                SoundSource.HOSTILE, 1.2f, 1.15f);
        level.playSound(null, boss.blockPosition(), SoundEvents.BEACON_POWER_SELECT,
                SoundSource.HOSTILE, 0.9f, 0.65f);
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER,
                boss.getX(), boss.getY() + 1.0, boss.getZ(), 2, 0.5, 0.5, 0.5, 0.0);
        spawnWarningRing(level, shockwaveCenter, BOSS_SHOCKWAVE_RADIUS, SHOCKWAVE_DUST, 32);
    }

    private void triggerBossPhaseTwo(MinecraftServer server, ServerLevel level,
                                     LivingEntity boss, long tick) {
        bossPhase = 2;
        hazardBlastAtTick = -1L;
        hazardBlastCenter = null;
        nextEnrageBlastTick = tick + ENRAGE_BLAST_INTERVAL_TICKS;
        boss.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 20 * 600, 2, false, false));
        boss.addEffect(new MobEffectInstance(MobEffects.SPEED, 20 * 600, 1, false, false));
        level.playSound(null, boss.blockPosition(), SoundEvents.WITHER_SPAWN,
                SoundSource.HOSTILE, 1.4f, 0.85f);
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER,
                boss.getX(), boss.getY() + 1.0, boss.getZ(), 3, 0.6, 0.6, 0.6, 0.0);
        level.sendParticles(ENRAGE_DUST, boss.getX(), boss.getY() + 1.1, boss.getZ(),
                40, 1.2, 1.2, 1.2, 0.08);
        emitEnragePulse(level, boss);
        broadcast(server, "🔥 Mythic Boss is ENRAGED!", ChatFormatting.RED);
    }

    private void emitEnragePulse(ServerLevel level, LivingEntity boss) {
        level.sendParticles(ENRAGE_DUST, boss.getX(), boss.getY() + 1.1, boss.getZ(),
                16, 0.65, 0.9, 0.65, 0.02);
        level.sendParticles(ParticleTypes.CRIMSON_SPORE, boss.getX(), boss.getY() + 1.0, boss.getZ(),
                8, 0.55, 0.75, 0.55, 0.02);
        level.sendParticles(ParticleTypes.FLAME, boss.getX(), boss.getY() + 0.9, boss.getZ(),
                6, 0.5, 0.6, 0.5, 0.01);
    }

    private void spawnWarningRing(ServerLevel level, BlockPos center, double radius,
                                  DustParticleOptions dust, int points) {
        double cx = center.getX() + 0.5;
        double cy = center.getY() + 0.35;
        double cz = center.getZ() + 0.5;
        int count = Math.max(8, points);
        for (int i = 0; i < count; i++) {
            double angle = (Math.PI * 2.0 * i) / count;
            double x = cx + Math.cos(angle) * radius;
            double z = cz + Math.sin(angle) * radius;
            level.sendParticles(dust, x, cy, z, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 4 == 0) {
                level.sendParticles(ParticleTypes.CRIT, x, cy + 0.1, z, 1, 0.0, 0.02, 0.0, 0.0);
            }
        }
    }

    private void resolveBossShockwave(MinecraftServer server, ServerLevel level,
                                      BlockPos center, long tick) {
        double cx = center.getX() + 0.5;
        double cy = center.getY();
        double cz = center.getZ() + 0.5;
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, cx, cy + 0.4, cz, 2, 0.6, 0.2, 0.6, 0.0);
        level.sendParticles(ParticleTypes.FLAME, cx, cy + 0.25, cz, 90,
                BOSS_SHOCKWAVE_RADIUS * 0.55, 0.15, BOSS_SHOCKWAVE_RADIUS * 0.55, 0.03);
        level.sendParticles(ParticleTypes.CRIT, cx, cy + 0.4, cz, 70,
                BOSS_SHOCKWAVE_RADIUS * 0.6, 0.2, BOSS_SHOCKWAVE_RADIUS * 0.6, 0.05);
        level.playSound(null, center, SoundEvents.GENERIC_EXPLODE.value(),
                SoundSource.HOSTILE, 1.4f, 0.7f);

        double radiusSq = BOSS_SHOCKWAVE_RADIUS * BOSS_SHOCKWAVE_RADIUS;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != level || !isEligible(p)) continue;
            double dx = p.getX() - cx;
            double dz = p.getZ() - cz;
            if (dx * dx + dz * dz > radiusSq) continue;
            double dy = p.getY() - cy;
            if (Math.abs(dy) > 2.0) continue;
            // Jumpable: leaving the ground above the wave plane clears it.
            if (!p.onGround() && dy > 0.5) continue;
            if (!hasLineOfSight(level, p, cx, cy + 1.0, cz)) continue;
            p.hurtServer(level, level.damageSources().magic(), 5.0f);
            double len = Math.sqrt(dx * dx + dz * dz);
            double nx = len < 0.001 ? 0.0 : dx / len;
            double nz = len < 0.001 ? 1.0 : dz / len;
            p.push(nx * 1.15, 0.45, nz * 1.15);
            p.hurtMarked = true;
        }

        boolean mythic = activeEvent == EventKind.MYTHIC_BOSS_RAID;
        spawnBossMinions(server, level, center, mythic);
    }

    private void spawnBossMinions(MinecraftServer server, ServerLevel level,
                                  BlockPos center, boolean mythic) {
        for (int i = 0; i < 3; i++) {
            double angle = (Math.PI * 2.0 * i) / 3.0 + random.nextDouble() * 0.4;
            double dist = 2.0 + random.nextDouble() * 2.0;
            int x = center.getX() + (int) Math.round(Math.cos(angle) * dist);
            int z = center.getZ() + (int) Math.round(Math.sin(angle) * dist);
            level.getChunk(x >> 4, z >> 4);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            if (y <= level.getMinY()) y = Math.max(level.getMinY(), center.getY());

            LivingEntity minion = null;
            if (mythic) {
                if (i == 1) {
                    minion = EntityTypes.BLAZE.create(level, EntitySpawnReason.EVENT);
                } else {
                    minion = EntityTypes.WITHER_SKELETON.create(level, EntitySpawnReason.EVENT);
                }
            } else {
                if (i == 0) {
                    minion = EntityTypes.ZOMBIE.create(level, EntitySpawnReason.EVENT);
                } else if (i == 1) {
                    minion = EntityTypes.SKELETON.create(level, EntitySpawnReason.EVENT);
                } else {
                    minion = EntityTypes.SPIDER.create(level, EntitySpawnReason.EVENT);
                }
            }
            if (minion == null) continue;
            minion.setPos(x + 0.5, y, z + 0.5);
            minion.setCustomName(Component.literal(mythic ? "Mythic Minion" : "Boss Minion")
                    .withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD));
            minion.setCustomNameVisible(true);
            if (minion instanceof net.minecraft.world.entity.Mob mob) {
                mob.setPersistenceRequired();
                ServerPlayer nearest = nearestEligiblePlayer(server, level, minion);
                if (nearest != null) mob.setTarget(nearest);
            }
            minion.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 30, 0, false, false));
            level.addFreshEntity(minion);
            eventGuardUuids.add(minion.getUUID());
        }
        writeEventMarker(server);
    }

    private BlockPos pickEnrageBlastCenter(MinecraftServer server, ServerLevel level,
                                           LivingEntity boss) {
        ServerPlayer nearest = nearestEligiblePlayer(server, level, boss);
        if (nearest != null) {
            return nearest.blockPosition();
        }
        return boss.blockPosition();
    }

    private ServerPlayer nearestEligiblePlayer(MinecraftServer server, ServerLevel level,
                                               LivingEntity origin) {
        ServerPlayer nearest = null;
        double best = Double.MAX_VALUE;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != level || !isEligible(p)) continue;
            double d = p.distanceToSqr(origin);
            if (d < best) {
                best = d;
                nearest = p;
            }
        }
        return nearest;
    }

    private void resolveEnrageBlast(MinecraftServer server, ServerLevel level,
                                    BlockPos center) {
        double cx = center.getX() + 0.5;
        double cy = center.getY();
        double cz = center.getZ() + 0.5;
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, cx, cy + 0.4, cz, 2, 0.5, 0.2, 0.5, 0.0);
        level.sendParticles(ENRAGE_DUST, cx, cy + 0.3, cz, 70,
                ENRAGE_BLAST_RADIUS * 0.55, 0.2, ENRAGE_BLAST_RADIUS * 0.55, 0.05);
        level.sendParticles(ParticleTypes.FLAME, cx, cy + 0.25, cz, 45,
                ENRAGE_BLAST_RADIUS * 0.5, 0.15, ENRAGE_BLAST_RADIUS * 0.5, 0.04);
        level.playSound(null, center, SoundEvents.GENERIC_EXPLODE.value(),
                SoundSource.HOSTILE, 1.3f, 0.8f);

        double radiusSq = ENRAGE_BLAST_RADIUS * ENRAGE_BLAST_RADIUS;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != level || !isEligible(p)) continue;
            double dx = p.getX() - cx;
            double dz = p.getZ() - cz;
            if (dx * dx + dz * dz > radiusSq) continue;
            if (Math.abs(p.getY() - cy) > 2.0) continue;
            if (!hasLineOfSight(level, p, cx, cy + 1.0, cz)) continue;
            p.hurtServer(level, level.damageSources().magic(), 6.0f);
            p.push(dx * 0.12, 0.3, dz * 0.12);
            p.hurtMarked = true;
        }
    }

    private static boolean hasLineOfSight(ServerLevel level, ServerPlayer player,
                                          double tx, double ty, double tz) {
        Vec3 from = player.getEyePosition();
        Vec3 to = new Vec3(tx, ty, tz);
        var hit = level.clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player));
        return hit.getType() == HitResult.Type.MISS;
    }

    private void tickBossBar(MinecraftServer server, String label, long remSec) {
        ServerLevel overworld = server.overworld();
        if (activeBossUuid != null && overworld.getEntity(activeBossUuid) instanceof LivingEntity boss && boss.isAlive()) {
            lastBossPos = boss.blockPosition();
            // Graveyard bosses are undead, but their custom AI must never burn in
            // daylight: scrub fire every second regardless of the source.
            if (boss.isOnFire()) boss.clearFire();
            boss.setRemainingFireTicks(0);
            // Subtle menacing aura so bosses stand out at a glance.
            if (activeEvent == EventKind.MYTHIC_BOSS_RAID) {
                overworld.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                        boss.getX(), boss.getY() + 1.2, boss.getZ(), 8, 0.7, 1.0, 0.7, 0.01);
                overworld.sendParticles(ParticleTypes.WITCH,
                        boss.getX(), boss.getY() + 1.0, boss.getZ(), 5, 0.6, 0.8, 0.6, 0.0);
            } else {
                overworld.sendParticles(ParticleTypes.SMOKE,
                        boss.getX(), boss.getY() + 1.0, boss.getZ(), 6, 0.6, 0.8, 0.6, 0.01);
                overworld.sendParticles(ParticleTypes.FLAME,
                        boss.getX(), boss.getY() + 1.0, boss.getZ(), 4, 0.5, 0.7, 0.5, 0.0);
            }
            float pct = Math.max(0f, Math.min(1f, boss.getHealth() / boss.getMaxHealth()));
            bossBar.setName(Component.literal(label + " at " + fmtPos(boss.blockPosition()) + " — HP: " + (int) boss.getHealth() + "/" + (int) boss.getMaxHealth() + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD));
            bossBar.setProgress(pct);
        } else {
            bossBar.setName(Component.literal(label + " at " + fmtPos(eventPos) + " (" + formatTime(remSec) + ")").withStyle(ChatFormatting.DARK_RED, ChatFormatting.BOLD));
        }
    }

    public void startRandomTieredEvent(MinecraftServer server) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        int total = cfg.commonWeight + cfg.highStakesWeight + cfg.mythicWeight;
        int roll = random.nextInt(Math.max(1, total));

        if (roll < cfg.commonWeight) {
            EventKind[] commons = {EventKind.BLOOD_MOON, EventKind.BLACKOUT, EventKind.SUPPLY_DROP,
                    EventKind.SCAVENGER_RUSH, EventKind.METEOR_SHOWER};
            startEvent(server, commons[random.nextInt(commons.length)]);
        } else if (roll < cfg.commonWeight + cfg.highStakesWeight) {
            int picks = cfg.enableStructureHunt ? 6 : 5;
            int pick = random.nextInt(picks);
            if (pick == 0) {
                startEvent(server, EventKind.BOSS_RAID);
            } else if (pick == 1) {
                startEvent(server, EventKind.METEOR_SHOWER);
            } else if (pick == 2) {
                startEvent(server, EventKind.KOTH);
            } else if (pick == 3) {
                if (countEligibleBountyTargets(server) >= 2) {
                    startEvent(server, EventKind.BOUNTY_HUNT);
                } else {
                    startEvent(server, EventKind.KOTH);
                }
            } else if (pick == 4) {
                TournamentManager.Mode[] modes = TournamentManager.Mode.values();
                RelicboundMod.TOURNAMENTS.startSignup(server, modes[random.nextInt(modes.length)], false);
                scheduleNextEvent(server);
            } else {
                startEvent(server, EventKind.STRUCTURE_HUNT);
            }
        } else {
            int mRoll = random.nextInt(100);
            if (mRoll < 45) {
                startEvent(server, EventKind.MYTHIC_BOSS_RAID);
            } else if (mRoll < 65) {
                startEvent(server, EventKind.MYTHIC_BLOOD_MOON);
            } else if (mRoll < 85) {
                startEvent(server, EventKind.MYTHIC_SUPPLY_DROP);
            } else {
                TournamentManager.Mode[] modes = TournamentManager.Mode.values();
                RelicboundMod.TOURNAMENTS.startSignup(server, modes[random.nextInt(modes.length)], true);
                scheduleNextEvent(server);
            }
        }
    }

    /**
     * BOSS_SUMMON_TOTEM entry point: raises a Boss Raid on the surface 25-45
     * blocks from the summoner. Callers validate dimension/event/cooldown first.
     */
    public void startSummonedBossRaid(MinecraftServer server, ServerPlayer summoner) {
        ServerLevel level = server.overworld();
        BlockPos pos = pickSummonedBossPos(level, summoner);
        startEvent(server, EventKind.BOSS_RAID, pos);

        double cx = pos.getX() + 0.5;
        double cy = pos.getY() + 1.0;
        double cz = pos.getZ() + 0.5;
        level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, cx, cy + 1.0, cz, 60, 1.5, 2.0, 1.5, 0.25);
        level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, cx, cy, cz, 80, 2.0, 1.0, 2.0, 0.08);
        level.sendParticles(ParticleTypes.WITCH, cx, cy + 1.5, cz, 45, 1.2, 1.8, 1.2, 0.05);
        level.sendParticles(ParticleTypes.EXPLOSION, cx, cy + 0.5, cz, 3, 0.4, 0.4, 0.4, 0.0);
        level.playSound(null, pos, SoundEvents.WITHER_SPAWN, SoundSource.HOSTILE, 1.3f, 0.75f);
        level.playSound(null, pos, SoundEvents.RAID_HORN.value(), SoundSource.MASTER, 1.2f, 0.85f);
        broadcast(server, summoner.getName().getString()
                + " shattered a Boss Summon Totem — a Boss Raid rises at " + fmtPos(pos) + "!",
                ChatFormatting.LIGHT_PURPLE);
    }

    private BlockPos pickSummonedBossPos(ServerLevel level, ServerPlayer player) {
        for (int attempt = 0; attempt < 40; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            int dist = 25 + random.nextInt(21); // 25-45 blocks
            int x = (int) Math.round(player.getX() + Math.cos(angle) * dist);
            int z = (int) Math.round(player.getZ() + Math.sin(angle) * dist);
            level.getChunk(x >> 4, z >> 4);
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (y > 60 && level.canSeeSky(pos)
                    && !level.getFluidState(pos).isSource()
                    && level.getBlockState(pos.below()).isSolid()) {
                return pos;
            }
        }
        int fx = player.getBlockX() + 30;
        int fz = player.getBlockZ();
        level.getChunk(fx >> 4, fz >> 4);
        int fy = level.getHeight(Heightmap.Types.WORLD_SURFACE, fx, fz);
        return new BlockPos(fx, Math.max(64, fy), fz);
    }

    public void startEvent(MinecraftServer server, EventKind kind) {
        startEvent(server, kind, null);
    }

    private void startEvent(MinecraftServer server, EventKind kind, BlockPos forcedPos) {
        if (RelicboundMod.TOURNAMENTS.isActive()) {
            broadcast(server, "A tournament is running — Relicbound events are paused until it ends.", ChatFormatting.RED);
            return;
        }
        if (activeEvent != EventKind.NONE) {
            finishCurrentEvent(server, true);
        }
        activeEvent = kind;
        long tick = server.getTickCount();
        bloodMoonKills.clear();
        bossDamageByPlayer.clear();
        bossDamagerNames.clear();
        activeBossUuid = null;
        activeBossName = "";
        bossPhase = 0;
        shockwaveAtTick = -1L;
        shockwaveCenter = null;
        hazardBlastAtTick = -1L;
        hazardBlastCenter = null;
        nextEnrageBlastTick = 0L;
        lastBossPos = null;
        mythicBossSpawned = false;
        mythicDropUnlocked = false;
        eventBlocks.clear();
        eventPos = null;
        eventChestPos = null;
        eventGuardUuids.clear();
        kothHolder = null;
        kothCaptureSeconds = 0;
        bountyTarget = null;
        bountyTargetName = "";
        nextBountyPingTick = 0;
        structureHuntTarget = null;
        structureHuntBiome = false;

        switch (kind) {
            case BLOOD_MOON -> {
                eventEndTick = tick + 15 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BLOOD MOON"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "A BLOOD MOON rises! Hostile mobs are enraged and drop 2x loot for 15 minutes. Top slayer wins a Relic Shard!", ChatFormatting.RED);
                DiscordEventWebhook.postBloodMoon(true);
            }
            case BLACKOUT -> {
                eventEndTick = tick + 15 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BLACKOUT"), BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.PROGRESS);
                applyBlackoutTeam(server);
                broadcast(server, "BLACKOUT! Player nametags are hidden across the server for 15 minutes. Watch your back!", ChatFormatting.DARK_GRAY);
            }
            case SUPPLY_DROP -> {
                eventEndTick = tick + 10 * 60 * 20;
                eventPos = pickSafeSurfacePos(server.overworld());
                spawnSupplyChest(server.overworld(), eventPos);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("SUPPLY DROP"), BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "SUPPLY DROP landed at " + fmtPos(eventPos) + "! Race there for high-tier loot!", ChatFormatting.GOLD);
            }
            case SCAVENGER_RUSH -> {
                eventEndTick = tick + 10 * 60 * 20;
                pickScavengerTarget();
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("SCAVENGER RUSH"), BossEvent.BossBarColor.GREEN, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "SCAVENGER RUSH! First player to gather " + scavengerCount + "x " + scavengerItem.getName(new ItemStack(scavengerItem)).getString() + " and run /relic submit wins loot + 1 Relic Shard!", ChatFormatting.GREEN);
            }
            case STRUCTURE_HUNT -> {
                if (!pickStructureHuntTarget(server)) {
                    activeEvent = EventKind.NONE;
                    bossBar = null;
                    broadcast(server, "STRUCTURE HUNT could not start — no configured structure/biome is installed in this world.",
                            ChatFormatting.RED);
                    scheduleNextEvent(server);
                    return;
                }
                eventEndTick = tick + Math.max(5, RelicboundMod.CONFIG.structureHuntDurationMinutes) * 60 * 20L;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("STRUCTURE HUNT"),
                        BossEvent.BossBarColor.BLUE, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "STRUCTURE HUNT! Reach " + structureHuntLabel()
                        + " and run /relic submit inside it. First explorer wins 1 Relic Token + 2 Shards + 8 Diamonds!",
                        ChatFormatting.AQUA);
            }
            case BOSS_RAID -> {
                eventEndTick = tick + 20 * 60 * 20;
                eventPos = forcedPos != null ? forcedPos : pickSafeSurfacePos(server.overworld());
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BOSS RAID ZONE"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10);
                spawnWorldBoss(server, false);
                broadcast(server, "BOSS RAID ZONE active at " + fmtPos(eventPos) + "! Slay the Warlord and defend the drop!", ChatFormatting.DARK_RED);
            }
            case MYTHIC_BOSS_RAID -> {
                int warnSec = RelicboundMod.CONFIG.mythicWarningSeconds;
                mythicSpawnAtTick = tick + warnSec * 20L;
                eventEndTick = mythicSpawnAtTick + 25 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld());
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC BOSS INCOMING"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_12);
                broadcast(server, "MYTHIC BOSS RAID at " + fmtPos(eventPos) + " in " + (warnSec / 60) + " minutes! Gear up — guarantees a Server Relic if any are unclaimed!", ChatFormatting.LIGHT_PURPLE);
                DiscordEventWebhook.postBossWarning("MYTHIC BOSS", Math.max(1, (warnSec + 59) / 60));
            }
            case MYTHIC_BLOOD_MOON -> {
                eventEndTick = tick + 20 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC BLOOD MOON"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "MYTHIC BLOOD MOON! Mobs are hyper-enraged (Strength II + Speed II) for 20 minutes. Top slayer wins 3 Relic Shards + 12 Diamonds!", ChatFormatting.DARK_PURPLE);
                DiscordEventWebhook.postBloodMoon(true);
            }
            case MYTHIC_SUPPLY_DROP -> {
                mythicSpawnAtTick = tick + 60 * 20L; // 60s unlock timer
                eventEndTick = mythicSpawnAtTick + 12 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld());
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC SUPPLY DROP (LOCKED)"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "MYTHIC SUPPLY DROP inbound at " + fmtPos(eventPos) + "! Unlocks in 60s — converge and fight for mythic loot + 3-4 Relic Shards!", ChatFormatting.LIGHT_PURPLE);
            }
            case KOTH -> {
                eventEndTick = tick + 15 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld());
                buildKothPad(server.overworld(), eventPos);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("KOTH"),
                        BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "KING OF THE HILL at " + fmtPos(eventPos)
                        + "! Hold the capture platform for " + RelicboundMod.CONFIG.kothCaptureSeconds
                        + "s — allies may share the ring. Winner: 1 Relic Token + 2 Shards + 8 Diamonds!",
                        ChatFormatting.GOLD);
            }
            case BOUNTY_HUNT -> {
                if (countEligibleBountyTargets(server) < 2) {
                    activeEvent = EventKind.NONE;
                    bossBar = null;
                    broadcast(server, "BOUNTY HUNT could not start — at least 2 eligible players are required.", ChatFormatting.RED);
                    scheduleNextEvent(server);
                    return;
                }
                ServerPlayer target = selectBountyTarget(server);
                if (target == null) {
                    activeEvent = EventKind.NONE;
                    broadcast(server, "BOUNTY HUNT could not start — no eligible targets online.", ChatFormatting.RED);
                    scheduleNextEvent(server);
                    return;
                }
                int durSec = Math.max(1, RelicboundMod.CONFIG.bountyDurationMinutes * 60);
                eventEndTick = tick + durSec * 20L;
                bountyTarget = target.getUUID();
                bountyTargetName = target.getName().getString();
                nextBountyPingTick = tick
                        + Math.max(1, RelicboundMod.CONFIG.bountyPingIntervalSeconds) * 20L;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BOUNTY HUNT"),
                        BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "BOUNTY HUNT! A price is on " + bountyTargetName
                        + ". Hunter reward: 3 Relic Shards + 8 Diamonds. Survive " + durSec / 60
                        + " minutes to claim 2 Shards + 6 Diamonds. First ping in "
                        + RelicboundMod.CONFIG.bountyPingIntervalSeconds + "s!", ChatFormatting.RED);
            }
            case METEOR_SHOWER -> {
                eventEndTick = tick + 10 * 60 * 20L;
                ServerLevel ow = server.overworld();
                eventPos = pickSafeSurfacePos(ow);
                buildMeteorCore(ow, eventPos);
                spawnMeteorGuards(server, ow, eventPos);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("METEOR SHOWER"),
                        BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "METEOR SHOWER crashed at " + fmtPos(eventPos)
                        + "! Nether guards protect a loot chest — break through and claim it!", ChatFormatting.GOLD);
            }
            default -> {}
        }

        if (bossBar != null) {
            Component titleComp = bossBar.getName().copy().withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD);
            Component subComp = eventPos != null
                    ? Component.literal("Coords: " + fmtPos(eventPos)).withStyle(ChatFormatting.YELLOW)
                    : Component.literal("Relicbound Event Active").withStyle(ChatFormatting.GRAY);
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                bossBar.addPlayer(p);
                p.level().playSound(null, p.blockPosition(), SoundEvents.RAID_HORN.value(), SoundSource.MASTER, 0.8f, 1.0f);
                p.connection.send(new ClientboundSetTitlesAnimationPacket(10, 60, 20));
                p.connection.send(new ClientboundSetTitleTextPacket(titleComp));
                p.connection.send(new ClientboundSetSubtitleTextPacket(subComp));
            }
        }
        // Persist a crash marker as soon as terrain/mobs exist. A hard crash
        // during the event then leaves enough state for startup cleanup.
        writeEventMarker(server);
        scheduleNextEvent(server);

        // Credit the "Relicbound Survivor" quest to survival players online for the event.
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (isEligible(p)) RelicboundMod.QUESTS.onEventParticipated(p);
        }
    }

    private void syncClientHud(MinecraftServer server, long tick) {
        String evTitle = "";
        String evSub = "";
        String eventKind = activeEvent != EventKind.NONE ? activeEvent.name() : "";
        if (activeEvent != EventKind.NONE) {
            long remSec = Math.max(0, (eventEndTick - tick) / 20);
            evTitle = activeEvent.name().replace('_', ' ');
            evSub = (eventPos != null ? fmtPos(eventPos) + " | " : "") + formatTime(remSec);
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!ServerPlayNetworking.canSend(p, RelicboundHudPayload.TYPE)) continue;
            // Held-only relic HUD: stored inventory relics never advertise
            // fake ability bars.
            RelicType rt = RelicboundMod.RELICS.getPrimaryRelic(p);
            String rName = rt != null ? RelicboundMod.RELICS.getPrimaryRelicDisplayName(p) : "";
            String a1 = rt != null ? rt.ability1Name : "";
            int a1Cd = rt != null ? RelicboundMod.RELICS.getCooldownRemainingSec(p, rt.ability1CooldownKey) : 0;
            int a1Max = rt != null ? RelicboundMod.RELICS.getEffectiveCooldownSec(p, rt, false) : 0;
            String a2 = rt != null ? rt.ability2Name : "";
            int a2Cd = rt != null ? RelicboundMod.RELICS.getCooldownRemainingSec(p, rt.ability2CooldownKey) : 0;
            int a2Max = rt != null ? RelicboundMod.RELICS.getEffectiveCooldownSec(p, rt, true) : 0;
            String status = rt != null ? RelicboundMod.RELICS.getStatusLine(p) : "";
            ServerPlayNetworking.send(p, new RelicboundHudPayload(evTitle, evSub, rName,
                    a1, a1Cd, a1Max, a2, a2Cd, a2Max, status, eventKind));
        }
    }

    public BlockPos getEventPos() {
        return eventPos;
    }

    public boolean skipWait(MinecraftServer server) {
        if (activeEvent == EventKind.MYTHIC_BOSS_RAID && !mythicBossSpawned) {
            mythicSpawnAtTick = server.getTickCount();
            spawnWorldBoss(server, true);
            mythicBossSpawned = true;
            return true;
        }
        if (activeEvent == EventKind.MYTHIC_SUPPLY_DROP && !mythicDropUnlocked) {
            mythicSpawnAtTick = server.getTickCount();
            spawnMythicSupplyChest(server.overworld(), eventPos);
            mythicDropUnlocked = true;
            writeEventMarker(server);
            broadcast(server, "MYTHIC SUPPLY DROP UNLOCKED at " + fmtPos(eventPos) + "! Grab the loot!", ChatFormatting.LIGHT_PURPLE);
            return true;
        }
        return false;
    }

    private void spawnMythicSupplyChest(ServerLevel level, BlockPos pos) {
        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        setEventBlock(level, pos, Blocks.CHEST.defaultBlockState());
        setEventBlock(level, pos.below(), Blocks.AMETHYST_BLOCK.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
            fillEventChest(chest, RelicboundMod.STATE.getServerWeek(), true);
        }
    }

    private void spawnWorldBoss(MinecraftServer server, boolean mythic) {
        ServerLevel overworld = server.overworld();
        overworld.getChunk(eventPos.getX() >> 4, eventPos.getZ() >> 4);
        int nearby = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() == overworld && p.blockPosition().distSqr(eventPos) <= 64 * 64) {
                nearby++;
            }
        }
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        double maxHp = mythic
                ? cfg.mythicBossBaseHp + cfg.mythicBossHpPerNearbyPlayer * Math.max(1, nearby)
                : cfg.bossBaseHp + cfg.bossHpPerNearbyPlayer * Math.max(1, nearby);

        LivingEntity boss = trySpawnModdedBoss(overworld, mythic);
        boolean moddedBoss = boss != null;
        String bossEntityId = "";
        if (moddedBoss) {
            Identifier typeId = BuiltInRegistries.ENTITY_TYPE.getKey(boss.getType());
            if (typeId != null) bossEntityId = typeId.toString();
        }
        String bossName;
        ChatFormatting nameColor;
        if (boss != null) {
            bossName = bossTitleFor(bossEntityId, mythic);
            nameColor = mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_RED;
        } else if (mythic) {
            WitherSkeleton ws = EntityTypes.WITHER_SKELETON.create(overworld, EntitySpawnReason.EVENT);
            if (ws == null) return;
            ws.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_SWORD));
            ws.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.NETHERITE_HELMET));
            ws.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
            ws.setItemSlot(EquipmentSlot.LEGS, new ItemStack(Items.NETHERITE_LEGGINGS));
            ws.setItemSlot(EquipmentSlot.FEET, new ItemStack(Items.NETHERITE_BOOTS));
            ws.setPersistenceRequired();
            boss = ws;
            bossName = "MYTHIC OVERLORD";
            nameColor = ChatFormatting.LIGHT_PURPLE;
        } else {
            int variant = random.nextInt(3);
            if (variant == 0) {
                var golem = EntityTypes.IRON_GOLEM.create(overworld, EntitySpawnReason.EVENT);
                if (golem == null) return;
                golem.setPersistenceRequired();
                boss = golem;
                bossName = "STORM TITAN";
                nameColor = ChatFormatting.AQUA;
            } else if (variant == 1) {
                var brute = EntityTypes.PIGLIN_BRUTE.create(overworld, EntitySpawnReason.EVENT);
                if (brute == null) return;
                brute.setImmuneToZombification(true);
                brute.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.NETHERITE_AXE));
                brute.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.GOLDEN_HELMET));
                brute.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.NETHERITE_CHESTPLATE));
                brute.setPersistenceRequired();
                boss = brute;
                bossName = "CRIMSON WARLORD";
                nameColor = ChatFormatting.DARK_RED;
            } else {
                var evoker = EntityTypes.EVOKER.create(overworld, EntitySpawnReason.EVENT);
                if (evoker == null) return;
                evoker.setPersistenceRequired();
                boss = evoker;
                bossName = "VOID REVENANT";
                nameColor = ChatFormatting.DARK_PURPLE;
            }
        }

        boss.setPos(eventPos.getX() + 0.5, eventPos.getY() + 1.0, eventPos.getZ() + 0.5);
        boss.setCustomName(Component.literal(bossName).withStyle(nameColor, ChatFormatting.BOLD));
        boss.setCustomNameVisible(true);
        boss.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 1800, 0, false, false));
        boss.addEffect(new MobEffectInstance(MobEffects.SPEED, 20 * 1800, 0, false, false));
        boss.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 20 * 1800, mythic ? 1 : 0, false, false));
        // Undead Graveyard bosses must NEVER burn in daylight, even when their
        // custom aiStep tries to ignite them. The Lich overrides addEffect as a
        // no-op, so force the resistance when the normal path declines it.
        MobEffectInstance fireResistance =
                new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 20 * 1800, 0, false, false);
        if (!boss.addEffect(fireResistance)) {
            boss.forceAddEffect(
                    new MobEffectInstance(MobEffects.FIRE_RESISTANCE, 20 * 1800, 0, false, false), boss);
        }
        boss.clearFire();
        boss.setRemainingFireTicks(0);

        if (moddedBoss) {
            // Restore the imposing 3D boss silhouettes: normal Graveyard bosses
            // loom large, while the 3-phase Lich stays readable but massive.
            var scaleAttr = boss.getAttribute(Attributes.SCALE);
            if (scaleAttr != null) {
                scaleAttr.setBaseValue(mythic ? 1.15 : 1.4);
            }
        }

        var hpAttr = boss.getAttribute(Attributes.MAX_HEALTH);
        if (hpAttr != null) {
            hpAttr.setBaseValue(maxHp);
            boss.setHealth((float) maxHp);
        }
        overworld.addFreshEntity(boss);
        // The Lich ships its own bossbar; hide it so only Relicbound's
        // purple Mythic bar is shown. Reflection stays optional/safe.
        suppressInternalBossBar(boss);
        activeBossUuid = boss.getUUID();
        activeBossName = bossName;
        bossPhase = 0;
        bossDamageByPlayer.clear();
        bossDamagerNames.clear();
        shockwaveAtTick = -1L;
        shockwaveCenter = null;
        hazardBlastAtTick = -1L;
        hazardBlastCenter = null;
        nextEnrageBlastTick = 0L;
        writeEventMarker(server);
        broadcast(server, bossName + " spawned at " + fmtPos(eventPos) + " (" + (int) maxHp + " HP)!", nameColor);
        DiscordEventWebhook.postBossSpawn(bossName,
                (int) Math.floor(boss.getX()), (int) Math.floor(boss.getY()), (int) Math.floor(boss.getZ()));
    }

    private static String bossTitleFor(String entityId, boolean mythic) {
        return switch (entityId) {
            case "graveyard:lich" -> "MYTHIC CORRUPTED CHAMPION";
            case "graveyard:nightmare" -> "NIGHTMARE STALKER";
            case "graveyard:corrupted_vindicator" -> "CORRUPTED WARLORD";
            case "graveyard:revenant" -> "DREAD REVENANT";
            case "graveyard:reaper" -> "SOUL REAPER";
            default -> mythic ? "MYTHIC BOSS" : "RAID BOSS";
        };
    }

    private static void suppressInternalBossBar(LivingEntity boss) {
        try {
            var field = boss.getClass().getDeclaredField("bossBar");
            field.setAccessible(true);
            if (field.get(boss) instanceof ServerBossEvent internalBar) {
                internalBar.setVisible(false);
                internalBar.removeAllPlayers();
            }
        } catch (Throwable ignored) {
            // Vanilla bosses (and mods without that field) simply have no bar.
        }
    }

    private LivingEntity trySpawnModdedBoss(ServerLevel overworld, boolean mythic) {
        List<String> ids = mythic ? RelicboundMod.CONFIG.mythicBossEntityIds : RelicboundMod.CONFIG.bossEntityIds;
        if (ids == null || ids.isEmpty()) return null;
        List<net.minecraft.world.entity.EntityType<?>> available = new ArrayList<>();
        for (String raw : ids) {
            if (raw == null || raw.isBlank()) continue;
            var id = net.minecraft.resources.Identifier.tryParse(raw);
            if (id == null) continue;
            var opt = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getOptional(id);
            opt.ifPresent(available::add);
        }
        if (available.isEmpty()) return null;
        var chosen = available.get(random.nextInt(available.size()));
        var created = chosen.create(overworld, EntitySpawnReason.EVENT);
        if (created instanceof LivingEntity le) {
            if (le instanceof net.minecraft.world.entity.Mob mob) {
                mob.setPersistenceRequired();
                // Modded bosses (Nightmare / Revenant) otherwise idle until
                // attacked; make them aggro the nearest survival player.
                ServerPlayer nearest = null;
                double bestDist = Double.MAX_VALUE;
                MinecraftServer server = overworld.getServer();
                if (server != null) {
                    for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                        if (p.level() != overworld || p.isCreative() || p.isSpectator() || !p.isAlive()) continue;
                        double d = p.distanceToSqr(
                                eventPos != null ? eventPos.getX() + 0.5 : le.getX(),
                                eventPos != null ? eventPos.getY() + 1.0 : le.getY(),
                                eventPos != null ? eventPos.getZ() + 0.5 : le.getZ());
                        if (d < bestDist) {
                            bestDist = d;
                            nearest = p;
                        }
                    }
                }
                if (nearest != null) mob.setTarget(nearest);
            }
            return le;
        }
        return null;
    }

    private void spawnSupplyChest(ServerLevel level, BlockPos pos) {
        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        setEventBlock(level, pos, Blocks.CHEST.defaultBlockState());
        setEventBlock(level, pos.below(), Blocks.GOLD_BLOCK.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
            fillEventChest(chest, RelicboundMod.STATE.getServerWeek(), false);
        }
    }

    /**
     * Week-scaled event loot. Week 1 is early/mid game, week 2 adds nether
     * materials and totems, week 3+ is endgame. Rich chests (mythic supply)
     * roll more items and one extra shard.
     */
    private void fillEventChest(ChestBlockEntity chest, int week, boolean rich) {
        List<ItemStack> pool = new ArrayList<>();
        int shardMin;
        int shardMax;
        switch (week) {
            case 1 -> {
                shardMin = 1;
                shardMax = 2;
                pool.add(new ItemStack(Items.IRON_INGOT, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.COPPER_INGOT, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.COAL, 12 + random.nextInt(13)));
                pool.add(new ItemStack(Items.OAK_LOG, 12 + random.nextInt(13)));
                pool.add(new ItemStack(Items.LAPIS_LAZULI, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.COOKED_BEEF, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.BREAD, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.IRON_SWORD));
                pool.add(new ItemStack(Items.SHIELD));
                pool.add(new ItemStack(Items.ARROW, 16 + random.nextInt(17)));
                pool.add(new ItemStack(Items.GOLDEN_APPLE, 1 + random.nextInt(2)));
                pool.add(new ItemStack(Items.EXPERIENCE_BOTTLE, 8 + random.nextInt(9)));
            }
            case 2 -> {
                shardMin = 2;
                shardMax = 3;
                pool.add(new ItemStack(Items.GOLD_INGOT, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.DIAMOND, 3 + random.nextInt(4)));
                pool.add(new ItemStack(Items.BLAZE_ROD, 4 + random.nextInt(5)));
                pool.add(new ItemStack(Items.ENDER_PEARL, 4 + random.nextInt(5)));
                pool.add(new ItemStack(Items.OBSIDIAN, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.AMETHYST_SHARD, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.GOLDEN_APPLE, 2 + random.nextInt(3)));
                pool.add(new ItemStack(Items.TOTEM_OF_UNDYING, 1));
                pool.add(new ItemStack(Items.NETHERITE_SCRAP, 1 + random.nextInt(2)));
                pool.add(new ItemStack(Items.EXPERIENCE_BOTTLE, 16 + random.nextInt(17)));
            }
            default -> {
                shardMin = 3;
                shardMax = 4;
                pool.add(new ItemStack(Items.NETHERITE_SCRAP, 2 + random.nextInt(3)));
                pool.add(new ItemStack(Items.EMERALD_BLOCK, 2 + random.nextInt(3)));
                pool.add(new ItemStack(Items.GHAST_TEAR, 2 + random.nextInt(3)));
                pool.add(new ItemStack(Items.GLOWSTONE, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.CRYING_OBSIDIAN, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.PRISMARINE_CRYSTALS, 8 + random.nextInt(9)));
                pool.add(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1 + random.nextInt(2)));
                pool.add(new ItemStack(Items.TOTEM_OF_UNDYING, 1 + random.nextInt(2)));
                pool.add(new ItemStack(Items.DIAMOND, 8 + random.nextInt(5)));
                pool.add(new ItemStack(Items.WIND_CHARGE, 8 + random.nextInt(9)));
            }
        }
        if (rich) {
            shardMin += 1;
            shardMax += 1;
            if (week >= 3) {
                pool.add(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1 + random.nextInt(2)));
                pool.add(new ItemStack(Items.NETHERITE_SCRAP, 2 + random.nextInt(3)));
                pool.add(new ItemStack(Items.TOTEM_OF_UNDYING, 1));
            } else if (week == 2) {
                pool.add(new ItemStack(Items.NETHERITE_SCRAP, 2));
                pool.add(new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1));
            } else {
                pool.add(new ItemStack(Items.DIAMOND, 3 + random.nextInt(4)));
                pool.add(new ItemStack(Items.TOTEM_OF_UNDYING, 1));
            }
        }

        int rolls = (rich ? 7 : 5) + random.nextInt(2);
        // Use distinct shuffled slots (0..containerSize-1) so rolls never
        // overwrite each other and the guaranteed shard stack gets its own slot.
        List<Integer> slots = new ArrayList<>();
        for (int i = 0; i < chest.getContainerSize(); i++) slots.add(i);
        Collections.shuffle(slots, random);
        int itemSlots = Math.min(rolls, Math.max(0, slots.size() - 1));
        for (int i = 0; i < itemSlots; i++) {
            chest.setItem(slots.get(i), pool.get(random.nextInt(pool.size())).copy());
        }
        int shardCount = shardMin + (shardMax > shardMin ? random.nextInt(shardMax - shardMin + 1) : 0);
        chest.setItem(slots.get(itemSlots), RelicboundMod.RELICS.createShardStack(shardCount));
    }

    private void pickScavengerTarget() {
        Object[][] pool;
        switch (RelicboundMod.STATE.getServerWeek()) {
            case 1 -> pool = new Object[][]{
                    {Items.IRON_INGOT, 16},
                    {Items.COPPER_INGOT, 24},
                    {Items.COAL, 24},
                    {Items.OAK_LOG, 24},
                    {Items.LAPIS_LAZULI, 16},
                    {Items.COOKED_BEEF, 16}
            };
            case 2 -> pool = new Object[][]{
                    {Items.GOLD_INGOT, 12},
                    {Items.DIAMOND, 6},
                    {Items.BLAZE_ROD, 6},
                    {Items.ENDER_PEARL, 8},
                    {Items.OBSIDIAN, 16},
                    {Items.AMETHYST_SHARD, 12}
            };
            default -> pool = new Object[][]{
                    {Items.NETHERITE_SCRAP, 3},
                    {Items.EMERALD_BLOCK, 3},
                    {Items.GHAST_TEAR, 3},
                    {Items.GLOWSTONE, 12},
                    {Items.CRYING_OBSIDIAN, 12},
                    {Items.PRISMARINE_CRYSTALS, 12}
            };
        }
        Object[] pick = pool[random.nextInt(pool.length)];
        scavengerItem = (Item) pick[0];
        scavengerCount = (int) pick[1];
    }

    // ------------------------------------------------------------------
    // Structure Hunt
    // ------------------------------------------------------------------

    /**
     * Chooses one structure or biome that is actually registered in this
     * world. Unknown IDs (for example a structure mod missing from the pack)
     * are silently skipped, so the event never hard-depends on a mod.
     */
    private boolean pickStructureHuntTarget(MinecraftServer server) {
        var structures = server.registryAccess().lookupOrThrow(Registries.STRUCTURE);
        var biomes = server.registryAccess().lookupOrThrow(Registries.BIOME);
        // id -> is-biome, so the submit check cannot guess the kind from a
        // namespace (Better End ships both structures and biomes).
        Map<String, Boolean> candidates = new LinkedHashMap<>();
        for (String id : RelicboundMod.CONFIG.structureHuntStructureIds) {
            if (isRegistered(structures, id)) candidates.put(id, false);
        }
        for (String id : RelicboundMod.CONFIG.structureHuntBiomeIds) {
            if (isRegistered(biomes, id)) candidates.put(id, true);
        }
        if (candidates.isEmpty()) {
            structureHuntTarget = null;
            structureHuntBiome = false;
            return false;
        }
        int index = random.nextInt(candidates.size());
        int i = 0;
        for (Map.Entry<String, Boolean> entry : candidates.entrySet()) {
            if (i++ < index) continue;
            structureHuntTarget = entry.getKey();
            structureHuntBiome = entry.getValue();
            break;
        }
        return structureHuntTarget != null;
    }

    private static boolean isRegistered(net.minecraft.core.Registry<?> registry, String id) {
        if (id == null || id.isBlank()) return false;
        try {
            return registry.containsKey(Identifier.parse(id));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private String structureHuntLabel() {
        if (structureHuntTarget == null) return "a modded landmark";
        String path = ContentTargets.path(structureHuntTarget).replace('_', ' ');
        String kind = structureHuntBiome ? "biome" : "structure";
        return path + " (" + kind + ")";
    }

    private boolean isAtStructureHuntTarget(ServerPlayer player) {
        if (structureHuntTarget == null) return false;
        BlockPos pos = player.blockPosition();
        if (structureHuntBiome) {
            return player.level().getBiome(pos).unwrapKey()
                    .map(key -> key.identifier().toString().equals(structureHuntTarget))
                    .orElse(false);
        }
        var start = player.level().structureManager().getStructureWithPieceAt(pos,
                holder -> holder.unwrapKey()
                        .map(key -> key.identifier().toString().equals(structureHuntTarget))
                        .orElse(false));
        return start != null;
    }

    // ------------------------------------------------------------------
    // King of the Hill
    // ------------------------------------------------------------------

    private void buildKothPad(ServerLevel level, BlockPos center) {
        level.getChunk(center.getX() >> 4, center.getZ() >> 4);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                boolean rim = Math.abs(dx) == 2 || Math.abs(dz) == 2;
                BlockState state;
                if (dx == 0 && dz == 0) {
                    state = Blocks.SEA_LANTERN.defaultBlockState();
                } else if (rim) {
                    state = Blocks.GOLD_BLOCK.defaultBlockState();
                } else {
                    state = Blocks.OBSIDIAN.defaultBlockState();
                }
                setEventBlock(level, center.offset(dx, 0, dz), state);
            }
        }
        // Clear headroom so the platform is actually playable.
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                for (int dy = 1; dy <= 2; dy++) {
                    BlockPos above = center.offset(dx, dy, dz);
                    if (!level.getBlockState(above).isAir()) {
                        setEventBlock(level, above, Blocks.AIR.defaultBlockState());
                    }
                }
            }
        }
    }

    /** Returns true when the event was won/finished this tick. */
    private boolean tickKoth(MinecraftServer server, long remSec) {
        if (eventPos == null || bossBar == null) return false;
        ServerLevel ow = server.overworld();
        int radius = Math.max(2, RelicboundMod.CONFIG.kothRadius);
        double radiusSq = radius * radius;
        double cx = eventPos.getX() + 0.5;
        double cz = eventPos.getZ() + 0.5;

        List<ServerPlayer> ring = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != ow || p.isSpectator() || p.isCreative() || !p.isAlive()) continue;
            // A phased weapon movement (Slipstream zip) cannot accrue capture.
            if (RelicboundMod.RELICS.isPhasedFromCapture(p)) continue;
            double dx = p.getX() - cx;
            double dz = p.getZ() - cz;
            if (dx * dx + dz * dz <= radiusSq
                    && Math.abs(p.getY() - (eventPos.getY() + 1)) <= 1.5) {
                ring.add(p);
            }
        }

        int cap = Math.max(1, RelicboundMod.CONFIG.kothCaptureSeconds);
        boolean contested = ring.size() >= 2 && !allAllied(ring);

        // Never let capture progress persist while the point is empty (holder
        // died, logged out, or walked away), otherwise the next arrival would
        // inherit progress they did not earn.
        if (ring.isEmpty()) {
            kothHolder = null;
            kothCaptureSeconds = 0;
        }

        if (!ring.isEmpty() && !contested) {
            ServerPlayer lead = ring.get(0);
            if (kothHolder != null) {
                boolean holderStillHere = false;
                for (ServerPlayer p : ring) {
                    if (p.getUUID().equals(kothHolder)) {
                        lead = p;
                        holderStillHere = true;
                        break;
                    }
                }
                if (!holderStillHere) kothCaptureSeconds = 0;
            }
            kothHolder = lead.getUUID();
            kothCaptureSeconds++;
            float progress = Math.min(1f, (float) kothCaptureSeconds / cap);
            bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos) + " — "
                    + lead.getName().getString() + " " + kothCaptureSeconds + "/" + cap + "s")
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            bossBar.setProgress(progress);
            bossBar.setColor(BossEvent.BossBarColor.YELLOW);

            // Celebratory capture particles.
            ow.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, cx, eventPos.getY() + 1.2, cz,
                    6, 1.2, 1.0, 1.2, 0.08);
            if (kothCaptureSeconds % 5 == 0) {
                ow.sendParticles(ParticleTypes.HAPPY_VILLAGER, cx, eventPos.getY() + 1.0, cz,
                        8, 1.6, 0.6, 1.6, 0.02);
            }

            if (kothCaptureSeconds >= cap) {
                winKoth(server, lead, ring);
                return true;
            }
        } else if (contested) {
            bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                    + " — CONTESTED! (" + formatTime(remSec) + ")")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
            bossBar.setProgress(Math.min(1f, (float) kothCaptureSeconds / cap));
            bossBar.setColor(BossEvent.BossBarColor.RED);
        } else {
            bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                    + " — Unclaimed (" + formatTime(remSec) + ")")
                    .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD));
            bossBar.setProgress(Math.min(1f, (float) kothCaptureSeconds / cap));
            bossBar.setColor(BossEvent.BossBarColor.YELLOW);
        }
        return false;
    }

    private boolean allAllied(List<ServerPlayer> ring) {
        if (ring.size() <= 1) return true;
        ServerPlayer lead = ring.get(0);
        for (int i = 1; i < ring.size(); i++) {
            if (!RelicboundMod.RELICS.isAlly(lead, ring.get(i))) return false;
        }
        return true;
    }

    private void winKoth(MinecraftServer server, ServerPlayer winner, List<ServerPlayer> ring) {
        for (ServerPlayer p : ring) {
            if (p.getUUID().equals(winner.getUUID())) {
                giveOrDrop(p, RelicboundMod.RELICS.createRelicTokenStack(1));
                giveOrDrop(p, RelicboundMod.RELICS.createShardStack(2));
                giveOrDrop(p, new ItemStack(Items.DIAMOND, 8));
            } else {
                giveOrDrop(p, RelicboundMod.RELICS.createShardStack(1));
                giveOrDrop(p, new ItemStack(Items.DIAMOND, 4));
            }
            RelicboundMod.QUESTS.onEventParticipated(p);
        }
        int allies = Math.max(0, ring.size() - 1);
        broadcast(server, winner.getName().getString() + " captured KING OF THE HILL at "
                + fmtPos(eventPos) + "! Winner: 1 Relic Token + 2 Shards + 8 Diamonds"
                + (allies > 0 ? " (" + allies + " ally/allies also rewarded)" : "") + ".",
                ChatFormatting.GOLD);
        if (eventPos != null) {
            ServerLevel ow = server.overworld();
            ow.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, eventPos.getX() + 0.5,
                    eventPos.getY() + 1.5, eventPos.getZ() + 0.5, 80, 2.0, 2.0, 2.0, 0.25);
            ow.sendParticles(ParticleTypes.FIREWORK, eventPos.getX() + 0.5,
                    eventPos.getY() + 2.0, eventPos.getZ() + 0.5, 40, 1.5, 1.5, 1.5, 0.1);
            ow.playSound(null, eventPos, SoundEvents.FIREWORK_ROCKET_LARGE_BLAST, SoundSource.MASTER, 1.0f, 1.0f);
        }
        finishCurrentEvent(server, true);
    }

    // ------------------------------------------------------------------
    // Bounty Hunt
    // ------------------------------------------------------------------

    private List<ServerPlayer> eligibleBountyTargets(MinecraftServer server) {
        List<ServerPlayer> eligible = new ArrayList<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.isCreative() || p.isSpectator() || !p.isAlive()) continue;
            if (RelicboundMod.TOURNAMENTS.isParticipant(p.getUUID())) continue;
            eligible.add(p);
        }
        return eligible;
    }

    private int countEligibleBountyTargets(MinecraftServer server) {
        return eligibleBountyTargets(server).size();
    }

    private ServerPlayer selectBountyTarget(MinecraftServer server) {
        List<ServerPlayer> eligible = eligibleBountyTargets(server);
        if (eligible.isEmpty()) return null;
        List<ServerPlayer> mythic = new ArrayList<>();
        for (ServerPlayer p : eligible) {
            if (carriesMythicRelic(p)) mythic.add(p);
        }
        List<ServerPlayer> pool = mythic.isEmpty() ? eligible : mythic;
        return pool.get(random.nextInt(pool.size()));
    }

    private boolean carriesMythicRelic(ServerPlayer p) {
        if (RelicboundMod.RELICS.isMythicStack(p.getMainHandItem())
                || RelicboundMod.RELICS.isMythicStack(p.getOffhandItem())) {
            return true;
        }
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
            if (RelicboundMod.RELICS.isMythicStack(p.getInventory().getItem(i))) return true;
        }
        return false;
    }

    private void pingBounty(MinecraftServer server, ServerPlayer target) {
        BlockPos p = target.blockPosition();
        int jitterX = random.nextInt(101) - 50;
        int jitterZ = random.nextInt(101) - 50;
        int approxX = p.getX() + jitterX;
        int approxZ = p.getZ() + jitterZ;
        target.addEffect(new MobEffectInstance(MobEffects.GLOWING, 100, 0, false, false));
        broadcast(server, "Bounty ping: " + target.getName().getString() + " was seen near ("
                + approxX + ", ~, " + approxZ + ") — move!", ChatFormatting.RED);
        if (target.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.WITCH, target.getX(), target.getY() + 1.0, target.getZ(),
                    20, 1.0, 1.0, 1.0, 0.05);
            sl.playSound(null, target.blockPosition(), SoundEvents.NOTE_BLOCK_PLING.value(),
                    SoundSource.PLAYERS, 0.8f, 1.4f);
        }
    }

    private void finishBountySurvival(MinecraftServer server) {
        ServerPlayer target = bountyTarget != null
                ? server.getPlayerList().getPlayer(bountyTarget) : null;
        if (isEligible(target)) {
            giveOrDrop(target, RelicboundMod.RELICS.createShardStack(2));
            giveOrDrop(target, new ItemStack(Items.DIAMOND, 6));
            RelicboundMod.QUESTS.onEventParticipated(target);
            broadcast(server, target.getName().getString() + " survived the BOUNTY HUNT! Reward: "
                    + "2 Relic Shards + 6 Diamonds.", ChatFormatting.GOLD);
        } else {
            broadcast(server, "The BOUNTY HUNT ended — the target escaped offline.", ChatFormatting.GRAY);
        }
        finishCurrentEvent(server, true);
    }

    // ------------------------------------------------------------------
    // Meteor Shower
    // ------------------------------------------------------------------

    private void buildMeteorCore(ServerLevel level, BlockPos center) {
        level.getChunk(center.getX() >> 4, center.getZ() >> 4);
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                boolean rim = Math.abs(dx) == 2 || Math.abs(dz) == 2;
                BlockState state;
                if (rim) {
                    state = Blocks.CRYING_OBSIDIAN.defaultBlockState();
                } else if (((dx + dz) & 1) == 0) {
                    state = Blocks.MAGMA_BLOCK.defaultBlockState();
                } else {
                    state = Blocks.GILDED_BLACKSTONE.defaultBlockState();
                }
                setEventBlock(level, center.offset(dx, 0, dz), state);
            }
        }
        BlockPos chestPos = center.above();
        setEventBlock(level, chestPos, Blocks.CHEST.defaultBlockState());
        eventChestPos = chestPos;
        if (level.getBlockEntity(chestPos) instanceof ChestBlockEntity chest) {
            fillEventChest(chest, RelicboundMod.STATE.getServerWeek(), false);
        }
        // Ensure the chest can be opened.
        BlockPos aboveChest = chestPos.above();
        if (!level.getBlockState(aboveChest).isAir()) {
            setEventBlock(level, aboveChest, Blocks.AIR.defaultBlockState());
        }

        double cx = center.getX() + 0.5;
        double cy = center.getY() + 1.5;
        double cz = center.getZ() + 0.5;
        level.sendParticles(ParticleTypes.EXPLOSION_EMITTER, cx, cy, cz, 4, 1.0, 1.0, 1.0, 0.0);
        level.sendParticles(ParticleTypes.FLAME, cx, cy, cz, 90, 2.0, 1.5, 2.0, 0.08);
        level.sendParticles(ParticleTypes.PORTAL, cx, cy, cz, 70, 1.8, 1.5, 1.8, 0.12);
        level.playSound(null, center, SoundEvents.GENERIC_EXPLODE.value(), SoundSource.HOSTILE, 1.5f, 0.7f);
        level.playSound(null, center, SoundEvents.PORTAL_TRAVEL, SoundSource.HOSTILE, 1.0f, 0.8f);
    }

    private void spawnMeteorGuards(MinecraftServer server, ServerLevel level, BlockPos center) {
        int count = 4 + random.nextInt(3); // 4-6 guards
        for (int i = 0; i < count; i++) {
            LivingEntity guard = null;
            if (random.nextDouble() < 0.30) {
                guard = trySpawnModdedBoss(level, false);
            }
            if (guard == null) {
                guard = (random.nextBoolean()
                        ? EntityTypes.BLAZE.create(level, EntitySpawnReason.EVENT)
                        : EntityTypes.WITHER_SKELETON.create(level, EntitySpawnReason.EVENT));
            }
            if (guard == null) continue;
            double ox = (random.nextDouble() - 0.5) * 5.0;
            double oz = (random.nextDouble() - 0.5) * 5.0;
            guard.setPos(center.getX() + 0.5 + ox, center.getY() + 1.0, center.getZ() + 0.5 + oz);
            guard.setCustomName(Component.literal("Meteor Guard").withStyle(
                    ChatFormatting.DARK_RED, ChatFormatting.BOLD));
            guard.setCustomNameVisible(true);
            if (guard instanceof net.minecraft.world.entity.Mob mob) {
                mob.setPersistenceRequired();
            }
            guard.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 600, 0, false, false));
            level.addFreshEntity(guard);
            eventGuardUuids.add(guard.getUUID());
        }
    }

    // ------------------------------------------------------------------
    // Shared terrain bookkeeping
    // ------------------------------------------------------------------

    private void setEventBlock(ServerLevel level, BlockPos pos, BlockState state) {
        BlockPos key = pos.immutable();
        eventBlocks.putIfAbsent(key, level.getBlockState(key));
        level.setBlock(key, state, state.isAir() ? CLEAR_FLAGS : 3);
    }

    private void restoreEventBlocks(MinecraftServer server) {
        if (eventBlocks.isEmpty()) return;
        ServerLevel level = server.overworld();
        // Restore top-down so supports exist before attached blocks are placed,
        // and never let a neighbour update pop torches/lanterns as item drops.
        List<Map.Entry<BlockPos, BlockState>> entries = new ArrayList<>(eventBlocks.entrySet());
        entries.sort((a, b) -> Integer.compare(b.getKey().getY(), a.getKey().getY()));
        BlockPos min = null;
        BlockPos max = null;
        for (Map.Entry<BlockPos, BlockState> entry : entries) {
            BlockPos pos = entry.getKey();
            min = min == null ? pos : new BlockPos(
                    Math.min(min.getX(), pos.getX()),
                    Math.min(min.getY(), pos.getY()),
                    Math.min(min.getZ(), pos.getZ()));
            max = max == null ? pos : new BlockPos(
                    Math.max(max.getX(), pos.getX()),
                    Math.max(max.getY(), pos.getY()),
                    Math.max(max.getZ(), pos.getZ()));
            level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
            level.setBlock(pos, entry.getValue(), CLEAR_FLAGS);
        }
        eventBlocks.clear();
        if (min != null && max != null) {
            scheduleItemSweep(server, level, min, max);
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
        // Only sweep the event structure's own footprint. The old version
        // reached 96 blocks below the placement height, which silently deleted
        // items in nearby player bases, farms and underground storage.
        double sweepMinY = Math.max(level.getMinY(), min.getY() - 2.0);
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

    /** Event rewards are for survival participants; creative/spectator are for testing only. */
    private static boolean isEligible(ServerPlayer p) {
        return p != null && p.isAlive() && !p.isCreative() && !p.isSpectator();
    }

    public boolean trySubmitScavenger(MinecraftServer server, ServerPlayer player) {
        if (player == null) return false;
        if (!isEligible(player)) {
            player.sendSystemMessage(Component.literal(
                    "[Relicbound] Only survival players can submit event objectives.").withStyle(ChatFormatting.RED));
            return false;
        }
        if (activeEvent == EventKind.STRUCTURE_HUNT) {
            return trySubmitStructureHunt(server, player);
        }
        if (activeEvent != EventKind.SCAVENGER_RUSH || scavengerItem == null) {
            player.sendSystemMessage(Component.literal("[Relicbound] No Scavenger Rush or Structure Hunt is active right now.").withStyle(ChatFormatting.RED));
            return false;
        }
        int have = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(scavengerItem)) have += s.getCount();
        }
        if (have < scavengerCount) {
            player.sendSystemMessage(Component.literal("[Relicbound] You need " + scavengerCount + "x " + scavengerItem.getName(new ItemStack(scavengerItem)).getString() + " (have " + have + ").").withStyle(ChatFormatting.RED));
            return false;
        }
        int rem = scavengerCount;
        for (int i = 0; i < player.getInventory().getContainerSize() && rem > 0; i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (s.is(scavengerItem)) {
                int take = Math.min(rem, s.getCount());
                s.shrink(take);
                rem -= take;
            }
        }
        giveOrDrop(player, new ItemStack(Items.DIAMOND, 6));
        giveOrDrop(player, new ItemStack(Items.GOLDEN_APPLE, 2));
        giveOrDrop(player, RelicboundMod.RELICS.createShardStack(1));
        broadcast(server, player.getName().getString() + " won the SCAVENGER RUSH and claimed 6 Diamonds + 1 Relic Shard!", ChatFormatting.GREEN);
        finishCurrentEvent(server, true);
        return true;
    }

    private boolean trySubmitStructureHunt(MinecraftServer server, ServerPlayer player) {
        if (structureHuntTarget == null) {
            player.sendSystemMessage(Component.literal("[Relicbound] No Structure Hunt target is active right now.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!isAtStructureHuntTarget(player)) {
            player.sendSystemMessage(Component.literal("[Relicbound] You must be inside "
                    + structureHuntLabel() + " to submit.").withStyle(ChatFormatting.RED));
            return false;
        }
        giveOrDrop(player, RelicboundMod.RELICS.createRelicTokenStack(1));
        giveOrDrop(player, RelicboundMod.RELICS.createShardStack(2));
        giveOrDrop(player, new ItemStack(Items.DIAMOND, 8));
        broadcast(server, player.getName().getString() + " reached " + structureHuntLabel()
                + " and won the STRUCTURE HUNT — 1 Relic Token + 2 Shards + 8 Diamonds!",
                ChatFormatting.AQUA);
        finishCurrentEvent(server, true);
        return true;
    }

    /**
     * Called from ALLOW_DEATH, before the inventory is dropped, so the broadcast
     * can still see which relic(s) the player was carrying. (AFTER_DEATH runs
     * after vanilla has already dropped/cleared the inventory.)
     */
    public void announceRelicDrop(ServerPlayer deadPlayer) {
        MinecraftServer server = deadPlayer.level().getServer();
        if (server == null) return;
        // KeepInventory means nothing actually drops, so a "fell carrying" alert
        // would be misleading (and would leak positions for no reason).
        if (deadPlayer.level().getGameRules().get(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY)) return;
        BlockPos dp = deadPlayer.blockPosition();
        for (int i = 0; i < deadPlayer.getInventory().getContainerSize(); i++) {
            ItemStack stack = deadPlayer.getInventory().getItem(i);
            RelicType rt = RelicboundMod.RELICS.getRelicType(stack);
            if (rt == null || rt == RelicType.ARCHITECT_SCEPTER) continue;
            if (RelicboundMod.RELICS.isMythicStack(stack)) {
                broadcast(server, "MYTHIC DROP! " + deadPlayer.getName().getString()
                        + " fell carrying MYTHIC " + rt.displayName + " at " + fmtPos(dp) + "!", ChatFormatting.LIGHT_PURPLE);
                DiscordEventWebhook.postMythicHolderChange(rt.displayName, "Unclaimed",
                        "Dropped by " + deadPlayer.getName().getString());
            } else {
                broadcast(server, deadPlayer.getName().getString()
                        + " fell carrying " + rt.displayName + " at " + fmtPos(dp) + "!", ChatFormatting.RED);
            }
        }
    }

    /** Tracks per-player damage against the currently active boss. */
    public void onEntityDamaged(LivingEntity entity, DamageSource source, float damageTaken) {
        if (entity instanceof ServerPlayer victim
                && source.getEntity() instanceof ServerPlayer attacker
                && !attacker.getUUID().equals(victim.getUUID())) {
            markPvpCombat(attacker, victim);
        }
        if (activeBossUuid == null || damageTaken <= 0f) return;
        if (!entity.getUUID().equals(activeBossUuid)) return;
        if (!(source.getEntity() instanceof ServerPlayer sp) || !isEligible(sp)) return;
        bossDamageByPlayer.merge(sp.getUUID(), (double) damageTaken, Double::sum);
        bossDamagerNames.put(sp.getUUID(), sp.getName().getString());
    }

    /**
     * Called from ALLOW_DEATH before the entity is removed/dead. Fatal damage
     * never reaches AFTER_DAMAGE (vanilla skips it once isDeadOrDying() is
     * true), so the killing blow must be credited here or a boss killed in one
     * hit would show no damage attribution.
     */
    public void onBossFatalDamage(LivingEntity entity, DamageSource source, float incomingAmount) {
        if (activeBossUuid == null || entity == null || source == null || incomingAmount <= 0f) return;
        if (!entity.getUUID().equals(activeBossUuid)) return;
        if (!(source.getEntity() instanceof ServerPlayer sp) || !isEligible(sp)) return;

        float health = Math.max(0f, entity.getHealth());
        float credited = Math.min(incomingAmount, health);
        if (credited <= 0f) {
            // Health is already clamped to 0 by the time ALLOW_DEATH fires.
            // Attribute the fatal hit (bounded by max HP) instead of zero.
            credited = Math.min(incomingAmount, Math.max(1f, entity.getMaxHealth()));
        }
        if (credited <= 0f) return;
        bossDamageByPlayer.merge(sp.getUUID(), (double) credited, Double::sum);
        bossDamagerNames.put(sp.getUUID(), sp.getName().getString());
    }

    /** Immediately ends a Bounty Hunt when its marked target disconnects. */
    public void onPlayerDisconnect(MinecraftServer server, UUID uuid) {
        if (server == null || uuid == null) return;
        clearCombatTag(uuid);
        if (activeEvent == EventKind.BOUNTY_HUNT && uuid.equals(bountyTarget)) {
            broadcast(server, "The Bounty target went offline — the hunt is cancelled.", ChatFormatting.RED);
            finishCurrentEvent(server, true);
        }
    }

    public void onEntityDeath(MinecraftServer server, LivingEntity entity, ServerPlayer killer) {
        // Boss Raid kill
        if (activeBossUuid != null && entity.getUUID().equals(activeBossUuid)) {
            boolean mythic = (activeEvent == EventKind.MYTHIC_BOSS_RAID);
            float maxHp = Math.max(1.0f, entity.getMaxHealth());
            String bossName = activeBossName != null && !activeBossName.isBlank()
                    ? activeBossName
                    : (entity.getCustomName() != null
                            ? entity.getCustomName().getString()
                            : (mythic ? "MYTHIC BOSS" : "RAID BOSS"));

            List<Map.Entry<UUID, Double>> ranking = new ArrayList<>(bossDamageByPlayer.entrySet());
            ranking.sort(Map.Entry.<UUID, Double>comparingByValue().reversed());
            ServerPlayer topDamager = null;
            for (Map.Entry<UUID, Double> entry : ranking) {
                ServerPlayer candidate = server.getPlayerList().getPlayer(entry.getKey());
                if (isEligible(candidate)) {
                    topDamager = candidate;
                    break;
                }
            }

            // MVP is the top damage contributor; fall back to the killer when
            // no player damage was recorded.
            UUID mvpUuid = null;
            String mvpName = "Unknown";
            double mvpDamage = 0.0;
            if (!ranking.isEmpty()) {
                Map.Entry<UUID, Double> top = ranking.get(0);
                mvpUuid = top.getKey();
                mvpDamage = top.getValue();
                ServerPlayer mvpOnline = server.getPlayerList().getPlayer(mvpUuid);
                mvpName = mvpOnline != null
                        ? mvpOnline.getName().getString()
                        : bossDamagerNames.getOrDefault(mvpUuid, RelicboundMod.STATE.displayName(mvpUuid));
            } else if (isEligible(killer)) {
                mvpUuid = killer.getUUID();
                mvpName = killer.getName().getString();
            }

            // The killer gets full credit; if no eligible killer was resolved
            // (e.g. a DoT or a creative tester), the #1 damage dealer inherits
            // the kill rewards.
            ServerPlayer primary = isEligible(killer) ? killer : topDamager;
            if (primary != null) {
                ServerPlayer creditedKiller = isEligible(killer) ? killer : primary;
                if (creditedKiller != null) {
                    RelicboundMod.STATE.recordBossKill(
                            creditedKiller.getUUID(), creditedKiller.getName().getString());
                }
                if (mvpUuid != null) {
                    RelicboundMod.STATE.recordBossMvp(mvpUuid, mvpName);
                }
                if (server != null) RelicboundMod.STATE.save(server);
                giveOrDrop(primary, new ItemStack(Items.DIAMOND, mythic ? 16 : 8));
                giveOrDrop(primary, new ItemStack(Items.GOLDEN_APPLE, mythic ? 4 : 2));
                giveOrDrop(primary, RelicboundMod.RELICS.createShardStack(mythic ? 4 : 2));
                boolean unlocked = RelicboundMod.STATE.areRelicsUnlocked(RelicboundMod.CONFIG);
                if (unlocked) {
                    if (mythic && !RelicboundMod.STATE.getUnclaimedMythics().isEmpty()) {
                        // giveSpecificMythic centralises the holder-change webhook post.
                        RelicboundMod.RELICS.awardUnclaimedMythic(server, primary);
                    } else if (RelicboundMod.RELICS.hasRelicAvailable()
                            && (mythic || random.nextDouble() < RelicboundMod.CONFIG.highStakesRelicDropChance)) {
                        RelicboundMod.RELICS.awardUnclaimedRelic(server, primary);
                    }
                }
                broadcast(server, primary.getName().getString() + " slew the "
                        + (mythic ? "MYTHIC OVERLORD" : "RELICBOUND WARLORD") + "!", ChatFormatting.GOLD);
                RelicboundMod.QUESTS.onBossDefeated(primary, mythic);
            } else if (mvpUuid != null) {
                RelicboundMod.STATE.recordBossMvp(mvpUuid, mvpName);
                if (server != null) RelicboundMod.STATE.save(server);
            }

            // Clean top-3 damage breakdown.
            broadcast(server, "=== Boss Damage — Top 3 ===", ChatFormatting.GOLD);
            if (ranking.isEmpty()) {
                broadcast(server, "No player damage was recorded.", ChatFormatting.GRAY);
            } else {
                int shown = 0;
                for (Map.Entry<UUID, Double> entry : ranking) {
                    if (shown >= 3) break;
                    shown++;
                    String name = bossDamagerNames.getOrDefault(entry.getKey(), "Unknown");
                    double dmg = entry.getValue();
                    double pct = Math.max(0.0, Math.min(100.0, dmg / maxHp * 100.0));
                    ChatFormatting color = shown == 1 ? ChatFormatting.GOLD : ChatFormatting.WHITE;
                    broadcast(server, " #" + shown + " " + name + " — " + String.format("%.1f", dmg)
                            + " dmg (" + String.format("%.1f", pct) + "%)", color);
                }
            }
            if (mvpUuid != null) {
                broadcast(server, "★ BOSS MVP: " + mvpName + " — "
                        + String.format("%.1f", mvpDamage) + " damage!", ChatFormatting.GOLD);
            } else {
                broadcast(server, "★ BOSS MVP: none recorded.", ChatFormatting.GRAY);
            }
            DiscordEventWebhook.postBossDefeated(bossName, mvpUuid != null ? mvpName : "No player");

            // Assist rewards: >= 10% of max HP. The primary/killer is skipped
            // because they already received the full kill reward above.
            float assistThreshold = maxHp * 0.10f;
            for (Map.Entry<UUID, Double> entry : ranking) {
                if (entry.getValue() < assistThreshold) continue;
                ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
                if (!isEligible(p)) continue;
                if (primary != null && p.getUUID().equals(primary.getUUID())) continue;
                giveOrDrop(p, RelicboundMod.RELICS.createShardStack(mythic ? 2 : 1));
                RelicboundMod.QUESTS.onBossDefeated(p, mythic);
                p.sendSystemMessage(Component.literal("[Relicbound] Boss assist reward: +" + (mythic ? 2 : 1)
                        + " Relic Shard(s)!").withStyle(ChatFormatting.AQUA));
            }

            maybeDropEndEye(server, primary, mythic);

            activeBossUuid = null;
            finishCurrentEvent(server, true);
            return;
        }

        // Bounty Hunt target killed by another player
        if (activeEvent == EventKind.BOUNTY_HUNT && bountyTarget != null
                && entity.getUUID().equals(bountyTarget)) {
            if (isEligible(killer) && !killer.getUUID().equals(bountyTarget)) {
                giveOrDrop(killer, RelicboundMod.RELICS.createShardStack(3));
                giveOrDrop(killer, new ItemStack(Items.DIAMOND, 8));
                RelicboundMod.QUESTS.onEventParticipated(killer);
                broadcast(server, killer.getName().getString() + " collected the bounty on "
                        + bountyTargetName + "! Reward: 3 Relic Shards + 8 Diamonds!", ChatFormatting.GOLD);
            } else {
                broadcast(server, "The bounty on " + bountyTargetName
                        + " ended without a valid hunter.", ChatFormatting.GRAY);
            }
            finishCurrentEvent(server, true);
            return;
        }

        // Blood Moon bonus drops & kill tracking
        if ((activeEvent == EventKind.BLOOD_MOON || activeEvent == EventKind.MYTHIC_BLOOD_MOON)
                && entity instanceof Enemy && !(entity instanceof ServerPlayer) && isEligible(killer)) {
            bloodMoonKills.merge(killer.getUUID(), 1, Integer::sum);
            killer.giveExperiencePoints(activeEvent == EventKind.MYTHIC_BLOOD_MOON ? 20 : 10);
            // One extra loot roll from the mob's own loot table delivers the
            // advertised 2x drops. Bosses/guard entities are excluded so an
            // event guard cannot be farmed for a second full drop table.
            if (!eventGuardUuids.contains(entity.getUUID())
                    && (activeBossUuid == null || !entity.getUUID().equals(activeBossUuid))) {
                dropBloodMoonBonusLoot(entity, killer);
            }
        }
    }

    /**
     * Rolls the entity's loot table once more on behalf of {@code killer}.
     * The normal death drop already happened in vanilla, so a single extra
     * roll is what makes Blood Moon a true 2x drop event. The ThreadLocal
     * guard keeps any item-spawn side effects from re-entering this handler.
     */
    private void dropBloodMoonBonusLoot(LivingEntity entity, ServerPlayer killer) {
        if (Boolean.TRUE.equals(bonusLootRollInProgress.get())) return;
        if (entity == null || killer == null) return;
        if (!(entity.level() instanceof ServerLevel level)) return;
        Optional<ResourceKey<LootTable>> table = entity.getLootTable();
        if (table.isEmpty()) return;
        bonusLootRollInProgress.set(Boolean.TRUE);
        try {
            DamageSource source = level.damageSources().playerAttack(killer);
            entity.dropFromLootTable(level, source, true, table.get());
        } catch (Throwable t) {
            // A modded loot table must never crash the death handler.
            RelicboundMod.LOGGER.warn("[Relicbound] Blood Moon bonus drop failed for {}: {}",
                    entity.getType(), t.getMessage());
        } finally {
            bonusLootRollInProgress.set(Boolean.FALSE);
        }
    }

    /**
     * End Remastered integration: rolls a boss eye drop and gives an unseen
     * endrem eye when possible. No-ops when endrem is not installed.
     */
    private void maybeDropEndEye(MinecraftServer server, ServerPlayer recipient, boolean mythic) {
        if (recipient == null) return;
        double chance = mythic
                ? RelicboundMod.CONFIG.mythicBossEyeDropChance
                : RelicboundMod.CONFIG.normalBossEyeDropChance;
        if (!(random.nextDouble() < chance)) return;

        List<Item> eyes = new ArrayList<>();
        for (Identifier id : BuiltInRegistries.ITEM.keySet()) {
            if (!"endrem".equals(id.getNamespace())) continue;
            if (!id.getPath().contains("eye")) continue;
            Item item = BuiltInRegistries.ITEM.getValue(id);
            if (item != null) eyes.add(item);
        }
        if (eyes.isEmpty()) return; // grace: endrem not loaded in this dev run

        Set<String> seen = RelicboundMod.QUESTS.getSeenEyes(recipient);
        List<Item> unseen = new ArrayList<>();
        for (Item eye : eyes) {
            if (!seen.contains(BuiltInRegistries.ITEM.getKey(eye).toString())) {
                unseen.add(eye);
            }
        }
        // Once every eye has been collected there is nothing left to award;
        // falling back to the full pool would keep injecting duplicate eyes.
        if (unseen.isEmpty()) return;
        List<Item> pool = unseen;
        Item chosen = pool.get(random.nextInt(pool.size()));
        ItemStack eyeStack = new ItemStack(chosen);
        giveOrDrop(recipient, eyeStack);
        RelicboundMod.QUESTS.markEyeSeen(recipient,
                BuiltInRegistries.ITEM.getKey(chosen).toString());

        broadcast(server, recipient.getName().getString() + " recovered a legendary End Remastered eye: "
                + chosen.getName(eyeStack).getString() + "!", ChatFormatting.GOLD);
        broadcast(server, "The End grows closer...", ChatFormatting.LIGHT_PURPLE);
        recipient.level().playSound(null, recipient.blockPosition(), SoundEvents.ENDER_EYE_LAUNCH,
                SoundSource.PLAYERS, 1.0f, 0.7f);
    }

    public void finishCurrentEvent(MinecraftServer server, boolean silent) {
        EventKind endingEvent = activeEvent;
        boolean wasBloodMoon = endingEvent == EventKind.BLOOD_MOON
                || endingEvent == EventKind.MYTHIC_BLOOD_MOON;
        if ((activeEvent == EventKind.BLOOD_MOON || activeEvent == EventKind.MYTHIC_BLOOD_MOON) && !silent && !bloodMoonKills.isEmpty()) {
            boolean mythic = (activeEvent == EventKind.MYTHIC_BLOOD_MOON);
            UUID top = bloodMoonKills.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            if (top != null) {
                ServerPlayer winner = server.getPlayerList().getPlayer(top);
                if (isEligible(winner)) {
                    giveOrDrop(winner, RelicboundMod.RELICS.createShardStack(mythic ? 3 : 1));
                    if (mythic) giveOrDrop(winner, new ItemStack(Items.DIAMOND, 12));
                    broadcast(server, (mythic ? "Mythic " : "") + "Blood Moon ended! Top slayer: " + winner.getName().getString()
                            + " (" + bloodMoonKills.get(top) + " kills) — awarded " + (mythic ? "3 Relic Shards + 12 Diamonds!" : "1 Relic Shard!"),
                            mythic ? ChatFormatting.DARK_PURPLE : ChatFormatting.RED);
                }
            }
        }
        if (activeEvent == EventKind.BLACKOUT) {
            clearBlackoutTeam(server);
        }
        // Restore any temporary terrain (KOTH pad / Meteor core), clearing event chests.
        restoreEventBlocks(server);
        // Meteor guards belong to the event and should not linger after it ends.
        if (!eventGuardUuids.isEmpty()) {
            ServerLevel ow = server.overworld();
            for (UUID guardId : eventGuardUuids) {
                var guard = ow.getEntity(guardId);
                if (guard != null) guard.discard();
            }
            eventGuardUuids.clear();
        }
        // A timed-out boss should not linger in the world with event buffs.
        if (activeBossUuid != null) {
            ServerLevel ow = server.overworld();
            // Force-load the boss's chunk first: a persistent boss left in an
            // unloaded chunk would otherwise be orphaned forever.
            if (lastBossPos != null) {
                ow.getChunk(lastBossPos.getX() >> 4, lastBossPos.getZ() >> 4);
            }
            var boss = ow.getEntity(activeBossUuid);
            if (boss != null) boss.discard();
            activeBossUuid = null;
        }
        lastBossPos = null;
        if (bossBar != null) {
            bossBar.removeAllPlayers();
            bossBar = null;
        }
        activeEvent = EventKind.NONE;
        activeBossUuid = null;
        activeBossName = "";
        bossPhase = 0;
        shockwaveAtTick = -1L;
        shockwaveCenter = null;
        hazardBlastAtTick = -1L;
        hazardBlastCenter = null;
        nextEnrageBlastTick = 0L;
        eventPos = null;
        eventChestPos = null;
        kothHolder = null;
        kothCaptureSeconds = 0;
        bountyTarget = null;
        bountyTargetName = "";
        nextBountyPingTick = 0;
        structureHuntTarget = null;
        structureHuntBiome = false;
        bloodMoonKills.clear();
        bossDamageByPlayer.clear();
        bossDamagerNames.clear();
        if (wasBloodMoon) {
            DiscordEventWebhook.postBloodMoon(false);
        }
        // Clean end: terrain and event entities are already restored/removed,
        // so the crash marker must not survive into the next startup.
        deleteEventMarker(server);
        if (!silent) {
            broadcast(server, "The Relicbound Event has ended.", ChatFormatting.GRAY);
        }
    }

    private void buffNearbyMonsters(MinecraftServer server) {
        buffNearbyMonsters(server, false);
    }

    private void buffNearbyMonsters(MinecraftServer server, boolean mythic) {
        int amp = mythic ? 1 : 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerLevel sl = (ServerLevel) p.level();
            AABB box = p.getBoundingBox().inflate(32);
            for (Monster m : sl.getEntitiesOfClass(Monster.class, box)) {
                m.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 60, amp, true, false));
                m.addEffect(new MobEffectInstance(MobEffects.SPEED, 60, amp, true, false));
                sl.sendParticles(mythic ? ParticleTypes.WITCH : ParticleTypes.FLAME, m.getX(), m.getY() + 1.0, m.getZ(), 4, 0.35, 0.5, 0.35, 0.02);
                sl.sendParticles(ParticleTypes.CRIMSON_SPORE, m.getX(), m.getY() + 1.0, m.getZ(), 6, 0.4, 0.6, 0.4, 0.02);
            }
        }
    }

    private void applyBlackoutTeam(MinecraftServer server) {
        Scoreboard sb = server.getScoreboard();
        PlayerTeam team = sb.getPlayerTeam(BLACKOUT_TEAM);
        if (team == null) {
            team = sb.addPlayerTeam(BLACKOUT_TEAM);
            team.setNameTagVisibility(Team.Visibility.NEVER);
        }
        boolean changed = false;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            String name = p.getScoreboardName();
            PlayerTeam current = sb.getPlayersTeam(name);
            if (current != null && !BLACKOUT_TEAM.equals(current.getName())) {
                String previous = blackoutPriorTeams.put(p.getUUID(), current.getName());
                if (!current.getName().equals(previous)) changed = true;
            }
            sb.addPlayerToTeam(name, team);
        }
        // Persist the team mapping so a crash can restore it on next boot.
        if (changed) saveBlackoutPriorTeams(server);
    }

    private void clearBlackoutTeam(MinecraftServer server) {
        // Restore players while the synthetic team still exists; removing the
        // team first would permanently erase genuine scoreboard membership.
        restoreBlackoutTeams(server);
        Scoreboard sb = server.getScoreboard();
        PlayerTeam team = sb.getPlayerTeam(BLACKOUT_TEAM);
        if (team != null) {
            sb.removePlayerTeam(team);
        }
        blackoutPriorTeams.clear();
        deleteBlackoutPriorFile(server);
    }

    /**
     * Deletes a synthetic Blackout team left behind by an unclean shutdown and
     * restores the real teams captured before the crash. Offline players stay
     * in the persisted map and are restored from {@link #tick} when they rejoin.
     */
    public void cleanupStaleBlackoutTeam(MinecraftServer server) {
        if (server == null) return;
        // A crashed event may also have left terrain/entities behind.
        cleanupStaleEventMarker(server);

        loadBlackoutPriorTeams(server);
        restoreBlackoutTeams(server);
        Scoreboard sb = server.getScoreboard();
        PlayerTeam team = sb.getPlayerTeam(BLACKOUT_TEAM);
        if (team != null) {
            sb.removePlayerTeam(team);
            RelicboundMod.LOGGER.warn("[Relicbound] Removed stale {} scoreboard team on startup", BLACKOUT_TEAM);
        }
        if (blackoutPriorTeams.isEmpty()) {
            deleteBlackoutPriorFile(server);
        } else {
            // Keep mappings for players who were offline during startup.
            saveBlackoutPriorTeams(server);
        }
    }

    /** Restores remembered teams for online players, returning how many were handled. */
    private int restoreBlackoutTeams(MinecraftServer server) {
        Scoreboard sb = server.getScoreboard();
        int handled = 0;
        Iterator<Map.Entry<UUID, String>> it = blackoutPriorTeams.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, String> entry = it.next();
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null) continue;
            handled++;
            PlayerTeam prior = sb.getPlayerTeam(entry.getValue());
            if (prior != null) {
                sb.addPlayerToTeam(player.getScoreboardName(), prior);
            }
            it.remove();
        }
        return handled;
    }

    /** Retries pending Blackout restores when an affected player rejoins. */
    private void tickPendingBlackoutRestores(MinecraftServer server) {
        if (blackoutPriorTeams.isEmpty()) return;
        if (activeEvent == EventKind.BLACKOUT) return;
        if (restoreBlackoutTeams(server) <= 0) return;
        if (blackoutPriorTeams.isEmpty()) {
            deleteBlackoutPriorFile(server);
        } else {
            saveBlackoutPriorTeams(server);
        }
    }

    private static Path blackoutPriorFilePath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.DATA).resolve("relicbound_blackout.json");
    }

    private void saveBlackoutPriorTeams(MinecraftServer server) {
        Map<String, String> persisted = new LinkedHashMap<>();
        for (Map.Entry<UUID, String> entry : blackoutPriorTeams.entrySet()) {
            persisted.put(entry.getKey().toString(), entry.getValue());
        }
        writeJsonAtomic(blackoutPriorFilePath(server), EVENT_MARKER_GSON.toJson(persisted));
    }

    private void loadBlackoutPriorTeams(MinecraftServer server) {
        Path file = blackoutPriorFilePath(server);
        if (!Files.exists(file)) return;
        try {
            var type = new TypeToken<Map<String, String>>() {}.getType();
            Map<String, String> loaded = EVENT_MARKER_GSON.fromJson(Files.readString(file), type);
            if (loaded == null) return;
            for (Map.Entry<String, String> entry : loaded.entrySet()) {
                if (entry.getKey() == null || entry.getValue() == null) continue;
                try {
                    blackoutPriorTeams.putIfAbsent(UUID.fromString(entry.getKey()), entry.getValue());
                } catch (IllegalArgumentException ignored) {
                    // Ignore malformed UUIDs from a hand-edited file.
                }
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Relicbound] Failed to read {}: {}", file.getFileName(), e.getMessage());
        }
    }

    private static void deleteBlackoutPriorFile(MinecraftServer server) {
        deleteFile(blackoutPriorFilePath(server));
    }

    // ------------------------------------------------------------------
    // Crash marker for event terrain and persistent event entities
    // ------------------------------------------------------------------

    /** Gson payload persisted while an event owns terrain blocks or mobs. */
    private static final class EventMarker {
        int version = 1;
        String event;
        String dimension;
        long savedAtEpochMs;
        List<MarkerBlock> blocks = new ArrayList<>();
        List<String> entityUuids = new ArrayList<>();
    }

    /** One previous blockstate, stored as SNBT so properties survive a crash. */
    private static final class MarkerBlock {
        int x;
        int y;
        int z;
        String state;

        MarkerBlock() {
        }

        MarkerBlock(int x, int y, int z, String state) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.state = state;
        }
    }

    private static Path eventMarkerPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.DATA).resolve("relicbound_event_marker.json");
    }

    private void writeEventMarker(MinecraftServer server) {
        if (server == null) return;
        if (eventBlocks.isEmpty() && activeBossUuid == null && eventGuardUuids.isEmpty()) {
            deleteFile(eventMarkerPath(server));
            return;
        }
        EventMarker marker = new EventMarker();
        marker.event = activeEvent != null ? activeEvent.name() : EventKind.NONE.name();
        marker.dimension = server.overworld().dimension().identifier().toString();
        marker.savedAtEpochMs = System.currentTimeMillis();
        for (Map.Entry<BlockPos, BlockState> entry : eventBlocks.entrySet()) {
            BlockPos pos = entry.getKey();
            try {
                CompoundTag tag = NbtUtils.writeBlockState(entry.getValue());
                marker.blocks.add(new MarkerBlock(pos.getX(), pos.getY(), pos.getZ(), tag.toString()));
            } catch (Throwable ignored) {
                // Never let an exotic blockstate block crash-marker persistence.
            }
        }
        if (activeBossUuid != null) marker.entityUuids.add(activeBossUuid.toString());
        for (UUID guardId : eventGuardUuids) marker.entityUuids.add(guardId.toString());
        writeJsonAtomic(eventMarkerPath(server), EVENT_MARKER_GSON.toJson(marker));
    }

    private static void deleteEventMarker(MinecraftServer server) {
        if (server != null) deleteFile(eventMarkerPath(server));
    }

    /**
     * Restores terrain and removes persistent event mobs left behind when the
     * server crashed mid-event. Called from startup cleanup before the world is
     * accepted by players.
     */
    private void cleanupStaleEventMarker(MinecraftServer server) {
        Path file = eventMarkerPath(server);
        if (!Files.exists(file)) return;
        try {
            EventMarker marker = EVENT_MARKER_GSON.fromJson(Files.readString(file), EventMarker.class);
            if (marker != null) {
                ServerLevel level = server.overworld();
                HolderGetter<Block> blockLookup = server.registryAccess().lookupOrThrow(Registries.BLOCK);
                int restoredBlocks = 0;
                if (marker.blocks != null) {
                    for (MarkerBlock block : marker.blocks) {
                        if (block == null || block.state == null) continue;
                        BlockPos pos = new BlockPos(block.x, block.y, block.z);
                        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
                        try {
                            CompoundTag tag = TagParser.parseCompoundFully(block.state);
                            BlockState state = NbtUtils.readBlockState(blockLookup, tag);
                            level.setBlock(pos, state, CLEAR_FLAGS);
                            restoredBlocks++;
                        } catch (Exception ignored) {
                            // Unknown/removed blocks are skipped, not fatal.
                        }
                    }
                }
                int removedEntities = 0;
                if (marker.entityUuids != null) {
                    for (String raw : marker.entityUuids) {
                        if (raw == null) continue;
                        try {
                            var entity = level.getEntity(UUID.fromString(raw));
                            if (entity != null) {
                                entity.discard();
                                removedEntities++;
                            }
                        } catch (IllegalArgumentException ignored) {
                            // Ignore malformed UUID entries.
                        }
                    }
                }
                RelicboundMod.LOGGER.warn(
                        "[Relicbound] Cleaned up crashed event '{}': restored {} block(s), removed {} event entit(ies)",
                        marker.event, restoredBlocks, removedEntities);
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Relicbound] Failed to read event crash marker: {}", e.getMessage());
        } finally {
            deleteFile(file);
        }
    }

    private static void writeJsonAtomic(Path target, String json) {
        if (target == null || json == null) return;
        try {
            Path parent = target.getParent();
            if (parent != null) Files.createDirectories(parent);
            Path tmp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(tmp, json);
            try {
                Files.move(tmp, target,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Relicbound] Failed to write {}: {}", target.getFileName(), e.getMessage());
        }
    }

    private static void deleteFile(Path path) {
        if (path == null) return;
        try {
            Files.deleteIfExists(path);
        } catch (Exception ignored) {
            // Best-effort cleanup; a leftover marker is retried next boot.
        }
    }

    /**
     * Event terrain that must not be farmed as free building blocks. The
     * meteor loot chest itself stays breakable/lootable.
     */
    public boolean isProtectedEventBlock(BlockPos pos) {
        if (pos == null) return false;
        if (activeEvent != EventKind.KOTH && activeEvent != EventKind.METEOR_SHOWER) return false;
        if (!eventBlocks.containsKey(pos)) return false;
        return !pos.equals(eventChestPos);
    }

    private BlockPos pickSafeSurfacePos(ServerLevel level) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        for (int attempt = 0; attempt < 40; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            int dist = cfg.minEventRadius + random.nextInt(Math.max(1, cfg.maxEventRadius - cfg.minEventRadius));
            int x = (int) (Math.cos(angle) * dist);
            int z = (int) (Math.sin(angle) * dist);
            // Force-load chunk so Heightmap returns true Overworld surface (never caves!)
            level.getChunk(x >> 4, z >> 4);
            int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
            BlockPos pos = new BlockPos(x, y, z);
            if (y > 60 && level.canSeeSky(pos) && !level.getFluidState(pos.below()).isSource() && level.getBlockState(pos.below()).isSolid()) {
                return pos;
            }
        }
        BlockPos sp = BlockPos.ZERO;
        level.getChunk(sp.getX() >> 4, sp.getZ() >> 4);
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, sp.getX(), sp.getZ());
        return new BlockPos(sp.getX(), Math.max(64, y), sp.getZ());
    }

    private void giveOrDrop(ServerPlayer p, ItemStack stack) {
        if (!p.getInventory().add(stack)) p.drop(stack, false);
    }

    private void broadcast(MinecraftServer server, String msg, ChatFormatting color) {
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[RELICBOUND] ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                        .append(Component.literal(msg).withStyle(color)),
                false
        );
    }

    private static String fmtPos(BlockPos p) {
        return p == null ? "(?)" : "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }

    private static String formatTime(long sec) {
        return String.format("%d:%02d", sec / 60, sec % 60);
    }
}
