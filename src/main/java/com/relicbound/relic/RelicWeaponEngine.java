package com.relicbound.relic;
import com.relicbound.util.RelicboundSounds;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.ProgressionGuard;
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
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.Brightness;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomModelData;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The reworked 7-weapon combat engine.
 *
 * <p>Everything that spawns a {@link Display.ItemDisplay} goes through this class so
 * that every visual is tracked, tagged {@code relicbound_vfx}, capped to one
 * active instance per player per ability, and discarded on expiry, death,
 * disconnect or server stop. No display can leak into the world.</p>
 */
public final class RelicWeaponEngine {
    private static final String VFX_TAG = "relicbound_vfx";
    /** Hard ceiling for any distance/step sweep, even with malformed tuning. */
    private static final int MAX_STEP_ITERATIONS = 4096;

    // Data-driven tuning views (live-reloaded by /relic reload).
    private static final RelicTuning.View GLOBAL = RelicTuning.w("global");
    private static final RelicTuning.View PHANTOM = RelicTuning.w("phantom_blade");
    private static final RelicTuning.View WHISPER = RelicTuning.w("whisperwind");
    private static final RelicTuning.View BLIGHT = RelicTuning.w("blight_scythe");
    private static final RelicTuning.View STORM = RelicTuning.w("stormcaller_axe");
    private static final RelicTuning.View BLOODFANG = RelicTuning.w("bloodfang_mace");
    private static final RelicTuning.View SOULREAPER = RelicTuning.w("soulreaper_bow");
    private static final RelicTuning.View DAWN = RelicTuning.w("dawnbreaker");

    private final RelicManager relics;

    // Phantom Blade
    private final Map<UUID, Long> primedBackstab = new HashMap<>();

    // Arcanite Reaper / Dawnbreaker hit counters (kept across death on purpose)
    private final Map<UUID, Integer> reaperCounter = new HashMap<>();
    private final Map<UUID, Integer> dawnCounter = new HashMap<>();

    // Whisperwind
    private final Map<UUID, Javelin> javelins = new HashMap<>();
    private final Map<UUID, Long> slipstreamCooldown = new HashMap<>();
    /** Whisperwind zip fall protection, in monotonic server ticks. */
    private final Map<UUID, Long> zipFallImmunity = new HashMap<>();
    /** Active multi-tick Slipstream pulls, keyed by owner. */
    private final Map<UUID, ActiveZip> activeZips = new HashMap<>();
    /** Blackhand Molten Vault landing protection, in monotonic server ticks. */
    private final Map<UUID, Long> vaultFallImmunity = new HashMap<>();

    /**
     * Players whose death cleanup was queued from a synchronous death event.
     * Never mutate the live collections from the event itself: the server may
     * be iterating one of them right now (a wave/fissure can kill its caster).
     */
    private final Set<UUID> pendingDeathCleanup = ConcurrentHashMap.newKeySet();
    /** Players who disconnected while a tick iteration was in flight. */
    private final Set<UUID> pendingExitCleanup = ConcurrentHashMap.newKeySet();
    private boolean ticking = false;

    // Blight Scythe
    private final Map<UUID, Boomerang> boomerangs = new HashMap<>();

    // Arcanite Reaper crescent waves
    private final List<CrescentWave> waves = new ArrayList<>();

    // Soulreaper bow cero beams (paired core + sheath displays)
    private final List<CeroBeam> ceroBeams = new ArrayList<>();

    // Blackhand
    private final Map<UUID, VaultState> vaults = new HashMap<>();

    // Dawnbreaker
    private final Map<UUID, Sanctuary> sanctuaries = new HashMap<>();

    // Display safety net: every spawned ItemDisplay is tracked here.
    private final Set<Display.ItemDisplay> displays =
            Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Display.ItemDisplay, UUID> displayOwners = new IdentityHashMap<>();
    /** UUIDs of displays this engine legitimately spawned this server session. */
    private final Set<UUID> activeDisplayIds = ConcurrentHashMap.newKeySet();

    RelicWeaponEngine(RelicManager relics) {
        this.relics = relics;
    }

    // ------------------------------------------------------------------
    // Data holders
    // ------------------------------------------------------------------

    private static final class Javelin {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        Vec3 pos;
        final Vec3 dir;
        int phase; // 0 = flying, 1 = pinned
        int age;
        long pinnedUntil;
        float spin;
        final Set<UUID> hit = new HashSet<>();

        Javelin(UUID owner, ServerLevel level, Display.ItemDisplay display, Vec3 pos, Vec3 dir) {
            this.owner = owner;
            this.level = level;
            this.display = display;
            this.pos = pos;
            this.dir = dir;
        }
    }

    private static final class ActiveZip {
        final UUID owner;
        final ServerLevel level;
        final Javelin javelin;
        final Vec3 target;
        final Set<UUID> hit = new HashSet<>();
        Vec3 previous;
        int ticks;
        double lastDistance = Double.MAX_VALUE;
        int stuckTicks;

        ActiveZip(UUID owner, ServerLevel level, Javelin javelin, Vec3 target, Vec3 start) {
            this.owner = owner;
            this.level = level;
            this.javelin = javelin;
            this.target = target;
            this.previous = start;
        }
    }

    private static final class Boomerang {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        final Vec3 dir;
        Vec3 pos;
        int phase; // 0 = outbound, 1 = apex hover, 2 = return
        int age;
        int apexTicks;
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

    private static final class CrescentWave {
        final UUID owner;
        final ServerLevel level;
        final Vec3 dir;
        final boolean mythic;
        Vec3 pos;
        int age;
        final Set<UUID> hit = new HashSet<>();

        CrescentWave(UUID owner, ServerLevel level, Vec3 pos, Vec3 dir, boolean mythic) {
            this.owner = owner;
            this.level = level;
            this.pos = pos;
            this.dir = dir;
            this.mythic = mythic;
        }
    }

    private static final class CeroBeam {
        static final int LIFETIME_TICKS = 12;

        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay core;
        final Display.ItemDisplay sheath;
        final Vec3 start;
        final Vec3 dir;
        final float length;
        final float coreW;
        final float sheathW;
        final boolean mythic;
        final boolean ginrei;
        int age;

        CeroBeam(UUID owner, ServerLevel level, Display.ItemDisplay core, Display.ItemDisplay sheath,
                 Vec3 start, Vec3 dir, float length, float coreW, float sheathW, boolean mythic,
                 boolean ginrei) {
            this.owner = owner;
            this.level = level;
            this.core = core;
            this.sheath = sheath;
            this.start = start;
            this.dir = dir;
            this.length = length;
            this.coreW = coreW;
            this.sheathW = sheathW;
            this.mythic = mythic;
            this.ginrei = ginrei;
        }
    }

    private static final class VaultState {
        final ServerLevel level;
        final long armedUntil;
        int airTicks;
        boolean leftGround;

        VaultState(ServerLevel level, long armedUntil) {
            this.level = level;
            this.armedUntil = armedUntil;
        }
    }

    private static final class Sanctuary {
        final UUID owner;
        final ServerLevel level;
        final Display.ItemDisplay display;
        final Vec3 center;
        final long expiry;
        long nextPulse;

        Sanctuary(UUID owner, ServerLevel level, Display.ItemDisplay display, Vec3 center,
                  long expiry, long nextPulse) {
            this.owner = owner;
            this.level = level;
            this.display = display;
            this.center = center;
            this.expiry = expiry;
            this.nextPulse = nextPulse;
        }
    }

    // ------------------------------------------------------------------
    // Ability key handling (R)
    // ------------------------------------------------------------------

    /** @return true when a reworked weapon consumed the key press. */
    boolean handleAbility(ServerPlayer sp, ServerLevel sl) {
        if (sp == null || ProgressionGuard.isActionLocked(sp)) return false;
        if (sp.isDeadOrDying() || sp.isSpectator()) return false;
        // Weapon abilities only ever fire from the main hand. Allowing an offhand
        // relic here used to desync the HUD/cooldown with the weapon actually swung.
        RelicType main = relics.getRelicType(sp.getMainHandItem());
        if (!isReworkedWeapon(main)) return false;

        return switch (main) {
            case PHANTOM_BLADE -> {
                shadowBlink(sp, sl);
                yield true;
            }
            case WHISPERWIND -> {
                whisperwindPress(sp, sl);
                yield true;
            }
            case BLIGHT_SCYTHE -> {
                reapingBoomerang(sp, sl);
                yield true;
            }
            case STORMCALLER_AXE -> {
                chainTempest(sp, sl);
                yield true;
            }
            case BLOODFANG_MACE -> {
                moltenVault(sp, sl);
                yield true;
            }
            case SOULREAPER_BOW -> {
                soulPiercer(sp, sl);
                yield true;
            }
            case DAWNBREAKER -> {
                consecratedSanctuary(sp, sl);
                yield true;
            }
            default -> false;
        };
    }

    // ------------------------------------------------------------------
    // 1) Phantom Blade — Shadow Blink / Shadowstep / backstab
    // ------------------------------------------------------------------

    private void shadowBlink(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        if (!relics.tryAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, PHANTOM.i("ability2_cooldown_seconds", mythic))) return;

        LivingEntity target = findAimTarget(sp, PHANTOM.d("blink.target_range", mythic), PHANTOM.d("blink.target_cone"));
        Vec3 destination = null;
        if (target != null) {
            Vec3 look = target.getLookAngle();
            Vec3 back = new Vec3(look.x, 0, look.z);
            if (back.lengthSqr() < 1.0E-4) back = new Vec3(0, 0, 1);
            back = back.normalize();
            Vec3 spot = new Vec3(target.getX() - back.x * PHANTOM.d("blink.behind_offset"),
                    target.getY(), target.getZ() - back.z * PHANTOM.d("blink.behind_offset"));
            // Try the offset spot, one block above it (for low targets/ledges),
            // then the target's own feet position. Prefer a candidate that is
            // visible from the caster, but never reject a safe spot purely
            // because the target's body covers the line of sight.
            Vec3 visible = null;
            for (Vec3 cand : new Vec3[]{spot, spot.add(0, 1.0, 0), target.position()}) {
                if (!isSafeBlinkSpot(sp, sl, cand)) continue;
                if (hasLineOfSight(sl, sp.getEyePosition(), cand.add(0, sp.getEyeHeight() * 0.6, 0))) {
                    destination = cand;
                    break;
                }
                if (visible == null) visible = cand;
            }
            if (destination == null) destination = visible;
            if (destination == null) {
                relics.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
                sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe blink spot.")
                        .withStyle(ChatFormatting.GRAY), true);
                return;
            }
        }

        if (destination == null) {
            destination = forwardBlinkSpot(sp, sl, PHANTOM.d("blink.forward_range", mythic));
            if (destination == null) {
                // The cooldown was consumed by tryAbility above; refund it so a
                // failed blink never wastes the ability.
                relics.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, 1.0);
                sp.sendSystemMessage(Component.literal("[Phantom Blade] No safe blink path.")
                        .withStyle(ChatFormatting.GRAY), true);
                return;
            }
        }

        Vec3 from = sp.position();
        float yaw = sp.getYRot();
        float pitch = sp.getXRot();
        if (target != null) {
            Vec3 toTarget = target.position().subtract(destination);
            yaw = (float) Math.toDegrees(Math.atan2(-toTarget.x, toTarget.z));
            pitch = 0.0f;
        }
        GrimExemption.grant(sp);
        teleport(sp, sl, destination, yaw, pitch);

        sl.sendParticles(ParticleTypes.PORTAL, from.x, from.y + 1.0, from.z,
                18, 0.3, 0.45, 0.3, 0.16);
        sl.sendParticles(ParticleTypes.PORTAL, destination.x, destination.y + 1.0, destination.z,
                18, 0.3, 0.45, 0.3, 0.16);
        sl.sendParticles(ParticleTypes.LARGE_SMOKE, destination.x, destination.y + 0.8, destination.z,
                10, 0.4, 0.3, 0.4, 0.02);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.PHANTOM_BLINK,
                SoundSource.PLAYERS, 0.9f, target != null ? 1.25f : 1.4f);
        if (target != null) {
            primedBackstab.put(sp.getUUID(), System.currentTimeMillis() + (long) PHANTOM.i("blink.primed_backstab_millis"));
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Shadow Blink — backstab primed (2.5s)!")
                    .withStyle(ChatFormatting.DARK_PURPLE), true);
        } else {
            sp.sendSystemMessage(Component.literal("[Phantom Blade] Shadow Blink!").withStyle(ChatFormatting.DARK_PURPLE), true);
        }
    }

    /**
     * Finds a destination along the aim ray. The ray is clipped against real
     * collision blocks, then walked backwards from the furthest legal point so
     * the player lands as far along the aim as possible without clipping a wall.
     */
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
                    new Vec3(r.x, r.y - sp.getEyeHeight(), r.z), // eye level along the ray
                    r,                                           // feet at ray height
                    new Vec3(r.x, Math.ceil(r.y - sp.getEyeHeight()), r.z) // step up onto a ledge
            };
            for (Vec3 cand : candidates) {
                if (cand.distanceToSqr(sp.position()) < 0.25) continue;
                if (!isSafeBlinkSpot(sp, sl, cand)) continue;
                if (!hasLineOfSight(sl, eyeStart, cand.add(0, sp.getEyeHeight() * 0.6, 0))) continue;
                return cand;
            }
        }
        return null;
    }

    private boolean phantomBackstab(ServerPlayer sp, ServerLevel sl, LivingEntity victim, boolean mythic) {
        long now = System.currentTimeMillis();
        Long primed = primedBackstab.get(sp.getUUID());
        boolean primedActive = primed != null && primed > now;
        boolean wasInvisible = sp.hasEffect(MobEffects.INVISIBILITY);
        boolean behind = isBehind(victim, sp);
        if (!wasInvisible && !behind && !primedActive) return false;
        if (primedActive) primedBackstab.remove(sp.getUUID());

        relics.recordAbilityHit(sp, victim, AbilityKillKind.PHANTOM_BACKSTAB);
        boolean landed = victim.hurtServer(sl, sl.damageSources().playerAttack(sp), (float) PHANTOM.d("backstab_damage", mythic));
        if (!landed) return false;
        sl.sendParticles(ParticleTypes.SMOKE, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                16, 0.3, 0.5, 0.3, 0.04);
        sl.sendParticles(ParticleTypes.CRIT, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                10, 0.25, 0.4, 0.25, 0.1);
        sl.playSound(null, victim.blockPosition(), SoundEvents.PLAYER_ATTACK_CRIT,
                SoundSource.PLAYERS, 1.0f, 1.2f);
        sp.sendSystemMessage(Component.literal(mythic ? "[MYTHIC Phantom] Lethal Backstab!" : "[Phantom Blade] Backstab!")
                .withStyle(mythic ? ChatFormatting.LIGHT_PURPLE : ChatFormatting.DARK_PURPLE), true);
        return true;
    }

    void onPhantomKill(ServerPlayer sp) {
        boolean mythic = isMythic(sp);
        int dur = PHANTOM.i("kill_effect_ticks", mythic); // 4.5s / 3s
        sp.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, dur, 0, false, false, true));
        sp.addEffect(new MobEffectInstance(MobEffects.SPEED, dur, 1, false, false, true));
        relics.refundAbility(sp, RelicType.PHANTOM_BLADE.ability2CooldownKey, PHANTOM.d("kill_refund_fraction", mythic));
        sp.sendSystemMessage(Component.literal((mythic ? "[MYTHIC Phantom] " : "[Phantom Blade] ")
                        + "Shadowstep — vanished for " + (dur / 20) + "s!")
                .withStyle(ChatFormatting.DARK_PURPLE), true);
    }

    // ------------------------------------------------------------------
    // 2) Whisperwind — Skyward Javelin / Slipstream
    // ------------------------------------------------------------------

    private void whisperwindPress(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        Javelin javelin = javelins.get(sp.getUUID());
        if (javelin != null && javelin.phase == 1
                && javelin.level == sl
                && !javelin.display.isRemoved()
                && sl.getGameTime() <= javelin.pinnedUntil) {
            zipToJavelin(sp, sl, javelin);
            return;
        }
        if (javelin != null && javelin.level != sl) {
            // A pinned javelin from another dimension can never be zipped to;
            // drop it and throw a fresh one instead of teleporting nowhere.
            discard(javelin.display);
            javelins.remove(sp.getUUID());
        }

        if (!relics.tryAbility(sp, RelicType.WHISPERWIND.ability2CooldownKey, WHISPER.i("ability2_cooldown_seconds", mythic))) return;

        Vec3 look = sp.getLookAngle().normalize();
        Vec3 start = sp.getEyePosition().subtract(0, 0.35, 0).add(look.scale(0.6));
        discardBoomerangLikeJavelin(sp.getUUID());
        Display.ItemDisplay display = spawnDisplay(sl, sp.getUUID(), new ItemStack(RelicboundItems.WHISPERWIND),
                start, 1.35f, javelinRotation(look, 0.0f), ItemDisplayContext.NONE);
        javelins.put(sp.getUUID(), new Javelin(sp.getUUID(), sl, display, start, look));
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.WHISPERWIND_THROW,
                SoundSource.PLAYERS, 0.95f, 1.15f);
        sp.sendSystemMessage(Component.literal("[Whisperwind] Javelin away!").withStyle(ChatFormatting.AQUA), true);
    }

    private void discardBoomerangLikeJavelin(UUID owner) {
        Javelin old = javelins.remove(owner);
        if (old != null) discard(old.display);
    }

    private void tickJavelins() {
        Iterator<Map.Entry<UUID, Javelin>> it = javelins.entrySet().iterator();
        while (it.hasNext()) {
            Javelin j = it.next().getValue();
            if (j.display.isRemoved()) {
                it.remove();
                continue;
            }
            ServerPlayer owner = j.level.getServer() == null ? null
                    : j.level.getServer().getPlayerList().getPlayer(j.owner);
            if (owner == null) {
                discard(j.display);
                it.remove();
                continue;
            }
            if (owner.level() != j.level) {
                discard(j.display);
                it.remove();
                continue;
            }
            long gt = j.level.getGameTime();
            if (j.phase == 0) {
                j.age++;
                j.spin += 0.65f;
                // 1.8 blocks/tick is fast enough to tunnel through a 1-block wall.
                // Move in 0.45-block substeps, clipping each one.
                double remaining = WHISPER.d("javelin.speed_per_tick");
                boolean blocked = false;
                while (remaining > 1.0E-6) {
                    double step = Math.min(WHISPER.d("javelin.substep"), remaining);
                    if (step <= 1.0E-6) break;
                    Vec3 next = j.pos.add(j.dir.scale(step));
                    if (!isPassable(j.level, next)
                            || !hasLineOfSight(j.level, j.pos, next)) {
                        blocked = true;
                        break;
                    }
                    j.pos = next;
                    remaining -= step;
                }
                if (blocked) {
                    j.phase = 1;
                    j.pinnedUntil = gt + WHISPER.i("javelin.pin_ticks");
                }
                pierceJavelin(owner, j);
                setDisplay(j.display, j.pos, javelinRotation(j.dir, j.spin), 1.35f);
                j.level.sendParticles(ParticleTypes.GUST, j.pos.x, j.pos.y, j.pos.z,
                        2, 0.12, 0.12, 0.12, 0.01);
                if (j.age >= WHISPER.i("javelin.max_travel_ticks")) {
                    j.phase = 1;
                    j.pinnedUntil = gt + WHISPER.i("javelin.pin_ticks");
                }
            } else {
                if (gt > j.pinnedUntil) {
                    discard(j.display);
                    it.remove();
                    continue;
                }
                double angle = gt * 0.45;
                j.level.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                        j.pos.x + Math.cos(angle) * 0.45, j.pos.y + 0.15 + Math.sin(angle * 1.3) * 0.2,
                        j.pos.z + Math.sin(angle) * 0.45, 2, 0.04, 0.04, 0.04, 0.01);
                j.level.sendParticles(ParticleTypes.GUST, j.pos.x, j.pos.y + 0.1, j.pos.z,
                        1, 0.08, 0.05, 0.08, 0.005);
            }
        }
    }

    private void pierceJavelin(ServerPlayer sp, Javelin j) {
        double h = WHISPER.d("javelin.hitbox_horizontal");
        double down = WHISPER.d("javelin.hitbox_down");
        double up = WHISPER.d("javelin.hitbox_up");
        AABB box = new AABB(j.pos.x - h, j.pos.y - down, j.pos.z - h,
                j.pos.x + h, j.pos.y + up, j.pos.z + h);
        for (LivingEntity e : j.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e) && !j.hit.contains(e.getUUID()))) {
            j.hit.add(e.getUUID());
            relics.recordAbilityHit(sp, e, AbilityKillKind.WHISPERWIND_STRIKE);
            e.hurtServer(j.level, j.level.damageSources().indirectMagic(null, sp), (float) WHISPER.d("javelin.damage"));
            j.level.sendParticles(ParticleTypes.GUST, e.getX(), e.getY() + 1.0, e.getZ(),
                    8, 0.25, 0.35, 0.25, 0.08);
        }
    }

    private void zipToJavelin(ServerPlayer sp, ServerLevel sl, Javelin javelin) {
        Vec3 target = resolveZipLanding(sp, sl, javelin);
        Vec3 delta = target.subtract(sp.position());
        if (delta.lengthSqr() <= 0.0025) {
            finishZip(sp.getUUID(), sp, sl, javelin, true);
            return;
        }
        activeZips.put(sp.getUUID(), new ActiveZip(sp.getUUID(), sl, javelin, target, sp.position()));
        GrimExemption.grant(sp);
        sp.resetFallDistance();
        zipFallImmunity.put(sp.getUUID(), serverTick(sl) + WHISPER.i("zip.fall_immunity_ticks"));
        sp.addEffect(new MobEffectInstance(MobEffects.SPEED,
                WHISPER.i("zip.speed_effect_ticks"), 1, false, false, true));
        sl.sendParticles(ParticleTypes.CLOUD, sp.getX(), sp.getY() + 0.3, sp.getZ(),
                14, 0.28, 0.12, 0.28, 0.07);
        sp.sendSystemMessage(Component.literal("[Whisperwind] Slipstream!")
                .withStyle(ChatFormatting.AQUA), true);
    }

    /**
     * Sustained, one-tick-at-a-time Slipstream pull. A single impulse stalled on
     * ledges, stairs and drag; this keeps steering toward a safe landing spot
     * until the player actually arrives (or a genuine full wall blocks them).
     */
    private void tickZips() {
        if (activeZips.isEmpty()) return;
        Iterator<Map.Entry<UUID, ActiveZip>> it = activeZips.entrySet().iterator();
        while (it.hasNext()) {
            ActiveZip zip = it.next().getValue();
            ServerPlayer sp = zip.level.getServer() == null ? null
                    : zip.level.getServer().getPlayerList().getPlayer(zip.owner);
            if (sp == null || sp.level() != zip.level || sp.isDeadOrDying() || sp.isSpectator()
                    || zip.javelin.display.isRemoved()) {
                it.remove();
                finishZip(zip.owner, sp, zip.level, zip.javelin, false);
                continue;
            }
            if (++zip.ticks > WHISPER.i("zip.max_ticks")) {
                it.remove();
                finishZip(zip.owner, sp, zip.level, zip.javelin, false);
                continue;
            }

            GrimExemption.grant(sp);
            sp.resetFallDistance();
            zipFallImmunity.put(zip.owner, serverTick(zip.level) + WHISPER.i("zip.fall_immunity_ticks"));

            Vec3 here = sp.position();
            damageZipSegment(sp, zip.level, zip, zip.previous, here);
            zip.previous = here;
            // Crisp wind trail all the way to the spear.
            zip.level.sendParticles(ParticleTypes.CLOUD,
                    here.x, here.y + 0.35, here.z, 4, 0.18, 0.12, 0.18, 0.04);
            zip.level.sendParticles(ParticleTypes.GUST,
                    here.x, here.y + 0.25, here.z, 2, 0.12, 0.06, 0.12, 0.02);

            Vec3 delta = zip.target.subtract(here);
            double dist = delta.length();
            if (dist <= WHISPER.d("zip.arrive_distance")) {
                Vec3 dir = delta.lengthSqr() > 1.0E-6 ? delta.normalize() : Vec3.ZERO;
                double damp = WHISPER.d("zip.arrive_damp");
                sp.setDeltaMovement(dir.x * damp, WHISPER.d("zip.arrive_settle"), dir.z * damp);
                sp.hurtMarked = true;
                it.remove();
                finishZip(zip.owner, sp, zip.level, zip.javelin, true);
                continue;
            }

            // Stuck guard: a fully solid wall must end the pull instead of
            // looping forever, but a slow ledge/step must not.
            boolean progressing = dist < zip.lastDistance - WHISPER.d("zip.stuck_progress");
            if (progressing || !sp.horizontalCollision) {
                zip.stuckTicks = 0;
            } else {
                zip.stuckTicks++;
            }
            zip.lastDistance = dist;
            if (zip.stuckTicks >= WHISPER.i("zip.stuck_ticks")) {
                it.remove();
                finishZip(zip.owner, sp, zip.level, zip.javelin, false);
                continue;
            }

            Vec3 dir = delta.normalize();
            double speed = Math.max(WHISPER.d("zip.pull_min"),
                    Math.min(WHISPER.d("zip.pull_max"), dist * WHISPER.d("zip.pull_gain")));
            // Small upward lift near the ground clears 1-block steps/stairs
            // without launching the player over the spear.
            double lift = (sp.onGround() || delta.y >= -0.35) ? WHISPER.d("zip.lift") : 0.0;
            // A full solid block is taller than the player's 0.6 step height;
            // give the pull a real jump impulse while it is pressed against a
            // step so ledges/stairs never stall it.
            if (sp.horizontalCollision && sp.onGround()) {
                lift = Math.max(lift, WHISPER.d("zip.step_assist"));
            }
            sp.setDeltaMovement(dir.x * speed, dir.y * speed + lift, dir.z * speed);
            sp.hurtMarked = true;
        }
    }

    /**
     * Resolves a safe, standable landing point at the pinned javelin. If the
     * javelin tip is embedded in a wall/floor, step back along the approach and
     * then nudge upward until a 2-block-tall player box fits cleanly.
     */
    private Vec3 resolveZipLanding(ServerPlayer sp, ServerLevel sl, Javelin javelin) {
        Vec3 base = javelin.pos;
        if (playerBoxFits(sp, sl, base)) return base;

        Vec3 back = javelin.dir.lengthSqr() > 1.0E-6
                ? javelin.dir.normalize().scale(-WHISPER.d("zip.landing_backstep"))
                : Vec3.ZERO;
        Vec3 candidate = base.add(back);
        if (playerBoxFits(sp, sl, candidate)) return candidate;

        double maxStep = WHISPER.d("zip.landing_step");
        for (double dy = 0.25; dy <= maxStep + 1.0E-6; dy += 0.25) {
            candidate = base.add(back).add(0, dy, 0);
            if (playerBoxFits(sp, sl, candidate)) return candidate;
            candidate = base.add(0, dy, 0);
            if (playerBoxFits(sp, sl, candidate)) return candidate;
        }
        return base.add(0, Math.min(0.6, maxStep), 0);
    }

    private boolean playerBoxFits(ServerPlayer sp, ServerLevel sl, Vec3 at) {
        Vec3 offset = at.subtract(sp.position());
        return sl.noCollision(sp, sp.getBoundingBox().move(offset));
    }

    /** Hits every not-yet-hit hostile living entity along the actual pull path. */
    private void damageZipSegment(ServerPlayer sp, ServerLevel sl, ActiveZip zip,
                                  Vec3 from, Vec3 to) {
        double length = from.distanceTo(to);
        if (length < 1.0E-4) return;
        double step = Math.max(0.05, WHISPER.d("zip.step"));
        int steps = Math.max(1, Math.min(MAX_STEP_ITERATIONS, (int) Math.ceil(length / step)));
        double zh = WHISPER.d("zip.hitbox_horizontal");
        for (int i = 0; i <= steps; i++) {
            Vec3 p = from.lerp(to, i / (double) steps);
            AABB box = new AABB(p.x - zh, p.y - WHISPER.d("zip.hitbox_down"), p.z - zh,
                    p.x + zh, p.y + WHISPER.d("zip.hitbox_up"), p.z + zh);
            for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e.isAlive() && !relics.isFriendly(sp, e)
                            && !zip.hit.contains(e.getUUID())
                            && hasLineOfSight(sl, p.add(0, 1.0, 0), e.getEyePosition()))) {
                zip.hit.add(e.getUUID());
                relics.recordAbilityHit(sp, e, AbilityKillKind.WHISPERWIND_STRIKE);
                e.hurtServer(sl, sl.damageSources().indirectMagic(null, sp),
                        (float) WHISPER.d("zip.damage"));
                sl.sendParticles(ParticleTypes.GUST, e.getX(), e.getY() + 1.0, e.getZ(),
                        10, 0.3, 0.4, 0.3, 0.08);
            }
        }
    }

    /** Retires a zip: discards the javelin display and plays the arrival burst. */
    private void finishZip(UUID owner, ServerPlayer sp, ServerLevel sl, Javelin javelin, boolean arrived) {
        if (javelin != null) {
            if (sp != null && arrived) {
                Vec3 at = sp.position();
                sl.sendParticles(ParticleTypes.CLOUD, at.x, at.y + 0.3, at.z,
                        16, 0.3, 0.15, 0.3, 0.08);
                sl.sendParticles(ParticleTypes.GUST, at.x, at.y + 0.3, at.z,
                        10, 0.25, 0.1, 0.25, 0.05);
                sl.playSound(null, sp.blockPosition(), RelicboundSounds.WHISPERWIND_ZIP,
                        SoundSource.PLAYERS, 1.0f, 1.25f);
                sp.sendSystemMessage(Component.literal("[Whisperwind] Slipstream zip!")
                        .withStyle(ChatFormatting.AQUA), true);
            }
            discard(javelin.display);
        }
        if (owner != null) javelins.remove(owner);
    }

    private boolean whisperwindSlipstream(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        long now = System.currentTimeMillis();
        Long until = slipstreamCooldown.get(sp.getUUID());
        if (until != null && now < until) return false;
        double spd = sp.getDeltaMovement().length();
        if (!sp.isSprinting() && spd <= WHISPER.d("slipstream.min_speed") && sp.onGround()) return false;
        slipstreamCooldown.put(sp.getUUID(), now + (long) WHISPER.i("slipstream.cooldown_millis"));

        float dmg = (float) WHISPER.d("slipstream.base_damage")
                + (float) Math.max(0.0, spd - WHISPER.d("slipstream.min_speed")) * (float) WHISPER.d("slipstream.speed_damage_multiplier")
                + (sp.isSprinting() ? (float) WHISPER.d("slipstream.sprint_bonus") : 0.0f);
        dmg = Math.min((float) WHISPER.d("slipstream.max_damage"), dmg);
        relics.recordAbilityHit(sp, victim, AbilityKillKind.WHISPERWIND_STRIKE);
        boolean landed = victim.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), dmg);
        if (!landed) return false;
        sl.sendParticles(ParticleTypes.GUST, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                8, 0.25, 0.35, 0.25, 0.06);
        return true;
    }

    // ------------------------------------------------------------------
    // 3) Blight Scythe — Reaping Boomerang / Harvest Execute
    // ------------------------------------------------------------------

    private void reapingBoomerang(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        if (!relics.tryAbility(sp, RelicType.BLIGHT_SCYTHE.ability2CooldownKey, BLIGHT.i("ability2_cooldown_seconds", mythic))) return;
        Boomerang old = boomerangs.remove(sp.getUUID());
        if (old != null) discard(old.display);

        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0, look.z);
        if (dir.lengthSqr() < 1.0E-4) dir = new Vec3(0, 0, 1);
        dir = dir.normalize();
        Vec3 start = sp.getEyePosition().subtract(0, 0.45, 0).add(dir.scale(1.0));
        Quaternionf rot = new Quaternionf().rotateX((float) Math.PI / 2.0f);
        Display.ItemDisplay display = spawnDisplay(sl, sp.getUUID(), new ItemStack(RelicboundItems.BLIGHT_SCYTHE),
                start, 1.4f, rot);
        boomerangs.put(sp.getUUID(), new Boomerang(sp.getUUID(), sl, display, start, dir));
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.SCYTHE_BOOMERANG,
                SoundSource.PLAYERS, 1.0f, 1.0f);
        sp.sendSystemMessage(Component.literal("[Blight Scythe] Reaping Boomerang!").withStyle(ChatFormatting.DARK_GREEN), true);
    }

    private void tickBoomerangs() {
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
                discard(b.display);
                it.remove();
                continue;
            }
            if (owner.level() != b.level) {
                discard(b.display);
                it.remove();
                continue;
            }
            b.spin += (float) BLIGHT.d("boomerang.spin_radians_per_tick");
            Quaternionf rot = scytheRotation(b.spin);

            if (b.phase == 0) {
                b.age++;
                // The outbound scythe moves up to 1.8 blocks/tick, so a single
                // step could tunnel straight through a 1-block wall. Move in
                // <= 0.45-block substeps and apex on the first solid block
                // (mirrors the Whisperwind javelin sweep).
                double remaining = BLIGHT.d("boomerang.outbound_speed");
                boolean blocked = false;
                while (remaining > 1.0E-6) {
                    double step = Math.min(0.45, remaining);
                    if (step <= 1.0E-6) break;
                    Vec3 next = b.pos.add(b.dir.scale(step));
                    if (!isPassable(b.level, next)) {
                        blocked = true;
                        break;
                    }
                    b.pos = next;
                    remaining -= step;
                }
                if (blocked) {
                    b.phase = 1;
                    b.apexTicks = 0;
                }
                sliceBoomerang(owner, b, b.hitOut, (float) BLIGHT.d("boomerang.outbound_damage"), true);
                if (b.age >= BLIGHT.i("boomerang.outbound_ticks")) {
                    b.phase = 1;
                    b.apexTicks = 0;
                }
            } else if (b.phase == 1) {
                b.apexTicks++;
                shredApex(owner, b);
                if (b.apexTicks >= BLIGHT.i("boomerang.apex_ticks")) {
                    b.phase = 2;
                    b.age = 0;
                }
            } else {
                b.age++;
                Vec3 target = owner.getEyePosition().subtract(0, 0.55, 0);
                Vec3 to = target.subtract(b.pos);
                double dist = to.length();
                if (dist <= BLIGHT.d("boomerang.catch_distance") || b.age > BLIGHT.i("boomerang.return_max_ticks")) {
                    discard(b.display);
                    it.remove();
                    continue;
                }
                b.pos = b.pos.add(to.normalize().scale(Math.min(BLIGHT.d("boomerang.return_speed"), dist)));
                sliceBoomerang(owner, b, b.hitBack, (float) BLIGHT.d("boomerang.return_damage"), false);
            }

            setDisplay(b.display, b.pos, rot, 1.4f);
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, b.pos.x, b.pos.y, b.pos.z,
                    2, 0.18, 0.18, 0.18, 0.01);
        }
    }

    private static Quaternionf scytheRotation(float spin) {
        return new Quaternionf().rotateY(spin).rotateX((float) Math.PI / 2.0f);
    }

    private void sliceBoomerang(ServerPlayer sp, Boomerang b, Set<UUID> hitSet,
                                float dmg, boolean applyWither) {
        double h = BLIGHT.d("boomerang.hitbox_horizontal");
        AABB box = new AABB(b.pos.x - h, b.pos.y - BLIGHT.d("boomerang.hitbox_down"), b.pos.z - h,
                b.pos.x + h, b.pos.y + BLIGHT.d("boomerang.hitbox_up"), b.pos.z + h);
        for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e) && !hitSet.contains(e.getUUID())
                        && hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            hitSet.add(e.getUUID());
            relics.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            e.hurtServer(b.level, b.level.damageSources().indirectMagic(null, sp), dmg);
            if (applyWither) {
                e.addEffect(new MobEffectInstance(MobEffects.WITHER, BLIGHT.i("boomerang.wither_ticks"), 0, false, false, true));
            } else {
                // Returning scythe pulls prey gently inward toward the caster.
                Vec3 pull = sp.position().subtract(e.position());
                if (pull.lengthSqr() > 0.01) {
                    pull = pull.normalize().scale(BLIGHT.d("boomerang.pull_strength"));
                    e.setDeltaMovement(pull.x, BLIGHT.d("boomerang.pull_lift"), pull.z);
                    e.hurtMarked = true;
                }
            }
            b.level.sendParticles(ParticleTypes.ITEM_SLIME, e.getX(), e.getY() + 0.9, e.getZ(),
                    10, 0.3, 0.45, 0.3, 0.03);
            b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                    1, 0.0, 0.0, 0.0, 0.0);
            b.level.playSound(null, e.blockPosition(), RelicboundSounds.SCYTHE_BOOMERANG,
                    SoundSource.PLAYERS, 0.45f, 1.3f);
            harvestHeal(sp, b, e.getUUID());
        }
    }

    private void shredApex(ServerPlayer sp, Boomerang b) {
        double h = BLIGHT.d("apex.radius_horizontal");
        AABB box = new AABB(b.pos.x - h, b.pos.y - BLIGHT.d("apex.radius_down"), b.pos.z - h,
                b.pos.x + h, b.pos.y + BLIGHT.d("apex.radius_up"), b.pos.z + h);
        for (LivingEntity e : b.level.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e) && !b.hitApex.contains(e.getUUID())
                        && hasLineOfSight(b.level, b.pos.add(0, 0.5, 0), e.getEyePosition()))) {
            b.hitApex.add(e.getUUID());
            relics.recordAbilityHit(sp, e, AbilityKillKind.BLIGHT_EXECUTE);
            e.hurtServer(b.level, b.level.damageSources().indirectMagic(null, sp), (float) BLIGHT.d("apex.damage"));
            b.level.sendParticles(ParticleTypes.SWEEP_ATTACK, e.getX(), e.getY() + 0.9, e.getZ(),
                    1, 0.0, 0.0, 0.0, 0.0);
            harvestHeal(sp, b, e.getUUID());
        }
    }

    /**
     * Balanced swarm sustain: 2.0f for the first unique enemy, +1.0f for every
     * additional unique enemy, hard-capped at 6.0f per throw. A 1v1 duel gets a
     * crisp 1-heart heal, not infinite swarm godmode.
     */
    private void harvestHeal(ServerPlayer sp, Boomerang b, UUID victimId) {
        if (!b.healed.add(victimId)) return;
        float amount = b.healed.size() == 1 ? (float) BLIGHT.d("harvest.first_heal") : (float) BLIGHT.d("harvest.subsequent_heal");
        amount = Math.min(amount, (float) BLIGHT.d("harvest.max_heal") - b.healedTotal);
        if (amount > 0) {
            sp.heal(amount);
            b.healedTotal += amount;
        }
    }

    private boolean blightExecute(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        float ratio = victim.getMaxHealth() <= 0 ? 1.0f : victim.getHealth() / victim.getMaxHealth();
        if (ratio > (float) BLIGHT.d("execute.threshold")) return false;
        relics.recordAbilityHit(sp, victim, AbilityKillKind.BLIGHT_EXECUTE);
        boolean landed = victim.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), (float) BLIGHT.d("execute.damage"));
        if (!landed) return false;
        sl.sendParticles(ParticleTypes.ITEM_SLIME, victim.getX(), victim.getY() + 0.9, victim.getZ(),
                18, 0.35, 0.5, 0.35, 0.04);
        sl.sendParticles(ParticleTypes.HAPPY_VILLAGER, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                10, 0.3, 0.4, 0.3, 0.02);
        sp.sendSystemMessage(Component.literal("[Blight Scythe] Harvest Execute!").withStyle(ChatFormatting.DARK_GREEN), true);
        return true;
    }

    // ------------------------------------------------------------------
    // 4) Arcanite Reaper — Arcane Crescent / Chain Tempest
    // ------------------------------------------------------------------

    private boolean reaperCrescent(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        int count = reaperCounter.getOrDefault(sp.getUUID(), 0) + 1;
        int threshold = STORM.i("crescent.base_hits", mythic);
        if (count < threshold) {
            reaperCounter.put(sp.getUUID(), count);
            return false;
        }
        reaperCounter.put(sp.getUUID(), 0);
        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0, look.z);
        if (dir.lengthSqr() < 1.0E-4) dir = new Vec3(0, 0, 1);
        dir = dir.normalize();
        Vec3 start = sp.getEyePosition().subtract(0, 0.5, 0).add(dir.scale(1.0));
        waves.add(new CrescentWave(sp.getUUID(), sl, start, dir, mythic));
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.REAPER_WAVE,
                SoundSource.PLAYERS, 0.9f, 1.1f);
        sp.sendSystemMessage(Component.literal("[Arcanite Reaper] Arcane Crescent!").withStyle(ChatFormatting.DARK_AQUA), true);
        // The wave itself deals its damage on a later tick; no direct hit landed
        // this instant, so do not touch the victim's invulnerability window.
        return false;
    }

    private void tickWaves(MinecraftServer server) {
        Iterator<CrescentWave> it = waves.iterator();
        while (it.hasNext()) {
            CrescentWave w = it.next();
            ServerPlayer owner = server.getPlayerList().getPlayer(w.owner);
            // A wave must never leak into another dimension after its caster
            // dies, logs out or portals away. Drop it before doing any work.
            if (owner == null || !owner.isAlive() || owner.level() != w.level) {
                it.remove();
                continue;
            }
            if (w.age++ >= STORM.i("crescent.wave_ticks")) {
                it.remove();
                continue;
            }
            w.pos = w.pos.add(w.dir.scale(STORM.d("crescent.wave_speed")));
            Vec3 side = new Vec3(-w.dir.z, 0, w.dir.x);
            for (int i = -STORM.i("crescent.half_width_segments"); i <= STORM.i("crescent.half_width_segments"); i++) {
                Vec3 p = w.pos.add(side.scale(i * STORM.d("crescent.segment_spacing")));
                w.level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p.x, p.y + 0.15, p.z,
                        1, 0.02, 0.02, 0.02, 0.0);
                if (i % 2 == 0) {
                    w.level.sendParticles(ParticleTypes.ELECTRIC_SPARK, p.x, p.y + 0.2, p.z,
                            1, 0.02, 0.02, 0.02, 0.0);
                }
            }
            double wh = STORM.d("crescent.hitbox_horizontal");
            AABB box = new AABB(w.pos.x - wh, w.pos.y - STORM.d("crescent.hitbox_down"), w.pos.z - wh,
                    w.pos.x + wh, w.pos.y + STORM.d("crescent.hitbox_up"), w.pos.z + wh);
            for (LivingEntity e : w.level.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e.isAlive() && !relics.isFriendly(owner, e) && !w.hit.contains(e.getUUID())
                            && hasLineOfSight(w.level, w.pos, e.getEyePosition()))) {
                Vec3 to = e.position().subtract(w.pos);
                if (to.lengthSqr() > 0.01 && Math.abs(to.dot(w.dir)) > STORM.d("crescent.along_alignment")) continue;
                w.hit.add(e.getUUID());
                // Clear the target's i-frames so the wave always lands even if
                // a melee hit or another source just touched it this tick.
                e.invulnerableTime = 0;
                relics.recordAbilityHit(owner, e, AbilityKillKind.ARCANITE_CLEAVE);
                e.hurtServer(w.level, w.level.damageSources().indirectMagic(null, owner), (float) STORM.d("crescent.damage", w.mythic));
                w.level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, e.getX(), e.getY() + 1.0, e.getZ(),
                        6, 0.25, 0.35, 0.25, 0.02);
            }
        }
    }

    private void chainTempest(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        LivingEntity primary = findAimTarget(sp, STORM.d("tempest.aim_range"), STORM.d("tempest.aim_cone"));
        if (primary == null) primary = nearestEnemy(sp, sl, sp.position(), STORM.d("tempest.fallback_radius"), null);
        if (primary == null
                || !hasLineOfSight(sl, sp.getEyePosition(), primary.getEyePosition())) {
            sp.sendSystemMessage(Component.literal("[Arcanite Reaper] No target for Chain Tempest.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        if (!relics.tryAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, STORM.i("ability2_cooldown_seconds", mythic))) return;

        int maxTargets = STORM.i("tempest.max_targets", mythic);
        Set<UUID> hit = new HashSet<>();
        LivingEntity current = primary;
        Vec3 previous = sp.getEyePosition();
        for (int i = 0; i < maxTargets && current != null; i++) {
            if (!hasLineOfSight(sl, previous, current.getEyePosition())) break;
            hit.add(current.getUUID());
            relics.recordAbilityHit(sp, current,
                    i > 0 ? AbilityKillKind.ARCANITE_BOUNCE : AbilityKillKind.ARCANITE_CLEAVE);
            current.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), (float) STORM.d("tempest.damage", mythic));
            current.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, STORM.i("tempest.slowness_ticks"), 0, false, false, true));
            beam(sl, previous, current.getBoundingBox().getCenter(), ParticleTypes.ELECTRIC_SPARK, ParticleTypes.SOUL);
            sl.sendParticles(ParticleTypes.ELECTRIC_SPARK,
                    current.getX(), current.getY() + 1.0, current.getZ(), 12, 0.3, 0.4, 0.3, 0.08);
            sl.playSound(null, current.blockPosition(), RelicboundSounds.REAPER_CHAIN,
                    SoundSource.PLAYERS, 0.65f, 1.0f + i * 0.08f);
            previous = current.getBoundingBox().getCenter();
            current = nearestEnemy(sp, sl, previous, STORM.d("tempest.chain_radius"), hit);
        }
        if (hit.isEmpty()) {
            // A blocked line of sight used to spend the full cooldown for zero
            // hits. Refund it completely so the player can retry immediately.
            relics.refundAbility(sp, RelicType.STORMCALLER_AXE.ability2CooldownKey, 1.0);
            sp.sendSystemMessage(Component.literal("[Arcanite Reaper] Chain Tempest found no clear path.")
                    .withStyle(ChatFormatting.GRAY), true);
            return;
        }
        sp.sendSystemMessage(Component.literal("[Arcanite Reaper] Chain Tempest — " + hit.size() + " struck!")
                .withStyle(ChatFormatting.DARK_AQUA), true);
    }

    // ------------------------------------------------------------------
    // 5) Blackhand — Molten Vault / Seismic Crater Slam / Cinder Brand
    // ------------------------------------------------------------------

    private void moltenVault(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        if (!relics.tryAbility(sp, RelicType.BLOODFANG_MACE.ability2CooldownKey, BLOODFANG.i("ability2_cooldown_seconds", mythic))) return;
        GrimExemption.grant(sp);

        Vec3 look = sp.getLookAngle();
        sp.setDeltaMovement(look.x * BLOODFANG.d("vault.jump_forward"), BLOODFANG.d("vault.jump_up", mythic), look.z * BLOODFANG.d("vault.jump_forward"));
        sp.hurtMarked = true;
        sp.resetFallDistance();
        sp.addEffect(new MobEffectInstance(MobEffects.FIRE_RESISTANCE, BLOODFANG.i("vault.fire_resistance_ticks"), 0, true, false, true));
        long tick = serverTick(sl);
        vaults.put(sp.getUUID(), new VaultState(sl, tick + BLOODFANG.i("vault.armed_ticks")));
        relics.watchCeilingBonk(sp, tick);
        // Landing protection survives even if the slam triggers mid-air on a hit.
        // It lives in its own map so a later Whisperwind zip (or its cleanup)
        // can never revoke the vault immunity, and vice versa.
        vaultFallImmunity.put(sp.getUUID(), tick + BLOODFANG.i("vault.fall_immunity_ticks"));

        for (int deg = 0; deg < 360; deg += 15) {
            double rad = Math.toRadians(deg);
            sl.sendParticles(ParticleTypes.FLAME,
                    sp.getX() + Math.cos(rad) * 2.0, sp.getY() + 0.15, sp.getZ() + Math.sin(rad) * 2.0,
                    2, 0.05, 0.08, 0.05, 0.02);
            sl.sendParticles(ParticleTypes.LAVA,
                    sp.getX() + Math.cos(rad) * 1.4, sp.getY() + 0.1, sp.getZ() + Math.sin(rad) * 1.4,
                    1, 0.05, 0.05, 0.05, 0.0);
        }
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.BLACKHAND_VAULT,
                SoundSource.PLAYERS, 1.0f, 1.0f);
        sp.sendSystemMessage(Component.literal("[Blackhand] Molten Vault — slam on landing!").withStyle(ChatFormatting.GOLD), true);
    }

    private void tickVaults(MinecraftServer server) {
        Iterator<Map.Entry<UUID, VaultState>> it = vaults.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, VaultState> entry = it.next();
            VaultState v = entry.getValue();
            ServerPlayer sp = server.getPlayerList().getPlayer(entry.getKey());
            ServerLevel sl = sp == null ? null : (ServerLevel) sp.level();
            if (sp == null || sl == null || sp.isDeadOrDying() || sl.getGameTime() > v.armedUntil) {
                it.remove();
                continue;
            }
            // Swapping dimensions or weapons cancels the vault (and its fall
            // immunity) immediately, so the state can never go stale.
            if (sl != v.level || !isBlackhand(sp.getMainHandItem())) {
                it.remove();
                vaultFallImmunity.remove(sp.getUUID());
                continue;
            }
            if (!sp.onGround()) {
                v.leftGround = true;
                v.airTicks++;
            } else if (v.leftGround && v.airTicks >= BLOODFANG.i("vault.min_air_ticks")) {
                slam(sp, sl, isMythic(sp));
                it.remove();
            }
        }
    }

    private boolean slam(ServerPlayer sp, ServerLevel sl, boolean mythic) {
        double radius = BLOODFANG.d("slam.radius", mythic);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.BLACKHAND_SLAM, SoundSource.PLAYERS, 1.3f, 0.85f);
        sl.playSound(null, sp.blockPosition(), SoundEvents.MACE_SMASH_GROUND_HEAVY, SoundSource.PLAYERS, 1.2f, 0.8f);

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

        AABB box = sp.getBoundingBox().inflate(radius, BLOODFANG.d("slam.vertical_inflate"), radius);
        boolean anyLanded = false;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e)
                        && hasLineOfSight(sl, sp.getEyePosition(), e.getEyePosition()))) {
            Vec3 diff = e.position().subtract(sp.position());
            Vec3 push = (diff.lengthSqr() > 0.01 ? diff.normalize() : new Vec3(0, 0, 1)).scale(BLOODFANG.d("slam.push_strength"));
            e.setDeltaMovement(push.x, BLOODFANG.d("slam.push_lift"), push.z);
            e.hurtMarked = true;
            relics.recordAbilityHit(sp, e, AbilityKillKind.BLACKHAND_SLAM);
            anyLanded |= e.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), (float) BLOODFANG.d("slam.damage", mythic));
            e.setRemainingFireTicks(Math.max(e.getRemainingFireTicks(), BLOODFANG.i("slam.fire_ticks")));
            sl.sendParticles(ParticleTypes.LAVA, e.getX(), e.getY() + 0.6, e.getZ(),
                    4, 0.2, 0.25, 0.2, 0.0);
        }
        relics.spawnFissure(sp, sl, BLOODFANG.i("slam.fissure_length"));
        sp.sendSystemMessage(Component.literal("[Blackhand] Seismic Crater Slam!").withStyle(ChatFormatting.GOLD), true);
        return anyLanded;
    }

    private boolean blackhandSlamOnHit(ServerPlayer sp, ServerLevel sl) {
        VaultState v = vaults.get(sp.getUUID());
        if (v == null || sl.getGameTime() > v.armedUntil) return false;
        if (v.level != sl || !isBlackhand(sp.getMainHandItem())) {
            vaults.remove(sp.getUUID());
            vaultFallImmunity.remove(sp.getUUID());
            return false;
        }
        if (sp.onGround() || v.airTicks < BLOODFANG.i("slam.hit_on_hit_min_air_ticks")) return false;
        boolean landed = slam(sp, sl, isMythic(sp));
        vaults.remove(sp.getUUID());
        return landed;
    }

    private static boolean isBlackhand(ItemStack stack) {
        return stack != null && (stack.is(RelicboundItems.BLOODFANG_MACE)
                || stack.is(RelicboundItems.MYTHIC_BLACKHAND));
    }

    // ------------------------------------------------------------------
    // 6) Soulreaper Bow — Soul Mark / Ricochet / Soul Piercer
    // ------------------------------------------------------------------

    void onBowProjectileHit(ServerPlayer shooter, LivingEntity victim, AbstractArrow arrow) {
        if (shooter == null || ProgressionGuard.isActionLocked(shooter)) return;
        if (arrow == null) return;
        ItemStack firedWeapon = arrow.getWeaponItem();
        // Only the Soulreaper itself may apply Soul Mark / Ricochet. Without this
        // check a vanilla Power V bow held in the main hand while a Soulreaper
        // sits in the offhand would trigger the whole bow kit.
        if (firedWeapon == null
                || (!firedWeapon.is(RelicboundItems.SOULREAPER_BOW)
                && !firedWeapon.is(RelicboundItems.MYTHIC_SOULREAPER_BOW))) {
            return;
        }
        if (!relics.canUseRelic(shooter)) return;
        if (relics.isFriendly(shooter, victim)) return;
        ServerLevel sl = (ServerLevel) shooter.level();
        long now = System.currentTimeMillis();
        boolean alreadyMarked = relics.isSoulMarked(victim.getUUID());

        relics.markSoul(victim.getUUID(), now + (long) SOULREAPER.i("mark.duration_millis"));
        victim.addEffect(new MobEffectInstance(MobEffects.GLOWING, SOULREAPER.i("mark.glowing_ticks"), 0, false, false, true));
        victim.addEffect(new MobEffectInstance(MobEffects.WITHER, SOULREAPER.i("mark.wither_ticks"), 0, false, false, true));
        if (!alreadyMarked) return;

        boolean mythic = firedWeapon.is(RelicboundItems.MYTHIC_SOULREAPER_BOW);
        victim.invulnerableTime = 0;
        victim.hurtServer(sl, sl.damageSources().indirectMagic(null, shooter), (float) SOULREAPER.d("mark.burst_damage", mythic));
        Vec3 push = victim.position().subtract(shooter.position());
        if (push.lengthSqr() > 0.01) {
            push = push.normalize().scale(SOULREAPER.d("mark.push_strength"));
            victim.setDeltaMovement(push.x, SOULREAPER.d("mark.push_lift"), push.z);
            victim.hurtMarked = true;
        }
        sl.sendParticles(ParticleTypes.SOUL, victim.getX(), victim.getY() + 1.0, victim.getZ(),
                10, 0.3, 0.4, 0.3, 0.02);
        sl.playSound(null, victim.blockPosition(), SoundEvents.SOUL_ESCAPE.value(),
                SoundSource.PLAYERS, 0.7f, 0.8f);

        LivingEntity bounce = nearestEnemy(shooter, sl, victim.position(), SOULREAPER.d("mark.bounce_radius"),
                Set.of(victim.getUUID(), shooter.getUUID()));
        if (bounce != null) {
            bounce.hurtServer(sl, sl.damageSources().indirectMagic(null, shooter), (float) SOULREAPER.d("mark.bounce_damage", mythic));
            beam(sl, victim.getBoundingBox().getCenter(), bounce.getBoundingBox().getCenter(),
                    ParticleTypes.SOUL, ParticleTypes.SOUL);
            sl.sendParticles(ParticleTypes.SOUL, bounce.getX(), bounce.getY() + 1.0, bounce.getZ(),
                    8, 0.25, 0.35, 0.25, 0.02);
        }
    }

    private void soulPiercer(ServerPlayer sp, ServerLevel sl) {
        if (!isBow(sp)) return;
        boolean mythic = isMythicBow(sp);
        ItemStack bow = activeBow(sp);
        boolean infinity = hasInfinity(bow);
        if (!sp.isCreative() && !infinity && relics.countArrows(sp) < SOULREAPER.i("piercer.arrow_cost")) {
            sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer needs 1 arrow.")
                    .withStyle(ChatFormatting.RED), true);
            return;
        }
        if (!relics.tryAbility(sp, RelicType.SOULREAPER_BOW.ability2CooldownKey, SOULREAPER.i("ability2_cooldown_seconds", mythic))) return;
        if (!sp.isCreative() && !infinity) relics.consumeArrows(sp, SOULREAPER.i("piercer.arrow_cost"));

        Vec3 start = sp.getEyePosition();
        Vec3 dir = sp.getLookAngle().normalize();
        // Soul Piercer is an unholy cero: it punches through blocks, walls,
        // terrain, doors, fences and enemies for its full configured range.
        double dist = SOULREAPER.d("piercer.range", mythic);
        Vec3 end = start.add(dir.scale(dist));
        Vec3 beamStart = start.add(dir.scale(1.2));

        boolean ginrei = hasGinreiKojakuReskin(sp.getMainHandItem());
        spawnCeroBeam(sp, sl, start, dir, dist, mythic, ginrei);
        sl.sendParticles(ParticleTypes.SONIC_BOOM,
                beamStart.x + dir.x * 1.5, beamStart.y + dir.y * 1.5, beamStart.z + dir.z * 1.5,
                1, 0.0, 0.0, 0.0, 0.0);
        ceroShockwaveRings(sl, beamStart, dir, (float) end.distanceTo(beamStart), mythic, ginrei);
        sl.playSound(null, sp.blockPosition(), RelicboundSounds.SOUL_PIERCER,
                SoundSource.PLAYERS, 1.2f, 0.75f);

        Set<UUID> hit = new HashSet<>();
        int sonicBooms = 0;
        double piercerStep = Math.max(0.05, SOULREAPER.d("piercer.step"));
        int steps = Math.max(1, Math.min(MAX_STEP_ITERATIONS, (int) Math.ceil(dist / piercerStep)));
        for (int i = 0; i <= steps; i++) {
            Vec3 p = start.lerp(end, i / (double) steps);
            double ph = SOULREAPER.d("piercer.hitbox_horizontal");
            AABB box = new AABB(p.x - ph, p.y - SOULREAPER.d("piercer.hitbox_down"), p.z - ph,
                    p.x + ph, p.y + SOULREAPER.d("piercer.hitbox_up"), p.z + ph);
            for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                    e -> e.isAlive() && !relics.isFriendly(sp, e) && !hit.contains(e.getUUID()))) {
                hit.add(e.getUUID());
                boolean hadMark = relics.isSoulMarked(e.getUUID());
                if (hadMark) relics.clearSoulMark(e.getUUID());

                // One combined damage packet: the arrow/beam i-frames must not
                // swallow the mark detonation (or vice versa).
                float total = (float) SOULREAPER.d("piercer.damage", mythic)
                        + (hadMark ? (float) SOULREAPER.d("piercer.mark_bonus", mythic) : 0.0f);
                e.invulnerableTime = 0;
                if (e instanceof ServerPlayer vp) {
                    boolean wallbang = sl.clip(new ClipContext(start, vp.getEyePosition(),
                            ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp))
                            .getType() == HitResult.Type.BLOCK;
                    relics.recordAbilityHit(sp, vp, wallbang
                            ? AbilityKillKind.SOUL_PIERCER_WALLBANG : AbilityKillKind.SOUL_PIERCER);
                }
                boolean landed = e.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), total);
                sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, e.getX(), e.getY() + 1.0, e.getZ(),
                        10, 0.3, 0.4, 0.3, 0.02);
                if (sonicBooms < 8) {
                    sl.sendParticles(ParticleTypes.SONIC_BOOM, e.getX(), e.getY() + 1.0, e.getZ(),
                            1, 0.0, 0.0, 0.0, 0.0);
                    sonicBooms++;
                }
                if (landed && hadMark) {
                    sl.sendParticles(ParticleTypes.SOUL, e.getX(), e.getY() + 1.0, e.getZ(),
                            18, 0.35, 0.5, 0.35, 0.03);
                    if (mythic) {
                        AABB splash = e.getBoundingBox().inflate(SOULREAPER.d("piercer.splash_radius"));
                        for (LivingEntity s : sl.getEntitiesOfClass(LivingEntity.class, splash,
                                s -> s.isAlive() && s != e && !relics.isFriendly(sp, s))) {
                            s.invulnerableTime = 0;
                            relics.recordAbilityHit(sp, s, AbilityKillKind.SOUL_PIERCER);
                            s.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), (float) SOULREAPER.d("piercer.splash_damage"));
                        }
                        sl.sendParticles(ParticleTypes.SOUL_FIRE_FLAME,
                                e.getX(), e.getY() + 0.8, e.getZ(), 20, 1.5, 0.5, 1.5, 0.05);
                    }
                }
            }
        }
        sp.sendSystemMessage(Component.literal("[Soulreaper] Soul Piercer!").withStyle(ChatFormatting.LIGHT_PURPLE), true);
    }

    /**
     * Spawns the paired thick display-model cero beam (bright sea-lantern core
     * inside a coloured glass sheath). Both displays are registered through
     * {@link #spawnDisplay} and tracked in {@link #ceroBeams} so they are
     * discarded on expiry, death, disconnect and server stop.
     */
    private void spawnCeroBeam(ServerPlayer sp, ServerLevel sl, Vec3 start, Vec3 dir,
                               double dist, boolean mythic, boolean ginrei) {
        Vec3 beamStart = start.add(dir.scale(1.2));
        Vec3 end = start.add(dir.scale(dist));
        float beamLen = (float) end.distanceTo(beamStart);
        if (beamLen < 0.1f) return;
        Vec3 axis = dir.normalize();
        Vec3 center = beamStart.add(axis.scale(beamLen / 2.0f));
        float coreW = mythic ? 0.86f : 0.68f;
        float sheathW = mythic ? 1.90f : 1.55f;

        ItemStack coreItem = ginrei
                ? new ItemStack(Items.CONCRETE.lightBlue())
                : new ItemStack(Items.SEA_LANTERN);
        ItemStack sheathItem = ginrei
                ? new ItemStack(Items.STAINED_GLASS.cyan())
                : new ItemStack(mythic ? Items.STAINED_GLASS.magenta() : Items.STAINED_GLASS.cyan());
        Display.ItemDisplay core = spawnDisplay(sl, sp.getUUID(),
                coreItem, center, 1.0f,
                new Quaternionf().rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), vec(axis)),
                ItemDisplayContext.NONE);
        Display.ItemDisplay sheath = spawnDisplay(sl, sp.getUUID(),
                sheathItem, center, 1.0f,
                new Quaternionf().rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), vec(axis)),
                ItemDisplayContext.NONE);

        configureCeroDisplay(core, 2.4f);
        configureCeroDisplay(sheath, 3.4f);
        applyCeroTransform(core, axis, center, coreW * 1.2f, beamLen, 0.0f);
        applyCeroTransform(sheath, axis, center, sheathW * 1.2f, beamLen, 0.0f);
        ceroBeams.add(new CeroBeam(sp.getUUID(), sl, core, sheath, beamStart, axis,
                beamLen, coreW, sheathW, mythic, ginrei));
    }

    private void configureCeroDisplay(Display.ItemDisplay display, float viewRange) {
        display.setBrightnessOverride(Brightness.FULL_BRIGHT);
        display.setViewRange(viewRange);
        display.setBillboardConstraints(Display.BillboardConstraints.FIXED);
        // Smooth 1-tick transformation interpolation keeps the flare/taper
        // animation fluid instead of snapping between widths.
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
            if (b.core.isRemoved() || b.sheath.isRemoved()) {
                it.remove();
                discard(b.core);
                discard(b.sheath);
                continue;
            }
            if (b.age > CeroBeam.LIFETIME_TICKS) {
                it.remove();
                discard(b.core);
                discard(b.sheath);
                continue;
            }
            b.age++;
            Vec3 center = b.start.add(b.dir.scale(b.length / 2.0f));
            float width = ceroWidthFactor(b.age);
            float twist = b.age * 0.45f;
            // Opposite twist on core and sheath gives a braided, animated cero.
            applyCeroTransform(b.core, b.dir, center, b.coreW * width, b.length, -twist);
            applyCeroTransform(b.sheath, b.dir, center, b.sheathW * width, b.length, twist * 3.0f);
            spawnCeroHelix(b);
        }
    }

    /** Double-helix soul/flame spiral wrapping the whole beam for its lifetime. */
    private void spawnCeroHelix(CeroBeam b) {
        Vec3 u = perpendicular(b.dir);
        Vec3 v = b.dir.cross(u);
        if (v.lengthSqr() > 1.0E-6) v = v.normalize();
        float radius = b.sheathW * 0.5f + 0.2f;
        int samples = Math.min(28, Math.max(6, (int) (b.length / 1.1)));
        double phase = b.age * 0.55;
        ParticleOptions secondary = b.mythic && !b.ginrei
                ? PowerParticleOption.create(ParticleTypes.DRAGON_BREATH, 1.0f)
                : ParticleTypes.END_ROD;
        for (int i = 0; i <= samples; i++) {
            double t = i / (double) samples;
            Vec3 c = b.start.add(b.dir.scale(t * b.length));
            double a = phase + t * b.length * 0.85;
            Vec3 off = u.scale(Math.cos(a) * radius).add(v.scale(Math.sin(a) * radius));
            Vec3 p1 = c.add(off);
            Vec3 p2 = c.subtract(off);
            b.level.sendParticles(ParticleTypes.SOUL_FIRE_FLAME, p1.x, p1.y, p1.z, 1, 0.0, 0.0, 0.0, 0.0);
            b.level.sendParticles(secondary, p2.x, p2.y, p2.z, 1, 0.0, 0.0, 0.0, 0.0);
        }
    }

    /** Circular dust shockwave rings orthogonal to the beam, every ~3.5 blocks. */
    private void ceroShockwaveRings(ServerLevel sl, Vec3 beamStart, Vec3 dir, float length,
                                    boolean mythic, boolean ginrei) {
        Vec3 u = perpendicular(dir);
        Vec3 v = dir.cross(u);
        if (v.lengthSqr() > 1.0E-6) v = v.normalize();
        int colour = ginrei ? 0x7EF0FF : (mythic ? 0xFF3BE6 : 0x49E7FF);
        DustParticleOptions dust = new DustParticleOptions(colour, 1.15f);
        for (double d = 3.5; d < length; d += 3.5) {
            Vec3 c = beamStart.add(dir.scale(d));
            for (int deg = 0; deg < 360; deg += 18) {
                double rad = Math.toRadians(deg);
                Vec3 off = u.scale(Math.cos(rad)).add(v.scale(Math.sin(rad))).scale(0.55);
                Vec3 p = c.add(off);
                sl.sendParticles(dust, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            }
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

    // ------------------------------------------------------------------
    // 7) Dawnbreaker — Solar Smite / 4th-Hit Wave / Consecrated Sanctuary
    // ------------------------------------------------------------------

    private boolean dawnbreakerMelee(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        boolean smite = relics.applySolarSmite(sp, sl, victim);
        int count = dawnCounter.getOrDefault(sp.getUUID(), 0) + 1;
        if (count >= DAWN.i("melee.wave_every_hits")) {
            dawnCounter.put(sp.getUUID(), 0);
            boolean waveLanded = slashWave(sp, sl);
            return smite || waveLanded;
        }
        dawnCounter.put(sp.getUUID(), count);
        return smite;
    }

    private boolean slashWave(ServerPlayer sp, ServerLevel sl) {
        Vec3 look = sp.getLookAngle();
        Vec3 dir = new Vec3(look.x, 0, look.z);
        if (dir.lengthSqr() < 1.0E-4) dir = new Vec3(0, 0, 1);
        dir = dir.normalize();
        double waveStep = Math.max(0.05, DAWN.d("wave.step"));
        int iterations = 0;
        for (double d = DAWN.d("wave.start");
             d <= DAWN.d("wave.range") && iterations++ < MAX_STEP_ITERATIONS;
             d += waveStep) {
            Vec3 p = sp.position().add(dir.scale(d));
            sl.sendParticles(ParticleTypes.END_ROD, p.x, p.y + 1.0, p.z, 2, 0.06, 0.15, 0.06, 0.01);
        }
        AABB box = sp.getBoundingBox().expandTowards(dir.scale(DAWN.d("wave.range")))
                .inflate(DAWN.d("wave.hitbox_inflate_horizontal"), DAWN.d("wave.hitbox_inflate_vertical"),
                        DAWN.d("wave.hitbox_inflate_horizontal"));
        boolean anyLanded = false;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e)
                        && hasLineOfSight(sl, sp.getEyePosition(), e.getEyePosition()))) {
            Vec3 to = e.position().subtract(sp.position());
            if (to.lengthSqr() > 0.01 && dir.dot(to.normalize()) < DAWN.d("wave.alignment")) continue;
            relics.recordAbilityHit(sp, e, AbilityKillKind.DAWNBREAKER_SANCTUARY);
            anyLanded |= e.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), (float) DAWN.d("wave.damage"));
            sl.sendParticles(ParticleTypes.END_ROD, e.getX(), e.getY() + 1.0, e.getZ(),
                    10, 0.3, 0.4, 0.3, 0.02);
        }
        sl.playSound(null, sp.blockPosition(), SoundEvents.BEACON_POWER_SELECT,
                SoundSource.PLAYERS, 0.7f, 1.5f);
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Radiant Slash Wave!").withStyle(ChatFormatting.GOLD), true);
        return anyLanded;
    }

    private void consecratedSanctuary(ServerPlayer sp, ServerLevel sl) {
        boolean mythic = isMythic(sp);
        int cooldown = dawnInt(mythic ? "mythic_ability2_cooldown_seconds" : "ability2_cooldown_seconds", 14);
        if (!relics.tryAbility(sp, RelicType.DAWNBREAKER.ability2CooldownKey, cooldown)) return;
        Sanctuary old = sanctuaries.remove(sp.getUUID());
        if (old != null) discard(old.display);

        Vec3 center = sp.position();
        Quaternionf planted = new Quaternionf().rotateX((float) Math.PI);
        Display.ItemDisplay display = spawnDisplay(sl, sp.getUUID(), new ItemStack(RelicboundItems.DAWNBREAKER),
                center.add(0, 1.2, 0), 1.5f, planted);
        long gt = sl.getGameTime();
        sanctuaries.put(sp.getUUID(), new Sanctuary(sp.getUUID(), sl, display, center,
                gt + DAWN.i("sanctuary.duration_ticks"), gt + DAWN.i("sanctuary.pulse_interval_ticks")));

        // PvP buff: the cast itself is a 2s snare pulse for every hostile
        // target already inside the tether zone.
        int snareTicks = dawnInt("sanctuary.snare_ticks", 40);
        int snareAmplifier = dawnInt("sanctuary.snare_amplifier", 1);
        double radius = DAWN.d("sanctuary.radius");
        AABB snareBox = new AABB(center.x - radius, center.y - DAWN.d("sanctuary.box_down"), center.z - radius,
                center.x + radius, center.y + DAWN.d("sanctuary.box_up"), center.z + radius);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, snareBox,
                e -> e.isAlive() && e != sp && !relics.isFriendly(sp, e)
                        && (e instanceof Player || e instanceof Enemy))) {
            e.addEffect(new MobEffectInstance(MobEffects.SLOWNESS, snareTicks, snareAmplifier, false, true));
            relics.recordAbilityHit(sp, e, AbilityKillKind.DAWNBREAKER_SANCTUARY);
        }
        // Clean golden perimeter so the tether zone is readable at a glance.
        for (int deg = 0; deg < 360; deg += 10) {
            double rad = Math.toRadians(deg);
            sl.sendParticles(ParticleTypes.END_ROD,
                    center.x + Math.cos(rad) * radius, center.y + 0.15,
                    center.z + Math.sin(rad) * radius, 1, 0.01, 0.02, 0.01, 0.0);
        }

        sl.playSound(null, sp.blockPosition(), RelicboundSounds.DAWNBREAKER_SANCTUARY,
                SoundSource.PLAYERS, 1.1f, 1.0f);
        sp.sendSystemMessage(Component.literal("[Dawnbreaker] Consecrated Sanctuary (6s)!").withStyle(ChatFormatting.GOLD), true);
    }

    /**
     * Reads a Dawnbreaker tuning int with an explicit shipped default, so an
     * older/partial server override can never crash the ability.
     */
    private static int dawnInt(String key, int fallback) {
        try {
            return DAWN.i(key);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    private void tickSanctuaries(MinecraftServer server) {
        Iterator<Map.Entry<UUID, Sanctuary>> it = sanctuaries.entrySet().iterator();
        while (it.hasNext()) {
            Sanctuary sz = it.next().getValue();
            ServerPlayer owner = server.getPlayerList().getPlayer(sz.owner);
            if (owner == null || owner.isDeadOrDying() || sz.display.isRemoved()
                    || owner.level() != sz.level
                    || sz.level.getGameTime() > sz.expiry) {
                discard(sz.display);
                it.remove();
                continue;
            }
            if (sz.level.getGameTime() < sz.nextPulse) continue;
            sz.nextPulse = sz.level.getGameTime() + DAWN.i("sanctuary.pulse_interval_ticks");

            // Vertical golden sky-beam pillar.
            for (double y = 0; y <= 14; y += 0.5) {
                sz.level.sendParticles(ParticleTypes.END_ROD,
                        sz.center.x, sz.center.y + y, sz.center.z, 1, 0.03, 0.02, 0.03, 0.0);
            }
            for (int deg = 0; deg < 360; deg += 18) {
                double rad = Math.toRadians(deg);
                sz.level.sendParticles(ParticleTypes.END_ROD,
                        sz.center.x + Math.cos(rad) * 5.5, sz.center.y + 0.35,
                        sz.center.z + Math.sin(rad) * 5.5, 1, 0.02, 0.05, 0.02, 0.01);
            }

            double sr = DAWN.d("sanctuary.radius");
            AABB box = new AABB(sz.center.x - sr, sz.center.y - DAWN.d("sanctuary.box_down"), sz.center.z - sr,
                    sz.center.x + sr, sz.center.y + DAWN.d("sanctuary.box_up"), sz.center.z + sr);
            for (LivingEntity e : sz.level.getEntitiesOfClass(LivingEntity.class, box, LivingEntity::isAlive)) {
                if (e instanceof Player p) {
                    if (relics.isFriendly(owner, p)) {
                        p.removeEffect(MobEffects.WITHER);
                        p.removeEffect(MobEffects.POISON);
                        p.removeEffect(MobEffects.BLINDNESS);
                        p.removeEffect(MobEffects.DARKNESS);
                        p.addEffect(new MobEffectInstance(MobEffects.REGENERATION, DAWN.i("sanctuary.buff_ticks"), 0, true, false, true));
                        p.addEffect(new MobEffectInstance(MobEffects.ABSORPTION, DAWN.i("sanctuary.buff_ticks"), 0, true, false, true));
                        p.addEffect(new MobEffectInstance(MobEffects.STRENGTH, DAWN.i("sanctuary.buff_ticks"), 0, true, false, true));
                    } else {
                        p.addEffect(new MobEffectInstance(MobEffects.WEAKNESS, DAWN.i("sanctuary.buff_ticks"), 0, true, false, true));
                        p.addEffect(new MobEffectInstance(MobEffects.GLOWING, DAWN.i("sanctuary.buff_ticks"), 0, true, false, true));
                    }
                } else if (e instanceof Enemy) {
                    relics.recordAbilityHit(owner, e, AbilityKillKind.DAWNBREAKER_SANCTUARY);
                    e.hurtServer(sz.level, sz.level.damageSources().indirectMagic(null, owner), (float) DAWN.d("sanctuary.enemy_damage"));
                    e.setRemainingFireTicks(Math.max(e.getRemainingFireTicks(), DAWN.i("sanctuary.enemy_fire_ticks")));
                    e.addEffect(new MobEffectInstance(MobEffects.BLINDNESS, DAWN.i("sanctuary.enemy_blindness_ticks"), 0, false, false, true));
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Melee dispatcher (called before vanilla resolves the swing)
    // ------------------------------------------------------------------

    boolean onMeleeAttack(ServerPlayer sp, ServerLevel sl, LivingEntity victim) {
        if (sp.isDeadOrDying() || sp.isSpectator()) return false;
        // Defensive mirror of the RelicManager gate: a half-charged spam click
        // must never fire a melee passive.
        if (sp.getAttackStrengthScale(0.5f) < (float) GLOBAL.d("melee_attack_strength_gate")) return false;
        RelicType rt = relics.getRelicType(sp.getMainHandItem());
        if (rt == null) return false;
        boolean mythic = isMythic(sp);
        return switch (rt) {
            case PHANTOM_BLADE -> phantomBackstab(sp, sl, victim, mythic);
            case WHISPERWIND -> whisperwindSlipstream(sp, sl, victim);
            case BLIGHT_SCYTHE -> blightExecute(sp, sl, victim);
            case STORMCALLER_AXE -> reaperCrescent(sp, sl, mythic);
            case BLOODFANG_MACE -> blackhandSlamOnHit(sp, sl);
            case DAWNBREAKER -> dawnbreakerMelee(sp, sl, victim);
            default -> false;
        };
    }

    // ------------------------------------------------------------------
    // Per-tick, cleanup, lifecycle
    // ------------------------------------------------------------------

    void tick(MinecraftServer server) {
        ticking = true;
        try {
            // Drain queued deaths/disconnects BEFORE creating any iterator.
            // A synchronous death event may have fired while the previous tick
            // was walking javelins/waves/etc; mutating those maps from the
            // event would throw ConcurrentModificationException.
            drainPendingCleanup();

            // Prune any display that vanished on its own.
            Iterator<Display.ItemDisplay> dit = displays.iterator();
            while (dit.hasNext()) {
                Display.ItemDisplay d = dit.next();
                if (d.isRemoved() || !d.isAlive()) {
                    dit.remove();
                    displayOwners.remove(d);
                    activeDisplayIds.remove(d.getUUID());
                }
            }
            tickJavelins();
            tickZips();
            tickBoomerangs();
            tickCeroBeams();
            tickWaves(server);
            tickSanctuaries(server);
            tickVaults(server);

            long now = System.currentTimeMillis();
            primedBackstab.entrySet().removeIf(e -> now > e.getValue());
            slipstreamCooldown.entrySet().removeIf(e -> now > e.getValue());
            long gt = server.getTickCount();
            zipFallImmunity.entrySet().removeIf(e -> gt > e.getValue());
            vaultFallImmunity.entrySet().removeIf(e -> gt > e.getValue());
        } finally {
            ticking = false;
        }
    }

    void onPlayerDeath(ServerPlayer sp) {
        // Death can fire from inside a wave/fissure damage tick. Queue instead
        // of touching the live collections; tick() drains this first.
        pendingDeathCleanup.add(sp.getUUID());
    }

    void clearPlayer(UUID uuid) {
        if (uuid == null) return;
        if (ticking) {
            pendingExitCleanup.add(uuid);
        } else {
            cleanupOnDisconnect(uuid);
        }
    }

    private void drainPendingCleanup() {
        if (!pendingDeathCleanup.isEmpty()) {
            for (UUID uuid : new ArrayList<>(pendingDeathCleanup)) {
                if (pendingDeathCleanup.remove(uuid)) {
                    cleanupOnDeath(uuid);
                }
            }
        }
        if (!pendingExitCleanup.isEmpty()) {
            for (UUID uuid : new ArrayList<>(pendingExitCleanup)) {
                if (pendingExitCleanup.remove(uuid)) {
                    cleanupOnDisconnect(uuid);
                }
            }
        }
    }

    /** Death cleanup: counters deliberately survive death (see reaperCounter). */
    private void cleanupOnDeath(UUID uuid) {
        primedBackstab.remove(uuid);
        zipFallImmunity.remove(uuid);
        vaultFallImmunity.remove(uuid);
        activeZips.remove(uuid);
        vaults.remove(uuid);
        Javelin j = javelins.remove(uuid);
        if (j != null) discard(j.display);
        Boomerang b = boomerangs.remove(uuid);
        if (b != null) discard(b.display);
        Sanctuary s = sanctuaries.remove(uuid);
        if (s != null) discard(s.display);
        discardOwnerCeroBeams(uuid);
        waves.removeIf(w -> w.owner.equals(uuid));
        discardOwnerDisplays(uuid);
    }

    /** Full disconnect cleanup, including the melee hit counters. */
    private void cleanupOnDisconnect(UUID uuid) {
        primedBackstab.remove(uuid);
        slipstreamCooldown.remove(uuid);
        zipFallImmunity.remove(uuid);
        vaultFallImmunity.remove(uuid);
        activeZips.remove(uuid);
        vaults.remove(uuid);
        reaperCounter.remove(uuid);
        dawnCounter.remove(uuid);
        Javelin j = javelins.remove(uuid);
        if (j != null) discard(j.display);
        Boomerang b = boomerangs.remove(uuid);
        if (b != null) discard(b.display);
        Sanctuary s = sanctuaries.remove(uuid);
        if (s != null) discard(s.display);
        discardOwnerCeroBeams(uuid);
        waves.removeIf(w -> w.owner.equals(uuid));
        discardOwnerDisplays(uuid);
    }

    /** Discards every active VFX display. Called on SERVER_STOPPING. */
    void cleanupAll(MinecraftServer server) {
        for (CeroBeam b : ceroBeams) {
            discard(b.core);
            discard(b.sheath);
        }
        ceroBeams.clear();
        for (Display.ItemDisplay d : new ArrayList<>(displays)) {
            if (!d.isRemoved()) d.discard();
        }
        displays.clear();
        displayOwners.clear();
        activeDisplayIds.clear();
        javelins.clear();
        boomerangs.clear();
        sanctuaries.clear();
        waves.clear();
        vaults.clear();
        activeZips.clear();
        zipFallImmunity.clear();
        vaultFallImmunity.clear();
        pendingDeathCleanup.clear();
        pendingExitCleanup.clear();
        primedBackstab.clear();
        slipstreamCooldown.clear();
        reaperCounter.clear();
        dawnCounter.clear();
    }

    /**
     * Sweeps orphaned VFX displays after a world/chunk load or an integrated
     * server reload. Only displays this engine spawned in the current session
     * are allowed to exist; anything else tagged with the VFX tag is removed.
     */
    void onEntityLoad(Entity entity, ServerLevel level) {
        if (entity instanceof Display.ItemDisplay
                && entity.entityTags().contains(VFX_TAG)
                && !activeDisplayIds.contains(entity.getUUID())) {
            entity.discard();
        }
    }

    /** True while a Whisperwind zip or Molten Vault landing is protected. */
    boolean consumeFallImmunity(ServerPlayer sp) {
        long gt = sp.level() instanceof ServerLevel sl
                ? serverTick(sl)
                : sp.level().getGameTime();
        Long zip = zipFallImmunity.get(sp.getUUID());
        boolean zipActive = zip != null && gt <= zip;
        Long vault = vaultFallImmunity.get(sp.getUUID());
        boolean vaultActive = vault != null && gt <= vault;
        if (zipActive) zipFallImmunity.remove(sp.getUUID());
        if (vaultActive) vaultFallImmunity.remove(sp.getUUID());
        return zipActive || vaultActive;
    }

    /**
     * One monotonic clock for every fall-immunity grant/consume/cleanup. Using
     * {@code ServerLevel#getGameTime()} here made the maps vulnerable to
     * world-time manipulation; {@code MinecraftServer#getTickCount()} never
     * moves backwards and is shared across dimensions.
     */
    private static long serverTick(ServerLevel level) {
        MinecraftServer server = level == null ? null : level.getServer();
        return server != null ? server.getTickCount() : level.getGameTime();
    }

    // ------------------------------------------------------------------
    // HUD helpers
    // ------------------------------------------------------------------

    String statusLine(ServerPlayer sp, RelicType rt, boolean mythic) {
        return switch (rt) {
            case STORMCALLER_AXE -> "Wave: " + reaperCounter.getOrDefault(sp.getUUID(), 0)
                    + "/" + STORM.i("crescent.base_hits", mythic);
            case PHANTOM_BLADE -> {
                Long primed = primedBackstab.get(sp.getUUID());
                if (primed != null && primed > System.currentTimeMillis()) yield "Backstab: PRIMED";
                int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
                yield cd > 0 ? "Blink: " + cd + "s" : "Blink: ready";
            }
            case WHISPERWIND -> {
                Javelin j = javelins.get(sp.getUUID());
                long gt = sp.level().getGameTime();
                if (j != null && j.phase == 1 && !j.display.isRemoved() && gt <= j.pinnedUntil) {
                    yield "Javelin: PINNED (Press R!)";
                }
                int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
                yield cd > 0 ? "Javelin: " + cd + "s" : "Javelin: ready";
            }
            case BLIGHT_SCYTHE -> {
                int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
                yield cd > 0 ? "Scythe: " + cd + "s" : "Scythe: ready";
            }
            case BLOODFANG_MACE -> isVaultArmed(sp) ? "Vault: ARMED" : vaultCooldown(sp, rt);
            case DAWNBREAKER -> {
                if (sanctuaries.containsKey(sp.getUUID())) yield "Sanctuary: ACTIVE";
                int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
                yield cd > 0 ? "Sanctuary: " + cd + "s" : "Sanctuary: ready";
            }
            case SOULREAPER_BOW -> {
                int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
                yield cd > 0 ? "Beam: " + cd + "s" : "Beam: ready";
            }
            default -> "";
        };
    }

    private String vaultCooldown(ServerPlayer sp, RelicType rt) {
        int cd = relics.getCooldownRemainingSec(sp, rt.ability2CooldownKey);
        return cd > 0 ? "Vault: " + cd + "s" : "Vault: ready";
    }

    boolean isVaultArmed(ServerPlayer sp) {
        VaultState v = vaults.get(sp.getUUID());
        return v != null && ((ServerLevel) sp.level()).getGameTime() <= v.armedUntil;
    }

    // ------------------------------------------------------------------
    // Shared helpers
    // ------------------------------------------------------------------

    private boolean isMythic(ServerPlayer sp) {
        // R abilities only dispatch from the main hand (see handleAbility).
        // An offhand mythic of the same relic type must never upgrade the
        // main-hand base relic's damage, cooldown or hit thresholds.
        return relics.isMythicStack(sp.getMainHandItem());
    }

    private static boolean isReworkedWeapon(RelicType type) {
        return type == RelicType.PHANTOM_BLADE
                || type == RelicType.WHISPERWIND
                || type == RelicType.BLIGHT_SCYTHE
                || type == RelicType.STORMCALLER_AXE
                || type == RelicType.BLOODFANG_MACE
                || type == RelicType.SOULREAPER_BOW
                || type == RelicType.DAWNBREAKER;
    }

    private boolean isBow(ServerPlayer sp) {
        return relics.getRelicType(sp.getMainHandItem()) == RelicType.SOULREAPER_BOW
                || relics.getRelicType(sp.getOffhandItem()) == RelicType.SOULREAPER_BOW;
    }

    private boolean isMythicBow(ServerPlayer sp) {
        ItemStack bow = activeBow(sp);
        return relics.isMythicStack(bow);
    }

    /**
     * True when the held bow carries the secret-anvil Ginrei Kojaku reskin
     * ({@code custom_model_data} string 0). Purely cosmetic: it only recolours
     * the Soul Piercer cero visuals and never touches damage or cooldowns.
     */
    private static boolean hasGinreiKojakuReskin(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        CustomModelData model = stack.get(DataComponents.CUSTOM_MODEL_DATA);
        return model != null && !model.strings().isEmpty()
                && "ginrei_kojaku".equals(model.strings().get(0));
    }

    private ItemStack activeBow(ServerPlayer sp) {
        if (relics.getRelicType(sp.getMainHandItem()) == RelicType.SOULREAPER_BOW) {
            return sp.getMainHandItem();
        }
        return sp.getOffhandItem();
    }

    private LivingEntity findAimTarget(ServerPlayer sp, double range, double cone) {
        ServerLevel sl = (ServerLevel) sp.level();
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) return null;
        look = look.normalize();
        AABB area = new AABB(
                sp.getX() - range, sp.getY() - 3.0, sp.getZ() - range,
                sp.getX() + range, sp.getY() + 4.0, sp.getZ() + range);
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, area,
                e -> e.isAlive() && !relics.isFriendly(sp, e))) {
            Vec3 center = e.getBoundingBox().getCenter();
            Vec3 to = center.subtract(eye);
            double along = to.dot(look);
            if (along < 0.5 || along > range) continue;
            Vec3 closest = eye.add(look.scale(along));
            double perp = closest.distanceTo(center);
            if (perp > cone) continue;
            BlockHitResult los = sl.clip(new ClipContext(eye, center,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
            if (los.getType() != HitResult.Type.MISS) continue;
            double score = along + perp * 2.0;
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    private LivingEntity nearestEnemy(ServerPlayer sp, ServerLevel sl, Vec3 center,
                                      double radius, Set<UUID> exclude) {
        AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius);
        LivingEntity best = null;
        double bestDist = radius * radius;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> e.isAlive() && !relics.isFriendly(sp, e)
                        && (exclude == null || !exclude.contains(e.getUUID())))) {
            double d = e.getBoundingBox().getCenter().distanceToSqr(center);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    private boolean isBehind(LivingEntity victim, ServerPlayer attacker) {
        Vec3 victimLook = victim.getLookAngle();
        if (victimLook.lengthSqr() < 0.001) return false;
        Vec3 toAttacker = attacker.position().subtract(victim.position());
        if (toAttacker.lengthSqr() < 0.001) return false;
        return victimLook.normalize().dot(toAttacker.normalize()) < -0.35;
    }

    private boolean canStandAt(ServerLevel sl, Vec3 p) {
        BlockPos feet = BlockPos.containing(p.x, p.y, p.z);
        return isPassable(sl, feet) && isPassable(sl, feet.above());
    }

    private boolean isPassable(ServerLevel sl, Vec3 p) {
        return isPassable(sl, BlockPos.containing(p));
    }

    private boolean isPassable(ServerLevel sl, BlockPos pos) {
        BlockState state = sl.getBlockState(pos);
        return state.getCollisionShape(sl, pos).isEmpty();
    }

    /** True when nothing solid blocks the straight line between two points. */
    private boolean hasLineOfSight(ServerLevel sl, Vec3 from, Vec3 to) {
        return sl.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty())).getType() == HitResult.Type.MISS;
    }

    /**
     * A blink destination is only legal when it is above the void, not inside a
     * hazard, and the player's hitbox fits there without suffocating. A solid
     * floor is deliberately NOT required: blinking across gaps, mid-air, down a
     * drop or up onto a ledge must all work.
     */
    private boolean isSafeBlinkSpot(ServerPlayer sp, ServerLevel sl, Vec3 p) {
        if (p.y <= sl.getMinY() + 1.0) return false;
        BlockPos feet = BlockPos.containing(p);
        if (isHazard(sl, feet) || isHazard(sl, feet.above())) return false;
        Vec3 delta = p.subtract(sp.position());
        return sl.noCollision(sp, sp.getBoundingBox().move(delta));
    }

    private boolean isHazard(ServerLevel sl, BlockPos pos) {
        FluidState fluid = sl.getFluidState(pos);
        if (fluid.is(FluidTags.LAVA)) return true;
        BlockState state = sl.getBlockState(pos);
        if (state.is(BlockTags.FIRE)) return true;
        return state.is(Blocks.MAGMA_BLOCK)
                || state.is(Blocks.CAMPFIRE)
                || state.is(Blocks.SOUL_CAMPFIRE)
                || state.is(Blocks.CACTUS)
                || state.is(Blocks.WITHER_ROSE);
    }

    private void teleport(ServerPlayer sp, ServerLevel sl, Vec3 pos, float yaw, float pitch) {
        sp.teleportTo(sl, pos.x, pos.y, pos.z, java.util.Set.of(), yaw, pitch, false);
        sp.setDeltaMovement(Vec3.ZERO);
        sp.hurtMarked = true;
        sp.resetFallDistance();
    }

    private static Quaternionf lookQuat(Vec3 dir) {
        float yaw = (float) Math.atan2(-dir.x, dir.z);
        float pitch = (float) Math.asin(Math.max(-1.0, Math.min(1.0, -dir.y)));
        return new Quaternionf().rotateY(yaw).rotateX(pitch);
    }

    /**
     * Orients a flat handheld javelin sprite so its blade tip (the normalised
     * top-right corner {@code (1, 1, 0)}) points exactly along {@code dir}, then
     * spins the sprite axially around that flight axis.
     *
     * <p>{@code DisplayRenderer.ItemDisplayRenderer.submitInner} applies
     * {@code poseStack.mulPose(Axis.YP.rotation(PI))} after the entity's Display
     * transformation, so a sprite vertex reaches the screen as
     * {@code Q_display * Ry(PI) * v}. {@code Ry(PI)} flips the flat sprite tip
     * {@code (1,1,0)} to {@code (-1,1,0)}, which is why the fixed tail here uses
     * {@code rotateZ(-45°)}: it maps {@code (-1,1,0)/√2} onto local {@code +Z},
     * and {@code rotationTo} then maps {@code +Z} onto {@code dir}. Applying
     * {@code rotateZ(spinRad)} between them leaves the tip on {@code dir} (so
     * spin can never tilt the javelin) while rotating the sprite's normal/edge
     * around the flight axis.</p>
     */
    static Quaternionf javelinRotation(Vec3 dir, float spinRad) {
        Vector3f forward = new Vector3f((float) dir.x, (float) dir.y, (float) dir.z);
        if (forward.lengthSquared() < 1.0E-8f) {
            forward.set(0.0f, 0.0f, 1.0f);
        } else {
            forward.normalize();
        }
        return new Quaternionf()
                .rotationTo(new Vector3f(0.0f, 0.0f, 1.0f), forward)
                .rotateZ(spinRad)
                .rotateX((float) (Math.PI / 2.0))
                .rotateZ((float) (-Math.PI / 4.0));
    }

    private void beam(ServerLevel sl, Vec3 from, Vec3 to, ParticleOptions primary,
                      ParticleOptions secondary) {
        double dist = from.distanceTo(to);
        int steps = Math.max(2, (int) (dist * 3));
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            Vec3 p = from.lerp(to, t);
            sl.sendParticles(primary, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 2 == 0) {
                sl.sendParticles(secondary, p.x, p.y, p.z, 1, 0.02, 0.02, 0.02, 0.0);
            }
        }
    }

    private Display.ItemDisplay spawnDisplay(ServerLevel level, UUID owner, ItemStack stack,
                                             Vec3 pos, float scale, Quaternionf rotation) {
        return spawnDisplay(level, owner, stack, pos, scale, rotation, ItemDisplayContext.FIXED);
    }

    private Display.ItemDisplay spawnDisplay(ServerLevel level, UUID owner, ItemStack stack,
                                             Vec3 pos, float scale, Quaternionf rotation,
                                             ItemDisplayContext context) {
        Display.ItemDisplay display = new Display.ItemDisplay(EntityTypes.ITEM_DISPLAY, level);
        display.setItemStack(stack.copy());
        display.setItemTransform(context);
        display.setTransformation(transform(rotation, scale));
        display.setBillboardConstraints(Display.BillboardConstraints.FIXED);
        display.setNoGravity(true);
        display.setInvulnerable(true);
        display.setSilent(true);
        // No X-ray outline through walls, and smooth 2-tick motion interpolation.
        display.setGlowingTag(false);
        display.setPosRotInterpolationDuration(2);
        display.setTransformationInterpolationDuration(2);
        display.addTag(VFX_TAG);
        display.setPos(pos.x, pos.y, pos.z);
        // Register the UUID BEFORE the entity enters the level so the ENTITY_LOAD
        // orphan sweep recognises it as legitimate.
        activeDisplayIds.add(display.getUUID());
        displays.add(display);
        displayOwners.put(display, owner);
        level.addFreshEntity(display);
        return display;
    }

    private void setDisplay(Display.ItemDisplay display, Vec3 pos, Quaternionf rotation, float scale) {
        if (display == null || display.isRemoved()) return;
        display.setPos(pos.x, pos.y, pos.z);
        display.setTransformation(transform(rotation, scale));
    }

    private static Transformation transform(Quaternionf rotation, float scale) {
        return new Transformation(new Vector3f(), rotation,
                new Vector3f(scale, scale, scale), new Quaternionf());
    }

    private void discard(Display.ItemDisplay display) {
        if (display == null) return;
        displays.remove(display);
        displayOwners.remove(display);
        activeDisplayIds.remove(display.getUUID());
        if (!display.isRemoved()) display.discard();
    }

    private void discardOwnerCeroBeams(UUID owner) {
        Iterator<CeroBeam> it = ceroBeams.iterator();
        while (it.hasNext()) {
            CeroBeam b = it.next();
            if (!owner.equals(b.owner)) continue;
            it.remove();
            discard(b.core);
            discard(b.sheath);
        }
    }

    private void discardOwnerDisplays(UUID owner) {
        Iterator<Map.Entry<Display.ItemDisplay, UUID>> it = displayOwners.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Display.ItemDisplay, UUID> entry = it.next();
            if (!owner.equals(entry.getValue())) continue;
            Display.ItemDisplay display = entry.getKey();
            it.remove();
            displays.remove(display);
            activeDisplayIds.remove(display.getUUID());
            if (!display.isRemoved()) display.discard();
        }
    }
}
