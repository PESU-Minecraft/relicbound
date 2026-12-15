package com.relicbound;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.duel.DuelManager;
import com.relicbound.util.RelicboundSounds;
import com.relicbound.util.JsonSaveQueue;
import com.relicbound.util.RelicLootConfig;
import com.relicbound.util.RelicLootInjector;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.WaystoneGuard;
import com.relicbound.util.ProgressionGuard;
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
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.BlockItem;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RelicboundMod implements ModInitializer {
    public static final String MOD_ID = "relicbound";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);
    /**
     * Allow slow modpack clients and EasyAuth's manual /register (up to its
     * 60s kick-timeout) to finish before the anti-cheat gives up. Clients
     * retry every 2s and stop as soon as the server acks, so this is only an
     * upper bound for genuinely unresponsive clients.
     */
    public static final long MOD_CHECK_TIMEOUT_MILLIS = 90_000L;

    public static RelicboundConfig CONFIG;
    public static RelicboundState STATE;
    public static final RelicManager RELICS = new RelicManager();
    public static final EventManager EVENTS = new EventManager();
    public static final TournamentManager TOURNAMENTS = new TournamentManager();
    public static final DuelManager DUELS = new DuelManager();
    public static final QuestManager QUESTS = new QuestManager();
    public static final RelicTestRangeManager TEST_RANGE = new RelicTestRangeManager();
    private static final java.util.Map<java.util.UUID, Long> pendingModChecks = new java.util.concurrent.ConcurrentHashMap<>();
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
                if (source.getEntity() instanceof ServerPlayer attacker
                        && !attacker.getUUID().equals(sp.getUUID())
                        && TOURNAMENTS.isParticipant(sp.getUUID())
                        && !TOURNAMENTS.isParticipant(attacker.getUUID())) {
                    return false; // tournament crowd cannot damage fighters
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
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            RELICS.cleanupAllEffects(server);
            TEST_RANGE.onServerStopping(server);
            TOURNAMENTS.cancel(server);
            DUELS.onServerStopping(server);
            EVENTS.finishCurrentEvent(server, true);
            EVENTS.clearCombatTags();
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

        UseEntityCallback.EVENT.register((player, world, hand, entity, hitResult) -> {
            if (!(player instanceof ServerPlayer sp) || !(world instanceof ServerLevel sl)) return InteractionResult.PASS;
            if (!(entity instanceof net.minecraft.world.entity.Interaction)) return InteractionResult.PASS;
            return RELICS.onInteractEntity(sp, sl, entity, false)
                    ? InteractionResult.CONSUME : InteractionResult.PASS;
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
            // A tournament participant must not open a carried backpack and
            // turn it into a second inventory for match gear.
            if (player instanceof ServerPlayer sp
                    && TOURNAMENTS.isParticipant(sp.getUUID())
                    && isTravelersBackpackItem(sp.getItemInHand(hand))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Tourney] Backpacks cannot be opened, placed, or used during a tournament.")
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

            // Isolated test islands: protect the floor layer and exterior while
            // allowing normal placement/building inside the 25x25 build volume.
            if (TEST_RANGE.isInTestRange(sp)) {
                boolean placing = sp.getItemInHand(hand).getItem() instanceof BlockItem;
                BlockPos target = clickedState.canBeReplaced()
                        ? clicked : clicked.relative(hitResult.getDirection());
                if (!TEST_RANGE.isAllowedBlockEdit(sp, clicked)
                        || (placing && !TEST_RANGE.isAllowedBlockEdit(sp, target))) {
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

            boolean placing = sp.getItemInHand(hand).getItem() instanceof BlockItem;
            BlockPos target = clickedState.canBeReplaced()
                    ? clicked
                    : clicked.relative(hitResult.getDirection());

            if ((isTravelersBackpackItem(sp.getItemInHand(hand)) || isTravelersBackpackBlock(clickedState))
                    && (DUELS.isInActiveDuelOrEdit(sp.getUUID())
                        || TOURNAMENTS.isParticipant(sp.getUUID()))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] Backpacks cannot be opened, placed, or used here.")
                        .withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            // No container / shulker / ender chest / waystone interaction while
            // a live duel or a kit editor is running. This closes the classic
            // "stash the kit in a chest, then claim it was lost" softlock.
            if (!placing && DUELS.isInMatch(sp.getUUID())
                    && isDuelRestrictedContainer(clickedState)) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] Containers are locked during a duel.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }

            if (RelicboundMod.EVENTS.isProtectedEventBlock(clicked)
                    || (placing && RelicboundMod.EVENTS.isProtectedEventBlock(target))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Relicbound] You cannot build on active event terrain!").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (!DUELS.canModifyBlock(sp, clicked)
                    || (placing && !DUELS.canModifyBlock(sp, target))) {
                sp.sendSystemMessage(net.minecraft.network.chat.Component.literal(
                        "[Duel] You cannot modify the duel arena.").withStyle(net.minecraft.ChatFormatting.RED), true);
                return InteractionResult.FAIL;
            }
            if (!TOURNAMENTS.canModifyBlock(sp, clicked)
                    || (placing && !TOURNAMENTS.canModifyBlock(sp, target))) {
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
            if (player instanceof ServerPlayer sp && hand == InteractionHand.MAIN_HAND) {
                QUESTS.onContainerOpened(sp, world.getBlockState(hitResult.getBlockPos()),
                        hitResult.getBlockPos());
            }
            return InteractionResult.PASS;
        });

        // Track non-creative block placements so place-and-break mining can
        // never farm the daily "mine blocks" objectives.
        UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {
            if (!(player instanceof ServerPlayer sp) || sp.isCreative()) return InteractionResult.PASS;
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
            if (entity instanceof ServerPlayer victim
                    && source.getEntity() instanceof ServerPlayer attacker
                    && !attacker.getUUID().equals(victim.getUUID())) {
                // A fatal PvP hit never reaches AFTER_DAMAGE, so tag combat here
                // as well or the killer could waystone out instantly.
                EVENTS.markPvpCombat(attacker, victim);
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
            ServerPlayer killer = null;
            if (source.getEntity() instanceof ServerPlayer sp) {
                killer = sp;
            }
            if (killer != null) {
                RELICS.onEntityKilled(killer, entity);
                QUESTS.onMobKilled(killer, entity);
            }
            EVENTS.onEntityDeath(entity.level().getServer(), entity, killer);
        });

        ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamageTaken, damageTaken, blocked) -> {
            // Test dummies report per-hit and rolling 5s DPS to their tester.
            if (source.getEntity() instanceof ServerPlayer tester
                    && entity instanceof net.minecraft.world.entity.LivingEntity living
                    && TEST_RANGE.isTestDummy(living)) {
                TEST_RANGE.onDummyDamaged(tester, living, damageTaken);
            }
            // Leaderboard credit must happen even when the hit was partially
            // shielded; only the Soul Mark arrow tagging is skipped.
            EVENTS.onEntityDamaged(entity, source, damageTaken);
            if (entity instanceof ServerPlayer victim
                    && source.getEntity() instanceof ServerPlayer attacker
                    && !attacker.getUUID().equals(victim.getUUID())) {
                DUELS.onAfterDamage(victim.level().getServer(), attacker, victim, damageTaken);
                TOURNAMENTS.recordBoutDamage(attacker.getUUID(), damageTaken);
            }
            // Soul Mark is an archer mechanic: only real arrows count. Tridents,
            // eggs, snowballs and other thrown projectiles must not mark prey.
            if (entity instanceof ServerPlayer victimPlayer) {
                RELICS.onPlayerDamaged(victimPlayer, (ServerLevel) victimPlayer.level(), source, damageTaken);
            }
            if (blocked) return;
            if (source.getDirectEntity() instanceof net.minecraft.world.entity.projectile.arrow.AbstractArrow arrow
                    && arrow.getOwner() instanceof ServerPlayer shooter) {
                RELICS.onProjectileHit(shooter, entity, arrow);
            }
        });

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            TOURNAMENTS.restoreVaultOnJoin(server, handler.player);
            DUELS.onPlayerJoin(server, handler.player);
            TEST_RANGE.onPlayerJoin(server, handler.player);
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
            pendingWelcomes.removeIf(w -> w.uuid().equals(uuid));
            WaystoneGuard.clearPlayer(uuid);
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
        pendingModChecks.remove(player.getUUID());

        // Local integrated/LAN hosts are trusted: mod checks only make sense on
        // a dedicated server where clients must use the official pack.
        var server = player.level().getServer();
        if (!CONFIG.enableClientModCheck || server == null || !server.isDedicatedServer()) {
            sendModCheckAck(player);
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
