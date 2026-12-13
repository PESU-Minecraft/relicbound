package com.relicbound.util;

import com.relicbound.relic.RelicboundItems;
import net.fabricmc.fabric.api.loot.v3.LootTableEvents;
import net.fabricmc.fabric.api.loot.v3.LootTableSource;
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
 * {@link RelicLootConfig} are untouched.
 */
public final class RelicLootInjector {
    private RelicLootInjector() {
    }

    public static void register() {
        LootTableEvents.MODIFY.register((key, builder, source, registries) -> {
            if (source == LootTableSource.REPLACED) return;
            if (RelicboundItems.RELIC_SHARD == null) return;
            String tableId = key.identifier().toString();
            for (RelicLootConfig.Entry entry : RelicLootConfig.current()) {
                if (!entry.lootTable().equals(tableId)) continue;
                inject(builder, entry);
            }
        });
    }

    private static void inject(LootTable.Builder builder, RelicLootConfig.Entry entry) {
        // One roll; a weighted empty entry gives the exact per-chest chance.
        int weight = Math.max(1, Math.min(100, (int) Math.round(entry.chance() * 100.0)));
        var shard = LootItem.lootTableItem(RelicboundItems.RELIC_SHARD)
                .setWeight(weight)
                .apply(SetItemCountFunction.setCount(
                        UniformGenerator.between(entry.min(), entry.max())));
        var pool = LootPool.lootPool()
                .setRolls(ConstantValue.exactly(1))
                .add(shard);
        if (weight < 100) {
            pool.add(EmptyLootItem.emptyItem().setWeight(100 - weight));
        }
        builder.withPool(pool);
    }
}
