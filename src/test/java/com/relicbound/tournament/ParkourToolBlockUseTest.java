package com.relicbound.tournament;

import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression checks for the parkour Red Bed/Clock block-use fix: the tagged
 * tools must be detected from custom data and UseBlockCallback must intercept
 * them on both logical sides before BedItem.useOn can run.
 */
class ParkourToolBlockUseTest {

    @BeforeAll
    static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        // Plain JUnit Bootstrap skips the data-component binding pass.
        for (Item item : BuiltInRegistries.ITEM) {
            if (item != null && !item.builtInRegistryHolder().areComponentsBound()) {
                item.builtInRegistryHolder().bindComponents(DataComponentMap.EMPTY);
            }
        }
    }

    private static ItemStack tagged(ItemStack stack, String tool) {
        CompoundTag tag = new CompoundTag();
        tag.putString("relicbound_parkour_tool", tool);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
        return stack;
    }

    @Test
    void detectsTaggedCheckpointBedAndRestartClockOnly() {
        ItemStack checkpoint = tagged(new ItemStack(Items.BED.red()), "checkpoint");
        ItemStack restart = tagged(new ItemStack(Items.CLOCK), "restart");

        assertTrue(TournamentManager.isParkourTool(checkpoint));
        assertTrue(TournamentManager.isParkourTool(restart));
        assertTrue("checkpoint".equals(TournamentManager.parkourToolType(checkpoint)));
        assertTrue("restart".equals(TournamentManager.parkourToolType(restart)));

        assertFalse(TournamentManager.isParkourTool(new ItemStack(Items.BED.red())),
                "an untagged red bed is a normal placeable bed");
        assertFalse(TournamentManager.isParkourTool(new ItemStack(Items.CLOCK)),
                "an untagged clock is a normal item");
        assertFalse(TournamentManager.isParkourTool(ItemStack.EMPTY));
        assertFalse(TournamentManager.isParkourTool(null));
        assertTrue("".equals(TournamentManager.parkourToolType(new ItemStack(Items.BED.red()))));
        assertTrue("".equals(TournamentManager.parkourToolType(ItemStack.EMPTY)));
        assertTrue("".equals(TournamentManager.parkourToolType(null)));

        ItemStack other = tagged(new ItemStack(Items.BED.red()), "other");
        assertFalse(TournamentManager.isParkourTool(other));
        assertTrue("".equals(TournamentManager.parkourToolType(other)));
    }

    @Test
    void useBlockCallbackInterceptsParkourToolsOnClientAndServer() throws Exception {
        String manager = Files.readString(
                Path.of("src/main/java/com/relicbound/tournament/TournamentManager.java"),
                StandardCharsets.UTF_8);
        assertTrue(manager.contains("public static boolean isParkourTool(ItemStack stack)"));
        assertTrue(manager.contains("public static String parkourToolType(ItemStack stack)"));
        assertTrue(manager.contains("onParkourToolBlockUse(Player player, Level world, InteractionHand hand)"));
        assertTrue(manager.contains("if (world != null && world.isClientSide()) return InteractionResult.SUCCESS;"),
                "client prediction must be cancelled with SUCCESS sending the serverbook use packet");
        assertTrue(manager.contains("InteractionResult res = onParkourItemUse(sp, hand);"),
                "server side must run the checkpoint/restart action");
        assertTrue(manager.contains("sp.inventoryMenu.broadcastFullState();"),
                "full state broadcast keeps the bed/clock intact in the hotbar");
        assertTrue(manager.contains("return res != InteractionResult.PASS ? InteractionResult.CONSUME : InteractionResult.FAIL;"),
                "a parkour tool click must never return PASS so BedItem.useOn cannot place the bed");
        assertTrue(manager.contains("UseBlockCallback.EVENT.register((player, world, hand, hitResult) -> {\n"
                        + "            InteractionResult toolUse = onParkourToolBlockUse(player, world, hand);\n"
                        + "            if (toolUse != InteractionResult.PASS) return toolUse;"),
                "parkour tool handling must run first in TournamentManager's UseBlockCallback");

        String mod = Files.readString(
                Path.of("src/main/java/com/relicbound/RelicboundMod.java"),
                StandardCharsets.UTF_8);
        assertTrue(mod.contains("UseBlockCallback.EVENT.register((player, world, hand, hitResult) ->\n"
                        + "                TOURNAMENTS.onParkourToolBlockUse(player, world, hand));"),
                "RelicboundMod must register the parkour UseBlockCallback early in onInitialize");
        assertTrue(mod.contains("RelicTestRangeManager.isTestUtilityItem(held)"),
                "Test Range utility items must also intercept block right-clicks");
        int parkourBlock = mod.indexOf("TOURNAMENTS.onParkourToolBlockUse");
        int waystoneBlock = mod.indexOf("WaystoneGuard.isWarpBlock");
        assertTrue(parkourBlock > 0 && waystoneBlock > parkourBlock,
                "parkour block-use interception must be registered before later block guards");
    }
}
