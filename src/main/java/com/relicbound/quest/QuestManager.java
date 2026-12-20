package com.relicbound.quest;
import com.relicbound.RelicboundMod;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.ContentTargets;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.QuestProgress;
import com.relicbound.util.SessionLock;
import com.relicbound.relic.RelicTestRangeManager;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicType;
import com.relicbound.net.QuestSyncPayload;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelResource;

import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Consumer;

public class QuestManager {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    /** Traveler's Backpack items, tagged by the mod so every backpack tier counts. */
    private static final TagKey<Item> TRAVELERS_BACKPACK_TAG =
            TagKey.create(Registries.ITEM, Identifier.fromNamespaceAndPath("travelersbackpack", "custom_travelers_backpack"));

    /** Anti-farm: blocks a player placed recently cannot award mining progress. */
    private static final long PLACED_BLOCK_TTL_MS = 5L * 60L * 1000L;
    private static final int PLACED_BLOCK_CAP = 4096;
    private static final long OPEN_ACTION_COOLDOWN_MS = 1000L;
    private static final long ACTION_COOLDOWN_MS = 500L;
    private static final int DAILY_RESET_HOUR = 4;
    private static final int MAX_SCAN_DEPTH = 16;
    private static final int MAX_SCAN_STACKS = 512;
    /** Quest save schema version; used only to migrate legacy Scepter saves. */
    private static final int QUEST_SCHEMA = 2;

    /** Relic Shard price to reveal one locked End Remastered Eye hint. */
    public static final int EYE_HINT_SHARD_COST = 1;

    public record QuestDef(String id, int chapter, String title, String desc, String rewardText,
                           int target, boolean infoOnly, String iconId) {
        public QuestDef(String id, int chapter, String title, String desc, String rewardText, int target) {
            this(id, chapter, title, desc, rewardText, target, false);
        }

        public QuestDef(String id, int chapter, String title, String desc, String rewardText,
                        int target, boolean infoOnly) {
            this(id, chapter, title, desc, rewardText, target, infoOnly, iconFor(id));
        }
    }

    /**
     * Fitting 3D icon for every catalogue entry. The client resolves this
     * registry id through {@code BuiltInRegistries.ITEM} and falls back to a
     * book when an optional mod item (BetterNether/BetterEnd/End Remastered)
     * is not installed, so the Codex always renders something.
     */
    static String iconFor(String id) {
        if (id == null) return QuestSyncPayload.QuestEntry.DEFAULT_ICON;
        if (id.equals("eye_boss_drops")) return "minecraft:dragon_breath";
        if (id.startsWith("eye_")) {
            EyeInfo eye = findEye(id.substring("eye_".length()));
            return eye != null ? eye.itemId() : "minecraft:ender_eye";
        }
        return switch (id) {
            // Guide
            case "g_new" -> "minecraft:written_book";
            case "g_controls" -> "minecraft:compass";
            case "g_relics" -> "relicbound:relic_shard";
            case "g_totem" -> "relicbound:boss_summon_totem";
            case "g_events" -> "minecraft:nether_star";
            // Chapter 1 — survival & mobility
            case "c1_backpack" -> "minecraft:bundle";
            case "c1_glider" -> "minecraft:elytra";
            case "c1_waystone" -> "minecraft:lodestone";
            case "c1_nether" -> "minecraft:flint_and_steel";
            case "c1_betternether" -> "minecraft:netherite_scrap";
            // Chapter 2 — combat & events
            case "c2_slay30" -> "minecraft:diamond_sword";
            case "c2_event" -> "minecraft:firework_rocket";
            case "c2_tourney" -> "minecraft:golden_helmet";
            case "c2_totem" -> "relicbound:boss_summon_totem";
            case "c2_ruins" -> "minecraft:mossy_cobblestone";
            // Chapter 3 — the 16 Eyes
            case "c3_eyes1", "c3_eyes4", "c3_eyes8", "c3_eyes12" -> "minecraft:ender_eye";
            case "c3_eyes16" -> "minecraft:end_portal_frame";
            // Chapter 4 — bosses & relics
            case "c4_relic" -> "relicbound:relic_shard";
            case "c4_boss" -> "minecraft:wither_skeleton_skull";
            case "c4_mythic" -> "relicbound:mythic_phantom_blade";
            case "c4_forger" -> "minecraft:anvil";
            // Chapter 5 — endgame
            case "c5_end" -> "minecraft:end_portal_frame";
            case "c5_dragon" -> "minecraft:dragon_head";
            case "c5_netherite" -> "minecraft:netherite_chestplate";
            case "c5_explorer" -> "minecraft:elytra";
            case "c5_betterend" -> "minecraft:chorus_flower";
            // Daily combat
            case "d_slay15" -> "minecraft:iron_sword";
            case "d_slay35" -> "minecraft:diamond_sword";
            case "d_undead10" -> "minecraft:bone";
            case "d_arthropod8" -> "minecraft:spider_eye";
            case "d_nethermobs5" -> "minecraft:blaze_rod";
            case "d_zombieskel10" -> "minecraft:arrow";
            // Daily mining
            case "d_copper24" -> "minecraft:copper_ore";
            case "d_ironore16" -> "minecraft:iron_ore";
            case "d_gem6" -> "minecraft:diamond";
            case "d_logs48" -> "minecraft:iron_axe";
            case "d_stone64" -> "minecraft:stone_pickaxe";
            case "d_crops24" -> "minecraft:wheat";
            // Daily survival
            case "d_iron16" -> "minecraft:iron_ingot";
            case "d_food8" -> "minecraft:cooked_beef";
            case "d_emerald16" -> "minecraft:emerald";
            case "d_xp20" -> "minecraft:experience_bottle";
            case "d_nethertoday" -> "minecraft:netherrack";
            case "d_eventtoday" -> "minecraft:firework_rocket";
            case "d_structure1" -> "minecraft:compass";
            case "d_biome1" -> "minecraft:grass_block";
            case "d_lootr3" -> "minecraft:chest";
            // Streak milestones
            case "d_streak3" -> "minecraft:clock";
            case "d_streak7" -> "minecraft:nether_star";
            default -> QuestSyncPayload.QuestEntry.DEFAULT_ICON;
        };
    }

    /** End Remastered eye catalogue with the location hint shown in the quest book. */
    public record EyeInfo(String itemId, String name, String hint) {}

    public static final List<EyeInfo> EYES = List.of(
            new EyeInfo("endrem:black_eye", "Black Eye", "Buried treasure chests — use Explorer's Compass"),
            new EyeInfo("endrem:cold_eye", "Cold Eye", "Igloo chests — use Explorer's Compass"),
            new EyeInfo("endrem:corrupted_eye", "Corrupted Eye", "Pillager Outpost chests — use Explorer's Compass"),
            new EyeInfo("endrem:lost_eye", "Lost Eye", "Mineshaft chests — use Explorer's Compass"),
            new EyeInfo("endrem:nether_eye", "Nether Eye", "Nether Fortress chests — use Explorer's Compass"),
            new EyeInfo("endrem:old_eye", "Old Eye", "Desert Pyramid chests — use Explorer's Compass"),
            new EyeInfo("endrem:rogue_eye", "Rogue Eye", "Jungle Pyramid chests — use Explorer's Compass"),
            new EyeInfo("endrem:cursed_eye", "Cursed Eye", "Bastion treasure chests — use Explorer's Compass"),
            new EyeInfo("endrem:evil_eye", "Evil Eye", "Master Cleric villager trade — use Explorer's Compass"),
            new EyeInfo("endrem:guardian_eye", "Guardian Eye", "Elder Guardian drop — use Explorer's Compass"),
            new EyeInfo("endrem:magical_eye", "Magical Eye", "Evoker drop — use Explorer's Compass"),
            new EyeInfo("endrem:wither_eye", "Wither Eye", "Wither boss drop — use Explorer's Compass"),
            new EyeInfo("endrem:witch_eye", "Witch Eye", "Craft from a Witch Pupil — use Explorer's Compass"),
            new EyeInfo("endrem:undead_eye", "Undead Eye", "Craft from an Undead Soul (Skeleton Horse) — use Explorer's Compass"),
            new EyeInfo("endrem:exotic_eye", "Exotic Eye", "Craft from aquatic items — use Explorer's Compass"),
            new EyeInfo("endrem:cryptic_eye", "Cryptic Eye", "Rare chance while enchanting — use Explorer's Compass")
    );

    /** Short id used in quest/unlock actions, e.g. "black_eye". */
    public static String shortEyeId(EyeInfo eye) {
        return eye.itemId().substring("endrem:".length());
    }

    /** All 16 short eye ids, for command tab completion. */
    public static List<String> getEyeIds() {
        List<String> ids = new ArrayList<>(EYES.size());
        for (EyeInfo eye : EYES) ids.add(shortEyeId(eye));
        return ids;
    }

    /** Accepts both "black_eye" and "endrem:black_eye"; null when unknown. */
    public static EyeInfo findEye(String id) {
        if (id == null) return null;
        String norm = id.trim().toLowerCase(Locale.ROOT);
        for (EyeInfo eye : EYES) {
            if (shortEyeId(eye).equals(norm) || eye.itemId().equals(norm)) return eye;
        }
        return null;
    }

    public static class PlayerQuestData {
        public Map<String, Integer> progress = new HashMap<>();
        public Set<String> claimed = new HashSet<>();
        public String dailyDate = "";
        public Set<String> seenEyes = new HashSet<>();
        // Unique Lootr container positions opened today, so one chest cannot
        // farm the Lootr daily by being reopened.
        public Set<String> lootrOpened = new HashSet<>();
        // Short eye ids ("black_eye") whose location hint this player has unlocked.
        public Set<String> unlockedHints = new HashSet<>();
        public boolean scepterGranted = false;
        public boolean scepterLostOnDeath = false;
        // Daily streak tracking. lastStreak3Day/lastStreak7Day hold the streak
        // length at which each milestone was last claimed, so a broken streak
        // can earn them again.
        public int dailyStreak = 0;
        public String lastDailyClaimDate = "";
        public int lastStreak3Day = 0;
        public int lastStreak7Day = 0;
        public int schema = 0;
    }

    // ------------------------------------------------------------------
    // Quest catalogue
    // ------------------------------------------------------------------

    /** Chapter 0 guide cards: informational only, never claimable. */
    private static final List<QuestDef> GUIDE = List.of(
            new QuestDef("g_new", 0, "Day 1: Getting Started",
                    "1) /register & /login  |  2) Open J Quest Book and claim rewards  |  "
                            + "3) Mine & fight for Relic Shards  |  4) Craft Relics with /relics  |  "
                            + "5) Join hourly events or Boss Raids",
                    "", 0, true),
            new QuestDef("g_controls", 0, "Controls & Server Commands",
                    "Loadout cap: 1 Combat + 1 Utility Relic  |  R = Relic ability / Architect build menu  |  "
                            + "Shift+R = Updraft  |  J = Quest Book  |  M = Map  |  Home = Party  |  "
                            + "V = Voice  |  /relics = Relic commands  |  /register & /login = Account",
                    "", 0, true),
            new QuestDef("g_relics", 0, "Personal vs 1-of-1 Mythic Relics",
                    "Base relics are personal (everyone can earn them). Mythic relics are 1-of-1 server uniques.",
                    "", 0, true),
            new QuestDef("g_totem", 0, "Boss Summon Totem & Boss Assists",
                    "Craft a totem with /relics craft totem, then right-click in the Overworld. Damage leaders & assists earn extra rewards.",
                    "", 0, true),
            new QuestDef("g_events", 0, "Tournaments, KOTH, Bounty & Meteor",
                    "Hourly events include KOTH, Bounty Hunt, Meteor Shower, Structure Hunt, Boss Raids and opt-in PvP / Build / Parkour tournaments.",
                    "", 0, true)
    );

    private static final List<QuestDef> BASE_QUESTS = List.of(
            // Chapter 1: Survival, Mobility & BetterNether
            new QuestDef("c1_backpack", 1, "Pack Up", "Craft or hold a Traveler's Backpack", "Traveler's Backpack + 1 Relic Shard", 1),
            new QuestDef("c1_glider", 1, "Take Flight", "Craft or hold a Hang Glider", "4 Diamonds + 1 Relic Shard", 1),
            new QuestDef("c1_waystone", 1, "Fast Travel", "Craft or carry a Waystone", "150 XP + 1 Relic Shard", 1),
            new QuestDef("c1_nether", 1, "Into the Flames", "Enter the Nether dimension", "2 Golden Apples + 1 Relic Shard", 1),
            new QuestDef("c1_betternether", 1, "Nether Pioneer",
                    "Carry Cincinnasite, a Nether Ruby, or Netherite Scrap", "4 Diamonds + 1 Relic Shard + Architect's Scepter", 1),

            // Chapter 2: Combat & Relicbound
            new QuestDef("c2_slay30", 2, "Monster Hunter", "Slay 30 hostile mobs", "6 Diamonds + 2 Relic Shards", 30),
            new QuestDef("c2_event", 2, "Relicbound Survivor", "Participate in a Relicbound Event or Boss Raid", "2 Golden Apples + 2 Relic Shards", 1),
            new QuestDef("c2_tourney", 2, "Competitor", "Finish any Opt-In Tournament (win or lose)", "8 Diamonds + 2 Relic Shards", 1),
            new QuestDef("c2_totem", 2, "Boss Summoner", "Craft or hold a Boss Summon Totem", "6 Diamonds + 2 Relic Shards", 1),
            new QuestDef("c2_ruins", 2, "Dungeon Delver",
                    "Enter a Dungeons & Taverns, Repurposed Structures, or Moog's End structure",
                    "4 Diamonds + 2 Relic Shards", 1),

            // Chapter 3: The 16 Eyes (End Remastered) milestones
            new QuestDef("c3_eyes1", 3, "First Eye", "Collect 1 unique End Remastered Eye", "4 Diamonds + 1 Relic Shard", 1),
            new QuestDef("c3_eyes4", 3, "Eye Collector", "Collect 4 unique End Remastered Eyes", "2 Netherite Scrap + 2 Relic Shards", 4),
            new QuestDef("c3_eyes8", 3, "Seeker of the End", "Collect 8 unique End Remastered Eyes", "1 Totem of Undying + 3 Relic Shards", 8),
            new QuestDef("c3_eyes12", 3, "Portal Master", "Collect 12 unique End Remastered Eyes", "1 Relic Token (choose any Relic!)", 12),
            new QuestDef("c3_eyes16", 3, "All-Seeing", "Collect all 16 unique End Remastered Eyes", "1 Relic Token + 4 Relic Shards", 16),

            // Chapter 4: Boss Hunter & Relics
            new QuestDef("c4_relic", 4, "Relic Wielder", "Obtain any Relicbound Relic", "2 Golden Apples + 2 Relic Shards", 1),
            new QuestDef("c4_boss", 4, "Boss Slayer", "Slay or assist in a Boss Raid Zone", "8 Diamonds + 3 Relic Shards", 1),
            new QuestDef("c4_mythic", 4, "Mythic Conqueror", "Slay a Mythic Boss", "1 Enchanted Gapple + 1 Relic Token", 1),
            new QuestDef("c4_forger", 4, "Relic Forger", "Craft or hold 2+ Relics, or any Mythic Relic", "6 Diamonds + 3 Relic Shards + 1 Relic Token", 2),

            // Chapter 5: Endgame
            new QuestDef("c5_end", 5, "Beyond the Void", "Enter The End dimension", "2 Netherite Scrap + 2 Relic Shards", 1),
            new QuestDef("c5_dragon", 5, "Dragonslayer", "Slay the Ender Dragon", "1 Enchanted Gapple + 4 Relic Shards + 16 Diamonds", 1),
            new QuestDef("c5_netherite", 5, "Endgame Forged", "Wear any piece of Netherite or BetterEnd armor", "1 Totem of Undying + 3 Relic Shards", 1),
            new QuestDef("c5_explorer", 5, "End Explorer",
                    "Carry BetterEnd gear, an Elytra, or a Shulker Shell", "8 Diamonds + 2 Relic Shards", 1),
            new QuestDef("c5_betterend", 5, "End Wanderer",
                    "Enter a Better End biome", "2 Netherite Scrap + 2 Relic Shards", 1)
    );

    // 21-quest rotating daily pool, split into 3 categories (6/6/9).
    private static final List<QuestDef> DAILY_COMBAT = List.of(
            new QuestDef("d_slay15", 6, "Daily: Bounty Hunt", "Slay 15 hostile mobs today", "3 Diamonds + 1 Relic Shard + XP", 15),
            new QuestDef("d_slay35", 6, "Daily: Rampage", "Slay 35 hostile mobs today", "4 Diamonds + 2 Relic Shards + XP", 35),
            new QuestDef("d_undead10", 6, "Daily: Grave Wardens", "Slay 10 Undead mobs", "3 Diamonds + 1 Relic Shard + XP", 10),
            new QuestDef("d_arthropod8", 6, "Daily: Web Cutter", "Slay 8 Spiders or Creepers", "3 Diamonds + 1 Relic Shard", 8),
            new QuestDef("d_nethermobs5", 6, "Daily: Hell Patrol", "Slay 5 Nether mobs", "4 Diamonds + 1 Relic Shard", 5),
            new QuestDef("d_zombieskel10", 6, "Daily: Bone Breaker", "Slay 10 Zombies or Skeletons", "3 Diamonds + 1 Relic Shard + XP", 10)
    );

    private static final List<QuestDef> DAILY_MINING = List.of(
            new QuestDef("d_copper24", 6, "Daily: Copper Bottom", "Mine 24 Coal or Copper ore", "3 Diamonds + 1 Relic Shard", 24),
            new QuestDef("d_ironore16", 6, "Daily: Ironclad", "Mine 16 Iron or Gold ore", "3 Diamonds + 1 Relic Shard + XP", 16),
            new QuestDef("d_gem6", 6, "Daily: Gem Hunt", "Mine 6 Diamond, Emerald, or Ancient Debris", "5 Diamonds + 2 Relic Shards", 6),
            new QuestDef("d_logs48", 6, "Daily: Lumberjack", "Chop 48 natural logs", "3 Diamonds + 1 Relic Shard", 48),
            new QuestDef("d_stone64", 6, "Daily: Stonebreaker", "Mine 64 Stone or Deepslate", "2 Diamonds + 120 XP", 64),
            new QuestDef("d_crops24", 6, "Daily: Harvest Moon", "Harvest 24 crops or blocks", "3 Diamonds + 1 Relic Shard + XP", 24)
    );

    private static final List<QuestDef> DAILY_SURVIVAL = List.of(
            new QuestDef("d_iron16", 6, "Daily: Prospector", "Carry 16 Iron or Gold Ingots", "2 Diamonds + 120 XP", 16),
            new QuestDef("d_food8", 6, "Daily: Field Rations", "Carry 8 Cooked Beef, Pork, or Golden Carrots", "3 Diamonds + 1 Relic Shard + XP", 8),
            new QuestDef("d_emerald16", 6, "Daily: Emerald Empire", "Carry 16 Emeralds", "4 Diamonds + 2 Relic Shards", 16),
            new QuestDef("d_xp20", 6, "Daily: Seasoned", "Reach XP level 20 or higher", "4 Diamonds + 1 Relic Shard", 20),
            new QuestDef("d_nethertoday", 6, "Daily: Nether Trip", "Visit The Nether today", "3 Diamonds + 1 Relic Shard", 1),
            new QuestDef("d_eventtoday", 6, "Daily: Relicbound Tourist", "Participate in a Relicbound Event or Boss Raid today", "4 Diamonds + 2 Relic Shards", 1),
            new QuestDef("d_structure1", 6, "Daily: Ruin Delver",
                    "Enter a Dungeons & Taverns, Repurposed Structures, or Moog's End structure today",
                    "4 Diamonds + 2 Relic Shards + XP", 1),
            new QuestDef("d_biome1", 6, "Daily: Off the Map",
                    "Visit a Better End, Better Nether, or Biomes O' Plenty biome today",
                    "3 Diamonds + 1 Relic Shard + XP", 1),
            new QuestDef("d_lootr3", 6, "Daily: Lootr Run",
                    "Open 3 unique Lootr containers today", "3 Diamonds + 1 Relic Shard + XP", 3)
    );

    private static final List<QuestDef> STREAK_QUESTS = List.of(
            new QuestDef("d_streak3", 6, "Daily Streak: 3 Days", "Claim a daily quest 3 days in a row", "4 Diamonds + 2 Relic Shards", 3),
            new QuestDef("d_streak7", 6, "Daily Streak: 7 Days", "Claim a daily quest 7 days in a row", "10 Diamonds + 5 Relic Shards + 1 Golden Apple", 7)
    );

    private static final Set<String> DAILY_IDS;
    private static final Set<String> LEGACY_DAILY_IDS = Set.of("d_slay40");

    /**
     * New pack-content quests only appear when at least one of these mods is
     * loaded. Existing quests are left untouched so old saves keep every tab
     * they had before.
     */
    private static final Map<String, List<String>> CONTENT_REQUIREMENTS = Map.of(
            "c2_ruins", List.of("mes", "mr_dungeons_andtaverns", "repurposed_structures"),
            "c3_eyes16", List.of("endrem"),
            "c5_betterend", List.of("betterend"),
            "d_structure1", List.of("mes", "mr_dungeons_andtaverns", "repurposed_structures"),
            "d_biome1", List.of("betterend", "betternether", "biomesoplenty"),
            "d_lootr3", List.of("lootr")
    );

    static {
        Set<String> ids = new HashSet<>();
        for (QuestDef q : DAILY_COMBAT) ids.add(q.id);
        for (QuestDef q : DAILY_MINING) ids.add(q.id);
        for (QuestDef q : DAILY_SURVIVAL) ids.add(q.id);
        ids.addAll(LEGACY_DAILY_IDS);
        DAILY_IDS = Collections.unmodifiableSet(ids);
    }

    private static final List<QuestDef> EYE_HINTS;

    static {
        List<QuestDef> hints = new ArrayList<>();
        for (EyeInfo eye : EYES) {
            hints.add(new QuestDef("eye_" + eye.itemId().substring("endrem:".length()),
                    3, eye.name(), eye.hint(), "", 1, true));
        }
        hints.add(new QuestDef("eye_boss_drops", 3, "Boss Eye Drops",
                "Normal Boss Raids: 5% chance  |  Mythic Boss Raids: 50% chance to drop an uncollected Eye",
                "", 0, true));
        EYE_HINTS = List.copyOf(hints);
    }

    private Map<String, PlayerQuestData> data = new HashMap<>();
    /** Set whenever persisted quest state changes; flushed on the next tick. */
    private boolean dirty = false;
    private LocalDate cachedDailyDay;
    private List<QuestDef> cachedDailies = List.of();
    /** Immutable catalogue snapshot for one server-local daily date. */
    private record QuestCatalog(LocalDate day, List<QuestDef> allQuests,
                                Map<String, QuestDef> byId) {
    }
    private volatile QuestCatalog questCatalog;

    /** dimension + block pos -> placement timestamp, bounded by TTL and size. */
    private final Map<String, Long> recentlyPlaced = new LinkedHashMap<>();
    private final Map<UUID, Long> lastOpenRequest = new HashMap<>();
    private final Map<UUID, Long> lastActionRequest = new HashMap<>();
    /** Last chunk-section probed for a modded structure, so we only scan on movement. */
    private final Map<UUID, String> lastContentProbe = new HashMap<>();

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    public void load(MinecraftServer server) {
        // Integrated-server reloads reuse this singleton; transient anti-farm
        // and content-probe state must not leak into the next world.
        recentlyPlaced.clear();
        lastOpenRequest.clear();
        lastActionRequest.clear();
        lastContentProbe.clear();
        cachedDailyDay = null;
        cachedDailies = List.of();
        invalidateQuestCache();
        // Never merge a failed/partial read into a previous world's data.
        data.clear();
        loadFromPath(questPath(server), msg -> RelicboundMod.LOGGER.warn(msg));
    }

    /**
     * Loads only the quest save file. Split from {@link #load(MinecraftServer)}
     * so unit tests can exercise reload semantics without a running server.
     * Prior in-memory state is always cleared first.
     */
    public void loadFromPath(Path file, Consumer<String> warningSink) {
        data.clear();
        data.putAll(readQuestData(file, warningSink));
    }

    /**
     * Reads {@code relicbound_quests.json}. Malformed JSON is backed up to
     * {@code relicbound_quests.json.corrupt.<timestamp>} before an empty map is
     * returned, so the next save cannot silently overwrite the only copy.
     */
    public static Map<String, PlayerQuestData> readQuestData(Path file, Consumer<String> warningSink) {
        Map<String, PlayerQuestData> out = new HashMap<>();
        if (file == null || !Files.exists(file)) return out;
        try {
            Type type = new TypeToken<Map<String, PlayerQuestData>>() {}.getType();
            Map<String, PlayerQuestData> loaded = GSON.fromJson(Files.readString(file), type);
            if (loaded != null) out.putAll(loaded);
            return out;
        } catch (Exception e) {
            Path backup = backupCorruptQuestFile(file);
            if (warningSink != null) {
                warningSink.accept("Failed to load relicbound_quests.json: " + e.getMessage()
                        + (backup != null ? " (corrupt copy: " + backup.getFileName() + ")" : ""));
            }
            return out;
        }
    }

    /** Copies an unreadable save aside so the next save cannot destroy it. */
    private static Path backupCorruptQuestFile(Path file) {
        if (file == null) return null;
        Path backup = file.resolveSibling(file.getFileName() + ".corrupt." + System.currentTimeMillis());
        try {
            Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING);
            return backup;
        } catch (Exception e) {
            // Loading must still succeed; the warning reports the failure.
            return null;
        }
    }

    /** Player entries currently held in memory. Visible for unit tests. */
    public int loadedPlayerCount() {
        return data.size();
    }

    /** True when the in-memory save contains this player UUID. Visible for tests. */
    public boolean hasLoadedPlayer(String uuid) {
        return uuid != null && data.containsKey(uuid);
    }

    public void save(MinecraftServer server) {
        JsonSaveQueue.schedule(questPath(server), GSON.toJson(data));
    }

    /** Immediate atomic save for lifecycle boundaries and explicit admin actions. */
    public void saveNow(MinecraftServer server) {
        JsonSaveQueue.writeNow(questPath(server), GSON.toJson(data));
    }

    private static Path questPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("relicbound_quests.json");
    }

    private PlayerQuestData of(ServerPlayer p) {
        PlayerQuestData d = data.computeIfAbsent(p.getUUID().toString(), k -> {
            PlayerQuestData created = new PlayerQuestData();
            created.schema = QUEST_SCHEMA;
            return created;
        });
        // Old or hand-edited saves can be missing collections entirely.
        if (d.progress == null) d.progress = new HashMap<>();
        if (d.claimed == null) d.claimed = new HashSet<>();
        if (d.seenEyes == null) d.seenEyes = new HashSet<>();
        if (d.unlockedHints == null) d.unlockedHints = new HashSet<>();
        if (d.lootrOpened == null) d.lootrOpened = new HashSet<>();
        if (d.dailyDate == null) d.dailyDate = "";
        if (d.lastDailyClaimDate == null) d.lastDailyClaimDate = "";

        boolean changed = expireLapsedStreak(d);

        String today = currentDailyDate().toString();
        if (!today.equals(d.dailyDate)) {
            d.dailyDate = today;
            for (String id : DAILY_IDS) {
                if (d.progress.remove(id) != null) changed = true;
                if (d.claimed.remove(id)) changed = true;
            }
            if (!d.lootrOpened.isEmpty()) {
                d.lootrOpened.clear();
                changed = true;
            }
            changed = true;
        }
        // Streak milestones always mirror the current streak.
        int streak3 = Math.min(3, Math.max(0, d.dailyStreak));
        int streak7 = Math.min(7, Math.max(0, d.dailyStreak));
        if (!Integer.valueOf(streak3).equals(d.progress.get("d_streak3"))) {
            d.progress.put("d_streak3", streak3);
            changed = true;
        }
        if (!Integer.valueOf(streak7).equals(d.progress.get("d_streak7"))) {
            d.progress.put("d_streak7", streak7);
            changed = true;
        }
        if (changed) dirty = true;
        return d;
    }

    /**
     * A streak lapse (no daily claim yesterday or later) resets the streak and
     * makes the milestone quests claimable again from zero progress.
     */
    private static boolean expireLapsedStreak(PlayerQuestData d) {
        if (d.lastDailyClaimDate == null || d.lastDailyClaimDate.isEmpty()) return false;
        LocalDate last;
        try {
            last = LocalDate.parse(d.lastDailyClaimDate);
        } catch (RuntimeException ignored) {
            return false;
        }
        if (!last.isBefore(currentDailyDate().minusDays(1))) return false;
        boolean changed = false;
        if (d.dailyStreak != 0) {
            d.dailyStreak = 0;
            changed = true;
        }
        if (d.lastStreak3Day != 0) {
            d.lastStreak3Day = 0;
            changed = true;
        }
        if (d.lastStreak7Day != 0) {
            d.lastStreak7Day = 0;
            changed = true;
        }
        if (d.claimed != null) {
            if (d.claimed.remove("d_streak3")) changed = true;
            if (d.claimed.remove("d_streak7")) changed = true;
        }
        if (d.progress != null) {
            if (!Integer.valueOf(0).equals(d.progress.put("d_streak3", 0))) changed = true;
            if (!Integer.valueOf(0).equals(d.progress.put("d_streak7", 0))) changed = true;
        }
        return changed;
    }

    // ------------------------------------------------------------------
    // Daily rotation
    // ------------------------------------------------------------------

    /**
     * Server-local calendar day for dailies/streaks. The reset boundary is
     * 04:00 AM rather than midnight so late-night play sessions stay on the
     * same day.
     */
    public static LocalDate currentDailyDate() {
        return LocalDateTime.now().minusHours(DAILY_RESET_HOUR).toLocalDate();
    }

    /** Human-readable countdown to the next 04:00 AM reset, e.g. "Resets in 5h 12m". */
    public static String dailyResetCountdown() {
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime nextReset = now.minusHours(DAILY_RESET_HOUR).toLocalDate()
                .plusDays(1).atTime(DAILY_RESET_HOUR, 0);
        long totalMinutes = Math.max(0L, Duration.between(now, nextReset).toMinutes());
        return "Resets in " + (totalMinutes / 60) + "h " + (totalMinutes % 60) + "m";
    }

    private List<QuestDef> dailyDefs() {
        LocalDate today = currentDailyDate();
        if (today.equals(cachedDailyDay) && !cachedDailies.isEmpty()) return cachedDailies;
        long seed = today.toEpochDay();
        List<QuestDef> combat = availableDaily(DAILY_COMBAT);
        List<QuestDef> mining = availableDaily(DAILY_MINING);
        List<QuestDef> survival = availableDaily(DAILY_SURVIVAL);
        List<QuestDef> picked = new ArrayList<>(3);
        picked.add(combat.get((int) Math.floorMod(seed, combat.size())));
        picked.add(mining.get((int) Math.floorMod(seed + 2, mining.size())));
        picked.add(survival.get((int) Math.floorMod(seed + 4, survival.size())));
        cachedDailyDay = today;
        cachedDailies = List.copyOf(picked);
        return cachedDailies;
    }

    /** Filters a daily category down to objectives whose content is installed. */
    private static List<QuestDef> availableDaily(List<QuestDef> category) {
        List<QuestDef> available = new ArrayList<>(category.size());
        for (QuestDef quest : category) {
            if (isQuestAvailable(quest.id)) available.add(quest);
        }
        return available.isEmpty() ? category : available;
    }

    private void invalidateQuestCache() {
        questCatalog = null;
    }

    private QuestCatalog questCatalog() {
        LocalDate today = currentDailyDate();
        QuestCatalog cached = questCatalog;
        if (cached != null && today.equals(cached.day())) return cached;
        synchronized (this) {
            today = currentDailyDate();
            cached = questCatalog;
            if (cached != null && today.equals(cached.day())) return cached;
            List<QuestDef> out = new ArrayList<>(GUIDE);
            out.addAll(BASE_QUESTS.subList(0, 5));       // Ch 1
            out.addAll(BASE_QUESTS.subList(5, 10));      // Ch 2
            out.addAll(BASE_QUESTS.subList(10, 15));     // Ch 3 milestones
            out.addAll(EYE_HINTS);                        // Ch 3 hints
            out.addAll(BASE_QUESTS.subList(15, 19));     // Ch 4
            out.addAll(BASE_QUESTS.subList(19, 24));     // Ch 5
            out.addAll(dailyDefs());                      // Today's 3 dailies
            out.addAll(STREAK_QUESTS);                    // Streak milestones
            // Hide new pack-content objectives when their mod is absent; never
            // hard-depend on an external mod for the quest book to render.
            out.removeIf(q -> !isQuestAvailable(q.id));
            List<QuestDef> snapshot = List.copyOf(out);
            Map<String, QuestDef> byId = new HashMap<>(snapshot.size() * 2);
            for (QuestDef quest : snapshot) byId.put(quest.id, quest);
            QuestCatalog next = new QuestCatalog(today, snapshot,
                    Collections.unmodifiableMap(byId));
            questCatalog = next;
            return next;
        }
    }

    private List<QuestDef> allQuests() {
        return questCatalog().allQuests();
    }

    /** True unless a new pack-content quest is missing its soft dependency. */
    static boolean isQuestAvailable(String id) {
        List<String> required = CONTENT_REQUIREMENTS.get(id);
        if (required == null || required.isEmpty()) return true;
        try {
            for (String modId : required) {
                if (FabricLoader.getInstance().isModLoaded(modId)) return true;
            }
            return false;
        } catch (Throwable ignored) {
            // Unit tests / non-Fabric tooling have no initialized loader.
            return true;
        }
    }

    // ------------------------------------------------------------------
    // Progress
    // ------------------------------------------------------------------

    private void addProgress(ServerPlayer p, String questId, int delta) {
        QuestDef def = find(questId);
        if (def == null || def.infoOnly()) return;
        PlayerQuestData d = of(p);
        if (d.claimed.contains(questId)) return;
        int prev = d.progress.getOrDefault(questId, 0);
        int next = QuestProgress.advance(prev, delta, def.target());
        if (next != prev) {
            d.progress.put(questId, next);
            dirty = true;
            announceCompletion(p, def, prev, next);
        }
    }

    private void setProgress(ServerPlayer p, String questId, int value) {
        QuestDef def = find(questId);
        if (def == null || def.infoOnly()) return;
        PlayerQuestData d = of(p);
        if (d.claimed.contains(questId)) return;
        int prev = d.progress.getOrDefault(questId, 0);
        int next = QuestProgress.raise(prev, value, def.target());
        if (next != prev) {
            d.progress.put(questId, next);
            dirty = true;
            announceCompletion(p, def, prev, next);
        }
    }

    private void announceCompletion(ServerPlayer p, QuestDef def, int prev, int next) {
        if (QuestProgress.completed(prev, next, def.target())) {
            p.sendSystemMessage(Component.literal("[Quests] Completed: " + def.title + "! Press J to claim your reward.")
                    .withStyle(ChatFormatting.GREEN), false);
            p.level().playSound(null, p.blockPosition(), SoundEvents.PLAYER_LEVELUP, SoundSource.PLAYERS, 0.7f, 1.3f);
        }
    }

    // Called every 2 seconds (40 ticks) from server tick
    public void tickPlayers(MinecraftServer server) {
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            // Temporary/cloned/vaulted session inventories (test range, duels,
            // tournaments) must never progress quests or trigger Scepter
            // death-return handouts.
            if (ProgressionGuard.shouldSuppressProgression(p)
                    || SessionLock.isProtectedTemporaryInventory(p)) {
                continue;
            }
            PlayerQuestData d = of(p);
            if (Level.NETHER.equals(p.level().dimension())) {
                setProgress(p, "c1_nether", 1);
                setProgress(p, "d_nethertoday", 1);
            }
            if (Level.END.equals(p.level().dimension())) setProgress(p, "c5_end", 1);
            // Migration: the Scepter moved from Competitor to the final Chapter 1
            // milestone (Nether Pioneer). Pre-schema saves that already claimed
            // Competitor still receive it once; new saves do not (new claims earn
            // the Scepter from Chapter 1).
            boolean legacyScepterSave = d.schema < QUEST_SCHEMA;
            if (legacyScepterSave) {
                d.schema = QUEST_SCHEMA;
                dirty = true;
            }
            if (d.claimed.contains("c1_betternether")
                    || (legacyScepterSave && d.claimed.contains("c2_tourney"))) {
                grantScepter(p, d, server);
            }
            // Soulbound Scepter: return it once the player is alive again.
            if (d.scepterLostOnDeath && p.isAlive()) {
                d.scepterLostOnDeath = false;
                if (!hasScepter(p)) {
                    give(p, RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
                    p.sendSystemMessage(Component.literal("[Relics] Your Architect's Scepter returns from the void.")
                            .withStyle(ChatFormatting.AQUA));
                }
                save(server);
            }

            int ingots = 0;
            int food = 0;
            int emeralds = 0;
            boolean netherMaterial = false;
            boolean endExplorerGear = false;
            boolean hasMythicRelic = false;
            Set<RelicType> relicTypes = new HashSet<>();

            for (int i = 0; i < p.getInventory().getContainerSize(); i++) {
                ItemStack s = p.getInventory().getItem(i);
                if (s.isEmpty() || RelicTestRangeManager.isTestItem(s)) continue;
                Identifier id = BuiltInRegistries.ITEM.getKey(s.getItem());
                String ns = id.getNamespace();
                String path = id.getPath();

                if (s.is(TRAVELERS_BACKPACK_TAG)) setProgress(p, "c1_backpack", 1);
                if (ns.equals("hangglider") && (path.equals("hang_glider") || path.equals("reinforced_hang_glider"))) {
                    setProgress(p, "c1_glider", 1);
                }
                if (ns.equals("waystones") && path.contains("waystone")) setProgress(p, "c1_waystone", 1);
                if ((ns.equals("betternether") && (path.contains("cincinnasite") || path.contains("nether_ruby")))
                        || s.is(Items.NETHERITE_SCRAP)) {
                    netherMaterial = true;
                }
                if (ns.equals("endrem") && path.contains("eye")) {
                    if (d.seenEyes.add(id.toString())) dirty = true;
                }
                RelicType relic = RelicboundMod.RELICS.getRelicType(s);
                if (relic != null) {
                    relicTypes.add(relic);
                    if (RelicboundMod.RELICS.isMythicStack(s)) hasMythicRelic = true;
                }
                if (s.is(RelicboundItems.BOSS_SUMMON_TOTEM)) setProgress(p, "c2_totem", 1);
                if (s.is(Items.IRON_INGOT) || s.is(Items.GOLD_INGOT)) ingots += s.getCount();
                if (s.is(Items.COOKED_BEEF) || s.is(Items.COOKED_PORKCHOP)
                        || s.is(Items.GOLDEN_CARROT)) food += s.getCount();
                if (s.is(Items.EMERALD)) emeralds += s.getCount();
                if (s.is(Items.SHULKER_SHELL) || s.is(Items.ELYTRA)
                        || (ns.equals("betterend") && isBetterEndGear(path))) {
                    endExplorerGear = true;
                }
                // "Endgame Forged" requires worn armor, not just netherite scrap/ingots/tools.
                boolean armorSlot = i >= 36 && i <= 39;
                boolean armorName = path.contains("helmet") || path.contains("chestplate")
                        || path.contains("leggings") || path.contains("boots");
                boolean netheriteOrBetterEnd = (path.contains("netherite_") || ns.equals("betterend")) && armorName;
                if (armorSlot && netheriteOrBetterEnd) setProgress(p, "c5_netherite", 1);
            }

            // A worn Traveler's Backpack is an attachment rather than an
            // inventory stack; count it for "Pack Up" explicitly.
            ItemStack wornBackpack = BackpackSupport.wornBackpack(p);
            if (!RelicTestRangeManager.isTestItem(wornBackpack) && wornBackpack.is(TRAVELERS_BACKPACK_TAG)) {
                setProgress(p, "c1_backpack", 1);
            }

            if (netherMaterial) setProgress(p, "c1_betternether", 1);
            if (ingots > 0) setProgress(p, "d_iron16", ingots);
            if (food > 0) setProgress(p, "d_food8", food);
            if (emeralds > 0) setProgress(p, "d_emerald16", emeralds);
            if (p.experienceLevel > 0) setProgress(p, "d_xp20", p.experienceLevel);
            if (endExplorerGear) setProgress(p, "c5_explorer", 1);

            int forgerProgress = hasMythicRelic ? 2 : relicTypes.size();
            if (forgerProgress > 0) setProgress(p, "c4_forger", forgerProgress);
            if (!relicTypes.isEmpty()) setProgress(p, "c4_relic", 1);

            int eyeCount = d.seenEyes.size();
            if (eyeCount > 0) {
                setProgress(p, "c3_eyes1", eyeCount);
                setProgress(p, "c3_eyes4", eyeCount);
                setProgress(p, "c3_eyes8", eyeCount);
                setProgress(p, "c3_eyes12", eyeCount);
                setProgress(p, "c3_eyes16", eyeCount);
            }

            probeModdedContent(p);
        }
        // Debounced persistence: any progress/reset change marks the manager
        // dirty and is flushed from this 2-second heartbeat.
        if (dirty) {
            dirty = false;
            save(server);
        }
    }

    /**
     * Soft pack-content detection: biomes are cheap to read every 2s, while
     * structures are only scanned when the player crosses a chunk section.
     * Unknown/absent content is a no-op, so no mod is a hard dependency.
     */
    private void probeModdedContent(ServerPlayer p) {
        PlayerQuestData d = of(p);
        boolean needBiome = questNeedsProgress(d, "c5_betterend")
                || questNeedsProgress(d, "d_biome1");
        boolean needStructure = questNeedsProgress(d, "c2_ruins")
                || questNeedsProgress(d, "d_structure1");
        if (!needBiome && !needStructure) return;

        var level = p.level();
        BlockPos pos = p.blockPosition();
        if (needBiome) {
            String biomeId = level.getBiome(pos).unwrapKey()
                    .map(key -> key.identifier().toString()).orElse("");
            if (ContentTargets.isBetterEndBiome(biomeId)) setProgress(p, "c5_betterend", 1);
            if (ContentTargets.isModdedBiomeNamespace(ContentTargets.namespace(biomeId))) {
                setProgress(p, "d_biome1", 1);
            }
        }

        if (!needStructure) return;
        String probe = level.dimension().identifier() + "|"
                + (pos.getX() >> 4) + "|" + (pos.getY() >> 5) + "|" + (pos.getZ() >> 4);
        UUID uuid = p.getUUID();
        if (probe.equals(lastContentProbe.get(uuid))) return;
        if (lastContentProbe.size() > 4096) lastContentProbe.clear();
        lastContentProbe.put(uuid, probe);

        var start = level.structureManager().getStructureWithPieceAt(pos,
                holder -> holder.unwrapKey()
                        .map(key -> ContentTargets.isModdedStructureNamespace(
                                key.identifier().getNamespace()))
                        .orElse(false));
        if (start != null) {
            setProgress(p, "c2_ruins", 1);
            setProgress(p, "d_structure1", 1);
        }
    }

    private boolean questNeedsProgress(PlayerQuestData d, String questId) {
        QuestDef def = find(questId);
        if (def == null || def.infoOnly()) return false;
        if (d.claimed.contains(questId)) return false;
        return d.progress.getOrDefault(questId, 0) < def.target();
    }

    /**
     * Called from the block-use hook. Counts unique Lootr containers per day,
     * so reopening the same chest cannot farm the Lootr daily.
     */
    public void onContainerOpened(ServerPlayer p, BlockState state, BlockPos pos) {
        if (p == null || state == null || pos == null || p.isCreative()) return;
        if (ProgressionGuard.shouldSuppressProgression(p)) return;
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!ContentTargets.isLootrContainer(id.toString())) return;
        PlayerQuestData d = of(p);
        String key = p.level().dimension().identifier() + "|" + pos.asLong();
        if (!d.lootrOpened.add(key)) return;
        setProgress(p, "d_lootr3", 1);
    }

    /** Remembers a block a player just placed so mining it back can never farm a daily. */
    public void onBlockPlaced(ServerPlayer sp, BlockPos pos) {
        if (sp == null || pos == null) return;
        if (ProgressionGuard.shouldSuppressProgression(sp)) return;
        long now = System.currentTimeMillis();
        pruneRecentlyPlaced(now);
        String key = placedBlockKey(sp, pos);
        // Remove first so insertion order stays chronological for cheap TTL pruning.
        recentlyPlaced.remove(key);
        recentlyPlaced.put(key, now);
        while (recentlyPlaced.size() > PLACED_BLOCK_CAP) {
            Iterator<Map.Entry<String, Long>> it = recentlyPlaced.entrySet().iterator();
            if (!it.hasNext()) break;
            it.next();
            it.remove();
        }
    }

    public void onBlockMined(ServerPlayer player, BlockState state) {
        onBlockMined(player, null, state);
    }

    public void onBlockMined(ServerPlayer player, BlockPos pos, BlockState state) {
        if (player == null || state == null) return;
        if (ProgressionGuard.shouldSuppressProgression(player)) return;

        if (pos != null) {
            String key = placedBlockKey(player, pos);
            Long placedAt = recentlyPlaced.remove(key);
            if (placedAt != null && System.currentTimeMillis() - placedAt <= PLACED_BLOCK_TTL_MS) {
                // Player-placed block: no mining progress, and drop the record.
                return;
            }
        }

        if (player.isCreative()) return;
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        String path = id.getPath();

        // Silk Touch skips ore drops, so it must not award ore dailies.
        if (isSilkSensitiveOre(path) && hasSilkTouch(player)) return;

        if (state.is(BlockTags.CROPS) || path.equals("melon") || path.equals("pumpkin")
                || path.equals("sugar_cane") || path.equals("bamboo") || path.equals("cactus")) {
            boolean harvestable = !(state.getBlock() instanceof CropBlock crop) || crop.isMaxAge(state);
            if (harvestable) addProgress(player, "d_crops24", 1);
        }
        if (path.contains("coal_ore") || path.contains("copper_ore")) {
            addProgress(player, "d_copper24", 1);
        }
        if (path.contains("iron_ore") || path.contains("gold_ore")) {
            addProgress(player, "d_ironore16", 1);
        }
        if (path.contains("diamond_ore") || path.contains("emerald_ore") || path.equals("ancient_debris")) {
            addProgress(player, "d_gem6", 1);
        }
        if (state.is(BlockTags.LOGS) && !path.endsWith("_wood") && !path.endsWith("_hyphae")) {
            addProgress(player, "d_logs48", 1);
        }
        if (state.is(BlockTags.BASE_STONE_OVERWORLD)) {
            addProgress(player, "d_stone64", 1);
        }
    }

    private static String placedBlockKey(ServerPlayer sp, BlockPos pos) {
        return sp.level().dimension().identifier() + "|" + pos.asLong();
    }

    /** Oldest-first expiry: insertion order is chronological by construction. */
    private void pruneRecentlyPlaced(long now) {
        Iterator<Map.Entry<String, Long>> it = recentlyPlaced.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if (now - entry.getValue() > PLACED_BLOCK_TTL_MS) {
                it.remove();
            } else {
                break;
            }
        }
    }

    private static boolean isSilkSensitiveOre(String path) {
        return path.contains("coal_ore") || path.contains("copper_ore")
                || path.contains("iron_ore") || path.contains("gold_ore")
                || path.contains("diamond_ore") || path.contains("emerald_ore")
                || path.equals("ancient_debris");
    }

    private static boolean hasSilkTouch(ServerPlayer player) {
        var silkTouch = player.level().registryAccess()
                .lookupOrThrow(Registries.ENCHANTMENT)
                .getOrThrow(Enchantments.SILK_TOUCH);
        return EnchantmentHelper.getItemEnchantmentLevel(silkTouch, player.getMainHandItem()) > 0;
    }

    /** BetterEnd armor, tools, weapons and elytra — not decorations, saplings or blocks. */
    private static boolean isBetterEndGear(String path) {
        return path.contains("helmet") || path.contains("chestplate") || path.contains("leggings")
                || path.contains("boots") || path.contains("sword") || path.contains("hammer")
                || path.contains("pickaxe") || path.contains("axe") || path.contains("shovel")
                || path.contains("hoe") || path.contains("elytra");
    }

    public void onMobKilled(ServerPlayer killer, LivingEntity killed) {
        if (killer == null || ProgressionGuard.shouldSuppressProgression(killer)) return;
        if (killed instanceof EnderDragon) {
            setProgress(killer, "c5_dragon", 1);
        }
        if (killed instanceof net.minecraft.world.entity.monster.Enemy) {
            addProgress(killer, "c2_slay30", 1);
            addProgress(killer, "d_slay15", 1);
            addProgress(killer, "d_slay35", 1);

            EntityType<?> type = killed.getType();
            if (isUndead(type)) addProgress(killer, "d_undead10", 1);
            if (isSpiderOrCreeper(type)) addProgress(killer, "d_arthropod8", 1);
            if (isZombieOrSkeleton(type)) addProgress(killer, "d_zombieskel10", 1);
            if (Level.NETHER.equals(killed.level().dimension()) || isNetherMob(type)) {
                addProgress(killer, "d_nethermobs5", 1);
            }
        }
    }

    private static boolean isUndead(EntityType<?> type) {
        return type == EntityTypes.ZOMBIE || type == EntityTypes.SKELETON || type == EntityTypes.HUSK
                || type == EntityTypes.DROWNED || type == EntityTypes.STRAY || type == EntityTypes.PHANTOM
                || type == EntityTypes.WITHER_SKELETON || type == EntityTypes.ZOMBIE_VILLAGER
                || type == EntityTypes.ZOMBIFIED_PIGLIN || type == EntityTypes.BOGGED
                || type == EntityTypes.PARCHED || type == EntityTypes.WITHER;
    }

    private static boolean isSpiderOrCreeper(EntityType<?> type) {
        return type == EntityTypes.SPIDER || type == EntityTypes.CAVE_SPIDER || type == EntityTypes.CREEPER;
    }

    private static boolean isZombieOrSkeleton(EntityType<?> type) {
        return type == EntityTypes.ZOMBIE || type == EntityTypes.HUSK || type == EntityTypes.DROWNED
                || type == EntityTypes.ZOMBIE_VILLAGER || type == EntityTypes.SKELETON
                || type == EntityTypes.STRAY || type == EntityTypes.WITHER_SKELETON
                || type == EntityTypes.BOGGED || type == EntityTypes.PARCHED;
    }

    private static boolean isNetherMob(EntityType<?> type) {
        return type == EntityTypes.BLAZE || type == EntityTypes.GHAST || type == EntityTypes.MAGMA_CUBE
                || type == EntityTypes.PIGLIN || type == EntityTypes.PIGLIN_BRUTE
                || type == EntityTypes.HOGLIN || type == EntityTypes.ZOMBIFIED_PIGLIN
                || type == EntityTypes.WITHER_SKELETON;
    }

    public void onBossDefeated(ServerPlayer player, boolean mythic) {
        if (player == null
                || ProgressionGuard.shouldSuppressProgression(player)
                || SessionLock.isProtectedTemporaryInventory(player)) {
            return;
        }
        setProgress(player, "c2_event", 1);
        setProgress(player, "c4_boss", 1);
        setProgress(player, "d_eventtoday", 1);
        if (mythic) setProgress(player, "c4_mythic", 1);
    }

    /** Unique End Remastered eyes this player has been recorded as owning. */
    public Set<String> getSeenEyes(ServerPlayer player) {
        if (player == null) return Set.of();
        return new HashSet<>(of(player).seenEyes);
    }

    /**
     * Marks an eye as collected at grant time. The inventory scan would do
     * this two seconds later, but a player can drop/store the eye immediately;
     * that used to make the boss drop pool hand out the same eye again.
     */
    public void markEyeSeen(ServerPlayer player, String eyeItemId) {
        if (player == null || eyeItemId == null || eyeItemId.isEmpty()) return;
        PlayerQuestData d = of(player);
        if (d.seenEyes.add(eyeItemId)) {
            int eyeCount = d.seenEyes.size();
            setProgress(player, "c3_eyes1", eyeCount);
            setProgress(player, "c3_eyes4", eyeCount);
            setProgress(player, "c3_eyes8", eyeCount);
            setProgress(player, "c3_eyes12", eyeCount);
            setProgress(player, "c3_eyes16", eyeCount);
            MinecraftServer server = player.level().getServer();
            if (server != null) save(server);
        }
    }

    public void onEventParticipated(ServerPlayer player) {
        if (player == null
                || ProgressionGuard.shouldSuppressProgression(player)
                || SessionLock.isProtectedTemporaryInventory(player)) {
            return;
        }
        setProgress(player, "c2_event", 1);
        setProgress(player, "d_eventtoday", 1);
    }

    public void onTournamentFinished(ServerPlayer player) {
        setProgress(player, "c2_tourney", 1);
    }

    /**
     * Called before a player's inventory is dropped. The Scepter is soulbound:
     * it is pulled out here and handed back after respawn, so death (even in
     * lava or the void) can never permanently lock the player out of it.
     */
    public void onPlayerPreDeath(ServerPlayer p) {
        if (p == null || ProgressionGuard.shouldSuppressProgression(p)) return;
        // Tournament participants keep their loadout via the tournament vault.
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isInLiveTournament(p.getUUID())) return;
        if (p.level().getGameRules().get(GameRules.KEEP_INVENTORY)) return;
        // Remove every Scepter copy anywhere the grave could reach: direct
        // slots, cursor, worn backpack, and nested shulker/bundle/backpack
        // containers.
        boolean removed = stripMatchingFromPlayer(p, QuestManager::isScepterStack);
        if (!removed) return;
        PlayerQuestData d = of(p);
        d.scepterLostOnDeath = true;
        MinecraftServer server = p.level().getServer();
        if (server != null) save(server);
        p.sendSystemMessage(Component.literal("[Relics] Architect's Scepter is soulbound — it will return after respawn.")
                .withStyle(ChatFormatting.AQUA));
    }

    public void openQuests(ServerPlayer p) {
        sync(p, true);
    }

    public int questCount() {
        return allQuests().size();
    }

    public void sync(ServerPlayer p, boolean open) {
        if (!ServerPlayNetworking.canSend(p, QuestSyncPayload.TYPE)) return;
        PlayerQuestData d = of(p);
        List<QuestSyncPayload.QuestEntry> list = new ArrayList<>();
        for (QuestDef q : allQuests()) {
            if (q.id.startsWith("eye_") && !q.id.equals("eye_boss_drops")) {
                EyeInfo eye = findEye(q.id.substring("eye_".length()));
                if (eye != null) {
                    String shortId = shortEyeId(eye);
                    boolean found = d.seenEyes.contains(eye.itemId());
                    if (found) {
                        list.add(new QuestSyncPayload.QuestEntry("eye_" + shortId, q.chapter(), eye.name(),
                                eye.hint(), "Collected", 1, 1, true, true, eye.itemId()));
                    } else if (d.unlockedHints.contains(shortId)) {
                        list.add(new QuestSyncPayload.QuestEntry("eye_" + shortId, q.chapter(), eye.name(),
                                eye.hint(), "Hint Unlocked", 0, 1, false, true, eye.itemId()));
                    } else {
                        list.add(new QuestSyncPayload.QuestEntry("unlock_hint:" + shortId, q.chapter(),
                                eye.name() + " (Hint Locked)",
                                "Mystery location — unlock this Eye's hint for 1 Relic Shard.",
                                "Cost: 1 Relic Shard", 1, 1, false, true, "minecraft:ender_eye"));
                    }
                    continue;
                }
            }

            int progress;
            int target = q.target();
            boolean claimed = d.claimed.contains(q.id);

            if (q.id.equals("d_streak3")) {
                progress = Math.min(3, d.dailyStreak);
            } else if (q.id.equals("d_streak7")) {
                progress = Math.min(7, d.dailyStreak);
            } else {
                progress = d.progress.getOrDefault(q.id, 0);
            }

            list.add(new QuestSyncPayload.QuestEntry(
                    q.id, q.chapter(), q.title(), q.desc(), q.rewardText(),
                    progress, target, claimed, q.infoOnly(), q.iconId()
            ));
        }
        ServerPlayNetworking.send(p, new QuestSyncPayload(open, list, dailyResetCountdown()));
    }

    private boolean throttled(Map<UUID, Long> lastByPlayer, UUID playerId, long now, long cooldownMs) {
        Long last = lastByPlayer.get(playerId);
        if (last != null && now - last < cooldownMs) return true;
        lastByPlayer.put(playerId, now);
        if (lastByPlayer.size() > 4096) {
            lastByPlayer.entrySet().removeIf(e -> now - e.getValue() >= cooldownMs);
        }
        return false;
    }

    public void handleAction(MinecraftServer server, ServerPlayer p, String action) {
        if (action == null) return;
        if (p == null || ProgressionGuard.shouldSuppressProgression(p)
                || SessionLock.isProtectedTemporaryInventory(p)) return;
        long now = System.currentTimeMillis();
        if (action.equals("open")) {
            // One book-open sync per second per player: the client key can repeat.
            if (throttled(lastOpenRequest, p.getUUID(), now, OPEN_ACTION_COOLDOWN_MS)) return;
            sync(p, true);
            return;
        }
        if (action.startsWith("unlock_hint:")) {
            if (throttled(lastActionRequest, p.getUUID(), now, ACTION_COOLDOWN_MS)) return;
            unlockEyeHint(server, p, action.substring("unlock_hint:".length()));
            return;
        }
        if (action.startsWith("claim:")) {
            if (throttled(lastActionRequest, p.getUUID(), now, ACTION_COOLDOWN_MS)) return;
            String id = action.substring("claim:".length());
            if (claimReward(server, p, id)) sync(p, false);
        }
    }

    /**
     * Reveals one locked End Remastered Eye hint for {@link #EYE_HINT_SHARD_COST}
     * Relic Shards. Already-found or already-revealed hints are shown for free.
     */
    public boolean unlockEyeHint(MinecraftServer server, ServerPlayer p, String eyeId) {
        if (p == null) return false;
        if (SessionLock.isProtectedTemporaryInventory(p)
                || ProgressionGuard.shouldSuppressProgression(p)) {
            p.sendSystemMessage(Component.literal(
                            "[Eye Hint] Finish or leave your current session before unlocking hints.")
                    .withStyle(ChatFormatting.RED), false);
            return false;
        }
        EyeInfo eye = findEye(eyeId);
        if (eye == null) {
            p.sendSystemMessage(Component.literal("[Eye Hint] Unknown Eye: " + eyeId)
                    .withStyle(ChatFormatting.RED), false);
            return false;
        }
        PlayerQuestData d = of(p);
        String shortId = shortEyeId(eye);
        if (d.unlockedHints.contains(shortId)) {
            p.sendSystemMessage(Component.literal("[Eye Hint] " + eye.name() + ": " + eye.hint())
                    .withStyle(ChatFormatting.GRAY), false);
            return true;
        }

        // Live recursive scan first: the 2-second tick scan can be stale,
        // especially when an Eye is in the cursor, a backpack, or a nested
        // container. If the player already owns it, reveal the hint free.
        boolean alreadySeen = d.seenEyes.contains(eye.itemId());
        Item targetEye = resolveItem(eye.itemId());
        boolean liveOwned = !alreadySeen && targetEye != null
                && playerHasMatching(p, stack -> stack.is(targetEye));
        if (alreadySeen || liveOwned) {
            boolean changed = false;
            if (!alreadySeen) {
                markEyeSeen(p, eye.itemId());
                changed = true;
            }
            if (d.unlockedHints.add(shortId)) changed = true;
            if (changed && server != null) save(server);
            p.sendSystemMessage(Component.literal("[Eye Hint] " + eye.name()
                            + " is already in your inventory — hint unlocked free: " + eye.hint())
                    .withStyle(ChatFormatting.GOLD), false);
            if (changed) sync(p, false);
            return true;
        }

        if (RelicboundMod.RELICS.countPlayerShards(p) < EYE_HINT_SHARD_COST
                || !RelicboundMod.RELICS.consumePlayerShards(p, EYE_HINT_SHARD_COST)) {
            p.sendSystemMessage(Component.literal("You need 1 Relic Shard to unlock this Eye hint.")
                    .withStyle(ChatFormatting.RED), false);
            return false;
        }
        d.unlockedHints.add(shortId);
        if (server != null) save(server);
        p.level().playSound(null, p.blockPosition(), SoundEvents.ENCHANTMENT_TABLE_USE,
                SoundSource.PLAYERS, 1.0f, 1.2f);
        p.sendSystemMessage(Component.literal("[Eye Hint] " + eye.name() + ": " + eye.hint())
                .withStyle(ChatFormatting.GOLD), false);
        sync(p, false);
        return true;
    }

    private static Item resolveItem(String itemId) {
        if (itemId == null || itemId.isEmpty()) return null;
        Identifier id = Identifier.tryParse(itemId);
        if (id == null) return null;
        return BuiltInRegistries.ITEM.getOptional(id).orElse(null);
    }

    private boolean claimReward(MinecraftServer server, ServerPlayer p, String id) {
        if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isPickupLocked(p)) {
            p.sendSystemMessage(Component.literal(
                            "[Quests] Finish your duel, betting, or kit editor before claiming rewards!")
                    .withStyle(ChatFormatting.YELLOW), false);
            return false;
        }
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isInLiveTournament(p.getUUID())) {
            p.sendSystemMessage(Component.literal("Finish the tournament before claiming quest rewards!")
                    .withStyle(ChatFormatting.YELLOW), false);
            return false;
        }
        QuestDef def = find(id);
        if (def == null || def.infoOnly()) return false;
        PlayerQuestData d = of(p);
        if (d.claimed.contains(id)) return false;
        if (d.progress.getOrDefault(id, 0) < def.target) return false;

        if (id.equals("d_streak3") && d.lastStreak3Day >= d.dailyStreak) return false;
        if (id.equals("d_streak7") && d.lastStreak7Day >= d.dailyStreak) return false;

        d.claimed.add(id);
        if (id.equals("d_streak3")) d.lastStreak3Day = d.dailyStreak;
        if (id.equals("d_streak7")) d.lastStreak7Day = d.dailyStreak;

        // Anti-dupe ordering: persist the claim and streak update BEFORE any
        // reward item touches the inventory. A crash after the flush cannot
        // pay the same quest twice.
        boolean daily = def.chapter() == 6 && !id.startsWith("d_streak");
        if (daily) registerDailyClaim(d);
        saveNow(server);

        switch (id) {
            case "c1_backpack" -> {
                Item backpackItem = resolveItem("travelersbackpack:standard");
                if (backpackItem != null) {
                    give(p, new ItemStack(backpackItem));
                } else {
                    // Soft dependency fallback when Traveler's Backpack is absent.
                    give(p, new ItemStack(Items.DIAMOND, 4));
                }
                give(p, RelicboundMod.RELICS.createShardStack(1));
            }
            case "c1_glider", "c3_eyes1" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(1));
            }
            case "c1_waystone" -> {
                p.giveExperiencePoints(150);
                give(p, RelicboundMod.RELICS.createShardStack(1));
            }
            case "c1_nether" -> {
                give(p, new ItemStack(Items.GOLDEN_APPLE, 2));
                give(p, RelicboundMod.RELICS.createShardStack(1));
            }
            case "c1_betternether" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(1));
                grantScepter(p, d, server);
            }
            case "c2_totem" -> {
                give(p, new ItemStack(Items.DIAMOND, 6));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c2_ruins" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c2_slay30" -> {
                give(p, new ItemStack(Items.DIAMOND, 6));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c4_forger" -> {
                give(p, new ItemStack(Items.DIAMOND, 6));
                give(p, RelicboundMod.RELICS.createShardStack(3));
                give(p, RelicboundMod.RELICS.createRelicTokenStack(1));
            }
            case "c2_event", "c4_relic" -> {
                give(p, new ItemStack(Items.GOLDEN_APPLE, 2));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c2_tourney" -> {
                give(p, new ItemStack(Items.DIAMOND, 8));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c3_eyes4", "c5_end" -> {
                give(p, new ItemStack(Items.NETHERITE_SCRAP, 2));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c3_eyes8", "c5_netherite" -> {
                give(p, new ItemStack(Items.TOTEM_OF_UNDYING, 1));
                give(p, RelicboundMod.RELICS.createShardStack(3));
            }
            case "c3_eyes12" -> give(p, RelicboundMod.RELICS.createRelicTokenStack(1));
            case "c3_eyes16" -> {
                give(p, RelicboundMod.RELICS.createRelicTokenStack(1));
                give(p, RelicboundMod.RELICS.createShardStack(4));
            }
            case "c4_boss" -> {
                give(p, new ItemStack(Items.DIAMOND, 8));
                give(p, RelicboundMod.RELICS.createShardStack(3));
            }
            case "c4_mythic" -> {
                give(p, new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1));
                give(p, RelicboundMod.RELICS.createRelicTokenStack(1));
            }
            case "c5_dragon" -> {
                give(p, new ItemStack(Items.ENCHANTED_GOLDEN_APPLE, 1));
                give(p, new ItemStack(Items.DIAMOND, 16));
                give(p, RelicboundMod.RELICS.createShardStack(4));
            }
            case "c5_explorer" -> {
                give(p, new ItemStack(Items.DIAMOND, 8));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "c5_betterend" -> {
                give(p, new ItemStack(Items.NETHERITE_SCRAP, 2));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "d_slay15", "d_undead10", "d_food8" -> {
                give(p, new ItemStack(Items.DIAMOND, 3));
                give(p, RelicboundMod.RELICS.createShardStack(1));
                p.giveExperiencePoints(120);
            }
            case "d_slay35", "d_nethermobs5" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(id.equals("d_slay35") ? 2 : 1));
                if (id.equals("d_slay35")) p.giveExperiencePoints(250);
            }
            case "d_arthropod8", "d_zombieskel10", "d_copper24", "d_logs48", "d_nethertoday", "d_xp20", "d_emerald16" -> {
                give(p, new ItemStack(Items.DIAMOND, id.equals("d_emerald16") || id.equals("d_xp20") ? 4 : 3));
                give(p, RelicboundMod.RELICS.createShardStack(id.equals("d_emerald16") ? 2 : 1));
                if (id.equals("d_zombieskel10")) p.giveExperiencePoints(120);
            }
            case "d_ironore16", "d_crops24" -> {
                give(p, new ItemStack(Items.DIAMOND, 3));
                give(p, RelicboundMod.RELICS.createShardStack(1));
                p.giveExperiencePoints(150);
            }
            case "d_gem6" -> {
                give(p, new ItemStack(Items.DIAMOND, 5));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "d_stone64" -> {
                give(p, new ItemStack(Items.DIAMOND, 2));
                p.giveExperiencePoints(120);
            }
            case "d_iron16" -> {
                give(p, new ItemStack(Items.DIAMOND, 2));
                p.giveExperiencePoints(120);
            }
            case "d_eventtoday" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "d_structure1" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(2));
                p.giveExperiencePoints(180);
            }
            case "d_biome1", "d_lootr3" -> {
                give(p, new ItemStack(Items.DIAMOND, 3));
                give(p, RelicboundMod.RELICS.createShardStack(1));
                p.giveExperiencePoints(120);
            }
            case "d_streak3" -> {
                give(p, new ItemStack(Items.DIAMOND, 4));
                give(p, RelicboundMod.RELICS.createShardStack(2));
            }
            case "d_streak7" -> {
                give(p, new ItemStack(Items.DIAMOND, 10));
                give(p, RelicboundMod.RELICS.createShardStack(5));
                give(p, new ItemStack(Items.GOLDEN_APPLE, 1));
            }
        }

        p.level().playSound(null, p.blockPosition(), SoundEvents.EXPERIENCE_ORB_PICKUP, SoundSource.PLAYERS, 1.0f, 1.2f);
        p.sendSystemMessage(Component.literal("[Quests] Claimed reward for: " + def.title + "!").withStyle(ChatFormatting.GOLD), false);
        return true;
    }

    /**
     * Advances the daily streak the first time a daily quest is claimed on a
     * new calendar day. Subsequent claims on the same day are no-ops.
     */
    private void registerDailyClaim(PlayerQuestData d) {
        String today = currentDailyDate().toString();
        if (today.equals(d.lastDailyClaimDate)) return;
        String yesterday = currentDailyDate().minusDays(1).toString();
        if (yesterday.equals(d.lastDailyClaimDate)) {
            d.dailyStreak = Math.max(1, d.dailyStreak) + 1;
        } else {
            d.dailyStreak = 1;
            d.lastStreak3Day = 0;
            d.lastStreak7Day = 0;
            d.claimed.remove("d_streak3");
            d.claimed.remove("d_streak7");
        }
        d.lastDailyClaimDate = today;
        d.progress.put("d_streak3", Math.min(3, d.dailyStreak));
        d.progress.put("d_streak7", Math.min(7, d.dailyStreak));
    }

    /** Sends the /quests eyes checklist: collected eyes, unlocked hints, and locked hints. */
    public void sendEyeChecklist(ServerPlayer p) {
        Set<String> seen = getSeenEyes(p);
        Set<String> unlocked = new HashSet<>(of(p).unlockedHints);
        int collected = 0;
        for (EyeInfo eye : EYES) if (seen.contains(eye.itemId())) collected++;

        p.sendSystemMessage(Component.literal("=== END REMASTERED EYES (" + collected + "/" + EYES.size() + ") ===")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
        for (EyeInfo eye : EYES) {
            boolean found = seen.contains(eye.itemId());
            boolean hinted = unlocked.contains(shortEyeId(eye));
            Component line;
            if (found) {
                line = Component.literal("[FOUND] ").withStyle(ChatFormatting.GREEN)
                        .append(Component.literal(eye.name()).withStyle(ChatFormatting.GREEN));
            } else if (hinted) {
                line = Component.literal("[HINT] ").withStyle(ChatFormatting.GOLD)
                        .append(Component.literal(eye.name()).withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal(" — " + eye.hint()).withStyle(ChatFormatting.GRAY));
            } else {
                line = Component.literal("[LOCKED] ").withStyle(ChatFormatting.DARK_GRAY)
                        .append(Component.literal(eye.name()).withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal(" — /quests unlockhint " + shortEyeId(eye)
                                + " (1 Relic Shard)").withStyle(ChatFormatting.GRAY));
            }
            p.sendSystemMessage(line);
        }
        p.sendSystemMessage(Component.literal(
                        "Boss eye drops: Normal Boss Raid 5%  |  Mythic Boss Raid 50% (uncollected eyes only).")
                .withStyle(ChatFormatting.DARK_AQUA));
    }

    private void give(ServerPlayer p, ItemStack stack) {
        if (!p.getInventory().add(stack)) p.drop(stack, false);
    }

    /**
     * The Architect's Scepter is a Chapter 1 quest unlock (final milestone,
     * Nether Pioneer), not a forgeable relic. Grants it once per player and
     * records the flag for old saves (including legacy Competitor claims).
     */
    private void grantScepter(ServerPlayer p, PlayerQuestData d, MinecraftServer server) {
        if (d.scepterGranted) return;
        d.scepterGranted = true;
        if (hasScepter(p)) {
            save(server);
            return;
        }
        give(p, RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
        p.sendSystemMessage(Component.literal("[Quests] Architect's Scepter unlocked — hold it and press R for the build menu.")
                .withStyle(ChatFormatting.AQUA));
        save(server);
    }

    private static boolean hasScepter(ServerPlayer p) {
        return playerHasMatching(p, QuestManager::isScepterStack);
    }

    private static boolean isScepterStack(ItemStack stack) {
        return stack != null && !stack.isEmpty()
                && RelicboundItems.ARCHITECTS_SCEPTER != null
                && stack.is(RelicboundItems.ARCHITECTS_SCEPTER);
    }

    private interface StackMatcher {
        boolean matches(ItemStack stack);
    }

    private static boolean playerHasMatching(ServerPlayer p, StackMatcher matcher) {
        if (p == null) return false;
        int[] visited = {0};
        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            if (containsMatching(inv.getItem(i), matcher, 0, visited)) return true;
        }
        if (p.containerMenu != null
                && containsMatching(p.containerMenu.getCarried(), matcher, 0, visited)) {
            return true;
        }
        ItemStack worn = BackpackSupport.wornBackpack(p);
        if (containsMatching(worn, matcher, 0, visited)) return true;
        boolean[] found = {false};
        BackpackSupport.scanWorn(p, stack -> {
            if (containsMatching(stack, matcher, 0, visited)) found[0] = true;
            return BackpackSupport.KEEP;
        });
        return found[0];
    }

    private static boolean containsMatching(ItemStack stack, StackMatcher matcher, int depth, int[] visited) {
        if (stack == null || stack.isEmpty()) return false;
        if (RelicTestRangeManager.isTestItem(stack)) return false;
        if (visited[0] >= MAX_SCAN_STACKS) return false;
        visited[0]++;
        if (matcher.matches(stack)) return true;
        if (depth >= MAX_SCAN_DEPTH) return false;

        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStack inner : container.nonEmptyItemCopyStream().toList()) {
                if (containsMatching(inner, matcher, depth + 1, visited)) return true;
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStack inner : bundle.itemCopyStream().toList()) {
                if (containsMatching(inner, matcher, depth + 1, visited)) return true;
            }
        }
        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            for (ItemStack inner : slot.items()) {
                if (containsMatching(inner, matcher, depth + 1, visited)) return true;
            }
        }
        return false;
    }

    private static boolean stripMatchingFromPlayer(ServerPlayer p, StackMatcher matcher) {
        if (p == null) return false;
        int[] visited = {0};
        boolean removed = false;

        var inv = p.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            if (stack.isEmpty()) continue;
            int result = removeMatchingStacks(stack, matcher, 0, visited);
            if ((result & BackpackSupport.REMOVE) != 0) {
                inv.setItem(i, ItemStack.EMPTY);
                removed = true;
            } else if ((result & BackpackSupport.CHANGED) != 0) {
                inv.setItem(i, stack);
                removed = true;
            }
        }

        if (p.containerMenu != null) {
            ItemStack carried = p.containerMenu.getCarried();
            int result = removeMatchingStacks(carried, matcher, 0, visited);
            if ((result & BackpackSupport.REMOVE) != 0) {
                p.containerMenu.setCarried(ItemStack.EMPTY);
                removed = true;
            } else if ((result & BackpackSupport.CHANGED) != 0) {
                p.containerMenu.setCarried(carried);
                removed = true;
            }
        }

        boolean[] removedInBackpack = {false};
        BackpackSupport.scanWorn(p, stack -> {
            int result = removeMatchingStacks(stack, matcher, 0, visited);
            if ((result & BackpackSupport.REMOVE) != 0) {
                removedInBackpack[0] = true;
                return BackpackSupport.REMOVE;
            }
            if ((result & BackpackSupport.CHANGED) != 0) {
                removedInBackpack[0] = true;
                return BackpackSupport.CHANGED;
            }
            return BackpackSupport.KEEP;
        });
        return removed || removedInBackpack[0];
    }

    /**
     * Recursively strips matches from a stack and its nested containers.
     * Returns {@link BackpackSupport#REMOVE} when the root stack matched,
     * {@link BackpackSupport#CHANGED} when a nested container was rewritten.
     */
    private static int removeMatchingStacks(ItemStack stack, StackMatcher matcher, int depth, int[] visited) {
        if (stack == null || stack.isEmpty()) return 0;
        if (visited[0] >= MAX_SCAN_STACKS) return 0;
        visited[0]++;
        if (matcher.matches(stack)) return BackpackSupport.REMOVE;
        if (depth >= MAX_SCAN_DEPTH) return 0;

        int result = 0;
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            List<ItemStack> items = new ArrayList<>(container.allItemsCopyStream().toList());
            if (stripMatchingList(items, matcher, depth + 1, visited, true)) {
                stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
                result |= BackpackSupport.CHANGED;
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> items = new ArrayList<>(bundle.itemCopyStream().toList());
            if (stripMatchingList(items, matcher, depth + 1, visited, false)) {
                stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(
                        items.stream().map(ItemStackTemplate::fromNonEmptyStack).toList()));
                result |= BackpackSupport.CHANGED;
            }
        }
        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            List<ItemStack> items = new ArrayList<>(slot.items());
            if (stripMatchingList(items, matcher, depth + 1, visited, true)) {
                BackpackSupport.write(stack, slot, items);
                result |= BackpackSupport.CHANGED;
            }
        }
        return result;
    }

    private static boolean stripMatchingList(List<ItemStack> items, StackMatcher matcher, int depth,
                                             int[] visited, boolean slotBased) {
        boolean changed = false;
        ListIterator<ItemStack> it = items.listIterator();
        while (it.hasNext()) {
            int result = removeMatchingStacks(it.next(), matcher, depth, visited);
            if ((result & BackpackSupport.REMOVE) != 0) {
                if (slotBased) {
                    it.set(ItemStack.EMPTY);
                } else {
                    it.remove();
                }
                changed = true;
            } else if ((result & BackpackSupport.CHANGED) != 0) {
                changed = true;
            }
        }
        return changed;
    }

    private QuestDef find(String id) {
        if (id == null) return null;
        return questCatalog().byId().get(id);
    }
}
