package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Idle entity block-effect fast paths.
 *
 * <p>Verified against MC 26.2 bytecode:</p>
 * <ul>
 *   <li>{@code applyEffectsFromBlocks()V} clears
 *       {@code finalMovementsThisTick}, moves {@code movementThisTick} into
 *       it, clears {@code movementThisTick}, and when empty adds
 *       {@code new Entity$Movement(oldPosition(), position())}. Stationary
 *       entities on the same position identity reuse one cached movement and
 *       one position Vec3; the private list overload is still invoked exactly
 *       through the protected {@code applyEffectsFromBlocksForLastMovements()}
 *       trampoline so powder snow, portals, cobwebs, fire and inside-block
 *       effects are unchanged.</li>
 *   <li>{@code applyEffectsFromBlocks(List)} probes {@code isInRain()} every
 *       tick solely to call {@code clearFire()}, whose implementation is
 *       {@code setRemainingFireTicks(min(0, getRemainingFireTicks()))} and is
 *       a no-op once remaining fire ticks are non-positive. The heightmap and
 *       biome lookup is skipped only in that exact case.</li>
 *   <li>{@code checkInsideBlocks(Vec3, Vec3, StepBasedCollector, LongSet, int)}
 *       allocates {@code new AtomicInteger()} per call, including idle
 *       entities. A per-entity scratch counter is reset to zero and reused
 *       only when the optimization flag is enabled.</li>
 * </ul>
 */
@Mixin(Entity.class)
public abstract class EntityBlockEffectsPerfMixin {
    @Shadow
    @Final
    @SuppressWarnings("rawtypes")
    private ArrayDeque movementThisTick;

    @Shadow
    @Final
    @SuppressWarnings("rawtypes")
    private List finalMovementsThisTick;

    @Shadow
    protected abstract void applyEffectsFromBlocksForLastMovements();

    @Unique
    private Object relicbound$cachedStationaryMovement;

    @Unique
    private Vec3 relicbound$cachedStationaryPosition;

    @Unique
    private boolean relicbound$vanillaStationaryBranch;

    @Unique
    private AtomicInteger relicbound$insideBlockCounter;

    @Inject(method = "applyEffectsFromBlocks()V", at = @At("HEAD"), cancellable = true)
    private void relicbound$reuseStationaryMovement(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityBlockEffects) return;
        Entity self = (Entity) (Object) this;
        boolean stationary = self.xOld == self.getX()
                && self.yOld == self.getY()
                && self.zOld == self.getZ();
        boolean stationaryBranch = stationary && this.movementThisTick.isEmpty();
        this.relicbound$vanillaStationaryBranch = stationaryBranch;
        if (stationaryBranch
                && this.relicbound$cachedStationaryMovement != null
                && this.relicbound$cachedStationaryPosition == self.position()) {
            this.relicbound$vanillaStationaryBranch = false;
            this.finalMovementsThisTick.clear();
            this.finalMovementsThisTick.add(this.relicbound$cachedStationaryMovement);
            this.movementThisTick.clear();
            this.applyEffectsFromBlocksForLastMovements();
            ci.cancel();
            return;
        }
        // Let vanilla run; the redirect below avoids allocating a Vec3 in the
        // stationary branch, and the RETURN injector captures the movement.
    }

    @Inject(method = "applyEffectsFromBlocks()V", at = @At("RETURN"))
    private void relicbound$captureStationaryMovement(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeEntityBlockEffects) {
            this.relicbound$vanillaStationaryBranch = false;
            return;
        }
        if (this.relicbound$vanillaStationaryBranch && !this.finalMovementsThisTick.isEmpty()) {
            this.relicbound$cachedStationaryMovement = this.finalMovementsThisTick.getLast();
            this.relicbound$cachedStationaryPosition = ((Entity) (Object) this).position();
        }
        this.relicbound$vanillaStationaryBranch = false;
    }

    @Redirect(method = "applyEffectsFromBlocks()V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;oldPosition()Lnet/minecraft/world/phys/Vec3;"))
    private Vec3 relicbound$reuseStationaryOldPosition(Entity self) {
        if (RelicboundMod.CONFIG != null
                && RelicboundMod.CONFIG.optimizeEntityBlockEffects
                && self.xOld == self.getX()
                && self.yOld == self.getY()
                && self.zOld == self.getZ()) {
            return self.position();
        }
        return self.oldPosition();
    }

    @Redirect(method = "applyEffectsFromBlocks(Ljava/util/List;)V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/Entity;isInRain()Z"))
    private boolean relicbound$skipRainProbeWithoutFire(Entity self) {
        if (RelicboundMod.CONFIG != null
                && RelicboundMod.CONFIG.optimizeEntityBlockEffects
                && self.getRemainingFireTicks() <= 0) {
            return false;
        }
        BlockPos pos = self.blockPosition();
        Level level = self.level();
        if (level.isRainingAt(pos)) return true;
        return level.isRainingAt(BlockPos.containing(
                pos.getX(), self.getBoundingBox().maxY, pos.getZ()));
    }

    @Redirect(method = "checkInsideBlocks(Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/entity/InsideBlockEffectApplier$StepBasedCollector;Lit/unimi/dsi/fastutil/longs/LongSet;I)I",
            at = @At(value = "NEW", target = "java.util.concurrent.atomic.AtomicInteger"))
    private AtomicInteger relicbound$reuseInsideBlockCounter() {
        if (RelicboundMod.CONFIG != null && RelicboundMod.CONFIG.optimizeEntityBlockEffects) {
            AtomicInteger counter = this.relicbound$insideBlockCounter;
            if (counter == null) {
                counter = new AtomicInteger();
                this.relicbound$insideBlockCounter = counter;
            }
            counter.set(0);
            return counter;
        }
        return new AtomicInteger();
    }
}
