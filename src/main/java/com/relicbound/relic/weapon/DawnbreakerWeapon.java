package com.relicbound.relic.weapon;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicTuning;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Dawnbreaker ("Radiance"): Radiant Brand claymore combos, fixed Solar Smite
 * and the planted, contestable Sunspire Sanctuary.
 *
 * <p>All tuning is read through {@link RelicTuning#w(String)} with fallback
 * defaults matching {@code tools/weapon_tuning_fragments/dawnbreaker.json}.</p>
 */
public final class DawnbreakerWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View DAWN = RelicTuning.w("dawnbreaker");

    static final Identifier SUNSPIRE_DAMAGE_ID =
            Identifier.fromNamespaceAndPath("relicbound", "sunspire_damage");
    static final Identifier SUNSPIRE_ARMOR_ID =
            Identifier.fromNamespaceAndPath("relicbound", "sunspire_armor");
    static final Identifier SUNSPIRE_BEARER_ARMOR_ID =
            Identifier.fromNamespaceAndPath("relicbound", "sunspire_bearer_armor");

    private final RelicWeaponContext ctx;
    private final Map<UUID, Integer> brandCounter = new HashMap<>();
    private final Map<UUID, PendingCast> pendingCasts = new HashMap<>();
    private final Map<UUID, Sanctuary> sanctuaries = new HashMap<>();

    /** Immutable attribute-modifier maps cached per bearer flag (invalidated if tuning reloads). */
    private static volatile CachedAllyModifiers cachedAllyModifiers;

    private record CachedAllyModifiers(double damageBonus, double armorBonus,
                                       double bearerArmorBonus,
                                       Map<Identifier, AttributeModifier> standard,
                                       Map<Identifier, AttributeModifier> bearer) {
    }

    public DawnbreakerWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    private static final class PendingCast {
        final UUID owner;
        final ServerLevel level;
        final Vec3 target;
        final double radius;
        final UUID bearer;
        final long readyTick;
        final Display.ItemDisplay display;

        PendingCast(UUID owner, ServerLevel level, Vec3 target, double radius,
                    UUID bearer, long readyTick, Display.ItemDisplay display) {
            this.owner = owner;
            this.level = level;
            this.target = target;
            this.radius = radius;
            this.bearer = bearer;
            this.readyTick = readyTick;
            this.display = display;
        }
    }

    private static final class Sanctuary {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        final Interaction interaction;
        final Vec3 center;
        final double radius;
        final long plantedTick;
        final long armAt;
        final long expiry;
        final UUID bearer;

        boolean armed;
        int outOfLeashTicks;

        final Set<UUID> insideAllies = new HashSet<>();
        final Set<UUID> insideHostiles = new HashSet<>();
        final Set<UUID> modifiedPlayers = new HashSet<>();
        final Map<UUID, SunburnMeter> sunburn = new HashMap<>();
        final Map<UUID, DesecrateWindow> desecrate = new HashMap<>();
        final List<LivingEntity> cachedHostiles = new ArrayList<>();

        Sanctuary(UUID owner, ServerLevel level, Display.ItemDisplay display,
                  Interaction interaction, Vec3 center, double radius,
                  long plantedTick, long armAt, long expiry, UUID bearer) {
            this.owner = owner;
            this.level = level;
            this.display = display;
            this.interaction = interaction;
            this.center = center;
            this.radius = radius;
            this.plantedTick = plantedTick;
            this.armAt = armAt;
            this.expiry = expiry;
            this.bearer = bearer;
        }
    }

    // ------------------------------------------------------------------
    // Tuning accessors (fragment defaults are the fallbacks)
    // ------------------------------------------------------------------

    private static double d(String key, double fallback) {
        try {
            return DAWN.has(key) ? DAWN.d(key) : fallback;
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static int i(String key, int fallback) {
        return (int) Math.round(d(key, fallback));
    }

    static int brokenOathPenaltySeconds() {
        return i("sunspire.broken_oath_penalty_seconds", 4);
    }

    static double recallRefundFraction() {
        return d("sunspire.recall_refund_fraction", 0.35);
    }

    static int recallSpeedTicks() {
        return i("sunspire.recall_speed_ticks", 60);
    }

    static int desecrateIcdTicks() {
        return 10;
    }

    static int sunspireCooldownSeconds() {
        return Math.max(1, Math.min(18, i("sunspire.cooldown_seconds", 18)));
    }

    static int sunspireWindupTicks() {
        return Math.max(1, Math.min(6, i("sunspire.windup_ticks", 6)));
    }

    // ------------------------------------------------------------------
    // Pure rules helpers (unit-testable without a running server)
    // ------------------------------------------------------------------

    static boolean isBrandFinisher(int comboBeforeHit, int everyHits) {
        return Math.max(0, comboBeforeHit) + 1 >= Math.max(1, everyHits);
    }

    static int brandComboAfterHit(int comboBeforeHit, int everyHits) {
        int threshold = Math.max(1, everyHits);
        if (Math.max(0, comboBeforeHit) + 1 >= threshold) return 0;
        return Math.max(0, comboBeforeHit) + 1;
    }

    record HealCandidate(UUID id, float health, float maxHealth) {
    }

    static boolean isInjured(float health, float maxHealth) {
        return health > 0.0f && health < maxHealth;
    }

    static UUID selectLowestHpAlly(List<HealCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return null;
        HealCandidate best = null;
        for (HealCandidate c : candidates) {
            if (c == null || c.id == null || !isInjured(c.health, c.maxHealth)) continue;
            if (best == null || c.health < best.health) best = c;
        }
        return best == null ? null : best.id;
    }

    static final class DesecrateWindow {
        int hits;
        long firstTick;
        long lastHitTick = Long.MIN_VALUE;

        int record(long nowTick, int windowTicks) {
            return record(nowTick, windowTicks, 0);
        }

        int record(long nowTick, int windowTicks, int icdTicks) {
            if (lastHitTick != Long.MIN_VALUE
                    && nowTick - lastHitTick < Math.max(0, icdTicks)) {
                return hits;
            }
            int window = Math.max(1, windowTicks);
            if (hits == 0 || nowTick - firstTick > window) {
                hits = 1;
                firstTick = nowTick;
            } else {
                hits++;
            }
            lastHitTick = nowTick;
            return hits;
        }

        void reset() {
            hits = 0;
            firstTick = 0;
            lastHitTick = Long.MIN_VALUE;
        }
    }

    static final class SunburnMeter {
        int stacks;
        int progress;

        /** @return true-damage stack to apply this tick, 0 when not a burn tick. */
        int advance(boolean inside, int intervalTicks, int maxStacks) {
            if (!inside) {
                reset();
                return 0;
            }
            int interval = Math.max(1, intervalTicks);
            int cap = Math.max(1, maxStacks);
            progress++;
            if (progress >= interval) {
                progress = 0;
                stacks = Math.min(cap, stacks + 1);
                return stacks;
            }
            return 0;
        }

        void reset() {
            stacks = 0;
            progress = 0;
        }

        int stacks() {
            return stacks;
        }
    }

    static Map<Identifier, AttributeModifier> allyAttributeModifiers(
            boolean bearer, double damageBonus, double armorBonus, double bearerArmorBonus) {
        Map<Identifier, AttributeModifier> mods = new LinkedHashMap<>();
        mods.put(SUNSPIRE_DAMAGE_ID, new AttributeModifier(SUNSPIRE_DAMAGE_ID,
                damageBonus, AttributeModifier.Operation.ADD_VALUE));
        mods.put(SUNSPIRE_ARMOR_ID, new AttributeModifier(SUNSPIRE_ARMOR_ID,
                armorBonus, AttributeModifier.Operation.ADD_VALUE));
        if (bearer) {
            mods.put(SUNSPIRE_BEARER_ARMOR_ID, new AttributeModifier(SUNSPIRE_BEARER_ARMOR_ID,
                    bearerArmorBonus, AttributeModifier.Operation.ADD_VALUE));
        }
        return mods;
    }

    private static double rawTuning(String fullKey, double fallback) {
        try {
            return RelicTuning.d(fullKey);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static Map<Identifier, AttributeModifier> cachedAllyModifierMap(boolean bearer) {
        double damageBonus = rawTuning("dawnbreaker.sunspire.ally_damage_bonus", 2.0);
        double armorBonus = rawTuning("dawnbreaker.sunspire.ally_armor_bonus", 1.0);
        double bearerArmorBonus = rawTuning("dawnbreaker.sunspire.bearer_armor_bonus", 1.0);
        CachedAllyModifiers cached = cachedAllyModifiers;
        if (cached == null
                || Double.compare(cached.damageBonus(), damageBonus) != 0
                || Double.compare(cached.armorBonus(), armorBonus) != 0
                || Double.compare(cached.bearerArmorBonus(), bearerArmorBonus) != 0) {
            synchronized (DawnbreakerWeapon.class) {
                cached = cachedAllyModifiers;
                if (cached == null
                        || Double.compare(cached.damageBonus(), damageBonus) != 0
                        || Double.compare(cached.armorBonus(), armorBonus) != 0
                        || Double.compare(cached.bearerArmorBonus(), bearerArmorBonus) != 0) {
                    cached = new CachedAllyModifiers(damageBonus, armorBonus, bearerArmorBonus,
                            Collections.unmodifiableMap(allyAttributeModifiers(
                                    false, damageBonus, armorBonus, bearerArmorBonus)),
                            Collections.unmodifiableMap(allyAttributeModifiers(
                                    true, damageBonus, armorBonus, bearerArmorBonus)));
                    cachedAllyModifiers = cached;
                }
            }
        }
        return bearer ? cached.bearer() : cached.standard();
    }

    static boolean isOutsideLeash(Vec3 center, Vec3 pos, double leashRadius) {
        if (center == null || pos == null) return false;
        double r = Math.max(0.0, leashRadius);
        return center.distanceToSqr(pos) > r * r;
    }

    static int advanceLeashGrace(int graceTicks, boolean outside) {
        return outside ? Math.max(0, graceTicks) + 1 : 0;
    }

    static boolean leashExpired(int graceTicks, int graceLimitTicks) {
        return graceTicks > Math.max(0, graceLimitTicks);
    }

    static boolean isInsideZone(Vec3 center, double radius, double boxDown, double boxUp, Vec3 pos) {
        if (center == null || pos == null) return false;
        double r = Math.max(0.0, radius);
        double dx = pos.x - center.x;
        double dz = pos.z - center.z;
        if (dx * dx + dz * dz > r * r) return false;
        return pos.y >= center.y - Math.max(0.0, boxDown)
                && pos.y <= center.y + Math.max(0.0, boxUp);
    }

    // ------------------------------------------------------------------
    // Handler lifecycle
    // ------------------------------------------------------------------

    @Override
    public RelicType type() {
        return RelicType.DAWNBREAKER;
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        castSunspire(sp, sl, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        // Single-swing damage is folded into modifyOutgoingMeleeDamage; FX/heal
        // resolve only after the primary hurt packet actually lands.
        return false;
    }

    @Override
    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                            ServerLevel sl, float baseAmount, boolean mythic) {
        if (attacker == null || victim == null || sl == null) return baseAmount;
        if (!swingGateReady(attacker)) return baseAmount;
        boolean solarTarget = ctx.isUndead(victim) || ctx.isBoss(victim);
        int every = Math.max(1, i("brand.every_hits", 3));
        int before = brandCounter.getOrDefault(attacker.getUUID(), 0);
        boolean finisher = isBrandFinisher(before, every);

        float bonus = 0.0f;
        if (solarTarget) {
            bonus += (float) d("smite.bonus_damage", 4.0);
        }
        if (finisher) {
            bonus += (float) Math.max(2.5, d("brand.bonus_damage", 2.5));
        }
        return baseAmount + bonus;
    }

    @Override
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    ItemStack weapon, boolean mythic, float dealtAmount,
                                    RelicWeaponContext ctx) {
        if (attacker == null || level == null || victim == null) return;
        if (!swingGateReady(attacker)) return;
        boolean solarTarget = this.ctx.isUndead(victim) || this.ctx.isBoss(victim);
        int every = Math.max(1, i("brand.every_hits", 3));
        int before = brandCounter.getOrDefault(attacker.getUUID(), 0);
        boolean finisher = isBrandFinisher(before, every);
        brandCounter.put(attacker.getUUID(), brandComboAfterHit(before, every));

        if (solarTarget) {
            applySolarSmiteFx(attacker, level, victim);
        }
        if (finisher) {
            applyRadiantBrandAfterHit(attacker, level, victim);
        }
    }

    private static boolean swingGateReady(ServerPlayer attacker) {
        double gate = 0.9;
        try {
            RelicTuning.View global = RelicTuning.w("global");
            if (global.has("melee_attack_strength_gate")) {
                gate = global.d("melee_attack_strength_gate");
            }
        } catch (RuntimeException ignored) {
            // Fall back to the shipped gate.
        }
        return attacker.getAttackStrengthScale(0.5f) >= gate;
    }

    @Override
    public boolean onInteractEntity(ServerPlayer sp, ServerLevel sl, Entity target, boolean isAttack) {
        if (sp == null || sl == null || target == null || sanctuaries.isEmpty()) return false;
        Sanctuary sz = findZoneByInteraction(target);
        if (sz == null || sz.level != sl) return false;

        if (sz.owner.equals(sp.getUUID())) {
            if (!isAttack) {
                recallSunspire(sp, sz);
                return true;
            }
            return false;
        }
        if (!isHostileToOwner(sp, sz)) return false;

        long now = sl.getGameTime();
        int windowTicks = i("sunspire.desecrate_window_ticks", 60);
        int requiredHits = Math.max(1, i("sunspire.desecrate_hits", 3));
        DesecrateWindow window = sz.desecrate.computeIfAbsent(sp.getUUID(),
                k -> new DesecrateWindow());
        int beforeHits = window.hits;
        int hits = window.record(now, windowTicks, desecrateIcdTicks());
        if (hits == beforeHits) {
            return true;
        }

        BlockPos soundPos = blockPosOf(sz.center);
        float volume = 0.35f + 0.15f * Math.min(hits, requiredHits);
        float pitch = Math.max(0.6f, 1.45f - 0.18f * hits);
        sl.playSound(null, soundPos, SoundEvents.GLASS_BREAK, SoundSource.PLAYERS, volume, pitch);
        sz.level.sendParticles(hits >= 2 ? ParticleTypes.CRIT : ParticleTypes.FLAME,
                sz.center.x, sz.center.y + 1.0, sz.center.z,
                10 + hits * 4, 0.25, 0.4, 0.25, 0.03);

        if (hits >= requiredHits) {
            ServerPlayer owner = playerById(sl, sz.owner);
            if (owner != null) {
                shatterSunspire(sp, owner, sz);
            } else {
                removeZone(sz);
            }
            return true;
        }
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Sunspire cracking ("
                        + hits + "/" + requiredHits + ")")
                .withStyle(ChatFormatting.GOLD), true);
        return true;
    }

    @Override
    public void tick(MinecraftServer server) {
        tickPendingCasts(server);
        tickSanctuaries(server);
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (pendingCasts.containsKey(sp.getUUID())) return "Sunspire: raising";
        Sanctuary sz = sanctuaries.get(sp.getUUID());
        if (sz != null) return sz.armed ? "Sunspire: ACTIVE" : "Sunspire: arming";
        int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.DAWNBREAKER.ability2CooldownKey);
        return cd > 0 ? "Sunspire: " + cd + "s" : "Sunspire: ready";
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
    public void cleanupPlayer(UUID playerId) {
        if (playerId == null) return;
        PendingCast pending = pendingCasts.remove(playerId);
        if (pending != null) ctx.discardEntity(pending.display);
        brandCounter.remove(playerId);
        for (Sanctuary sz : sanctuaries.values()) {
            sz.desecrate.remove(playerId);
        }

        List<Sanctuary> owned = new ArrayList<>();
        for (Sanctuary sz : sanctuaries.values()) {
            if (sz.owner.equals(playerId)) owned.add(sz);
        }
        for (Sanctuary sz : owned) {
            removeZone(sz);
        }

        for (Sanctuary sz : sanctuaries.values()) {
            boolean wasInside = sz.insideAllies.remove(playerId);
            boolean wasModified = sz.modifiedPlayers.remove(playerId);
            sz.sunburn.remove(playerId);
            sz.desecrate.remove(playerId);
            if (wasInside || wasModified) {
                ServerPlayer p = playerById(sz.level, playerId);
                if (p != null) removeSunspireAttributes(p);
            }
        }
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        for (Sanctuary sz : new ArrayList<>(sanctuaries.values())) {
            cleanupZoneResources(sz);
        }
        sanctuaries.clear();
        for (PendingCast pending : pendingCasts.values()) {
            ctx.discardEntity(pending.display);
        }
        pendingCasts.clear();
        brandCounter.clear();
        if (server != null) {
            for (ServerPlayer p : server.getPlayerList().getPlayers()) {
                removeSunspireAttributes(p);
            }
        }
    }

    // ------------------------------------------------------------------
    // Passive: Solar Smite and Radiant Brand
    // ------------------------------------------------------------------

    private void applySolarSmiteFx(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        int fireTicks = i("smite.burn_ticks", 40);
        if (victim.isAlive()) {
            victim.setRemainingFireTicks(Math.max(victim.getRemainingFireTicks(), fireTicks));
        }
        sl.sendParticles(ParticleTypes.END_ROD, victim.getX(), victim.getY() + 1.1, victim.getZ(),
                14, 0.4, 0.5, 0.4, 0.05);
        sl.playSound(null, blockPosOf(victim.position()), SoundEvents.BEACON_POWER_SELECT,
                SoundSource.PLAYERS, 0.75f, 1.45f);
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Solar Smite! (+4 Radiant)")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private void applyRadiantBrandAfterHit(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        sl.sendParticles(ParticleTypes.END_ROD, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                12, 0.3, 0.4, 0.3, 0.03);
        sl.sendParticles(ParticleTypes.FLAME, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                8, 0.25, 0.35, 0.25, 0.02);

        double burstRadius = d("brand.burst_radius", 2.5);
        float burstDamage = (float) d("brand.burst_damage", 2.5);
        Vec3 origin = victim.getBoundingBox().getCenter();
        AABB burstBox = new AABB(
                origin.x - burstRadius, origin.y - burstRadius, origin.z - burstRadius,
                origin.x + burstRadius, origin.y + burstRadius, origin.z + burstRadius);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, burstBox,
                e -> e != victim && e != sp && e.isAlive()
                        && !e.getUUID().equals(sp.getUUID())
                        && ctx.isAttackableTarget(sp, e)
                        && e.getBoundingBox().getCenter().distanceToSqr(origin) <= burstRadius * burstRadius
                        && ctx.hasLineOfSight(sl, victim.getEyePosition(), e.getEyePosition()))) {
            ctx.dealArmorPiercing(sp, sl, e, burstDamage, true);
            sl.sendParticles(ParticleTypes.END_ROD, e.getX(), e.getY() + 1.0, e.getZ(),
                    8, 0.25, 0.3, 0.25, 0.02);
        }
        drawBurstRing(sl, victim.position(), burstRadius);
        healBrandLowestAlly(sp, sl);

        sl.playSound(null, blockPosOf(victim.position()), SoundEvents.BEACON_POWER_SELECT,
                SoundSource.PLAYERS, 0.6f, 1.35f);
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Radiant Brand!")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private void healBrandLowestAlly(ServerPlayer sp, ServerLevel sl) {
        double radius = d("brand.ally_radius", 6.0);
        Vec3 eye = sp.getEyePosition();
        List<HealCandidate> candidates = new ArrayList<>();
        Map<UUID, ServerPlayer> byId = new HashMap<>();
        for (ServerPlayer p : sl.players()) {
            if (p == sp || !p.isAlive() || p.isDeadOrDying() || p.isSpectator()) continue;
            if (!ctx.isFriendly(sp, p)) continue;
            if (p.position().distanceTo(sp.position()) > radius) continue;
            if (!ctx.hasLineOfSight(sl, eye, p.getEyePosition())) continue;
            if (!isInjured(p.getHealth(), p.getMaxHealth())) continue;
            candidates.add(new HealCandidate(p.getUUID(), p.getHealth(), p.getMaxHealth()));
            byId.put(p.getUUID(), p);
        }
        UUID targetId = selectLowestHpAlly(candidates);
        if (targetId != null) {
            ServerPlayer target = byId.get(targetId);
            if (target != null) {
                target.heal((float) d("brand.ally_heal", 4.0));
                target.sendSystemMessage(Component.literal("[Dawnbreaker] Radiant Brand healed you!")
                        .withStyle(ChatFormatting.GOLD), true);
                sl.sendParticles(ParticleTypes.TOTEM_OF_UNDYING,
                        target.getX(), target.getY() + 1.0, target.getZ(),
                        10, 0.3, 0.4, 0.3, 0.05);
                return;
            }
        }
        float spark = (float) d("brand.solo_spark", 1.5);
        if (sp.getHealth() < sp.getMaxHealth()) {
            sp.heal(spark);
            sl.sendParticles(ParticleTypes.END_ROD,
                    sp.getX(), sp.getY() + 1.0, sp.getZ(),
                    6, 0.2, 0.3, 0.2, 0.02);
        }
    }

    // ------------------------------------------------------------------
    // Active R: Sunspire Sanctuary
    // ------------------------------------------------------------------

    private void castSunspire(ServerPlayer sp, ServerLevel sl, boolean ignoredMythic) {
        double radius = d("sunspire.radius", 4.5);
        UUID bearer = null;
        Vec3 target;
        AllyAnchor anchor = sp.isShiftKeyDown() ? findAllyAnchor(sp, sl) : null;
        if (anchor != null) {
            target = anchor.position();
            radius *= d("sunspire.ally_anchor_radius_multiplier", 0.8);
            bearer = anchor.uuid();
        } else {
            target = findGroundTarget(sp, sl, d("sunspire.cast_range", 4.0));
        }
        if (target == null) {
            sp.sendSystemMessage(Component.literal("[Dawnbreaker] No solid ground to plant Sunspire.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        BlockPos groundPos = groundPosOf(target);
        if (!canPlantAt(sp, sl, groundPos)) {
            sp.sendSystemMessage(Component.literal("[Dawnbreaker] Cannot plant Sunspire here.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }

        int cooldown = sunspireCooldownSeconds();
        if (!ctx.tryAbility(sp, RelicType.DAWNBREAKER.ability2CooldownKey, cooldown)) return;

        PendingCast old = pendingCasts.remove(sp.getUUID());
        if (old != null) ctx.discardEntity(old.display);

        long windupTicks = sunspireWindupTicks();
        Display.ItemDisplay cue = ctx.spawnDisplay(sl, sp.getUUID(),
                new ItemStack(RelicboundItems.DAWNBREAKER), raisedCuePos(sp),
                1.0f, plantedRotation());
        pendingCasts.put(sp.getUUID(), new PendingCast(sp.getUUID(), sl, target, radius,
                bearer, sl.getGameTime() + windupTicks, cue));

        sl.playSound(null, sp.blockPosition(), SoundEvents.BEACON_ACTIVATE,
                SoundSource.PLAYERS, 0.55f, 0.65f);
        drawRing(sl, target, radius * d("sunspire.preview_ring_fraction", 0.5), false);
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Sunspire Sanctuary — raising...")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private boolean canPlantAt(ServerPlayer sp, ServerLevel sl, BlockPos groundPos) {
        if (sp == null || sl == null || groundPos == null) return false;
        if (ctx.isPassable(sl, groundPos)) return false;
        if (!ctx.isPassable(sl, groundPos.above())) return false;
        if (!sl.mayInteract(sp, groundPos)) return false;
        if (!OpacPartyCompat.canModifyBlock(sp, sl, groundPos)) return false;
        if (RelicboundMod.DUELS != null
                && !RelicboundMod.DUELS.canModifyBlock(sp, groundPos)) return false;
        if (RelicboundMod.TOURNAMENTS != null
                && !RelicboundMod.TOURNAMENTS.canModifyBlock(sp, groundPos)) return false;
        if (RelicboundMod.EVENTS != null
                && RelicboundMod.EVENTS.isProtectedEventBlock(groundPos)) return false;
        return true;
    }

    private static BlockPos groundPosOf(Vec3 target) {
        return BlockPos.containing(target.x, target.y - 0.5, target.z);
    }

    private record AllyAnchor(UUID uuid, Vec3 position) {
    }

    private AllyAnchor findAllyAnchor(ServerPlayer sp, ServerLevel sl) {
        double range = d("sunspire.ally_anchor_range", 8.0);
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) return null;
        look = look.normalize();
        ServerPlayer best = null;
        double bestScore = Double.MAX_VALUE;
        for (ServerPlayer p : sl.players()) {
            if (p == sp || p.isDeadOrDying() || p.isSpectator()) continue;
            if (!ctx.isFriendly(sp, p)) continue;
            Vec3 center = p.getBoundingBox().getCenter();
            Vec3 to = center.subtract(eye);
            double along = to.dot(look);
            if (along < 0.5 || along > range) continue;
            Vec3 closest = eye.add(look.scale(along));
            double perp = closest.distanceTo(center);
            if (perp > 0.9) continue;
            if (!ctx.hasLineOfSight(sl, eye, center)) continue;
            double score = along + perp * 2.0;
            if (score < bestScore) {
                bestScore = score;
                best = p;
            }
        }
        return best == null ? null : new AllyAnchor(best.getUUID(), best.position());
    }

    private Vec3 findGroundTarget(ServerPlayer sp, ServerLevel sl, double range) {
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) return null;
        look = look.normalize();
        BlockHitResult hit = sl.clip(new ClipContext(eye, eye.add(look.scale(range)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
        if (hit.getType() == HitResult.Type.MISS) return null;

        BlockPos ground;
        if (hit.getDirection() == Direction.UP) {
            ground = hit.getBlockPos();
        } else {
            ground = hit.getBlockPos().relative(hit.getDirection());
            for (int i = 0; i < 4 && ctx.isPassable(sl, ground); i++) {
                ground = ground.below();
            }
            if (ctx.isPassable(sl, ground)) return null;
        }
        if (!ctx.isPassable(sl, ground.above())) return null;
        Vec3 candidate = new Vec3(ground.getX() + 0.5, ground.getY() + 1.0, ground.getZ() + 0.5);
        Vec3 delta = candidate.subtract(sp.position());
        if (Math.sqrt(delta.x * delta.x + delta.z * delta.z) > range) return null;
        return candidate;
    }

    private void tickPendingCasts(MinecraftServer server) {
        if (pendingCasts.isEmpty()) return;
        Iterator<Map.Entry<UUID, PendingCast>> it = pendingCasts.entrySet().iterator();
        List<PendingCast> toPlant = new ArrayList<>();
        while (it.hasNext()) {
            PendingCast pending = it.next().getValue();
            ServerPlayer owner = server.getPlayerList().getPlayer(pending.owner);
            if (owner == null || owner.isDeadOrDying() || owner.isSpectator()
                    || owner.level() != pending.level) {
                ctx.discardEntity(pending.display);
                it.remove();
                continue;
            }
            long now = pending.level.getGameTime();
            if (now >= pending.readyTick) {
                ctx.discardEntity(pending.display);
                it.remove();
                toPlant.add(pending);
                continue;
            }
            ctx.setDisplay(pending.display, raisedCuePos(owner), plantedRotation(), 1.0f);
            if (now % 5 == 0) {
                drawRing(pending.level, pending.target,
                        pending.radius * d("sunspire.preview_ring_fraction", 0.5), false);
            }
        }
        for (PendingCast pending : toPlant) {
            ServerPlayer owner = server.getPlayerList().getPlayer(pending.owner);
            if (owner != null && !owner.isDeadOrDying() && owner.level() == pending.level) {
                plantSunspire(owner, pending);
            }
        }
    }

    private void plantSunspire(ServerPlayer owner, PendingCast pending) {
        ServerLevel sl = pending.level;
        if (pending.target == null
                || !canPlantAt(owner, sl, groundPosOf(pending.target))) {
            owner.sendSystemMessage(Component.literal("[Dawnbreaker] Cannot plant Sunspire there.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        Sanctuary existing = sanctuaries.get(owner.getUUID());
        if (existing != null) removeZone(existing);

        int maxZones = Math.max(1, i("sunspire.max_zones_per_world", 8));
        while (countZonesInLevel(sl) >= maxZones) {
            Sanctuary oldest = null;
            for (Sanctuary sz : sanctuaries.values()) {
                if (sz.level != sl) continue;
                if (oldest == null || sz.plantedTick < oldest.plantedTick) oldest = sz;
            }
            if (oldest == null) break;
            removeZone(oldest);
        }

        Display.ItemDisplay display = ctx.spawnDisplay(sl, owner.getUUID(),
                new ItemStack(RelicboundItems.DAWNBREAKER), pending.target,
                (float) d("sunspire.display_scale", 1.5), plantedRotation());
        Interaction interaction = spawnInteraction(sl, owner.getUUID(), pending.target);

        long now = sl.getGameTime();
        long armAt = now;
        long expiry = now + Math.max(1, i("sunspire.duration_ticks", 160));
        Sanctuary sz = new Sanctuary(owner.getUUID(), sl, display, interaction,
                pending.target, pending.radius, now, armAt, expiry, pending.bearer);
        sz.armed = true;
        sanctuaries.put(owner.getUUID(), sz);
        onZoneArmed(sz, owner);

        drawRing(sl, pending.target, pending.radius, false);
        sl.playSound(null, blockPosOf(pending.target),
                com.relicbound.util.RelicboundSounds.DAWNBREAKER_SANCTUARY,
                SoundSource.PLAYERS, 1.1f, 1.0f);
        owner.sendSystemMessage(Component.literal(pending.bearer != null
                        ? "[Dawnbreaker] Sunspire Sanctuary anchored to ally!"
                        : "[Dawnbreaker] Sunspire Sanctuary planted (8s)!")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private Interaction spawnInteraction(ServerLevel sl, UUID owner, Vec3 pos) {
        CompoundTag tag = new CompoundTag();
        tag.putFloat("width", (float) d("sunspire.interaction_width", 1.2));
        tag.putFloat("height", (float) d("sunspire.interaction_height", 2.0));
        tag.putBoolean("response", true);
        ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING,
                sl.registryAccess(), tag);
        Optional<Entity> created = EntityType.create(EntityTypes.INTERACTION, input,
                sl, EntitySpawnReason.COMMAND);
        if (created.isPresent() && created.get() instanceof Interaction interaction) {
            interaction.setPos(pos.x, pos.y, pos.z);
            interaction.setInvulnerable(true);
            interaction.setSilent(true);
            ctx.registerTrackedEntity(owner, interaction);
            sl.addFreshEntity(interaction);
            return interaction;
        }
        return null;
    }

    private int countZonesInLevel(ServerLevel sl) {
        int count = 0;
        for (Sanctuary sz : sanctuaries.values()) {
            if (sz.level == sl) count++;
        }
        return count;
    }

    private void tickSanctuaries(MinecraftServer server) {
        if (sanctuaries.isEmpty()) return;
        Iterator<Map.Entry<UUID, Sanctuary>> it = sanctuaries.entrySet().iterator();
        while (it.hasNext()) {
            Sanctuary sz = it.next().getValue();
            ServerPlayer owner = server.getPlayerList().getPlayer(sz.owner);
            long now = sz.level.getGameTime();
            if (owner == null || owner.isDeadOrDying() || owner.level() != sz.level
                    || sz.display == null || sz.display.isRemoved()
                    || (sz.interaction != null && sz.interaction.isRemoved())
                    || now > sz.expiry) {
                it.remove();
                cleanupZoneResources(sz);
                continue;
            }

            double leashRadius = d("sunspire.leash_radius", 12.0);
            boolean outside = isOutsideLeash(sz.center, owner.position(), leashRadius);
            sz.outOfLeashTicks = advanceLeashGrace(sz.outOfLeashTicks, outside);
            if (leashExpired(sz.outOfLeashTicks, i("sunspire.leash_grace_ticks", 60))) {
                it.remove();
                cleanupZoneResources(sz);
                owner.sendSystemMessage(Component.literal("[Dawnbreaker] Sunspire dimmed — leash broken.")
                        .withStyle(ChatFormatting.GRAY), true);
                continue;
            }

            if (!sz.armed) {
                sz.armed = true;
                onZoneArmed(sz, owner);
            }
            tickArmedZone(sz, owner, now);
        }
    }

    private void onZoneArmed(Sanctuary sz, ServerPlayer owner) {
        sz.level.playSound(null, blockPosOf(sz.center), SoundEvents.BEACON_POWER_SELECT,
                SoundSource.PLAYERS, 0.8f, 1.3f);
        sz.level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING,
                sz.center.x, sz.center.y + 1.0, sz.center.z,
                24, sz.radius * 0.35, 0.5, sz.radius * 0.35, 0.05);
    }

    private void tickArmedZone(Sanctuary sz, ServerPlayer owner, long now) {
        boolean dimmed = sz.outOfLeashTicks > 0;
        if (now % 5 == 0) {
            drawRing(sz.level, sz.center, sz.radius, dimmed);
            drawBeam(sz.level, sz.center, dimmed);
        }

        double boxDown = d("sunspire.box_down", 3.0);
        double boxUp = d("sunspire.box_up", 2.0);

        Set<UUID> friendlyInside = new HashSet<>();
        int exitSpeedTicks = Math.max(1, i("sunspire.exit_speed_ticks", 60));

        for (ServerPlayer p : sz.level.players()) {
            if (!p.isAlive() || p.isDeadOrDying() || p.isSpectator()) continue;
            boolean friendly = p.getUUID().equals(sz.owner) || ctx.isFriendly(owner, p);
            if (!friendly) continue;
            if (!isInsideZone(sz.center, sz.radius, boxDown, boxUp, p.position())) continue;

            UUID id = p.getUUID();
            friendlyInside.add(id);
            sz.modifiedPlayers.add(id);
            applyAllyAttributes(p, id.equals(sz.bearer));

            if (sz.insideAllies.add(id)) {
                // Entry cleanse.
                p.removeEffect(MobEffects.WITHER);
                p.removeEffect(MobEffects.POISON);
                p.removeEffect(MobEffects.BLINDNESS);
                p.removeEffect(MobEffects.DARKNESS);
                p.clearFire();
                p.setRemainingFireTicks(0);
            }
        }

        for (UUID id : new ArrayList<>(sz.insideAllies)) {
            if (friendlyInside.contains(id)) continue;
            sz.insideAllies.remove(id);
            sz.modifiedPlayers.remove(id);
            ServerPlayer p = playerById(sz.level, id);
            if (p != null) {
                removeSunspireAttributes(p);
                if (p.level() == sz.level && p.isAlive() && !p.isDeadOrDying() && !p.isSpectator()) {
                    p.addEffect(new MobEffectInstance(MobEffects.SPEED, exitSpeedTicks, 0,
                            true, false, true));
                    p.sendSystemMessage(Component.literal("[Dawnbreaker] Carry the Dawn!")
                            .withStyle(ChatFormatting.GOLD), true);
                }
            }
        }

        refreshHostilesInside(sz, owner);
        Set<UUID> hostileIds = new HashSet<>();
        int entrySlowTicks = Math.max(1, i("sunspire.enemy_initial_slow_ticks", 30));
        int entrySlowAmp = Math.max(1, i("sunspire.enemy_initial_slow_amplifier", 1));
        int burnInterval = Math.max(1, i("sunspire.sunburn_interval_ticks", 20));
        int burnMaxStacks = Math.max(1, i("sunspire.sunburn_max_stacks", 3));
        for (LivingEntity e : sz.cachedHostiles) {
            if (!e.isAlive() || e.isRemoved()) continue;
            if (!isInsideZone(sz.center, sz.radius, boxDown, boxUp, e.position())) continue;
            UUID id = e.getUUID();
            hostileIds.add(id);
            if (sz.insideHostiles.add(id)) {
                // 1.5s entry Slowness II + Glowing.
                e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, entrySlowTicks,
                        entrySlowAmp, false, true, true));
                e.addEffect(new MobEffectInstance(MobEffects.GLOWING, entrySlowTicks, 0,
                        false, false, true));
                sz.level.sendParticles(ParticleTypes.FLAME,
                        e.getX(), e.getY() + 0.4, e.getZ(), 10, 0.25, 0.3, 0.25, 0.02);
            }

            SunburnMeter meter = sz.sunburn.computeIfAbsent(id, k -> new SunburnMeter());
            int burnDamage = meter.advance(true, burnInterval, burnMaxStacks);
            if (burnDamage > 0) {
                ctx.recordAbilityHit(owner, e, AbilityKillKind.DAWNBREAKER_SANCTUARY);
                ctx.dealArmorPiercing(owner, sz.level, e, (float) burnDamage, true);
                sz.level.sendParticles(ParticleTypes.FLAME,
                        e.getX(), e.getY() + 0.8, e.getZ(),
                        12, 0.3, 0.45, 0.3, 0.04);
            }
        }
        sz.insideHostiles.retainAll(hostileIds);

        Iterator<Map.Entry<UUID, SunburnMeter>> burnIt = sz.sunburn.entrySet().iterator();
        while (burnIt.hasNext()) {
            Map.Entry<UUID, SunburnMeter> entry = burnIt.next();
            if (!hostileIds.contains(entry.getKey())) {
                entry.getValue().reset();
                burnIt.remove();
            }
        }
    }

    private void refreshHostilesInside(Sanctuary sz, ServerPlayer owner) {
        double boxDown = d("sunspire.box_down", 3.0);
        double boxUp = d("sunspire.box_up", 2.0);
        Vec3 sanctuaryCenter = sz.center.add(0.0, 1.0, 0.0);
        AABB box = zoneBox(sz.center, sz.radius, boxDown, boxUp);
        List<LivingEntity> out = sz.cachedHostiles;
        out.clear();
        for (LivingEntity e : sz.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != owner && e.isAlive()
                        && ctx.isAttackableTarget(owner, e)
                        && isInsideZone(sz.center, sz.radius, boxDown, boxUp, e.position())
                        && ctx.hasLineOfSight(sz.level, sanctuaryCenter, e.getEyePosition()))) {
            out.add(e);
        }
    }

    private boolean isEntityInsideDawnbreakerSanctuary(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        if (sp == null || sl == null || victim == null || sanctuaries.isEmpty()) return false;
        long now = sl.getGameTime();
        double boxDown = d("sunspire.box_down", 3.0);
        double boxUp = d("sunspire.box_up", 2.0);
        for (Sanctuary sz : sanctuaries.values()) {
            if (sz.level != sl || now < sz.armAt || now > sz.expiry) continue;
            boolean ownOrFriendly = sz.owner.equals(sp.getUUID());
            if (!ownOrFriendly) {
                ServerPlayer owner = playerById(sl, sz.owner);
                ownOrFriendly = owner != null && ctx.isFriendly(owner, sp);
            }
            if (!ownOrFriendly) continue;
            if (isInsideZone(sz.center, sz.radius, boxDown, boxUp, victim.position())) return true;
        }
        return false;
    }

    /**
     * True when {@code pos} sits inside any armed non-friendly Sunspire. Used
     * by Phantom Blade to refuse Blink into an enemy sanctuary.
     */
    public boolean isInsideHostileSanctuary(ServerPlayer sp, ServerLevel sl, Vec3 pos) {
        if (sp == null || sl == null || pos == null || sanctuaries.isEmpty()) return false;
        long now = sl.getGameTime();
        double boxDown = d("sunspire.box_down", 3.0);
        double boxUp = d("sunspire.box_up", 2.0);
        for (Sanctuary sz : sanctuaries.values()) {
            if (sz.level != sl || now < sz.armAt || now > sz.expiry) continue;
            if (sz.owner.equals(sp.getUUID())) continue;
            if (!isInsideZone(sz.center, sz.radius, boxDown, boxUp, pos)) continue;
            ServerPlayer owner = playerById(sl, sz.owner);
            if (owner == null) {
                if (!OpacPartyCompat.areSameOrAllyParty(sl.getServer(), sp.getUUID(), sz.owner)) {
                    return true;
                }
                continue;
            }
            if (!ctx.isFriendly(owner, sp)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Zone interaction: desecrate / shatter / recall
    // ------------------------------------------------------------------

    private Sanctuary findZoneByInteraction(Entity target) {
        for (Sanctuary sz : sanctuaries.values()) {
            if (sz.interaction != null && sz.interaction.getUUID().equals(target.getUUID())) {
                return sz;
            }
        }
        return null;
    }

    private boolean isHostileToOwner(ServerPlayer actor, Sanctuary sz) {
        if (actor.getUUID().equals(sz.owner)) return false;
        ServerPlayer owner = playerById(sz.level, sz.owner);
        if (owner != null) return !ctx.isFriendly(owner, actor);
        return !OpacPartyCompat.areSameOrAllyParty(sz.level.getServer(),
                sz.owner, actor.getUUID());
    }

    private void shatterSunspire(ServerPlayer breaker, ServerPlayer owner, Sanctuary sz) {
        removeZone(sz);
        ctx.addCooldownPenalty(owner, RelicType.DAWNBREAKER.ability2CooldownKey,
                brokenOathPenaltySeconds());
        sz.level.playSound(null, blockPosOf(sz.center), SoundEvents.GLASS_BREAK,
                SoundSource.PLAYERS, 1.15f, 0.75f);
        sz.level.sendParticles(ParticleTypes.CRIT,
                sz.center.x, sz.center.y + 1.0, sz.center.z, 28, 0.45, 0.75, 0.45, 0.08);
        sz.level.sendParticles(ParticleTypes.SMOKE,
                sz.center.x, sz.center.y + 0.8, sz.center.z, 16, 0.4, 0.6, 0.4, 0.03);
        owner.sendSystemMessage(Component.literal(
                        "[Dawnbreaker] Sunspire shattered — Broken Oath (+"
                                + brokenOathPenaltySeconds() + "s cooldown)!")
                .withStyle(ChatFormatting.RED), true);
        breaker.sendSystemMessage(Component.literal("[Dawnbreaker] Enemy Sunspire shattered!")
                .withStyle(ChatFormatting.GOLD), true);
    }

    private void recallSunspire(ServerPlayer owner, Sanctuary sz) {
        double boxDown = d("sunspire.box_down", 3.0);
        double boxUp = d("sunspire.box_up", 2.0);
        List<ServerPlayer> nearby = new ArrayList<>();
        for (ServerPlayer p : sz.level.players()) {
            if (!p.isAlive() || p.isDeadOrDying() || p.isSpectator()) continue;
            boolean friendly = p.getUUID().equals(sz.owner) || ctx.isFriendly(owner, p);
            if (!friendly) continue;
            if (!isInsideZone(sz.center, sz.radius, boxDown, boxUp, p.position())) continue;
            nearby.add(p);
        }
        if (!nearby.contains(owner)) nearby.add(owner);
        removeZone(sz);
        ctx.refundAbility(owner, RelicType.DAWNBREAKER.ability2CooldownKey, recallRefundFraction());
        int speedTicks = recallSpeedTicks();
        for (ServerPlayer p : nearby) {
            p.addEffect(new MobEffectInstance(MobEffects.SPEED, speedTicks, 0,
                    true, false, true));
        }
        sz.level.playSound(null, blockPosOf(sz.center), SoundEvents.BEACON_DEACTIVATE,
                SoundSource.PLAYERS, 0.9f, 1.2f);
        owner.sendSystemMessage(Component.literal("[Dawnbreaker] Sunspire Recalled!")
                .withStyle(ChatFormatting.GOLD), true);
        for (ServerPlayer p : nearby) {
            if (p != owner) {
                p.sendSystemMessage(Component.literal("[Dawnbreaker] Sunspire Recalled!")
                        .withStyle(ChatFormatting.GOLD), true);
            }
        }
    }

    // ------------------------------------------------------------------
    // Resource lifecycle
    // ------------------------------------------------------------------

    private void removeZone(Sanctuary sz) {
        if (sz == null) return;
        if (sanctuaries.remove(sz.owner, sz)) {
            cleanupZoneResources(sz);
        }
    }

    private void cleanupZoneResources(Sanctuary sz) {
        Set<UUID> affected = new HashSet<>(sz.modifiedPlayers);
        affected.addAll(sz.insideAllies);
        for (UUID id : affected) {
            ServerPlayer p = playerById(sz.level, id);
            if (p != null) removeSunspireAttributes(p);
        }
        sz.modifiedPlayers.clear();
        sz.insideAllies.clear();
        sz.insideHostiles.clear();
        sz.sunburn.clear();
        sz.desecrate.clear();
        sz.cachedHostiles.clear();
        ctx.discardEntity(sz.display);
        ctx.discardEntity(sz.interaction);
    }

    private void applyAllyAttributes(ServerPlayer p, boolean bearer) {
        Map<Identifier, AttributeModifier> mods = cachedAllyModifierMap(bearer);
        AttributeInstance attack = p.getAttribute(Attributes.ATTACK_DAMAGE);
        if (attack != null) {
            applyAllyModifierIfChanged(attack, mods.get(SUNSPIRE_DAMAGE_ID));
        }
        AttributeInstance armor = p.getAttribute(Attributes.ARMOR);
        if (armor != null) {
            applyAllyModifierIfChanged(armor, mods.get(SUNSPIRE_ARMOR_ID));
            applyAllyModifierIfChanged(armor, mods.get(SUNSPIRE_BEARER_ARMOR_ID));
        }
    }

    private static void applyAllyModifierIfChanged(AttributeInstance instance,
                                                    AttributeModifier modifier) {
        if (instance == null || modifier == null) return;
        AttributeModifier existing = instance.getModifier(modifier.id());
        if (existing == null
                || Double.compare(existing.amount(), modifier.amount()) != 0
                || existing.operation() != modifier.operation()) {
            instance.addOrUpdateTransientModifier(modifier);
        }
    }

    private void removeSunspireAttributes(ServerPlayer p) {
        if (p == null) return;
        AttributeInstance attack = p.getAttribute(Attributes.ATTACK_DAMAGE);
        if (attack != null) attack.removeModifier(SUNSPIRE_DAMAGE_ID);
        AttributeInstance armor = p.getAttribute(Attributes.ARMOR);
        if (armor != null) {
            armor.removeModifier(SUNSPIRE_ARMOR_ID);
            armor.removeModifier(SUNSPIRE_BEARER_ARMOR_ID);
        }
    }

    // ------------------------------------------------------------------
    // Visual / shared helpers
    // ------------------------------------------------------------------

    private static ServerPlayer playerById(ServerLevel sl, UUID id) {
        if (sl == null || id == null) return null;
        MinecraftServer server = sl.getServer();
        return server == null ? null : server.getPlayerList().getPlayer(id);
    }

    private static BlockPos blockPosOf(Vec3 pos) {
        return BlockPos.containing(pos.x, pos.y, pos.z);
    }

    private static Quaternionf plantedRotation() {
        return new Quaternionf().rotateX((float) Math.PI);
    }

    private static Vec3 raisedCuePos(ServerPlayer owner) {
        return owner.position().add(0.0, 2.25, 0.0);
    }

    private static AABB zoneBox(Vec3 center, double radius, double boxDown, double boxUp) {
        return new AABB(
                center.x - radius, center.y - boxDown, center.z - radius,
                center.x + radius, center.y + boxUp, center.z + radius);
    }

    private void drawRing(ServerLevel sl, Vec3 center, double radius, boolean dimmed) {
        if (radius <= 0.0) return;
        int points = 24;
        for (int i = 0; i < points; i++) {
            double angle = (Math.PI * 2.0 * i) / points;
            double x = center.x + Math.cos(angle) * radius;
            double z = center.z + Math.sin(angle) * radius;
            if (dimmed) {
                sl.sendParticles(ParticleTypes.SMOKE, x, center.y + 0.2, z,
                        1, 0.01, 0.02, 0.01, 0.0);
            } else {
                sl.sendParticles(ParticleTypes.END_ROD, x, center.y + 0.2, z,
                        1, 0.01, 0.02, 0.01, 0.0);
                if (i % 3 == 0) {
                    sl.sendParticles(ParticleTypes.FLAME, x, center.y + 0.18, z,
                            1, 0.02, 0.01, 0.02, 0.0);
                }
            }
        }
    }

    private void drawBeam(ServerLevel sl, Vec3 center, boolean dimmed) {
        for (double y = 0.0; y <= 8.0; y += 0.75) {
            sl.sendParticles(dimmed ? ParticleTypes.SMOKE : ParticleTypes.END_ROD,
                    center.x, center.y + y, center.z,
                    1, 0.03, 0.02, 0.03, 0.0);
        }
    }

    private void drawBurstRing(ServerLevel sl, Vec3 center, double radius) {
        int points = 16;
        for (int i = 0; i < points; i++) {
            double angle = (Math.PI * 2.0 * i) / points;
            sl.sendParticles(ParticleTypes.END_ROD,
                    center.x + Math.cos(angle) * radius,
                    center.y + 0.6,
                    center.z + Math.sin(angle) * radius,
                    1, 0.02, 0.05, 0.02, 0.01);
        }
    }
}
