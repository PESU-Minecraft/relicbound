package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeMap;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

/**
 * Idle living-entity fast paths.
 *
 * <p>Verified MC 26.2 bytecode: {@code LivingEntity.tickEffects()} iterates
 * {@code activeEffects.keySet().iterator()} on the server; on the client it
 * iterates {@code activeEffects.values().iterator()} and additionally syncs
 * particle data even when the effect map is empty, so the empty-map cancel is
 * restricted to server-side entities. {@code refreshDirtyAttributes()} always
 * iterates {@code getAttributes().getAttributesToUpdate().iterator()} even
 * when the update set is empty (an empty set makes the trailing
 * {@code clear()} a no-op on both sides).</p>
 *
 * <p>Priority verified from deployed bytecode: BetterEnd's
 * {@code LivingEntityMixin} (which applies Crystalite Armor and armor
 * {@code MobEffectApplier} hooks at {@code tickEffects} HEAD) declares
 * {@code @Mixin(value = LivingEntity.class, priority = 200)}. Sponge Mixin
 * applies lower priority mixins first, and a later-applied HEAD callback is
 * inserted before earlier ones, so this mixin uses {@code priority = 100}: our
 * HEAD callback executes after BetterEnd's (and after default-priority mod
 * callbacks) and therefore never suppresses BetterEnd's armor effects before
 * they run.</p>
 */
@Mixin(value = LivingEntity.class, priority = 100)
public class LivingEntityIdlePerfMixin {
    @Shadow
    @Final
    private Map<Holder<MobEffect>, MobEffectInstance> activeEffects;

    @Inject(method = "tickEffects", at = @At("HEAD"), cancellable = true)
    private void relicbound$skipEmptyTickEffects(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeIdleEntityTick) return;
        LivingEntity self = (LivingEntity) (Object) this;
        if (self.level().isClientSide()) return;
        if (this.activeEffects != null && this.activeEffects.isEmpty()) {
            ci.cancel();
        }
    }

    @Inject(method = "refreshDirtyAttributes", at = @At("HEAD"), cancellable = true)
    private void relicbound$skipEmptyDirtyAttributes(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeIdleEntityTick) return;
        LivingEntity self = (LivingEntity) (Object) this;
        AttributeMap attributes = self.getAttributes();
        if (attributes != null && attributes.getAttributesToUpdate().isEmpty()) {
            ci.cancel();
        }
    }
}
