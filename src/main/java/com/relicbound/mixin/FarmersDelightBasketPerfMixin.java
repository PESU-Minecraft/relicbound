package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.function.BooleanSupplier;

/**
 * Idle cooldown backoff for Farmer's Delight's {@code BasketBlockEntity}.
 *
 * <p>Verified against {@code FarmersDelight-26.2-3.6.30+refabricated.jar}
 * bytecode: {@code tryTransfer(BooleanSupplier)} is {@code void}, checks
 * {@code level != null && !level.isClientSide() && !isOnCooldown()} and the
 * block state {@code ENABLED} flag, attempts collection only when not full,
 * then sets cooldown 8 only when a transfer happened. The cooldown field is
 * {@code private int transferCooldown} and {@code setCooldown(int)} is a plain
 * field store. Therefore, at RETURN with {@code transferCooldown == 0}, no
 * transfer occurred (successful transfer leaves cooldown 8 and early exits on
 * an existing cooldown leave it positive). Setting the idle cooldown to 3
 * ticks throttles empty/full/disabled baskets from every tick to once per
 * four ticks while keeping full transfer behavior.</p>
 */
@Pseudo
@Mixin(targets = "vectorwing.farmersdelight.common.block.entity.BasketBlockEntity", remap = false)
public class FarmersDelightBasketPerfMixin {
    @Shadow(remap = false)
    private int transferCooldown;

    @Inject(method = "tryTransfer(Ljava/util/function/BooleanSupplier;)V",
            at = @At("RETURN"), require = 0, remap = false)
    private void relicbound$applyIdleCooldown(BooleanSupplier condition, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeThirdPartyTickHogs) return;
        BlockEntity self = (BlockEntity) (Object) this;
        if (self.getLevel() == null || self.getLevel().isClientSide()) return;
        if (this.transferCooldown == 0) {
            // Verified: successful transfer sets cooldown 8, so zero means no
            // transfer happened on this attempt.
            this.transferCooldown = 3;
        }
    }
}
