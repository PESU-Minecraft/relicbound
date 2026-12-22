package com.relicbound.config;
import com.relicbound.RelicboundMod;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public class RelicboundConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path CONFIG_PATH = FabricLoader.getInstance().getConfigDir().resolve("relicbound.json");

    // Event scheduling
    public int minEventIntervalMinutes = 60;
    public int maxEventIntervalMinutes = 90;
    public int minPlayersForAutoEvent = 5;

    // Tier weights (Common 60 / High-Stakes 28 / Mythic 12)
    public int commonWeight = 60;
    public int highStakesWeight = 28;
    public int mythicWeight = 12;

    // Relic balance guardrails
    public int relicGracePeriodHours = 72;
    public int relicInactivityReclaimDays = 10;
    public int relicShardCraftCost = 10;
    public double highStakesRelicDropChance = 0.15;
    /** Bonus multiplier applied to Zephyr Boots mace damage (0.1..1.0). */
    public double zephyrMaceBonusMultiplier = 0.75;
    /**
     * When true, Better Combat animations/hitboxes only drive Relicbound
     * ({@code relicbound:*}) weapons; vanilla and other modded weapons fall
     * through to normal vanilla attacks. Set false to restore the old
     * Better Combat behavior for every weapon.
     */
    public boolean betterCombatOnlyRelicWeapons = true;

    // Boss Summon Totem (Relic Shard sink)
    public int bossTotemShardCost = 8;
    public int bossTotemCooldownMinutes = 10;

    // End Remastered boss eye drops
    public double normalBossEyeDropChance = 0.05;
    public double mythicBossEyeDropChance = 0.50;

    // Boss scaling: original HP values, nearby eligible-survivor scaling capped at 6.
    public double bossBaseHp = 250.0;
    public double bossHpPerNearbyPlayer = 100.0;
    public double mythicBossBaseHp = 450.0;
    public double mythicBossHpPerNearbyPlayer = 150.0;
    public int bossMaxNearbyScalingPlayers = 6;
    // Per-hit cap for direct hits from the active raid boss, applied after
    // difficulty scaling and before armor. 0 (or negative) disables the cap.
    // 55 raw is about 6.3 hearts through full Prot IV netherite on Hard.
    public double bossMaxHitDamage = 55.0;
    public int mythicWarningSeconds = 300; // 5 minutes

    // Blood Moon tuning: keep the event dangerous through Speed + 2x drops,
    // without giant flat Strength damage that overwhelms armor. Normal mobs
    // get Speed I; mythic mobs get Strength I + Speed II. Amplifier -1
    // disables a buff. Players deliberately receive no Resistance buff.
    public int bloodMoonMonsterStrengthAmplifier = -1;
    public int mythicBloodMoonMonsterStrengthAmplifier = 0;
    public int bloodMoonMonsterSpeedAmplifier = 0;
    public int mythicBloodMoonMonsterSpeedAmplifier = 1;
    // Modded boss entity IDs (auto-used when the mod is installed).
    // The Lich is the giant 3-phase 3D Corrupted Champion and is reserved for
    // Mythic raids. Mutant Monsters adds four large 3D beasts: the zombie,
    // skeleton, creeper and enderman. The Mutant Enderman headlines the Mythic
    // pool alongside the Lich; the rest join normal boss raids.
    public java.util.List<String> bossEntityIds = java.util.List.of(
            "graveyard:nightmare",
            "graveyard:corrupted_vindicator",
            "graveyard:revenant",
            "graveyard:reaper",
            "mutantmonsters:mutant_zombie",
            "mutantmonsters:mutant_skeleton",
            "mutantmonsters:mutant_creeper"
    );
    public java.util.List<String> mythicBossEntityIds = java.util.List.of(
            "graveyard:lich",
            "mutantmonsters:mutant_enderman"
    );

    // Base relics are personal (every player can earn one). Mythic variants
    // remain server-unique. Set false to restore the old one-per-server rule.
    public boolean personalRelics = true;

    // Architect's Scepter builder
    public int builderMaxBlocks = 64;
    public int builderMaxFillBlocks = 512;
    public double builderReach = 8.0;

    // Client-side anti-cheat (mod-list + JAR SHA-256 whitelist/blacklist)
    public boolean enableClientModCheck = true;
    public boolean strictWhitelistMode = false; // Set true on server once allowedModIds / allowedJarHashes are locked
    /**
     * Option A core-integrity layer: the official core mods must always be
     * installed and their JARs must match {@link #allowedJarHashes}. This runs
     * independently of {@link #strictWhitelistMode}, so Lunar/Prism users may
     * add extra client-side mods without being kicked.
     */
    public boolean requireCoreJarIntegrity = true;
    /**
     * Mod ids that every verified client must have. The list is always
     * extended with {@code relicbound} by the handshake verifier.
     */
    public java.util.List<String> requiredCoreModIds = new java.util.ArrayList<>(java.util.List.of(
            "relicbound", "bettercombat", "xaerominimap", "xaeroworldmap", "openpartiesandclaims"));
    public java.util.List<String> blockedModIds = new java.util.ArrayList<>(java.util.List.of(
            "freecam", "legacyfreecam", "freecammc", "cameratweaks",
            "xray", "x-ray", "advanced-xray", "meteor-client", "baritone",
            "wurst", "aristois", "impact", "liquidbounce", "rusherhack",
            "chestesp", "entityesp", "playeresp", "seedcracker", "seedcrackerx",
            "bleachhack", "killaura", "triggerbot", "autoclicker", "auto-clicker",
            "doabarrelroll"
    ));
    public java.util.List<String> allowedModIds = java.util.List.of();
    /**
     * Optional mods that may be installed on top of the official pack. Their
     * JARs are allowed to have an unpinned SHA-256 hash, but only when the
     * client reports one of these ids as the JAR owner and every other owner
     * is a benign nested library (e.g. a Fabric API module or MixinExtras).
     * Core pack mods, Relicbound itself and blacklisted ids can never be waived.
     */
    public java.util.List<String> allowedOptionalModIds = new java.util.ArrayList<>();
    public java.util.List<String> allowedJarHashes = java.util.List.of();
    /** Sends the client-side Xaero Fair-Play notice on the dedicated server. */
    public boolean enforceXaeroFairPlay = true;
    public boolean builderPreviewParticles = true;

    // GrimAC soft compatibility. Relic movement abilities grant a short
    // server-side exemption so predictive movement does not flag the burst.
    // GrimExemption additionally caps the actual GrimAC disableGrim window at
    // 1200 ms; the vanilla move exemption keeps the full requested duration.
    public boolean enableGrimExemptions = true;
    public int grimExemptionMillis = 1000;

    /**
     * Optional outgoing Discord event webhook. Strictly inactive unless BOTH
     * {@link #discordEventWebhookEnabled} is {@code true} AND
     * {@link #discordEventWebhookUrl} is a non-blank {@code https://} URL.
     * Defaults keep all network traffic off.
     */
    public boolean discordEventWebhookEnabled = false;
    public String discordEventWebhookUrl = "";

    // World event distances
    public int minEventRadius = 200;
    public int maxEventRadius = 550;

    // Structure Hunt: a high-stakes exploration event that only targets
    // content present in the current world registry. Missing mods are skipped.
    public boolean enableStructureHunt = true;
    public int structureHuntDurationMinutes = 20;
    public java.util.List<String> structureHuntStructureIds = java.util.List.of(
            "mes:enderkeep_courtyard",
            "mes:phantom_citadel",
            "mes:mythic_garden",
            "mes:manuscript_shrine",
            "mes:astral_hideaway",
            "mes:enderwatch_tower",
            "nova_structures:lone_citadel",
            "nova_structures:end_castle",
            "nova_structures:catacomb",
            "nova_structures:creeping_crypt",
            "nova_structures:illager_hideout",
            "nova_structures:nether_keep",
            "repurposed_structures:city_nether",
            "repurposed_structures:mansion_jungle",
            "repurposed_structures:pyramid_end",
            "repurposed_structures:mineshaft_end"
    );
    public java.util.List<String> structureHuntBiomeIds = java.util.List.of(
            "betterend:shadow_forest",
            "betterend:lantern_woods",
            "betterend:umbrella_jungle",
            "betterend:glowing_grasslands",
            "betterend:dragon_graveyards",
            "betternether:nether_jungle",
            "betternether:upside_down_forest",
            "betternether:soul_plain",
            "biomesoplenty:ominous_woods",
            "biomesoplenty:mystic_grove",
            "biomesoplenty:end_wilds"
    );

    // King of the Hill (shared hill meter with empty-ring grace + slow decay)
    public int kothCaptureSeconds = 90;
    public int kothRadius = 4;
    /** Seconds an empty ring leaves the shared capture meter unchanged before decay. */
    public int kothDecayGraceSeconds = 5;
    /** Empty-ring decay speed as a percentage of capture speed (50 => 0.5 capture-sec/s). */
    public int kothDecayRatePercent = 50;

    // Bounty Hunt
    public int bountyDurationMinutes = 10;
    public int bountyPingIntervalSeconds = 90;
    /** How long a player stays PvP-tagged after damaging/being damaged by a player. */
    public int combatTagSeconds = 10;

    // Tournament settings
    public int tournamentSignupSeconds = 120;
    public int buildChallengeMinutes = 12;
    public int buildVotingSeconds = 60;
    /** Parkour race time limit in minutes (clamped to 3..30). */
    public int parkourDurationMinutes = 10;

    // Duel / 1v1 settings
    public boolean duelsEnabled = true;
    public int duelCountdownSeconds = 5;
    public int duelDefaultRating = 1400;
    public int duelKFactor = 32;
    public int duelMaxEloDifference = 400;
    public boolean duelItemBettingEnabled = true;
    public boolean duelOwnInventoryEnabled = true;

    // PvP arena placement. Structure arenas are themed .nbt maps bundled with
    // the mod; set useStructureArenas=false to fall back to the procedural
    // octagonal colosseum.
    public boolean useStructureArenas = true;
    public java.util.List<String> arenaStructures = java.util.List.of(
            "relicbound:pvp_arena/fire",
            "relicbound:pvp_arena/ice",
            "relicbound:pvp_arena/plains",
            "relicbound:pvp_arena/water"
    );
    public int arenaX = 1600;
    public int arenaZ = -1600;
    public int arenaY = 230;

    // Parkour maps are bundled as .nbt structures plus a courses.json manifest
    // (data/relicbound/parkour/courses.json). Leave parkourCourses empty to
    // auto-rotate across every course in the manifest, or list ids to limit the
    // rotation. Set useStructureParkour=false for the procedural Sky Gauntlet
    // fallback. The legacy parkourStructure/parkourSpawn/parkourCheckpoints/
    // parkourFinish fields are still honoured for hand-built custom maps.
    public boolean useStructureParkour = true;
    public java.util.List<String> parkourCourses = java.util.List.of();
    public String parkourStructure = "";
    public int parkourX = -1600;
    public int parkourZ = -1600;
    public int parkourY = 230;
    public String parkourSpawn = "";
    public java.util.List<String> parkourCheckpoints = java.util.List.of();
    public String parkourFinish = "";

    // Server-side performance fast paths. Each flag defaults to true so an
    // operator can opt out of any individual path if a modded recipe, goal or
    // entity needs the vanilla code path.
    public boolean enableRecipeLookupCache = true;
    public boolean enableVanillaMoveExemption = true;
    public boolean optimizeArmorStands = true;
    public boolean optimizeBrainSensors = true;
    public boolean optimizeGroundedArrows = true;
    public boolean optimizeGoalSelector = true;

    // Additional perf fast paths for entity tracking, block effects, networking,
    // pathfinding, brain behaviors, idle tick allocations and third-party ticks.
    // Zero-gameplay-compromise defaults: the 11 parity-safe flags above and
    // below stay true, while pathfinding backoff and third-party tick throttles
    // are opt-in only (false) so obstructed paths and basket/beacon/ocelot
    // interactions never incur artificial delays.
    public boolean optimizeEntityTracking = true;
    public boolean optimizeEntityBlockEffects = true;
    public boolean coalesceNetworkFlushes = true;
    public boolean optimizePathfindingBackoff = false;
    public boolean optimizeBrainBehaviors = true;
    public boolean optimizeIdleEntityTick = true;
    public boolean optimizeThirdPartyTickHogs = false;

    // Build Challenge plot (one cropped Build Battle plot per competitor).
    // Defaults to pasting the bundled single_plot structure at each slot; set
    // useStructureBuildPlots=false to fall back to open, lighted procedural
    // glass plots so competitors can see (and fly around) each other's builds
    // while voting instead of being sealed inside single_plot.
    public boolean useStructureBuildPlots = true;
    public String buildPlotStructure = "relicbound:build_plot/single_plot";
    public int buildPlotSpacing = 28;
    public int buildPlotSlots = 20;

    public static RelicboundConfig load() {
        if (Files.exists(CONFIG_PATH)) {
            try {
                RelicboundConfig loaded = GSON.fromJson(Files.readString(CONFIG_PATH), RelicboundConfig.class);
                if (loaded != null) {
                    loaded.sanitize();
                    loaded.save();
                    return loaded;
                }
            } catch (Exception e) {
                RelicboundMod.LOGGER.error("Failed to read relicbound.json, using defaults", e);
                backupCorruptConfig();
            }
        }
        RelicboundConfig cfg = new RelicboundConfig();
        cfg.save();
        return cfg;
    }

    /** Repairs null / out-of-range values from hand-edited or older configs. */
    private void sanitize() {
        RelicboundConfig def = new RelicboundConfig();
        if (blockedModIds == null) {
            blockedModIds = new java.util.ArrayList<>(def.blockedModIds);
        }
        if (requiredCoreModIds == null) {
            requiredCoreModIds = new java.util.ArrayList<>(def.requiredCoreModIds);
        }
        if (allowedModIds == null) {
            allowedModIds = new java.util.ArrayList<>();
        }
        if (allowedOptionalModIds == null) {
            // Older configs predate optional mods; keep them as an empty list
            // instead of leaving a null that would NPE the handshake checks.
            allowedOptionalModIds = new java.util.ArrayList<>();
        }
        if (allowedJarHashes == null) {
            allowedJarHashes = new java.util.ArrayList<>();
        }
        if (bossEntityIds == null) {
            bossEntityIds = new java.util.ArrayList<>(def.bossEntityIds);
        }
        if (mythicBossEntityIds == null) {
            mythicBossEntityIds = new java.util.ArrayList<>(def.mythicBossEntityIds);
        }
        if (parkourCheckpoints == null) {
            parkourCheckpoints = new java.util.ArrayList<>();
        }
        if (parkourCourses == null) {
            parkourCourses = new java.util.ArrayList<>();
        }
        if (arenaStructures == null) {
            arenaStructures = new java.util.ArrayList<>(def.arenaStructures);
        }
        if (discordEventWebhookUrl == null) {
            discordEventWebhookUrl = "";
        } else {
            discordEventWebhookUrl = discordEventWebhookUrl.trim();
        }
        // The old bundled "castle" map was broken and has been deleted; migrate
        // upgraded configs to the courses.json manifest instead of logging a
        // missing-structure warning on every boot.
        boolean legacyCastle = parkourStructure != null
                && "relicbound:parkour/castle".equals(parkourStructure.trim());
        if (parkourStructure == null || legacyCastle) {
            parkourStructure = "";
            if (legacyCastle) {
                // Stale castle-relative markers would otherwise be applied to
                // /relics parkour jump_orion (or any custom legacy map).
                if (parkourSpawn == null || parkourSpawn.isBlank()
                        || "59,15,42".equals(parkourSpawn.trim())) {
                    parkourSpawn = "";
                }
                if (parkourFinish == null || parkourFinish.isBlank()
                        || "147,24,67".equals(parkourFinish.trim())) {
                    parkourFinish = "";
                }
                if (parkourCheckpoints == null || parkourCheckpoints.isEmpty()
                        || isLegacyCastleCheckpoints(parkourCheckpoints)) {
                    parkourCheckpoints = new java.util.ArrayList<>();
                }
            }
        }
        if (buildPlotStructure == null || buildPlotStructure.isBlank()) {
            buildPlotStructure = def.buildPlotStructure;
        }
        buildPlotSpacing = Math.max(16, Math.min(128, buildPlotSpacing));
        buildPlotSlots = Math.max(1, Math.min(64, buildPlotSlots));
        tournamentSignupSeconds = Math.max(10, Math.min(600, tournamentSignupSeconds));
        buildChallengeMinutes = Math.max(1, Math.min(60, buildChallengeMinutes));
        buildVotingSeconds = Math.max(10, Math.min(600, buildVotingSeconds));
        parkourDurationMinutes = Math.max(3, Math.min(30, parkourDurationMinutes));
        duelCountdownSeconds = Math.max(1, Math.min(30, duelCountdownSeconds));
        duelDefaultRating = Math.max(100, Math.min(4000, duelDefaultRating));
        duelKFactor = Math.max(1, Math.min(200, duelKFactor));
        duelMaxEloDifference = Math.max(0, Math.min(2000, duelMaxEloDifference));
        kothCaptureSeconds = Math.max(10, Math.min(600, kothCaptureSeconds));
        kothDecayGraceSeconds = Math.max(0, Math.min(60, kothDecayGraceSeconds));
        kothDecayRatePercent = Math.max(10, Math.min(100, kothDecayRatePercent));
        bountyDurationMinutes = Math.max(1, Math.min(60, bountyDurationMinutes));
        bountyPingIntervalSeconds = Math.max(10, Math.min(600, bountyPingIntervalSeconds));
        arenaY = Math.max(0, Math.min(300, arenaY));
        parkourY = Math.max(0, Math.min(300, parkourY));
        if (structureHuntStructureIds == null) {
            structureHuntStructureIds = new java.util.ArrayList<>(def.structureHuntStructureIds);
        }
        if (structureHuntBiomeIds == null) {
            structureHuntBiomeIds = new java.util.ArrayList<>(def.structureHuntBiomeIds);
        }
        // A strict whitelist with no entries would otherwise silently allow
        // every client, which is the opposite of what the operator intended.
        if (strictWhitelistMode && allowedModIds.isEmpty() && allowedJarHashes.isEmpty()) {
            RelicboundMod.LOGGER.warn(
                    "strictWhitelistMode is enabled but allowedModIds/allowedJarHashes are both empty; "
                            + "disabling strict mode (blacklist checks still run)");
            strictWhitelistMode = false;
        }
        commonWeight = Math.max(0, commonWeight);
        highStakesWeight = Math.max(0, highStakesWeight);
        mythicWeight = Math.max(0, mythicWeight);
        if (commonWeight + highStakesWeight + mythicWeight <= 0) {
            commonWeight = 60;
            highStakesWeight = 28;
            mythicWeight = 12;
        }
        minEventIntervalMinutes = Math.max(1, minEventIntervalMinutes);
        maxEventIntervalMinutes = Math.max(minEventIntervalMinutes, maxEventIntervalMinutes);
        minPlayersForAutoEvent = Math.max(1, minPlayersForAutoEvent);
        minEventRadius = Math.max(16, Math.min(10000, minEventRadius));
        maxEventRadius = Math.max(minEventRadius, Math.min(10000, maxEventRadius));
        relicGracePeriodHours = Math.max(0, relicGracePeriodHours);
        relicInactivityReclaimDays = Math.max(1, relicInactivityReclaimDays);
        relicShardCraftCost = Math.max(1, relicShardCraftCost);
        highStakesRelicDropChance = clamp01(highStakesRelicDropChance);
        if (!Double.isFinite(zephyrMaceBonusMultiplier)) {
            zephyrMaceBonusMultiplier = def.zephyrMaceBonusMultiplier;
        }
        zephyrMaceBonusMultiplier = Math.max(0.1, Math.min(1.0, zephyrMaceBonusMultiplier));
        bossTotemShardCost = Math.max(1, bossTotemShardCost);
        bossTotemCooldownMinutes = Math.max(0, bossTotemCooldownMinutes);
        // Restore the original boss HP values for worlds that picked up the
        // temporary 160/50 and 280/80 rebalance defaults.
        if (bossBaseHp == 160.0 && bossHpPerNearbyPlayer == 50.0
                && mythicBossBaseHp == 280.0 && mythicBossHpPerNearbyPlayer == 80.0) {
            bossBaseHp = def.bossBaseHp;
            bossHpPerNearbyPlayer = def.bossHpPerNearbyPlayer;
            mythicBossBaseHp = def.mythicBossBaseHp;
            mythicBossHpPerNearbyPlayer = def.mythicBossHpPerNearbyPlayer;
        }
        bossBaseHp = Math.max(1.0, bossBaseHp);
        bossHpPerNearbyPlayer = Math.max(0.0, bossHpPerNearbyPlayer);
        mythicBossBaseHp = Math.max(1.0, mythicBossBaseHp);
        mythicBossHpPerNearbyPlayer = Math.max(0.0, mythicBossHpPerNearbyPlayer);
        bossMaxNearbyScalingPlayers = Math.max(1, Math.min(32, bossMaxNearbyScalingPlayers));
        if (!Double.isFinite(bossMaxHitDamage)) bossMaxHitDamage = def.bossMaxHitDamage;
        bossMaxHitDamage = Math.max(0.0, Math.min(10000.0, bossMaxHitDamage));
        bloodMoonMonsterStrengthAmplifier = Math.max(-1, Math.min(4, bloodMoonMonsterStrengthAmplifier));
        mythicBloodMoonMonsterStrengthAmplifier = Math.max(-1, Math.min(4, mythicBloodMoonMonsterStrengthAmplifier));
        bloodMoonMonsterSpeedAmplifier = Math.max(-1, Math.min(4, bloodMoonMonsterSpeedAmplifier));
        mythicBloodMoonMonsterSpeedAmplifier = Math.max(-1, Math.min(4, mythicBloodMoonMonsterSpeedAmplifier));
        builderMaxBlocks = Math.max(1, Math.min(4096, builderMaxBlocks));
        builderMaxFillBlocks = Math.max(1, Math.min(16384, builderMaxFillBlocks));
        builderReach = Math.max(1.0, Math.min(32.0, builderReach));
        structureHuntDurationMinutes = Math.max(5, Math.min(60, structureHuntDurationMinutes));
        kothRadius = Math.max(2, Math.min(8, kothRadius));
        combatTagSeconds = Math.max(1, Math.min(60, combatTagSeconds));
        grimExemptionMillis = Math.max(100, Math.min(5000, grimExemptionMillis));
        normalBossEyeDropChance = clamp01(normalBossEyeDropChance);
        mythicBossEyeDropChance = clamp01(mythicBossEyeDropChance);
    }

    /** True when every entry is one of the old broken castle checkpoints. */
    private static boolean isLegacyCastleCheckpoints(java.util.List<String> entries) {
        java.util.Set<String> legacy = java.util.Set.of(
                "59,15,42", "86,24,39", "103,24,53", "121,24,64", "139,22,64");
        java.util.Set<String> actual = new java.util.HashSet<>();
        for (String entry : entries) {
            if (entry != null && !entry.isBlank()) actual.add(entry.trim());
        }
        return !actual.isEmpty() && legacy.containsAll(actual);
    }

    private static double clamp01(double value) {
        return Math.max(0.0, Math.min(1.0, value));
    }

    /** Keep the broken JSON around so server admins can recover their edits. */
    private static void backupCorruptConfig() {
        try {
            if (!Files.exists(CONFIG_PATH)) return;
            Path backup = CONFIG_PATH.resolveSibling(CONFIG_PATH.getFileName() + ".bak");
            Files.copy(CONFIG_PATH, backup, StandardCopyOption.REPLACE_EXISTING);
            RelicboundMod.LOGGER.warn("Backed up unreadable relicbound.json to {}", backup);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("Failed to back up unreadable relicbound.json", e);
        }
    }

    public void save() {
        try {
            Files.createDirectories(CONFIG_PATH.getParent());
            Path temp = CONFIG_PATH.resolveSibling(CONFIG_PATH.getFileName() + ".tmp");
            Files.writeString(temp, GSON.toJson(this));
            try {
                Files.move(temp, CONFIG_PATH,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, CONFIG_PATH, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            RelicboundMod.LOGGER.error("Failed to save relicbound.json", e);
        }
    }
}
