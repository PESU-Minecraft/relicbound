package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.NearestItemSensor;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

/**
 * Zero-stream replacement for {@code NearestItemSensor.doTick}.
 *
 * <p>Verified MC 26.2 bytecode: {@code doTick(ServerLevel, Mob)} queries
 * {@code getEntitiesOfClass(ItemEntity.class, mob.getBoundingBox().inflate(
 * 32, 16, 32), alwaysTrue)}, stable-sorts by {@code item.distanceToSqr(mob)},
 * then streams filters in order: {@code mob.wantsToPickUp(level,
 * item.getItem())}, {@code item.closerThan(mob, 32.0)},
 * {@code mob.hasLineOfSight(item)}, taking the first match into
 * {@code Optional} stored in {@code NEAREST_VISIBLE_WANTED_ITEM}. The rewrite
 * uses an in-place stable insertion sort and indexed loops with the same
 * predicate order and Optional result.</p>
 */
@Mixin(NearestItemSensor.class)
public class NearestItemSensorPerfMixin {
    private static final Predicate<ItemEntity> RELICBOUND_ALL_ITEMS = entity -> true;

    @Inject(method = "doTick(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/entity/Mob;)V",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$fastDoTick(ServerLevel level, Mob mob, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;

        List<ItemEntity> items = level.getEntitiesOfClass(
                ItemEntity.class,
                mob.getBoundingBox().inflate(32.0, 16.0, 32.0),
                RELICBOUND_ALL_ITEMS);

        // Stable insertion sort matching List.sort(Comparator.comparingDouble(
        // item -> item.distanceToSqr(mob))).
        for (int i = 1, size = items.size(); i < size; i++) {
            ItemEntity current = items.get(i);
            double currentDistance = current.distanceToSqr(mob);
            int j = i - 1;
            while (j >= 0
                    && Double.compare(items.get(j).distanceToSqr(mob), currentDistance) > 0) {
                items.set(j + 1, items.get(j));
                j--;
            }
            items.set(j + 1, current);
        }

        ItemEntity nearest = null;
        for (int i = 0, size = items.size(); i < size; i++) {
            ItemEntity item = items.get(i);
            if (!mob.wantsToPickUp(level, item.getItem())) continue;
            if (!item.closerThan(mob, 32.0)) continue;
            if (!mob.hasLineOfSight(item)) continue;
            nearest = item;
            break;
        }

        Brain<?> brain = mob.getBrain();
        brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_WANTED_ITEM, Optional.ofNullable(nearest));
        ci.cancel();
    }
}
