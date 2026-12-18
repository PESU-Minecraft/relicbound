package com.relicbound.gametest;

import com.mojang.authlib.GameProfile;
import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundState;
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
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;

import java.util.UUID;

/**
 * Regression GameTest for the Mythic inactivity refresh through an open chest.
 *
 * <p>The player guide promises that holding a Mythic or opening its chest
 * refreshes its activity timestamp. Opening a chest must therefore scan the
 * external container slots read-only, refresh the recorded owner's last-seen
 * timestamp, and leave the valid Mythic in the chest untouched.</p>
 */
public class MythicChestRefreshGameTest {

    @GameTest(maxTicks = 200)
    public void openingChestRefreshesOwnedMythicLastSeen(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        Bot bot = spawnBot(level, "chest");
        ServerPlayer player = bot.player;
        String mythicId = RelicType.PHANTOM_BLADE.id;
        RelicboundState.MythicRecord previousRecord =
                RelicboundMod.STATE.mythicOwners.get(mythicId);
        String uid = UUID.randomUUID().toString();
        long stale = System.currentTimeMillis() - 3L * 24L * 3600_000L;
        RelicboundState.MythicRecord staleRecord =
                new RelicboundState.MythicRecord(player.getUUID(), player.getName().getString(),
                        uid, stale);
        staleRecord.claimedEpochMs = stale;
        staleRecord.lastSeenEpochMs = stale;
        RelicboundMod.STATE.mythicOwners.put(mythicId, staleRecord);

        try {
            player.getInventory().clearContent();
            if (player.containerMenu != null) {
                player.containerMenu.setCarried(ItemStack.EMPTY);
            }

            BlockPos chestPos = helper.absolutePos(new BlockPos(3, 2, 3));
            level.setBlockAndUpdate(chestPos, Blocks.CHEST.defaultBlockState());
            helper.assertTrue(level.getBlockEntity(chestPos) instanceof ChestBlockEntity,
                    "the test chest must create a chest block entity");
            ChestBlockEntity chest = (ChestBlockEntity) level.getBlockEntity(chestPos);
            chest.setItem(0, RelicboundMod.RELICS.createMythicStack(RelicType.PHANTOM_BLADE, uid));

            player.openMenu(new SimpleMenuProvider(
                    (id, inv, p) -> ChestMenu.threeRows(id, inv, chest),
                    Component.literal("Mythic Chest Test")));
            helper.assertTrue(player.containerMenu instanceof ChestMenu,
                    "opening the chest must install a chest container menu");

            long before = System.currentTimeMillis();
            RelicboundMod.RELICS.tickPlayers(server);
            RelicboundState.MythicRecord refreshed =
                    RelicboundMod.STATE.mythicOwners.get(mythicId);

            helper.assertTrue(refreshed != null,
                    "opening the owner's chest must not reclaim the Mythic");
            helper.assertTrue(player.getUUID().toString().equals(refreshed.uuid),
                    "chest refresh must preserve the recorded owner");
            helper.assertTrue(uid.equals(refreshed.instanceUid),
                    "chest refresh must preserve the Mythic instance UID");
            helper.assertTrue(refreshed.lastSeenEpochMs > stale
                            && refreshed.lastSeenEpochMs >= before,
                    "opening the owner's chest must refresh lastSeenEpochMs, got "
                            + refreshed.lastSeenEpochMs + " from " + stale);

            ItemStack inChest = chest.getItem(0);
            helper.assertTrue(RelicboundMod.RELICS.isMythicStack(inChest),
                    "the valid Mythic must remain in the chest after the scan");
            helper.assertTrue(uid.equals(RelicboundMod.RELICS.getMythicUid(inChest)),
                    "the chest must still hold the exact same Mythic instance");
            helper.assertTrue(countItem(player, RelicType.PHANTOM_BLADE) == 0,
                    "scanning the chest must not duplicate or confiscate the Mythic into inventory");

            if (player.containerMenu != null) {
                player.closeContainer();
            }
        } finally {
            if (previousRecord == null) {
                RelicboundMod.STATE.mythicOwners.remove(mythicId);
            } else {
                RelicboundMod.STATE.mythicOwners.put(mythicId, previousRecord);
            }
            removeBot(server, bot);
        }
        helper.succeed();
    }

    private static int countItem(ServerPlayer player, RelicType type) {
        int count = 0;
        for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!stack.isEmpty() && RelicboundMod.RELICS.getRelicType(stack) == type) {
                count += stack.getCount();
            }
        }
        return count;
    }

    private record Bot(ServerPlayer player, EmbeddedChannel channel) {
    }

    private static Bot spawnBot(ServerLevel level, String label) {
        MinecraftServer server = level.getServer();
        String name = "gt" + label + Integer.toHexString((int) (System.nanoTime() & 0xffff));
        if (name.length() > 16) name = name.substring(0, 16);
        GameProfile profile = new GameProfile(UUID.randomUUID(), name);
        CommonListenerCookie cookie = CommonListenerCookie.createInitial(profile, false);
        ServerPlayer player = new ServerPlayer(server, level, profile, cookie.clientInformation());
        Connection connection = new Connection(PacketFlow.SERVERBOUND);
        EmbeddedChannel channel = new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        player.setGameMode(GameType.SURVIVAL);
        return new Bot(player, channel);
    }

    private static void removeBot(MinecraftServer server, Bot bot) {
        ServerPlayer player = bot.player();
        try {
            player.getInventory().clearContent();
            if (player.containerMenu != null) player.containerMenu.setCarried(ItemStack.EMPTY);
        } catch (Throwable ignored) {
        }
        try {
            if (server.getPlayerList().getPlayer(player.getUUID()) != null) {
                server.getPlayerList().remove(player);
            }
        } catch (Throwable ignored) {
        }
        try {
            bot.channel().finishAndReleaseAll();
        } catch (Throwable ignored) {
        }
        try {
            NameAndId entry = new NameAndId(player.getUUID(), player.getName().getString());
            if (server.getPlayerList().isOp(entry)) server.getPlayerList().deop(entry);
        } catch (Throwable ignored) {
        }
    }
}
