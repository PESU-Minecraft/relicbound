package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.CooldownMath;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicPersonality.AbilityKillKind;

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
 * Phantom Blade ("Yamato"): 2D-yaw ambush passive, Focus/Sever, Shadow Blink
 * telegraph with turn-out counterplay, Shadow Marker Snapback, Flicker on
 * kill/duel elimination, and the Mythic Judgement/Perfect Cut.
 */
public final class PhantomBladeWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View PHANTOM = RelicTuning.w("phantom_blade");

    private static final String BLINK_MUTE_KEY = "phantom_blink";
    private static final float REAR_ARC_DOT = -0.57f;
    private static final float ATTACKER_FACING_DOT = 0.5f;
    private static final float TURN_OUT_YAW_DEGREES = 135.0f;

    private final RelicWeaponContext ctx;

    /** Player UUID -> wall-clock millis until the next hit counts as primed. */
    private final Map<UUID, Long> primedBackstab = new HashMap<>();
    /** Victim UUID -> wall-clock millis while a turn-out punish is available. */
    private final Map<UUID, Long> turnOutPunish = new HashMap<>();
    /** Player UUID -> Focus stacks + last combat tick. */
    private final Map<UUID, FocusState> focuses = new HashMap<>();
    /** Attacker UUID -> (victim UUID -> Sever expiry millis). */
    private final Map<UUID, Map<UUID, Long>> severMarks = new HashMap<>();
    /** Caster UUID -> in-flight 5-tick Blink telegraph. */
    private final Map<UUID, BlinkCastState> blinkCasts = new HashMap<>();
    /** Owner UUID -> visible Shadow Marker. */
    private final Map<UUID, ShadowMarker> shadowMarkers = new HashMap<>();
    /** Owner UUID -> 2-tick Snapback recast. */
    private final Map<UUID, SnapbackState> snapbacks = new HashMap<>();
    /** Player UUID -> server tick until which materialise locks attacks/actions. */
    private final Map<UUID, Long> materialiseUntil = new HashMap<>();
    /** Player UUID -> server tick until which Flicker is active. */
    private final Map<UUID, Long> flickerUntil = new HashMap<>();
    private final List<JudgementCut> judgementCuts = new ArrayList<>();
    private final List<CutScar> cutScars = new ArrayList<>();

    public PhantomBladeWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    private static final class FocusState {
        int stacks;
        long lastCombatTick;

        FocusState(int stacks, long lastCombatTick) {
            this.stacks = stacks;
            this.lastCombatTick = lastCombatTick;
        }
    }

    private static final class BlinkCastState {
        final ServerLevel level;
        final Vec3 castOrigin;
        final UUID targetId;
        final float targetStartYaw;
        final Vec3 targetStartPos;
        final Vec3 forwardFallback;
        final float casterYaw;
        final float casterPitch;
        final boolean mythic;
        int ticksLeft;

        BlinkCastState(ServerLevel level, Vec3 castOrigin, UUID targetId,
                       float targetStartYaw, Vec3 targetStartPos,
                       Vec3 forwardFallback, float casterYaw, float casterPitch,
                       boolean mythic, int ticksLeft) {
            this.level = level;
            this.castOrigin = castOrigin;
            this.targetId = targetId;
            this.targetStartYaw = targetStartYaw;
            this.targetStartPos = targetStartPos;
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
        final boolean perfect;
        int ticksLeft;

        JudgementCut(ServerLevel level, UUID owner, Vec3 center, Vec3 dir,
                     boolean mythic, boolean perfect, int ticksLeft) {
            this.level = level;
            this.owner = owner;
            this.center = center;
            this.dir = dir;
            this.mythic = mythic;
            this.perfect = perfect;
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
    // Tuning helpers (fallback defaults mirror the tuning fragment)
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
        if (sp == null || sl == null || victim == null || !victim.isAlive()) return false;
        long now = System.currentTimeMillis();
        long tick = ctx.serverTick(sl);
        touchFocusCombat(sp, tick);

        boolean bonusLanded = false;

        // Focus 3-stack burst: any charged melee hit consumes all 3 stacks.
        int maxFocus = tuneI("focus.max_stacks", 3, 3, mythic);
        FocusState fs = focuses.get(sp.getUUID());
        if (fs != null && shouldConsumeFocus(fs.stacks, maxFocus)) {
            float dmg = (float) tuneD("focus.consume_damage", 3.5, 4.5, mythic);
            boolean landed = ctx.dealArmorPiercing(sp, sl, victim, dmg, true);
            bonusLanded |= landed;
            victim.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                    tuneI("focus.consume_slowness_ticks", 8, 8, mythic),
                    0, false, false, true));
            focuses.remove(sp.getUUID());
            sl.sendParticles(ParticleTypes.CRIT,
                    victim.getX(), victim.getY() + 1.0, victim.getZ(), 14, 0.3, 0.5, 0.3, 0.1);
            sl.playSound(null, victim.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                    SoundSource.PLAYERS, 0.9f, 1.35f);
            sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                            + "Focused Strike! +" + formatOne(dmg) + " AP + Slowness")
                    .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
        }

        // Sever: next melee hit on a marked target consumes the mark for +2 AP.
        if (consumeSever(sp.getUUID(), victim.getUUID(), now)) {
            float severDmg = (float) tuneD("sever.bonus_damage", 2.0, 2.0, mythic);
            boolean landed = ctx.dealArmorPiercing(sp, sl, victim, severDmg, true);
            bonusLanded |= landed;
            sl.sendParticles(ParticleTypes.SWEEP_ATTACK,
                    victim.getX(), victim.getY() + 1.1, victim.getZ(), 1, 0.0, 0.0, 0.0, 0.0);
            sl.sendParticles(ParticleTypes.ENCHANTED_HIT,
                    victim.getX(), victim.getY() + 1.0, victim.getZ(), 10, 0.25, 0.4, 0.25, 0.08);
            sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                            + "Sever! +" + formatOne(severDmg) + " AP")
                    .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
        }

        // Ambush: behind-hit (2D yaw + attacker facing) or primed post-blink hit.
        Long primedUntil = primedBackstab.get(sp.getUUID());
        boolean primedActive = primedUntil != null && primedUntil > now;
        boolean isBehind = isBehind2D(victim, sp);
        if (isBehind || primedActive) {
            if (primedActive) primedBackstab.remove(sp.getUUID());
            if (applyAmbush(sp, sl, victim, mythic, now, tick)) bonusLanded = true;
        }

        // Turn-out punish window: hit the victim who just turned out against Blink.
        Long turnUntil = turnOutPunish.get(victim.getUUID());
        if (turnUntil != null) {
            if (turnUntil > now) {
                turnOutPunish.remove(victim.getUUID());
                grantFocus(sp, tick, mythic);
                sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                                + "Read the turn-out! +1 Focus")
                        .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
            } else {
                turnOutPunish.remove(victim.getUUID());
            }
        }

        return bonusLanded;
    }

    private boolean applyAmbush(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                boolean mythic, long now, long tick) {
        float dmg = (float) tuneD("passive.behind_bonus_damage", 3.0, 4.0, mythic);
        boolean landed = ctx.dealArmorPiercing(sp, sl, victim, dmg, true);
        if (landed) {
            ctx.recordAbilityHit(sp, victim, AbilityKillKind.PHANTOM_BACKSTAB);
            grantFocus(sp, tick, mythic);
            applySever(sp.getUUID(), victim.getUUID(), now, mythic);
            sl.sendParticles(ParticleTypes.SMOKE,
                    victim.getX(), victim.getY() + 1.0, victim.getZ(), 16, 0.3, 0.5, 0.3, 0.04);
            sl.sendParticles(ParticleTypes.CRIT,
                    victim.getX(), victim.getY() + 1.0, victim.getZ(), 10, 0.25, 0.4, 0.25, 0.1);
            sl.playSound(null, victim.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                    SoundSource.PLAYERS, 1.0f, 1.2f);
            sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                            + "Ambush! +" + formatOne(dmg) + " AP • Sever applied")
                    .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
        }
        return landed;
    }

    private void applySever(UUID attacker, UUID victim, long now, boolean mythic) {
        long millis = tuneI("sever.duration_millis", 2000, 2000, mythic);
        severMarks.computeIfAbsent(attacker, k -> new HashMap<>()).put(victim, now + millis);
    }

    private boolean consumeSever(UUID attacker, UUID victim, long now) {
        Map<UUID, Long> marks = severMarks.get(attacker);
        if (marks == null) return false;
        Long until = marks.remove(victim);
        if (marks.isEmpty()) severMarks.remove(attacker);
        return until != null && until > now;
    }

    private void grantFocus(ServerPlayer sp, long tick, boolean mythic) {
        int max = tuneI("focus.max_stacks", 3, 3, mythic);
        FocusState fs = focuses.get(sp.getUUID());
        int current = fs == null ? 0 : fs.stacks;
        int next = gainFocusStacks(current, max);
        if (fs == null) fs = new FocusState(next, tick);
        fs.stacks = next;
        fs.lastCombatTick = tick;
        focuses.put(sp.getUUID(), fs);
    }

    private void touchFocusCombat(ServerPlayer sp, long tick) {
        FocusState fs = focuses.get(sp.getUUID());
        if (fs != null) fs.lastCombatTick = tick;
    }

    @Override
    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || sl == null) return;
        if (ctx.heldRelic(victim) == RelicType.PHANTOM_BLADE) {
            touchFocusCombat(victim, ctx.serverTick(sl));
        }
        BlinkCastState cast = blinkCasts.get(victim.getUUID());
        boolean casting = cast != null && cast.level == sl;
        boolean hostile = isHostileDamage(victim, source, amount);
        if (shouldCancelBlinkOnDamage(casting, hostile)) {
            blinkCasts.remove(victim.getUUID());
            long configured = tuneI("shadow_blink.cast_interrupt_mute_millis", 3000, 3000, cast.mythic);
            long muteMillis = blinkInterruptMuteMillis(true, true, configured);
            ctx.muteAbility(victim, BLINK_MUTE_KEY, muteMillis);
            victim.sendSystemMessage(Component.literal("[Phantom Blade] Blink interrupted — muted "
                            + formatOne(muteMillis / 1000.0) + "s!")
                    .withStyle(ChatFormatting.RED), true);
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
        clearVictimState(killed.getUUID());
        if (ctx.heldRelic(killer) != RelicType.PHANTOM_BLADE) return;
        if (!ctx.canUseRelic(killer)) return;
        if (!(killed instanceof Enemy) && !(killed instanceof Player)) return;
        if (ctx.isFriendly(killer, killed)) return;
        applyKillFlourish(killer, mythic);
    }

    @Override
    public void onDuelElimination(ServerPlayer killer, ServerPlayer victim, boolean mythic) {
        if (killer == null) return;
        if (victim != null) clearVictimState(victim.getUUID());
        if (ctx.heldRelic(killer) != RelicType.PHANTOM_BLADE) return;
        if (!ctx.canUseRelic(killer)) return;
        applyKillFlourish(killer, mythic);
    }

    /**
     * Flicker kill / duel-elimination flourish: Speed I + smoke burst (no
     * misleading full-armour invisibility) and a partial Blink cooldown refund
     * that never drops below the 3s floor.
     */
    private void applyKillFlourish(ServerPlayer sp, boolean mythic) {
        int dur = Math.max(1, tuneI("flicker.duration_ticks", 40, 60, mythic));
        sp.addEffect(new MobEffectInstance(MobEffects.SPEED, dur, 0, false, false, true));
        if (sp.level() instanceof ServerLevel sl) {
            sl.sendParticles(ParticleTypes.SMOKE,
                    sp.getX(), sp.getY() + 0.9, sp.getZ(), 28, 0.45, 0.55, 0.45, 0.06);
            sl.sendParticles(ParticleTypes.LARGE_SMOKE,
                    sp.getX(), sp.getY() + 0.7, sp.getZ(), 12, 0.35, 0.35, 0.35, 0.03);
            sl.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                    SoundSource.PLAYERS, 0.65f, 1.45f);
        }
        long until = tickOf(sp) + dur;
        flickerUntil.put(sp.getUUID(), until);
        double fraction = tuneD("flicker.refund_fraction", 0.25, 0.5, mythic);
        int floor = tuneI("flicker.refund_floor_seconds", 3, 3, mythic);
        ctx.refundAbilityToFloor(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey,
                fraction, floor);
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                        + "Flicker — " + formatOne(dur / 20.0) + "s Speed I, "
                        + Math.round(fraction * 100.0) + "% Blink refund!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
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
        int max = tuneI("focus.max_stacks", 3, 3, mythic);
        FocusState fs = focuses.get(id);
        int stacks = fs == null ? 0 : Math.min(fs.stacks, max);
        Long primed = primedBackstab.get(id);
        boolean primedActive = primed != null && primed > System.currentTimeMillis();
        String blink;
        if (ctx.isAbilityMuted(sp, BLINK_MUTE_KEY)) {
            blink = "Blink: MUTED";
        } else if (hasActiveMarker(sp, mythic)) {
            blink = "Snapback: READY (R)";
        } else {
            int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey);
            blink = cd > 0 ? "Blink: " + cd + "s" : "Blink: ready";
        }
        return "Focus: " + stacks + "/" + max
                + " | " + blink
                + (primedActive ? " | Ambush: PRIMED" : "");
    }

    private boolean hasActiveMarker(ServerPlayer sp, boolean mythic) {
        ShadowMarker marker = shadowMarkers.get(sp.getUUID());
        if (marker == null) return false;
        if (!(sp.level() instanceof ServerLevel sl) || marker.level != sl) return false;
        return !marker.display.isRemoved() && ctx.serverTick(sl) <= marker.expiryTick;
    }

    @Override
    public boolean shouldCancelMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        return isMaterialising(sp, sl);
    }

    @Override
    public boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        return isMaterialising(sp, sl);
    }

    private boolean isMaterialising(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || sl == null) return false;
        Long until = materialiseUntil.get(sp.getUUID());
        return until != null && ctx.serverTick(sl) < until;
    }

    @Override
    public boolean isPhasedFromCapture(ServerPlayer sp) {
        if (sp == null) return false;
        UUID id = sp.getUUID();
        if (blinkCasts.containsKey(id)) return true;
        long now = tickOf(sp);
        Long mat = materialiseUntil.get(id);
        if (mat != null && now < mat) return true;
        Long flicker = flickerUntil.get(id);
        return flicker != null && now < flicker;
    }

    @Override
    public void cleanupOnDeath(UUID uuid) {
        if (uuid == null) return;
        primedBackstab.remove(uuid);
        turnOutPunish.remove(uuid);
        focuses.remove(uuid);
        severMarks.remove(uuid);
        for (Map<UUID, Long> marks : severMarks.values()) {
            marks.remove(uuid);
        }
        blinkCasts.remove(uuid);
        snapbacks.remove(uuid);
        materialiseUntil.remove(uuid);
        flickerUntil.remove(uuid);
        ShadowMarker marker = shadowMarkers.remove(uuid);
        if (marker != null) ctx.discardEntity(marker.display);
        judgementCuts.removeIf(j -> j.owner.equals(uuid));
        cutScars.removeIf(c -> c.owner.equals(uuid));
        ctx.cleanupDisplacement(uuid);
    }

    @Override
    public void cleanupOnDisconnect(UUID uuid) {
        cleanupOnDeath(uuid);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        for (ShadowMarker marker : shadowMarkers.values()) {
            ctx.discardEntity(marker.display);
        }
        shadowMarkers.clear();
        primedBackstab.clear();
        turnOutPunish.clear();
        focuses.clear();
        severMarks.clear();
        blinkCasts.clear();
        snapbacks.clear();
        materialiseUntil.clear();
        flickerUntil.clear();
        judgementCuts.clear();
        cutScars.clear();
    }

    @Override
    public void tick(MinecraftServer server) {
        long nowMs = System.currentTimeMillis();
        primedBackstab.entrySet().removeIf(e -> e.getValue() <= nowMs);
        turnOutPunish.entrySet().removeIf(e -> e.getValue() <= nowMs);
        tickSeverMarks(nowMs);
        tickFocus(server);
        tickBlinkCasts(server);
        tickSnapbacks(server);
        tickShadowMarkers(server);
        tickJudgementCuts(server);
        tickCutScars(server);
        long nowTick = server.getTickCount();
        materialiseUntil.entrySet().removeIf(e -> e.getValue() <= nowTick);
        flickerUntil.entrySet().removeIf(e -> e.getValue() <= nowTick);
    }

    private void tickSeverMarks(long now) {
        Iterator<Map.Entry<UUID, Map<UUID, Long>>> outer = severMarks.entrySet().iterator();
        while (outer.hasNext()) {
            Map<UUID, Long> marks = outer.next().getValue();
            marks.entrySet().removeIf(e -> e.getValue() <= now);
            if (marks.isEmpty()) outer.remove();
        }
    }

    private void tickFocus(MinecraftServer server) {
        if (focuses.isEmpty()) return;
        long nowTick = server.getTickCount();
        int max = Math.max(1, tuneI("focus.max_stacks", 3, 3, false));
        long interval = Math.max(1L, tuneI("focus.decay_interval_ticks", 160, 160, false));
        Iterator<Map.Entry<UUID, FocusState>> it = focuses.entrySet().iterator();
        while (it.hasNext()) {
            FocusState fs = it.next().getValue();
            long idle = Math.max(0L, nowTick - fs.lastCombatTick);
            int next = decayFocusStacks(fs.stacks, idle, interval);
            if (next <= 0) {
                it.remove();
                continue;
            }
            if (next != fs.stacks) {
                long steps = idle / interval;
                fs.lastCombatTick += steps * interval;
                fs.stacks = Math.min(max, next);
            }
        }
    }

    private void clearVictimState(UUID victim) {
        if (victim == null) return;
        turnOutPunish.remove(victim);
        for (Map<UUID, Long> marks : severMarks.values()) {
            marks.remove(victim);
        }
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
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Shadow Blink muted!")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (ctx.isDisplacementLocked(sp, sl)) {
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }

        int cooldown = tuneI("shadow_blink.cooldown_seconds", 8, 7, mythic);
        if (!ctx.tryAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, cooldown)) return;

        double targetRange = tuneD("shadow_blink.target_range", 8.0, 9.5, mythic);
        double cone = tuneD("shadow_blink.target_cone", 1.2, 1.2, mythic);
        double forwardRange = tuneD("shadow_blink.forward_range", 6.0, 7.5, mythic);
        LivingEntity target = ctx.findAimTarget(sp, targetRange, cone);
        if (target != null && (ctx.isFriendly(sp, target) || !target.isAlive())) target = null;
        Vec3 forwardFallback = forwardBlinkSpot(sp, sl, forwardRange);
        if (target == null && forwardFallback == null) {
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe blink path.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (!ctx.tryDisplacement(sp, sl)) {
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }

        int castTicks = Math.max(1, tuneI("shadow_blink.cast_ticks", 5, 5, mythic));
        BlinkCastState cast = new BlinkCastState(
                sl,
                sp.position(),
                target == null ? null : target.getUUID(),
                target == null ? 0.0f : target.getYRot(),
                target == null ? null : target.position(),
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
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                        + "Shadow Blink — channeling...")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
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
                double offset = tuneD("shadow_blink.behind_offset", 1.3, 1.3, cast.mythic);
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
            if (sp == null || sp.isDeadOrDying() || sp.isSpectator() || sp.level() != cast.level) {
                blinkCasts.remove(id);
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

        if (cast.targetId != null && target == null) {
            if (cast.forwardFallback != null) resolveForwardBlink(sp, cast);
            else {
                ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
                sp.sendSystemMessage(Component.literal("[Phantom Blade] Target lost — Blink cancelled.")
                        .withStyle(ChatFormatting.GRAY), true);
            }
            return;
        }

        if (target != null) {
            double yawThreshold = tuneD("shadow_blink.turn_out_yaw_degrees", 135.0, 135.0, cast.mythic);
            double moveLimit = tuneD("shadow_blink.turn_out_move_distance", 10.0, 10.0, cast.mythic);
            boolean turned = isTurnOutYawDelta(cast.targetStartYaw, target.getYRot(), yawThreshold);
            boolean moved = cast.targetStartPos != null
                    && target.position().distanceToSqr(cast.targetStartPos) > moveLimit * moveLimit;
            boolean losBroke = !ctx.hasLineOfSight(sl, sp.getEyePosition(), target.getEyePosition());
            if (turned || moved || losBroke) {
                resolveTurnOut(sp, cast, target);
            } else {
                resolveTargetArrival(sp, cast, target);
            }
            return;
        }
        resolveForwardBlink(sp, cast);
    }

    private void resolveTargetArrival(ServerPlayer sp, BlinkCastState cast, LivingEntity target) {
        ServerLevel sl = cast.level;
        double offset = tuneD("shadow_blink.behind_offset", 1.3, 1.3, cast.mythic);
        Vec3 dest = findBehindSpot(sp, sl, target, offset);
        if (dest == null) {
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe blink spot.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            refuseSanctuary(sp, cast.mythic);
            return;
        }

        float yaw = yawToward(dest, target.position());
        ctx.grantGrimExemption(sp, tuneI("shadow_blink.grim_exemption_millis", 350, 350, cast.mythic));
        ctx.markDisplacement(sp, sl);
        ctx.teleport(sp, sl, dest, yaw, 0.0f);
        spawnBlinkParticles(sl, cast.castOrigin, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.9f, 1.25f);
        beginMaterialise(sp, sl, cast.mythic);

        long now = System.currentTimeMillis();
        primedBackstab.put(sp.getUUID(), now
                + tuneI("shadow_blink.primed_backstab_millis", 1200, 1200, cast.mythic));
        placeShadowMarker(sp, sl, cast.castOrigin, cast.mythic);
        if (cast.mythic) scheduleJudgementCut(sp, sl, target, dest, cast.mythic);
        sp.sendSystemMessage(Component.literal((cast.mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                        + "Shadow Blink — backstab primed!")
                .withStyle(cast.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
    }

    private void resolveTurnOut(ServerPlayer sp, BlinkCastState cast, LivingEntity target) {
        ServerLevel sl = cast.level;
        double flank = tuneD("shadow_blink.flank_offset", 3.0, 3.0, cast.mythic);
        Vec3 dest = findSideFlankSpot(sp, sl, target, flank);
        if (dest == null) dest = cast.forwardFallback;
        if (dest == null) {
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe flank spot.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            refuseSanctuary(sp, cast.mythic);
            return;
        }

        float yaw = yawToward(dest, target.position());
        ctx.grantGrimExemption(sp, tuneI("shadow_blink.grim_exemption_millis", 350, 350, cast.mythic));
        ctx.markDisplacement(sp, sl);
        ctx.teleport(sp, sl, dest, yaw, 0.0f);
        spawnBlinkParticles(sl, cast.castOrigin, dest);
        sl.playSound(null, sp.blockPosition(), SoundEvents.ENDERMAN_TELEPORT,
                SoundSource.PLAYERS, 0.7f, 1.35f);
        long punishMillis = tuneI("shadow_blink.turn_out_punish_millis", 1500, 1500, cast.mythic);
        turnOutPunish.put(target.getUUID(), System.currentTimeMillis() + punishMillis);
        primedBackstab.remove(sp.getUUID());
        placeShadowMarker(sp, sl, cast.castOrigin, cast.mythic);
        sp.sendSystemMessage(Component.literal("[Phantom Blade] Turned — flank only")
                .withStyle(ChatFormatting.YELLOW), true);
    }

    private void resolveForwardBlink(ServerPlayer sp, BlinkCastState cast) {
        ServerLevel sl = cast.level;
        Vec3 dest = cast.forwardFallback;
        double forwardRange = tuneD("shadow_blink.forward_range", 6.0, 7.5, cast.mythic);
        if (dest == null || !ctx.isSafeBlinkSpot(sp, sl, dest)) {
            dest = forwardBlinkSpot(sp, sl, forwardRange);
        }
        if (dest == null) {
            ctx.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe blink path.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (shouldRefuseBlinkForSanctuary(ctx.isInsideHostileSanctuary(sp, sl, dest))) {
            refuseSanctuary(sp, cast.mythic);
            return;
        }
        ctx.grantGrimExemption(sp, tuneI("shadow_blink.grim_exemption_millis", 350, 350, cast.mythic));
        ctx.markDisplacement(sp, sl);
        ctx.teleport(sp, sl, dest, cast.casterYaw, cast.casterPitch);
        spawnBlinkParticles(sl, cast.castOrigin, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.9f, 1.4f);
        beginMaterialise(sp, sl, cast.mythic);
        placeShadowMarker(sp, sl, cast.castOrigin, cast.mythic);
        sp.sendSystemMessage(Component.literal((cast.mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                        + "Shadow Blink!")
                .withStyle(cast.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
    }

    private void refuseSanctuary(ServerPlayer sp, boolean mythic) {
        sp.sendSystemMessage(Component.literal("[Phantom Blade] Shadow warded!")
                .withStyle(ChatFormatting.GOLD), true);
        int penalty = tuneI("shadow_blink.sanctuary_penalty_seconds", 2, 2, mythic);
        if (penalty > 0) {
            ctx.addCooldownPenalty(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, penalty);
        }
    }

    private void beginMaterialise(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        int ticks = Math.max(0, tuneI("shadow_blink.materialise_ticks", 3, 3, mythic));
        materialiseUntil.put(sp.getUUID(), ctx.serverTick(sl) + ticks);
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

    private Vec3 findSideFlankSpot(ServerPlayer sp, ServerLevel sl, LivingEntity target, double offset) {
        Vec3 fwd = forwardVec2D(target.getYRot());
        Vec3 right = new Vec3(-fwd.z, 0.0, fwd.x);
        Vec3 base = target.position();
        for (double sign : new double[]{1.0, -1.0}) {
            Vec3 p = base.add(right.scale(sign * offset));
            for (Vec3 cand : new Vec3[]{p, p.add(0, 1.0, 0)}) {
                if (ctx.isSafeBlinkSpot(sp, sl, cand)) return cand;
            }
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
    // Shadow Marker / Snapback
    // ------------------------------------------------------------------

    private void placeShadowMarker(ServerPlayer sp, ServerLevel sl, Vec3 origin, boolean mythic) {
        ShadowMarker old = shadowMarkers.remove(sp.getUUID());
        if (old != null) ctx.discardEntity(old.display);
        int ticks = Math.max(1, tuneI("shadow_blink.marker_ticks", 80, 80, mythic));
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
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Shadow Blink muted!")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (!ctx.tryDisplacement(sp, sl)) {
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Displacement locked.")
                    .withStyle(ChatFormatting.GRAY), true);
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
        sp.sendSystemMessage(Component.literal("[Phantom Blade] Snapback...")
                .withStyle(ChatFormatting.DARK_PURPLE), true);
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

    private void resolveSnapback(ServerPlayer sp, SnapbackState state) {
        ServerLevel sl = state.level;
        Vec3 dest = state.markerPos;
        if (!ctx.isSafeBlinkSpot(sp, sl, dest)) {
            Vec3 up = dest.add(0, 1.0, 0);
            if (ctx.isSafeBlinkSpot(sp, sl, up)) dest = up;
        }
        ctx.grantGrimExemption(sp, tuneI("snapback.grim_exemption_millis", 350, 350, state.mythic));
        ctx.markDisplacement(sp, sl);
        ctx.teleport(sp, sl, dest, sp.getYRot(), sp.getXRot());
        spawnBlinkParticles(sl, state.from, dest);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.75f, 1.6f);
        if (state.mythic) {
            int ticks = Math.max(1, tuneI("snapback.cut_scar_ticks", 60, 60, state.mythic));
            cutScars.add(new CutScar(sl, sp.getUUID(), state.from, dest, state.mythic,
                    ctx.serverTick(sl) + ticks));
        }
        sp.sendSystemMessage(Component.literal((state.mythic ? "[MYTHIC Yamato] " : "[Phantom Blade] ")
                        + "Snapback!")
                .withStyle(state.mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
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
    // Mythic: Judgement Cut / Perfect Cut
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
        float threshold = (float) tuneD("judgement_cut.perfect_attack_scale_threshold",
                0.85, 0.85, mythic);
        boolean perfect = target instanceof Player player
                && player.getAttackStrengthScale(0.5f) < threshold;
        int delay = Math.max(1, tuneI("judgement_cut.delay_ticks", 6, 6, mythic));
        judgementCuts.add(new JudgementCut(sl, sp.getUUID(), target.position().add(0, 1.0, 0),
                dir, mythic, perfect, delay));
    }

    private void tickJudgementCuts(MinecraftServer server) {
        if (judgementCuts.isEmpty()) return;
        List<JudgementCut> snapshot = new ArrayList<>(judgementCuts);
        for (JudgementCut cut : snapshot) {
            if (!judgementCuts.contains(cut)) continue;
            ServerPlayer owner = server.getPlayerList().getPlayer(cut.owner);
            if (owner == null || owner.isDeadOrDying() || owner.level() != cut.level) {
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
        double radius = tuneD("judgement_cut.radius", 2.5, 2.5, cut.mythic);
        double arcDegrees = tuneD("judgement_cut.arc_degrees", 120.0, 120.0, cut.mythic);
        float baseDamage = (float) tuneD("judgement_cut.damage", 4.0, 4.0, cut.mythic);
        float damage = cut.perfect
                ? (float) tuneD("judgement_cut.perfect_damage", 6.0, 6.0, cut.mythic)
                : baseDamage;
        double halfArc = Math.toRadians(arcDegrees * 0.5);
        double minDot = Math.cos(halfArc);
        Vec3 perp = new Vec3(-cut.dir.z, 0.0, cut.dir.x);

        AABB box = new AABB(
                cut.center.x - radius, cut.center.y - 2.5, cut.center.z - radius,
                cut.center.x + radius, cut.center.y + 2.5, cut.center.z + radius);
        boolean any = false;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !ctx.isFriendly(owner, e))) {
            Vec3 to = e.position().subtract(cut.center);
            to = new Vec3(to.x, 0.0, to.z);
            if (to.lengthSqr() > radius * radius) continue;
            if (to.lengthSqr() > 1.0E-6 && cut.dir.dot(to.normalize()) < minDot) continue;
            ctx.recordAbilityHit(owner, e, AbilityKillKind.PHANTOM_BACKSTAB);
            boolean landed = ctx.dealArmorPiercing(owner, sl, e, damage, true);
            any |= landed;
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
                SoundEvents.PLAYER_ATTACK_SWEEP, SoundSource.PLAYERS, 1.0f,
                cut.perfect ? 1.55f : 1.25f);

        if (!cut.perfect) {
            owner.sendSystemMessage(Component.literal("[MYTHIC Yamato] Judgement Cut!")
                    .withStyle(ChatFormatting.LIGHT_PURPLE), true);
            return;
        }
        grantFocus(owner, ctx.serverTick(sl), cut.mythic);
        double seconds = tuneD("judgement_cut.perfect_refund_seconds", 4.0, 4.0, cut.mythic);
        int floor = tuneI("judgement_cut.perfect_refund_floor_seconds", 3, 3, cut.mythic);
        refundCooldownSecondsToFloor(owner, RelicType.PHANTOM_BLADE.ability2CooldownKey,
                seconds, floor);
        sl.sendParticles(ParticleTypes.END_ROD,
                cut.center.x, cut.center.y, cut.center.z, 16, 0.35, 0.45, 0.35, 0.05);
        owner.sendSystemMessage(Component.literal("[MYTHIC Yamato] Perfect Cut! +1 Focus • Blink -"
                        + formatOne(seconds) + "s")
                .withStyle(ChatFormatting.LIGHT_PURPLE, ChatFormatting.BOLD), true);
    }

    // ------------------------------------------------------------------
    // Mythic: Cut Scar (Snapback)
    // ------------------------------------------------------------------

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
            if (owner == null || owner.isDeadOrDying() || owner.level() != scar.level) continue;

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
                    e -> e.isAlive() && !ctx.isFriendly(owner, e))) {
                if (distanceToSegment2D(e.position(), scar.from, scar.to) > halfWidth) continue;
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

    private void refundCooldownSecondsToFloor(ServerPlayer sp, String key,
                                              double secondsToRemove, int floorSecs) {
        int remaining = ctx.relics().getCooldownRemainingSec(sp, key);
        if (remaining <= 0) return;
        if (remaining <= Math.max(0, floorSecs)) return;
        double fraction = refundFractionForSeconds(remaining, secondsToRemove);
        if (fraction <= 0.0) return;
        ctx.refundAbilityToFloor(sp, key, fraction, floorSecs);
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
        double rearDot = tuneD("passive.rear_arc_dot", REAR_ARC_DOT, REAR_ARC_DOT, false);
        double facingDot = tuneD("passive.attacker_facing_dot",
                ATTACKER_FACING_DOT, ATTACKER_FACING_DOT, false);
        return isBehind2DWithThresholds(victim.getYRot(), toAttackerX, toAttackerZ,
                attacker.getYRot(), toVictimX, toVictimZ, rearDot, facingDot);
    }

    static double yawDeltaDegrees(float fromYaw, float toYaw) {
        return ((toYaw - fromYaw) % 360.0 + 540.0) % 360.0 - 180.0;
    }

    static boolean isTurnOutYawDelta(float startYaw, float currentYaw, double thresholdDeg) {
        return Math.abs(yawDeltaDegrees(startYaw, currentYaw)) >= thresholdDeg;
    }

    static int gainFocusStacks(int current, int maxStacks) {
        if (maxStacks <= 0) return 0;
        int clamped = Math.max(0, Math.min(maxStacks, current));
        return Math.min(maxStacks, clamped + 1);
    }

    static int decayFocusStacks(int stacks, long idleTicks, long decayIntervalTicks) {
        if (stacks <= 0 || decayIntervalTicks <= 0 || idleTicks < decayIntervalTicks) {
            return Math.max(0, stacks);
        }
        long steps = idleTicks / decayIntervalTicks;
        return (int) Math.max(0L, stacks - steps);
    }

    static boolean shouldConsumeFocus(int stacks, int maxStacks) {
        return maxStacks > 0 && stacks >= maxStacks;
    }

    static long refundExpiryWithFloor(long untilMillis, long nowMillis,
                                      double fraction, int floorSecs) {
        if (untilMillis <= nowMillis) return untilMillis;
        long refunded = CooldownMath.refund(untilMillis, nowMillis, fraction);
        long floorAt = nowMillis + Math.max(0, floorSecs) * 1000L;
        return Math.max(refunded, floorAt);
    }

    static double refundFractionForSeconds(int remainingSeconds, double secondsToRemove) {
        if (remainingSeconds <= 0 || secondsToRemove <= 0.0) return 0.0;
        return Math.max(0.0, Math.min(1.0, secondsToRemove / (double) remainingSeconds));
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
