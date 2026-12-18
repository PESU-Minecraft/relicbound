package com.relicbound.relic;
import com.relicbound.RelicboundMod;
import com.relicbound.util.BackpackSupport;
import com.relicbound.util.CooldownMath;
import com.relicbound.util.DiscordEventWebhook;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.LoadoutRules;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicPersonality;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.SessionLock;
import com.relicbound.util.UidDedupe;
import com.relicbound.duel.DuelArenaPool;
import com.relicbound.event.EventManager;
import com.relicbound.net.ArchitectSyncPayload;

import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.stats.Stats;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.EntityTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.FurnaceResultSlot;
import net.minecraft.world.inventory.MerchantResultSlot;
import net.minecraft.world.inventory.ResultSlot;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.TallFlowerBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

public class RelicManager {
    private static final String TAG_RELIC_ID = "relicbound_relic_id";
    private static final String TAG_IS_SHARD = "relicbound_relic_shard";
    private static final String TAG_IS_TOKEN = "relicbound_relic_token";
    private static final String TAG_MYTHIC_UID = "relicbound_mythic_uid";
    private static final String TAG_INSTANCE_UID = "relicbound_relic_uid";

    public static final List<RelicType> MYTHIC_POOL = List.of(
            RelicType.STORMCALLER_AXE,
            RelicType.PHANTOM_BLADE,
            RelicType.BLOODFANG_MACE,
            RelicType.SOULREAPER_BOW
    );

    private static final int MAX_UNDO_STEPS = 16;
    private static final int MAX_BUILD_COOLDOWN_MS = 100; // 2 ticks
    private static final long ARCHITECT_ACTION_RATE_LIMIT_MS = 150L;
    /** Recursive container scans may nest deeply, but never unboundedly. */
    private static final int MAX_SCAN_DEPTH = 16;
    /** Malformed/recursive bundles must never turn one sweep into thousands of reads. */
    private static final int MAX_SCAN_STACKS = 512;
    /** Persist last-seen at most every two minutes per online player. */
    private static final long LAST_SEEN_SAVE_INTERVAL_MS = 120_000L;
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");
    private static final RelicTuning.View BLOODFANG = RelicTuning.w("bloodfang_mace");
    private static final RelicTuning.View DAWN = RelicTuning.w("dawnbreaker");
    private static final RelicTuning.View ZEPHYR = RelicTuning.w("zephyr_boots");
    private static final RelicTuning.View FORGE = RelicTuning.w("forgeheart");

    // Cooldown map: "uuid:ability" -> expiryEpochMs
    private final Map<String, Long> cooldowns = new HashMap<>();

    /** The reworked 7-weapon combat engine (all VFX displays are tracked there). */
    private final RelicWeaponEngine weapons = new RelicWeaponEngine(this);

    // Builder state (undo/redo is per dimension so Nether edits never wedge
    // the Overworld history).
    private final Map<UUID, Map<ResourceKey<Level>, Deque<Placement>>> undoHistory = new HashMap<>();
    private final Map<UUID, Map<ResourceKey<Level>, Deque<Placement>>> redoHistory = new HashMap<>();
    private final Map<UUID, BuildConfig> buildConfigs = new HashMap<>();
    private final Map<UUID, Long> architectActionCooldowns = new HashMap<>();
    private final Map<UUID, Long> lastScanCapWarning = new ConcurrentHashMap<>();

    // Crash-recovery detection: a freshly initialised (or corrupt-recovered)
    // ledger may adopt observed, properly UID'd Mythics instead of confiscating
    // them from survival players.
    private RelicboundState trackedLedgerState;
    private long trackedLedgerWorldStart;
    private boolean freshLedgerRecovery;

    // Relic resources / status
    private final Map<UUID, Long> bossTotemCooldowns = new HashMap<>();
    /** Ability mute windows ("uuid:ability" -> expiry epoch ms). */
    private final Map<String, Long> mutedAbilities = new HashMap<>();
    /** Game tick of the last melee-passive proc per attacker (8-tick / 400ms gate). */
    private final Map<UUID, Long> lastPassiveProcTick = new HashMap<>();
    /** Throttles the "kit does not allow relics" action-bar hint. */
    private final Map<UUID, Long> lastContextMessage = new ConcurrentHashMap<>();
    /** Throttles the invalid-loadout action-bar warning (3000 ms per player). */
    private final Map<UUID, Long> lastLoadoutWarning = new ConcurrentHashMap<>();
    /** Last server tick each player had ender-chest + placed-backpack scans run. */
    private final Map<UUID, Long> lastWorldContainerScanTick = new HashMap<>();
    /** Tracks Mythic inactivity reminders already sent this session ("ownerUuid:relicId"). */
    private final Set<String> mythicIdleWarned = ConcurrentHashMap.newKeySet();
    /** Rotates placed-backpack proximity scans across three 1-second buckets. */
    private int placedBackpackScanBucket = 0;
    /** Per-player memoized loadout validity, invalidated by any observable inventory/menu change. */
    private final Map<UUID, LoadoutCacheEntry> loadoutValidCache = new ConcurrentHashMap<>();
    /** Lazily built identity lookup for the base relic items once RelicboundItems registered them. */
    private static volatile IdentityHashMap<Item, RelicType> relicTypeByItem;
    /** ~200 ms coalescing window for action-bar combat feedback. */
    private static final long COMBAT_FEEDBACK_WINDOW_MS = 200L;
    private static final long LOADOUT_WARNING_THROTTLE_MS = 3000L;
    public static final int FEEDBACK_PRIORITY_PROC = 1;
    public static final int FEEDBACK_PRIORITY_ABILITY = 2;
    public static final int FEEDBACK_PRIORITY_ERROR = 3;
    private final Map<UUID, CombatFeedbackWindow> recentCombatFeedback = new ConcurrentHashMap<>();

    private record CombatFeedbackWindow(Component message, int priority, long windowStartMs) {
    }

    /** Ability hits kept for 2.5s so a lethal blow can be attributed. */
    private static final long ABILITY_HIT_TTL_MS = 2500L;
    private final Map<UUID, AbilityHit> recentAbilityHits = new ConcurrentHashMap<>();

    /** Ceiling-bonk watch: launch tick + expiry, in game ticks. */
    private static final long CEILING_BONK_WINDOW_TICKS = 14L;
    private final Map<UUID, BonkWatch> ceilingBonks = new ConcurrentHashMap<>();

    /**
     * Death events are synchronous and can fire from inside the fissure damage
     * loop. Queue the UUID and drain at the start of {@link #tick} before any
     * iterator is created instead of mutating {@link #fissures} in place.
     */
    private final Set<UUID> pendingDeathCleanup = ConcurrentHashMap.newKeySet();
    /** Disconnects that raced with an in-flight tick. */
    private final Set<UUID> pendingExitCleanup = ConcurrentHashMap.newKeySet();
    private boolean ticking = false;

    private static final Set<Block> BLACKLIST = Set.of(
            Blocks.BEDROCK, Blocks.BARRIER, Blocks.COMMAND_BLOCK, Blocks.CHAIN_COMMAND_BLOCK,
            Blocks.REPEATING_COMMAND_BLOCK, Blocks.STRUCTURE_BLOCK, Blocks.STRUCTURE_VOID,
            Blocks.JIGSAW, Blocks.SPAWNER, Blocks.END_PORTAL_FRAME, Blocks.END_PORTAL,
            Blocks.NETHER_PORTAL, Blocks.LIGHT
    );

    public enum BuildShape {
        PLANE("Plane"),
        WALL("Wall"),
        LINE("Line"),
        PILLAR("Pillar"),
        CUBE("Cube"),
        FILL("Fill");

        public final String label;

        BuildShape(String label) {
            this.label = label;
        }
    }

    public enum BuildMode {
        PLACE("Place"),
        REPLACE("Replace"),
        ERASE("Erase");

        public final String label;

        BuildMode(String label) {
            this.label = label;
        }
    }

    public static class BuildConfig {
        public BuildShape shape = BuildShape.PLANE;
        public int size = 3;
        public BuildMode mode = BuildMode.PLACE;
        public Block material = null;
        public boolean preview = true;
        public BlockPos fillA = null;
        public BlockPos fillB = null;
    }

    private record Placement(
            ResourceKey<Level> dimension,
            List<BlockPos> positions,
            List<BlockState> previous,
            List<BlockState> placed,
            List<CompoundTag> previousBlockEntities,
            Block material,
            int actualConsumed
    ) {
    }

    /** Last damaging ability that touched a player, used for kill flavour text. */
    public record AbilityHit(UUID killerUuid, String killerName, AbilityKillKind kind, long epochMs) {
    }

    /** A player launched upward whose head might meet a ceiling this window. */
    private record BonkWatch(long startTick, long expiryTick) {
    }

    /**
     * Memoizes the last recursive loadout scan for one player. The snapshot
     * covers every cheap top-level mutation source that can change the count
     * without bumping {@code Inventory.timesChanged} (notably direct
     * {@code Inventory.setItem} calls in tests): slot identities/counts, menu
     * slots/state, cursor stack and worn backpack.
     */
    private static final class LoadoutCacheEntry {
        long tick;
        int timesChanged;
        AbstractContainerMenu menu;
        int menuStateId;
        ItemStack carried;
        int carriedCount;
        ItemStack worn;
        int wornCount;
        ItemStack[] inventoryStacks;
        int[] inventoryCounts;
        Object[] inventoryCustomData;
        Object[] inventoryContainers;
        Object[] inventoryBundles;
        ItemStack[] menuStacks;
        int[] menuCounts;
        Object[] menuCustomData;
        Object[] menuContainers;
        Object[] menuBundles;
        boolean valid;

        boolean matchesMeta(long tick, int timesChanged, AbstractContainerMenu menu,
                            int menuStateId, ItemStack carried, ItemStack worn) {
            return this.tick == tick
                    && this.timesChanged == timesChanged
                    && this.menu == menu
                    && this.menuStateId == menuStateId
                    && this.carried == carried
                    && this.carriedCount == countOf(carried)
                    && this.worn == worn
                    && this.wornCount == countOf(worn);
        }

        boolean matchesContents(Inventory inventory, AbstractContainerMenu menu) {
            int size = inventory.getContainerSize();
            if (inventoryStacks == null || inventoryStacks.length != size) return false;
            for (int i = 0; i < size; i++) {
                ItemStack stack = inventory.getItem(i);
                if (stack != inventoryStacks[i] || stack.getCount() != inventoryCounts[i]
                        || !sameComponents(stack, inventoryCustomData[i],
                                inventoryContainers[i], inventoryBundles[i])) {
                    return false;
                }
            }
            List<Slot> slots = menu == null ? null : menu.slots;
            int slotCount = slots == null ? 0 : slots.size();
            if (menuStacks == null || menuStacks.length != slotCount) return false;
            for (int i = 0; i < slotCount; i++) {
                Slot slot = slots.get(i);
                ItemStack stack = slot == null ? null : slot.getItem();
                if (stack != menuStacks[i] || countOf(stack) != menuCounts[i]
                        || !sameComponents(stack, menuCustomData[i],
                                menuContainers[i], menuBundles[i])) {
                    return false;
                }
            }
            return true;
        }

        void capture(long tick, int timesChanged, AbstractContainerMenu menu,
                     int menuStateId, ItemStack carried, ItemStack worn,
                     Inventory inventory, boolean valid) {
            this.tick = tick;
            this.timesChanged = timesChanged;
            this.menu = menu;
            this.menuStateId = menuStateId;
            this.carried = carried;
            this.carriedCount = countOf(carried);
            this.worn = worn;
            this.wornCount = countOf(worn);
            int size = inventory.getContainerSize();
            if (this.inventoryStacks == null || this.inventoryStacks.length != size) {
                this.inventoryStacks = new ItemStack[size];
                this.inventoryCounts = new int[size];
                this.inventoryCustomData = new Object[size];
                this.inventoryContainers = new Object[size];
                this.inventoryBundles = new Object[size];
            }
            for (int i = 0; i < size; i++) {
                ItemStack stack = inventory.getItem(i);
                this.inventoryStacks[i] = stack;
                this.inventoryCounts[i] = stack.getCount();
                this.inventoryCustomData[i] = componentOf(stack, DataComponents.CUSTOM_DATA);
                this.inventoryContainers[i] = componentOf(stack, DataComponents.CONTAINER);
                this.inventoryBundles[i] = componentOf(stack, DataComponents.BUNDLE_CONTENTS);
            }
            List<Slot> slots = menu == null ? null : menu.slots;
            int slotCount = slots == null ? 0 : slots.size();
            if (this.menuStacks == null || this.menuStacks.length != slotCount) {
                this.menuStacks = new ItemStack[slotCount];
                this.menuCounts = new int[slotCount];
                this.menuCustomData = new Object[slotCount];
                this.menuContainers = new Object[slotCount];
                this.menuBundles = new Object[slotCount];
            }
            for (int i = 0; i < slotCount; i++) {
                Slot slot = slots.get(i);
                ItemStack stack = slot == null ? null : slot.getItem();
                this.menuStacks[i] = stack;
                this.menuCounts[i] = countOf(stack);
                this.menuCustomData[i] = componentOf(stack, DataComponents.CUSTOM_DATA);
                this.menuContainers[i] = componentOf(stack, DataComponents.CONTAINER);
                this.menuBundles[i] = componentOf(stack, DataComponents.BUNDLE_CONTENTS);
            }
            this.valid = valid;
        }

        private static int countOf(ItemStack stack) {
            return stack == null ? 0 : stack.getCount();
        }

        private static Object componentOf(ItemStack stack,
                                          net.minecraft.core.component.DataComponentType<?> type) {
            return stack == null || stack.isEmpty() ? null : stack.get(type);
        }

        private static boolean sameComponents(ItemStack stack, Object customData,
                                              Object container, Object bundle) {
            if (stack == null || stack.isEmpty()) {
                return customData == null && container == null && bundle == null;
            }
            return stack.get(DataComponents.CUSTOM_DATA) == customData
                    && stack.get(DataComponents.CONTAINER) == container
                    && stack.get(DataComponents.BUNDLE_CONTENTS) == bundle;
        }
    }

    // ------------------------------------------------------------------
    // Item creation and lookup
    // ------------------------------------------------------------------

    public ItemStack createRelicStack(RelicType type) {
        return createRelicStack(type, null);
    }

    /**
     * Creates a relic and optionally stamps its first owner immediately, so a
     * /give or quest reward already shows "Forged by" before the next 20-tick
     * inventory sweep. Temporary duel/tourney kit items are never created here.
     */
    public ItemStack createRelicStack(RelicType type, String forgedBy) {
        ItemStack stack = new ItemStack(type.getItem());
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG_RELIC_ID, type.id);
        tag.putString(TAG_INSTANCE_UID, UUID.randomUUID().toString());
        if (forgedBy != null && !forgedBy.isBlank()) {
            tag.putString(RelicPersonality.FORGED_BY_KEY, forgedBy);
        }
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal(type.displayName)
                .withStyle(type.color, ChatFormatting.BOLD));
        // Single shared lore builder: the same lines are baked into the item's
        // registration defaults, so /give and crafted relics can never drift.
        stack.set(DataComponents.LORE, type.defaultLore());
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public ItemStack createShardStack(int count) {
        ItemStack stack = new ItemStack(RelicboundItems.RELIC_SHARD, count);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(TAG_IS_SHARD, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Relic Shard")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Collect " + RelicboundMod.CONFIG.relicShardCraftCost + " and run /relics craft <relic>").withStyle(ChatFormatting.GRAY),
                Component.literal("to forge the relic you actually want!").withStyle(ChatFormatting.GRAY)
        )));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public ItemStack createRelicTokenStack(int count) {
        ItemStack stack = new ItemStack(RelicboundItems.RELIC_SHARD, count);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean(TAG_IS_TOKEN, true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Relic Token")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Use /relics choose <relic> to claim").withStyle(ChatFormatting.GRAY),
                Component.literal("any relic that is still available.").withStyle(ChatFormatting.GRAY)
        )));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public ItemStack createBossTotemStack() {
        ItemStack stack = new ItemStack(RelicboundItems.BOSS_SUMMON_TOTEM);
        CompoundTag tag = new CompoundTag();
        tag.putBoolean("relicbound_boss_summon_totem", true);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("Boss Summon Totem")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
        stack.set(DataComponents.LORE, new ItemLore(List.of(
                Component.literal("Right-click in the Overworld to summon").withStyle(ChatFormatting.GOLD),
                Component.literal("a Boss Raid at your location.").withStyle(ChatFormatting.GOLD),
                Component.literal("Costs " + RelicboundMod.CONFIG.bossTotemShardCost
                        + " Relic Shards (/relics craft totem)").withStyle(ChatFormatting.LIGHT_PURPLE),
                Component.literal("Only usable when no Relicbound event or").withStyle(ChatFormatting.GRAY),
                Component.literal("tournament is active. Per-player cooldown: ")
                        .withStyle(ChatFormatting.GRAY)
                        .append(Component.literal(RelicboundMod.CONFIG.bossTotemCooldownMinutes + "m")
                                .withStyle(ChatFormatting.RED))
        )));
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    /**
     * Vanilla scoreboard-team ally check, so any server team system works
     * automatically. The temporary BLACKOUT nametag-hiding team is not a real
     * alliance, so it must not turn every PvP opponent into an ally. Null-safe
     * because callers can hold stale entity references.
     */
    public boolean isAlly(ServerPlayer sp, Entity target) {
        if (sp == null || target == null) return false;
        if (target == sp) return true;
        var team = sp.getTeam();
        if (team != null && EventManager.BLACKOUT_TEAM.equals(team.getName())) {
            // Preserve real teammates through the synthetic nametag team.
            if (target instanceof ServerPlayer other) {
                return RelicboundMod.EVENTS.sameBlackoutPriorTeam(sp, other);
            }
            return false;
        }
        return sp.isAlliedTo(target);
    }

    /** Captures a real scoreboard-team name for later safety checks (never BLACKOUT). */
    private static String ownerTeamName(ServerPlayer sp) {
        if (sp == null) return null;
        var team = sp.getTeam();
        if (team == null || EventManager.BLACKOUT_TEAM.equals(team.getName())) return null;
        return team.getName();
    }

    public boolean isMythicStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.is(RelicboundItems.MYTHIC_ARCANITE_REAPER)
                || stack.is(RelicboundItems.MYTHIC_PHANTOM_BLADE)
                || stack.is(RelicboundItems.MYTHIC_BLACKHAND)
                || stack.is(RelicboundItems.MYTHIC_SOULREAPER_BOW);
    }

    public net.minecraft.world.item.Item getMythicItem(RelicType base) {
        if (base == null) return null;
        return switch (base) {
            case STORMCALLER_AXE -> RelicboundItems.MYTHIC_ARCANITE_REAPER;
            case PHANTOM_BLADE -> RelicboundItems.MYTHIC_PHANTOM_BLADE;
            case BLOODFANG_MACE -> RelicboundItems.MYTHIC_BLACKHAND;
            case SOULREAPER_BOW -> RelicboundItems.MYTHIC_SOULREAPER_BOW;
            default -> null;
        };
    }

    public String getMythicPerkLine(RelicType base) {
        return base == null ? "" : base.mythicPerkLine();
    }

    public ItemStack createMythicStack(RelicType base, String instanceUid) {
        net.minecraft.world.item.Item item = getMythicItem(base);
        if (item == null) return createRelicStack(base);
        ItemStack stack = new ItemStack(item);
        CompoundTag tag = new CompoundTag();
        tag.putString(TAG_RELIC_ID, base.id);
        tag.putString(TAG_MYTHIC_UID, instanceUid);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        stack.set(DataComponents.CUSTOM_NAME, Component.literal("MYTHIC " + base.displayName)
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD));
        // Reuse the exact Mythic lore builder used by the item registration
        // defaults (overwrites, never appends, so lore cannot duplicate).
        stack.set(DataComponents.LORE, base.mythicLore());
        stack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
        return stack;
    }

    public String getMythicUid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return "";
        return cd.copyTag().getStringOr(TAG_MYTHIC_UID, "");
    }

    /**
     * Writes (or re-writes) the Mythic instance UID on a stack without
     * disturbing any other custom-data key. Used when an admin Creative/OP
     * spawn adopts a Mythic that PacketEvents/an older build handed out
     * without an instance stamp.
     */
    private void stampMythicUid(ItemStack stack, String uid) {
        if (stack == null || stack.isEmpty() || uid == null || uid.isEmpty()) return;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = cd != null ? cd.copyTag() : new CompoundTag();
        tag.putString(TAG_MYTHIC_UID, uid);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /**
     * Keeps one held relic's secret anvil reskin, provenance and kill counters
     * in sync with the live tuning/lore rules.
     *
     * <p>Nothing is written unless the component actually changes, so a
     * 50-player sweep every 20 ticks never dirties inventory slots.</p>
     *
     * @param inMatchOrTourney true while the item is a temporary duel/tourney
     *                         kit copy: it must never be stamped as forged
     */
    public void syncRelicCosmeticsAndLore(ItemStack stack, RelicType rt, boolean mythic,
                                          ServerPlayer owner, boolean inMatchOrTourney) {
        if (stack == null || stack.isEmpty() || rt == null) return;
        // Relics are bound rewards and must never be deleted by vanilla's
        // Curse of Vanishing enchantment (reachable via the durability
        // enchantability tags). Strip only that curse; keep Unbreaking,
        // Mending and every other enchantment intact.
        stripVanishingCurse(stack);
        if (owner == null) return;

        // 1. Secret anvil reskin -> CustomModelData.
        Component customName = stack.get(DataComponents.CUSTOM_NAME);
        String plainName = customName != null ? customName.getString() : null;
        RelicPersonality.ReskinMatch match =
                RelicPersonality.resolveAnvilEasterEgg(rt.id, plainName);
        CustomModelData currentModel = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        if (match != null && match.modelKey() != null) {
            List<String> currentStrings = currentModel != null ? currentModel.strings() : null;
            boolean modelMatches = currentStrings != null
                    && currentStrings.size() == 1
                    && match.modelKey().equals(currentStrings.get(0));
            if (!modelMatches) {
                List<String> wanted = List.of(match.modelKey());
                stack.set(DataComponents.CUSTOM_MODEL_DATA,
                        new CustomModelData(List.of(), List.of(), wanted, List.of()));
            }
        } else if (currentModel != null) {
            stack.remove(DataComponents.CUSTOM_MODEL_DATA);
        }

        // 1b. Terraspark boot reskin: swap only the worn armor asset id. The
        //     Netherite ATTRIBUTE_MODIFIERS component is never touched, so
        //     armor, toughness and knockback resistance stay identical.
        if (rt == RelicType.ZEPHYR_BOOTS) {
            Equippable desiredEquippable = (match != null && "terraspark".equals(match.modelKey()))
                    ? RelicboundItems.equippableBoots(RelicboundItems.TERRASPARK_EQUIPMENT_ASSET)
                    : RelicboundItems.equippableBoots(RelicboundItems.ZEPHYR_EQUIPMENT_ASSET);
            if (!Objects.equals(stack.get(DataComponents.EQUIPPABLE), desiredEquippable)) {
                stack.set(DataComponents.EQUIPPABLE, desiredEquippable);
            }
        }

        // 2. Provenance + living counters.
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        boolean hasTagData = data != null && !data.isEmpty();
        CompoundTag tag = hasTagData ? data.copyTag() : null;
        boolean tagDirty = false;
        String forgedBy = tag != null ? tag.getStringOr(RelicPersonality.FORGED_BY_KEY, "") : "";
        if (!inMatchOrTourney && forgedBy.isBlank()) {
            if (tag == null) tag = new CompoundTag();
            forgedBy = owner.getName().getString();
            tag.putString(RelicPersonality.FORGED_BY_KEY, forgedBy);
            tagDirty = true;
        }
        int pvpKills = tag != null ? Math.max(0, tag.getIntOr(RelicPersonality.PVP_KILLS_KEY, 0)) : 0;
        int stolenCount = tag != null ? Math.max(0, tag.getIntOr(RelicPersonality.STOLEN_COUNT_KEY, 0)) : 0;
        String lastTakenFrom = tag != null ? tag.getStringOr(RelicPersonality.LAST_TAKEN_FROM_KEY, "") : "";

        // 3. Rebuild lore from the single source of truth, inserting the secret
        //    subtitle + provenance directly below flavor/description and above
        //    the tradeoff/footer so the tooltip stays tidy.
        List<Component> base = (mythic ? rt.mythicLore() : rt.defaultLore()).lines();
        int insertAt = base.size();
        for (int i = 0; i < base.size(); i++) {
            if (base.get(i).getString().equals(rt.description)) {
                insertAt = i + 1;
                break;
            }
        }
        List<Component> lore = new ArrayList<>(base.subList(0, insertAt));
        if (match != null && match.subtitle() != null) {
            lore.add(Component.literal(match.subtitle())
                    .withStyle(ChatFormatting.ITALIC, mythic ? ChatFormatting.GOLD : ChatFormatting.AQUA));
        }
        if (!forgedBy.isBlank()) {
            lore.add(Component.literal("Forged by " + forgedBy).withStyle(ChatFormatting.DARK_GRAY));
        }
        if (pvpKills > 0) {
            lore.add(Component.literal("Player Kills: " + pvpKills).withStyle(ChatFormatting.GRAY));
        }
        if (RelicPersonality.isPrideOfPesu(pvpKills)) {
            lore.add(Component.literal("\u2605 Pride of PESU")
                    .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        }
        if (mythic && stolenCount > 0 && !lastTakenFrom.isBlank()) {
            lore.add(Component.literal("Stolen " + stolenCount + "x \u2022 Last taken from " + lastTakenFrom)
                    .withStyle(ChatFormatting.LIGHT_PURPLE));
        }
        lore.addAll(base.subList(insertAt, base.size()));
        ItemLore currentLore = stack.get(DataComponents.LORE);
        if (currentLore == null || !currentLore.lines().equals(lore)) {
            stack.set(DataComponents.LORE, new ItemLore(lore));
        }
        if (tagDirty && tag != null) {
            CustomData rebuiltTag = CustomData.of(tag);
            // Strict idempotency: never dirty the slot when the rebuilt tag is
            // byte-for-byte the same value already on the stack.
            if (!Objects.equals(stack.get(DataComponents.CUSTOM_DATA), rebuiltTag)) {
                stack.set(DataComponents.CUSTOM_DATA, rebuiltTag);
            }
        }
    }

    private static void stripVanishingCurse(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return;
        ItemEnchantments enchanted = stack.getOrDefault(
                DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        if (enchanted.isEmpty()) return;
        boolean hasVanishing = false;
        for (Holder<Enchantment> holder : enchanted.keySet()) {
            if (holder.is(Enchantments.VANISHING_CURSE)) {
                hasVanishing = true;
                break;
            }
        }
        if (!hasVanishing) return;
        ItemEnchantments.Mutable mutable = new ItemEnchantments.Mutable(enchanted);
        mutable.removeIf(holder -> holder.is(Enchantments.VANISHING_CURSE));
        stack.set(DataComponents.ENCHANTMENTS, mutable.toImmutable());
    }

    /**
     * Records the last damaging ability hit on a player. A lethal blow within
     * {@link #ABILITY_HIT_TTL_MS} consumes this to print the rare kill message.
     */
    public void recordAbilityHit(ServerPlayer killer, LivingEntity victim, AbilityKillKind kind) {
        if (killer == null || kind == null) return;
        if (!(victim instanceof ServerPlayer vp)) return;
        if (killer.getUUID().equals(vp.getUUID())) return;
        recentAbilityHits.put(vp.getUUID(), new AbilityHit(
                killer.getUUID(), killer.getName().getString(), kind, System.currentTimeMillis()));
    }

    private AbilityHit consumeAbilityHit(ServerPlayer victim, ServerPlayer killer) {
        if (victim == null || killer == null) return null;
        AbilityHit hit = recentAbilityHits.get(victim.getUUID());
        if (hit == null) return null;
        if (System.currentTimeMillis() - hit.epochMs() > ABILITY_HIT_TTL_MS) {
            recentAbilityHits.remove(victim.getUUID(), hit);
            return null;
        }
        if (!hit.killerUuid().equals(killer.getUUID())) return null;
        recentAbilityHits.remove(victim.getUUID(), hit);
        return hit;
    }

    /** Bumps an item's living PvP counter and returns the new value. */
    private static int bumpPvpKills(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data != null ? data.copyTag() : new CompoundTag();
        int next = Math.max(0, tag.getIntOr(RelicPersonality.PVP_KILLS_KEY, 0)) + 1;
        tag.putInt(RelicPersonality.PVP_KILLS_KEY, next);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return next;
    }

    /** Marks a Mythic handoff (theft/claim/pickup) on the stack itself. */
    private static void markMythicStolen(ItemStack stack, String previousOwner) {
        if (stack == null || stack.isEmpty()
                || previousOwner == null || previousOwner.isBlank()) return;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data != null ? data.copyTag() : new CompoundTag();
        int count = Math.max(0, tag.getIntOr(RelicPersonality.STOLEN_COUNT_KEY, 0)) + 1;
        tag.putInt(RelicPersonality.STOLEN_COUNT_KEY, count);
        tag.putString(RelicPersonality.LAST_TAKEN_FROM_KEY, previousOwner);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    /** First combat relic in hand/offhand, then anywhere in the inventory. */
    private ItemStack activeCombatRelic(ServerPlayer player) {
        RelicType main = getRelicType(player.getMainHandItem());
        if (main != null && main.isCombat) return player.getMainHandItem();
        RelicType off = getRelicType(player.getOffhandItem());
        if (off != null && off.isCombat) return player.getOffhandItem();
        var inv = player.getInventory();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            ItemStack stack = inv.getItem(i);
            RelicType rt = getRelicType(stack);
            if (rt != null && rt.isCombat) return stack;
        }
        return ItemStack.EMPTY;
    }

    /** Writes the first-owner provenance stamp once (never overwrites). */
    private static void stampForgedBy(ItemStack stack, String name) {
        if (stack == null || stack.isEmpty() || name == null || name.isBlank()) return;
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data != null ? data.copyTag() : new CompoundTag();
        if (!tag.getStringOr(RelicPersonality.FORGED_BY_KEY, "").isBlank()) return;
        tag.putString(RelicPersonality.FORGED_BY_KEY, name);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    public String getRelicUid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return "";
        return cd.copyTag().getStringOr(TAG_INSTANCE_UID, "");
    }

    /** Assigns an instance UID to legacy relic stacks that predate the anti-dupe field. */
    public String ensureRelicUid(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return "";
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = cd != null ? cd.copyTag() : new CompoundTag();
        String uid = tag.getStringOr(TAG_INSTANCE_UID, "");
        if (uid.isEmpty()) {
            uid = UUID.randomUUID().toString();
            tag.putString(TAG_INSTANCE_UID, uid);
            stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        }
        return uid;
    }

    /** Re-adopts the server-authoritative UID on a legacy stack (never overwrites it). */
    private void stampRelicUid(ItemStack stack, String uid) {
        if (stack == null || stack.isEmpty() || uid == null || uid.isEmpty()) return;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = cd != null ? cd.copyTag() : new CompoundTag();
        tag.putString(TAG_INSTANCE_UID, uid);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    public ItemStack awardUnclaimedMythic(MinecraftServer server, ServerPlayer winner) {
        RelicboundState state = RelicboundMod.STATE;
        List<RelicType> unclaimed = state.getUnclaimedMythics();
        if (unclaimed.isEmpty()) return ItemStack.EMPTY;
        RelicType chosen = unclaimed.get(new Random().nextInt(unclaimed.size()));
        return giveSpecificMythic(server, winner, chosen);
    }

    public ItemStack giveSpecificMythic(MinecraftServer server, ServerPlayer winner, RelicType base) {
        if (getMythicItem(base) == null) return ItemStack.EMPTY;
        RelicboundState state = RelicboundMod.STATE;
        String uid = UUID.randomUUID().toString();
        long now = System.currentTimeMillis();
        state.mythicOwners.put(base.id, new RelicboundState.MythicRecord(winner.getUUID(), winner.getName().getString(), uid, now));
        mythicIdleWarned.remove(winner.getUUID() + ":" + base.id);
        state.saveNow(server);
        ItemStack stack = createMythicStack(base, uid);
        stampForgedBy(stack, winner.getName().getString());
        if (!winner.getInventory().add(stack)) {
            winner.drop(stack, false);
        }
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[MYTHIC] ").withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
                        .append(Component.literal(winner.getName().getString()).withStyle(ChatFormatting.WHITE, ChatFormatting.BOLD))
                        .append(Component.literal(" claimed the 1-of-1 ").withStyle(ChatFormatting.GOLD))
                        .append(Component.literal("MYTHIC " + base.displayName).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD))
                        .append(Component.literal("!").withStyle(ChatFormatting.GOLD)),
                false
        );
        DiscordEventWebhook.postMythicHolderChange(base.displayName,
                winner.getName().getString(), "Claimed");
        return stack;
    }

    /**
     * Admin /give path for a normal relic. In server-unique mode this must
     * transfer ownership to the new holder in the same operation: creating a
     * fresh stack with a fresh UID while the old {@link RelicboundState.OwnerRecord}
     * still points at the previous copy made the new relic look like a dupe and
     * the anti-dupe sweep confiscated it one second later.
     */
    public ItemStack giveSpecificRelic(MinecraftServer server, ServerPlayer winner, RelicType chosen) {
        if (chosen == null) return ItemStack.EMPTY;
        ItemStack stack = createRelicStack(chosen, winner.getName().getString());
        if (!RelicboundMod.CONFIG.personalRelics && chosen != RelicType.ARCHITECT_SCEPTER) {
            RelicboundMod.STATE.relicOwners.put(chosen.id, new RelicboundState.OwnerRecord(
                    winner.getUUID(), winner.getName().getString(), getRelicUid(stack),
                    System.currentTimeMillis()));
            RelicboundMod.STATE.saveNow(server);
        }
        if (!winner.getInventory().add(stack)) {
            winner.drop(stack, false);
        }
        return stack;
    }

    public String getPrimaryRelicDisplayName(Player player) {
        ItemStack main = player.getMainHandItem();
        RelicType rt = getRelicType(main);
        if (rt != null) return (isMythicStack(main) ? "MYTHIC " : "") + rt.displayName;
        ItemStack off = player.getOffhandItem();
        if (getRelicType(off) == RelicType.SOULREAPER_BOW) {
            return (isMythicStack(off) ? "MYTHIC " : "") + RelicType.SOULREAPER_BOW.displayName;
        }
        rt = getPrimaryRelic(player);
        return rt == null ? "" : rt.displayName;
    }

    public RelicType getRelicType(ItemStack stack) {
        return getRelicType((ItemInstance) stack);
    }

    private RelicType getRelicType(ItemInstance instance) {
        if (instance == null || instance.count() <= 0) return null;
        if (instance.is(RelicboundItems.MYTHIC_ARCANITE_REAPER)) return RelicType.STORMCALLER_AXE;
        if (instance.is(RelicboundItems.MYTHIC_PHANTOM_BLADE)) return RelicType.PHANTOM_BLADE;
        if (instance.is(RelicboundItems.MYTHIC_BLACKHAND)) return RelicType.BLOODFANG_MACE;
        if (instance.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)) return RelicType.SOULREAPER_BOW;
        // Item-identity fallback for stacks that have no relicbound_relic_id tag
        // (vanilla /give, Creative, REI, or an anvil-renamed relic): the
        // registered relic item itself is authoritative.
        RelicType byItem = relicTypeByItem().get(instance.typeHolder().value());
        if (byItem != null) return byItem;
        CustomData cd = instance.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return null;
        CompoundTag tag = cd.copyTag();
        if (!tag.contains(TAG_RELIC_ID)) return null;
        return RelicType.byId(tag.getStringOr(TAG_RELIC_ID, ""));
    }

    private static IdentityHashMap<Item, RelicType> relicTypeByItem() {
        IdentityHashMap<Item, RelicType> map = relicTypeByItem;
        if (map != null) return map;
        synchronized (RelicManager.class) {
            map = relicTypeByItem;
            if (map != null) return map;
            IdentityHashMap<Item, RelicType> built = new IdentityHashMap<>();
            boolean complete = true;
            for (RelicType type : RelicType.values()) {
                Item item = type.getItem();
                if (item == null) {
                    complete = false;
                    continue;
                }
                built.put(item, type);
            }
            // Only publish the cache once RelicboundItems.register() has
            // populated every base relic item.
            if (complete) relicTypeByItem = built;
            return built;
        }
    }

    public boolean isRelicShard(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is(RelicboundItems.RELIC_SHARD)) return true;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return false;
        return cd.copyTag().getBooleanOr(TAG_IS_SHARD, false);
    }

    public boolean isRelicToken(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
        if (cd == null) return false;
        return cd.copyTag().getBooleanOr(TAG_IS_TOKEN, false);
    }

    /**
     * HUD-facing held relic only: main-hand relic, offhand Soulreaper Bow, or
     * worn Zephyr Boots when the main hand is empty. Stored inventory relics
     * never advertise fake ability bars.
     */
    public RelicType getPrimaryRelic(Player player) {
        if (player == null) return null;
        RelicType main = getRelicType(player.getMainHandItem());
        if (main != null) return main;
        RelicType off = getRelicType(player.getOffhandItem());
        if (off == RelicType.SOULREAPER_BOW) return off;
        if (getRelicType(player.getItemBySlot(EquipmentSlot.FEET)) == RelicType.ZEPHYR_BOOTS
                && !holdsWeapon(player.getMainHandItem())) {
            return RelicType.ZEPHYR_BOOTS;
        }
        return null;
    }

    private static boolean holdsWeapon(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        return stack.has(DataComponents.WEAPON)
                || stack.has(DataComponents.PIERCING_WEAPON)
                || stack.has(DataComponents.KINETIC_WEAPON);
    }

    public int getCooldownRemainingSec(ServerPlayer player, String ability) {
        if (ability == null || ability.isEmpty()) return 0;
        String key = player.getUUID() + ":" + ability;
        long now = System.currentTimeMillis();
        return CooldownMath.remainingSeconds(cooldowns.getOrDefault(key, 0L), now);
    }

    /** HUD bar denominator: Mythic variants have shorter cooldowns than the base relic. */
    public int getEffectiveCooldownSec(ServerPlayer player, RelicType rt, boolean ability2) {
        if (rt == null || player == null) return 0;
        ItemStack main = player.getMainHandItem();
        boolean mythic = getRelicType(main) == rt && isMythicStack(main);
        if (!mythic && rt == RelicType.SOULREAPER_BOW && getRelicType(main) == null) {
            ItemStack off = player.getOffhandItem();
            mythic = getRelicType(off) == rt && isMythicStack(off);
        }
        return RelicTuning.abilityCooldown(rt.id, ability2 ? 2 : 1, mythic);
    }

    public int countPlayerRelics(Player player) {
        int[] counts = countRelicsBoth(player);
        return counts[0] + counts[1];
    }

    public int countCombatRelics(Player player) {
        return countRelics(player, true);
    }

    public int countUtilityRelics(Player player) {
        return countRelics(player, false);
    }

    /**
     * Counts every carried relic <b>stack</b>, not every distinct relic type.
     * Counting types let a player carry two Phantom Blades (or a base and a
     * Mythic copy of the same relic) and still pass the 1-combat loadout cap.
     * The scan covers inventory, armor, offhand, cursor, worn backpack and any
     * containers nested inside those stacks.
     */
    private int countRelics(Player player, boolean combat) {
        int[] counts = countRelicsBoth(player);
        return combat ? counts[0] : counts[1];
    }

    /** Single-pass loadout scan: returns {combatCount, utilityCount}. */
    private int[] countRelicsBoth(Player player) {
        int[] combat = {0};
        int[] utility = {0};
        int[] visited = {0, 0};
        var inventory = player.getInventory();
        for (int i = 0; i < inventory.getContainerSize(); i++) {
            collectRelicStacks(inventory.getItem(i), combat, utility, visited, 0);
        }
        // A worn Traveler's Backpack is an attachment, not an inventory slot,
        // so its contents must be counted explicitly or it becomes a second
        // loadout that can hold an extra combat relic.
        collectRelicStacks(BackpackSupport.wornBackpack(player), combat, utility, visited, 0);
        // The cursor stack is also a real (temporary) inventory slot. Open
        // container/crafting-table slots are scanned too so hiding a relic in
        // a chest UI or the 2x2 crafting grid cannot bypass the loadout cap.
        if (player.containerMenu != null) {
            if (player.containerMenu != player.inventoryMenu) {
                if (player.containerMenu.slots != null) {
                    for (Slot slot : player.containerMenu.slots) {
                        if (slot != null && slot.container != inventory) {
                            collectRelicStacks(slot.getItem(), combat, utility, visited, 0);
                        }
                    }
                }
            } else if (player.containerMenu.slots != null) {
                for (int i = 1; i <= 4 && i < player.containerMenu.slots.size(); i++) {
                    Slot slot = player.containerMenu.slots.get(i);
                    if (slot != null) {
                        collectRelicStacks(slot.getItem(), combat, utility, visited, 0);
                    }
                }
            }
            collectRelicStacks(player.containerMenu.getCarried(), combat, utility, visited, 0);
        }
        if (visited[1] != 0) {
            warnScanCap(player, "loadout");
            int failClosed = Math.max(LoadoutRules.MAX_COMBAT, LoadoutRules.MAX_UTILITY) + 1;
            return new int[]{Math.max(combat[0], failClosed), Math.max(utility[0], failClosed)};
        }
        return new int[]{combat[0], utility[0]};
    }

    /**
     * Recursively counts relics in a stack and any containers nested inside it
     * (shulker boxes, bundles), so loadout limits and anti-dupe scans cannot be
     * bypassed by hiding relics one layer down.
     */
    private void collectRelicStacks(ItemStack stack, int[] combat, int[] utility,
                                    int[] visited, int depth) {
        if (stack == null || stack.isEmpty()) return;
        if (!enterRelicScan(visited, depth)) return;
        countRelicType(getRelicType(stack), combat, utility);

        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStackTemplate inner : container.nonEmptyItems()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStackTemplate inner : bundle.items()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
        for (BackpackSupport.ComponentTemplateSlot slot : BackpackSupport.readNonCopy(stack)) {
            for (ItemStackTemplate inner : slot.items()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
    }

    private void collectRelicStacks(ItemStackTemplate template, int[] combat, int[] utility,
                                    int[] visited, int depth) {
        if (template == null) return;
        if (!enterRelicScan(visited, depth)) return;
        countRelicType(getRelicType((ItemInstance) template), combat, utility);

        ItemContainerContents container = template.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStackTemplate inner : container.nonEmptyItems()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
        BundleContents bundle = template.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStackTemplate inner : bundle.items()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
        for (BackpackSupport.ComponentTemplateSlot slot : BackpackSupport.readNonCopy(template)) {
            for (ItemStackTemplate inner : slot.items()) {
                collectRelicStacks(inner, combat, utility, visited, depth + 1);
            }
        }
    }

    private static boolean enterRelicScan(int[] visited, int depth) {
        if (depth > MAX_SCAN_DEPTH) {
            if (visited.length > 1) visited[1] = 1;
            return false;
        }
        if (visited[0] >= MAX_SCAN_STACKS) {
            if (visited.length > 1) visited[1] = 1;
            return false;
        }
        visited[0]++;
        return true;
    }

    private static void countRelicType(RelicType rt, int[] combat, int[] utility) {
        if (rt == null || rt == RelicType.ARCHITECT_SCEPTER) return;
        if (rt.isCombat) combat[0]++;
        if (rt.isUtility) utility[0]++;
    }

    private boolean containsRelic(ItemStack stack, int depth) {
        int[] visited = {0, 0};
        boolean found = containsRelic(stack, depth, visited);
        if (!found && visited[1] != 0) {
            RelicboundMod.LOGGER.warn("[Relics] Ender Chest relic scan hit the {}-stack cap; treating slot as relic-bearing.",
                    MAX_SCAN_STACKS);
            return true;
        }
        return found;
    }

    private boolean containsRelic(ItemStack stack, int depth, int[] visited) {
        if (stack == null || stack.isEmpty()) return false;
        if (!enterRelicScan(visited, depth)) return false;
        if (getRelicType(stack) != null) return true;
        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStackTemplate inner : container.nonEmptyItems()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStackTemplate inner : bundle.items()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        for (BackpackSupport.ComponentTemplateSlot slot : BackpackSupport.readNonCopy(stack)) {
            for (ItemStackTemplate inner : slot.items()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        return false;
    }

    private boolean containsRelic(ItemStackTemplate template, int depth, int[] visited) {
        if (template == null) return false;
        if (!enterRelicScan(visited, depth)) return false;
        if (getRelicType((ItemInstance) template) != null) return true;
        ItemContainerContents container = template.get(DataComponents.CONTAINER);
        if (container != null) {
            for (ItemStackTemplate inner : container.nonEmptyItems()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        BundleContents bundle = template.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            for (ItemStackTemplate inner : bundle.items()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        for (BackpackSupport.ComponentTemplateSlot slot : BackpackSupport.readNonCopy(template)) {
            for (ItemStackTemplate inner : slot.items()) {
                if (containsRelic(inner, depth + 1, visited)) return true;
            }
        }
        return false;
    }

    private void warnScanCap(Player player, String context) {
        if (player == null) return;
        long now = System.currentTimeMillis();
        Long last = lastScanCapWarning.get(player.getUUID());
        if (last != null && now - last < 60_000L) return;
        lastScanCapWarning.put(player.getUUID(), now);
        RelicboundMod.LOGGER.warn("[Relics] {} scan for {} hit the {}-stack cap; failing closed on truncated entries.",
                context, player.getName().getString(), MAX_SCAN_STACKS);
    }

    private static boolean isInTestRange(ServerPlayer player) {
        return player != null && RelicboundMod.TEST_RANGE != null
                && RelicboundMod.TEST_RANGE.isInTestRange(player);
    }

    public boolean isLoadoutValid(Player player) {
        if (player instanceof ServerPlayer sp && isInTestRange(sp)) return true;
        MinecraftServer server = null;
        if (player instanceof ServerPlayer sp) {
            Level level = sp.level();
            server = level == null ? null : level.getServer();
        }
        if (!(player instanceof ServerPlayer) || server == null || !server.isSameThread()) {
            int[] counts = countRelicsBoth(player);
            return LoadoutRules.isValid(counts[0], counts[1]);
        }
        long tick = server.getTickCount();
        UUID id = player.getUUID();
        Inventory inventory = player.getInventory();
        AbstractContainerMenu menu = player.containerMenu;
        int menuStateId = menu == null ? -1 : menu.getStateId();
        int timesChanged = inventory.getTimesChanged();
        ItemStack carried = menu == null ? null : menu.getCarried();
        ItemStack worn = BackpackSupport.wornBackpack(player);
        LoadoutCacheEntry entry = loadoutValidCache.get(id);
        if (entry != null
                && entry.matchesMeta(tick, timesChanged, menu, menuStateId, carried, worn)
                && entry.matchesContents(inventory, menu)) {
            return entry.valid;
        }
        int[] counts = countRelicsBoth(player);
        boolean valid = LoadoutRules.isValid(counts[0], counts[1]);
        if (entry == null) entry = new LoadoutCacheEntry();
        entry.capture(tick, timesChanged, menu, menuStateId, carried, worn, inventory, valid);
        loadoutValidCache.put(id, entry);
        return valid;
    }

    public boolean canUseRelic(ServerPlayer player) {
        if (player == null) return false;
        if (!isLoadoutValid(player)) {
            long now = System.currentTimeMillis();
            Long last = lastLoadoutWarning.get(player.getUUID());
            if (last == null || now - last >= LOADOUT_WARNING_THROTTLE_MS) {
                lastLoadoutWarning.put(player.getUUID(), now);
                sendCombatFeedback(player, Component.literal(
                                "[Relics] Loadout limit: 1 Weapon + 1 Utility. Store or trade extras to activate abilities.")
                        .withStyle(ChatFormatting.RED), FEEDBACK_PRIORITY_ERROR);
            }
            return false;
        }
        if (!isRelicContextAllowed(player)) {
            long now = System.currentTimeMillis();
            Long last = lastContextMessage.get(player.getUUID());
            if (last == null || now - last > 2500L) {
                lastContextMessage.put(player.getUUID(), now);
                sendCombatFeedback(player, Component.literal(
                                "[Relics] This duel/tournament kit does not allow relic abilities.")
                        .withStyle(ChatFormatting.RED), FEEDBACK_PRIORITY_ERROR);
            }
            return false;
        }
        return true;
    }

    /** Side-effect-free variant of {@link #canUseRelic} for damage-pipeline hooks. */
    public boolean canUseRelicQuietly(ServerPlayer player) {
        if (player == null) return false;
        return isLoadoutValid(player) && isRelicContextAllowed(player);
    }

    /**
     * Coalesced action-bar combat feedback: within a ~200 ms window only the
     * highest-priority message (ERROR 3 &gt; ABILITY 2 &gt; PROC 1) is shown.
     */
    public void sendCombatFeedback(ServerPlayer sp, Component msg, int priority) {
        if (sp == null || msg == null) return;
        long now = System.currentTimeMillis();
        boolean[] send = {false};
        recentCombatFeedback.compute(sp.getUUID(), (id, prev) -> {
            if (prev == null || now - prev.windowStartMs() >= COMBAT_FEEDBACK_WINDOW_MS) {
                send[0] = true;
                return new CombatFeedbackWindow(msg, priority, now);
            }
            if (priority > prev.priority()) {
                send[0] = true;
                return new CombatFeedbackWindow(msg, priority, prev.windowStartMs());
            }
            return prev;
        });
        if (send[0]) {
            sp.sendSystemMessage(msg, true);
        }
    }

    /**
     * Relic abilities are restricted to kits that explicitly allow them:
     * own-inventory or relic kits in duels, and the relic/own kit in a PvP
     * tournament. Parkour/Build tournaments keep their normal relic access.
     */
    private boolean isRelicContextAllowed(ServerPlayer player) {
        if (player == null) return true;
        if (ProgressionGuard.isActionLocked(player)) return false;
        if (RelicboundMod.DUELS != null
                && RelicboundMod.DUELS.isParticipant(player.getUUID())) {
            return RelicboundMod.DUELS.shouldPreserveRelicLoadout(player.getUUID());
        }
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())
                && !RelicboundMod.TOURNAMENTS.isRelicUseAllowed()) {
            return false;
        }
        return true;
    }

    private boolean checkCooldown(ServerPlayer player, String ability, int seconds) {
        if (ability == null || ability.isEmpty()) return true;
        String key = player.getUUID() + ":" + ability;
        long now = System.currentTimeMillis();
        int rem = CooldownMath.remainingSeconds(cooldowns.getOrDefault(key, 0L), now);
        if (rem > 0) {
            player.sendSystemMessage(Component.literal("[Relic] Cooldown: " + rem + "s")
                    .withStyle(ChatFormatting.YELLOW), true);
            return false;
        }
        cooldowns.put(key, CooldownMath.expiry(now, seconds));
        return true;
    }

    /** Engine-facing cooldown gate (same map/keys as the HUD bar). */
    public boolean tryAbility(ServerPlayer player, String ability, int seconds) {
        if (isAbilityMuted(player, ability)) {
            player.sendSystemMessage(Component.literal("[Relic] Ability muted.")
                    .withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        return checkCooldown(player, ability, seconds);
    }

    /** Refunds a fraction (0..1) of the remaining cooldown; 1.0 clears it. */
    public void refundAbility(ServerPlayer player, String ability, double fraction) {
        if (ability == null || ability.isEmpty()) return;
        String key = player.getUUID() + ":" + ability;
        // A full refund must delete the entry outright (even a stale, already
        // expired one) so no residual cooldown blocks an immediate retry.
        if (fraction >= 1.0) {
            cooldowns.remove(key);
            return;
        }
        long now = System.currentTimeMillis();
        Long until = cooldowns.get(key);
        if (until == null || until <= now) return;
        cooldowns.put(key, CooldownMath.refund(until, now, fraction));
    }

    /**
     * Refunds a fraction of the remaining cooldown but never shortens it below
     * {@code floorSecs}. Used by abilities that reward a partial reset without
     * allowing chain-spam.
     */
    public void refundAbilityToFloor(ServerPlayer player, String ability, double fraction, double floorSecs) {
        if (ability == null || ability.isEmpty()) return;
        String key = player.getUUID() + ":" + ability;
        long now = System.currentTimeMillis();
        Long until = cooldowns.get(key);
        if (until == null || until <= now) return;
        long refunded = CooldownMath.refund(until, now, Math.max(0.0, Math.min(1.0, fraction)));
        long floorAt = now + (long) (Math.max(0.0, floorSecs) * 1000.0);
        // Never extend an already-shorter cooldown just because of the floor.
        long cappedFloor = Math.min(until, floorAt);
        cooldowns.put(key, Math.max(refunded, cappedFloor));
    }

    /** Temporarily blocks an ability (e.g. a stunned/overdrawn weapon window). */
    public void muteAbility(ServerPlayer player, String ability, long millis) {
        if (player == null || ability == null || ability.isEmpty()) return;
        long until = System.currentTimeMillis() + Math.max(0L, millis);
        mutedAbilities.merge(player.getUUID() + ":" + ability, until, Math::max);
    }

    public boolean isAbilityMuted(ServerPlayer player, String ability) {
        if (player == null || ability == null || ability.isEmpty()) return false;
        String key = player.getUUID() + ":" + ability;
        Long until = mutedAbilities.get(key);
        if (until == null) return false;
        if (until <= System.currentTimeMillis()) {
            mutedAbilities.remove(key, until);
            return false;
        }
        return true;
    }

    /** Extends a live cooldown by {@code extraSecs} (never shortens it). */
    public void addCooldownPenalty(ServerPlayer player, String ability, int extraSecs) {
        if (player == null || ability == null || ability.isEmpty() || extraSecs <= 0) return;
        String key = player.getUUID() + ":" + ability;
        long now = System.currentTimeMillis();
        long base = Math.max(now, cooldowns.getOrDefault(key, 0L));
        cooldowns.put(key, base + extraSecs * 1000L);
    }

    public int countPlayerShards(Player player) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (isRelicShard(s) && !isRelicToken(s)) total += s.getCount();
        }
        return total;
    }

    public int countPlayerTokens(Player player) {
        int total = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack s = player.getInventory().getItem(i);
            if (isRelicToken(s)) total += s.getCount();
        }
        return total;
    }

    public boolean consumePlayerShards(Player player, int needed) {
        return consumeTagged(player, needed, false);
    }

    public boolean consumePlayerTokens(Player player, int needed) {
        return consumeTagged(player, needed, true);
    }

    private boolean consumeTagged(Player player, int needed, boolean token) {
        int have = token ? countPlayerTokens(player) : countPlayerShards(player);
        if (have < needed) return false;
        int remaining = needed;
        for (int i = 0; i < player.getInventory().getContainerSize() && remaining > 0; i++) {
            ItemStack s = player.getInventory().getItem(i);
            boolean matches = token ? isRelicToken(s) : (isRelicShard(s) && !isRelicToken(s));
            if (matches) {
                int take = Math.min(remaining, s.getCount());
                s.shrink(take);
                remaining -= take;
            }
        }
        return true;
    }

    /**
     * Phase 3: boss and event drops no longer roll a random relic. The winner
     * receives a Relic Token and chooses any unclaimed Server Relic with
     * /relics choose &lt;relic&gt;.
     */
    public ItemStack awardUnclaimedRelic(MinecraftServer server, ServerPlayer winner) {
        return awardRelicToken(server, winner);
    }

    public ItemStack awardRelicToken(MinecraftServer server, ServerPlayer winner) {
        RelicboundState state = RelicboundMod.STATE;
        if (!hasRelicAvailable()) return ItemStack.EMPTY;
        ItemStack token = createRelicTokenStack(1);
        if (!winner.getInventory().add(token)) {
            winner.drop(token, false);
        }
        winner.sendSystemMessage(Component.literal("[Relics] You earned a Relic Token! Use /relics choose <relic> to pick any unclaimed Server Relic.")
                .withStyle(ChatFormatting.GOLD));
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[RELICBOUND] ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                        .append(Component.literal(winner.getName().getString()).withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" earned a Relic Token — a Server Relic of their choice!").withStyle(ChatFormatting.YELLOW)),
                false
        );
        return token;
    }

    public boolean hasRelicAvailable() {
        return RelicboundMod.CONFIG.personalRelics || !RelicboundMod.STATE.getUnclaimedRelics().isEmpty();
    }

    /** Relics that can currently be crafted/chosen. Personal mode allows every relic type; Scepter is always per-player. */
    public List<RelicType> getCraftableRelics() {
        if (RelicboundMod.CONFIG.personalRelics) {
            return new ArrayList<>(List.of(RelicType.values()));
        }
        List<RelicType> list = new ArrayList<>(RelicboundMod.STATE.getUnclaimedRelics());
        if (!list.contains(RelicType.ARCHITECT_SCEPTER)) {
            list.add(RelicType.ARCHITECT_SCEPTER);
        }
        return list;
    }

    public boolean craftRelic(MinecraftServer server, ServerPlayer player, RelicType type) {
        RelicboundState state = RelicboundMod.STATE;
        boolean inTestRange = isInTestRange(player);
        if (!inTestRange && type != RelicType.ARCHITECT_SCEPTER
                && !state.areRelicsUnlocked(RelicboundMod.CONFIG)) {
            player.sendSystemMessage(Component.literal("[Relics] Relics are still in grace period ("
                            + state.remainingGraceMinutes(RelicboundMod.CONFIG) + "m left).")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        if (type == null) return false;
        boolean uniqueCheck = !inTestRange
                && !RelicboundMod.CONFIG.personalRelics
                && type != RelicType.ARCHITECT_SCEPTER;
        if (uniqueCheck && state.relicOwners.containsKey(type.id)) {
            player.sendSystemMessage(Component.literal("[Relics] " + type.displayName + " is already claimed. Pick another relic.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        int cost = RelicboundMod.CONFIG.relicShardCraftCost;
        if (!consumePlayerShards(player, cost)) {
            player.sendSystemMessage(Component.literal("[Relics] You need " + cost + " Relic Shards to forge a Relic.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        awardSpecificRelic(server, player, type);
        return true;
    }

    public boolean chooseRelic(MinecraftServer server, ServerPlayer player, RelicType type) {
        RelicboundState state = RelicboundMod.STATE;
        if (type == null) return false;
        if (type != RelicType.ARCHITECT_SCEPTER && !isInTestRange(player)
                && !state.areRelicsUnlocked(RelicboundMod.CONFIG)) {
            player.sendSystemMessage(Component.literal("[Relics] Relics are still in grace period ("
                            + state.remainingGraceMinutes(RelicboundMod.CONFIG)
                            + "m left). Hold your Relic Token until relics unlock!")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        if (countPlayerTokens(player) < 1) {
            player.sendSystemMessage(Component.literal("[Relics] You need a Relic Token to choose a Server Relic.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        boolean uniqueCheck = !isInTestRange(player)
                && !RelicboundMod.CONFIG.personalRelics
                && type != RelicType.ARCHITECT_SCEPTER;
        if (uniqueCheck && state.relicOwners.containsKey(type.id)) {
            player.sendSystemMessage(Component.literal("[Relics] " + type.displayName + " is already claimed. Pick another relic.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        if (!consumePlayerTokens(player, 1)) return false;
        awardSpecificRelic(server, player, type);
        return true;
    }

    public ItemStack awardSpecificRelic(MinecraftServer server, ServerPlayer winner, RelicType chosen) {
        RelicboundState state = RelicboundMod.STATE;
        boolean isScepter = (chosen == RelicType.ARCHITECT_SCEPTER);
        boolean inTestRange = isInTestRange(winner);
        if (!inTestRange && !RelicboundMod.CONFIG.personalRelics && !isScepter
                && state.relicOwners.containsKey(chosen.id)) {
            return ItemStack.EMPTY;
        }
        ItemStack stack = createRelicStack(chosen, winner.getName().getString());
        // Personal mode is not server-unique: writing ownership records there
        // would leave stale entries that look reclaimed if the mode is toggled.
        if (!inTestRange && !isScepter && !RelicboundMod.CONFIG.personalRelics) {
            state.relicOwners.put(chosen.id, new RelicboundState.OwnerRecord(
                    winner.getUUID(), winner.getName().getString(), getRelicUid(stack), System.currentTimeMillis()));
            state.saveNow(server);
        }
        if (!winner.getInventory().add(stack)) {
            winner.drop(stack, false);
        }
        server.getPlayerList().broadcastSystemMessage(
                Component.literal("[RELICBOUND] ").withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD)
                        .append(Component.literal(winner.getName().getString()).withStyle(ChatFormatting.WHITE))
                        .append(Component.literal(" has claimed the ").withStyle(ChatFormatting.YELLOW))
                        .append(Component.literal(chosen.displayName).withStyle(chosen.color, ChatFormatting.BOLD))
                        .append(Component.literal("!").withStyle(ChatFormatting.YELLOW)),
                false
        );
        return stack;
    }

    // ------------------------------------------------------------------
    // Per-tick upkeep
    // ------------------------------------------------------------------

    public void tick(MinecraftServer server) {
        ticking = true;
        try {
            // Drain queued deaths/disconnects BEFORE creating any iterator.
            // A synchronous death event can fire from inside the fissure damage
            // loop; mutating `fissures` there would throw a CME.
            drainPendingCleanup();
            tickInternal(server);
        } finally {
            ticking = false;
        }
    }

    private void tickInternal(MinecraftServer server) {
        long now = System.currentTimeMillis();
        // Reworked weapon visuals, waves, boomerang, javelin, sanctuary, vaults,
        // cinder stacks, soul marks and fissures are all ticked by the engine.
        weapons.tick(server);

        // Easter egg: a launched player can bonk their head on a low ceiling.
        tickCeilingBonks(server);

        // Ability-hit attribution is only alive for 2.5s; prune outside that.
        long nowMs = System.currentTimeMillis();
        recentAbilityHits.entrySet().removeIf(e -> nowMs - e.getValue().epochMs() > ABILITY_HIT_TTL_MS);

        // Throttled Mythic Aura (every 10 ticks = 0.5s, only for max 4 Mythic holders -> zero lag)
        if (server.getTickCount() % 10 == 0) {
            emitMythicAuras(server);
        }

        // Expire status resources.
        bossTotemCooldowns.entrySet().removeIf(e -> now > e.getValue());
        mutedAbilities.entrySet().removeIf(e -> now > e.getValue());
        if (server.getTickCount() % 200 == 0 && !cooldowns.isEmpty()) {
            cooldowns.entrySet().removeIf(e -> e.getValue() == null || e.getValue() <= now);
        }
    }

    /** Starts a 14-tick "might hit the ceiling" window after an upward launch. */
    public void watchCeilingBonk(ServerPlayer sp, long serverTick) {
        if (sp == null) return;
        ceilingBonks.put(sp.getUUID(), new BonkWatch(serverTick, serverTick + CEILING_BONK_WINDOW_TICKS));
    }

    /**
     * Fires the Ceiling Bonk easter egg once, when a tracked player is airborne,
     * no longer rising, and has no headroom.
     *
     * <p>The {@code startTick + 1} grace prevents the launch frame (still
     * standing on the floor, upward velocity not applied yet) from bonking.</p>
     */
    private void tickCeilingBonks(MinecraftServer server) {
        if (ceilingBonks.isEmpty()) return;
        long tick = server.getTickCount();
        Iterator<Map.Entry<UUID, BonkWatch>> it = ceilingBonks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, BonkWatch> entry = it.next();
            BonkWatch watch = entry.getValue();
            if (tick > watch.expiryTick()) {
                it.remove();
                continue;
            }
            ServerPlayer sp = server.getPlayerList().getPlayer(entry.getKey());
            if (sp == null || sp.isDeadOrDying() || sp.isSpectator()) {
                it.remove();
                continue;
            }
            if (tick < watch.startTick() + 1) continue;
            if (sp.onGround() || sp.getDeltaMovement().y > 0.08) continue;
            AABB box = sp.getBoundingBox();
            AABB head = new AABB(box.minX + 0.05, box.maxY + 0.02, box.minZ + 0.05,
                    box.maxX - 0.05, box.maxY + 0.38, box.maxZ - 0.05);
            if (sp.level().noCollision(sp, head)) continue;

            it.remove();
            ServerLevel sl = (ServerLevel) sp.level();
            sl.playSound(null, sp.getX(), sp.getY(), sp.getZ(),
                    SoundEvents.WOODEN_TRAPDOOR_CLOSE, SoundSource.PLAYERS, 0.75f, 0.72f);
            sl.playSound(null, sp.getX(), sp.getY(), sp.getZ(),
                    SoundEvents.ANVIL_PLACE, SoundSource.PLAYERS, 0.30f, 1.75f);
            sl.sendParticles(ParticleTypes.CRIT, sp.getX(), box.maxY + 0.1, sp.getZ(),
                    6, 0.18, 0.04, 0.18, 0.05);
            sp.sendSystemMessage(Component.literal("*bonk*")
                    .withStyle(ChatFormatting.GRAY), true);
        }
    }

    private void emitMythicAuras(MinecraftServer server) {
        double phase = (server.getTickCount() % 80) * (Math.PI * 2.0 / 80.0);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            ItemStack main = p.getMainHandItem();
            ItemStack off = p.getOffhandItem();
            ItemStack mythicStack = isMythicStack(main) ? main : (isMythicStack(off) ? off : ItemStack.EMPTY);
            if (mythicStack.isEmpty()) continue;
            RelicType rt = getRelicType(mythicStack);
            if (rt == null) continue;
            ServerLevel sl = (ServerLevel) p.level();
            double ox = Math.cos(phase) * 0.75;
            double oz = Math.sin(phase) * 0.75;
            if (rt == RelicType.STORMCALLER_AXE) {
                sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.getX() + ox, p.getY() + 0.9, p.getZ() + oz, 2, 0.08, 0.15, 0.08, 0.01);
                sl.sendParticles(ParticleTypes.END_ROD, p.getX() - ox, p.getY() + 1.1, p.getZ() - oz, 1, 0.05, 0.05, 0.05, 0.01);
            } else if (rt == RelicType.PHANTOM_BLADE) {
                // Suppress aura while invisible so stealth is never betrayed!
                if (!p.hasEffect(MobEffects.INVISIBILITY)) {
                    sl.sendParticles(ParticleTypes.PORTAL, p.getX() + ox, p.getY() + 0.8, p.getZ() + oz, 3, 0.12, 0.2, 0.12, 0.05);
                    sl.sendParticles(ParticleTypes.SMOKE, p.getX() - ox, p.getY() + 0.5, p.getZ() - oz, 1, 0.08, 0.1, 0.08, 0.01);
                }
            } else if (rt == RelicType.BLOODFANG_MACE) {
                sl.sendParticles(ParticleTypes.FLAME, p.getX() + ox, p.getY() + 0.7, p.getZ() + oz, 2, 0.1, 0.15, 0.1, 0.01);
                sl.sendParticles(ParticleTypes.LAVA, p.getX() - ox, p.getY() + 0.9, p.getZ() - oz, 1, 0.05, 0.05, 0.05, 0.0);
            } else if (rt == RelicType.SOULREAPER_BOW) {
                sl.sendParticles(ParticleTypes.WITCH, p.getX() + ox, p.getY() + 1.0, p.getZ() + oz, 2, 0.08, 0.15, 0.08, 0.01);
                sl.sendParticles(ParticleTypes.SOUL, p.getX() - ox, p.getY() + 1.0, p.getZ() - oz, 1, 0.06, 0.08, 0.06, 0.01);
            }
        }
    }

    public void tickPlayers(MinecraftServer server) {
        RelicboundState state = RelicboundMod.STATE;
        long now = System.currentTimeMillis();
        long serverTick = server.getTickCount();
        placedBackpackScanBucket = (placedBackpackScanBucket + 1) % 3;
        updateFreshLedgerRecovery(state, now);
        boolean[] dirty = {false};
        // One shared UID ledger per scan: the same relic instance may only exist
        // once across every online player's inventory (including nested containers).
        Set<String> seenUidsThisTick = new HashSet<>();
        // Placed backpacks can sit between two players; scan each one/chunk once.
        Map<ResourceKey<Level>, LongOpenHashSet> scannedBackpacks = new HashMap<>();
        Map<ResourceKey<Level>, LongOpenHashSet> scannedBackpackChunks = new HashMap<>();

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            // The kit editor is a sterile chamber: its preview inventory must
            // never be scanned, stripped or mutated by relic passives/tradeoffs.
            if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isInKitEdit(player)) {
                continue;
            }
            boolean inMatchOrTourney = isInDuelOrTourney(player);
            boolean inTestRange = isInTestRange(player);
            UUID playerId = player.getUUID();

            // Ender Chest and placed-backpack sweeps are expensive; run them on
            // the first tick for a player and then at most once per 60 ticks.
            Long lastWorldScan = lastWorldContainerScanTick.get(playerId);
            boolean scanWorldContainers = serverTick % 60 == 0
                    || lastWorldScan == null || serverTick - lastWorldScan >= 60;
            if (scanWorldContainers) {
                lastWorldContainerScanTick.put(playerId, serverTick);
            }

            // 1. Enforce No Ender Chest storage for Relics — including relics
            // nested inside shulker boxes/bundles. Exclusive sessions use a
            // temporary/vaulted inventory whose Ender Chest sweep can pop live
            // items out of the stored survival inventory, so skip it entirely.
            if (scanWorldContainers && !SessionLock.hasExclusiveSession(player)) {
                var ender = player.getEnderChestInventory();
                for (int i = 0; i < ender.getContainerSize(); i++) {
                    ItemStack s = ender.getItem(i);
                    if (RelicTestRangeManager.isTestItem(s)) {
                        ender.setItem(i, ItemStack.EMPTY);
                        continue;
                    }
                    if (!inTestRange && (getRelicType(s) != null || containsRelic(s, 0))) {
                        ender.setItem(i, ItemStack.EMPTY);
                        if (!player.getInventory().add(s)) {
                            player.drop(s, false);
                        }
                        player.sendSystemMessage(Component.literal("[Relics] Relics cannot be hidden in Ender Chests! Returned to your inventory.")
                                .withStyle(ChatFormatting.RED));
                    }
                }
            }

            if (!inTestRange) {
                // 2. Track live ownership & enforce the anti-dupe fingerprint,
                // strip leaked test items, and sync held-relic cosmetics in one
                // inventory pass. The recursive scan includes shulker boxes,
                // bundles, and Traveler's Backpack components so relics cannot
                // bypass the ledger one layer down.
                // One shared budget per player sweep guards against malformed bundles.
                boolean leakedTestItem = false;
                boolean checkTestItems = RelicboundMod.TEST_RANGE != null;
                int[] visitedStacks = {0, 0};
                boolean[] scanWarned = {false};
                Inventory inventory = player.getInventory();
                int inventorySize = inventory.getContainerSize();
                for (int i = 0; i < inventorySize; i++) {
                    ItemStack invStack = inventory.getItem(i);
                    if (checkTestItems && RelicTestRangeManager.isTestItem(invStack)) {
                        leakedTestItem = true;
                        continue;
                    }
                    int result = scanTopLevelRelicStack(player, invStack, true,
                            seenUidsThisTick, now, dirty, visitedStacks, scanWarned, "inventory");
                    if ((result & BackpackSupport.REMOVE) != 0) {
                        inventory.setItem(i, ItemStack.EMPTY);
                        continue;
                    }
                    // 2c. Secret anvil reskins + provenance/kill lore. Runs after
                    // the anti-dupe pass so a stolen Mythic already carries its new history.
                    RelicType heldType = getRelicType(invStack);
                    if (heldType != null) {
                        syncRelicCosmeticsAndLore(invStack, heldType, isMythicStack(invStack),
                                player, inMatchOrTourney);
                    }
                }

                // Cursor stack is a real temporary inventory slot too.
                if (player.containerMenu != null) {
                    ItemStack carried = player.containerMenu.getCarried();
                    if (checkTestItems && RelicTestRangeManager.isTestItem(carried)) {
                        leakedTestItem = true;
                    } else if (carried != null && !carried.isEmpty()) {
                        int result = scanTopLevelRelicStack(player, carried, true,
                                seenUidsThisTick, now, dirty, visitedStacks, scanWarned, "cursor");
                        if ((result & BackpackSupport.REMOVE) != 0) {
                            player.containerMenu.setCarried(ItemStack.EMPTY);
                        } else {
                            if ((result & BackpackSupport.CHANGED) != 0) {
                                player.containerMenu.setCarried(carried);
                            }
                            ItemStack carriedNow = player.containerMenu.getCarried();
                            RelicType carriedType = getRelicType(carriedNow);
                            if (carriedType != null) {
                                syncRelicCosmeticsAndLore(carriedNow, carriedType,
                                        isMythicStack(carriedNow), player, inMatchOrTourney);
                            }
                        }
                    }
                }

                // Open non-player containers (chests, barrels, hoppers, shulkers,
                // etc. via container menus): scan external slots with owned=false
                // so anti-dupe validation still runs and the recorded owner's
                // last-seen refreshes when they open a chest holding their relic.
                // Skip the player's own inventory slots (already scanned above;
                // rescanning them would look like duplicate-UID copies) and skip
                // crafting/result output slots whose stacks are synthetic copies.
                AbstractContainerMenu openMenu = player.containerMenu;
                if (openMenu != null && openMenu != player.inventoryMenu
                        && openMenu.slots != null) {
                    for (Slot slot : openMenu.slots) {
                        if (slot == null || slot.container == null
                                || slot.container == inventory
                                || slot.isFake()
                                || slot instanceof ResultSlot
                                || slot instanceof FurnaceResultSlot
                                || slot instanceof MerchantResultSlot) {
                            continue;
                        }
                        ItemStack containerStack = slot.getItem();
                        if (containerStack == null || containerStack.isEmpty()) continue;
                        int result = scanTopLevelRelicStack(player, containerStack, false,
                                seenUidsThisTick, now, dirty, visitedStacks, scanWarned,
                                "open container");
                        if ((result & BackpackSupport.REMOVE) != 0) {
                            slot.set(ItemStack.EMPTY);
                        } else if ((result & BackpackSupport.CHANGED) != 0) {
                            slot.set(slot.getItem());
                        }
                    }
                }

                // Any stamped test item that somehow escaped the range is stripped
                // from regular players as defense-in-depth.
                if (leakedTestItem) {
                    ProgressionGuard.beginInventorySwap(playerId);
                    try {
                        RelicboundMod.TEST_RANGE.stripTestItems(player);
                    } finally {
                        ProgressionGuard.endInventorySwap(playerId);
                    }
                }

                // 2b. Worn and placed Traveler's Backpack inventories. Placed backs
                // are limited to loaded chunks around online players (see bridge doc).
                // Everything in the worn backpack belongs to this player, including
                // nested shulkers/bundles. A placed backpack is world storage, so it
                // is validated but never allowed to silently transfer ownership.
                BackpackSupport.ItemVisitor wornVisitor = stack ->
                        scanTopLevelRelicStack(player, stack, true,
                                seenUidsThisTick, now, dirty, visitedStacks, scanWarned, "worn backpack");
                BackpackSupport.scanWorn(player, wornVisitor);
                if (Math.floorMod(player.getUUID().hashCode(), 3) == placedBackpackScanBucket) {
                    BackpackSupport.ItemVisitor placedVisitor = stack ->
                            scanTopLevelRelicStack(player, stack, false,
                                    seenUidsThisTick, now, dirty, visitedStacks, scanWarned, "placed backpack");
                    BackpackSupport.scanPlacedNear(player, scannedBackpacks, scannedBackpackChunks, placedVisitor);
                }
            }

            // 3. Passives (loadout-aware). Test-range copies are exempt from the
            // 1C+1U cap and server-unique ledger checks.
            boolean allowed = inTestRange || isLoadoutValid(player);
            if (allowed) {
                if (getRelicType(player.getMainHandItem()) == RelicType.ARCHITECT_SCEPTER) {
                    player.addEffect(new MobEffectInstance(MobEffects.HASTE, 40, 1, true, false, true));
                    // Keep the ghost preview / GUI in sync even after command changes.
                    syncBuilderState(player);
                }
                if (getRelicType(player.getItemBySlot(EquipmentSlot.FEET)) == RelicType.ZEPHYR_BOOTS) {
                    player.addEffect(new MobEffectInstance(MobEffects.SPEED, ZEPHYR.i("passive_speed_ticks"), 0, true, false, true));
                    // No per-tick resetFallDistance: ALLOW_DAMAGE already cancels all
                    // fall damage (100% immunity) without breaking Mace smash bonuses.
                }
            }
        }

        // 3b. Ownership last-seen timestamps are refreshed only when the
        // owner's actual relic/Mythic stack is observed by the scan above
        // (inventory, worn backpack, placed storage, cursor or open container).
        // Merely logging in with a stashed/unseen relic must not keep it alive.

        // 4a. Mythic Server-Unique inactivity reclaim (ALWAYS active, even when personalRelics = true),
        // plus a proactive once-per-session warning shortly before the reclaim deadline.
        long mythicDayMs = 24L * 3600_000L;
        long maxMythicIdleMs = RelicboundMod.CONFIG.relicInactivityReclaimDays * mythicDayMs;
        long mythicWarnMs = Math.max(1, RelicboundMod.CONFIG.relicInactivityReclaimDays - 3) * mythicDayMs;
        Iterator<Map.Entry<String, RelicboundState.MythicRecord>> mit = state.mythicOwners.entrySet().iterator();
        while (mit.hasNext()) {
            Map.Entry<String, RelicboundState.MythicRecord> entry = mit.next();
            String relicId = entry.getKey();
            RelicboundState.MythicRecord mrec = entry.getValue();
            long idleMs = now - mrec.lastSeenEpochMs;
            if (idleMs > maxMythicIdleMs) {
                RelicType rt = RelicType.byId(relicId);
                if (mrec.uuid != null) mythicIdleWarned.remove(mrec.uuid + ":" + relicId);
                mit.remove();
                dirty[0] = true;
                if (rt != null) {
                    server.getPlayerList().broadcastSystemMessage(
                            Component.literal("[MYTHIC] MYTHIC " + rt.displayName + " has returned to the Mythic Boss / Grand Tournament pool due to owner inactivity!")
                                    .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD),
                            false
                    );
                    DiscordEventWebhook.postMythicHolderChange(rt.displayName,
                            "Mythic pool", "Owner inactivity reclaim");
                }
            } else if (idleMs >= mythicWarnMs && mrec.uuid != null && !mrec.uuid.isBlank()) {
                RelicType rt = RelicType.byId(relicId);
                if (rt != null) {
                    ServerPlayer owner = null;
                    try {
                        owner = server.getPlayerList().getPlayer(UUID.fromString(mrec.uuid));
                    } catch (IllegalArgumentException ignored) {
                    }
                    if (owner != null) {
                        String warnKey = mrec.uuid + ":" + relicId;
                        if (mythicIdleWarned.add(warnKey)) {
                            long idleDays = Math.max(1L, idleMs / mythicDayMs);
                            long daysLeft = Math.max(1L,
                                    (maxMythicIdleMs - idleMs + mythicDayMs - 1) / mythicDayMs);
                            owner.sendSystemMessage(Component.literal("[MYTHIC] Reminder: Your MYTHIC ")
                                    .withStyle(ChatFormatting.GOLD)
                                    .append(Component.literal(rt.displayName).withStyle(ChatFormatting.RED, ChatFormatting.BOLD))
                                    .append(Component.literal(" has not been carried or viewed in a chest for ").withStyle(ChatFormatting.GOLD))
                                    .append(Component.literal(idleDays + "d").withStyle(ChatFormatting.RED))
                                    .append(Component.literal(" and will return to the pool in ").withStyle(ChatFormatting.GOLD))
                                    .append(Component.literal(daysLeft + "d").withStyle(ChatFormatting.RED))
                                    .append(Component.literal(". Hold it or open its chest to keep it active!").withStyle(ChatFormatting.GOLD)),
                                    false);
                        }
                    }
                }
            }
        }

        // 4b. Normal Relic inactivity reclaim (server-unique mode only; personal relics are never reclaimed)
        if (!RelicboundMod.CONFIG.personalRelics) {
            long maxIdleMs = RelicboundMod.CONFIG.relicInactivityReclaimDays * 24L * 3600_000L;
            Iterator<Map.Entry<String, RelicboundState.OwnerRecord>> it = state.relicOwners.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, RelicboundState.OwnerRecord> entry = it.next();
                if (now - entry.getValue().lastSeenEpochMs > maxIdleMs) {
                    RelicType rt = RelicType.byId(entry.getKey());
                    String uid = entry.getValue().instanceUid;
                    if (uid != null && !uid.isEmpty()) {
                        state.reclaimedRelicUids.add(uid);
                    }
                    it.remove();
                    dirty[0] = true;
                    if (rt != null) {
                        server.getPlayerList().broadcastSystemMessage(
                                Component.literal("[Relics] " + rt.displayName + " has returned to the event pool due to owner inactivity.")
                                        .withStyle(ChatFormatting.GRAY),
                                false
                        );
                    }
                }
            }
        }

        if (dirty[0]) {
            // Last-seen heartbeats and reclaim housekeeping are debounced; actual
            // ownership/claim mutations still flush synchronously via saveLedgerNow.
            state.save(server);
        }
    }

    /**
     * A RelicboundState that starts empty with a brand-new world clock is
     * either a fresh world or recovery from a corrupt/deleted state file. In
     * that mode observed Mythics that still carry a valid instance UID are
     * adopted by their holder instead of being treated as forged/reclaimed.
     */
    private void updateFreshLedgerRecovery(RelicboundState state, long now) {
        if (state == null) return;
        boolean emptyLedger = state.relicOwners != null
                && state.mythicOwners != null
                && state.reclaimedRelicUids != null
                && state.relicOwners.isEmpty()
                && state.mythicOwners.isEmpty()
                && state.reclaimedRelicUids.isEmpty();
        boolean newState = state != trackedLedgerState
                || state.worldStartEpochMs != trackedLedgerWorldStart;
        if (newState) {
            trackedLedgerState = state;
            trackedLedgerWorldStart = state.worldStartEpochMs;
            long age = now - state.worldStartEpochMs;
            freshLedgerRecovery = emptyLedger
                    && (state.worldStartEpochMs <= 0 || age <= 10 * 60_000L);
            return;
        }
        if (emptyLedger) {
            long age = now - state.worldStartEpochMs;
            if (state.worldStartEpochMs <= 0 || (age >= -60_000L && age <= 10 * 60_000L)) {
                freshLedgerRecovery = true;
            }
        }
    }

    private int scanTopLevelRelicStack(ServerPlayer player, ItemStack stack, boolean owned,
                                       Set<String> seenUidsThisTick, long now, boolean[] dirty,
                                       int[] visitedStacks, boolean[] warned, String context) {
        if (stack == null || stack.isEmpty()) return 0;
        visitedStacks[1] = 0;
        int result = scanRelicStack(stack, 0, owned,
                (nested, depth, ownedFlag) ->
                        checkRelicStack(player, nested, depth, ownedFlag, seenUidsThisTick, now, dirty),
                visitedStacks);
        if (visitedStacks[1] != 0) {
            if (!warned[0]) {
                warned[0] = true;
                warnScanCap(player, context);
            }
            result |= BackpackSupport.REMOVE;
        }
        return result;
    }

    /**
     * True when last-seen advanced enough to be worth a disk write. Updating it
     * every second but never saving meant a crash could make an active player
     * look days idle; saving every second would hammer the disk instead.
     */
    private static boolean shouldPersistLastSeen(long previous, long now) {
        return previous <= 0 || now - previous >= LAST_SEEN_SAVE_INTERVAL_MS;
    }

    @FunctionalInterface
    private interface RelicStackAction {
        /**
         * Returns {@link BackpackSupport#REMOVE} when the stack must be deleted.
         *
         * @param owned true when the stack is carried by the scanning player
         *              (inventory, nested containers, or worn backpack), so
         *              ownership/last-seen may be updated. False for placed
         *              world storage such as a placed backpack and for open
         *              external container-menu slots.
         */
        int check(ItemStack stack, int depth, boolean owned);
    }

    /**
     * Visits a stack and all containers nested inside it (vanilla shulker
     * containers, bundles, and Traveler's Backpack components). Returns
     * {@link BackpackSupport#REMOVE} when the root itself must be removed and
     * {@link BackpackSupport#CHANGED} when a nested container was rewritten.
     *
     * <p>{@code owned} is propagated to every nested stack so a relic inside a
     * shulker/bundle in the player's own inventory is still theirs, while a
     * relic inside placed world storage stays read-only for ownership.</p>
     */
    private int scanRelicStack(ItemStack stack, int depth, boolean owned, RelicStackAction action) {
        return scanRelicStack(stack, depth, owned, action, new int[]{0, 0});
    }

    private int scanRelicStack(ItemStack stack, int depth, boolean owned, RelicStackAction action,
                               int[] visited) {
        if (stack == null || stack.isEmpty()) return 0;
        if (depth > MAX_SCAN_DEPTH) {
            if (visited.length > 1) visited[1] = 1;
            return 0;
        }
        // Hard per-sweep budget: a malformed recursive bundle must never make
        // one anti-dupe pass walk an unbounded number of stacks. Report the
        // truncation so callers fail closed instead of silently passing.
        if (visited[0] >= MAX_SCAN_STACKS) {
            if (visited.length > 1) visited[1] = 1;
            return 0;
        }
        visited[0]++;
        int result = action.check(stack, depth, owned);
        if ((result & BackpackSupport.REMOVE) != 0) return result;
        if (depth >= MAX_SCAN_DEPTH) {
            if (visited.length > 1) visited[1] = 1;
            return result;
        }

        ItemContainerContents container = stack.get(DataComponents.CONTAINER);
        if (container != null) {
            List<ItemStack> items = new ArrayList<>(container.allItemsCopyStream().toList());
            if (scanNestedList(items, depth + 1, owned, action, true, visited)) {
                stack.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
                result |= BackpackSupport.CHANGED;
            }
        }

        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            List<ItemStack> items = new ArrayList<>(bundle.itemCopyStream().toList());
            // Bundles are ordered by weight, not slot index; removing an entry
            // is correct (leaving an empty stack would still consume weight).
            if (scanNestedList(items, depth + 1, owned, action, false, visited)) {
                stack.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(
                        items.stream().map(ItemStackTemplate::fromNonEmptyStack).toList()));
                result |= BackpackSupport.CHANGED;
            }
        }

        for (BackpackSupport.ComponentSlot slot : BackpackSupport.read(stack)) {
            List<ItemStack> items = new ArrayList<>(slot.items());
            if (scanNestedList(items, depth + 1, owned, action, true, visited)) {
                BackpackSupport.write(stack, slot, items);
                result |= BackpackSupport.CHANGED;
            }
        }
        return result;
    }

    /**
     * @param slotBased true for ItemContainerContents/backpack slots, where a
     *                  removed stack must become an empty slot so later slots
     *                  keep their positions. False for bundles, whose entry
     *                  list must shrink.
     */
    private boolean scanNestedList(List<ItemStack> items, int depth, boolean owned,
                                   RelicStackAction action, boolean slotBased, int[] visited) {
        boolean changed = false;
        ListIterator<ItemStack> it = items.listIterator();
        while (it.hasNext()) {
            int result = scanRelicStack(it.next(), depth, owned, action, visited);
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

    /**
     * Anti-dupe / ownership check for one relic stack.
     *
     * <p>{@code owned} marks a stack the player is actually carrying
     * (inventory or worn backpack, including nested shulkers/bundles). Those
     * stacks may stamp a legacy UID and update ownership/last-seen. A relic in
     * placed world storage or an open container menu slot is validated against
     * the same ledger but never silently transferred to the scanner.</p>
     */
    private int checkRelicStack(ServerPlayer player, ItemStack invStack, int depth, boolean owned,
                                Set<String> seenUidsThisTick, long now, boolean[] dirty) {
        RelicType rt = getRelicType(invStack);
        if (rt == null || rt == RelicType.ARCHITECT_SCEPTER) return 0;

        boolean mythic = isMythicStack(invStack);
        String oldUid = "";
        boolean hadUid = false;
        boolean itemChanged = false;
        String instanceUid;
        if (mythic) {
            instanceUid = getMythicUid(invStack);
        } else {
            oldUid = getRelicUid(invStack);
            hadUid = !oldUid.isEmpty();
            instanceUid = owned ? ensureRelicUid(invStack) : oldUid;
            // A nested legacy relic is a copy of the component value; report
            // the stamp as a change so the container is written back.
            itemChanged = owned && !hadUid;
        }
        if (UidDedupe.isDuplicate(seenUidsThisTick, instanceUid)) {
            RelicboundMod.LOGGER.warn("[AntiDupe] Confiscated duplicate-UID {} from {}",
                    rt.displayName, player.getName().getString());
            player.sendSystemMessage(Component.literal("[Relics] A duplicate "
                    + rt.displayName + " was removed.").withStyle(ChatFormatting.RED));
            dirty[0] = true;
            return BackpackSupport.REMOVE;
        }

        if (mythic) {
            String uid = getMythicUid(invStack);
            RelicboundState.MythicRecord mrec = RelicboundMod.STATE.mythicOwners.get(rt.id);
            boolean stolenMarked = false;
            boolean recoverAdopt = freshLedgerRecovery && isValidInstanceUid(uid);
            if (mrec == null && owned && (canAdoptSpawnedMythic(player) || recoverAdopt)) {
                // Creative /give or admin spawn: adopt the instance into the
                // ledger instead of confiscating it. This is deliberately only
                // allowed when NO record exists. If a record already exists,
                // a missing/different UID is a forged or duplicated Mythic and
                // still falls through to the anti-dupe confiscation below.
                // A freshly recovered/empty ledger likewise adopts observed
                // Survival Mythics that still carry their valid instance UID.
                if (uid.isEmpty()) {
                    uid = UUID.randomUUID().toString();
                    stampMythicUid(invStack, uid);
                }
                RelicboundMod.STATE.mythicOwners.put(rt.id, new RelicboundState.MythicRecord(
                        player.getUUID(), player.getName().getString(), uid, now));
                mythicIdleWarned.remove(player.getUUID() + ":" + rt.id);
                dirty[0] = true;
                saveLedgerNow(player);
                syncRelicCosmeticsAndLore(invStack, rt, true, player, isInDuelOrTourney(player));
                player.sendSystemMessage(Component.literal("[MYTHIC] Adopted the ")
                        .withStyle(ChatFormatting.LIGHT_PURPLE)
                        .append(Component.literal("MYTHIC " + rt.displayName)
                                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD))
                        .append(Component.literal(" you spawned into the server ledger.")
                                .withStyle(ChatFormatting.GRAY)), false);
                DiscordEventWebhook.postMythicHolderChange(rt.displayName,
                        player.getName().getString(), "Adopted");
                return BackpackSupport.CHANGED;
            }
            if (mrec == null || uid.isEmpty() || !uid.equals(mrec.instanceUid)) {
                RelicboundMod.LOGGER.warn("[AntiDupe] Confiscated invalid/reclaimed Mythic {} from {}",
                        rt.displayName, player.getName().getString());
                player.sendSystemMessage(Component.literal("[MYTHIC] An expired or duplicate Mythic "
                        + rt.displayName + " was removed.").withStyle(ChatFormatting.RED));
                return BackpackSupport.REMOVE;
            }
            if (!owned) {
                // The owner may be refreshing a relic they stored in a placed
                // backpack; never reassign it to a different scanner.
                if (player.getUUID().toString().equals(mrec.uuid)) {
                    if (shouldPersistLastSeen(mrec.lastSeenEpochMs, now)) dirty[0] = true;
                    mrec.lastSeenEpochMs = now;
                    mrec.name = player.getName().getString();
                    mythicIdleWarned.remove(mrec.uuid + ":" + rt.id);
                }
                return 0;
            }
            if (mrec.uuid == null || !mrec.uuid.equals(player.getUUID().toString())) {
                String previousOwner = mrec.uuid == null || mrec.uuid.isBlank()
                        ? "" : (mrec.name == null ? "" : mrec.name);
                if (mrec.uuid != null && !mrec.uuid.isBlank()) {
                    mythicIdleWarned.remove(mrec.uuid + ":" + rt.id);
                }
                mythicIdleWarned.remove(player.getUUID() + ":" + rt.id);
                mrec.uuid = player.getUUID().toString();
                mrec.name = player.getName().getString();
                mrec.lastSeenEpochMs = now;
                dirty[0] = true;
                saveLedgerNow(player);
                if (!previousOwner.isBlank()) {
                    markMythicStolen(invStack, previousOwner);
                    syncRelicCosmeticsAndLore(invStack, rt, true, player, isInDuelOrTourney(player));
                    stolenMarked = true;
                }
                player.level().getServer().getPlayerList().broadcastSystemMessage(
                        Component.literal("[MYTHIC] ").withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD)
                                .append(Component.literal(player.getName().getString()).withStyle(ChatFormatting.WHITE))
                                .append(Component.literal(" now holds ").withStyle(ChatFormatting.GOLD))
                                .append(Component.literal("MYTHIC " + rt.displayName).withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD))
                                .append(Component.literal("!").withStyle(ChatFormatting.GOLD)),
                        false
                );
                DiscordEventWebhook.postMythicHolderChange(rt.displayName,
                        player.getName().getString(),
                        previousOwner.isBlank() ? "Claimed" : "Taken from " + previousOwner);
            } else {
                if (shouldPersistLastSeen(mrec.lastSeenEpochMs, now)) dirty[0] = true;
                mrec.lastSeenEpochMs = now;
                mrec.name = player.getName().getString();
                mythicIdleWarned.remove(mrec.uuid + ":" + rt.id);
            }
            return stolenMarked ? BackpackSupport.CHANGED : 0;
        }

        // Personal relics are not server-unique: unlimited copies are legal,
        // so there is nothing to track, anti-dupe, or broadcast. A legacy
        // nested relic still needs its generated UID written back.
        if (RelicboundMod.CONFIG.personalRelics) {
            return itemChanged ? BackpackSupport.CHANGED : 0;
        }

        // A legacy relic in placed world storage has no fingerprint; leave it
        // for the top-level scan after it is taken out.
        if (!owned && instanceUid.isEmpty()) return 0;

        RelicboundState.OwnerRecord rec = RelicboundMod.STATE.relicOwners.get(rt.id);
        if (rec == null) {
            if (UidDedupe.isReclaimed(RelicboundMod.STATE.reclaimedRelicUids, instanceUid)) {
                logReclaimed(player, rt);
                dirty[0] = true;
                return BackpackSupport.REMOVE;
            }
            if (!owned) return 0;
            RelicboundMod.STATE.relicOwners.put(rt.id, new RelicboundState.OwnerRecord(
                    player.getUUID(), player.getName().getString(), instanceUid, now));
            dirty[0] = true;
            saveLedgerNow(player);
        } else if (hadUid
                && rec.instanceUid != null && !rec.instanceUid.isEmpty()
                && !rec.instanceUid.equals(instanceUid)) {
            logDuplicate(player, rt);
            dirty[0] = true;
            return BackpackSupport.REMOVE;
        } else if (RelicboundMod.STATE.reclaimedRelicUids.contains(instanceUid)) {
            logReclaimed(player, rt);
            dirty[0] = true;
            return BackpackSupport.REMOVE;
        } else if (owned) {
            // Migrate legacy records/items. The recorded instance UID is
            // authoritative: a legacy stack that never had one must ADOPT
            // it, never replace it (that would reset the dupe fingerprint).
            if (rec.instanceUid == null || rec.instanceUid.isEmpty()) {
                rec.instanceUid = instanceUid;
                dirty[0] = true;
                saveLedgerNow(player);
            } else if (!hadUid) {
                stampRelicUid(invStack, rec.instanceUid);
                itemChanged = true;
            }
            if (rec.uuid == null || !rec.uuid.equals(player.getUUID().toString())) {
                rec.uuid = player.getUUID().toString();
                rec.name = player.getName().getString();
                rec.lastSeenEpochMs = now;
                dirty[0] = true;
                saveLedgerNow(player);
                player.level().getServer().getPlayerList().broadcastSystemMessage(
                        Component.literal("[Relics] ").withStyle(ChatFormatting.GOLD)
                                .append(Component.literal(player.getName().getString()).withStyle(ChatFormatting.WHITE))
                                .append(Component.literal(" now holds ").withStyle(ChatFormatting.YELLOW))
                                .append(Component.literal(rt.displayName).withStyle(rt.color, ChatFormatting.BOLD))
                                .append(Component.literal("!").withStyle(ChatFormatting.YELLOW)),
                        false);
            } else {
                if (shouldPersistLastSeen(rec.lastSeenEpochMs, now)) dirty[0] = true;
                rec.lastSeenEpochMs = now;
                rec.name = player.getName().getString();
            }
        } else if (player.getUUID().toString().equals(rec.uuid)) {
            // Read-only placed storage: only refresh the recorded owner's
            // last-seen so storing a relic in a backpack cannot cause a
            // false inactivity reclaim.
            if (shouldPersistLastSeen(rec.lastSeenEpochMs, now)) dirty[0] = true;
            rec.lastSeenEpochMs = now;
        }
        return itemChanged ? BackpackSupport.CHANGED : 0;
    }

    /** True only for a canonical UUID instance UID (rejects hand-forged tags). */
    private static boolean isValidInstanceUid(String uid) {
        if (uid == null || uid.isBlank()) return false;
        try {
            return UUID.fromString(uid).toString().equalsIgnoreCase(uid);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static void saveLedgerNow(ServerPlayer player) {
        if (player == null || RelicboundMod.STATE == null) return;
        MinecraftServer server = player.level() == null ? null : player.level().getServer();
        if (server != null) {
            RelicboundMod.STATE.saveNow(server);
        }
    }

    /** Creative or gamemaster (op level 2+) spawned Mythics may be adopted. */
    private static boolean canAdoptSpawnedMythic(ServerPlayer player) {
        if (player == null) return false;
        if (player.isCreative()) return true;
        return player.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    private void logDuplicate(ServerPlayer player, RelicType rt) {
        RelicboundMod.LOGGER.warn("[AntiDupe] Confiscated duplicate {} from {}",
                rt.displayName, player.getName().getString());
        player.sendSystemMessage(Component.literal("[Relics] An expired or duplicate "
                + rt.displayName + " was removed.").withStyle(ChatFormatting.RED));
    }

    private void logReclaimed(ServerPlayer player, RelicType rt) {
        RelicboundMod.LOGGER.warn("[AntiDupe] Confiscated reclaimed {} from {}",
                rt.displayName, player.getName().getString());
        player.sendSystemMessage(Component.literal("[Relics] An expired or duplicate "
                + rt.displayName + " was removed.").withStyle(ChatFormatting.RED));
    }

    private void applyTradeoffs(ServerPlayer player) {
        // Negative stat curses were removed across the whole relic roster. The
        // modifier keys are still written with 0.0 so players who logged out
        // with an old curse have it stripped cleanly on their next tick.
        setModifier(player, Attributes.MAX_HEALTH, "reaper", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        setModifier(player, Attributes.MOVEMENT_SPEED, "blackhand", 0.0,
                AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
        setModifier(player, Attributes.ARMOR, "phantom", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        setModifier(player, Attributes.MAX_HEALTH, "soulreaper", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        setModifier(player, Attributes.ARMOR, "zephyr", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        setModifier(player, Attributes.MAX_HEALTH, "dawnbreaker", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        setModifier(player, Attributes.ARMOR, "whisperwind", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
        // Legacy whisperwind_reach (+0.25 ENTITY_INTERACTION_RANGE) stacked on
        // top of whisperwind.json's range_bonus and made mobs unable to close
        // in. Always strip it, including any older un-prefixed modifier id.
        removeModifier(player, Attributes.ENTITY_INTERACTION_RANGE, "whisperwind_reach");
        AttributeInstance range = player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE);
        if (range != null) {
            range.removeModifier(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "whisperwind_reach"));
        }
        setModifier(player, Attributes.MAX_HEALTH, "blight", 0.0,
                AttributeModifier.Operation.ADD_VALUE);
    }

    /**
     * Immediately strips every {@code relicbound:tradeoff_*} attribute modifier
     * from a player (including {@code whisperwind_reach}).
     *
     * <p>Called before a vault/kit restore so a relic held at the moment of the
     * swap cannot leak its movement/reach/health tradeoff into the restored
     * inventory. The sweep covers the known keys first, then any other
     * {@code tradeoff_*} modifier on a synced attribute for forward safety.</p>
     */
    public void clearTradeoffModifiers(ServerPlayer player) {
        if (player == null) return;

        removeModifier(player, Attributes.MAX_HEALTH, "reaper");
        removeModifier(player, Attributes.MOVEMENT_SPEED, "blackhand");
        removeModifier(player, Attributes.ARMOR, "phantom");
        removeModifier(player, Attributes.MAX_HEALTH, "soulreaper");
        removeModifier(player, Attributes.ARMOR, "zephyr");
        removeModifier(player, Attributes.MAX_HEALTH, "dawnbreaker");
        removeModifier(player, Attributes.ARMOR, "whisperwind");
        removeModifier(player, Attributes.ENTITY_INTERACTION_RANGE, "whisperwind_reach");
        removeModifier(player, Attributes.MAX_HEALTH, "blight");

        // Catch-all: never leave a stamped tradeoff behind, even one added by an
        // older build or a future relic that skipped this explicit list.
        for (AttributeInstance instance : player.getAttributes().getSyncableAttributes()) {
            for (AttributeModifier modifier : instance.getModifiers()) {
                if (isTradeoffModifierId(modifier.id())) {
                    instance.removeModifier(modifier.id());
                }
            }
        }
    }

    /** True only for this mod's {@code tradeoff_*} attribute modifier ids. */
    static boolean isTradeoffModifierId(Identifier id) {
        return id != null
                && RelicboundMod.MOD_ID.equals(id.getNamespace())
                && id.getPath().startsWith("tradeoff_");
    }

    private void removeModifier(ServerPlayer player, Holder<Attribute> attribute, String key) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) return;
        instance.removeModifier(Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "tradeoff_" + key));
    }

    private void setModifier(ServerPlayer player, Holder<Attribute> attribute, String key, double amount,
                             AttributeModifier.Operation operation) {
        AttributeInstance instance = player.getAttribute(attribute);
        if (instance == null) return;
        Identifier id = Identifier.fromNamespaceAndPath(RelicboundMod.MOD_ID, "tradeoff_" + key);
        instance.removeModifier(id);
        if (amount != 0.0) {
            instance.addTransientModifier(new AttributeModifier(id, amount, operation));
        }
    }

    // ------------------------------------------------------------------
    // Combat hooks
    // ------------------------------------------------------------------

    public InteractionResult onAttackEntity(Player attacker, Level level, InteractionHand hand, Entity target) {
        if (level.isClientSide() || !(attacker instanceof ServerPlayer sp)
                || !(target instanceof LivingEntity victim)) {
            return InteractionResult.PASS;
        }
        if (sp.isDeadOrDying() || sp.isSpectator() || hand != InteractionHand.MAIN_HAND) {
            return InteractionResult.PASS;
        }
        if (ProgressionGuard.isActionLocked(sp)) return InteractionResult.PASS;

        ServerLevel attackLevel = (ServerLevel) level;
        // Lingering recovery/vault swing locks must never return FAIL: Better
        // Combat clients interpret that as a ghost-swing / frozen movement.
        // Pass through so vanilla resolves normally, but skip relic passives.
        if (weapons.isActionLocked(sp, attackLevel)
                || weapons.shouldCancelMeleeAttack(sp, attackLevel, victim)) {
            return InteractionResult.PASS;
        }

        // Blackhand fall-damage clamp must happen before BOTH the loadout check
        // and the attack-strength gate: otherwise an invalid loadout (which
        // bypasses the passive path) could still stack Mace smash damage.
        ItemStack mainHand = sp.getMainHandItem();
        if (mainHand.is(RelicboundItems.BLOODFANG_MACE) || mainHand.is(RelicboundItems.MYTHIC_BLACKHAND)) {
            // Vanilla MaceItem.hurtEnemy resets the attacker's Y velocity to
            // +0.01 and postHurtEnemy clears fall distance; exempt the falling
            // smash BEFORE vanilla mutates movement so GrimAC does not flag it.
            if (!sp.onGround() || sp.fallDistance > 1.0f) {
                GrimExemption.grantForMillis(sp, 1000L);
            }
            float fallCap = (float) BLOODFANG.d("fall_cap");
            if (sp.fallDistance > fallCap) sp.fallDistance = fallCap;
            if (sp.getAttackStrengthScale(0.5f) < (float) GLOBAL.d("melee_attack_strength_gate")
                    && sp.fallDistance > (float) BLOODFANG.d("spam_fall_cap")) {
                sp.fallDistance = (float) BLOODFANG.d("spam_fall_cap");
            }
        }

        // Spam-click exploit: melee passives only fire on a near-full charge.
        if (sp.getAttackStrengthScale(0.5f) < (float) GLOBAL.d("melee_attack_strength_gate")) {
            return InteractionResult.PASS;
        }

        RelicType rt = getRelicType(mainHand);
        if (rt == null || !canUseRelic(sp)) return InteractionResult.PASS;
        // Never apply on-hit magic/Weakness/Cinder to teammates or their pets.
        if (isFriendly(sp, victim)) return InteractionResult.PASS;

        ServerLevel sl = (ServerLevel) level;
        boolean wasInvisible = sp.hasEffect(MobEffects.INVISIBILITY);

        // Only dispatch when the shared passive gate is ready; mark it used
        // only when the weapon actually triggers a passive (no wasted gate
        // ticks, no double-hits, no invulnerableTime reset needed).
        if (isSwingGateReady(sp)) {
            if (weapons.onMeleeAttack(sp, sl, victim)) {
                markSwingPassiveUsed(sp);
            }
        }

        // Stealth breaks on attack.
        if (wasInvisible && rt == RelicType.PHANTOM_BLADE) {
            sp.removeEffect(MobEffects.INVISIBILITY);
        }
        return InteractionResult.PASS;
    }

    /** Per-attacker 8-tick (400 ms) gate shared by every melee passive. */
    private boolean isSwingGateReady(ServerPlayer sp) {
        long now = sp.level().getGameTime();
        Long last = lastPassiveProcTick.get(sp.getUUID());
        return last == null || now - last >= GLOBAL.i("melee_passive_gate_ticks");
    }

    /** Consumes the shared melee-passive gate after a weapon actually triggered. */
    private void markSwingPassiveUsed(ServerPlayer sp) {
        lastPassiveProcTick.put(sp.getUUID(), sp.level().getGameTime());
    }

    /**
     * Everything an AoE must never hit: the caster, scoreboard allies, and any
     * owned/tamed pet or mount (including mounts owned by an online ally).
     * Uses the 26.2 {@link OwnableEntity#getOwnerReference()} so the owner UUID
     * is available even while the pet's owner entity is not loaded.
     */
    public boolean isFriendly(ServerPlayer sp, LivingEntity target) {
        if (sp == null || target == null) return false;
        if (target instanceof ServerPlayer other) {
            if (RelicboundMod.DUELS != null
                    && RelicboundMod.DUELS.areAllies(sp.getUUID(), other.getUUID())) {
                return true;
            }
            // Active duel / PvP tournament opponents must never be treated as
            // friendly just because they share an OPAC party or scoreboard team.
            if (areActivePvpOpponents(sp, other)) return false;
        }
        if (isAlly(sp, target)) return true;
        // Optional OPAC party / mutual-ally / claim-trust bridge (soft dependency).
        if (target instanceof ServerPlayer other
                && (OpacPartyCompat.areSameOrAllyParty(sp.level().getServer(),
                        sp.getUUID(), other.getUUID())
                    || OpacPartyCompat.isTrustedOrAllyAssumingNotParty(sp, other))) {
            return true;
        }
        if (!(target instanceof OwnableEntity ownable)) return false;
        EntityReference<LivingEntity> ref = ownable.getOwnerReference();
        if (ref == null) return false;
        UUID ownerId = ref.getUUID();
        if (ownerId == null) return false;
        if (ownerId.equals(sp.getUUID())) return true;
        MinecraftServer server = sp.level().getServer();
        if (server == null) return false;
        ServerPlayer onlineOwner = server.getPlayerList().getPlayer(ownerId);
        // Full friendly check protects OPAC/duel allies' pets and exposes
        // active PvP opponents' pets as legal targets.
        return onlineOwner != null && isFriendly(sp, onlineOwner);
    }

    /**
     * True while both players are live opponents in a duel or PvP tournament
     * and are not declared allies (party/team friendly-fire rules win).
     */
    private boolean areActivePvpOpponents(ServerPlayer sp, ServerPlayer other) {
        if (sp == null || other == null || sp.getUUID().equals(other.getUUID())) return false;
        if (RelicboundMod.DUELS != null
                && RelicboundMod.DUELS.isInMatch(sp.getUUID())
                && RelicboundMod.DUELS.isInMatch(other.getUUID())) {
            return !RelicboundMod.DUELS.areAllies(sp.getUUID(), other.getUUID());
        }
        if (RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isActive()
                && RelicboundMod.TOURNAMENTS.isPvpMode()
                && RelicboundMod.TOURNAMENTS.isParticipant(sp.getUUID())
                && RelicboundMod.TOURNAMENTS.isParticipant(other.getUUID())) {
            return RelicboundMod.DUELS == null
                    || !RelicboundMod.DUELS.areAllies(sp.getUUID(), other.getUUID());
        }
        return false;
    }

    public void triggerZephyrDash(ServerPlayer sp) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return;
        if (sp.isDeadOrDying() || sp.isSpectator()) return;
        if (getRelicType(sp.getItemBySlot(EquipmentSlot.FEET)) != RelicType.ZEPHYR_BOOTS) return;
        if (!canUseRelic(sp)) return;
        // Only a real mid-air dash. Grounded, elytra and creative-flight movement
        // must never be hijacked by the boots (and no tournament cheating).
        if (sp.onGround() || sp.isFallFlying() || sp.getAbilities().flying) return;
        if (!isRelicContextAllowed(sp)) return;
        ServerLevel sl = (ServerLevel) sp.level();
        // Shared 1.5s displacement lockout: a blink/zip/vault owns movement for
        // its window, and the Zephyr dash owns it for the next 1.5s.
        if (weapons.isDisplacementLocked(sp, sl)) return;
        if (!checkCooldown(sp, RelicType.ZEPHYR_BOOTS.ability1CooldownKey, RelicType.ZEPHYR_BOOTS.ability1CooldownSec())) return;
        GrimExemption.grantForMillis(sp, Math.max(RelicboundMod.CONFIG.grimExemptionMillis, 2000L));
        Vec3 look = sp.getLookAngle().normalize().scale(ZEPHYR.d("dash.speed"));
        sp.setDeltaMovement(look.x, Math.max(ZEPHYR.d("dash.min_up"), look.y + ZEPHYR.d("dash.up_bonus")), look.z);
        sp.hurtMarked = true;
        sp.resetFallDistance();
        weapons.notifyZephyrMovement(sp, sl);
        sl.sendParticles(ParticleTypes.CLOUD, sp.getX(), sp.getY() + 0.2, sp.getZ(), 20, 0.4, 0.15, 0.4, 0.12);
        sl.sendParticles(ParticleTypes.GUST, sp.getX(), sp.getY() + 0.2, sp.getZ(), 8, 0.3, 0.1, 0.3, 0.05);
        sl.playSound(null, sp.blockPosition(), SoundEvents.BREEZE_WIND_CHARGE_BURST.value(), SoundSource.PLAYERS, 1.0f, 1.15f);
    }

    public void onEntityKilled(ServerPlayer killer, LivingEntity killed) {
        // Each weapon handler decides whether the kill rewards it (Shadowstep)
        // and clears its own per-victim resources (Cinder, Soul Mark).
        weapons.onEntityKilled(killer, killed);
        // SMP PvP kills (duels/tournaments that cancel the real death call this
        // directly from their round resolution instead).
        if (killed instanceof ServerPlayer victim && !killer.getUUID().equals(victim.getUUID())) {
            boolean inMatch = isInDuelOrTourney(killer) || isInDuelOrTourney(victim);
            onPlayerPvpKill(killer.level().getServer(), killer, victim, inMatch);
        }
    }

    /** True while either player is in a live duel or tournament run. */
    public static boolean isInDuelOrTourney(ServerPlayer player) {
        if (player == null) return false;
        if (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isInMatch(player.getUUID())) return true;
        return RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID());
    }

    /**
     * Turns one genuine player-vs-player kill into attitude: rare ability-kill
     * copy, the clutch callout, and (SMP only) the living PvP kill counter.
     *
     * @param inDuelOrTourney never award permanent kill counts in a duel/tourney
     */
    public void onPlayerPvpKill(MinecraftServer server, ServerPlayer killer,
                                ServerPlayer victim, boolean inDuelOrTourney) {
        if (server == null || killer == null || victim == null) return;
        if (killer.getUUID().equals(victim.getUUID())) return;

        AbilityHit hit = consumeAbilityHit(victim, killer);
        if (hit != null) {
            int variantSeed = ThreadLocalRandom.current().nextInt();
            Component message = Component.literal(RelicPersonality.formatAbilityKillMessage(
                            hit.kind(), victim.getName().getString(), killer.getName().getString(),
                            variantSeed))
                    .withStyle(ChatFormatting.GRAY);
            boolean sent = inDuelOrTourney && RelicboundMod.DUELS != null
                    && RelicboundMod.DUELS.broadcastMatchMessage(killer.getUUID(), message);
            if (!sent) {
                server.getPlayerList().broadcastSystemMessage(message, false);
            }
        }

        if (RelicPersonality.isClutchKill(killer.getHealth())) {
            if (killer.level() instanceof ServerLevel level) {
                level.playSound(null, killer.getX(), killer.getY(), killer.getZ(),
                        SoundEvents.NOTE_BLOCK_BELL, SoundSource.PLAYERS, 0.65f, 1.2f);
            }
            killer.sendSystemMessage(Component.literal("Not even close.")
                    .withStyle(ChatFormatting.GOLD), true);
        }

        if (inDuelOrTourney) return;
        ItemStack relic = activeCombatRelic(killer);
        RelicType weapon = getRelicType(relic);
        if (weapon == null) return;
        int kills = bumpPvpKills(relic);
        syncRelicCosmeticsAndLore(relic, weapon, isMythicStack(relic), killer, false);
        if (kills == RelicPersonality.PRIDE_OF_PESU_THRESHOLD) {
            killer.sendSystemMessage(Component.literal("[Relicbound] Your " + weapon.displayName
                            + " has earned the title: \u2605 Pride of PESU!")
                    .withStyle(ChatFormatting.GOLD), false);
        }
    }

    public void onPlayerDeath(ServerPlayer sp) {
        invalidateLoadoutCache(sp.getUUID());
        lastPassiveProcTick.remove(sp.getUUID());
        ceilingBonks.remove(sp.getUUID());
        // NOTE: recentAbilityHits must survive ALLOW_DEATH long enough for the
        // AFTER_DEATH kill-credit pass to consume the lethal ability tag.
        // The engine defers every handler's collection mutation to tick start.
        weapons.onPlayerDeath(sp);
    }

    /**
     * Login hook: strips legacy negative-stat curse modifiers once per session
     * instead of re-applying nine zeroed modifier operations every tick.
     */
    public void onPlayerJoin(ServerPlayer player) {
        if (player == null) return;
        invalidateLoadoutCache(player.getUUID());
        lastWorldContainerScanTick.remove(player.getUUID());
        applyTradeoffs(player);
    }

    /**
     * Prunes all per-player state on disconnect (wired from the DISCONNECT hook).
     * Only already-expired cooldown entries are dropped so relogging can never
     * clear a live relic cooldown.
     */
    public void clearPlayer(UUID uuid) {
        if (uuid == null) return;
        invalidateLoadoutCache(uuid);
        if (ticking) {
            // Never mutate handler collections from inside an active iteration.
            pendingExitCleanup.add(uuid);
        } else {
            cleanupOnDisconnect(uuid);
        }
    }

    private void drainPendingCleanup() {
        if (!pendingExitCleanup.isEmpty()) {
            for (UUID uuid : new ArrayList<>(pendingExitCleanup)) {
                if (pendingExitCleanup.remove(uuid)) {
                    cleanupOnDisconnect(uuid);
                }
            }
        }
    }

    /**
     * Disconnect hook: clears per-player runtime state and flushes the ledger.
     * It deliberately does not advance ownership last-seen timestamps: only
     * observing the actual relic/Mythic stack during a scan may do that.
     */
    public void onPlayerDisconnect(MinecraftServer server, UUID uuid) {
        clearPlayer(uuid);
        if (server == null || uuid == null || RelicboundMod.STATE == null) return;
        RelicboundMod.STATE.saveNow(server);
    }

    private void invalidateLoadoutCache(UUID uuid) {
        if (uuid != null) loadoutValidCache.remove(uuid);
    }

    private void cleanupOnDisconnect(UUID uuid) {
        invalidateLoadoutCache(uuid);
        undoHistory.remove(uuid);
        redoHistory.remove(uuid);
        buildConfigs.remove(uuid);
        architectActionCooldowns.remove(uuid);
        lastScanCapWarning.remove(uuid);
        lastPassiveProcTick.remove(uuid);
        lastContextMessage.remove(uuid);
        lastLoadoutWarning.remove(uuid);
        lastWorldContainerScanTick.remove(uuid);
        recentCombatFeedback.remove(uuid);
        ceilingBonks.remove(uuid);
        recentAbilityHits.remove(uuid);
        mythicIdleWarned.removeIf(key -> key.startsWith(uuid + ":"));
        mutedAbilities.entrySet().removeIf(e -> e.getKey().startsWith(uuid + ":"));
        weapons.clearPlayer(uuid);
        long now = System.currentTimeMillis();
        String prefix = uuid + ":";
        cooldowns.entrySet().removeIf(e -> e.getKey().startsWith(prefix) && e.getValue() <= now);
    }

    /**
     * Discards every tracked VFX display. Wired from SERVER_STOPPING so no
     * floating ItemDisplay entity can ever be saved into a chunk.
     */
    public void cleanupAllEffects(MinecraftServer server) {
        weapons.cleanupAll(server);
        cooldowns.clear();
        loadoutValidCache.clear();
        // The singleton survives an integrated-server reload in the same JVM;
        // stale undo/build state must not leak into the next world.
        undoHistory.clear();
        redoHistory.clear();
        buildConfigs.clear();
        architectActionCooldowns.clear();
        lastScanCapWarning.clear();
        trackedLedgerState = null;
        trackedLedgerWorldStart = 0L;
        freshLedgerRecovery = false;
        bossTotemCooldowns.clear();
        mutedAbilities.clear();
        lastPassiveProcTick.clear();
        lastContextMessage.clear();
        lastLoadoutWarning.clear();
        lastWorldContainerScanTick.clear();
        mythicIdleWarned.clear();
        placedBackpackScanBucket = 0;
        recentCombatFeedback.clear();
        ceilingBonks.clear();
        recentAbilityHits.clear();
        pendingDeathCleanup.clear();
        pendingExitCleanup.clear();
    }

    /** True while a Whisperwind zip or Molten Vault landing must ignore fall damage. */
    public boolean consumeMoltenVaultFallImmunity(ServerPlayer sp) {
        return weapons.consumeFallImmunity(sp);
    }

    public void onProjectileHit(ServerPlayer shooter, LivingEntity victim,
                                net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow) {
        weapons.onBowProjectileHit(shooter, victim, arrow);
    }

    /**
     * ENTITY_LOAD path for arrows: associates the shooter's draw metadata with
     * the freshly spawned arrow (perfect draw / overdraw windows).
     */
    public void onProjectileSpawned(Entity entity, ServerLevel level) {
        if (entity instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow) {
            SoulreaperBowItem.tagArrowOnSpawn(arrow);
        }
    }

    /** Arrow callback from {@link SoulreaperBowItem#tagArrowOnSpawn}. */
    public void onArrowShot(ServerPlayer shooter,
                            net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow,
                            SoulreaperBowItem.BowShotMeta meta) {
        weapons.onArrowShot(shooter, arrow, meta);
    }

    // ------------------------------------------------------------------
    // Wave 1 shared hooks (delegated to the weapon engine)
    // ------------------------------------------------------------------

    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl,
                                net.minecraft.world.damagesource.DamageSource source, float amount) {
        weapons.onPlayerDamaged(victim, sl, source, amount);
    }

    public float modifyIncomingDamage(ServerPlayer victim, ServerLevel sl,
                                      net.minecraft.world.damagesource.DamageSource source, float amount) {
        return weapons.modifyIncomingDamage(victim, sl, source, amount);
    }

    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                           ServerLevel sl, float amount) {
        return weapons.modifyOutgoingMeleeDamage(attacker, victim, sl, amount);
    }

    public void onDuelElimination(ServerPlayer killer, ServerPlayer victim) {
        weapons.onDuelElimination(killer, victim);
    }

    public boolean onInteractEntity(ServerPlayer sp, ServerLevel sl, Entity target, boolean isAttack) {
        return weapons.onInteractEntity(sp, sl, target, isAttack);
    }

    public boolean isPhasedFromCapture(ServerPlayer sp) {
        return weapons.isPhasedFromCapture(sp);
    }

    public boolean isActionLockedByWeapon(ServerPlayer sp, ServerLevel sl) {
        return weapons.isActionLocked(sp, sl);
    }

    /** True while this player's Blight Scythe boomerang is in flight. */
    public boolean isBlightScytheInFlight(UUID playerId) {
        return weapons.isBlightScytheInFlight(playerId);
    }

    /** Public facade for the shared weapon action-lock state. */
    public boolean isWeaponActionLocked(ServerPlayer player) {
        return player != null && weapons.isActionLocked(player);
    }

    /** Clears every dimension's Architect undo/redo history for one player. */
    public void clearUndoHistory(UUID playerId) {
        if (playerId == null) return;
        undoHistory.remove(playerId);
        redoHistory.remove(playerId);
    }

    /** Snapshots live, unexpired cooldown entries for one player. */
    public Map<String, Long> snapshotCooldowns(UUID playerId) {
        Map<String, Long> snapshot = new HashMap<>();
        if (playerId == null) return snapshot;
        String prefix = playerId + ":";
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : cooldowns.entrySet()) {
            String key = entry.getKey();
            Long until = entry.getValue();
            if (key == null || until == null) continue;
            if (!key.startsWith(prefix) || until <= now) continue;
            snapshot.put(key, until);
        }
        return snapshot;
    }

    /** Restores a cooldown snapshot after dropping any temporary-session cooldowns. */
    public void restoreCooldowns(UUID playerId, Map<String, Long> saved) {
        if (playerId == null) return;
        String prefix = playerId + ":";
        cooldowns.entrySet().removeIf(entry -> {
            String key = entry.getKey();
            return key != null && key.startsWith(prefix);
        });
        if (saved == null || saved.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Map.Entry<String, Long> entry : saved.entrySet()) {
            String key = entry.getKey();
            Long until = entry.getValue();
            if (key == null || until == null || until <= now) continue;
            if (!key.startsWith(prefix)) key = prefix + key;
            cooldowns.put(key, until);
        }
    }

    /** Delegated orphan VFX sweep (ServerEntityEvents.ENTITY_LOAD). */
    public void onEntityLoad(Entity entity, ServerLevel level) {
        weapons.onEntityLoad(entity, level);
    }

    // ------------------------------------------------------------------
    // Right-click item hook
    // ------------------------------------------------------------------

    public InteractionResult onUseItem(Player player, Level level, InteractionHand hand) {
        if (level.isClientSide() || !(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
        if (ProgressionGuard.isActionLocked(sp)) return InteractionResult.FAIL;
        if (sp.isDeadOrDying() || sp.isSpectator()) return InteractionResult.PASS;

        ItemStack used = sp.getItemInHand(hand);
        if (used.is(RelicboundItems.BOSS_SUMMON_TOTEM)) {
            return useBossSummonTotem(sp, used);
        }

        RelicType rt = getRelicType(used);
        if (rt == null) return InteractionResult.PASS;
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (!canUseRelic(sp)) return InteractionResult.PASS;

        // Architect's Scepter uses the R keybind for the radial menu; right-click never opens it.
        if (rt == RelicType.ARCHITECT_SCEPTER) {
            return InteractionResult.CONSUME;
        }

        // All weapon abilities are triggered exclusively via the R keybind (never right-click),
        // so players can freely use offhand shields, torches, food, and bow draw.
        return InteractionResult.PASS;
    }

    private InteractionResult useBossSummonTotem(ServerPlayer sp, ItemStack stack) {
        MinecraftServer server = sp.level().getServer();
        if (server == null) return InteractionResult.PASS;

        if (SessionLock.isProtectedTemporaryInventory(sp)
                || (RelicboundMod.DUELS != null && RelicboundMod.DUELS.isInMatch(sp.getUUID()))) {
            sp.sendSystemMessage(Component.literal(
                            "[Boss Totem] You cannot summon a Boss Raid from a temporary or duel inventory.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        if (!sp.level().dimension().equals(Level.OVERWORLD)) {
            sp.sendSystemMessage(Component.literal("[Boss Totem] The ritual only works in the Overworld.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        if (RelicboundMod.EVENTS.getActiveEvent() != EventManager.EventKind.NONE
                || RelicboundMod.TOURNAMENTS.isActive()) {
            sp.sendSystemMessage(Component.literal("[Boss Totem] A Relicbound event or tournament is already active.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }

        long now = System.currentTimeMillis();
        long readyAt = bossTotemCooldowns.getOrDefault(sp.getUUID(), 0L);
        if (now < readyAt) {
            long remMin = Math.max(1, (readyAt - now + 59_999L) / 60_000L);
            sp.sendSystemMessage(Component.literal("[Boss Totem] Cooldown: " + remMin + "m remaining.")
                    .withStyle(ChatFormatting.YELLOW), true);
            return InteractionResult.FAIL;
        }

        // Arm the cooldown and consume the totem only once the raid actually
        // started; a failed summon must never eat the item or the cooldown.
        RelicboundMod.EVENTS.startSummonedBossRaid(server, sp);
        if (RelicboundMod.EVENTS.getActiveEvent() != EventManager.EventKind.BOSS_RAID) {
            sp.sendSystemMessage(Component.literal("[Boss Totem] The ritual fizzled — no Boss Raid started.")
                    .withStyle(ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        }
        if (!sp.isCreative()) {
            stack.shrink(1);
        }
        bossTotemCooldowns.put(sp.getUUID(), now
                + Math.max(0, RelicboundMod.CONFIG.bossTotemCooldownMinutes) * 60_000L);
        return InteractionResult.CONSUME;
    }

    public int countArrows(ServerPlayer sp) {
        int arrows = 0;
        for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
            ItemStack s = sp.getInventory().getItem(i);
            if (s.is(Items.ARROW)) arrows += s.getCount();
        }
        return arrows;
    }

    public void consumeArrows(ServerPlayer sp, int needed) {
        int remaining = needed;
        for (int i = 0; i < sp.getInventory().getContainerSize() && remaining > 0; i++) {
            ItemStack s = sp.getInventory().getItem(i);
            if (s.is(Items.ARROW)) {
                int take = Math.min(remaining, s.getCount());
                s.shrink(take);
                remaining -= take;
            }
        }
    }

    // ------------------------------------------------------------------
    // Forgeheart: tree felling + auto-smelting
    // ------------------------------------------------------------------

    /** Reads a vanilla enchantment level from a stack's ENCHANTMENTS component. */
    private static int getEnchantLevel(ItemStack stack, ResourceKey<Enchantment> key) {
        if (stack == null || stack.isEmpty()) return 0;
        ItemEnchantments ench = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (Holder<Enchantment> holder : ench.keySet()) {
            if (holder.is(key)) return ench.getLevel(holder);
        }
        return 0;
    }

    /** Called from Fabric's BEFORE event. Returning false cancels the vanilla break. */
    public boolean onBlockBreakBefore(Level level, Player player, BlockPos pos, BlockState state, BlockEntity be) {
        if (level.isClientSide() || !(player instanceof ServerPlayer sp)) return true;
        if (sp.isShiftKeyDown() || sp.isCreative()) return true;
        if (getRelicType(sp.getMainHandItem()) != RelicType.FORGEHEART) return true;
        if (!state.is(BlockTags.MINEABLE_WITH_PICKAXE)) return true;
        boolean copperOre = state.is(BlockTags.COPPER_ORES);
        boolean netherGoldOre = state.is(Blocks.NETHER_GOLD_ORE);
        boolean commonOre = copperOre || netherGoldOre
                || state.is(BlockTags.IRON_ORES)
                || state.is(BlockTags.GOLD_ORES);
        if (!commonOre) return true;
        if (!canForgeheartModify(sp, level, pos)) return true;
        if (!canUseRelic(sp)) return true;

        ItemStack tool = sp.getMainHandItem();
        // Silk Touch must win: auto-smelting would destroy the intact ore block
        // the player explicitly enchanted their pick for.
        if (getEnchantLevel(tool, Enchantments.SILK_TOUCH) > 0) return true;

        ItemStack input = new ItemStack(state.getBlock().asItem());
        if (input.isEmpty()) return true;
        var recipe = level.getServer().getRecipeManager().getRecipeFor(
                RecipeType.SMELTING, new SingleRecipeInput(input), level);
        ItemStack result;
        if (copperOre) {
            // Copper ore's base drop is 2..5; auto-smelt turns each into a
            // Copper Ingot, then Fortune scales that base count.
            result = new ItemStack(Items.COPPER_INGOT, 2 + level.getRandom().nextInt(4));
        } else if (netherGoldOre) {
            // Nether gold ore drops 2..6 Gold Nuggets, never full Gold Ingots.
            result = new ItemStack(Items.GOLD_NUGGET, 2 + level.getRandom().nextInt(5));
        } else {
            if (recipe.isEmpty()) return true;
            result = recipe.get().value().assemble(new SingleRecipeInput(input));
            if (result.isEmpty()) return true;
        }

        // Fortune III must still pay out on auto-smelted ores instead of being
        // silently ignored. Mirror vanilla's ore drop formula.
        int fortuneLevel = getEnchantLevel(tool, Enchantments.FORTUNE);
        int multiplier = 1;
        if (fortuneLevel > 0) {
            int bonus = Math.max(0, level.getRandom().nextInt(fortuneLevel + 2) - 1);
            multiplier = bonus + 1;
        }
        if (multiplier > 1) {
            result.setCount(Math.min(result.getMaxStackSize(), result.getCount() * multiplier));
        }

        level.destroyBlock(pos, false, sp);
        Block.popResource(level, pos, result.copy());
        tool.mineBlock(level, state, pos, sp);
        sp.awardStat(Stats.BLOCK_MINED.get(state.getBlock()));
        int xp = recipe.isPresent() ? Math.max(1, (int) recipe.get().value().experience()) : 1;
        sp.giveExperiencePoints(xp);
        level.playSound(null, pos, SoundEvents.FURNACE_FIRE_CRACKLE, SoundSource.BLOCKS, 0.8f, 1.0f);
        return false;
    }

    /** Called from Fabric's AFTER event. Fells connected logs when a tree is detected. */
    public void onBlockBreakAfter(Level level, Player player, BlockPos pos, BlockState state, BlockEntity be) {
        if (level.isClientSide() || !(player instanceof ServerPlayer sp)) return;
        if (sp.isShiftKeyDown() || sp.isCreative()) return;
        if (getRelicType(sp.getMainHandItem()) != RelicType.FORGEHEART) return;
        if (!state.is(BlockTags.LOGS)) return;
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        if (path.endsWith("_wood") || path.endsWith("_hyphae")) return;
        if (!canUseRelic(sp)) return;

        Set<BlockPos> logs = collectConnectedLogs(level, pos, state.getBlock());
        if (logs.isEmpty()) return;
        if (!hasLeavesNear(level, pos, logs)) return;

        ItemStack tool = sp.getMainHandItem();
        List<BlockPos> ordered = new ArrayList<>(logs);
        ordered.sort(Comparator.comparingInt((BlockPos p) -> p.getY()).reversed());
        int felled = 0;
        // OPAC claim access is chunk-scoped: cache it across the whole tree so
        // a tall jungle tree performs one claim check per touched chunk.
        Long2BooleanOpenHashMap opacChunkCache = new Long2BooleanOpenHashMap();
        for (BlockPos log : ordered) {
            if (tool.isEmpty()) break;
            // Every secondary felled log must still pass claim/duel/test-range/
            // tournament/event protection and vanilla interaction checks.
            if (!canForgeheartModify(sp, level, log, opacChunkCache)) continue;
            if (level.destroyBlock(log, true, sp)) {
                felled++;
                if (!sp.isCreative()) {
                    tool.hurtAndBreak(1, (ServerLevel) level, sp,
                            item -> sp.onEquippedItemBroken(item, EquipmentSlot.MAINHAND));
                }
            }
        }
        if (felled > 0) {
            level.playSound(null, pos, SoundEvents.WOOD_BREAK, SoundSource.BLOCKS, 0.9f, 0.8f);
            sp.sendSystemMessage(Component.literal("[Forgeheart] Felled " + felled + " logs.")
                    .withStyle(ChatFormatting.YELLOW), true);
        }
    }

    /** Shared block-modification guard for Forgeheart's primary and secondary logs. */
    private boolean canForgeheartModify(ServerPlayer sp, Level level, BlockPos pos) {
        return canForgeheartModify(sp, level, pos, null);
    }

    private boolean canForgeheartModify(ServerPlayer sp, Level level, BlockPos pos,
                                        Long2BooleanOpenHashMap opacChunkCache) {
        if (sp == null || level == null || pos == null) return false;
        if (!level.isLoaded(pos)) return false;
        ServerLevel sl = level instanceof ServerLevel serverLevel
                ? serverLevel
                : (sp.level() instanceof ServerLevel playerLevel ? playerLevel : null);
        if (sl == null) return false;
        if (!opacCanModifyBlock(sp, sl, pos, opacChunkCache)) return false;
        if (RelicboundMod.DUELS != null && !RelicboundMod.DUELS.canModifyBlock(sp, pos)) return false;
        if (RelicboundMod.TEST_RANGE != null && !RelicboundMod.TEST_RANGE.isAllowedBlockEdit(sp, pos)) {
            return false;
        }
        if (RelicboundMod.TOURNAMENTS != null && !RelicboundMod.TOURNAMENTS.canModifyBlock(sp, pos)) {
            return false;
        }
        if (RelicboundMod.EVENTS != null && RelicboundMod.EVENTS.isProtectedEventBlock(pos)) {
            return false;
        }
        return level.mayInteract(sp, pos);
    }

    /** Chunk-scoped OPAC wrapper: claims are chunk-level, so batch loops reuse one result per chunk. */
    private static boolean opacCanModifyBlock(ServerPlayer sp, ServerLevel level, BlockPos pos,
                                              Long2BooleanOpenHashMap chunkCache) {
        if (chunkCache == null) return OpacPartyCompat.canModifyBlock(sp, level, pos);
        long key = ChunkPos.pack(pos);
        if (chunkCache.containsKey(key)) return chunkCache.get(key);
        boolean allowed = OpacPartyCompat.canModifyBlock(sp, level, pos);
        chunkCache.put(key, allowed);
        return allowed;
    }

    private Set<BlockPos> collectConnectedLogs(Level level, BlockPos origin, Block originBlock) {
        Set<BlockPos> logs = new LinkedHashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        queue.add(origin.immutable());
        double scanRadius = FORGE.d("tree_scan_radius");
        double maxDistSq = scanRadius * scanRadius;
        int maxLogs = Math.max(1, FORGE.i("max_fell_logs"));
        while (!queue.isEmpty() && logs.size() < maxLogs) {
            BlockPos current = queue.removeFirst();
            for (Direction dir : Direction.values()) {
                BlockPos next = current.relative(dir);
                if (logs.contains(next)) continue;
                if (next.distSqr(origin) > maxDistSq) continue;
                if (!level.isLoaded(next)) continue;
                BlockState nextState = level.getBlockState(next);
                if (nextState.getBlock() != originBlock || !nextState.is(BlockTags.LOGS)) continue;
                if (logs.add(next.immutable())) {
                    queue.add(next.immutable());
                }
            }
        }
        return logs;
    }

    /**
     * Requires at least four natural (non-persistent) leaves connected to the
     * felled log cluster or its canopy above. Player-placed persistent leaves
     * and leaves scattered through a huge cube can no longer satisfy tree felling.
     */
    private boolean hasLeavesNear(Level level, BlockPos origin, Set<BlockPos> logs) {
        if (logs.isEmpty()) return false;
        int minX = origin.getX(), maxX = origin.getX();
        int minY = origin.getY(), maxY = origin.getY();
        int minZ = origin.getZ(), maxZ = origin.getZ();
        List<BlockPos> cluster = new ArrayList<>(logs.size() + 1);
        cluster.add(origin.immutable());
        for (BlockPos log : logs) {
            cluster.add(log);
            minX = Math.min(minX, log.getX());
            maxX = Math.max(maxX, log.getX());
            minY = Math.min(minY, log.getY());
            maxY = Math.max(maxY, log.getY());
            minZ = Math.min(minZ, log.getZ());
            maxZ = Math.max(maxZ, log.getZ());
        }
        final int canopyRadius = 3;
        final int scanPadding = 4;
        int x0 = minX - scanPadding, x1 = maxX + scanPadding;
        int z0 = minZ - scanPadding, z1 = maxZ + scanPadding;
        int y0 = Math.max(level.getMinY(), minY - 2);
        int y1 = Math.min(level.getMaxY(), maxY + 5);

        Set<BlockPos> naturalLeaves = new HashSet<>();
        for (BlockPos p : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
            BlockState leafState = level.getBlockState(p);
            if (!isNaturalLeaf(leafState)) continue;
            naturalLeaves.add(p.immutable());
        }
        if (naturalLeaves.size() < 4) return false;

        // Flood-fill through connected natural leaves from seeds attached to
        // (or directly above/beside) the log cluster, counting the canopy.
        // Non-persistent leaves detached from the cluster/canopy never seed.
        Set<BlockPos> reached = new HashSet<>();
        Deque<BlockPos> queue = new ArrayDeque<>();
        for (BlockPos leaf : naturalLeaves) {
            if (isLeafSeed(leaf, cluster, canopyRadius)) queue.add(leaf);
        }
        while (!queue.isEmpty()) {
            BlockPos current = queue.removeFirst();
            if (!reached.add(current)) continue;
            if (reached.size() >= 4) return true;
            for (Direction dir : Direction.values()) {
                BlockPos next = current.relative(dir);
                if (naturalLeaves.contains(next) && !reached.contains(next)) {
                    queue.add(next);
                }
            }
        }
        return reached.size() >= 4;
    }

    private static boolean isNaturalLeaf(BlockState state) {
        if (state == null || !state.is(BlockTags.LEAVES)) return false;
        if (state.hasProperty(LeavesBlock.PERSISTENT)) {
            return !state.getValue(LeavesBlock.PERSISTENT);
        }
        return true;
    }

    private static boolean isLeafSeed(BlockPos leaf, List<BlockPos> cluster, int radius) {
        for (BlockPos ref : cluster) {
            int manhattan = Math.abs(leaf.getX() - ref.getX())
                    + Math.abs(leaf.getY() - ref.getY())
                    + Math.abs(leaf.getZ() - ref.getZ());
            if (manhattan <= 1) return true;
            int dx = Math.abs(leaf.getX() - ref.getX());
            int dz = Math.abs(leaf.getZ() - ref.getZ());
            int dy = leaf.getY() - ref.getY();
            // Canopy above/beside the felled cluster (bounded radius).
            if (dx <= radius && dz <= radius && dy >= 0 && dy <= 4) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Architect's Scepter
    // ------------------------------------------------------------------

    public InteractionResult onUseBlock(Player player, Level level, InteractionHand hand, BlockHitResult hit) {
        if (level.isClientSide() || !(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
        if (ProgressionGuard.isActionLocked(sp)) return InteractionResult.FAIL;

        // While the Scepter is in the main hand, never let a block in the offhand
        // place itself on right-click. Building blocks in the offhand are the
        // Scepter's material source, not a second placement.
        if (hand == InteractionHand.OFF_HAND
                && getRelicType(sp.getMainHandItem()) == RelicType.ARCHITECT_SCEPTER) {
            return InteractionResult.SUCCESS;
        }

        if (getRelicType(sp.getItemInHand(hand)) != RelicType.ARCHITECT_SCEPTER) return InteractionResult.PASS;
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (!canUseRelic(sp)) return InteractionResult.PASS;

        ServerLevel sl = (ServerLevel) level;
        BlockPos clicked = hit.getBlockPos();
        // The clicked block itself must pass every protection/reach/lifecycle
        // check before the Scepter performs any preview or placement.
        if (!canBuildAt(sp, sl, clicked, true)) {
            if (isSkyArenaBuildBlocked(sp, sl, clicked)) notifySkyArenaBlocked(sp);
            return InteractionResult.CONSUME;
        }

        String dbKey = sp.getUUID() + ":architect_db";
        long nowMs = System.currentTimeMillis();
        if (nowMs < cooldowns.getOrDefault(dbKey, 0L)) return InteractionResult.CONSUME;
        cooldowns.put(dbKey, nowMs + MAX_BUILD_COOLDOWN_MS);

        BuildConfig c = config(sp);
        Direction face = hit.getDirection();
        BlockPos center = c.mode == BuildMode.PLACE ? clicked.relative(face) : clicked;

        if (c.shape == BuildShape.FILL) {
            // Fill corners are the blocks you actually click. Using the face-adjacent
            // position shifted the whole region (and added a block) whenever the two
            // clicks had different faces.
            handleFill(sp, sl, clicked, face, hand, hit);
            syncBuilderState(sp);
            return InteractionResult.SUCCESS;
        }

        List<BlockPos> targets = computeTargets(sp, center, face, c);
        if (targets.isEmpty()) {
            sp.sendSystemMessage(Component.literal("[Architect] No valid targets for " + c.shape.label + ".")
                    .withStyle(ChatFormatting.GRAY), true);
            syncBuilderState(sp);
            return InteractionResult.CONSUME;
        }
        boolean ok = placeTargets(sp, sl, targets, face, hand, hit, c);
        syncBuilderState(sp);
        return ok ? InteractionResult.SUCCESS : InteractionResult.CONSUME;
    }

    private void handleFill(ServerPlayer sp, ServerLevel level, BlockPos corner, Direction face,
                            InteractionHand hand, BlockHitResult hit) {
        BuildConfig c = config(sp);
        // Fill corners are set by clicking; every corner click must pass the
        // unified build guard (claims, duel/tournament plots, event terrain,
        // reach, lifecycle, forbidden fluid/fire states).
        if (!canBuildAt(sp, level, corner, true)) {
            if (isSkyArenaBuildBlocked(sp, level, corner)) {
                notifySkyArenaBlocked(sp);
            } else {
                sp.sendSystemMessage(Component.literal("[Architect] You cannot build on that block.")
                        .withStyle(ChatFormatting.RED), true);
            }
            return;
        }
        if (c.fillA != null && c.fillB != null
                && (!canBuildAt(sp, level, c.fillA, true) || !canBuildAt(sp, level, c.fillB, true))) {
            if (isSkyArenaBuildBlocked(sp, level, c.fillA) || isSkyArenaBuildBlocked(sp, level, c.fillB)) {
                notifySkyArenaBlocked(sp);
            } else {
                sp.sendSystemMessage(Component.literal("[Architect] Fill corners are no longer valid.")
                        .withStyle(ChatFormatting.RED), true);
            }
            return;
        }
        if (c.fillA == null) {
            c.fillA = corner.immutable();
            previewBox(level, c.fillA, c.fillA, ParticleTypes.END_ROD);
            sp.sendSystemMessage(Component.literal("[Architect] Corner A set at " + fmt(c.fillA)
                    + ". Right-click corner B.").withStyle(ChatFormatting.AQUA), true);
            return;
        }
        if (c.fillB == null) {
            long volume = volume(c.fillA, corner);
            int max = RelicboundMod.CONFIG.builderMaxFillBlocks;
            if (volume > max) {
                sp.sendSystemMessage(Component.literal("[Architect] Fill is " + volume + " blocks (max " + max + "). Pick a smaller area.")
                        .withStyle(ChatFormatting.RED), true);
                return;
            }
            c.fillB = corner.immutable();
            previewBox(level, c.fillA, c.fillB, ParticleTypes.END_ROD);
            sp.sendSystemMessage(Component.literal("[Architect] Preview: " + volume
                    + " blocks. Right-click again to confirm, or press R and click Clear Fill.")
                    .withStyle(ChatFormatting.AQUA), true);
            return;
        }

        List<BlockPos> targets = new ArrayList<>();
        for (BlockPos p : BlockPos.betweenClosed(c.fillA, c.fillB)) {
            targets.add(p.immutable());
        }
        BlockPos a = c.fillA;
        BlockPos b = c.fillB;
        c.fillA = null;
        c.fillB = null;
        boolean ok = placeTargets(sp, level, targets, face, hand, hit, c);
        if (ok) {
            sp.sendSystemMessage(Component.literal("[Architect] Filled " + fmt(a) + " -> " + fmt(b) + ".")
                    .withStyle(ChatFormatting.AQUA), true);
        }
    }

    private List<BlockPos> computeTargets(ServerPlayer sp, BlockPos center, Direction face, BuildConfig c) {
        LinkedHashSet<BlockPos> out = new LinkedHashSet<>();
        int half = c.size / 2;
        switch (c.shape) {
            case PLANE -> {
                if (face.getAxis() == Direction.Axis.Y) {
                    // Clicking a top/bottom face: centered horizontal square.
                    for (int a = -half; a <= half; a++) {
                        for (int b = -half; b <= half; b++) {
                            out.add(center.offset(a, 0, b));
                        }
                    }
                } else {
                    // Clicking a side face: latch onto that edge and extend a horizontal
                    // floating surface outward (so floors/bridges can be built off edges).
                    Direction perp = face.getClockWise();
                    for (int forward = 0; forward < c.size; forward++) {
                        for (int side = -half; side <= half; side++) {
                            out.add(center.relative(face, forward).relative(perp, side));
                        }
                    }
                }
            }
            case WALL -> {
                Direction dir = sp.getDirection();
                for (int a = -half; a <= half; a++) {
                    for (int b = -half; b <= half; b++) {
                        BlockPos p = dir.getAxis() == Direction.Axis.Z
                                ? center.offset(a, b, 0)
                                : center.offset(0, b, a);
                        out.add(p);
                    }
                }
            }
            case LINE -> {
                // Extend outward from horizontal side faces (so bridging backwards works!)
                Direction dir = face.getAxis().isHorizontal() ? face : sp.getDirection();
                for (int i = 0; i < c.size; i++) out.add(center.relative(dir, i));
            }
            case PILLAR -> {
                for (int i = 0; i < c.size; i++) out.add(center.above(i));
            }
            case CUBE -> {
                for (int x = -half; x <= half; x++) {
                    for (int y = -half; y <= half; y++) {
                        for (int z = -half; z <= half; z++) {
                            out.add(center.offset(x, y, z));
                        }
                    }
                }
            }
            case FILL -> {
            }
        }
        return new ArrayList<>(out);
    }

    private boolean placeTargets(ServerPlayer sp, ServerLevel level, List<BlockPos> rawTargets,
                                 Direction face, InteractionHand hand, BlockHitResult hit, BuildConfig c) {
        Block material = c.mode == BuildMode.ERASE ? null : selectedBuildBlock(sp);
        if (c.mode != BuildMode.ERASE && (material == null || isForbiddenMaterial(material))) {
            sp.sendSystemMessage(Component.literal("[Architect] Hold building blocks in your offhand or middle-click a block to pick material.")
                    .withStyle(ChatFormatting.GOLD), true);
            return false;
        }

        int max = c.shape == BuildShape.FILL
                ? RelicboundMod.CONFIG.builderMaxFillBlocks
                : RelicboundMod.CONFIG.builderMaxBlocks;
        if (rawTargets.size() > max) {
            rawTargets = new ArrayList<>(rawTargets.subList(0, max));
            sp.sendSystemMessage(Component.literal("[Architect] Capped at " + max + " blocks for this action.")
                    .withStyle(ChatFormatting.YELLOW), true);
        }

        ItemStack materialStack = material != null ? new ItemStack(material.asItem()) : ItemStack.EMPTY;
        BlockPlaceContext baseContext = new BlockPlaceContext(sp, hand, materialStack, hit);

        List<BlockPos> positions = new ArrayList<>();
        List<BlockState> previous = new ArrayList<>();
        List<BlockState> placedStates = new ArrayList<>();
        List<CompoundTag> previousBlockEntities = new ArrayList<>();
        int consumed = 0;
        boolean skyArenaBlocked = false;

        if (sp != null && level != null) {
            if (!playerCanBuild(sp)) {
                sp.sendSystemMessage(Component.literal("[Architect] No room to build there (or you're out of blocks).")
                        .withStyle(ChatFormatting.GRAY), true);
                return false;
            }
            double reach = RelicboundMod.CONFIG.builderReach;
            double reachSq = reach * reach;
            Vec3 eyePos = sp.getEyePosition();
            Long2BooleanOpenHashMap opacChunkCache = new Long2BooleanOpenHashMap();
            List<LivingEntity> placementBlockers = c.mode == BuildMode.PLACE
                    ? collectPlacementBlockers(level, rawTargets) : null;
            for (BlockPos target : rawTargets) {
                if (target == null) continue;
                if (!level.isInWorldBounds(target) || !level.isLoaded(target)) continue;
                if (isSkyArenaBuildBlocked(sp, level, target)) {
                    skyArenaBlocked = true;
                    continue;
                }
                BlockState old = level.getBlockState(target);
                if (!canApplyBuildAt(sp, level, target, c.mode, old, opacChunkCache,
                        placementBlockers, eyePos, reachSq)) continue;
                BlockEntity oldBe = level.getBlockEntity(target);
                CompoundTag oldTag = oldBe != null ? oldBe.saveWithFullMetadata(level.registryAccess()) : null;

                BlockState placeState;
                if (c.mode == BuildMode.ERASE) {
                    placeState = Blocks.AIR.defaultBlockState();
                } else {
                    BlockPlaceContext ctx = BlockPlaceContext.at(baseContext, target, face);
                    placeState = material.getStateForPlacement(ctx);
                    if (placeState == null) placeState = material.defaultBlockState();
                    if (!placeState.canSurvive(level, target)) continue;
                    if (!sp.isCreative()) {
                        if (!consumeBlock(sp, material)) break;
                        consumed++;
                    }
                }

                if (!level.setBlock(target, placeState, 3)) {
                    if (c.mode != BuildMode.ERASE && !sp.isCreative()) {
                        giveBlockBack(sp, material);
                        consumed--;
                    }
                    continue;
                }
                BlockPos placedPos = target.immutable();
                positions.add(placedPos);
                previous.add(old);
                placedStates.add(placeState);
                previousBlockEntities.add(oldTag);
                if (c.mode != BuildMode.ERASE) {
                    if (RelicboundMod.QUESTS != null) RelicboundMod.QUESTS.onBlockPlaced(sp, placedPos);
                    if (RelicboundMod.DUELS != null) RelicboundMod.DUELS.onBlockPlaced(sp, placedPos);
                }
            }
        }

        if (positions.isEmpty()) {
            if (skyArenaBlocked) {
                notifySkyArenaBlocked(sp);
            } else {
                sp.sendSystemMessage(Component.literal("[Architect] No room to build there (or you're out of blocks).")
                        .withStyle(ChatFormatting.GRAY), true);
            }
            return false;
        }
        if (skyArenaBlocked) notifySkyArenaBlocked(sp);

        pushUndo(sp, new Placement(level.dimension(), positions, previous, placedStates,
                previousBlockEntities, material, consumed));
        clearRedo(sp);

        Block soundBlock = material != null ? material : Blocks.AIR;
        level.playSound(null, positions.get(0), soundBlock.defaultBlockState().getSoundType().getPlaceSound(),
                SoundSource.BLOCKS, 0.9f, 1.05f);

        ParticleOptions particle = c.mode == BuildMode.ERASE ? ParticleTypes.SMOKE : ParticleTypes.HAPPY_VILLAGER;
        for (BlockPos p : positions) {
            if (sp.getRandom().nextInt(3) == 0) {
                level.sendParticles(particle, p.getX() + 0.5, p.getY() + 0.7, p.getZ() + 0.5,
                        2, 0.25, 0.25, 0.25, 0.0);
            }
        }
        if (c.preview) {
            previewBox(level, positions.get(0), positions.get(positions.size() - 1), ParticleTypes.END_ROD);
        }

        int remaining = material != null && !sp.isCreative() ? countBlocks(sp, material) : -1;
        String suffix = remaining < 0 ? "" : " (" + remaining + " left)";
        sp.sendSystemMessage(Component.literal("[Architect] " + c.shape.label + " " + c.size + " | "
                + c.mode.label + " — " + positions.size() + " block(s)" + suffix)
                .withStyle(ChatFormatting.AQUA), true);
        return true;
    }

    /**
     * Unified Scepter build guard applied to the clicked block, every target
     * position, fill corners, undo and redo.
     */
    private boolean playerCanBuild(ServerPlayer sp) {
        if (sp == null) return false;
        if (ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isSpectator() || sp.isDeadOrDying()) return false;
        if (sp.gameMode.getGameModeForPlayer() == GameType.ADVENTURE) return false;
        return canUseRelic(sp);
    }

    /**
     * Reserved Overworld sky arena footprint around the configured arena centre,
     * plus the DuelArenaPool sky-slot corridor. The Scepter must not place or
     * modify blocks here outside an active Build Challenge plot or a
     * Creative/gamemaster bypass.
     */
    private static boolean isReservedSkyArenaZone(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !Level.OVERWORLD.equals(level.dimension())) return false;
        if (pos.getY() >= RelicboundMod.CONFIG.arenaY - 12
                && Math.abs(pos.getX() - RelicboundMod.CONFIG.arenaX) <= 192
                && Math.abs(pos.getZ() - RelicboundMod.CONFIG.arenaZ) <= 192) {
            return true;
        }
        return isInDuelSkySlotCorridor(pos);
    }

    /**
     * Duel sky slots live at (1024 + slot*256, 1024) through slot 7, pasted
     * around Y=220..260 (largest built-in arena is 85x43x84). Keep a margin
     * of 96 blocks around each origin and protect the whole corridor floor.
     */
    private static boolean isInDuelSkySlotCorridor(BlockPos pos) {
        if (pos == null) return false;
        if (pos.getY() < 200) return false;
        int minX = DuelArenaPool.SLOT_OFFSET_X - 96;
        int maxX = DuelArenaPool.SLOT_OFFSET_X
                + (DuelArenaPool.MAX_SLOTS - 1) * DuelArenaPool.SLOT_STRIDE_X + 96;
        int minZ = DuelArenaPool.SLOT_OFFSET_Z - 96;
        int maxZ = DuelArenaPool.SLOT_OFFSET_Z + 96;
        return pos.getX() >= minX && pos.getX() <= maxX
                && pos.getZ() >= minZ && pos.getZ() <= maxZ;
    }

    private static boolean canBypassSkyArenaProtection(ServerPlayer sp) {
        if (sp == null) return false;
        if (sp.isCreative()) return true;
        if (sp.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER)) return true;
        return ProgressionGuard.isInBuildChallenge(sp.getUUID());
    }

    private static boolean isSkyArenaBuildBlocked(ServerPlayer sp, ServerLevel level, BlockPos pos) {
        return isReservedSkyArenaZone(level, pos) && !canBypassSkyArenaProtection(sp);
    }

    private static void notifySkyArenaBlocked(ServerPlayer sp) {
        if (sp == null) return;
        sp.sendSystemMessage(Component.literal(
                        "[Architect] The sky arena and duel sky slots are protected — building here is only allowed in an active Build Challenge or Creative/gamemaster mode.")
                .withStyle(ChatFormatting.RED), true);
    }

    private boolean canBuildAt(ServerPlayer sp, ServerLevel level, BlockPos pos, boolean checkReach) {
        if (sp == null || level == null || pos == null) return false;
        if (!playerCanBuild(sp)) return false;
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) return false;
        BlockState state = level.getBlockState(pos);
        return canBuildTarget(sp, level, pos, checkReach, state, null, null, -1.0);
    }

    private boolean canBuildTarget(ServerPlayer sp, ServerLevel level, BlockPos pos,
                                   boolean checkReach, BlockState state,
                                   Long2BooleanOpenHashMap opacChunkCache,
                                   Vec3 eyePos, double reachSq) {
        if (!level.isInWorldBounds(pos) || !level.isLoaded(pos)) return false;
        if (isSkyArenaBuildBlocked(sp, level, pos)) return false;
        if (!opacCanModifyBlock(sp, level, pos, opacChunkCache)) return false;
        if (RelicboundMod.DUELS != null && !RelicboundMod.DUELS.canModifyBlock(sp, pos)) return false;
        if (RelicboundMod.TEST_RANGE != null
                && !RelicboundMod.TEST_RANGE.isAllowedBlockEdit(sp, pos)) return false;
        if (RelicboundMod.TOURNAMENTS != null
                && !RelicboundMod.TOURNAMENTS.canModifyBlock(sp, pos)) return false;
        if (RelicboundMod.EVENTS != null && RelicboundMod.EVENTS.isProtectedEventBlock(pos)) return false;
        if (!level.mayInteract(sp, pos)) return false;
        if (isForbiddenMaterial(state.getBlock())) return false;
        if (checkReach) {
            double reachSqEffective = reachSq >= 0.0
                    ? reachSq
                    : RelicboundMod.CONFIG.builderReach * RelicboundMod.CONFIG.builderReach;
            Vec3 eye = eyePos != null ? eyePos : sp.getEyePosition();
            if (eye.distanceToSqr(Vec3.atCenterOf(pos)) > reachSqEffective) return false;
        }
        return true;
    }

    /** Shared canBuildAt plus the mode-specific placement/erase constraints. */
    private boolean canApplyBuildAt(ServerPlayer sp, ServerLevel level, BlockPos pos, BuildMode mode,
                                    BlockState state, Long2BooleanOpenHashMap opacChunkCache,
                                    List<LivingEntity> placementBlockers,
                                    Vec3 eyePos, double reachSq) {
        if (!canBuildTarget(sp, level, pos, true, state, opacChunkCache, eyePos, reachSq)) {
            return false;
        }
        // Never let Erase/Replace quietly wipe a block entity (chests, shulkers,
        // beacons, spawners, signs...).
        if (mode != BuildMode.PLACE
                && (level.getBlockEntity(pos) != null || state.hasBlockEntity())) return false;
        if (mode == BuildMode.PLACE && !state.canBeReplaced()) return false;
        if (mode == BuildMode.ERASE && state.isAir()) return false;
        if (mode == BuildMode.PLACE) {
            if (placementBlockedByLiving(level, pos, placementBlockers)) return false;
        }
        return true;
    }

    private static List<LivingEntity> collectPlacementBlockers(ServerLevel level, List<BlockPos> targets) {
        if (level == null || targets == null || targets.isEmpty()) return null;
        int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxY = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        boolean any = false;
        for (BlockPos pos : targets) {
            if (pos == null) continue;
            any = true;
            minX = Math.min(minX, pos.getX());
            minY = Math.min(minY, pos.getY());
            minZ = Math.min(minZ, pos.getZ());
            maxX = Math.max(maxX, pos.getX());
            maxY = Math.max(maxY, pos.getY());
            maxZ = Math.max(maxZ, pos.getZ());
        }
        if (!any) return null;
        double volume = (maxX - minX + 1.0) * (maxY - minY + 1.0) * (maxZ - minZ + 1.0);
        if (volume > Math.max(4096.0, targets.size() * 16.0)) return null;
        AABB union = new AABB(minX, minY, minZ, maxX + 1.0, maxY + 1.0, maxZ + 1.0);
        return level.getEntitiesOfClass(LivingEntity.class, union, LivingEntity::isAlive);
    }

    private static boolean placementBlockedByLiving(ServerLevel level, BlockPos pos,
                                                    List<LivingEntity> placementBlockers) {
        AABB box = new AABB(pos).deflate(0.05);
        if (placementBlockers != null) {
            for (LivingEntity entity : placementBlockers) {
                if (entity != null && entity.isAlive() && entity.getBoundingBox().intersects(box)) {
                    return true;
                }
            }
            return false;
        }
        return !level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive).isEmpty();
    }

    private boolean isBlacklisted(Block block) {
        return BLACKLIST.contains(block);
    }

    /** Materials the Scepter must never place, pick, or erase. */
    private boolean isForbiddenMaterial(Block block) {
        if (block == null) return true;
        if (isBlacklisted(block)
                || block == Blocks.WATER
                || block == Blocks.LAVA
                || block == Blocks.FIRE
                || block == Blocks.SOUL_FIRE) {
            return true;
        }
        // Reject every block-entity-bearing block (chests, shulkers, furnaces,
        // hoppers, barrels, beacons, spawners, skulls, signs, waystones, etc.)
        // and multi-block halves that would leave orphaned halves behind.
        if (block.defaultBlockState().hasBlockEntity()) return true;
        if (block instanceof DoorBlock
                || block instanceof BedBlock
                || block instanceof DoublePlantBlock
                || block instanceof TallFlowerBlock) {
            return true;
        }
        // Placing a Traveler's Backpack block through the Scepter would lose
        // its stored contents (and can be used to stage a tournament stash).
        Identifier blockId = BuiltInRegistries.BLOCK.getKey(block);
        return blockId != null && "travelersbackpack".equals(blockId.getNamespace());
    }

    private Block selectedBuildBlock(ServerPlayer sp) {
        BuildConfig c = config(sp);
        if (c.material != null) return isForbiddenMaterial(c.material) ? null : c.material;
        ItemStack offhand = sp.getOffhandItem();
        if (offhand.getItem() instanceof BlockItem blockItem && !isForbiddenMaterial(blockItem.getBlock())) {
            return blockItem.getBlock();
        }
        for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
            ItemStack stack = sp.getInventory().getItem(i);
            if (stack.getItem() instanceof BlockItem blockItem && !isForbiddenMaterial(blockItem.getBlock())) {
                return blockItem.getBlock();
            }
        }
        return null;
    }

    private int countBlocks(ServerPlayer sp, Block block) {
        int total = 0;
        // getContainerSize() already includes the offhand slot (index 40).
        for (int i = 0; i < sp.getInventory().getContainerSize(); i++) {
            ItemStack stack = sp.getInventory().getItem(i);
            if (stack.getItem() instanceof BlockItem bi && bi.getBlock() == block) total += stack.getCount();
        }
        return total;
    }

    private boolean consumeBlock(ServerPlayer sp, Block block) {
        return consumeBlocks(sp, block, 1);
    }

    private boolean consumeBlocks(ServerPlayer sp, Block block, int count) {
        if (sp.isCreative()) return true;
        if (countBlocks(sp, block) < count) return false;
        int remaining = count;
        for (int i = 0; i < sp.getInventory().getContainerSize() && remaining > 0; i++) {
            ItemStack stack = sp.getInventory().getItem(i);
            if (stack.getItem() instanceof BlockItem bi && bi.getBlock() == block) {
                int take = Math.min(remaining, stack.getCount());
                stack.shrink(take);
                remaining -= take;
            }
        }
        return remaining == 0;
    }

    private void giveBlockBack(ServerPlayer sp, Block block) {
        refundBlocks(sp, block, 1);
    }

    /**
     * Refunds block items in legal stack-size chunks (never constructs an
     * oversized ItemStack above the 26.2 component/codec stack cap).
     */
    private void refundBlocks(ServerPlayer sp, Block block, int count) {
        if (sp == null || block == null || count <= 0) return;
        ItemStack template = new ItemStack(block.asItem());
        if (template.isEmpty()) return;
        int maxStack = Math.max(1, template.getItem().getDefaultMaxStackSize());
        int remaining = count;
        while (remaining > 0) {
            int take = Math.min(remaining, maxStack);
            ItemStack refund = new ItemStack(block.asItem(), take);
            if (!sp.getInventory().add(refund)) sp.drop(refund, false);
            remaining -= take;
        }
    }

    private Deque<Placement> historyStack(Map<UUID, Map<ResourceKey<Level>, Deque<Placement>>> root,
                                          ServerPlayer sp) {
        Map<ResourceKey<Level>, Deque<Placement>> dimensions = root.get(sp.getUUID());
        if (dimensions == null) return null;
        return dimensions.get(sp.level().dimension());
    }

    private void pushUndo(ServerPlayer sp, Placement placement) {
        Deque<Placement> stack = undoHistory
                .computeIfAbsent(sp.getUUID(), k -> new HashMap<>())
                .computeIfAbsent(placement.dimension(), k -> new ArrayDeque<>());
        stack.push(placement);
        while (stack.size() > MAX_UNDO_STEPS) stack.removeLast();
    }

    private void clearRedo(ServerPlayer sp) {
        Map<ResourceKey<Level>, Deque<Placement>> dimensions = redoHistory.get(sp.getUUID());
        if (dimensions == null) return;
        Deque<Placement> stack = dimensions.get(sp.level().dimension());
        if (stack != null) stack.clear();
    }

    public boolean undo(ServerPlayer sp) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isDeadOrDying() || sp.isSpectator()
                || sp.gameMode.getGameModeForPlayer() == GameType.ADVENTURE
                || !canUseRelic(sp)) return false;
        Deque<Placement> stack = historyStack(undoHistory, sp);
        if (stack == null || stack.isEmpty()) {
            sp.sendSystemMessage(Component.literal("[Architect] Nothing to undo.").withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        Placement p = stack.peek();
        ServerLevel level = (ServerLevel) sp.level();
        // Preserve the entry if any position is in an unloaded chunk instead
        // of silently dropping those positions from history.
        for (BlockPos pos : p.positions()) {
            if (!level.isLoaded(pos)) {
                sp.sendSystemMessage(Component.literal("[Architect] Wait for the chunks to load before undoing.")
                        .withStyle(ChatFormatting.GRAY), true);
                return false;
            }
        }
        stack.pop();
        int restored = 0;
        boolean stale = false;
        boolean skyArenaBlocked = false;
        for (int i = 0; i < p.positions().size(); i++) {
            BlockPos pos = p.positions().get(i);
            BlockState current = level.getBlockState(pos);
            if (!current.equals(p.placed().get(i))) {
                stale = true;
                continue;
            }
            // Never silently wipe a container/functional block that now holds data.
            if (level.getBlockEntity(pos) != null) {
                stale = true;
                continue;
            }
            if (isSkyArenaBuildBlocked(sp, level, pos)) {
                skyArenaBlocked = true;
                continue;
            }
            if (!canBuildAt(sp, level, pos, true)) continue;
            if (!level.setBlock(pos, p.previous().get(i), 3)) continue;
            CompoundTag tag = p.previousBlockEntities().get(i);
            if (tag != null) {
                BlockEntity be = BlockEntity.loadStatic(pos, p.previous().get(i), tag, level.registryAccess());
                if (be != null) level.setBlockEntity(be);
            }
            restored++;
        }
        if (restored == 0) {
            if (stale) {
                // The placed blocks changed externally / gained block entities:
                // discard this already-popped stale step so earlier entries are
                // not permanently wedged behind it.
                sp.sendSystemMessage(Component.literal("[Architect] Discarded a stale undo step.")
                        .withStyle(ChatFormatting.GRAY), true);
                return false;
            }
            // Transient protection/reach refusal: preserve the step for retry.
            stack.push(p);
            if (skyArenaBlocked) {
                notifySkyArenaBlocked(sp);
            } else {
                sp.sendSystemMessage(Component.literal("[Architect] Nothing to undo here.")
                        .withStyle(ChatFormatting.GRAY), true);
            }
            return false;
        }
        // Refund only the blocks actually paid for (creative placements track
        // actualConsumed == 0) and never exceed the recorded spend.
        int refundCount = Math.min(restored, p.actualConsumed());
        if (p.material() != null && refundCount > 0) {
            refundBlocks(sp, p.material(), refundCount);
        }
        redoHistory.computeIfAbsent(sp.getUUID(), k -> new HashMap<>())
                .computeIfAbsent(p.dimension(), k -> new ArrayDeque<>()).push(p);
        level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_DEACTIVATE, SoundSource.PLAYERS, 0.5f, 1.6f);
        sp.sendSystemMessage(Component.literal("[Architect] Undid " + restored + " block(s)"
                + (p.material() != null && refundCount > 0 ? " and refunded " + refundCount : "") + ".")
                .withStyle(ChatFormatting.AQUA), true);
        return true;
    }

    public boolean redo(ServerPlayer sp) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isDeadOrDying() || sp.isSpectator()
                || sp.gameMode.getGameModeForPlayer() == GameType.ADVENTURE
                || !canUseRelic(sp)) return false;
        Deque<Placement> stack = historyStack(redoHistory, sp);
        if (stack == null || stack.isEmpty()) {
            sp.sendSystemMessage(Component.literal("[Architect] Nothing to redo.").withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        Placement p = stack.peek();
        ServerLevel level = (ServerLevel) sp.level();
        for (BlockPos pos : p.positions()) {
            if (!level.isLoaded(pos)) {
                sp.sendSystemMessage(Component.literal("[Architect] Wait for the chunks to load before redoing.")
                        .withStyle(ChatFormatting.GRAY), true);
                return false;
            }
        }

        // Work out exactly which positions can be re-applied before charging the
        // player, then consume only that many blocks.
        List<Integer> indices = new ArrayList<>();
        boolean stale = false;
        boolean skyArenaBlocked = false;
        for (int i = 0; i < p.positions().size(); i++) {
            BlockPos pos = p.positions().get(i);
            BlockState current = level.getBlockState(pos);
            if (!current.equals(p.previous().get(i))) {
                stale = true;
                continue;
            }
            if (level.getBlockEntity(pos) != null && !p.previous().get(i).hasBlockEntity()) {
                stale = true;
                continue;
            }
            if (isSkyArenaBuildBlocked(sp, level, pos)) {
                skyArenaBlocked = true;
                continue;
            }
            if (!canBuildAt(sp, level, pos, true)) continue;
            indices.add(i);
        }
        if (indices.isEmpty()) {
            if (stale) stack.pop();
            if (skyArenaBlocked) {
                notifySkyArenaBlocked(sp);
            } else {
                sp.sendSystemMessage(Component.literal("[Architect] Nothing to redo here.")
                        .withStyle(ChatFormatting.GRAY), true);
            }
            return false;
        }
        int needed = p.material() != null ? indices.size() : 0;
        boolean creative = sp.isCreative();
        if (needed > 0 && !creative && countBlocks(sp, p.material()) < needed) {
            sp.sendSystemMessage(Component.literal("[Architect] Not enough " + p.material().getName().getString() + " to redo.")
                    .withStyle(ChatFormatting.RED), true);
            return false;
        }
        stack.pop();
        if (needed > 0 && !creative) {
            consumeBlocks(sp, p.material(), needed);
        }
        int placed = 0;
        for (int i : indices) {
            BlockPos pos = p.positions().get(i);
            if (!level.setBlock(pos, p.placed().get(i), 3)) continue;
            placed++;
            if (p.material() != null) {
                if (RelicboundMod.QUESTS != null) RelicboundMod.QUESTS.onBlockPlaced(sp, pos);
                if (RelicboundMod.DUELS != null) RelicboundMod.DUELS.onBlockPlaced(sp, pos);
            }
        }
        int overConsumed = creative ? 0 : Math.max(0, needed - placed);
        if (overConsumed > 0) {
            refundBlocks(sp, p.material(), overConsumed);
        }
        int actualConsumed = creative ? 0 : placed;
        Placement applied = new Placement(p.dimension(), p.positions(), p.previous(), p.placed(),
                p.previousBlockEntities(), p.material(), actualConsumed);
        pushUndo(sp, applied);
        level.playSound(null, sp.blockPosition(), SoundEvents.BEACON_ACTIVATE, SoundSource.PLAYERS, 0.5f, 1.4f);
        sp.sendSystemMessage(Component.literal("[Architect] Redid " + placed + " block(s).")
                .withStyle(ChatFormatting.AQUA), true);
        return true;
    }

    /** Middle-click pick: while holding the Scepter, copy the targeted block as the build material. */
    public ItemStack onPickBlock(ServerPlayer sp, BlockPos pos, BlockState state) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return null;
        if (getRelicType(sp.getMainHandItem()) != RelicType.ARCHITECT_SCEPTER) return null;
        if (state == null || state.isAir()) return ItemStack.EMPTY;
        Block block = state.getBlock();
        if (isForbiddenMaterial(block) || !(block.asItem() instanceof BlockItem)) {
            sp.sendSystemMessage(Component.literal("[Architect] That block cannot be used as a building material.")
                    .withStyle(ChatFormatting.RED), true);
            return ItemStack.EMPTY;
        }
        BuildConfig c = config(sp);
        c.material = block;
        sp.sendSystemMessage(Component.literal("[Architect] Material: " + state.getBlock().getName().getString())
                .withStyle(ChatFormatting.AQUA), true);
        syncBuilderState(sp, false, "Material: " + state.getBlock().getName().getString());
        return ItemStack.EMPTY;
    }

    public void openBuilderMenu(ServerPlayer sp) {
        syncBuilderState(sp, true, "");
    }

    public void syncBuilderState(ServerPlayer sp) {
        syncBuilderState(sp, false, "");
    }

    /**
     * Pushes the authoritative builder configuration to the client GUI and the
     * ghost preview. Safe to call often; clients without the mod simply ignore it.
     */
    public void syncBuilderState(ServerPlayer sp, boolean open, String status) {
        if (!ServerPlayNetworking.canSend(sp, ArchitectSyncPayload.TYPE)) return;
        BuildConfig c = config(sp);
        Block material = selectedBuildBlock(sp);
        String materialId = material == null ? "" : BuiltInRegistries.BLOCK.getKey(material).toString();
        int materialCount = material == null || sp.isCreative() ? -1 : countBlocks(sp, material);
        ServerPlayNetworking.send(sp, new ArchitectSyncPayload(
                materialId,
                materialCount,
                c.shape.ordinal(),
                c.size,
                c.mode.ordinal(),
                c.preview,
                posString(c.fillA),
                posString(c.fillB),
                open,
                status == null ? "" : status
        ));
    }

    /** Handles a button press from the client Architect GUI. */
    public void handleArchitectAction(ServerPlayer sp, String action) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return;
        if (action == null || action.isEmpty()) return;
        if (sp.isDeadOrDying() || sp.isSpectator()) return;
        if (sp.gameMode.getGameModeForPlayer() == GameType.ADVENTURE) return;
        if (!canUseRelic(sp)) return;
        long now = System.currentTimeMillis();
        Long last = architectActionCooldowns.get(sp.getUUID());
        if (last != null && now - last < ARCHITECT_ACTION_RATE_LIMIT_MS) return;
        architectActionCooldowns.put(sp.getUUID(), now);
        if (action.equals("relic_key")) {
            handleRelicKey(sp);
            return;
        }
        if (getRelicType(sp.getMainHandItem()) != RelicType.ARCHITECT_SCEPTER) return;

        BuildConfig c = config(sp);
        String status;
        try {
            if (action.startsWith("shape:")) {
                BuildShape shape = BuildShape.valueOf(action.substring("shape:".length()));
                c.shape = shape;
                c.fillA = null;
                c.fillB = null;
                status = "Shape: " + shape.label;
            } else if (action.startsWith("size:")) {
                int size = Integer.parseInt(action.substring("size:".length()));
                if (size != 1 && size != 3 && size != 5 && size != 7) return;
                c.size = size;
                status = "Size: " + size;
            } else if (action.startsWith("mode:")) {
                BuildMode mode = BuildMode.valueOf(action.substring("mode:".length()));
                c.mode = mode;
                status = "Mode: " + mode.label;
            } else {
                switch (action) {
                    case "undo" -> {
                        undo(sp);
                        status = "Undo";
                    }
                    case "redo" -> {
                        redo(sp);
                        status = "Redo";
                    }
                    case "clear_fill" -> {
                        c.fillA = null;
                        c.fillB = null;
                        status = "Fill corners cleared";
                    }
                    case "preview" -> {
                        c.preview = !c.preview;
                        status = "Ghost preview " + (c.preview ? "ON" : "OFF");
                    }
                    case "material_clear" -> {
                        c.material = null;
                        status = "Material: offhand / inventory";
                    }
                    case "close" -> {
                        syncBuilderState(sp, false, "");
                        return;
                    }
                    default -> {
                        return;
                    }
                }
            }
        } catch (IllegalArgumentException e) {
            return;
        }
        syncBuilderState(sp, false, status);
    }

    private void handleRelicKey(ServerPlayer sp) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return;
        if (sp.isDeadOrDying() || sp.isSpectator()) return;
        if (!isRelicContextAllowed(sp)) return;
        if (!canUseRelic(sp)) return;
        ServerLevel sl = (ServerLevel) sp.level();
        RelicType main = getRelicType(sp.getMainHandItem());
        if (main == RelicType.ARCHITECT_SCEPTER) {
            openBuilderMenu(sp);
            return;
        }
        // Shift+R always means Updraft, even while holding a combat relic in the main hand.
        if (sp.isShiftKeyDown()
                && getRelicType(sp.getItemBySlot(EquipmentSlot.FEET)) == RelicType.ZEPHYR_BOOTS) {
            triggerZephyrUpdraft(sp, sl);
            return;
        }
        // R (not Shift+R) with Soulreaper Bow in the offhand and an empty /
        // non-combat-relic main hand fires the bow cleanly.
        if (weapons.handleAbility(sp, sl)) return;
        if (getRelicType(sp.getItemBySlot(EquipmentSlot.FEET)) == RelicType.ZEPHYR_BOOTS) {
            triggerZephyrUpdraft(sp, sl);
        }
    }

    private boolean triggerZephyrUpdraft(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isDeadOrDying() || sp.isSpectator()) return false;
        if (!isRelicContextAllowed(sp)) return false;
        // A pending/airborne Molten Vault may be superseded by Updraft. It owns
        // the displacement lock as tag "vault", so allow that owner through
        // here and cancel the vault when Updraft actually fires; any other
        // movement lock still refuses Updraft.
        if (weapons.context().isDisplacementLockedExcept(sp, sl, "vault")) return false;
        RelicType boots = RelicType.ZEPHYR_BOOTS;
        if (!checkCooldown(sp, boots.ability2CooldownKey, boots.ability2CooldownSec())) return false;
        if (weapons.isVaultArmed(sp)) {
            weapons.cancelVaultForUpdraft(sp, sl);
        } else {
            weapons.context().clearDisplacementIfOwner(sp.getUUID(), "vault");
        }
        GrimExemption.grantForMillis(sp, Math.max(RelicboundMod.CONFIG.grimExemptionMillis, 2000L));
        sp.setDeltaMovement(0, ZEPHYR.d("updraft.velocity"), 0);
        sp.hurtMarked = true;
        sp.resetFallDistance();
        sp.addEffect(new MobEffectInstance(MobEffects.SLOW_FALLING, ZEPHYR.i("updraft.slow_falling_ticks"), 0, true, false, true));
        weapons.notifyZephyrMovement(sp, sl);
        sl.sendParticles(ParticleTypes.GUST, sp.getX(), sp.getY() + 0.2, sp.getZ(), 18, 0.4, 0.1, 0.4, 0.08);
        sl.sendParticles(ParticleTypes.CLOUD, sp.getX(), sp.getY() + 0.2, sp.getZ(), 12, 0.3, 0.1, 0.3, 0.06);
        sl.playSound(null, sp.blockPosition(), SoundEvents.BREEZE_WIND_CHARGE_BURST.value(),
                SoundSource.PLAYERS, 1.0f, 0.9f);
        watchCeilingBonk(sp, sl.getGameTime());
        return true;
    }

    private BuildConfig config(ServerPlayer sp) {
        return buildConfigs.computeIfAbsent(sp.getUUID(), k -> new BuildConfig());
    }

    private String materialLabel(ServerPlayer sp) {
        Block b = selectedBuildBlock(sp);
        if (b == null) return "none";
        return b.getName().getString() + (sp.isCreative() ? "" : " x" + countBlocks(sp, b));
    }

    private static long volume(BlockPos a, BlockPos b) {
        long dx = Math.abs(a.getX() - b.getX()) + 1L;
        long dy = Math.abs(a.getY() - b.getY()) + 1L;
        long dz = Math.abs(a.getZ() - b.getZ()) + 1L;
        return dx * dy * dz;
    }

    private void previewBox(ServerLevel level, BlockPos a, BlockPos b, ParticleOptions particle) {
        if (!RelicboundMod.CONFIG.builderPreviewParticles) return;
        AABB box = new AABB(
                Math.min(a.getX(), b.getX()), Math.min(a.getY(), b.getY()), Math.min(a.getZ(), b.getZ()),
                Math.max(a.getX(), b.getX()) + 1.0, Math.max(a.getY(), b.getY()) + 1.0, Math.max(a.getZ(), b.getZ()) + 1.0
        );
        double x1 = box.minX, y1 = box.minY, z1 = box.minZ;
        double x2 = box.maxX, y2 = box.maxY, z2 = box.maxZ;
        drawLine(level, particle, x1, y1, z1, x2, y1, z1);
        drawLine(level, particle, x2, y1, z1, x2, y1, z2);
        drawLine(level, particle, x2, y1, z2, x1, y1, z2);
        drawLine(level, particle, x1, y1, z2, x1, y1, z1);
        drawLine(level, particle, x1, y2, z1, x2, y2, z1);
        drawLine(level, particle, x2, y2, z1, x2, y2, z2);
        drawLine(level, particle, x2, y2, z2, x1, y2, z2);
        drawLine(level, particle, x1, y2, z2, x1, y2, z1);
        drawLine(level, particle, x1, y1, z1, x1, y2, z1);
        drawLine(level, particle, x2, y1, z1, x2, y2, z1);
        drawLine(level, particle, x2, y1, z2, x2, y2, z2);
        drawLine(level, particle, x1, y1, z2, x1, y2, z2);
    }

    private void drawLine(ServerLevel level, ParticleOptions particle,
                          double x1, double y1, double z1, double x2, double y2, double z2) {
        double dx = x2 - x1, dy = y2 - y1, dz = z2 - z1;
        double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
        int steps = Math.min(64, Math.max(2, (int) (dist * 3)));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            level.sendParticles(particle, x1 + dx * t, y1 + dy * t, z1 + dz * t, 1, 0, 0, 0, 0);
        }
    }

    private static String fmt(BlockPos p) {
        return "(" + p.getX() + ", " + p.getY() + ", " + p.getZ() + ")";
    }

    private static String posString(BlockPos p) {
        return p == null ? "" : p.getX() + "," + p.getY() + "," + p.getZ();
    }

    // ------------------------------------------------------------------
    // HUD status
    // ------------------------------------------------------------------

    public String getStatusLine(ServerPlayer sp) {
        RelicType held = getPrimaryRelic(sp);
        if (held == null) return "";
        ItemStack mainStack = sp.getMainHandItem();
        RelicType main = getRelicType(mainStack);
        RelicType offRelic = getRelicType(sp.getOffhandItem());
        boolean mythic = isMythicStack(mainStack);

        if (main == RelicType.ARCHITECT_SCEPTER) {
            BuildConfig c = config(sp);
            String fill = c.fillA != null ? " | A " + fmt(c.fillA) : "";
            return c.shape.label + " " + c.size + " | " + c.mode.label + " | " + materialLabel(sp) + fill;
        }
        if (main == RelicType.BLOODFANG_MACE) {
            // Cinder stacks + vault status are owned by the Bloodfang handler.
            return weapons.statusLine(sp, main, mythic);
        }
        if (main == RelicType.SOULREAPER_BOW
                || (main == null && offRelic == RelicType.SOULREAPER_BOW)) {
            boolean bowMythic = main == RelicType.SOULREAPER_BOW
                    ? mythic
                    : isMythicStack(sp.getOffhandItem());
            return weapons.statusLine(sp, RelicType.SOULREAPER_BOW, bowMythic);
        }
        if (main == RelicType.FORGEHEART) {
            return sp.isShiftKeyDown() ? "Forgeheart: normal mining" : "Forgeheart: fell + auto-smelt";
        }
        if (main != null) {
            String line = weapons.statusLine(sp, main, mythic);
            if (!line.isEmpty()) return line;
        }
        if (held == RelicType.ZEPHYR_BOOTS) {
            int cd = getCooldownRemainingSec(sp, RelicType.ZEPHYR_BOOTS.ability2CooldownKey);
            return cd > 0 ? "Updraft: " + cd + "s" : "Updraft: ready";
        }
        return "";
    }
}
