package com.relicbound.gametest;

import com.relicbound.RelicboundMod;
import com.relicbound.compat.GrimPacketEventsGuardRules;
import com.relicbound.duel.DuelStatsStore;
import com.relicbound.event.EventManager;
import com.relicbound.perf.ChunkMapPerfAccess;
import com.relicbound.perf.EntityTrackingIndex;
import com.relicbound.perf.RecipeLookupCache;
import com.relicbound.quest.QuestManager;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicType;
import com.relicbound.tournament.ParkourCourse;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.LoadoutRules;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.RelicLootConfig;
import com.relicbound.util.RelicUidIdentity;
import com.relicbound.util.SessionLock;
import com.relicbound.util.WaystoneGuard;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.GolemSensor;
import net.minecraft.world.entity.ai.sensing.NearestItemSensor;
import net.minecraft.world.entity.ai.sensing.PlayerSensor;
import net.minecraft.world.entity.animal.golem.IronGolem;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.SingleRecipeInput;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fast, deterministic GameTests for every major non-duel Relicbound system.
 *
 * <p>Every scenario runs synchronously inside one server tick. Global singleton
 * state (events, tournaments, scoreboard teams, relic sweeps) is started and
 * torn down inside the same callback, so the tests cannot interleave with the
 * duel/tournament playtest class even though all GameTests share one batch.</p>
 */
public class RelicboundSystemsPlaytestGameTest {
    private static final AtomicInteger BOT_IDS = new AtomicInteger();
    private static final AtomicInteger SCENARIO_IDS = new AtomicInteger();

    // ==================================================================
    // 1. Forgeheart: auto-smelt, Fortune, Silk Touch, tree felling, guards
    // ==================================================================

    @GameTest(maxTicks = 10000)
    public void forgeheartVeinMineTreeFellAndGuards(GameTestHelper helper) {
        runWhen(helper, "Forgeheart", RelicboundSystemsPlaytestGameTest::eventSlotFree, f -> {
            ServerLevel level = f.level;
            f.onCleanup(() -> RelicboundMod.EVENTS.finishCurrentEvent(f.server, true));
            Bot bot = f.bot("forge");
            BlockPos base = f.base(2);
            f.platform(base, 4);
            f.place(bot, base);
            bot.player.getInventory().clearContent();

            ItemStack tool = RelicboundMod.RELICS.createRelicStack(RelicType.FORGEHEART);
            bot.player.getInventory().setItem(0, tool);
            bot.player.getInventory().setSelectedSlot(0);

            // Auto-smelt: the targeted ore is destroyed, its smelt result is
            // dropped and the tool takes exactly one point of durability.
            BlockPos orePos = base.offset(3, 0, 0);
            BlockPos neighbourOre = orePos.offset(1, 0, 0);
            BlockState ironOre = Blocks.IRON_ORE.defaultBlockState();
            level.setBlockAndUpdate(orePos, ironOre);
            level.setBlockAndUpdate(neighbourOre, ironOre);
            int damageBefore = tool.getDamageValue();
            boolean cancelled = RelicboundMod.RELICS.onBlockBreakBefore(
                    level, bot.player, orePos, ironOre, null);
            helper.assertFalse(cancelled,
                    "Forgeheart must cancel the vanilla ore break so it can auto-smelt");
            helper.assertTrue(level.getBlockState(orePos).isAir(),
                    "the targeted ore must be consumed by Forgeheart");
            helper.assertTrue(countDropped(level, orePos, Items.IRON_INGOT) >= 1,
                    "auto-smelting iron ore must drop at least one iron ingot");
            helper.assertTrue(tool.getDamageValue() > damageBefore,
                    "auto-smelting must consume Forgeheart durability");
            helper.assertTrue(level.getBlockState(neighbourOre).is(Blocks.IRON_ORE),
                    "auto-smelting is single-target: an adjacent ore must remain for the player to mine");

            // Fortune III: every auto-smelt roll pays a 1..4 ingot multiplier,
            // and 24 rolls must produce more than the base 24 ingots.
            Holder<Enchantment> fortune = enchantment(level, Enchantments.FORTUNE);
            Holder<Enchantment> silkTouch = enchantment(level, Enchantments.SILK_TOUCH);
            EnchantmentHelper.setEnchantments(tool, ItemEnchantments.EMPTY);
            EnchantmentHelper.updateEnchantments(tool, m -> m.set(fortune, 3));
            // Isolate the Fortune sample from the first auto-smelt drop.
            for (ItemEntity drop : level.getEntitiesOfClass(ItemEntity.class,
                    new AABB(base).inflate(20.0), e -> e.getItem().is(Items.IRON_INGOT))) {
                drop.discard();
            }
            int fortuneTotal = 0;
            BlockPos firstFortune = base.offset(-2, 0, 5);
            for (int i = 0; i < 24; i++) {
                BlockPos pos = firstFortune.offset(i % 6, 0, i / 6);
                level.setBlockAndUpdate(pos, ironOre);
                boolean stop = RelicboundMod.RELICS.onBlockBreakBefore(
                        level, bot.player, pos, ironOre, null);
                helper.assertFalse(stop, "Forgeheart must handle every Fortune ore");
            }
            fortuneTotal = countDropped(level, new AABB(firstFortune).inflate(8.0),
                    Items.IRON_INGOT);
            helper.assertTrue(fortuneTotal >= 24,
                    "Fortune III must never reduce the smelted ingot count, got " + fortuneTotal);
            helper.assertTrue(fortuneTotal <= 96,
                    "Fortune III must respect a 1..4 multiplier per ore, got " + fortuneTotal);
            helper.assertTrue(fortuneTotal > 24,
                    "Fortune III must pay out a bonus across 24 ores, got " + fortuneTotal);

            // Copper ore auto-smelts into 2..5 Copper Ingots per ore.
            // Clear Fortune III so this sample measures the base copper yield.
            EnchantmentHelper.setEnchantments(tool, ItemEnchantments.EMPTY);
            BlockPos copperAnchor = base.offset(-3, 0, -4);
            AABB copperBox = new AABB(copperAnchor).inflate(6.0);
            for (ItemEntity drop : new ArrayList<>(level.getEntitiesOfClass(
                    ItemEntity.class, copperBox))) {
                drop.discard();
            }
            for (int i = 0; i < 8; i++) {
                BlockPos pos = copperAnchor.offset(i, 0, 0);
                BlockState copper = Blocks.COPPER_ORE.defaultBlockState();
                level.setBlockAndUpdate(pos, copper);
                helper.assertFalse(RelicboundMod.RELICS.onBlockBreakBefore(
                                level, bot.player, pos, copper, null),
                        "Forgeheart must auto-smelt copper ore");
                helper.assertTrue(level.getBlockState(pos).isAir(),
                        "copper ore must be consumed by auto-smelting");
            }
            int copperTotal = countDropped(level, copperBox, Items.COPPER_INGOT);
            helper.assertTrue(copperTotal >= 16 && copperTotal <= 40,
                    "8 copper ores must drop 2..5 ingots each (16..40), got " + copperTotal);

            // Nether gold ore auto-smelts into 2..6 Gold Nuggets (never ingots).
            BlockPos netherAnchor = base.offset(-3, 0, -2);
            AABB netherBox = new AABB(netherAnchor).inflate(6.0);
            for (ItemEntity drop : new ArrayList<>(level.getEntitiesOfClass(
                    ItemEntity.class, netherBox))) {
                drop.discard();
            }
            for (int i = 0; i < 8; i++) {
                BlockPos pos = netherAnchor.offset(i, 0, 0);
                BlockState netherGold = Blocks.NETHER_GOLD_ORE.defaultBlockState();
                level.setBlockAndUpdate(pos, netherGold);
                helper.assertFalse(RelicboundMod.RELICS.onBlockBreakBefore(
                                level, bot.player, pos, netherGold, null),
                        "Forgeheart must auto-smelt nether gold ore");
                helper.assertTrue(level.getBlockState(pos).isAir(),
                        "nether gold ore must be consumed by auto-smelting");
            }
            int nuggetTotal = countDropped(level, netherBox, Items.GOLD_NUGGET);
            helper.assertTrue(nuggetTotal >= 16 && nuggetTotal <= 48,
                    "8 nether gold ores must drop 2..6 nuggets each (16..48), got " + nuggetTotal);
            helper.assertTrue(countDropped(level, netherBox, Items.GOLD_INGOT) == 0,
                    "nether gold ore must never smelt into full gold ingots");

            // Silk Touch wins: Forgeheart must leave the ore block untouched so
            // the caller can perform the normal silk-touch break.
            EnchantmentHelper.setEnchantments(tool, ItemEnchantments.EMPTY);
            EnchantmentHelper.updateEnchantments(tool, m -> m.set(silkTouch, 1));
            BlockPos silkPos = base.offset(-3, 0, -3);
            level.setBlockAndUpdate(silkPos, ironOre);
            boolean silkStop = RelicboundMod.RELICS.onBlockBreakBefore(
                    level, bot.player, silkPos, ironOre, null);
            helper.assertTrue(silkStop,
                    "Silk Touch must make Forgeheart return true and skip auto-smelting");
            helper.assertTrue(level.getBlockState(silkPos).is(Blocks.IRON_ORE),
                    "the silk-touch ore must remain an ore block for the vanilla break");

            // Tree felling: a connected log column with leaves nearby is felled,
            // and each felled log consumes one durability.
            EnchantmentHelper.setEnchantments(tool, ItemEnchantments.EMPTY);
            int treeDamageBefore = tool.getDamageValue();
            BlockPos bottom = base.offset(8, 0, 0);
            BlockState logState = Blocks.OAK_LOG.defaultBlockState();
            for (int y = 0; y < 4; y++) {
                level.setBlockAndUpdate(bottom.offset(0, y, 0), logState);
            }
            BlockPos[] leaves = {
                    bottom.offset(2, 1, 0), bottom.offset(-2, 1, 0),
                    bottom.offset(0, 1, 2), bottom.offset(0, 1, -2)
            };
            for (BlockPos leaf : leaves) {
                level.setBlockAndUpdate(leaf, Blocks.OAK_LEAVES.defaultBlockState());
            }
            level.destroyBlock(bottom, false, bot.player);
            RelicboundMod.RELICS.onBlockBreakAfter(level, bot.player, bottom, logState, null);
            for (int y = 1; y < 4; y++) {
                helper.assertTrue(level.getBlockState(bottom.offset(0, y, 0)).isAir(),
                        "Forgeheart must fell connected log at y+" + y);
            }
            helper.assertTrue(tool.getDamageValue() > treeDamageBefore,
                    "tree felling must consume Forgeheart durability");

            // Protected event terrain: the guard must win before any break.
            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.KOTH);
            try {
                ServerLevel overworld = f.server.overworld();
                BlockPos eventPos = RelicboundMod.EVENTS.getEventPos();
                helper.assertTrue(eventPos != null, "KOTH must expose its event position");
                BlockPos rim = eventPos.offset(2, 0, 0);
                BlockState rimState = overworld.getBlockState(rim);
                helper.assertTrue(RelicboundMod.EVENTS.isProtectedEventBlock(rim),
                        "the KOTH gold rim must be a protected event block");
                boolean guardStop = RelicboundMod.RELICS.onBlockBreakBefore(
                        overworld, bot.player, rim, rimState, null);
                helper.assertTrue(guardStop,
                        "Forgeheart must refuse to break a protected event block");
                helper.assertTrue(overworld.getBlockState(rim).equals(rimState),
                        "the protected event block must be left untouched");
            } finally {
                RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            }
        });
    }

    // ==================================================================
    // 2. Architect's Scepter: modes, placement, undo, event/tourney guards
    // ==================================================================

    @GameTest(maxTicks = 12000)
    public void architectScepterModesUndoAndGuards(GameTestHelper helper) {
        runWhen(helper, "Architect's Scepter", RelicboundSystemsPlaytestGameTest::tournamentSlotFree, f -> {
            ServerLevel level = f.level;
            f.onCleanup(() -> RelicboundMod.EVENTS.finishCurrentEvent(f.server, true));
            Bot bot = f.bot("arch");
            BlockPos base = f.base(2);
            f.platform(base, 5);
            f.place(bot, base);
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
            bot.player.getInventory().setItem(1, new ItemStack(Items.STONE, 64));
            bot.player.getInventory().setSelectedSlot(0);

            architectAction(bot, "shape:LINE", "size:3", "mode:PLACE");
            String status = RelicboundMod.RELICS.getStatusLine(bot.player);
            helper.assertTrue(status.startsWith("Line 3"),
                    "the Scepter mode line must report Line 3, got " + status);
            helper.assertTrue(status.contains("Place"),
                    "the Scepter mode line must report Place, got " + status);

            int stoneBefore = countItem(bot.player, Items.STONE);
            BlockPos clicked = base.offset(2, 0, 1);
            level.setBlockAndUpdate(clicked, Blocks.STONE.defaultBlockState());
            BlockPos center = clicked.above();
            Direction dir = bot.player.getDirection();
            List<BlockPos> expected = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                BlockPos target = center.relative(dir, i);
                expected.add(target);
                level.setBlockAndUpdate(target, Blocks.AIR.defaultBlockState());
            }
            InteractionResult placed = RelicboundMod.RELICS.onUseBlock(
                    bot.player, level, InteractionHand.MAIN_HAND,
                    new BlockHitResult(Vec3.atCenterOf(clicked), Direction.UP, clicked, false));
            helper.assertTrue(placed == InteractionResult.SUCCESS,
                    "a valid Scepter placement must succeed, got " + placed);
            for (BlockPos target : expected) {
                helper.assertTrue(level.getBlockState(target).is(Blocks.STONE),
                        "the Scepter must place stone at " + target);
            }
            helper.assertTrue(countItem(bot.player, Items.STONE) == stoneBefore - 3,
                    "the Scepter must consume exactly 3 inventory stone blocks");

            helper.assertTrue(RelicboundMod.RELICS.undo(bot.player),
                    "the Scepter undo must accept the recorded placement");
            for (BlockPos target : expected) {
                helper.assertTrue(level.getBlockState(target).isAir(),
                        "undo must restore air at " + target);
            }
            helper.assertTrue(countItem(bot.player, Items.STONE) == stoneBefore,
                    "undo must refund every block it actually removed");

            // Event-terrain guard: Erase may not touch the KOTH pad.
            Bot guardBot = f.bot("archguard");
            f.place(guardBot, base.offset(-3, 0, -3));
            guardBot.player.getInventory().clearContent();
            guardBot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
            guardBot.player.getInventory().setSelectedSlot(0);
            architectAction(guardBot, "shape:LINE", "size:1", "mode:ERASE");

            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.KOTH);
            try {
                ServerLevel overworld = f.server.overworld();
                BlockPos eventPos = RelicboundMod.EVENTS.getEventPos();
                helper.assertTrue(eventPos != null, "KOTH must expose its event position");
                BlockPos rim = eventPos.offset(2, 0, 0);
                BlockState rimState = overworld.getBlockState(rim);
                helper.assertTrue(RelicboundMod.EVENTS.isProtectedEventBlock(rim),
                        "the KOTH rim must be protected from the Scepter");
                InteractionResult guarded = RelicboundMod.RELICS.onUseBlock(
                        guardBot.player, overworld, InteractionHand.MAIN_HAND,
                        new BlockHitResult(Vec3.atCenterOf(rim), Direction.UP, rim, false));
                helper.assertFalse(guarded == InteractionResult.SUCCESS,
                        "the Scepter must not erase protected event terrain");
                helper.assertTrue(overworld.getBlockState(rim).equals(rimState),
                        "the protected KOTH block must be unchanged");
            } finally {
                RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            }

            // Build-tournament plot guard: a builder can only edit their own
            // plot during the build phase.
            Bot builderA = f.bot("builda");
            Bot builderB = f.bot("buildb");
            f.place(builderA, base);
            f.place(builderB, base.offset(2, 0, 0));
            builderA.player.getInventory().clearContent();
            builderB.player.getInventory().clearContent();
            builderA.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));
            builderB.player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 3));

            f.onCleanup(() -> {
                if (RelicboundMod.TOURNAMENTS.isActive()) {
                    RelicboundMod.TOURNAMENTS.cancel(f.server);
                }
            });
            RelicboundMod.TOURNAMENTS.startSignup(f.server, TournamentManager.Mode.BUILD, false);
            helper.assertTrue(RelicboundMod.TOURNAMENTS.isActive(),
                    "the Build tournament signup must open");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.join(f.server, builderA.player),
                    "builder A must join the Build tournament");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.join(f.server, builderB.player),
                    "builder B must join the Build tournament");

            int buildY = RelicboundMod.CONFIG.arenaY + 1;
            int spacing = Math.max(16, RelicboundMod.CONFIG.buildPlotSpacing);
            BlockPos aPlot = new BlockPos(RelicboundMod.CONFIG.arenaX, buildY,
                    RelicboundMod.CONFIG.arenaZ);
            BlockPos bPlot = new BlockPos(RelicboundMod.CONFIG.arenaX + spacing, buildY,
                    RelicboundMod.CONFIG.arenaZ);

            // Signup is still normal survival: no temporary inventory, action,
            // progression or block-edit lock before the match actually starts.
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(builderA.player),
                    "Build signup must not use a temporary inventory");
            helper.assertFalse(ProgressionGuard.shouldSuppressProgression(builderA.player),
                    "Build signup must not suppress normal progression");
            helper.assertFalse(ProgressionGuard.isDropLocked(builderA.player),
                    "Build signup must allow normal item drops");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.isParticipant(builderA.player.getUUID()),
                    "builder A is registered for signup");
            helper.assertFalse(RelicboundMod.TOURNAMENTS.isInLiveTournament(builderA.player.getUUID()),
                    "signup is not a live tournament match");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.canModifyBlock(builderA.player, aPlot),
                    "signup players must be able to edit blocks at the prebuilt plots");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.canModifyBlock(builderA.player, bPlot),
                    "signup players must be able to edit blocks anywhere");

            helper.assertTrue(RelicboundMod.TOURNAMENTS.skipSignup(f.server),
                    "skipping signup must start the Build match");
            helper.assertTrue(SessionLock.hasExclusiveSession(builderA.player),
                    "a running Build tournament must be an exclusive session");
            helper.assertTrue(SessionLock.isProtectedTemporaryInventory(builderA.player),
                    "a Build tournament snapshot is a protected temporary inventory");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            builderA.player, false, "a duel") != null,
                    "a tournament participant must not enter a duel");
            helper.assertTrue(ProgressionGuard.shouldSuppressProgression(builderA.player),
                    "tournament progression must be suppressed");
            helper.assertTrue(ProgressionGuard.isDropLocked(builderA.player),
                    "Build Challenge participants must not drop plot items");

            helper.assertTrue(RelicboundMod.TOURNAMENTS.canModifyBlock(builderA.player, aPlot),
                    "a builder must be allowed to edit their own plot");
            helper.assertFalse(RelicboundMod.TOURNAMENTS.canModifyBlock(builderA.player, bPlot),
                    "a builder must not edit another builder's plot");
            helper.assertFalse(RelicboundMod.TOURNAMENTS.canModifyBlock(builderB.player, aPlot),
                    "the second builder must not edit the first plot");

            // Forgeheart must also honour the same tournament plot guard.
            ServerLevel overworld = f.server.overworld();
            BlockPos foreignBlock = bPlot.above();
            BlockState foreignOriginal = overworld.getBlockState(foreignBlock);
            f.onCleanup(() -> overworld.setBlockAndUpdate(foreignBlock, foreignOriginal));
            overworld.setBlockAndUpdate(foreignBlock, Blocks.STONE.defaultBlockState());
            builderA.player.setGameMode(GameType.SURVIVAL);
            builderA.player.setItemSlot(EquipmentSlot.MAINHAND,
                    RelicboundMod.RELICS.createRelicStack(RelicType.FORGEHEART));
            builderA.player.getInventory().setSelectedSlot(0);
            helper.assertTrue(RelicboundMod.RELICS.onBlockBreakBefore(
                            overworld, builderA.player, foreignBlock,
                            Blocks.STONE.defaultBlockState(), null),
                    "Forgeheart must refuse to break another builder's plot block");
            helper.assertTrue(overworld.getBlockState(foreignBlock).is(Blocks.STONE),
                    "the foreign plot block must remain untouched");

            RelicboundMod.TOURNAMENTS.cancel(f.server);
            overworld.setBlockAndUpdate(foreignBlock, foreignOriginal);
            helper.assertFalse(RelicboundMod.TOURNAMENTS.isActive(),
                    "cancelling the Build tournament must return the manager to idle");
            helper.assertFalse(SessionLock.hasExclusiveSession(builderA.player),
                    "cancelling must clear the tournament exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(builderA.player),
                    "cancelling must restore the builder's real inventory");
            helper.assertTrue(countItem(builderA.player, Items.DIAMOND) == 3,
                    "cancelling must restore builder A's inventory");
            helper.assertTrue(countItem(builderB.player, Items.EMERALD) == 3,
                    "cancelling must restore builder B's inventory");
        });
    }

    // ==================================================================
    // 2b. Architect's Scepter: actualConsumed, stack splitting, stale undo
    // ==================================================================

    @GameTest(maxTicks = 12000)
    public void architectActualConsumedStackSplitAndBlockEntityUndoGuard(GameTestHelper helper) {
        runWhen(helper, "Architect edge cases", RelicboundSystemsPlaytestGameTest::tournamentSlotFree, f -> {
            var config = RelicboundMod.CONFIG;
            int oldMaxBlocks = config.builderMaxBlocks;
            int oldMaxFill = config.builderMaxFillBlocks;
            double oldReach = config.builderReach;
            f.onCleanup(() -> {
                config.builderMaxBlocks = oldMaxBlocks;
                config.builderMaxFillBlocks = oldMaxFill;
                config.builderReach = oldReach;
            });
            config.builderMaxBlocks = 256;
            config.builderMaxFillBlocks = 256;
            config.builderReach = 32.0;

            ServerLevel level = f.level;
            Bot bot = f.bot("arch2");
            BlockPos base = f.base(3);
            f.platform(base, 7);
            f.place(bot, base);
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
            bot.player.getInventory().setSelectedSlot(0);
            bot.player.getInventory().setItem(1, new ItemStack(Items.STONE, 64));
            bot.player.getInventory().setItem(2, new ItemStack(Items.STONE, 17));

            // 9x9 fill (81 blocks) refunds across legal 64-max stacks on undo.
            architectAction(bot, "shape:FILL", "mode:PLACE");
            BlockPos cornerA = base.offset(-4, 2, -4);
            BlockPos cornerB = base.offset(4, 2, 4);
            for (BlockPos pos : BlockPos.betweenClosed(cornerA, cornerB)) {
                level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
            }
            builderUse(bot, level, cornerA, Direction.UP);
            builderUse(bot, level, cornerB, Direction.UP);
            builderUse(bot, level, cornerA, Direction.UP);

            int placedCount = 0;
            for (BlockPos pos : BlockPos.betweenClosed(cornerA, cornerB)) {
                if (level.getBlockState(pos).is(Blocks.STONE)) placedCount++;
            }
            helper.assertTrue(placedCount == 81,
                    "9x9 Scepter fill must place exactly 81 stone, got " + placedCount);
            helper.assertTrue(countItem(bot.player, Items.STONE) == 0,
                    "placing 81 stone must consume both source stacks");
            helper.assertTrue(RelicboundMod.RELICS.undo(bot.player),
                    "undo must accept the 81-block fill step");
            helper.assertTrue(countItem(bot.player, Items.STONE) == 81,
                    "undo must refund all 81 actually consumed blocks, got "
                            + countItem(bot.player, Items.STONE));
            int stoneStacks = 0;
            for (int i = 0; i < bot.player.getInventory().getContainerSize(); i++) {
                ItemStack stack = bot.player.getInventory().getItem(i);
                if (stack.is(Items.STONE)) {
                    helper.assertTrue(stack.getCount() <= stack.getMaxStackSize(),
                            "refunded stacks must respect max stack size, got " + stack.getCount());
                    stoneStacks++;
                }
            }
            helper.assertTrue(stoneStacks >= 2,
                    "81-block refund must split across legal stacks, got " + stoneStacks);

            // Partial placement records actualConsumed == 2, not the 3 attempted.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
            bot.player.getInventory().setSelectedSlot(0);
            bot.player.getInventory().setItem(1, new ItemStack(Items.STONE, 64));
            architectAction(bot, "shape:LINE", "size:3", "mode:PLACE");
            BlockPos clicked = base.offset(-2, 1, 0);
            level.setBlockAndUpdate(clicked, Blocks.STONE.defaultBlockState());
            Direction dir = bot.player.getDirection();
            BlockPos center = clicked.above();
            BlockPos first = center;
            BlockPos blocked = center.relative(dir, 1);
            BlockPos third = center.relative(dir, 2);
            level.setBlockAndUpdate(first, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(blocked, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(third, Blocks.AIR.defaultBlockState());
            builderUse(bot, level, clicked, Direction.UP);
            helper.assertTrue(level.getBlockState(first).is(Blocks.STONE)
                            && level.getBlockState(third).is(Blocks.STONE),
                    "two open line positions must receive stone");
            helper.assertTrue(countItem(bot.player, Items.STONE) == 62,
                    "only the two actually placed blocks may be consumed, got "
                            + countItem(bot.player, Items.STONE));
            helper.assertTrue(RelicboundMod.RELICS.undo(bot.player),
                    "undo must accept the partial 2-block placement step");
            helper.assertTrue(countItem(bot.player, Items.STONE) == 64,
                    "undo must refund actualConsumed (2), restoring 64 stone");
            helper.assertTrue(level.getBlockState(first).isAir()
                            && level.getBlockState(third).isAir(),
                    "undo must remove only the two blocks it placed");
            helper.assertTrue(level.getBlockState(blocked).is(Blocks.STONE),
                    "pre-existing blocker must not be erased");

            // Block-entity stale step is discarded instead of wedging earlier history.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER));
            bot.player.getInventory().setSelectedSlot(0);
            bot.player.getInventory().setItem(1, new ItemStack(Items.STONE, 64));
            architectAction(bot, "shape:LINE", "size:1", "mode:PLACE");
            BlockPos click1 = base.offset(-3, 1, 3);
            BlockPos click2 = click1.offset(2, 0, 0);
            level.setBlockAndUpdate(click1, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(click2, Blocks.STONE.defaultBlockState());
            BlockPos target1 = click1.above();
            BlockPos target2 = click2.above();
            level.setBlockAndUpdate(target1, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(target2, Blocks.AIR.defaultBlockState());
            builderUse(bot, level, click1, Direction.UP);
            builderUse(bot, level, click2, Direction.UP);
            helper.assertTrue(level.getBlockState(target1).is(Blocks.STONE)
                            && level.getBlockState(target2).is(Blocks.STONE),
                    "single-block placements must land");
            helper.assertTrue(countItem(bot.player, Items.STONE) == 62,
                    "two single-block placements consume two stone");
            level.setBlockAndUpdate(target2, Blocks.CHEST.defaultBlockState());
            helper.assertFalse(RelicboundMod.RELICS.undo(bot.player),
                    "a placed block replaced by a block entity is a stale step");
            helper.assertTrue(level.getBlockState(target2).is(Blocks.CHEST),
                    "undo must never wipe a block entity");
            helper.assertTrue(level.getBlockState(target1).is(Blocks.STONE),
                    "older valid placement must remain untouched by stale-step discard");
            helper.assertTrue(RelicboundMod.RELICS.undo(bot.player),
                    "earlier undo step must not be wedged behind the discarded stale step");
            helper.assertTrue(level.getBlockState(target1).isAir(),
                    "earlier placement must restore to air");
            helper.assertTrue(countItem(bot.player, Items.STONE) == 63,
                    "only the restored earlier block is refunded");
            helper.assertTrue(level.getBlockState(target2).is(Blocks.CHEST),
                    "the block entity must survive the earlier undo");

            // Erase mode must refuse block entities instead of deleting contents.
            architectAction(bot, "shape:LINE", "size:1", "mode:ERASE");
            BlockPos chestPos = base.offset(-2, 1, 3);
            level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
            InteractionResult erased = builderUse(bot, level, chestPos, Direction.UP);
            helper.assertFalse(erased == InteractionResult.SUCCESS,
                    "erase mode must not erase a block entity");
            helper.assertTrue(level.getBlockState(chestPos).is(Blocks.CHEST),
                    "the chest must survive the erase attempt");
            level.setBlockAndUpdate(chestPos, Blocks.AIR.defaultBlockState());
            level.setBlockAndUpdate(target2, Blocks.AIR.defaultBlockState());
        });
    }

    // ==================================================================
    // 3. 1C+1U cap, nested containers, Ender Chest strip, Mythic uniqueness
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void loadoutEnforcementEnderStripAndMythicUniqueness(GameTestHelper helper) {
        runNow(helper, "Loadout cap", f -> {
            ServerLevel level = f.level;
            Bot bot = f.bot("loadout");
            f.place(bot, f.base(2));
            bot.player.getInventory().clearContent();

            ItemStack blade = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
            ItemStack dawn = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
            ItemStack forge = RelicboundMod.RELICS.createRelicStack(RelicType.FORGEHEART);
            ItemStack zephyr = RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS);
            ItemStack scepter = RelicboundMod.RELICS.createRelicStack(RelicType.ARCHITECT_SCEPTER);

            bot.player.getInventory().setItem(0, blade);
            bot.player.getInventory().setItem(1, dawn);
            helper.assertTrue(RelicboundMod.RELICS.countCombatRelics(bot.player) == 2,
                    "two combat relic stacks must count as two combat relics");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "two combat relics must violate the 1C+1U cap");
            helper.assertFalse(RelicboundMod.RELICS.canUseRelic(bot.player),
                    "relic abilities must be locked while the loadout is invalid");

            bot.player.getInventory().setItem(1, ItemStack.EMPTY);
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "one combat relic must satisfy the cap");

            bot.player.getInventory().setItem(1, forge);
            bot.player.getInventory().setItem(2, zephyr);
            helper.assertTrue(RelicboundMod.RELICS.countUtilityRelics(bot.player) == 2,
                    "two utility relic stacks must count as two utility relics");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "two utility relics must violate the 1C+1U cap");

            bot.player.getInventory().setItem(3, scepter);
            helper.assertTrue(RelicboundMod.RELICS.countUtilityRelics(bot.player) == 2,
                    "the Architect's Scepter must not count as a utility relic");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "the Scepter exemption must not hide a real second utility relic");
            bot.player.getInventory().setItem(2, ItemStack.EMPTY);
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "one combat, one utility and the Scepter must be a valid loadout");

            // Nested shulker box.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0, blade);
            ItemStack shulker = new ItemStack(Items.SHULKER_BOX);
            shulker.set(DataComponents.CONTAINER,
                    ItemContainerContents.fromItems(List.of(dawn.copy())));
            bot.player.getInventory().setItem(1, shulker);
            helper.assertTrue(RelicboundMod.RELICS.countCombatRelics(bot.player) == 2,
                    "a combat relic inside a shulker box must count toward the cap");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "a shulker-hidden relic must not bypass the loadout cap");

            // Nested bundle.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0, blade);
            ItemStack bundle = new ItemStack(Items.BUNDLE);
            bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(
                    List.of(ItemStackTemplate.fromNonEmptyStack(dawn.copy()))));
            bot.player.getInventory().setItem(1, bundle);
            helper.assertTrue(RelicboundMod.RELICS.countCombatRelics(bot.player) == 2,
                    "a combat relic inside a bundle must count toward the cap");

            // Cursor stack.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0, blade);
            bot.player.containerMenu.setCarried(dawn.copy());
            helper.assertTrue(RelicboundMod.RELICS.countCombatRelics(bot.player) == 2,
                    "a combat relic on the cursor must count toward the cap");
            bot.player.containerMenu.setCarried(ItemStack.EMPTY);

            // Scepter exemption in isolation.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0, scepter);
            helper.assertTrue(RelicboundMod.RELICS.countUtilityRelics(bot.player) == 0,
                    "a lone Scepter must count as zero utility relics");
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "a lone Scepter must always be a valid loadout");

            // Ender Chest relic stripping: the sweep returns relics to the
            // owner's inventory, never leaving one hidden in the ender chest.
            bot.player.getInventory().clearContent();
            var ender = bot.player.getEnderChestInventory();
            for (int i = 0; i < ender.getContainerSize(); i++) ender.setItem(i, ItemStack.EMPTY);
            ender.setItem(0, zephyr.copy());
            helper.assertTrue(RelicboundMod.RELICS.getRelicType(ender.getItem(0)) == RelicType.ZEPHYR_BOOTS,
                    "the test must stage a Zephyr Boots in the Ender Chest");
            RelicboundMod.RELICS.tickPlayers(f.server);
            helper.assertTrue(ender.getItem(0).isEmpty(),
                    "the relic sweep must clear relics out of the Ender Chest");
            helper.assertTrue(countItem(bot.player, RelicboundItems.ZEPHYR_BOOTS) >= 1,
                    "the stripped relic must be returned to the owner's inventory");

            // Mythic 1-of-1 uniqueness: an unknown instance UID is confiscated.
            // Spawn bots are OP for build gates, and OP/Creative players are
            // allowed to adopt a locally spawned Mythic (Bug 1B), so drop OP
            // first to exercise the ordinary survival anti-dupe path.
            f.server.getPlayerList().deop(new NameAndId(bot.id, bot.name));
            bot.player.getInventory().clearContent();
            ItemStack bogusMythic = RelicboundMod.RELICS.createMythicStack(
                    RelicType.PHANTOM_BLADE, "bogus-" + UUID.randomUUID());
            helper.assertTrue(RelicboundMod.RELICS.isMythicStack(bogusMythic),
                    "a Mythic stack must identify itself as mythic");
            helper.assertTrue(RelicboundMod.RELICS.getMythicUid(bogusMythic).startsWith("bogus-"),
                    "the test must stamp a deliberately invalid Mythic UID");
            bot.player.getInventory().setItem(0, bogusMythic);
            RelicboundMod.RELICS.tickPlayers(f.server);
            helper.assertTrue(countItem(bot.player, RelicboundItems.MYTHIC_PHANTOM_BLADE) == 0,
                    "the anti-dupe sweep must confiscate an invalid Mythic UID");
        });
    }

    // ==================================================================
    // 4. Relic enchant compatibility / lore, Infinity, Zephyr fall immunity
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void relicEnchantmentsAndZephyrFallClamp(GameTestHelper helper) {
        runNow(helper, "Relic enchantments/Zephyr", f -> {
            ServerLevel level = f.level;
            Bot bot = f.bot("ench");
            f.place(bot, f.base(2));
            bot.player.getInventory().clearContent();

            // /give path: registration defaults carry lore and glint even with
            // no CustomData tags at all.
            for (RelicType type : RelicType.values()) {
                ItemStack plain = new ItemStack(type.getItem());
                ItemLore lore = plain.get(DataComponents.LORE);
                helper.assertTrue(lore != null && !lore.lines().isEmpty(),
                        "/give default lore must exist for " + type.displayName);
                helper.assertTrue(Boolean.TRUE.equals(
                                plain.get(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)),
                        "relics must default to an enchantment glint for " + type.displayName);
            }

            helper.assertTrue(RelicboundItems.SOULREAPER_BOW.builtInRegistryHolder()
                            .is(ItemTags.BOW_ENCHANTABLE),
                    "Soulreaper Bow must be bow-enchantable (Infinity/Power/Flame)");
            helper.assertTrue(RelicboundItems.MYTHIC_SOULREAPER_BOW.builtInRegistryHolder()
                            .is(ItemTags.BOW_ENCHANTABLE),
                    "Mythic Soulreaper Bow must be bow-enchantable");
            helper.assertTrue(RelicboundItems.BLOODFANG_MACE.builtInRegistryHolder()
                            .is(ItemTags.MACE_ENCHANTABLE),
                    "Blackhand must be mace-enchantable (Breach/Density/Wind Burst)");
            helper.assertTrue(RelicboundItems.MYTHIC_BLACKHAND.builtInRegistryHolder()
                            .is(ItemTags.MACE_ENCHANTABLE),
                    "Mythic Blackhand must be mace-enchantable");
            helper.assertTrue(RelicboundItems.PHANTOM_BLADE.builtInRegistryHolder()
                            .is(ItemTags.SHARP_WEAPON_ENCHANTABLE),
                    "Phantom Blade must accept Sharpness");
            helper.assertTrue(RelicboundItems.FORGEHEART.builtInRegistryHolder()
                            .is(ItemTags.MINING_ENCHANTABLE),
                    "Forgeheart must accept Efficiency");
            helper.assertTrue(RelicboundItems.FORGEHEART.builtInRegistryHolder()
                            .is(ItemTags.MINING_LOOT_ENCHANTABLE),
                    "Forgeheart must accept Fortune/Silk Touch");
            helper.assertTrue(RelicboundItems.ZEPHYR_BOOTS.builtInRegistryHolder()
                            .is(ItemTags.FOOT_ARMOR_ENCHANTABLE),
                    "Zephyr Boots must accept boot enchantments");

            Holder<Enchantment> breach = enchantment(level, Enchantments.BREACH);
            Holder<Enchantment> sharpness = enchantment(level, Enchantments.SHARPNESS);
            Holder<Enchantment> infinity = enchantment(level, Enchantments.INFINITY);

            ItemStack mace = RelicboundMod.RELICS.createRelicStack(RelicType.BLOODFANG_MACE);
            EnchantmentHelper.updateEnchantments(mace, m -> m.set(breach, 4));
            helper.assertTrue(EnchantmentHelper.getItemEnchantmentLevel(breach, mace) == 4,
                    "Breach IV must apply to Blackhand");

            ItemStack sword = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
            EnchantmentHelper.updateEnchantments(sword, m -> m.set(sharpness, 5));
            helper.assertTrue(EnchantmentHelper.getItemEnchantmentLevel(sharpness, sword) == 5,
                    "Sharpness V must apply to Phantom Blade");

            ItemStack bow = RelicboundMod.RELICS.createRelicStack(RelicType.SOULREAPER_BOW);
            EnchantmentHelper.updateEnchantments(bow, m -> m.set(infinity, 1));
            helper.assertTrue(EnchantmentHelper.getItemEnchantmentLevel(infinity, bow) == 1,
                    "Infinity must apply to Soulreaper Bow");

            // Actual Infinity behaviour: Soul Piercer must fire with no arrows
            // when the bow is enchanted, and stay silent without Infinity.
            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0, bow);
            bot.player.getInventory().setSelectedSlot(0);
            helper.assertTrue(RelicboundMod.RELICS.canUseRelic(bot.player),
                    "one combat relic must be usable");
            RelicboundMod.RELICS.handleArchitectAction(bot.player, "relic_key");
            helper.assertTrue(RelicboundMod.RELICS.getCooldownRemainingSec(
                            bot.player, RelicType.SOULREAPER_BOW.ability2CooldownKey) > 0,
                    "Infinity Soul Piercer must fire without consuming an arrow");

            Bot noInfinity = f.bot("noinf");
            f.place(noInfinity, f.base(2).offset(2, 0, 2));
            noInfinity.player.getInventory().clearContent();
            noInfinity.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.SOULREAPER_BOW));
            noInfinity.player.getInventory().setSelectedSlot(0);
            RelicboundMod.RELICS.handleArchitectAction(noInfinity.player, "relic_key");
            helper.assertTrue(RelicboundMod.RELICS.getCooldownRemainingSec(
                            noInfinity.player, RelicType.SOULREAPER_BOW.ability2CooldownKey) == 0,
                    "Soul Piercer without Infinity and without arrows must not fire");

            // Mythic lore is complete and distinct.
            ItemStack mythic = RelicboundMod.RELICS.createMythicStack(
                    RelicType.PHANTOM_BLADE, UUID.randomUUID().toString());
            ItemLore mythicLore = mythic.get(DataComponents.LORE);
            helper.assertTrue(mythicLore != null && mythicLore.lines().size() >= 6,
                    "Mythic relics must carry the full multi-line lore");
            helper.assertTrue(mythicLore.lines().get(0).getString().contains("1-of-1"),
                    "Mythic lore must advertise the 1-of-1 server-unique status");

            // Zephyr fall immunity: the real ALLOW_DAMAGE handler cancels all
            // fall damage while the boots are equipped.
            //
            // Synthetic bots have no real client, so vanilla keeps them
            // invulnerable until the 60-tick client-load timeout elapses
            // (ServerPlayer#isInvulnerableTo checks hasClientLoaded()). Send the
            // same acknowledgement a real client sends once its world loads so
            // fall damage behaves exactly as it does in production.
            Bot zephyrBot = f.bot("zephyr");
            zephyrBot.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.place(zephyrBot, f.base(2).offset(-2, 0, 2));
            zephyrBot.player.getInventory().clearContent();
            zephyrBot.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            zephyrBot.player.setHealth(zephyrBot.player.getMaxHealth());
            float zephyrHealth = zephyrBot.player.getHealth();
            zephyrBot.player.hurtServer(level, level.damageSources().fall(), 8.0f);
            helper.assertTrue(zephyrBot.player.getHealth() == zephyrHealth,
                    "Zephyr Boots must cancel the entire 8-damage fall");
            helper.assertTrue(RelicboundMod.RELICS.getStatusLine(zephyrBot.player)
                            .contains("Updraft"),
                    "the Zephyr HUD line must advertise Updraft");

            Bot fallControl = f.bot("fallctl");
            fallControl.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
            f.place(fallControl, f.base(2).offset(-4, 0, 2));
            fallControl.player.getInventory().clearContent();
            fallControl.player.setHealth(fallControl.player.getMaxHealth());
            float controlHealth = fallControl.player.getHealth();
            fallControl.player.hurtServer(level, level.damageSources().fall(), 8.0f);
            helper.assertTrue(fallControl.player.getHealth() < controlHealth,
                    "a player without Zephyr Boots must still take fall damage");
        });
    }

    // ==================================================================
    // 5. World events: Blood Moon, Blackout, terrain rollback, Waystone lock
    // ==================================================================

    @GameTest(maxTicks = 12000)
    public void worldEventsBloodMoonBlackoutAndRollback(GameTestHelper helper) {
        runWhen(helper, "World events", RelicboundSystemsPlaytestGameTest::eventSlotFree, f -> {
            ServerLevel level = f.level;
            ServerLevel overworld = f.server.overworld();
            f.onCleanup(() -> RelicboundMod.EVENTS.finishCurrentEvent(f.server, true));
            Bot hunter = f.bot("evhunt");
            Bot other = f.bot("evother");
            f.place(hunter, f.base(2));
            f.place(other, f.base(2).offset(3, 0, 0));

            // Blood Moon: one extra loot roll for Enemy kills, none for passive
            // mobs or players.
            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.BLOOD_MOON);
            helper.assertTrue(RelicboundMod.EVENTS.getActiveEvent()
                            == EventManager.EventKind.BLOOD_MOON,
                    "Blood Moon must become the active event");
            RecordingZombie zombie = new RecordingZombie(level);
            zombie.setPos(hunter.player.getX() + 2.0, hunter.player.getY(),
                    hunter.player.getZ() + 2.0);
            level.addFreshEntity(zombie);
            f.onCleanup(zombie::discard);
            RelicboundMod.EVENTS.onEntityDeath(f.server, zombie, hunter.player);
            helper.assertTrue(zombie.rolls == 1,
                    "Blood Moon must roll exactly one bonus hostile loot table, got " + zombie.rolls);

            Pig pig = new Pig(EntityTypes.PIG, level);
            pig.setPos(hunter.player.getX() - 2.0, hunter.player.getY(),
                    hunter.player.getZ() - 2.0);
            level.addFreshEntity(pig);
            f.onCleanup(pig::discard);
            int pigDropsBefore = countDropped(level, pig.blockPosition(), Items.PORKCHOP);
            RelicboundMod.EVENTS.onEntityDeath(f.server, pig, hunter.player);
            helper.assertTrue(countDropped(level, pig.blockPosition(), Items.PORKCHOP) == pigDropsBefore,
                    "Blood Moon must not grant passive mobs a bonus drop roll");
            RelicboundMod.EVENTS.onEntityDeath(f.server, other.player, hunter.player);
            RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            helper.assertTrue(RelicboundMod.EVENTS.getActiveEvent()
                            == EventManager.EventKind.NONE,
                    "Blood Moon must clean up to NONE");

            // Blackout: a synthetic team hides nametags, then restores each
            // player's exact previous scoreboard team.
            Scoreboard scoreboard = f.server.getScoreboard();
            String suffix = Integer.toHexString(SCENARIO_IDS.incrementAndGet());
            String alphaName = "ptalpha" + suffix;
            String betaName = "ptbeta" + suffix;
            PlayerTeam alpha = scoreboard.addPlayerTeam(alphaName);
            PlayerTeam beta = scoreboard.addPlayerTeam(betaName);
            f.onCleanup(() -> {
                if (scoreboard.getPlayerTeam(alphaName) != null) scoreboard.removePlayerTeam(alpha);
                if (scoreboard.getPlayerTeam(betaName) != null) scoreboard.removePlayerTeam(beta);
            });
            scoreboard.addPlayerToTeam(hunter.player.getScoreboardName(), alpha);
            scoreboard.addPlayerToTeam(other.player.getScoreboardName(), beta);

            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.BLACKOUT);
            try {
                PlayerTeam blackout = scoreboard.getPlayerTeam(EventManager.BLACKOUT_TEAM);
                helper.assertTrue(blackout != null, "Blackout must create its synthetic team");
                helper.assertTrue(blackout.getName().equals(
                                scoreboard.getPlayersTeam(hunter.player.getScoreboardName()).getName()),
                        "the hunter must be moved onto the Blackout team");
                helper.assertTrue(blackout.getName().equals(
                                scoreboard.getPlayersTeam(other.player.getScoreboardName()).getName()),
                        "the second player must be moved onto the Blackout team");
            } finally {
                RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            }
            helper.assertTrue(scoreboard.getPlayerTeam(EventManager.BLACKOUT_TEAM) == null,
                    "Blackout cleanup must remove the synthetic team");
            helper.assertTrue(scoreboard.getPlayersTeam(hunter.player.getScoreboardName()) != null
                            && scoreboard.getPlayersTeam(hunter.player.getScoreboardName())
                            .getName().equals(alphaName),
                    "the hunter must return to their original team");
            helper.assertTrue(scoreboard.getPlayersTeam(other.player.getScoreboardName()) != null
                            && scoreboard.getPlayersTeam(other.player.getScoreboardName())
                            .getName().equals(betaName),
                    "the second player must return to their original team");
            scoreboard.removePlayerTeam(alpha);
            scoreboard.removePlayerTeam(beta);

            // KOTH: placed event terrain is protected while live and restored
            // when the event ends.
            Path marker = f.server.getWorldPath(LevelResource.DATA)
                    .resolve("relicbound_event_marker.json");
            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.KOTH);
            BlockPos kothCenter = RelicboundMod.EVENTS.getEventPos();
            helper.assertTrue(kothCenter != null, "KOTH must expose its center");
            helper.assertTrue(scoreboard.getPlayerTeam(EventManager.BLACKOUT_TEAM) == null,
                    "the blackout team must stay gone");
            helper.assertTrue(overworld.getBlockState(kothCenter).is(Blocks.SEA_LANTERN),
                    "the KOTH center must be a sea lantern");
            BlockPos kothRim = kothCenter.offset(2, 0, 0);
            helper.assertTrue(RelicboundMod.EVENTS.isProtectedEventBlock(kothRim),
                    "the KOTH rim must be protected");
            helper.assertTrue(Files.exists(marker),
                    "a live event with terrain must write its crash marker");
            RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            helper.assertTrue(RelicboundMod.EVENTS.getActiveEvent()
                            == EventManager.EventKind.NONE,
                    "KOTH must clean up to NONE");
            helper.assertFalse(overworld.getBlockState(kothCenter).is(Blocks.SEA_LANTERN),
                    "KOTH terrain must be restored on finish");
            helper.assertFalse(RelicboundMod.EVENTS.isProtectedEventBlock(kothRim),
                    "finished event terrain must no longer be protected");
            helper.assertFalse(Files.exists(marker),
                    "finishing an event must delete the crash marker");

            // Meteor Shower: guards are event entities and must be discarded,
            // while the loot core is restored.
            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.METEOR_SHOWER);
            BlockPos meteorCenter = RelicboundMod.EVENTS.getEventPos();
            helper.assertTrue(meteorCenter != null, "Meteor Shower must expose its center");
            BlockPos chestPos = meteorCenter.above();
            helper.assertTrue(overworld.getBlockState(chestPos).is(Blocks.CHEST),
                    "Meteor Shower must place its loot chest");
            List<LivingEntity> guards = overworld.getEntitiesOfClass(LivingEntity.class,
                    new AABB(meteorCenter).inflate(12.0),
                    e -> e.getCustomName() != null
                            && e.getCustomName().getString().contains("Meteor Guard"));
            helper.assertFalse(guards.isEmpty(),
                    "Meteor Shower must spawn at least one guard");
            RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            for (LivingEntity guard : guards) {
                helper.assertTrue(guard.isRemoved(),
                        "Meteor guards must be discarded when the event finishes");
            }
            helper.assertFalse(overworld.getBlockState(chestPos).is(Blocks.CHEST),
                    "the Meteor loot chest must not survive the event");
            helper.assertFalse(Files.exists(marker),
                    "Meteor cleanup must delete the crash marker");

            // Bounty Hunt + combat lock inputs. Waystones is a soft dependency;
            // when present the guard must hard-lock, when absent the event and
            // combat-tag primitives still have to be correct. Simulate both
            // carts having been online beyond the 2-minute fresh-login grace.
            try {
                java.lang.reflect.Field loginSeen = EventManager.class
                        .getDeclaredField("playerLoginSeenMillis");
                loginSeen.setAccessible(true);
                @SuppressWarnings("unchecked")
                java.util.Map<UUID, Long> seen =
                        (java.util.Map<UUID, Long>) loginSeen.get(RelicboundMod.EVENTS);
                long established = System.currentTimeMillis() - 180_000L;
                seen.put(hunter.id, established);
                seen.put(other.id, established);
            } catch (ReflectiveOperationException e) {
                throw new AssertionError("could not simulate established logins", e);
            }
            RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.BOUNTY_HUNT);
            helper.assertTrue(RelicboundMod.EVENTS.isBountyActive(),
                    "Bounty Hunt must become active with two eligible players online");
            try {
                RelicboundMod.EVENTS.markPvpCombat(hunter.player, other.player);
                helper.assertTrue(RelicboundMod.EVENTS.isCombatTagged(hunter.player.getUUID()),
                        "PvP combat must tag the attacker");
                helper.assertTrue(RelicboundMod.EVENTS.isCombatTagged(other.player.getUUID()),
                        "PvP combat must tag the victim");
                helper.assertTrue(RelicboundMod.EVENTS.combatTagRemainingMillis(
                                hunter.player.getUUID()) > 0,
                        "the combat tag must have a live remaining duration");
                if (WaystoneGuard.isAvailable()) {
                    helper.assertTrue(WaystoneGuard.shouldLock(hunter.player),
                            "Waystones must be locked during an active bounty");
                } else {
                    helper.assertFalse(WaystoneGuard.isAvailable(),
                            "Waystones is absent in the lean GameTest server, so the guard is inert by design");
                }
                RelicboundMod.EVENTS.clearCombatTag(hunter.player.getUUID());
                RelicboundMod.EVENTS.clearCombatTag(other.player.getUUID());
                helper.assertFalse(RelicboundMod.EVENTS.isCombatTagged(hunter.player.getUUID()),
                        "clearing the combat tag must unlock the attacker");
            } finally {
                RelicboundMod.EVENTS.finishCurrentEvent(f.server, true);
            }
            helper.assertFalse(RelicboundMod.EVENTS.isBountyActive(),
                    "Bounty Hunt must clean up to NONE");
        });
    }

    // ==================================================================
    // 5b. KOTH shared hill meter (actual tickKoth production path)
    // ==================================================================

    @GameTest(maxTicks = 3000)
    public void kothSharedMeterTickBehavior(GameTestHelper helper) {
        runWhen(helper, "KOTH shared meter", RelicboundSystemsPlaytestGameTest::eventSlotFree, f -> {
            ServerLevel overworld = f.server.overworld();
            f.onCleanup(() -> RelicboundMod.EVENTS.finishCurrentEvent(f.server, true));
            int oldCap = RelicboundMod.CONFIG.kothCaptureSeconds;
            int oldGrace = RelicboundMod.CONFIG.kothDecayGraceSeconds;
            int oldRate = RelicboundMod.CONFIG.kothDecayRatePercent;
            String teamName = "ptkoth" + Integer.toHexString(SCENARIO_IDS.incrementAndGet());
            Scoreboard scoreboard = f.server.getScoreboard();
            PlayerTeam team = null;
            Bot a = f.bot("kotha");
            Bot b = f.bot("kothb");
            Bot c = f.bot("kothc");
            try {
                RelicboundMod.CONFIG.kothCaptureSeconds = 4;
                RelicboundMod.CONFIG.kothDecayGraceSeconds = 2;
                RelicboundMod.CONFIG.kothDecayRatePercent = 50;
                team = scoreboard.addPlayerTeam(teamName);
                PlayerTeam kothTeam = team;
                f.onCleanup(() -> {
                    if (scoreboard.getPlayerTeam(teamName) != null) {
                        scoreboard.removePlayerTeam(kothTeam);
                    }
                    RelicboundMod.CONFIG.kothCaptureSeconds = oldCap;
                    RelicboundMod.CONFIG.kothDecayGraceSeconds = oldGrace;
                    RelicboundMod.CONFIG.kothDecayRatePercent = oldRate;
                });
                scoreboard.addPlayerToTeam(a.player.getScoreboardName(), kothTeam);
                scoreboard.addPlayerToTeam(b.player.getScoreboardName(), kothTeam);

                Method tickKoth = EventManager.class.getDeclaredMethod(
                        "tickKoth", MinecraftServer.class, long.class);
                tickKoth.setAccessible(true);
                Field progressField = EventManager.class.getDeclaredField("kothProgress");
                progressField.setAccessible(true);
                Field holderField = EventManager.class.getDeclaredField("kothHolder");
                holderField.setAccessible(true);
                Field emptyField = EventManager.class.getDeclaredField("kothEmptySeconds");
                emptyField.setAccessible(true);
                Field barField = EventManager.class.getDeclaredField("bossBar");
                barField.setAccessible(true);

                RelicboundMod.EVENTS.startEvent(f.server, EventManager.EventKind.KOTH);
                BlockPos center = RelicboundMod.EVENTS.getEventPos();
                helper.assertTrue(center != null, "KOTH must expose its pad center");
                BlockPos pad = center.above();
                BlockPos offPad = center.offset(20, 1, 0);
                f.place(a, pad);
                f.place(b, pad);
                f.place(c, offPad);
                a.player.setOnGround(true);
                b.player.setOnGround(true);
                c.player.setOnGround(true);
                a.player.setDeltaMovement(Vec3.ZERO);
                b.player.setDeltaMovement(Vec3.ZERO);
                c.player.setDeltaMovement(Vec3.ZERO);

                // Allied ring captures and picks the first player as holder.
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 600L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 1.0),
                        "allied uncontested ring must gain 1 capture-second per tick");
                helper.assertTrue(a.id.equals((UUID) holderField.get(RelicboundMod.EVENTS)),
                        "the first ring player becomes holder on a fresh capture");

                // Holder leaves: ally remains, progress continues and lead relays.
                f.place(a, offPad);
                a.player.setOnGround(true);
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 599L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 2.0),
                        "progress must continue after the holder leaves when an ally remains");
                helper.assertTrue(b.id.equals((UUID) holderField.get(RelicboundMod.EVENTS)),
                        "lead/holder must relay to the remaining ring player");

                // Enemy joins: ring is contested, progress pauses (no gain/decay).
                f.place(c, pad);
                c.player.setOnGround(true);
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 598L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 2.0),
                        "contested ring must pause the shared meter");
                helper.assertTrue(b.id.equals((UUID) holderField.get(RelicboundMod.EVENTS)),
                        "contested ticks keep the existing holder until a new uncontested tick");
                Object bar = barField.get(RelicboundMod.EVENTS);
                Method barName = bar.getClass().getMethod("getName");
                String contestedName = ((Component) barName.invoke(bar)).getString();
                helper.assertTrue(contestedName.contains("CONTESTED"),
                        "contested boss bar must show CONTESTED, got: " + contestedName);

                // Empty ring: 2s grace holds progress, then 50% decay (0.5/sec).
                f.place(b, offPad);
                b.player.setOnGround(true);
                f.place(c, offPad);
                c.player.setOnGround(true);
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 597L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 2.0),
                        "empty ring tick 1 stays inside 2s grace");
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 596L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 2.0),
                        "empty ring tick 2 stays inside 2s grace");
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 595L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 1.5),
                        "post-grace empty ring must decay at 50% of capture speed");
                String decayingName = ((Component) barName.invoke(bar)).getString();
                helper.assertTrue(decayingName.contains("DECAYING"),
                        "post-grace boss bar must show DECAYING, got: " + decayingName);

                // Ally returns: continues from decayed value and then wins at cap.
                f.place(b, pad);
                b.player.setOnGround(true);
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 594L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 2.5),
                        "returning uncontested player continues from the decayed shared value");
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 593L);
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 3.5),
                        "returning uncontested player continues gaining capture seconds");
                tickKoth.invoke(RelicboundMod.EVENTS, f.server, 592L);
                helper.assertTrue(RelicboundMod.EVENTS.getActiveEvent()
                                == EventManager.EventKind.NONE,
                        "reaching the cap while uncontested must call winKoth and finish");
                helper.assertTrue(holderField.get(RelicboundMod.EVENTS) == null,
                        "finish/reset must clear the KOTH holder");
                helper.assertTrue(near((Double) progressField.get(RelicboundMod.EVENTS), 0.0),
                        "finish/reset must clear kothProgress");
                helper.assertTrue(((Integer) emptyField.get(RelicboundMod.EVENTS)) == 0,
                        "finish/reset must clear kothEmptySeconds");
                helper.assertTrue(countItem(b.player, Items.DIAMOND) >= 8,
                        "the ring lead must still receive the winner's 8 diamonds");
            } catch (Throwable t) {
                throw new AssertionError("KOTH shared meter GameTest failed", t);
            } finally {
                RelicboundMod.CONFIG.kothCaptureSeconds = oldCap;
                RelicboundMod.CONFIG.kothDecayGraceSeconds = oldGrace;
                RelicboundMod.CONFIG.kothDecayRatePercent = oldRate;
                if (scoreboard.getPlayerTeam(teamName) != null) {
                    scoreboard.removePlayerTeam(team);
                }
            }
        });
    }

    // ==================================================================
    // 6. Parkour: line/spiral manifest, Option 1 preloaded metadata + reset
    // ==================================================================

    @GameTest(maxTicks = 20000)
    public void parkourCoursesManifestAndResetMechanics(GameTestHelper helper) {
        runWhen(helper, "Parkour", RelicboundSystemsPlaytestGameTest::tournamentSlotFree, f -> {
            // Option 1 catalogue: two real, preloaded void-dimension courses.
            List<ParkourCourse> courses = ParkourCourse.loadAll();
            helper.assertTrue(courses.size() == 2,
                    "courses.json must expose line and spiral, got " + courses.size());
            Set<String> ids = new HashSet<>();
            for (ParkourCourse course : courses) {
                ids.add(course.id());
            }
            helper.assertTrue(ids.equals(Set.of("line", "spiral")),
                    "the bundled course ids must be line/spiral, got " + ids);
            for (ParkourCourse course : courses) {
                helper.assertTrue(course.preloaded(),
                        "course '" + course.id() + "' must be a preloaded .mca course");
                helper.assertTrue(ParkourCourse.DEFAULT_DIMENSION.equals(course.dimension()),
                        "course '" + course.id() + "' must use relicbound:parkour");
                helper.assertTrue(!course.fallbackStructure().isBlank(),
                        "course '" + course.id() + "' must keep an emergency fallback");
                Identifier fallbackId = Identifier.parse(course.fallbackStructure());
                var template = f.server.getStructureManager().get(fallbackId);
                helper.assertTrue(template.isPresent(),
                        "the fallback structure for course '" + course.id()
                                + "' must resolve in-game");
                var size = template.get().getSize();
                helper.assertTrue(size.getX() > 0 && size.getY() > 0 && size.getZ() > 0,
                        "course '" + course.id() + "' must have a non-empty fallback NBT");
                helper.assertTrue(course.checkpoints().size() >= 4
                                && course.checkpoints().size() <= 6,
                        "course '" + course.id() + "' must declare 4-6 checkpoints");
                helper.assertTrue(course.finish().radius() > 0,
                        "course '" + course.id() + "' must have a positive finish radius");
                helper.assertTrue(course.spawn().y() > -64 && course.spawn().y() < 320,
                        "course '" + course.id() + "' spawn must fit relicbound:parkour");
                for (ParkourCourse.Checkpoint cp : course.checkpoints()) {
                    helper.assertTrue(cp.fallBelowY() < cp.y(),
                            "course '" + course.id() + "' checkpoint fall limit must be below it");
                }
            }

            // A lean GameTest world has no installed .mca regions, so exercise
            // the documented procedural fallback for the live reset mechanics.
            var config = RelicboundMod.CONFIG;
            boolean oldUseStructureParkour = config.useStructureParkour;
            int oldParkourX = config.parkourX;
            int oldParkourY = config.parkourY;
            int oldParkourZ = config.parkourZ;
            List<String> oldCourses = config.parkourCourses;
            f.onCleanup(() -> {
                config.useStructureParkour = oldUseStructureParkour;
                config.parkourX = oldParkourX;
                config.parkourY = oldParkourY;
                config.parkourZ = oldParkourZ;
                config.parkourCourses = oldCourses;
                if (RelicboundMod.TOURNAMENTS.isActive()) {
                    RelicboundMod.TOURNAMENTS.cancel(f.server);
                }
            });
            config.useStructureParkour = false;
            config.parkourX = 0;
            config.parkourZ = 0;
            config.parkourY = 220;

            Bot racer = f.bot("racer");
            BlockPos returnPos = f.base(2);
            f.place(racer, returnPos);
            racer.player.getInventory().clearContent();
            racer.player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 5));

            RelicboundMod.TOURNAMENTS.startSignup(f.server, TournamentManager.Mode.PARKOUR, false);
            helper.assertTrue(RelicboundMod.TOURNAMENTS.isActive(),
                    "the Parkour signup must open");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.join(f.server, racer.player),
                    "the racer must join the Parkour tournament");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.skipSignup(f.server),
                    "skipping signup must start the Parkour match");
            helper.assertFalse(RelicboundMod.TOURNAMENTS.startParkourPractice(
                            f.server, racer.player, null),
                    "solo practice must be refused while a Parkour tournament is active");
            helper.assertTrue(SessionLock.hasExclusiveSession(racer.player),
                    "an active Parkour race is an exclusive session");
            helper.assertTrue(SessionLock.isProtectedTemporaryInventory(racer.player),
                    "an active Parkour racer carries a temporary vaulted inventory");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            racer.player, false, "a duel") != null,
                    "a racer must not enter another exclusive session");
            helper.assertTrue(ProgressionGuard.shouldSuppressProgression(racer.player),
                    "tournament race progression must be suppressed");

            helper.assertTrue(racer.player.gameMode() == GameType.ADVENTURE,
                    "parkour racers must be put into Adventure mode");
            helper.assertTrue(countItem(racer.player, Items.DIAMOND) == 0,
                    "the racer's real inventory must be vaulted during the race");
            helper.assertTrue(isParkourTool(racer.player.getInventory().getItem(0), "checkpoint"),
                    "slot 0 must hold the checkpoint reset tool");
            helper.assertTrue(isParkourTool(racer.player.getInventory().getItem(8), "restart"),
                    "slot 8 must hold the course restart tool");

            ServerLevel parkourLevel = f.server.overworld();
            BlockPos spawn = RelicboundMod.TOURNAMENTS.getArenaOrigin();

            // Falling below the procedural course threshold resets to spawn.
            racer.player.teleportTo(parkourLevel, spawn.getX() + 0.5,
                    config.parkourY - 8.0, spawn.getZ() + 0.5,
                    Set.of(), 0.0f, 45.0f, false);
            RelicboundMod.TOURNAMENTS.tick(f.server);
            helper.assertTrue(near(racer.player.getX(), spawn.getX() + 0.5)
                            && near(racer.player.getY(), spawn.getY() + 0.5)
                            && near(racer.player.getZ(), spawn.getZ() + 0.5),
                    "a fall must reset to the course spawn, got "
                            + racer.player.blockPosition());
            helper.assertTrue(Math.abs(racer.player.getXRot()) < 0.01f,
                    "the parkour reset must zero the pitch");

            // Restart tool returns to spawn and clears checkpoint progress.
            racer.player.getInventory().setSelectedSlot(8);
            InteractionResult restarted = RelicboundMod.TOURNAMENTS.onParkourItemUse(
                    racer.player, InteractionHand.MAIN_HAND);
            helper.assertTrue(restarted == InteractionResult.SUCCESS,
                    "the restart tool must be consumed by the parkour handler");
            helper.assertTrue(near(racer.player.getX(), spawn.getX() + 0.5)
                            && near(racer.player.getY(), spawn.getY() + 0.5)
                            && near(racer.player.getZ(), spawn.getZ() + 0.5),
                    "the restart tool must teleport back to the course spawn");

            RelicboundMod.TOURNAMENTS.cancelImmediate(f.server);
            helper.assertFalse(RelicboundMod.TOURNAMENTS.isActive(),
                    "cancelling the Parkour tournament must return the manager to idle");
            helper.assertFalse(SessionLock.hasExclusiveSession(racer.player),
                    "cancelling the race must release the exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(racer.player),
                    "cancelling the race must restore the real inventory");
            helper.assertFalse(RelicboundMod.TOURNAMENTS.hasPlacedArena(),
                    "cancelling must remove the pasted/procedural course");
            helper.assertTrue(racer.player.gameMode() == GameType.SURVIVAL,
                    "cancelling must restore the racer's game mode");
            helper.assertTrue(countItem(racer.player, Items.DIAMOND) == 5,
                    "cancelling must restore the racer's inventory exactly");
        });
    }

    @GameTest(maxTicks = 12000)
    public void parkourPreviewPracticeCompletesAndReturns(GameTestHelper helper) {
        runWhen(helper, "Parkour preview", RelicboundSystemsPlaytestGameTest::tournamentSlotFree, f -> {
            var config = RelicboundMod.CONFIG;
            boolean oldUseStructureParkour = config.useStructureParkour;
            int oldParkourX = config.parkourX;
            int oldParkourY = config.parkourY;
            int oldParkourZ = config.parkourZ;
            List<String> oldCourses = config.parkourCourses;
            f.onCleanup(() -> {
                config.useStructureParkour = oldUseStructureParkour;
                config.parkourX = oldParkourX;
                config.parkourY = oldParkourY;
                config.parkourZ = oldParkourZ;
                config.parkourCourses = oldCourses;
                if (RelicboundMod.TOURNAMENTS.isActive()
                        || RelicboundMod.TOURNAMENTS.hasPlacedArena()) {
                    RelicboundMod.TOURNAMENTS.cancel(f.server);
                }
            });
            // The lean GameTest world has no .mca regions, so exercise the
            // procedural practice course (checkpoints + finish) here; the
            // tracked preloaded maps are covered by PreloadedParkourRegionTest.
            config.useStructureParkour = false;
            config.parkourX = 2000;
            config.parkourY = 160;
            config.parkourZ = 2000;
            config.parkourCourses = List.of();

            Bot racer = f.recordingBot("preview");
            BlockPos returnPos = f.base(2);
            f.place(racer, returnPos);
            racer.player.getInventory().clearContent();

            // /relics parkour: activate the fallback course, then join practice.
            String placed = RelicboundMod.TOURNAMENTS.previewParkourCourse(f.server, null);
            helper.assertTrue(placed != null, "the spiral course must activate for preview");
            helper.assertFalse(SessionLock.hasExclusiveSession(racer.player),
                    "a non-participant previewer starts outside an exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(racer.player),
                    "a non-participant previewer starts with real inventory");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.startParkourPractice(
                            f.server, racer.player, null),
                    "startParkourPractice must enter the active preview course");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.hasPreviewSession(racer.id),
                    "the player must own a live preview session");
            helper.assertTrue(SessionLock.hasExclusiveSession(racer.player),
                    "a live parkour preview must be an exclusive session");
            helper.assertTrue(SessionLock.isProtectedTemporaryInventory(racer.player),
                    "a parkour previewer must be flagged as temporary inventory");
            helper.assertTrue("Tournament Preview".equals(
                            SessionLock.activeSessionName(racer.player)),
                    "parkour preview must be labelled Tournament Preview");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            racer.player, false, "a duel") != null,
                    "a previewer must not enter another exclusive session");
            helper.assertTrue(ProgressionGuard.shouldSuppressProgression(racer.player),
                    "parkour preview progression must be suppressed");

            // Checkpoint detection: teleport onto CP1 and tick.
            BlockPos cp1 = RelicboundMod.TOURNAMENTS.getParkourCheckpoint(0);
            helper.assertTrue(cp1 != null, "the activated course must expose CP1");
            teleport(f.level, racer.player, cp1, 0.0f, 0.0f);
            RelicboundMod.TOURNAMENTS.tick(f.server);
            helper.assertTrue(racer.actionBarContains("Checkpoint 1/"),
                    "practice mode must announce checkpoint progress");
            helper.assertTrue(RelicboundMod.TOURNAMENTS.hasPreviewSession(racer.id),
                    "a checkpoint must not end the practice session");

            // Void fall recovery: drop 20 blocks and tick.
            teleport(f.level, racer.player, cp1.offset(0, -20, 0), 0.0f, 0.0f);
            RelicboundMod.TOURNAMENTS.tick(f.server);
            helper.assertTrue(near(racer.player.getX(), cp1.getX() + 0.5)
                            && near(racer.player.getZ(), cp1.getZ() + 0.5)
                            && near(racer.player.getY(), cp1.getY() + 0.5),
                    "a practice void fall must return to the current checkpoint, got "
                            + racer.player.blockPosition());

            BlockPos finish = RelicboundMod.TOURNAMENTS.getParkourFinish();
            helper.assertTrue(finish != null, "the activated course must expose a finish pad");
            // The practice runner must touch every sequential checkpoint before
            // the finish pad can complete the session.
            for (int i = 1; i < 8; i++) {
                BlockPos next = RelicboundMod.TOURNAMENTS.getParkourCheckpoint(i);
                if (next == null || next.equals(finish)) break;
                teleport(f.level, racer.player, next, 0.0f, 0.0f);
                RelicboundMod.TOURNAMENTS.tick(f.server);
                helper.assertTrue(RelicboundMod.TOURNAMENTS.hasPreviewSession(racer.id),
                        "checkpoint " + (i + 1) + " must not end the practice session");
            }

            // Finish: land on the pad and tick; the runner is returned home.
            teleport(f.level, racer.player, finish, 0.0f, 0.0f);
            RelicboundMod.TOURNAMENTS.tick(f.server);
            helper.assertFalse(RelicboundMod.TOURNAMENTS.hasPreviewSession(racer.id),
                    "reaching the finish must end the practice session");
            helper.assertFalse(SessionLock.hasExclusiveSession(racer.player),
                    "finishing practice must release the exclusive session");
            helper.assertFalse(SessionLock.isProtectedTemporaryInventory(racer.player),
                    "finishing practice must restore the real inventory");
            helper.assertTrue(racer.chatContains("Course complete! Finished"),
                    "practice mode must announce a clean finish");
            helper.assertTrue(near(racer.player.getX(), returnPos.getX() + 0.5)
                            && near(racer.player.getY(), returnPos.getY())
                            && near(racer.player.getZ(), returnPos.getZ() + 0.5),
                    "finishing practice must restore the pre-preview spot, got "
                            + racer.player.blockPosition());

            RelicboundMod.TOURNAMENTS.cancel(f.server);
        });
    }

    // ==================================================================
    // 7. Quest book: exact catalogue, progress, claim once
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void questBookCatalogProgressAndDoubleClaimGuard(GameTestHelper helper) {
        runNow(helper, "Quest book", f -> {
            ServerLevel level = f.level;
            Bot bot = f.bot("quest");
            f.place(bot, f.base(2));
            bot.player.getInventory().clearContent();

            helper.assertTrue(RelicboundMod.QUESTS.questCount() == 48,
                    "the bundled catalogue must contain exactly 48 quests, got "
                            + RelicboundMod.QUESTS.questCount());

            Zombie target = new Zombie(EntityTypes.ZOMBIE, level);
            target.setPos(bot.player.getX() + 1.0, bot.player.getY(),
                    bot.player.getZ() + 1.0);
            level.addFreshEntity(target);
            f.onCleanup(target::discard);
            for (int i = 0; i < 30; i++) {
                RelicboundMod.QUESTS.onMobKilled(bot.player, target);
            }

            RelicboundMod.QUESTS.handleAction(f.server, bot.player, "claim:c2_slay30");
            helper.assertTrue(countItem(bot.player, Items.DIAMOND) == 6,
                    "claiming Monster Hunter must pay exactly 6 diamonds, got "
                            + countItem(bot.player, Items.DIAMOND));
            helper.assertTrue(RelicboundMod.RELICS.countPlayerShards(bot.player) == 2,
                    "claiming Monster Hunter must pay exactly 2 Relic Shards");

            RelicboundMod.QUESTS.handleAction(f.server, bot.player, "claim:c2_slay30");
            helper.assertTrue(countItem(bot.player, Items.DIAMOND) == 6,
                    "a second claim must be rejected without paying diamonds again");
            helper.assertTrue(RelicboundMod.RELICS.countPlayerShards(bot.player) == 2,
                    "a second claim must be rejected without paying shards again");

            RelicboundMod.QUESTS.handleAction(f.server, bot.player, "claim:c5_dragon");
            helper.assertTrue(countItem(bot.player, Items.DIAMOND) == 6,
                    "an incomplete quest must never pay its reward");
            helper.assertTrue(RelicboundMod.RELICS.countPlayerShards(bot.player) == 2,
                    "an incomplete quest must never pay shards");
        });
    }

    // ==================================================================
    // 8. Relic loot table injection config
    // ==================================================================

    @GameTest(maxTicks = 600)
    public void relicLootConfigTablesValid(GameTestHelper helper) {
        runNow(helper, "Relic loot config", f -> {
            List<RelicLootConfig.Entry> current = RelicLootConfig.current();
            helper.assertTrue(!current.isEmpty(),
                    "RelicLootConfig must load at least the shipped defaults");
            Set<String> tables = new HashSet<>();
            for (RelicLootConfig.Entry entry : current) {
                Identifier id = Identifier.tryParse(entry.lootTable());
                helper.assertTrue(id != null && !id.getNamespace().isEmpty()
                                && !id.getPath().isEmpty(),
                        "loot table id must be a valid identifier, got " + entry.lootTable());
                helper.assertTrue(entry.chance() > 0.0 && entry.chance() <= 1.0,
                        "loot chance must be in (0,1], got " + entry.chance());
                helper.assertTrue(entry.min() >= 1 && entry.max() <= 64
                                && entry.min() <= entry.max(),
                        "loot stack range must be valid, got " + entry.min() + ".." + entry.max());
                helper.assertTrue(tables.add(entry.lootTable()),
                        "loot tables must be de-duplicated, found " + entry.lootTable());
            }

            List<RelicLootConfig.Entry> defaults = RelicLootConfig.defaults();
            helper.assertTrue(defaults.size() == 19,
                    "the shipped loot config must contain 19 entries, got " + defaults.size());
            helper.assertTrue(RelicLootConfig.parse(RelicLootConfig.defaultJson()).size()
                            == defaults.size(),
                    "the generated default JSON must round-trip every entry");

            List<RelicLootConfig.Entry> dirty = List.of(
                    new RelicLootConfig.Entry("bad-no-colon", 0.5, 1, 1),
                    new RelicLootConfig.Entry("mes:end_rare", 2.0, 0, 999),
                    new RelicLootConfig.Entry("mes:end_rare", 0.1, 1, 1),
                    new RelicLootConfig.Entry("nova_structures:chests/x", -1.0, 1, 1));
            List<RelicLootConfig.Entry> clean = RelicLootConfig.sanitize(dirty);
            helper.assertTrue(clean.size() == 1,
                    "sanitize must drop invalid tables, zero chances and duplicates, got " + clean);
            helper.assertTrue(clean.get(0).lootTable().equals("mes:end_rare"),
                    "the first valid duplicate must win");
            helper.assertTrue(clean.get(0).chance() == 1.0,
                    "chances above 1.0 must clamp to 1.0");
            helper.assertTrue(clean.get(0).min() == 1 && clean.get(0).max() == 64,
                    "stack bounds must clamp to 1..64, got "
                            + clean.get(0).min() + ".." + clean.get(0).max());
        });
    }

    // ==================================================================
    // 7. Whisperwind Slipstream: sustained pull across a step
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void whisperwindSlipstreamPullsAcrossStep(GameTestHelper helper) {
        runNow(helper, "Whisperwind Slipstream", f -> {
            ServerLevel level = f.level;
            Bot bot = f.bot("zip");
            BlockPos base = f.base(2);
            f.platform(base, 24);
            // One-block ground step on the way to the spear.
            level.setBlockAndUpdate(base.offset(0, 0, 9),
                    Blocks.SMOOTH_STONE.defaultBlockState());
            // Solid wall to pin the javelin ~16 blocks ahead (+Z). The redesigned
            // Gae Bolg flies at chest height (0.45b substeps) and pins on the
            // first collidable block instead of using the old projectile box.
            for (int y = 1; y <= 4; y++) {
                level.setBlockAndUpdate(base.offset(0, y, 16),
                        Blocks.STONE.defaultBlockState());
            }
            // The auto-generated GameTest structure is only a few blocks deep and
            // rings its border with barrier blocks (the javelin stalled at ~5
            // blocks). This scenario deliberately needs a ~20-block runway, so
            // open a corridor through the border before throwing.
            for (int dz = 1; dz <= 24; dz++) {
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dy = 0; dy <= 3; dy++) {
                        BlockPos p = base.offset(dx, dy, dz);
                        if (level.getBlockState(p).is(Blocks.BARRIER)) {
                            level.setBlockAndUpdate(p, Blocks.AIR.defaultBlockState());
                        }
                    }
                }
            }

            bot.player.getInventory().clearContent();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.WHISPERWIND));
            bot.player.getInventory().setSelectedSlot(0);
            f.place(bot, base);
            bot.player.setDeltaMovement(Vec3.ZERO);
            bot.player.resetFallDistance();

            // Throw the javelin, then let it travel/pin.
            RelicboundMod.RELICS.handleArchitectAction(bot.player, "relic_key");
            for (int i = 0; i < 30; i++) {
                RelicboundMod.RELICS.tick(f.server);
            }
            Vec3 spear = nearestJavelin(level, base);
            helper.assertTrue(spear != null, "the javelin must be pinned in the world");
            helper.assertTrue(spear.z - (base.getZ() + 0.5) >= 12.0,
                    "the javelin must travel at least 12 blocks, got "
                            + (spear.z - (base.getZ() + 0.5)));

            // Activate Slipstream and simulate client movement each tick.
            sleepMillis(170); // clear the 150ms relic-key anti-spam rate limit
            RelicboundMod.RELICS.handleArchitectAction(bot.player, "relic_key");
            for (int i = 0; i < 20; i++) {
                RelicboundMod.RELICS.tick(f.server);
                bot.player.move(MoverType.SELF, bot.player.getDeltaMovement());
                bot.player.resetFallDistance();
                if (bot.player.position().distanceTo(spear) <= 2.5) break;
            }
            double distance = bot.player.position().distanceTo(spear);
            helper.assertTrue(distance <= 2.5,
                    "Slipstream must pull the player within 2.5 blocks of the spear, got "
                            + distance);
            helper.assertTrue(bot.player.getZ() >= base.getZ() + 12.0,
                    "the pull must carry the player past the 1-block step");
        });
    }

    // ==================================================================
    // 8. Personality milestones: provenance, bonk, clutch, creative Mythic
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void provenanceKillCounterAndPrideOfPesu(GameTestHelper helper) {
        runNow(helper, "Provenance & Pride of PESU", f -> {
            Bot killer = f.bot("provk");
            Bot victim = f.bot("provv");
            f.place(killer, f.base(2));
            f.place(victim, f.base(2).offset(2, 0, 0));
            killer.player.getInventory().clearContent();
            if (killer.player.containerMenu != null) {
                killer.player.containerMenu.setCarried(ItemStack.EMPTY);
            }
            ItemStack blade = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
            killer.player.getInventory().setItem(0, blade);
            killer.player.getInventory().setSelectedSlot(0);

            for (int i = 0; i < 15; i++) {
                RelicboundMod.RELICS.onPlayerPvpKill(f.server, killer.player, victim.player, false);
            }

            ItemLore lore = killer.player.getMainHandItem().get(DataComponents.LORE);
            helper.assertTrue(lore != null, "the combat relic must carry lore");
            List<String> lines = lore.lines().stream().map(Component::getString).toList();
            helper.assertTrue(lines.contains("Forged by " + killer.name),
                    "lore must record 'Forged by', got " + lines);
            helper.assertTrue(lines.contains("Player Kills: 15"),
                    "lore must record 15 player kills, got " + lines);
            helper.assertTrue(lines.contains("\u2605 Pride of PESU"),
                    "crossing 15 kills must unlock the PESU title, got " + lines);
        });
    }

    @GameTest(maxTicks = 1000)
    public void zephyrUpdraftBonksOnLowCeiling(GameTestHelper helper) {
        runNow(helper, "Zephyr ceiling bonk", f -> {
            ServerLevel level = f.level;
            Bot bot = f.recordingBot("bonk");
            BlockPos base = f.base(2);
            f.platform(base, 4);
            bot.player.getInventory().clearContent();
            bot.player.setItemSlot(EquipmentSlot.FEET,
                    RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
            f.place(bot, base);

            RelicboundMod.RELICS.handleArchitectAction(bot.player, "relic_key");
            helper.assertTrue(bot.player.getDeltaMovement().y > 0.0,
                    "Zephyr Updraft must launch the player upward");

            // Solid ceiling exactly two blocks above the player's feet.
            level.setBlockAndUpdate(base.offset(0, 2, 0), Blocks.STONE.defaultBlockState());
            bot.player.setPos(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            bot.player.setDeltaMovement(Vec3.ZERO);
            bot.player.setOnGround(false);
            RelicboundMod.RELICS.watchCeilingBonk(bot.player, f.server.getTickCount() - 5);
            RelicboundMod.RELICS.tick(f.server);

            helper.assertTrue(bot.actionBarContains("*bonk*"),
                    "a Zephyr launch into a low ceiling must print *bonk*");
        });
    }

    @GameTest(maxTicks = 1000)
    public void clutchPvpKillShowsCallout(GameTestHelper helper) {
        runNow(helper, "Clutch kill callout", f -> {
            Bot killer = f.recordingBot("clutchk");
            Bot victim = f.bot("clutchv");
            f.place(killer, f.base(2));
            f.place(victim, f.base(2).offset(2, 0, 0));
            killer.player.getInventory().clearContent();
            killer.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE));
            killer.player.getInventory().setSelectedSlot(0);

            killer.player.setHealth(2.0f);
            RelicboundMod.RELICS.onPlayerPvpKill(f.server, killer.player, victim.player, false);

            helper.assertTrue(killer.actionBarContains("Not even close."),
                    "a PvP kill at 2.0 HP must print 'Not even close.'");
        });
    }

    @GameTest(maxTicks = 1000)
    public void creativeSpawnedMythicIsAdopted(GameTestHelper helper) {
        runNow(helper, "Creative Mythic adoption", f -> {
            Bot bot = f.bot("cmk");
            f.place(bot, f.base(2));
            bot.player.getInventory().clearContent();
            bot.player.setGameMode(GameType.CREATIVE);

            RelicType type = RelicType.PHANTOM_BLADE;
            var previousRecord = RelicboundMod.STATE.mythicOwners.remove(type.id);
            f.onCleanup(() -> {
                if (previousRecord == null) {
                    RelicboundMod.STATE.mythicOwners.remove(type.id);
                } else {
                    RelicboundMod.STATE.mythicOwners.put(type.id, previousRecord);
                }
            });

            String uid = UUID.randomUUID().toString();
            bot.player.getInventory().setItem(0,
                    RelicboundMod.RELICS.createMythicStack(type, uid));
            bot.player.getInventory().setSelectedSlot(0);

            RelicboundMod.RELICS.tickPlayers(f.server);

            ItemStack after = bot.player.getInventory().getItem(0);
            helper.assertTrue(RelicboundMod.RELICS.isMythicStack(after),
                    "a Creative-spawned Mythic must survive the anti-dupe sweep");
            helper.assertTrue(uid.equals(RelicboundMod.RELICS.getMythicUid(after)),
                    "the adopted Mythic must keep its current instance UID");
            var record = RelicboundMod.STATE.mythicOwners.get(type.id);
            helper.assertTrue(record != null && uid.equals(record.instanceUid),
                    "the Mythic must be registered in the server ledger");
            helper.assertTrue(bot.id.toString().equals(record.uuid),
                    "the Creative player must become the adopted owner");
        });
    }

    // ==================================================================
    // 9. Terraspark reskin: EQUIPPABLE asset swap only
    // ==================================================================

    @GameTest(maxTicks = 1000)
    public void terrasparkReskinSwapsEquippableOnly(GameTestHelper helper) {
        runNow(helper, "Terraspark EQUIPPABLE", f -> {
            Bot bot = f.bot("terr");
            f.place(bot, f.base(2));
            ItemStack boots = RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS);

            Equippable baseEquippable = boots.get(DataComponents.EQUIPPABLE);
            helper.assertTrue(baseEquippable != null,
                    "Zephyr Boots must carry an EQUIPPABLE component");
            helper.assertTrue(baseEquippable.assetId()
                            .map(RelicboundItems.ZEPHYR_EQUIPMENT_ASSET::equals).orElse(false),
                    "Zephyr Boots must default to relicbound:zephyr_boots");
            ItemAttributeModifiers netheriteAttributes =
                    boots.get(DataComponents.ATTRIBUTE_MODIFIERS);
            helper.assertTrue(netheriteAttributes != null,
                    "Zephyr Boots must keep Netherite attribute modifiers");

            boots.set(DataComponents.CUSTOM_NAME, Component.literal("Terraspark"));
            RelicboundMod.RELICS.syncRelicCosmeticsAndLore(
                    boots, RelicType.ZEPHYR_BOOTS, false, bot.player, false);
            Equippable terraspark = boots.get(DataComponents.EQUIPPABLE);
            helper.assertTrue(terraspark != null && terraspark.assetId()
                            .map(RelicboundItems.TERRASPARK_EQUIPMENT_ASSET::equals).orElse(false),
                    "renaming to Terraspark must swap the EQUIPPABLE asset id");
            helper.assertTrue(netheriteAttributes.equals(
                            boots.get(DataComponents.ATTRIBUTE_MODIFIERS)),
                    "the Terraspark reskin must not change Netherite armor attributes");

            boots.set(DataComponents.CUSTOM_NAME, Component.literal("Zephyr Boots"));
            RelicboundMod.RELICS.syncRelicCosmeticsAndLore(
                    boots, RelicType.ZEPHYR_BOOTS, false, bot.player, false);
            helper.assertTrue(boots.get(DataComponents.EQUIPPABLE).assetId()
                            .map(RelicboundItems.ZEPHYR_EQUIPMENT_ASSET::equals).orElse(false),
                    "renaming back must restore relicbound:zephyr_boots");

            // UID identity treats the cosmetic swap as the same kit item.
            ItemStack plain = new ItemStack(RelicboundItems.ZEPHYR_BOOTS);
            ItemStack variant = plain.copy();
            variant.set(DataComponents.CUSTOM_MODEL_DATA, new CustomModelData(
                    List.of(), List.of(), List.of("terraspark"), List.of()));
            variant.set(DataComponents.EQUIPPABLE,
                    RelicboundItems.equippableBoots(RelicboundItems.TERRASPARK_EQUIPMENT_ASSET));
            helper.assertFalse(ItemStack.isSameItemSameComponents(plain, variant),
                    "the raw components must differ before normalization");
            helper.assertTrue(RelicUidIdentity.sameItemSameComponentsIgnoringUid(plain, variant),
                    "RelicUidIdentity must treat a Terraspark reskin as the same item");
        });
    }

    // ==================================================================
    // 10. Recipe lookup cache parity (smelting/crafting hits, misses, bypass)
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void recipeLookupCacheParityAndClearAll(GameTestHelper helper) {
        runNow(helper, "Recipe lookup cache", f -> {
            boolean previous = RelicboundMod.CONFIG.enableRecipeLookupCache;
            f.onCleanup(() -> {
                RelicboundMod.CONFIG.enableRecipeLookupCache = previous;
                RecipeLookupCache.clearAll();
            });
            RelicboundMod.CONFIG.enableRecipeLookupCache = true;
            RecipeLookupCache.clearAll();

            var recipes = f.server.getRecipeManager();
            ServerLevel level = f.level;

            // Smelting positive hit: RAW_IRON -> IRON_INGOT.
            ItemStack rawIron = new ItemStack(Items.RAW_IRON);
            var smeltInput = new SingleRecipeInput(rawIron);
            var smeltHit = recipes.getRecipeFor(RecipeType.SMELTING, smeltInput, level);
            helper.assertTrue(smeltHit.isPresent(),
                    "vanilla smelting must resolve RAW_IRON -> IRON_INGOT");
            helper.assertTrue(smeltHit.get().value().assemble(smeltInput).is(Items.IRON_INGOT),
                    "the cached smelting result must stay IRON_INGOT");
            helper.assertTrue(RecipeLookupCache.getSingle(RecipeType.SMELTING, Items.RAW_IRON)
                            == smeltHit.get(),
                    "smelting hit must populate the single-input cache");
            helper.assertTrue(RecipeLookupCache.singleInputCacheSize() >= 1,
                    "single-input cache must report the stored hit");

            // Smelting negative miss: DIRT has no smelting recipe.
            var dirtInput = new SingleRecipeInput(new ItemStack(Items.DIRT));
            var dirtMiss = recipes.getRecipeFor(RecipeType.SMELTING, dirtInput, level);
            helper.assertTrue(dirtMiss.isEmpty(),
                    "DIRT must not smelt into anything");
            helper.assertTrue(RecipeLookupCache.getSingle(RecipeType.SMELTING, Items.DIRT)
                            == RecipeLookupCache.MISS,
                    "smelting miss must be negative-cached with MISS");

            // Crafting positive hit: 2x2 oak planks -> CRAFTING_TABLE.
            CraftingInput planksGrid = CraftingInput.of(2, 2, List.of(
                    new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS),
                    new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS)));
            var craftHit = recipes.getRecipeFor(RecipeType.CRAFTING, planksGrid, level);
            helper.assertTrue(craftHit.isPresent(),
                    "2x2 oak planks must resolve to a crafting recipe");
            helper.assertTrue(craftHit.get().value().assemble(planksGrid).is(Items.CRAFTING_TABLE),
                    "the cached crafting result must stay CRAFTING_TABLE");
            Object[] planksKey = {Items.OAK_PLANKS, Items.OAK_PLANKS,
                    Items.OAK_PLANKS, Items.OAK_PLANKS};
            helper.assertTrue(RecipeLookupCache.getCrafting(RecipeType.CRAFTING, 2, 2, planksKey)
                            == craftHit.get(),
                    "crafting hit must populate the crafting cache");
            helper.assertTrue(RecipeLookupCache.craftingCacheSize() >= 1,
                    "crafting cache must report the stored hit");

            // Crafting negative miss: 2x2 dirt has no crafting recipe.
            CraftingInput dirtGrid = CraftingInput.of(2, 2, List.of(
                    new ItemStack(Items.DIRT), new ItemStack(Items.DIRT),
                    new ItemStack(Items.DIRT), new ItemStack(Items.DIRT)));
            var craftMiss = recipes.getRecipeFor(RecipeType.CRAFTING, dirtGrid, level);
            helper.assertTrue(craftMiss.isEmpty(),
                    "2x2 dirt must not match a crafting recipe");
            helper.assertTrue(RecipeLookupCache.getCrafting(RecipeType.CRAFTING, 2, 2,
                            new Object[]{Items.DIRT, Items.DIRT, Items.DIRT, Items.DIRT})
                            == RecipeLookupCache.MISS,
                    "crafting miss must be negative-cached with MISS");

            // Non-default component stack must bypass caching but keep the
            // exact vanilla result.
            int singleBefore = RecipeLookupCache.singleInputCacheSize();
            int craftingBefore = RecipeLookupCache.craftingCacheSize();
            ItemStack namedIron = new ItemStack(Items.RAW_IRON);
            namedIron.set(DataComponents.CUSTOM_NAME, Component.literal("Named Iron"));
            var namedInput = new SingleRecipeInput(namedIron);
            var namedSmelt = recipes.getRecipeFor(RecipeType.SMELTING, namedInput, level);
            helper.assertTrue(namedSmelt.isPresent()
                            && namedSmelt.get().value().assemble(namedInput).is(Items.IRON_INGOT),
                    "a custom-name stack must keep the vanilla smelting result");
            helper.assertTrue(RecipeLookupCache.singleInputCacheSize() == singleBefore,
                    "a custom-name single input must bypass the single-input cache");

            ItemStack namedPlanks = new ItemStack(Items.OAK_PLANKS);
            namedPlanks.set(DataComponents.CUSTOM_NAME, Component.literal("Named Planks"));
            CraftingInput namedGrid = CraftingInput.of(2, 2, List.of(
                    namedPlanks, namedPlanks.copy(), namedPlanks.copy(), namedPlanks.copy()));
            var namedCraft = recipes.getRecipeFor(RecipeType.CRAFTING, namedGrid, level);
            helper.assertTrue(namedCraft.isPresent()
                            && namedCraft.get().value().assemble(namedGrid).is(Items.CRAFTING_TABLE),
                    "a custom-name crafting grid must keep the vanilla result");
            helper.assertTrue(RecipeLookupCache.craftingCacheSize() == craftingBefore,
                    "a custom-name crafting grid must bypass the crafting cache");

            // clearAll must empty the caches without changing vanilla results.
            RecipeLookupCache.clearAll();
            helper.assertTrue(RecipeLookupCache.singleInputCacheSize() == 0
                            && RecipeLookupCache.craftingCacheSize() == 0,
                    "clearAll must empty single and crafting caches");

            var smeltAfter = recipes.getRecipeFor(RecipeType.SMELTING,
                    new SingleRecipeInput(new ItemStack(Items.RAW_IRON)), level);
            helper.assertTrue(smeltAfter.isPresent()
                            && smeltAfter.get().value().assemble(
                                    new SingleRecipeInput(new ItemStack(Items.RAW_IRON)))
                                    .is(Items.IRON_INGOT),
                    "smelting result must be unchanged after clearAll");
            helper.assertTrue(recipes.getRecipeFor(RecipeType.SMELTING,
                            new SingleRecipeInput(new ItemStack(Items.DIRT)), level).isEmpty(),
                    "smelting miss must be unchanged after clearAll");
            var craftAfter = recipes.getRecipeFor(RecipeType.CRAFTING, planksGrid, level);
            helper.assertTrue(craftAfter.isPresent()
                            && craftAfter.get().value().assemble(planksGrid)
                                    .is(Items.CRAFTING_TABLE),
                    "crafting result must be unchanged after clearAll");
            helper.assertTrue(RecipeLookupCache.singleInputCacheSize() >= 2
                            && RecipeLookupCache.craftingCacheSize() >= 1,
                    "lookups after clearAll must repopulate the caches");
        });
    }

    // ==================================================================
    // 11. Perf mixin parity: ArmorStand and grounded AbstractArrow
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void armorStandAndGroundedArrowOptimizationParity(GameTestHelper helper) {
        runNow(helper, "ArmorStand/arrow perf parity", f -> {
            boolean oldArmorStands = RelicboundMod.CONFIG.optimizeArmorStands;
            boolean oldArrows = RelicboundMod.CONFIG.optimizeGroundedArrows;
            f.onCleanup(() -> {
                RelicboundMod.CONFIG.optimizeArmorStands = oldArmorStands;
                RelicboundMod.CONFIG.optimizeGroundedArrows = oldArrows;
            });
            RelicboundMod.CONFIG.optimizeArmorStands = true;
            RelicboundMod.CONFIG.optimizeGroundedArrows = true;

            ServerLevel level = f.level;
            Bot bot = f.bot("perf");
            BlockPos base = f.base(2);
            f.platform(base, 6);
            f.place(bot, base);

            // Stationary NoGravity armor stand: accepts equipment and damage.
            ArmorStand noGravity = new ArmorStand(level,
                    base.getX() + 1.5, base.getY(), base.getZ() + 0.5);
            noGravity.setNoGravity(true);
            noGravity.setDeltaMovement(Vec3.ZERO);
            level.addFreshEntity(noGravity);
            f.onCleanup(noGravity::discard);
            noGravity.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.IRON_HELMET));
            helper.assertTrue(noGravity.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),
                    "a stationary NoGravity armor stand must accept equipment");
            noGravity.tick();
            helper.assertTrue(noGravity.getItemBySlot(EquipmentSlot.HEAD).is(Items.IRON_HELMET),
                    "equipment must survive an optimized tick");
            helper.assertFalse(noGravity.isRemoved(), "the stand must remain before damage");
            noGravity.lastHit = level.getGameTime();
            boolean damaged = noGravity.hurtServer(level,
                    level.damageSources().playerAttack(bot.player), 1.0f);
            helper.assertTrue(damaged,
                    "a stationary NoGravity armor stand must still take damage");
            helper.assertTrue(noGravity.isRemoved(),
                    "a player attack must still break the NoGravity armor stand");

            // Stationary Marker armor stand: equipment works, damage stays
            // rejected exactly like vanilla markers.
            ArmorStand marker = new ArmorStand(level,
                    base.getX() - 1.5, base.getY(), base.getZ() + 0.5);
            Method setMarker = ArmorStand.class.getDeclaredMethod("setMarker", boolean.class);
            setMarker.setAccessible(true);
            setMarker.invoke(marker, true);
            marker.setNoGravity(true);
            marker.setDeltaMovement(Vec3.ZERO);
            level.addFreshEntity(marker);
            f.onCleanup(marker::discard);
            marker.setItemSlot(EquipmentSlot.HEAD, new ItemStack(Items.GOLDEN_HELMET));
            helper.assertTrue(marker.isMarker(), "test must stage a marker armor stand");
            helper.assertTrue(marker.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET),
                    "a marker armor stand must still accept equipment");
            // Marker pushEntities() fast-path parity: the exact marker fast path
            // must behave identically with optimizeArmorStands OFF and ON.
            marker.setOldPosAndRot();
            marker.setDeltaMovement(Vec3.ZERO);
            RelicboundMod.CONFIG.optimizeArmorStands = false;
            marker.tick();
            helper.assertTrue(marker.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET),
                    "marker equipment must survive a vanilla (OFF) tick");
            helper.assertFalse(marker.isRemoved(),
                    "marker armor stand must remain after a vanilla (OFF) tick");
            RelicboundMod.CONFIG.optimizeArmorStands = true;
            marker.setOldPosAndRot();
            marker.setDeltaMovement(Vec3.ZERO);
            marker.tick();
            helper.assertTrue(marker.getItemBySlot(EquipmentSlot.HEAD).is(Items.GOLDEN_HELMET),
                    "marker equipment must survive an optimized tick");
            helper.assertFalse(marker.isRemoved(),
                    "marker armor stand must remain after an optimized tick");
            helper.assertFalse(marker.hurtServer(level,
                            level.damageSources().playerAttack(bot.player), 1.0f),
                    "marker armor stands must remain immune to damage like vanilla");
            helper.assertFalse(marker.isRemoved(),
                    "a marker armor stand must not be removed by rejected damage");

            // Grounded arrow: stays grounded while supported, dislodges and
            // falls as soon as the supporting block is broken.
            BlockPos support = base.offset(3, 0, 3);
            level.setBlockAndUpdate(support, Blocks.STONE.defaultBlockState());
            level.setBlockAndUpdate(support.below(), Blocks.STONE.defaultBlockState());
            HittableArrow arrow = new HittableArrow(level);
            arrow.setPos(support.getX() + 0.5, support.getY() + 0.5,
                    support.getZ() + 0.5);
            arrow.setDeltaMovement(Vec3.ZERO);
            level.addFreshEntity(arrow);
            f.onCleanup(arrow::discard);
            arrow.forceBlockHit(support);
            helper.assertTrue(arrowInGround(arrow), "forced block hit must ground the arrow");
            arrow.tick();
            helper.assertTrue(arrowInGround(arrow),
                    "grounded arrow must stay grounded on the optimized tick");
            Vec3 groundedPos = arrow.position();
            for (int i = 0; i < 5; i++) {
                arrow.tick();
            }
            helper.assertTrue(arrowInGround(arrow),
                    "grounded arrow must stay grounded while its support block exists");
            helper.assertTrue(arrow.position().distanceTo(groundedPos) < 0.01,
                    "grounded arrow must not drift while supported");

            level.setBlockAndUpdate(support, Blocks.AIR.defaultBlockState());
            arrow.tick();
            helper.assertFalse(arrowInGround(arrow),
                    "breaking the supporting block must dislodge the arrow immediately");
            for (int i = 0; i < 4; i++) {
                arrow.tick();
            }
            helper.assertTrue(arrow.position().y < groundedPos.y - 0.05,
                    "a dislodged arrow must fall under gravity, y=" + arrow.position().y);
        });
    }

    // ==================================================================
    // 12. Perf mixin parity: Villager PlayerSensor / GolemSensor
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void brainSensorOptimizationParity(GameTestHelper helper) {
        runNow(helper, "Brain sensor perf parity", f -> {
            boolean oldSensors = RelicboundMod.CONFIG.optimizeBrainSensors;
            f.onCleanup(() -> RelicboundMod.CONFIG.optimizeBrainSensors = oldSensors);
            RelicboundMod.CONFIG.optimizeBrainSensors = true;

            ServerLevel level = f.level;
            BlockPos base = f.base(2);
            f.platform(base, 10);

            Villager villager = new Villager(EntityTypes.VILLAGER, level);
            villager.setPos(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
            level.addFreshEntity(villager);
            f.onCleanup(villager::discard);

            Bot near = f.bot("sensnear");
            Bot far = f.bot("sensfar");
            Bot spectator = f.bot("sensspec");
            f.place(near, base.offset(0, 0, 3));
            f.place(far, base.offset(0, 0, 6));
            f.place(spectator, base.offset(0, 0, 2));
            spectator.player.setGameMode(GameType.SPECTATOR);

            new ExposedPlayerSensor().runDoTick(level, villager);
            List<Player> nearest = villager.getBrain()
                    .getMemory(MemoryModuleType.NEAREST_PLAYERS).orElse(List.of());
            helper.assertTrue(nearest.contains(near.player),
                    "PlayerSensor must populate NEAREST_PLAYERS with the near player");
            helper.assertTrue(nearest.contains(far.player),
                    "PlayerSensor must populate NEAREST_PLAYERS with the far player");
            helper.assertFalse(nearest.contains(spectator.player),
                    "PlayerSensor must exclude spectators");
            helper.assertTrue(nearest.indexOf(near.player) < nearest.indexOf(far.player),
                    "PlayerSensor must keep nearest-first distance ordering");

            IronGolem golem = new IronGolem(EntityTypes.IRON_GOLEM, level);
            golem.setPos(base.getX() + 2.5, base.getY(), base.getZ() + 2.5);
            level.addFreshEntity(golem);
            f.onCleanup(golem::discard);

            villager.getBrain().eraseMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY);
            villager.getBrain().setMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES, List.of(golem));
            GolemSensor.checkForNearbyGolem(villager);
            helper.assertTrue(villager.getBrain()
                            .getMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY).orElse(false),
                    "GolemSensor must set GOLEM_DETECTED_RECENTLY when a golem is nearby");

            Villager lonely = new Villager(EntityTypes.VILLAGER, level);
            lonely.setPos(base.getX() - 2.5, base.getY(), base.getZ() + 0.5);
            level.addFreshEntity(lonely);
            f.onCleanup(lonely::discard);
            lonely.getBrain().eraseMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY);
            lonely.getBrain().setMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES, List.of());
            GolemSensor.checkForNearbyGolem(lonely);
            helper.assertFalse(lonely.getBrain()
                            .getMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY).orElse(false),
                    "GolemSensor must not flag a golem when the list has none");
            lonely.getBrain().eraseMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES);
            GolemSensor.checkForNearbyGolem(lonely);
            helper.assertFalse(lonely.getBrain()
                            .getMemory(MemoryModuleType.GOLEM_DETECTED_RECENTLY).orElse(false),
                    "GolemSensor must safely no-op when the memory is absent");
        });
    }

    // ==================================================================
    // 13. Perf mixin parity: GoalSelector + internal optimization caches
    // ==================================================================

    @GameTest(maxTicks = 2000)
    public void goalSelectorAndInternalOptimizationParity(GameTestHelper helper) {
        runNow(helper, "GoalSelector/internal parity", f -> {
            boolean oldGoals = RelicboundMod.CONFIG.optimizeGoalSelector;
            boolean oldGrim = RelicboundMod.CONFIG.enableGrimExemptions;
            f.onCleanup(() -> {
                RelicboundMod.CONFIG.optimizeGoalSelector = oldGoals;
                RelicboundMod.CONFIG.enableGrimExemptions = oldGrim;
            });
            RelicboundMod.CONFIG.optimizeGoalSelector = true;
            RelicboundMod.CONFIG.enableGrimExemptions = true;

            // GoalSelector: active goal ticks, stops cleanly, honors disabled
            // flags, then restarts after the flag is re-enabled.
            GoalSelector selector = new GoalSelector();
            int[] starts = {0};
            int[] ticks = {0};
            int[] stops = {0};
            boolean[] canUse = {true};
            boolean[] continueUse = {true};
            Goal goal = new Goal() {
                @Override
                public boolean canUse() {
                    return canUse[0];
                }

                @Override
                public boolean canContinueToUse() {
                    return continueUse[0];
                }

                @Override
                public void start() {
                    starts[0]++;
                }

                @Override
                public void stop() {
                    stops[0]++;
                }

                @Override
                public boolean requiresUpdateEveryTick() {
                    return true;
                }

                @Override
                public void tick() {
                    ticks[0]++;
                }
            };
            goal.setFlags(EnumSet.of(Goal.Flag.MOVE));
            selector.addGoal(1, goal);

            selector.tick();
            helper.assertTrue(selectorHasRunningGoal(selector),
                    "an eligible goal must start under optimized GoalSelector.tick");
            helper.assertTrue(starts[0] == 1 && ticks[0] == 1,
                    "goal start/tick counts must be 1/1, got " + starts[0] + "/" + ticks[0]);

            selector.tick();
            helper.assertTrue(starts[0] == 1 && ticks[0] == 2,
                    "running goal must keep ticking without restarting, got "
                            + starts[0] + "/" + ticks[0]);

            canUse[0] = false;
            continueUse[0] = false;
            selector.tick();
            helper.assertFalse(selectorHasRunningGoal(selector),
                    "a goal that cannot continue must stop");
            helper.assertTrue(stops[0] == 1, "goal stop count must be 1");

            canUse[0] = true;
            continueUse[0] = true;
            selector.disableControlFlag(Goal.Flag.MOVE);
            selector.tick();
            helper.assertFalse(selectorHasRunningGoal(selector),
                    "disabled control flags must prevent the goal from starting");
            helper.assertTrue(starts[0] == 1, "disabled goal must not start");

            selector.enableControlFlag(Goal.Flag.MOVE);
            selector.tick();
            helper.assertTrue(selectorHasRunningGoal(selector),
                    "re-enabled goal must start under optimized GoalSelector.tick");
            helper.assertTrue(starts[0] == 2,
                    "re-enabled goal start count must be 2, got " + starts[0]);

            // GrimExemption vanilla movement bridge.
            Bot bot = f.bot("opt");
            BlockPos base = f.base(2);
            f.place(bot, base);
            GrimExemption.onPlayerDisconnect(bot.player);
            helper.assertFalse(GrimExemption.isVanillaMoveExempt(bot.player),
                    "fresh player must not have a vanilla move exemption");
            GrimExemption.grantForMillis(bot.player, 5_000L);
            helper.assertTrue(GrimExemption.isVanillaMoveExempt(bot.player),
                    "grantForMillis must activate vanilla move exemption");
            helper.assertTrue(GrimExemption.isVanillaMoveExempt(bot.id),
                    "vanilla move exemption must also resolve by UUID");
            GrimExemption.onPlayerDisconnect(bot.player);
            helper.assertFalse(GrimExemption.isVanillaMoveExempt(bot.player),
                    "disconnect must clear the vanilla move exemption");

            // DuelStatsStore dirty tracking.
            DuelStatsStore statsStore = new DuelStatsStore();
            helper.assertFalse(statsStore.isDirty(), "a fresh stats store must be clean");
            DuelStatsStore.PlayerStats stats =
                    statsStore.getOrCreate(UUID.randomUUID(), "PerfTester");
            helper.assertTrue(stats != null && statsStore.isDirty(),
                    "mutating duel stats must mark the store dirty");

            // QuestManager catalogue + find cache.
            QuestManager quests = RelicboundMod.QUESTS;
            int countBefore = quests.questCount();
            helper.assertTrue(countBefore == 48,
                    "quest catalogue must contain 48 quests, got " + countBefore);
            Field catalogField = QuestManager.class.getDeclaredField("questCatalog");
            catalogField.setAccessible(true);
            Object firstCatalog = catalogField.get(quests);
            helper.assertTrue(firstCatalog != null,
                    "QuestManager questCatalog cache must be populated");
            helper.assertTrue(quests.questCount() == countBefore,
                    "repeated questCount must stay stable");
            helper.assertTrue(catalogField.get(quests) == firstCatalog,
                    "repeated quest lookups must reuse the cached catalogue");
            Method findQuest = QuestManager.class.getDeclaredMethod("find", String.class);
            findQuest.setAccessible(true);
            Object questDef = findQuest.invoke(quests, "c2_slay30");
            helper.assertTrue(questDef != null,
                    "QuestManager.find must resolve a known quest from the cache");
            helper.assertTrue(findQuest.invoke(quests, "c2_slay30") == questDef,
                    "QuestManager.find hits must return the cached quest object");
            helper.assertTrue(findQuest.invoke(quests, "__missing_quest__") == null,
                    "QuestManager.find must return null for unknown quest ids");

            // RelicManager.isLoadoutValid single-pass parity with LoadoutRules.
            bot.player.getInventory().clearContent();
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "an empty loadout must be valid");
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player)
                            == LoadoutRules.isValid(
                                    RelicboundMod.RELICS.countCombatRelics(bot.player),
                                    RelicboundMod.RELICS.countUtilityRelics(bot.player)),
                    "isLoadoutValid must match LoadoutRules on an empty loadout");
            ItemStack blade = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
            ItemStack dawn = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
            ItemStack forge = RelicboundMod.RELICS.createRelicStack(RelicType.FORGEHEART);
            ItemStack zephyr = RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS);
            bot.player.getInventory().setItem(0, blade);
            bot.player.getInventory().setItem(1, dawn);
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player)
                            == LoadoutRules.isValid(
                                    RelicboundMod.RELICS.countCombatRelics(bot.player),
                                    RelicboundMod.RELICS.countUtilityRelics(bot.player)),
                    "isLoadoutValid must match LoadoutRules for two combat relics");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "two combat relics must remain invalid");
            bot.player.getInventory().setItem(1, forge);
            bot.player.getInventory().setItem(2, zephyr);
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player)
                            == LoadoutRules.isValid(
                                    RelicboundMod.RELICS.countCombatRelics(bot.player),
                                    RelicboundMod.RELICS.countUtilityRelics(bot.player)),
                    "isLoadoutValid must match LoadoutRules for two utility relics");
            helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "two utility relics must remain invalid");
            bot.player.getInventory().setItem(2, ItemStack.EMPTY);
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player),
                    "one combat and one utility relic must be valid");
            helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(bot.player)
                            == LoadoutRules.isValid(
                                    RelicboundMod.RELICS.countCombatRelics(bot.player),
                                    RelicboundMod.RELICS.countUtilityRelics(bot.player)),
                    "isLoadoutValid must match LoadoutRules for a legal loadout");
        });
    }


    // ==================================================================
    // 14. Perf parity: entity tracking index + block effects (rain/cobweb/campfire)
    // ==================================================================

    @GameTest(maxTicks = 4000)
    public void entityTrackingAndBlockEffectsParity(GameTestHelper helper) {
        runNow(helper, "Entity tracking/block effects parity", f -> {
            boolean oldTracking = RelicboundMod.CONFIG.optimizeEntityTracking;
            boolean oldBlockEffects = RelicboundMod.CONFIG.optimizeEntityBlockEffects;
            try {
                RelicboundMod.CONFIG.optimizeEntityTracking = true;
                RelicboundMod.CONFIG.optimizeEntityBlockEffects = true;
                ServerLevel level = f.level;
                BlockPos base = f.base(2);
                f.platform(base, 10);

                float oldRain = level.getRainLevel(1.0f);
                level.setRainLevel(1.0f);
                f.onCleanup(() -> level.setRainLevel(oldRain));

                // --- Entity tracking visibility / unpairing ---
                Bot viewer = f.bot("track");
                f.place(viewer, base);
                // Mirror the server tick's chunk tracking view sync after the
                // teleport, since this scenario runs inside a single tick.
                viewer.player.setChunkTrackingView(net.minecraft.server.level.ChunkTrackingView.of(
                        viewer.player.chunkPosition(), 2));

                Pig trackedPig = new Pig(EntityTypes.PIG, level);
                trackedPig.setNoAi(true);
                trackedPig.setNoGravity(true);
                trackedPig.setPos(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
                trackedPig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(trackedPig);
                f.onCleanup(trackedPig::discard);

                ChunkMapPerfAccess chunkAccess =
                        (ChunkMapPerfAccess) (Object) level.getChunkSource().chunkMap;
                EntityTrackingIndex index = chunkAccess.relicbound$trackingIndex();
                index.rebuild(level.players());
                helper.assertTrue(index.isBuilt(),
                        "ChunkMap tracking index must rebuild from level.players()");
                var targetChunk = trackedPig.chunkPosition();
                var viewerBucket = index.playersInChunk(targetChunk.x(), targetChunk.z());
                helper.assertTrue(viewerBucket != null && viewerBucket.contains(viewer.player),
                        "tracking index must bucket the nearby viewer in the entity chunk");

                Object tracked = trackedEntityFor(level, trackedPig);
                helper.assertTrue(tracked != null,
                        "chunk map must expose a TrackedEntity for the staged pig");
                callUpdatePlayers(tracked, level.players());
                Set<?> seenBy = trackedSeenBy(tracked);
                helper.assertTrue(seenBy.contains(viewer.player.connection),
                        "nearby viewer must be paired under optimizeEntityTracking");

                double homeX = trackedPig.getX();
                double homeY = trackedPig.getY();
                double homeZ = trackedPig.getZ();
                trackedPig.setPos(homeX + 400.0, homeY, homeZ);
                index.rebuild(level.players());
                callUpdatePlayers(tracked, level.players());
                helper.assertFalse(seenBy.contains(viewer.player.connection),
                        "moving the tracked entity out of range must unpair the viewer");

                trackedPig.setPos(homeX, homeY, homeZ);
                index.rebuild(level.players());
                callUpdatePlayers(tracked, level.players());
                helper.assertTrue(seenBy.contains(viewer.player.connection),
                        "returning the entity into range must pair the viewer again");

                // --- Burning entity in rain must still be extinguished ---
                BlockPos burnPos = base.offset(-3, 0, 0);
                int rainY = level.getHeightmapPos(
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING,
                        burnPos).getY() + 1;
                Pig burnPig = new Pig(EntityTypes.PIG, level);
                burnPig.setNoAi(true);
                burnPig.setNoGravity(true);
                burnPig.setPos(burnPos.getX() + 0.5, rainY, burnPos.getZ() + 0.5);
                burnPig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(burnPig);
                f.onCleanup(burnPig::discard);
                burnPig.setOldPosAndRot();
                burnPig.setRemainingFireTicks(200);
                helper.assertTrue(level.isRaining(),
                        "test must stage active rain before checking extinguish parity");
                helper.assertTrue(level.isRainingAt(burnPig.blockPosition()),
                        "test rain must reach the burning entity position");
                burnPig.tick();
                helper.assertTrue(burnPig.getRemainingFireTicks() <= 0,
                        "burning entity in rain must still be extinguished under optimizeEntityBlockEffects, remaining="
                                + burnPig.getRemainingFireTicks());

                // --- Stationary entity inside cobweb still receives block effects ---
                BlockPos webPos = base.offset(-1, 0, 0);
                level.setBlockAndUpdate(webPos, Blocks.COBWEB.defaultBlockState());
                f.onCleanup(() -> level.setBlockAndUpdate(webPos, Blocks.AIR.defaultBlockState()));
                Pig webPig = new Pig(EntityTypes.PIG, level);
                webPig.setNoAi(true);
                webPig.setNoGravity(true);
                webPig.setPos(webPos.getX() + 0.5, webPos.getY(), webPos.getZ() + 0.5);
                webPig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(webPig);
                f.onCleanup(webPig::discard);
                webPig.setOldPosAndRot();
                webPig.tick();
                Vec3 webStuck = stuckSpeedMultiplier(webPig);
                helper.assertTrue(webStuck.x < 0.99 || webStuck.z < 0.99,
                        "stationary entity inside cobweb must still be slowed by block effects, stuck="
                                + webStuck);

                // --- Stationary entity inside lit campfire still takes block damage ---
                BlockPos firePos = base.offset(1, 0, 0);
                level.setBlockAndUpdate(firePos,
                        Blocks.CAMPFIRE.defaultBlockState().setValue(CampfireBlock.LIT, true));
                f.onCleanup(() -> level.setBlockAndUpdate(firePos, Blocks.AIR.defaultBlockState()));
                Pig firePig = new Pig(EntityTypes.PIG, level);
                firePig.setNoAi(true);
                firePig.setNoGravity(true);
                firePig.setPos(firePos.getX() + 0.5, firePos.getY(), firePos.getZ() + 0.5);
                firePig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(firePig);
                f.onCleanup(firePig::discard);
                firePig.setOldPosAndRot();
                float healthBefore = firePig.getHealth();
                firePig.tick();
                helper.assertTrue(firePig.getHealth() < healthBefore,
                        "stationary entity inside lit campfire must still receive block damage, health="
                                + firePig.getHealth());

                // --- Stationary non-burning entity ticks cleanly ---
                BlockPos idlePos = base.offset(3, 0, 0);
                Pig idlePig = new Pig(EntityTypes.PIG, level);
                idlePig.setNoAi(true);
                idlePig.setNoGravity(true);
                idlePig.setPos(idlePos.getX() + 0.5, idlePos.getY(), idlePos.getZ() + 0.5);
                idlePig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(idlePig);
                f.onCleanup(idlePig::discard);
                idlePig.setOldPosAndRot();
                Vec3 idleStart = idlePig.position();
                for (int i = 0; i < 5; i++) {
                    idlePig.setDeltaMovement(Vec3.ZERO);
                    idlePig.tick();
                }
                helper.assertFalse(idlePig.isRemoved(),
                        "stationary non-burning entity must remain alive across optimized ticks");
                helper.assertTrue(idlePig.position().distanceToSqr(idleStart) < 0.05,
                        "stationary non-burning entity must not drift under optimizeEntityBlockEffects");
                helper.assertTrue(idlePig.getRemainingFireTicks() <= 0,
                        "non-burning entity in rain must stay non-burning");
            } finally {
                RelicboundMod.CONFIG.optimizeEntityTracking = oldTracking;
                RelicboundMod.CONFIG.optimizeEntityBlockEffects = oldBlockEffects;
            }
        });
    }

    // ==================================================================
    // 15. Perf parity: pathfinding backoff, brain behaviors, idle ticks, loadout
    // ==================================================================

    @GameTest(maxTicks = 4000)
    public void pathfindingBackoffBehaviorsAndIdleEntityParity(GameTestHelper helper) {
        runNow(helper, "Pathfinding/behaviors/idle parity", f -> {
            boolean oldPath = RelicboundMod.CONFIG.optimizePathfindingBackoff;
            boolean oldIdle = RelicboundMod.CONFIG.optimizeIdleEntityTick;
            boolean oldGoals = RelicboundMod.CONFIG.optimizeGoalSelector;
            boolean oldBrain = RelicboundMod.CONFIG.optimizeBrainBehaviors;
            boolean oldSensors = RelicboundMod.CONFIG.optimizeBrainSensors;
            try {
                RelicboundMod.CONFIG.optimizePathfindingBackoff = true;
                RelicboundMod.CONFIG.optimizeIdleEntityTick = true;
                RelicboundMod.CONFIG.optimizeGoalSelector = true;
                RelicboundMod.CONFIG.optimizeBrainBehaviors = true;
                RelicboundMod.CONFIG.optimizeBrainSensors = true;

                ServerLevel level = f.level;
                BlockPos base = f.base(2);
                f.platform(base, 12);

                // --- Walled-off zombie pathfinding backoff ---
                List<BlockPos> cageBlocks = new ArrayList<>();
                for (int dx = -1; dx <= 1; dx++) {
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dz == 0) continue;
                        for (int dy = 0; dy < 3; dy++) {
                            BlockPos wall = base.offset(dx, dy, dz);
                            level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
                            cageBlocks.add(wall);
                        }
                    }
                }
                f.onCleanup(() -> {
                    for (BlockPos pos : cageBlocks) {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    }
                });

                BlockPos pathTarget = base.offset(5, 0, 0);
                Zombie pathZombie = new Zombie(EntityTypes.ZOMBIE, level);
                pathZombie.setNoAi(true);
                pathZombie.setPos(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
                pathZombie.setOnGround(true);
                level.addFreshEntity(pathZombie);
                f.onCleanup(pathZombie::discard);
                var nav = pathZombie.getNavigation();
                var blockedPath = nav.createPath(pathTarget, 1);
                helper.assertTrue(blockedPath == null || !blockedPath.canReach(),
                        "walled-off zombie must report an unreachable path");
                helper.assertTrue(nav.createPath(pathTarget, 1) == null,
                        "repeated unreachable path lookup must stay null during backoff");
                nav.stop();
                var blockedAfterStop = nav.createPath(pathTarget, 1);
                helper.assertTrue(blockedAfterStop == null || !blockedAfterStop.canReach(),
                        "stop() reset must still report unreachable while the wall exists");
                for (int dy = 0; dy < 3; dy++) {
                    level.setBlockAndUpdate(base.offset(1, dy, 0),
                            Blocks.AIR.defaultBlockState());
                }
                nav.recomputePath();
                var openPath = nav.createPath(pathTarget, 1);
                helper.assertTrue(openPath != null && openPath.canReach(),
                        "opening the wall plus recomputePath() reset must allow a reachable path");
                helper.assertTrue(pathZombie.isAlive(),
                        "pathfinding backoff must not remove or break the zombie");

                // --- NearestItemSensor + villager brain behaviors ---
                Villager villager = new Villager(EntityTypes.VILLAGER, level);
                villager.setNoGravity(true);
                villager.setPos(base.getX() + 3.5, base.getY(), base.getZ() + 3.5);
                villager.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(villager);
                f.onCleanup(villager::discard);
                ItemEntity bread = new ItemEntity(level,
                        base.getX() + 4.5, base.getY() + 0.25, base.getZ() + 3.5,
                        new ItemStack(Items.BREAD));
                bread.setNoGravity(true);
                bread.setDeltaMovement(Vec3.ZERO);
                bread.setNeverPickUp();
                level.addFreshEntity(bread);
                f.onCleanup(bread::discard);

                new ExposedNearestItemSensor().runDoTick(level, villager);
                Object memory = villager.getBrain()
                        .getMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM).orElse(null);
                Object selectedItem = memory instanceof Optional<?> opt
                        ? opt.orElse(null) : memory;
                helper.assertTrue(selectedItem == bread,
                        "NearestItemSensor must select the nearby wanted bread under optimizeBrainBehaviors");
                villager.getBrain().tick(level, villager);
                villager.getBrain().tick(level, villager);
                helper.assertTrue(villager.isAlive(),
                        "villager brain behaviors must run cleanly under optimizeBrainBehaviors");
                helper.assertFalse(bread.isRemoved(),
                        "item entity must remain present while brain sensors run");

                // --- Active MobEffectInstance ticks and expires under optimizeIdleEntityTick ---
                BlockPos effectPos = base.offset(-3, 0, 0);
                Pig effectPig = new Pig(EntityTypes.PIG, level);
                effectPig.setNoAi(true);
                effectPig.setNoGravity(true);
                effectPig.setPos(effectPos.getX() + 0.5, effectPos.getY(), effectPos.getZ() + 0.5);
                effectPig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(effectPig);
                f.onCleanup(effectPig::discard);
                effectPig.setOldPosAndRot();
                helper.assertTrue(effectPig.addEffect(
                                new MobEffectInstance(MobEffects.SPEED, 5, 0)),
                        "test effect must be added to the living entity");
                helper.assertTrue(effectPig.hasEffect(MobEffects.SPEED),
                        "living entity must report the active effect");
                effectPig.tick();
                MobEffectInstance afterOneTick = effectPig.getEffect(MobEffects.SPEED);
                helper.assertTrue(afterOneTick != null && afterOneTick.getDuration() < 5,
                        "active MobEffectInstance must still tick under optimizeIdleEntityTick");
                for (int i = 0; i < 10 && effectPig.hasEffect(MobEffects.SPEED); i++) {
                    effectPig.tick();
                }
                helper.assertFalse(effectPig.hasEffect(MobEffects.SPEED),
                        "active MobEffectInstance must still expire under optimizeIdleEntityTick");

                // --- Entity.computeSpeed stationary zero vs moving non-zero ---
                BlockPos speedPos = base.offset(-3, 0, 3);
                Pig speedPig = new Pig(EntityTypes.PIG, level);
                speedPig.setNoAi(true);
                speedPig.setNoGravity(true);
                speedPig.setPos(speedPos.getX() + 0.5, speedPos.getY(), speedPos.getZ() + 0.5);
                speedPig.setDeltaMovement(Vec3.ZERO);
                level.addFreshEntity(speedPig);
                f.onCleanup(speedPig::discard);
                invokeComputeSpeed(speedPig);
                Vec3 startSpeed = lastKnownSpeed(speedPig);
                helper.assertTrue(startSpeed != null && startSpeed.lengthSqr() < 1.0E-9,
                        "Entity.computeSpeed must report Vec3.ZERO while stationary, got "
                                + startSpeed);
                invokeComputeSpeed(speedPig);
                Vec3 stillSpeed = lastKnownSpeed(speedPig);
                helper.assertTrue(stillSpeed != null && stillSpeed.lengthSqr() < 1.0E-9,
                        "repeated stationary computeSpeed must stay zero, got " + stillSpeed);
                speedPig.setPos(speedPos.getX() + 1.5, speedPos.getY(),
                        speedPos.getZ() + 0.5);
                invokeComputeSpeed(speedPig);
                Vec3 movedSpeed = lastKnownSpeed(speedPig);
                helper.assertTrue(movedSpeed != null && movedSpeed.lengthSqr() > 0.25,
                        "Entity.computeSpeed must become non-zero after moving, got " + movedSpeed);

                // --- isLoadoutValid invalidates immediately on same-tick mutation ---
                Bot loadoutBot = f.bot("loadout");
                f.place(loadoutBot, base.offset(4, 0, -3));
                loadoutBot.player.getInventory().clearContent();
                ItemStack blade = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
                ItemStack dawn = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
                loadoutBot.player.getInventory().setItem(0, blade);
                helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(loadoutBot.player),
                        "one combat relic loadout must be valid and cached");
                int tickBefore = f.server.getTickCount();
                loadoutBot.player.getInventory().setItem(1, dawn);
                helper.assertTrue(f.server.getTickCount() == tickBefore,
                        "inventory mutation must be on the same server tick");
                helper.assertFalse(RelicboundMod.RELICS.isLoadoutValid(loadoutBot.player),
                        "isLoadoutValid must invalidate immediately on same-tick inventory mutation");
                loadoutBot.player.getInventory().setItem(1, ItemStack.EMPTY);
                helper.assertTrue(RelicboundMod.RELICS.isLoadoutValid(loadoutBot.player),
                        "isLoadoutValid must recover when the illegal relic is removed");
            } finally {
                RelicboundMod.CONFIG.optimizePathfindingBackoff = oldPath;
                RelicboundMod.CONFIG.optimizeIdleEntityTick = oldIdle;
                RelicboundMod.CONFIG.optimizeGoalSelector = oldGoals;
                RelicboundMod.CONFIG.optimizeBrainBehaviors = oldBrain;
                RelicboundMod.CONFIG.optimizeBrainSensors = oldSensors;
            }
        });
    }

    // ==================================================================
    // 16. Paired A/B performance benchmark (OFF vs ON, no timing thresholds)
    // ==================================================================

    @GameTest(maxTicks = 4000)
    public void performanceBenchmarkBeforeVsAfter(GameTestHelper helper) {
        runNow(helper, "Performance benchmark OFF vs ON", f -> {
            ServerLevel level = f.level;
            BlockPos base = f.base(2);
            f.platform(base, 12);

            boolean oldRecipeCache = RelicboundMod.CONFIG.enableRecipeLookupCache;
            boolean oldBlockEffects = RelicboundMod.CONFIG.optimizeEntityBlockEffects;
            boolean oldArrows = RelicboundMod.CONFIG.optimizeGroundedArrows;
            boolean oldArmorStands = RelicboundMod.CONFIG.optimizeArmorStands;
            boolean oldBrainSensors = RelicboundMod.CONFIG.optimizeBrainSensors;
            boolean oldBrainBehaviors = RelicboundMod.CONFIG.optimizeBrainBehaviors;
            boolean oldPathBackoff = RelicboundMod.CONFIG.optimizePathfindingBackoff;
            boolean oldIdleTick = RelicboundMod.CONFIG.optimizeIdleEntityTick;
            boolean oldGoalSelector = RelicboundMod.CONFIG.optimizeGoalSelector;
            float oldRain = level.getRainLevel(1.0f);

            List<Entity> allBenchEntities = new ArrayList<>();
            List<BlockPos> allRestoreBlocks = new ArrayList<>();
            try {
                // --- Short JVM warmup before any timed block ---
                long warmStart = System.nanoTime();
                var warmRecipes = f.server.getRecipeManager();
                var warmDirt = new SingleRecipeInput(new ItemStack(Items.DIRT));
                var warmIron = new SingleRecipeInput(new ItemStack(Items.RAW_IRON));
                var warmDirtGrid = CraftingInput.of(2, 2, List.of(
                        new ItemStack(Items.DIRT), new ItemStack(Items.DIRT),
                        new ItemStack(Items.DIRT), new ItemStack(Items.DIRT)));
                var warmPlanksGrid = CraftingInput.of(2, 2, List.of(
                        new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS),
                        new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS)));
                RecipeLookupCache.clearAll();
                for (int mode = 0; mode < 2; mode++) {
                    RelicboundMod.CONFIG.enableRecipeLookupCache = mode == 1;
                    for (int i = 0; i < 150; i++) {
                        warmRecipes.getRecipeFor(RecipeType.SMELTING, warmDirt, level);
                        warmRecipes.getRecipeFor(RecipeType.CRAFTING, warmDirtGrid, level);
                        warmRecipes.getRecipeFor(RecipeType.SMELTING, warmIron, level);
                        warmRecipes.getRecipeFor(RecipeType.CRAFTING, warmPlanksGrid, level);
                    }
                }
                RelicboundMod.CONFIG.enableRecipeLookupCache = oldRecipeCache;
                Bot benchBot = f.bot("bench");
                f.place(benchBot, base);
                benchBot.player.getInventory().clearContent();
                benchBot.player.getInventory().setItem(0,
                        RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE));
                benchBot.player.getInventory().setItem(1,
                        RelicboundMod.RELICS.createRelicStack(RelicType.ZEPHYR_BOOTS));
                for (int i = 0; i < 200; i++) RelicboundMod.RELICS.isLoadoutValid(benchBot.player);
                Object warmBuffer = new Object();
                FakeBenchEvent warmEvent = new FakeBenchEvent(warmBuffer);
                for (int i = 0; i < 5000; i++) {
                    if (GrimPacketEventsGuardRules.eventBuffer(warmEvent) != warmBuffer) {
                        throw new AssertionError("warmup eventBuffer mismatch");
                    }
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "warmup off_ms=%.2f",
                        (System.nanoTime() - warmStart) / 1_000_000.0));

                // ----------------------------------------------------------
                // 1. recipe_lookup: 2000 smelting misses + 2000 crafting misses + 2000 hits
                // ----------------------------------------------------------
                var recipes = f.server.getRecipeManager();
                var dirtSmelt = new SingleRecipeInput(new ItemStack(Items.DIRT));
                var ironSmelt = new SingleRecipeInput(new ItemStack(Items.RAW_IRON));
                var dirtGrid = CraftingInput.of(2, 2, List.of(
                        new ItemStack(Items.DIRT), new ItemStack(Items.DIRT),
                        new ItemStack(Items.DIRT), new ItemStack(Items.DIRT)));
                var planksGrid = CraftingInput.of(2, 2, List.of(
                        new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS),
                        new ItemStack(Items.OAK_PLANKS), new ItemStack(Items.OAK_PLANKS)));
                RelicboundMod.CONFIG.enableRecipeLookupCache = false;
                RecipeLookupCache.clearAll();
                long t0 = System.nanoTime();
                int offRecipeOk = runRecipeBenchmark(recipes, level, dirtSmelt, ironSmelt,
                        dirtGrid, planksGrid, 2000);
                long offRecipeNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.enableRecipeLookupCache = true;
                RecipeLookupCache.clearAll();
                t0 = System.nanoTime();
                int onRecipeOk = runRecipeBenchmark(recipes, level, dirtSmelt, ironSmelt,
                        dirtGrid, planksGrid, 2000);
                long onRecipeNs = System.nanoTime() - t0;
                helper.assertTrue(offRecipeOk == 6000 && onRecipeOk == 6000,
                        "recipe benchmark must return exact miss/hit results, off=" + offRecipeOk
                                + " on=" + onRecipeOk);
                perfLog(String.format(java.util.Locale.ROOT,
                        "recipe_lookup off_ns=%d on_ns=%d calls=6000 speedup=%.2fx",
                        offRecipeNs, onRecipeNs, speedup(offRecipeNs, onRecipeNs)));
                RecipeLookupCache.clearAll();

                // ----------------------------------------------------------
                // 2. entity_block_effects_rain: 150 stationary non-burning entities x 20 ticks
                // ----------------------------------------------------------
                level.setRainLevel(1.0f);
                List<ArmorStand> rainStands = new ArrayList<>();
                for (int i = 0; i < 150; i++) {
                    double x = base.getX() + 0.5 + ((i % 15) - 7) * 1.2;
                    double z = base.getZ() + 0.5 + ((i / 15) - 4) * 1.2;
                    ArmorStand stand = new ArmorStand(level, x, base.getY(), z);
                    stand.setNoGravity(true);
                    stand.setDeltaMovement(Vec3.ZERO);
                    stand.setOldPosAndRot();
                    level.addFreshEntity(stand);
                    allBenchEntities.add(stand);
                    rainStands.add(stand);
                }
                RelicboundMod.CONFIG.optimizeEntityBlockEffects = false;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (ArmorStand stand : rainStands) {
                        stand.setDeltaMovement(Vec3.ZERO);
                        stand.tick();
                    }
                }
                long offBlockNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizeEntityBlockEffects = true;
                for (ArmorStand stand : rainStands) {
                    stand.setOldPosAndRot();
                    stand.setDeltaMovement(Vec3.ZERO);
                }
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (ArmorStand stand : rainStands) {
                        stand.setDeltaMovement(Vec3.ZERO);
                        stand.tick();
                    }
                }
                long onBlockNs = System.nanoTime() - t0;
                for (ArmorStand stand : rainStands) {
                    helper.assertFalse(stand.isRemoved(),
                            "rain benchmark entity must survive optimized block-effect ticks");
                    helper.assertTrue(stand.getRemainingFireTicks() <= 0,
                            "rain benchmark entity must stay non-burning");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "entity_block_effects_rain off_ns=%d on_ns=%d entities=150 ticks=20 speedup=%.2fx",
                        offBlockNs, onBlockNs, speedup(offBlockNs, onBlockNs)));
                discardEntities(rainStands);
                level.setRainLevel(oldRain);

                // ----------------------------------------------------------
                // 3. grounded_arrows: 150 grounded arrows x 20 ticks
                // ----------------------------------------------------------
                BlockPos arrowSupport = base.offset(8, 0, 8);
                level.setBlockAndUpdate(arrowSupport, Blocks.STONE.defaultBlockState());
                allRestoreBlocks.add(arrowSupport);
                List<HittableArrow> arrows = new ArrayList<>();
                for (int i = 0; i < 150; i++) {
                    HittableArrow arrow = new HittableArrow(level);
                    arrow.setPos(arrowSupport.getX() + 0.5, arrowSupport.getY() + 0.5,
                            arrowSupport.getZ() + 0.5);
                    arrow.setDeltaMovement(Vec3.ZERO);
                    level.addFreshEntity(arrow);
                    arrow.forceBlockHit(arrowSupport);
                    allBenchEntities.add(arrow);
                    arrows.add(arrow);
                }
                RelicboundMod.CONFIG.optimizeGroundedArrows = false;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (HittableArrow arrow : arrows) arrow.tick();
                }
                long offArrowNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizeGroundedArrows = true;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (HittableArrow arrow : arrows) arrow.tick();
                }
                long onArrowNs = System.nanoTime() - t0;
                for (HittableArrow arrow : arrows) {
                    helper.assertTrue(arrowInGround(arrow),
                            "grounded arrow must stay grounded across benchmark ticks");
                    helper.assertFalse(arrow.isRemoved(),
                            "grounded arrow must survive benchmark ticks");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "grounded_arrows off_ns=%d on_ns=%d entities=150 ticks=20 speedup=%.2fx",
                        offArrowNs, onArrowNs, speedup(offArrowNs, onArrowNs)));
                discardEntities(arrows);
                level.setBlockAndUpdate(arrowSupport, Blocks.AIR.defaultBlockState());
                allRestoreBlocks.remove(arrowSupport);

                // ----------------------------------------------------------
                // 4. armor_stand_push: 150 stationary Marker ArmorStands x 20 ticks
                // ----------------------------------------------------------
                Method benchSetMarker = ArmorStand.class.getDeclaredMethod("setMarker", boolean.class);
                benchSetMarker.setAccessible(true);
                List<ArmorStand> pushStands = new ArrayList<>();
                for (int i = 0; i < 150; i++) {
                    double x = base.getX() + 0.5 + ((i % 15) - 7) * 1.2;
                    double z = base.getZ() + 0.5 + ((i / 15) - 4) * 1.2;
                    ArmorStand stand = new ArmorStand(level, x, base.getY(), z);
                    stand.setNoGravity(true);
                    benchSetMarker.invoke(stand, true);
                    stand.setDeltaMovement(Vec3.ZERO);
                    stand.setOldPosAndRot();
                    level.addFreshEntity(stand);
                    allBenchEntities.add(stand);
                    pushStands.add(stand);
                }
                RelicboundMod.CONFIG.optimizeArmorStands = false;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (ArmorStand stand : pushStands) {
                        stand.setDeltaMovement(Vec3.ZERO);
                        stand.tick();
                    }
                }
                long offStandNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizeArmorStands = true;
                for (ArmorStand stand : pushStands) {
                    stand.setOldPosAndRot();
                    stand.setDeltaMovement(Vec3.ZERO);
                }
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (ArmorStand stand : pushStands) {
                        stand.setDeltaMovement(Vec3.ZERO);
                        stand.tick();
                    }
                }
                long onStandNs = System.nanoTime() - t0;
                for (ArmorStand stand : pushStands) {
                    helper.assertTrue(stand.isMarker(),
                            "armor_stand_push benchmark must stage Marker ArmorStands");
                    helper.assertFalse(stand.isRemoved(),
                            "Marker armor stand must survive optimized push ticks");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "armor_stand_push off_ns=%d on_ns=%d entities=150 ticks=20 speedup=%.2fx",
                        offStandNs, onStandNs, speedup(offStandNs, onStandNs)));
                discardEntities(pushStands);

                // ----------------------------------------------------------
                // 5. brain_sensors_items: 40 villagers + 40 item entities x 20 sensor ticks
                // ----------------------------------------------------------
                List<Villager> benchVillagers = new ArrayList<>();
                List<ItemEntity> benchItems = new ArrayList<>();
                for (int i = 0; i < 40; i++) {
                    double x = base.getX() + 0.5 + ((i % 8) - 3.5) * 2.5;
                    double z = base.getZ() + 0.5 + ((i / 8) - 2) * 2.5;
                    Villager villager = new Villager(EntityTypes.VILLAGER, level);
                    villager.setNoAi(true);
                    villager.setNoGravity(true);
                    villager.setPos(x, base.getY(), z);
                    villager.setDeltaMovement(Vec3.ZERO);
                    level.addFreshEntity(villager);
                    allBenchEntities.add(villager);
                    benchVillagers.add(villager);
                    ItemEntity item = new ItemEntity(level, x + 0.8, base.getY() + 0.25, z,
                            new ItemStack(Items.BREAD));
                    item.setNoGravity(true);
                    item.setDeltaMovement(Vec3.ZERO);
                    item.setNeverPickUp();
                    level.addFreshEntity(item);
                    allBenchEntities.add(item);
                    benchItems.add(item);
                }
                ExposedPlayerSensor benchPlayerSensor = new ExposedPlayerSensor();
                ExposedNearestItemSensor benchItemSensor = new ExposedNearestItemSensor();
                RelicboundMod.CONFIG.optimizeBrainSensors = false;
                RelicboundMod.CONFIG.optimizeBrainBehaviors = false;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (Villager villager : benchVillagers) {
                        benchPlayerSensor.runDoTick(level, villager);
                        benchItemSensor.runDoTick(level, villager);
                    }
                }
                long offBrainNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizeBrainSensors = true;
                RelicboundMod.CONFIG.optimizeBrainBehaviors = true;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (Villager villager : benchVillagers) {
                        benchPlayerSensor.runDoTick(level, villager);
                        benchItemSensor.runDoTick(level, villager);
                    }
                }
                long onBrainNs = System.nanoTime() - t0;
                int sensorSelections = 0;
                for (Villager villager : benchVillagers) {
                    Object mem = villager.getBrain()
                            .getMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM).orElse(null);
                    Object item = mem instanceof Optional<?> opt ? opt.orElse(null) : mem;
                    if (item instanceof ItemEntity) sensorSelections++;
                    helper.assertFalse(villager.isRemoved(),
                            "sensor benchmark villager must survive sensor ticks");
                }
                helper.assertTrue(sensorSelections > 0,
                        "NearestItemSensor must select wanted items under optimized brain behaviors, selections="
                                + sensorSelections);
                for (ItemEntity item : benchItems) {
                    helper.assertFalse(item.isRemoved(),
                            "sensor benchmark item must survive sensor ticks");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "brain_sensors_items off_ns=%d on_ns=%d villagers=40 items=40 ticks=20 speedup=%.2fx",
                        offBrainNs, onBrainNs, speedup(offBrainNs, onBrainNs)));
                discardEntities(benchItems);
                discardEntities(benchVillagers);

                // ----------------------------------------------------------
                // 6. unreachable_pathfinding: 25 walled-off zombies x 20 ticks
                // ----------------------------------------------------------
                List<Zombie> pathZombies = new ArrayList<>();
                List<BlockPos> pathTargets = new ArrayList<>();
                List<BlockPos> pathWalls = new ArrayList<>();
                for (int index = 0; index < 25; index++) {
                    int col = index % 5;
                    int row = index / 5;
                    BlockPos center = base.offset((col - 2) * 4, 0, (row - 2) * 4);
                    for (int dx = -1; dx <= 1; dx++) {
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dz == 0) continue;
                            for (int dy = 0; dy < 2; dy++) {
                                BlockPos wall = center.offset(dx, dy, dz);
                                level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState());
                                pathWalls.add(wall);
                                allRestoreBlocks.add(wall);
                            }
                        }
                    }
                    Zombie zombie = new Zombie(EntityTypes.ZOMBIE, level);
                    zombie.setNoAi(true);
                    zombie.setNoGravity(true);
                    zombie.setPos(center.getX() + 0.5, center.getY(), center.getZ() + 0.5);
                    zombie.setDeltaMovement(Vec3.ZERO);
                    level.addFreshEntity(zombie);
                    allBenchEntities.add(zombie);
                    pathZombies.add(zombie);
                    pathTargets.add(center.offset(2, 0, 0));
                }
                RelicboundMod.CONFIG.optimizePathfindingBackoff = false;
                int offPathNulls = 0;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (int i = 0; i < pathZombies.size(); i++) {
                        if (pathZombies.get(i).getNavigation()
                                .createPath(pathTargets.get(i), 1) == null) {
                            offPathNulls++;
                        }
                    }
                }
                long offPathNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizePathfindingBackoff = true;
                int onPathNulls = 0;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 20; tick++) {
                    for (int i = 0; i < pathZombies.size(); i++) {
                        if (pathZombies.get(i).getNavigation()
                                .createPath(pathTargets.get(i), 1) == null) {
                            onPathNulls++;
                        }
                    }
                }
                long onPathNs = System.nanoTime() - t0;
                helper.assertTrue(offPathNulls == 500 && onPathNulls == 500,
                        "walled-off zombies must stay unreachable, off=" + offPathNulls
                                + " on=" + onPathNulls);
                for (Zombie zombie : pathZombies) {
                    helper.assertTrue(zombie.isAlive(),
                            "walled-off zombie must survive pathfinding benchmark");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "unreachable_pathfinding off_ns=%d on_ns=%d zombies=25 ticks=20 speedup=%.2fx",
                        offPathNs, onPathNs, speedup(offPathNs, onPathNs)));
                discardEntities(pathZombies);
                for (BlockPos wall : pathWalls) {
                    level.setBlockAndUpdate(wall, Blocks.AIR.defaultBlockState());
                }
                allRestoreBlocks.removeAll(pathWalls);

                // ----------------------------------------------------------
                // 7. idle_entity_and_goals: 150 idle zombies x 30 ticks
                // ----------------------------------------------------------
                List<ExposedZombie> idleZombies = new ArrayList<>();
                for (int i = 0; i < 150; i++) {
                    double x = base.getX() + 0.5 + ((i % 15) - 7) * 1.2;
                    double z = base.getZ() + 0.5 + ((i / 15) - 4) * 1.2;
                    ExposedZombie zombie = new ExposedZombie(level);
                    zombie.setNoAi(true);
                    zombie.setNoGravity(true);
                    zombie.setPos(x, base.getY(), z);
                    zombie.setDeltaMovement(Vec3.ZERO);
                    zombie.getGoalSelector().removeAllGoals(goal -> true);
                    NoopBenchGoal idleGoal = new NoopBenchGoal();
                    idleGoal.setFlags(EnumSet.of(Goal.Flag.MOVE));
                    zombie.getGoalSelector().addGoal(1, idleGoal);
                    level.addFreshEntity(zombie);
                    allBenchEntities.add(zombie);
                    idleZombies.add(zombie);
                }
                Method refreshAttributes = LivingEntity.class
                        .getDeclaredMethod("refreshDirtyAttributes");
                refreshAttributes.setAccessible(true);
                RelicboundMod.CONFIG.optimizeIdleEntityTick = false;
                RelicboundMod.CONFIG.optimizeGoalSelector = false;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 30; tick++) {
                    for (ExposedZombie zombie : idleZombies) {
                        zombie.runTickEffects();
                        refreshAttributes.invoke(zombie);
                        zombie.runComputeSpeed();
                        zombie.getGoalSelector().tick();
                    }
                }
                long offIdleNs = System.nanoTime() - t0;
                RelicboundMod.CONFIG.optimizeIdleEntityTick = true;
                RelicboundMod.CONFIG.optimizeGoalSelector = true;
                t0 = System.nanoTime();
                for (int tick = 0; tick < 30; tick++) {
                    for (ExposedZombie zombie : idleZombies) {
                        zombie.runTickEffects();
                        refreshAttributes.invoke(zombie);
                        zombie.runComputeSpeed();
                        zombie.getGoalSelector().tick();
                    }
                }
                long onIdleNs = System.nanoTime() - t0;
                for (ExposedZombie zombie : idleZombies) {
                    helper.assertFalse(zombie.isRemoved(),
                            "idle benchmark zombie must survive optimized ticks");
                    Vec3 speed = lastKnownSpeed(zombie);
                    helper.assertTrue(speed != null && speed.lengthSqr() < 1.0E-9,
                            "stationary idle zombie computeSpeed must stay zero");
                }
                perfLog(String.format(java.util.Locale.ROOT,
                        "idle_entity_and_goals off_ns=%d on_ns=%d zombies=150 ticks=30 speedup=%.2fx",
                        offIdleNs, onIdleNs, speedup(offIdleNs, onIdleNs)));
                discardEntities(idleZombies);

                // ----------------------------------------------------------
                // 8. relicbound_hotpaths
                // ----------------------------------------------------------
                // 8a. RelicManager.isLoadoutValid (2,000 calls)
                for (int i = 0; i < 100; i++) {
                    boolean warmValid = RelicboundMod.RELICS.isLoadoutValid(benchBot.player);
                    if (!warmValid) throw new AssertionError("warmup loadout invalid");
                }
                boolean offValidAgree = true;
                t0 = System.nanoTime();
                for (int i = 0; i < 2000; i++) {
                    boolean valid = LoadoutRules.isValid(
                            RelicboundMod.RELICS.countCombatRelics(benchBot.player),
                            RelicboundMod.RELICS.countUtilityRelics(benchBot.player));
                    offValidAgree &= valid;
                }
                long offLoadoutNs = System.nanoTime() - t0;
                boolean onValidAgree = true;
                t0 = System.nanoTime();
                for (int i = 0; i < 2000; i++) {
                    onValidAgree &= RelicboundMod.RELICS.isLoadoutValid(benchBot.player);
                }
                long onLoadoutNs = System.nanoTime() - t0;
                helper.assertTrue(offValidAgree && onValidAgree,
                        "isLoadoutValid cached path must agree with uncached LoadoutRules");
                perfLog(String.format(java.util.Locale.ROOT,
                        "relicbound_hotpaths.isLoadoutValid off_ns=%d on_ns=%d calls=2000 note=off_uncached_counts_on_cached speedup=%.2fx",
                        offLoadoutNs, onLoadoutNs, speedup(offLoadoutNs, onLoadoutNs)));

                // 8b. QuestManager.find (10,000 calls)
                QuestManager quests = RelicboundMod.QUESTS;
                Method findQuest = QuestManager.class.getDeclaredMethod("find", String.class);
                findQuest.setAccessible(true);
                MethodHandle findQuestHandle = MethodHandles.privateLookupIn(
                        QuestManager.class, MethodHandles.lookup()).unreflect(findQuest);
                for (int i = 0; i < 500; i++) findQuest.invoke(quests, "c2_slay30");
                Object offQuest = null;
                t0 = System.nanoTime();
                for (int i = 0; i < 10000; i++) {
                    offQuest = findQuest.invoke(quests, "c2_slay30");
                    if (offQuest == null) throw new AssertionError("quest lookup returned null");
                }
                long offQuestNs = System.nanoTime() - t0;
                Object onQuest = null;
                t0 = System.nanoTime();
                try {
                    for (int i = 0; i < 10000; i++) {
                        onQuest = findQuestHandle.invoke(quests, "c2_slay30");
                        if (onQuest == null) throw new AssertionError("quest lookup returned null");
                    }
                } catch (Throwable t) {
                    throw t instanceof Exception ex ? ex : new RuntimeException(t);
                }
                long onQuestNs = System.nanoTime() - t0;
                helper.assertTrue(offQuest != null && offQuest == onQuest,
                        "QuestManager.find must return the same cached quest through every invocation path");
                perfLog(String.format(java.util.Locale.ROOT,
                        "relicbound_hotpaths.quest_find off_ns=%d on_ns=%d calls=10000 note=off_reflection_on_methodhandle speedup=%.2fx",
                        offQuestNs, onQuestNs, speedup(offQuestNs, onQuestNs)));

                // 8c. GrimPacketEventsGuardRules cached MethodHandle vs reflective Method.invoke
                Object expectedBuffer = new Object();
                FakeBenchEvent benchEvent = new FakeBenchEvent(expectedBuffer);
                Method reflectiveGetByteBuf = FakeBenchEvent.class.getMethod("getByteBuf");
                for (int i = 0; i < 2000; i++) {
                    reflectiveGetByteBuf.invoke(benchEvent);
                    GrimPacketEventsGuardRules.eventBuffer(benchEvent);
                }
                Object offBuffer = null;
                t0 = System.nanoTime();
                for (int i = 0; i < 50000; i++) {
                    offBuffer = reflectiveGetByteBuf.invoke(benchEvent);
                }
                long offGuardNs = System.nanoTime() - t0;
                Object onBuffer = null;
                t0 = System.nanoTime();
                for (int i = 0; i < 50000; i++) {
                    onBuffer = GrimPacketEventsGuardRules.eventBuffer(benchEvent);
                }
                long onGuardNs = System.nanoTime() - t0;
                helper.assertTrue(offBuffer == expectedBuffer && onBuffer == expectedBuffer,
                        "Grim guard cached MethodHandle must return the same event buffer as reflection");
                perfLog(String.format(java.util.Locale.ROOT,
                        "relicbound_hotpaths.guard_event_buffer off_ns=%d on_ns=%d calls=50000 note=off_reflection_on_cached_methodhandle speedup=%.2fx",
                        offGuardNs, onGuardNs, speedup(offGuardNs, onGuardNs)));
            } finally {
                RelicboundMod.CONFIG.enableRecipeLookupCache = oldRecipeCache;
                RelicboundMod.CONFIG.optimizeEntityBlockEffects = oldBlockEffects;
                RelicboundMod.CONFIG.optimizeGroundedArrows = oldArrows;
                RelicboundMod.CONFIG.optimizeArmorStands = oldArmorStands;
                RelicboundMod.CONFIG.optimizeBrainSensors = oldBrainSensors;
                RelicboundMod.CONFIG.optimizeBrainBehaviors = oldBrainBehaviors;
                RelicboundMod.CONFIG.optimizePathfindingBackoff = oldPathBackoff;
                RelicboundMod.CONFIG.optimizeIdleEntityTick = oldIdleTick;
                RelicboundMod.CONFIG.optimizeGoalSelector = oldGoalSelector;
                RecipeLookupCache.clearAll();
                level.setRainLevel(oldRain);
                for (BlockPos pos : allRestoreBlocks) {
                    try {
                        level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    } catch (Throwable ignored) {
                    }
                }
                for (Entity entity : allBenchEntities) {
                    try {
                        if (entity != null && !entity.isRemoved()) entity.discard();
                    } catch (Throwable ignored) {
                    }
                }
                allBenchEntities.clear();
                allRestoreBlocks.clear();
            }
        });
    }

    private static int runRecipeBenchmark(RecipeManager recipes, ServerLevel level,
                                          SingleRecipeInput dirtSmelt,
                                          SingleRecipeInput ironSmelt,
                                          CraftingInput dirtGrid,
                                          CraftingInput planksGrid,
                                          int count) {
        int ok = 0;
        for (int i = 0; i < count; i++) {
            if (recipes.getRecipeFor(RecipeType.SMELTING, dirtSmelt, level).isEmpty()) {
                ok++;
            }
            if (recipes.getRecipeFor(RecipeType.CRAFTING, dirtGrid, level).isEmpty()) {
                ok++;
            }
            boolean hit = (i & 1) == 0
                    ? recipes.getRecipeFor(RecipeType.SMELTING, ironSmelt, level).isPresent()
                    : recipes.getRecipeFor(RecipeType.CRAFTING, planksGrid, level).isPresent();
            if (hit) ok++;
        }
        return ok;
    }

    private static void perfLog(String line) {
        String message = "[PERF-BENCH] " + line;
        RelicboundMod.LOGGER.info("{}", message);
        System.out.println(message);
    }

    private static double speedup(long offNs, long onNs) {
        return onNs <= 0L ? 0.0 : (double) offNs / (double) onNs;
    }

    private static void discardEntities(List<? extends Entity> entities) {
        for (Entity entity : entities) {
            try {
                if (entity != null && !entity.isRemoved()) entity.discard();
            } catch (Throwable ignored) {
            }
        }
    }

    private static void invokeComputeSpeed(Entity entity) throws Exception {
        Method computeSpeed = Entity.class.getDeclaredMethod("computeSpeed");
        computeSpeed.setAccessible(true);
        computeSpeed.invoke(entity);
    }

    private static Vec3 lastKnownSpeed(Entity entity) throws Exception {
        Field field = Entity.class.getDeclaredField("lastKnownSpeed");
        field.setAccessible(true);
        return (Vec3) field.get(entity);
    }

    private static Vec3 stuckSpeedMultiplier(Entity entity) throws Exception {
        Field field = Entity.class.getDeclaredField("stuckSpeedMultiplier");
        field.setAccessible(true);
        return (Vec3) field.get(entity);
    }

    private static Object trackedField(Object tracked, String name) throws Exception {
        Field field = tracked.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(tracked);
    }

    private static Object trackedEntityFor(ServerLevel level, Entity target) throws Exception {
        Object chunkMap = level.getChunkSource().chunkMap;
        Object found = scanEntityMapFor(chunkMap, target);
        if (found != null) return found;
        try {
            Method addEntity = chunkMap.getClass().getDeclaredMethod("addEntity", Entity.class);
            addEntity.setAccessible(true);
            addEntity.invoke(chunkMap, target);
        } catch (Throwable ignored) {
        }
        return scanEntityMapFor(chunkMap, target);
    }

    private static Object scanEntityMapFor(Object chunkMap, Entity target) throws Exception {
        Field mapField = chunkMap.getClass().getDeclaredField("entityMap");
        mapField.setAccessible(true);
        Object map = mapField.get(chunkMap);
        if (map == null) return null;
        Iterable<?> values = null;
        if (map instanceof java.util.Map<?, ?> asMap) {
            values = asMap.values();
        } else {
            try {
                Method valuesMethod = map.getClass().getMethod("values");
                Object raw = valuesMethod.invoke(map);
                if (raw instanceof Iterable<?> iterable) values = iterable;
            } catch (Throwable ignored) {
            }
        }
        if (values == null) return null;
        for (Object tracked : values) {
            if (tracked == null) continue;
            try {
                if (trackedField(tracked, "entity") == target) return tracked;
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static void callUpdatePlayers(Object tracked, List<ServerPlayer> players)
            throws Exception {
        Method updatePlayers = tracked.getClass()
                .getDeclaredMethod("updatePlayers", List.class);
        updatePlayers.setAccessible(true);
        updatePlayers.invoke(tracked, players);
    }

    private static Set<?> trackedSeenBy(Object tracked) throws Exception {
        return (Set<?>) trackedField(tracked, "seenBy");
    }

    private static final class ExposedNearestItemSensor extends NearestItemSensor {
        void runDoTick(ServerLevel level, Mob mob) {
            doTick(level, mob);
        }
    }

    private static final class ExposedZombie extends Zombie {
        ExposedZombie(ServerLevel level) {
            super(EntityTypes.ZOMBIE, level);
        }

        void runTickEffects() {
            tickEffects();
        }

        void runComputeSpeed() {
            computeSpeed();
        }
    }

    private static final class NoopBenchGoal extends Goal {
        @Override
        public boolean canUse() {
            return true;
        }

        @Override
        public boolean canContinueToUse() {
            return true;
        }

        @Override
        public boolean requiresUpdateEveryTick() {
            return true;
        }

        @Override
        public void tick() {
        }
    }

    public static final class FakeBenchEvent {
        private final Object buffer;

        FakeBenchEvent(Object buffer) {
            this.buffer = buffer;
        }

        public Object getByteBuf() {
            return buffer;
        }
    }

    private static boolean selectorHasRunningGoal(GoalSelector selector) {
        for (var wrapped : selector.getAvailableGoals()) {
            if (wrapped.isRunning()) return true;
        }
        return false;
    }

    private static boolean arrowInGround(AbstractArrow arrow) {
        try {
            Method isInGround = AbstractArrow.class.getDeclaredMethod("isInGround");
            isInGround.setAccessible(true);
            return (Boolean) isInGround.invoke(arrow);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("could not read AbstractArrow.isInGround", e);
        }
    }

    private static final class ExposedPlayerSensor extends PlayerSensor {
        void runDoTick(ServerLevel level, LivingEntity entity) {
            doTick(level, entity);
        }
    }

    private static final class HittableArrow extends Arrow {
        HittableArrow(ServerLevel level) {
            super(EntityTypes.ARROW, level);
        }

        void forceBlockHit(BlockPos pos) {
            onHitBlock(new BlockHitResult(position(), Direction.UP, pos, false));
        }
    }

    private static Vec3 nearestJavelin(ServerLevel level, BlockPos base) {
        Vec3 center = new Vec3(base.getX() + 0.5, base.getY(), base.getZ() + 0.5);
        Vec3 best = null;
        double bestDistance = Double.MAX_VALUE;
        for (Display.ItemDisplay display : level.getEntitiesOfClass(Display.ItemDisplay.class,
                new AABB(base).inflate(48.0))) {
            if (!display.entityTags().contains("relicbound_vfx")) continue;
            double distance = display.position().distanceTo(center);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = display.position();
            }
        }
        return best;
    }

    // ==================================================================
    // Harness
    // ==================================================================

    @FunctionalInterface
    private interface ScenarioBody {
        void run(Fixture fixture) throws Exception;
    }

    private static void architectAction(Bot bot, String... actions) {
        for (String action : actions) {
            sleepMillis(170);
            RelicboundMod.RELICS.handleArchitectAction(bot.player, action);
        }
    }

    private static InteractionResult builderUse(Bot bot, ServerLevel level,
                                                BlockPos clicked, Direction face) {
        sleepMillis(140);
        return RelicboundMod.RELICS.onUseBlock(bot.player, level, InteractionHand.MAIN_HAND,
                new BlockHitResult(Vec3.atCenterOf(clicked), face, clicked, false));
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void runNow(GameTestHelper helper, String label, ScenarioBody body) {
        Fixture fixture = new Fixture(helper);
        Throwable failure = null;
        try {
            body.run(fixture);
        } catch (Throwable t) {
            failure = t;
        }
        try {
            fixture.close();
        } catch (Throwable t) {
            if (failure == null) failure = t;
        }
        if (failure != null) {
            RelicboundMod.LOGGER.error("[SystemsTest] FAIL {}", label, failure);
            helper.fail(label + ": " + failure.getClass().getSimpleName()
                    + ": " + failure.getMessage());
        } else {
            RelicboundMod.LOGGER.info("[SystemsTest] PASS {}", label);
            helper.succeed();
        }
    }

    /**
     * Runs a scenario only once every global singleton it needs is idle. All
     * mutation happens inside this one tick, so no other GameTest callback can
     * observe an event/tournament created here.
     */
    private static void runWhen(GameTestHelper helper, String label,
                                java.util.function.BooleanSupplier ready, ScenarioBody body) {
        AtomicBoolean started = new AtomicBoolean();
        helper.onEachTick(() -> {
            if (started.get()) return;
            if (!ready.getAsBoolean()) return;
            started.set(true);
            runNow(helper, label, body);
        });
    }

    private static boolean eventSlotFree() {
        return RelicboundMod.EVENTS.getActiveEvent() == EventManager.EventKind.NONE
                && !RelicboundMod.TOURNAMENTS.isActive();
    }

    private static boolean tournamentSlotFree() {
        return eventSlotFree()
                && (RelicboundMod.DUELS == null
                || !RelicboundMod.DUELS.hasActiveMatches());
    }

    private static final class Fixture implements AutoCloseable {
        final GameTestHelper helper;
        final MinecraftServer server;
        final ServerLevel level;
        final List<Bot> bots = new ArrayList<>();
        final List<Runnable> cleanups = new ArrayList<>();
        boolean closed;

        Fixture(GameTestHelper helper) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.server = level.getServer();
        }

        Bot bot(String label) {
            Bot bot = spawnBot(level, label);
            bots.add(bot);
            return bot;
        }

        Bot recordingBot(String label) {
            Bot bot = spawnBot(level, label, true);
            bots.add(bot);
            return bot;
        }

        BlockPos base(int y) {
            return helper.absolutePos(new BlockPos(2, y, 2));
        }

        void platform(BlockPos center, int radius) {
            int y = center.getY() - 1;
            for (int x = -radius; x <= radius; x++) {
                for (int z = -radius; z <= radius; z++) {
                    level.setBlockAndUpdate(center.offset(x, y - center.getY(), z),
                            Blocks.SMOOTH_STONE.defaultBlockState());
                    level.setBlockAndUpdate(center.offset(x, y - center.getY() - 1, z),
                            Blocks.STONE.defaultBlockState());
                }
            }
        }

        void place(Bot bot, BlockPos pos) {
            teleport(level, bot.player, pos, 0.0f, 0.0f);
        }

        void onCleanup(Runnable cleanup) {
            cleanups.add(cleanup);
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            for (int i = cleanups.size() - 1; i >= 0; i--) {
                try {
                    cleanups.get(i).run();
                } catch (Throwable t) {
                    RelicboundMod.LOGGER.warn("[SystemsTest] cleanup step failed: {}",
                            t.getMessage());
                }
            }
            for (int i = bots.size() - 1; i >= 0; i--) {
                bots.get(i).remove();
            }
            bots.clear();
            cleanups.clear();
        }
    }

    private static final class Bot {
        final UUID id;
        final String name;
        final ServerPlayer player;
        final Connection connection;
        final EmbeddedChannel channel;
        final MinecraftServer server;

        Bot(UUID id, String name, ServerPlayer player, Connection connection,
            EmbeddedChannel channel, MinecraftServer server) {
            this.id = id;
            this.name = name;
            this.player = player;
            this.connection = connection;
            this.channel = channel;
            this.server = server;
        }

        void remove() {
            try {
                player.getInventory().clearContent();
                if (player.containerMenu != null) player.containerMenu.setCarried(ItemStack.EMPTY);
                if (server.getPlayerList().getPlayer(id) != null) {
                    server.getPlayerList().remove(player);
                }
            } catch (Throwable ignored) {
            }
            try {
                NameAndId entry = new NameAndId(id, name);
                if (server.getPlayerList().isOp(entry)) server.getPlayerList().deop(entry);
            } catch (Throwable ignored) {
            }
            try {
                channel.finishAndReleaseAll();
            } catch (Throwable ignored) {
            }
        }

        /** True when an action-bar message sent to this bot contains {@code text}. */
        boolean actionBarContains(String text) {
            if (!(player instanceof RecordingPlayer recording)) return false;
            for (Component message : recording.actionBar) {
                if (message.getString().contains(text)) return true;
            }
            return false;
        }

        /** True when a chat message sent to this bot contains {@code text}. */
        boolean chatContains(String text) {
            if (!(player instanceof RecordingPlayer recording)) return false;
            for (Component message : recording.chat) {
                if (message.getString().contains(text)) return true;
            }
            return false;
        }
    }

    /**
     * Test-only player that captures action-bar/chat messages so Easter eggs
     * such as {@code *bonk*} and {@code Not even close.} can be asserted
     * end-to-end without a real client.
     */
    private static final class RecordingPlayer extends ServerPlayer {
        final List<Component> actionBar = new ArrayList<>();
        final List<Component> chat = new ArrayList<>();

        RecordingPlayer(MinecraftServer server, ServerLevel level, GameProfile profile,
                        CommonListenerCookie cookie) {
            super(server, level, profile, cookie.clientInformation());
        }

        @Override
        public void sendSystemMessage(Component component, boolean actionBar) {
            (actionBar ? this.actionBar : this.chat).add(component);
            super.sendSystemMessage(component, actionBar);
        }
    }

    private static Bot spawnBot(ServerLevel level, String label) {
        return spawnBot(level, label, false);
    }

    private static Bot spawnBot(ServerLevel level, String label, boolean recording) {
        MinecraftServer server = level.getServer();
        String name = "pt" + label + Integer.toHexString(BOT_IDS.incrementAndGet())
                + Integer.toHexString((int) (System.nanoTime() & 0xff));
        if (name.length() > 16) name = name.substring(0, 16);
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = recording
                ? new RecordingPlayer(server, level, profile, cookie)
                : new ServerPlayer(server, level, profile, cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        // The lean GameTest server keeps vanilla spawn protection enabled; op
        // the synthetic bot so production mayInteract/build gates can be tested.
        NameAndId opEntry = new NameAndId(profile);
        if (!server.getPlayerList().isOp(opEntry)) {
            server.getPlayerList().op(opEntry);
        }
        player.setGameMode(GameType.SURVIVAL);
        return new Bot(player.getUUID(), player.getName().getString(), player,
                connection, channel, server);
    }

    private static void teleport(ServerLevel level, ServerPlayer player, BlockPos pos,
                                 float yaw, float pitch) {
        player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
                Set.of(), yaw, pitch, false);
        player.setDeltaMovement(Vec3.ZERO);
        player.resetFallDistance();
    }

    private static Holder<Enchantment> enchantment(ServerLevel level,
                                                    ResourceKey<Enchantment> key) {
        return level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(key);
    }

    private static int countItem(ServerPlayer player, Item item) {
        int count = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.getItem() == item) count += stack.getCount();
        }
        return count;
    }

    private static int countDropped(ServerLevel level, BlockPos pos, Item item) {
        return countDropped(level, new AABB(pos).inflate(4.0), item);
    }

    private static int countDropped(ServerLevel level, AABB box, Item item) {
        int count = 0;
        for (ItemEntity entity : level.getEntitiesOfClass(ItemEntity.class,
                box, e -> e.getItem().is(item))) {
            count += entity.getItem().getCount();
        }
        return count;
    }

    private static boolean isParkourTool(ItemStack stack, String tool) {
        if (stack.isEmpty()) return false;
        var data = stack.get(DataComponents.CUSTOM_DATA);
        return data != null && tool.equals(data.copyTag().getStringOr("relicbound_parkour_tool", ""));
    }

    private static boolean inside(int x, int y, int z, net.minecraft.core.Vec3i size) {
        return x >= 0 && y >= 0 && z >= 0
                && x <= size.getX() && y <= size.getY() && z <= size.getZ();
    }

    private static boolean near(double value, double target) {
        return Math.abs(value - target) < 0.05;
    }

    /** Test-only Zombie that records how many times the loot table was rolled. */
    private static final class RecordingZombie extends Zombie {
        int rolls;

        RecordingZombie(ServerLevel level) {
            super(EntityTypes.ZOMBIE, level);
        }

        @Override
        public void dropFromLootTable(ServerLevel level, DamageSource source,
                                      boolean playerKill, ResourceKey<LootTable> table) {
            rolls++;
            super.dropFromLootTable(level, source, playerKill, table);
        }
    }
}
