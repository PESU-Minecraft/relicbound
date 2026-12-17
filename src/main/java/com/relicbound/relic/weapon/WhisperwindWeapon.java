package com.relicbound.relic.weapon;

import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicboundItems;
import com.relicbound.util.RelicTuning;
import com.relicbound.util.RelicPersonality.AbilityKillKind;

import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Whisperwind: horizontal Momentum stacks, single-hit Tailwind melee damage,
 * and the two-press Skyward Javelin (throw / zip) with Impale.
 */
public final class WhisperwindWeapon implements RelicWeaponHandler {
    private static final RelicTuning.View WHISPER = RelicTuning.w("whisperwind");
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");
    private static final Identifier MOMENTUM_MODIFIER_ID =
            Identifier.fromNamespaceAndPath("relicbound", "whisperwind_momentum");
    private static final net.minecraft.core.particles.DustParticleOptions AQUA_DUST =
            new net.minecraft.core.particles.DustParticleOptions(0x66F0E0, 0.75f);

    static final String ROOTED_MESSAGE = "Rooted — cannot zip!";

    private final RelicWeaponContext ctx;

    private final Map<UUID, Javelin> javelins = new HashMap<>();
    private final Map<UUID, Windup> windups = new HashMap<>();
    /** Zip fall protection, in monotonic server ticks. */
    private final Map<UUID, Long> zipFallImmunity = new HashMap<>();
    /** Active multi-tick Zip pulls, keyed by owner. */
    private final Map<UUID, ActiveZip> activeZips = new HashMap<>();
    /** Per-player Momentum / combo / recovery runtime. */
    private final Map<UUID, PlayerRuntime> runtimes = new HashMap<>();

    public WhisperwindWeapon(RelicWeaponContext ctx) {
        this.ctx = ctx;
    }

    // ------------------------------------------------------------------
    // Tuning helpers (fallback defaults mirror weapon_tuning_fragments)
    // ------------------------------------------------------------------

    private static double cfg(String key, double fallback) {
        return WHISPER.has(key) ? WHISPER.d(key) : fallback;
    }

    private static int cfgI(String key, int fallback) {
        return (int) Math.round(cfg(key, fallback));
    }

    static int windupTicks() {
        // Fast 3-tick throw; tolerate an older 6-tick config.
        return Math.max(1, Math.min(3, cfgI("javelin.windup_ticks", 3)));
    }

    static int javelinFlightTicks() {
        return cfgI("javelin.flight_ticks", 8);
    }

    static double javelinFlightSpeed() {
        return cfg("javelin.flight_speed", 2.2);
    }

    static double javelinRange() {
        return cfg("javelin.max_range", 18.0);
    }

    static double javelinSubstep() {
        return cfg("javelin.substep_size", 0.45);
    }

    static int arrivalFallImmunityTicks() {
        return cfgI("zip.arrival_fall_immunity_ticks", 40);
    }

    static int interruptFallImmunityTicks() {
        return cfgI("zip.interrupt_fall_immunity_ticks", 20);
    }

    static double interruptRefundFraction() {
        return cfg("zip.interrupt_refund_fraction", 0.5);
    }

    static int fullCooldownSeconds() {
        return fullCooldownSeconds(false);
    }

    static int fullCooldownSeconds(boolean mythic) {
        // Simplified 10s cooldown even if an older config still says 12s.
        int configured = mythic
                ? cfgI("r.mythic_cooldown_seconds", 10)
                : cfgI("r.cooldown_seconds", 10);
        return Math.max(1, Math.min(10, configured));
    }

    static int whiffCooldownFloorSeconds() {
        return cfgI("javelin.whiff_floor_seconds", 3);
    }

    static double combatTerrainRadius() {
        return cfg("javelin.combat_radius", 8.0);
    }

    static double tailwindPerStack() {
        // +0.6 damage per Momentum stack (also tolerates older 0.5 configs).
        return Math.max(0.6, cfg("momentum.physical_per_stack", 0.6));
    }

    static float tailwindBonusDamage(int stacks) {
        return (float) (Math.max(0, stacks) * tailwindPerStack());
    }

    // ------------------------------------------------------------------
    // Pure combat math (unit-tested without a Minecraft server)
    // ------------------------------------------------------------------

    static double horizontalSpeedBps(Vec3 delta) {
        if (delta == null) return 0.0;
        return Math.hypot(delta.x, delta.z) * 20.0;
    }

    static final class MomentumState {
        int stacks;
        long lastGainTick = Long.MIN_VALUE;
        int fastTicks;
        int slowTicks;
        long suppressUntilTick = Long.MIN_VALUE;
    }

    static void resetMomentumState(MomentumState st) {
        st.stacks = 0;
        st.fastTicks = 0;
        st.slowTicks = 0;
        st.lastGainTick = Long.MIN_VALUE;
    }

    static boolean grantMomentumStacks(MomentumState st, long tick, int amount, boolean ignoreIcd) {
        if (amount <= 0) return false;
        int max = cfgI("momentum.max_stacks", 3);
        if (!ignoreIcd) {
            long icd = cfgI("momentum.gain_icd_ticks", 10);
            if (st.lastGainTick != Long.MIN_VALUE && tick - st.lastGainTick < icd) return false;
        }
        int before = st.stacks;
        st.stacks = Math.min(max, st.stacks + amount);
        if (st.stacks != before) {
            st.lastGainTick = tick;
            return true;
        }
        return false;
    }

    static boolean tryGainMomentum(MomentumState st, long tick) {
        return grantMomentumStacks(st, tick, 1, false);
    }

    static void suppressMomentumGain(MomentumState st, long tick) {
        long until = tick + cfgI("momentum.zephyr_suppress_ticks", 40);
        st.suppressUntilTick = Math.max(st.suppressUntilTick, until);
        st.fastTicks = 0;
    }

    /**
     * One tick of Momentum upkeep. Sustained horizontal speed (ignoring fast
     * falls and Zephyr suppression) grants stacks; snare or 30 ticks under
     * 2.0 b/s clears them. Returns true when the stack count changed.
     */
    static boolean tickMomentum(MomentumState st, long tick, Vec3 velocity, boolean snared) {
        int before = st.stacks;
        int max = cfgI("momentum.max_stacks", 3);
        if (snared) {
            resetMomentumState(st);
            return before != st.stacks;
        }
        double hSpeed = horizontalSpeedBps(velocity);
        boolean suppressed = tick <= st.suppressUntilTick;
        boolean falling = velocity != null
                && velocity.y < cfg("momentum.fall_vy_threshold", -0.6);
        if (suppressed || falling) {
            st.fastTicks = 0;
        } else if (hSpeed >= cfg("momentum.speed_threshold_bps", 5.5)) {
            st.fastTicks++;
            if (st.fastTicks >= cfgI("momentum.speed_window_ticks", 20)) {
                st.fastTicks = 0;
                tryGainMomentum(st, tick);
            }
        } else {
            st.fastTicks = 0;
        }
        if (hSpeed < cfg("momentum.slow_speed_bps", 2.0)) {
            st.slowTicks++;
            if (st.slowTicks >= cfgI("momentum.slow_grace_ticks", 30)) {
                st.stacks = 0;
                st.slowTicks = 0;
                st.fastTicks = 0;
            }
        } else {
            st.slowTicks = 0;
        }
        st.stacks = Math.max(0, Math.min(max, st.stacks));
        return before != st.stacks;
    }

    static boolean isCounterThrust(int stacks) {
        return stacks >= cfgI("momentum.max_stacks", 3);
    }

    enum PinOutcome {
        ENTITY_PIN,
        SHIELD_BLOCK_TERRAIN_PIN,
        TERRAIN_PIN
    }

    static PinOutcome resolvePinOutcome(boolean blockedByShield) {
        return blockedByShield ? PinOutcome.SHIELD_BLOCK_TERRAIN_PIN : PinOutcome.ENTITY_PIN;
    }

    static int pinDurationTicks(PinOutcome outcome) {
        if (outcome == PinOutcome.ENTITY_PIN) {
            return Math.max(40, cfgI("javelin.entity_pin_ticks", 40));
        }
        if (outcome == PinOutcome.SHIELD_BLOCK_TERRAIN_PIN) {
            return Math.max(50, cfgI("javelin.shield_pin_ticks", 50));
        }
        return Math.max(50, cfgI("javelin.terrain_pin_ticks", 50));
    }

    static boolean pinDealsDamage(PinOutcome outcome) {
        return outcome == PinOutcome.ENTITY_PIN;
    }

    static boolean pinAppliesSlowness(PinOutcome outcome) {
        return outcome == PinOutcome.ENTITY_PIN;
    }

    enum ArrivalOutcome {
        ENTITY_IMPALE,
        COMBAT_TERRAIN,
        ESCAPE_TERRAIN
    }

    static ArrivalOutcome classifyArrival(boolean entityPinArrival, boolean hostileNearby) {
        if (entityPinArrival) return ArrivalOutcome.ENTITY_IMPALE;
        return hostileNearby ? ArrivalOutcome.COMBAT_TERRAIN : ArrivalOutcome.ESCAPE_TERRAIN;
    }

    static double arrivalRefundFraction(ArrivalOutcome outcome) {
        if (outcome == ArrivalOutcome.ENTITY_IMPALE) return cfg("javelin.impale_refund_fraction", 0.35);
        if (outcome == ArrivalOutcome.COMBAT_TERRAIN) return cfg("javelin.combat_refund_fraction", 0.20);
        return 0.0;
    }

    static int arrivalMomentumGrant(ArrivalOutcome outcome) {
        if (outcome == ArrivalOutcome.ENTITY_IMPALE || outcome == ArrivalOutcome.COMBAT_TERRAIN) {
            return cfgI("momentum.max_stacks", 3);
        }
        return 0;
    }

    static float arrivalDamage(ArrivalOutcome outcome) {
        return outcome == ArrivalOutcome.ENTITY_IMPALE
                ? (float) cfg("javelin.impale_damage", 3.5)
                : 0.0f;
    }

    static int arrivalSlownessTicks(ArrivalOutcome outcome) {
        return outcome == ArrivalOutcome.ENTITY_IMPALE
                ? cfgI("javelin.impale_slowness_ticks", 15)
                : 0;
    }

    static boolean isZipBlocked(boolean snared, boolean otherDimension) {
        return snared || otherDimension;
    }

    static double zipSpeedForDistance(double distance) {
        double min = cfg("zip.speed_floor", 1.6);
        double max = cfg("zip.speed_cap", 2.4);
        double gain = cfg("zip.speed_gain", 0.75);
        return Math.max(min, Math.min(max, distance * gain));
    }

    static boolean shouldInterruptZip(boolean snared, boolean hitWall, float damageTaken) {
        return snared || hitWall
                || damageTaken >= cfg("momentum.damage_loss_threshold", 4.0);
    }

    // ------------------------------------------------------------------
    // Runtime state
    // ------------------------------------------------------------------

    private static final class PlayerRuntime {
        final MomentumState momentum = new MomentumState();
        int appliedStacks;
        ServerPlayer player;
        ServerLevel level;
    }

    private static final class Javelin {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        Vec3 pos;
        final Vec3 dir;
        int phase; // 0 = flying, 1 = pinned
        int flightTicks;
        double travelled;
        long pinnedUntil;
        float spin;
        boolean terrainPin;
        boolean shieldBlocked;
        UUID pinnedEntity;
        final Set<UUID> hit = new java.util.HashSet<>();

        Javelin(UUID owner, ServerLevel level, Display.ItemDisplay display, Vec3 pos, Vec3 dir) {
            this.owner = owner;
            this.level = level;
            this.display = display;
            this.pos = pos;
            this.dir = dir;
        }

        boolean isEntityPinned() {
            return phase == 1 && pinnedEntity != null;
        }
    }

    private static final class Windup {
        final UUID owner;
        final ServerLevel level;
        final Vec3 dir;
        int ticksLeft;

        Windup(UUID owner, ServerLevel level, Vec3 dir) {
            this.owner = owner;
            this.level = level;
            this.dir = dir;
            this.ticksLeft = windupTicks();
        }
    }

    private static final class ActiveZip {
        final UUID owner;
        final ServerLevel level;
        final Javelin javelin;
        final Vec3 target;
        final Set<UUID> hit = new java.util.HashSet<>();
        Vec3 previous;
        int ticks;
        double lastDistance = Double.MAX_VALUE;
        int stepAssistUsed;

        ActiveZip(UUID owner, ServerLevel level, Javelin javelin, Vec3 target, Vec3 start) {
            this.owner = owner;
            this.level = level;
            this.javelin = javelin;
            this.target = target;
            this.previous = start;
        }
    }

    private PlayerRuntime runtime(ServerPlayer sp) {
        PlayerRuntime rt = runtimes.computeIfAbsent(sp.getUUID(), k -> new PlayerRuntime());
        rt.player = sp;
        if (sp.level() instanceof ServerLevel sl) rt.level = sl;
        return rt;
    }

    private void syncMomentumModifier(ServerPlayer sp, PlayerRuntime rt) {
        if (rt == null || rt.appliedStacks == rt.momentum.stacks) return;
        applyMomentumModifier(sp, rt.momentum.stacks);
        rt.appliedStacks = rt.momentum.stacks;
    }

    private void applyMomentumModifier(ServerPlayer sp, int stacks) {
        if (sp == null) return;
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance == null) return;
        if (stacks <= 0) {
            instance.removeModifier(MOMENTUM_MODIFIER_ID);
            return;
        }
        int max = cfgI("momentum.max_stacks", 3);
        int clamped = Math.min(max, stacks);
        double amount = Math.min(0.09, cfg("momentum.speed_per_stack", 0.03) * clamped);
        instance.addOrUpdateTransientModifier(new AttributeModifier(
                MOMENTUM_MODIFIER_ID, amount, AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
    }

    private void removeMomentumModifier(ServerPlayer sp) {
        if (sp == null) return;
        AttributeInstance instance = sp.getAttribute(Attributes.MOVEMENT_SPEED);
        if (instance != null) instance.removeModifier(MOMENTUM_MODIFIER_ID);
    }

    private void resetMomentum(ServerPlayer sp, PlayerRuntime rt) {
        resetMomentumState(rt.momentum);
        removeMomentumModifier(sp);
        rt.appliedStacks = 0;
    }

    private void resetMomentumForRuntime(PlayerRuntime rt) {
        if (rt == null) return;
        resetMomentumState(rt.momentum);
        if (rt.player != null) removeMomentumModifier(rt.player);
        rt.appliedStacks = 0;
    }

    // ------------------------------------------------------------------
    // Handler contract
    // ------------------------------------------------------------------

    @Override
    public RelicType type() {
        return RelicType.WHISPERWIND;
    }

    @Override
    public void handleAbility(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        whisperwindPress(sp, sl, mythic);
    }

    @Override
    public boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        // All melee damage is folded into the single primary swing below.
        return false;
    }

    @Override
    public float modifyOutgoingMeleeDamage(ServerPlayer attacker, LivingEntity victim,
                                            ServerLevel sl, float baseAmount, boolean mythic) {
        if (attacker == null || victim == null || sl == null) return baseAmount;
        if (!swingGateReady(attacker)) return baseAmount;
        PlayerRuntime rt = runtimes.get(attacker.getUUID());
        int stacksAtHit = rt == null ? 0 : rt.momentum.stacks;
        float bonus = tailwindBonusDamage(stacksAtHit);
        if (isCounterThrust(stacksAtHit)) {
            bonus += (float) cfg("momentum.counter_thrust_bonus", 2.0);
        }
        return baseAmount + bonus;
    }

    @Override
    public void onConfirmedMeleeHit(ServerPlayer attacker, ServerLevel level, LivingEntity victim,
                                    ItemStack weapon, boolean mythic, float dealtAmount,
                                    RelicWeaponContext ctx) {
        if (attacker == null || level == null || victim == null) return;
        if (!swingGateReady(attacker)) return;
        PlayerRuntime rt = runtime(attacker);
        long now = this.ctx.serverTick(level);
        MomentumState mom = rt.momentum;
        boolean counter = isCounterThrust(mom.stacks);
        if (counter) {
            mom.stacks = 0;
            mom.lastGainTick = now;
        } else {
            tryGainMomentum(mom, now);
        }
        syncMomentumModifier(attacker, rt);
        if (counter) {
            victim.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                    cfgI("momentum.counter_thrust_slowness_ticks", 10), 0, false, false, true));
            level.sendParticles(ParticleTypes.GUST, victim.getX(), victim.getY() + 1.0,
                    victim.getZ(), 10, 0.25, 0.35, 0.25, 0.06);
            attacker.sendSystemMessage(Component.literal("Counter-Thrust!")
                    .withStyle(ChatFormatting.AQUA), true);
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
    public void onPlayerDamaged(ServerPlayer victim, ServerLevel sl, net.minecraft.world.damagesource.DamageSource source,
                                float amount) {
        if (victim == null || sl == null) return;
        long now = ctx.serverTick(sl);
        double threshold = cfg("momentum.damage_loss_threshold", 4.0);
        if (amount >= threshold) {
            PlayerRuntime rt = runtimes.get(victim.getUUID());
            if (rt != null) resetMomentumForRuntime(rt);
            ActiveZip zip = activeZips.get(victim.getUUID());
            if (zip != null && shouldInterruptZip(false, false, amount)) {
                interruptZip(victim, zip, now, "Hit — zip interrupted!");
            }
        }
    }

    @Override
    public void onExternalMovement(ServerPlayer sp, ServerLevel sl) {
        onZephyrMovement(sp, sl);
    }

    /** Zephyr Dash/Updraft fired: suppress Momentum gain for the window. */
    void onZephyrMovement(ServerPlayer sp, ServerLevel sl) {
        if (sp == null) return;
        PlayerRuntime rt = runtime(sp);
        long now = sl != null ? ctx.serverTick(sl) : 0L;
        suppressMomentumGain(rt.momentum, now);
    }

    @Override
    public String statusLine(ServerPlayer sp, boolean mythic) {
        if (sp == null) return "";
        PlayerRuntime rt = runtimes.get(sp.getUUID());
        int stacks = rt == null ? 0 : rt.momentum.stacks;
        int max = cfgI("momentum.max_stacks", 3);
        Javelin j = javelins.get(sp.getUUID());
        long now = ctx.serverTick((ServerLevel) sp.level());
        String jState;
        if (j != null && j.phase == 1 && !j.display.isRemoved() && now <= j.pinnedUntil) {
            jState = j.isEntityPinned() ? "PINNED (Press R!)" : "ANCHORED (Press R!)";
        } else if (windups.containsKey(sp.getUUID())) {
            jState = "WINDUP";
        } else {
            int cd = ctx.relics().getCooldownRemainingSec(sp, RelicType.WHISPERWIND.ability2CooldownKey);
            jState = cd > 0 ? cd + "s" : "ready";
        }
        return "Momentum: " + stacks + "/" + max + " | Javelin: " + jState;
    }

    @Override
    public boolean consumeFallImmunity(ServerPlayer sp) {
        if (sp == null) return false;
        long now = ctx.serverTick((ServerLevel) sp.level());
        Long until = zipFallImmunity.get(sp.getUUID());
        boolean active = until != null && now <= until;
        if (active) zipFallImmunity.remove(sp.getUUID());
        return active;
    }

    @Override
    public boolean isPhasedFromCapture(ServerPlayer sp) {
        return sp != null && activeZips.containsKey(sp.getUUID());
    }

    @Override
    public void tick(MinecraftServer server) {
        if (server == null) return;
        long now = server.getTickCount();
        for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
            tickPlayerPassive(sp, now);
        }
        tickWindups();
        tickJavelins(server, now);
        tickZips(server, now);
        zipFallImmunity.entrySet().removeIf(e -> now > e.getValue());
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
        PlayerRuntime rt = runtimes.remove(playerId);
        if (rt != null) {
            if (rt.player != null) removeMomentumModifier(rt.player);
            rt.appliedStacks = 0;
        }
        Windup windup = windups.remove(playerId);
        if (windup != null && windup.level.getServer() != null) {
            ServerPlayer owner = windup.level.getServer().getPlayerList().getPlayer(playerId);
            if (owner != null) {
                this.ctx.refundAbility(owner, RelicType.WHISPERWIND.ability2CooldownKey, 1.0);
            }
        }
        ActiveZip zip = activeZips.remove(playerId);
        if (zip != null) ctx.discardEntity(zip.javelin.display);
        Javelin j = javelins.remove(playerId);
        if (j != null) ctx.discardEntity(j.display);
        zipFallImmunity.remove(playerId);
    }

    @Override
    public void cleanupAll(MinecraftServer server) {
        if (server != null) {
            for (ServerPlayer sp : server.getPlayerList().getPlayers()) {
                removeMomentumModifier(sp);
            }
        }
        for (PlayerRuntime rt : runtimes.values()) {
            if (rt.player != null) removeMomentumModifier(rt.player);
        }
        runtimes.clear();
        for (Javelin j : javelins.values()) ctx.discardEntity(j.display);
        javelins.clear();
        windups.clear();
        for (ActiveZip zip : activeZips.values()) ctx.discardEntity(zip.javelin.display);
        activeZips.clear();
        zipFallImmunity.clear();
    }

    // ------------------------------------------------------------------
    // Passive tick: Momentum, cleanup on unequip, 1.2b dead-zone ring
    // ------------------------------------------------------------------

    private void tickPlayerPassive(ServerPlayer sp, long now) {
        ServerLevel sl = (ServerLevel) sp.level();
        boolean holding = !sp.isDeadOrDying() && !sp.isSpectator()
                && ctx.heldRelic(sp) == RelicType.WHISPERWIND
                && ctx.canUseRelic(sp);
        PlayerRuntime rt = runtimes.get(sp.getUUID());
        if (!holding) {
            if (rt == null) return;
            resetMomentum(sp, rt);
            return;
        }
        rt = runtime(sp);
        rt.level = sl;
        boolean snared = ctx.isImmobilizedOrSnared(sp);
        tickMomentum(rt.momentum, now, sp.getDeltaMovement(), snared);
        syncMomentumModifier(sp, rt);
    }

    // ------------------------------------------------------------------
    // Skyward Javelin
    // ------------------------------------------------------------------

    private void whisperwindPress(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        if (sp == null || sl == null) return;
        if (activeZips.containsKey(sp.getUUID())) return;
        long now = ctx.serverTick(sl);
        Javelin javelin = javelins.get(sp.getUUID());
        if (javelin != null && javelin.phase == 1) {
            boolean removed = javelin.display.isRemoved();
            boolean expired = now > javelin.pinnedUntil;
            if (removed || expired) {
                discardJavelin(sp.getUUID());
                if (expired && !removed) {
                    setCooldownFloor(sp, whiffCooldownFloorSeconds());
                }
                javelin = null;
            }
        }
        if (javelin != null && javelin.phase == 1) {
            zipToJavelin(sp, sl, javelin);
            return;
        }
        if (javelin != null && javelin.phase == 0) return;
        if (windups.containsKey(sp.getUUID())) return;
        if (ctx.isDisplacementLocked(sp, sl)) {
            sp.sendSystemMessage(Component.literal("Displacement locked!")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (!ctx.tryAbility(sp, RelicType.WHISPERWIND.ability2CooldownKey,
                fullCooldownSeconds(mythic))) return;
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) look = new Vec3(0.0, 0.0, 1.0);
        look = look.normalize();
        discardJavelin(sp.getUUID());
        windups.put(sp.getUUID(), new Windup(sp.getUUID(), sl, look));
        sl.playSound(null, sp.blockPosition(), SoundEvents.BREEZE_INHALE,
                SoundSource.PLAYERS, 0.85f, 1.35f);
        sp.sendSystemMessage(Component.literal(brand(sp) + " — windup!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private void tickWindups() {
        if (windups.isEmpty()) return;
        Iterator<Map.Entry<UUID, Windup>> it = windups.entrySet().iterator();
        while (it.hasNext()) {
            Windup w = it.next().getValue();
            ServerPlayer sp = w.level.getServer() == null ? null
                    : w.level.getServer().getPlayerList().getPlayer(w.owner);
            if (sp == null || sp.level() != w.level || sp.isDeadOrDying() || sp.isSpectator()
                    || ctx.heldRelic(sp) != RelicType.WHISPERWIND || !ctx.canUseRelic(sp)) {
                // Dimension change, death, unequip or loss of relic access aborts
                // the windup cleanly and refunds the full cooldown.
                it.remove();
                if (sp != null) {
                    ctx.refundAbility(sp, RelicType.WHISPERWIND.ability2CooldownKey, 1.0);
                }
                continue;
            }
            int total = Math.max(1, windupTicks());
            double rise = 0.04 * (total - w.ticksLeft);
            Vec3 eye = sp.getEyePosition();
            Vec3 hand = eye.add(0.0, 0.25 + rise, 0.0).add(w.dir.scale(0.45));
            w.level.sendParticles(AQUA_DUST, hand.x, hand.y, hand.z,
                    2, 0.06, 0.08, 0.06, 0.0);
            w.level.sendParticles(ParticleTypes.GUST, hand.x, hand.y + 0.1, hand.z,
                    1, 0.02, 0.08, 0.02, 0.01);
            w.ticksLeft--;
            if (w.ticksLeft <= 0) {
                it.remove();
                releaseJavelin(sp, w);
            }
        }
    }

    private void releaseJavelin(ServerPlayer sp, Windup w) {
        ServerLevel sl = w.level;
        Vec3 dir = w.dir.lengthSqr() > 1.0E-6 ? w.dir.normalize() : new Vec3(0.0, 0.0, 1.0);
        Vec3 start = sp.getEyePosition().subtract(0.0, 0.35, 0.0).add(dir.scale(0.6));
        Display.ItemDisplay display = ctx.spawnDisplay(sl, sp.getUUID(),
                new ItemStack(RelicboundItems.WHISPERWIND), start, 1.35f,
                RelicWeaponContext.javelinRotation(dir, 0.0f), ItemDisplayContext.NONE);
        display.setPosRotInterpolationDuration(1);
        display.setTransformationInterpolationDuration(1);
        Javelin j = new Javelin(sp.getUUID(), sl, display, start, dir);
        javelins.put(sp.getUUID(), j);
        sl.playSound(null, sp.blockPosition(), com.relicbound.util.RelicboundSounds.WHISPERWIND_THROW,
                SoundSource.PLAYERS, 0.95f, 1.15f);
        sp.sendSystemMessage(Component.literal("[Whisperwind] Javelin away!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private void discardJavelin(UUID owner) {
        Javelin old = javelins.remove(owner);
        if (old != null) ctx.discardEntity(old.display);
    }

    private void setCooldownFloor(ServerPlayer sp, int seconds) {
        if (sp == null) return;
        ctx.refundAbilityToFloor(sp, RelicType.WHISPERWIND.ability2CooldownKey, 1.0, seconds);
    }

    private void tickJavelins(MinecraftServer server, long now) {
        if (javelins.isEmpty()) return;
        Iterator<Map.Entry<UUID, Javelin>> it = javelins.entrySet().iterator();
        while (it.hasNext()) {
            Javelin j = it.next().getValue();
            if (j.display.isRemoved()) {
                it.remove();
                continue;
            }
            ServerPlayer owner = server.getPlayerList().getPlayer(j.owner);
            if (owner == null) {
                ctx.discardEntity(j.display);
                it.remove();
                continue;
            }
            // A pinned anchor persists in its own dimension even if the owner
            // portals away: pressing R then reports "Rooted — cannot zip!"
            // instead of teleporting across dimensions. An in-flight throw is
            // simply lost on a dimension change (no cooldown discount).
            if (j.phase == 0 && owner.level() != j.level) {
                ctx.discardEntity(j.display);
                it.remove();
                continue;
            }
            if (j.phase == 0) {
                if (!tickFlyingJavelin(owner, j, now)) {
                    it.remove();
                }
                continue;
            }
            if (!tickPinnedJavelin(owner, j, now)) {
                it.remove();
            }
        }
    }

    private boolean tickFlyingJavelin(ServerPlayer sp, Javelin j, long now) {
        j.flightTicks++;
        j.spin += 0.65f;
        double remaining = javelinFlightSpeed();
        double substep = Math.max(0.05, javelinSubstep());
        boolean pinned = false;
        boolean exhausted = false;
        while (remaining > 1.0E-6 && !pinned) {
            double step = Math.min(substep, remaining);
            if (step <= 1.0E-6) break;
            if (j.travelled + step >= javelinRange()) {
                double left = Math.max(0.0, javelinRange() - j.travelled);
                if (left > 1.0E-6) {
                    Vec3 next = j.pos.add(j.dir.scale(left));
                    LivingEntity victim = findJavelinVictim(sp, j, j.pos, next);
                    if (victim != null) {
                        handleJavelinEntityContact(sp, j, victim, now);
                        pinned = true;
                        break;
                    }
                    if (!ctx.isPassable(j.level, next)
                            || !ctx.hasLineOfSight(j.level, j.pos, next)) {
                        pinAsTerrain(j, j.pos, now, pinDurationTicks(PinOutcome.TERRAIN_PIN), false);
                        pinned = true;
                        break;
                    }
                    j.pos = next;
                    j.travelled = javelinRange();
                }
                exhausted = true;
                break;
            }
            Vec3 next = j.pos.add(j.dir.scale(step));
            LivingEntity victim = findJavelinVictim(sp, j, j.pos, next);
            if (victim != null) {
                handleJavelinEntityContact(sp, j, victim, now);
                pinned = true;
                break;
            }
            if (!ctx.isPassable(j.level, next) || !ctx.hasLineOfSight(j.level, j.pos, next)) {
                pinAsTerrain(j, j.pos, now, pinDurationTicks(PinOutcome.TERRAIN_PIN), false);
                pinned = true;
                break;
            }
            j.pos = next;
            j.travelled += step;
            remaining -= step;
        }
        int effectiveFlightTicks = Math.max(javelinFlightTicks(),
                (int) Math.ceil(javelinRange() / Math.max(0.1, javelinFlightSpeed())));
        if (!pinned && (exhausted || j.flightTicks >= effectiveFlightTicks)) {
            ctx.discardEntity(j.display);
            j.level.sendParticles(ParticleTypes.GUST, j.pos.x, j.pos.y, j.pos.z,
                    6, 0.15, 0.15, 0.15, 0.02);
            j.level.playSound(null, BlockPos.containing(j.pos), SoundEvents.BREEZE_WHIRL,
                    SoundSource.PLAYERS, 0.7f, 1.2f);
            setCooldownFloor(sp, whiffCooldownFloorSeconds());
            sp.sendSystemMessage(Component.literal(brand(sp) + " missed — cooldown 3s.")
                    .withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        ctx.setDisplay(j.display, j.pos, RelicWeaponContext.javelinRotation(j.dir, j.spin), 1.35f);
        j.level.sendParticles(ParticleTypes.GUST, j.pos.x, j.pos.y, j.pos.z,
                2, 0.12, 0.12, 0.12, 0.01);
        return true;
    }

    private LivingEntity findJavelinVictim(ServerPlayer sp, Javelin j, Vec3 from, Vec3 to) {
        double r = cfg("javelin.hit_radius", 0.85);
        double down = cfg("javelin.hit_down", 0.7);
        double up = cfg("javelin.hit_up", 1.0);
        AABB box = new AABB(
                Math.min(from.x, to.x) - r, Math.min(from.y, to.y) - down, Math.min(from.z, to.z) - r,
                Math.max(from.x, to.x) + r, Math.max(from.y, to.y) + up, Math.max(from.z, to.z) + r);
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        for (LivingEntity e : j.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e != sp && e.isAlive() && !e.isSpectator()
                        && !ctx.isFriendly(sp, e) && !j.hit.contains(e.getUUID()))) {
            double d = e.getBoundingBox().getCenter().distanceToSqr(from);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    private void handleJavelinEntityContact(ServerPlayer sp, Javelin j, LivingEntity victim, long now) {
        PinOutcome outcome = resolvePinOutcome(ctx.isTargetBlockingFrom(victim, j.pos));
        if (outcome == PinOutcome.SHIELD_BLOCK_TERRAIN_PIN) {
            j.level.playSound(null, victim.blockPosition(), SoundEvents.SHIELD_BLOCK.value(),
                    SoundSource.PLAYERS, 1.0f, 0.9f);
            Vec3 feet = victim.position();
            pinAsTerrain(j, feet, now, pinDurationTicks(outcome), true);
            j.level.sendParticles(ParticleTypes.GUST, feet.x, feet.y + 0.1, feet.z,
                    6, 0.2, 0.1, 0.2, 0.03);
            sp.sendSystemMessage(Component.literal("Shielded — javelin pinned at their feet!")
                    .withStyle(ChatFormatting.YELLOW), true);
            return;
        }
        j.hit.add(victim.getUUID());
        ctx.recordAbilityHit(sp, victim, AbilityKillKind.WHISPERWIND_STRIKE);
        ctx.dealPhysical(sp, j.level, victim, (float) cfg("javelin.throw_damage", 3.0), false);
        if (!victim.isAlive()) {
            pinAsTerrain(j, victim.position(), now, pinDurationTicks(PinOutcome.TERRAIN_PIN), false);
            j.level.sendParticles(ParticleTypes.GUST, victim.getX(), victim.getY() + 1.0,
                    victim.getZ(), 10, 0.25, 0.35, 0.25, 0.08);
            return;
        }
        if (pinAppliesSlowness(outcome)) {
            victim.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                    cfgI("javelin.entity_slowness_ticks", 20), 0, false, false, true));
        }
        j.phase = 1;
        j.terrainPin = false;
        j.shieldBlocked = false;
        j.pinnedEntity = victim.getUUID();
        j.pinnedUntil = now + pinDurationTicks(outcome);
        j.pos = victim.position();
        j.level.playSound(null, victim.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME,
                SoundSource.PLAYERS, 0.8f, 1.5f);
        j.level.playSound(null, victim.blockPosition(), SoundEvents.TRIDENT_HIT,
                SoundSource.PLAYERS, 0.8f, 1.2f);
        j.level.sendParticles(ParticleTypes.GUST, victim.getX(), victim.getY() + 1.0,
                victim.getZ(), 10, 0.25, 0.35, 0.25, 0.08);
        ctx.setDisplay(j.display, j.pos, RelicWeaponContext.javelinRotation(j.dir, j.spin), 1.35f);
        PlayerRuntime rt = runtime(sp);
        if (tryGainMomentum(rt.momentum, now)) syncMomentumModifier(sp, rt);
        sp.sendSystemMessage(Component.literal(brand(sp) + " pinned! Press R to zip.")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private void pinAsTerrain(Javelin j, Vec3 pos, long now, int ticks, boolean shieldBlocked) {
        j.phase = 1;
        j.terrainPin = true;
        j.shieldBlocked = shieldBlocked;
        j.pinnedEntity = null;
        j.pos = pos;
        j.pinnedUntil = now + ticks;
        ctx.setDisplay(j.display, j.pos, RelicWeaponContext.javelinRotation(j.dir, j.spin), 1.35f);
    }

    private boolean tickPinnedJavelin(ServerPlayer owner, Javelin j, long now) {
        if (now > j.pinnedUntil) {
            Vec3 p = j.pos;
            ctx.discardEntity(j.display);
            j.level.sendParticles(ParticleTypes.GUST, p.x, p.y, p.z,
                    5, 0.12, 0.12, 0.12, 0.02);
            setCooldownFloor(owner, whiffCooldownFloorSeconds());
            owner.sendSystemMessage(Component.literal(brand(owner) + " expired — cooldown 3s.")
                    .withStyle(ChatFormatting.GRAY), true);
            return false;
        }
        if (j.pinnedEntity != null) {
            Entity e = j.level.getEntity(j.pinnedEntity);
            if (e instanceof LivingEntity le && le.isAlive()) {
                j.pos = le.position();
            } else {
                j.terrainPin = true;
                j.pinnedEntity = null;
            }
            ctx.setDisplay(j.display, j.pos, RelicWeaponContext.javelinRotation(j.dir, j.spin), 1.35f);
        }
        double angle = now * 0.45;
        j.level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                j.pos.x + Math.cos(angle) * 0.45,
                j.pos.y + 0.35 + Math.sin(angle * 1.3) * 0.15,
                j.pos.z + Math.sin(angle) * 0.45, 2, 0.04, 0.04, 0.04, 0.01);
        j.level.sendParticles(ParticleTypes.GUST, j.pos.x, j.pos.y + 0.1, j.pos.z,
                1, 0.08, 0.05, 0.08, 0.005);
        return true;
    }

    private void zipToJavelin(ServerPlayer sp, ServerLevel sl, Javelin javelin) {
        long now = ctx.serverTick(sl);
        if (isZipBlocked(ctx.isImmobilizedOrSnared(sp), javelin.level != sl)) {
            sp.sendSystemMessage(Component.literal(ROOTED_MESSAGE)
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        if (javelin.display.isRemoved()) {
            discardJavelin(sp.getUUID());
            return;
        }
        if (!ctx.tryDisplacement(sp, sl)) {
            sp.sendSystemMessage(Component.literal("Displacement locked!")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        Vec3 target = resolveZipLanding(sp, sl, javelin);
        Vec3 delta = target.subtract(sp.position());
        if (delta.lengthSqr() <= 0.0025) {
            ctx.discardEntity(javelin.display);
            javelins.remove(sp.getUUID());
            completeZipArrival(sp, sl, javelin, now);
            return;
        }
        activeZips.put(sp.getUUID(),
                new ActiveZip(sp.getUUID(), sl, javelin, target, sp.position()));
        ctx.grantGrimExemption(sp, 1500L);
        sp.resetFallDistance();
        zipFallImmunity.put(sp.getUUID(), now + arrivalFallImmunityTicks());
        sl.sendParticles(ParticleTypes.CLOUD, sp.getX(), sp.getY() + 0.3, sp.getZ(),
                14, 0.28, 0.12, 0.28, 0.07);
        sl.playSound(null, sp.blockPosition(),
                com.relicbound.util.RelicboundSounds.WHISPERWIND_ZIP,
                SoundSource.PLAYERS, 0.9f, 1.25f);
        sp.sendSystemMessage(Component.literal(brand(sp) + " — zip!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    private void tickZips(MinecraftServer server, long now) {
        if (activeZips.isEmpty()) return;
        for (Map.Entry<UUID, ActiveZip> entry : new ArrayList<>(activeZips.entrySet())) {
            ActiveZip zip = entry.getValue();
            if (activeZips.get(zip.owner) != zip) continue;
            ServerPlayer sp = server.getPlayerList().getPlayer(zip.owner);
            if (sp == null || sp.level() != zip.level || sp.isDeadOrDying() || sp.isSpectator()
                    || ctx.heldRelic(sp) != RelicType.WHISPERWIND || !ctx.canUseRelic(sp)
                    || zip.javelin.display.isRemoved()) {
                activeZips.remove(zip.owner);
                discardJavelin(zip.owner);
                if (sp != null) {
                    ctx.grantGrimExemption(sp, 1000L);
                    sp.setDeltaMovement(Vec3.ZERO);
                    sp.hurtMarked = true;
                }
                continue;
            }
            if (shouldInterruptZip(ctx.isImmobilizedOrSnared(sp), false, 0.0f)) {
                interruptZip(sp, zip, now, "Snared — zip interrupted!");
                continue;
            }
            zip.ticks++;
            if (zip.ticks > cfgI("zip.max_flight_ticks", 14)) {
                activeZips.remove(zip.owner);
                discardJavelin(zip.owner);
                ctx.grantGrimExemption(sp, 1000L);
                sp.setDeltaMovement(Vec3.ZERO);
                sp.hurtMarked = true;
                sp.sendSystemMessage(Component.literal(brand(sp) + " — zip ran out!")
                        .withStyle(ChatFormatting.GRAY), true);
                continue;
            }
            ctx.grantGrimExemption(sp, 1500L);
            sp.resetFallDistance();
            zipFallImmunity.put(zip.owner, now + arrivalFallImmunityTicks());

            Vec3 here = sp.position();
            damageZipSegment(sp, zip.level, zip, zip.previous, here);
            zip.previous = here;
            zip.level.sendParticles(ParticleTypes.CLOUD,
                    here.x, here.y + 0.35, here.z, 4, 0.18, 0.12, 0.18, 0.04);
            zip.level.sendParticles(ParticleTypes.GUST,
                    here.x, here.y + 0.25, here.z, 2, 0.12, 0.06, 0.12, 0.02);

            Vec3 delta = zip.target.subtract(here);
            double dist = delta.length();
            if (dist <= cfg("zip.arrival_distance", 1.5)) {
                Vec3 dir = delta.lengthSqr() > 1.0E-6 ? delta.normalize() : Vec3.ZERO;
                double damp = cfg("zip.arrival_damp", 0.25);
                ctx.grantGrimExemption(sp, 1000L);
                sp.setDeltaMovement(dir.x * damp, cfg("zip.arrival_settle", 0.12), dir.z * damp);
                sp.hurtMarked = true;
                activeZips.remove(zip.owner);
                ctx.discardEntity(zip.javelin.display);
                javelins.remove(zip.owner);
                completeZipArrival(sp, zip.level, zip.javelin, now);
                continue;
            }

            boolean progressing = dist < zip.lastDistance - cfg("zip.progress_epsilon", 0.12);
            zip.lastDistance = dist;
            boolean wallHit = false;
            if (sp.horizontalCollision && !progressing) {
                if (sp.onGround() && zip.stepAssistUsed < 1) {
                    zip.stepAssistUsed++;
                } else {
                    wallHit = true;
                }
            }
            if (wallHit) {
                interruptZip(sp, zip, now, "Wall — zip interrupted!");
                continue;
            }

            Vec3 dir = delta.normalize();
            double speed = zipSpeedForDistance(dist);
            double lift = (sp.onGround() || delta.y >= -0.35)
                    ? cfg("zip.lift_per_tick", 0.18) : 0.0;
            if (sp.horizontalCollision && sp.onGround()) {
                lift = Math.max(lift, cfg("zip.wall_step_assist", 0.45));
            }
            sp.setDeltaMovement(dir.x * speed, dir.y * speed + lift, dir.z * speed);
            sp.hurtMarked = true;
        }
    }

    private void interruptZip(ServerPlayer sp, ActiveZip zip, long now, String message) {
        activeZips.remove(zip.owner);
        ctx.discardEntity(zip.javelin.display);
        javelins.remove(zip.owner);
        ctx.grantGrimExemption(sp, 1000L);
        sp.setDeltaMovement(Vec3.ZERO);
        sp.hurtMarked = true;
        sp.resetFallDistance();
        ctx.refundAbility(sp, RelicType.WHISPERWIND.ability2CooldownKey, interruptRefundFraction());
        zipFallImmunity.put(zip.owner, now + interruptFallImmunityTicks());
        sp.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.GRAY), true);
        zip.level.sendParticles(ParticleTypes.CLOUD, sp.getX(), sp.getY() + 0.4, sp.getZ(),
                8, 0.2, 0.15, 0.2, 0.04);
        zip.level.playSound(null, sp.blockPosition(), SoundEvents.WOOD_HIT,
                SoundSource.PLAYERS, 0.6f, 0.8f);
    }

    private Vec3 resolveZipLanding(ServerPlayer sp, ServerLevel sl, Javelin javelin) {
        Vec3 base = javelin.pos;
        if (playerBoxFits(sp, sl, base)) return base;

        Vec3 back = javelin.dir.lengthSqr() > 1.0E-6
                ? javelin.dir.normalize().scale(-cfg("zip.landing_back", 0.6))
                : Vec3.ZERO;
        Vec3 candidate = base.add(back);
        if (playerBoxFits(sp, sl, candidate)) return candidate;

        double maxStep = cfg("zip.landing_up_step", 1.0);
        for (double dy = 0.25; dy <= maxStep + 1.0E-6; dy += 0.25) {
            candidate = base.add(back).add(0.0, dy, 0.0);
            if (playerBoxFits(sp, sl, candidate)) return candidate;
            candidate = base.add(0.0, dy, 0.0);
            if (playerBoxFits(sp, sl, candidate)) return candidate;
        }
        return base.add(0.0, Math.min(0.6, maxStep), 0.0);
    }

    private boolean playerBoxFits(ServerPlayer sp, ServerLevel sl, Vec3 at) {
        Vec3 offset = at.subtract(sp.position());
        return sl.noCollision(sp, sp.getBoundingBox().move(offset));
    }

    private void damageZipSegment(ServerPlayer sp, ServerLevel sl, ActiveZip zip,
                                  Vec3 from, Vec3 to) {
        double length = from.distanceTo(to);
        if (length < 1.0E-4) return;
        double step = Math.max(0.05, cfg("zip.damage_step", 0.45));
        int steps = Math.max(1, Math.min(RelicWeaponContext.MAX_STEP_ITERATIONS,
                (int) Math.ceil(length / step)));
        double zh = cfg("zip.hit_radius", 0.9);
        double down = cfg("zip.hit_down", 0.8);
        double up = cfg("zip.hit_up", 1.0);
        float damage = (float) cfg("zip.segment_damage", 2.0);
        UUID pinnedTarget = zip.javelin.pinnedEntity;
        for (int i = 0; i <= steps; i++) {
            Vec3 p = from.lerp(to, i / (double) steps);
            AABB box = new AABB(p.x - zh, p.y - down, p.z - zh,
                    p.x + zh, p.y + up, p.z + zh);
            for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e != sp && e.isAlive() && !e.isSpectator()
                            && !ctx.isFriendly(sp, e)
                            && (pinnedTarget == null || !pinnedTarget.equals(e.getUUID()))
                            && !zip.hit.contains(e.getUUID())
                            && ctx.hasLineOfSight(sl, p.add(0.0, 1.0, 0.0), e.getEyePosition()))) {
                zip.hit.add(e.getUUID());
                ctx.recordAbilityHit(sp, e, AbilityKillKind.WHISPERWIND_STRIKE);
                ctx.dealPhysical(sp, sl, e, damage, true);
                sl.sendParticles(ParticleTypes.GUST, e.getX(), e.getY() + 1.0, e.getZ(),
                        10, 0.3, 0.4, 0.3, 0.08);
            }
        }
    }

    private void completeZipArrival(ServerPlayer sp, ServerLevel sl, Javelin javelin, long now) {
        PlayerRuntime rt = runtime(sp);
        boolean entityPinArrival = javelin != null && javelin.pinnedEntity != null;
        LivingEntity pinnedVictim = null;
        if (entityPinArrival) {
            Entity e = sl.getEntity(javelin.pinnedEntity);
            if (e instanceof LivingEntity le && le.isAlive()) {
                pinnedVictim = le;
            } else {
                entityPinArrival = false;
            }
        }
        ArrivalOutcome outcome;
        if (entityPinArrival) {
            outcome = classifyArrival(true, false);
        } else {
            Vec3 center = javelin != null ? javelin.pos : sp.position();
            LivingEntity nearby = ctx.nearestEnemy(sp, sl, center, combatTerrainRadius(), null);
            outcome = classifyArrival(false, nearby != null);
        }
        float dmg = arrivalDamage(outcome);
        if (outcome == ArrivalOutcome.ENTITY_IMPALE && pinnedVictim != null) {
            ctx.recordAbilityHit(sp, pinnedVictim, AbilityKillKind.WHISPERWIND_STRIKE);
            ctx.dealArmorPiercing(sp, sl, pinnedVictim, dmg, true);
            int slowTicks = arrivalSlownessTicks(outcome);
            if (slowTicks > 0) {
                pinnedVictim.addEffect(new MobEffectInstance(MobEffects.SLOWNESS,
                        slowTicks, 0, false, false, true));
            }
            sl.sendParticles(ParticleTypes.GUST, pinnedVictim.getX(),
                    pinnedVictim.getY() + 1.0, pinnedVictim.getZ(),
                    16, 0.3, 0.4, 0.3, 0.1);
            sl.playSound(null, pinnedVictim.blockPosition(), SoundEvents.TRIDENT_HIT,
                    SoundSource.PLAYERS, 1.0f, 1.0f);
            sp.sendSystemMessage(Component.literal(brand(sp) + " — Impale!")
                    .withStyle(ChatFormatting.AQUA), true);
        } else if (outcome == ArrivalOutcome.COMBAT_TERRAIN) {
            sl.sendParticles(ParticleTypes.GUST, sp.getX(), sp.getY() + 0.6, sp.getZ(),
                    12, 0.25, 0.25, 0.25, 0.07);
            sp.sendSystemMessage(Component.literal(brand(sp) + " — terrain pin!")
                    .withStyle(ChatFormatting.AQUA), true);
        } else {
            sp.sendSystemMessage(Component.literal(brand(sp) + " — escape!")
                    .withStyle(ChatFormatting.GRAY), true);
        }

        int grant = arrivalMomentumGrant(outcome);
        if (grant > 0) {
            int max = cfgI("momentum.max_stacks", 3);
            rt.momentum.stacks = Math.min(max, Math.max(rt.momentum.stacks, grant));
            rt.momentum.lastGainTick = now;
            rt.momentum.fastTicks = 0;
            rt.momentum.slowTicks = 0;
        }
        syncMomentumModifier(sp, rt);

        double refund = arrivalRefundFraction(outcome);
        if (refund > 0.0) {
            ctx.refundAbility(sp, RelicType.WHISPERWIND.ability2CooldownKey, refund);
        }

        sp.resetFallDistance();
        zipFallImmunity.put(sp.getUUID(), now + arrivalFallImmunityTicks());
        Vec3 at = sp.position();
        sl.sendParticles(ParticleTypes.CLOUD, at.x, at.y + 0.3, at.z,
                16, 0.3, 0.15, 0.3, 0.08);
        sl.sendParticles(ParticleTypes.GUST, at.x, at.y + 0.3, at.z,
                10, 0.25, 0.1, 0.25, 0.05);
        sl.playSound(null, sp.blockPosition(),
                com.relicbound.util.RelicboundSounds.WHISPERWIND_ZIP,
                SoundSource.PLAYERS, 1.0f, 1.25f);
        if (javelin != null) discardJavelin(sp.getUUID());
    }

    private static boolean hasGaeBolgReskin(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomModelData model = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        return model != null && model.strings().stream().anyMatch("gae_bolg"::equals);
    }

    /** Secret reskin name is shown only on a reskinned spear. */
    private static String brand(ServerPlayer sp) {
        if (sp == null) return "[Whisperwind] Skyward Javelin";
        if (hasGaeBolgReskin(sp.getMainHandItem())
                || hasGaeBolgReskin(sp.getOffhandItem())) {
            return "Gae Bolg";
        }
        return "[Whisperwind] Skyward Javelin";
    }
}
