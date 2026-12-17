package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Grounded arrow fast path inside {@code AbstractArrow.tick()}.
 *
 * <p>Verified MC 26.2 bytecode: when an arrow is already in the ground, each
 * tick still fetches the block state at its position and calls
 * {@code BlockState.getCollisionShape(level, pos)} then walks
 * {@code VoxelShape.toAabbs()} looking for a containing box, and separately
 * calls {@code isInWaterOrRain()} to clear fire. For a server-side grounded
 * arrow (not thrown trident) that has been grounded for at least one tick,
 * dislodging is still handled by the vanilla {@code lastState != state}
 * check, which compares against the last state recorded on impact. This mixin
 * only short-circuits the collision shape when the block state is the exact
 * same reference as {@code lastState}, returning {@code Shapes.empty()} so
 * vanilla skips the AABB walk; a changed block state still runs vanilla's
 * full collision/dislodge logic. The water/rain check is skipped only when
 * the arrow is not on fire (so the fire-clearing path is preserved).</p>
 */
@Mixin(AbstractArrow.class)
public abstract class GroundedArrowPerfMixin {
    @Shadow
    protected int inGroundTime;

    @Shadow
    private BlockState lastState;

    @Shadow
    protected abstract boolean isInGround();

    @Redirect(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/block/state/BlockState;getCollisionShape(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/core/BlockPos;)Lnet/minecraft/world/phys/shapes/VoxelShape;"))
    private VoxelShape relicbound$skipGroundedCollisionShape(BlockState state,
                                                            BlockGetter level, BlockPos pos) {
        if (relicbound$isGroundedFastPath() && state == this.lastState) {
            return Shapes.empty();
        }
        return state.getCollisionShape(level, pos);
    }

    @Redirect(method = "tick",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/entity/projectile/arrow/AbstractArrow;isInWaterOrRain()Z"))
    private boolean relicbound$skipGroundedWaterRainCheck(AbstractArrow self) {
        if (relicbound$isGroundedFastPath() && !self.isOnFire()) {
            return false;
        }
        return self.isInWaterOrRain();
    }

    private boolean relicbound$isGroundedFastPath() {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeGroundedArrows) return false;
        AbstractArrow self = (AbstractArrow) (Object) this;
        return !self.level().isClientSide()
                && this.isInGround()
                && !self.isNoPhysics()
                && this.inGroundTime > 0
                && !(self instanceof ThrownTrident);
    }
}
