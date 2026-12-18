package com.relicbound.relic;

import com.relicbound.relic.weapon.BlightScytheWeapon;
import com.relicbound.relic.weapon.BloodfangMaceWeapon;
import com.relicbound.relic.weapon.DawnbreakerWeapon;
import com.relicbound.relic.weapon.PhantomBladeWeapon;
import com.relicbound.relic.weapon.RelicWeaponContext;
import com.relicbound.relic.weapon.RelicWeaponHandler;
import com.relicbound.relic.weapon.SoulreaperBowWeapon;
import com.relicbound.relic.weapon.StormcallerAxeWeapon;
import com.relicbound.relic.weapon.WhisperwindWeapon;
import com.relicbound.util.ProgressionGuard;

import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Facade and coordinator for the seven reworked combat relics.
 *
 * <p>All per-weapon state and mechanics live in
 * {@code com.relicbound.relic.weapon.*} handlers. This class only owns the
 * shared {@link RelicWeaponContext}, routes lifecycle events to the right
 * handler, and keeps the existing package-private entrypoints that
 * {@link RelicManager} calls.</p>
 *
 * <p>Every visual entity is created through {@link RelicWeaponContext} so it is
 * tagged {@code relicbound_vfx}, tracked per owner and discarded on expiry,
 * death, disconnect or server stop. No display can leak into the world.</p>
 */
public final class RelicWeaponEngine {
    private final RelicManager relics;
    private final RelicWeaponContext context;
    private final List<RelicWeaponHandler> handlers = new ArrayList<>();
    private final RelicWeaponHandler stormcaller;
    private final RelicWeaponHandler phantom;
    private final RelicWeaponHandler bloodfang;
    private final RelicWeaponHandler soulreaper;
    private final RelicWeaponHandler dawnbreaker;
    private final RelicWeaponHandler whisperwind;
    private final RelicWeaponHandler blight;

    /**
     * Players whose death cleanup was queued from a synchronous death event.
     * Never mutate live collections from the event itself: the server may be
     * iterating one of them right now (a wave/fissure can kill its caster).
     */
    private final java.util.Set<UUID> pendingDeathCleanup = ConcurrentHashMap.newKeySet();
    /** Players who disconnected while a tick iteration was in flight. */
    private final java.util.Set<UUID> pendingExitCleanup = ConcurrentHashMap.newKeySet();
    private boolean ticking = false;

    /** Weak bridge so the damage mixin can route confirmed hits to this engine. */
    private static final Map<RelicManager, RelicWeaponEngine> ENGINES =
            Collections.synchronizedMap(new WeakHashMap<>());

    RelicWeaponEngine(RelicManager relics) {
        this.relics = relics;
        ENGINES.put(relics, this);
        this.context = new RelicWeaponContext(relics, this);
        this.stormcaller = new StormcallerAxeWeapon(context);
        this.phantom = new PhantomBladeWeapon(context);
        this.bloodfang = new BloodfangMaceWeapon(context);
        this.soulreaper = new SoulreaperBowWeapon(context);
        this.dawnbreaker = new DawnbreakerWeapon(context);
        this.whisperwind = new WhisperwindWeapon(context);
        this.blight = new BlightScytheWeapon(context);
        for (RelicWeaponHandler h : new RelicWeaponHandler[]{
                stormcaller, phantom, bloodfang, soulreaper, dawnbreaker, whisperwind, blight}) {
            context.registerHandler(h);
            handlers.add(h);
        }
    }

    RelicWeaponContext context() {
        return context;
    }

    private RelicWeaponHandler handler(RelicType type) {
        for (RelicWeaponHandler h : handlers) {
            if (h.type() == type) return h;
        }
        return null;
    }

    private static boolean isReworkedWeapon(RelicType type) {
        return type == RelicType.PHANTOM_BLADE
                || type == RelicType.WHISPERWIND
                || type == RelicType.BLIGHT_SCYTHE
                || type == RelicType.STORMCALLER_AXE
                || type == RelicType.BLOODFANG_MACE
                || type == RelicType.SOULREAPER_BOW
                || type == RelicType.DAWNBREAKER;
    }

    // ------------------------------------------------------------------
    // Ability key handling (R)
    // ------------------------------------------------------------------

    /** @return true when a reworked weapon consumed the key press. */
    boolean handleAbility(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isDeadOrDying() || sp.isSpectator()) return false;
        // Main-hand reworked weapons always win. The Soulreaper Bow is also
        // allowed to fire R from the offhand only while the main hand holds
        // neither a weapon nor any relic (two-handed server-side rule).
        RelicType mainType = relics.getRelicType(sp.getMainHandItem());
        RelicType target = mainType;
        boolean offhandBow = false;
        if (!isReworkedWeapon(mainType)) {
            RelicType off = relics.getRelicType(sp.getOffhandItem());
            if (off == RelicType.SOULREAPER_BOW) {
                if (context.isHeldWeaponOrRelic(sp.getMainHandItem())) {
                    warnBlockedConfiguration(sp,
                            Component.literal("[Relic] Offhand Soulreaper Bow requires an empty or non-weapon main hand."));
                    return true;
                }
                target = off;
                offhandBow = true;
            } else {
                target = null;
            }
        }
        if (!isReworkedWeapon(target)) return false;
        if (!offhandBow && context.hasOffhandBlockingTwoHanded(sp, target)) {
            warnBlockedConfiguration(sp,
                    Component.literal("[Relic] Two-handed weapon — empty your offhand to use it."));
            return true;
        }
        RelicWeaponHandler h = handler(target);
        if (h == null) return false;
        boolean mythic = offhandBow
                ? relics.isMythicStack(sp.getOffhandItem())
                : context.isMythic(sp);
        h.handleAbility(sp, sl, mythic);
        return true;
    }

    private void warnBlockedConfiguration(ServerPlayer sp, Component message) {
        if (sp == null) return;
        context.sendCombatFeedback(sp, message.copy().withStyle(net.minecraft.ChatFormatting.RED), 3);
    }

    // ------------------------------------------------------------------
    // Melee dispatcher (called before vanilla resolves the swing)
    // ------------------------------------------------------------------

    boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        if (sp.isDeadOrDying() || sp.isSpectator()) return false;
        // Defensive mirror of the RelicManager gate: a half-charged spam click
        // must never fire a melee passive. This pre-swing callback runs before
        // Player.attack() resets the attack-strength ticker, so it is the only
        // safe place to verify full charge before the hurtServer mixin runs.
        if (sp.getAttackStrengthScale(0.5f)
                < (float) com.relicbound.util.RelicTuning.w("global").d("melee_attack_strength_gate")) {
            return false;
        }
        RelicType rt = relics.getRelicType(sp.getMainHandItem());
        RelicWeaponHandler h = rt == null ? null : handler(rt);
        if (h == null) return false;
        if (context.hasOffhandBlockingTwoHanded(sp, rt)) {
            warnBlockedConfiguration(sp,
                    Component.literal("[Relic] Two-handed weapon — empty your offhand to use it."));
            return false;
        }
        return h.onMeleeAttack(sp, sl, victim, context.isMythic(sp));
    }

    // ------------------------------------------------------------------
    // Wave 1 lifecycle hooks (delegated)
    // ------------------------------------------------------------------

    boolean shouldCancelMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        for (RelicWeaponHandler h : handlers) {
            if (h.shouldCancelMeleeAttack(sp, sl, victim)) return true;
        }
        return false;
    }

    void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || sl == null || source == null) return;
        for (RelicWeaponHandler h : handlers) {
            h.onPlayerDamaged(victim, sl, source, amount);
        }
    }

    float modifyIncomingDamage(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        float out = amount;
        for (RelicWeaponHandler h : handlers) {
            out = h.modifyIncomingDamage(victim, sl, source, out);
        }
        return out;
    }

    float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim, ServerLevel sl, float amount) {
        if (attacker == null || victim == null || sl == null || amount <= 0.0f) return amount;
        if (attacker.getUUID().equals(victim.getUUID())) return amount;
        RelicType rt = relics.getRelicType(attacker.getMainHandItem());
        RelicWeaponHandler h = rt == null ? null : handler(rt);
        if (h == null) return amount;
        if (context.hasOffhandBlockingTwoHanded(attacker, rt)) return amount;
        if (!relics.canUseRelicQuietly(attacker)) return amount;
        if (!context.isAttackableTarget(attacker, victim)) return amount;
        return h.modifyOutgoingMeleeDamage(attacker, victim, sl, amount, context.isMythic(attacker));
    }

    /**
     * Cross-wave confirmed-hit entry point. Invoked once after the original
     * {@code PLAYER_ATTACK} hurtServer call returned true. Never invoked for
     * internal ability sub-hits or cancelled/invulnerable swings.
     */
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    float dealtAmount) {
        if (attacker == null || level == null || victim == null) return;
        if (attacker.getUUID().equals(victim.getUUID())) return;
        ItemStack weapon = attacker.getMainHandItem();
        RelicType rt = relics.getRelicType(weapon);
        if (rt == null || !isReworkedWeapon(rt)) return;
        if (context.hasOffhandBlockingTwoHanded(attacker, rt)) return;
        RelicWeaponHandler h = handler(rt);
        if (h == null) return;
        if (!relics.canUseRelicQuietly(attacker)) return;
        if (relics.isFriendly(attacker, victim)) return;
        h.onConfirmedMeleeHit(attacker, level, victim, weapon.copy(),
                context.isMythic(attacker), dealtAmount, context);
    }

    /** Static bridge used by {@code LokaDamageMixin} (no RelicManager edit needed). */
    public static void notifyConfirmedMeleeHit(RelicManager relics, ServerPlayer attacker,
                                               ServerLevel level, LivingEntity victim,
                                               float dealtAmount) {
        if (relics == null) return;
        RelicWeaponEngine engine = ENGINES.get(relics);
        if (engine != null) {
            engine.onConfirmedMeleeHit(attacker, level, victim, dealtAmount);
        }
    }

    void onEntityKilled(ServerPlayer killer, LivingEntity killed) {
        if (killer == null || killed == null) return;
        boolean mythic = context.isMythic(killer);
        for (RelicWeaponHandler h : handlers) {
            h.onEntityKilled(killer, killed, mythic);
        }
    }

    void onDuelElimination(ServerPlayer killer, ServerPlayer victim) {
        if (killer == null || victim == null) return;
        for (RelicWeaponHandler h : handlers) {
            h.onDuelElimination(killer, victim, context.isMythic(killer));
        }
    }

    boolean onInteractEntity(ServerPlayer sp, ServerLevel sl, Entity target, boolean isAttack) {
        if (sp == null || sl == null || target == null) return false;
        for (RelicWeaponHandler h : handlers) {
            if (h.onInteractEntity(sp, sl, target, isAttack)) return true;
        }
        return false;
    }

    boolean isPhasedFromCapture(ServerPlayer sp) {
        if (sp == null) return false;
        for (RelicWeaponHandler h : handlers) {
            if (h.isPhasedFromCapture(sp)) return true;
        }
        return false;
    }

    public boolean isActionLocked(ServerPlayer sp) {
        if (sp == null) return false;
        return isActionLocked(sp, sp.level() instanceof ServerLevel sl ? sl : null);
    }

    public boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        if (sp == null) return false;
        for (RelicWeaponHandler h : handlers) {
            if (h.isActionLocked(sp, sl)) return true;
        }
        return false;
    }

    boolean isDisplacementLocked(ServerPlayer sp, ServerLevel sl) {
        return context.isDisplacementLocked(sp, sl);
    }

    void notifyZephyrMovement(ServerPlayer sp, ServerLevel sl) {
        context.notifyZephyrMovement(sp, sl);
    }

    void cancelVaultForUpdraft(ServerPlayer sp, ServerLevel sl) {
        context.cancelVaultForUpdraft(sp, sl);
    }

    void onArrowShot(ServerPlayer shooter, AbstractArrow arrow, SoulreaperBowItem.BowShotMeta meta) {
        if (shooter == null || arrow == null || meta == null) return;
        boolean mythic = context.isMythic(shooter);
        RelicWeaponHandler h = handler(RelicType.SOULREAPER_BOW);
        if (h != null) h.onArrowShot(shooter, arrow, meta, mythic);
    }

    void onBowProjectileHit(ServerPlayer shooter, LivingEntity victim, AbstractArrow arrow) {
        if (shooter == null || victim == null || arrow == null) return;
        if (ProgressionGuard.isActionLocked(shooter)) return;
        RelicWeaponHandler h = handler(RelicType.SOULREAPER_BOW);
        if (h != null) h.onBowProjectileHit(shooter, victim, arrow, context.isMythic(shooter));
    }

    /** Baseline Shadowstep kill reward, kept for RelicManager's kill pass. */
    void onPhantomKill(ServerPlayer sp) {
        if (phantom instanceof PhantomBladeWeapon p) {
            p.onShadowstepKill(sp, context.isMythic(sp));
        }
    }

    // ------------------------------------------------------------------
    // Per-tick, cleanup, lifecycle
    // ------------------------------------------------------------------

    void tick(MinecraftServer server) {
        ticking = true;
        try {
            // Drain queued deaths/disconnects BEFORE creating any iterator. A
            // synchronous death event may have fired while the previous tick was
            // walking a handler's maps; mutating them there would throw a CME.
            drainPendingCleanup();
            context.sweepTracked();
            for (RelicWeaponHandler h : handlers) {
                h.tick(server);
            }
        } finally {
            ticking = false;
        }
    }

    void onPlayerDeath(ServerPlayer sp) {
        // Death can fire from inside a wave/fissure damage tick. Queue instead
        // of touching live collections; tick() drains this first.
        pendingDeathCleanup.add(sp.getUUID());
    }

    void clearPlayer(UUID uuid) {
        if (uuid == null) return;
        if (ticking) {
            pendingExitCleanup.add(uuid);
        } else {
            cleanupOnDisconnect(uuid);
        }
    }

    private void drainPendingCleanup() {
        if (!pendingDeathCleanup.isEmpty()) {
            for (UUID uuid : new ArrayList<>(pendingDeathCleanup)) {
                if (pendingDeathCleanup.remove(uuid)) {
                    cleanupOnDeath(uuid);
                }
            }
        }
        if (!pendingExitCleanup.isEmpty()) {
            for (UUID uuid : new ArrayList<>(pendingExitCleanup)) {
                if (pendingExitCleanup.remove(uuid)) {
                    cleanupOnDisconnect(uuid);
                }
            }
        }
    }

    /** Unified cross-wave cleanup: every handler plus shared context state. */
    public void cleanupPlayer(UUID playerId) {
        if (playerId == null) return;
        pendingDeathCleanup.remove(playerId);
        pendingExitCleanup.remove(playerId);
        for (RelicWeaponHandler h : handlers) {
            h.cleanupPlayer(playerId);
        }
        context.discardOwnerDisplays(playerId);
        context.cleanupDisplacement(playerId);
    }

    private void cleanupOnDeath(UUID uuid) {
        for (RelicWeaponHandler h : handlers) {
            h.cleanupOnDeath(uuid);
        }
        cleanupPlayer(uuid);
    }

    private void cleanupOnDisconnect(UUID uuid) {
        for (RelicWeaponHandler h : handlers) {
            h.cleanupOnDisconnect(uuid);
        }
        cleanupPlayer(uuid);
    }

    /** Discards every active VFX entity. Called on SERVER_STOPPING. */
    void cleanupAll(MinecraftServer server) {
        for (RelicWeaponHandler h : handlers) {
            h.cleanupAll(server);
        }
        context.cleanupAllTracked();
        pendingDeathCleanup.clear();
        pendingExitCleanup.clear();
    }

    /** Sweeps orphaned VFX entities after a world/chunk load or server reload. */
    void onEntityLoad(Entity entity, ServerLevel level) {
        context.onEntityLoad(entity, level);
    }

    /** True while a Whisperwind zip or Molten Vault landing is protected. */
    boolean consumeFallImmunity(ServerPlayer sp) {
        boolean cancelled = false;
        for (RelicWeaponHandler h : handlers) {
            if (h.consumeFallImmunity(sp)) cancelled = true;
        }
        return cancelled;
    }

    // ------------------------------------------------------------------
    // HUD helpers
    // ------------------------------------------------------------------

    String statusLine(ServerPlayer sp, RelicType rt, boolean mythic) {
        RelicWeaponHandler h = rt == null ? null : handler(rt);
        return h == null ? "" : h.statusLine(sp, mythic);
    }

    boolean isVaultArmed(ServerPlayer sp) {
        return bloodfang instanceof BloodfangMaceWeapon b && b.isVaultArmed(sp);
    }

    /** True while this player's Reaping Boomerang is in flight. */
    public boolean isBlightScytheInFlight(UUID playerId) {
        return blight instanceof BlightScytheWeapon b && b.isScytheInFlight(playerId);
    }

    // ------------------------------------------------------------------
    // Pure math used by RelicVfxMathTest
    // ------------------------------------------------------------------

    /**
     * Orients a flat handheld javelin sprite so its blade tip (the normalised
     * top-right corner {@code (1, 1, 0)}) points exactly along {@code dir}, then
     * spins the sprite axially around that flight axis.
     *
     * <p>{@code DisplayRenderer.ItemDisplayRenderer.submitInner} applies
     * {@code poseStack.mulPose(Axis.YP.rotation(PI))} after the entity's Display
     * transformation, so a sprite vertex reaches the screen as
     * {@code Q_display * Ry(PI) * v}. {@code Ry(PI)} flips the flat sprite tip
     * {@code (1,1,0)} to {@code (-1,1,0)}, which is why the fixed tail here uses
     * {@code rotateZ(-45°)}: it maps {@code (-1,1,0)/√2} onto local {@code +Z},
     * and {@code rotationTo} then maps {@code +Z} onto {@code dir}. Applying
     * {@code rotateZ(spinRad)} between them leaves the tip on {@code dir} (so
     * spin can never tilt the javelin) while rotating the sprite's normal/edge
     * around the flight axis.</p>
     */
    public static Quaternionf javelinRotation(Vec3 dir, float spinRad) {
        Vector3f forward = new Vector3f((float) dir.x, (float) dir.y, (float) dir.z);
        if (forward.lengthSquared() < 1.0E-8f) {
            forward.set(0.0f, 0.0f, 1.0f);
        } else {
            forward.normalize();
        }
        return new Quaternionf()
                .rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), forward)
                .rotateZ(spinRad)
                .rotateX((float) (Math.PI / 2.0))
                .rotateZ((float) (-Math.PI / 4.0));
    }
}
