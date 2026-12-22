package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicWeaponEngine;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.weapon.RelicWeaponContext;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MaceItem;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;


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
            if (RelicboundMod.EVENTS != null) {
                out = RelicboundMod.EVENTS.modifyBossIncomingDamage(victim, source, out);
            }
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
                LivingEntity victim = (LivingEntity) (Object) this;
                out = RelicboundMod.RELICS.modifyOutgoingMeleeDamage(
                        attacker, victim, level, out);
                out = relicbound$applyZephyrMaceBalance(attacker, victim, level, source, out);
            }
        }
        return out;
    }

    /**
     * Vanilla Mace smash bonus is reduced while Zephyr Boots are worn. Normal
     * (non-smash) swings are never touched: only the fall-distance bonus
     * computed by {@code MaceItem.getAttackDamageBonus} is scaled.
     */
    private static float relicbound$applyZephyrMaceBalance(ServerPlayer attacker, LivingEntity victim,
                                                          ServerLevel level, DamageSource source,
                                                          float amount) {
        if (attacker == null || level == null || source == null || amount <= 0.0f) return amount;
        ItemStack weapon = attacker.getMainHandItem();
        if (weapon == null || !weapon.is(Items.MACE)) return amount;
        if (RelicboundMod.RELICS == null || !RelicboundMod.RELICS.canUseRelicQuietly(attacker)) {
            return amount;
        }
        if (!attacker.getItemBySlot(EquipmentSlot.FEET).is(RelicboundItems.ZEPHYR_BOOTS)) return amount;
        if (!MaceItem.canSmashAttack(attacker)) return amount;
        double fall = attacker.fallDistance;
        if (fall <= 1.5) return amount;

        double smashBonus = fall <= 3.0
                ? 4.0 * fall
                : (fall <= 8.0 ? 12.0 + 2.0 * (fall - 3.0) : 22.0 + (fall - 8.0));
        try {
            smashBonus += (double) EnchantmentHelper.modifyFallBasedDamage(
                    level, weapon, victim, source, 0.0f) * fall;
        } catch (Throwable ignored) {
            // Registry/enchantment query unavailable: use the base smash curve.
        }
        float bonus = (float) Math.max(0.0, smashBonus);
        if (bonus <= 0.0f) return amount;
        double multiplier = relicbound$zephyrMaceBonusMultiplier();
        float base = Math.max(0.0f, amount - bonus);
        return base + (float) (bonus * multiplier);
    }

    private static double relicbound$zephyrMaceBonusMultiplier() {
        if (RelicboundMod.CONFIG == null) return 0.75;
        double configured = RelicboundMod.CONFIG.zephyrMaceBonusMultiplier;
        if (!Double.isFinite(configured)) return 0.75;
        return Math.max(0.0, configured);
    }

    /**
     * Confirmed-hit notification: only fires when hurtServer returned true for
     * the original player melee packet, so blocked/cancelled/invulnerable
     * swings never consume primed backstabs or bank Storm Charge.
     */
    @Inject(method = "hurtServer", at = @At("RETURN"))
    private void relicbound$notifyConfirmedMeleeHit(ServerLevel level, DamageSource source,
                                                    float amount,
                                                    CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValueZ()) return;
        if (RelicboundMod.RELICS == null || source == null) return;
        if (RelicWeaponContext.isInternalAbilityHit()) return;
        if (!((Object) this instanceof LivingEntity victim)) return;
        if (!(source.getEntity() instanceof ServerPlayer attacker) || attacker == victim) return;
        var holder = source.typeHolder();
        ResourceKey<DamageType> type = holder == null ? null : holder.unwrapKey().orElse(null);
        if (type != DamageTypes.PLAYER_ATTACK) return;
        RelicWeaponEngine.notifyConfirmedMeleeHit(RelicboundMod.RELICS, attacker, level, victim, amount);
    }
}
