package com.relicbound.util;
import com.relicbound.RelicboundMod;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Soft, reflection-only GrimAC bridge.
 *
 * <p>GrimAC 2.3.75 ships a Fabric 26.2 build but exposes no public exemption
 * API. Its internal {@code PlayerDataManager} does know how to exempt a
 * packet-events user, so relic bursts are wrapped in a short, self-clearing
 * exemption. If GrimAC is absent, renamed, or not started, every call is a
 * silent no-op and the server continues to run without it.</p>
 */
public final class GrimExemption {
    private static final String GRIM_API_CLASS = "ac.grim.grimac.GrimAPI";
    private static final String PLAYER_DATA_MANAGER = "ac.grim.grimac.utils.anticheat.PlayerDataManager";
    private static final String PACKET_USER = "com.github.retrooper.packetevents.protocol.player.User";

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "relicbound-grimac");
                t.setDaemon(true);
                return t;
            });
    private static final Map<UUID, Integer> GENERATION = new ConcurrentHashMap<>();

    private static volatile boolean bound = false;
    private static volatile boolean bindAttempted = false;
    private static volatile String bindError = "";

    private static Field apiInstance;
    private static Method getPlayerDataManager;
    private static Method getPlayer;
    private static Class<?> playerDataManagerClass;
    private static Class<?> userClass;
    private static Method isExemptUser;
    private static Method exemptUser;
    private static Method clearExemptions;
    private static Field grimPlayerUser;

    private GrimExemption() {
    }

    public static boolean isAvailable() {
        return bind();
    }

    private static boolean grimModLoaded() {
        FabricLoader loader = FabricLoader.getInstance();
        return loader.isModLoaded("grimac")
                || loader.isModLoaded("grimac-fabric-official")
                || loader.isModLoaded("grimac-fabric-intermediary");
    }

    /**
     * Grants a short exemption before a velocity/teleport burst. Safe to call
     * unconditionally; repeated calls extend the window via a generation token
     * so an earlier clear cannot cut a newer exemption short.
     */
    public static void grant(ServerPlayer player) {
        if (player == null || RelicboundMod.CONFIG == null
                || !RelicboundMod.CONFIG.enableGrimExemptions) return;
        grantForMillis(player, RelicboundMod.CONFIG.grimExemptionMillis);
    }

    /**
     * Grants an exemption with an explicit duration. Used by long-lived weapon
     * abilities (ziplines, sanctuaries) that need a window longer than the
     * configured default. Never shortens an already-active window.
     */
    public static void grantForMillis(ServerPlayer player, long durationMs) {
        if (player == null || RelicboundMod.CONFIG == null
                || !RelicboundMod.CONFIG.enableGrimExemptions) return;
        if (!isAvailable()) return;
        int millis = (int) Math.min(Integer.MAX_VALUE, Math.max(100L, durationMs));
        try {
            Object api = apiInstance.get(null);
            if (api == null) return;
            Object manager = getPlayerDataManager.invoke(api);
            if (manager == null) return;
            Object grimPlayer = getPlayer.invoke(manager, player.getUUID());
            if (grimPlayer == null) return;
            Object user = grimPlayerUser.get(grimPlayer);
            if (user == null) return;
            UUID uuid = player.getUUID();
            // An active generation means *we* granted the exemption. In that
            // case keep extending it (and reschedule the clear) even though
            // Grim already reports the user as exempt.
            boolean ours = GENERATION.containsKey(uuid);
            // Never clear an exemption that GrimAC applied for its own reasons
            // before we ever touched this player.
            if (!ours && (boolean) isExemptUser.invoke(manager, user)) return;
            exemptUser.invoke(manager, user);
            int generation = GENERATION.merge(uuid, 1, Integer::sum);
            EXECUTOR.schedule(() -> clear(uuid, generation), millis, TimeUnit.MILLISECONDS);
        } catch (Throwable t) {
            // A GrimAC internal rename must never break a relic ability.
            bindError = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
        }
    }

    /** Alias used by duel/tournament teleport & countdown hooks. */
    public static void exemptBriefly(ServerPlayer player) {
        grant(player);
    }

    private static void clear(UUID uuid, int generation) {
        // Atomic: only the timer that still owns the newest generation may
        // clear Grim's exemption. An older timer racing a grant must not wipe
        // the freshly-extended window.
        if (!GENERATION.remove(uuid, generation)) return;
        try {
            Object api = apiInstance.get(null);
            if (api == null) return;
            Object manager = getPlayerDataManager.invoke(api);
            if (manager == null) return;
            Object grimPlayer = getPlayer.invoke(manager, uuid);
            if (grimPlayer == null) return;
            Object user = grimPlayerUser.get(grimPlayer);
            if (user != null) clearExemptions.invoke(manager, user);
        } catch (Throwable ignored) {
            // Player may have disconnected; nothing to clear.
        }
    }

    private static boolean bind() {
        if (bindAttempted) return bound;
        synchronized (GrimExemption.class) {
            if (bindAttempted) return bound;
            bindAttempted = true;
            try {
                Class<?> apiClass = Class.forName(GRIM_API_CLASS, false, GrimExemption.class.getClassLoader());
                apiInstance = apiClass.getField("INSTANCE");
                getPlayerDataManager = apiClass.getMethod("getPlayerDataManager");

                playerDataManagerClass = Class.forName(PLAYER_DATA_MANAGER, false,
                        GrimExemption.class.getClassLoader());
                userClass = Class.forName(PACKET_USER, false, GrimExemption.class.getClassLoader());
                getPlayer = playerDataManagerClass.getMethod("getPlayer", UUID.class);
                isExemptUser = playerDataManagerClass.getMethod("isExemptUser", userClass);
                exemptUser = playerDataManagerClass.getMethod("exemptUser", userClass);
                clearExemptions = playerDataManagerClass.getMethod("clearExemptions", userClass);

                Class<?> grimPlayerClass = Class.forName("ac.grim.grimac.player.GrimPlayer", false,
                        GrimExemption.class.getClassLoader());
                grimPlayerUser = grimPlayerClass.getField("user");
                bound = true;
            } catch (Throwable t) {
                bound = false;
                bindError = t.getClass().getSimpleName() + (t.getMessage() == null ? "" : ": " + t.getMessage());
            }
        }
        return bound;
    }

    public static String selfTest() {
        if (!grimModLoaded()) {
            return "SKIP grimac exemption (GrimAC not installed)";
        }
        if (!bind()) {
            return "FAIL grimac exemption hook (" + (bindError.isBlank() ? "API not found" : bindError) + ")";
        }
        return "PASS grimac exemption hook (reflection, "
                + (RelicboundMod.CONFIG != null && RelicboundMod.CONFIG.enableGrimExemptions
                ? "enabled" : "disabled by config") + ")";
    }
}
