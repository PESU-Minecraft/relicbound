package com.relicbound.relic;

import com.relicbound.RelicboundMod;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Soulreaper's bow item: a vanilla {@link BowItem} with an explicit, verified
 * draw-window contract for the redesign.
 *
 * <p>Verified MC 26.2 signature ({@code net.minecraft.world.item.BowItem}):
 * <pre>
 * public boolean releaseUsing(ItemStack, Level, LivingEntity, int timeLeft)
 * public static float getPowerForTime(int heldTicks)
 * public int getUseDuration(ItemStack, LivingEntity)
 * </pre>
 * There is no {@code onStoppedUsing} in 26.2 Mojmap; {@code releaseUsing} is the
 * sole release hook. {@code heldTicks = getUseDuration(stack, entity) - timeLeft}.</p>
 *
 * <p>Draw windows:</p>
 * <ul>
 *   <li>{@code < 0.85} pull (held 0..17): snap shot — vanilla arrow, no mark.</li>
 *   <li>{@code >= 0.85} pull: Full Draw — 1 Soul Mark stack.</li>
 *   <li>18..22 held ticks (0.9s..1.1s): Perfect Draw — 2 Soul Mark stacks.</li>
 *   <li>&gt; 32 held ticks: Overdraw — no mark and 0.85x arrow velocity.</li>
 * </ul>
 *
 * <p>The meta is stamped on the shooter at release and associated with the
 * spawned {@link AbstractArrow} on {@code ENTITY_LOAD} through
 * {@link #tagArrowOnSpawn(AbstractArrow)}. The release snapshot is consumed on
 * first association so a follow-up arrow can never inherit it.</p>
 */
public class SoulreaperBowItem extends BowItem {
    public static final int PERFECT_DRAW_MIN_TICKS = 18;
    public static final int PERFECT_DRAW_MAX_TICKS = 22;
    public static final int OVERDRAW_TICKS = 32;
    public static final float FULL_DRAW_PULL = 0.85f;
    public static final float OVERDRAW_VELOCITY_SCALE = 0.85f;
    public static final float MIN_POWER_PULL = 0.1f;
    /** Internal tag for Seele Schneider continuation arrows (skip release meta). */
    public static final String SYNTHETIC_ARROW_TAG = "relicbound_synthetic_arrow";

    /** Hard caps so a long uptime server can never grow these maps without bound. */
    private static final int MAX_TRACKED = 4096;
    private static final long RELEASE_WINDOW_TICKS = 40L;

    /** Shot metadata recorded at release, keyed by shooter UUID. */
    private static final ConcurrentHashMap<UUID, BowShotMeta> RECENT_RELEASE = new ConcurrentHashMap<>();
    /** Shot metadata attached to a live arrow, keyed by arrow UUID. */
    private static final ConcurrentHashMap<UUID, BowShotMeta> ARROW_META = new ConcurrentHashMap<>();
    /** Shooter UUID for each live arrow, so death/disconnect cleanup is exact. */
    private static final ConcurrentHashMap<UUID, UUID> ARROW_SHOOTERS = new ConcurrentHashMap<>();

    public SoulreaperBowItem(Properties properties) {
        super(properties);
    }

    /**
     * Immutable snapshot of one draw. {@code serverTick} is the level game time
     * at release, used to reject stale associations with arrows spawned later.
     */
    public record BowShotMeta(float pull, int heldTicks, boolean perfectDraw,
                              boolean overdrawn, long serverTick) {
        /** True when the shot reached the 0.85 full-draw threshold. */
        public boolean fullDraw() {
            return pull >= FULL_DRAW_PULL;
        }

        /**
         * True when this shot must not add or detonate Soul Marks (snap shot or
         * overdraw). Overdraw additionally scales the arrow velocity.
         */
        public boolean cannotMark() {
            return overdrawn || !fullDraw();
        }

        /** 0 for snap/overdraw, 1 for Full Draw, 2 for Perfect Draw (18..22t). */
        public int marksToApply() {
            if (overdrawn || !fullDraw()) return 0;
            return perfectDraw ? 2 : 1;
        }

        /** Only real Full Draw / Perfect Draw arrows may detonate existing marks. */
        public boolean detonateAllowed() {
            return !overdrawn && fullDraw();
        }

        /** Overdraw weakens the arrow to 85% velocity on spawn. */
        public double velocityScale() {
            return overdrawn ? 0.85 : 1.0;
        }
    }

    /** Pure helper so the draw windows can be unit-tested without a level. */
    public static BowShotMeta newMeta(int heldTicks, long serverTick) {
        int clamped = Math.max(0, heldTicks);
        float pull = BowItem.getPowerForTime(clamped);
        boolean perfect = clamped >= PERFECT_DRAW_MIN_TICKS
                && clamped <= PERFECT_DRAW_MAX_TICKS;
        boolean overdraw = clamped > OVERDRAW_TICKS;
        return new BowShotMeta(pull, clamped, perfect, overdraw, serverTick);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        if (player instanceof ServerPlayer sp && level instanceof ServerLevel sl
                && RelicboundMod.RELICS != null
                && RelicboundMod.RELICS.isActionLockedByWeapon(sp, sl)) {
            return InteractionResult.FAIL;
        }
        return super.use(level, player, hand);
    }

    @Override
    public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int timeLeft) {
        if (!(entity instanceof ServerPlayer sp)) {
            return super.releaseUsing(stack, level, entity, timeLeft);
        }
        if (level instanceof ServerLevel sl && RelicboundMod.RELICS != null
                && RelicboundMod.RELICS.isActionLockedByWeapon(sp, sl)) {
            // Soul Piercer windup locks the bow: no arrow is spawned or consumed.
            return false;
        }
        int heldTicks = Math.max(0, getUseDuration(stack, entity) - timeLeft);
        BowShotMeta meta = newMeta(heldTicks, level.getGameTime());
        boolean record = meta.pull() >= MIN_POWER_PULL;
        if (record) {
            RECENT_RELEASE.put(sp.getUUID(), meta);
            if (RECENT_RELEASE.size() > MAX_TRACKED) {
                pruneRecent(meta.serverTick());
            }
        }
        boolean fired = super.releaseUsing(stack, level, entity, timeLeft);
        if (!fired) {
            // No ammo / invalid release: never leave a stale snapshot behind.
            RECENT_RELEASE.remove(sp.getUUID(), meta);
        }
        return fired;
    }

    /**
     * Associates the most recent release snapshot with a freshly spawned arrow.
     * Only same-or-next-tick arrows qualify, so a vanilla bow shot fired later
     * can never inherit an old Soulreaper draw. The snapshot is consumed here so
     * a second synthetic arrow cannot double-apply the same draw.
     *
     * @return true when a release snapshot was attached
     */
    public static boolean tagArrowOnSpawn(AbstractArrow arrow) {
        if (arrow == null) return false;
        if (arrow.entityTags().contains(SYNTHETIC_ARROW_TAG)) return false;
        if (!(arrow.getOwner() instanceof ServerPlayer shooter)) return false;
        // Only arrows actually fired from a Soulreaper bow may inherit the
        // draw snapshot; a vanilla bow shot in the same tick must not.
        ItemStack weapon = arrow.getWeaponItem();
        if (weapon == null || !(weapon.getItem() instanceof SoulreaperBowItem)) return false;
        BowShotMeta meta = RECENT_RELEASE.remove(shooter.getUUID());
        if (meta == null) return false;
        long tick = arrow.level().getGameTime();
        if (meta.serverTick() > tick || tick - meta.serverTick() > 2L) return false;
        ARROW_META.put(arrow.getUUID(), meta);
        ARROW_SHOOTERS.put(arrow.getUUID(), shooter.getUUID());
        if (ARROW_META.size() > MAX_TRACKED) {
            pruneArrows(tick);
        }
        if (RelicboundMod.RELICS != null) {
            RelicboundMod.RELICS.onArrowShot(shooter, arrow, meta);
        }
        return true;
    }

    /** @return the draw snapshot attached to {@code arrowId}, or {@code null}. */
    public static BowShotMeta arrowMeta(UUID arrowId) {
        return arrowId == null ? null : ARROW_META.get(arrowId);
    }

    /** Releases per-arrow metadata once the arrow is gone or very old. */
    public static void forgetArrow(UUID arrowId) {
        if (arrowId == null) return;
        ARROW_META.remove(arrowId);
        ARROW_SHOOTERS.remove(arrowId);
    }

    /** Clears a pending release snapshot and per-arrow metadata for a shooter. */
    public static void forgetShooter(UUID shooterId) {
        if (shooterId == null) return;
        RECENT_RELEASE.remove(shooterId);
        Iterator<Map.Entry<UUID, UUID>> it = ARROW_SHOOTERS.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, UUID> entry = it.next();
            if (shooterId.equals(entry.getValue())) {
                UUID arrowId = entry.getKey();
                it.remove();
                ARROW_META.remove(arrowId);
            }
        }
    }

    /** Server-stop cleanup. */
    public static void clearAll() {
        RECENT_RELEASE.clear();
        ARROW_META.clear();
        ARROW_SHOOTERS.clear();
    }

    private static void pruneRecent(long nowTick) {
        RECENT_RELEASE.entrySet().removeIf(e -> nowTick - e.getValue().serverTick() > RELEASE_WINDOW_TICKS);
        if (RECENT_RELEASE.size() > MAX_TRACKED) RECENT_RELEASE.clear();
    }

    private static void pruneArrows(long nowTick) {
        Iterator<Map.Entry<UUID, BowShotMeta>> it = ARROW_META.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, BowShotMeta> entry = it.next();
            BowShotMeta meta = entry.getValue();
            if (nowTick - meta.serverTick() > 600L) {
                ARROW_SHOOTERS.remove(entry.getKey());
                it.remove();
            }
        }
        if (ARROW_META.size() > MAX_TRACKED) {
            ARROW_META.clear();
            ARROW_SHOOTERS.clear();
        }
    }
}
