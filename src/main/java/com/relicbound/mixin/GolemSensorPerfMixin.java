package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.GolemSensor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.Optional;

/**
 * Replaces the {@code list.stream().anyMatch(e -> e.is(EntityTypes.IRON_GOLEM))}
 * check in {@code GolemSensor.checkForNearbyGolem} with a zero-allocation
 * indexed loop, preserving the exact short-circuit and {@code golemDetected}
 * side effect. Verified in MC 26.2 bytecode that the lambda is simply
 * {@code LivingEntity#is(EntityTypes.IRON_GOLEM)}.</p>
 */
@Mixin(GolemSensor.class)
public class GolemSensorPerfMixin {
    @Inject(method = "checkForNearbyGolem", at = @At("HEAD"), cancellable = true)
    private static void relicbound$fastCheckForNearbyGolem(LivingEntity entity, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainSensors) return;

        Optional<List<LivingEntity>> nearby =
                entity.getBrain().getMemory(MemoryModuleType.NEAREST_LIVING_ENTITIES);
        if (nearby.isEmpty()) {
            ci.cancel();
            return;
        }

        List<LivingEntity> livingEntities = nearby.get();
        for (int i = 0, size = livingEntities.size(); i < size; i++) {
            LivingEntity candidate = livingEntities.get(i);
            if (candidate.is(EntityTypes.IRON_GOLEM)) {
                GolemSensor.golemDetected(entity);
                break;
            }
        }
        ci.cancel();
    }
}
