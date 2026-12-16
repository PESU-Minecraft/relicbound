package com.relicbound.gametest;

import com.relicbound.RelicboundMod;
import com.relicbound.event.EventManager;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.RelicType;
import com.relicbound.tournament.ParkourCourse;
import com.relicbound.tournament.TournamentManager;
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
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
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

            int buildY = RelicboundMod.CONFIG.arenaY + 1;
            int spacing = Math.max(16, RelicboundMod.CONFIG.buildPlotSpacing);
            BlockPos aPlot = new BlockPos(RelicboundMod.CONFIG.arenaX, buildY,
                    RelicboundMod.CONFIG.arenaZ);
            BlockPos bPlot = new BlockPos(RelicboundMod.CONFIG.arenaX + spacing, buildY,
                    RelicboundMod.CONFIG.arenaZ);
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

            // /relic parkour: activate the fallback course, then join practice.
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
