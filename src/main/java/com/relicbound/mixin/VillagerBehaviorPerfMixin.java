package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.behavior.BehaviorUtils;
import net.minecraft.world.entity.ai.behavior.YieldJobSite;
import net.minecraft.world.entity.ai.behavior.declarative.BehaviorBuilder;
import net.minecraft.world.entity.ai.behavior.declarative.MemoryAccessor;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.List;
import java.util.Optional;

/**
 * Zero-stream replacement for the {@code YieldJobSite} behavior trigger
 * lambda.
 *
 * <p>Verified MC 26.2 bytecode of {@code lambda$create$2}: rejects babies and
 * non-{@code NONE} professions, reads the potential job site position, returns
 * true when the POI type is absent, otherwise streams
 * {@code NEAREST_LIVING_ENTITIES} filtering (Villager and not self), maps to
 * Villager, filters alive, filters {@code nearbyWantsJobsite}, findFirst, and
 * erases walk/look/potential-job-site memories before setting walk/look
 * targets and {@code POTENTIAL_JOB_SITE} when no job site exists. Indexed
 * loops preserve every predicate and side effect in the same encounter
 * order.</p>
 */
@Mixin(YieldJobSite.class)
public class VillagerBehaviorPerfMixin {
    @SuppressWarnings({"rawtypes", "unchecked"})
    @Inject(
            method = "lambda$create$2(Lnet/minecraft/world/entity/ai/behavior/declarative/BehaviorBuilder$Instance;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "Lnet/minecraft/world/entity/ai/behavior/declarative/MemoryAccessor;"
                    + "FLnet/minecraft/server/level/ServerLevel;"
                    + "Lnet/minecraft/world/entity/npc/villager/Villager;J)Z",
            at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastYieldJobSite(
            BehaviorBuilder.Instance instance,
            MemoryAccessor potentialJobSite,
            MemoryAccessor nearestLivingEntities,
            MemoryAccessor walkTarget,
            MemoryAccessor lookTarget,
            float speed,
            ServerLevel level,
            Villager villager,
            long gameTime,
            CallbackInfoReturnable<Boolean> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainBehaviors) return;
        if (villager.isBaby()) {
            cir.setReturnValue(false);
            return;
        }
        if (!villager.getVillagerData().profession().is(VillagerProfession.NONE)) {
            cir.setReturnValue(false);
            return;
        }

        GlobalPos jobSite = (GlobalPos) instance.get(potentialJobSite);
        if (jobSite == null) {
            cir.setReturnValue(false);
            return;
        }
        BlockPos blockPos = jobSite.pos();
        Optional<Holder<PoiType>> poiType = level.getPoiManager().getType(blockPos);
        if (poiType.isEmpty()) {
            cir.setReturnValue(true);
            return;
        }

        Object rawList = instance.get(nearestLivingEntities);
        if (rawList instanceof List<?> livingEntities) {
            for (int i = 0, size = livingEntities.size(); i < size; i++) {
                Object raw = livingEntities.get(i);
                if (!(raw instanceof Villager candidate)) continue;
                if ((Object) candidate == (Object) villager) continue;
                if (!candidate.isAlive()) continue;
                if (!relicbound$nearbyWantsJobsite(poiType.get(), candidate, blockPos)) continue;

                walkTarget.erase();
                lookTarget.erase();
                potentialJobSite.erase();
                if (villager.getBrain().getMemory(MemoryModuleType.JOB_SITE).isEmpty()) {
                    BehaviorUtils.setWalkAndLookTargetMemories(villager, blockPos, speed, 1);
                    villager.getBrain().setMemory(MemoryModuleType.POTENTIAL_JOB_SITE,
                            GlobalPos.of(level.dimension(), blockPos));
                    level.debugSynchronizers().updatePoi(blockPos);
                }
                break;
            }
        }
        cir.setReturnValue(true);
    }

    private static boolean relicbound$nearbyWantsJobsite(Holder<PoiType> poiType,
                                                         Villager villager,
                                                         BlockPos pos) {
        if (villager.getBrain().getMemory(MemoryModuleType.POTENTIAL_JOB_SITE).isPresent()) {
            return false;
        }
        Optional<GlobalPos> jobSite = villager.getBrain().getMemory(MemoryModuleType.JOB_SITE);
        Holder<VillagerProfession> profession = villager.getVillagerData().profession();
        if (profession.value().heldJobSite().test(poiType)) {
            if (jobSite.isEmpty()) {
                return relicbound$canReachPos(villager, pos, poiType.value());
            }
            return jobSite.get().pos().equals(pos);
        }
        return false;
    }

    private static boolean relicbound$canReachPos(PathfinderMob mob, BlockPos pos, PoiType poiType) {
        Path path = mob.getNavigation().createPath(pos, poiType.validRange());
        return path != null && path.canReach();
    }
}
