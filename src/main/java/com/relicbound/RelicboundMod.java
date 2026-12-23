package com.relicbound;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.compat.GrimModdedBlockProxy;
import com.relicbound.compat.ModdedBlockTestCourse;
import com.relicbound.duel.DuelManager;
import com.relicbound.util.RelicboundSounds;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.RelicLootConfig;
import com.relicbound.util.RelicLootInjector;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.WaystoneGuard;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.compat.GrimGliderCompat;
import com.relicbound.util.GrimExemption;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicboundState;
import com.relicbound.relic.RelicManager;
import com.relicbound.relic.RelicTestRangeManager;
import com.relicbound.relic.RelicType;
import com.relicbound.event.EventManager;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.quest.QuestManager;
import com.relicbound.net.RelicboundHudPayload;
import com.relicbound.net.ArchitectSyncPayload;
import com.relicbound.net.QuestSyncPayload;
import com.relicbound.net.ZephyrDashPayload;
import com.relicbound.net.ArchitectActionPayload;
import com.relicbound.net.QuestActionPayload;
import com.relicbound.net.ModCheckAckPayload;
import com.relicbound.net.ModCheckPayload;
import com.relicbound.net.RelicGuideOpenPayload;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.PlayerPickItemEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.AreaEffectCloud;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.animal.allay.Allay;
import net.minecraft.world.entity.animal.equine.AbstractChestedHorse;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.GlowItemFrame;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.vehicle.boat.AbstractChestBoat;
import net.minecraft.world.entity.vehicle.minecart.MinecartChest;
import net.minecraft.world.entity.vehicle.minecart.MinecartHopper;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.BucketItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.material.Fluids;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RelicboundMod implements ModInitializer {
    public static final String MOD_ID = "relicbound";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    /**
     * Allow slow modpack clients and EasyAuth's manual /register (up to its
     * 120s kick-timeout) to finish before the anti-cheat gives up. Clients
     * retry every 2s and stop as soon as the server acks, so this is only an
     * upper bound for genuinely unresponsive clients; 150s leaves a 30s
     * margin above EasyAuth's timeout.
     */
    public static final long MOD_CHECK_TIMEOUT_MILLIS = 150_000L;
    private static final long MOD_CHECK_MIN_INTERVAL_MILLIS = 500L;
    private static final long MOD_CHECK_VERIFIED_ACK_INTERVAL_MILLIS = 2_000L;

    public static RelicboundConfig CONFIG;
    public static RelicboundState STATE;
    public static final RelicManager RELICS = new RelicManager();
    public static final EventManager EVENTS = new EventManager();
    public static final TournamentManager TOURNAMENTS = new TournamentManager();
    public static final DuelManager DUELS = new DuelManager();
    public static final QuestManager QUESTS = new QuestManager();
    public static final RelicTestRangeManager TEST_RANGE = new RelicTestRangeManager();
    private static final java.util.Map<java.util.UUID, Long> pendingModChecks = new java.util.concurrent.ConcurrentHashMap<>();
    /** Per-player receive timestamps used to drop mod-check packet bursts. */
    private static final java.util.Map<java.util.UUID, Long> modCheckLastSeenMillis =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Per-player timestamp of the last verified re-ack. */
    private static final java.util.Map<java.util.UUID, Long> modCheckLastAckMillis =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** Players already logged as verified, so retries do not spam INFO. */
    private static final java.util.Set<java.util.UUID> verifiedClients =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    /** First-join onboarding cards scheduled for ~40t after login. */
    private static final java.util.List<PendingWelcome> pendingWelcomes =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    private record PendingWelcome(java.util.UUID uuid, long deliverTick) {
    }

    @Override
    public void onInitialize() {
        RelicTuning.init();
        CONFIG = RelicboundConfig.load();
        RelicboundItems.register();
        RelicLootConfig.init();
        RelicLootInjector.register();
        RelicboundSounds.register();
        PayloadTypeRegistry.clientboundPlay().register(RelicboundHudPayload.TYPE, RelicboundHudPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ArchitectSyncPayload.TYPE, ArchitectSyncPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(QuestSyncPayload.TYPE, QuestSyncPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(RelicGuideOpenPayload.TYPE, RelicGuideOpenPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ZephyrDashPayload.TYPE, ZephyrDashPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ArchitectActionPayload.TYPE, ArchitectActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(QuestActionPayload.TYPE, QuestActionPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ModCheckPayload.TYPE, ModCheckPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(ModCheckAckPayload.TYPE, ModCheckAckPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(ZephyrDashPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (ProgressionGuard.isActionLocked(player)) return;
                RELICS.triggerZephyrDash(player);
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(ArchitectActionPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> {
                if (ProgressionGuard.isActionLocked(player)) return;
                RELICS.handleArchitectAction(player, payload.action());
            });
        });
        ServerPlayNetworking.registerGlobalReceiver(QuestActionPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> QUESTS.handleAction(context.server(), player, payload.action()));
        });
        ServerPlayNetworking.registerGlobalReceiver(ModCheckPayload.TYPE, (payload, context) -> {
            ServerPlayer player = context.player();
            context.server().execute(() -> verifyClientMods(player, payload));
        });
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> {
            // A thrown Blight Scythe is out of hand: reject any direct melee
            // packet while the boomerang is in flight (boomerang hits use the
            // armor-piercing magic source and are unaffected).
            if (source.is(DamageTypes.PLAYER_ATTACK)
                    && source.isDirect()
                    && source.getEntity() instanceof ServerPlayer scytheAttacker
                    && scytheAttacker.getMainHandItem().is(RelicboundItems.BLIGHT_SCYTHE)
                    && RELICS.isBlightScytheInFlight(scytheAttacker.getUUID())) {
                return false;
            }
            if (entity instanceof ServerPlayer sp && source.is(DamageTypes.FALL)) {
                if (sp.getItemBySlot(EquipmentSlot.FEET).is(RelicboundItems.ZEPHYR_BOOTS) && RELICS.canUseRelic(sp)) {
                    return false;
                }
                if (RELICS.consumeMoltenVaultFallImmunity(sp)) {
                    return false;
                }
            }
            if (entity instanceof ServerPlayer sp) {
                // Countdown / frozen bracket damage and any duel-side combat
                // gate. LOKA is applied by LokaDamageMixin on hurtServer so the
                // original hit is modified exactly once, never re-entered.
                if (TOURNAMENTS.shouldBlockPvpDamage(sp, source)) return false;
                ServerPlayer attacker = resolveServerPlayerAttacker(source);
                if (attacker != null && !attacker.getUUID().equals(sp.getUUID())) {
                    if (TOURNAMENTS.isFighterFrozen(attacker.getUUID())) return false;
                    // Two-way outsider protection while a tournament phase is
                    // active (PvP, Build Challenge or Parkour). SIGNUP players
                    // are not immune; isPvpImmunityActive() only covers
                    // RUNNING/VOTING participants.
                    boolean victimProtected = TOURNAMENTS.isPvpImmunityActive(sp.getUUID());
                    boolean attackerProtected = TOURNAMENTS.isPvpImmunityActive(attacker.getUUID());
                    if (victimProtected != attackerProtected) return false;
                }
                if (!DUELS.allowDamage(entity, source, amount)) return false;
            }
            return true;
        });
        LOGGER.info("Relicbound initialized for Fabric 26.2!");

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                RelicboundCommands.register(dispatcher));

        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            JsonSaveQueue.resume();
            // Clear every runtime map on boot: an integrated-server reload reuses
            // this JVM and must never keep stale ServerLevel / VFX references.
            RELICS.cleanupAllEffects(server);
            TEST_RANGE.onServerStarted(server);
            pendingWelcomes.clear();
            STATE = RelicboundState.load(server);
            QUESTS.load(server);
            TOURNAMENTS.cleanupArenaMarker(server);
            TOURNAMENTS.loadVault(server);
            TOURNAMENTS.validateArenaStructures(server);
            DUELS.onServerStarted(server);
            EVENTS.cleanupStaleBlackoutTeam(server);
            EVENTS.clearCombatTags();
            EVENTS.scheduleNextEvent(server);
            WaystoneGuard.registerHooks();
            GrimGliderCompat.reset();
            if (FabricLoader.getInstance().isModLoaded("grimac")
                    && FabricLoader.getInstance().isModLoaded("packetevents")) {
                GrimModdedBlockProxy.warmUp();
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            RELICS.cleanupAllEffects(server);
            TEST_RANGE.onServerStopping(server);
            TOURNAMENTS.cancel(server);
            DUELS.onServerStopping(server);
            GrimGliderCompat.reset();
            EVENTS.finishCurrentEvent(server, true);
            EVENTS.clearCombatTags();
            ModdedBlockTestCourse.restoreAll(server);
            if (STATE != null) STATE.saveNow(server);
            QUESTS.saveNow(server);
            // Final barrier: writes any snapshot that raced with stop and makes
            // late schedulers write synchronously.
            JsonSaveQueue.shutdown();
        });

        ServerEntityEvents.ENTITY_LOAD.register((entity, world) ->
                RELICS.onEntityLoad(entity, world));

        // Arrows spawn through ENTITY_LOAD too: attach the shooter's draw
        // metadata (perfect draw / overdraw) before the first tick.
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) ->
                RELICS.onProjectileSpawned(entity, world));

        // Parkour backstop: natural spawns are blocked by ParkourMobBlockMixin,
        // but mobs already saved in the .mca (e.g. the Spiral's shulkers) are
        // discarded as soon as their chunk loads. Players are not Mobs.
        ServerEntityEvents.ENTITY_LOAD.register((entity, world) -> {
            if (entity instanceof net.minecraft.world.entity.Mob
                    && world.dimension().equals(TournamentManager.PARKOUR_DIMENSION)
                    && !RelicTestRangeManager.isTestDummy(entity)) {
                entity.discard();
            }
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            TEST_RANGE.tick(server);
            GrimGliderCompat.tick(server);
            if (STATE == null) return;
            deliverPendingWelcomes(server);
            EVENTS.tick(server);
            TOURNAMENTS.tick(server);
            DUELS.tick(server);
            RELICS.tick(server);
            if (server.getTickCount() % 20 == 0) {
                RELICS.tickPlayers(server);
                checkModHandshakeTimeouts(server);
            }
            if (server.getTickCount() % 40 == 0) {
                QUESTS.tickPlayers(server);
            }
        });

        // Action-lock gate MUST run before every attack handler, including the
        // Dawnbreaker Interaction-entity path below.
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp && ProgressionGuard.isActionLocked(sp)) {
                ProgressionGuard.syncInventory(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp) {
                InteractionResult duelGate = DUELS.onAttackEntity(sp, entity);
                if (duelGate != InteractionResult.PASS) return duelGate;
                InteractionResult tourneyGate = TOURNAMENTS.onAttackEntity(sp, entity);
                if (tourneyGate != InteractionResult.PASS) return tourneyGate;
            }
            return InteractionResult.PASS;
        });

        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) ->
                RELICS.onAttackEntity(player, world, hand, entity));

        // Technical Interaction hitboxes (sanctuaries, arenas) route through the
        // weapon handlers before vanilla treats them as a normal entity hit.
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer sp) || !(world instanceof ServerLevel sl)) return InteractionResult.PASS;
            if (!(entity instanceof net.minecraft.world.entity.Interaction)) return InteractionResult.PASS;
            return RELICS.onInteractEntity(sp, sl, entity, true)
                    ? InteractionResult.SUCCESS : InteractionResult.PASS;
        });

        // Entity interactions (villagers, item frames, mounts, leashed mobs,
        // modded right-click entities, and Dawnbreaker Interaction hitboxes)
        // are locked during the same sessions. This runs BEFORE the Interaction
        // handler so the sanctuary path cannot bypass an action lock.
        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (player instanceof ServerPlayer sp && ProgressionGuard.isActionLocked(sp)) {
                ProgressionGuard.syncInventory(sp);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        // Container/storage entities are locked during every exclusive session,
        // before the Interaction-entity handler and any item use can run.
        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
            if (!isLockedContainerEntity(entity)) return InteractionResult.PASS;
            java.util.UUID id = sp.getUUID();
            boolean testRange = TEST_RANGE.isInTestRange(sp);
            boolean preview = TOURNAMENTS.isPreviewing(id);
            boolean tourney = TOURNAMENTS.isInLiveTournament(id);
            boolean duel = DUELS.isInActiveDuelOrEdit(id);
            if (!(testRange || preview || tourney || duel)) return InteractionResult.PASS;
            String prefix = testRange ? "[Test Range] "
                    : preview ? "[Parkour] "
                    : tourney ? "[Tourney] "
                    : "[Duel] ";
            String scope = testRange ? "the test range."
                    : preview ? "parkour practice."
                    : tourney ? "a tournament."
                    : "a duel.";
            sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            prefix + "Container and storage entities are locked during " + scope)
                    .withStyle(net.minecraft.ChatFormatting.RED), true);
            return InteractionResult.FAIL;
        });

        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer sp) || !(world instanceof ServerLevel sl)) return InteractionResult.PASS;
            if (!(entity instanceof net.minecraft.world.entity.Interaction)) return InteractionResult.PASS;
            return RELICS.onInteractEntity(sp, sl, entity, false)
                    ? InteractionResult.CONSUME : InteractionResult.PASS;
        });

        // Parkour hotbar tools must intercept block right-clicks on BOTH sides
        // before any block/container guard: on the client SUCCESS prevents
        // BedItem.useOn prediction from placing/emptying the Red Bed, and on the
        // server the checkpoint/restart action runs and the click is consumed.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) ->
                TOURNAMENTS.onParkourToolBlockUse(player, world, hand));

        // Test-range utility items (Relic Selector / Leave Test Range) must win
        // on block right-clicks too, never being consumed or failing on a block.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            ItemStack held = player.getItemInHand(hand);
            if (!RelicTestRangeManager.isTestUtilityItem(held)) return InteractionResult.PASS;
            if (world.isClientSide()) return InteractionResult.SUCCESS;
            if (player instanceof ServerPlayer sp) {
                InteractionResult result = TEST_RANGE.handleUseItem(sp, held);
                ProgressionGuard.syncInventory(sp);
                sp.inventoryMenu.broadcastFullState();
                return result != InteractionResult.PASS ? InteractionResult.CONSUME : InteractionResult.FAIL;
            }
            return InteractionResult.FAIL;
        });

        // Test-range utility items (Relic Selector / Leave Test Range) must win
        // before weapon / duel / parkour item handlers.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (player instanceof ServerPlayer sp && TEST_RANGE.isInTestRange(sp)) {
                InteractionResult result = TEST_RANGE.handleUseItem(sp, sp.getItemInHand(hand));
                if (result != InteractionResult.PASS) {
                    ProgressionGuard.syncInventory(sp);
                    return InteractionResult.SUCCESS;
                }
            }
            return InteractionResult.PASS;
        });

        // Duel item gate runs before parkour/relic handlers: SOUP heals, ender
        // pearl lockdown and backpack blocking must not be bypassed by another
        // right-click consumer.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (player instanceof ServerPlayer sp) {
                InteractionResult duel = DUELS.onUseItem(sp, hand);
                if (duel != InteractionResult.PASS) return duel;
            }
            return InteractionResult.PASS;
        });

        // Parkour hotbar tools first: RED_BED/CLOCK are not relic items, so this
        // must run before the generic relic right-click handler.
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (player instanceof ServerPlayer sp) {
                InteractionResult parkour = TOURNAMENTS.onParkourItemUse(sp, hand);
                if (parkour != InteractionResult.PASS) return parkour;
            }
            return RELICS.onUseItem(player, world, hand);
        });

        PlayerPickItemEvents.BLOCK.register((player, pos, state, includeData) ->
                RELICS.onPickBlock(player, pos, state));

        // Waystones soft guard: no warping during Bounty, active events, or PvP
        // combat. Auto-warp blocks are covered by optional pseudo-mixins.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (player instanceof ServerPlayer sp
                    && (WaystoneGuard.isWarpBlock(world.getBlockState(hitResult.getBlockPos()))
                        || WaystoneGuard.isWarpItem(player.getItemInHand(hand)))
                    && WaystoneGuard.shouldLock(sp)) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        UseItemCallback.EVENT.register((player, world, hand) -> {
            if (player instanceof ServerPlayer sp
                    && WaystoneGuard.isWarpItem(player.getItemInHand(hand))
                    && WaystoneGuard.shouldLock(sp)) {
                return InteractionResult.FAIL;
            }
            // A tournament participant/spectator, previewer, test-range user or
            // duel participant must not open a carried backpack and turn it
            // into a second inventory for session gear.
            if (player instanceof ServerPlayer sp
                    && isTravelersBackpackItem(sp.getItemInHand(hand))
                    && (TOURNAMENTS.isInLiveTournament(sp.getUUID())
                        || TOURNAMENTS.isPreviewing(sp.getUUID())
                        || TEST_RANGE.isInTestRange(sp)
                        || DUELS.isInActiveDuelOrEdit(sp.getUUID()))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Backpacks] Backpacks cannot be opened, placed, or used during this session.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });

        // Duel / tournament world guard MUST be registered before any relic or
        // quest handler: the Architect's Scepter must never bypass it.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!(player instanceof ServerPlayer sp)) return InteractionResult.PASS;
            BlockPos clicked = hitResult.getBlockPos();
            net.minecraft.world.level.block.state.BlockState clickedState = world.getBlockState(clicked);
            net.minecraft.world.item.ItemStack held = sp.getItemInHand(hand);

            boolean bucketItem = held.getItem() instanceof BucketItem;
            boolean emptyBucket = bucketItem
                    && ((BucketItem) held.getItem()).getContent() == Fluids.EMPTY;
            // Filled buckets place a fluid just like a BlockItem; an empty
            // bucket edits the clicked fluid source when picking it up.
            boolean placing = held.getItem() instanceof BlockItem || (bucketItem && !emptyBucket);
            boolean blockEditItem = placing || emptyBucket;
            BlockPos target = emptyBucket || clickedState.canBeReplaced()
                    ? clicked
                    : clicked.relative(hitResult.getDirection());

            // Isolated test islands: protect the floor layer and exterior while
            // allowing normal placement/building inside the 25x25 build volume.
            // Bucket fluid placement and pickup are both block edits and must
            // obey the same bounds.
            if (TEST_RANGE.isInTestRange(sp)) {
                if (!TEST_RANGE.isAllowedBlockEdit(sp, clicked)
                        || (blockEditItem && !TEST_RANGE.isAllowedBlockEdit(sp, target))) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                    "[Test Range] You can only build above the island floor inside your island.")
                            .withStyle(net.minecraft.ChatFormatting.RED), true);
                    return InteractionResult.FAIL;
                }
            }

            // Queue signs are click-to-join and must win over every generic
            // block handler (including the relic and container paths).
            if (DUELS.onSignUse(sp, clicked)) return InteractionResult.SUCCESS;

            if (DUELS.isInKitEdit(sp.getUUID())) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] Finish editing your kit before using the world.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (DUELS.isInBetting(sp.getUUID())) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] Finish the betting session first.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (DUELS.isSpectating(sp.getUUID())) return InteractionResult.FAIL;

            // Build Challenge containers and Ender Chests must never be opened
            // or placed. TournamentManager also registers an early callback;
            // repeating the guard here keeps ordering safe if callbacks move.
            if (TOURNAMENTS.isBuildContainerInteractionBlocked(sp, clickedState)
                    || TOURNAMENTS.isBuildContainerPlacementBlocked(sp, held)) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Tourney] Containers and Ender Chests are locked during the Build Challenge.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            if ((isTravelersBackpackItem(held) || isTravelersBackpackBlock(clickedState))
                    && (DUELS.isInActiveDuelOrEdit(sp.getUUID())
                        || TOURNAMENTS.isInLiveTournament(sp.getUUID())
                        || TOURNAMENTS.isPreviewing(sp.getUUID())
                        || TEST_RANGE.isInTestRange(sp))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Backpacks] Backpacks cannot be opened, placed, or used during this session.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            // Parkour preview/practice: no world block interaction or placement;
            // racing players also cannot touch the finish-frame interaction.
            if (TOURNAMENTS.isPreviewing(sp.getUUID())) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Parkour] You cannot use or place blocks during a parkour run.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (TOURNAMENTS.shouldBlockParkourBlockInteraction(sp, clicked, clickedState)
                    || (blockEditItem && TOURNAMENTS.shouldBlockParkourBlockInteraction(
                            sp, target, clickedState))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Parkour] That block is locked during a course run.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            // No container / shulker / ender chest / waystone interaction while
            // a live duel is running, even when holding a placement item. This
            // closes the classic "stash the kit in a chest, then claim it was
            // lost" softlock and the placing-item bypass.
            if (DUELS.isInMatch(sp.getUUID())
                    && isDuelRestrictedContainer(clickedState)) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] Containers are locked during a duel.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            // Bucket fluid pickup/placement also edits blocks and must obey
            // event terrain and duel/tournament plot protection.
            if (RelicboundMod.EVENTS.isProtectedEventBlock(clicked)
                    || (blockEditItem && RelicboundMod.EVENTS.isProtectedEventBlock(target))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Relicbound] You cannot build on active event terrain!").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (!DUELS.canModifyBlock(sp, clicked)
                    || (blockEditItem && !DUELS.canModifyBlock(sp, target))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] You cannot modify the duel arena.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (!TOURNAMENTS.canModifyBlock(sp, clicked)
                    || (blockEditItem && !TOURNAMENTS.canModifyBlock(sp, target))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Tourney] You can only build inside your own plot.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (placing) DUELS.onBlockPlaced(sp, target);
            return InteractionResult.PASS;
        });

        UseBlockCallback.EVENT.register((player, world, hand, hitResult) ->
                RELICS.onUseBlock(player, world, hand, hitResult));

        // Optional Lootr integration: count unique containers for the Lootr
        // daily. The quest helper filters by block ID, so vanilla chests and
        // unrelated blocks are ignored.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (player instanceof ServerPlayer sp && hand == InteractionHand.MAIN_HAND
                    && !ProgressionGuard.shouldSuppressProgression(sp)) {
                QUESTS.onContainerOpened(sp, world.getBlockState(hitResult.getBlockPos()),
                        hitResult.getBlockPos());
            }
            return InteractionResult.PASS;
        });

        // Track non-creative block placements so place-and-break mining can
        // never farm the daily "mine blocks" objectives.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!(player instanceof ServerPlayer sp) || sp.isCreative()) return InteractionResult.PASS;
            if (ProgressionGuard.shouldSuppressProgression(sp)) return InteractionResult.PASS;
            if (!(sp.getItemInHand(hand).getItem() instanceof BlockItem)) return InteractionResult.PASS;
            // The Scepter consumes blocks from the offhand/inventory; RELICS owns that path.
            if (RELICS.getRelicType(sp.getMainHandItem()) == RelicType.ARCHITECT_SCEPTER) return InteractionResult.PASS;
            BlockPos clicked = hitResult.getBlockPos();
            BlockPos target = world.getBlockState(clicked).canBeReplaced()
                    ? clicked
                    : clicked.relative(hitResult.getDirection());
            QUESTS.onBlockPlaced(sp, target);
            return InteractionResult.PASS;
        });

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, be) -> {
            if (player instanceof ServerPlayer sp) {
                if (TOURNAMENTS.isPreviewing(sp.getUUID())) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                    "[Parkour] You cannot break blocks during a parkour run.")
                            .withStyle(net.minecraft.ChatFormatting.RED), true);
                    return false;
                }
                if (TEST_RANGE.isInTestRange(sp) && !TEST_RANGE.isAllowedBlockEdit(sp, pos)) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                                    "[Test Range] The island floor and exterior are protected.")
                            .withStyle(net.minecraft.ChatFormatting.RED), true);
                    return false;
                }
                if (EVENTS.isProtectedEventBlock(pos)) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "[Relicbound] You cannot mine active event terrain!").withStyle(net.minecraft.ChatFormatting.RED), true);
                    return false;
                }
                if (!DUELS.canModifyBlock(sp, pos)) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "[Duel] You cannot modify the duel arena.").withStyle(net.minecraft.ChatFormatting.RED), true);
                    return false;
                }
                if (!TOURNAMENTS.canModifyBlock(sp, pos)) {
                    sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                            "[Tourney] You can only build inside your own plot.").withStyle(net.minecraft.ChatFormatting.RED), true);
                    return false;
                }
            }
            return true;
        });

        PlayerBlockBreakEvents.BEFORE.register((world, player, pos, state, blockEntity) ->
                RELICS.onBlockBreakBefore(world, player, pos, state, blockEntity));

        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, blockEntity) -> {
            RELICS.onBlockBreakAfter(world, player, pos, state, blockEntity);
            if (player instanceof ServerPlayer sp) {
                DUELS.onBlockBroken(sp, pos, state);
                QUESTS.onBlockMined(sp, pos, state);
            }
        });

        ServerPlayerEvents.ALLOW_DEATH.register((player, source, amount) -> {
            QUESTS.onPlayerPreDeath(player);
            return true;
        });

        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            // Test-range safety nets: keep testers alive and test dummies
            // dropping nothing. The teardown/respawn is owned by TEST_RANGE.
            if (entity instanceof ServerPlayer sp
                    && TEST_RANGE.isInTestRange(sp)
                    && TEST_RANGE.shouldCancelLethalDamage(sp, amount)) {
                sp.setHealth(sp.getMaxHealth());
                sp.clearFire();
                sp.setRemainingFireTicks(0);
                for (net.minecraft.world.effect.MobEffectInstance effect
                        : new java.util.ArrayList<>(sp.getActiveEffects())) {
                    if (!effect.getEffect().value().isBeneficial()) {
                        sp.removeEffect(effect.getEffect());
                    }
                }
                return false;
            }
            if (entity instanceof net.minecraft.world.entity.LivingEntity living
                    && TEST_RANGE.isTestDummy(living)) {
                living.setHealth(living.getMaxHealth());
                return false;
            }
            // Credit the killing blow before AFTER_DEATH: fatal damage never
            // reaches AFTER_DAMAGE once the entity is flagged dead.
            EVENTS.onBossFatalDamage(entity, source, amount);
            if (entity instanceof ServerPlayer victim) {
                ServerPlayer attacker = resolveServerPlayerAttacker(source);
                if (attacker != null && !attacker.getUUID().equals(victim.getUUID())) {
                    // A fatal PvP hit never reaches AFTER_DAMAGE, so tag combat here
                    // as well or the killer could waystone out instantly.
                    EVENTS.markPvpCombat(attacker, victim);
                }
            }
            if (entity instanceof ServerPlayer sp && sp.level().getServer() != null) {
                if (DUELS.onPlayerWouldDie(sp.level().getServer(), sp, source)) {
                    // The duel cancelled the death; clear the combat tag that
                    // otherwise outlives a hit which never actually killed.
                    EVENTS.clearCombatTag(sp.getUUID());
                    return false;
                }
                if (TOURNAMENTS.onPlayerWouldDie(sp.level().getServer(), sp, source)) {
                    // The tournament cancelled the death; the killer's combat
                    // tag must not outlive the hit that never actually killed.
                    EVENTS.clearCombatTag(sp.getUUID());
                    return false;
                }
                EVENTS.clearCombatTag(sp.getUUID());
                // Announce before the inventory is dropped so the death-coord message
                // can still see which relic the player was carrying.
                EVENTS.announceRelicDrop(sp);
                RELICS.onPlayerDeath(sp);
            }
            return true;
        });

        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity.level().getServer() == null) return;
            ServerPlayer killer = resolveServerPlayerAttacker(source);
            if (killer != null) {
                RELICS.onEntityKilled(killer, entity);
                QUESTS.onMobKilled(killer, entity);
            }
            EVENTS.onEntityDeath(entity.level().getServer(), entity, killer);
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            ServerPlayer attacker = resolveServerPlayerAttacker(source);
            // Test dummies report per-hit and rolling 5s DPS to their tester.
            if (attacker != null
                    && entity instanceof net.minecraft.world.entity.LivingEntity living
                    && TEST_RANGE.isTestDummy(living)) {
                TEST_RANGE.onDummyDamaged(attacker, living, damageTaken);
            }
            // Leaderboard credit must happen even when the hit was partially
            // shielded; only the Soul Mark arrow tagging is skipped.
            EVENTS.onEntityDamaged(entity, source, damageTaken);
            if (entity instanceof ServerPlayer victim && attacker != null
                    && !attacker.getUUID().equals(victim.getUUID())) {
                DUELS.onAfterDamage(victim.level().getServer(), attacker, victim, damageTaken);
            }
            if (blocked) return;
            // Soul Mark is an archer mechanic: only real arrows count. Tridents,
            // eggs, snowballs and other thrown projectiles must not mark prey.
            // Only confirmed (unblocked) damage may trigger victim-side weapon
            // hooks. Confirmed melee-hit notification is owned by
            // LokaDamageMixin's hurtServer RETURN hook, never AFTER_DAMAGE.
            if (entity instanceof ServerPlayer victimPlayer) {
                RELICS.onPlayerDamaged(victimPlayer, (ServerLevel) victimPlayer.level(), source, damageTaken);
                if (attacker != null && !attacker.getUUID().equals(victimPlayer.getUUID())) {
                    // EventManager.onEntityDamaged -> markPvpCombat already records
                    // this; repeat explicitly on confirmed PvP damage for clarity.
                    EVENTS.recordPvpInteraction(attacker, victimPlayer);
                }
            }
            if (source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow
                    && arrow.getOwner() instanceof ServerPlayer shooter) {
                RELICS.onProjectileHit(shooter, entity, arrow);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            TOURNAMENTS.restoreVaultOnJoin(server, handler.player);
            DUELS.onPlayerJoin(server, handler.player);
            TEST_RANGE.onPlayerJoin(server, handler.player);
            RELICS.onPlayerJoin(handler.player);
            EVENTS.onPlayerJoin(handler.player);
            EVENTS.restoreBlackoutTeamOnJoin(handler.player);
            modCheckLastSeenMillis.remove(handler.player.getUUID());
            modCheckLastAckMillis.remove(handler.player.getUUID());
            // Best-effort early notice; the handshake pass below repeats it once
            // EasyAuth has let the player through and chat is guaranteed to work.
            sendXaeroFairPlay(handler.player);
            if (CONFIG.enableClientModCheck && server.isDedicatedServer()) {
                pendingModChecks.put(handler.player.getUUID(),
                        System.currentTimeMillis() + MOD_CHECK_TIMEOUT_MILLIS);
            }
            if (STATE != null && STATE.markWelcomedIfNew(
                    handler.player.getUUID(), handler.player.getName().getString())) {
                STATE.save(server);
                pendingWelcomes.add(new PendingWelcome(
                        handler.player.getUUID(), server.getTickCount() + 40L));
            }
        });

        // Re-send the Fair-Play notice after any dimension change so it is not
        // lost on respawn/portal transitions.
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(
                (player, origin, destination) -> sendXaeroFairPlay(player));

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            java.util.UUID uuid = handler.player.getUUID();
            pendingModChecks.remove(uuid);
            verifiedClients.remove(uuid);
            modCheckLastSeenMillis.remove(uuid);
            modCheckLastAckMillis.remove(uuid);
            pendingWelcomes.removeIf(w -> w.uuid().equals(uuid));
            WaystoneGuard.clearPlayer(uuid);
            GrimExemption.onPlayerDisconnect(server, handler.player);
            GrimGliderCompat.onPlayerDisconnect(uuid);
            // TournamentManager's constructor registered its preview cleanup
            // before this hook, and SessionLock makes test-range and parkour
            // preview sessions mutually exclusive, so these cleanups cannot
            // overwrite each other's restored inventory.
            TEST_RANGE.onPlayerDisconnect(server, handler.player);
            RELICS.onPlayerDisconnect(server, uuid);
            EVENTS.onPlayerDisconnect(server, uuid);
            DUELS.onPlayerDisconnect(server, handler.player);
            if (TOURNAMENTS.isParticipant(uuid)) {
                TOURNAMENTS.leave(server, handler.player);
            }
        });
    }

    private static void deliverPendingWelcomes(net.minecraft.server.MinecraftServer server) {
        if (pendingWelcomes.isEmpty()) return;
        long now = server.getTickCount();
        for (PendingWelcome welcome : pendingWelcomes) {
            if (now < welcome.deliverTick()) continue;
            if (!pendingWelcomes.remove(welcome)) continue;
            ServerPlayer player = server.getPlayerList().getPlayer(welcome.uuid());
            if (player != null) sendWelcomeCard(player);
        }
    }

    /** Crisp 4-line PESU MC S4 onboarding card sent once per player. */
    private static void sendWelcomeCard(ServerPlayer sp) {
        for (Component line : RelicboundCommands.buildWelcomeCard(sp.getName().getString())) {
            sp.sendSystemMessage(line, false);
        }
    }

    private static void verifyClientMods(ServerPlayer player, ModCheckPayload payload) {
        long now = System.currentTimeMillis();
        java.util.UUID uuid = player.getUUID();
        Long lastSeen = modCheckLastSeenMillis.get(uuid);
        if (lastSeen != null && now - lastSeen < MOD_CHECK_MIN_INTERVAL_MILLIS) {
            // Drop packet bursts from the same client UUID.
            return;
        }
        modCheckLastSeenMillis.put(uuid, now);
        pendingModChecks.remove(uuid);

        // Local integrated/LAN hosts are trusted: mod checks only make sense on
        // a dedicated server where clients must use the official pack.
        var server = player.level().getServer();
        if (!CONFIG.enableClientModCheck || server == null || !server.isDedicatedServer()) {
            sendModCheckAck(player);
            return;
        }

        // Already verified: skip the full whitelist/audit pass and only re-ack
        // at most once per 2s so handshake retries stay cheap.
        if (verifiedClients.contains(uuid)) {
            Long lastAck = modCheckLastAckMillis.get(uuid);
            if (lastAck == null || now - lastAck >= MOD_CHECK_VERIFIED_ACK_INTERVAL_MILLIS) {
                modCheckLastAckMillis.put(uuid, now);
                sendModCheckAck(player);
            }
            return;
        }

        // A client that answers the handshake with no mods is hiding its list.
        if (payload == null || payload.modIds() == null || payload.modIds().isEmpty()) {
            LOGGER.warn("[AntiCheat] Kicked {} — empty client mod list.", player.getName().getString());
            player.connection.disconnect(net.minecraft.network.chat.Component.literal(
                    "[PESU MC Anti-Cheat] Failed client mod verification: no mod list was sent.\n"
                            + "Please launch the official PESU MC S4 modpack."));
            return;
        }

        // Pure allowlist/subset logic lives in ModWhitelist so JUnit can test
        // it without a running Minecraft server.
        java.util.List<String> mismatches = com.relicbound.util.ModWhitelist.evaluate(
                payload.modIds(),
                payload.jarHashes(),
                payload.jarOwners(),
                payload.jarNames(),
                CONFIG.blockedModIds,
                CONFIG.allowedModIds,
                CONFIG.allowedOptionalModIds,
                CONFIG.requiredCoreModIds,
                CONFIG.allowedJarHashes,
                CONFIG.strictWhitelistMode,
                CONFIG.requireCoreJarIntegrity);

        if (mismatches.isEmpty()) {
            // Tell the client to stop retrying, even if EasyAuth dropped the
            // first few pre-auth attempts.
            modCheckLastAckMillis.put(uuid, now);
            sendModCheckAck(player);
            sendXaeroFairPlay(player);

            com.relicbound.util.ModWhitelist.AuditReport audit =
                    com.relicbound.util.ModWhitelist.collectAuditReport(
                            payload.modIds(),
                            payload.jarHashes(),
                            payload.jarOwners(),
                            payload.jarNames(),
                            CONFIG.allowedModIds,
                            CONFIG.allowedOptionalModIds,
                            CONFIG.allowedJarHashes);
            boolean firstVerification = verifiedClients.add(player.getUUID());

            if (!audit.isEmpty()) {
                LOGGER.info("[ModCheck] AUDIT {} joined with extra client mods ({}): {} | extra JARs ({}): {}",
                        player.getName().getString(),
                        audit.extraModIds().size(), audit.extraModIds(),
                        audit.extraJars().size(), audit.extraJars());
                if (firstVerification) {
                    notifyOpsOfAudit(server, player, audit);
                }
            }

            if (firstVerification) {
                java.util.List<String> usedOpt =
                        com.relicbound.util.ModWhitelist.extractUsedOptionalModIds(
                                payload.modIds(),
                                CONFIG.allowedModIds,
                                CONFIG.allowedOptionalModIds);
                if (usedOpt.isEmpty()) {
                    LOGGER.info("[AntiCheat] Verified {} ({} mods, {} JAR hashes)",
                            player.getName().getString(),
                            payload.modIds().size(),
                            payload.jarHashes() == null ? 0 : payload.jarHashes().size());
                } else {
                    LOGGER.info("[AntiCheat] Verified {} ({} mods, {} JAR hashes; optional: {})",
                            player.getName().getString(),
                            payload.modIds().size(),
                            payload.jarHashes() == null ? 0 : payload.jarHashes().size(),
                            usedOpt);
                }
            }
            return;
        }

        verifiedClients.remove(player.getUUID());
        modCheckLastAckMillis.remove(player.getUUID());
        LOGGER.warn("[AntiCheat] Kicked {} for {} client mod mismatch(es): {}",
                player.getName().getString(), mismatches.size(), mismatches);
        player.connection.disconnect(net.minecraft.network.chat.Component.literal(
                buildMismatchMessage(mismatches)));
    }

    /**
     * Sends the (intentionally invisible-to-vanilla) colour-code notice that
     * Xaero's minimap clients render as their Fair-Play badge. Only dedicated
     * servers send it, and only while the config flag is enabled.
     */
    private static void sendXaeroFairPlay(ServerPlayer player) {
        if (player == null) return;
        if (CONFIG == null || !CONFIG.enforceXaeroFairPlay) return;
        var server = player.level().getServer();
        if (server == null || !server.isDedicatedServer()) return;
        player.sendSystemMessage(net.minecraft.network.chat.Component.literal("§f§a§i§r§x§a§e§r§o"), false);
    }

    /**
     * Option A audit notice: OPs see accepted-but-extra client mods/JARs without
     * the player being kicked. The extra lists are already sorted/deduped and
     * capped so the chat line stays readable.
     */
    private static void notifyOpsOfAudit(net.minecraft.server.MinecraftServer server,
                                         ServerPlayer source,
                                         com.relicbound.util.ModWhitelist.AuditReport audit) {
        if (server == null || audit == null || audit.isEmpty()) return;
        String extras = audit.extraModIds().size() > 8
                ? audit.extraModIds().subList(0, 8) + " +" + (audit.extraModIds().size() - 8)
                : String.valueOf(audit.extraModIds());
        String extraJars = audit.extraJars().size() > 5
                ? audit.extraJars().subList(0, 5) + " +" + (audit.extraJars().size() - 5)
                : String.valueOf(audit.extraJars());
        net.minecraft.network.chat.Component message =
                net.minecraft.network.chat.Component.literal("[ModCheck] ")
                        .withStyle(net.minecraft.ChatFormatting.DARK_GRAY)
                        .append(net.minecraft.network.chat.Component.literal(
                                        source.getName().getString())
                                .withStyle(net.minecraft.ChatFormatting.YELLOW))
                        .append(net.minecraft.network.chat.Component.literal(
                                        " extra mods (" + audit.extraModIds().size() + "): ")
                                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY))
                        .append(net.minecraft.network.chat.Component.literal(extras)
                                .withStyle(net.minecraft.ChatFormatting.YELLOW))
                        .append(net.minecraft.network.chat.Component.literal(
                                        " | extra JARs (" + audit.extraJars().size() + "): ")
                                .withStyle(net.minecraft.ChatFormatting.DARK_GRAY))
                        .append(net.minecraft.network.chat.Component.literal(extraJars)
                                .withStyle(net.minecraft.ChatFormatting.YELLOW));
        for (ServerPlayer op : server.getPlayerList().getPlayers()) {
            if (op == null || op.getUUID().equals(source.getUUID())) continue;
            boolean isOp = op.permissions().hasPermission(
                    net.minecraft.server.permissions.Permissions.COMMANDS_GAMEMASTER)
                    || server.getPlayerList().isOp(op.nameAndId());
            if (isOp) {
                op.sendSystemMessage(message, false);
            }
        }
    }

    private static void sendModCheckAck(ServerPlayer player) {        if (!ServerPlayNetworking.canSend(player, ModCheckAckPayload.TYPE)) {
            LOGGER.warn("[AntiCheat] Cannot ack mod check for {}: client has not negotiated the channel yet.",
                    player.getName().getString());
            return;
        }
        ServerPlayNetworking.send(player, new ModCheckAckPayload(true));
    }

    private static String buildMismatchMessage(java.util.List<String> mismatches) {
        StringBuilder sb = new StringBuilder("[PESU MC Anti-Cheat] Client mod mismatch (")
                .append(mismatches.size())
                .append("). Please install the official PESU MC S4 modpack.\n");
        int shown = 0;
        for (String mismatch : mismatches) {
            if (shown++ >= 10) {
                sb.append("- ...and ").append(mismatches.size() - 10).append(" more\n");
                break;
            }
            sb.append("- ").append(mismatch).append('\n');
        }
        return sb.toString().trim();
    }

    /**
     * Resolves who should be credited for direct and indirect damage across
     * projectile, TNT, area-effect-cloud and ownable-entity sources.
     */
    private static ServerPlayer resolveServerPlayerAttacker(DamageSource source) {
        if (source == null) return null;
        ServerPlayer fromCausing = resolveAttackerEntity(source.getEntity(), 0);
        if (fromCausing != null) return fromCausing;
        Entity direct = source.getDirectEntity();
        if (direct != null && direct != source.getEntity()) {
            return resolveAttackerEntity(direct, 0);
        }
        return null;
    }

    private static ServerPlayer resolveAttackerEntity(Entity entity, int depth) {
        if (entity == null || depth > 6) return null;
        if (entity instanceof ServerPlayer sp) return sp;
        if (entity instanceof Projectile projectile) {
            ServerPlayer owner = resolveAttackerEntity(projectile.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof PrimedTnt tnt) {
            ServerPlayer owner = resolveAttackerEntity(tnt.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof AreaEffectCloud cloud) {
            ServerPlayer owner = resolveAttackerEntity(cloud.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        if (entity instanceof OwnableEntity ownable) {
            EntityReference<LivingEntity> ref = ownable.getOwnerReference();
            if (ref != null && entity.level() != null && entity.level().getServer() != null) {
                java.util.UUID ownerId = ref.getUUID();
                if (ownerId != null) {
                    ServerPlayer online = entity.level().getServer()
                            .getPlayerList().getPlayer(ownerId);
                    if (online != null) return online;
                }
            }
            ServerPlayer owner = resolveAttackerEntity(ownable.getOwner(), depth + 1);
            if (owner != null) return owner;
        }
        return null;
    }

    /** Container/storage entities locked during exclusive sessions. */
    private static boolean isLockedContainerEntity(Entity entity) {
        return entity instanceof AbstractChestBoat
                || entity instanceof MinecartChest
                || entity instanceof MinecartHopper
                || entity instanceof ItemFrame
                || entity instanceof GlowItemFrame
                || entity instanceof ArmorStand
                || entity instanceof AbstractChestedHorse
                || entity instanceof Allay;
    }

    /** Soft-dependency check: all Traveler's Backpack items share this namespace. */
    private static boolean isTravelersBackpackItem(net.minecraft.world.item.ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        net.minecraft.resources.Identifier id =
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(stack.getItem());
        return id != null && "travelersbackpack".equals(id.getNamespace());
    }

    private static boolean isTravelersBackpackBlock(net.minecraft.world.level.block.state.BlockState state) {
        if (state == null) return false;
        net.minecraft.resources.Identifier id =
                net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id != null && "travelersbackpack".equals(id.getNamespace());
    }

    /**
     * Container-like blocks that must never be opened while a live duel is in
     * progress. Registry-id based so modded chests/backpacks are covered too.
     */
    private static boolean isDuelRestrictedContainer(net.minecraft.world.level.block.state.BlockState state) {
        if (state == null) return false;
        net.minecraft.resources.Identifier id =
                net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (id == null) return false;
        String path = id.getPath();
        if ("travelersbackpack".equals(id.getNamespace())) return true;
        return path.contains("chest") || path.contains("shulker") || path.contains("barrel")
                || path.contains("backpack") || path.contains("hopper")
                || path.contains("crafting_table") || path.contains("anvil")
                || path.contains("furnace") || path.contains("smoker")
                || path.contains("grindstone") || path.contains("cartography")
                || path.contains("loom") || path.contains("smithing")
                || path.contains("enchanting") || path.contains("brewing")
                || path.contains("dispenser") || path.contains("dropper")
                || path.contains("crafter") || path.contains("campfire")
                || path.contains("decorated_pot") || path.contains("chiseled_bookshelf")
                || path.contains("jukebox") || path.contains("lectern")
                || path.contains("composter") || path.contains("respawn_anchor")
                || path.contains("flower_pot") || path.contains("potted_")
                || path.contains("bee_nest") || path.contains("beehive")
                || path.contains("cauldron") || path.contains("beacon")
                || WaystoneGuard.isWarpBlock(state);
    }

    static String modCheckSelfTest() {
        boolean timeoutOk = MOD_CHECK_TIMEOUT_MILLIS >= 60_000L;
        return (timeoutOk ? "PASS" : "FAIL") + " mod-check (timeout="
                + (MOD_CHECK_TIMEOUT_MILLIS / 1000) + "s, retry=2s until ack, "
                + "client hash cache=path+size+mtime)";
    }

    private static String describeExpected() {
        StringBuilder sb = new StringBuilder();
        if (CONFIG.allowedModIds != null && !CONFIG.allowedModIds.isEmpty()) {
            sb.append("expected mods: ");
            int shown = Math.min(8, CONFIG.allowedModIds.size());
            for (int i = 0; i < shown; i++) {
                if (i > 0) sb.append(", ");
                sb.append(CONFIG.allowedModIds.get(i));
            }
            if (CONFIG.allowedModIds.size() > shown) sb.append(", ...");
        }
        if (CONFIG.allowedJarHashes != null && !CONFIG.allowedJarHashes.isEmpty()) {
            if (!sb.isEmpty()) sb.append("; ");
            sb.append("allowed JAR hashes: ");
            int shown = Math.min(4, CONFIG.allowedJarHashes.size());
            for (int i = 0; i < shown; i++) {
                if (i > 0) sb.append(", ");
                sb.append(CONFIG.allowedJarHashes.get(i));
            }
            if (CONFIG.allowedJarHashes.size() > shown) sb.append(", ...");
        }
        return sb.isEmpty() ? "no whitelist configured (blacklist-only check)" : sb.toString();
    }

    private static void checkModHandshakeTimeouts(net.minecraft.server.MinecraftServer server) {
        if (!CONFIG.enableClientModCheck || pendingModChecks.isEmpty()) return;
        long now = System.currentTimeMillis();
        var it = pendingModChecks.entrySet().iterator();
        while (it.hasNext()) {
            var e = it.next();
            if (now > e.getValue()) {
                it.remove();
                ServerPlayer p = server.getPlayerList().getPlayer(e.getKey());
                if (p != null) {
                    LOGGER.warn("[AntiCheat] Kicked {} — failed client modpack handshake after {}ms.",
                            p.getName().getString(), MOD_CHECK_TIMEOUT_MILLIS);
                    p.connection.disconnect(net.minecraft.network.chat.Component.literal(
                            "[PESU MC Anti-Cheat] Client mod verification timed out after "
                                    + (MOD_CHECK_TIMEOUT_MILLIS / 1000) + "s.\n"
                                    + "Expected: " + describeExpected() + "\n"
                                    + "Please use the official PESU MC S4 modpack."));
                }
            }
        }
    }
}
