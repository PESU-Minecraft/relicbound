package com.relicbound.event;
import com.relicbound.RelicboundMod;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.relic.RelicType;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.net.RelicboundHudPayload;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.ContentTargets;
import com.relicbound.util.DiscordEventWebhook;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.SessionLock;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.skeleton.WitherSkeleton;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.entity.BlockEntity;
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

import java.lang.reflect.Method;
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
    /** Scaled player count currently reflected in the active boss's max HP. */
    private int activeBossScaledPlayers = -1;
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
    private final Map<BlockPos, CompoundTag> eventBlockEntityTags = new HashMap<>();
    private BlockPos eventChestPos = null;
    private final List<UUID> eventGuardUuids = new ArrayList<>();
    private final Map<UUID, BlockPos> eventGuardPositions = new HashMap<>();
    private final Map<UUID, Integer> kothPresenceSeconds = new HashMap<>();
    private final Set<UUID> eventAttendees = new HashSet<>();
    private final Set<UUID> eventParticipationAwarded = new HashSet<>();

    // A short delayed sweep wipes strays spawned during/just after a restore.
    private AABB pendingItemSweepBox = null;
    private long pendingItemSweepTick = 0L;

    // Last known boss position, used to force-load the chunk before entity
    // lookup so persistent bosses are not orphaned in unloaded chunks.
    private BlockPos lastBossPos = null;

    // Marker dirtiness tracks chunks (not exact block positions) and the
    // block-state serialization is cached until event terrain changes.
    private long lastBossMarkerChunk = Long.MIN_VALUE;
    private final Map<UUID, Long> eventGuardMarkerChunks = new HashMap<>();
    private final List<MarkerBlock> cachedMarkerBlocks = new ArrayList<>();
    private boolean markerBlocksDirty = true;
    private boolean markerActive = false;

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

    // King of the Hill shared hill-meter state (capture-seconds, not per-player)
    private UUID kothHolder = null;
    private double kothProgress = 0.0;
    private int kothEmptySeconds = 0;

    // Bounty Hunt state
    private UUID bountyTarget = null;
    private String bountyTargetName = "";
    private long nextBountyPingTick = 0;
    private long nextStructureHuntHintTick = 0;
    private static final long BOUNTY_LOGIN_GRACE_MILLIS = 120_000L;
    private static final long BOUNTY_PVP_RECENCY_MILLIS = 24L * 60L * 60L * 1000L;
    private static final long BOUNTY_CLAIM_COOLDOWN_MILLIS = 60L * 60L * 1000L;
    private static final long DAMAGE_ATTRIBUTION_TTL_MILLIS = 60_000L;
    private static final double EVENT_SPAWN_CLEAR_RADIUS = 128.0;
    private static final double EVENT_ATTENDEE_RADIUS = 32.0;

    /** UUID -> epoch millis when the player was first observed online this login. */
    private final Map<UUID, Long> playerLoginSeenMillis = new java.util.concurrent.ConcurrentHashMap<>();
    /** UUID -> last HUD payload sent, so idle ticks do not resend identical packets. */
    private final Map<UUID, RelicboundHudPayload> lastSentHud = new java.util.concurrent.ConcurrentHashMap<>();
    /** UUID -> epoch millis of last genuine PvP interaction. */
    private final Map<UUID, Long> lastPvpMillis = new java.util.concurrent.ConcurrentHashMap<>();
    /** UUID -> epoch millis of last Bounty hunter claim (1h cooldown). */
    private final Map<UUID, Long> lastBountyClaimMillis = new java.util.concurrent.ConcurrentHashMap<>();
    /** Entity UUID -> last player damage attribution (projectile/pet/TNT). */
    private final Map<UUID, DamageAttribution> lastDamageAttribution = new java.util.concurrent.ConcurrentHashMap<>();

    private record DamageAttribution(UUID playerUuid, long atMillis) {
    }

    private record RelicDrop(RelicType type, boolean mythic) {
    }

    // Reflection bridge for OPAC claims / party grouping. Kept local to the
    // event manager because OpacPartyCompat only exposes pair/allied queries.
    private static volatile boolean opacClaimsBindAttempted;
    private static volatile boolean opacClaimsBound;
    private static Method opacApiGetClaims;
    private static Method opacGetServerClaimsManager;
    private static Method opacClaimsGet;
    private static volatile boolean opacPartyBindAttempted;
    private static volatile boolean opacPartyBound;
    private static Method opacApiGetParty;
    private static Method opacGetPartyManager;
    private static Method opacGetPartyByMember;
    private static Method opacPartyGetId;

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

    /**
     * Caps a single incoming hit from the active raid boss. {@code amount} is
     * the post-difficulty raw damage received at HurTServer HEAD; armor and
     * enchantments still reduce it normally afterwards.
     */
    public static float capBossHitDamage(float amount, double maxHitDamage) {
        if (amount <= 0.0f || !(maxHitDamage > 0.0)) return amount;
        return amount > maxHitDamage ? (float) maxHitDamage : amount;
    }

    /**
     * Raw-damage safeguard for one-shots from the active raid boss (notably the
     * Graveyard Lich's 70-damage hunting phase, which ignores Strength effects).
     */
    public float modifyBossIncomingDamage(ServerPlayer victim, DamageSource source, float amount) {
        if (victim == null || source == null || amount <= 0.0f) return amount;
        if (activeBossUuid == null || activeEvent == EventKind.NONE) return amount;
        if (activeEvent != EventKind.BOSS_RAID && activeEvent != EventKind.MYTHIC_BOSS_RAID) return amount;
        if (!isEligible(victim)) return amount;
        Entity attacker = source.getEntity();
        if (attacker == null || !activeBossUuid.equals(attacker.getUUID())) return amount;
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        if (cfg == null) return amount;
        return capBossHitDamage(amount, cfg.bossMaxHitDamage);
    }

    /** Read-only snapshot of damage per player for the active boss. */
    public Map<UUID, Double> getBossDamageByPlayer() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(bossDamageByPlayer));
    }

    public boolean isBountyActive() {
        return activeEvent == EventKind.BOUNTY_HUNT;
    }

    /** True only while a Bounty Hunt is active and the player is its marked target. */
    public boolean isBountyTarget(ServerPlayer player) {
        return activeEvent == EventKind.BOUNTY_HUNT
                && player != null
                && bountyTarget != null
                && player.getUUID().equals(bountyTarget);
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

    /** Records a genuine PvP interaction for Bounty Hunt target weighting. */
    public void recordPvpInteraction(ServerPlayer a, ServerPlayer b) {
        long now = System.currentTimeMillis();
        if (a != null) lastPvpMillis.put(a.getUUID(), now);
        if (b != null) lastPvpMillis.put(b.getUUID(), now);
    }

    /** Both combatants are tagged so neither can instantly waystone out. */
    public void markPvpCombat(ServerPlayer attacker, ServerPlayer victim) {
        if (attacker == null || victim == null) return;
        if (attacker.getUUID().equals(victim.getUUID())) return;
        int seconds = RelicboundMod.CONFIG != null ? RelicboundMod.CONFIG.combatTagSeconds : 10;
        long until = System.currentTimeMillis() + Math.max(1, seconds) * 1000L;
        combatTaggedUntil.put(attacker.getUUID(), until);
        combatTaggedUntil.put(victim.getUUID(), until);
        recordPvpInteraction(attacker, victim);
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
        playerLoginSeenMillis.clear();
        lastSentHud.clear();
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
        long nowMillis = System.currentTimeMillis();
        if (tick % 20 == 0) {
            // JOIN normally seeds this; fallback covers fake bots/tests that skip JOIN.
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                playerLoginSeenMillis.putIfAbsent(p.getUUID(), nowMillis);
            }
        }
        servicePendingItemSweep(server, tick);
        tickPendingBlackoutRestores(server);
        tickActiveBossPhases(server, tick);
        if (tick % 20 == 0) {
            refreshTrackedEntityMarker(server);
        }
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

        // Auto-trigger if idle & enough players online (with fair group spread)
        if (activeEvent == EventKind.NONE && !RelicboundMod.TOURNAMENTS.isActive() && tick >= nextAutoEventTick) {
            if (server.getPlayerList().getPlayerCount() >= RelicboundMod.CONFIG.minPlayersForAutoEvent
                    && hasFairAutoEventGroups(server)) {
                startRandomTieredEvent(server);
            } else {
                // Retry in 5 minutes
                nextAutoEventTick = tick + 5 * 60 * 20;
            }
            return;
        }

        if (activeEvent == EventKind.NONE) return;

        // Cancel a Bounty Hunt as soon as its target disappears or enters any
        // protected/exclusive session instead of paying the survival reward.
        if (activeEvent == EventKind.BOUNTY_HUNT) {
            ServerPlayer bounty = bountyTarget != null
                    ? server.getPlayerList().getPlayer(bountyTarget) : null;
            if (bounty == null) {
                broadcast(server, "The Bounty target went offline — the hunt is cancelled.", ChatFormatting.RED);
                finishCurrentEvent(server, true);
                return;
            }
            if (!bounty.isAlive() || bounty.isCreative() || bounty.isSpectator()
                    || RelicboundMod.TOURNAMENTS.isParticipant(bounty.getUUID())
                    || SessionLock.hasExclusiveSession(bounty)
                    || SessionLock.isProtectedTemporaryInventory(bounty)) {
                broadcast(server, "The Bounty target entered a protected session or became ineligible — the hunt is cancelled.",
                        ChatFormatting.RED);
                finishCurrentEvent(server, true);
                return;
            }
        }

        // Tick active event
        if (tick % 20 == 0) {
            trackLocationAttendees(server);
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
                        bossBar.setName(Component.literal("SCAVENGER RUSH: " + scavengerCount + "x " + scavengerItem.getName(new ItemStack(scavengerItem)).getString() + " — /relics submit (" + formatTime(remSec) + ")").withStyle(ChatFormatting.GREEN, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / 600f));
                    }
                    case STRUCTURE_HUNT -> {
                        bossBar.setName(Component.literal("STRUCTURE HUNT: " + structureHuntLabel()
                                + " — /relics submit inside (" + formatTime(remSec) + ")")
                                .withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD));
                        bossBar.setProgress(Math.min(1f, remSec / (float) Math.max(60,
                                RelicboundMod.CONFIG.structureHuntDurationMinutes * 60)));
                        if (tick >= nextStructureHuntHintTick) {
                            broadcast(server, "STRUCTURE HUNT reminder: " + structureHuntCompassHint(),
                                    ChatFormatting.AQUA);
                            nextStructureHuntHintTick = tick + 120L * 20L;
                        }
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
                                || RelicboundMod.TOURNAMENTS.isParticipant(target.getUUID())
                                || SessionLock.hasExclusiveSession(target)
                                || SessionLock.isProtectedTemporaryInventory(target)) {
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

        BlockPos bossPos = boss.blockPosition().immutable();
        lastBossPos = bossPos;
        if (ChunkPos.pack(bossPos) != lastBossMarkerChunk) {
            writeEventMarker(server);
        }
        boolean mythic = activeEvent == EventKind.MYTHIC_BOSS_RAID;
        if (tick % 20L == 0L) {
            rescaleBossToNearbyPlayers(server, overworld, boss, mythic, bossPos);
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
        boss.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 20 * 600, 1, false, false));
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
            GrimExemption.grantForMillis(p, 1200L);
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
            if (!isSafeEventFootprint(level, new BlockPos(x, y, z), 0, 0, 1)) {
                x = center.getX();
                z = center.getZ();
                y = center.getY();
                level.getChunk(x >> 4, z >> 4);
            }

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
            eventGuardPositions.put(minion.getUUID(), minion.blockPosition().immutable());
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
            GrimExemption.grantForMillis(p, 1200L);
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
            lastBossPos = boss.blockPosition().immutable();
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
        for (int attempt = 0; attempt < 120; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            int dist = 25 + random.nextInt(attempt < 60 ? 21 : 56); // 25-45, then widen if blocked
            int x = (int) Math.round(player.getX() + Math.cos(angle) * dist);
            int z = (int) Math.round(player.getZ() + Math.sin(angle) * dist);
            BlockPos pos = surfaceCandidate(level, x, z);
            if (pos != null && isSafeEventFootprint(level, pos, 2, 1, 2)
                    && (player == null || OpacPartyCompat.canModifyBlock(player, level, pos))) {
                return pos;
            }
        }
        return pickSafeSurfacePos(level, 2, 2, 1);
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
        lastBossMarkerChunk = Long.MIN_VALUE;
        mythicBossSpawned = false;
        mythicDropUnlocked = false;
        eventBlocks.clear();
        eventBlockEntityTags.clear();
        cachedMarkerBlocks.clear();
        markerBlocksDirty = true;
        markerActive = false;
        eventPos = null;
        eventChestPos = null;
        eventGuardUuids.clear();
        eventGuardPositions.clear();
        eventGuardMarkerChunks.clear();
        kothPresenceSeconds.clear();
        eventAttendees.clear();
        eventParticipationAwarded.clear();
        lastDamageAttribution.clear();
        kothHolder = null;
        kothProgress = 0.0;
        kothEmptySeconds = 0;
        bountyTarget = null;
        bountyTargetName = "";
        nextBountyPingTick = 0;
        structureHuntTarget = null;
        structureHuntBiome = false;
        nextStructureHuntHintTick = 0;

        switch (kind) {
            case BLOOD_MOON -> {
                eventEndTick = tick + 15 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BLOOD MOON"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "A BLOOD MOON rises! Hostile mobs are enraged (Speed I) and drop 2x loot for 15 minutes. Top slayer wins a Relic Shard!", ChatFormatting.RED);
                DiscordEventWebhook.postBloodMoon(true, false);
            }
            case BLACKOUT -> {
                eventEndTick = tick + 15 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BLACKOUT"), BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.PROGRESS);
                applyBlackoutTeam(server);
                broadcast(server, "BLACKOUT! Player nametags are hidden across the server for 15 minutes. Watch your back!", ChatFormatting.DARK_GRAY);
            }
            case SUPPLY_DROP -> {
                eventEndTick = tick + 10 * 60 * 20;
                eventPos = pickSafeSurfacePos(server.overworld(), 0, 0, 1);
                spawnSupplyChest(server.overworld(), eventPos);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("SUPPLY DROP"), BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "SUPPLY DROP landed at " + fmtPos(eventPos) + "! Race there for high-tier loot!", ChatFormatting.GOLD);
            }
            case SCAVENGER_RUSH -> {
                eventEndTick = tick + 10 * 60 * 20;
                pickScavengerTarget();
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("SCAVENGER RUSH"), BossEvent.BossBarColor.GREEN, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "SCAVENGER RUSH! First player to gather " + scavengerCount + "x " + scavengerItem.getName(new ItemStack(scavengerItem)).getString() + " and run /relics submit wins loot + 1 Relic Shard!", ChatFormatting.GREEN);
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
                nextStructureHuntHintTick = tick + 120L * 20L;
                broadcast(server, "STRUCTURE HUNT! Reach " + structureHuntLabel()
                        + " and run /relics submit inside it. " + structureHuntCompassHint()
                        + " First explorer wins 1 Relic Token + 2 Shards + 8 Diamonds!",
                        ChatFormatting.AQUA);
            }
            case BOSS_RAID -> {
                eventEndTick = tick + 20 * 60 * 20;
                ServerLevel raidLevel = server.overworld();
                eventPos = forcedPos != null && isSafeEventFootprint(raidLevel, forcedPos, 2, 1, 2)
                        ? forcedPos : pickSafeSurfacePos(raidLevel, 2, 2, 1);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("BOSS RAID ZONE"), BossEvent.BossBarColor.RED, BossEvent.BossBarOverlay.NOTCHED_10);
                spawnWorldBoss(server, false);
                broadcast(server, "BOSS RAID ZONE active at " + fmtPos(eventPos) + "! Slay the Warlord and defend the drop!", ChatFormatting.DARK_RED);
            }
            case MYTHIC_BOSS_RAID -> {
                int warnSec = RelicboundMod.CONFIG.mythicWarningSeconds;
                mythicSpawnAtTick = tick + warnSec * 20L;
                eventEndTick = mythicSpawnAtTick + 25 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld(), 2, 2, 1);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC BOSS INCOMING"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.NOTCHED_12);
                broadcast(server, "MYTHIC BOSS RAID at " + fmtPos(eventPos) + " in " + (warnSec / 60) + " minutes! Gear up — guarantees a Server Relic if any are unclaimed!", ChatFormatting.LIGHT_PURPLE);
                DiscordEventWebhook.postBossWarning("MYTHIC BOSS", Math.max(1, (warnSec + 59) / 60));
            }
            case MYTHIC_BLOOD_MOON -> {
                eventEndTick = tick + 20 * 60 * 20;
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC BLOOD MOON"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "MYTHIC BLOOD MOON! Mobs are enraged (Strength I + Speed II) for 20 minutes. Top slayer wins 3 Relic Shards + 12 Diamonds!", ChatFormatting.DARK_PURPLE);
                DiscordEventWebhook.postBloodMoon(true, true);
            }
            case MYTHIC_SUPPLY_DROP -> {
                mythicSpawnAtTick = tick + 60 * 20L; // 60s unlock timer
                eventEndTick = mythicSpawnAtTick + 12 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld(), 0, 0, 1);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("MYTHIC SUPPLY DROP (LOCKED)"), BossEvent.BossBarColor.PURPLE, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "MYTHIC SUPPLY DROP inbound at " + fmtPos(eventPos) + "! Unlocks in 60s — converge and fight for mythic loot + 3-4 Relic Shards!", ChatFormatting.LIGHT_PURPLE);
            }
            case KOTH -> {
                eventEndTick = tick + 15 * 60 * 20L;
                eventPos = pickSafeSurfacePos(server.overworld(), 2, 2, 0);
                buildKothPad(server.overworld(), eventPos);
                bossBar = new ServerBossEvent(UUID.randomUUID(), Component.literal("KOTH"),
                        BossEvent.BossBarColor.YELLOW, BossEvent.BossBarOverlay.PROGRESS);
                broadcast(server, "KING OF THE HILL at " + fmtPos(eventPos)
                        + "! Hold the capture platform for " + RelicboundMod.CONFIG.kothCaptureSeconds
                        + "s — the hill meter is shared (allies can relay, enemies can finish it); "
                        + "an empty hill pauses for " + RelicboundMod.CONFIG.kothDecayGraceSeconds
                        + "s then decays slowly. Winner: 1 Relic Token + 2 Shards + 8 Diamonds!",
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
                eventPos = pickSafeSurfacePos(ow, 2, 2, 0);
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
            if (isEligible(p) && !SessionLock.isProtectedTemporaryInventory(p)) {
                RelicboundMod.QUESTS.onEventParticipated(p);
            } else if (p.isCreative() || p.isSpectator()) {
                p.sendSystemMessage(Component.literal(
                                "[Relicbound] Event rewards are only paid to Survival players; Creative/Spectator players are ineligible.")
                        .withStyle(ChatFormatting.GRAY));
            }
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
            RelicboundHudPayload payload = new RelicboundHudPayload(evTitle, evSub, rName,
                    a1, a1Cd, a1Max, a2, a2Cd, a2Max, status, eventKind);
            UUID id = p.getUUID();
            if (!payload.equals(lastSentHud.get(id))) {
                ServerPlayNetworking.send(p, payload);
                lastSentHud.put(id, payload);
            }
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
        if (pos == null) return;
        if (!isSafeEventFootprint(level, pos, 0, 1, 0)) {
            BlockPos replacement = pickSafeSurfacePos(level, 0, 0, 1);
            eventPos = replacement;
            pos = replacement;
        }
        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        setEventBlock(level, pos, Blocks.CHEST.defaultBlockState());
        setEventBlock(level, pos.below(), Blocks.AMETHYST_BLOCK.defaultBlockState());
        if (level.getBlockEntity(pos) instanceof ChestBlockEntity chest) {
            fillEventChest(chest, RelicboundMod.STATE.getServerWeek(), true);
        }
    }

    private static final double BOSS_SCALING_RADIUS = 64.0;

    private int countNearbyEligiblePlayers(MinecraftServer server, ServerLevel level, BlockPos center) {
        if (server == null || level == null || center == null) return 0;
        double radiusSq = BOSS_SCALING_RADIUS * BOSS_SCALING_RADIUS;
        int nearby = 0;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != level || !isEligible(p)) continue;
            if (p.blockPosition().distSqr(center) <= radiusSq) nearby++;
        }
        return nearby;
    }

    private static int scaledBossPlayers(int nearby) {
        int cap = RelicboundMod.CONFIG != null
                ? Math.max(1, RelicboundMod.CONFIG.bossMaxNearbyScalingPlayers)
                : 1;
        return Math.min(Math.max(1, nearby), cap);
    }

    private static double bossMaxHpFor(boolean mythic, int scaledPlayers) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        return mythic
                ? cfg.mythicBossBaseHp + cfg.mythicBossHpPerNearbyPlayer * scaledPlayers
                : cfg.bossBaseHp + cfg.bossHpPerNearbyPlayer * scaledPlayers;
    }

    /**
     * Keeps boss HP scaled to the eligible Survival players currently within
     * 64 blocks of the boss (capped by bossMaxNearbyScalingPlayers), while
     * preserving the current health fraction so phase thresholds never jump.
     */
    private void rescaleBossToNearbyPlayers(MinecraftServer server, ServerLevel level,
                                            LivingEntity boss, boolean mythic, BlockPos bossPos) {
        if (boss == null || !boss.isAlive()) return;
        int scaled = scaledBossPlayers(countNearbyEligiblePlayers(server, level, bossPos));
        if (scaled == activeBossScaledPlayers) return;
        var hpAttr = boss.getAttribute(Attributes.MAX_HEALTH);
        if (hpAttr == null) return;
        double targetMax = bossMaxHpFor(mythic, scaled);
        float oldMax = boss.getMaxHealth();
        float oldHealth = boss.getHealth();
        float fraction = oldMax > 0.0f ? Math.max(0.0f, Math.min(1.0f, oldHealth / oldMax)) : 1.0f;
        hpAttr.setBaseValue(targetMax);
        boss.setHealth(Math.max(1.0f, Math.min((float) targetMax, (float) targetMax * fraction)));
        activeBossScaledPlayers = scaled;
    }

    private void spawnWorldBoss(MinecraftServer server, boolean mythic) {
        ServerLevel overworld = server.overworld();
        overworld.getChunk(eventPos.getX() >> 4, eventPos.getZ() >> 4);
        int scaledPlayers = scaledBossPlayers(countNearbyEligiblePlayers(server, overworld, eventPos));
        double maxHp = bossMaxHpFor(mythic, scaledPlayers);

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
        // Mythic bosses used to spawn with Strength II (amp 1) and reach
        // Strength III (amp 2) when enraged; one level lower avoids one-shots
        // without defusing the raid.
        boss.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 20 * 1800, 0, false, false));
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
        activeBossScaledPlayers = scaledPlayers;
        lastBossPos = boss.blockPosition().immutable();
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
            if (!isRegistered(structures, id)) continue;
            // Skip Better End / Better Nether structures when the live
            // dimension's BiomeSource has no matching modded biomes, since
            // those structures can never generate and the hunt would be
            // unreachable. Inspecting the BiomeSource avoids the main-thread
            // chunk generation that findNearestMapStructure would trigger.
            if (isUnreachableModdedDimensionContent(server, id, "structure")) continue;
            candidates.put(id, false);
        }
        for (String id : RelicboundMod.CONFIG.structureHuntBiomeIds) {
            if (!isRegistered(biomes, id)) continue;
            if (isUnreachableModdedDimensionContent(server, id, "biome")) continue;
            candidates.put(id, true);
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

    /**
     * Better End / Better Nether content only generates when the live
     * dimension's BiomeSource actually contains that mod's biomes. Checking
     * the already-loaded BiomeSource is safe on the server thread; querying
     * structures via findNearestMapStructure would force synchronous chunk
     * generation and lag spikes.
     */
    private static boolean isUnreachableModdedDimensionContent(MinecraftServer server,
                                                               String id,
                                                               String kind) {
        String namespace = ContentTargets.namespace(id);
        if ("betterend".equals(namespace)
                && !hasLiveDimensionBiomeNamespace(server, Level.END, "betterend")) {
            RelicboundMod.LOGGER.warn(
                    "[Relicbound] Skipping Structure Hunt {} '{}': live minecraft:the_end BiomeSource has no betterend: biomes",
                    kind, id);
            return true;
        }
        if ("betternether".equals(namespace)
                && !hasLiveDimensionBiomeNamespace(server, Level.NETHER, "betternether")) {
            RelicboundMod.LOGGER.warn(
                    "[Relicbound] Skipping Structure Hunt {} '{}': live minecraft:the_nether BiomeSource has no betternether: biomes",
                    kind, id);
            return true;
        }
        return false;
    }

    private static boolean isRegistered(net.minecraft.core.Registry<?> registry, String id) {
        if (id == null || id.isBlank()) return false;
        try {
            return registry.containsKey(Identifier.parse(id));
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    private static boolean hasLiveDimensionBiomeNamespace(MinecraftServer server,
                                                          ResourceKey<Level> dimensionKey,
                                                          String namespace) {
        if (server == null || dimensionKey == null || namespace == null) return false;
        try {
            ServerLevel level = server.getLevel(dimensionKey);
            if (level == null) return false;
            var generator = level.getChunkSource().getGenerator();
            if (generator == null) return false;
            var biomeSource = generator.getBiomeSource();
            if (biomeSource == null) return false;
            for (var holder : biomeSource.possibleBiomes()) {
                if (holder == null) continue;
                var key = holder.unwrapKey();
                if (key.isPresent() && namespace.equals(key.get().identifier().getNamespace())) {
                    return true;
                }
            }
        } catch (Throwable t) {
            RelicboundMod.LOGGER.warn(
                    "[Relicbound] Could not inspect live dimension {} BiomeSource: {}",
                    dimensionKey.identifier(), t.getMessage());
        }
        return false;
    }

    private String structureHuntLabel() {
        if (structureHuntTarget == null) return "a modded landmark";
        String path = ContentTargets.path(structureHuntTarget).replace('_', ' ');
        String kind = structureHuntBiome ? "biome" : "structure";
        return path + " (" + kind + ")";
    }

    private String structureHuntCompassHint() {
        return structureHuntBiome
                ? "Tip: use Nature's Compass to locate the target biome."
                : "Tip: use Explorer's Compass to locate the target structure.";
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
                    && p.onGround()
                    && !p.isInvisible()
                    && Math.abs(p.getY() - (eventPos.getY() + 1)) <= 1.0) {
                ring.add(p);
            }
        }
        for (ServerPlayer p : ring) {
            int presence = kothPresenceSeconds.merge(p.getUUID(), 1, Integer::sum);
            if (presence >= 10) eventAttendees.add(p.getUUID());
        }

        double cap = Math.max(1, RelicboundMod.CONFIG.kothCaptureSeconds);
        boolean ringEmpty = ring.isEmpty();
        boolean contested = ring.size() >= 2 && !allAllied(ring);

        // Shared hill meter: capture continues from the current value regardless
        // of who is standing on the hill, pauses while contested, and survives
        // the holder leaving/dying/walking off. An empty hill freezes progress
        // for kothDecayGraceSeconds, then decays slowly to a 0.0 floor.
        KothProgressRules.TickResult step = KothProgressRules.tick(
                kothProgress, kothEmptySeconds, ringEmpty, contested, cap,
                RelicboundMod.CONFIG.kothDecayGraceSeconds,
                RelicboundMod.CONFIG.kothDecayRatePercent);
        kothProgress = step.progress();
        kothEmptySeconds = step.emptySeconds();
        float barProgress = (float) Math.min(1.0, kothProgress / cap);

        if (!ringEmpty && !contested) {
            ServerPlayer lead = KothProgressRules.selectLead(
                    ring, kothHolder, ServerPlayer::getUUID);
            kothHolder = lead.getUUID();
            bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos) + " — "
                    + lead.getName().getString() + " " + fmtKothProgress(kothProgress)
                    + "/" + fmtKothProgress(cap) + "s")
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
            bossBar.setProgress(barProgress);
            bossBar.setColor(BossEvent.BossBarColor.YELLOW);

            // Celebratory capture particles.
            ow.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, cx, eventPos.getY() + 1.2, cz,
                    6, 1.2, 1.0, 1.2, 0.08);
            int wholeSeconds = (int) Math.floor(kothProgress);
            if (wholeSeconds > 0 && wholeSeconds % 5 == 0) {
                ow.sendParticles(ParticleTypes.HAPPY_VILLAGER, cx, eventPos.getY() + 1.0, cz,
                        8, 1.6, 0.6, 1.6, 0.02);
            }

            if (step.won()) {
                winKoth(server, lead, ring);
                return true;
            }
        } else if (contested) {
            bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                    + " — CONTESTED! " + fmtKothProgress(kothProgress) + "/"
                    + fmtKothProgress(cap) + "s (" + formatTime(remSec) + ")")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD));
            bossBar.setProgress(barProgress);
            bossBar.setColor(BossEvent.BossBarColor.RED);
        } else {
            if (kothProgress <= 0.0) kothHolder = null;
            int grace = KothProgressRules.sanitizeGraceSeconds(
                    RelicboundMod.CONFIG.kothDecayGraceSeconds);
            if (step.phase() == KothProgressRules.Phase.DECAYING) {
                bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                        + " — DECAYING " + fmtKothProgress(kothProgress) + "/"
                        + fmtKothProgress(cap) + "s (" + formatTime(remSec) + ")")
                        .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD));
            } else if (step.phase() == KothProgressRules.Phase.GRACE) {
                int graceLeft = Math.max(0, grace - step.emptySeconds() + 1);
                bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                        + " — Unclaimed (grace " + graceLeft + "s) "
                        + fmtKothProgress(kothProgress) + "/" + fmtKothProgress(cap)
                        + "s (" + formatTime(remSec) + ")")
                        .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD));
            } else {
                bossBar.setName(Component.literal("KOTH at " + fmtPos(eventPos)
                        + " — Unclaimed " + fmtKothProgress(kothProgress) + "/"
                        + fmtKothProgress(cap) + "s (" + formatTime(remSec) + ")")
                        .withStyle(ChatFormatting.YELLOW, ChatFormatting.BOLD));
            }
            bossBar.setProgress(barProgress);
            bossBar.setColor(BossEvent.BossBarColor.YELLOW);
        }
        return false;
    }

    private static String fmtKothProgress(double value) {
        if (Math.abs(value - Math.rint(value)) < 1.0E-6) {
            return Long.toString(Math.round(value));
        }
        return String.format(Locale.ROOT, "%.1f", value);
    }

    /**
     * True only when every pair of players on the hill is friendly to each
     * other. Uses the full RELICS.isFriendly check (OPAC parties, mutual
     * allies, claim trust, /party duel allies, and scoreboard teams while
     * still respecting BLACKOUT and active PvP opponents) so an OPAC party
     * or /party group can capture together instead of freezing as contested.
     */
    private boolean allAllied(List<ServerPlayer> ring) {
        if (ring.size() <= 1) return true;
        for (int i = 0; i < ring.size(); i++) {
            for (int j = i + 1; j < ring.size(); j++) {
                if (!RelicboundMod.RELICS.isFriendly(ring.get(i), ring.get(j))) {
                    return false;
                }
            }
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
            if (!SessionLock.isProtectedTemporaryInventory(p)) {
                RelicboundMod.QUESTS.onEventParticipated(p);
            }
            eventAttendees.add(p.getUUID());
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
        long now = System.currentTimeMillis();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.isCreative() || p.isSpectator() || !p.isAlive()) continue;
            if (RelicboundMod.TOURNAMENTS.isParticipant(p.getUUID())) continue;
            if (SessionLock.hasExclusiveSession(p)) continue;
            if (SessionLock.isProtectedTemporaryInventory(p)) continue;
            Long loginAt = playerLoginSeenMillis.get(p.getUUID());
            if (loginAt == null) {
                playerLoginSeenMillis.putIfAbsent(p.getUUID(), now);
                continue;
            }
            if (now - loginAt < BOUNTY_LOGIN_GRACE_MILLIS) continue;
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
        long now = System.currentTimeMillis();
        List<ServerPlayer> recentPvp = new ArrayList<>();
        for (ServerPlayer p : pool) {
            long last = lastPvpMillis.getOrDefault(p.getUUID(), 0L);
            if (last > 0L && now - last <= BOUNTY_PVP_RECENCY_MILLIS) {
                recentPvp.add(p);
            }
        }
        if (!recentPvp.isEmpty()) pool = recentPvp;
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
        if (isEligible(target)
                && !SessionLock.hasExclusiveSession(target)
                && !SessionLock.isProtectedTemporaryInventory(target)) {
            giveOrDrop(target, RelicboundMod.RELICS.createShardStack(2));
            giveOrDrop(target, new ItemStack(Items.DIAMOND, 6));
            if (!SessionLock.isProtectedTemporaryInventory(target)) {
                RelicboundMod.QUESTS.onEventParticipated(target);
            }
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
            double gx = center.getX() + 0.5 + ox;
            double gy = center.getY() + 1.0;
            double gz = center.getZ() + 0.5 + oz;
            if (!isSafeEventFootprint(level, BlockPos.containing(gx, gy, gz), 0, 0, 1)) {
                gx = center.getX() + 0.5;
                gy = center.getY() + 1.0;
                gz = center.getZ() + 0.5;
            }
            guard.setPos(gx, gy, gz);
            guard.setCustomName(Component.literal("Meteor Guard").withStyle(
                    ChatFormatting.DARK_RED, ChatFormatting.BOLD));
            guard.setCustomNameVisible(true);
            if (guard instanceof net.minecraft.world.entity.Mob mob) {
                mob.setPersistenceRequired();
            }
            guard.addEffect(new MobEffectInstance(MobEffects.GLOWING, 20 * 600, 0, false, false));
            level.addFreshEntity(guard);
            eventGuardUuids.add(guard.getUUID());
            eventGuardPositions.put(guard.getUUID(), guard.blockPosition().immutable());
        }
    }

    // ------------------------------------------------------------------
    // Shared terrain bookkeeping
    // ------------------------------------------------------------------

    private void setEventBlock(ServerLevel level, BlockPos pos, BlockState state) {
        BlockPos key = pos.immutable();
        if (!eventBlocks.containsKey(key)) {
            eventBlocks.put(key, level.getBlockState(key));
            BlockEntity existing = level.getBlockEntity(key);
            if (existing != null) {
                try {
                    eventBlockEntityTags.put(key, existing.saveWithFullMetadata(level.registryAccess()));
                } catch (Throwable t) {
                    RelicboundMod.LOGGER.warn("[Relicbound] Could not snapshot event block entity at {}: {}",
                            key, t.getMessage());
                }
            }
            markerBlocksDirty = true;
        }
        // UPDATE_CLIENTS only: never run neighbour shape updates that pop
        // adjacent torches/redstone while the temporary event block is placed.
        level.setBlock(key, state, state.isAir() ? CLEAR_FLAGS : Block.UPDATE_CLIENTS);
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
            CompoundTag tag = eventBlockEntityTags.get(pos);
            if (tag != null) {
                try {
                    BlockEntity be = BlockEntity.loadStatic(pos, entry.getValue(), tag, level.registryAccess());
                    if (be != null) level.setBlockEntity(be);
                } catch (Throwable t) {
                    RelicboundMod.LOGGER.warn("[Relicbound] Could not restore event block entity at {}: {}",
                            pos, t.getMessage());
                }
            }
        }
        eventBlocks.clear();
        eventBlockEntityTags.clear();
        cachedMarkerBlocks.clear();
        markerBlocksDirty = true;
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
        // Strictly the event structure's own footprint (chest/pad/core), so
        // players' dropped items nearby are never deleted by the cleanup sweep.
        double sweepMinY = Math.max(level.getMinY(), min.getY());
        return new AABB(
                min.getX(), sweepMinY, min.getZ(),
                max.getX() + 1.0, max.getY() + 1.5, max.getZ() + 1.0);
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
        if (SessionLock.isProtectedTemporaryInventory(player)
                || SessionLock.hasExclusiveSession(player)) {
            player.sendSystemMessage(Component.literal(
                    "[Relicbound] Event objectives cannot be submitted from inside a protected session.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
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
        if (SessionLock.isProtectedTemporaryInventory(player)
                || SessionLock.hasExclusiveSession(player)) {
            player.sendSystemMessage(Component.literal(
                    "[Relicbound] Event objectives cannot be submitted from inside a protected session.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (structureHuntTarget == null) {
            player.sendSystemMessage(Component.literal("[Relicbound] No Structure Hunt target is active right now.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!isAtStructureHuntTarget(player)) {
            player.sendSystemMessage(Component.literal("[Relicbound] You must be inside "
                    + structureHuntLabel() + " to submit. " + structureHuntCompassHint())
                    .withStyle(ChatFormatting.RED));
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
        if (deadPlayer == null) return;
        MinecraftServer server = deadPlayer.level().getServer();
        if (server == null) return;
        // KeepInventory means nothing actually drops, so a "fell carrying" alert
        // would be misleading (and would leak positions for no reason).
        if (deadPlayer.level().getGameRules().get(net.minecraft.world.level.gamerules.GameRules.KEEP_INVENTORY)) return;
        BlockPos dp = deadPlayer.blockPosition();
        String dimensionId = deadPlayer.level().dimension().identifier().toString();

        List<RelicDrop> drops = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int[] visited = {0};
        var inventory = deadPlayer.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            collectDroppedRelics(inventory.getItem(i), drops, seen, visited, 0);
        }
        try {
            BackpackSupport.flushWorn(deadPlayer);
        } catch (Throwable ignored) {
            // Optional mod bridge must never block death announcements.
        }
        collectDroppedRelics(BackpackSupport.wornBackpack(deadPlayer), drops, seen, visited, 0);
        if (deadPlayer.containerMenu != null) {
            collectDroppedRelics(deadPlayer.containerMenu.getCarried(), drops, seen, visited, 0);
        }

        for (RelicDrop drop : drops) {
            if (drop.mythic()) {
                broadcast(server, "MYTHIC DROP! " + deadPlayer.getName().getString()
                        + " fell carrying MYTHIC " + drop.type().displayName + " at " + fmtPos(dp)
                        + " in " + dimensionId + "!", ChatFormatting.LIGHT_PURPLE);
                DiscordEventWebhook.postMythicHolderChange(drop.type().displayName, "Unclaimed",
                        "Dropped by " + deadPlayer.getName().getString() + " in " + dimensionId
                                + " at " + fmtPos(dp));
            } else {
                broadcast(server, deadPlayer.getName().getString()
                        + " fell carrying " + drop.type().displayName + " at " + fmtPos(dp)
                        + " in " + dimensionId + "!", ChatFormatting.RED);
            }
        }
    }

    private void collectDroppedRelics(ItemStack stack, List<RelicDrop> out,
                                      Set<String> seen, int[] visited, int depth) {
        if (depth > 8 || stack == null || stack.isEmpty() || visited[0] >= 512) return;
        visited[0]++;
        RelicType rt = RelicboundMod.RELICS.getRelicType(stack);
        if (rt != null && rt != RelicType.ARCHITECT_SCEPTER) {
            boolean mythic = RelicboundMod.RELICS.isMythicStack(stack);
            String key = rt.name() + "|" + mythic;
            if (seen.add(key)) out.add(new RelicDrop(rt, mythic));
        }
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStack inner : container.nonEmptyItemCopyStream().toList()) {
                collectDroppedRelics(inner, out, seen, visited, depth + 1);
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStack inner : bundle.itemCopyStream().toList()) {
                collectDroppedRelics(inner, out, seen, visited, depth + 1);
            }
        }
        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            for (ItemStack inner : slot.items()) {
                collectDroppedRelics(inner, out, seen, visited, depth + 1);
            }
        }
    }

    /** Tracks per-player damage against the currently active boss. */
    public void onEntityDamaged(LivingEntity entity, DamageSource source, float damageTaken) {
        if (entity == null) return;
        MinecraftServer server = entity.level().getServer();
        ServerPlayer attributed = resolveAttributedPlayer(server, source);
        if (entity instanceof ServerPlayer victim && attributed != null
                && !attributed.getUUID().equals(victim.getUUID())) {
            markPvpCombat(attributed, victim);
        }
        if (attributed != null
                && !(entity instanceof ServerPlayer victim
                        && attributed.getUUID().equals(victim.getUUID()))) {
            recordDamageAttribution(entity, attributed);
        }
        if (activeBossUuid == null || damageTaken <= 0f) return;
        if (!entity.getUUID().equals(activeBossUuid)) return;
        if (attributed == null || !isEligible(attributed)) return;
        bossDamageByPlayer.merge(attributed.getUUID(), (double) damageTaken, Double::sum);
        bossDamagerNames.put(attributed.getUUID(), attributed.getName().getString());
        eventAttendees.add(attributed.getUUID());
    }

    /**
     * Called from ALLOW_DEATH before the entity is removed/dead. Fatal damage
     * never reaches AFTER_DAMAGE (vanilla skips it once isDeadOrDying() is
     * true), so the killing blow must be credited here or a boss killed in one
     * hit would show no damage attribution.
     */
    public void onBossFatalDamage(LivingEntity entity, DamageSource source, float incomingAmount) {
        if (entity == null || source == null) return;
        MinecraftServer server = entity.level().getServer();
        ServerPlayer attributed = resolveAttributedPlayer(server, source);
        if (attributed != null
                && !(entity instanceof ServerPlayer victim
                        && attributed.getUUID().equals(victim.getUUID()))) {
            recordDamageAttribution(entity, attributed);
        }
        if (activeBossUuid == null || incomingAmount <= 0f) return;
        if (!entity.getUUID().equals(activeBossUuid)) return;
        if (attributed == null || !isEligible(attributed)) return;

        float health = Math.max(0f, entity.getHealth());
        float credited = Math.min(incomingAmount, health);
        if (credited <= 0f) {
            // Health is already clamped to 0 by the time ALLOW_DEATH fires.
            // Attribute the fatal hit (bounded by max HP) instead of zero.
            credited = Math.min(incomingAmount, Math.max(1f, entity.getMaxHealth()));
        }
        if (credited <= 0f) return;
        bossDamageByPlayer.merge(attributed.getUUID(), (double) credited, Double::sum);
        bossDamagerNames.put(attributed.getUUID(), attributed.getName().getString());
        eventAttendees.add(attributed.getUUID());
    }

    private void recordDamageAttribution(LivingEntity entity, ServerPlayer player) {
        if (entity == null || player == null) return;
        lastDamageAttribution.put(entity.getUUID(),
                new DamageAttribution(player.getUUID(), System.currentTimeMillis()));
    }

    /**
     * Resolves who should be credited for indirect damage: projectiles, TNT
     * and owned/tamed pets (wolves, End Crystals' causing entity, etc.).
     */
    private static ServerPlayer resolveAttributedPlayer(MinecraftServer server, DamageSource source) {
        if (source == null) return null;
        ServerPlayer fromCausing = resolveAttributedEntity(server, source.getEntity(), 0);
        if (fromCausing != null) return fromCausing;
        Entity direct = source.getDirectEntity();
        if (direct != null && direct != source.getEntity()) {
            return resolveAttributedEntity(server, direct, 0);
        }
        return null;
    }

    private static ServerPlayer resolveAttributedEntity(MinecraftServer server, Entity entity, int depth) {
        if (entity == null || depth > 6) return null;
        if (entity instanceof ServerPlayer sp) return sp;
        if (entity instanceof Projectile projectile) {
            ServerPlayer owner = resolveAttributedEntity(server, projectile.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof PrimedTnt tnt) {
            ServerPlayer owner = resolveAttributedEntity(server, tnt.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof TraceableEntity traceable) {
            ServerPlayer owner = resolveAttributedEntity(server, traceable.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof OwnableEntity ownable) {
            EntityReference<LivingEntity> ref = ownable.getOwnerReference();
            if (ref != null && server != null) {
                UUID ownerId = ref.getUUID();
                if (ownerId != null) {
                    ServerPlayer online = server.getPlayerList().getPlayer(ownerId);
                    if (online != null) return online;
                }
            }
            ServerPlayer owner = resolveAttributedEntity(server, ownable.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        return null;
    }

    private ServerPlayer attributedKillerForDeath(MinecraftServer server, LivingEntity entity) {
        if (server == null || entity == null) return null;
        DamageAttribution attribution = lastDamageAttribution.remove(entity.getUUID());
        if (attribution == null) return null;
        if (System.currentTimeMillis() - attribution.atMillis() > DAMAGE_ATTRIBUTION_TTL_MILLIS) {
            return null;
        }
        return server.getPlayerList().getPlayer(attribution.playerUuid());
    }

    /** Seeds login grace tracking and drops stale per-login HUD cache state. */
    public void onPlayerJoin(ServerPlayer player) {
        if (player == null) return;
        UUID uuid = player.getUUID();
        playerLoginSeenMillis.putIfAbsent(uuid, System.currentTimeMillis());
        lastSentHud.remove(uuid);
    }

    /** Immediately ends a Bounty Hunt when its marked target disconnects. */
    public void onPlayerDisconnect(MinecraftServer server, UUID uuid) {
        if (server == null || uuid == null) return;
        clearCombatTag(uuid);
        playerLoginSeenMillis.remove(uuid);
        lastSentHud.remove(uuid);
        if (activeEvent == EventKind.BOUNTY_HUNT && uuid.equals(bountyTarget)) {
            broadcast(server, "The Bounty target went offline — the hunt is cancelled.", ChatFormatting.RED);
            finishCurrentEvent(server, true);
        }
    }

    public void onEntityDeath(MinecraftServer server, LivingEntity entity, ServerPlayer killer) {
        if (server == null || entity == null) return;
        ServerPlayer attributed = attributedKillerForDeath(server, entity);
        ServerPlayer creditedKiller = killer != null ? killer : attributed;
        // c5_dragon and generic kill quests are normally credited by
        // RelicboundMod only for a direct ServerPlayer killer. Credit indirect
        // projectile / pet / TNT kills here without double-crediting direct kills.
        if (killer == null && creditedKiller != null
                && !SessionLock.isProtectedTemporaryInventory(creditedKiller)) {
            RelicboundMod.QUESTS.onMobKilled(creditedKiller, entity);
        }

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
            double topDamagerDamage = 0.0;
            for (Map.Entry<UUID, Double> entry : ranking) {
                ServerPlayer candidate = server.getPlayerList().getPlayer(entry.getKey());
                if (isEligible(candidate)) {
                    topDamager = candidate;
                    topDamagerDamage = entry.getValue();
                    break;
                }
            }

            // MVP is the top eligible damage contributor; fall back to the
            // eligible credited killer only when no eligible player damage was
            // recorded. This keeps MVP, primary loot and the MVP record aligned
            // even if an offline/creative/ineligible player ranked first.
            UUID mvpUuid = null;
            String mvpName = "Unknown";
            double mvpDamage = 0.0;
            if (topDamager != null) {
                mvpUuid = topDamager.getUUID();
                mvpName = topDamager.getName().getString();
                mvpDamage = topDamagerDamage;
            } else if (isEligible(creditedKiller)) {
                mvpUuid = creditedKiller.getUUID();
                mvpName = creditedKiller.getName().getString();
            }

            // The #1 eligible damage dealer is the MVP and receives the full
            // primary rewards (including the 1-of-1 Mythic roll); only fall
            // back to the credited killer when no eligible player damage was
            // recorded. This stops a late last-hit from stealing the Mythic
            // or full boss loot from the damage MVP.
            ServerPlayer primary = topDamager != null
                    ? topDamager
                    : (isEligible(creditedKiller) ? creditedKiller : null);
            boolean killingBlowBonus = primary != null && isEligible(creditedKiller)
                    && !creditedKiller.getUUID().equals(primary.getUUID());
            if (primary != null) {
                ServerPlayer recordKiller = isEligible(creditedKiller) ? creditedKiller : primary;
                if (recordKiller != null) {
                    RelicboundMod.STATE.recordBossKill(
                            recordKiller.getUUID(), recordKiller.getName().getString());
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
                String bossTitle = mythic ? "MYTHIC OVERLORD" : "RELICBOUND WARLORD";
                if (killingBlowBonus) {
                    // Landing the final blow still feels rewarding, but it
                    // must not take the Mythic or primary loot from the MVP.
                    giveOrDrop(creditedKiller, RelicboundMod.RELICS.createShardStack(1));
                    giveOrDrop(creditedKiller, new ItemStack(Items.DIAMOND, 4));
                    if (!SessionLock.isProtectedTemporaryInventory(creditedKiller)) {
                        RelicboundMod.QUESTS.onBossDefeated(creditedKiller, mythic);
                    }
                    broadcast(server, creditedKiller.getName().getString() + " landed the killing blow on the "
                            + bossTitle + ", but " + primary.getName().getString()
                            + " claimed MVP & primary loot!", ChatFormatting.GOLD);
                } else {
                    broadcast(server, primary.getName().getString() + " slew the "
                            + bossTitle + "!", ChatFormatting.GOLD);
                }
                if (!SessionLock.isProtectedTemporaryInventory(primary)) {
                    RelicboundMod.QUESTS.onBossDefeated(primary, mythic);
                }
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

            // Assist rewards: >= 10% of max HP. The primary/MVP and any killer
            // who already received the killing-blow shard are skipped so no
            // one is double-rewarded for the same boss kill.
            float assistThreshold = maxHp * 0.10f;
            for (Map.Entry<UUID, Double> entry : ranking) {
                if (entry.getValue() < assistThreshold) continue;
                ServerPlayer p = server.getPlayerList().getPlayer(entry.getKey());
                if (!isEligible(p)) continue;
                if (primary != null && p.getUUID().equals(primary.getUUID())) continue;
                if (killingBlowBonus && p.getUUID().equals(creditedKiller.getUUID())) continue;
                giveOrDrop(p, RelicboundMod.RELICS.createShardStack(mythic ? 2 : 1));
                if (!SessionLock.isProtectedTemporaryInventory(p)) {
                    RelicboundMod.QUESTS.onBossDefeated(p, mythic);
                }
                p.sendSystemMessage(Component.literal("[Relicbound] Boss assist reward: +" + (mythic ? 2 : 1)
                        + " Relic Shard(s)!").withStyle(ChatFormatting.AQUA));
            }

            maybeDropEndEye(server, primary, mythic);

            activeBossUuid = null;
            finishCurrentEvent(server, true);
            return;
        }

        // Bounty Hunt target killed by another player (direct or attributed)
        if (activeEvent == EventKind.BOUNTY_HUNT && bountyTarget != null
                && entity.getUUID().equals(bountyTarget)) {
            boolean alliedKill = creditedKiller != null
                    && RelicboundMod.RELICS.isFriendly(creditedKiller, entity);
            boolean validHunter = isEligible(creditedKiller)
                    && !creditedKiller.getUUID().equals(bountyTarget)
                    && !alliedKill;
            long now = System.currentTimeMillis();
            long lastClaim = creditedKiller != null
                    ? lastBountyClaimMillis.getOrDefault(creditedKiller.getUUID(), 0L) : 0L;
            boolean onCooldown = lastClaim > 0L && now - lastClaim < BOUNTY_CLAIM_COOLDOWN_MILLIS;
            if (validHunter && !onCooldown) {
                giveOrDrop(creditedKiller, RelicboundMod.RELICS.createShardStack(3));
                giveOrDrop(creditedKiller, new ItemStack(Items.DIAMOND, 8));
                lastBountyClaimMillis.put(creditedKiller.getUUID(), now);
                if (!SessionLock.isProtectedTemporaryInventory(creditedKiller)) {
                    RelicboundMod.QUESTS.onEventParticipated(creditedKiller);
                }
                broadcast(server, creditedKiller.getName().getString() + " collected the bounty on "
                        + bountyTargetName + "! Reward: 3 Relic Shards + 8 Diamonds!", ChatFormatting.GOLD);
            } else if (validHunter) {
                broadcast(server, creditedKiller.getName().getString()
                        + " is on Bounty hunter cooldown — no reward for the kill on "
                        + bountyTargetName + ".", ChatFormatting.GRAY);
            } else if (alliedKill) {
                broadcast(server, "The bounty on " + bountyTargetName
                        + " ended without a valid hunter (allied kill).", ChatFormatting.GRAY);
            } else {
                broadcast(server, "The bounty on " + bountyTargetName
                        + " ended without a valid hunter.", ChatFormatting.GRAY);
            }
            finishCurrentEvent(server, true);
            return;
        }

        // Blood Moon bonus drops & kill tracking
        if ((activeEvent == EventKind.BLOOD_MOON || activeEvent == EventKind.MYTHIC_BLOOD_MOON)
                && entity instanceof Enemy && !(entity instanceof ServerPlayer)
                && isEligible(creditedKiller)) {
            bloodMoonKills.merge(creditedKiller.getUUID(), 1, Integer::sum);
            eventAttendees.add(creditedKiller.getUUID());
            creditedKiller.giveExperiencePoints(activeEvent == EventKind.MYTHIC_BLOOD_MOON ? 20 : 10);
            // One extra loot roll from the mob's own loot table delivers the
            // advertised 2x drops. Bosses/guard entities are excluded so an
            // event guard cannot be farmed for a second full drop table.
            if (!eventGuardUuids.contains(entity.getUUID())
                    && (activeBossUuid == null || !entity.getUUID().equals(activeBossUuid))) {
                dropBloodMoonBonusLoot(entity, creditedKiller);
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
        boolean wasMythicBloodMoon = endingEvent == EventKind.MYTHIC_BLOOD_MOON;
        if ((activeEvent == EventKind.BLOOD_MOON || activeEvent == EventKind.MYTHIC_BLOOD_MOON) && !bloodMoonKills.isEmpty()) {
            boolean mythic = (activeEvent == EventKind.MYTHIC_BLOOD_MOON);
            UUID top = bloodMoonKills.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey).orElse(null);
            if (top != null) {
                ServerPlayer winner = server.getPlayerList().getPlayer(top);
                if (isEligible(winner)) {
                    giveOrDrop(winner, RelicboundMod.RELICS.createShardStack(mythic ? 3 : 1));
                    if (mythic) giveOrDrop(winner, new ItemStack(Items.DIAMOND, 12));
                    RelicboundMod.LOGGER.info("[Relicbound] Blood Moon top slayer reward: {} ({} kills) -> {}",
                            winner.getName().getString(), bloodMoonKills.get(top),
                            mythic ? "3 Relic Shards + 12 Diamonds" : "1 Relic Shard");
                    broadcast(server, (mythic ? "Mythic " : "") + "Blood Moon ended! Top slayer: " + winner.getName().getString()
                            + " (" + bloodMoonKills.get(top) + " kills) — awarded " + (mythic ? "3 Relic Shards + 12 Diamonds!" : "1 Relic Shard!"),
                            mythic ? ChatFormatting.DARK_PURPLE : ChatFormatting.RED);
                }
            }
        }
        // Participation reward must run while event location/damage maps are intact.
        if (endingEvent != null && endingEvent != EventKind.NONE) {
            if (wasBloodMoon && bloodMoonKills.isEmpty()) {
                RelicboundMod.LOGGER.info("[Relicbound] Blood Moon ended with no credited hostile kills; no kill rewards paid.");
            }
            awardEventParticipation(server, endingEvent);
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
                BlockPos guardPos = eventGuardPositions.get(guardId);
                if (guardPos == null) guardPos = eventPos;
                if (guardPos != null) {
                    ow.getChunk(guardPos.getX() >> 4, guardPos.getZ() >> 4);
                }
                var guard = ow.getEntity(guardId);
                if (guard != null) guard.discard();
            }
            eventGuardUuids.clear();
            eventGuardPositions.clear();
        }
        // A timed-out boss should not linger in the world with event buffs.
        if (activeBossUuid != null) {
            ServerLevel ow = server.overworld();
            // Force-load the boss's chunk first: a persistent boss left in an
            // unloaded chunk would otherwise be orphaned forever.
            BlockPos bossPos = lastBossPos != null ? lastBossPos : eventPos;
            if (bossPos != null) {
                ow.getChunk(bossPos.getX() >> 4, bossPos.getZ() >> 4);
            }
            var boss = ow.getEntity(activeBossUuid);
            if (boss != null) boss.discard();
            activeBossUuid = null;
        }
        lastBossPos = null;
        lastBossMarkerChunk = Long.MIN_VALUE;
        eventGuardMarkerChunks.clear();
        if (bossBar != null) {
            bossBar.removeAllPlayers();
            bossBar = null;
        }
        activeEvent = EventKind.NONE;
        activeBossUuid = null;
        activeBossName = "";
        activeBossScaledPlayers = -1;
        bossPhase = 0;
        shockwaveAtTick = -1L;
        shockwaveCenter = null;
        hazardBlastAtTick = -1L;
        hazardBlastCenter = null;
        nextEnrageBlastTick = 0L;
        eventPos = null;
        eventChestPos = null;
        kothHolder = null;
        kothProgress = 0.0;
        kothEmptySeconds = 0;
        kothPresenceSeconds.clear();
        eventAttendees.clear();
        eventParticipationAwarded.clear();
        lastDamageAttribution.clear();
        eventGuardPositions.clear();
        eventBlockEntityTags.clear();
        bountyTarget = null;
        bountyTargetName = "";
        nextBountyPingTick = 0;
        nextStructureHuntHintTick = 0;
        structureHuntTarget = null;
        structureHuntBiome = false;
        bloodMoonKills.clear();
        bossDamageByPlayer.clear();
        bossDamagerNames.clear();
        if (wasBloodMoon) {
            DiscordEventWebhook.postBloodMoon(false, wasMythicBloodMoon);
        }
        // Clean end: terrain and event entities are already restored/removed,
        // so the crash marker must not survive into the next startup.
        deleteEventMarker(server);
        lastSentHud.clear();
        if (!silent) {
            broadcast(server, "The Relicbound Event has ended.", ChatFormatting.GRAY);
        }
    }

    private void trackLocationAttendees(MinecraftServer server) {
        if (server == null || eventPos == null || activeEvent == EventKind.NONE) return;
        if (activeEvent != EventKind.SUPPLY_DROP
                && activeEvent != EventKind.MYTHIC_SUPPLY_DROP
                && activeEvent != EventKind.METEOR_SHOWER) {
            return;
        }
        ServerLevel ow = server.overworld();
        double radiusSq = EVENT_ATTENDEE_RADIUS * EVENT_ATTENDEE_RADIUS;
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (p.level() != ow || !isEligible(p)) continue;
            if (SessionLock.isProtectedTemporaryInventory(p) || SessionLock.hasExclusiveSession(p)) continue;
            if (p.distanceToSqr(eventPos.getX() + 0.5, eventPos.getY() + 0.5, eventPos.getZ() + 0.5) <= radiusSq) {
                eventAttendees.add(p.getUUID());
            }
        }
    }

    private void awardEventParticipation(MinecraftServer server, EventKind endingEvent) {
        if (server == null || endingEvent == null || endingEvent == EventKind.NONE) return;
        Set<UUID> attendees = new HashSet<>(eventAttendees);
        switch (endingEvent) {
            case BOSS_RAID, MYTHIC_BOSS_RAID -> {
                for (Map.Entry<UUID, Double> entry : bossDamageByPlayer.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null && entry.getValue() > 0.0) {
                        attendees.add(entry.getKey());
                    }
                }
            }
            case KOTH -> {
                for (Map.Entry<UUID, Integer> entry : kothPresenceSeconds.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null && entry.getValue() >= 10) {
                        attendees.add(entry.getKey());
                    }
                }
            }
            case SUPPLY_DROP, MYTHIC_SUPPLY_DROP, METEOR_SHOWER -> {
                trackLocationAttendees(server);
                attendees.addAll(eventAttendees);
            }
            case BLOOD_MOON, MYTHIC_BLOOD_MOON -> attendees.addAll(bloodMoonKills.keySet());
            default -> {
            }
        }
        for (UUID id : attendees) {
            if (id == null || !eventParticipationAwarded.add(id)) continue;
            ServerPlayer p = server.getPlayerList().getPlayer(id);
            if (!isEligible(p)) {
                if (p != null) {
                    RelicboundMod.LOGGER.info("[Relicbound] Event participation reward skipped for {} (only Survival players receive event rewards).",
                            p.getName().getString());
                }
                continue;
            }
            if (SessionLock.isProtectedTemporaryInventory(p) || SessionLock.hasExclusiveSession(p)) continue;
            giveOrDrop(p, RelicboundMod.RELICS.createShardStack(1));
            RelicboundMod.LOGGER.info("[Relicbound] Event participation reward: {} ({}) -> 1 Relic Shard",
                    p.getName().getString(), endingEvent);
            p.sendSystemMessage(Component.literal("[Relicbound] Event participation reward: +1 Relic Shard!")
                    .withStyle(ChatFormatting.AQUA));
        }
    }

    private void refreshTrackedEntityMarker(MinecraftServer server) {
        if (server == null) return;
        if (activeBossUuid == null && eventGuardUuids.isEmpty()) return;
        ServerLevel ow = server.overworld();
        boolean changed = false;
        if (activeBossUuid != null) {
            Entity boss = ow.getEntity(activeBossUuid);
            if (boss != null) {
                BlockPos pos = boss.blockPosition().immutable();
                lastBossPos = pos;
                if (ChunkPos.pack(pos) != lastBossMarkerChunk) changed = true;
            }
        }
        for (UUID id : eventGuardUuids) {
            Entity guard = ow.getEntity(id);
            if (guard == null) continue;
            BlockPos pos = guard.blockPosition().immutable();
            eventGuardPositions.put(id, pos);
            long chunk = ChunkPos.pack(pos);
            Long previousChunk = eventGuardMarkerChunks.get(id);
            if (previousChunk == null || previousChunk.longValue() != chunk) {
                changed = true;
            }
        }
        if (changed) writeEventMarker(server);
    }

    private void buffNearbyMonsters(MinecraftServer server) {
        buffNearbyMonsters(server, false);
    }

    private void buffNearbyMonsters(MinecraftServer server, boolean mythic) {
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        int strengthAmp = mythic ? cfg.mythicBloodMoonMonsterStrengthAmplifier : cfg.bloodMoonMonsterStrengthAmplifier;
        int speedAmp = mythic ? cfg.mythicBloodMoonMonsterSpeedAmplifier : cfg.bloodMoonMonsterSpeedAmplifier;
        boolean emitParticles = server.getTickCount() % 40 == 0;
        Set<UUID> buffedThisTick = new HashSet<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ServerLevel sl = (ServerLevel) p.level();
            AABB box = p.getBoundingBox().inflate(32);
            for (Monster m : sl.getEntitiesOfClass(Monster.class, box)) {
                if (!buffedThisTick.add(m.getUUID())) continue;
                if (strengthAmp >= 0) {
                    m.addEffect(new MobEffectInstance(MobEffects.STRENGTH, 60, strengthAmp, true, false));
                }
                if (speedAmp >= 0) {
                    m.addEffect(new MobEffectInstance(MobEffects.SPEED, 60, speedAmp, true, false));
                }
                if (emitParticles) {
                    sl.sendParticles(mythic ? ParticleTypes.WITCH : ParticleTypes.FLAME, m.getX(), m.getY() + 1.0, m.getZ(), 4, 0.35, 0.5, 0.35, 0.02);
                    sl.sendParticles(ParticleTypes.CRIMSON_SPORE, m.getX(), m.getY() + 1.0, m.getZ(), 6, 0.4, 0.6, 0.4, 0.02);
                }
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
        // Offline players keep their saved prior-team entries on disk until
        // restoreBlackoutTeamOnJoin runs when they next log in.
        restoreBlackoutTeams(server);
        Scoreboard sb = server.getScoreboard();
        PlayerTeam team = sb.getPlayerTeam(BLACKOUT_TEAM);
        if (team != null) {
            sb.removePlayerTeam(team);
        }
        if (blackoutPriorTeams.isEmpty()) {
            deleteBlackoutPriorFile(server);
        } else {
            saveBlackoutPriorTeams(server);
        }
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

    /**
     * Restores a single player's saved prior team when they join after a
     * Blackout. Keeps the persisted mapping for any other still-offline players.
     */
    public void restoreBlackoutTeamOnJoin(ServerPlayer player) {
        if (player == null) return;
        MinecraftServer server = player.level().getServer();
        if (server == null) return;
        if (activeEvent == EventKind.BLACKOUT) return;
        if (!blackoutPriorTeams.containsKey(player.getUUID())) {
            loadBlackoutPriorTeams(server);
        }
        String priorName = blackoutPriorTeams.remove(player.getUUID());
        if (priorName == null) return;
        Scoreboard sb = server.getScoreboard();
        PlayerTeam prior = sb.getPlayerTeam(priorName);
        String name = player.getScoreboardName();
        if (prior != null) {
            sb.addPlayerToTeam(name, prior);
        } else {
            PlayerTeam current = sb.getPlayersTeam(name);
            if (current != null && BLACKOUT_TEAM.equals(current.getName())) {
                sb.removePlayerFromTeam(name);
            }
        }
        if (blackoutPriorTeams.isEmpty()) {
            deleteBlackoutPriorFile(server);
        } else {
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
            String name = player.getScoreboardName();
            if (prior != null) {
                sb.addPlayerToTeam(name, prior);
            } else {
                PlayerTeam current = sb.getPlayersTeam(name);
                if (current != null && BLACKOUT_TEAM.equals(current.getName())) {
                    sb.removePlayerFromTeam(name);
                }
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
        int version = 2;
        String event;
        String dimension;
        long savedAtEpochMs;
        List<MarkerBlock> blocks = new ArrayList<>();
        List<String> entityUuids = new ArrayList<>();
        List<MarkerEntity> entities = new ArrayList<>();
    }

    /** One previous blockstate, stored as SNBT so properties survive a crash. */
    private static final class MarkerBlock {
        int x;
        int y;
        int z;
        String state;
        String blockEntity;

        MarkerBlock() {
        }

        MarkerBlock(int x, int y, int z, String state, String blockEntity) {
            this.x = x;
            this.y = y;
            this.z = z;
            this.state = state;
            this.blockEntity = blockEntity;
        }
    }

    /** One tracked event entity UUID plus its last known chunk coordinates. */
    private static final class MarkerEntity {
        String uuid;
        int chunkX;
        int chunkZ;

        MarkerEntity() {
        }

        MarkerEntity(String uuid, int chunkX, int chunkZ) {
            this.uuid = uuid;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
        }
    }

    private static Path eventMarkerPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.DATA).resolve("relicbound_event_marker.json");
    }

    private void rebuildMarkerBlocksCache() {
        cachedMarkerBlocks.clear();
        for (Map.Entry<BlockPos, BlockState> entry : eventBlocks.entrySet()) {
            BlockPos pos = entry.getKey();
            try {
                CompoundTag tag = NbtUtils.writeBlockState(entry.getValue());
                CompoundTag beTag = eventBlockEntityTags.get(pos);
                cachedMarkerBlocks.add(new MarkerBlock(pos.getX(), pos.getY(), pos.getZ(),
                        tag.toString(), beTag != null ? beTag.toString() : null));
            } catch (Throwable ignored) {
                // Never let an exotic blockstate block crash-marker persistence.
            }
        }
        markerBlocksDirty = false;
    }

    private void writeEventMarker(MinecraftServer server) {
        if (server == null) return;
        if (activeEvent == null || activeEvent == EventKind.NONE
                || (eventBlocks.isEmpty() && activeBossUuid == null && eventGuardUuids.isEmpty())) {
            deleteEventMarker(server);
            return;
        }
        EventMarker marker = new EventMarker();
        marker.event = activeEvent != null ? activeEvent.name() : EventKind.NONE.name();
        marker.dimension = server.overworld().dimension().identifier().toString();
        marker.savedAtEpochMs = System.currentTimeMillis();
        if (markerBlocksDirty) rebuildMarkerBlocksCache();
        marker.blocks = cachedMarkerBlocks;
        if (activeBossUuid != null) {
            BlockPos bossPos = lastBossPos != null ? lastBossPos : eventPos;
            int cx = bossPos != null ? bossPos.getX() >> 4 : 0;
            int cz = bossPos != null ? bossPos.getZ() >> 4 : 0;
            marker.entities.add(new MarkerEntity(activeBossUuid.toString(), cx, cz));
            marker.entityUuids.add(activeBossUuid.toString());
            lastBossMarkerChunk = ChunkPos.pack(cx, cz);
        } else {
            lastBossMarkerChunk = Long.MIN_VALUE;
        }
        eventGuardMarkerChunks.clear();
        for (UUID guardId : eventGuardUuids) {
            BlockPos guardPos = eventGuardPositions.get(guardId);
            if (guardPos == null) guardPos = eventPos;
            int cx = guardPos != null ? guardPos.getX() >> 4 : 0;
            int cz = guardPos != null ? guardPos.getZ() >> 4 : 0;
            marker.entities.add(new MarkerEntity(guardId.toString(), cx, cz));
            marker.entityUuids.add(guardId.toString());
            eventGuardMarkerChunks.put(guardId, ChunkPos.pack(cx, cz));
        }
        Path path = eventMarkerPath(server);
        String json = EVENT_MARKER_GSON.toJson(marker);
        if (!markerActive) {
            // Initial crash-marker creation stays synchronous so a crash in the
            // very next ticks still sees terrain/mobs on disk.
            JsonSaveQueue.cancel(path);
            writeJsonAtomic(path, json);
            markerActive = true;
        } else {
            // Routine chunk-move updates are debounced off the main thread.
            // deleteEventMarker cancels pending work under JsonSaveQueue's
            // write lock before deleting, so a stale snapshot cannot resurrect it.
            JsonSaveQueue.schedule(path, json);
        }
    }

    private void deleteEventMarker(MinecraftServer server) {
        if (server == null) return;
        Path path = eventMarkerPath(server);
        // cancel() drains any in-flight writer before returning, then the delete
        // below wins; no queued snapshot can resurrect the marker afterwards.
        JsonSaveQueue.cancel(path);
        deleteFile(path);
        markerActive = false;
        cachedMarkerBlocks.clear();
        markerBlocksDirty = true;
        lastBossMarkerChunk = Long.MIN_VALUE;
        eventGuardMarkerChunks.clear();
    }

    /**
     * Restores terrain and removes persistent event mobs left behind when the
     * server crashed mid-event. Called from startup cleanup before the world is
     * accepted by players.
     */
    private void cleanupStaleEventMarker(MinecraftServer server) {
        Path file = eventMarkerPath(server);
        if (!Files.exists(file)) return;
        boolean completed = false;
        try {
            EventMarker marker = EVENT_MARKER_GSON.fromJson(Files.readString(file), EventMarker.class);
            if (marker != null) {
                ServerLevel level = server.overworld();
                if (marker.dimension != null && !marker.dimension.isBlank()) {
                    try {
                        Identifier dimId = Identifier.tryParse(marker.dimension);
                        if (dimId != null) {
                            ServerLevel resolved = server.getLevel(
                                    ResourceKey.create(Registries.DIMENSION, dimId));
                            if (resolved != null) level = resolved;
                        }
                    } catch (RuntimeException ignored) {
                        // Keep overworld fallback for malformed legacy markers.
                    }
                }
                HolderGetter<Block> blockLookup = server.registryAccess().lookupOrThrow(Registries.BLOCK);
                int restoredBlocks = 0;
                if (marker.blocks != null) {
                    List<MarkerBlock> orderedBlocks = new ArrayList<>(marker.blocks);
                    orderedBlocks.sort(Comparator.comparingInt((MarkerBlock b) -> b == null ? 0 : b.y).reversed());
                    List<MarkerBlock> blockEntities = new ArrayList<>();
                    for (MarkerBlock block : orderedBlocks) {
                        if (block == null || block.state == null) continue;
                        BlockPos pos = new BlockPos(block.x, block.y, block.z);
                        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
                        try {
                            CompoundTag tag = TagParser.parseCompoundFully(block.state);
                            BlockState state = NbtUtils.readBlockState(blockLookup, tag);
                            level.setBlock(pos, state, CLEAR_FLAGS);
                            restoredBlocks++;
                            if (block.blockEntity != null && !block.blockEntity.isBlank()) {
                                blockEntities.add(block);
                            }
                        } catch (Exception ignored) {
                            // Unknown/removed blocks are skipped, not fatal.
                        }
                    }
                    for (MarkerBlock block : blockEntities) {
                        BlockPos pos = new BlockPos(block.x, block.y, block.z);
                        try {
                            CompoundTag stateTag = TagParser.parseCompoundFully(block.state);
                            BlockState state = NbtUtils.readBlockState(blockLookup, stateTag);
                            CompoundTag beTag = TagParser.parseCompoundFully(block.blockEntity);
                            BlockEntity be = BlockEntity.loadStatic(pos, state, beTag, level.registryAccess());
                            if (be != null) level.setBlockEntity(be);
                        } catch (Exception ignored) {
                            // A broken block entity payload must not block cleanup.
                        }
                    }
                }
                int removedEntities = 0;
                Set<UUID> seenEntityIds = new HashSet<>();
                if (marker.entities != null) {
                    for (MarkerEntity tracked : marker.entities) {
                        if (tracked == null || tracked.uuid == null) continue;
                        try {
                            UUID id = UUID.fromString(tracked.uuid);
                            if (!seenEntityIds.add(id)) continue;
                            level.getChunk(tracked.chunkX, tracked.chunkZ);
                            var entity = level.getEntity(id);
                            if (entity != null) {
                                entity.discard();
                                removedEntities++;
                            }
                        } catch (IllegalArgumentException ignored) {
                            // Ignore malformed UUID entries.
                        }
                    }
                }
                if (marker.entityUuids != null) {
                    for (String raw : marker.entityUuids) {
                        if (raw == null) continue;
                        try {
                            UUID id = UUID.fromString(raw);
                            if (!seenEntityIds.add(id)) continue;
                            var entity = level.getEntity(id);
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
            completed = true;
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Relicbound] Failed to read event crash marker: {}", e.getMessage());
        }
        // Delete the crash marker only after cleanup completed successfully.
        if (completed) {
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
        return pickSafeSurfacePos(level, 2, 2, 1);
    }

    private BlockPos pickSafeSurfacePos(ServerLevel level, int radiusXZ, int up, int down) {
        if (level == null) return BlockPos.ZERO;
        RelicboundConfig cfg = RelicboundMod.CONFIG;
        int minR = Math.max(1, cfg.minEventRadius);
        int maxR = Math.max(minR + 1, cfg.maxEventRadius);
        // Bound force-loaded chunk probes in every fallback pass. Searching an
        // ocean or fully claimed ring across hundreds of fresh chunks can
        // exhaust server heap memory while an event is starting.
        Set<Long> probedChunks = new HashSet<>();
        int maxProbedChunks = 32;
        for (int attempt = 0; attempt < 100; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            int dist = minR + random.nextInt(maxR - minR);
            int x = (int) (Math.cos(angle) * dist);
            int z = (int) (Math.sin(angle) * dist);
            if (!claimSurfaceProbe(probedChunks, x, z, maxProbedChunks)) break;
            BlockPos pos = surfaceCandidate(level, x, z);
            if (pos != null && isSafeEventFootprint(level, pos, radiusXZ, down, up)) {
                return pos;
            }
        }
        // Widen the search if the configured ring is claimed or occupied.
        for (int attempt = 0; attempt < 240; attempt++) {
            double angle = random.nextDouble() * Math.PI * 2;
            int dist = maxR + attempt * 17 + random.nextInt(64);
            int x = (int) (Math.cos(angle) * dist);
            int z = (int) (Math.sin(angle) * dist);
            if (!claimSurfaceProbe(probedChunks, x, z, maxProbedChunks)) break;
            BlockPos pos = surfaceCandidate(level, x, z);
            if (pos != null && isSafeEventFootprint(level, pos, radiusXZ, down, up)) {
                return pos;
            }
        }
        RelicboundMod.LOGGER.warn("[Relicbound] No safe event position found near configured radius; widening search");
        for (int attempt = 0; attempt < 500; attempt++) {
            int x = random.nextInt(20001) - 10000;
            int z = random.nextInt(20001) - 10000;
            if (!claimSurfaceProbe(probedChunks, x, z, maxProbedChunks)) break;
            BlockPos pos = surfaceCandidate(level, x, z);
            if (pos != null && isSafeEventFootprint(level, pos, radiusXZ, down, up)) {
                return pos;
            }
        }
        // Extremely degenerate world (fully claimed): pick a surfaced point
        // away from spawn as last resort rather than placing at spawn.
        BlockPos spawn = level.getRespawnData() != null ? level.getRespawnData().pos() : BlockPos.ZERO;
        for (int i = 1; i <= 64; i++) {
            int x = spawn.getX() + 256 + i * 16;
            int z = spawn.getZ() + 256;
            if (!claimSurfaceProbe(probedChunks, x, z, maxProbedChunks)) break;
            BlockPos pos = surfaceCandidate(level, x, z);
            if (pos != null) return pos;
        }
        level.getChunk(256 >> 4, 256 >> 4);
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, 256, 256);
        return new BlockPos(256, Math.max(64, y), 256);
    }

    /** True when this chunk coordinate may be force-loaded within the budget. */
    private static boolean claimSurfaceProbe(Set<Long> probedChunks, int x, int z, int limit) {
        int chunkX = x >> 4;
        int chunkZ = z >> 4;
        long key = ((long) chunkX << 32) ^ (chunkZ & 0xffffffffL);
        if (probedChunks.contains(key)) return true;
        if (probedChunks.size() >= limit) return false;
        probedChunks.add(key);
        return true;
    }

    private static BlockPos surfaceCandidate(ServerLevel level, int x, int z) {
        if (level == null) return null;
        // Force-load chunk so Heightmap returns the true Overworld surface.
        level.getChunk(x >> 4, z >> 4);
        int y = level.getHeight(Heightmap.Types.WORLD_SURFACE, x, z);
        BlockPos pos = new BlockPos(x, y, z);
        if (y > 60 && level.canSeeSky(pos)
                && !level.getFluidState(pos.below()).isSource()
                && level.getBlockState(pos.below()).isSolid()) {
            return pos;
        }
        return null;
    }

    /**
     * Verifies the whole footprint an event will touch: away from world spawn,
     * not in an OPAC claim, duel arena slot or tournament plot, and no
     * existing BlockEntity will be overwritten.
     */
    private boolean isSafeEventFootprint(ServerLevel level, BlockPos center,
                                         int radiusXZ, int down, int up) {
        if (level == null || center == null) return false;
        if (isNearWorldSpawn(level, center)) return false;
        for (int dx = -radiusXZ; dx <= radiusXZ; dx++) {
            for (int dz = -radiusXZ; dz <= radiusXZ; dz++) {
                int x = center.getX() + dx;
                int z = center.getZ() + dz;
                BlockPos column = new BlockPos(x, center.getY(), z);
                if (isInsideOpacClaim(level, column)) return false;
                for (int dy = -down; dy <= up; dy++) {
                    BlockPos pos = new BlockPos(x, center.getY() + dy, z);
                    if (isInsideActiveDuelSlot(level, pos)) return false;
                    if (isInsideTournamentProtected(level, pos)) return false;
                    level.getChunk(x >> 4, z >> 4);
                    if (level.getBlockEntity(pos) != null) return false;
                }
            }
        }
        return true;
    }

    private static boolean isNearWorldSpawn(ServerLevel level, BlockPos pos) {
        MinecraftServer server = level.getServer();
        if (server == null) return false;
        ServerLevel overworld = server.overworld();
        if (overworld == null || !Level.OVERWORLD.equals(level.dimension())) return false;
        BlockPos spawn = overworld.getRespawnData().pos();
        double dx = (pos.getX() + 0.5) - (spawn.getX() + 0.5);
        double dz = (pos.getZ() + 0.5) - (spawn.getZ() + 0.5);
        return dx * dx + dz * dz <= EVENT_SPAWN_CLEAR_RADIUS * EVENT_SPAWN_CLEAR_RADIUS;
    }

    private static boolean isInsideActiveDuelSlot(ServerLevel level, BlockPos pos) {
        if (RelicboundMod.DUELS == null || level == null || pos == null) return false;
        try {
            var slot = RelicboundMod.DUELS.arenas.findSlotContaining(pos);
            if (slot == null) return false;
            return slot.level == null || slot.level.dimension().equals(level.dimension());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isInsideTournamentProtected(ServerLevel level, BlockPos pos) {
        if (RelicboundMod.TOURNAMENTS == null || level == null || pos == null) return false;
        try {
            if (RelicboundMod.TOURNAMENTS.isBuildProtectedBlock(level, pos)) return true;
            if (RelicboundMod.TOURNAMENTS.isPvpArenaProtectedBlock(level, pos)) return true;
            if (RelicboundMod.TOURNAMENTS.isBuildExplosionProtected(level, Vec3.atCenterOf(pos))) return true;
            if (RelicboundMod.TOURNAMENTS.isActive() && Level.OVERWORLD.equals(level.dimension())) {
                BlockPos origin = RelicboundMod.TOURNAMENTS.getActiveArenaOrigin();
                var size = RelicboundMod.TOURNAMENTS.getActiveArenaSize();
                if (origin != null && size != null) {
                    int minX = origin.getX();
                    int minY = origin.getY();
                    int minZ = origin.getZ();
                    if (pos.getX() >= minX && pos.getX() < minX + size.getX()
                            && pos.getY() >= minY && pos.getY() < minY + size.getY()
                            && pos.getZ() >= minZ && pos.getZ() < minZ + size.getZ()) {
                        return true;
                    }
                }
                if (RelicboundMod.TOURNAMENTS.hasPlacedArena()) {
                    BlockPos arenaOrigin = RelicboundMod.TOURNAMENTS.getArenaOrigin();
                    if (arenaOrigin != null
                            && Math.abs(pos.getX() - arenaOrigin.getX()) <= 48
                            && Math.abs(pos.getZ() - arenaOrigin.getZ()) <= 48
                            && Math.abs(pos.getY() - arenaOrigin.getY()) <= 48) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {
            // Optional safety: never crash event startup on tournament queries.
        }
        return false;
    }

    private static boolean bindOpacClaims() {
        if (opacClaimsBindAttempted) return opacClaimsBound;
        synchronized (EventManager.class) {
            if (opacClaimsBindAttempted) return opacClaimsBound;
            opacClaimsBindAttempted = true;
            try {
                ClassLoader loader = EventManager.class.getClassLoader();
                Class<?> api = Class.forName("xaero.pac.common.server.api.OpenPACServerAPI", false, loader);
                opacApiGetClaims = api.getMethod("get", MinecraftServer.class);
                opacGetServerClaimsManager = api.getMethod("getServerClaimsManager");
                Class<?> claims = Class.forName(
                        "xaero.pac.common.server.claims.api.IServerClaimsManagerAPI", false, loader);
                opacClaimsGet = claims.getMethod("get", Identifier.class, int.class, int.class);
                opacClaimsBound = true;
            } catch (Throwable t) {
                opacClaimsBound = false;
            }
        }
        return opacClaimsBound;
    }

    private static boolean isInsideOpacClaim(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null) return false;
        if (!FabricLoader.getInstance().isModLoaded("openpartiesandclaims")) return false;
        if (!bindOpacClaims()) return true; // fail closed when OPAC is loaded
        try {
            MinecraftServer server = level.getServer();
            if (server == null) return true;
            Object api = opacApiGetClaims.invoke(null, server);
            if (api == null) return true;
            Object claims = opacGetServerClaimsManager.invoke(api);
            if (claims == null) return true;
            Object claim = opacClaimsGet.invoke(claims, level.dimension().identifier(),
                    pos.getX() >> 4, pos.getZ() >> 4);
            return claim != null;
        } catch (Throwable ignored) {
            return true;
        }
    }

    private static boolean bindOpacParty() {
        if (opacPartyBindAttempted) return opacPartyBound;
        synchronized (EventManager.class) {
            if (opacPartyBindAttempted) return opacPartyBound;
            opacPartyBindAttempted = true;
            try {
                ClassLoader loader = EventManager.class.getClassLoader();
                Class<?> api = Class.forName("xaero.pac.common.server.api.OpenPACServerAPI", false, loader);
                opacApiGetParty = api.getMethod("get", MinecraftServer.class);
                opacGetPartyManager = api.getMethod("getPartyManager");
                Class<?> manager = Class.forName(
                        "xaero.pac.common.server.parties.party.api.IPartyManagerAPI", false, loader);
                opacGetPartyByMember = manager.getMethod("getPartyByMember", UUID.class);
                Class<?> party = Class.forName(
                        "xaero.pac.common.server.parties.party.api.IServerPartyAPI", false, loader);
                opacPartyGetId = party.getMethod("getId");
                opacPartyBound = true;
            } catch (Throwable t) {
                opacPartyBound = false;
            }
        }
        return opacPartyBound;
    }

    private static UUID opacPartyId(MinecraftServer server, UUID playerId) {
        if (server == null || playerId == null) return null;
        if (!FabricLoader.getInstance().isModLoaded("openpartiesandclaims")) return null;
        if (!bindOpacParty()) return null;
        try {
            Object api = opacApiGetParty.invoke(null, server);
            if (api == null) return null;
            Object manager = opacGetPartyManager.invoke(api);
            if (manager == null) return null;
            Object party = opacGetPartyByMember.invoke(manager, playerId);
            if (party == null) return null;
            Object id = opacPartyGetId.invoke(party);
            return id instanceof UUID uuid ? uuid : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private String eventGroupKey(MinecraftServer server, ServerPlayer player) {
        if (player == null) return null;
        UUID opacParty = opacPartyId(server, player.getUUID());
        if (opacParty != null) return "opac:" + opacParty;
        if (RelicboundMod.DUELS != null) {
            try {
                var duelParty = RelicboundMod.DUELS.parties.getParty(player.getUUID());
                if (duelParty != null && duelParty.leader != null) {
                    return "duelparty:" + duelParty.leader;
                }
            } catch (Throwable ignored) {
                // Ignore optional party query failures.
            }
        }
        PlayerTeam team = player.getTeam();
        if (team != null && !BLACKOUT_TEAM.equals(team.getName())) {
            return "team:" + team.getName();
        }
        return null;
    }

    /**
     * When any online players are in a party/team, auto-events need at least
     * two distinct groups so a single clan plus solos cannot farm events alone.
     */
    private boolean hasFairAutoEventGroups(MinecraftServer server) {
        if (server == null) return false;
        Set<String> groups = new HashSet<>();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!isEligible(p)) continue;
            String key = eventGroupKey(server, p);
            if (key != null) groups.add(key);
        }
        return groups.isEmpty() || groups.size() >= 2;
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
