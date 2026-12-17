package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Avoids the per-tick {@code Vec3} allocation in {@code Entity.computeSpeed()}
 * for stationary entities.
 *
 * <p>Verified MC 26.2 bytecode: {@code computeSpeed} initializes
 * {@code lastKnownPosition} if null, then stores
 * {@code lastKnownSpeed = position().subtract(lastKnownPosition)} and updates
 * {@code lastKnownPosition = position()}. When the last position already has
 * the exact current coordinates, the subtraction is always zero, so this
 * injector sets {@code lastKnownSpeed = Vec3.ZERO} and refreshes the cached
 * position reference without allocating a new Vec3.</p>
 */
@Mixin(Entity.class)
public class EntityIdlePerfMixin {
    @Shadow
    private Vec3 lastKnownPosition;

    @Shadow
    private Vec3 lastKnownSpeed;

    @Inject(method = "computeSpeed", at = @At("HEAD"), cancellable = true)
    private void relicbound$skipZeroSpeedAllocation(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeIdleEntityTick) return;
        Vec3 previous = this.lastKnownPosition;
        if (previous == null) return;
        Entity self = (Entity) (Object) this;
        Vec3 current = self.position();
        if (previous.x == current.x && previous.y == current.y && previous.z == current.z) {
            this.lastKnownSpeed = Vec3.ZERO;
            this.lastKnownPosition = current;
            ci.cancel();
        }
    }
}
