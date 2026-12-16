package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.SoulreaperBowItem;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;

import java.util.UUID;

/**
 * One reworked combat relic's complete lifecycle contract.
 *
 * <p>Every handler owns its own transient state (cooldowns/resources live in
 * {@link RelicWeaponContext}) and is driven exclusively by
 * {@code RelicWeaponEngine}. Handlers never reach into another handler's
 * private maps; cross-weapon interactions go through
 * {@link RelicWeaponContext}.</p>
 */
public interface RelicWeaponHandler {

    /** The relic this handler is responsible for. */
    RelicType type();

    /** R-key ability. Called only from the main hand with the relic held. */
    void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic);

    /**
     * Pre-swing melee passive. @return true when the weapon triggered a passive
     * effect for this swing (state mutation / non-damage effects live here).
     *
     * <p>Primary-swing damage bonuses belong in
     * {@link #modifyOutgoingMeleeDamage}, not in a second
     * {@code hurtServer} packet here; separate splash AoEs must hit OTHER
     * targets only.</p>
     */
    boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic);

    /**
     * Single-swing outgoing melee hook. Called from the damage pipeline on the
     * original {@code PLAYER_ATTACK} hurtServer call (never for internal ability
     * sub-hits). Return the modified base amount for this swing.
     */
    default float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                            ServerLevel sl, float baseAmount, boolean mythic) {
        return baseAmount;
    }

    /**
     * Post-damage confirmation for the original primary melee hit. Called only
     * after the vanilla {@code hurtServer} call actually lands (never for an
     * ability sub-hit, blocked/cancelled swing or invulnerable target). State
     * that must not be consumed on whiffed swings (primed backstabs, Storm
     * Charge banking, Cinder application, secondary splash) belongs here.
     */
    default void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                     ItemStack weapon, boolean mythic, float dealtAmount,
                                     RelicWeaponContext ctx) {
    }

    /** @return true to abort the vanilla attack entirely. */
    default boolean shouldCancelMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        return false;
    }

    /** Observational hook after a player actually took damage. */
    default void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
    }

    /**
     * Final damage scaler for damage about to be applied to {@code victim}.
     * Called from the damage pipeline before vanilla armour/enchantments run.
     * Return the (possibly) modified amount.
     */
    default float modifyIncomingDamage(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        return amount;
    }

    /** Any living entity killed with this relic in the main hand. */
    default void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
    }

    /** Duel round elimination credited to this relic's holder. */
    default void onDuelElimination(ServerPlayer killer, ServerPlayer victim, boolean mythic) {
    }

    /** Arrow owned by this relic's holder hit a living entity. */
    default void onBowProjectileHit(ServerPlayer shooter, LivingEntity victim, AbstractArrow arrow, boolean mythic) {
    }

    /** An arrow spawned by this relic's holder: draw metadata is available here. */
    default void onArrowShot(ServerPlayer shooter, AbstractArrow arrow,
                             SoulreaperBowItem.BowShotMeta meta, boolean mythic) {
    }

    /** @return true when this relic consumed the entity interaction. */
    default boolean onInteractEntity(ServerPlayer sp, ServerLevel sl, Entity target, boolean isAttack) {
        return false;
    }

    /** @return true when fall damage for this player must be cancelled. */
    default boolean consumeFallImmunity(ServerPlayer sp) {
        return false;
    }

    /** @return true while this player must not accrue KOTH capture progress. */
    default boolean isPhasedFromCapture(ServerPlayer sp) {
        return false;
    }

    /** Another movement relic (e.g. Zephyr) just burst near this player. */
    default void onExternalMovement(ServerPlayer sp, ServerLevel sl) {
    }

    /** @return true while world actions (use/attack) are locked by this relic. */
    default boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        return false;
    }

    /** Per-tick upkeep. Called for every handler, every server tick. */
    default void tick(MinecraftServer server) {
    }

    /** HUD status fragment; empty when this relic has nothing to show. */
    default String statusLine(ServerPlayer sp, boolean mythic) {
        return "";
    }

    /** Unified per-player cleanup hook; engine also clears shared state. */
    default void cleanupPlayer(UUID playerId) {
    }

    default void cleanupOnDeath(UUID uuid) {
    }

    default void cleanupOnDisconnect(UUID uuid) {
    }

    default void cleanupAll(MinecraftServer server) {
    }
}
