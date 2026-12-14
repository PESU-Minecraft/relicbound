package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.weapon.RelicWeaponContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/**
 * Applies LOKA's +33% PvP damage and relic damage scalers exactly once on the
 * original {@code hurtServer} call.
 *
 * <p>Fabric has no amount-modifying damage event: {@code ALLOW_DAMAGE} is a
 * boolean gate and {@code AFTER_DAMAGE} already ran, so re-hitting from either
 * hook would double-apply (or recurse). Modifying the incoming float here keeps
 * the vanilla armour/enchantment pipeline intact and leaves every gate in
 * {@code ALLOW_DAMAGE} authoritative.</p>
 *
 * <p>Targeting {@code LivingEntity.hurtServer} also lets us modify outgoing
 * player melee damage ({@code DamageTypes.PLAYER_ATTACK}) on the single
 * vanilla swing for both mob and player victims. Ability sub-hits emitted by
 * {@link RelicWeaponContext} are tagged via
 * {@link RelicWeaponContext#isInternalAbilityHit()} so they never recursively
 * re-trigger {@code modifyOutgoingMeleeDamage}.</p>
 */
@Mixin(LivingEntity.class)
public class LokaDamageMixin {
    @ModifyVariable(method = "hurtServer", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private float relicbound$applyRelicDamageScalers(float amount, ServerLevel level, DamageSource source) {
        float out = amount;

        // Incoming scalers for player victims (LOKA PvP + weapon defensive
        // passives such as Phantom/Blackhand phase/maim modifiers).
        if ((Object) this instanceof ServerPlayer victim && RelicboundMod.RELICS != null) {
            if (RelicboundMod.DUELS != null) {
                out = RelicboundMod.DUELS.modifyLokaDamage(victim, source, out);
            }
            out = RelicboundMod.RELICS.modifyIncomingDamage(victim, level, source, out);
        }

        // Outgoing single-swing melee scaler for player attackers. Internal
        // ability helper hits set the ThreadLocal guard and skip this branch.
        if (RelicboundMod.RELICS != null && source != null
                && !RelicWeaponContext.isInternalAbilityHit()
                && source.getEntity() instanceof ServerPlayer attacker
                && attacker != (Object) this) {
            var holder = source.typeHolder();
            ResourceKey<DamageType> type = holder == null ? null : holder.unwrapKey().orElse(null);
            if (type == DamageTypes.PLAYER_ATTACK) {
                out = RelicboundMod.RELICS.modifyOutgoingMeleeDamage(
                        attacker, (LivingEntity) (Object) this, level, out);
            }
        }
        return out;
    }
}
