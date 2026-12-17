package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Throttles Traveler's Backpack's ocelot ability target scan.
 *
 * <p>Verified against {@code travelersbackpack-fabric-26.2-11.3.4.jar}
 * bytecode: {@code BackpackAbilities.ocelotAbility(Player)} is called from
 * {@code abilityTick} for the Ocelot backpack and runs
 * {@code ServerLevel.getNearestEntity(Monster.class, targetingConditions,
 * player, x, y, z, player.getBoundingBox().inflate(6.0, 2.0, 6.0))} on every
 * tick, then applies 30 ticks of Speed when a monster is found. Skipping
 * non-multiples of 5 ticks reduces the 6x2x6 entity search fivefold while the
 * 30-tick effect duration remains continuously refreshed.</p>
 */
@Pseudo
@Mixin(targets = "com.tiviacz.travelersbackpack.common.BackpackAbilities", remap = false)
public class TravelersBackpackOcelotPerfMixin {
    @Inject(method = "ocelotAbility(Lnet/minecraft/world/entity/player/Player;)V",
            at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void relicbound$throttleOcelotScan(Player player, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeThirdPartyTickHogs) return;
        if (player == null) return;
        if (player.tickCount % 5 != 0) {
            ci.cancel();
        }
    }
}
