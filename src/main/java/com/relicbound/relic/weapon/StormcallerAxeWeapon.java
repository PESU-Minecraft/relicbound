package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicboundSounds;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Arcanite Reaper: Storm Charge builder/spender loop, Stormcaller's Arc
 * (Arcing Cleave) and the aimed Chain Tempest with the Mythic Afterstorm recast.
 *
 * <p>The old automatic every-3rd-hit traveling Crescent Wave is gone. Melee hits
 * bank Storm Charge (0-5, 0-6 on the Mythic Arcanite Reaper). At 3+ charges the
 * next qualifying melee spends them on an instant 120-degree frontal arc whose
 * outer sweetspot refunds a charge and marks targets Conductive. R channels a
 * 4-tick Chain Tempest telegraph into an aimed 10b cone with charge-scaled
 * armour-piercing damage and 60% LOS chain bounces.</p>
 */
public final class StormcallerAxeWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View STORM = RelicTuning.w("stormcaller_axe");
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");
    private static final Identifier CAST_SLOW_ID =
            Identifier.fromNamespaceAndPath("relicbound", "stormcaller_cast_slow");
    private static final long NO_TICK = Long.MIN_VALUE;

    /** Default charge caps matching tools/weapon_tuning_fragments/stormcaller_axe.json. */
    static final int BASE_CHARGE_CAP = 5;
    static final int MYTHIC_CHARGE_CAP = 6;
    /** Default max total Chain Tempest targets (primary included). */
    static final int BASE_MAX_TEMPEST_TARGETS = 3;
    static final int MYTHIC_MAX_TEMPEST_TARGETS = 4;

    private final RelicWeaponContext ctx;

    private final Map<UUID, Integer> charges = new HashMap<>();
    private final Map<UUID, Long> lastCombatTick = new HashMap<>();
    private final Map<UUID, Long> lastQualifyingHit = new HashMap<>();
    private final Map<UUID, Long> arcCooldownUntil = new HashMap<>();
    /** Per attacker: victim UUID -> tick at which Conductive expires. */
    private final Map<UUID, Map<UUID, Long>> conductiveUntil = new HashMap<>();
    /** Per attacker: victim UUID -> last tick the Conductive extra-charge proc fired. */
    private final Map<UUID, Map<UUID, Long>> conductiveIcd = new HashMap<>();
    private final Map<UUID, AfterstormState> afterstorm = new HashMap<>();
    private final Map<UUID, TempestCast> casts = new HashMap<>();
    private final Set<UUID> pendingSlowClear = new HashSet<>();
    private final List<ArcVisual> arcVisuals = new ArrayList<>();

    public StormcallerAxeWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------
    // Pure deterministic tuning / math helpers (unit-tested)
    // ------------------------------------------------------------------

    enum ArcBand {
        INNER,
        OUTER,
        NONE
    }

    static int chargeCap(boolean mythic, int baseCap, int mythicCap) {
        return mythic ? mythicCap : baseCap;
    }

    static int addCharges(int current, int delta, boolean mythic, int baseCap, int mythicCap) {
        int cap = Math.max(0, chargeCap(mythic, baseCap, mythicCap));
        int next = Math.max(0, current) + Math.max(0, delta);
        return Math.min(cap, next);
    }

    static int grantMeleeCharge(int current, boolean mythic,
                                boolean targetConductive, boolean conductiveProcReady,
                                int meleeGain, int conductiveBonusGain,
                                int baseCap, int mythicCap) {
        int gain = Math.max(0, meleeGain);
        if (targetConductive && conductiveProcReady) {
            gain += Math.max(0, conductiveBonusGain);
        }
        return addCharges(current, gain, mythic, baseCap, mythicCap);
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

    static int decayCharges(int current, long lastCombatTick, long nowTick,
                            int idleDelayTicks, int decayIntervalTicks) {
        if (current <= 0) {
            return 0;
        }
        if (lastCombatTick == NO_TICK) {
            return current;
        }
        long delay = Math.max(0, idleDelayTicks);
        long interval = Math.max(1, decayIntervalTicks);
        long elapsed = nowTick - lastCombatTick;
        if (elapsed < delay) {
            return current;
        }
        long steps = 1L + (elapsed - delay) / interval;
        long remaining = current - steps;
        return remaining <= 0 ? 0 : (int) remaining;
    }

    static boolean isConductive(long expiryTick, long nowTick) {
        return expiryTick > nowTick;
    }

    static boolean conductiveProcReady(boolean targetConductive, long nowTick,
                                       long lastProcTick, int icdTicks) {
        if (!targetConductive) {
            return false;
        }
        if (lastProcTick == NO_TICK) {
            return true;
        }
        return nowTick - lastProcTick >= Math.max(0, icdTicks);
    }

    static float conductiveBonusDamage(float baseWeaponHit, double bonusFraction) {
        return (float) (Math.max(0.0f, baseWeaponHit) * Math.max(0.0, bonusFraction));
    }

    static long conductiveExpiry(long nowTick, int durationTicks) {
        return nowTick + Math.max(0, durationTicks);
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

    static boolean nearAimLine(double originX, double originZ,
                               double dirX, double dirZ,
                               double targetX, double targetZ,
                               double range, double halfWidth) {
        double dx = targetX - originX;
        double dz = targetZ - originZ;
        double dirLen = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (dirLen < 1.0E-6) {
            return false;
        }
        double ux = dirX / dirLen;
        double uz = dirZ / dirLen;
        double along = dx * ux + dz * uz;
        if (along < 0.0 || along > Math.max(0.0, range)) {
            return false;
        }
        double perp = Math.abs(dx * uz - dz * ux);
        return perp <= Math.max(0.0, halfWidth);
    }

    static ArcBand classifyArcBand(double horizontalDistance, double innerRange, double outerRange) {
        if (horizontalDistance < 0.0) {
            return ArcBand.NONE;
        }
        if (horizontalDistance <= innerRange) {
            return ArcBand.INNER;
        }
        if (horizontalDistance <= outerRange) {
            return ArcBand.OUTER;
        }
        return ArcBand.NONE;
    }

    static double arcRange(int charges, boolean mythic, int mythicFullChargeCap,
                           double baseRange, double mythicFullRange) {
        if (mythic && charges >= mythicFullChargeCap) {
            return mythicFullRange;
        }
        return baseRange;
    }

    static float arcBonusDamage(ArcBand band, boolean mythic,
                                double innerBonus, double mythicInnerBonus,
                                double outerBonus, double mythicOuterBonus) {
        return switch (band) {
            case INNER -> (float) (mythic ? mythicInnerBonus : innerBonus);
            case OUTER -> (float) (mythic ? mythicOuterBonus : outerBonus);
            case NONE -> 0.0f;
        };
    }

    static int resolveArcChargeCost(int chargesBefore, boolean anyTargetHit,
                                    boolean anyOuterHit, int arcCost, int whiffCost,
                                    int outerRefund) {
        int current = Math.max(0, chargesBefore);
        if (!anyTargetHit) {
            return Math.max(0, current - Math.max(0, whiffCost));
        }
        int after = Math.max(0, current - Math.max(0, arcCost));
        if (anyOuterHit) {
            after += Math.max(0, outerRefund);
        }
        return after;
    }

    static float tempestPrimaryDamage(double baseDamage, double perCharge, int charges) {
        return (float) (Math.max(0.0, baseDamage) + Math.max(0.0, perCharge) * Math.max(0, charges));
    }

    static int tempestMaxTargets(int charges, boolean mythic,
                                 int baseMaxTargets, int mythicMaxTargets) {
        int cap = Math.max(1, mythic ? mythicMaxTargets : baseMaxTargets);
        int formula = 1 + Math.max(0, charges) / 2;
        return Math.min(cap, formula);
    }

    static float tempestChainDamage(float primaryDamage, double chainFalloff) {
        double clamped = Math.max(0.0, Math.min(1.0, chainFalloff));
        return (float) (Math.max(0.0f, primaryDamage) * clamped);
    }

    static int chargesAfterTempestWhiff(int chargesBefore, boolean mythic, int mythicRetain) {
        int current = Math.max(0, chargesBefore);
        if (current <= 0 || !mythic) {
            return current;
        }
        return Math.max(current, Math.max(0, mythicRetain));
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
        if (clamped >= 3) {
            sb.append(" | PRIMED");
        }
        if (clamped >= cap) {
            sb.append(" | STORM FULL");
        }
        if (mythic && afterstormReady) {
            sb.append(" | Afterstorm READY");
        }
        return sb.toString();
    }

    private static double tune(String key, boolean mythic, double fallback) {
        if (mythic) {
            String mythicKey = mythicSiblingKey(key);
            if (STORM.has(mythicKey)) {
                return STORM.d(key, true);
            }
        }
        return STORM.has(key) ? STORM.d(key) : fallback;
    }

    private static double tune(String key, double fallback) {
        return STORM.has(key) ? STORM.d(key) : fallback;
    }

    private static int tuneI(String key, boolean mythic, int fallback) {
        return (int) Math.round(tune(key, mythic, fallback));
    }

    private static int tuneI(String key, int fallback) {
        return (int) Math.round(tune(key, fallback));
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

    // ------------------------------------------------------------------
    // State containers
    // ------------------------------------------------------------------

    private record AfterstormState(long readyUntilTick, float primaryDamage) {
    }

    private record ArcSwing(boolean anyTargetHit, boolean anyOuterHit, boolean anyBonusLanded) {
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

    private static final class ArcVisual {
        final UUID owner;
        final ServerLevel level;
        final Vec3 origin;
        final Vec3 dir;
        final double range;
        final double coneRadians;
        final boolean mythic;
        final int totalTicks;
        int age;

        ArcVisual(UUID owner, ServerLevel level, Vec3 origin, Vec3 dir,
                  double range, double coneRadians, boolean mythic, int totalTicks) {
            this.owner = owner;
            this.level = level;
            this.origin = origin;
            this.dir = dir;
            this.range = range;
            this.coneRadians = coneRadians;
            this.mythic = mythic;
            this.totalTicks = Math.max(1, totalTicks);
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
    public boolean isActionLocked(ServerPlayer sp, ServerLevel sl) {
        if (sp == null) {
            return false;
        }
        TempestCast cast = casts.get(sp.getUUID());
        return cast != null && (sl == null || cast.level == sl);
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        if (sp == null || sl == null) {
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
        int cooldown = tuneI("ability2_cooldown_seconds", mythic, mythic ? 8 : 9);
        if (!ctx.tryAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, cooldown)) {
            return;
        }
        Vec3 dir = horizontalDirection(sp);
        int castTicks = Math.max(1, tuneI("tempest.cast_telegraph_ticks", mythic, 4));
        casts.put(sp.getUUID(), new TempestCast(sl, dir, mythic, castTicks));
        refreshCombat(sp, now);
        applyCastSlow(sp, tune("tempest.cast_slow_fraction", mythic, 0.30));
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 1.0f, 0.9f);
        spawnConvergingSparks(sl, sp, castTicks, castTicks, mythic);
        notifyTempestIncoming(sp, sl, dir, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        if (sp == null || sl == null || victim == null || !victim.isAlive()) {
            return false;
        }
        long now = ctx.serverTick(sl);
        double strengthGate = globalTune("melee_attack_strength_gate", 0.85);
        int gateTicks = (int) Math.round(globalTune("melee_passive_gate_ticks", 8.0));
        long lastProc = lastQualifyingHit.getOrDefault(sp.getUUID(), NO_TICK);
        if (!qualifyingMeleeHit(sp.getAttackStrengthScale(0.5f), now, lastProc,
                strengthGate, gateTicks)) {
            return false;
        }
        lastQualifyingHit.put(sp.getUUID(), now);
        refreshCombat(sp, now);

        int baseCap = tuneI("charge.max", BASE_CHARGE_CAP);
        int mythicCap = tuneI("charge.mythic_max", MYTHIC_CHARGE_CAP);
        int cap = chargeCap(mythic, baseCap, mythicCap);
        int current = Math.min(Math.max(0, getCharges(sp)), cap);

        boolean targetConductive = isConductiveTarget(sp, victim, now);
        int icdTicks = tuneI("charge.conductive_icd_ticks", 20);
        boolean procReady = conductiveProcReady(targetConductive, now,
                lastConductiveProc(sp, victim), icdTicks);

        boolean bonusLanded = false;
        if (procReady) {
            markConductiveProc(sp, victim, now);
            float baseHit = baseWeaponHit(sp, mythic);
            float bonus = conductiveBonusDamage(baseHit,
                    tune("conductive.bonus_fraction", 0.10));
            if (bonus > 0.0f) {
                // Physical packet: respects shields and the victim's current i-frames.
                bonusLanded = ctx.dealPhysical(sp, sl, victim, bonus, false);
            }
        }

        int threshold = tuneI("charge.arc_threshold", 3);
        int arcCost = tuneI("charge.arc_cost", 3);
        int whiffCost = tuneI("charge.whiff_cost", 1);
        int outerRefund = tuneI("arc.outer_refund", 1);
        long arcReadyAt = arcCooldownUntil.getOrDefault(sp.getUUID(), NO_TICK);
        boolean primed = current >= threshold && (arcReadyAt == NO_TICK || now >= arcReadyAt);

        int afterArcCharges = current;
        if (primed) {
            ArcSwing swing = executeArcingCleave(sp, sl, mythic, current, now);
            afterArcCharges = resolveArcChargeCost(current, swing.anyTargetHit(),
                    swing.anyOuterHit(), arcCost, whiffCost, outerRefund);
            if (!swing.anyTargetHit()) {
                int whiffCooldown = tuneI("charge.whiff_cooldown_ticks", 30);
                arcCooldownUntil.put(sp.getUUID(), now + Math.max(0, whiffCooldown));
                sp.sendSystemMessage(Component.literal(prefix(mythic)
                                + "Arcing Cleave whiffed — -1 charge")
                        .withStyle(ChatFormatting.GRAY), true);
            } else if (swing.anyOuterHit()) {
                sp.sendSystemMessage(Component.literal(prefix(mythic)
                                + "Arcing Cleave — Sweetspot!")
                        .withStyle(ChatFormatting.AQUA), true);
            } else {
                sp.sendSystemMessage(Component.literal(prefix(mythic) + "Arcing Cleave!")
                        .withStyle(ChatFormatting.DARK_AQUA), true);
            }
            bonusLanded |= swing.anyBonusLanded();
        }

        int next = grantMeleeCharge(afterArcCharges, mythic, targetConductive, procReady,
                tuneI("charge.melee_gain", 1),
                tuneI("charge.conductive_bonus_gain", 1),
                baseCap, mythicCap);
        charges.put(sp.getUUID(), next);
        return bonusLanded;
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killed == null) {
            return;
        }
        UUID victimId = killed.getUUID();
        for (Map<UUID, Long> map : conductiveUntil.values()) {
            map.remove(victimId);
        }
        for (Map<UUID, Long> map : conductiveIcd.values()) {
            map.remove(victimId);
        }
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (sp == null) {
            return "";
        }
        int baseCap = tuneI("charge.max", BASE_CHARGE_CAP);
        int mythicCap = tuneI("charge.mythic_max", MYTHIC_CHARGE_CAP);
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
        clearPendingCastSlows(server);
        tickCasts(server, now);
        tickChargeDecay(server, now);
        tickAfterstorm(now);
        tickConductiveCleanup(now);
        tickArcVisuals(server);
        tickOrbitParticles(server, now);
    }

    @Override
    public void cleanupOnDeath(UUID uuid) {
        cleanupPlayerState(uuid);
    }

    @Override
    public void cleanupOnDisconnect(UUID uuid) {
        cleanupPlayerState(uuid);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        if (server != null) {
            for (UUID uuid : new ArrayList<>(casts.keySet())) {
                ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
                if (sp != null) {
                    clearCastSlow(sp);
                }
            }
        }
        casts.clear();
        charges.clear();
        lastCombatTick.clear();
        lastQualifyingHit.clear();
        arcCooldownUntil.clear();
        conductiveUntil.clear();
        conductiveIcd.clear();
        afterstorm.clear();
        pendingSlowClear.clear();
        arcVisuals.clear();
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

    private boolean isConductiveTarget(ServerPlayer sp, LivingEntity target, long now) {
        if (sp == null || target == null) {
            return false;
        }
        Map<UUID, Long> map = conductiveUntil.get(sp.getUUID());
        if (map == null) {
            return false;
        }
        Long expiry = map.get(target.getUUID());
        return expiry != null && isConductive(expiry, now);
    }

    private long lastConductiveProc(ServerPlayer sp, LivingEntity target) {
        if (sp == null || target == null) {
            return NO_TICK;
        }
        Map<UUID, Long> map = conductiveIcd.get(sp.getUUID());
        if (map == null) {
            return NO_TICK;
        }
        return map.getOrDefault(target.getUUID(), NO_TICK);
    }

    private void markConductiveProc(ServerPlayer sp, LivingEntity target, long now) {
        if (sp == null || target == null) {
            return;
        }
        conductiveIcd.computeIfAbsent(sp.getUUID(), k -> new HashMap<>())
                .put(target.getUUID(), now);
    }

    private void applyConductive(ServerPlayer sp, LivingEntity target, long now, int durationTicks) {
        if (sp == null || target == null) {
            return;
        }
        conductiveUntil.computeIfAbsent(sp.getUUID(), k -> new HashMap<>())
                .put(target.getUUID(), conductiveExpiry(now, durationTicks));
    }

    private float baseWeaponHit(ServerPlayer sp, boolean mythic) {
        double attackDamage = sp.getAttributeValue(Attributes.ATTACK_DAMAGE);
        if (attackDamage > 0.0 && Double.isFinite(attackDamage)) {
            return (float) attackDamage;
        }
        return (float) tune("conductive.base_hit", mythic, mythic ? 12.0 : 11.0);
    }

    private void cleanupPlayerState(UUID uuid) {
        if (uuid == null) {
            return;
        }
        TempestCast cast = casts.remove(uuid);
        if (cast != null) {
            pendingSlowClear.add(uuid);
        }
        charges.remove(uuid);
        lastCombatTick.remove(uuid);
        lastQualifyingHit.remove(uuid);
        arcCooldownUntil.remove(uuid);
        afterstorm.remove(uuid);
        conductiveUntil.remove(uuid);
        conductiveIcd.remove(uuid);
        for (Map<UUID, Long> map : conductiveUntil.values()) {
            map.remove(uuid);
        }
        for (Map<UUID, Long> map : conductiveIcd.values()) {
            map.remove(uuid);
        }
        arcVisuals.removeIf(v -> v.owner.equals(uuid));
    }

    private static String prefix(boolean mythic) {
        return mythic ? "[MYTHIC Arcanite Reaper] " : "[Arcanite Reaper] ";
    }

    // ------------------------------------------------------------------
    // Arcing Cleave passive
    // ------------------------------------------------------------------

    private ArcSwing executeArcingCleave(ServerPlayer sp, ServerLevel sl, boolean mythic,
                                         int chargesAtStart, long now) {
        Vec3 dir = horizontalDirection(sp);
        int mythicCap = tuneI("charge.mythic_max", MYTHIC_CHARGE_CAP);
        double range = arcRange(chargesAtStart, mythic, mythicCap,
                tune("arc.range", 4.0), tune("arc.mythic_full_range", 4.5));
        double innerRange = tune("arc.inner_range", 2.2);
        double coneRadians = Math.toRadians(tune("arc.cone_degrees", 120.0));

        spawnArcVisual(sp, sl, dir, range, coneRadians, mythic);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_WAVE,
                SoundSource.PLAYERS, 1.0f, 1.1f);

        double innerBonus = tune("arc.inner_bonus", 1.1);
        double mythicInnerBonus = tune("arc.mythic_inner_bonus", 1.2);
        double outerBonus = tune("arc.outer_bonus", 4.4);
        double mythicOuterBonus = tune("arc.mythic_outer_bonus", 4.8);
        int conductiveTicks = tuneI("conductive.arc_duration_ticks", 60);

        Vec3 origin = sp.position();
        AABB box = new AABB(origin.x - range, origin.y - 3.0, origin.z - range,
                origin.x + range, origin.y + 4.0, origin.z + range);
        boolean anyTarget = false;
        boolean anyOuter = false;
        boolean anyLanded = false;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != sp && e.isAlive() && !ctx.isFriendly(sp, e))) {
            Vec3 center = e.getBoundingBox().getCenter();
            if (!inFrontalCone(origin.x, origin.z, dir.x, dir.z,
                    center.x, center.z, range, coneRadians)) {
                continue;
            }
            if (!ctx.hasLineOfSight(sl, sp.getEyePosition(), e.getEyePosition())) {
                continue;
            }
            double dist = horizontalDistance(origin.x, origin.z, center.x, center.z);
            ArcBand band = classifyArcBand(dist, innerRange, range);
            if (band == ArcBand.NONE) {
                continue;
            }
            anyTarget = true;
            float bonus = arcBonusDamage(band, mythic,
                    innerBonus, mythicInnerBonus, outerBonus, mythicOuterBonus);
            if (bonus <= 0.0f) {
                continue;
            }
            // Physical: respects facing shields and the target's current i-frames.
            boolean landed = ctx.dealPhysical(sp, sl, e, bonus, false);
            if (!landed) {
                continue;
            }
            anyLanded = true;
            ctx.recordAbilityHit(sp, e, AbilityKillKind.ARCANITE_CLEAVE);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    e.getX(), e.getY() + 1.0, e.getZ(), 6, 0.25, 0.35, 0.25, 0.02);
            if (band == ArcBand.OUTER) {
                anyOuter = true;
                applyConductive(sp, e, now, conductiveTicks);
            }
        }
        if (anyLanded) {
            refreshCombat(sp, now);
        }
        return new ArcSwing(anyTarget, anyOuter, anyLanded);
    }

    private void spawnArcVisual(ServerPlayer sp, ServerLevel sl, Vec3 dir,
                                double range, double coneRadians, boolean mythic) {
        int ticks = Math.max(1, tuneI("arc.decal_ticks", 5));
        arcVisuals.add(new ArcVisual(sp.getUUID(), sl, sp.position(), dir,
                range, coneRadians, mythic, ticks));
    }

    // ------------------------------------------------------------------
    // Chain Tempest + Mythic Afterstorm
    // ------------------------------------------------------------------

    private void applyCastSlow(ServerPlayer sp, double fraction) {
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance == null) {
            return;
        }
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        instance.removeModifier(CAST_SLOW_ID);
        if (clamped > 0.0) {
            instance.addOrUpdateTransientModifier(new AttributeModifier(CAST_SLOW_ID, -clamped,
                    AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL));
        }
    }

    private void clearCastSlow(ServerPlayer sp) {
        if (sp == null) {
            return;
        }
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance != null) {
            instance.removeModifier(CAST_SLOW_ID);
        }
    }

    private static Vec3 horizontalDirection(ServerPlayer sp) {
        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0.0, look.z);
        if (dir.lengthSqr() < 1.0E-4) {
            return new Vec3(0.0, 0.0, 1.0);
        }
        return dir.normalize();
    }

    private void notifyTempestIncoming(ServerPlayer sp, ServerLevel sl, Vec3 dir, boolean mythic) {
        double range = tune("tempest.range", mythic, 10.0);
        double halfWidth = tune("tempest.incoming_half_width", mythic, 2.0);
        AABB box = new AABB(sp.getX() - range, sp.getY() - 3.0, sp.getZ() - range,
                sp.getX() + range, sp.getY() + 4.0, sp.getZ() + range);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e instanceof ServerPlayer && e != sp && e.isAlive()
                        && !ctx.isFriendly(sp, e))) {
            if (!nearAimLine(sp.getX(), sp.getZ(), dir.x, dir.z,
                    e.getX(), e.getZ(), range, halfWidth)) {
                continue;
            }
            if (e instanceof ServerPlayer target) {
                target.sendSystemMessage(Component.literal("Tempest incoming!")
                        .withStyle(ChatFormatting.RED), true);
            }
        }
    }

    private void spawnConvergingSparks(ServerLevel sl, ServerPlayer sp,
                                       int totalTicks, int ticksLeft, boolean mythic) {
        double progress = Math.max(0.0, Math.min(1.0,
                ticksLeft / (double) Math.max(1, totalTicks)));
        double radius = 0.35 + 1.75 * progress;
        int points = 10;
        for (int i = 0; i < points; i++) {
            double angle = (Math.PI * 2.0 * i / points) + (ticksLeft * 0.45);
            double x = sp.getX() + Math.cos(angle) * radius;
            double z = sp.getZ() + Math.sin(angle) * radius;
            double y = sp.getY() + 0.9 + 0.35 * progress;
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK, x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
            if (mythic && i % 2 == 0) {
                sl.sendParticles(ParticleTypes.END_ROD, x, y + 0.1, z, 1, 0.0, 0.0, 0.0, 0.0);
            }
        }
    }

    private void tickCasts(MinecraftServer server, long now) {
        if (casts.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<UUID, TempestCast>> it = casts.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, TempestCast> entry = it.next();
            UUID uuid = entry.getKey();
            TempestCast cast = entry.getValue();
            ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
            ServerLevel sl = sp != null && sp.level() instanceof ServerLevel level ? level : null;
            if (sp == null || sl == null || sp.isDeadOrDying() || sp.isSpectator()
                    || sl != cast.level) {
                if (sp != null) {
                    clearCastSlow(sp);
                }
                it.remove();
                continue;
            }
            if (ctx.heldRelic(sp) != RelicType.STORMCALLER_AXE) {
                clearCastSlow(sp);
                it.remove();
                continue;
            }
            cast.ticksLeft--;
            if (cast.ticksLeft > 0) {
                spawnConvergingSparks(sl, sp, cast.totalTicks, cast.ticksLeft, cast.mythic);
                continue;
            }
            clearCastSlow(sp);
            it.remove();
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
                e -> e != sp && e.isAlive() && !ctx.isFriendly(sp, e))) {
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
        double range = tune("tempest.range", mythic, 10.0);
        double coneRadians = tune("tempest.cone_radians", mythic, 1.6);
        List<LivingEntity> candidates = collectConeTargets(sp, sl, sp.position(),
                cast.dir, range, coneRadians);
        int baseCap = tuneI("charge.max", BASE_CHARGE_CAP);
        int mythicCap = tuneI("charge.mythic_max", MYTHIC_CHARGE_CAP);
        int cap = chargeCap(mythic, baseCap, mythicCap);

        if (candidates.isEmpty()) {
            int preserved = chargesAfterTempestWhiff(
                    Math.min(Math.max(0, getCharges(sp)), cap), mythic,
                    tuneI("tempest.mythic_whiff_retain", 2));
            charges.put(sp.getUUID(), Math.min(cap, preserved));
            // A whiffed Tempest costs nothing but the cast time: refund the
            // ability cooldown in full while keeping the preserved charges.
            ctx.refundAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal(prefix(mythic) + "No target in sightline")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }

        int banked = Math.min(Math.max(0, getCharges(sp)), cap);
        charges.put(sp.getUUID(), 0);
        float primaryDamage = tempestPrimaryDamage(
                tune("tempest.damage_base", mythic, 2.0),
                tune("tempest.damage_per_charge", mythic, 1.4),
                banked);
        int maxTargets = tempestMaxTargets(banked, mythic,
                tuneI("tempest.max_targets", BASE_MAX_TEMPEST_TARGETS),
                tuneI("tempest.mythic_max_targets", MYTHIC_MAX_TEMPEST_TARGETS));
        float chainDamage = tempestChainDamage(primaryDamage,
                tune("tempest.chain_falloff", mythic, 0.60));
        double chainRadius = tune("tempest.chain_radius", mythic, 5.0);
        int conductiveTicks = tuneI("conductive.tempest_duration_ticks", 80);

        Set<UUID> hit = new HashSet<>();
        LivingEntity current = candidates.get(0);
        Vec3 previous = sp.getEyePosition();
        for (int i = 0; i < maxTargets && current != null; i++) {
            hit.add(current.getUUID());
            float dmg = i == 0 ? primaryDamage : chainDamage;
            ctx.dealArmorPiercing(sp, sl, current, dmg, true);
            ctx.recordAbilityHit(sp, current,
                    i == 0 ? AbilityKillKind.ARCANITE_CLEAVE : AbilityKillKind.ARCANITE_BOUNCE);
            applyConductive(sp, current, now, conductiveTicks);
            Vec3 center = current.getBoundingBox().getCenter();
            ctx.beam(sl, previous, center, ParticleTypes.ELECTRIC_SPARK, ParticleTypes.SOUL);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    current.getX(), current.getY() + 1.0, current.getZ(),
                    12, 0.3, 0.4, 0.3, 0.08);
            sl.sendParticles(ParticleTypes.END_ROD,
                    current.getX(), current.getY() + 1.2, current.getZ(),
                    4, 0.2, 0.3, 0.2, 0.02);
            sl.playSound(null, current.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                    SoundSource.PLAYERS, 0.85f, 1.0f + i * 0.08f);
            previous = center;
            current = (i + 1 < maxTargets)
                    ? ctx.nearestEnemyWithLos(sp, sl, previous, chainRadius, hit)
                    : null;
        }
        refreshCombat(sp, now);
        if (mythic) {
            int windowTicks = Math.max(1, tuneI("tempest.afterstorm_window_ticks", 40));
            afterstorm.put(sp.getUUID(),
                    new AfterstormState(afterstormWindowEnd(now, windowTicks), primaryDamage));
        }
        spawnTempestBurst(sl, sp, cast.dir, range, coneRadians, mythic);
        sp.sendSystemMessage(Component.literal(prefix(mythic)
                        + "Chain Tempest — " + hit.size() + " struck!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_AQUA), true);
    }

    private boolean resolveAfterstorm(ServerPlayer sp, ServerLevel sl,
                                      AfterstormState state, long now) {
        Vec3 dir = horizontalDirection(sp);
        double range = tune("tempest.afterstorm_range", 10.0);
        double coneRadians = tune("tempest.cone_radians", 1.6);
        List<LivingEntity> targets = collectConeTargets(sp, sl, sp.position(),
                dir, range, coneRadians);
        if (targets.isEmpty()) {
            sp.sendSystemMessage(Component.literal("[MYTHIC Arcanite Reaper] No target in sightline")
                    .withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        int maxTargets = Math.max(1, tuneI("tempest.afterstorm_max_targets", 3));
        float dmg = afterstormDamage(state.primaryDamage(),
                tune("tempest.afterstorm_damage_multiplier", 0.50));
        int conductiveTicks = tuneI("conductive.tempest_duration_ticks", 80);
        int hitCount = 0;
        for (int i = 0; i < targets.size() && i < maxTargets; i++) {
            LivingEntity target = targets.get(i);
            ctx.dealArmorPiercing(sp, sl, target, dmg, true);
            ctx.recordAbilityHit(sp, target,
                    i == 0 ? AbilityKillKind.ARCANITE_CLEAVE : AbilityKillKind.ARCANITE_BOUNCE);
            applyConductive(sp, target, now, conductiveTicks);
            Vec3 center = target.getBoundingBox().getCenter();
            ctx.beam(sl, sp.getEyePosition(), center,
                    ParticleTypes.END_ROD, ParticleTypes.ELECTRIC_SPARK);
            sl.sendParticles(ParticleTypes.END_ROD,
                    target.getX(), target.getY() + 1.0, target.getZ(),
                    10, 0.3, 0.4, 0.3, 0.04);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    target.getX(), target.getY() + 0.7, target.getZ(),
                    10, 0.35, 0.35, 0.35, 0.05);
            hitCount++;
        }
        refreshCombat(sp, now);
        spawnAfterstormRings(sl, sp);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 1.0f, 1.25f);
        sp.sendSystemMessage(Component.literal("[MYTHIC Arcanite Reaper] Afterstorm — "
                        + hitCount + " struck!").withStyle(ChatFormatting.LIGHT_PURPLE), true);
        return true;
    }

    private void spawnTempestBurst(ServerLevel sl, ServerPlayer sp, Vec3 dir,
                                   double range, double coneRadians, boolean mythic) {
        double baseAngle = Math.atan2(dir.z, dir.x);
        double half = coneRadians * 0.5;
        int rays = 5;
        for (int r = 0; r < rays; r++) {
            double angle = baseAngle - half + (2.0 * half * r / (rays - 1));
            for (double d = 1.5; d <= range; d += 1.5) {
                double x = sp.getX() + Math.cos(angle) * d;
                double z = sp.getZ() + Math.sin(angle) * d;
                sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        x, sp.getY() + 0.3, z, 1, 0.0, 0.0, 0.0, 0.0);
                if (mythic && r % 2 == 0) {
                    sl.sendParticles(ParticleTypes.END_ROD,
                            x, sp.getY() + 0.45, z, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                SoundSource.PLAYERS, 1.0f, 1.0f);
    }

    private void spawnAfterstormRings(ServerLevel sl, ServerPlayer sp) {
        Vec3 dir = horizontalDirection(sp);
        double baseAngle = Math.atan2(dir.z, dir.x);
        for (int ring = 0; ring < 2; ring++) {
            double radius = 1.5 + ring * 1.7;
            int points = 20;
            for (int i = 0; i < points; i++) {
                double angle = baseAngle + (Math.PI * 2.0 * i / points);
                double x = sp.getX() + Math.cos(angle) * radius;
                double z = sp.getZ() + Math.sin(angle) * radius;
                sl.sendParticles(ParticleTypes.END_ROD, x, sp.getY() + 0.25 + ring * 0.12, z,
                        1, 0.0, 0.0, 0.0, 0.0);
                if (i % 2 == 0) {
                    sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                            x, sp.getY() + 0.35 + ring * 0.12, z, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Per-tick upkeep
    // ------------------------------------------------------------------

    private void clearPendingCastSlows(MinecraftServer server) {
        if (pendingSlowClear.isEmpty()) {
            return;
        }
        Iterator<UUID> it = pendingSlowClear.iterator();
        while (it.hasNext()) {
            UUID uuid = it.next();
            ServerPlayer sp = server.getPlayerList().getPlayer(uuid);
            if (sp != null) {
                clearCastSlow(sp);
            }
            it.remove();
        }
    }

    private void tickChargeDecay(MinecraftServer server, long now) {
        if (charges.isEmpty()) {
            return;
        }
        int idleTicks = tuneI("charge.decay_idle_ticks", 160);
        int intervalTicks = tuneI("charge.decay_interval_ticks", 40);
        for (UUID uuid : new ArrayList<>(charges.keySet())) {
            int current = charges.getOrDefault(uuid, 0);
            if (current <= 0) {
                continue;
            }
            long lastCombat = lastCombatTick.getOrDefault(uuid, NO_TICK);
            int next = decayCharges(current, lastCombat, now, idleTicks, intervalTicks);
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

    private void tickConductiveCleanup(long now) {
        if (!conductiveUntil.isEmpty()) {
            Iterator<Map.Entry<UUID, Map<UUID, Long>>> it = conductiveUntil.entrySet().iterator();
            while (it.hasNext()) {
                Map<UUID, Long> map = it.next().getValue();
                map.entrySet().removeIf(e -> !isConductive(e.getValue(), now));
                if (map.isEmpty()) {
                    it.remove();
                }
            }
        }
        if (!conductiveIcd.isEmpty()) {
            int pruneTicks = Math.max(200, tuneI("charge.conductive_icd_ticks", 20) * 10);
            Iterator<Map.Entry<UUID, Map<UUID, Long>>> it = conductiveIcd.entrySet().iterator();
            while (it.hasNext()) {
                Map<UUID, Long> map = it.next().getValue();
                map.entrySet().removeIf(e -> now - e.getValue() > pruneTicks);
                if (map.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    private void tickArcVisuals(MinecraftServer server) {
        if (arcVisuals.isEmpty()) {
            return;
        }
        Iterator<ArcVisual> it = arcVisuals.iterator();
        while (it.hasNext()) {
            ArcVisual visual = it.next();
            ServerPlayer owner = server.getPlayerList().getPlayer(visual.owner);
            if (owner == null || !owner.isAlive() || owner.level() != visual.level) {
                it.remove();
                continue;
            }
            visual.age++;
            if (visual.age > visual.totalTicks) {
                it.remove();
                continue;
            }
            double baseAngle = Math.atan2(visual.dir.z, visual.dir.x);
            double half = visual.coneRadians * 0.5;
            int steps = 24;
            for (int i = 0; i <= steps; i++) {
                double angle = baseAngle - half + (2.0 * half * i / steps);
                double x = visual.origin.x + Math.cos(angle) * visual.range;
                double z = visual.origin.z + Math.sin(angle) * visual.range;
                double y = visual.origin.y + 0.25;
                visual.level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        x, y + 0.25, z, 1, 0.0, 0.0, 0.0, 0.0);
                if (i % 2 == 0) {
                    visual.level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                            x, y, z, 1, 0.0, 0.0, 0.0, 0.0);
                }
                if (visual.mythic && i % 3 == 0) {
                    visual.level.sendParticles(ParticleTypes.END_ROD,
                            x, y + 0.45, z, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }

    private void tickOrbitParticles(MinecraftServer server, long now) {
        if (charges.isEmpty()) {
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
            int cap = chargeCap(mythic,
                    tuneI("charge.max", BASE_CHARGE_CAP),
                    tuneI("charge.mythic_max", MYTHIC_CHARGE_CAP));
            int shown = Math.min(banked, cap);
            if (shown <= 0) {
                continue;
            }
            Vec3 forward = horizontalDirection(sp);
            Vec3 right = new Vec3(-forward.z, 0.0, forward.x);
            Vec3 center = sp.position().add(forward.scale(0.45)).add(0.0, 1.15, 0.0);
            for (int i = 0; i < shown; i++) {
                double phase = now * 0.16 + (Math.PI * 2.0 * i / shown);
                double lateral = Math.cos(phase) * 0.55;
                double depth = Math.sin(phase) * 0.55;
                double vertical = Math.sin(phase * 1.3) * 0.12;
                Vec3 pos = center.add(right.scale(lateral)).add(forward.scale(depth))
                        .add(0.0, vertical, 0.0);
                sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        pos.x, pos.y, pos.z, 1, 0.0, 0.0, 0.0, 0.0);
                if (mythic) {
                    sl.sendParticles(ParticleTypes.END_ROD,
                            pos.x, pos.y + 0.05, pos.z, 1, 0.0, 0.0, 0.0, 0.0);
                }
            }
        }
    }
}
