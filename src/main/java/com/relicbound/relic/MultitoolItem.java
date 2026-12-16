package com.relicbound.relic;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Forgeheart: a deliberate compromise between a pickaxe and an axe.
 *
 * <p>Dedicated netherite tools mine at speed 9. Forgeheart mines at speed 8.1
 * (10% slower than netherite), cannot mine shovel-only blocks at tool speed,
 * and only deals pickaxe-level melee damage. In exchange it can fell trees and
 * auto-smelt ore drops.</p>
 */
public class MultitoolItem extends Item {
    private static final float MINING_SPEED = 8.1f;

    public MultitoolItem(Properties properties) {
        super(properties);
    }

    @Override
    public float getDestroySpeed(ItemStack stack, BlockState state) {
        if (state.is(BlockTags.MINEABLE_WITH_PICKAXE) || state.is(BlockTags.MINEABLE_WITH_AXE)) {
            return MINING_SPEED;
        }
        return super.getDestroySpeed(stack, state);
    }

    @Override
    public boolean isCorrectToolForDrops(ItemStack stack, BlockState state) {
        return state.is(BlockTags.MINEABLE_WITH_PICKAXE)
                || state.is(BlockTags.MINEABLE_WITH_AXE)
                || super.isCorrectToolForDrops(stack, state);
    }

    @Override
    public boolean mineBlock(ItemStack stack, Level level, BlockState state, BlockPos pos, LivingEntity entity) {
        if (!level.isClientSide() && state.getDestroySpeed(level, pos) != 0.0f
                && entity instanceof ServerPlayer player && !player.isCreative()) {
            stack.hurtAndBreak(1, (ServerLevel) level, player,
                    item -> player.onEquippedItemBroken(item, EquipmentSlot.MAINHAND));
        }
        return true;
    }
}
