package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.behavior.PoiCompetitorScan;
import net.minecraft.world.entity.ai.behavior.declarative.BehaviorBuilder;
import net.minecraft.world.entity.ai.behavior.declarative.MemoryAccessor;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.Villager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Optional;

/**
 * Zero-stream replacement for the {@code PoiCompetitorScan} behavior lambda.
 *
 * <p>Verified MC 26.2 bytecode of {@code lambda$create$3}: streams
 * {@code NEAREST_LIVING_ENTITIES} filtering (Villager and not self), maps to
 * Villager, filters alive, filters {@code competesForSameJobsite(globalPos,
 * poiType, villager)}, then reduces with {@code PoiCompetitorScan.selectWinner}
 * starting from the current villager. The indexed loop preserves the reduce
 * order and winner side effects: the loser has its {@code JOB_SITE} memory
 * erased.</p>
 */
@Mixin(PoiCompetitorScan.class)
public class PoiCompetitorScanPerfMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Inject(
            method = "lambda$create$3(Lnet/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder$Instance;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/world/entity/npc/villager/Villager;"
                    + "Lnet/minecraft/core/GlobalPos;"
                    + "Lnet/minecraft/core/Holder;)V",
            at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastCompetitorScan(
            BehaviorBuilder.Instance instance,
            MemoryAccessor nearestLivingEntities,
            Villager villager,
            GlobalPos jobSite,
            Holder poiType,
            CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;

        Villager winner = villager;
        Object rawList = instance.get(nearestLivingEntities);
        if (rawList instanceof List<?> livingEntities) {
            for (int i = 0, size = livingEntities.size(); i < size; i++) {
                Object raw = livingEntities.get(i);
                if (!(raw instanceof Villager candidate)) continue;
                if ((Object) candidate == (Object) villager) continue;
                if (!candidate.isAlive()) continue;
                if (!relicbound$competesForSameJobsite(jobSite, (Holder<PoiType>) poiType, candidate)) {
                    continue;
                }
                winner = relicbound$selectWinner(winner, candidate);
            }
        }
        ci.cancel();
    }

    private static Villager relicbound$selectWinner(Villager first, Villager second) {
        Villager winner;
        Villager loser;
        if (first.getVillagerXp() > second.getVillagerXp()) {
            winner = first;
            loser = second;
        } else {
            winner = second;
            loser = first;
        }
        loser.getBrain().eraseMemory(MemoryModuleType.JOB_SITE);
        return winner;
    }

    private static boolean relicbound$competesForSameJobsite(GlobalPos jobSite,
                                                             Holder<PoiType> poiType,
                                                             Villager villager) {
        Optional<GlobalPos> villagerJobSite =
                villager.getBrain().getMemory(MemoryModuleType.JOB_SITE);
        if (villagerJobSite.isPresent() && jobSite.equals(villagerJobSite.get())) {
            return villager.getVillagerData().profession().value().heldJobSite().test(poiType);
        }
        return false;
    }
}
