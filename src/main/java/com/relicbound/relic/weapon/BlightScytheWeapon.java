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
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Blight Scythe ("Crescent Rose"): tip-sweetspot Blight stacks, Harvest Execute
 * and the Reaping Boomerang (windup -> outbound -> expanding apex -> accelerating
 * return with advancing catch recovery).
 */
public final class BlightScytheWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View BLIGHT = RelicTuning.w("blight_scythe");

    private static final int PHASE_WINDUP = -1;
    private static final int PHASE_OUTBOUND = 0;
    private static final int PHASE_APEX = 1;
    private static final int PHASE_RETURN = 2;

    private static final int MAX_BLIGHT_STACKS = 3;
    private static final float[] EXECUTE_DAMAGE_CURVE = {2.0f, 4.0f, 5.5f, 7.0f};

    private final RelicWeaponContext ctx;
    private final Map<UUID, Boomerang> boomerangs = new HashMap<>();
    private final Map<UUID, BlightState> blightStacks = new HashMap<>();
    private final Map<UUID, Long> lastExecuteMillis = new HashMap<>();
    private final Map<UUID, PendingCatch> pendingCatch = new HashMap<>();
    /** Per-player victims that already chimed "Reap: READY" while below threshold. */
    private final Map<UUID, Set<UUID>> readyNotified = new HashMap<>();

    public BlightScytheWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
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
        int catchGraceTicks;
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

    /**
     * A queued catch refund. Hostile damage before {@code resolveTick} interrupts
     * it; otherwise the refund is applied when the 7-tick recovery window ends.
     */
    static final class PendingCatch {
        final double refundFraction;
        final long resolveTick;
        boolean interrupted;

        PendingCatch(double refundFraction, long resolveTick) {
            this.refundFraction = refundFraction;
            this.resolveTick = resolveTick;
        }

        /** @return true when this hostile hit cancelled a still-pending refund. */
        boolean interrupt(long nowTick) {
            if (interrupted || nowTick >= resolveTick) return false;
            interrupted = true;
            return true;
        }

        /** @return the refund fraction due at {@code nowTick}, or 0 while pending/cancelled. */
        double resolve(long nowTick) {
            if (interrupted || nowTick < resolveTick) return 0.0;
            return refundFraction;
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
        if (victim == null || !victim.isAlive()) return false;
        long now = System.currentTimeMillis();
        boolean bonusHit = false;

        if (isTipSweetspot(sp.getEyePosition(), victim.getBoundingBox(),
                tune("tip.min_distance", 2.2))) {
            bonusHit |= ctx.dealPhysical(sp, sl, victim,
                    (float) tune("tip.bonus_damage", 1.5), false);
            if (victim.isAlive()) {
                applyBlightStack(sp, sl, victim, now, 1);
            }
        }
        if (victim.isAlive() && tryHarvestExecute(sp, sl, victim, now)) {
            bonusHit = true;
        }
        return bonusHit;
    }

    @Override
    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, DamageSource source, float amount) {
        if (victim == null || source == null || amount <= 0) return;
        PendingCatch pending = pendingCatch.get(victim.getUUID());
        if (pending == null) return;
        Entity attacker = source.getEntity();
        // Only hostile damage cancels the catch: environmental/self damage does not.
        if (attacker == null || attacker == victim || attacker.getUUID().equals(victim.getUUID())) {
            return;
        }
        long nowTick = ctx.serverTick(sl);
        if (pending.interrupt(nowTick)) {
            pendingCatch.remove(victim.getUUID());
            victim.sendSystemMessage(Component.literal("Catch interrupted!")
                    .withStyle(ChatFormatting.RED), true);
            if (sl != null) {
                sl.playSound(null, victim.getX(), victim.getY(), victim.getZ(),
                        SoundEvents.SHIELD_BLOCK.value(), SoundSource.PLAYERS, 0.6f, 0.7f);
            }
        }
    }

    @Override
    public void onEntityKilled(ServerPlayer killer, LivingEntity killed, boolean mythic) {
        if (killed == null) return;
        blightStacks.remove(killed.getUUID());
        lastExecuteMillis.remove(killed.getUUID());
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
        return cd > 0 ? "Scythe: " + cd + "s" : "Scythe: ready";
    }

    @Override
    public void tick(MinecraftServer server) {
        if (server == null) return;
        long nowTick = server.getTickCount();
        tickBoomerangs(server, nowTick);
        tickPendingCatches(server, nowTick);
        tickPassiveReady(server);
        long now = System.currentTimeMillis();
        blightStacks.entrySet().removeIf(e -> now > e.getValue().expiryMillis());
        lastExecuteMillis.entrySet().removeIf(e -> now - e.getValue() > 60_000L);
    }

    @Override
    public void cleanupOnDeath(UUID uuid) {
        Boomerang b = boomerangs.remove(uuid);
        if (b != null) ctx.discardEntity(b.display);
        pendingCatch.remove(uuid);
        readyNotified.remove(uuid);
    }

    @Override
    public void cleanupOnDisconnect(UUID uuid) {
        cleanupOnDeath(uuid);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        for (Boomerang b : boomerangs.values()) {
            ctx.discardEntity(b.display);
        }
        boomerangs.clear();
        blightStacks.clear();
        lastExecuteMillis.clear();
        pendingCatch.clear();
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

    static float executeDamageForStacks(int stacks) {
        return EXECUTE_DAMAGE_CURVE[clampStacks(stacks)];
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

    /** Horizontal player velocity dotted with the unit direction from player to blade. */
    static double horizontalTowardsDot(Vec3 playerVelocity, Vec3 toBlade) {
        if (playerVelocity == null || toBlade == null) return 0.0;
        double dirX = toBlade.x;
        double dirZ = toBlade.z;
        double len = Math.sqrt(dirX * dirX + dirZ * dirZ);
        if (len < 1.0E-6) return 0.0;
        dirX /= len;
        dirZ /= len;
        return playerVelocity.x * dirX + playerVelocity.z * dirZ;
    }

    static double catchRefundFraction(Vec3 playerVelocity, Vec3 toBlade,
                                      double advancingThreshold,
                                      double advancingRefund,
                                      double stationaryRefund) {
        return horizontalTowardsDot(playerVelocity, toBlade) > advancingThreshold
                ? advancingRefund
                : stationaryRefund;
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
                tuneInt("cooldown_seconds", mythic, 9))) return;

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
    }

    private static Vec3 launchPos(ServerPlayer sp, Vec3 dir) {
        return sp.getEyePosition().subtract(0, 0.45, 0).add(dir.scale(1.0));
    }

    private void earlyRecall(ServerPlayer sp, ServerLevel sl, Boomerang b) {
        b.phase = PHASE_RETURN;
        b.returnAge = 0;
        b.catchGraceTicks = 0;
        b.returnSpeedMultiplier = tune("returning.early_recall_speed_multiplier", 1.5);
        queuePendingCatch(sp, sl, tune("returning.early_recall_refund_fraction", 0.15));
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
                continue;
            }
            ServerPlayer owner = b.level.getServer() == null ? null
                    : b.level.getServer().getPlayerList().getPlayer(b.owner);
            if (owner == null || owner.isDeadOrDying()) {
                ctx.discardEntity(b.display);
                it.remove();
                continue;
            }
            if (owner.level() != b.level) {
                ctx.discardEntity(b.display);
                it.remove();
                continue;
            }

            long nowMillis = System.currentTimeMillis();
            float spinRate = (float) tune("display.spin_radians_per_tick", 0.7853981633974483);

            if (b.phase == PHASE_WINDUP) {
                b.windupTicks++;
                b.pos = launchPos(owner, b.dir);
                b.spin += spinRate * (1.0f + b.windupTicks * 0.2f);
                telegraphGroundArc(owner, b);
                int windup = Math.max(1, tuneInt("windup.ticks", 5));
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
                int apexTicks = Math.max(1, tuneInt("apex.ticks", 7));
                double radius = tune("apex.radius", 2.2);
                spawnExpandingRing(b, radius, apexTicks);
                b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                        SoundEvents.NOTE_BLOCK_BASEDRUM.value(), SoundSource.PLAYERS,
                        0.55f, 0.5f + 0.04f * b.apexTicks);
                sliceApex(owner, b, nowMillis);
                if (b.apexTicks >= apexTicks) {
                    b.phase = PHASE_RETURN;
                    b.returnAge = 0;
                    b.catchGraceTicks = 0;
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

                // Blade-localised incoming whoosh every return tick.
                float progress = Math.min(1.0f, b.returnAge / (float) maxTicks);
                b.level.playSound(null, b.pos.x, b.pos.y, b.pos.z,
                        RelicboundSounds.SCYTHE_BOOMERANG, SoundSource.PLAYERS,
                        0.55f + 0.45f * progress, 1.65f - 0.55f * progress);

                sliceReturn(owner, b, prev, b.pos, nowMillis);

                double catchRadius = tune("catch.radius", 1.6);
                Vec3 playerCenter = owner.getEyePosition().subtract(0, 0.4, 0);
                double catchDist = b.pos.distanceTo(playerCenter);
                int grace = Math.max(0, tuneInt("catch.ping_grace_ticks", 2));
                if (catchDist <= catchRadius) {
                    b.catchGraceTicks = grace;
                }
                if (catchDist <= catchRadius || b.catchGraceTicks > 0) {
                    tryCatch(owner, b, b.level);
                    ctx.discardEntity(b.display);
                    it.remove();
                    continue;
                }
                if (b.catchGraceTicks > 0) b.catchGraceTicks--;

                if (b.returnAge >= maxTicks) {
                    despawnLost(owner, b);
                    ctx.discardEntity(b.display);
                    it.remove();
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
                e -> e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitOut.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitOut.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("outbound.damage", 3.5), true);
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
                e -> e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitApex.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitApex.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("apex.damage", 1.5), true);
            if (landed) {
                applyBlightStack(sp, b.level, e, nowMillis, 1);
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
                e -> e.isAlive() && !ctx.isFriendly(sp, e) && !b.hitBack.contains(e.getUUID())
                        && ctx.hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitBack.add(e.getUUID());
            ctx.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            boolean landed = ctx.dealArmorPiercing(sp, b.level, e,
                    (float) tune("returning.damage", 4.5), true);
            harvestHeal(sp, b, e.getUUID());
            if (e.isAlive()) {
                applyBlightStack(sp, b.level, e, nowMillis, 1);
                e.addEffect(new MobEffectInstance(MobEffects.WITHER,
                        Math.max(1, tuneInt("returning.wither_ticks", 100)), 0, false, false, true));
                Vec3 pull = sp.position().subtract(e.position());
                pull = new Vec3(pull.x, 0, pull.z);
                if (pull.lengthSqr() > 1.0E-4) {
                    pull = pull.normalize().scale(tune("returning.pull_horizontal", 0.35));
                    e.setDeltaMovement(pull.x, tune("returning.pull_lift", 0.10), pull.z);
                    e.hurtMarked = true;
                }
                tryHarvestExecute(sp, b.level, e, nowMillis);
            }
            if (landed) {
                b.level.sendParticles(ParticleTypes.ITEM_SLIME, e.getX(), e.getY() + 0.9, e.getZ(),
                        10, 0.3, 0.45, 0.3, 0.03);
                b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                        1, 0.0, 0.0, 0.0, 0.0);
                b.level.playSound(null, e.blockPosition(), RelicboundSounds.SCYTHE_BOOMERANG,
                        SoundSource.PLAYERS, 0.45f, 1.25f);
            }
        }
    }

    private void tryCatch(ServerPlayer sp, Boomerang b, ServerLevel sl) {
        Vec3 toBlade = b.pos.subtract(sp.position());
        double refund = catchRefundFraction(sp.getDeltaMovement(), toBlade,
                tune("catch.advancing_dot_threshold", 0.08),
                tune("catch.advancing_refund_fraction", 0.35),
                tune("catch.stationary_refund_fraction", 0.15));
        queuePendingCatch(sp, sl, refund);
        sl.sendParticles(ParticleTypes.ITEM_SLIME, b.pos.x, b.pos.y, b.pos.z,
                8, 0.2, 0.2, 0.2, 0.02);
    }

    private void queuePendingCatch(ServerPlayer sp, ServerLevel sl, double refundFraction) {
        long nowTick = ctx.serverTick(sl);
        int recovery = Math.max(0, tuneInt("catch.recovery_ticks", 7));
        pendingCatch.put(sp.getUUID(), new PendingCatch(refundFraction, nowTick + recovery));
    }

    private void tickPendingCatches(MinecraftServer server, long nowTick) {
        Iterator<Map.Entry<UUID, PendingCatch>> it = pendingCatch.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, PendingCatch> entry = it.next();
            PendingCatch pending = entry.getValue();
            if (nowTick < pending.resolveTick) continue;
            it.remove();
            double fraction = pending.resolve(nowTick);
            if (fraction <= 0.0) continue;
            ServerPlayer owner = server.getPlayerList().getPlayer(entry.getKey());
            if (owner == null) continue;
            ctx.refundAbility(owner, RelicType.BLIGHT_SCYTHE.ability2CooldownKey, fraction);
            if (owner.level() instanceof ServerLevel sl) {
                sl.playSound(null, owner.getX(), owner.getY(), owner.getZ(),
                        SoundEvents.ANVIL_PLACE, SoundSource.PLAYERS, 0.65f, 1.5f);
            }
            String pct = Math.round(fraction * 100.0) + "%";
            owner.sendSystemMessage(Component.literal("Catch! -" + pct)
                    .withStyle(ChatFormatting.DARK_GREEN), true);
        }
    }

    private void despawnLost(ServerPlayer owner, Boomerang b) {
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

        lastExecuteMillis.put(victim.getUUID(), nowMillis);
        blightStacks.remove(victim.getUUID());
        float dmg = executeDamage(stacks, ctx.isBoss(victim));
        ctx.recordAbilityHit(sp, victim, AbilityKillKind.BLIGHT_EXECUTE);
        boolean landed = ctx.dealArmorPiercing(sp, sl, victim, dmg, true);
        if (landed) {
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
        int s = clampStacks(stacks);
        double raw = switch (s) {
            case 0 -> tune("execute.damage_0", 2.0);
            case 1 -> tune("execute.damage_1", 4.0);
            case 2 -> tune("execute.damage_2", 5.5);
            default -> tune("execute.damage_3", 7.0);
        };
        return capExecuteDamage((float) raw, boss, (float) tune("execute.boss_cap", 8.0));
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
        Set<UUID> online = new HashSet<>();
        var players = server.getPlayerList().getPlayers();
        for (ServerPlayer sp : players) {
            if (sp != null) online.add(sp.getUUID());
        }
        readyNotified.keySet().retainAll(online);

        for (ServerPlayer sp : players) {
            if (sp == null || ctx.heldRelic(sp) != RelicType.BLIGHT_SCYTHE) {
                if (sp != null) readyNotified.remove(sp.getUUID());
                continue;
            }
            if (!(sp.level() instanceof ServerLevel sl)) continue;
            double range = tune("passive.ready_range", 4.5);
            Vec3 eye = sp.getEyePosition();
            AABB area = new AABB(sp.getX() - range, sp.getY() - range, sp.getZ() - range,
                    sp.getX() + range, sp.getY() + range, sp.getZ() + range);
            Set<UUID> notified = readyNotified.computeIfAbsent(sp.getUUID(), k -> new HashSet<>());
            Set<UUID> valid = new HashSet<>();
            float baseThreshold = (float) tune("execute.base_threshold", 0.25);
            float perStack = (float) tune("execute.threshold_per_stack", 0.04);
            for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, area,
                    e -> e.isAlive() && !ctx.isFriendly(sp, e))) {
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
