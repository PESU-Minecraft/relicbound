package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicboundSounds;
import com.relicbound.util.RelicPersonality.AbilityKillKind;

import net.minecraft.ChatFormatting;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Blight Scythe: tip-sweetspot Blight stacks, Harvest Execute and the
 * simplified Reaping Boomerang (4t windup -> outbound -> 5t apex -> accelerating
 * return, caught in 1.6b for a clean 30% cooldown refund).
 */
public final class BlightScytheWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View BLIGHT = RelicTuning.w("blight_scythe");
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");

    private static final int PHASE_WINDUP = -1;
    private static final int PHASE_OUTBOUND = 0;
    private static final int PHASE_APEX = 1;
    private static final int PHASE_RETURN = 2;

    private static final int MAX_BLIGHT_STACKS = 3;
    private static final double CATCH_REFUND_FRACTION = 0.25;

    private final RelicWeaponContext ctx;
    private final Map<UUID, Boomerang> boomerangs = new HashMap<>();
    private final Map<UUID, BlightState> blightStacks = new HashMap<>();
    private final Map<UUID, Long> lastExecuteMillis = new HashMap<>();
    /** Per-player victims that already chimed "Reap: READY" while below threshold. */
    private final Map<UUID, Set<UUID>> readyNotified = new HashMap<>();
    /** Reused scan scratch sets (server-thread only). */
    private final Set<UUID> onlineScratch = new HashSet<>();
    private final Set<UUID> validScratch = new HashSet<>();
    /** Weak lifecycle hint for clearing vanilla cooldowns during disconnect cleanup. */
    private MinecraftServer lastServer;

    public BlightScytheWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    /** True while this player's boomerang is winding up, outbound, at apex or returning. */
    public boolean isScytheInFlight(UUID playerId) {
        return playerId != null && boomerangs.containsKey(playerId);
    }

    private record BlightState(int stacks, long expiryMillis) {
    }

    private static final class Boomerang {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        final Vec3 dir;
        Vec3 pos;
        int phase = PHASE_WINDUP; // -1 windup, 0 outbound, 1 apex, 2 return
        int windupTicks;
        int outboundAge;
        int apexTicks;
        int returnAge;
        double returnSpeedMultiplier = 1.0;
        float healedTotal;
        float spin;
        final Set<UUID> hitOut = new HashSet<>();
        final Set<UUID> hitApex = new HashSet<>();
        final Set<UUID> hitBack = new HashSet<>();
        final Set<UUID> healed = new HashSet<>();

        Boomerang(UUID owner, ServerLevel level, Display.ItemDisplay display, Vec3 pos, Vec3 dir) {
            this.owner = owner;
            this.level = level;
            this.display = display;
            this.pos = pos;
            this.dir = dir;
        }
    }

    @Override
    public RelicType type() {
        return RelicType.BLIGHT_SCYTHE;
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        reapingBoomerang(sp, sl, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        // Tip bonus and Harvest Execute fold into the single primary swing.
        return false;
    }

    @Override
    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                            ServerLevel sl, float baseAmount, boolean mythic) {
        if (attacker == null || victim == null || sl == null) return baseAmount;
        if (isScytheInFlight(attacker.getUUID())) return 0.0f;
        if (!swingGateReady(attacker)) return baseAmount;
        boolean tip = isTipSweetspot(attacker.getEyePosition(), victim.getBoundingBox(),
                tipMinDistance());
        return baseAmount + (tip ? (float) tune("tip.bonus_damage", 1.5) : 0.0f);
    }

    @Override
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    ItemStack weapon, boolean mythic, float dealtAmount,
                                    RelicWeaponContext ctx) {
        if (attacker == null || level == null || victim == null) return;
        if (isScytheInFlight(attacker.getUUID())) return;
        if (!swingGateReady(attacker)) return;
        long nowMillis = System.currentTimeMillis();
        boolean tip = isTipSweetspot(attacker.getEyePosition(), victim.getBoundingBox(),
                tipMinDistance());
        if (tip && victim.isAlive()) {
            applyBlightStack(attacker, level, victim, nowMillis, 1);
        }
        if (victim.isAlive()) {
            tryHarvestExecute(attacker, level, victim, nowMillis);
        }
    }

    private static boolean swingGateReady(ServerPlayer attacker) {
        double gate = 0.9;
        try {
            if (GLOBAL.has("melee_attack_strength_gate")) {
                gate = GLOBAL.d("melee_attack_strength_gate");
            }
        } catch (RuntimeException ignored) {
            // Fall back to the shipped gate.
        }
        return attacker.getAttackStrengthScale(0.5f) >= gate;
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killed == null) return;
        blightStacks.remove(killed.getUUID());
        lastExecuteMillis.remove(killed.getUUID());
    }

    @Override
    public boolean shouldCancelMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        return sp != null && isScytheInFlight(sp.getUUID())
                && sp.getMainHandItem().is(RelicboundItems.BLIGHT_SCYTHE);
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (sp != null && isScytheInFlight(sp.getUUID())) return "Scythe: THROWN";
        int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
        return cd > 0 ? "Scythe: " + cd + "s" : "Scythe: ready";
    }

    @Override
    public void tick(MinecraftServer server) {
        if (server == null) return;
        lastServer = server;
        long nowTick = server.getTickCount();
        tickBoomerangs(server, nowTick);
        if (nowTick % 4 == 0) {
            tickPassiveReady(server);
        }
        long now = System.currentTimeMillis();
        blightStacks.entrySet().removeIf(e -> now > e.getValue().expiryMillis());
        lastExecuteMillis.entrySet().removeIf(e -> now - e.getValue() > 60_000L);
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
        Boomerang b = boomerangs.remove(playerId);
        if (b != null) ctx.discardEntity(b.display);
        clearOwnerCooldown(playerId, b != null && b.level != null ? b.level.getServer() : lastServer);
        readyNotified.remove(playerId);
        blightStacks.remove(playerId);
        lastExecuteMillis.remove(playerId);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        if (server != null) lastServer = server;
        for (UUID ownerId : new ArrayList<>(boomerangs.keySet())) {
            clearOwnerCooldown(ownerId, server != null ? server : lastServer);
        }
        for (Boomerang b : boomerangs.values()) {
            ctx.discardEntity(b.display);
        }
        boomerangs.clear();
        blightStacks.clear();
        lastExecuteMillis.clear();
        readyNotified.clear();
    }

    // ------------------------------------------------------------------
    // Tuning helpers (shipped fragment defaults are the fallbacks)
    // ------------------------------------------------------------------

    private static double tune(String key, double fallback) {
        try {
            return BLIGHT.has(key) ? BLIGHT.d(key) : fallback;
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private static double tune(String key, boolean mythic, double fallback) {
        if (mythic) {
            int dot = key.lastIndexOf('.');
            String mythicKey = dot >= 0
                    ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                    : "mythic_" + key;
            if (BLIGHT.has(mythicKey)) return tune(mythicKey, fallback);
        }
        return tune(key, fallback);
    }

    private static int tuneInt(String key, int fallback) {
        return (int) Math.round(tune(key, fallback));
    }

    private static int tuneInt(String key, boolean mythic, int fallback) {
        return (int) Math.round(tune(key, mythic, fallback));
    }

    // ------------------------------------------------------------------
    // Pure math helpers (unit-testable without a running server)
    // ------------------------------------------------------------------

    /** Distance from an attacker's eye to the closest point on a victim AABB. */
    static double eyeToAabbDistance(Vec3 eye, AABB box) {
        if (eye == null || box == null) return Double.MAX_VALUE;
        double cx = Math.max(box.minX, Math.min(box.maxX, eye.x));
        double cy = Math.max(box.minY, Math.min(box.maxY, eye.y));
        double cz = Math.max(box.minZ, Math.min(box.maxZ, eye.z));
        double dx = eye.x - cx;
        double dy = eye.y - cy;
        double dz = eye.z - cz;
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    static boolean isTipSweetspot(Vec3 eye, AABB box, double minDistance) {
        return eyeToAabbDistance(eye, box) >= minDistance;
    }

    static int clampStacks(int stacks) {
        return Math.max(0, Math.min(MAX_BLIGHT_STACKS, stacks));
    }

    static float executeThreshold(int stacks) {
        return executeThreshold(stacks, 0.25, 0.04);
    }

    static float executeThreshold(int stacks, double base, double perStack) {
        return (float) (base + perStack * clampStacks(stacks));
    }

    static double tipMinDistance() {
        // 2.0b outer-reach sweetspot (tolerates older 2.2 config).
        return Math.min(2.0, tune("tip.min_distance", 2.0));
    }

    static int windupTicksFor() {
        return Math.max(1, Math.min(4, tuneInt("windup.ticks", 4)));
    }

    static int apexTicksFor() {
        return Math.max(1, Math.min(5, tuneInt("apex.ticks", 5)));
    }

    /** Hard flight time ceiling + 10t safety margin for the vanilla swing lock. */
    static int maxFlightLockTicks(int windupTicks, int outboundTicks, int apexTicks,
                                  int returnMaxTicks) {
        return Math.max(1, windupTicks + outboundTicks + apexTicks + returnMaxTicks + 10);
    }

    static int maxFlightLockTicksFor() {
        return maxFlightLockTicks(
                windupTicksFor(),
                Math.max(1, tuneInt("outbound.ticks", 9)),
                apexTicksFor(),
                Math.max(1, tuneInt("returning.max_ticks", 14)));
    }

    private void clearScytheCooldown(ServerPlayer sp) {
        if (sp == null) return;
        sp.getCooldowns().removeCooldown(sp.getCooldowns()
                .getCooldownGroup(new ItemStack(RelicboundItems.BLIGHT_SCYTHE)));
    }

    private void clearOwnerCooldown(UUID ownerId, MinecraftServer server) {
        if (ownerId == null) return;
        MinecraftServer lookup = server != null ? server : lastServer;
        if (lookup == null) return;
        ServerPlayer online = lookup.getPlayerList().getPlayer(ownerId);
        if (online != null) clearScytheCooldown(online);
    }

    private static double defaultExecuteDamage(int stacks) {
        return switch (clampStacks(stacks)) {
            case 0 -> 2.5;
            case 1 -> 3.5;
            case 2 -> 4.5;
            default -> 5.5;
        };
    }

    static float executeDamageForStacks(int stacks) {
        int clamped = clampStacks(stacks);
        return (float) tune("execute.damage_" + clamped, defaultExecuteDamage(clamped));
    }

    static float executeDamageForStacks(int stacks, boolean boss, double bossCap) {
        return capExecuteDamage(executeDamageForStacks(stacks), boss, (float) bossCap);
    }

    static float capExecuteDamage(float raw, boolean boss, float bossCap) {
        return boss ? Math.min(raw, bossCap) : raw;
    }

    static boolean executeReady(long nowMillis, Long lastExecuteMillis, long icdMillis) {
        return lastExecuteMillis == null || nowMillis - lastExecuteMillis >= icdMillis;
    }

    static float returnHealAmount(boolean firstHit, float healedTotal,
                                  double first, double perExtra, double cap) {
        if (healedTotal >= cap) return 0.0f;
        float base = (float) (firstHit ? first : perExtra);
        return Math.max(0.0f, Math.min(base, (float) cap - healedTotal));
    }

    /** Accelerating return speed: 1.4 b/t at tick 1 ramping to 2.2 b/t at max ticks. */
    static double returnSpeedForTick(int tick, double minSpeed, double maxSpeed, int maxTicks) {
        if (maxTicks <= 1) return maxSpeed;
        double t = (tick - 1) / (double) (maxTicks - 1);
        t = Math.max(0.0, Math.min(1.0, t));
        return minSpeed + (maxSpeed - minSpeed) * t;
    }

    /** Simplified catch reward: a crisp flat 25% cooldown refund. */
    static double catchRefundFraction() {
        return tune("catch.refund_fraction", CATCH_REFUND_FRACTION);
    }

    /** Closest distance from a point to a line segment (swept catch grace). */
    static double distancePointToSegment(Vec3 point, Vec3 a, Vec3 b) {
        if (point == null || a == null || b == null) return Double.MAX_VALUE;
        Vec3 ab = b.subtract(a);
        double lenSq = ab.lengthSqr();
        if (lenSq < 1.0E-9) return point.distanceTo(a);
        double t = Math.max(0.0, Math.min(1.0, point.subtract(a).dot(ab) / lenSq));
        return point.distanceTo(a.add(ab.scale(t)));
    }

    static AABB segmentBox(Vec3 from, Vec3 to, double horizontal, double down, double up) {
        return new AABB(
                Math.min(from.x, to.x) - horizontal,
                Math.min(from.y, to.y) - down,
                Math.min(from.z, to.z) - horizontal,
                Math.max(from.x, to.x) + horizontal,
                Math.max(from.y, to.y) + up,
                Math.max(from.z, to.z) + horizontal);
    }

    // ------------------------------------------------------------------
    // Reaping Boomerang
    // ------------------------------------------------------------------

    private void reapingBoomerang(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        Boomerang existing = boomerangs.get(sp.getUUID());
        if (existing != null) {
            if (existing.level == sl && !existing.display.isRemoved()) {
                if (existing.phase == PHASE_APEX) {
                    earlyRecall(sp, sl, existing);
                }
                // Windup / outbound / return presses do not consume a new cooldown.
                return;
            }
            ctx.discardEntity(existing.display);
            boomerangs.remove(sp.getUUID());
        }

        if (!ctx.tryAbility(sp, RelicType.BLIGHT_SCYTHE.ability2CooldownKey,
                tuneInt("cooldown_seconds", mythic, 10))) return;

        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0, look.z);
        if (dir.lengthSqr() < 1.0E-4) dir = new Vec3(0, 0, 1);
        dir = dir.normalize();
        Vec3 start = launchPos(sp, dir);
        Display.ItemDisplay display = ctx.spawnDisplay(sl, sp.getUUID(),
                new ItemStack(RelicboundItems.BLIGHT_SCYTHE), start,
                (float) tune("display.scale", 1.4),
                scytheRotation(0.0f));
        int teleportDuration = Math.max(0, tuneInt("display.teleport_duration", 1));
        display.setPosRotInterpolationDuration(teleportDuration);
        display.setTransformationInterpolationDuration(teleportDuration);
        Boomerang b = new Boomerang(sp.getUUID(), sl, display, start, dir);
        b.phase = PHASE_WINDUP;
        boomerangs.put(sp.getUUID(), b);
        if (sl.getServer() != null) lastServer = sl.getServer();
        ItemStack heldStack = sp.getMainHandItem();
        if (heldStack != null && heldStack.is(RelicboundItems.BLIGHT_SCYTHE)) {
            sp.getCooldowns().addCooldown(heldStack, maxFlightLockTicksFor());
        }
    }

    private static Vec3 launchPos(ServerPlayer sp, Vec3 dir) {
        return sp.getEyePosition().subtract(0, 0.45, 0).add(dir.scale(1.0));
    }

    private void earlyRecall(ServerPlayer sp, ServerLevel sl, Boomerang b) {
        b.phase = PHASE_RETURN;
        b.returnAge = 0;
        b.returnSpeedMultiplier = tune("returning.early_recall_speed_multiplier", 1.5);
        sl.playSound(null, b.pos.x, b.pos.y, b.pos.z, RelicboundSounds.SCYTHE_BOOMERANG,
                SoundSource.PLAYERS, 0.75f, 1.5f);
        sp.sendSystemMessage(Component.literal("Early Recall!")
                .withStyle(ChatFormatting.DARK_GREEN), true);
    }

    private void tickBoomerangs(MinecraftServer server, long nowTick) {
        Iterator<Map.Entry<UUID, Boomerang>> it = boomerangs.entrySet().iterator();
        while (it.hasNext()) {
            Boomerang b = it.next().getValue();
            if (b.display.isRemoved()) {
                it.remove();
                clearOwnerCooldown(b.owner, b.level != null ? b.level.getServer() : lastServer);
                continue;
            }
            ServerPlayer owner = b.level.getServer() == null ? null
                    : b.level.getServer().getPlayerList().getPlayer(b.owner);
            if (owner == null || owner.isDeadOrDying() || owner.isSpectator()) {
                ctx.discardEntity(b.display);
                it.remove();
                if (owner != null) clearScytheCooldown(owner);
                else clearOwnerCooldown(b.owner, b.level != null ? b.level.getServer() : lastServer);
                continue;
            }
            if (owner.level() != b.level) {
                ctx.discardEntity(b.display);
                it.remove();
                clearScytheCooldown(owner);
                continue;
            }

            long nowMillis = System.currentTimeMillis();
            float spinRate = (float) tune("display.spin_radians_per_tick", 0.7853981633974483);

            if (b.phase == PHASE_WINDUP) {
                b.windupTicks++;
                b.pos = launchPos(owner, b.dir);
                b.spin += spinRate * (1.0f + b.windupTicks * 0.2f);
                telegraphGroundArc(owner, b);
                int windup = windupTicksFor();
                float progress = Math.min(1.0f, b.windupTicks / (float) windup);
                b.level.playSound(null, owner.getX(), owner.getY(), owner.getZ(),
                        RelicboundSounds.SCYTHE_BOOMERANG, SoundSource.PLAYERS,
                        0.35f + 0.25f * progress, 0.65f + 0.8f * progress);
                if (b.windupTicks >= windup) {
                    b.phase = PHASE_OUTBOUND;
                    b.outboundAge = 0;
                    b.pos = launchPos(owner, b.dir);
                    b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                            RelicboundSounds.SCYTHE_BOOMERANG, SoundSource.PLAYERS, 1.0f, 1.0f);
                }
            } else if (b.phase == PHASE_OUTBOUND) {
                b.outboundAge++;
                b.spin += spinRate;
                Vec3 prev = b.pos;
                double remaining = tune("outbound.speed_per_tick", 1.25);
                double substep = Math.max(0.05, tune("outbound.substep", 0.45));
                boolean blocked = false;
                while (remaining > 1.0E-6) {
                    double step = Math.min(substep, remaining);
                    if (step <= 1.0E-6) break;
                    Vec3 next = b.pos.add(b.dir.scale(step));
                    if (!ctx.isPassable(b.level, next)) {
                        blocked = true;
                        break;
                    }
                    b.pos = next;
                    remaining -= step;
                }
                sliceOutbound(owner, b, prev, b.pos);
                if (blocked || b.outboundAge >= Math.max(1, tuneInt("outbound.ticks", 9))) {
                    b.phase = PHASE_APEX;
                    b.apexTicks = 0;
                }
            } else if (b.phase == PHASE_APEX) {
                b.apexTicks++;
                b.spin += spinRate * 1.35f;
                int apexTicks = apexTicksFor();
                double radius = tune("apex.radius", 2.2);
                spawnExpandingRing(b, radius, apexTicks);
                b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                        SoundEvents.NOTE_BLOCK_BASEDRUM.value(), SoundSource.PLAYERS,
                        0.55f, 0.5f + 0.04f * b.apexTicks);
                sliceApex(owner, b, nowMillis);
                if (b.apexTicks >= apexTicks) {
                    b.phase = PHASE_RETURN;
                    b.returnAge = 0;
                }
            } else if (b.phase == PHASE_RETURN) {
                b.returnAge++;
                b.spin += spinRate * 1.5f;
                Vec3 target = owner.getEyePosition().subtract(0, 0.55, 0);
                Vec3 to = target.subtract(b.pos);
                double dist = to.length();
                int maxTicks = Math.max(1, tuneInt("returning.max_ticks", 14));
                double speed = returnSpeedForTick(b.returnAge,
                        tune("returning.min_speed", 1.4),
                        tune("returning.max_speed", 2.2),
                        maxTicks) * b.returnSpeedMultiplier;
                Vec3 prev = b.pos;
                if (dist > 1.0E-6) {
                    double step = Math.min(speed, dist);
                    b.pos = b.pos.add(to.normalize().scale(step));
                }

                // Throttled blade-localised whoosh every 3 return ticks.
                boolean whooshTick = b.returnAge % 3 == 0;
                if (whooshTick) {
                    float progress = Math.min(1.0f, b.returnAge / (float) maxTicks);
                    b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                            RelicboundSounds.SCYTHE_BOOMERANG, SoundSource.PLAYERS,
                            0.55f + 0.45f * progress, 1.65f - 0.55f * progress);
                }

                sliceReturn(owner, b, prev, b.pos, nowMillis);

                double catchRadius = tune("catch.radius", 1.6);
                Vec3 playerCenter = owner.getEyePosition().subtract(0, 0.4, 0);
                // Swept-segment catch grace prevents fast return tunnelling.
                double catchDist = distancePointToSegment(playerCenter, prev, b.pos);
                if (catchDist <= catchRadius) {
                    tryCatch(owner, b, b.level);
                    ctx.discardEntity(b.display);
                    it.remove();
                    continue;
                }

                if (b.returnAge >= maxTicks) {
                    despawnLost(owner, b);
                    ctx.discardEntity(b.display);
                    it.remove();
                    continue;
                }
                if (!whooshTick) {
                    // Skip duplicate trail emission on non-whoosh return ticks.
                    Quaternionf rot = scytheRotation(b.spin);
                    ctx.setDisplay(b.display, b.pos, rot, (float) tune("display.scale", 1.4));
                    continue;
                }
            }

            Quaternionf rot = scytheRotation(b.spin);
            ctx.setDisplay(b.display, b.pos, rot, (float) tune("display.scale", 1.4));
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, b.pos.x, b.pos.y, b.pos.z,
                    2, 0.18, 0.18, 0.18, 0.01);
        }
    }

    private void telegraphGroundArc(ServerPlayer sp, Boomerang b) {
        double radius = tune("windup.warning_radius", 2.0);
        Vec3 base = sp.position().add(0, 0.12, 0);
        Vec3 perp = new Vec3(-b.dir.z, 0, b.dir.x);
        for (int i = -3; i <= 3; i++) {
            double angle = i * 0.28;
            Vec3 point = base.add(b.dir.scale(Math.cos(angle) * radius))
                    .add(perp.scale(Math.sin(angle) * radius));
            b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, point.x, point.y, point.z,
                    1, 0.0, 0.0, 0.0, 0.0);
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, point.x, point.y, point.z,
                    1, 0.02, 0.02, 0.02, 0.0);
        }
    }

    private void spawnExpandingRing(Boomerang b, double radius, int apexTicks) {
        double ringRadius = radius * Math.min(1.0, b.apexTicks / (double) apexTicks);
        int points = Math.max(6, tuneInt("apex.ring_particles", 12));
        for (int i = 0; i < points; i++) {
            double angle = (Math.PI * 2.0 * i) / points;
            double x = b.pos.x + Math.cos(angle) * ringRadius;
            double z = b.pos.z + Math.sin(angle) * ringRadius;
            b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, x, b.pos.y, z,
                    1, 0.0, 0.0, 0.0, 0.0);
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, x, b.pos.y, z,
                    1, 0.02, 0.02, 0.02, 0.0);
        }
    }

    private static Quaternionf scytheRotation(float spin) {
        return new Quaternionf().rotateY(spin).rotateX((float) Math.PI / 2.0f);
    }

    private void sliceOutbound(ServerPlayer sp, Boomerang b, Vec3 from, Vec3 to) {
        AABB box = segmentBox(from, to,
                tune("outbound.hitbox_horizontal", 1.7),
                tune("outbound.hitbox_down", 1.5),
                tune("outbound.hitbox_up", 1.7));
        for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != sp && e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitOut.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitOut.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("outbound.damage", 2.5), true);
            if (landed) {
                b.level.sendParticles(ParticleTypes.ITEM_SLIME, e.getX(), e.getY() + 0.9, e.getZ(),
                        8, 0.3, 0.45, 0.3, 0.03);
                b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                        1, 0.0, 0.0, 0.0, 0.0);
                b.level.playSound(null, e.blockPosition(), RelicboundSounds.SCYTHE_BOOMERANG,
                        SoundSource.PLAYERS, 0.45f, 1.3f);
            }
        }
    }

    private void sliceApex(ServerPlayer sp, Boomerang b, long nowMillis) {
        double radius = tune("apex.radius", 2.2);
        AABB box = new AABB(b.pos.x - radius, b.pos.y - radius, b.pos.z - radius,
                b.pos.x + radius, b.pos.y + radius, b.pos.z + radius);
        for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != sp && e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitApex.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitApex.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("apex.damage", 1.0), true);
            if (landed) {
                b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                        1, 0.0, 0.0, 0.0, 0.0);
                b.level.sendParticles(ParticleTypes.ITEM_SLIME, e.getX(), e.getY() + 0.9, e.getZ(),
                        10, 0.3, 0.45, 0.3, 0.03);
            }
        }
    }

    private void sliceReturn(ServerPlayer sp, Boomerang b, Vec3 from, Vec3 to, long nowMillis) {
        AABB box = segmentBox(from, to,
                tune("returning.hitbox_horizontal", 1.7),
                tune("returning.hitbox_down", 1.5),
                tune("returning.hitbox_up", 1.7));
        for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != sp && e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitBack.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitBack.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("returning.damage", 3.5), true);
            if (!landed) continue;
            harvestHeal(sp, b, e.getUUID());
            if (e.isAlive()) {
                applyBlightStack(sp, b.level, e, nowMillis, 1);
                e.addEffect(new MobEffectInstance(MobEffects.WITHER,
                        Math.max(1, tuneInt("returning.wither_ticks", 100)), 0, false, false, true));
                Vec3 pull = sp.position().subtract(e.position());
                pull = new Vec3(pull.x, 0, pull.z);
                if (pull.lengthSqr() > 1.0E-4) {
                    pull = pull.normalize().scale(tune("returning.pull_horizontal", 0.35));
                    if (e instanceof ServerPlayer victimPlayer) {
                        ctx.grantGrimExemption(victimPlayer, 1200L);
                    }
                    e.setDeltaMovement(pull.x, tune("returning.pull_lift", 0.10), pull.z);
                    e.hurtMarked = true;
                }
                tryHarvestExecute(sp, b.level, e, nowMillis);
            }
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, e.getX(), e.getY() + 0.9, e.getZ(),
                    10, 0.3, 0.45, 0.3, 0.03);
            b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                    1, 0.0, 0.0, 0.0, 0.0);
            b.level.playSound(null, e.blockPosition(), RelicboundSounds.SCYTHE_BOOMERANG,
                    SoundSource.PLAYERS, 0.45f, 1.25f);
        }
    }

    private void tryCatch(ServerPlayer sp, Boomerang b, ServerLevel sl) {
        clearScytheCooldown(sp);
        double refund = catchRefundFraction();
        ctx.refundAbility(sp, RelicType.BLIGHT_SCYTHE.ability2CooldownKey, refund);
        sl.playSound(null, sp.getX(), sp.getY(), sp.getZ(),
                SoundEvents.ANVIL_PLACE, SoundSource.PLAYERS, 0.65f, 1.5f);
        sl.sendParticles(ParticleTypes.ITEM_SLIME, b.pos.x, b.pos.y, b.pos.z,
                8, 0.2, 0.2, 0.2, 0.02);
        String pct = Math.round(refund * 100.0) + "%";
        sp.sendSystemMessage(Component.literal("Catch! -" + pct)
                .withStyle(ChatFormatting.DARK_GREEN), true);
    }

    private void despawnLost(ServerPlayer owner, Boomerang b) {
        clearScytheCooldown(owner);
        b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                SoundEvents.GENERIC_SMALL_FALL, SoundSource.PLAYERS, 0.9f, 0.55f);
        owner.sendSystemMessage(Component.literal("Scythe lost!")
                .withStyle(ChatFormatting.GRAY), true);
    }

    // ------------------------------------------------------------------
    // Blight stacks & Harvest Execute
    // ------------------------------------------------------------------

    private void applyBlightStack(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                  long nowMillis, int amount) {
        if (victim == null || !victim.isAlive() || amount <= 0) return;
        int current = currentBlightStacks(victim, nowMillis);
        int max = Math.max(1, tuneInt("blight.max_stacks", MAX_BLIGHT_STACKS));
        int next = Math.min(max, current + amount);
        long duration = Math.max(1L, Math.round(tune("blight.duration_millis", 6000.0)));
        blightStacks.put(victim.getUUID(), new BlightState(next, nowMillis + duration));
        sl.sendParticles(ParticleTypes.ITEM_SLIME, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                3 + next * 2, 0.25, 0.4, 0.25, 0.02);
        sl.playSound(null, victim.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                SoundSource.PLAYERS, 0.45f, 0.55f + next * 0.05f);
    }

    private int currentBlightStacks(LivingEntity victim, long nowMillis) {
        BlightState state = blightStacks.get(victim.getUUID());
        if (state == null) return 0;
        if (nowMillis > state.expiryMillis()) {
            blightStacks.remove(victim.getUUID());
            return 0;
        }
        return clampStacks(state.stacks());
    }

    private boolean tryHarvestExecute(ServerPlayer sp, ServerLevel sl, LivingEntity victim, long nowMillis) {
        if (victim == null || !victim.isAlive()) return false;
        int stacks = currentBlightStacks(victim, nowMillis);
        float threshold = executeThreshold(stacks,
                tune("execute.base_threshold", 0.25),
                tune("execute.threshold_per_stack", 0.04));
        float maxHealth = victim.getMaxHealth();
        float ratio = maxHealth <= 0 ? 1.0f : victim.getHealth() / maxHealth;
        if (ratio > threshold) return false;
        long icd = Math.max(0L, Math.round(tune("execute.icd_millis", 1500.0)));
        if (!executeReady(nowMillis, lastExecuteMillis.get(victim.getUUID()), icd)) return false;

        float dmg = executeDamage(stacks, ctx.isBoss(victim));
        ctx.recordAbilityHit(sp, victim, AbilityKillKind.BLIGHT_EXECUTE);
        boolean landed = ctx.dealArmorPiercing(sp, sl, victim, dmg, true);
        if (landed) {
            lastExecuteMillis.put(victim.getUUID(), nowMillis);
            blightStacks.remove(victim.getUUID());
            sl.sendParticles(ParticleTypes.ITEM_SLIME, victim.getX(), victim.getY() + 0.9, victim.getZ(),
                    18, 0.35, 0.5, 0.35, 0.04);
            sl.sendParticles(ParticleTypes.HAPPY_VILLAGER, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                    10, 0.3, 0.4, 0.3, 0.02);
            sl.playSound(null, victim.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                    SoundSource.PLAYERS, 0.85f, 1.45f);
            sp.sendSystemMessage(Component.literal("[Blight Scythe] Harvest Execute!")
                    .withStyle(ChatFormatting.DARK_GREEN), true);
        }
        return landed;
    }

    private float executeDamage(int stacks, boolean boss) {
        // 2.5 / 3.5 / 4.5 / 5.5 by Blight stack, capped at 7.0 on bosses.
        return capExecuteDamage(executeDamageForStacks(stacks), boss,
                (float) tune("execute.boss_cap", 7.0));
    }

    /** Return-pass only sustain: 1.5 first hit, 0.75 per extra target, capped at 4.0. */
    private void harvestHeal(ServerPlayer sp, Boomerang b, UUID victimId) {
        if (!b.healed.add(victimId)) return;
        float amount = returnHealAmount(b.healed.size() == 1, b.healedTotal,
                tune("heal.first", 1.5),
                tune("heal.per_extra", 0.75),
                tune("heal.cap", 4.0));
        if (amount > 0.0f) {
            sp.heal(amount);
            b.healedTotal += amount;
        }
    }

    // ------------------------------------------------------------------
    // Passive "Reap: READY" detection while the scythe is held
    // ------------------------------------------------------------------

    private void tickPassiveReady(MinecraftServer server) {
        long nowMillis = System.currentTimeMillis();
        Set<UUID> online = onlineScratch;
        online.clear();
        var players = server.getPlayerList().getPlayers();
        for (ServerPlayer sp : players) {
            if (sp != null) online.add(sp.getUUID());
        }
        readyNotified.keySet().retainAll(online);

        double range = tune("passive.ready_range", 4.5);
        float baseThreshold = (float) tune("execute.base_threshold", 0.25);
        float perStack = (float) tune("execute.threshold_per_stack", 0.04);
        for (ServerPlayer sp : players) {
            if (sp == null || ctx.heldRelic(sp) != RelicType.BLIGHT_SCYTHE) {
                if (sp != null) readyNotified.remove(sp.getUUID());
                continue;
            }
            if (!(sp.level() instanceof ServerLevel sl)) continue;
            Vec3 eye = sp.getEyePosition();
            AABB area = new AABB(sp.getX() - range, sp.getY() - range, sp.getZ() - range,
                    sp.getX() + range, sp.getY() + range, sp.getZ() + range);
            Set<UUID> notified = readyNotified.get(sp.getUUID());
            if (notified == null) {
                notified = new HashSet<>();
                readyNotified.put(sp.getUUID(), notified);
            }
            Set<UUID> valid = validScratch;
            valid.clear();
            for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, area,
                    e -> e.isAlive() && e != sp && !e.isSpectator()
                            && !(e instanceof ServerPlayer tp && tp.isCreative())
                            && !e.isInvisible()
                            && sp.hasLineOfSight(e)
                            && ctx.isAttackableTarget(sp, e))) {
                if (eyeToAabbDistance(eye, e.getBoundingBox()) > range) continue;
                int stacks = currentBlightStacks(e, nowMillis);
                float threshold = executeThreshold(stacks, baseThreshold, perStack);
                float maxHealth = e.getMaxHealth();
                float ratio = maxHealth <= 0 ? 1.0f : e.getHealth() / maxHealth;
                if (ratio > threshold) continue;
                valid.add(e.getUUID());
                if (notified.add(e.getUUID())) {
                    sl.playSound(null, sp.getX(), sp.getY(), sp.getZ(),
                            SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.PLAYERS, 1.0f, 1.35f);
                    sp.sendSystemMessage(Component.literal("Reap: READY")
                            .withStyle(ChatFormatting.DARK_GREEN), true);
                }
            }
            notified.retainAll(valid);
        }
    }
}
