package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.relic.SoulreaperBowItem;
import com.relicbound.relic.SoulreaperBowItem.BowShotMeta;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicPersonality.AbilityKillKind;

import com.mojang.math.Transformation;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.DustParticleOptions;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.PowerParticleOption;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Brightness;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Soulreaper Bow: full-draw Soul Marks, shooter-owned point-blank Soul Repulse,
 * interrupted Soul Piercer and the Mythic Licht Regen asterism.
 */
public final class SoulreaperBowWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View SOULREAPER = RelicTuning.w("soulreaper_bow");

    private static final Identifier WINDUP_SLOW_ID =
            Identifier.fromNamespaceAndPath("relicbound", "soulreaper_windup_slow");
    private static final int CYAN = 0x49E7FF;
    private static final int GINREI_CYAN = 0x7EF0FF;

    // Shipped redesign defaults. Keep these in lockstep with
    // tools/weapon_tuning_fragments/soulreaper_bow.json.
    private static final double DEFAULT_PIERCER_COOLDOWN = 14.0;
    private static final double DEFAULT_MYTHIC_PIERCER_COOLDOWN = 12.0;
    private static final double DEFAULT_MARK_MAX_STACKS = 1.0;
    private static final double DEFAULT_MYTHIC_MARK_MAX_STACKS = 1.0;
    private static final double DEFAULT_MARK_DURATION_MS = 6000.0;
    private static final double DEFAULT_MYTHIC_MARK_DURATION_MS = 8000.0;
    private static final double DEFAULT_MARK_REVEAL_TICKS = 30.0;
    private static final double DEFAULT_MARK_WITHER_TICKS = 40.0;
    private static final double DEFAULT_MARK_DETONATE_PER_STACK = 2.5;
    private static final double DEFAULT_MYTHIC_MARK_DETONATE_PER_STACK = 3.5;
    private static final double DEFAULT_MARK_RICOCHET_RADIUS = 5.0;
    private static final double DEFAULT_MARK_RICOCHET_DAMAGE = 1.25;
    private static final double DEFAULT_MYTHIC_MARK_RICOCHET_DAMAGE = 1.75;
    private static final double DEFAULT_CROSS_ARCHER_FRACTION = 0.5;
    private static final double DEFAULT_FRIENDLY_CROSS_ARCHER_FRACTION = 1.0;
    private static final double DEFAULT_REPULSE_COOLDOWN_SECONDS = 12.0;
    private static final double DEFAULT_REPULSE_TRIGGER_RANGE = 4.5;
    private static final double DEFAULT_REPULSE_RADIUS = 3.0;
    private static final double DEFAULT_REPULSE_PUSH_HORIZONTAL = 0.6;
    private static final double DEFAULT_REPULSE_PUSH_LIFT = 0.2;
    private static final double DEFAULT_REPULSE_DAMAGE = 1.0;
    private static final double DEFAULT_WINDUP_TICKS = 6.0;
    private static final double DEFAULT_WINDUP_SLOW_FRACTION = 0.45;
    private static final double DEFAULT_WINDUP_LASER_RANGE = 24.0;
    private static final double DEFAULT_WINDUP_CANCEL_DAMAGE = 4.0;
    private static final double DEFAULT_WINDUP_REFUND_FRACTION = 0.5;
    private static final double DEFAULT_PIERCER_RANGE = 28.0;
    private static final double DEFAULT_MYTHIC_PIERCER_RANGE = 34.0;
    private static final double DEFAULT_PIERCER_STEP = 0.5;
    private static final double DEFAULT_PIERCER_HITBOX_RADIUS = 1.35;
    private static final double DEFAULT_MYTHIC_PIERCER_HITBOX_RADIUS = 1.70;
    // Legacy shipped keys kept tolerated for old configs; hit detection uses
    // the true 3D cylinder radius above.
    private static final double DEFAULT_PIERCER_HITBOX_DOWN = 0.9;
    private static final double DEFAULT_PIERCER_HITBOX_UP = 1.1;

    // Beam visuals: the hitbox tracks most of the visible sheath sweet spot.
    private static final float NORMAL_CERO_CORE_WIDTH = 1.05f;
    private static final float NORMAL_CERO_SHEATH_WIDTH = 2.35f;
    private static final float MYTHIC_CERO_CORE_WIDTH = 1.35f;
    private static final float MYTHIC_CERO_SHEATH_WIDTH = 2.95f;
    private static final double NORMAL_CERO_SHOCKWAVE_RADIUS = 1.15;
    private static final double MYTHIC_CERO_SHOCKWAVE_RADIUS = 1.45;
    private static final double MIN_BEAM_WIDTH_FACTOR = 0.55;
    private static final double DEFAULT_PIERCER_BASE_DAMAGE = 5.0;
    private static final double DEFAULT_MYTHIC_PIERCER_BASE_DAMAGE = 6.0;
    private static final double DEFAULT_PIERCER_MARK_DAMAGE = 2.0;
    private static final double DEFAULT_MYTHIC_PIERCER_MARK_DAMAGE = 2.5;
    private static final double DEFAULT_PIERCER_WALL_ATTENUATION = 0.55;
    private static final double DEFAULT_PIERCER_MAX_WALLS = 2.0;
    private static final double DEFAULT_PIERCER_BLAST_STOP = 100.0;
    private static final double DEFAULT_PIERCER_WALL_MARK_BONUS = 0.5;
    private static final double DEFAULT_PIERCER_SPLASH_RADIUS = 2.5;
    private static final double DEFAULT_PIERCER_SPLASH_DAMAGE = 2.5;
    private static final double DEFAULT_MYTHIC_PIERCER_SPLASH_DAMAGE = 3.0;
    private static final double DEFAULT_PIERCER_ARROW_COST = 1.0;
    private static final double DEFAULT_LICHT_DURATION_TICKS = 80.0;
    private static final double DEFAULT_LICHT_ARROWS = 3.0;
    private static final double DEFAULT_LICHT_EXTRA_PIERCE = 1.0;
    private static final double DEFAULT_LICHT_VELOCITY_MULTIPLIER = 1.35;

    private final RelicWeaponContext ctx;
    private final Map<MarkKey, SoulMark> soulMarks = new HashMap<>();
    private final Map<UUID, ArrowState> arrowStates = new HashMap<>();
    private final List<PendingArrow> pendingArrows = new ArrayList<>();
    private final Map<UUID, PiercerWindup> windups = new HashMap<>();
    private final Map<UUID, LichtRegen> lichtRegen = new HashMap<>();
    private final Map<UUID, Long> repulseReadyAt = new HashMap<>();
    private final List<CeroBeam> ceroBeams = new ArrayList<>();

    public SoulreaperBowWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------
    // Tuning accessors: RelicTuning.w("soulreaper_bow") with shipped fallbacks
    // ------------------------------------------------------------------

    private static double tune(String key, boolean mythic, double fallback) {
        try {
            if (SOULREAPER.has(key)) return SOULREAPER.d(key, mythic);
            if (mythic) {
                int dot = key.lastIndexOf('.');
                String mythicKey = dot >= 0
                        ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                        : "mythic_" + key;
                if (SOULREAPER.has(mythicKey)) return SOULREAPER.d(mythicKey);
            }
        } catch (RuntimeException ignored) {
            // Missing / malformed tuning falls back to the redesign default.
        }
        return fallback;
    }

    private static int piercerCooldownSeconds(boolean mythic) {
        double fallback = mythic ? DEFAULT_MYTHIC_PIERCER_COOLDOWN : DEFAULT_PIERCER_COOLDOWN;
        double configured = fallback;
        try {
            if (mythic && SOULREAPER.has("piercer.mythic_cooldown_seconds")) {
                configured = SOULREAPER.d("piercer.mythic_cooldown_seconds");
            } else if (SOULREAPER.has("piercer.cooldown_seconds")) {
                configured = SOULREAPER.d("piercer.cooldown_seconds");
            }
        } catch (RuntimeException ignored) {
            configured = fallback;
        }
        return Math.max(1, (int) Math.round(configured));
    }

    private static int markMaxStacks(boolean mythic) {
        double fallback = mythic ? DEFAULT_MYTHIC_MARK_MAX_STACKS : DEFAULT_MARK_MAX_STACKS;
        return Math.max(1, (int) Math.round(tune("mark.max_stacks", mythic, fallback)));
    }

    private static long markDurationMs(boolean mythic) {
        return (long) Math.round(tune("mark.duration_ms", mythic,
                mythic ? DEFAULT_MYTHIC_MARK_DURATION_MS : DEFAULT_MARK_DURATION_MS));
    }

    private static int markRevealTicks() {
        return (int) Math.round(tune("mark.reveal_ticks", false, DEFAULT_MARK_REVEAL_TICKS));
    }

    private static int markWitherTicks() {
        return (int) Math.round(tune("mark.wither_duration_ticks", false, DEFAULT_MARK_WITHER_TICKS));
    }

    private static double markDetonatePerStack(boolean mythic) {
        double fallback = mythic ? DEFAULT_MYTHIC_MARK_DETONATE_PER_STACK
                : DEFAULT_MARK_DETONATE_PER_STACK;
        return tune("mark.detonate_per_stack", mythic, fallback);
    }

    private static double markRicochetRadius() {
        return tune("mark.ricochet_radius", false, DEFAULT_MARK_RICOCHET_RADIUS);
    }

    private static double markRicochetDamage(boolean mythic) {
        return tune("mark.ricochet_damage", mythic,
                mythic ? DEFAULT_MYTHIC_MARK_RICOCHET_DAMAGE : DEFAULT_MARK_RICOCHET_DAMAGE);
    }

    private static double crossArcherFractionValue(boolean friendly) {
        return tune(friendly ? "mark.friendly_cross_archer_fraction" : "mark.cross_archer_fraction",
                false, friendly ? DEFAULT_FRIENDLY_CROSS_ARCHER_FRACTION : DEFAULT_CROSS_ARCHER_FRACTION);
    }

    private static double repulseCooldownSeconds() {
        return tune("repulse.cooldown_seconds", false, DEFAULT_REPULSE_COOLDOWN_SECONDS);
    }

    private static double repulseTriggerRange() {
        return tune("repulse.trigger_range", false, DEFAULT_REPULSE_TRIGGER_RANGE);
    }

    private static double repulseRadius() {
        return tune("repulse.radius", false, DEFAULT_REPULSE_RADIUS);
    }

    private static double repulsePushHorizontal() {
        return tune("repulse.push_horizontal", false, DEFAULT_REPULSE_PUSH_HORIZONTAL);
    }

    private static double repulsePushLift() {
        return tune("repulse.push_lift", false, DEFAULT_REPULSE_PUSH_LIFT);
    }

    private static double repulseDamage() {
        return tune("repulse.damage", false, DEFAULT_REPULSE_DAMAGE);
    }

    private static int windupTicks() {
        // Simplified 6-tick (0.3s) telegraph even if an older config ships 8.
        return Math.max(1, Math.min(6,
                (int) Math.round(tune("windup.ticks", false, DEFAULT_WINDUP_TICKS))));
    }

    private static double windupSlowFraction() {
        return tune("windup.slow_fraction", false, DEFAULT_WINDUP_SLOW_FRACTION);
    }

    private static double windupLaserRange() {
        return tune("windup.laser_range", false, DEFAULT_WINDUP_LASER_RANGE);
    }

    private static double windupCancelDamage() {
        return tune("windup.cancel_damage", false, DEFAULT_WINDUP_CANCEL_DAMAGE);
    }

    private static double windupRefundFraction() {
        return tune("windup.refund_fraction", false, DEFAULT_WINDUP_REFUND_FRACTION);
    }

    private static double piercerRange(boolean mythic) {
        return tune("piercer.max_range", mythic, mythic
                ? DEFAULT_MYTHIC_PIERCER_RANGE : DEFAULT_PIERCER_RANGE);
    }

    private static double piercerStep() {
        return tune("piercer.ray_step", false, DEFAULT_PIERCER_STEP);
    }

    public static double piercerHitboxRadius(boolean mythic) {
        double fallback = mythic ? DEFAULT_MYTHIC_PIERCER_HITBOX_RADIUS
                : DEFAULT_PIERCER_HITBOX_RADIUS;
        return tune("piercer.hitbox_radius", mythic, fallback);
    }

    @SuppressWarnings("unused")
    private static double piercerHitboxDown() {
        return tune("piercer.ray_hitbox_down", false, DEFAULT_PIERCER_HITBOX_DOWN);
    }

    @SuppressWarnings("unused")
    private static double piercerHitboxUp() {
        return tune("piercer.ray_hitbox_up", false, DEFAULT_PIERCER_HITBOX_UP);
    }

    static float ceroCoreWidthFor(boolean mythic) {
        return mythic ? MYTHIC_CERO_CORE_WIDTH : NORMAL_CERO_CORE_WIDTH;
    }

    static float ceroSheathWidthFor(boolean mythic) {
        return mythic ? MYTHIC_CERO_SHEATH_WIDTH : NORMAL_CERO_SHEATH_WIDTH;
    }

    static double ceroShockwaveRadiusFor(boolean mythic) {
        return mythic ? MYTHIC_CERO_SHOCKWAVE_RADIUS : NORMAL_CERO_SHOCKWAVE_RADIUS;
    }

    static double beamWidthFactor(int dim) {
        return Math.max(MIN_BEAM_WIDTH_FACTOR,
                Math.pow(piercerWallAttenuation(), Math.max(0, dim)));
    }

    private static double piercerBaseDamage(boolean mythic) {
        return tune("piercer.base_damage", mythic,
                mythic ? DEFAULT_MYTHIC_PIERCER_BASE_DAMAGE : DEFAULT_PIERCER_BASE_DAMAGE);
    }

    private static double piercerMarkDamage(boolean mythic) {
        return tune("piercer.mark_damage_per_stack", mythic,
                mythic ? DEFAULT_MYTHIC_PIERCER_MARK_DAMAGE : DEFAULT_PIERCER_MARK_DAMAGE);
    }

    private static double piercerWallAttenuation() {
        return tune("piercer.wall_attenuation", false, DEFAULT_PIERCER_WALL_ATTENUATION);
    }

    private static int piercerMaxWalls() {
        return (int) Math.round(tune("piercer.max_walls", false, DEFAULT_PIERCER_MAX_WALLS));
    }

    private static float piercerBlastStop() {
        return (float) tune("piercer.blast_resistance_stop", false, DEFAULT_PIERCER_BLAST_STOP);
    }

    private static double piercerWallMarkBonus() {
        return tune("piercer.wall_mark_bonus_fraction", false, DEFAULT_PIERCER_WALL_MARK_BONUS);
    }

    private static double piercerSplashRadius() {
        return tune("piercer.wallbang_splash_radius", false, DEFAULT_PIERCER_SPLASH_RADIUS);
    }

    private static double piercerSplashDamage(boolean mythic) {
        return tune("piercer.wallbang_splash_damage", mythic,
                mythic ? DEFAULT_MYTHIC_PIERCER_SPLASH_DAMAGE : DEFAULT_PIERCER_SPLASH_DAMAGE);
    }

    private static int piercerArrowCost() {
        return (int) Math.round(tune("piercer.arrow_cost", false, DEFAULT_PIERCER_ARROW_COST));
    }

    private static int lichtDurationTicks() {
        return (int) Math.round(tune("licht.duration_ticks", false, DEFAULT_LICHT_DURATION_TICKS));
    }

    private static int lichtArrows() {
        return (int) Math.round(tune("licht.arrows", false, DEFAULT_LICHT_ARROWS));
    }

    private static int lichtExtraPierce() {
        return (int) Math.round(tune("licht.extra_pierce", false, DEFAULT_LICHT_EXTRA_PIERCE));
    }

    private static double lichtVelocityMultiplier() {
        return tune("licht.velocity_multiplier", false, DEFAULT_LICHT_VELOCITY_MULTIPLIER);
    }

    // ------------------------------------------------------------------
    // Pure math helpers (unit-tested without a server)
    // ------------------------------------------------------------------

    public static final float FULL_DRAW_PULL = 0.85f;

    /** Pure mirror of {@code SoulreaperBowItem.BowShotMeta} for unit tests. */
    public record DrawProfile(float pull, int heldTicks) {
        public boolean fullDraw() {
            return pull >= FULL_DRAW_PULL;
        }

        public boolean cannotMark() {
            return !fullDraw();
        }

        public int marksToApply() {
            return fullDraw() ? 1 : 0;
        }

        public boolean detonateAllowed() {
            return fullDraw();
        }

        public double velocityScale() {
            return 1.0;
        }
    }

    /** Same curve as vanilla {@code BowItem.getPowerForTime(int)}. */
    public static float drawPowerForTicks(int heldTicks) {
        float f = Math.max(0, heldTicks) / 20.0f;
        f = (f * f + f * 2.0f) / 3.0f;
        return Math.min(1.0f, f);
    }

    public static DrawProfile drawProfile(int heldTicks) {
        int clamped = Math.max(0, heldTicks);
        return new DrawProfile(drawPowerForTicks(clamped), clamped);
    }

    public static int maxMarkStacks(boolean mythic) {
        return markMaxStacks(mythic);
    }

    public static float markDetonationDamage(boolean mythic, int stacks, double fraction) {
        if (stacks <= 0 || fraction <= 0) return 0.0f;
        int clamped = Math.min(maxMarkStacks(mythic), stacks);
        return (float) (clamped * markDetonatePerStack(mythic) * fraction);
    }

    public static int nextMarkStacks(int existing, int incoming, int maxStacks) {
        return Math.max(0, Math.min(Math.max(0, maxStacks), existing + incoming));
    }

    public static double crossArcherFraction(boolean friendly) {
        return crossArcherFractionValue(friendly);
    }

    public static double wallDamageMultiplier(int walls) {
        int clamped = Math.max(0, Math.min(piercerMaxWalls(), walls));
        return Math.pow(piercerWallAttenuation(), clamped);
    }

    /** Exact 3D segment-to-AABB cylinder overlap result. */
    record BeamHit(boolean hit, double distanceSquared, double alongDistance) {
    }

    /**
     * Exact minimum squared distance between the beam segment
     * {@code P(t) = start + dir * (t * length)} for {@code t in [0, 1]} and an
     * entity AABB, tested against a true cylinder of {@code radius}.
     *
     * <p>All axis slab-crossing breakpoints clamp the distance-squared function
     * to a single quadratic per sub-interval, so the closed-form 1D minimum is
     * exact and rotationally invariant (no stepped axis-aligned boxes).</p>
     */
    static BeamHit testBeamCylinderHit(Vec3 start, Vec3 dir, double length,
                                       double radius, AABB box) {
        if (start == null || dir == null || box == null
                || radius < 0.0 || Double.isNaN(length) || Double.isNaN(radius)) {
            return new BeamHit(false, Double.POSITIVE_INFINITY, 0.0);
        }
        double clampedLength = Math.max(0.0, length);
        double radiusSq = radius * radius;
        if (clampedLength <= 0.0) {
            double distSq = pointAabbDistanceSquared(start, box);
            return new BeamHit(distSq <= radiusSq, distSq, 0.0);
        }

        double[] s = {start.x, start.y, start.z};
        double[] d = {dir.x * clampedLength, dir.y * clampedLength, dir.z * clampedLength};
        double[] min = {box.minX, box.minY, box.minZ};
        double[] max = {box.maxX, box.maxY, box.maxZ};

        double[] breaks = new double[8];
        int count = 0;
        breaks[count++] = 0.0;
        breaks[count++] = 1.0;
        for (int axis = 0; axis < 3; axis++) {
            if (Math.abs(d[axis]) < 1.0E-12) continue;
            double tMin = (min[axis] - s[axis]) / d[axis];
            double tMax = (max[axis] - s[axis]) / d[axis];
            if (tMin > 0.0 && tMin < 1.0) breaks[count++] = tMin;
            if (tMax > 0.0 && tMax < 1.0) breaks[count++] = tMax;
        }
        java.util.Arrays.sort(breaks, 0, count);

        double bestDistSq = Double.POSITIVE_INFINITY;
        double bestT = 0.0;
        for (int i = 0; i < count - 1; i++) {
            double t0 = breaks[i];
            double t1 = breaks[i + 1];
            if (t1 < t0) continue;
            double tm = (t0 + t1) * 0.5;
            double quadA = 0.0;
            double quadB = 0.0;
            double quadC = 0.0;
            for (int axis = 0; axis < 3; axis++) {
                double coord = s[axis] + d[axis] * tm;
                double a;
                double b;
                if (coord < min[axis]) {
                    a = min[axis] - s[axis];
                    b = -d[axis];
                } else if (coord > max[axis]) {
                    a = s[axis] - max[axis];
                    b = d[axis];
                } else {
                    continue;
                }
                quadA += b * b;
                quadB += a * b;
                quadC += a * a;
            }
            double tStar;
            if (quadA > 1.0E-18) {
                tStar = -quadB / quadA;
                if (tStar < t0) tStar = t0;
                else if (tStar > t1) tStar = t1;
            } else {
                tStar = t0;
            }
            double distSq = quadraticValue(quadA, quadB, quadC, tStar);
            if (distSq < 0.0 && distSq > -1.0E-9) distSq = 0.0;
            if (distSq < bestDistSq) {
                bestDistSq = distSq;
                bestT = tStar;
            }
        }
        if (bestDistSq == Double.POSITIVE_INFINITY) {
            bestDistSq = pointAabbDistanceSquared(start, box);
            bestT = 0.0;
        }
        double along = Math.max(0.0, Math.min(clampedLength, bestT * clampedLength));
        boolean hit = bestDistSq <= radiusSq + 1.0E-9;
        return new BeamHit(hit, Math.max(0.0, bestDistSq), along);
    }

    private static double quadraticValue(double a, double b, double c, double t) {
        return a * t * t + 2.0 * b * t + c;
    }

    private static double pointAabbDistanceSquared(Vec3 point, AABB box) {
        double dx = Math.max(Math.max(box.minX - point.x, 0.0), point.x - box.maxX);
        double dy = Math.max(Math.max(box.minY - point.y, 0.0), point.y - box.maxY);
        double dz = Math.max(Math.max(box.minZ - point.z, 0.0), point.z - box.maxZ);
        return dx * dx + dy * dy + dz * dz;
    }

    /** Count walls strictly at or before a target's exact along-beam distance. */
    static int wallCountAt(List<Double> wallEntries, double alongDistance, int maxWalls) {
        if (wallEntries == null || wallEntries.isEmpty()) return 0;
        int count = 0;
        for (Double entry : wallEntries) {
            if (entry != null && entry <= alongDistance + 1.0E-4) count++;
        }
        return Math.max(0, Math.min(Math.max(0, maxWalls), count));
    }

    public static double markBonusWallMultiplier(int walls) {
        return walls >= 1 ? piercerWallMarkBonus() : 1.0;
    }

    public static float piercerDamage(boolean mythic, int stacks, int walls) {
        int clampedWalls = Math.max(0, Math.min(piercerMaxWalls(), walls));
        double base = piercerBaseDamage(mythic) * Math.pow(piercerWallAttenuation(), clampedWalls);
        double mark = Math.max(0, stacks) * piercerMarkDamage(mythic)
                * (walls >= 1 ? piercerWallMarkBonus() : 1.0);
        return (float) (base + mark);
    }

    public static int piercerCooldownSecondsFor(boolean mythic) {
        return piercerCooldownSeconds(mythic);
    }

    public static int windupTicksFor() {
        return windupTicks();
    }

    public static double windupRefundFractionFor() {
        return windupRefundFraction();
    }

    public static double windupCancelDamageFor() {
        return windupCancelDamage();
    }

    public static double windupSlowFractionFor() {
        return windupSlowFraction();
    }

    public static int repulseCooldownSecondsFor() {
        return (int) Math.round(repulseCooldownSeconds());
    }

    public static long repulseReadyAtMs(long nowMs) {
        return nowMs + Math.round(repulseCooldownSeconds() * 1000.0);
    }

    public static int lichtDurationTicksFor() {
        return lichtDurationTicks();
    }

    public static int lichtArrowsFor() {
        return lichtArrows();
    }

    public static double lichtVelocityMultiplierFor() {
        return lichtVelocityMultiplier();
    }

    /**
     * Pure state machine for wall attenuation:
     * 1 wall = 0.55x, 2 walls = 0.3025x, the 3rd solid block stops the beam;
     * any block with blast resistance >= 100 stops the beam immediately before
     * it is counted as a penetrated wall.
     */
    public static final class WallTrace {
        private final double attenuation;
        private final int maxWalls;
        private final float blastStop;
        private final double markBonus;
        private int walls;
        private boolean stopped;

        public WallTrace() {
            this(DEFAULT_PIERCER_WALL_ATTENUATION, (int) DEFAULT_PIERCER_MAX_WALLS,
                    (float) DEFAULT_PIERCER_BLAST_STOP, DEFAULT_PIERCER_WALL_MARK_BONUS);
        }

        public WallTrace(double attenuation, int maxWalls, float blastStop, double markBonus) {
            this.attenuation = attenuation;
            this.maxWalls = Math.max(0, maxWalls);
            this.blastStop = blastStop;
            this.markBonus = markBonus;
        }

        public void encounterSolidBlock(float blastResistance) {
            if (stopped) return;
            if (blastResistance >= blastStop) {
                stopped = true;
                return;
            }
            if (walls >= maxWalls) {
                stopped = true;
                return;
            }
            walls++;
        }

        public int walls() {
            return walls;
        }

        public boolean stopped() {
            return stopped;
        }

        public double damageMultiplier() {
            return Math.pow(attenuation, walls);
        }

        public double markBonusMultiplier() {
            return walls >= 1 ? markBonus : 1.0;
        }
    }

    // ------------------------------------------------------------------
    // State records / classes
    // ------------------------------------------------------------------

    private record MarkKey(UUID shooter, UUID victim) {
    }

    private static final class SoulMark {
        int stacks;
        final long expiresAtMs;
        final ServerLevel level;
        final boolean mythic;

        SoulMark(int stacks, long expiresAtMs, ServerLevel level, boolean mythic) {
            this.stacks = stacks;
            this.expiresAtMs = expiresAtMs;
            this.level = level;
            this.mythic = mythic;
        }
    }

    private static final class ArrowState {
        final AbstractArrow arrow;
        final UUID shooter;
        final boolean mythic;
        final boolean seele;
        final int marksToApply;
        final boolean detonateAllowed;
        final int pierceRemaining;
        final long createdMs;
        final UUID excludedVictim;

        ArrowState(AbstractArrow arrow, UUID shooter, boolean mythic, boolean seele,
                   int marksToApply, boolean detonateAllowed,
                   int pierceRemaining, long createdMs, UUID excludedVictim) {
            this.arrow = arrow;
            this.shooter = shooter;
            this.mythic = mythic;
            this.seele = seele;
            this.marksToApply = marksToApply;
            this.detonateAllowed = detonateAllowed;
            this.pierceRemaining = pierceRemaining;
            this.createdMs = createdMs;
            this.excludedVictim = excludedVictim;
        }
    }

    private static final class PendingArrow {
        final UUID owner;
        final ServerLevel level;
        final ItemStack pickupStack;
        final ItemStack weaponStack;
        final Vec3 start;
        final Vec3 velocity;
        final boolean crit;
        final double baseDamage;
        final int knockback;
        final int fireTicks;
        final boolean mythic;
        final boolean seele;
        final int marksToApply;
        final boolean detonateAllowed;
        final int pierceRemaining;
        final UUID excludedVictim;

        PendingArrow(UUID owner, ServerLevel level, ItemStack pickupStack, ItemStack weaponStack,
                     Vec3 start, Vec3 velocity, boolean crit,
                     double baseDamage, int knockback, int fireTicks,
                     boolean mythic, boolean seele,
                     int marksToApply, boolean detonateAllowed, int pierceRemaining,
                     UUID excludedVictim) {
            this.owner = owner;
            this.level = level;
            this.pickupStack = pickupStack;
            this.weaponStack = weaponStack;
            this.start = start;
            this.velocity = velocity;
            this.crit = crit;
            this.baseDamage = baseDamage;
            this.knockback = knockback;
            this.fireTicks = fireTicks;
            this.mythic = mythic;
            this.seele = seele;
            this.marksToApply = marksToApply;
            this.detonateAllowed = detonateAllowed;
            this.pierceRemaining = pierceRemaining;
            this.excludedVictim = excludedVictim;
        }
    }

    private static final class LichtRegen {
        int arrowsRemaining;
        final long expiresAtMs;

        LichtRegen(int arrowsRemaining, long expiresAtMs) {
            this.arrowsRemaining = arrowsRemaining;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static final class PiercerWindup {
        final ServerPlayer player;
        final ServerLevel level;
        final UUID owner;
        final ItemStack bowStack;
        final boolean mythic;
        final boolean ginrei;
        final long startTick;

        PiercerWindup(ServerPlayer player, ServerLevel level, ItemStack bowStack,
                      boolean mythic, boolean ginrei, long startTick) {
            this.player = player;
            this.level = level;
            this.owner = player.getUUID();
            this.bowStack = bowStack.copy();
            this.mythic = mythic;
            this.ginrei = ginrei;
            this.startTick = startTick;
        }
    }

    private static final class BeamSegment {
        final Display.ItemDisplay core;
        final Display.ItemDisplay sheath;
        final double alongStart;
        final float length;
        final float coreW;
        final float sheathW;
        final int dim;

        BeamSegment(Display.ItemDisplay core, Display.ItemDisplay sheath, double alongStart,
                    float length, float coreW, float sheathW, int dim) {
            this.core = core;
            this.sheath = sheath;
            this.alongStart = alongStart;
            this.length = length;
            this.coreW = coreW;
            this.sheathW = sheathW;
            this.dim = dim;
        }
    }

    private static final class CeroBeam {
        static final int LIFETIME_TICKS = 12;

        final UUID owner;
        final ServerLevel level;
        final Vec3 start;
        final Vec3 dir;
        final boolean mythic;
        final boolean ginrei;
        final List<BeamSegment> segments;
        int age;

        CeroBeam(UUID owner, ServerLevel level, Vec3 start, Vec3 dir,
                 boolean mythic, boolean ginrei, List<BeamSegment> segments) {
            this.owner = owner;
            this.level = level;
            this.start = start;
            this.dir = dir;
            this.mythic = mythic;
            this.ginrei = ginrei;
            this.segments = segments;
        }
    }

    @Override
    public RelicType type() {
        return RelicType.SOULREAPER_BOW;
    }

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean ignoredMythic) {
        soulPiercerStart(sp, sl);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        return false;
    }

    @Override
    public void onBowProjectileHit(ServerPlayer shooter, LivingEntity victim,
                                   AbstractArrow arrow, boolean mythic) {
        onProjectileHit(shooter, victim, arrow);
    }

    @Override
    public void onArrowShot(ServerPlayer shooter, AbstractArrow arrow,
                            BowShotMeta meta, boolean mythic) {
        if (shooter == null || arrow == null || meta == null) return;
        // Synthetic Licht continuation arrows are pre-registered.
        if (arrowStates.containsKey(arrow.getUUID())) return;
        if (arrowStates.size() > 4096) arrowStates.clear();

        ItemStack fired = arrow.getWeaponItem();
        if (fired == null || fired.isEmpty()) return;
        boolean bowMythic = fired.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)
                || ctx.relics().isMythicStack(fired);
        if (!fired.is(RelicboundItems.SOULREAPER_BOW) && !bowMythic
                && !(fired.getItem() instanceof SoulreaperBowItem)) {
            return;
        }

        ServerLevel sl = (ServerLevel) shooter.level();
        Vec3 delta = arrow.getDeltaMovement();

        boolean seele = false;
        if (ctx.canUseRelic(shooter)) {
            LichtRegen licht = lichtRegen.get(shooter.getUUID());
            if (licht != null) {
                if (System.currentTimeMillis() > licht.expiresAtMs || licht.arrowsRemaining <= 0) {
                    lichtRegen.remove(shooter.getUUID());
                } else if (meta.fullDraw()) {
                    licht.arrowsRemaining--;
                    if (licht.arrowsRemaining <= 0) lichtRegen.remove(shooter.getUUID());
                    seele = true;
                    // Licht arrows keep normal ballistic gravity; only speed + trail change.
                    delta = delta.scale(lichtVelocityMultiplier());
                    sl.playSound(null, shooter.blockPosition(),
                            SoundEvents.AMETHYST_BLOCK_RESONATE, SoundSource.PLAYERS, 0.8f, 1.5f);
                    shooter.sendSystemMessage(Component.literal(weaponPrefix(fired, bowMythic)
                                    + " Licht Arrow").withStyle(ChatFormatting.AQUA), true);
                }
            }
        }
        arrow.setDeltaMovement(delta);
        arrow.hurtMarked = true;

        int marks = meta.marksToApply();
        int pierce = seele ? Math.max(0, arrow.getPierceLevel()) + lichtExtraPierce() : 0;
        ArrowState state = new ArrowState(arrow, shooter.getUUID(), bowMythic, seele,
                marks, meta.detonateAllowed(), pierce, System.currentTimeMillis(), null);
        arrowStates.put(arrow.getUUID(), state);
    }

    @Override
    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || sl == null || source == null || amount <= 0.0f) return;
        Entity direct = source.getDirectEntity();
        LivingEntity attacker = direct instanceof LivingEntity living && living != victim
                ? living : null;
        boolean blocked = attacker != null && victim.isBlocking()
                && ctx.isTargetBlockingFrom(victim, attacker.position());
        if (blocked) return;
        if (attacker != null && ctx.isFriendly(victim, attacker)) return;
        boolean meleeHit = attacker != null && attacker.distanceTo(victim) <= 6.0;
        PiercerWindup windup = windups.get(victim.getUUID());
        if (windup != null && (meleeHit || amount >= windupCancelDamage())) {
            windups.remove(victim.getUUID());
            cancelWindupWithRefund(victim, windup, sl);
        }

        if (!holdsSoulreaperBow(victim)) return;
        if (attacker == null) return;
        if (attacker.distanceTo(victim) > repulseTriggerRange()) return;
        if (!ctx.canUseRelic(victim)) return;
        triggerSoulRepulse(victim, sl);
    }

    @Override
    public boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        return sp != null && windups.containsKey(sp.getUUID());
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        long now = System.currentTimeMillis();
        int marked = 0;
        for (Map.Entry<MarkKey, SoulMark> entry : soulMarks.entrySet()) {
            if (!entry.getKey().shooter().equals(sp.getUUID())) continue;
            if (entry.getValue().expiresAtMs > now) marked++;
        }
        int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.SOULREAPER_BOW.ability2CooldownKey);
        String base = "Marks: " + marked + " | " + (cd > 0 ? "Piercer: " + cd + "s" : "Piercer: ready");
        LichtRegen licht = lichtRegen.get(sp.getUUID());
        if (licht != null && licht.expiresAtMs > now && licht.arrowsRemaining > 0) {
            base += " | Licht: " + licht.arrowsRemaining;
        }
        return base;
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killed == null) return;
        UUID victimId = killed.getUUID();
        soulMarks.keySet().removeIf(key -> key.victim().equals(victimId));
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
        for (PiercerWindup windup : windups.values()) {
            removeWindupSlow(windup.player);
            if (server != null) {
                ServerPlayer online = server.getPlayerList().getPlayer(windup.owner);
                if (online != null) removeWindupSlow(online);
            }
        }
        windups.clear();
        for (CeroBeam beam : ceroBeams) {
            discardBeam(beam);
        }
        ceroBeams.clear();
        soulMarks.clear();
        arrowStates.clear();
        pendingArrows.clear();
        lichtRegen.clear();
        repulseReadyAt.clear();
        SoulreaperBowItem.clearAll();
    }

    @Override
    public void cleanupPlayer(UUID uuid) {
        if (uuid == null) return;
        PiercerWindup windup = windups.remove(uuid);
        if (windup != null) {
            removeWindupSlow(windup.player);
            if (windup.level.getServer() != null) {
                ServerPlayer online = windup.level.getServer().getPlayerList().getPlayer(uuid);
                if (online != null) removeWindupSlow(online);
            }
        }
        soulMarks.entrySet().removeIf(e ->
                e.getKey().shooter().equals(uuid) || e.getKey().victim().equals(uuid));
        arrowStates.entrySet().removeIf(e -> e.getValue().shooter.equals(uuid));
        pendingArrows.removeIf(p -> p.owner.equals(uuid));
        lichtRegen.remove(uuid);
        repulseReadyAt.remove(uuid);
        discardOwnerCeroBeams(uuid);
        SoulreaperBowItem.forgetShooter(uuid);
    }

    @Override
    public void tick(MinecraftServer server) {
        processPendingArrows(server);
        tickCeroBeams();
        tickWindups(server);
        pruneMarks();
        tickArrows();
        pruneTimedState();
    }

    // ------------------------------------------------------------------
    // Soul Mark / draw rhythm / bounce
    // ------------------------------------------------------------------

    private void onProjectileHit(ServerPlayer shooter, LivingEntity victim, AbstractArrow arrow) {
        if (shooter == null || victim == null || arrow == null) return;
        ArrowState existingState = arrowStates.get(arrow.getUUID());
        if (existingState != null && existingState.excludedVictim != null
                && existingState.excludedVictim.equals(victim.getUUID())) {
            // Continuation arrows explicitly never double-hit the original victim.
            arrowStates.remove(arrow.getUUID());
            SoulreaperBowItem.forgetArrow(arrow.getUUID());
            arrow.discard();
            return;
        }
        ArrowState state = arrowStates.remove(arrow.getUUID());
        BowShotMeta meta = state == null ? SoulreaperBowItem.arrowMeta(arrow.getUUID()) : null;
        SoulreaperBowItem.forgetArrow(arrow.getUUID());
        if (state == null) {
            if (meta == null) return;
            ItemStack fired = arrow.getWeaponItem();
            if (fired == null || (!fired.is(RelicboundItems.SOULREAPER_BOW)
                    && !fired.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)
                    && !(fired.getItem() instanceof SoulreaperBowItem))) {
                return;
            }
            boolean bowMythic = fired.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)
                    || ctx.relics().isMythicStack(fired);
            state = new ArrowState(arrow, shooter.getUUID(), bowMythic, false,
                    meta.marksToApply(), meta.detonateAllowed(), 0,
                    System.currentTimeMillis(), null);
        }
        if (!ctx.canUseRelic(shooter)) return;
        if (ctx.isFriendly(shooter, victim)) return;
        ServerLevel sl = victim.level() instanceof ServerLevel victimLevel
                ? victimLevel
                : (arrow.level() instanceof ServerLevel arrowLevel ? arrowLevel : null);
        if (sl == null) return;
        long now = System.currentTimeMillis();
        boolean mythic = state.mythic;
        boolean anyDetonation = false;

        // Cross-archer detonation: 50% normally, 100% when the mark owner is
        // friendly to the current shooter (2v2 OPAC / Duel combo).
        if (state.detonateAllowed) {
            List<MarkKey> crossKeys = new ArrayList<>();
            for (MarkKey key : soulMarks.keySet()) {
                if (!key.victim().equals(victim.getUUID())) continue;
                if (key.shooter().equals(shooter.getUUID())) continue;
                crossKeys.add(key);
            }
            for (MarkKey key : crossKeys) {
                SoulMark mark = soulMarks.remove(key);
                if (mark == null) continue;
                if (mark.expiresAtMs <= now) continue;
                int stacks = mark.stacks;
                if (stacks <= 0) continue;
                ServerPlayer owner = sl.getServer() == null ? null
                        : sl.getServer().getPlayerList().getPlayer(key.shooter());
                boolean friendly = owner != null && ctx.isFriendly(owner, shooter);
                if (!friendly) {
                    friendly = OpacPartyCompat.areSameOrAllyParty(
                            sl.getServer(), key.shooter(), shooter.getUUID());
                }
                double fraction = crossArcherFraction(friendly);
                float dmg = markDetonationDamage(mark.mythic, stacks, fraction);
                ServerPlayer credit = owner != null ? owner : shooter;
                if (dmg > 0) ctx.dealArmorPiercing(credit, sl, victim, dmg, true);
                anyDetonation = true;
                spawnMarkDetonationFx(sl, victim);
            }
        }

        // Owned Soul Mark application / 2nd-hit detonation.
        if (state.marksToApply > 0) {
            MarkKey ownKey = new MarkKey(shooter.getUUID(), victim.getUUID());
            SoulMark existing = soulMarks.get(ownKey);
            if (existing != null && existing.expiresAtMs <= now) {
                soulMarks.remove(ownKey);
                existing = null;
            }
            int maxStacks = maxMarkStacks(mythic);
            int incoming = Math.min(state.marksToApply, maxStacks);
            if (existing != null && existing.stacks > 0) {
                int total = nextMarkStacks(existing.stacks, incoming, maxStacks);
                soulMarks.remove(ownKey);
                float dmg = markDetonationDamage(mythic, total, 1.0);
                if (dmg > 0) ctx.dealArmorPiercing(shooter, sl, victim, dmg, true);
                anyDetonation = true;
                spawnMarkDetonationFx(sl, victim);
                sl.playSound(null, victim.blockPosition(), SoundEvents.SOUL_ESCAPE.value(),
                        SoundSource.PLAYERS, 0.8f, 0.8f);
            } else {
                int stacks = nextMarkStacks(0, incoming, maxStacks);
                long expires = now + markDurationMs(mythic);
                soulMarks.put(ownKey, new SoulMark(stacks, expires, sl, mythic));
                // 1.5s Glowing ONLY (no global wallhack) + 2s Wither I.
                victim.addEffect(new MobEffectInstance(MobEffects.GLOWING,
                        markRevealTicks(), 0, false, false, true));
                victim.addEffect(new MobEffectInstance(MobEffects.WITHER,
                        markWitherTicks(), 0, false, false, true));
                spawnMarkApplyFx(sl, victim);
                sl.playSound(null, victim.blockPosition(), SoundEvents.SOUL_ESCAPE.value(),
                        SoundSource.PLAYERS, 0.45f, 1.25f);
            }
        }

        if (anyDetonation) {
            LivingEntity bounce = ctx.nearestEnemyWithLos(shooter, sl,
                    victim.getBoundingBox().getCenter(), markRicochetRadius(),
                    Set.of(victim.getUUID(), shooter.getUUID()));
            if (bounce != null) {
                ctx.dealArmorPiercing(shooter, sl, bounce,
                        (float) markRicochetDamage(mythic), true);
                Vec3 from = victim.getBoundingBox().getCenter();
                Vec3 to = bounce.getBoundingBox().getCenter();
                ctx.beam(sl, from, to, new DustParticleOptions(CYAN, 0.85f),
                        ParticleTypes.SOUL_FIRE_FLAME);
                sl.sendParticles(ParticleTypes.END_ROD,
                        bounce.getX(), bounce.getY() + 1.0, bounce.getZ(),
                        8, 0.25, 0.35, 0.25, 0.02);
                sl.playSound(null, bounce.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                        SoundSource.PLAYERS, 0.6f, 1.6f);
            }
        }

        // Licht pierceLevel +1: continue the same arrow from just outside the
        // original victim's hitbox, explicitly excluding that victim.
        if (state.seele && state.pierceRemaining > 0 && sl.getServer() != null) {
            ItemStack weapon = arrow.getWeaponItem();
            ItemStack pickup = arrow.getPickupItemStackOrigin();
            if (weapon != null && !weapon.isEmpty()) {
                Vec3 vel = arrow.getDeltaMovement();
                Vec3 dir = vel.lengthSqr() > 1.0E-6 ? vel.normalize() : arrow.getLookAngle();
                if (dir.lengthSqr() < 1.0E-6) dir = new Vec3(0, 0, 1);
                AABB bb = victim.getBoundingBox();
                double extent = Math.abs(dir.x) * (bb.maxX - bb.minX) * 0.5
                        + Math.abs(dir.y) * (bb.maxY - bb.minY) * 0.5
                        + Math.abs(dir.z) * (bb.maxZ - bb.minZ) * 0.5;
                Vec3 startPos = bb.getCenter().add(dir.scale(extent + 0.35));
                double baseDamage = readArrowBaseDamage(arrow);
                int punch = enchantLevel(weapon, Enchantments.PUNCH);
                int fireTicks = arrow.getRemainingFireTicks();
                pendingArrows.add(new PendingArrow(shooter.getUUID(), sl,
                        pickup == null ? ItemStack.EMPTY : pickup.copy(), weapon.copy(),
                        startPos, vel, arrow.isCritArrow(),
                        baseDamage, punch, fireTicks,
                        mythic, true, state.marksToApply,
                        state.detonateAllowed, state.pierceRemaining - 1,
                        victim.getUUID()));
                arrow.discard();
            }
        }
    }

    private static final VarHandle ARROW_BASE_DAMAGE = resolveArrowBaseDamage();

    private static VarHandle resolveArrowBaseDamage() {
        try {
            return MethodHandles.privateLookupIn(AbstractArrow.class, MethodHandles.lookup())
                    .findVarHandle(AbstractArrow.class, "baseDamage", double.class);
        } catch (Throwable ignored) {
            // Reflection-free fallback: vanilla arrows default to 2.0.
            return null;
        }
    }

    private static double readArrowBaseDamage(AbstractArrow arrow) {
        if (arrow == null) return 2.0;
        VarHandle handle = ARROW_BASE_DAMAGE;
        if (handle != null) {
            try {
                return (double) handle.get(arrow);
            } catch (Throwable ignored) {
                // Fallback below.
            }
        }
        return 2.0;
    }

    private static int enchantLevel(ItemStack stack, ResourceKey<Enchantment> key) {
        if (stack == null || stack.isEmpty() || key == null) return 0;
        ItemEnchantments ench = stack.getOrDefault(DataComponents.ENCHANTMENTS,
                ItemEnchantments.EMPTY);
        for (var entry : ench.entrySet()) {
            if (entry.getKey().is(key)) return entry.getIntValue();
        }
        return 0;
    }

    private void spawnMarkApplyFx(ServerLevel sl, LivingEntity victim) {
        sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                victim.getX(), victim.getY() + 1.0, victim.getZ(),
                6, 0.25, 0.3, 0.25, 0.02);
    }

    private void spawnMarkDetonationFx(ServerLevel sl, LivingEntity victim) {
        sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                victim.getX(), victim.getY() + 1.0, victim.getZ(),
                14, 0.35, 0.45, 0.35, 0.03);
        sl.sendParticles(ParticleTypes.END_ROD,
                victim.getX(), victim.getY() + 1.0, victim.getZ(),
                8, 0.28, 0.35, 0.28, 0.02);
    }

    /** Lifetime upkeep: prune expired/dead marks only (no per-tick redraw). */
    private void pruneMarks() {
        if (soulMarks.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<MarkKey, SoulMark>> it = soulMarks.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<MarkKey, SoulMark> entry = it.next();
            MarkKey key = entry.getKey();
            SoulMark mark = entry.getValue();
            if (mark.expiresAtMs <= now) {
                it.remove();
                continue;
            }
            Entity victimEntity = mark.level.getEntity(key.victim());
            if (!(victimEntity instanceof LivingEntity victim)
                    || !victim.isAlive() || victim.isRemoved()) {
                it.remove();
            }
        }
    }

    private int consumeOwnMarks(ServerPlayer shooter, LivingEntity victim) {
        MarkKey key = new MarkKey(shooter.getUUID(), victim.getUUID());
        SoulMark mark = soulMarks.remove(key);
        if (mark == null) return 0;
        if (mark.expiresAtMs <= System.currentTimeMillis()) return 0;
        return Math.max(0, mark.stacks);
    }

    // ------------------------------------------------------------------
    // Point-blank Soul Repulse
    // ------------------------------------------------------------------

    private boolean holdsSoulreaperBow(ServerPlayer sp) {
        return isBow(sp);
    }

    private static boolean isSoulreaperBowStack(ItemStack stack) {
        return stack != null && (stack.is(RelicboundItems.SOULREAPER_BOW)
                || stack.is(RelicboundItems.MYTHIC_SOULREAPER_BOW));
    }

    /** Two-handed server-side bow validation (main-hand empty offhand / offhand non-weapon main). */
    private boolean isBow(ServerPlayer sp) {
        if (sp == null) return false;
        ItemStack main = sp.getMainHandItem();
        ItemStack off = sp.getOffhandItem();
        if (isSoulreaperBowStack(main)) {
            return off == null || off.isEmpty();
        }
        if (isSoulreaperBowStack(off)) {
            return !ctx.isHeldWeaponOrRelic(main);
        }
        return false;
    }

    private void triggerSoulRepulse(ServerPlayer victim, ServerLevel sl) {
        long now = System.currentTimeMillis();
        Long ready = repulseReadyAt.get(victim.getUUID());
        if (ready != null && now < ready) return;
        repulseReadyAt.put(victim.getUUID(), repulseReadyAtMs(now));

        Vec3 center = victim.position().add(0, 0.5, 0);
        double radius = repulseRadius();
        AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> ctx.isAttackableTarget(victim, e))) {
            if (!victim.hasLineOfSight(e)) continue;
            Vec3 delta = e.position().subtract(victim.position());
            Vec3 push = new Vec3(delta.x, 0, delta.z);
            if (push.lengthSqr() < 1.0E-4) {
                Vec3 look = victim.getLookAngle();
                push = new Vec3(look.x, 0, look.z);
                if (push.lengthSqr() < 1.0E-4) push = new Vec3(0, 0, 1);
            }
            push = push.normalize();
            if (e instanceof ServerPlayer victimPlayer) {
                ctx.grantGrimExemption(victimPlayer, 1200L);
            }
            e.setDeltaMovement(push.x * repulsePushHorizontal(),
                    repulsePushLift(), push.z * repulsePushHorizontal());
            e.hurtMarked = true;
            ctx.dealArmorPiercing(victim, sl, e, (float) repulseDamage(), true);
            sl.sendParticles(ParticleTypes.GUST, e.getX(), e.getY() + 0.5, e.getZ(),
                    1, 0.05, 0.05, 0.05, 0.0);
        }

        DustParticleOptions aqua = new DustParticleOptions(CYAN, 1.0f);
        for (int deg = 0; deg < 360; deg += 15) {
            double rad = Math.toRadians(deg);
            Vec3 p = center.add(Math.cos(rad) * 1.25, 0.15, Math.sin(rad) * 1.25);
            sl.sendParticles(aqua, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            if (deg % 45 == 0) {
                sl.sendParticles(ParticleTypes.SMALL_GUST, p.x, p.y + 0.2, p.z,
                        1, 0.05, 0.1, 0.05, 0.02);
            }
        }
        sl.sendParticles(ParticleTypes.GUST, center.x, center.y, center.z,
                1, 0.1, 0.1, 0.1, 0.0);
        sl.playSound(null, victim.blockPosition(), SoundEvents.WIND_CHARGE_BURST.value(),
                SoundSource.PLAYERS, 1.0f, 1.25f);
        victim.sendSystemMessage(Component.literal("[Soulreaper] Soul Repulse!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    // ------------------------------------------------------------------
    // Soul Piercer windup
    // ------------------------------------------------------------------

    private void soulPiercerStart(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || sl == null) return;
        if (!isBow(sp)) return;
        if (windups.containsKey(sp.getUUID())) return;
        if (!ctx.canUseRelic(sp)) return;
        ItemStack bow = activeBow(sp);
        if (!isSoulreaperBowStack(bow)) return;
        boolean mythic = bow.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)
                || ctx.relics().isMythicStack(bow);
        boolean infinity = hasInfinity(bow);
        int cost = piercerArrowCost();
        if (!sp.isCreative() && !infinity && ctx.countArrows(sp) < cost) {
            sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer needs 1 arrow.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        if (!ctx.tryAbility(sp, RelicType.SOULREAPER_BOW.ability2CooldownKey,
                piercerCooldownSeconds(mythic))) {
            return;
        }
        if (!sp.isCreative() && !infinity) ctx.consumeArrows(sp, cost);
        if (sp.isUsingItem()) sp.stopUsingItem();

        PiercerWindup windup = new PiercerWindup(sp, sl, bow, mythic,
                hasGinreiKojakuReskin(bow), ctx.serverTick(sl));
        windups.put(sp.getUUID(), windup);
        applyWindupSlow(sp);
        Vec3 eye = sp.getEyePosition();
        sl.sendParticles(ParticleTypes.END_ROD, eye.x, eye.y, eye.z,
                6, 0.12, 0.12, 0.12, 0.01);
        sl.sendParticles(new DustParticleOptions(CYAN, 0.85f), eye.x, eye.y, eye.z,
                5, 0.1, 0.1, 0.1, 0.01);
        sl.playSound(null, sp.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                SoundSource.PLAYERS, 0.4f, 0.75f);
        sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer — charging!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private static void applyWindupSlow(ServerPlayer sp) {
        if (sp == null) return;
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance == null) return;
        instance.addOrUpdateTransientModifier(new AttributeModifier(
                WINDUP_SLOW_ID, -windupSlowFraction(),
                AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
    }

    private static void removeWindupSlow(ServerPlayer sp) {
        if (sp == null) return;
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance != null) instance.removeModifier(WINDUP_SLOW_ID);
    }

    private void cancelWindupWithRefund(ServerPlayer sp, PiercerWindup windup, ServerLevel sl) {
        removeWindupSlow(sp);
        removeWindupSlow(windup.player);
        ctx.refundAbility(sp, RelicType.SOULREAPER_BOW.ability2CooldownKey,
                windupRefundFraction());
        sl.playSound(null, sp.blockPosition(), SoundEvents.FIRE_EXTINGUISH,
                SoundSource.PLAYERS, 0.8f, 1.4f);
        sl.sendParticles(ParticleTypes.SMOKE, sp.getX(), sp.getY() + 1.0, sp.getZ(),
                8, 0.2, 0.25, 0.2, 0.02);
        sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer interrupted.")
                .withStyle(ChatFormatting.GRAY), true);
    }

    private boolean holdsWindupBow(ServerPlayer sp, PiercerWindup windup) {
        if (sp == null || windup == null) return false;
        if (!isBow(sp)) return false;
        ItemStack active = activeBow(sp);
        return active != null && !active.isEmpty()
                && active.is(windup.bowStack.getItem());
    }

    private void tickWindups(MinecraftServer server) {
        if (windups.isEmpty() || server == null) return;
        Iterator<Map.Entry<UUID, PiercerWindup>> it = windups.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PiercerWindup> entry = it.next();
            PiercerWindup windup = entry.getValue();
            ServerPlayer sp = server.getPlayerList().getPlayer(windup.owner);
            if (sp == null || sp.isDeadOrDying() || sp.isSpectator() || sp.level() != windup.level) {
                it.remove();
                removeWindupSlow(windup.player);
                if (sp != null) removeWindupSlow(sp);
                continue;
            }
            if (!holdsWindupBow(sp, windup)) {
                it.remove();
                cancelWindupWithRefund(sp, windup, windup.level);
                continue;
            }
            if (sp.isShiftKeyDown()) {
                it.remove();
                cancelWindupWithRefund(sp, windup, windup.level);
                continue;
            }
            long elapsed = ctx.serverTick(windup.level) - windup.startTick;
            int total = Math.max(1, windupTicks());
            if (elapsed >= total) {
                it.remove();
                removeWindupSlow(sp);
                removeWindupSlow(windup.player);
                releaseSoulPiercer(sp, windup.level, windup);
                continue;
            }
            applyWindupSlow(sp);
            int tickIndex = (int) Math.max(0, elapsed);
            drawWindupPreview(sp, windup.level, tickIndex, total);
            float pitch = 0.75f + (float) (elapsed + 1) * (0.9f / total);
            windup.level.playSound(null, sp.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.PLAYERS, 0.28f, pitch);
        }
    }

    private void drawWindupPreview(ServerPlayer sp, ServerLevel sl, int tickIndex, int totalTicks) {
        Vec3 start = sp.getEyePosition();
        Vec3 dir = sp.getLookAngle();
        if (dir.lengthSqr() < 1.0E-6) return;
        dir = dir.normalize();
        double maxRange = windupLaserRange();
        Vec3 rawEnd = start.add(dir.scale(maxRange));
        var hit = sl.clip(new ClipContext(start, rawEnd, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, sp));
        double length = hit.getType() == HitResult.Type.BLOCK
                ? Math.max(0.0, start.distanceTo(hit.getLocation())) : maxRange;
        if (length < 0.1) return;
        int steps = Math.max(2, (int) (length / 0.65));
        DustParticleOptions cyan = new DustParticleOptions(GINREI_CYAN, 0.7f);
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            Vec3 p = start.lerp(rawEnd, t * (length / Math.max(0.1, maxRange)));
            sl.sendParticles(ParticleTypes.END_ROD, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 3 == 0) {
                sl.sendParticles(cyan, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            }
            if (i % 5 == 0) {
                sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.x, p.y, p.z,
                        1, 0.0, 0.0, 0.0, 0.0);
            }
        }
        sl.sendParticles(ParticleTypes.END_ROD, start.x, start.y, start.z,
                2, 0.12, 0.1, 0.12, 0.01);
        sl.sendParticles(ParticleTypes.ELECTRIC_SPARK, start.x, start.y, start.z,
                1, 0.08, 0.08, 0.08, 0.01);
    }

    // ------------------------------------------------------------------
    // Soul Piercer release
    // ------------------------------------------------------------------

    /** Actual VoxelShape wall trace: contiguous solid segments, one wall per segment. */
    private BeamWallTrace traceBeamWalls(ServerPlayer sp, ServerLevel sl, Vec3 start,
                                        Vec3 dir, double range) {
        WallTrace trace = new WallTrace(piercerWallAttenuation(), piercerMaxWalls(),
                piercerBlastStop(), piercerWallMarkBonus());
        List<Double> wallEntries = new ArrayList<>();
        double effectiveDist = range;
        double cursor = 0.0;
        int guard = 0;
        while (cursor < range - 1.0E-4
                && guard++ < RelicWeaponContext.MAX_STEP_ITERATIONS) {
            Vec3 from = start.add(dir.scale(cursor));
            Vec3 end = start.add(dir.scale(range));
            BlockHitResult hit = sl.clip(new ClipContext(from, end,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
            if (hit.getType() != HitResult.Type.BLOCK) break;
            double entryDist = cursor + from.distanceTo(hit.getLocation());
            if (entryDist > range + 1.0E-4) break;
            BlockPos bp = hit.getBlockPos();
            BlockState state = sl.getBlockState(bp);
            int before = trace.walls();
            trace.encounterSolidBlock(state.getBlock().getExplosionResistance());
            if (trace.stopped()) {
                effectiveDist = Math.max(0.0, entryDist);
                break;
            }
            if (trace.walls() > before) wallEntries.add(entryDist);
            // Skip the whole contiguous solid segment using actual collision
            // boxes (ignores air above slabs/carpets, merges diagonal cells).
            double probe = entryDist + 0.02;
            while (probe <= range
                    && pointInCollision(sl, start.add(dir.scale(probe)))) {
                probe += 0.04;
            }
            cursor = Math.max(cursor + 0.05, probe);
        }
        return new BeamWallTrace(trace, wallEntries, effectiveDist);
    }

    private static boolean pointInCollision(ServerLevel sl, Vec3 p) {
        BlockPos bp = BlockPos.containing(p);
        BlockState state = sl.getBlockState(bp);
        if (state.isAir()) return false;
        var shape = state.getCollisionShape(sl, bp);
        if (shape.isEmpty()) return false;
        double lx = p.x - bp.getX();
        double ly = p.y - bp.getY();
        double lz = p.z - bp.getZ();
        for (AABB box : shape.toAabbs()) {
            if (box.contains(lx, ly, lz)) return true;
        }
        return false;
    }

    private record BeamWallTrace(WallTrace trace, List<Double> wallEntries, double effectiveDist) {
    }

    private record BeamTarget(LivingEntity entity, double alongDistance) {
    }

    private void releaseSoulPiercer(ServerPlayer sp, ServerLevel sl, PiercerWindup windup) {
        boolean mythic = windup.mythic;
        boolean ginrei = windup.ginrei;
        Vec3 start = sp.getEyePosition();
        Vec3 dir = sp.getLookAngle();
        if (dir.lengthSqr() < 1.0E-6) dir = new Vec3(0, 0, 1);
        dir = dir.normalize();
        double range = piercerRange(mythic);
        BeamWallTrace beamTrace = traceBeamWalls(sp, sl, start, dir, range);
        WallTrace trace = beamTrace.trace();
        List<Double> wallEntries = beamTrace.wallEntries();
        double effectiveDist = Math.max(0.0, beamTrace.effectiveDist());
        double radius = piercerHitboxRadius(mythic);
        boolean anyMarkDetonated = false;

        AABB swept = new AABB(start, start.add(dir.scale(effectiveDist)))
                .inflate(radius + 0.5);
        List<BeamTarget> targets = new ArrayList<>();
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, swept,
                e -> ctx.isAttackableTarget(sp, e))) {
            BeamHit beamHit = testBeamCylinderHit(start, dir, effectiveDist, radius,
                    e.getBoundingBox());
            if (beamHit.hit()) {
                targets.add(new BeamTarget(e, beamHit.alongDistance()));
            }
        }
        targets.sort(Comparator.comparingDouble(BeamTarget::alongDistance));

        for (BeamTarget target : targets) {
            LivingEntity e = target.entity();
            int walls = wallCountAt(wallEntries, target.alongDistance(), trace.walls());
            int stacks = consumeOwnMarks(sp, e);
            boolean hadMark = stacks > 0;
            float total = piercerDamage(mythic, stacks, walls);
            e.invulnerableTime = 0;
            if (e instanceof ServerPlayer vp) {
                boolean wallbang = walls >= 1 || sl.clip(new ClipContext(start, vp.getEyePosition(),
                        ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp))
                        .getType() == HitResult.Type.BLOCK;
                ctx.recordAbilityHit(sp, vp, wallbang
                        ? AbilityKillKind.SOUL_PIERCER_WALLBANG : AbilityKillKind.SOUL_PIERCER);
            }
            boolean landed = ctx.dealSoulBeam(sp, sl, e, total, start, true);
            boolean killed = landed && !e.isAlive();
            sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                    e.getX(), e.getY() + 1.0, e.getZ(),
                    10, 0.3, 0.4, 0.3, 0.02);
            sl.sendParticles(new DustParticleOptions(CYAN, 0.8f),
                    e.getX(), e.getY() + 1.0, e.getZ(),
                    5, 0.25, 0.35, 0.25, 0.02);
            if (hadMark) {
                anyMarkDetonated = true;
                spawnMarkDetonationFx(sl, e);
            }
            if (hadMark || killed) {
                splashPiercer(sp, sl, e, mythic);
            }
        }

        float visibleLen = (float) Math.max(0.0, effectiveDist - 1.2);
        spawnCeroBeam(sp, sl, start, dir, effectiveDist, wallEntries, mythic, ginrei);
        Vec3 beamStart = start.add(dir.scale(1.2));
        if (visibleLen > 0.5f) {
            sl.sendParticles(ParticleTypes.SONIC_BOOM,
                    beamStart.x + dir.x * 1.5, beamStart.y + dir.y * 1.5,
                    beamStart.z + dir.z * 1.5, 1, 0.0, 0.0, 0.0, 0.0);
            ceroShockwaveRings(sl, beamStart, dir, visibleLen, mythic, ginrei);
        }
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.SOUL_PIERCER,
                SoundSource.PLAYERS, 1.2f, 0.75f);
        sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer!")
                .withStyle(ChatFormatting.LIGHT_PURPLE), true);

        if (mythic && anyMarkDetonated) {
            grantLichtRegen(sp, sl);
        }
    }

    private void splashPiercer(ServerPlayer sp, ServerLevel sl, LivingEntity center, boolean mythic) {
        double radius = piercerSplashRadius();
        float damage = (float) piercerSplashDamage(mythic);
        AABB splash = center.getBoundingBox().inflate(radius);
        for (LivingEntity s : sl.getEntitiesOfClass(LivingEntity.class, splash,
                e -> ctx.isAttackableTarget(sp, e) && e != center)) {
            s.invulnerableTime = 0;
            ctx.recordAbilityHit(sp, s, AbilityKillKind.SOUL_PIERCER);
            ctx.dealArmorPiercing(sp, sl, s, damage, true);
        }
        sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                center.getX(), center.getY() + 0.8, center.getZ(),
                20, 1.5, 0.5, 1.5, 0.05);
    }

    private void grantLichtRegen(ServerPlayer sp, ServerLevel sl) {
        int arrows = Math.max(1, lichtArrows());
        long expires = System.currentTimeMillis() + lichtDurationTicks() * 50L;
        lichtRegen.put(sp.getUUID(), new LichtRegen(arrows, expires));
        sl.playSound(null, sp.blockPosition(), SoundEvents.AMETHYST_BLOCK_RESONATE,
                SoundSource.PLAYERS, 1.0f, 1.5f);
        sp.sendSystemMessage(Component.literal(weaponPrefix(activeBow(sp), isMythicBow(sp))
                        + " Licht Regen — Licht Arrow x" + arrows)
                .withStyle(ChatFormatting.AQUA), true);
    }

    // ------------------------------------------------------------------
    // Arrow state upkeep / Licht continuation
    // ------------------------------------------------------------------

    private void processPendingArrows(MinecraftServer server) {
        if (pendingArrows.isEmpty()) return;
        List<PendingArrow> batch = new ArrayList<>(pendingArrows);
        pendingArrows.clear();
        for (PendingArrow p : batch) {
            ServerPlayer shooter = p.level.getServer() == null ? null
                    : p.level.getServer().getPlayerList().getPlayer(p.owner);
            if (shooter == null || shooter.isRemoved() || !shooter.isAlive()) continue;
            Arrow arrow = new Arrow(p.level, shooter, p.pickupStack, p.weaponStack);
            arrow.setPos(p.start.x, p.start.y, p.start.z);
            arrow.setDeltaMovement(p.velocity);
            arrow.setCritArrow(p.crit);
            arrow.setBaseDamage(p.baseDamage);
            arrow.setRemainingFireTicks(p.fireTicks);
            // Punch knockback rides on the copied weaponStack (firedFromWeapon);
            // p.knockback records the original level for parity.
            arrow.addTag(SoulreaperBowItem.SYNTHETIC_ARROW_TAG);
            ArrowState state = new ArrowState(arrow, p.owner, p.mythic, p.seele,
                    p.marksToApply, p.detonateAllowed,
                    p.pierceRemaining, System.currentTimeMillis(), p.excludedVictim);
            arrowStates.put(arrow.getUUID(), state);
            p.level.addFreshEntity(arrow);
        }
    }

    private void tickArrows() {
        if (arrowStates.isEmpty()) return;
        long now = System.currentTimeMillis();
        Iterator<Map.Entry<UUID, ArrowState>> it = arrowStates.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, ArrowState> entry = it.next();
            ArrowState state = entry.getValue();
            AbstractArrow arrow = state.arrow;
            if (arrow == null || arrow.isRemoved() || now - state.createdMs > 300_000L) {
                it.remove();
                SoulreaperBowItem.forgetArrow(entry.getKey());
                continue;
            }
            if (state.seele && arrow.level() instanceof ServerLevel sl) {
                Vec3 pos = arrow.position();
                sl.sendParticles(new DustParticleOptions(GINREI_CYAN, 0.85f),
                        pos.x, pos.y, pos.z, 2, 0.03, 0.03, 0.03, 0.0);
                sl.sendParticles(ParticleTypes.END_ROD, pos.x, pos.y, pos.z,
                        1, 0.02, 0.02, 0.02, 0.0);
            }
        }
    }

    private void pruneTimedState() {
        long now = System.currentTimeMillis();
        lichtRegen.entrySet().removeIf(e ->
                now > e.getValue().expiresAtMs || e.getValue().arrowsRemaining <= 0);
        repulseReadyAt.entrySet().removeIf(e -> now > e.getValue());
    }

    // ------------------------------------------------------------------
    // CeroBeam visuals (wall-segmented, attenuated / dimmed past walls)
    // ------------------------------------------------------------------

    private void spawnCeroBeam(ServerPlayer sp, ServerLevel sl, Vec3 start, Vec3 dir,
                               double effectiveDist, List<Double> wallEntries,
                               boolean mythic, boolean ginrei) {
        double beamStartDist = 1.2;
        if (effectiveDist <= beamStartDist + 0.1) return;
        Vec3 axis = dir.normalize();
        float coreW = ceroCoreWidthFor(mythic);
        float sheathW = ceroSheathWidthFor(mythic);

        List<Double> cuts = new ArrayList<>();
        cuts.add(beamStartDist);
        if (wallEntries != null) {
            for (double d : wallEntries) {
                if (d > beamStartDist + 0.1 && d < effectiveDist - 0.1
                        && d - cuts.get(cuts.size() - 1) > 0.15) {
                    cuts.add(d);
                }
            }
        }
        cuts.add(effectiveDist);

        ItemStack coreItem = ginrei ? new ItemStack(Items.CONCRETE.lightBlue())
                : new ItemStack(Items.SEA_LANTERN);
        ItemStack sheathItem = ginrei ? new ItemStack(Items.STAINED_GLASS.cyan())
                : new ItemStack(mythic ? Items.STAINED_GLASS.magenta() : Items.STAINED_GLASS.cyan());
        List<BeamSegment> segments = new ArrayList<>();
        for (int i = 0; i < cuts.size() - 1; i++) {
            double a = cuts.get(i);
            double b = cuts.get(i + 1);
            double segLen = b - a;
            if (segLen <= 0.05) continue;
            int dim = i;
            double widthFactor = beamWidthFactor(dim);
            float cw = (float) (coreW * widthFactor);
            float sw = (float) (sheathW * widthFactor);
            Vec3 center = start.add(axis.scale((a + b) * 0.5));
            Display.ItemDisplay core = ctx.spawnDisplay(sl, sp.getUUID(), coreItem,
                    center, 1.0f,
                    new Quaternionf().rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), vec(axis)),
                    ItemDisplayContext.NONE);
            Display.ItemDisplay sheath = ctx.spawnDisplay(sl, sp.getUUID(), sheathItem,
                    center, 1.0f,
                    new Quaternionf().rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), vec(axis)),
                    ItemDisplayContext.NONE);
            configureCeroDisplay(core, 2.4f, dim);
            configureCeroDisplay(sheath, 3.4f, dim);
            applyCeroTransform(core, axis, center, cw * 1.2f, (float) segLen, 0.0f);
            applyCeroTransform(sheath, axis, center, sw * 1.2f, (float) segLen, 0.0f);
            segments.add(new BeamSegment(core, sheath, a, (float) segLen, cw, sw, dim));
        }
        if (segments.isEmpty()) return;
        ceroBeams.add(new CeroBeam(sp.getUUID(), sl, start, axis, mythic, ginrei, segments));
    }

    private void configureCeroDisplay(Display.ItemDisplay display, float viewRange, int dim) {
        display.setBrightnessOverride(dim <= 0 ? Brightness.FULL_BRIGHT
                : new Brightness(Math.max(4, 15 - dim * 5), 15));
        display.setViewRange(viewRange);
        display.setBillboardConstraints(Display.BillboardConstraints.FIXED);
        display.setTransformationInterpolationDuration(1);
        display.setPosRotInterpolationDuration(1);
    }

    private void applyCeroTransform(Display.ItemDisplay display, Vec3 dir, Vec3 center,
                                    float width, float length, float twist) {
        if (display == null || display.isRemoved()) return;
        Quaternionf rot = new Quaternionf()
                .rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), vec(dir))
                .rotateZ(twist);
        display.setPos(center.x, center.y, center.z);
        display.setTransformation(new Transformation(new Vector3f(), rot,
                new Vector3f(width, width, length), new Quaternionf()));
    }

    /** Cross-section factor: flare to 1.25x for the first 3 ticks, then taper to 0.05x. */
    private static float ceroWidthFactor(int age) {
        if (age <= 2) return 1.25f;
        float t = Math.min(1.0f, (age - 2) / 10.0f);
        return 1.25f + (0.05f - 1.25f) * t;
    }

    private void tickCeroBeams() {
        Iterator<CeroBeam> it = ceroBeams.iterator();
        while (it.hasNext()) {
            CeroBeam b = it.next();
            boolean anyRemoved = false;
            for (BeamSegment seg : b.segments) {
                if (seg.core.isRemoved() || seg.sheath.isRemoved()) {
                    anyRemoved = true;
                    break;
                }
            }
            if (anyRemoved || b.age > CeroBeam.LIFETIME_TICKS) {
                it.remove();
                discardBeam(b);
                continue;
            }
            b.age++;
            float width = ceroWidthFactor(b.age);
            float twist = b.age * 0.45f;
            for (BeamSegment seg : b.segments) {
                Vec3 center = b.start.add(b.dir.scale(seg.alongStart + seg.length / 2.0));
                applyCeroTransform(seg.core, b.dir, center, seg.coreW * width, seg.length, -twist);
                applyCeroTransform(seg.sheath, b.dir, center, seg.sheathW * width, seg.length, twist * 3.0f);
            }
            spawnCeroHelix(b);
        }
    }

    private void spawnCeroHelix(CeroBeam b) {
        Vec3 u = perpendicular(b.dir);
        Vec3 v = b.dir.cross(u);
        if (v.lengthSqr() > 1.0E-6) v = v.normalize();
        double phase = b.age * 0.55;
        ParticleOptions secondary = b.mythic && !b.ginrei
                ? PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.0f)
                : ParticleTypes.END_ROD;
        for (BeamSegment seg : b.segments) {
            float radius = seg.sheathW * 0.5f + 0.2f;
            int samples = Math.min(28, Math.max(3,
                    (int) (seg.length / (seg.dim > 0 ? 1.8 : 1.1))));
            for (int i = 0; i <= samples; i++) {
                double t = i / (double) samples;
                double along = seg.alongStart + t * seg.length;
                Vec3 c = b.start.add(b.dir.scale(along));
                double a = phase + along * 0.85;
                Vec3 off = u.scale(Math.cos(a) * radius).add(v.scale(Math.sin(a) * radius));
                Vec3 p1 = c.add(off);
                Vec3 p2 = c.subtract(off);
                b.level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                        p1.x, p1.y, p1.z, 1, 0.0, 0.0, 0.0, 0.0);
                if (seg.dim == 0) {
                    b.level.sendParticles(secondary, p2.x, p2.y, p2.z,
                            1, 0.0, 0.0, 0.0, 0.0);
                } else if (i % 2 == 0) {
                    b.level.sendParticles(ParticleTypes.SOUL, p2.x, p2.y, p2.z,
                            1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }

    private void ceroShockwaveRings(ServerLevel sl, Vec3 beamStart, Vec3 dir, float length,
                                    boolean mythic, boolean ginrei) {
        Vec3 u = perpendicular(dir);
        Vec3 v = dir.cross(u);
        if (v.lengthSqr() > 1.0E-6) v = v.normalize();
        int colour = ginrei ? 0x7EF0FF : (mythic ? 0xFF3BE6 : 0x49E7FF);
        DustParticleOptions dust = new DustParticleOptions(colour, 1.15f);
        double ringRadius = ceroShockwaveRadiusFor(mythic);
        for (double d = 3.5; d < length; d += 3.5) {
            Vec3 c = beamStart.add(dir.scale(d));
            for (int deg = 0; deg < 360; deg += 18) {
                double rad = Math.toRadians(deg);
                Vec3 off = u.scale(Math.cos(rad)).add(v.scale(Math.sin(rad))).scale(ringRadius);
                Vec3 p = c.add(off);
                sl.sendParticles(dust, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            }
        }
    }

    private void discardBeam(CeroBeam beam) {
        for (BeamSegment seg : beam.segments) {
            ctx.discardEntity(seg.core);
            ctx.discardEntity(seg.sheath);
        }
    }

    private void discardOwnerCeroBeams(UUID owner) {
        Iterator<CeroBeam> it = ceroBeams.iterator();
        while (it.hasNext()) {
            CeroBeam b = it.next();
            if (!owner.equals(b.owner)) continue;
            it.remove();
            discardBeam(b);
        }
    }

    private static Vec3 perpendicular(Vec3 dir) {
        Vec3 up = Math.abs(dir.y) > 0.9 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0);
        Vec3 u = dir.cross(up);
        if (u.lengthSqr() < 1.0E-6) u = dir.cross(new Vec3(0, 0, 1));
        return u.normalize();
    }

    private static Vector3f vec(Vec3 v) {
        return new Vector3f((float) v.x, (float) v.y, (float) v.z);
    }

    private boolean hasInfinity(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        ItemEnchantments ench = stack.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        for (Holder<Enchantment> holder : ench.keySet()) {
            if (holder.is(Enchantments.INFINITY)) return true;
        }
        return false;
    }

    private boolean isMythicBow(ServerPlayer sp) {
        ItemStack bow = activeBow(sp);
        if (bow == null || bow.isEmpty()) return false;
        return bow.is(RelicboundItems.MYTHIC_SOULREAPER_BOW)
                || ctx.relics().isMythicStack(bow);
    }

    private ItemStack activeBow(ServerPlayer sp) {
        if (sp == null) return ItemStack.EMPTY;
        if (isSoulreaperBowStack(sp.getMainHandItem())) {
            return sp.getMainHandItem();
        }
        return sp.getOffhandItem();
    }

    private static boolean hasGinreiKojakuReskin(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomModelData model = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        return model != null && !model.strings().isEmpty()
                && "ginrei_kojaku".equals(model.strings().get(0));
    }

    /** Default messages never leak the secret reskin name. */
    private static String weaponPrefix(ItemStack stack, boolean mythic) {
        if (hasGinreiKojakuReskin(stack)) return "[Ginrei Kojaku]";
        return mythic ? "[MYTHIC Soulreaper Bow]" : "[Soulreaper]";
    }
}
