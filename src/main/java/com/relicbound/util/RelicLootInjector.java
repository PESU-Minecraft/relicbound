package com.relicbound.util;

import com.relicbound.relic.RelicboundItems;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.minecraft.world.level.storage.loot.LootPool;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.entries.EmptyLootItem;
import net.minecraft.world.level.storage.loot.entries.LootItem;
import net.minecraft.world.level.storage.loot.functions.SetItemCountFunction;
import net.minecraft.world.level.storage.loot.providers.number.ConstantValue;
import net.minecraft.world.level.storage.loot.providers.number.UniformGenerator;

/**
 * Server-side LootTableEvents.MODIFY hook that adds Relic Shards to the
 * configured modded structure chests. Tables not listed in
 * {@link RelicLootConfig} are untouched. Replaced loot tables are injected too
 * so pack overrides of configured chests still contain the shard roll.
 */
public final class RelicLootInjector {
    /** Weighted pool denominator: 10000 supports sub-percent chances precisely. */
    static final int CHANCE_DENOMINATOR = 10_000;

    private RelicLootInjector() {
    }

    public static void register() {
        LootTableEvents.MODIFY.register((key, builder, source, registries) -> {
            if (RelicboundItems.RELIC_SHARD == null) return;
            String tableId = key.identifier().toString();
            for (RelicLootConfig.Entry entry : RelicLootConfig.current()) {
                if (!entry.lootTable().equals(tableId)) continue;
                inject(builder, entry);
            }
        });
    }

    static int chanceWeight(double chance) {
        if (!Double.isFinite(chance) || chance <= 0.0) return 0;
        long weight = Math.round(Math.min(1.0, chance) * CHANCE_DENOMINATOR);
        return (int) Math.max(1L, Math.min(CHANCE_DENOMINATOR, weight));
    }

    private static void inject(LootTable.Builder builder, RelicLootConfig.Entry entry) {
        // One roll; a weighted empty entry gives the exact per-chest chance.
        int weight = chanceWeight(entry.chance());
        if (weight <= 0) return;
        var shard = LootItem.lootTableItem(RelicboundItems.RELIC_SHARD)
                .setWeight(weight)
                .apply(SetItemCountFunction.setCount(
                        UniformGenerator.between(entry.min(), entry.max())));
        var pool = LootPool.lootPool()
                .setRolls(ConstantValue.exactly(1))
                .add(shard);
        if (weight < CHANCE_DENOMINATOR) {
            pool.add(EmptyLootItem.emptyItem().setWeight(CHANCE_DENOMINATOR - weight));
        }
        builder.withPool(pool);
    }
}
