package com.relicbound.gametest;

import com.relicbound.RelicboundMod;
import com.relicbound.duel.DuelArenaPool;
import com.relicbound.duel.DuelArenaSlot;
import com.relicbound.duel.DuelArenaSpec;
import com.relicbound.duel.DuelCharacteristic;
import com.relicbound.duel.DuelGuis;
import com.relicbound.duel.DuelKit;
import com.relicbound.duel.DuelKitRegistry;
import com.relicbound.duel.DuelManager;
import com.relicbound.duel.DuelMatch;
import com.relicbound.duel.DuelPartyManager;
import com.relicbound.tournament.TournamentBracket;
import com.relicbound.tournament.TournamentManager;
import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.SessionLock;
import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * End-to-end playtests for the duel, queue, party, kit editor, spectator and
 * tournament surfaces.
 *
 * <p>These tests use real {@link ServerPlayer} bots with an embedded Netty
 * connection, so inventories, menus, Brigadier commands, PvP damage and
 * disconnect handling all follow the production code paths. Every scenario is
 * serialised through {@link TestGate}: the GameTest runner puts all tests in a
 * single batch, and the managers are global server singletons, so two scenarios
 * must never mutate them at the same time.</p>
 */
public class DuelAndPvpPlaytestGameTest {
    private static final AtomicInteger BOT_IDS = new AtomicInteger();
    private static final AtomicInteger SCENARIO_IDS = new AtomicInteger();
    private static final AtomicInteger TEST_TICKETS = new AtomicInteger();
    private static final AtomicInteger ACTIVE_TEST = new AtomicInteger(-1);

    private static final DuelManager DUELS = RelicboundMod.DUELS;
    private static final TournamentManager TOURNAMENTS = RelicboundMod.TOURNAMENTS;

    // ==================================================================
    // 1. 1v1 rated duel: countdown, real PvP damage, vault, Elo
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void duel1v1RatedFlowEloAndVaultRestore(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "1v1 rated duel");
        Gate gate = new Gate(helper, "1v1 rated duel/Elo/vault", s::cleanup);
        int[] state = {0};
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];
        DuelMatch[] match = new DuelMatch[1];
        int[] before = new int[2];

        gate.start(() -> {
            switch (state[0]) {
                case 0 -> {
                    a[0] = s.bot("a");
                    b[0] = s.bot("b");
                    BlockPos base = s.base(2);
                    s.platform(base, base.offset(8, 0, 0));
                    s.place(a[0], base);
                    s.place(b[0], base.offset(8, 0, 0));

                    a[0].player.getInventory().clearContent();
                    a[0].player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 10));
                    b[0].player.getInventory().clearContent();
                    b[0].player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 5));

                    String arenaId = s.arena("1v1", base, base.offset(8, 0, 0), false);
                    DuelArenaSlot slot = s.slot(arenaId, "sword");
                    before[0] = DUELS.stats.getRating(a[0].id, "sword");
                    before[1] = DUELS.stats.getRating(b[0].id, "sword");
                    match[0] = s.match("sword", true, slot, List.of(a[0]), List.of(b[0]), false);

                    helper.assertTrue(DUELS.vault.isVaulted(a[0].id),
                            "A inventory must be vaulted during a duel");
                    helper.assertTrue(DUELS.vault.isVaulted(b[0].id),
                            "B inventory must be vaulted during a duel");
                    helper.assertTrue(countItem(a[0].player, Items.DIAMOND) == 0,
                            "A's original diamonds must be cleared while the kit is active");
                    helper.assertTrue(hasItem(a[0].player, Items.DIAMOND_SWORD),
                            "the sword kit must be applied to A");
                    helper.assertTrue(DUELS.isInActiveDuelOrEdit(a[0].id),
                            "A must be registered as an active duel participant");
                    helper.assertTrue(SessionLock.hasExclusiveSession(a[0].player),
                            "a live duel must be an exclusive session");
                    helper.assertTrue(SessionLock.isProtectedTemporaryInventory(a[0].player),
                            "a duel participant's live inventory is temporary/vaulted");
                    helper.assertTrue(SessionLock.canEnterExclusiveSession(
                                    a[0].player, false, "parkour practice") != null,
                            "a duel participant must not enter another exclusive session");
                    helper.assertTrue(ProgressionGuard.shouldSuppressProgression(a[0].player),
                            "duel progression must be suppressed");
                    state[0] = 1;
                }
                case 1 -> {
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;

                    // Mutual exclusion: tournament signup must refuse while a duel is live.
                    TOURNAMENTS.startSignup(s.server, TournamentManager.Mode.PVP_BRACKET, false);
                    helper.assertFalse(TOURNAMENTS.isActive(),
                            "a tournament must not start while a rated duel is active");

                    ServerPlayer winner = a[0].player;
                    ServerPlayer loser = b[0].player;
                    loser.setHealth(1.0f);
                    DamageSource source = s.level.damageSources().playerAttack(winner);
                    loser.hurtServer(s.level, source, 10.0f);
                    helper.assertTrue(
                            match[0].phase() == DuelMatch.Phase.ENDGAME
                                    || match[0].phase() == DuelMatch.Phase.FINISHED,
                            "fatal PvP damage must end the match, phase=" + match[0].phase());
                    state[0] = 2;
                }
                case 2 -> {
                    if (match[0].phase() != DuelMatch.Phase.FINISHED) return;

                    helper.assertFalse(DUELS.vault.isVaulted(a[0].id),
                            "A inventory must be restored after the match");
                    helper.assertFalse(DUELS.vault.isVaulted(b[0].id),
                            "B inventory must be restored after the match");
                    helper.assertTrue(countItem(a[0].player, Items.DIAMOND) == 10,
                            "A must get exactly 10 diamonds back, got "
                                    + countItem(a[0].player, Items.DIAMOND));
                    helper.assertTrue(countItem(b[0].player, Items.EMERALD) == 5,
                            "B must get exactly 5 emeralds back, got "
                                    + countItem(b[0].player, Items.EMERALD));

                    int afterA = DUELS.stats.getRating(a[0].id, "sword");
                    int afterB = DUELS.stats.getRating(b[0].id, "sword");
                    helper.assertTrue(afterA > before[0],
                            "winner Elo must rise: " + before[0] + " -> " + afterA);
                    helper.assertTrue(afterB < before[1],
                            "loser Elo must fall: " + before[1] + " -> " + afterB);
                    helper.assertTrue(DUELS.matchOf(a[0].id) == null,
                            "a finished match must be unregistered from the manager");
                    helper.assertFalse(TOURNAMENTS.isActive(),
                            "the refused tournament must still be idle");

                    RelicboundMod.LOGGER.info(
                            "[Playtest] 1v1 PASS Elo {}->{} / {}->{}",
                            before[0], afterA, before[1], afterB);
                    state[0] = 3;
                    gate.pass();
                }
            }
        });
    }

    // ==================================================================
    // 2. Best-of-three sumo with two ring-outs and a deciding round
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void sumoBestOfThreeRingOutFlow(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "Bo3 sumo");
        Gate gate = new Gate(helper, "Bo3 sumo ring-out", s::cleanup);
        int[] state = {0};
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];
        DuelMatch[] match = new DuelMatch[1];

        gate.start(() -> {
            switch (state[0]) {
                case 0 -> {
                    a[0] = s.bot("a");
                    b[0] = s.bot("b");
                    BlockPos base = s.base(2);
                    s.platform(base, base.offset(8, 0, 0));
                    s.place(a[0], base);
                    s.place(b[0], base.offset(8, 0, 0));
                    String arenaId = s.arena("sumo", base, base.offset(8, 0, 0), false);
                    DuelArenaSlot slot = s.slot(arenaId, "sumo");
                    match[0] = s.match("sumo", true, slot, List.of(a[0]), List.of(b[0]), true);
                    helper.assertTrue(match[0].kit() != null
                                    && match[0].kit().hasCharacteristic(DuelCharacteristic.SUMO),
                            "the sumo kit must expose the SUMO characteristic");
                    helper.assertTrue(match[0].round() == 1,
                            "a fresh Bo3 match must start in round 1");
                    state[0] = 1;
                }
                case 1 -> {
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;
                    helper.assertTrue(match[0].round() == 1,
                            "first fight must be round 1, got " + match[0].round());
                    ringOut(s, match[0], b[0]);
                    helper.assertTrue(match[0].roundWinsA() == 1 && match[0].roundWinsB() == 0,
                            "A must lead 1-0 after B rings out, score="
                                    + match[0].roundWinsA() + "-" + match[0].roundWinsB());
                    state[0] = 2;
                }
                case 2 -> {
                    if (match[0].phase() == DuelMatch.Phase.COUNTDOWN) return;
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;
                    helper.assertTrue(match[0].round() == 2,
                            "second fight must be round 2, got " + match[0].round());
                    ringOut(s, match[0], a[0]);
                    helper.assertTrue(match[0].roundWinsA() == 1 && match[0].roundWinsB() == 1,
                            "score must be 1-1 after A rings out, score="
                                    + match[0].roundWinsA() + "-" + match[0].roundWinsB());
                    state[0] = 3;
                }
                case 3 -> {
                    if (match[0].phase() == DuelMatch.Phase.COUNTDOWN) return;
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;
                    helper.assertTrue(match[0].round() == 3,
                            "third fight must be the decider, got " + match[0].round());
                    ringOut(s, match[0], b[0]);
                    helper.assertTrue(match[0].roundWinsA() == 2 && match[0].roundWinsB() == 1,
                            "A must win the Bo3 2-1, score="
                                    + match[0].roundWinsA() + "-" + match[0].roundWinsB());
                    state[0] = 4;
                }
                case 4 -> {
                    if (match[0].phase() != DuelMatch.Phase.FINISHED) return;
                    helper.assertFalse(DUELS.vault.isVaulted(a[0].id),
                            "A inventory must be restored after the Bo3");
                    helper.assertFalse(DUELS.vault.isVaulted(b[0].id),
                            "B inventory must be restored after the Bo3");
                    helper.assertTrue(DUELS.matchOf(a[0].id) == null,
                            "a completed Bo3 must be unregistered");
                    RelicboundMod.LOGGER.info("[Playtest] Bo3 sumo PASS score=2-1");
                    state[0] = 5;
                    gate.pass();
                }
            }
        });
    }

    // ==================================================================
    // 3. Betting GUI + opponent-half / PICKUP_ALL+CLONE+THROW / banned item
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void bettingGuiRejectsDupeVectors(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "betting anti-dupe");
        Gate gate = new Gate(helper, "betting GUI anti-dupe", s::cleanup);
        int[] state = {0};
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];

        gate.start(() -> {
            if (state[0] == 0) {
                a[0] = s.bot("a");
                b[0] = s.bot("b");
                a[0].player.getInventory().clearContent();
                b[0].player.getInventory().clearContent();
                a[0].player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 10));
                a[0].player.getInventory().setItem(1, new ItemStack(Items.DIAMOND, 3));
                a[0].player.getInventory().setItem(2, new ItemStack(Items.SHULKER_BOX));
                b[0].player.getInventory().setItem(0, new ItemStack(Items.EMERALD, 5));
                // Both players have cleared the 5-match wager eligibility gate.
                DUELS.stats.getOrCreate(a[0].id, a[0].name).wins = DuelManager.WAGER_MIN_MATCHES;
                DUELS.stats.getOrCreate(b[0].id, b[0].name).wins = DuelManager.WAGER_MIN_MATCHES;

                DUELS.guis.openBettingGui(DUELS, a[0].player, b[0].player, "sword", null, false);
                helper.assertTrue(DUELS.guis.isInBetting(a[0].id),
                        "A must be in a betting session");
                helper.assertTrue(DUELS.guis.isInBetting(b[0].id),
                        "B must be in a betting session");
                helper.assertTrue(a[0].player.containerMenu instanceof DuelGuis.DuelMenu,
                        "A must have the real betting chest menu, got "
                                + a[0].player.containerMenu.getClass().getName());
                helper.assertTrue(b[0].player.containerMenu instanceof DuelGuis.DuelMenu,
                        "B must have the real betting chest menu");
                state[0] = 1;
                return;
            }

            if (state[0] == 1) {
                DuelGuis.DuelMenu aMenu = menu(a[0]);
                DuelGuis.DuelMenu bMenu = menu(b[0]);

                // Move A's 10 diamonds into A's own half (slot 0).
                click(a[0], 81, 0, ContainerInput.PICKUP);
                helper.assertTrue(!aMenu.getCarried().isEmpty()
                                && aMenu.getCarried().getItem() == Items.DIAMOND,
                        "A should be carrying the diamonds after picking them up");
                click(a[0], 0, 0, ContainerInput.PICKUP);
                helper.assertTrue(aMenu.getCarried().isEmpty(),
                        "A's cursor should be empty after placing the wager");
                helper.assertTrue(aMenu.getSlot(0).getItem().getItem() == Items.DIAMOND
                                && aMenu.getSlot(0).getItem().getCount() == 10,
                        "A's half slot 0 must hold the 10-diamond wager");

                // Move B's 5 emeralds into B's own half (slot 5).
                click(b[0], 81, 0, ContainerInput.PICKUP);
                click(b[0], 5, 0, ContainerInput.PICKUP);
                helper.assertTrue(bMenu.getSlot(5).getItem().getItem() == Items.EMERALD
                                && bMenu.getSlot(5).getItem().getCount() == 5,
                        "B's half slot 5 must hold the 5-emerald wager");

                // CHECK 1: A cannot take an item from B's half.
                click(a[0], 5, 0, ContainerInput.PICKUP);
                helper.assertTrue(aMenu.getSlot(5).getItem().getCount() == 5,
                        "opponent-half PICKUP must not remove B's emeralds");
                helper.assertTrue(aMenu.getCarried().isEmpty(),
                        "opponent-half PICKUP must not put emeralds on A's cursor");

                // CHECK 2: PICKUP_ALL / CLONE / THROW are all rejected.
                click(a[0], 82, 0, ContainerInput.PICKUP);
                helper.assertTrue(aMenu.getCarried().getCount() == 3,
                        "A should carry the 3 test diamonds");
                click(a[0], 5, 0, ContainerInput.PICKUP_ALL);
                helper.assertTrue(bMenu.getSlot(5).getItem().getCount() == 5,
                        "PICKUP_ALL must not pull from the opponent's half");
                click(a[0], 0, 0, ContainerInput.CLONE);
                helper.assertTrue(aMenu.getSlot(0).getItem().getCount() == 10,
                        "CLONE must not duplicate the wager stack");
                click(a[0], 5, 0, ContainerInput.CLONE);
                helper.assertTrue(bMenu.getSlot(5).getItem().getCount() == 5,
                        "CLONE must not duplicate the opponent's wager");
                click(a[0], 0, 0, ContainerInput.QUICK_CRAFT);
                helper.assertTrue(aMenu.getSlot(0).getItem().getCount() == 10,
                        "QUICK_CRAFT must not move or split A's wager stack");
                click(a[0], 5, 0, ContainerInput.QUICK_CRAFT);
                helper.assertTrue(bMenu.getSlot(5).getItem().getCount() == 5,
                        "QUICK_CRAFT must not touch the opponent's wager slots");
                click(a[0], 5, 2, ContainerInput.THROW);
                helper.assertTrue(bMenu.getSlot(5).getItem().getCount() == 5,
                        "THROW must not drop the opponent's wager");
                helper.assertTrue(aMenu.getCarried().getCount() == 3,
                        "the blocked dupe attempts must leave A's carried stack intact");
                click(a[0], 82, 0, ContainerInput.PICKUP);
                helper.assertTrue(aMenu.getCarried().isEmpty(),
                        "A should put the 3 test diamonds back");

                // CHECK 3: banned containers cannot enter the wager via SWAP.
                click(a[0], 1, 2, ContainerInput.SWAP);
                helper.assertTrue(aMenu.getSlot(1).getItem().isEmpty(),
                        "a shulker box must not be swappable into a wager slot");
                helper.assertTrue(countItem(a[0].player, Items.SHULKER_BOX) == 1,
                        "the banned shulker box must remain in A's inventory");

                // Ready state is reset by any wager edit.
                click(a[0], 45, 0, ContainerInput.PICKUP);
                helper.assertTrue(nameOf(aMenu, 13).contains("A: READY"),
                        "A should be ready, center label=" + nameOf(aMenu, 13));
                click(a[0], 0, 0, ContainerInput.PICKUP); // pick the 10 diamonds back up
                helper.assertTrue(nameOf(aMenu, 13).contains("A: NOT READY"),
                        "editing the wager must reset readiness, center label=" + nameOf(aMenu, 13));
                click(a[0], 0, 0, ContainerInput.PICKUP); // put them back
                helper.assertTrue(aMenu.getSlot(0).getItem().getCount() == 10,
                        "A's wager must be back in slot 0 before cancelling");

                // Cancel and verify every item is returned exactly once.
                click(a[0], 49, 0, ContainerInput.PICKUP);
                helper.assertFalse(DUELS.guis.isInBetting(a[0].id),
                        "cancelling must remove A's betting session");
                helper.assertFalse(DUELS.guis.isInBetting(b[0].id),
                        "cancelling must remove B's betting session");
                helper.assertTrue(countItem(a[0].player, Items.DIAMOND) == 13,
                        "A must recover exactly 13 diamonds, got "
                                + countItem(a[0].player, Items.DIAMOND));
                helper.assertTrue(countItem(b[0].player, Items.EMERALD) == 5,
                        "B must recover exactly 5 emeralds, got "
                                + countItem(b[0].player, Items.EMERALD));
                helper.assertTrue(countItem(a[0].player, Items.SHULKER_BOX) == 1,
                        "A's shulker box must be returned");
                RelicboundMod.LOGGER.info("[Playtest] betting anti-dupe PASS");
                state[0] = 2;
                gate.pass();
            }
        });
    }

    // ==================================================================
    // 4. Kit editor: removed item / extra item rejected, valid swap saved
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void kitEditorRejectsContentDuplication(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "kit editor anti-dupe");
        Gate gate = new Gate(helper, "kit editor anti-dupe", s::cleanup);
        Bot[] a = new Bot[1];

        gate.start(() -> {
            a[0] = s.bot("a");
            BlockPos base = s.base(2);
            s.place(a[0], base);
            a[0].player.getInventory().clearContent();
            a[0].player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 3));

            int editResult = command(a[0], "kit edit sword");
            helper.assertTrue(editResult == 1, "/kit edit sword must succeed, got " + editResult);
            helper.assertTrue(DUELS.isInKitEdit(a[0].id),
                    "A must be flagged as editing a kit");
            helper.assertTrue(DUELS.vault.isVaulted(a[0].id),
                    "the editor must vault A's real inventory");
            helper.assertTrue(hasItem(a[0].player, Items.DIAMOND_SWORD),
                    "the sword kit must be laid out in the editor");
            helper.assertTrue(SessionLock.hasExclusiveSession(a[0].player),
                    "kit editor must be an exclusive session");
            helper.assertTrue(SessionLock.isProtectedTemporaryInventory(a[0].player),
                    "kit editor carries a temporary inventory");
            helper.assertTrue("Kit Editor".equals(SessionLock.activeSessionName(a[0].player)),
                    "active session label must be Kit Editor");
            helper.assertTrue(SessionLock.canEnterExclusiveSession(
                            a[0].player, false, "a duel") != null,
                    "a kit editor must not enter a duel");
            helper.assertTrue(ProgressionGuard.isActionLocked(a[0].player),
                    "kit editor must lock item actions");
            helper.assertTrue(ProgressionGuard.shouldSuppressProgression(a[0].player),
                    "kit editor must suppress vanilla progression");

            int firstSlot = findNonEmpty(a[0].player, 0, 35);
            helper.assertTrue(firstSlot >= 0, "the kit must contain a main-inventory item");
            ItemStack removed = a[0].player.getInventory().getItem(firstSlot).copy();
            a[0].player.getInventory().setItem(firstSlot, ItemStack.EMPTY);
            int removedSave = command(a[0], "kit save");
            helper.assertTrue(removedSave == 0,
                    "/kit save must reject a removed kit item, got " + removedSave);
            helper.assertTrue(DUELS.isInKitEdit(a[0].id),
                    "A must still be editing after the rejected save");

            a[0].player.getInventory().setItem(firstSlot, removed);
            int extraSlot = findEmpty(a[0].player, 0, 35);
            helper.assertTrue(extraSlot >= 0, "the kit editor must have a free slot");
            a[0].player.getInventory().setItem(extraSlot,
                    new ItemStack(Items.NETHERITE_INGOT, 64));
            int extraSave = command(a[0], "kit save");
            helper.assertTrue(extraSave == 0,
                    "/kit save must reject an extra stack, got " + extraSave);
            helper.assertTrue(DUELS.isInKitEdit(a[0].id),
                    "A must still be editing after the extra-item rejection");
            a[0].player.getInventory().setItem(extraSlot, ItemStack.EMPTY);

            int slot1 = findNonEmpty(a[0].player, 0, 35);
            int slot2 = findNonEmpty(a[0].player, slot1 + 1, 35);
            helper.assertTrue(slot1 >= 0 && slot2 >= 0,
                    "the kit needs two main-inventory stacks for a layout swap");
            ItemStack one = a[0].player.getInventory().getItem(slot1).copy();
            ItemStack two = a[0].player.getInventory().getItem(slot2).copy();
            a[0].player.getInventory().setItem(slot1, two);
            a[0].player.getInventory().setItem(slot2, one);

            int validSave = command(a[0], "kit save");
            helper.assertTrue(validSave == 1,
                    "/kit save must accept a pure slot rearrangement, got " + validSave);
            helper.assertFalse(DUELS.isInKitEdit(a[0].id),
                    "a successful save must exit the editor");
            helper.assertFalse(DUELS.vault.isVaulted(a[0].id),
                    "a successful save must restore the real inventory");
            helper.assertTrue(countItem(a[0].player, Items.DIAMOND) == 3,
                    "A's original diamonds must return, got "
                            + countItem(a[0].player, Items.DIAMOND));
            helper.assertFalse(SessionLock.hasExclusiveSession(a[0].player),
                    "finishing kit edit must release the exclusive session");
            RelicboundMod.LOGGER.info("[Playtest] kit editor anti-dupe PASS");
            gate.pass();
        });
    }

    // ==================================================================
    // 5. Queues, 2v2 party, friendly-fire toggle and relic ally checks
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void queuePartyAndRelicAllyRules(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "party/relic allies");
        Gate gate = new Gate(helper, "queues/2v2 party/relic allies", s::cleanup);
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];
        Bot[] c = new Bot[1];
        Bot[] d = new Bot[1];
        DuelMatch[] match = new DuelMatch[1];
        int[] state = {0};

        gate.start(() -> {
            if (state[0] == 1) {
                // Relic abilities stay locked through the countdown; once the
                // fight starts the relic-kit loadout must be usable again.
                if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;
                helper.assertTrue(RelicboundMod.RELICS.canUseRelic(a[0].player),
                        "a valid relic-kit loadout must be allowed to use relic abilities"
                                + " once the duel is fighting, phase=" + match[0].phase());
                helper.assertTrue(RelicboundMod.RELICS.canUseRelic(c[0].player),
                        "the opposing relic-kit fighter must also be allowed to use relic abilities");
                match[0].cancel();
                helper.assertFalse(DUELS.vault.isVaulted(a[0].id),
                        "cancelling the 2v2 must restore A");
                helper.assertFalse(DUELS.vault.isVaulted(c[0].id),
                        "cancelling the 2v2 must restore C");
                RelicboundMod.LOGGER.info("[Playtest] queue/party/relic allies PASS");
                state[0] = 2;
                gate.pass();
                return;
            }
            if (state[0] != 0) return;

            a[0] = s.bot("a");
            b[0] = s.bot("b");
            c[0] = s.bot("c");
            d[0] = s.bot("d");
            BlockPos base = s.base(2);
            s.platform(base, base.offset(10, 0, 0));
            s.place(a[0], base);
            s.place(b[0], base.offset(3, 0, 0));
            s.place(c[0], base.offset(7, 0, 0));
            s.place(d[0], base.offset(10, 0, 0));

            // Real Brigadier /party invite + /party accept.
            int invited = command(a[0], "party invite " + b[0].name);
            helper.assertTrue(invited == 1, "/party invite must succeed, got " + invited);
            int accepted = command(b[0], "party accept " + a[0].name);
            helper.assertTrue(accepted == 1, "/party accept must succeed, got " + accepted);
            DuelPartyManager.DuelParty party = DUELS.parties.getParty(a[0].id);
            helper.assertTrue(party != null && party.members.contains(b[0].id),
                    "A and B must share a party");
            helper.assertTrue(DUELS.areAllies(a[0].id, b[0].id),
                    "party teammates must count as allies");
            helper.assertFalse(DUELS.areAllies(a[0].id, c[0].id),
                    "non-party players must not count as allies");

            // /party ff updates damage permission only; party membership stays intact.
            helper.assertFalse(DUELS.parties.isFriendlyFireEnabled(a[0].id),
                    "friendly fire must start disabled for a new party");
            helper.assertFalse(DUELS.allowDamage(b[0].player, a[0].player),
                    "friendly fire OFF must block teammate damage");
            command(a[0], "party ff");
            helper.assertTrue(DUELS.areAllies(a[0].id, b[0].id),
                    "friendly-fire ON must not dissolve the teammate relationship");
            helper.assertTrue(DUELS.parties.isFriendlyFireEnabled(a[0].id),
                    "party toggle must mark friendly fire enabled");
            helper.assertTrue(DUELS.allowDamage(b[0].player, a[0].player),
                    "friendly fire ON must allow teammate damage");
            command(a[0], "party ff");
            helper.assertTrue(DUELS.areAllies(a[0].id, b[0].id),
                    "friendly-fire OFF must keep the teammate relationship");
            helper.assertFalse(DUELS.parties.isFriendlyFireEnabled(a[0].id),
                    "second toggle must disable friendly fire again");
            helper.assertFalse(DUELS.allowDamage(b[0].player, a[0].player),
                    "friendly fire OFF must block teammate damage again");

            // A 2-player party can join a 2v2 queue; a 3-player party cannot.
            String queue = "pt2v2_" + Integer.toHexString(SCENARIO_IDS.incrementAndGet());
            helper.assertTrue(DUELS.queues.createQueue(s.server, queue, 0, 2, "sword"),
                    "the playtest 2v2 queue must be created");
            s.queues.add(queue);
            helper.assertTrue(DUELS.joinQueue(s.server, a[0].player, queue),
                    "a 2-player party must be allowed into a 2v2 queue");
            helper.assertTrue(DUELS.queues.isQueued(a[0].id, queue),
                    "A must be queued");
            DUELS.leaveQueue(s.server, a[0].player, queue);
            helper.assertFalse(DUELS.queues.isQueued(a[0].id, queue),
                    "A must leave the 2v2 queue");

            command(a[0], "party invite " + c[0].name);
            command(c[0], "party accept " + a[0].name);
            helper.assertTrue(DUELS.parties.getParty(a[0].id).members.size() == 3,
                    "the party must now contain three players");
            helper.assertFalse(DUELS.joinQueue(s.server, a[0].player, queue),
                    "a 3-player party must be rejected by a 2v2 queue");
            command(c[0], "party leave");

            helper.assertTrue(DUELS.joinQueue(s.server, a[0].player, "unranked_sword"),
                    "A must be able to join a solo queue");
            helper.assertFalse(DUELS.joinQueue(s.server, a[0].player, "unranked_axe"),
                    "a player already queued must not join a second queue");
            DUELS.leaveQueue(s.server, a[0].player, null);
            helper.assertFalse(DUELS.queues.isQueuedAnywhere(a[0].id),
                    "A must leave every queue");

            // 2v2 relics match: same-team allies and relic context.
            String arenaId = s.arena("relics2v2", base, base.offset(10, 0, 0), false);
            DuelArenaSlot slot = s.slot(arenaId, "relics");
            DuelMatch started = DUELS.startMatch(s.server, "relics", false, true, slot,
                    List.of(a[0].player, b[0].player),
                    List.of(c[0].player, d[0].player), null, false);
            helper.assertTrue(started != null, "the 2v2 relics match must start");
            match[0] = started;
            s.matches.add(started);
            helper.assertTrue(started.isPartyDuel(), "a 2v2 match must be flagged as a party duel");
            helper.assertTrue(started.kit() != null && started.kit().relicKit,
                    "the relics kit must be flagged as a relic kit");
            helper.assertTrue(DUELS.areAllies(a[0].id, b[0].id),
                    "same-team fighters must be allies inside a match");
            helper.assertFalse(DUELS.areAllies(a[0].id, c[0].id),
                    "opposing-team fighters must not be allies");
            helper.assertTrue(DUELS.shouldPreserveRelicLoadout(a[0].id),
                    "relic-kit fighters must preserve their relic loadout");
            helper.assertTrue(DUELS.isInDuelCountdown(a[0].player),
                    "the relics match must begin with a combat-locked countdown");
            helper.assertFalse(RelicboundMod.RELICS.canUseRelic(a[0].player),
                    "relic abilities must stay locked during the duel countdown");
            helper.assertFalse(RelicboundMod.RELICS.canUseRelic(c[0].player),
                    "the opposing fighter must also be locked during the countdown");
            state[0] = 1;
        });
    }

    // ==================================================================
    // 6. Spectating, block rollback, combat-log forfeit
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void spectateBlockRollbackAndCombatLog(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "spectate/rollback/combat log");
        Gate gate = new Gate(helper, "spectate/block rollback/combat log", s::cleanup);
        int[] state = {0};
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];
        Bot[] c = new Bot[1];
        DuelMatch[] match = new DuelMatch[1];

        gate.start(() -> {
            switch (state[0]) {
                case 0 -> {
                    a[0] = s.bot("a");
                    b[0] = s.bot("b");
                    c[0] = s.bot("c");
                    BlockPos base = s.base(2);
                    s.platform(base, base.offset(8, 0, 0));
                    s.place(a[0], base);
                    s.place(b[0], base.offset(8, 0, 0));
                    s.place(c[0], base.offset(4, 0, 3));
                    a[0].player.getInventory().clearContent();
                    a[0].player.getInventory().setItem(0, new ItemStack(Items.DIAMOND, 4));
                    c[0].player.getInventory().clearContent();
                    c[0].player.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 2));

                    String arenaId = s.arena("crystal", base, base.offset(8, 0, 0), true);
                    DuelArenaSlot slot = s.slot(arenaId, "crystal");
                    match[0] = s.match("crystal", false, slot, List.of(a[0]), List.of(b[0]), false);
                    state[0] = 1;
                }
                case 1 -> {
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;

                    // Spectator flow: both player-accessible entrypoints must be
                    // reachable through the real Brigadier tree as a non-op.
                    // /spec exists because vanilla 26.2 already owns /spectate.
                    helper.assertTrue(commandAsPlayer(c[0], "spec " + b[0].name) == 1,
                            "/spec <player> must dispatch to DuelManager.spectate");
                    helper.assertTrue(DUELS.isSpectating(c[0].id),
                            "C must be registered as a spectator");
                    helper.assertTrue(c[0].player.gameMode() == GameType.SPECTATOR,
                            "C must be put into spectator mode");
                    helper.assertTrue(DUELS.vault.isVaulted(c[0].id),
                            "a spectator's inventory must be vaulted");
                    helper.assertTrue(SessionLock.hasExclusiveSession(c[0].player),
                            "spectating must be an exclusive session");
                    helper.assertTrue(SessionLock.isProtectedTemporaryInventory(c[0].player),
                            "spectator mode uses a temporary vaulted inventory");
                    helper.assertTrue(SessionLock.canEnterExclusiveSession(
                                    c[0].player, false, "a duel") != null,
                            "a spectator must not enter another exclusive session");
                    helper.assertFalse(DUELS.allowDamage(c[0].player,
                                    s.level.damageSources().generic(), 4.0f),
                            "spectators must be immune to damage");
                    helper.assertTrue(commandAsPlayer(c[0], "duel leave") == 1,
                            "/duel leave must stop spectating");
                    helper.assertFalse(DUELS.isSpectating(c[0].id),
                            "C must no longer be a spectator");
                    helper.assertFalse(SessionLock.hasExclusiveSession(c[0].player),
                            "leaving spectator mode must release the exclusive session");
                    helper.assertFalse(DUELS.vault.isVaulted(c[0].id),
                            "C's inventory must be restored after spectating");
                    helper.assertTrue(countItem(c[0].player, Items.GOLD_INGOT) == 2,
                            "C must get both gold ingots back");
                    helper.assertTrue(c[0].player.gameMode() == GameType.SURVIVAL,
                            "C must return to survival after spectating");

                    // The /duel spectate alias must reach the same code path,
                    // and bare /spec must toggle spectating off and restore.
                    helper.assertTrue(commandAsPlayer(c[0], "duel spectate " + b[0].name) == 1,
                            "/duel spectate <player> must dispatch to DuelManager.spectate");
                    helper.assertTrue(DUELS.isSpectating(c[0].id),
                            "C must be spectating again via /duel spectate");
                    helper.assertTrue(c[0].player.gameMode() == GameType.SPECTATOR,
                            "C must be in spectator mode again");
                    helper.assertTrue(commandAsPlayer(c[0], "spec") == 1,
                            "bare /spec must stop an active spectate session");
                    helper.assertFalse(DUELS.isSpectating(c[0].id),
                            "bare /spec must clear the spectator session");
                    helper.assertFalse(DUELS.vault.isVaulted(c[0].id),
                            "bare /spec must restore the spectator's inventory");
                    helper.assertTrue(countItem(c[0].player, Items.GOLD_INGOT) == 2,
                            "C must still have both gold ingots after /duel spectate");
                    helper.assertTrue(c[0].player.gameMode() == GameType.SURVIVAL,
                            "C must be back in survival after bare /spec");

                    // Block rollback for a building-enabled kit.
                    BlockPos pos = s.base(2).offset(4, 0, 0);
                    helper.assertTrue(DUELS.canModifyBlock(a[0].player, pos),
                            "a crystal-kit fighter must be allowed to build inside the test arena");
                    s.level.setBlockAndUpdate(pos, Blocks.COBBLESTONE.defaultBlockState());
                    DUELS.onBlockPlaced(a[0].player, pos);
                    DuelArenaPool.resetRoundChanges(s.level, match[0].slot());
                    helper.assertTrue(s.level.getBlockState(pos).isAir(),
                            "a player-placed block must be removed by round rollback");

                    BlockState original = Blocks.DEEPSLATE.defaultBlockState();
                    s.level.setBlockAndUpdate(pos, original);
                    DUELS.onBlockBroken(a[0].player, pos, original);
                    s.level.setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState());
                    DuelArenaPool.resetRoundChanges(s.level, match[0].slot());
                    helper.assertTrue(s.level.getBlockState(pos).equals(original),
                            "a broken arena block must be restored by round rollback");
                    state[0] = 2;
                }
                case 2 -> {
                    if (match[0].phase() != DuelMatch.Phase.FIGHTING) return;

                    // Combat-log disconnect: DuelManager.forfeit path, not a normal death.
                    DUELS.onPlayerDisconnect(s.server, a[0].player);
                    helper.assertTrue(match[0].phase() == DuelMatch.Phase.FINISHED,
                            "a disconnect must forfeit and finish the duel immediately, phase="
                                    + match[0].phase());
                    helper.assertFalse(DUELS.vault.isVaulted(a[0].id),
                            "the combat logger's inventory must be restored");
                    helper.assertFalse(DUELS.vault.isVaulted(b[0].id),
                            "the opponent's inventory must be restored");
                    helper.assertFalse(DUELS.isParticipant(a[0].id),
                            "the combat logger must no longer be a match participant");
                    helper.assertTrue(countItem(a[0].player, Items.DIAMOND) == 4,
                            "the combat logger must get all 4 diamonds back, got "
                                    + countItem(a[0].player, Items.DIAMOND));
                    helper.assertTrue(DUELS.matchOf(b[0].id) == null,
                            "the forfeited match must be unregistered");
                    RelicboundMod.LOGGER.info("[Playtest] spectate/rollback/combat-log PASS");
                    state[0] = 3;
                    gate.pass();
                }
            }
        });
    }

    // ==================================================================
    // 6b. Read-only preview menu bulk-move / clone / drag rejection
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void readOnlyPreviewMenuRejectsBulkCloneAndDragClicks(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "read-only preview");
        Gate gate = new Gate(helper, "read-only preview bulk clicks", s::cleanup);
        Bot[] a = new Bot[1];

        gate.start(() -> {
            a[0] = s.bot("view");
            a[0].player.getInventory().clearContent();
            a[0].player.getInventory().setItem(0, new ItemStack(Items.GOLD_INGOT, 7));
            int goldBefore = countItem(a[0].player, Items.GOLD_INGOT);

            DUELS.guis.openKitPreviewGui(DUELS, a[0].player, "sword");
            helper.assertTrue(a[0].player.containerMenu instanceof DuelGuis.DuelMenu,
                    "kit preview must open the read-only DuelMenu");
            DuelGuis.DuelMenu menu = menu(a[0]);
            ItemStack icon = menu.getSlot(0).getItem().copy();
            helper.assertFalse(icon.isEmpty(), "preview slot 0 must display a kit icon");
            int iconCount = icon.getCount();

            for (ContainerInput blocked : new ContainerInput[]{
                    ContainerInput.PICKUP, ContainerInput.PICKUP_ALL,
                    ContainerInput.CLONE, ContainerInput.QUICK_CRAFT}) {
                click(a[0], 0, 0, blocked);
                helper.assertTrue(menu.getSlot(0).getItem().getCount() == iconCount,
                        blocked + " must not remove or split the read-only preview icon");
                helper.assertTrue(menu.getCarried().isEmpty(),
                        blocked + " must not place a read-only icon on the cursor");
            }

            // Icons cannot be shift-clicked out or dumped into the player inventory.
            ItemStack slotOneBefore = menu.getSlot(1).getItem().copy();
            click(a[0], 1, 0, ContainerInput.QUICK_MOVE);
            helper.assertTrue(slotOneBefore.getCount() == menu.getSlot(1).getItem().getCount(),
                    "QUICK_MOVE on a read-only preview must be cancelled without changing the displayed kit");
            helper.assertTrue(countItem(a[0].player, Items.GOLD_INGOT) == goldBefore,
                    "read-only bulk clicks must not alter the real inventory");

            // Even bottom-inventory bulk clicks are rejected by the read-only screen.
            int bottomSlot = 54;
            click(a[0], bottomSlot, 0, ContainerInput.PICKUP_ALL);
            click(a[0], bottomSlot, 0, ContainerInput.CLONE);
            click(a[0], bottomSlot, 0, ContainerInput.QUICK_CRAFT);
            helper.assertTrue(menu.getCarried().isEmpty(),
                    "read-only menu bulk clicks must never leave a carried stack");
            helper.assertTrue(countItem(a[0].player, Items.GOLD_INGOT) == goldBefore,
                    "real inventory must be unchanged after rejected bulk clicks");
            helper.assertTrue(menu.getSlot(0).getItem().getCount() == iconCount,
                    "preview icons must remain intact after every rejected click");

            a[0].player.closeContainer();
            helper.assertFalse(a[0].player.containerMenu instanceof DuelGuis.DuelMenu,
                    "closing the preview must restore the player menu");
            RelicboundMod.LOGGER.info("[Playtest] read-only preview bulk clicks PASS");
            gate.pass();
        });
    }

    // ==================================================================
    // 7. 4-bot tournament bracket and duel/tournament mutual exclusion
    // ==================================================================

    @GameTest(maxTicks = 8000)
    public void tournamentBracketAndMutualExclusion(GameTestHelper helper) {
        Scenario s = new Scenario(helper, "tournament bracket");
        Gate gate = new Gate(helper, "4-bot tournament bracket", s::cleanup);
        Bot[] a = new Bot[1];
        Bot[] b = new Bot[1];
        Bot[] c = new Bot[1];
        Bot[] d = new Bot[1];

        gate.start(() -> {
            a[0] = s.bot("a");
            b[0] = s.bot("b");
            c[0] = s.bot("c");
            d[0] = s.bot("d");
            BlockPos base = s.base(2);
            s.platform(base, base.offset(8, 0, 0));
            s.place(a[0], base);
            s.place(b[0], base.offset(3, 0, 0));
            s.place(c[0], base.offset(6, 0, 0));
            s.place(d[0], base.offset(8, 0, 0));
            for (Bot bot : List.of(a[0], b[0], c[0], d[0])) {
                bot.player.getInventory().clearContent();
                bot.player.getInventory().setItem(0, new ItemStack(Items.IRON_INGOT, 8));
            }

            s.prepareTournamentConfig();
            int started = command(a[0], "relics start tourney_bracket sword");
            helper.assertTrue(started == 1,
                    "/relics start tourney_bracket sword must succeed, got " + started);
            helper.assertTrue(TOURNAMENTS.isActive(), "the tournament signup must be active");

            for (Bot bot : List.of(a[0], b[0], c[0], d[0])) {
                int joined = command(bot, "tourney join");
                helper.assertTrue(joined == 1,
                        bot.name + " must join the tournament, got " + joined);
                helper.assertTrue(TOURNAMENTS.isParticipant(bot.id),
                        bot.name + " must be a tournament participant");
            }

            // A tournament participant cannot duel, edit a kit or queue.
            helper.assertFalse(DUELS.startKitEdit(s.server, a[0].player, "sword"),
                    "a tournament participant must not enter the kit editor");
            helper.assertFalse(DUELS.joinQueue(s.server, a[0].player, "unranked_sword"),
                    "a tournament participant must not queue for a duel");
            helper.assertFalse(DUELS.canJoinQueueSilently(a[0].player, "sword"),
                    "the silent queue gate must reject a tournament participant");
            helper.assertTrue(command(a[0], "duel " + b[0].name + " sword") == 0,
                    "/duel must be denied for a tournament participant");

            String arenaId = s.arena("tourneyx", base, base.offset(8, 0, 0), false);
            DuelArenaSlot slot = s.slot(arenaId, "sword");
            DuelMatch blocked = DUELS.startMatch(s.server, "sword", false, false, slot,
                    List.of(a[0].player), List.of(b[0].player), null, false);
            helper.assertTrue(blocked == null,
                    "startMatch must refuse two tournament participants");

            helper.assertTrue(TOURNAMENTS.getBracket() == null,
                    "no bracket should exist while the tournament is still in signup");

            // Drive the pure bracket deterministically: A always wins.
            TournamentBracket bracket = new TournamentBracket(
                    List.of(a[0].id, b[0].id, c[0].id, d[0].id));
            helper.assertTrue(bracket.boutCount(0) == 2,
                    "round 1 must contain two bouts");
            helper.assertTrue(bracket.boutCount(1) == 1,
                    "round 2 must contain the final");
            for (int i = 0; i < 3; i++) {
                TournamentBracket.Bout bout = bracket.startNextBout();
                helper.assertTrue(bout != null, "bracket bout " + i + " must be scheduled");
                bracket.recordBoutResult(bout.playerA());
            }
            helper.assertTrue(bracket.isComplete(), "the four-player bracket must complete");
            helper.assertTrue(a[0].id.equals(bracket.getChampion()),
                    "the seeded first player must win the test bracket");

            TOURNAMENTS.cancel(s.server);
            helper.assertFalse(TOURNAMENTS.isActive(),
                    "the tournament must be cancelled during teardown");
            helper.assertFalse(TOURNAMENTS.isParticipant(a[0].id),
                    "cancelling must clear tournament participants");
            RelicboundMod.LOGGER.info("[Playtest] tournament bracket/mutual exclusion PASS");
            gate.pass();
        });
    }

    // ==================================================================
    // Harness
    // ==================================================================

    private static final class Scenario {
        final GameTestHelper helper;
        final MinecraftServer server;
        final ServerLevel level;
        final List<Bot> bots = new ArrayList<>();
        final List<DuelMatch> matches = new ArrayList<>();
        final List<String> arenas = new ArrayList<>();
        final List<String> queues = new ArrayList<>();
        boolean tournamentTouched;
        boolean configSaved;
        boolean oldUseStructureArenas;
        int oldArenaX;
        int oldArenaZ;
        int oldArenaY;
        boolean closed;

        Scenario(GameTestHelper helper, String label) {
            this.helper = helper;
            this.level = helper.getLevel();
            this.server = level.getServer();
        }

        Bot bot(String label) {
            Bot bot = spawnBot(level, label);
            bots.add(bot);
            return bot;
        }

        BlockPos base(int y) {
            return helper.absolutePos(new BlockPos(2, y, 2));
        }

        BlockPos absolute(BlockPos relativeOrAbsolute) {
            return relativeOrAbsolute;
        }

        void platform(BlockPos a, BlockPos b) {
            int minX = Math.min(a.getX(), b.getX()) - 5;
            int maxX = Math.max(a.getX(), b.getX()) + 5;
            int minZ = Math.min(a.getZ(), b.getZ()) - 5;
            int maxZ = Math.max(a.getZ(), b.getZ()) + 5;
            int y = Math.min(a.getY(), b.getY()) - 1;
            for (int x = minX; x <= maxX; x++) {
                for (int z = minZ; z <= maxZ; z++) {
                    level.setBlockAndUpdate(new BlockPos(x, y, z),
                            Blocks.SMOOTH_STONE.defaultBlockState());
                    level.setBlockAndUpdate(new BlockPos(x, y - 1, z),
                            Blocks.STONE.defaultBlockState());
                }
            }
        }

        void place(Bot bot, BlockPos pos) {
            bot.player.teleportTo(level, pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5,
                    Set.of(), 0.0f, 0.0f, false);
            bot.player.setDeltaMovement(Vec3.ZERO);
            bot.player.resetFallDistance();
        }

        String arena(String label, BlockPos a, BlockPos b, boolean allowBuilding) {
            String id = "pt_" + label.toLowerCase(Locale.ROOT) + "_"
                    + Integer.toHexString(SCENARIO_IDS.incrementAndGet())
                    + Integer.toHexString((int) (System.nanoTime() & 0xffff));
            DuelManager manager = DUELS;
            if (manager.arenas.createCustomArena(id, "Playtest " + label) == null) {
                throw new IllegalStateException("could not create custom arena " + id);
            }
            manager.arenas.setArenaPos(id, 1, a, -90.0f);
            manager.arenas.setArenaPos(id, 2, b, 90.0f);
            manager.arenas.setArenaBuilding(id, allowBuilding);
            arenas.add(id);
            return id;
        }

        DuelArenaSlot slot(String arenaId, String kitId) {
            DuelArenaSpec spec = DUELS.arenas.getArena(arenaId);
            // Allocate against the GameTest level directly: the synthetic
            // arena is world-bound, so this skips structure pasting and keeps
            // the fighters in the same level as the test structure.
            DuelArenaSlot slot = DUELS.arenas.allocateSlot(level, spec, "playtest-" + arenaId);
            if (slot == null) {
                throw new IllegalStateException("could not allocate arena " + arenaId);
            }
            return slot;
        }

        DuelMatch match(String kitId, boolean rated, DuelArenaSlot slot,
                        List<Bot> teamA, List<Bot> teamB, boolean bo3) {
            List<ServerPlayer> teamAPlayers = teamA.stream().map(bot -> bot.player).toList();
            List<ServerPlayer> teamBPlayers = teamB.stream().map(bot -> bot.player).toList();
            DuelMatch match = DUELS.startMatch(server, kitId, rated,
                    teamAPlayers.size() > 1 || teamBPlayers.size() > 1,
                    slot, teamAPlayers, teamBPlayers, null, bo3);
            if (match == null) {
                throw new IllegalStateException("could not start " + kitId + " match");
            }
            matches.add(match);
            return match;
        }

        void prepareTournamentConfig() {
            if (configSaved) return;
            configSaved = true;
            oldUseStructureArenas = RelicboundMod.CONFIG.useStructureArenas;
            oldArenaX = RelicboundMod.CONFIG.arenaX;
            oldArenaZ = RelicboundMod.CONFIG.arenaZ;
            oldArenaY = RelicboundMod.CONFIG.arenaY;
            RelicboundMod.CONFIG.useStructureArenas = false;
            RelicboundMod.CONFIG.arenaX = 20000;
            RelicboundMod.CONFIG.arenaZ = 20000;
            RelicboundMod.CONFIG.arenaY = 100;
            tournamentTouched = true;
        }

        void cleanup() {
            if (closed) return;
            closed = true;
            for (Bot bot : bots) {
                try {
                    DUELS.guis.cancelAllFor(bot.id);
                } catch (Throwable ignored) {
                }
            }
            for (DuelMatch match : matches) {
                try {
                    if (match.phase() != DuelMatch.Phase.FINISHED) match.cancel();
                } catch (Throwable ignored) {
                }
            }
            if (tournamentTouched) {
                try {
                    TOURNAMENTS.cancel(server);
                } catch (Throwable ignored) {
                }
            }
            for (Bot bot : bots) {
                try {
                    DUELS.queues.removePlayer(server, bot.id);
                } catch (Throwable ignored) {
                }
            }
            for (String queue : queues) {
                try {
                    DUELS.queues.deleteQueue(server, queue);
                } catch (Throwable ignored) {
                }
            }
            for (Bot bot : bots) {
                try {
                    DUELS.forfeit(server, bot.player);
                } catch (Throwable ignored) {
                }
                try {
                    if (DUELS.vault.isVaulted(bot.id)) {
                        DUELS.vault.restorePlayer(server, bot.player);
                    }
                } catch (Throwable ignored) {
                }
            }
            try {
                DUELS.partyDisband(server, bots.get(0).player);
            } catch (Throwable ignored) {
            }
            for (String arena : arenas) {
                try {
                    DUELS.arenas.deleteCustomArena(arena);
                } catch (Throwable ignored) {
                }
            }
            if (configSaved) {
                RelicboundMod.CONFIG.useStructureArenas = oldUseStructureArenas;
                RelicboundMod.CONFIG.arenaX = oldArenaX;
                RelicboundMod.CONFIG.arenaZ = oldArenaZ;
                RelicboundMod.CONFIG.arenaY = oldArenaY;
            }
            for (Bot bot : bots) {
                bot.remove();
            }
            bots.clear();
            matches.clear();
            arenas.clear();
            queues.clear();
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
                if (server.getPlayerList().getPlayer(id) != null) {
                    server.getPlayerList().remove(player);
                }
            } catch (Throwable ignored) {
            }
            try {
                channel.finishAndReleaseAll();
            } catch (Throwable ignored) {
            }
        }
    }

    private static Bot spawnBot(ServerLevel level, String label) {
        MinecraftServer server = level.getServer();
        String name = "pt" + label + Integer.toHexString(BOT_IDS.incrementAndGet())
                + Integer.toHexString((int) (System.nanoTime() & 0xff));
        if (name.length() > 16) name = name.substring(0, 16);
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(server, level, profile, cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.SURVIVAL);
        return new Bot(player.getUUID(), player.getName().getString(), player,
                connection, channel, server);
    }

    private static int command(Bot bot, String command) {
        MinecraftServer server = bot.server;
        int[] result = {0};
        boolean[] success = {false};
        var source = server.createCommandSourceStack()
                .withEntity(bot.player)
                .withPosition(bot.player.position())
                .withPermission(PermissionSet.ALL_PERMISSIONS)
                .withCallback((ok, value) -> {
                    success[0] = ok;
                    result[0] = value;
                });
        server.getCommands().performPrefixedCommand(source, command);
        return success[0] ? result[0] : 0;
    }

    /**
     * Dispatches through the player's own command source (default permissions),
     * which proves a command is genuinely player-accessible rather than merely
     * registered for gamemasters.
     */
    private static int commandAsPlayer(Bot bot, String command) {
        int[] result = {0};
        boolean[] success = {false};
        var source = bot.player.createCommandSourceStack()
                .withCallback((ok, value) -> {
                    success[0] = ok;
                    result[0] = value;
                });
        bot.server.getCommands().performPrefixedCommand(source, command);
        return success[0] ? result[0] : 0;
    }

    private static void click(Bot bot, int slot, int button, ContainerInput input) {
        AbstractContainerMenu menu = bot.player.containerMenu;
        menu.clicked(slot, button, input, bot.player);
    }

    private static DuelGuis.DuelMenu menu(Bot bot) {
        if (!(bot.player.containerMenu instanceof DuelGuis.DuelMenu menu)) {
            throw new IllegalStateException(bot.name + " is not in a duel menu, got "
                    + bot.player.containerMenu.getClass().getName());
        }
        return menu;
    }

    private static String nameOf(DuelGuis.DuelMenu menu, int slot) {
        return menu.getSlot(slot).getItem().getHoverName().getString();
    }

    private static void ringOut(Scenario scenario, DuelMatch match, Bot victim) {
        int killY = match.slot().worldSumoKillY();
        victim.player.teleportTo(scenario.level,
                victim.player.getX(), killY - 0.5, victim.player.getZ(),
                Set.of(), 0.0f, 0.0f, false);
        victim.player.setDeltaMovement(Vec3.ZERO);
        victim.player.resetFallDistance();
        match.tick();
    }

    private static int countItem(ServerPlayer player, Item item) {
        int count = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && stack.getItem() == item) count += stack.getCount();
        }
        return count;
    }

    private static boolean hasItem(ServerPlayer player, Item item) {
        return countItem(player, item) > 0;
    }

    private static int findNonEmpty(ServerPlayer player, int from, int to) {
        for (int i = Math.max(0, from); i <= Math.min(to,
                player.getInventory().getContainerSize() - 1); i++) {
            if (!player.getInventory().getItem(i).isEmpty()) return i;
        }
        return -1;
    }

    private static int findEmpty(ServerPlayer player, int from, int to) {
        for (int i = Math.max(0, from); i <= Math.min(to,
                player.getInventory().getContainerSize() - 1); i++) {
            if (player.getInventory().getItem(i).isEmpty()) return i;
        }
        return -1;
    }

    /**
     * Serialises the whole playtest class. The vanilla runner starts every
     * test in a batch at once, while the duel/tournament managers are global
     * server singletons. Only the admitted test performs manager mutations.
     */
    private static final class Gate {
        private final GameTestHelper helper;
        private final String name;
        private final int ticket = TEST_TICKETS.getAndIncrement();
        private Runnable cleanup = () -> { };
        private Runnable step = () -> { };
        private boolean admitted;
        private boolean finished;

        Gate(GameTestHelper helper, String name, Runnable cleanup) {
            this.helper = helper;
            this.name = name;
            this.cleanup = cleanup;
        }

        void start(Runnable step) {
            this.step = step;
            helper.onEachTick(this::tick);
        }

        private void tick() {
            if (finished) return;
            if (!admitted) {
                if (!ACTIVE_TEST.compareAndSet(-1, ticket)) return;
                admitted = true;
                RelicboundMod.LOGGER.info("[Playtest] START {}", name);
            }
            try {
                step.run();
            } catch (Throwable t) {
                fail(t);
            }
        }

        void pass() {
            if (finished) return;
            finished = true;
            Throwable cleanupError = runCleanup();
            if (ACTIVE_TEST.compareAndSet(ticket, -1)) {
                // released
            }
            if (cleanupError != null) {
                RelicboundMod.LOGGER.error("[Playtest] FAIL {} during cleanup", name, cleanupError);
                helper.fail("cleanup failed: " + cleanupError);
                return;
            }
            RelicboundMod.LOGGER.info("[Playtest] PASS {}", name);
            helper.succeed();
        }

        private void fail(Throwable t) {
            if (finished) return;
            finished = true;
            runCleanup();
            ACTIVE_TEST.compareAndSet(ticket, -1);
            RelicboundMod.LOGGER.error("[Playtest] FAIL {}", name, t);
            helper.fail(t.getClass().getSimpleName() + ": " + t.getMessage());
        }

        private Throwable runCleanup() {
            try {
                cleanup.run();
                return null;
            } catch (Throwable t) {
                return t;
            }
        }
    }
}
