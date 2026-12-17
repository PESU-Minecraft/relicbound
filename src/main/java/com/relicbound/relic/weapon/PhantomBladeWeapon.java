package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.CooldownMath;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicTuning;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Phantom Blade: a streamlined ambush assassin.
 *
 * <p>Shadow Strike adds a single consolidated +3.5 (+4.0 Mythic) bonus inside
 * {@link #modifyOutgoingMeleeDamage} when hitting from behind (pitch-immune 2D
 * yaw) or while post-blink primed (1500ms). Shadow Blink has a crisp 4-tick
 * windup, broad angular-cone targeting, a 4s Shadow Marker Snapback with safe
 * ground/sanctuary checks, and no materialise action lock or turn-out rules.
 * Kills trigger a 2.5s (3.5s Mythic) Speed I flourish and a 40% (60% Mythic)
 * Blink cooldown refund floored at 2.5s. Mythic adds a 6-tick Judgement Slash
 * and a 3s Cut Scar on Snapback, both LOS-checked.</p>
 */
public final class PhantomBladeWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View PHANTOM = RelicTuning.w("phantom_blade");

    private static final String BLINK_MUTE_KEY = "phantom_blink";
    private static final float REAR_ARC_DOT = -0.57f;
    private static final float ATTACKER_FACING_DOT = 0.5f;

    private static final int FEEDBACK_PROC = 1;
    private static final int FEEDBACK_ABILITY = 2;
    private static final int FEEDBACK_ERROR = 3;

    static final float BASE_SHADOW_STRIKE_BONUS = 3.5f;
    static final float MYTHIC_SHADOW_STRIKE_BONUS = 4.0f;
    static final int BASE_FLOURISH_TICKS = 50;
    static final int MYTHIC_FLOURISH_TICKS = 70;
    static final double BASE_FLOURISH_REFUND = 0.4;
    static final double MYTHIC_FLOURISH_REFUND = 0.6;
    static final double FLOURISH_REFUND_FLOOR_SECONDS = 2.5;

    private final RelicWeaponContext ctx;

    /** Player UUID -> wall-clock millis until the next hit counts as primed. */
    private final Map<UUID, Long> primedBackstab = new HashMap<>();
    /** Caster UUID -> in-flight 4-tick Blink telegraph. */
    private final Map<UUID, BlinkCastState> blinkCasts = new HashMap<>();
    /** Pre-swing verified Shadow Strike token (full-charge + 8-tick gate). */
    private final Map<UUID, PendingShadowStrike> pendingShadowStrikes = new HashMap<>();
    /** Owner UUID -> visible Shadow Marker. */
    private final Map<UUID, ShadowMarker> shadowMarkers = new HashMap<>();
    /** Owner UUID -> 2-tick Snapback recast. */
    private final Map<UUID, SnapbackState> snapbacks = new HashMap<>();
    private final List<JudgementCut> judgementCuts = new ArrayList<>();
    private final List<CutScar> cutScars = new ArrayList<>();

    public PhantomBladeWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    private record PendingShadowStrike(UUID victimId, long expiresTick,
                                       boolean primed, boolean behind, boolean mythic) {
    }

    private static final class BlinkCastState {
        final ServerLevel level;
        final Vec3 castOrigin;
        final UUID targetId;
        final Vec3 forwardFallback;
        final float casterYaw;
        final float casterPitch;
        final boolean mythic;
        int ticksLeft;

        BlinkCastState(ServerLevel level, Vec3 castOrigin, UUID targetId,
                       Vec3 forwardFallback, float casterYaw, float casterPitch,
                       boolean mythic, int ticksLeft) {
            this.level = level;
            this.castOrigin = castOrigin;
            this.targetId = targetId;
            this.forwardFallback = forwardFallback;
            this.casterYaw = casterYaw;
            this.casterPitch = casterPitch;
            this.mythic = mythic;
            this.ticksLeft = ticksLeft;
        }
    }

    private static final class ShadowMarker {
        final ServerLevel level;
        final Vec3 pos;
        final Display.ItemDisplay display;
        final long expiryTick;

        ShadowMarker(ServerLevel level, Vec3 pos, Display.ItemDisplay display, long expiryTick) {
            this.level = level;
            this.pos = pos;
            this.display = display;
            this.expiryTick = expiryTick;
        }
    }

    private static final class SnapbackState {
        final ServerLevel level;
        final Vec3 from;
        final Vec3 markerPos;
        final boolean mythic;
        int ticksLeft;

        SnapbackState(ServerLevel level, Vec3 from, Vec3 markerPos, boolean mythic, int ticksLeft) {
            this.level = level;
            this.from = from;
            this.markerPos = markerPos;
            this.mythic = mythic;
            this.ticksLeft = ticksLeft;
        }
    }

    private static final class JudgementCut {
        final ServerLevel level;
        final UUID owner;
        final Vec3 center;
        final Vec3 dir;
        final boolean mythic;
        int ticksLeft;

        JudgementCut(ServerLevel level, UUID owner, Vec3 center, Vec3 dir,
                     boolean mythic, int ticksLeft) {
            this.level = level;
            this.owner = owner;
            this.center = center;
            this.dir = dir;
            this.mythic = mythic;
            this.ticksLeft = ticksLeft;
        }
    }

    private static final class CutScar {
        final ServerLevel level;
        final UUID owner;
        final Vec3 from;
        final Vec3 to;
        final boolean mythic;
        final long expiryTick;
        final Map<UUID, Long> lastHitTick = new HashMap<>();

        CutScar(ServerLevel level, UUID owner, Vec3 from, Vec3 to, boolean mythic, long expiryTick) {
            this.level = level;
            this.owner = owner;
            this.from = from;
            this.to = to;
            this.mythic = mythic;
            this.expiryTick = expiryTick;
        }
    }

    // ------------------------------------------------------------------
    // Tuning helpers (fallback defaults mirror the polish fragment)
    // ------------------------------------------------------------------

    private static double tuneD(String key, double baseFallback, double mythicFallback, boolean mythic) {
        try {
            if (mythic) {
                int dot = key.lastIndexOf('.');
                String mythicKey = dot >= 0
                        ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                        : "mythic_" + key;
                if (PHANTOM.has(mythicKey)) return PHANTOM.d(mythicKey);
            }
            if (PHANTOM.has(key)) return PHANTOM.d(key);
        } catch (RuntimeException ignored) {
            // Fall through to the compiled default below.
        }
        return mythic ? mythicFallback : baseFallback;
    }

    private static int tuneI(String key, int baseFallback, int mythicFallback, boolean mythic) {
        return (int) Math.round(tuneD(key, baseFallback, mythicFallback, mythic));
    }

    private static String prefix(boolean mythic) {
        return mythic ? "[MYTHIC Phantom Blade] " : "[Phantom Blade] ";
    }

    static float shadowStrikeBonus(boolean mythic) {
        return (float) tuneD("shadow_strike.bonus_damage",
                BASE_SHADOW_STRIKE_BONUS, MYTHIC_SHADOW_STRIKE_BONUS, mythic);
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    public RelicType type() {
        return RelicType.PHANTOM_BLADE;
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        shadowBlinkPress(sp, sl, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        if (sp == null || sl == null || victim == null || !ctx.isAttackableTarget(sp, victim)) {
            pendingShadowStrikes.remove(sp == null ? null : sp.getUUID());
            return false;
        }
        UUID id = sp.getUUID();
        long nowMs = System.currentTimeMillis();
        boolean primed = isPrimedActive(primedBackstab.getOrDefault(id, 0L), nowMs);
        boolean behind = isBehind2D(victim, sp);
        if (!primed && !behind) {
            pendingShadowStrikes.remove(id);
            return false;
        }
        // This callback runs before Player.attack() resets the attack-strength
        // ticker, and RelicManager has already verified the shared 8-tick gate.
        long expiresTick = ctx.serverTick(sl) + 2L;
        pendingShadowStrikes.put(id,
                new PendingShadowStrike(victim.getUUID(), expiresTick, primed, behind, mythic));
        // Report the passive as triggered so the shared 8-tick gate is marked.
        return true;
    }

    @Override
    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                           ServerLevel sl, float baseAmount, boolean mythic) {
        if (attacker == null || victim == null || sl == null || baseAmount <= 0.0f) {
            return baseAmount;
        }
        PendingShadowStrike pending = pendingShadowStrikes.get(attacker.getUUID());
        if (pending == null || !pending.victimId().equals(victim.getUUID())) {
            return baseAmount;
        }
        if (ctx.serverTick(sl) > pending.expiresTick()) {
            return baseAmount;
        }
        if (!pending.primed() && !pending.behind()) {
            return baseAmount;
        }
        float bonus = shadowStrikeBonus(pending.mythic() || mythic);
        if (bonus <= 0.0f) {
            return baseAmount;
        }
        // Pure damage calculation: consumption and VFX happen on the
        // confirmed hit callback so cancelled swings cannot burn the ambush.
        return baseAmount + bonus;
    }

    @Override
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    ItemStack weapon, boolean mythic, float dealtAmount,
                                    RelicWeaponContext context) {
        if (attacker == null || level == null || victim == null) return;
        PendingShadowStrike pending = pendingShadowStrikes.remove(attacker.getUUID());
        if (pending == null) return;
        if (!pending.victimId().equals(victim.getUUID())) return;
        if (ctx.serverTick(level) > pending.expiresTick()) return;
        if (!pending.primed() && !pending.behind()) return;
        if (pending.primed()) {
            primedBackstab.remove(attacker.getUUID());
        }
        float bonus = shadowStrikeBonus(pending.mythic() || mythic);
        if (bonus <= 0.0f) return;
        ctx.recordAbilityHit(attacker, victim, AbilityKillKind.PHANTOM_BACKSTAB);
        level.sendParticles(ParticleTypes.SMOKE,
                victim.getX(), victim.getY() + 1.0, victim.getZ(), 12, 0.3, 0.45, 0.3, 0.04);
        level.sendParticles(ParticleTypes.CRIT,
                victim.getX(), victim.getY() + 1.0, victim.getZ(), 6, 0.25, 0.4, 0.25, 0.1);
        level.playSound(null, victim.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                SoundSource.PLAYERS, 0.9f, 1.2f);
        ctx.sendCombatFeedback(attacker, Component.literal(prefix(pending.mythic() || mythic)
                        + "Shadow Strike! +" + formatOne(bonus))
                .withStyle((pending.mythic() || mythic)
                        ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_PROC);
    }

    @Override
    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || sl == null) return;
        BlinkCastState cast = blinkCasts.get(victim.getUUID());
        boolean casting = cast != null && cast.level == sl;
        boolean hostile = isHostileDamage(victim, source, amount);
        if (shouldCancelBlinkOnDamage(casting, hostile)) {
            blinkCasts.remove(victim.getUUID());
            ctx.clearDisplacementIfOwner(victim.getUUID(), "phantom");
            long configured = tuneI("blink.cast_interrupt_mute_millis", 3000, 3000, cast.mythic);
            long muteMillis = blinkInterruptMuteMillis(true, true, configured);
            ctx.muteAbility(victim, BLINK_MUTE_KEY, muteMillis);
            ctx.sendCombatFeedback(victim, Component.literal(prefix(cast.mythic)
                            + "Blink interrupted — muted " + formatOne(muteMillis / 1000.0) + "s!")
                    .withStyle(ChatFormatting.RED), FEEDBACK_ERROR);
        }
    }

    private boolean isHostileDamage(ServerPlayer victim, DamageSource source, float amount) {
        if (victim == null || source == null || amount <= 0.0f) return false;
        Entity attacker = source.getEntity();
        if (attacker == victim || source.getDirectEntity() == victim) return false;
        if (attacker instanceof LivingEntity living && living != victim
                && ctx.isFriendly(victim, living)) {
            return false;
        }
        return true;
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killer == null || killed == null) return;
        if (ctx.heldRelic(killer) != RelicType.PHANTOM_BLADE) return;
        if (!ctx.canUseRelic(killer)) return;
        if (!(killed instanceof Enemy) && !(killed instanceof Player)) return;
        if (ctx.isFriendly(killer, killed)) return;
        applyKillFlourish(killer, mythic);
    }

    @Override
    public void onDuelElimination(ServerPlayer killer, ServerPlayer victim, boolean mythic) {
        if (killer == null) return;
        if (ctx.heldRelic(killer) != RelicType.PHANTOM_BLADE) return;
        if (!ctx.canUseRelic(killer)) return;
        applyKillFlourish(killer, mythic);
    }

    /** Kill / duel-elimination flourish: Speed I + smoke + partial Blink refund. */
    private void applyKillFlourish(ServerPlayer sp, boolean mythic) {
        int dur = Math.max(1, tuneI("flourish.duration_ticks",
                BASE_FLOURISH_TICKS, MYTHIC_FLOURISH_TICKS, mythic));
        sp.addEffect(new MobEffectInstance(MobEffects.SPEED, dur, 0, false, false, true));
        if (sp.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.SMOKE,
                    sp.getX(), sp.getY() + 0.9, sp.getZ(), 28, 0.45, 0.55, 0.45, 0.06);
            sl.sendParticles(ParticleTypes.LARGE_SMOKE,
                    sp.getX(), sp.getY() + 0.7, sp.getZ(), 12, 0.35, 0.35, 0.35, 0.03);
            sl.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                    SoundSource.PLAYERS, 0.65f, 1.45f);
        }
        double fraction = tuneD("flourish.refund_fraction",
                BASE_FLOURISH_REFUND, MYTHIC_FLOURISH_REFUND, mythic);
        double floorSeconds = tuneD("flourish.refund_floor_seconds",
                FLOURISH_REFUND_FLOOR_SECONDS, FLOURISH_REFUND_FLOOR_SECONDS, mythic);
        String key = RelicType.PHANTOM_BLADE.ability2CooldownKey;
        int remainingSeconds = ctx.relics().getCooldownRemainingSec(sp, key);
        double effective = flourishRefundFraction(remainingSeconds, fraction, floorSeconds);
        if (effective > 0.0) {
            ctx.refundAbilityToFloor(sp, key, fraction, floorSeconds);
        }
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic)
                        + "Kill flourish — " + formatOne(dur / 20.0) + "s Speed I, "
                        + Math.round(fraction * 100.0) + "% Blink refund!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_ABILITY);
    }

    /** Baseline Shadowstep reward (also called by RelicManager's kill pass). */
    public void onShadowstepKill(ServerPlayer sp, boolean mythic) {
        if (sp == null) return;
        if (ctx.heldRelic(sp) != RelicType.PHANTOM_BLADE) return;
        if (!ctx.canUseRelic(sp)) return;
        applyKillFlourish(sp, mythic);
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (sp == null) return "";
        UUID id = sp.getUUID();
        Long primed = primedBackstab.get(id);
        boolean primedActive = isPrimedActive(primed == null ? 0L : primed, System.currentTimeMillis());
        String blink;
        if (ctx.isAbilityMuted(sp, BLINK_MUTE_KEY)) {
            blink = "Blink: MUTED";
        } else if (hasActiveMarker(sp, mythic)) {
            blink = "Snapback: READY (R)";
        } else {
            int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            blink = cd > 0 ? "Blink: " + cd + "s" : "Blink: ready";
        }
        return blink + (primedActive ? " | Ambush: PRIMED" : "");
    }

    private boolean hasActiveMarker(ServerPlayer sp, boolean mythic) {
        ShadowMarker marker = shadowMarkers.get(sp.getUUID());
        if (marker == null) return false;
        if (!(sp.level() instanceof ServerLevel sl) || marker.level != sl) return false;
        return !marker.display.isRemoved() && ctx.serverTick(sl) <= marker.expiryTick;
    }

    @Override
    public boolean isPhasedFromCapture(ServerPlayer sp) {
        if (sp == null) return false;
        UUID id = sp.getUUID();
        return isPhasedForCapture(blinkCasts.containsKey(id), snapbacks.containsKey(id), false);
    }

    @Override
    public void cleanupPlayer(UUID uuid) {
        if (uuid == null) return;
        primedBackstab.remove(uuid);
        pendingShadowStrikes.remove(uuid);
        blinkCasts.remove(uuid);
        snapbacks.remove(uuid);
        ShadowMarker marker = shadowMarkers.remove(uuid);
        if (marker != null) ctx.discardEntity(marker.display);
        judgementCuts.removeIf(j -> j.owner.equals(uuid));
        cutScars.removeIf(c -> c.owner.equals(uuid));
        ctx.cleanupDisplacement(uuid);
    }

    @Override
    public void cleanupOnDeath(UUID uuid) {
        cleanupPlayer(uuid);
    }

    @Override
    public void cleanupOnDisconnect(UUID uuid) {
        cleanupPlayer(uuid);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        for (ShadowMarker marker : shadowMarkers.values()) {
            ctx.discardEntity(marker.display);
        }
        shadowMarkers.clear();
        primedBackstab.clear();
        pendingShadowStrikes.clear();
        blinkCasts.clear();
        snapbacks.clear();
        judgementCuts.clear();
        cutScars.clear();
    }

    @Override
    public void tick(MinecraftServer server) {
        long nowMs = System.currentTimeMillis();
        long nowTick = server.getTickCount();
        primedBackstab.entrySet().removeIf(e -> e.getValue() <= nowMs);
        pendingShadowStrikes.entrySet().removeIf(e -> nowTick > e.getValue().expiresTick());
        tickBlinkCasts(server);
        tickSnapbacks(server);
        tickShadowMarkers(server);
        tickJudgementCuts(server);
        tickCutScars(server);
    }

    // ------------------------------------------------------------------
    // Shadow Blink / Snapback (R)
    // ------------------------------------------------------------------

    private void shadowBlinkPress(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        if (sp == null || sl == null) return;
        UUID id = sp.getUUID();
        if (blinkCasts.containsKey(id) || snapbacks.containsKey(id)) return;

        long nowTick = ctx.serverTick(sl);
        ShadowMarker marker = activeMarker(sp, sl, nowTick);
        if (marker != null) {
            startSnapback(sp, sl, marker, mythic);
            return;
        }

        if (ctx.isAbilityMuted(sp, BLINK_MUTE_KEY)) {
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Shadow Blink muted!")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (ctx.isDisplacementLocked(sp, sl)) {
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }

        String key = RelicType.PHANTOM_BLADE.ability2CooldownKey;
        int cooldown = tuneI("shadow_blink.cooldown_seconds", 8, 7, mythic);
        if (!ctx.tryAbility(sp, key, cooldown)) return;

        double targetRange = tuneD("blink.target_range", 9.0, 10.5, mythic);
        double cone = tuneD("blink.cone_radians", 1.2, 1.2, mythic);
        double forwardRange = tuneD("blink.forward_range", 6.5, 8.0, mythic);
        LivingEntity target = ctx.findAimTarget(sp, targetRange, cone);
        if (target != null && (ctx.isFriendly(sp, target) || !target.isAlive())) target = null;
        Vec3 forwardFallback = forwardBlinkSpot(sp, sl, forwardRange);
        if (target == null && forwardFallback == null) {
            ctx.refundAbility(sp, key, 1.0);
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "No safe blink path.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (!ctx.tryDisplacement(sp, sl, "phantom")) {
            ctx.refundAbility(sp, key, 1.0);
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }

        int castTicks = Math.max(1, tuneI("blink.cast_ticks", 4, 4, mythic));
        BlinkCastState cast = new BlinkCastState(
                sl,
                sp.position(),
                target == null ? null : target.getUUID(),
                forwardFallback,
                sp.getYRot(),
                sp.getXRot(),
                mythic,
                castTicks);
        blinkCasts.put(id, cast);
        emitTelegraph(sp, cast);
        sl.playSound(null, sp.blockPosition(), SoundEvents.WARDEN_LISTENING,
                SoundSource.PLAYERS, 0.45f, 1.45f);
        sl.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_STARE,
                SoundSource.PLAYERS, 0.22f, 1.75f);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic)
                        + "Shadow Blink — channeling...")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_ABILITY);
        if (target instanceof ServerPlayer victim) {
            victim.sendSystemMessage(Component.literal("危 Shadow Blink!")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD), true);
        }
    }

    private ShadowMarker activeMarker(ServerPlayer sp, ServerLevel sl, long nowTick) {
        ShadowMarker marker = shadowMarkers.get(sp.getUUID());
        if (marker == null) return null;
        if (marker.level != sl || marker.display.isRemoved() || nowTick > marker.expiryTick) {
            shadowMarkers.remove(sp.getUUID());
            ctx.discardEntity(marker.display);
            return null;
        }
        return marker;
    }

    private void emitTelegraph(ServerPlayer sp, BlinkCastState cast) {
        ServerLevel sl = cast.level;
        Vec3 dest = cast.forwardFallback;
        if (cast.targetId != null) {
            LivingEntity target = findTargetById(sl, cast.targetId);
            if (target != null && target.isAlive()) {
                double offset = tuneD("blink.behind_offset", 1.3, 1.3, cast.mythic);
                Vec3 fwd = forwardVec2D(target.getYRot());
                dest = new Vec3(target.getX() - fwd.x * offset,
                        target.getY(), target.getZ() - fwd.z * offset);
            }
        }
        if (dest == null) {
            Vec3 fwd = forwardVec2D(sp.getYRot());
            dest = sp.position().add(fwd.x, 0.0, fwd.z);
        }
        Vec3 from = sp.getEyePosition();
        Vec3 to = dest.add(0, Math.max(0.8, sp.getEyeHeight() * 0.6), 0);
        ctx.beam(sl, from, to, ParticleTypes.END_ROD, ParticleTypes.PORTAL);
        sl.sendParticles(ParticleTypes.END_ROD,
                sp.getX(), sp.getY() + 1.0, sp.getZ(), 4, 0.22, 0.32, 0.22, 0.01);
        sl.sendParticles(ParticleTypes.ENCHANT,
                sp.getX(), sp.getY() + 0.9, sp.getZ(), 3, 0.18, 0.28, 0.18, 0.02);
    }

    private void tickBlinkCasts(MinecraftServer server) {
        if (blinkCasts.isEmpty()) return;
        List<Map.Entry<UUID, BlinkCastState>> snapshot = new ArrayList<>(blinkCasts.entrySet());
        for (Map.Entry<UUID, BlinkCastState> entry : snapshot) {
            UUID id = entry.getKey();
            BlinkCastState cast = entry.getValue();
            if (blinkCasts.get(id) != cast) continue;
            ServerPlayer sp = cast.level.getServer() == null ? null
                    : cast.level.getServer().getPlayerList().getPlayer(id);
            if (sp == null) {
                blinkCasts.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                continue;
            }
            if (sp.isDeadOrDying() || sp.isSpectator()) {
                blinkCasts.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                continue;
            }
            if (sp.level() != cast.level) {
                blinkCasts.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
                ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic)
                                + "Blink cancelled — dimension changed.")
                        .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
                continue;
            }
            if (ctx.heldRelic(sp) != RelicType.PHANTOM_BLADE) {
                blinkCasts.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
                ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic)
                                + "Blink cancelled — weapon swapped.")
                        .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
                continue;
            }
            if (cast.ticksLeft > 1) {
                cast.ticksLeft--;
                emitTelegraph(sp, cast);
                continue;
            }
            blinkCasts.remove(id);
            resolveBlink(sp, cast);
        }
    }

    private void resolveBlink(ServerPlayer sp, BlinkCastState cast) {
        ServerLevel sl = cast.level;
        LivingEntity target = findTargetById(sl, cast.targetId);
        if (target != null && (!target.isAlive() || ctx.isFriendly(sp, target))) target = null;
        if (target != null && !ctx.hasLineOfSight(sl, sp.getEyePosition(), target.getEyePosition())) {
            target = null;
        }
        if (target != null) {
            resolveTargetArrival(sp, cast, target);
            return;
        }
        resolveForwardBlink(sp, cast);
    }

    private void resolveTargetArrival(ServerPlayer sp, BlinkCastState cast, LivingEntity target) {
        ServerLevel sl = cast.level;
        double offset = tuneD("blink.behind_offset", 1.3, 1.3, cast.mythic);
        Vec3 dest = findBehindSpot(sp, sl, target, offset);
        if (dest == null) {
            ctx.clearDisplacementIfOwner(sp.getUUID(), "phantom");
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic) + "No safe blink spot.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            ctx.clearDisplacementIfOwner(sp.getUUID(), "phantom");
            refuseSanctuary(sp, cast.mythic);
            return;
        }

        float yaw = yawToward(dest, target.position());
        ctx.grantGrimExemption(sp, tuneI("blink.grim_exemption_millis", 1000, 1000, cast.mythic));
        ctx.markDisplacement(sp, sl, "phantom");
        ctx.teleport(sp, sl, dest, yaw, 0.0f);
        spawnBlinkParticles(sl, cast.castOrigin, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.9f, 1.25f);
        long primedMillis = tuneI("shadow_strike.primed_millis", 1500, 1500, cast.mythic);
        primedBackstab.put(sp.getUUID(), System.currentTimeMillis() + Math.max(0L, primedMillis));
        placeShadowMarker(sp, sl, cast.castOrigin, cast.mythic);
        if (cast.mythic) scheduleJudgementCut(sp, sl, target, dest, cast.mythic);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic)
                        + "Shadow Blink — backstab primed!")
                .withStyle(cast.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_ABILITY);
    }

    private void resolveForwardBlink(ServerPlayer sp, BlinkCastState cast) {
        ServerLevel sl = cast.level;
        Vec3 dest = cast.forwardFallback;
        double forwardRange = tuneD("blink.forward_range", 6.5, 8.0, cast.mythic);
        if (dest == null || !ctx.isSafeBlinkSpot(sp, sl, dest)) {
            dest = forwardBlinkSpot(sp, sl, forwardRange);
        }
        if (dest == null) {
            ctx.clearDisplacementIfOwner(sp.getUUID(), "phantom");
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic) + "No safe blink path.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            ctx.clearDisplacementIfOwner(sp.getUUID(), "phantom");
            refuseSanctuary(sp, cast.mythic);
            return;
        }
        ctx.grantGrimExemption(sp, tuneI("blink.grim_exemption_millis", 1000, 1000, cast.mythic));
        ctx.markDisplacement(sp, sl, "phantom");
        ctx.teleport(sp, sl, dest, cast.casterYaw, cast.casterPitch);
        spawnBlinkParticles(sl, cast.castOrigin, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.9f, 1.4f);
        long primedMillis = tuneI("shadow_strike.primed_millis", 1500, 1500, cast.mythic);
        primedBackstab.put(sp.getUUID(), System.currentTimeMillis() + Math.max(0L, primedMillis));
        placeShadowMarker(sp, sl, cast.castOrigin, cast.mythic);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic) + "Shadow Blink!")
                .withStyle(cast.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_ABILITY);
    }

    private void refuseSanctuary(ServerPlayer sp, boolean mythic) {
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Shadow warded!")
                .withStyle(ChatFormatting.GOLD), FEEDBACK_ERROR);
        int penalty = tuneI("blink.sanctuary_penalty_seconds", 2, 2, mythic);
        if (penalty > 0) {
            ctx.addCooldownPenalty(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, penalty);
        }
    }

    private void spawnBlinkParticles(ServerLevel sl, Vec3 from, Vec3 to) {
        sl.sendParticles(ParticleTypes.PORTAL,
                from.x, from.y + 1.0, from.z, 18, 0.3, 0.45, 0.3, 0.16);
        sl.sendParticles(ParticleTypes.PORTAL,
                to.x, to.y + 1.0, to.z, 18, 0.3, 0.45, 0.3, 0.16);
        sl.sendParticles(ParticleTypes.LARGE_SMOKE,
                to.x, to.y + 0.8, to.z, 10, 0.4, 0.3, 0.4, 0.02);
        ctx.beam(sl, from.add(0, 1.0, 0), to.add(0, 1.0, 0),
                ParticleTypes.PORTAL, ParticleTypes.END_ROD);
    }

    private Vec3 findBehindSpot(ServerPlayer sp, ServerLevel sl, LivingEntity target, double offset) {
        Vec3 fwd = forwardVec2D(target.getYRot());
        Vec3 base = new Vec3(target.getX() - fwd.x * offset, target.getY(), target.getZ() - fwd.z * offset);
        for (Vec3 cand : new Vec3[]{base, base.add(0, 1.0, 0), base.add(0, 0.5, 0)}) {
            if (ctx.isSafeBlinkSpot(sp, sl, cand)) return cand;
        }
        return null;
    }

    private Vec3 forwardBlinkSpot(ServerPlayer sp, ServerLevel sl, double range) {
        Vec3 eyeStart = sp.getEyePosition();
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) return null;
        look = look.normalize();
        BlockHitResult hit = sl.clip(new ClipContext(eyeStart, eyeStart.add(look.scale(range)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
        double maxDist = hit.getType() == HitResult.Type.MISS
                ? range
                : Math.max(0.0, eyeStart.distanceTo(hit.getLocation()) - 0.55);
        double top = Math.min(range, maxDist);
        for (double d = top; d >= 0.999; d -= 0.5) {
            Vec3 r = eyeStart.add(look.scale(d));
            Vec3[] candidates = {
                    new Vec3(r.x, r.y - sp.getEyeHeight(), r.z),
                    r,
                    new Vec3(r.x, Math.ceil(r.y - sp.getEyeHeight()), r.z)
            };
            for (Vec3 cand : candidates) {
                if (cand.distanceToSqr(sp.position()) < 0.25) continue;
                if (!ctx.isSafeBlinkSpot(sp, sl, cand)) continue;
                if (!ctx.hasLineOfSight(sl, eyeStart, cand.add(0, sp.getEyeHeight() * 0.6, 0))) continue;
                return cand;
            }
        }
        return null;
    }

    private LivingEntity findTargetById(ServerLevel sl, UUID id) {
        if (id == null) return null;
        Entity entity = sl.getEntityInAnyDimension(id);
        if (entity instanceof LivingEntity living && living.level() == sl) return living;
        return null;
    }

    // ------------------------------------------------------------------
    // Shadow Marker / Safe Snapback
    // ------------------------------------------------------------------

    private void placeShadowMarker(ServerPlayer sp, ServerLevel sl, Vec3 origin, boolean mythic) {
        ShadowMarker old = shadowMarkers.remove(sp.getUUID());
        if (old != null) ctx.discardEntity(old.display);
        int ticks = Math.max(1, tuneI("snapback.marker_ticks", 80, 80, mythic));
        ItemStack icon = new ItemStack(mythic
                ? RelicboundItems.MYTHIC_PHANTOM_BLADE : RelicboundItems.PHANTOM_BLADE);
        Display.ItemDisplay display = ctx.spawnDisplay(sl, sp.getUUID(), icon,
                origin.add(0, 1.0, 0), 0.75f,
                new Quaternionf().rotateX((float) Math.PI));
        shadowMarkers.put(sp.getUUID(), new ShadowMarker(
                sl, origin, display, ctx.serverTick(sl) + ticks));
    }

    private void startSnapback(ServerPlayer sp, ServerLevel sl, ShadowMarker marker, boolean mythic) {
        if (ctx.isAbilityMuted(sp, BLINK_MUTE_KEY)) {
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Shadow Blink muted!")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (!ctx.tryDisplacement(sp, sl, "phantom")) {
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        shadowMarkers.remove(sp.getUUID());
        ctx.discardEntity(marker.display);
        int ticks = Math.max(1, tuneI("snapback.recast_ticks", 2, 2, mythic));
        snapbacks.put(sp.getUUID(), new SnapbackState(
                sl, sp.position(), marker.pos, mythic, ticks));
        ctx.beam(sl, sp.position().add(0, 1.0, 0), marker.pos.add(0, 1.0, 0),
                ParticleTypes.PORTAL, ParticleTypes.END_ROD);
        sl.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                SoundSource.PLAYERS, 0.55f, 1.55f);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Snapback...")
                .withStyle(ChatFormatting.DARK_PURPLE), FEEDBACK_ABILITY);
    }

    private void tickSnapbacks(MinecraftServer server) {
        if (snapbacks.isEmpty()) return;
        List<Map.Entry<UUID, SnapbackState>> snapshot = new ArrayList<>(snapbacks.entrySet());
        for (Map.Entry<UUID, SnapbackState> entry : snapshot) {
            UUID id = entry.getKey();
            SnapbackState state = entry.getValue();
            if (snapbacks.get(id) != state) continue;
            ServerPlayer sp = state.level.getServer() == null ? null
                    : state.level.getServer().getPlayerList().getPlayer(id);
            if (sp == null || sp.isDeadOrDying() || sp.isSpectator() || sp.level() != state.level) {
                snapbacks.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                continue;
            }
            if (ctx.heldRelic(sp) != RelicType.PHANTOM_BLADE) {
                snapbacks.remove(id);
                ctx.clearDisplacementIfOwner(id, "phantom");
                ctx.sendCombatFeedback(sp, Component.literal(prefix(state.mythic)
                                + "Snapback cancelled — weapon swapped.")
                        .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
                continue;
            }
            if (--state.ticksLeft > 0) {
                ctx.beam(state.level, sp.position().add(0, 1.0, 0),
                        state.markerPos.add(0, 1.0, 0), ParticleTypes.PORTAL, ParticleTypes.SMOKE);
                continue;
            }
            snapbacks.remove(id);
            resolveSnapback(sp, state);
        }
    }

    private Vec3 findSafeSnapbackSpot(ServerPlayer sp, ServerLevel sl, Vec3 base) {
        if (ctx.isSafeBlinkSpot(sp, sl, base)) return base;
        double[] radii = {0.6, 1.0};
        for (double radius : radii) {
            for (double dy : new double[]{0.0, 0.5, 1.0}) {
                for (int i = 0; i < 8; i++) {
                    double angle = Math.PI * 2.0 * i / 8.0;
                    Vec3 cand = base.add(Math.cos(angle) * radius, dy, Math.sin(angle) * radius);
                    if (ctx.isSafeBlinkSpot(sp, sl, cand)) return cand;
                }
            }
        }
        return null;
    }

    private void resolveSnapback(ServerPlayer sp, SnapbackState state) {
        ServerLevel sl = state.level;
        UUID ownerId = sp.getUUID();
        primedBackstab.remove(ownerId);
        Vec3 dest = findSafeSnapbackSpot(sp, sl, state.markerPos);
        if (dest == null) {
            ctx.clearDisplacementIfOwner(ownerId, "phantom");
            ctx.sendCombatFeedback(sp, Component.literal(prefix(state.mythic)
                            + "Snapback blocked — no safe ground!")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            ctx.clearDisplacementIfOwner(ownerId, "phantom");
            refuseSanctuary(sp, state.mythic);
            return;
        }
        ctx.grantGrimExemption(sp, tuneI("snapback.grim_exemption_millis", 1000, 1000, state.mythic));
        ctx.markDisplacement(sp, sl, "phantom");
        ctx.teleport(sp, sl, dest, sp.getYRot(), sp.getXRot());
        spawnBlinkParticles(sl, state.from, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.75f, 1.6f);
        if (state.mythic) {
            int ticks = Math.max(1, tuneI("snapback.cut_scar_ticks", 60, 60, state.mythic));
            cutScars.add(new CutScar(sl, ownerId, state.from, dest, state.mythic,
                    ctx.serverTick(sl) + ticks));
        }
        ctx.sendCombatFeedback(sp, Component.literal(prefix(state.mythic) + "Snapback!")
                .withStyle(state.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE),
                FEEDBACK_ABILITY);
    }

    // ------------------------------------------------------------------
    // Shadow Marker upkeep
    // ------------------------------------------------------------------

    private void tickShadowMarkers(MinecraftServer server) {
        if (shadowMarkers.isEmpty()) return;
        long now = server.getTickCount();
        Iterator<Map.Entry<UUID, ShadowMarker>> it = shadowMarkers.entrySet().iterator();
        while (it.hasNext()) {
            ShadowMarker marker = it.next().getValue();
            if (marker.display.isRemoved() || now > marker.expiryTick) {
                ctx.discardEntity(marker.display);
                it.remove();
                continue;
            }
            marker.level.sendParticles(ParticleTypes.PORTAL,
                    marker.pos.x, marker.pos.y + 1.0, marker.pos.z, 3, 0.12, 0.2, 0.12, 0.02);
            marker.level.sendParticles(ParticleTypes.END_ROD,
                    marker.pos.x, marker.pos.y + 1.0, marker.pos.z, 1, 0.06, 0.12, 0.06, 0.0);
        }
    }

    // ------------------------------------------------------------------
    // Mythic: Judgement Slash / Cut Scar
    // ------------------------------------------------------------------

    private void scheduleJudgementCut(ServerPlayer sp, ServerLevel sl,
                                      LivingEntity target, Vec3 arrival, boolean mythic) {
        Vec3 dir = target.position().subtract(arrival);
        dir = new Vec3(dir.x, 0.0, dir.z);
        if (dir.lengthSqr() < 1.0E-6) {
            Vec3 fwd = forwardVec2D(target.getYRot());
            dir = new Vec3(fwd.x, 0.0, fwd.z);
        }
        dir = dir.normalize();
        int delay = Math.max(1, tuneI("judgement_slash.delay_ticks", 6, 6, mythic));
        judgementCuts.add(new JudgementCut(sl, sp.getUUID(), target.position().add(0, 1.0, 0),
                dir, mythic, delay));
    }

    private void tickJudgementCuts(MinecraftServer server) {
        if (judgementCuts.isEmpty()) return;
        List<JudgementCut> snapshot = new ArrayList<>(judgementCuts);
        for (JudgementCut cut : snapshot) {
            if (!judgementCuts.contains(cut)) continue;
            ServerPlayer owner = server.getPlayerList().getPlayer(cut.owner);
            if (owner == null || owner.isDeadOrDying() || owner.isSpectator() || owner.level() != cut.level) {
                judgementCuts.remove(cut);
                continue;
            }
            if (--cut.ticksLeft > 0) continue;
            judgementCuts.remove(cut);
            resolveJudgementCut(owner, cut);
        }
    }

    private void resolveJudgementCut(ServerPlayer owner, JudgementCut cut) {
        ServerLevel sl = cut.level;
        double radius = tuneD("judgement_slash.radius", 2.5, 2.5, cut.mythic);
        double arcDegrees = tuneD("judgement_slash.arc_degrees", 120.0, 120.0, cut.mythic);
        float damage = (float) tuneD("judgement_slash.damage", 4.0, 4.0, cut.mythic);
        double halfArc = Math.toRadians(arcDegrees * 0.5);
        double minDot = Math.cos(halfArc);
        Vec3 perp = new Vec3(-cut.dir.z, 0.0, cut.dir.x);

        AABB box = new AABB(
                cut.center.x - radius, cut.center.y - 2.5, cut.center.z - radius,
                cut.center.x + radius, cut.center.y + 2.5, cut.center.z + radius);
        boolean any = false;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> ctx.isAttackableTarget(owner, e))) {
            Vec3 to = e.position().subtract(cut.center);
            to = new Vec3(to.x, 0.0, to.z);
            if (to.lengthSqr() > radius * radius) continue;
            if (to.lengthSqr() > 1.0E-6 && cut.dir.dot(to.normalize()) < minDot) continue;
            if (!ctx.hasLineOfSight(sl, owner.getEyePosition(), e.getEyePosition())) continue;
            boolean landed = ctx.dealArmorPiercing(owner, sl, e, damage, true);
            if (landed) {
                any = true;
                ctx.recordAbilityHit(owner, e, AbilityKillKind.PHANTOM_BACKSTAB);
            }
            sl.sendParticles(ParticleTypes.SWEEP_ATTACK,
                    e.getX(), e.getY() + 1.0, e.getZ(), 1, 0.0, 0.0, 0.0, 0.0);
            sl.sendParticles(ParticleTypes.CRIT,
                    e.getX(), e.getY() + 1.0, e.getZ(), 12, 0.3, 0.45, 0.3, 0.1);
        }

        int steps = 18;
        for (int i = 0; i <= steps; i++) {
            double a = -halfArc + (2.0 * halfArc) * (i / (double) steps);
            Vec3 point = cut.center
                    .add(cut.dir.scale(Math.cos(a) * radius))
                    .add(perp.scale(Math.sin(a) * radius));
            sl.sendParticles(ParticleTypes.END_ROD, point.x, point.y, point.z,
                    1, 0.02, 0.04, 0.02, 0.0);
            if (i % 2 == 0) {
                sl.sendParticles(ParticleTypes.SWEEP_ATTACK, point.x, point.y, point.z,
                        1, 0.0, 0.0, 0.0, 0.0);
            }
        }
        sl.playSound(null, cut.center.x, cut.center.y, cut.center.z,
                SoundEvents.PLAYER_ATTACK_SWEEP, SoundSource.PLAYERS, 1.0f, 1.25f);
        ctx.sendCombatFeedback(owner, Component.literal(prefix(cut.mythic)
                        + (any ? "Judgement Slash!" : "Judgement Slash — no target"))
                .withStyle(ChatFormatting.LIGHT_PURPLE),
                any ? FEEDBACK_ABILITY : FEEDBACK_ERROR);
    }

    private void tickCutScars(MinecraftServer server) {
        if (cutScars.isEmpty()) return;
        long now = server.getTickCount();
        Iterator<CutScar> it = cutScars.iterator();
        while (it.hasNext()) {
            CutScar scar = it.next();
            if (now > scar.expiryTick) {
                it.remove();
                continue;
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(scar.owner);
            if (owner == null || owner.isDeadOrDying() || owner.isSpectator() || owner.level() != scar.level) continue;

            double width = tuneD("snapback.cut_scar_width", 1.0, 1.0, scar.mythic);
            double halfWidth = Math.max(0.1, width * 0.5);
            int steps = Math.max(1, (int) Math.ceil(scar.from.distanceTo(scar.to) * 2.0));
            for (int i = 0; i <= steps; i++) {
                Vec3 p = scar.from.lerp(scar.to, i / (double) steps);
                scar.level.sendParticles(ParticleTypes.SMOKE,
                        p.x, p.y + 0.15, p.z, 1, 0.04, 0.02, 0.04, 0.0);
                if (i % 2 == 0) {
                    scar.level.sendParticles(ParticleTypes.ENCHANTED_HIT,
                            p.x, p.y + 0.25, p.z, 1, 0.04, 0.04, 0.04, 0.0);
                }
            }

            double minX = Math.min(scar.from.x, scar.to.x) - halfWidth;
            double maxX = Math.max(scar.from.x, scar.to.x) + halfWidth;
            double minZ = Math.min(scar.from.z, scar.to.z) - halfWidth;
            double maxZ = Math.max(scar.from.z, scar.to.z) + halfWidth;
            double minY = Math.min(scar.from.y, scar.to.y) - 1.5;
            double maxY = Math.max(scar.from.y, scar.to.y) + 2.5;
            AABB box = new AABB(minX, minY, minZ, maxX, maxY, maxZ);
            long interval = Math.max(1, tuneI("snapback.cut_scar_tick_interval", 10, 10, scar.mythic));
            float damage = (float) tuneD("snapback.cut_scar_damage", 1.0, 1.0, scar.mythic);
            for (LivingEntity e : scar.level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> ctx.isAttackableTarget(owner, e))) {
                if (distanceToSegment2D(e.position(), scar.from, scar.to) > halfWidth) continue;
                if (!ctx.hasLineOfSight(scar.level, owner.getEyePosition(), e.getEyePosition())) continue;
                Long last = scar.lastHitTick.get(e.getUUID());
                if (last != null && now - last < interval) continue;
                scar.lastHitTick.put(e.getUUID(), now);
                ctx.recordAbilityHit(owner, e, AbilityKillKind.PHANTOM_BACKSTAB);
                ctx.dealArmorPiercing(owner, scar.level, e, damage, true);
                scar.level.sendParticles(ParticleTypes.CRIT,
                        e.getX(), e.getY() + 1.0, e.getZ(), 6, 0.2, 0.35, 0.2, 0.05);
            }
        }
    }

    // ------------------------------------------------------------------
    // Pure geometry / decision helpers (unit-tested without a server)
    // ------------------------------------------------------------------

    static double[] forward2D(float yawDegrees) {
        double rad = Math.toRadians(yawDegrees);
        return new double[]{-Math.sin(rad), Math.cos(rad)};
    }

    private static Vec3 forwardVec2D(float yawDegrees) {
        double[] f = forward2D(yawDegrees);
        return new Vec3(f[0], 0.0, f[1]);
    }

    static double rearArcDotThreshold() {
        return REAR_ARC_DOT;
    }

    static double attackerFacingDotThreshold() {
        return ATTACKER_FACING_DOT;
    }

    static boolean isBehind2DWithThresholds(float victimYawDeg,
                                            double toAttackerX, double toAttackerZ,
                                            float attackerYawDeg,
                                            double toVictimX, double toVictimZ,
                                            double rearArcDot, double attackerFacingDot) {
        double attackerLen = Math.sqrt(toAttackerX * toAttackerX + toAttackerZ * toAttackerZ);
        double victimLen = Math.sqrt(toVictimX * toVictimX + toVictimZ * toVictimZ);
        if (attackerLen < 1.0E-6 || victimLen < 1.0E-6) return false;
        double[] victimForward = forward2D(victimYawDeg);
        double[] attackerForward = forward2D(attackerYawDeg);
        double victimDot = (victimForward[0] * toAttackerX + victimForward[1] * toAttackerZ) / attackerLen;
        double attackerDot = (attackerForward[0] * toVictimX + attackerForward[1] * toVictimZ) / victimLen;
        return victimDot <= rearArcDot && attackerDot > attackerFacingDot;
    }

    static boolean isBehind2D(float victimYawDeg,
                              double toAttackerX, double toAttackerZ,
                              float attackerYawDeg,
                              double toVictimX, double toVictimZ) {
        return isBehind2DWithThresholds(victimYawDeg, toAttackerX, toAttackerZ,
                attackerYawDeg, toVictimX, toVictimZ, REAR_ARC_DOT, ATTACKER_FACING_DOT);
    }

    /** Pitch is deliberately discarded: looking up/down must never change the rear arc. */
    static boolean isBehind2D(float victimYawDeg, float victimPitchDeg,
                              double toAttackerX, double toAttackerZ,
                              float attackerYawDeg, float attackerPitchDeg,
                              double toVictimX, double toVictimZ) {
        return isBehind2D(victimYawDeg, toAttackerX, toAttackerZ,
                attackerYawDeg, toVictimX, toVictimZ);
    }

    private boolean isBehind2D(LivingEntity victim, ServerPlayer attacker) {
        double toAttackerX = attacker.getX() - victim.getX();
        double toAttackerZ = attacker.getZ() - victim.getZ();
        double toVictimX = victim.getX() - attacker.getX();
        double toVictimZ = victim.getZ() - attacker.getZ();
        double rearDot = tuneD("shadow_strike.rear_arc_dot",
                REAR_ARC_DOT, REAR_ARC_DOT, false);
        double facingDot = tuneD("shadow_strike.attacker_facing_dot",
                ATTACKER_FACING_DOT, ATTACKER_FACING_DOT, false);
        return isBehind2DWithThresholds(victim.getYRot(), toAttackerX, toAttackerZ,
                attacker.getYRot(), toVictimX, toVictimZ, rearDot, facingDot);
    }

    static boolean isPrimedActive(long primedUntilMillis, long nowMillis) {
        return primedUntilMillis > nowMillis;
    }

    static long refundExpiryWithFloor(long untilMillis, long nowMillis,
                                      double fraction, double floorSecs) {
        if (untilMillis <= nowMillis) return untilMillis;
        long refunded = CooldownMath.refund(untilMillis, nowMillis, fraction);
        long floorAt = nowMillis + (long) (Math.max(0.0, floorSecs) * 1000.0);
        return Math.max(refunded, floorAt);
    }

    /**
     * Fraction of the remaining cooldown to refund so the result never drops
     * below {@code floorSeconds}. Returns 0 when the cooldown is already near
     * the floor or expired.
     */
    static double flourishRefundFraction(int remainingSeconds, double refundFraction, double floorSeconds) {
        if (remainingSeconds <= 0) return 0.0;
        double remaining = remainingSeconds;
        double clamped = Math.max(0.0, Math.min(1.0, refundFraction));
        double floor = Math.max(0.0, floorSeconds);
        double target = Math.max(floor, remaining * (1.0 - clamped));
        if (target >= remaining) return 0.0;
        return 1.0 - target / remaining;
    }

    static boolean shouldCancelBlinkOnDamage(boolean casting, boolean hostileDamage) {
        return casting && hostileDamage;
    }

    static long blinkInterruptMuteMillis(boolean casting, boolean hostileDamage,
                                         long configuredMillis) {
        return shouldCancelBlinkOnDamage(casting, hostileDamage)
                ? Math.max(0L, configuredMillis) : 0L;
    }

    static boolean shouldRefuseBlinkForSanctuary(boolean insideHostileSanctuary) {
        return insideHostileSanctuary;
    }

    /** Blink windup and pending Snapback phase the player; post-kill Speed does not. */
    static boolean isPhasedForCapture(boolean blinkCasting, boolean snapbackPending,
                                      boolean flickerActive) {
        return blinkCasting || snapbackPending;
    }

    private static float yawToward(Vec3 from, Vec3 to) {
        Vec3 delta = to.subtract(from);
        if (delta.x * delta.x + delta.z * delta.z < 1.0E-6) return 0.0f;
        return (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
    }

    private static double distanceToSegment2D(Vec3 p, Vec3 a, Vec3 b) {
        double abx = b.x - a.x;
        double abz = b.z - a.z;
        double apx = p.x - a.x;
        double apz = p.z - a.z;
        double lenSqr = abx * abx + abz * abz;
        double t = lenSqr < 1.0E-9 ? 0.0 : Math.max(0.0, Math.min(1.0, (apx * abx + apz * abz) / lenSqr));
        double cx = a.x + abx * t;
        double cz = a.z + abz * t;
        double dx = p.x - cx;
        double dz = p.z - cz;
        return Math.sqrt(dx * dx + dz * dz);
    }

    private static long tickOf(ServerPlayer sp) {
        if (sp == null) return 0L;
        MinecraftServer server = sp.level().getServer();
        return server != null ? server.getTickCount() : sp.level().getGameTime();
    }

    private static String formatOne(double value) {
        double rounded = Math.round(value * 10.0) / 10.0;
        if (rounded == Math.rint(rounded)) return Long.toString((long) rounded);
        return Double.toString(rounded);
    }
}
