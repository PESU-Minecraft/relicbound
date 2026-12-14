package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Applies LOKA's +33% PvP damage exactly once, on the original
 * {@code ServerPlayer.hurtServer} call.
 *
 * <p>Fabric has no amount-modifying damage event: {@code ALLOW_DAMAGE} is a
 * boolean gate and {@code AFTER_DAMAGE} already ran, so re-hitting from either
 * hook would double-apply (or recurse). Modifying the incoming float here keeps
 * the vanilla armour/enchantment pipeline intact and leaves every gate in
 * {@code ALLOW_DAMAGE} authoritative.</p>
 */
@Mixin(ServerPlayer.class)
public class LokaDamageMixin {
    @ModifyVariable(method = "hurtServer", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private float relicbound$applyLoka(float amount, ServerLevel level, DamageSource source) {
        float out = amount;
        if (RelicboundMod.DUELS != null) {
            out = RelicboundMod.DUELS.modifyLokaDamage((ServerPlayer) (Object) this, source, out);
        }
        // Relic weapon handlers get the final say (armor/phase/resistance
        // mechanics) before vanilla armour and enchantments run.
        if (RelicboundMod.RELICS != null) {
            out = RelicboundMod.RELICS.modifyIncomingDamage(
                    (ServerPlayer) (Object) this, level, source, out);
        }
        return out;
    }
}
