package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Skips the per-tick entity-section query in {@code ArmorStand.pushEntities()}
 * strictly for marker armor stands.
 *
 * <p>Verified in MC 26.2 bytecode: {@code ArmorStand} declares
 * {@code pushEntities()}, {@code travel(Vec3)} and {@code tickHeadTurn(float)}
 * but inherits {@code tick()} and {@code aiStep()} from {@code LivingEntity}.
 * {@code travel} already returns immediately when {@code hasPhysics()} is
 * false ({@code isMarker() || isNoGravity()}), and {@code isEffectiveAi()}
 * also delegates to {@code hasPhysics()}, so the remaining hot path for a
 * marker stand is the {@code Level.getEntities(...,
 * RIDABLE_MINECARTS)} query in its own {@code pushEntities()} override.
 * Markers have zero collision box anyway, so the query can never move a
 * minecart actor; it is cancelled at HEAD only when {@code self.isMarker()}.
 * Non-marker armor stands (including stationary NoGravity stands) keep 100%
 * vanilla minecart interaction.</p>
 */
@Mixin(ArmorStand.class)
public class ArmorStandPerfMixin {
    @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
    private void relicbound$skipMarkerPushEntities(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeArmorStands) return;
        ArmorStand self = (ArmorStand) (Object) this;
        if (self.isMarker()) {
            ci.cancel();
        }
    }
}
