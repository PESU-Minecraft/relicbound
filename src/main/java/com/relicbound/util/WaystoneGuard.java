package com.relicbound.util;
import com.relicbound.RelicboundMod;
import com.relicbound.event.EventManager;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Soft-dependency guard that locks Waystones travel while a player is in a
 * Relicbound event, a Bounty Hunt, or PvP combat.
 *
 * <p>Waystones is not a build dependency: every check is by registry id and
 * the auto-warp block entities are handled by optional ({@code @Pseudo})
 * mixins. If the mod is absent this class is inert.</p>
 */
public final class WaystoneGuard {
    private static final String NAMESPACE = "waystones";
    private static final long MESSAGE_COOLDOWN_MS = 1_500L;
    private static final Map<UUID, Long> LAST_MESSAGE = new ConcurrentHashMap<>();
    private static volatile boolean hooksRegistered = false;
    private static volatile String hookError = "";

    private WaystoneGuard() {
    }

    public static boolean isAvailable() {
        return FabricLoader.getInstance().isModLoaded(NAMESPACE);
    }

    /** Right-click warp blocks: waystones, sharestones, portstones, warp plates/portals. */
    public static boolean isWarpBlock(BlockState state) {
        if (state == null) return false;
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (id == null || !NAMESPACE.equals(id.getNamespace())) return false;
        String path = id.getPath();
        return path.contains("waystone")
                || path.contains("sharestone")
                || path.contains("portstone")
                || path.contains("warp");
    }

    /** Warp Stones and every scroll that can initiate a teleport. */
    public static boolean isWarpItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return false;
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        if (id == null || !NAMESPACE.equals(id.getNamespace())) return false;
        String path = id.getPath();
        if (path.contains("warp_stone")) return true;
        return path.endsWith("_scroll") && !path.equals("blank_scroll");
    }

    /** Called by the optional warp-plate / warp-portal mixins. */
    public static boolean shouldCancelWarp(Entity entity) {
        if (!(entity instanceof ServerPlayer player)) return false;
        return shouldLock(player);
    }

    /**
     * Reflectively registers a listener on Waystones' cancellable
     * {@code WaystoneTeleportEvent.Before}. This is the safety net for warps
     * that do not pass through a right-click or block collision (for example a
     * selection screen opened just before combat started). No Waystones class is
     * referenced at compile time.
     */
    public static void registerHooks() {
        if (!isAvailable() || hooksRegistered) return;
        try {
            ClassLoader loader = WaystoneGuard.class.getClassLoader();
            Class<?> before = Class.forName(
                    "net.blay09.mods.waystones.api.event.WaystoneTeleportEvent$Before", false, loader);
            Object mapper = before.getField("EVENT").get(null);
            Class<?> eventMapper = Class.forName(
                    "net.blay09.mods.balm.platform.event.EventMapper", false, loader);
            java.lang.reflect.Method register = eventMapper.getMethod("register", Object.class);
            Class<?> contextType = Class.forName(
                    "net.blay09.mods.waystones.api.WaystoneTeleportContext", false, loader);
            java.lang.reflect.Method getContext = before.getMethod("getContext");
            java.lang.reflect.Method getEntity = contextType.getMethod("getEntity");
            java.lang.reflect.Method setCanceled = before.getMethod("setCanceled", boolean.class);
            java.util.function.Consumer<Object> listener = event -> {
                try {
                    Object context = getContext.invoke(event);
                    Object entity = getEntity.invoke(context);
                    if (entity instanceof ServerPlayer player && shouldLock(player)) {
                        setCanceled.invoke(event, true);
                    }
                } catch (Throwable ignored) {
                    // A future Waystones event change must not break the server.
                }
            };
            register.invoke(mapper, listener);
            hooksRegistered = true;
        } catch (Throwable t) {
            hookError = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
            RelicboundMod.LOGGER.warn("[Waystones] Teleport-event hook unavailable: {}", hookError);
        }
    }

    /** Returns true when the action must be blocked; also sends the action-bar hint. */
    public static boolean shouldLock(ServerPlayer player) {
        if (player == null) return false;

        // Dueling is independent of the Waystones mod: duels/betting/editors
        // must lock travel even if the check is invoked directly.
        boolean dueling = RelicboundMod.DUELS != null
                && RelicboundMod.DUELS.isInActiveDuelOrEdit(player.getUUID());
        if (!dueling && !isAvailable()) return false;
        EventManager events = RelicboundMod.EVENTS;
        if (events == null) return false;

        String reason = null;
        if (dueling) {
            reason = "an active duel";
        } else if (events.isBountyActive()) {
            reason = "Bounty Hunt";
        } else if (RelicboundMod.TOURNAMENTS.isParticipant(player.getUUID())) {
            reason = "Tournament";
        } else if (events.getActiveEvent() != EventManager.EventKind.NONE) {
            reason = events.getActiveEvent().name().replace('_', ' ');
        } else if (events.isCombatTagged(player.getUUID())) {
            long seconds = Math.max(1L, (events.combatTagRemainingMillis(player.getUUID()) + 999L) / 1000L);
            reason = "PvP combat (" + seconds + "s)";
        }
        if (reason == null) return false;

        UUID uuid = player.getUUID();
        long now = System.currentTimeMillis();
        Long last = LAST_MESSAGE.get(uuid);
        if (last == null || now - last >= MESSAGE_COOLDOWN_MS) {
            LAST_MESSAGE.put(uuid, now);
            player.sendSystemMessage(Component.literal(
                    "[Relicbound] Waystones are locked during " + reason + ".")
                    .withStyle(ChatFormatting.RED), true);
        }
        return true;
    }

    public static void clearPlayer(UUID uuid) {
        if (uuid != null) LAST_MESSAGE.remove(uuid);
    }

    /** Readable result for {@code /relic selftest}; never throws. */
    public static String selfTest() {
        if (!isAvailable()) return "SKIP waystone guard (Waystones not installed)";
        int blocks = 0;
        int items = 0;
        try {
            for (var block : BuiltInRegistries.BLOCK) {
                Identifier id = BuiltInRegistries.BLOCK.getKey(block);
                if (id != null && NAMESPACE.equals(id.getNamespace())
                        && isWarpBlock(block.defaultBlockState())) blocks++;
            }
            for (var item : BuiltInRegistries.ITEM) {
                Identifier id = BuiltInRegistries.ITEM.getKey(item);
                if (id != null && NAMESPACE.equals(id.getNamespace())
                        && isWarpItem(new ItemStack(item))) items++;
            }
        } catch (Exception e) {
            return "FAIL waystone guard (" + e.getClass().getSimpleName() + ")";
        }
        boolean mixins = packaged("com.relicbound.mixin.WaystonesWarpPlateMixin")
                && packaged("com.relicbound.mixin.WaystonesWarpPortalMixin");
        boolean ok = blocks > 0 && items > 0 && mixins && hooksRegistered;
        return (ok ? "PASS" : "FAIL") + " waystone guard (blocks=" + blocks
                + ", items=" + items + ", auto-warp hooks=" + mixins
                + ", teleport-event hook=" + hooksRegistered
                + (hookError.isBlank() ? "" : " " + hookError) + ")";
    }

    /**
     * Mixin classes are transformed at load time and are not reliably visible
     * through {@code Class.forName} at runtime, so verify they were packaged in
     * the jar instead.
     */
    private static boolean packaged(String name) {
        String resource = name.replace('.', '/') + ".class";
        return WaystoneGuard.class.getClassLoader().getResource(resource) != null;
    }
}
