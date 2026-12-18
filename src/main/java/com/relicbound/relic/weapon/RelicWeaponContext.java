package com.relicbound.relic.weapon;

import com.relicbound.RelicboundMod;
import com.relicbound.relic.RelicManager;
import com.relicbound.relic.RelicType;
import com.relicbound.relic.RelicWeaponEngine;
import com.relicbound.relic.SoulreaperBowItem;
import com.relicbound.util.GrimExemption;
import com.relicbound.util.OpacPartyCompat;
import com.relicbound.util.RelicTuning;

import com.mojang.math.Transformation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.ItemTags;
import net.minecraft.tags.TagKey;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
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

import java.util.Collections;
import java.util.EnumMap;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Verified shared reference for the Wave 1 weapon agents.
 *
 * <h2>Minecraft 26.2 (Mojmap) — verified against the Loom merged jar</h2>
 * <ul>
 *   <li><b>Bow</b> {@code net.minecraft.world.item.BowItem}:
 *       {@code public boolean releaseUsing(ItemStack, Level, LivingEntity, int timeLeft)}
 *       (no {@code onStoppedUsing} in this version),
 *       {@code public static float getPowerForTime(int)},
 *       {@code public int getUseDuration(ItemStack, LivingEntity)}.</li>
 *   <li><b>Arrow</b> {@code net.minecraft.world.entity.projectile.arrow.AbstractArrow}
 *       (note the {@code .arrow.} package, not {@code .Arrow}):
 *       {@code setBaseDamage(double)}, {@code setCritArrow(boolean)},
 *       {@code setNoPhysics(boolean)}, {@code getPierceLevel()} are public.
 *       {@code setPierceLevel(byte)} is <b>private</b> in 26.2 — pierce cannot be
 *       set from a mod without an access widener/mixin; use
 *       {@code SoulreaperBowItem.BowShotMeta} hooks instead of blind reflection.
 *       {@code shootFromRotation(Entity, float, float, float, float, float)} is
 *       inherited from {@code Projectile} and public.</li>
 *   <li><b>Interaction</b> {@code net.minecraft.world.entity.Interaction}:
 *       public constructor {@code (EntityType<?>, Level)}; only
 *       {@code instanceOf} checks are safe. {@code setWidth/setHeight/setResponse}
 *       are <b>private</b> in 26.2 (dimensions come from NBT on spawn). Do not
 *       call them.</li>
 *   <li><b>Damage</b>: {@code DamageSources.source(...)} is private. Use
 *       {@code serverLevel.registryAccess().lookupOrThrow(Registries.DAMAGE_TYPE)
 *       .getOrThrow(ResourceKey<DamageType>)} and the public
 *       {@code new DamageSource(Holder<DamageType>, Entity direct, Entity causing)}.
 *       {@code relicbound:soul_beam} is registered as
 *       {@code data/relicbound/damage_type/soul_beam.json} and tagged
 *       {@code #minecraft:is_projectile} (never {@code #bypasses_armor} or
 *       {@code #bypasses_shield}).</li>
 *   <li><b>Attributes</b>: {@code AttributeInstance.addOrUpdateTransientModifier(AttributeModifier)},
 *       {@code removeModifier(Identifier)}; {@code AttributeModifier(Identifier, double, Operation)};
 *       {@code Attributes.ATTACK_DAMAGE / ARMOR / MOVEMENT_SPEED}.</li>
 *   <li><b>Blocking</b>: {@code LivingEntity.isBlocking()},
 *       {@code getItemBlockingWith()}, {@code getUsedItemHand()}; vanilla shield
 *       reduction is {@code BlocksAttacks.resolveBlockedDamage(...)} (private
 *       fields, but {@code BlocksAttacks.onBlocked/hurtBlockingItem} are public).</li>
 * </ul>
 *
 * <h2>Better Combat 3.2.2+26.2 — verified fields / presets</h2>
 * <p>{@code net.bettercombat.api.WeaponAttributes} is a record-like final class:
 * {@code attackRange(), rangeBonus(), pose(), offHandPose(), category(),
 * isTwoHanded(), two_handed(), attacks(), trailAppearance()}. Presets used by
 * Relicbound ({@code data/bettercombat/weapon_attributes/}):</p>
 * <ul>
 *   <li>{@code double_axe}: two_handed, category double_axe, attacks
 *       {@code two_handed_slash_horizontal_right} (180°) and
 *       {@code two_handed_spin} (360°).</li>
 *   <li>{@code katana}: two_handed, pose {@code pose_two_handed_katana}, 4 attacks
 *       horizontal_right / vertical_left / vertical_right / horizontal_left.</li>
 *   <li>{@code hammer}: two_handed, pose {@code pose_two_handed_heavy},
 *       {@code two_handed_slam} (FORWARD_BOX).</li>
 *   <li>{@code claymore}: two_handed, {@code pose_two_handed_sword},
 *       horizontal_right / {@code two_handed_stab_left} / {@code two_handed_slam}.</li>
 *   <li>{@code spear}: two_handed, {@code pose_two_handed_polearm},
 *       {@code two_handed_stab_right} (FORWARD_BOX).</li>
 *   <li>{@code scythe}: two_handed, {@code pose_two_handed_scythe},
 *       horizontal_right / horizontal_left.</li>
 *   <li>{@code bow_two_handed_heavy}: two_handed, {@code pose_two_handed_bow},
 *       attack_range 0.</li>
 * </ul>
 * <p>Relicbound's own presets already parent to those IDs; animation IDs are the
 * {@code bettercombat:} strings above. All seven reworked weapons are two-handed
 * in the redesign (no offhand) — reflect that in tooltips and
 * {@code shouldCancelMeleeAttack}/offhand expectations.</p>
 *
 * <h2>MC 26.2 client tooltip &amp; Shift check — verified via javap</h2>
 * <ul>
 *   <li><b>Item tooltip callback</b>
 *       {@code net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback}:
 *       {@code static final Event<ItemTooltipCallback> EVENT};
 *       {@code void getTooltip(ItemStack stack, Item.TooltipContext context,
 *       TooltipFlag flag, List<Component> lines)}. Register with
 *       {@code ItemTooltipCallback.EVENT.register((stack, context, flag, lines) -> ...)}.</li>
 *   <li><b>TooltipFlag</b> {@code net.minecraft.world.item.TooltipFlag}:
 *       {@code boolean isAdvanced()} and {@code boolean isCreative()};
 *       constants {@code TooltipFlag.NORMAL} and {@code TooltipFlag.ADVANCED}
 *       (both {@code TooltipFlag.Default}).</li>
 *   <li><b>Item.TooltipContext</b> {@code net.minecraft.world.item.Item.TooltipContext}:
 *       {@code registries()}, {@code tickRate()},
 *       {@code mapData(MapId)}, {@code isPeaceful()}, static
 *       {@code of(Level)}, {@code of(HolderLookup.Provider)}, and
 *       {@code Item.TooltipContext.EMPTY}.</li>
 *   <li><b>Shift key in 26.2</b>: {@code net.minecraft.client.Minecraft} has
 *       {@code public boolean hasShiftDown()} (instance method; use
 *       {@code Minecraft.getInstance().hasShiftDown()}). There is NO
 *       {@code Screen.hasShiftDown()} in 26.2. Low-level fallback:
 *       {@code InputConstants.isKeyDown(Minecraft.getInstance().getWindow(),
 *       InputConstants.KEY_LSHIFT)} (or {@code KEY_RSHIFT}).</li>
 *   <li><b>Outgoing melee damage / hurtServer</b>:
 *       {@code LivingEntity.hurtServer(ServerLevel, DamageSource, float)} is the
 *       target; source type check is
 *       {@code source.typeHolder().unwrapKey().orElse(null) == DamageTypes.PLAYER_ATTACK}
 *       and attacker is {@code source.getEntity()}. Ability sub-hits are guarded
 *       by {@link #isInternalAbilityHit()}.</li>
 * </ul>
 *
 * <h2>Soft-dep OPAC 0.34.1 — verified</h2>
 * <p>{@code OpenPACServerAPI.get(MinecraftServer)},
 * {@code getPartyManager()}, {@code IPartyManagerAPI.getPartyByMember(UUID)},
 * {@code IServerPartyAPI.getId()} and {@code isAlly(UUID)}. See
 * {@code com.relicbound.util.OpacPartyCompat}.</p>
 */
public final class RelicWeaponContext {
    /** Shared entity tag for every tracked visual/technical entity. */
    public static final String VFX_TAG = "relicbound_vfx";
    /** Hard ceiling for any distance/step sweep, even with malformed tuning. */
    public static final int MAX_STEP_ITERATIONS = 4096;
    /** Shared cross-weapon displacement lockout: 1.5s = 30 ticks. */
    public static final long DISPLACEMENT_LOCKOUT_TICKS = 30L;
    /** Beam particle stride and hard point cap. */
    public static final double BEAM_STRIDE = 0.75;
    public static final int MAX_BEAM_POINTS = 40;

    /**
     * Marks damage packets emitted by the shared ability helpers so the
     * outgoing-melee mixin never re-enters {@code modifyOutgoingMeleeDamage}.
     */
    private static final ThreadLocal<Boolean> INTERNAL_ABILITY_HIT =
            ThreadLocal.withInitial(() -> Boolean.FALSE);

    public static boolean isInternalAbilityHit() {
        return Boolean.TRUE.equals(INTERNAL_ABILITY_HIT.get());
    }

    private static boolean withInternalAbilityHit(java.util.function.BooleanSupplier action) {
        boolean previous = Boolean.TRUE.equals(INTERNAL_ABILITY_HIT.get());
        INTERNAL_ABILITY_HIT.set(Boolean.TRUE);
        try {
            return action.getAsBoolean();
        } finally {
            INTERNAL_ABILITY_HIT.set(previous);
        }
    }

    private static final TagKey<net.minecraft.world.entity.EntityType<?>> BOSSES =
            TagKey.create(Registries.ENTITY_TYPE,
                    Identifier.fromNamespaceAndPath("relicbound", "bosses"));
    private static final ResourceKey<DamageType> SOUL_BEAM =
            ResourceKey.create(Registries.DAMAGE_TYPE,
                    Identifier.fromNamespaceAndPath("relicbound", "soul_beam"));

    private final RelicManager relics;
    private final RelicWeaponEngine engine;
    private final Map<RelicType, RelicWeaponHandler> handlers = new EnumMap<>(RelicType.class);

    /** Every visual/technical entity spawned through this context. */
    private final Set<Entity> tracked = Collections.newSetFromMap(new IdentityHashMap<>());
    private final Map<Entity, UUID> trackedOwners = new IdentityHashMap<>();
    private final Set<UUID> activeVfxIds = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> displacementLockedUntil = new ConcurrentHashMap<>();
    private final Map<UUID, String> displacementOwnerTags = new ConcurrentHashMap<>();

    public RelicWeaponContext(RelicManager relics, RelicWeaponEngine engine) {
        this.relics = relics;
        this.engine = engine;
    }

    public void registerHandler(RelicWeaponHandler handler) {
        handlers.put(handler.type(), handler);
    }

    @SuppressWarnings("unchecked")
    <T extends RelicWeaponHandler> T handler(RelicType type) {
        RelicWeaponHandler h = handlers.get(type);
        return h == null ? null : (T) h;
    }

    // ------------------------------------------------------------------
    // Relic / cooldown helpers
    // ------------------------------------------------------------------

    public RelicManager relics() {
        return relics;
    }

    public boolean isFriendly(ServerPlayer sp, LivingEntity target) {
        return relics.isFriendly(sp, target);
    }

    public boolean canUseRelic(ServerPlayer sp) {
        return relics.canUseRelic(sp);
    }

    public boolean tryAbility(ServerPlayer sp, String key, int seconds) {
        return relics.tryAbility(sp, key, seconds);
    }

    public void refundAbility(ServerPlayer sp, String key, double fraction) {
        relics.refundAbility(sp, key, fraction);
    }

    public void refundAbilityToFloor(ServerPlayer sp, String key, double fraction, double floorSecs) {
        relics.refundAbilityToFloor(sp, key, fraction, floorSecs);
    }

    public void muteAbility(ServerPlayer sp, String key, long millis) {
        relics.muteAbility(sp, key, millis);
    }

    public void addCooldownPenalty(ServerPlayer sp, String key, int extraSecs) {
        relics.addCooldownPenalty(sp, key, extraSecs);
    }

    public boolean isAbilityMuted(ServerPlayer sp, String key) {
        return relics.isAbilityMuted(sp, key);
    }

    public void recordAbilityHit(ServerPlayer sp, LivingEntity victim,
                                 com.relicbound.util.RelicPersonality.AbilityKillKind kind) {
        relics.recordAbilityHit(sp, victim, kind);
    }

    public void watchCeilingBonk(ServerPlayer sp, long tick) {
        relics.watchCeilingBonk(sp, tick);
    }

    public boolean isMythic(ServerPlayer sp) {
        // R abilities and passives only dispatch from the main hand: an offhand
        // mythic must never upgrade the main-hand base relic.
        return relics.isMythicStack(sp.getMainHandItem());
    }

    /**
     * Relic-aware mythic check. Main hand wins when it holds the target relic;
     * the Soulreaper Bow may also be fired from the offhand while the main hand
     * is not a relic.
     */
    public boolean isMythicStack(ServerPlayer sp, RelicType rt) {
        if (sp == null || rt == null) return false;
        ItemStack main = sp.getMainHandItem();
        if (relics.getRelicType(main) == rt && relics.isMythicStack(main)) return true;
        if (rt == RelicType.SOULREAPER_BOW && relics.getRelicType(main) == null) {
            ItemStack off = sp.getOffhandItem();
            return relics.getRelicType(off) == rt && relics.isMythicStack(off);
        }
        return false;
    }

    /** Coalesced action-bar feedback (priority 3 error > 2 ability > 1 proc). */
    public void sendCombatFeedback(ServerPlayer sp, Component msg, int priority) {
        relics.sendCombatFeedback(sp, msg, priority);
    }

    public RelicType heldRelic(ServerPlayer sp) {
        return relics.getRelicType(sp.getMainHandItem());
    }

    public ItemStack heldStack(ServerPlayer sp) {
        return sp.getMainHandItem();
    }

    public long serverTick(ServerLevel sl) {
        MinecraftServer server = sl == null ? null : sl.getServer();
        return server != null ? server.getTickCount() : (sl == null ? 0L : sl.getGameTime());
    }

    public boolean isBoss(LivingEntity entity) {
        if (entity == null) return false;
        try {
            if (entity.getType().builtInRegistryHolder().is(BOSSES)) return true;
        } catch (Throwable ignored) {
            // Minimal mocks may not expose a registry holder; fall through to
            // the config-id and max-health fallbacks below.
        }
        if (RelicboundMod.CONFIG != null) {
            try {
                var id = BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType());
                if (id != null) {
                    String key = id.toString();
                    if (RelicboundMod.CONFIG.bossEntityIds != null
                            && RelicboundMod.CONFIG.bossEntityIds.contains(key)) {
                        return true;
                    }
                    if (RelicboundMod.CONFIG.mythicBossEntityIds != null
                            && RelicboundMod.CONFIG.mythicBossEntityIds.contains(key)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // Registry not bootstrapped (unit tests): fall back to max health.
            }
        }
        return entity.getMaxHealth() >= 150.0f;
    }

    /** Shared target filter for reworked weapon damage and ability sweeps. */
    public boolean isAttackableTarget(ServerPlayer attacker, LivingEntity target) {
        return target != null
                && target.isAlive()
                && target != attacker
                && !target.isSpectator()
                && !(target instanceof ServerPlayer tp && tp.isCreative())
                && !target.isInvulnerable()
                && !(target instanceof ArmorStand)
                && !(target instanceof AbstractVillager)
                && !isFriendly(attacker, target);
    }

    /**
     * True when the stack is a weapon or any Relicbound relic. Used for the
     * server-side two-handed / offhand-bow restriction.
     */
    public boolean isHeldWeaponOrRelic(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        if (relics != null && relics.getRelicType(stack) != null) return true;
        return stack.is(ItemTags.SWORDS)
                || stack.is(ItemTags.AXES)
                || stack.is(ItemTags.SPEARS)
                || stack.is(Items.MACE)
                || stack.is(Items.TRIDENT)
                || stack.is(Items.BOW)
                || stack.is(Items.CROSSBOW)
                || stack.has(DataComponents.WEAPON)
                || stack.has(DataComponents.PIERCING_WEAPON)
                || stack.has(DataComponents.KINETIC_WEAPON);
    }

    /** Which main-hand relics enforce the two-handed (empty offhand) rule. */
    public static boolean isTwoHandedMainHandRelic(RelicType type) {
        return type == RelicType.STORMCALLER_AXE
                || type == RelicType.PHANTOM_BLADE
                || type == RelicType.BLOODFANG_MACE
                || type == RelicType.SOULREAPER_BOW
                || type == RelicType.DAWNBREAKER
                || type == RelicType.WHISPERWIND
                || type == RelicType.BLIGHT_SCYTHE;
    }

    public boolean hasOffhandBlockingTwoHanded(ServerPlayer sp, RelicType mainType) {
        return sp != null
                && isTwoHandedMainHandRelic(mainType)
                && sp.getOffhandItem() != null
                && !sp.getOffhandItem().isEmpty();
    }

    /**
     * Claim/event/duel/tournament/test-range safe block check used by blink
     * and snapback destination validation. OPAC is soft and may be absent.
     */
    public boolean canModifyBlock(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (player == null || level == null || pos == null) return false;
        if (!level.getWorldBorder().isWithinBounds(pos)) return false;
        if (!OpacPartyCompat.canModifyBlock(player, level, pos)) return false;
        if (RelicboundMod.EVENTS != null && RelicboundMod.EVENTS.isProtectedEventBlock(pos)) return false;
        if (RelicboundMod.DUELS != null && !RelicboundMod.DUELS.canModifyBlock(player, pos)) return false;
        if (RelicboundMod.TOURNAMENTS != null && !RelicboundMod.TOURNAMENTS.canModifyBlock(player, pos)) return false;
        if (RelicboundMod.TEST_RANGE != null && !RelicboundMod.TEST_RANGE.isAllowedBlockEdit(player, pos)) {
            return false;
        }
        return true;
    }

    public boolean isUndead(LivingEntity entity) {
        return entity != null && entity.is(net.minecraft.tags.EntityTypeTags.UNDEAD);
    }

    public int countArrows(ServerPlayer sp) {
        return relics.countArrows(sp);
    }

    public void consumeArrows(ServerPlayer sp, int needed) {
        relics.consumeArrows(sp, needed);
    }

    // ------------------------------------------------------------------
    // Shared 1.5s displacement lockout
    // ------------------------------------------------------------------

    public static final String DISPLACEMENT_GENERIC = "generic";

    /** Legacy 2-arg entry point; tags the lockout as generic. */
    public boolean tryDisplacement(ServerPlayer sp, ServerLevel sl) {
        return tryDisplacement(sp, sl, DISPLACEMENT_GENERIC);
    }

    /**
     * Attempts a displacement; false while another displacement owns the
     * lockout. Tests that need to clear only their own lockout use the owner
     * tag with {@link #clearDisplacementIfOwner(UUID, String)}.
     */
    public boolean tryDisplacement(ServerPlayer sp, ServerLevel sl, String ownerTag) {
        if (sp == null) return false;
        if (isDisplacementLocked(sp, sl)) return false;
        markDisplacement(sp, sl, ownerTag);
        return true;
    }

    public boolean isDisplacementLocked(ServerPlayer sp, ServerLevel sl) {
        if (sp == null) return false;
        Long until = displacementLockedUntil.get(sp.getUUID());
        if (until == null || serverTick(sl) >= until) return false;
        return true;
    }

    /** True while the active lockout is owned by a tag other than {@code allowedOwnerTag}. */
    public boolean isDisplacementLockedExcept(ServerPlayer sp, ServerLevel sl, String allowedOwnerTag) {
        if (sp == null) return false;
        Long until = displacementLockedUntil.get(sp.getUUID());
        if (until == null || serverTick(sl) >= until) return false;
        if (allowedOwnerTag == null) return true;
        String owner = displacementOwnerTags.get(sp.getUUID());
        return owner == null || !owner.equals(allowedOwnerTag);
    }

    public void markDisplacement(ServerPlayer sp, ServerLevel sl) {
        markDisplacement(sp, sl, DISPLACEMENT_GENERIC);
    }

    public void markDisplacement(ServerPlayer sp, ServerLevel sl, String ownerTag) {
        if (sp == null) return;
        UUID id = sp.getUUID();
        displacementLockedUntil.put(id, serverTick(sl) + DISPLACEMENT_LOCKOUT_TICKS);
        displacementOwnerTags.put(id,
                ownerTag == null || ownerTag.isBlank() ? DISPLACEMENT_GENERIC : ownerTag);
    }

    public void clearDisplacementIfOwner(UUID id, String ownerTag) {
        if (id == null) return;
        String current = displacementOwnerTags.get(id);
        String expected = ownerTag == null || ownerTag.isBlank() ? DISPLACEMENT_GENERIC : ownerTag;
        if (current != null && current.equals(expected)) {
            displacementOwnerTags.remove(id);
            displacementLockedUntil.remove(id);
        }
    }

    /** Called by Zephyr dash/updraft: locks out the other movement relics. */
    public void notifyZephyrMovement(ServerPlayer sp, ServerLevel sl) {
        markDisplacement(sp, sl);
        WhisperwindWeapon whisper = handler(RelicType.WHISPERWIND);
        if (whisper != null) whisper.onExternalMovement(sp, sl);
        BloodfangMaceWeapon bloodfang = handler(RelicType.BLOODFANG_MACE);
        if (bloodfang != null) bloodfang.onExternalMovement(sp, sl);
    }

    // ------------------------------------------------------------------
    // Cross-weapon bridges
    // ------------------------------------------------------------------

    public boolean isInsideHostileSanctuary(ServerPlayer sp, ServerLevel sl, Vec3 pos) {
        DawnbreakerWeapon dawn = handler(RelicType.DAWNBREAKER);
        return dawn != null && dawn.isInsideHostileSanctuary(sp, sl, pos);
    }

    public boolean isImmobilizedOrSnared(ServerPlayer sp) {
        if (sp == null) return false;
        MobEffectInstance slow = sp.getEffect(MobEffects.SLOWNESS);
        if (slow != null && slow.getAmplifier() >= 1) return true;
        if (!(sp.level() instanceof ServerLevel sl)) return false;
        BlockPos feet = sp.blockPosition();
        BlockState state = sl.getBlockState(feet);
        return state.is(Blocks.COBWEB)
                || state.is(Blocks.POWDER_SNOW)
                || state.is(Blocks.HONEY_BLOCK)
                || sl.getBlockState(feet.below()).is(Blocks.HONEY_BLOCK);
    }

    public boolean isVaultArmed(ServerPlayer sp) {
        BloodfangMaceWeapon bloodfang = handler(RelicType.BLOODFANG_MACE);
        return bloodfang != null && bloodfang.isVaultArmed(sp);
    }

    public void cancelVaultForUpdraft(ServerPlayer sp, ServerLevel sl) {
        BloodfangMaceWeapon bloodfang = handler(RelicType.BLOODFANG_MACE);
        if (bloodfang != null) bloodfang.cancelVault(sp);
    }

    // ------------------------------------------------------------------
    // Unified three-channel damage helpers
    // ------------------------------------------------------------------

    /** Normal weapon damage: armour applies, weapon enchantments (Breach) count. */
    public boolean dealPhysical(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                float dmg, boolean clearIFrames) {
        if (sp == null || sl == null || victim == null || dmg <= 0) return false;
        return withInternalAbilityHit(() -> {
            if (clearIFrames) victim.invulnerableTime = 0;
            return victim.hurtServer(sl, sl.damageSources().playerAttack(sp), dmg);
        });
    }

    /**
     * Armour-bypassing relic damage. {@code indirectMagic(null, sp)} is the
     * verified 26.2 source: it ignores armour, leaves kill attribution on the
     * player and carries no weapon item, so Breach cannot double-dip.
     */
    public boolean dealArmorPiercing(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                     float dmg, boolean clearIFrames) {
        if (sp == null || sl == null || victim == null || dmg <= 0) return false;
        return withInternalAbilityHit(() -> {
            if (clearIFrames) victim.invulnerableTime = 0;
            return victim.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), dmg);
        });
    }

    /**
     * Soul Piercer channel. A shield facing the beam eats 60% of the packet
     * (and takes durability/sound), otherwise the custom
     * {@code relicbound:soul_beam} projectile damage type is used. If the
     * dynamic registry is unavailable (minimal unit-test mocks), it falls back
     * to {@code indirectMagic} so a hit is never silently dropped.
     */
    public boolean dealSoulBeam(ServerPlayer sp, ServerLevel sl, LivingEntity victim,
                                float dmg, Vec3 sourcePos, boolean clearIFrames) {
        if (sp == null || sl == null || victim == null || dmg <= 0) return false;
        return withInternalAbilityHit(() -> {
            if (isTargetBlockingFrom(victim, sourcePos)) {
                ItemStack shield = victim.getItemBlockingWith();
                if (shield != null && !shield.isEmpty()) {
                    shield.hurtAndBreak(Math.max(1, (int) Math.ceil(dmg * 0.4f)),
                            victim, victim.getUsedItemHand());
                }
                sl.playSound(null, victim.blockPosition(), SoundEvents.SHIELD_BLOCK.value(),
                        SoundSource.PLAYERS, 1.0f, 0.8f);
                if (clearIFrames) victim.invulnerableTime = 0;
                return victim.hurtServer(sl, sl.damageSources().indirectMagic(null, sp), dmg * 0.4f);
            }
            DamageSource source = soulBeamSource(sl, sp);
            if (clearIFrames) victim.invulnerableTime = 0;
            return victim.hurtServer(sl, source, dmg);
        });
    }

    public boolean isTargetBlockingFrom(LivingEntity victim, Vec3 sourcePos) {
        if (victim == null || !victim.isBlocking()) return false;
        if (sourcePos == null) return true;
        Vec3 look = victim.getLookAngle();
        look = new Vec3(look.x, 0, look.z);
        Vec3 to = sourcePos.subtract(victim.position());
        to = new Vec3(to.x, 0, to.z);
        if (look.lengthSqr() < 1.0E-6 || to.lengthSqr() < 1.0E-6) return true;
        return look.normalize().dot(to.normalize()) > 0.0;
    }

    private DamageSource soulBeamSource(ServerLevel sl, ServerPlayer sp) {
        try {
            Holder<DamageType> holder = sl.registryAccess()
                    .lookupOrThrow(Registries.DAMAGE_TYPE)
                    .getOrThrow(SOUL_BEAM);
            return new DamageSource(holder, null, sp);
        } catch (Throwable ignored) {
            // Minimal mocks / partial registry: never drop the damage packet.
            return sl.damageSources().indirectMagic(null, sp);
        }
    }

    // ------------------------------------------------------------------
    // Shared geometry
    // ------------------------------------------------------------------

    /**
     * True 3D angular cone aim test. {@code cone} is the total cone angle in
     * radians (so 1.2 rad is a ~68° cone, ~34° half-angle). Targets within 3b
     * get a small angular tolerance so close-range aiming feels responsive.
     */
    public LivingEntity findAimTarget(ServerPlayer sp, double range, double coneRadians) {
        ServerLevel sl = (ServerLevel) sp.level();
        Vec3 eye = sp.getEyePosition();
        Vec3 look = sp.getLookAngle();
        if (look.lengthSqr() < 1.0E-6) return null;
        look = look.normalize();
        double halfAngle = Math.min(Math.PI * 0.49, Math.max(0.15, coneRadians * 0.5));
        AABB area = new AABB(
                sp.getX() - range, sp.getY() - 3.0, sp.getZ() - range,
                sp.getX() + range, sp.getY() + 4.0, sp.getZ() + range);
        LivingEntity best = null;
        double bestScore = Double.MAX_VALUE;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, area,
                e -> isAttackableTarget(sp, e))) {
            Vec3 center = e.getBoundingBox().getCenter();
            Vec3 to = center.subtract(eye);
            double dist = to.length();
            if (dist > range || dist < 0.5) continue;
            Vec3 dir = to.scale(1.0 / dist);
            double effectiveHalf = halfAngle;
            if (dist <= 3.0) {
                // Slight close-range tolerance (one body-width effectively).
                effectiveHalf = Math.min(Math.PI * 0.49, effectiveHalf + Math.toRadians(18.0));
            }
            double dot = Math.max(-1.0, Math.min(1.0, dir.dot(look)));
            if (dot < Math.cos(effectiveHalf)) continue;
            BlockHitResult los = sl.clip(new ClipContext(eye, center,
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, sp));
            if (los.getType() != HitResult.Type.MISS) continue;
            double angle = Math.acos(dot);
            // Score by smallest angular error first, then closest distance.
            double score = angle * 10.0 + dist;
            if (score < bestScore) {
                bestScore = score;
                best = e;
            }
        }
        return best;
    }

    public LivingEntity nearestEnemy(ServerPlayer sp, ServerLevel sl, Vec3 center,
                                     double radius, Set<UUID> exclude) {
        AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius);
        LivingEntity best = null;
        double bestDist = radius * radius;
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> isAttackableTarget(sp, e)
                        && (exclude == null || !exclude.contains(e.getUUID())))) {
            double d = e.getBoundingBox().getCenter().distanceToSqr(center);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    public LivingEntity nearestEnemyWithLos(ServerPlayer sp, ServerLevel sl, Vec3 center,
                                            double radius, Set<UUID> exclude) {
        LivingEntity best = null;
        double bestDist = Double.MAX_VALUE;
        AABB box = new AABB(center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius);
        for (LivingEntity e : sl.getEntitiesOfClass(LivingEntity.class, box,
                e -> isAttackableTarget(sp, e)
                        && (exclude == null || !exclude.contains(e.getUUID()))
                        && hasLineOfSight(sl, center, e.getEyePosition()))) {
            double d = e.getBoundingBox().getCenter().distanceToSqr(center);
            if (d < bestDist) {
                bestDist = d;
                best = e;
            }
        }
        return best;
    }

    public boolean isBehind(LivingEntity victim, ServerPlayer attacker) {
        Vec3 victimLook = victim.getLookAngle();
        if (victimLook.lengthSqr() < 0.001) return false;
        Vec3 toAttacker = attacker.position().subtract(victim.position());
        if (toAttacker.lengthSqr() < 0.001) return false;
        return victimLook.normalize().dot(toAttacker.normalize()) < -0.35;
    }

    public boolean canStandAt(ServerLevel sl, Vec3 p) {
        BlockPos feet = BlockPos.containing(p.x, p.y, p.z);
        return isPassable(sl, feet) && isPassable(sl, feet.above());
    }

    public boolean isPassable(ServerLevel sl, Vec3 p) {
        return isPassable(sl, BlockPos.containing(p));
    }

    public boolean isPassable(ServerLevel sl, BlockPos pos) {
        BlockState state = sl.getBlockState(pos);
        return state.getCollisionShape(sl, pos).isEmpty();
    }

    /** True when nothing solid blocks the straight line between two points. */
    public boolean hasLineOfSight(ServerLevel sl, Vec3 from, Vec3 to) {
        return sl.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER,
                ClipContext.Fluid.NONE, CollisionContext.empty())).getType() == HitResult.Type.MISS;
    }

    public boolean isSafeBlinkSpot(ServerPlayer sp, ServerLevel sl, Vec3 p) {
        if (sp == null || sl == null || p == null) return false;
        if (p.y <= sl.getMinY() + 1.0) return false;
        if (!sl.getWorldBorder().isWithinBounds(p)) return false;
        BlockPos feet = BlockPos.containing(p);
        if (!canModifyBlock(sp, sl, feet) || !canModifyBlock(sp, sl, feet.above())) return false;
        if (isHazard(sl, feet) || isHazard(sl, feet.above())) return false;
        if (!hasSupportWithin(sl, p, 1.5)) return false;
        Vec3 delta = p.subtract(sp.position());
        return sl.noCollision(sp, sp.getBoundingBox().move(delta));
    }

    /** Requires a solid block directly below or within {@code maxDrop} blocks. */
    public boolean hasSupportWithin(ServerLevel sl, Vec3 p, double maxDrop) {
        if (sl == null || p == null) return false;
        BlockPos origin = BlockPos.containing(p);
        int maxBlocks = (int) Math.ceil(Math.max(0.0, maxDrop)) + 1;
        for (int dy = 1; dy <= maxBlocks; dy++) {
            BlockPos below = origin.below(dy);
            if (!sl.hasChunkAt(below)) continue;
            BlockState state = sl.getBlockState(below);
            var shape = state.getCollisionShape(sl, below);
            if (shape.isEmpty()) continue;
            double top = below.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
            if (p.y - top <= maxDrop + 1.0E-4) return true;
        }
        return false;
    }

    public boolean isHazard(ServerLevel sl, BlockPos pos) {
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

    public void teleport(ServerPlayer sp, ServerLevel sl, Vec3 pos, float yaw, float pitch) {
        GrimExemption.grant(sp);
        sp.teleportTo(sl, pos.x, pos.y, pos.z, Set.of(), yaw, pitch, false);
        sp.setDeltaMovement(Vec3.ZERO);
        sp.hurtMarked = true;
        sp.resetFallDistance();
    }

    public static Quaternionf lookQuat(Vec3 dir) {
        float yaw = (float) Math.atan2(-dir.x, dir.z);
        float pitch = (float) Math.asin(Math.max(-1.0, Math.min(1.0, -dir.y)));
        return new Quaternionf().rotateY(yaw).rotateX(pitch);
    }

    /**
     * Orients a flat handheld javelin sprite so its blade tip (the normalised
     * top-right corner {@code (1, 1, 0)}) points exactly along {@code dir}, then
     * spins the sprite axially around that flight axis. Mirrors
     * {@code RelicWeaponEngine.javelinRotation(Vec3, float)} so the pure math
     * test keeps one implementation.
     */
    public static Quaternionf javelinRotation(Vec3 dir, float spinRad) {
        return RelicWeaponEngine.javelinRotation(dir, spinRad);
    }

    public void beam(ServerLevel sl, Vec3 from, Vec3 to,
                     net.minecraft.core.particles.ParticleOptions primary,
                     net.minecraft.core.particles.ParticleOptions secondary) {
        if (sl == null || from == null || to == null) return;
        double dist = from.distanceTo(to);
        int steps = Math.min(MAX_BEAM_POINTS,
                Math.max(2, (int) Math.round(dist / BEAM_STRIDE)));
        // Batch the primary line into evenly spaced points; only every third
        // point gets the outer particle so overlapping duplicates are reduced.
        Vec3 prev = null;
        for (int i = 0; i <= steps; i++) {
            double t = i / (double) steps;
            Vec3 p = from.lerp(to, t);
            sl.sendParticles(primary, p.x, p.y, p.z, 1, 0.0, 0.0, 0.0, 0.0);
            if (i % 3 == 0) {
                sl.sendParticles(secondary, p.x, p.y, p.z, 1, 0.02, 0.02, 0.02, 0.0);
            }
            prev = p;
        }
        if (prev != null && steps % 3 != 0) {
            // Keep the beam's endpoint crisp without adding per-step chatter.
            sl.sendParticles(secondary, to.x, to.y, to.z, 1, 0.02, 0.02, 0.02, 0.0);
        }
    }

    // ------------------------------------------------------------------
    // Shared display / tracked-entity management
    // ------------------------------------------------------------------

    public Display.ItemDisplay spawnDisplay(ServerLevel level, UUID owner, ItemStack stack,
                                            Vec3 pos, float scale, Quaternionf rotation) {
        return spawnDisplay(level, owner, stack, pos, scale, rotation, ItemDisplayContext.FIXED);
    }

    public Display.ItemDisplay spawnDisplay(ServerLevel level, UUID owner, ItemStack stack,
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
        display.setGlowingTag(false);
        display.setPosRotInterpolationDuration(2);
        display.setTransformationInterpolationDuration(2);
        display.addTag(VFX_TAG);
        display.setPos(pos.x, pos.y, pos.z);
        // Register the UUID BEFORE the entity enters the level so the ENTITY_LOAD
        // orphan sweep recognises it as legitimate.
        activeVfxIds.add(display.getUUID());
        track(owner, display);
        level.addFreshEntity(display);
        return display;
    }

    public void setDisplay(Display.ItemDisplay display, Vec3 pos, Quaternionf rotation, float scale) {
        if (display == null || display.isRemoved()) return;
        display.setPos(pos.x, pos.y, pos.z);
        display.setTransformation(transform(rotation, scale));
    }

    public static Transformation transform(Quaternionf rotation, float scale) {
        return new Transformation(new Vector3f(), rotation,
                new Vector3f(scale, scale, scale), new Quaternionf());
    }

    /** Adds the VFX tag and tracks an entity for death/disconnect/stop cleanup. */
    public <T extends Entity> T registerTrackedEntity(UUID owner, T entity) {
        if (entity == null) return null;
        entity.addTag(VFX_TAG);
        activeVfxIds.add(entity.getUUID());
        track(owner, entity);
        return entity;
    }

    private void track(UUID owner, Entity entity) {
        tracked.add(entity);
        if (owner != null) trackedOwners.put(entity, owner);
    }

    /** Discards one tracked entity and forgets it. */
    public void discardEntity(Entity entity) {
        if (entity == null) return;
        tracked.remove(entity);
        trackedOwners.remove(entity);
        activeVfxIds.remove(entity.getUUID());
        if (!entity.isRemoved()) entity.discard();
    }

    /** Discards every tracked entity owned by {@code owner}. */
    public void discardOwnerDisplays(UUID owner) {
        if (owner == null) return;
        Iterator<Map.Entry<Entity, UUID>> it = trackedOwners.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Entity, UUID> entry = it.next();
            if (!owner.equals(entry.getValue())) continue;
            Entity entity = entry.getKey();
            it.remove();
            tracked.remove(entity);
            activeVfxIds.remove(entity.getUUID());
            if (!entity.isRemoved()) entity.discard();
        }
    }

    /** Prunes removed tracked entities; called once per engine tick. */
    public void sweepTracked() {
        Iterator<Entity> it = tracked.iterator();
        while (it.hasNext()) {
            Entity e = it.next();
            if (e.isRemoved() || !e.isAlive()) {
                it.remove();
                trackedOwners.remove(e);
                activeVfxIds.remove(e.getUUID());
            }
        }
    }

    /** ENTITY_LOAD orphan sweep: anything tagged by us but unknown is removed. */
    public void onEntityLoad(Entity entity, ServerLevel level) {
        if (entity == null) return;
        if (entity.entityTags().contains(VFX_TAG) && !activeVfxIds.contains(entity.getUUID())) {
            entity.discard();
        }
    }

    /** Discards every tracked entity. Called on server stop. */
    public void cleanupAllTracked() {
        for (Entity e : new java.util.ArrayList<>(tracked)) {
            if (!e.isRemoved()) e.discard();
        }
        tracked.clear();
        trackedOwners.clear();
        activeVfxIds.clear();
        displacementLockedUntil.clear();
        displacementOwnerTags.clear();
    }

    public void cleanupDisplacement(UUID uuid) {
        if (uuid != null) {
            displacementLockedUntil.remove(uuid);
            displacementOwnerTags.remove(uuid);
        }
    }

    public void grantGrimExemption(ServerPlayer sp, long millis) {
        GrimExemption.grantForMillis(sp, millis);
    }

    // ------------------------------------------------------------------
    // Convenience wrappers used by handlers
    // ------------------------------------------------------------------

    public static float d(RelicTuning.View view, String key, boolean mythic) {
        return (float) view.d(key, mythic);
    }
}
