package com.relicbound.gametest;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicType;
import com.relicbound.util.RelicTuning;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.ItemStack;

/**
 * Light Fabric GameTests: the relic data model and a real world spawn.
 *
 * <p>Run with {@code ./gradlew runGameTest}. These are not part of
 * {@code ./gradlew build}; JUnit covers the pure logic in normal CI.</p>
 */
public class RelicGameTest {
    @GameTest(maxTicks = 40)
    public void relicStacksCarryUniqueInstanceUids(GameTestHelper helper) {
        ItemStack first = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
        ItemStack second = RelicboundMod.RELICS.createRelicStack(RelicType.PHANTOM_BLADE);
        String firstUid = RelicboundMod.RELICS.getRelicUid(first);
        String secondUid = RelicboundMod.RELICS.getRelicUid(second);

        helper.assertTrue(firstUid != null && !firstUid.isEmpty(), "first relic UID must be present");
        helper.assertTrue(secondUid != null && !secondUid.isEmpty(), "second relic UID must be present");
        helper.assertTrue(!firstUid.equals(secondUid), "relic instance UIDs must be unique");
        helper.assertTrue(RelicTuning.w("phantom_blade").d("blink.target_range") == 10.0,
                "shipped tuning default must load");
        helper.succeed();
    }

    @GameTest(maxTicks = 40)
    public void relicItemDisplaySpawnsInWorld(GameTestHelper helper) {
        ItemStack relic = RelicboundMod.RELICS.createRelicStack(RelicType.DAWNBREAKER);
        Display.ItemDisplay display = new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY, helper.getLevel());
        display.setItemStack(relic);
        BlockPos pos = helper.absolutePos(new BlockPos(1, 1, 1));
        display.setPos(pos.getX() + 0.5, pos.getY() + 1.0, pos.getZ() + 0.5);
        display.setNoGravity(true);
        display.setInvulnerable(true);
        helper.getLevel().addFreshEntity(display);

        helper.assertEntityPresent(EntityTypes.ITEM_DISPLAY, new BlockPos(1, 1, 1), 2.0);
        helper.succeed();
    }
}
