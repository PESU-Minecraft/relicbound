package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicboundSounds;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Arcanite Reaper: a simplified Storm Charge builder/spender loop.
 *
 * <p>Melee hits bank Storm Charge (0-3, 0-4 on the Mythic Arcanite Reaper),
 * decaying after 10s out of combat. At full charge the next qualifying melee
 * folds the Arcing Cleave bonus into the primary target's single outgoing
 * melee packet and splashes ONLY other enemies in the 120-degree frontal arc.
 * R channels a crisp 2-tick, movement-free Chain Tempest cone; a total whiff
 * refunds 100% of the cooldown without minting charges. The Mythic adds a
 * 3s Afterstorm recast for 50% damage at 0 charges.</p>
 */
public final class StormcallerAxeWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View STORM = RelicTuning.w("stormcaller_axe");
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");
    private static final long NO_TICK = Long.MIN_VALUE;

    private static final int FEEDBACK_PROC = 1;
    private static final int FEEDBACK_ABILITY = 2;
    private static final int FEEDBACK_ERROR = 3;

    /** Default charge caps matching tools/polish_fragments/group1.json. */
    static final int BASE_CHARGE_CAP = 3;
    static final int MYTHIC_CHARGE_CAP = 4;
    /** Default max total Chain Tempest targets (primary included). */
    static final int BASE_MAX_TEMPEST_TARGETS = 3;
    static final int MYTHIC_MAX_TEMPEST_TARGETS = 4;

    private final RelicWeaponContext ctx;

    private final Map<UUID, Integer> charges = new HashMap<>();
    private final Map<UUID, Long> lastCombatTick = new HashMap<>();
    private final Map<UUID, Long> lastQualifyingHit = new HashMap<>();
    private final Map<UUID, PendingArc> pendingArc = new HashMap<>();
    private final Map<UUID, AfterstormState> afterstorm = new HashMap<>();
    private final Map<UUID, TempestCast> casts = new HashMap<>();

    public StormcallerAxeWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------
    // Pure deterministic tuning / math helpers (unit-tested)
    // ------------------------------------------------------------------

    static int chargeCap(boolean mythic, int baseCap, int mythicCap) {
        return mythic ? mythicCap : baseCap;
    }

    static int addCharges(int current, int delta, boolean mythic, int baseCap, int mythicCap) {
        int cap = Math.max(0, chargeCap(mythic, baseCap, mythicCap));
        int next = Math.max(0, current) + Math.max(0, delta);
        return Math.min(cap, next);
    }

    static boolean qualifyingMeleeHit(float attackStrength, long nowTick, long lastProcTick,
                                      double strengthGate, int gateTicks) {
        if (!Double.isFinite(attackStrength) || attackStrength + 1.0E-5f < strengthGate) {
            return false;
        }
        if (lastProcTick == NO_TICK) {
            return true;
        }
        return nowTick - lastProcTick >= Math.max(0, gateTicks);
    }

    /** Charges reset cleanly to 0 once {@code idleDelayTicks} elapse out of combat. */
    static int decayCharges(int current, long lastCombatTick, long nowTick, int idleDelayTicks) {
        if (current <= 0) {
            return 0;
        }
        if (lastCombatTick == NO_TICK) {
            return current;
        }
        long delay = Math.max(0, idleDelayTicks);
        if (nowTick - lastCombatTick >= delay) {
            return 0;
        }
        return current;
    }

    static double horizontalDistance(double ax, double az, double bx, double bz) {
        double dx = bx - ax;
        double dz = bz - az;
        return Math.sqrt(dx * dx + dz * dz);
    }

    static boolean inFrontalCone(double originX, double originZ,
                                 double dirX, double dirZ,
                                 double targetX, double targetZ,
                                 double range, double coneRadiansTotal) {
        double dx = targetX - originX;
        double dz = targetZ - originZ;
        double distSq = dx * dx + dz * dz;
        double maxRange = Math.max(0.0, range);
        if (distSq > maxRange * maxRange) {
            return false;
        }
        double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (dirLen < 1.0E-6) {
            return false;
        }
        if (distSq < 1.0E-8) {
            return true;
        }
        double cosAngle = (dx * dirX + dz * dirZ) / (Math.sqrt(distSq) * dirLen);
        cosAngle = Math.max(-1.0, Math.min(1.0, cosAngle));
        double halfAngle = Math.max(0.0, coneRadiansTotal) * 0.5;
        return cosAngle >= Math.cos(halfAngle) - 1.0E-9;
    }

    static double arcRange(int charges, boolean mythic, int mythicFullChargeCap,
                           double baseRange, double mythicFullRange) {
        if (mythic && charges >= mythicFullChargeCap) {
            return mythicFullRange;
        }
        return baseRange;
    }

    static float tempestPrimaryDamage(double baseDamage, double perCharge, int charges) {
        return (float) (Math.max(0.0, baseDamage) + Math.max(0.0, perCharge) * Math.max(0, charges));
    }

    static int tempestMaxTargets(int charges, boolean mythic,
                                 int baseMaxTargets, int mythicMaxTargets) {
        return Math.max(1, mythic ? mythicMaxTargets : baseMaxTargets);
    }

    static float tempestChainDamage(float primaryDamage, double chainFalloff) {
        double clamped = Math.max(0.0, Math.min(1.0, chainFalloff));
        return (float) (Math.max(0.0f, primaryDamage) * clamped);
    }

    /** A whiffed Tempest keeps the banked charges capped - it never mints charges. */
    static int chargesAfterTempestWhiff(int chargesBefore, int cap) {
        int current = Math.max(0, chargesBefore);
        return Math.min(Math.max(0, cap), current);
    }

    static float afterstormDamage(float tempestPrimaryDamage, double multiplier) {
        return (float) (Math.max(0.0f, tempestPrimaryDamage) * Math.max(0.0, multiplier));
    }

    static long afterstormWindowEnd(long landedTick, int windowTicks) {
        return landedTick + Math.max(0, windowTicks);
    }

    static boolean afterstormActive(long readyUntilTick, long nowTick) {
        return nowTick < readyUntilTick;
    }

    static String formatStatus(int charges, boolean mythic, int baseCap, int mythicCap,
                               boolean afterstormReady) {
        int cap = Math.max(1, chargeCap(mythic, baseCap, mythicCap));
        int clamped = Math.max(0, Math.min(cap, charges));
        StringBuilder sb = new StringBuilder("Storm ");
        for (int i = 0; i < cap; i++) {
            sb.append(i < clamped ? '●' : '○');
        }
        sb.append(' ').append(clamped).append('/').append(cap);
        if (clamped >= cap) {
            sb.append(" | PRIMED | STORM FULL");
        }
        if (mythic && afterstormReady) {
            sb.append(" | Afterstorm READY");
        }
        return sb.toString();
    }

    private static double tuned(String key, boolean mythic, double baseFallback, double mythicFallback) {
        if (mythic) {
            String mythicKey = mythicSiblingKey(key);
            if (STORM.has(mythicKey)) {
                return STORM.d(mythicKey);
            }
            return STORM.has(key) ? STORM.d(key) : mythicFallback;
        }
        return STORM.has(key) ? STORM.d(key) : baseFallback;
    }

    private static int tunedI(String key, boolean mythic, int baseFallback, int mythicFallback) {
        return (int) Math.round(tuned(key, mythic, baseFallback, mythicFallback));
    }

    private static double tuned(String key, double fallback) {
        return STORM.has(key) ? STORM.d(key) : fallback;
    }

    private static int tunedI(String key, int fallback) {
        return (int) Math.round(tuned(key, fallback));
    }

    private static String mythicSiblingKey(String key) {
        int dot = key.lastIndexOf('.');
        return dot >= 0
                ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                : "mythic_" + key;
    }

    private static double globalTune(String key, double fallback) {
        return GLOBAL.has(key) ? GLOBAL.d(key) : fallback;
    }

    private static int baseChargeCap() {
        return STORM.has("charge.cap") ? (int) Math.round(STORM.d("charge.cap")) : BASE_CHARGE_CAP;
    }

    private static int mythicChargeCap() {
        return STORM.has("charge.mythic_cap")
                ? (int) Math.round(STORM.d("charge.mythic_cap")) : MYTHIC_CHARGE_CAP;
    }

    // ------------------------------------------------------------------
    // State containers
    // ------------------------------------------------------------------

    private record AfterstormState(long readyUntilTick, float primaryDamage) {
    }

    private record PendingArc(UUID victim, float bonus, boolean fullCharge,
                              boolean primaryHit, boolean mythic, long expiryTick) {
    }

    private static final class TempestCast {
        final ServerLevel level;
        final Vec3 dir;
        final boolean mythic;
        final int totalTicks;
        int ticksLeft;

        TempestCast(ServerLevel level, Vec3 dir, boolean mythic, int totalTicks) {
            this.level = level;
            this.dir = dir;
            this.mythic = mythic;
            this.totalTicks = Math.max(1, totalTicks);
            this.ticksLeft = this.totalTicks;
        }
    }

    // ------------------------------------------------------------------
    // RelicWeaponHandler lifecycle
    // ------------------------------------------------------------------

    @Override
    public RelicType type() {
        return RelicType.STORMCALLER_AXE;
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        if (sp == null || sl == null || sp.isDeadOrDying() || sp.isSpectator()) {
            return;
        }
        long now = ctx.serverTick(sl);
        if (casts.containsKey(sp.getUUID())) {
            return;
        }
        if (mythic) {
            AfterstormState state = afterstorm.get(sp.getUUID());
            if (state != null && afterstormActive(state.readyUntilTick(), now)) {
                if (resolveAfterstorm(sp, sl, state, now)) {
                    afterstorm.remove(sp.getUUID());
                }
                return;
            }
        }
        int cooldown = tunedI("ability2_cooldown_seconds", mythic, 9, 8);
        if (!ctx.tryAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, cooldown)) {
            return;
        }
        Vec3 dir = horizontalDirection(sp);
        int castTicks = Math.max(1, tunedI("tempest.cast_ticks", mythic, 2, 2));
        casts.put(sp.getUUID(), new TempestCast(sl, dir, mythic, castTicks));
        refreshCombat(sp, now);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 1.0f, 0.9f);
        spawnCastCue(sl, sp, mythic);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "Chain Tempest...")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_AQUA),
                FEEDBACK_ABILITY);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        if (sp == null || sl == null || victim == null || !victim.isAlive()) {
            return false;
        }
        if (!ctx.isAttackableTarget(sp, victim)) {
            return false;
        }
        UUID id = sp.getUUID();
        long now = ctx.serverTick(sl);
        double strengthGate = globalTune("melee_attack_strength_gate", 0.85);
        int gateTicks = (int) Math.round(globalTune("melee_passive_gate_ticks", 8.0));
        long lastProc = lastQualifyingHit.getOrDefault(id, NO_TICK);
        if (!qualifyingMeleeHit(sp.getAttackStrengthScale(0.5f), now, lastProc,
                strengthGate, gateTicks)) {
            return false;
        }
        // Pre-swing only: verify full charge and record the token. Charge
        // banking / Arcing Cleave execution happen on the confirmed hit so a
        // blocked or cancelled swing can never consume or gain charge.
        int baseCap = baseChargeCap();
        int mythicCap = mythicChargeCap();
        int cap = chargeCap(mythic, baseCap, mythicCap);
        int current = Math.min(Math.max(0, getCharges(sp)), cap);
        boolean fullCharge = current >= cap;
        float bonus = 0.0f;
        boolean primaryHit = false;
        if (fullCharge) {
            Vec3 origin = sp.position();
            Vec3 dir = horizontalDirection(sp);
            double range = mythic
                    ? tuned("arc.mythic_range", false, 4.5, 4.5)
                    : tuned("arc.range", false, 4.0, 4.0);
            double coneRadians = Math.toRadians(tuned("arc.cone_degrees", false, 120.0, 120.0));
            bonus = (float) tuned("arc.bonus_damage", mythic, 3.0, 3.5);
            Vec3 victimCenter = victim.getBoundingBox().getCenter();
            primaryHit = inFrontalCone(origin.x, origin.z, dir.x, dir.z,
                    victimCenter.x, victimCenter.z, range, coneRadians)
                    && ctx.hasLineOfSight(sl, sp.getEyePosition(), victim.getEyePosition());
        }
        pendingArc.put(id, new PendingArc(victim.getUUID(), bonus, fullCharge,
                primaryHit, mythic, now + 5L));
        return true;
    }

    @Override
    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                           ServerLevel sl, float baseAmount, boolean mythic) {
        if (attacker == null || victim == null || sl == null || baseAmount <= 0.0f) {
            return baseAmount;
        }
        PendingArc pending = pendingArc.get(attacker.getUUID());
        if (pending == null || !pending.fullCharge() || !pending.primaryHit()) {
            return baseAmount;
        }
        long now = ctx.serverTick(sl);
        if (now > pending.expiryTick() || !pending.victim().equals(victim.getUUID())) {
            return baseAmount;
        }
        // Pure damage calculation: no state mutation/VFX/sound here.
        return baseAmount + (pending.bonus() > 0.0f ? pending.bonus() : 0.0f);
    }

    @Override
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    ItemStack weapon, boolean mythic, float dealtAmount,
                                    RelicWeaponContext context) {
        if (attacker == null || level == null || victim == null) return;
        UUID id = attacker.getUUID();
        PendingArc pending = pendingArc.remove(id);
        if (pending == null || !pending.victim().equals(victim.getUUID())) return;
        long now = ctx.serverTick(level);
        if (now > pending.expiryTick()) return;
        lastQualifyingHit.put(id, now);
        refreshCombat(attacker, now);

        int baseCap = baseChargeCap();
        int mythicCap = mythicChargeCap();
        int cap = chargeCap(pending.mythic(), baseCap, mythicCap);
        if (!pending.fullCharge()) {
            int current = Math.min(Math.max(0, getCharges(attacker)), cap);
            int gain = Math.max(0, tunedI("charge.melee_gain", pending.mythic(), 1, 1));
            charges.put(id, addCharges(current, gain, pending.mythic(), baseCap, mythicCap));
            return;
        }

        Vec3 dir = horizontalDirection(attacker);
        double range = pending.mythic()
                ? tuned("arc.mythic_range", false, 4.5, 4.5)
                : tuned("arc.range", false, 4.0, 4.0);
        double coneRadians = Math.toRadians(tuned("arc.cone_degrees", false, 120.0, 120.0));
        boolean primaryHit = pending.primaryHit();
        if (primaryHit) {
            ctx.recordAbilityHit(attacker, victim, AbilityKillKind.ARCANITE_CLEAVE);
            spawnCleaveFeedback(level, victim, pending.mythic(), true);
        }
        int secondaryHits = dealArcSecondary(attacker, level, victim,
                dir, range, coneRadians, pending.bonus());
        if (primaryHit || secondaryHits > 0) {
            charges.put(id, 0);
            if (!primaryHit) {
                level.playSound(null, attacker.blockPosition(), RelicboundSounds.REAPER_WAVE,
                        SoundSource.PLAYERS, 1.0f, 1.1f);
            }
            ctx.sendCombatFeedback(attacker, Component.literal(prefix(pending.mythic()) + "Arcing Cleave!")
                    .withStyle(pending.mythic()
                            ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_AQUA),
                    FEEDBACK_ABILITY);
        }
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (sp == null) {
            return "";
        }
        int baseCap = baseChargeCap();
        int mythicCap = mythicChargeCap();
        boolean afterstormReady = false;
        if (mythic) {
            AfterstormState state = afterstorm.get(sp.getUUID());
            if (state != null) {
                long now = sp.level() instanceof ServerLevel sl ? ctx.serverTick(sl) : 0L;
                afterstormReady = afterstormActive(state.readyUntilTick(), now);
            }
        }
        return formatStatus(getCharges(sp), mythic, baseCap, mythicCap, afterstormReady);
    }

    @Override
    public void tick(MinecraftServer server) {
        if (server == null) {
            return;
        }
        long now = server.getTickCount();
        tickCasts(server, now);
        tickChargeDecay(server, now);
        tickAfterstorm(now);
        tickPendingArc(now);
        tickOrbitParticles(server, now);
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
        casts.clear();
        charges.clear();
        lastCombatTick.clear();
        lastQualifyingHit.clear();
        pendingArc.clear();
        afterstorm.clear();
    }

    // ------------------------------------------------------------------
    // Storm Charge state helpers
    // ------------------------------------------------------------------

    private int getCharges(ServerPlayer sp) {
        return sp == null ? 0 : Math.max(0, charges.getOrDefault(sp.getUUID(), 0));
    }

    private void refreshCombat(ServerPlayer sp, long now) {
        if (sp != null) {
            lastCombatTick.put(sp.getUUID(), now);
        }
    }

    @Override
    public void cleanupPlayer(UUID uuid) {
        if (uuid == null) {
            return;
        }
        casts.remove(uuid);
        charges.remove(uuid);
        lastCombatTick.remove(uuid);
        lastQualifyingHit.remove(uuid);
        pendingArc.remove(uuid);
        afterstorm.remove(uuid);
    }

    private static String prefix(boolean mythic) {
        return mythic ? "[MYTHIC Arcanite Reaper] " : "[Arcanite Reaper] ";
    }

    // ------------------------------------------------------------------
    // Arcing Cleave passive
    // ------------------------------------------------------------------

    /**
     * Hits ONLY other enemies in the frontal arc; the primary victim's bonus is
     * folded into the single vanilla/Better Combat hurt via
     * {@link #modifyOutgoingMeleeDamage}.
     */
    private int dealArcSecondary(ServerPlayer sp, ServerLevel sl, LivingEntity primaryVictim,
                                 Vec3 dir, double range, double coneRadians, float bonus) {
        Vec3 origin = sp.position();
        AABB box = new AABB(origin.x - range, origin.y - 3.0, origin.z - range,
                origin.x + range, origin.y + 4.0, origin.z + range);
        UUID primaryId = primaryVictim.getUUID();
        int hits = 0;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> ctx.isAttackableTarget(sp, e) && !e.getUUID().equals(primaryId))) {
            Vec3 center = e.getBoundingBox().getCenter();
            if (!inFrontalCone(origin.x, origin.z, dir.x, dir.z,
                    center.x, center.z, range, coneRadians)) {
                continue;
            }
            if (!ctx.hasLineOfSight(sl, sp.getEyePosition(), e.getEyePosition())) {
                continue;
            }
            if (!ctx.dealPhysical(sp, sl, e, bonus, false)) {
                continue;
            }
            hits++;
            ctx.recordAbilityHit(sp, e, AbilityKillKind.ARCANITE_CLEAVE);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    e.getX(), e.getY() + 1.0, e.getZ(), 6, 0.25, 0.35, 0.25, 0.02);
        }
        return hits;
    }

    private void spawnCleaveFeedback(ServerLevel sl, LivingEntity victim, boolean mythic,
                                     boolean impactSound) {
        sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                victim.getX(), victim.getY() + 1.0, victim.getZ(), 8, 0.25, 0.35, 0.25, 0.02);
        if (mythic) {
            sl.sendParticles(ParticleTypes.END_ROD,
                    victim.getX(), victim.getY() + 1.2, victim.getZ(), 2, 0.15, 0.25, 0.15, 0.01);
        }
        if (impactSound) {
            sl.playSound(null, victim.blockPosition(), RelicboundSounds.REAPER_WAVE,
                    SoundSource.PLAYERS, 1.0f, 1.1f);
        }
    }

    // ------------------------------------------------------------------
    // Chain Tempest + Mythic Afterstorm
    // ------------------------------------------------------------------

    private static Vec3 horizontalDirection(ServerPlayer sp) {
        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0.0, look.z);
        if (dir.lengthSqr() < 1.0E-4) {
            return new Vec3(0.0, 0.0, 1.0);
        }
        return dir.normalize();
    }

    private void spawnCastCue(ServerLevel sl, ServerPlayer sp, boolean mythic) {
        for (int i = 0; i < 4; i++) {
            double angle = Math.PI * 0.5 * i;
            double x = sp.getX() + Math.cos(angle) * 0.55;
            double z = sp.getZ() + Math.sin(angle) * 0.55;
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    x, sp.getY() + 1.0, z, 1, 0.0, 0.0, 0.0, 0.0);
        }
        if (mythic) {
            sl.sendParticles(ParticleTypes.END_ROD,
                    sp.getX(), sp.getY() + 1.2, sp.getZ(), 2, 0.2, 0.25, 0.2, 0.01);
        }
    }

    private void tickCasts(MinecraftServer server, long now) {
        if (casts.isEmpty()) {
            return;
        }
        List<Map.Entry<UUID, TempestCast>> snapshot = new ArrayList<>(casts.entrySet());
        for (Map.Entry<UUID, TempestCast> entry : snapshot) {
            UUID uuid = entry.getKey();
            TempestCast cast = entry.getValue();
            if (casts.get(uuid) != cast) {
                continue;
            }
            ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
            ServerLevel sl = sp != null && sp.level() instanceof ServerLevel level ? level : null;
            if (sp == null) {
                casts.remove(uuid);
                continue;
            }
            if (sl == null || sp.isDeadOrDying() || sp.isSpectator()) {
                casts.remove(uuid);
                continue;
            }
            if (sl != cast.level) {
                casts.remove(uuid);
                ctx.refundAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, 1.0);
                ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic)
                                + "Tempest cancelled — dimension changed.")
                        .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
                continue;
            }
            if (ctx.heldRelic(sp) != RelicType.STORMCALLER_AXE) {
                casts.remove(uuid);
                ctx.refundAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, 1.0);
                ctx.sendCombatFeedback(sp, Component.literal(prefix(cast.mythic)
                                + "Tempest cancelled.").withStyle(ChatFormatting.GRAY),
                        FEEDBACK_ERROR);
                continue;
            }
            cast.ticksLeft--;
            if (cast.ticksLeft > 0) {
                spawnCastCue(sl, sp, cast.mythic);
                continue;
            }
            casts.remove(uuid);
            resolveTempest(sp, sl, cast, now);
        }
    }

    private List<LivingEntity> collectConeTargets(ServerPlayer sp, ServerLevel sl,
                                                  Vec3 origin, Vec3 dir,
                                                  double range, double coneRadians) {
        AABB box = new AABB(origin.x - range, origin.y - 3.0, origin.z - range,
                origin.x + range, origin.y + 4.0, origin.z + range);
        List<LivingEntity> result = new ArrayList<>();
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> ctx.isAttackableTarget(sp, e))) {
            Vec3 center = e.getBoundingBox().getCenter();
            if (!inFrontalCone(origin.x, origin.z, dir.x, dir.z,
                    center.x, center.z, range, coneRadians)) {
                continue;
            }
            if (!ctx.hasLineOfSight(sl, sp.getEyePosition(), e.getEyePosition())) {
                continue;
            }
            result.add(e);
        }
        result.sort(Comparator.comparingDouble(e -> {
            Vec3 center = e.getBoundingBox().getCenter();
            double dx = center.x - origin.x;
            double dz = center.z - origin.z;
            return dx * dx + dz * dz;
        }));
        return result;
    }

    private void resolveTempest(ServerPlayer sp, ServerLevel sl, TempestCast cast, long now) {
        boolean mythic = cast.mythic;
        double range = tuned("tempest.range", mythic, 10.0, 10.0);
        double coneRadians = tuned("tempest.cone_radians", mythic, 1.6, 1.6);
        List<LivingEntity> candidates = collectConeTargets(sp, sl, sp.position(),
                cast.dir, range, coneRadians);
        int cap = chargeCap(mythic, baseChargeCap(), mythicChargeCap());

        if (candidates.isEmpty()) {
            int current = Math.min(Math.max(0, getCharges(sp)), cap);
            charges.put(sp.getUUID(), chargesAfterTempestWhiff(current, cap));
            ctx.refundAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, 1.0);
            ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic) + "No target in sightline")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return;
        }

        int banked = Math.min(Math.max(0, getCharges(sp)), cap);
        charges.put(sp.getUUID(), 0);
        float primaryDamage = tempestPrimaryDamage(
                tuned("tempest.primary_base", mythic, 3.0, 3.0),
                tuned("tempest.primary_per_charge", mythic, 1.5, 1.5),
                banked);
        int maxTargets = tempestMaxTargets(banked, mythic,
                tunedI("tempest.max_targets", false, BASE_MAX_TEMPEST_TARGETS, MYTHIC_MAX_TEMPEST_TARGETS),
                tunedI("tempest.max_targets", true, BASE_MAX_TEMPEST_TARGETS, MYTHIC_MAX_TEMPEST_TARGETS));
        float chainDamage = tempestChainDamage(primaryDamage,
                tuned("tempest.chain_falloff", mythic, 0.60, 0.60));
        double chainRadius = tuned("tempest.chain_radius", mythic, 5.0, 5.0);

        Set<UUID> hit = new HashSet<>();
        LivingEntity current = candidates.get(0);
        Vec3 previous = sp.getEyePosition();
        for (int i = 0; i < maxTargets && current != null; i++) {
            hit.add(current.getUUID());
            float dmg = i == 0 ? primaryDamage : chainDamage;
            ctx.dealArmorPiercing(sp, sl, current, dmg, true);
            ctx.recordAbilityHit(sp, current,
                    i == 0 ? AbilityKillKind.ARCANITE_CLEAVE : AbilityKillKind.ARCANITE_BOUNCE);
            Vec3 center = current.getBoundingBox().getCenter();
            ctx.beam(sl, previous, center, ParticleTypes.ELECTRIC_SPARK, ParticleTypes.SOUL);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    current.getX(), current.getY() + 1.0, current.getZ(),
                    8, 0.3, 0.4, 0.3, 0.06);
            previous = center;
            current = (i + 1 < maxTargets)
                    ? ctx.nearestEnemyWithLos(sp, sl, previous, chainRadius, hit)
                    : null;
        }
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 0.9f, 1.0f);
        refreshCombat(sp, now);
        if (mythic) {
            double seconds = tuned("tempest.afterstorm_seconds", true, 3.0, 3.0);
            int windowTicks = Math.max(1, (int) Math.round(seconds * 20.0));
            afterstorm.put(sp.getUUID(),
                    new AfterstormState(afterstormWindowEnd(now, windowTicks), primaryDamage));
        }
        ctx.sendCombatFeedback(sp, Component.literal(prefix(mythic)
                        + "Chain Tempest — " + hit.size() + " struck!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_AQUA),
                FEEDBACK_ABILITY);
    }

    private boolean resolveAfterstorm(ServerPlayer sp, ServerLevel sl,
                                      AfterstormState state, long now) {
        Vec3 dir = horizontalDirection(sp);
        double range = tuned("tempest.range", true, 10.0, 10.0);
        double coneRadians = tuned("tempest.cone_radians", true, 1.6, 1.6);
        List<LivingEntity> targets = collectConeTargets(sp, sl, sp.position(),
                dir, range, coneRadians);
        if (targets.isEmpty()) {
            ctx.sendCombatFeedback(sp, Component.literal(prefix(true) + "No target in sightline")
                    .withStyle(ChatFormatting.GRAY), FEEDBACK_ERROR);
            return false;
        }
        int maxTargets = Math.max(1, tunedI("tempest.max_targets", true,
                BASE_MAX_TEMPEST_TARGETS, MYTHIC_MAX_TEMPEST_TARGETS));
        float primary = afterstormDamage(state.primaryDamage(),
                tuned("tempest.afterstorm_damage_multiplier", true, 0.50, 0.50));
        float chain = tempestChainDamage(primary,
                tuned("tempest.chain_falloff", true, 0.60, 0.60));
        double chainRadius = tuned("tempest.chain_radius", true, 5.0, 5.0);

        Set<UUID> hit = new HashSet<>();
        LivingEntity current = targets.get(0);
        Vec3 previous = sp.getEyePosition();
        int hitCount = 0;
        for (int i = 0; i < maxTargets && current != null; i++) {
            hit.add(current.getUUID());
            float dmg = i == 0 ? primary : chain;
            ctx.dealArmorPiercing(sp, sl, current, dmg, true);
            ctx.recordAbilityHit(sp, current,
                    i == 0 ? AbilityKillKind.ARCANITE_CLEAVE : AbilityKillKind.ARCANITE_BOUNCE);
            Vec3 center = current.getBoundingBox().getCenter();
            ctx.beam(sl, previous, center, ParticleTypes.END_ROD, ParticleTypes.ELECTRIC_SPARK);
            sl.sendParticles(ParticleTypes.END_ROD,
                    current.getX(), current.getY() + 1.0, current.getZ(),
                    6, 0.25, 0.35, 0.25, 0.03);
            previous = center;
            hitCount++;
            current = (i + 1 < maxTargets)
                    ? ctx.nearestEnemyWithLos(sp, sl, previous, chainRadius, hit)
                    : null;
        }
        refreshCombat(sp, now);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 1.0f, 1.25f);
        ctx.sendCombatFeedback(sp, Component.literal(prefix(true) + "Afterstorm — "
                        + hitCount + " struck!").withStyle(ChatFormatting.LIGHT_PURPLE),
                FEEDBACK_ABILITY);
        return true;
    }

    // ------------------------------------------------------------------
    // Per-tick upkeep
    // ------------------------------------------------------------------

    private void tickChargeDecay(MinecraftServer server, long now) {
        if (charges.isEmpty()) {
            return;
        }
        int idleTicks = tunedI("charge.out_of_combat_ticks", false, 200, 200);
        for (UUID uuid : new ArrayList<>(charges.keySet())) {
            int current = charges.getOrDefault(uuid, 0);
            if (current <= 0) {
                continue;
            }
            long lastCombat = lastCombatTick.getOrDefault(uuid, NO_TICK);
            int next = decayCharges(current, lastCombat, now, idleTicks);
            if (next != current) {
                charges.put(uuid, next);
            }
        }
    }

    private void tickAfterstorm(long now) {
        if (afterstorm.isEmpty()) {
            return;
        }
        afterstorm.entrySet().removeIf(entry ->
                !afterstormActive(entry.getValue().readyUntilTick(), now));
    }

    private void tickPendingArc(long now) {
        if (pendingArc.isEmpty()) {
            return;
        }
        pendingArc.entrySet().removeIf(entry -> now > entry.getValue().expiryTick());
    }

    /**
     * Subtle charge readout: only while full/primed, once every 5 ticks (never
     * a per-tick particle storm).
     */
    private void tickOrbitParticles(MinecraftServer server, long now) {
        if (charges.isEmpty() || (now % 5L) != 0L) {
            return;
        }
        for (Map.Entry<UUID, Integer> entry : new ArrayList<>(charges.entrySet())) {
            int banked = entry.getValue();
            if (banked <= 0) {
                continue;
            }
            ServerPlayer sp = server.getPlayerList().getPlayer(entry.getKey());
            if (sp == null || !sp.isAlive() || sp.isSpectator()
                    || !(sp.level() instanceof ServerLevel sl)) {
                continue;
            }
            if (ctx.heldRelic(sp) != RelicType.STORMCALLER_AXE) {
                continue;
            }
            boolean mythic = ctx.isMythic(sp);
            int cap = chargeCap(mythic, baseChargeCap(), mythicChargeCap());
            if (Math.min(banked, cap) < cap) {
                continue;
            }
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    sp.getX(), sp.getY() + 1.9, sp.getZ(), 1, 0.28, 0.12, 0.28, 0.0);
            if (mythic) {
                sl.sendParticles(ParticleTypes.END_ROD,
                        sp.getX(), sp.getY() + 2.0, sp.getZ(), 1, 0.2, 0.1, 0.2, 0.0);
            }
        }
    }
}
