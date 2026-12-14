package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicTuning;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Blackhand / Hand of Ragnaros.
 *
 * <p>Passive Cinder Brands are tracked per {@code (attacker, victim)} pair so
 * multiple Blackhands (or an attacker + victim role swap) never share stacks or
 * steal credit. At threshold a visible/audible fuse arms; when it expires the
 * Brand detonates with center-to-edge radial falloff and a shared per-victim
 * detonation ICD prevents Cinder + Slam + Fissure from triple-dipping.</p>
 *
 * <p>Molten Vault is a grounded, headroom-checked telegraph then launch. There
 * is no mid-air slam-on-hit: the slam only resolves on landing, applies a short
 * landing recovery lock, and carves a wall-stopped fissure (or, for the Mythic,
 * a lava ring around the crater).</p>
 */
public final class BloodfangMaceWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View BLOODFANG = RelicTuning.w("bloodfang_mace");

    /**
     * Fallback defaults. Kept in sync with
     * {@code tools/weapon_tuning_fragments/bloodfang_mace.json}; these are used
     * whenever the shipped/server tuning file does not define a key.
     */
    private static final Map<String, Double> DEFAULTS = Map.ofEntries(
            Map.entry("ability2_cooldown_seconds", 14.0),
            Map.entry("mythic_ability2_cooldown_seconds", 12.0),
            Map.entry("fall_cap", 4.5),
            Map.entry("spam_fall_cap", 2.0),

            Map.entry("vault.jump_forward", 0.55),
            Map.entry("vault.jump_up", 0.75),
            Map.entry("vault.mythic_jump_up", 0.85),
            Map.entry("vault.armed_ticks", 60.0),
            Map.entry("vault.fall_immunity_ticks", 80.0),
            Map.entry("vault.fire_resistance_ticks", 60.0),
            Map.entry("vault.min_air_ticks", 6.0),
            Map.entry("vault.telegraph_ticks", 5.0),
            Map.entry("vault.headroom", 3.0),
            Map.entry("vault.max_preview_distance", 8.0),
            Map.entry("vault.preimpact_ring_ticks", 7.0),
            Map.entry("vault.preimpact_ring_ground_distance", 5.0),
            Map.entry("vault.updraft_refund_fraction", 0.5),
            Map.entry("vault.grim_exemption_millis", 1200.0),

            Map.entry("slam.radius", 4.5),
            Map.entry("slam.mythic_radius", 5.0),
            Map.entry("slam.damage", 4.0),
            Map.entry("slam.mythic_damage", 5.0),
            Map.entry("slam.vertical_inflate", 1.8),
            Map.entry("slam.full_damage_radius", 1.5),
            Map.entry("slam.edge_falloff", 0.5),
            Map.entry("slam.push_strength", 1.2),
            Map.entry("slam.push_lift", 0.35),
            Map.entry("slam.fire_ticks", 40.0),
            Map.entry("slam.shield_damage_multiplier", 0.5),
            Map.entry("slam.landing_lock_ticks", 9.0),
            Map.entry("slam.fissure_length", 7.0),

            Map.entry("cinder.hit_gate_millis", 400.0),
            Map.entry("cinder.expiry_millis", 6000.0),
            Map.entry("cinder.base_hits", 3.0),
            Map.entry("cinder.mythic_base_hits", 2.0),
            Map.entry("cinder.fuse_ticks", 7.0),
            Map.entry("cinder.mythic_fuse_ticks", 9.0),
            Map.entry("cinder.charge_gate", 0.95),
            Map.entry("cinder.detonation_icd_millis", 1200.0),
            Map.entry("cinder.radius", 2.8),
            Map.entry("cinder.mythic_radius", 3.2),
            Map.entry("cinder.full_damage_radius", 1.5),
            Map.entry("cinder.damage", 4.0),
            Map.entry("cinder.mythic_damage", 5.0),
            Map.entry("cinder.fire_ticks", 40.0),
            Map.entry("cinder.mythic_fire_ticks", 60.0),
            Map.entry("cinder.edge_falloff", 0.5),
            Map.entry("cinder.maim_multiplier", 1.10),
            Map.entry("cinder.maim_min_brands", 2.0),
            Map.entry("cinder.slag_duration_ticks", 80.0),
            Map.entry("cinder.slag_pulse_interval_ticks", 10.0),
            Map.entry("cinder.slag_damage", 1.0),
            Map.entry("cinder.slag_slowness_ticks", 20.0),
            Map.entry("cinder.slag_radius", 1.8),

            Map.entry("fissure.length", 7.0),
            Map.entry("fissure.duration_ticks", 60.0),
            Map.entry("fissure.mythic_duration_ticks", 80.0),
            Map.entry("fissure.pulse_interval_ticks", 10.0),
            Map.entry("fissure.damage", 1.0),
            Map.entry("fissure.slowness_ticks", 30.0),
            Map.entry("fissure.fire_ticks", 0.0),
            Map.entry("fissure.ring_radius", 4.2)
    );

    private final RelicWeaponContext ctx;

    private final Map<BrandKey, CinderState> cinder = new HashMap<>();
    private final Map<BrandKey, Long> lastCinderHit = new HashMap<>();
    private final Map<BrandKey, FuseState> fuses = new HashMap<>();
    private final Map<UUID, Long> lastDetonationMillis = new HashMap<>();
    private final Map<UUID, VaultState> vaults = new HashMap<>();
    private final Map<UUID, Long> vaultFallImmunity = new HashMap<>();
    private final Map<UUID, Long> slamLockUntil = new HashMap<>();
    private final List<Fissure> fissures = new ArrayList<>();
    private final List<SlagPool> slagPools = new ArrayList<>();

    public BloodfangMaceWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    /** Per-attacker, per-victim Cinder identity. */
    public record BrandKey(UUID attacker, UUID victim) {
    }

    private record CinderState(int stacks, long expiryMillis) {
    }

    private record FuseState(ServerLevel level, UUID attacker, UUID victim,
                             long detonateTick, int totalTicks, boolean mythic, int threshold) {
    }

    enum VaultPhase {
        TELEGRAPH,
        AIRBORNE
    }

    private static final class VaultState {
        final ServerLevel level;
        final boolean mythic;
        final Vec3 horizontal;
        final Vec3 landingTarget;
        final long launchTick;
        long armedUntil;
        VaultPhase phase = VaultPhase.TELEGRAPH;
        int airTicks;
        boolean leftGround;

        VaultState(ServerLevel level, boolean mythic, Vec3 horizontal, Vec3 landingTarget,
                   long launchTick, long armedUntil) {
            this.level = level;
            this.mythic = mythic;
            this.horizontal = horizontal;
            this.landingTarget = landingTarget;
            this.launchTick = launchTick;
            this.armedUntil = armedUntil;
        }
    }

    private static final class Fissure {
        final ServerLevel level;
        final UUID owner;
        final String ownerTeamName;
        final List<BlockPos> positions;
        final long expiryTick;
        final long pulseInterval;
        long nextPulseTick;

        Fissure(ServerLevel level, UUID owner, String ownerTeamName, List<BlockPos> positions,
                long expiryTick, long nextPulseTick, long pulseInterval) {
            this.level = level;
            this.owner = owner;
            this.ownerTeamName = ownerTeamName;
            this.positions = positions;
            this.expiryTick = expiryTick;
            this.nextPulseTick = nextPulseTick;
            this.pulseInterval = pulseInterval;
        }
    }

    private static final class SlagPool {
        final ServerLevel level;
        final UUID owner;
        final String ownerTeamName;
        final BlockPos spot;
        final Vec3 center;
        final double radius;
        final long expiryTick;
        final long pulseInterval;
        long nextPulseTick;

        SlagPool(ServerLevel level, UUID owner, String ownerTeamName, BlockPos spot, Vec3 center,
                 double radius, long expiryTick, long nextPulseTick, long pulseInterval) {
            this.level = level;
            this.owner = owner;
            this.ownerTeamName = ownerTeamName;
            this.spot = spot;
            this.center = center;
            this.radius = radius;
            this.expiryTick = expiryTick;
            this.nextPulseTick = nextPulseTick;
            this.pulseInterval = pulseInterval;
        }
    }

    @Override
    public RelicType type() {
        return RelicType.BLOODFANG_MACE;
    }

    // ------------------------------------------------------------------
    // Tuning + pure helpers (unit-testable without a running server)
    // ------------------------------------------------------------------

    static Map<String, Double> defaultTuning() {
        return DEFAULTS;
    }

    private static String mythicKey(String key) {
        int dot = key.lastIndexOf('.');
        return dot >= 0
                ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                : "mythic_" + key;
    }

    private static double tuned(String key, boolean mythic) {
        String mythicVariant = mythic ? mythicKey(key) : null;
        if (mythicVariant != null && BLOODFANG.has(mythicVariant)) {
            return BLOODFANG.d(mythicVariant);
        }
        if (BLOODFANG.has(key)) {
            return BLOODFANG.d(key);
        }
        if (mythicVariant != null) {
            Double mythicDefault = DEFAULTS.get(mythicVariant);
            if (mythicDefault != null) return mythicDefault;
        }
        Double baseDefault = DEFAULTS.get(key);
        if (baseDefault != null) return baseDefault;
        throw new IllegalArgumentException("missing bloodfang_mace tuning key: " + key);
    }

    private static int tunedI(String key, boolean mythic) {
        return (int) Math.round(tuned(key, mythic));
    }

    /** 100% inside {@code fullRadius}, tapering linearly to {@code edgeFalloff} at {@code radius}. */
    static float radialFalloff(double distance, double radius, double fullRadius, double edgeFalloff) {
        double edge = Math.max(0.0, edgeFalloff);
        if (radius <= 0.0) return (float) edge;
        double center = Math.max(0.0, Math.min(fullRadius, radius));
        if (distance <= center) return 1.0f;
        if (distance >= radius) return (float) edge;
        if (radius <= center) return 1.0f;
        double t = (distance - center) / (radius - center);
        return (float) (1.0 + (edge - 1.0) * t);
    }

    /** Reciprocal Maim: +10% incoming damage while the attacker carries 2+ Brands on this victim. */
    static float maimMultiplier(int activeBrands, int minBrands, float bonusMultiplier) {
        return activeBrands >= Math.max(1, minBrands) ? bonusMultiplier : 1.0f;
    }

    /** Shared per-victim detonation ICD (default 1200 ms). */
    static boolean detonationReady(long lastMillis, long nowMillis, long icdMillis) {
        if (lastMillis <= 0L || icdMillis <= 0L) return true;
        return nowMillis - lastMillis >= icdMillis;
    }

    /** Jump-dodgeable slam vertical envelope: caster AABB expanded by {@code verticalInflate}. */
    static boolean withinSlamVerticalEnvelope(double targetMinY, double targetMaxY,
                                              double casterMinY, double casterMaxY,
                                              double verticalInflate) {
        double inflate = Math.max(0.0, verticalInflate);
        return targetMaxY >= casterMinY - inflate && targetMinY <= casterMaxY + inflate;
    }

    static float applyShieldDamage(float damage, boolean blocking, float shieldMultiplier) {
        return blocking ? damage * Math.max(0.0f, shieldMultiplier) : damage;
    }

    static float applyShieldKnockback(float value, boolean blocking) {
        return blocking ? 0.0f : value;
    }

    static int applyShieldFire(int fireTicks, boolean blocking) {
        return blocking ? 0 : fireTicks;
    }

    static boolean hasHeadroom(double available, double required) {
        return available + 1.0E-6 >= Math.max(0.0, required);
    }

    static double cancelRefundFraction(VaultPhase phase, double configuredFraction) {
        if (phase == null) return 0.0;
        double fraction = Math.max(0.0, Math.min(1.0, configuredFraction));
        return phase == VaultPhase.TELEGRAPH || phase == VaultPhase.AIRBORNE ? fraction : 0.0;
    }

    static boolean landingRecoveryActive(long lockUntil, long now) {
        return lockUntil > now;
    }

    // ------------------------------------------------------------------
    // Handler lifecycle
    // ------------------------------------------------------------------

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        moltenVault(sp, sl, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        if (sp == null || sl == null || victim == null || !victim.isAlive()) return false;
        if (!isBlackhand(sp.getMainHandItem())) return false;
        if (ctx.isFriendly(sp, victim)) return false;
        if (sp.getAttackStrengthScale(0.5f) < (float) tuned("cinder.charge_gate", false)) return false;
        // Shields facing the swing stop the Brand from taking hold.
        if (ctx.isTargetBlockingFrom(victim, sp.position())) return false;
        applyCinder(sp, sl, victim, mythic, true);
        return false;
    }

    @Override
    public boolean shouldCancelMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        return isLandingRecoveryLocked(sp, sl) || isVaultWinding(sp, sl);
    }

    @Override
    public boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        return isLandingRecoveryLocked(sp, sl) || isVaultWinding(sp, sl);
    }

    @Override
    public float modifyIncomingDamage(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || source == null || amount <= 0.0f) return amount;
        Entity attacker = source.getEntity();
        if (attacker == null || attacker.getUUID().equals(victim.getUUID())) return amount;
        // BrandKey(blackhand, branded victim): the branded victim is now hitting Blackhand.
        BrandKey key = new BrandKey(victim.getUUID(), attacker.getUUID());
        CinderState state = cinder.get(key);
        if (state == null) return amount;
        long now = System.currentTimeMillis();
        if (now > state.expiryMillis()) {
            cinder.remove(key);
            return amount;
        }
        int minBrands = tunedI("cinder.maim_min_brands", false);
        float multiplier = (float) tuned("cinder.maim_multiplier", false);
        return amount * maimMultiplier(state.stacks(), minBrands, multiplier);
    }

    @Override
    public void tick(MinecraftServer server) {
        tickVaults(server);
        tickFuses(server);
        tickFissures(server);
        tickSlagPools(server);
        long nowMillis = System.currentTimeMillis();
        long nowTick = server.getTickCount();
        cinder.entrySet().removeIf(e -> nowMillis > e.getValue().expiryMillis());
        lastCinderHit.entrySet().removeIf(e -> nowMillis - e.getValue() > 60_000L);
        long detonationIcd = (long) tuned("cinder.detonation_icd_millis", false);
        long staleMillis = Math.max(60_000L, detonationIcd * 8L);
        lastDetonationMillis.entrySet().removeIf(e -> nowMillis - e.getValue() > staleMillis);
        slamLockUntil.entrySet().removeIf(e -> nowTick >= e.getValue());
        vaultFallImmunity.entrySet().removeIf(e -> nowTick > e.getValue());
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        long now = System.currentTimeMillis();
        int max = 0;
        for (Map.Entry<BrandKey, CinderState> e : cinder.entrySet()) {
            if (!e.getKey().attacker().equals(sp.getUUID())) continue;
            if (now <= e.getValue().expiryMillis()) max = Math.max(max, e.getValue().stacks());
        }
        int thresh = tunedI("cinder.base_hits", mythic);
        String vault;
        if (isVaultArmed(sp)) {
            vault = "Vault: ARMED";
        } else {
            int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.BLOODFANG_MACE.ability2CooldownKey);
            vault = cd > 0 ? "Vault: " + cd + "s" : "Vault: ready";
        }
        return "Cinder: " + max + "/" + thresh + " | " + vault;
    }

    @Override
    public boolean consumeFallImmunity(ServerPlayer sp) {
        if (sp == null || !(sp.level() instanceof ServerLevel sl)) return false;
        long gt = ctx.serverTick(sl);
        Long until = vaultFallImmunity.get(sp.getUUID());
        boolean active = until != null && gt <= until;
        if (active) vaultFallImmunity.remove(sp.getUUID());
        return active;
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killed == null) return;
        UUID killedId = killed.getUUID();
        cinder.keySet().removeIf(k -> k.victim().equals(killedId) || k.attacker().equals(killedId));
        lastCinderHit.keySet().removeIf(k -> k.victim().equals(killedId) || k.attacker().equals(killedId));
        fuses.keySet().removeIf(k -> k.victim().equals(killedId) || k.attacker().equals(killedId));
        lastDetonationMillis.remove(killedId);
    }

    @Override
    public void cleanupOnDeath(UUID uuid) {
        if (uuid == null) return;
        cinder.keySet().removeIf(k -> k.attacker().equals(uuid) || k.victim().equals(uuid));
        lastCinderHit.keySet().removeIf(k -> k.attacker().equals(uuid) || k.victim().equals(uuid));
        fuses.keySet().removeIf(k -> k.attacker().equals(uuid) || k.victim().equals(uuid));
        lastDetonationMillis.remove(uuid);
        vaults.remove(uuid);
        vaultFallImmunity.remove(uuid);
        slamLockUntil.remove(uuid);
        fissures.removeIf(f -> f.owner.equals(uuid));
        slagPools.removeIf(p -> p.owner.equals(uuid));
    }

    @Override
    public void cleanupOnDisconnect(UUID uuid) {
        cleanupOnDeath(uuid);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        cinder.clear();
        lastCinderHit.clear();
        fuses.clear();
        lastDetonationMillis.clear();
        vaults.clear();
        vaultFallImmunity.clear();
        slamLockUntil.clear();
        fissures.clear();
        slagPools.clear();
    }

    // ------------------------------------------------------------------
    // Cross-weapon / shared queries
    // ------------------------------------------------------------------

    public boolean isVaultArmed(ServerPlayer sp) {
        if (sp == null || !(sp.level() instanceof ServerLevel sl)) return false;
        VaultState v = vaults.get(sp.getUUID());
        if (v == null) return false;
        long now = ctx.serverTick(sl);
        if (now > v.armedUntil) {
            vaults.remove(sp.getUUID());
            return false;
        }
        return true;
    }

    /** Zephyr Updraft wins over a telegraphing or airborne Molten Vault. */
    public void cancelVault(ServerPlayer sp) {
        if (sp == null) return;
        VaultState v = vaults.remove(sp.getUUID());
        if (v == null) return;
        vaultFallImmunity.remove(sp.getUUID());
        double configured = tuned("vault.updraft_refund_fraction", false);
        double refund = cancelRefundFraction(v.phase, configured);
        if (refund > 0.0) {
            ctx.refundAbility(sp, RelicType.BLOODFANG_MACE.ability2CooldownKey, refund);
        }
        sp.sendSystemMessage(Component.literal("Updraft cancelled Molten Vault — "
                + Math.round(refund * 100.0) + "% cooldown refunded")
                .withStyle(ChatFormatting.AQUA), true);
    }

    /** A Zephyr movement started; Vault cancellation is handled by {@link #cancelVault}. */
    public void onExternalMovement(ServerPlayer sp, ServerLevel sl) {
    }

    private boolean isVaultWinding(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || sl == null) return false;
        VaultState v = vaults.get(sp.getUUID());
        return v != null && v.phase == VaultPhase.TELEGRAPH && ctx.serverTick(sl) <= v.launchTick;
    }

    private boolean isLandingRecoveryLocked(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || sl == null) return false;
        Long until = slamLockUntil.get(sp.getUUID());
        if (until == null) return false;
        long now = ctx.serverTick(sl);
        if (!landingRecoveryActive(until, now)) {
            slamLockUntil.remove(sp.getUUID());
            return false;
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Cinder Brand / Fuse / Maim
    // ------------------------------------------------------------------

    private boolean applyCinder(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                boolean mythic, boolean respectGate) {
        if (sp == null || sl == null || victim == null || !victim.isAlive()) return false;
        long now = System.currentTimeMillis();
        BrandKey key = new BrandKey(sp.getUUID(), victim.getUUID());
        if (fuses.containsKey(key)) return false;

        if (respectGate) {
            long gate = (long) tuned("cinder.hit_gate_millis", false);
            long last = lastCinderHit.getOrDefault(key, 0L);
            if (last > 0L && now - last < gate) return false;
            lastCinderHit.put(key, now);
        }

        long expiryMillis = (long) tuned("cinder.expiry_millis", false);
        int threshold = Math.max(1, tunedI("cinder.base_hits", mythic));
        CinderState state = cinder.get(key);
        int stacks = (state == null || now > state.expiryMillis()) ? 0 : state.stacks();
        stacks++;
        long expiryAt = now + expiryMillis;

        if (stacks >= threshold) {
            cinder.put(key, new CinderState(stacks, expiryAt));
            armFuse(sp, sl, victim, mythic, key, threshold);
            return false;
        }

        cinder.put(key, new CinderState(stacks, expiryAt));
        sl.sendParticles(ParticleTypes.FLAME, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                8 + stacks * 2, 0.3, 0.5, 0.3, 0.03);
        sl.playSound(null, victim.blockPosition(), SoundEvents.FIRECHARGE_USE,
                SoundSource.PLAYERS, 0.6f, 0.8f + stacks * 0.1f);
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Blackhand] " : "[Blackhand] ")
                        + "Cinder " + stacks + "/" + threshold)
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.GOLD), true);
        return false;
    }

    private void armFuse(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                         boolean mythic, BrandKey key, int threshold) {
        int fuseTicks = Math.max(1, tunedI("cinder.fuse_ticks", mythic));
        long nowTick = ctx.serverTick(sl);
        fuses.put(key, new FuseState(sl, sp.getUUID(), victim.getUUID(),
                nowTick + fuseTicks, fuseTicks, mythic, threshold));
        sl.sendParticles(ParticleTypes.CRIT, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                14, 0.3, 0.45, 0.3, 0.06);
        sl.sendParticles(ParticleTypes.FLAME, victim.getX(), victim.getY() + 0.8, victim.getZ(),
                18, 0.35, 0.6, 0.35, 0.04);
        sl.playSound(null, victim.blockPosition(), SoundEvents.FIRECHARGE_USE,
                SoundSource.PLAYERS, 0.95f, 0.7f);
        if (victim instanceof ServerPlayer vp) {
            vp.sendSystemMessage(Component.literal("Cinder " + threshold + "/" + threshold + " — MOVE")
                    .withStyle(ChatFormatting.RED, ChatFormatting.BOLD), true);
        }
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Blackhand] " : "[Blackhand] ")
                        + "Cinder primed — fuse lit!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.GOLD), true);
    }

    private void tickFuses(MinecraftServer server) {
        long nowTick = server.getTickCount();
        Iterator<Map.Entry<BrandKey, FuseState>> it = fuses.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<BrandKey, FuseState> entry = it.next();
            BrandKey key = entry.getKey();
            FuseState fuse = entry.getValue();
            if (server != null && fuse.level().getServer() != server) {
                it.remove();
                continue;
            }
            if (nowTick < fuse.detonateTick()) {
                Entity victimEntity = fuse.level().getEntity(fuse.victim());
                if (victimEntity instanceof LivingEntity victim && victim.isAlive()) {
                    double progress = 1.0 - (double) (fuse.detonateTick() - nowTick)
                            / (double) Math.max(1, fuse.totalTicks());
                    fuse.level().sendParticles(ParticleTypes.SMOKE,
                            victim.getX(), victim.getY() + 1.0, victim.getZ(),
                            2, 0.18, 0.35, 0.18, 0.01);
                    fuse.level().sendParticles(ParticleTypes.CRIT,
                            victim.getX(), victim.getY() + 1.0, victim.getZ(),
                            3, 0.25, 0.4, 0.25, 0.04);
                    if ((nowTick & 1L) == 0L) {
                        fuse.level().playSound(null, victim.blockPosition(),
                                SoundEvents.FIRECHARGE_USE, SoundSource.PLAYERS,
                                0.45f, 0.75f + (float) progress * 0.9f);
                    }
                }
                continue;
            }

            it.remove();
            cinder.remove(key);
            Entity victimEntity = fuse.level().getEntity(fuse.victim());
            if (!(victimEntity instanceof LivingEntity victim) || !victim.isAlive()) continue;
            ServerPlayer attacker = server.getPlayerList().getPlayer(fuse.attacker());
            if (attacker == null) continue;
            detonateCinder(attacker, fuse.level(), victim, fuse.mythic());
            if (fuse.mythic()) {
                spawnSlagPool(attacker, fuse.level(), victim);
            }
        }
    }

    private boolean detonateCinder(ServerPlayer sp, ServerLevel sl, LivingEntity center, boolean mythic) {
        double radius = tuned("cinder.radius", mythic);
        double fullRadius = tuned("cinder.full_damage_radius", false);
        double edgeFalloff = tuned("cinder.edge_falloff", false);
        float baseDamage = (float) tuned("cinder.damage", mythic);
        int fireTicks = tunedI("cinder.fire_ticks", mythic);
        AABB box = center.getBoundingBox().inflate(radius);
        boolean anyLanded = false;
        long nowMillis = System.currentTimeMillis();
        Set<UUID> seen = new HashSet<>();
        Vec3 centerEye = center.getEyePosition();

        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !ctx.isFriendly(sp, e))) {
            if (!seen.add(e.getUUID())) continue;
            double dist = horizontalDistance(center.position(), e.position());
            if (dist > radius) continue;
            if (!ctx.hasLineOfSight(sl, centerEye, e.getEyePosition())) continue;

            if (claimDetonationDamage(e.getUUID(), nowMillis)) {
                float factor = radialFalloff(dist, radius, fullRadius, edgeFalloff);
                float dmg = baseDamage * factor;
                ctx.recordAbilityHit(sp, e, AbilityKillKind.BLACKHAND_SLAM);
                anyLanded |= ctx.dealArmorPiercing(sp, sl, e, dmg, true);
            }
            e.setRemainingFireTicks(Math.max(e.getRemainingFireTicks(), fireTicks));
            sl.sendParticles(ParticleTypes.LAVA, e.getX(), e.getY() + 0.6, e.getZ(),
                    6, 0.25, 0.3, 0.25, 0.0);
        }

        sl.sendParticles(ParticleTypes.FLAME, center.getX(), center.getY() + 0.6, center.getZ(),
                36, 1.2, 0.6, 1.2, 0.08);
        sl.sendParticles(ParticleTypes.LAVA, center.getX(), center.getY() + 0.3, center.getZ(),
                18, 0.9, 0.4, 0.9, 0.02);
        sl.playSound(null, center.blockPosition(), SoundEvents.GENERIC_EXPLODE.value(),
                SoundSource.PLAYERS, 0.85f, 1.3f);
        sl.playSound(null, center.blockPosition(), SoundEvents.FIRECHARGE_USE,
                SoundSource.PLAYERS, 1.0f, 1.35f);
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Blackhand] " : "[Blackhand] ")
                        + "Cinder detonated!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.GOLD), true);
        return anyLanded;
    }

    private boolean claimDetonationDamage(UUID victimId, long nowMillis) {
        long icd = (long) tuned("cinder.detonation_icd_millis", false);
        Long last = lastDetonationMillis.get(victimId);
        if (!detonationReady(last == null ? 0L : last, nowMillis, icd)) return false;
        lastDetonationMillis.put(victimId, nowMillis);
        return true;
    }

    private void spawnSlagPool(ServerPlayer sp, ServerLevel sl, LivingEntity center) {
        long nowTick = ctx.serverTick(sl);
        long duration = (long) tuned("cinder.slag_duration_ticks", false);
        long interval = Math.max(1L, (long) tuned("cinder.slag_pulse_interval_ticks", false));
        double radius = tuned("cinder.slag_radius", false);
        BlockPos spot = BlockPos.containing(center.position());
        // Max one Slag Pool per spot: a new detonation refreshes the existing spot.
        slagPools.removeIf(p -> p.level == sl && p.spot.equals(spot));
        Vec3 poolCenter = new Vec3(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5);
        slagPools.add(new SlagPool(sl, sp.getUUID(), ownerTeamName(sp), spot.immutable(),
                poolCenter, radius, nowTick + duration, nowTick + interval, interval));
        for (int deg = 0; deg < 360; deg += 20) {
            double rad = Math.toRadians(deg);
            sl.sendParticles(ParticleTypes.LAVA,
                    poolCenter.x + Math.cos(rad) * radius, poolCenter.y + 0.1,
                    poolCenter.z + Math.sin(rad) * radius, 1, 0.03, 0.03, 0.03, 0.0);
        }
        sl.playSound(null, spot, SoundEvents.BLAZE_BURN, SoundSource.PLAYERS, 0.8f, 0.8f);
    }

    private void tickSlagPools(MinecraftServer server) {
        long nowTick = server.getTickCount();
        Iterator<SlagPool> it = slagPools.iterator();
        while (it.hasNext()) {
            SlagPool p = it.next();
            if (nowTick > p.expiryTick) {
                it.remove();
                continue;
            }
            p.level.sendParticles(ParticleTypes.SMOKE,
                    p.center.x, p.center.y + 0.12, p.center.z,
                    2, p.radius * 0.6, 0.05, p.radius * 0.6, 0.0);
            if (nowTick < p.nextPulseTick) continue;
            p.nextPulseTick = nowTick + p.pulseInterval;

            ServerPlayer owner = server.getPlayerList().getPlayer(p.owner);
            float damage = (float) tuned("cinder.slag_damage", false);
            int slownessTicks = tunedI("cinder.slag_slowness_ticks", false);
            AABB box = new AABB(
                    p.center.x - p.radius, p.center.y - 0.5, p.center.z - p.radius,
                    p.center.x + p.radius, p.center.y + 2.0, p.center.z + p.radius);
            Set<UUID> hit = new HashSet<>();
            for (LivingEntity e : p.level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e.isAlive() && !isFriendlyToOwner(owner, p.owner, p.ownerTeamName, e))) {
                if (!hit.add(e.getUUID())) continue;
                if (horizontalDistance(e.position(), p.center) > p.radius) continue;
                if (owner != null) {
                    ctx.recordAbilityHit(owner, e, AbilityKillKind.BLACKHAND_SLAM);
                    ctx.dealArmorPiercing(owner, p.level, e, damage, true);
                } else {
                    e.hurtServer(p.level, p.level.damageSources().magic(), damage);
                }
                if (slownessTicks > 0) {
                    e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                            slownessTicks, 0, true, false, true));
                }
                p.level.sendParticles(ParticleTypes.LAVA,
                        e.getX(), e.getY() + 0.4, e.getZ(), 3, 0.15, 0.15, 0.15, 0.0);
            }
        }
    }

    // ------------------------------------------------------------------
    // Molten Vault
    // ------------------------------------------------------------------

    private void moltenVault(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        if (sp == null || sl == null || sp.isDeadOrDying() || sp.isSpectator()) return;
        if (!isBlackhand(sp.getMainHandItem())) return;
        if (!sp.onGround()) return;
        String cooldownKey = RelicType.BLOODFANG_MACE.ability2CooldownKey;
        if (ctx.isDisplacementLocked(sp, sl)) return;
        if (!ctx.tryAbility(sp, cooldownKey, tunedI("ability2_cooldown_seconds", mythic))) return;

        long nowTick = ctx.serverTick(sl);
        if (!hasVaultHeadroom(sl, sp)) {
            ctx.refundAbility(sp, cooldownKey, 1.0);
            ctx.watchCeilingBonk(sp, nowTick);
            sl.playSound(null, sp.blockPosition(), SoundEvents.ANVIL_LAND,
                    SoundSource.PLAYERS, 0.8f, 1.45f);
            sp.sendSystemMessage(Component.literal("Vault failed — low ceiling")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }

        Vec3 horiz = horizontalLook(sp);
        Vec3 target = findLandingPreview(sl, sp, horiz,
                tuned("vault.max_preview_distance", false));
        int telegraphTicks = Math.max(1, tunedI("vault.telegraph_ticks", false));
        int armedTicks = Math.max(1, tunedI("vault.armed_ticks", false));
        VaultState state = new VaultState(sl, mythic, horiz, target,
                nowTick + telegraphTicks, nowTick + telegraphTicks + armedTicks);
        vaults.put(sp.getUUID(), state);
        telegraphVfx(sl, sp, state, nowTick);
    }

    private boolean hasVaultHeadroom(ServerLevel sl, ServerPlayer sp) {
        double required = tuned("vault.headroom", false);
        Vec3 from = sp.getEyePosition();
        Vec3 to = from.add(0.0, required, 0.0);
        BlockHitResult hit = sl.clip(new ClipContext(from, to,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
        double available = hit.getType() == HitResult.Type.MISS
                ? required : from.distanceTo(hit.getLocation());
        return hasHeadroom(available, required);
    }

    private void telegraphVfx(ServerLevel sl, ServerPlayer sp, VaultState state, long nowTick) {
        int teleTicks = Math.max(1, tunedI("vault.telegraph_ticks", false));
        double elapsed = Math.max(0.0, teleTicks - Math.max(0L, state.launchTick - nowTick));
        float progress = (float) Math.min(1.0, elapsed / (double) teleTicks);
        for (int deg = 0; deg < 360; deg += 30) {
            double rad = Math.toRadians(deg);
            sl.sendParticles(ParticleTypes.FLAME,
                    sp.getX() + Math.cos(rad) * 0.8, sp.getY() + 0.1,
                    sp.getZ() + Math.sin(rad) * 0.8, 1, 0.02, 0.03, 0.02, 0.01);
            sl.sendParticles(ParticleTypes.CRIT,
                    sp.getX() + Math.cos(rad) * 0.55, sp.getY() + 0.15,
                    sp.getZ() + Math.sin(rad) * 0.55, 1, 0.02, 0.03, 0.02, 0.02);
        }
        double previewRadius = tuned("slam.radius", state.mythic);
        Vec3 target = state.landingTarget;
        for (int deg = 0; deg < 360; deg += 20) {
            double rad = Math.toRadians(deg);
            double x = target.x + Math.cos(rad) * previewRadius;
            double z = target.z + Math.sin(rad) * previewRadius;
            sl.sendParticles(ParticleTypes.LAVA, x, target.y + 0.08, z,
                    1, 0.02, 0.02, 0.02, 0.0);
            if (deg % 40 == 0) {
                sl.sendParticles(ParticleTypes.FLAME, x, target.y + 0.1, z,
                        1, 0.02, 0.03, 0.02, 0.01);
            }
        }
        sl.playSound(null, sp.blockPosition(), SoundEvents.RAVAGER_STEP,
                SoundSource.PLAYERS, 0.45f, 0.55f + progress * 0.5f);
    }

    private void tickVaults(MinecraftServer server) {
        long nowTick = server.getTickCount();
        Iterator<Map.Entry<UUID, VaultState>> it = vaults.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, VaultState> entry = it.next();
            UUID id = entry.getKey();
            VaultState v = entry.getValue();
            ServerPlayer sp = server.getPlayerList().getPlayer(id);
            ServerLevel sl = sp != null && sp.level() instanceof ServerLevel level ? level : null;
            if (sp == null || sl == null || sp.isDeadOrDying() || sp.isSpectator()
                    || sl != v.level || nowTick > v.armedUntil
                    || !isBlackhand(sp.getMainHandItem())) {
                it.remove();
                vaultFallImmunity.remove(id);
                continue;
            }

            if (v.phase == VaultPhase.TELEGRAPH) {
                if (nowTick < v.launchTick) {
                    telegraphVfx(sl, sp, v, nowTick);
                    continue;
                }
                if (!sp.onGround() || !ctx.tryDisplacement(sp, sl)) {
                    it.remove();
                    vaultFallImmunity.remove(id);
                    ctx.refundAbility(sp, RelicType.BLOODFANG_MACE.ability2CooldownKey, 1.0);
                    sp.sendSystemMessage(Component.literal("Vault cancelled")
                            .withStyle(ChatFormatting.GRAY), true);
                    continue;
                }
                double jumpForward = tuned("vault.jump_forward", false);
                double jumpUp = tuned("vault.jump_up", v.mythic);
                sp.setDeltaMovement(v.horizontal.x * jumpForward, jumpUp,
                        v.horizontal.z * jumpForward);
                sp.hurtMarked = true;
                sp.resetFallDistance();
                int fireRes = tunedI("vault.fire_resistance_ticks", false);
                if (fireRes > 0) {
                    sp.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE,
                            fireRes, 0, true, false, true));
                }
                long immunityTicks = Math.max(0L, (long) tunedI("vault.fall_immunity_ticks", false));
                vaultFallImmunity.put(id, nowTick + immunityTicks);
                ctx.grantGrimExemption(sp, (long) tunedI("vault.grim_exemption_millis", false));
                ctx.watchCeilingBonk(sp, nowTick);
                v.phase = VaultPhase.AIRBORNE;
                v.armedUntil = nowTick + Math.max(1L, (long) tunedI("vault.armed_ticks", false));
                v.leftGround = false;
                v.airTicks = 0;

                renderLaunchBurst(sl, sp);
                sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.BLACKHAND_VAULT,
                        SoundSource.PLAYERS, 1.0f, 1.0f);
                sp.sendSystemMessage(Component.literal("[Blackhand] Molten Vault — slam on landing!")
                        .withStyle(ChatFormatting.GOLD), true);
                continue;
            }

            // AIRBORNE: no mid-air slam-on-hit; only landing resolves the slam.
            if (!sp.onGround()) {
                v.leftGround = true;
                v.airTicks++;
                boolean finalApproach = v.armedUntil - nowTick
                        <= tunedI("vault.preimpact_ring_ticks", false);
                Vec3 ground = null;
                if (sp.getDeltaMovement().y < 0.0) {
                    ground = findGroundBelow(sl, sp.position(),
                            tuned("vault.preimpact_ring_ground_distance", false));
                }
                if (finalApproach || ground != null) {
                    Vec3 ringCenter = ground != null
                            ? ground : findGroundBelow(sl, sp.position(), 20.0);
                    if (ringCenter == null) ringCenter = v.landingTarget;
                    drawLandingRing(sl, ringCenter, tuned("slam.radius", v.mythic), nowTick);
                }
            } else if (v.leftGround
                    && v.airTicks >= tunedI("vault.min_air_ticks", false)) {
                slam(sp, sl, v.mythic);
                it.remove();
            }
        }
    }

    private void renderLaunchBurst(ServerLevel sl, ServerPlayer sp) {
        for (int deg = 0; deg < 360; deg += 15) {
            double rad = Math.toRadians(deg);
            sl.sendParticles(ParticleTypes.FLAME,
                    sp.getX() + Math.cos(rad) * 2.0, sp.getY() + 0.15,
                    sp.getZ() + Math.sin(rad) * 2.0, 2, 0.05, 0.08, 0.05, 0.02);
            sl.sendParticles(ParticleTypes.LAVA,
                    sp.getX() + Math.cos(rad) * 1.4, sp.getY() + 0.1,
                    sp.getZ() + Math.sin(rad) * 1.4, 1, 0.05, 0.05, 0.05, 0.0);
        }
    }

    private void drawLandingRing(ServerLevel sl, Vec3 center, double radius, long nowTick) {
        double pulse = 0.94 + 0.06 * ((nowTick % 4) / 3.0);
        double r = radius * pulse;
        for (int deg = 0; deg < 360; deg += 10) {
            double rad = Math.toRadians(deg);
            double x = center.x + Math.cos(rad) * r;
            double z = center.z + Math.sin(rad) * r;
            sl.sendParticles(ParticleTypes.FLAME, x, center.y + 0.12, z,
                    1, 0.03, 0.04, 0.03, 0.01);
            if (deg % 20 == 0) {
                sl.sendParticles(ParticleTypes.LAVA, x, center.y + 0.08, z,
                        1, 0.02, 0.02, 0.02, 0.0);
            }
        }
    }

    private Vec3 findLandingPreview(ServerLevel sl, ServerPlayer sp, Vec3 horiz, double maxDistance) {
        Vec3 origin = sp.position().add(0.0, 0.5, 0.0);
        Vec3 end = origin.add(horiz.scale(maxDistance));
        BlockHitResult wall = sl.clip(new ClipContext(origin, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
        double range = maxDistance;
        if (wall.getType() != HitResult.Type.MISS) {
            range = Math.max(0.5, Math.min(maxDistance, origin.distanceTo(wall.getLocation()) - 0.3));
        }
        Vec3 probe = sp.position().add(horiz.scale(range));
        Vec3 ground = findGroundBelow(sl, probe, 8.0);
        return ground != null ? ground : probe;
    }

    private Vec3 findGroundBelow(ServerLevel sl, Vec3 from, double maxDistance) {
        if (maxDistance <= 0.0) return null;
        Vec3 top = from.add(0.0, 0.1, 0.0);
        Vec3 bottom = from.add(0.0, -maxDistance, 0.0);
        BlockHitResult hit = sl.clip(new ClipContext(top, bottom,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
        if (hit.getType() == HitResult.Type.MISS) return null;
        return hit.getLocation().add(0.0, 0.05, 0.0);
    }

    // ------------------------------------------------------------------
    // Landing Slam / Raycast Fissure / Mythic Lava Ring
    // ------------------------------------------------------------------

    private boolean slam(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        long nowTick = ctx.serverTick(sl);
        slamLockUntil.put(sp.getUUID(), nowTick + tunedI("slam.landing_lock_ticks", false));
        double radius = tuned("slam.radius", mythic);
        double verticalInflate = tuned("slam.vertical_inflate", false);
        Vec3 impactPos = sp.position();
        double fullRadius = tuned("slam.full_damage_radius", false);
        double edgeFalloff = tuned("slam.edge_falloff", false);
        float baseDamage = (float) tuned("slam.damage", mythic);
        float pushStrength = (float) tuned("slam.push_strength", false);
        float pushLift = (float) tuned("slam.push_lift", false);
        int fireTicks = tunedI("slam.fire_ticks", false);
        float shieldMultiplier = (float) tuned("slam.shield_damage_multiplier", false);

        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.BLACKHAND_SLAM,
                SoundSource.PLAYERS, 1.3f, 0.85f);
        sl.playSound(null, sp.blockPosition(), SoundEvents.MACE_SMASH_GROUND_HEAVY,
                SoundSource.PLAYERS, 1.2f, 0.8f);

        for (int ring = 0; ring < 3; ring++) {
            for (int deg = 0; deg < 360; deg += 12) {
                double rad = Math.toRadians(deg);
                double r = radius * (0.45 + ring * 0.27);
                sl.sendParticles(ParticleTypes.FLAME,
                        sp.getX() + Math.cos(rad) * r, sp.getY() + 0.15 + ring * 0.15,
                        sp.getZ() + Math.sin(rad) * r, 1, 0.04, 0.05, 0.04, 0.01);
                sl.sendParticles(ParticleTypes.LAVA,
                        sp.getX() + Math.cos(rad) * r, sp.getY() + 0.1,
                        sp.getZ() + Math.sin(rad) * r, 1, 0.02, 0.02, 0.02, 0.0);
            }
        }

        AABB box = sp.getBoundingBox().inflate(radius, verticalInflate, radius);
        Vec3 impactCenter = impactPos.add(0.0, 0.5, 0.0);
        long nowMillis = System.currentTimeMillis();
        Set<UUID> hitThisSlam = new HashSet<>();
        boolean anyLanded = false;

        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !ctx.isFriendly(sp, e))) {
            // One hit per victim per slam, even if the broadphase returns duplicates.
            if (!hitThisSlam.add(e.getUUID())) continue;
            if (!withinSlamVerticalEnvelope(
                    e.getBoundingBox().minY, e.getBoundingBox().maxY,
                    sp.getBoundingBox().minY, sp.getBoundingBox().maxY,
                    verticalInflate)) continue;
            double dist = horizontalDistance(e.position(), impactPos);
            if (dist > radius) continue;
            Vec3 victimFeet = e.position().add(0.0, 0.5, 0.0);
            if (!ctx.hasLineOfSight(sl, impactCenter, victimFeet)) continue;

            boolean blocking = ctx.isTargetBlockingFrom(e, impactPos);
            double falloff = radialFalloff(dist, radius, fullRadius, edgeFalloff);
            float dmg = applyShieldDamage(baseDamage * (float) falloff, blocking, shieldMultiplier);

            if (claimDetonationDamage(e.getUUID(), nowMillis)) {
                ctx.recordAbilityHit(sp, e, AbilityKillKind.BLACKHAND_SLAM);
                anyLanded |= ctx.dealArmorPiercing(sp, sl, e, dmg, true);
            }

            float push = applyShieldKnockback(pushStrength, blocking);
            float lift = applyShieldKnockback(pushLift, blocking);
            if (push > 0.0f || lift > 0.0f) {
                Vec3 diff = e.position().subtract(impactPos);
                Vec3 dir = diff.lengthSqr() > 0.01
                        ? new Vec3(diff.x, 0.0, diff.z).normalize()
                        : new Vec3(0.0, 0.0, 1.0);
                e.setDeltaMovement(dir.x * push, lift, dir.z * push);
                e.hurtMarked = true;
            }

            int appliedFire = applyShieldFire(fireTicks, blocking);
            if (appliedFire > 0) {
                e.setRemainingFireTicks(Math.max(e.getRemainingFireTicks(), appliedFire));
            }

            if (blocking) {
                sl.playSound(null, e.blockPosition(), SoundEvents.SHIELD_BLOCK.value(),
                        SoundSource.PLAYERS, 1.0f, 0.8f);
            } else {
                // Landing Slam also applies one Brand, subject to the same shield rule.
                applyCinder(sp, sl, e, mythic, false);
            }

            sl.sendParticles(ParticleTypes.LAVA, e.getX(), e.getY() + 0.6, e.getZ(),
                    4, 0.2, 0.25, 0.2, 0.0);
        }

        if (mythic) {
            spawnLavaRing(sp, sl, impactPos);
        } else {
            spawnFissure(sp, sl, impactPos);
        }
        sp.sendSystemMessage(Component.literal("[Blackhand] Seismic Crater Slam!")
                .withStyle(ChatFormatting.GOLD), true);
        return anyLanded;
    }

    private void spawnFissure(ServerPlayer sp, ServerLevel sl, Vec3 impactPos) {
        double maxLength = tuned("fissure.length", false);
        Vec3 dir = horizontalLook(sp);
        Vec3 origin = impactPos.add(0.0, 0.5, 0.0);
        Vec3 end = origin.add(dir.scale(maxLength));
        BlockHitResult wallHit = sl.clip(new ClipContext(origin, end,
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
        double allowed = maxLength;
        if (wallHit.getType() != HitResult.Type.MISS) {
            allowed = Math.max(0.0,
                    Math.min(maxLength, origin.distanceTo(wallHit.getLocation()) - 0.25));
        }
        double footY = impactPos.y + 0.02;
        LinkedHashSet<BlockPos> unique = new LinkedHashSet<>();
        for (double step = 0.5; step <= allowed + 1.0E-4; step += 0.5) {
            Vec3 point = origin.add(dir.scale(step));
            BlockPos pos = BlockPos.containing(point.x, footY, point.z);
            if (!ctx.isPassable(sl, pos) || !ctx.isPassable(sl, pos.above())) break;
            unique.add(pos.immutable());
        }
        if (unique.isEmpty()) return;

        long nowTick = ctx.serverTick(sl);
        long duration = Math.max(1L, (long) tunedI("fissure.duration_ticks", false));
        long interval = Math.max(1L, (long) tuned("fissure.pulse_interval_ticks", false));
        fissures.add(new Fissure(sl, sp.getUUID(), ownerTeamName(sp),
                new ArrayList<>(unique), nowTick + duration, nowTick, interval));
        for (BlockPos p : unique) {
            sl.sendParticles(ParticleTypes.LAVA, p.getX() + 0.5, p.getY() + 0.2, p.getZ() + 0.5,
                    4, 0.2, 0.1, 0.2, 0.0);
            sl.sendParticles(ParticleTypes.FLAME, p.getX() + 0.5, p.getY() + 0.3, p.getZ() + 0.5,
                    2, 0.15, 0.05, 0.15, 0.01);
        }
    }

    private void spawnLavaRing(ServerPlayer sp, ServerLevel sl, Vec3 impactPos) {
        double radius = tuned("fissure.ring_radius", false);
        double footY = impactPos.y + 0.02;
        LinkedHashSet<BlockPos> unique = new LinkedHashSet<>();
        int points = 40;
        for (int i = 0; i < points; i++) {
            double rad = (Math.PI * 2.0 * i) / points;
            double x = impactPos.x + Math.cos(rad) * radius;
            double z = impactPos.z + Math.sin(rad) * radius;
            BlockPos pos = BlockPos.containing(x, footY, z);
            if (!ctx.isPassable(sl, pos)) continue;
            unique.add(pos.immutable());
        }
        if (unique.isEmpty()) return;

        long nowTick = ctx.serverTick(sl);
        long duration = Math.max(1L, (long) tunedI("fissure.duration_ticks", true));
        long interval = Math.max(1L, (long) tuned("fissure.pulse_interval_ticks", false));
        fissures.add(new Fissure(sl, sp.getUUID(), ownerTeamName(sp),
                new ArrayList<>(unique), nowTick + duration, nowTick, interval));
        for (BlockPos p : unique) {
            sl.sendParticles(ParticleTypes.LAVA, p.getX() + 0.5, p.getY() + 0.2, p.getZ() + 0.5,
                    3, 0.2, 0.1, 0.2, 0.0);
        }
    }

    private void tickFissures(MinecraftServer server) {
        long nowTick = server.getTickCount();
        long nowMillis = System.currentTimeMillis();
        Iterator<Fissure> fit = fissures.iterator();
        while (fit.hasNext()) {
            Fissure f = fit.next();
            if (nowTick > f.expiryTick) {
                fit.remove();
                continue;
            }
            if (nowTick < f.nextPulseTick) continue;
            f.nextPulseTick = nowTick + f.pulseInterval;

            ServerPlayer owner = server.getPlayerList().getPlayer(f.owner);
            float damage = (float) tuned("fissure.damage", false);
            int slownessTicks = tunedI("fissure.slowness_ticks", false);
            int fireTicks = Math.max(0, tunedI("fissure.fire_ticks", false));
            Set<UUID> hitThisPulse = new HashSet<>();
            for (BlockPos pos : f.positions) {
                f.level.sendParticles(ParticleTypes.FLAME,
                        pos.getX() + 0.5, pos.getY() + 0.2, pos.getZ() + 0.5,
                        2, 0.2, 0.05, 0.2, 0.01);
                f.level.sendParticles(ParticleTypes.LAVA,
                        pos.getX() + 0.5, pos.getY() + 0.25, pos.getZ() + 0.5,
                        1, 0.15, 0.05, 0.15, 0.0);
                AABB box = new AABB(pos).inflate(1.15);
                Vec3 pulseCenter = new Vec3(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5);
                for (LivingEntity e : f.level.getEntitiesOfClass(LivingEntity.class, box,
                        e -> e.isAlive()
                                && !isFriendlyToOwner(owner, f.owner, f.ownerTeamName, e)
                                && ctx.hasLineOfSight(f.level, pulseCenter, e.getEyePosition()))) {
                    if (!hitThisPulse.add(e.getUUID())) continue;
                    if (!claimDetonationDamage(e.getUUID(), nowMillis)) continue;
                    var source = owner != null
                            ? f.level.damageSources().indirectMagic(null, owner)
                            : f.level.damageSources().magic();
                    if (owner != null) {
                        ctx.recordAbilityHit(owner, e, AbilityKillKind.BLACKHAND_SLAM);
                        ctx.dealArmorPiercing(owner, f.level, e, damage, true);
                    } else {
                        e.hurtServer(f.level, source, damage);
                    }
                    if (slownessTicks > 0) {
                        e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                                slownessTicks, 0, true, false, true));
                    }
                    if (fireTicks > 0) {
                        e.setRemainingFireTicks(Math.max(e.getRemainingFireTicks(), fireTicks));
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static boolean isBlackhand(ItemStack stack) {
        return stack != null && (stack.is(RelicboundItems.BLOODFANG_MACE)
                || stack.is(RelicboundItems.MYTHIC_BLACKHAND));
    }

    private static Vec3 horizontalLook(ServerPlayer sp) {
        Vec3 look = sp.getLookAngle();
        Vec3 horizontal = new Vec3(look.x, 0.0, look.z);
        if (horizontal.lengthSqr() < 1.0E-4) {
            Direction dir = sp.getDirection();
            horizontal = new Vec3(dir.getStepX(), 0.0, dir.getStepZ());
        }
        if (horizontal.lengthSqr() < 1.0E-6) return new Vec3(0.0, 0.0, 1.0);
        return horizontal.normalize();
    }

    private static double horizontalDistance(Vec3 a, Vec3 b) {
        return Math.hypot(a.x - b.x, a.z - b.z);
    }

    private boolean isFriendlyToOwner(ServerPlayer owner, UUID ownerId, String teamName, LivingEntity e) {
        if (e == null) return true;
        if (owner != null) return ctx.isFriendly(owner, e);
        if (e instanceof OwnableEntity ownable) {
            EntityReference<LivingEntity> ref = ownable.getOwnerReference();
            if (ref != null && ownerId != null && ownerId.equals(ref.getUUID())) return true;
        }
        if (teamName == null) return false;
        var team = e.getTeam();
        return team != null && teamName.equals(team.getName());
    }

    private static String ownerTeamName(ServerPlayer sp) {
        if (sp == null) return null;
        var team = sp.getTeam();
        if (team == null || com.relicbound.event.EventManager.BLACKOUT_TEAM.equals(team.getName())) return null;
        return team.getName();
    }
}
