package com.relicbound.util;

import com.relicbound.RelicboundMod;

import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Soft, reflection-only GrimAC bridge.
 *
 * <p>GrimAC 2.3.75 ships a Fabric 26.2 build but exposes no public exemption
 * API. Its internal per-user exemption API must NOT be used here: on the next
 * {@code GrimPlayer.pollData()} tick GrimAC calls
 * {@code PlayerDataManager.shouldCheck(user)}, sees the exempt user, and calls
 * {@code PlayerDataManager.remove(user)}, permanently dropping the
 * {@code GrimPlayer} until the player reconnects.</p>
 *
 * <p>Instead this class temporarily flips {@code GrimPlayer.disableGrim} to
 * {@code true}. Verified in GrimAC 2.3.75 bytecode: {@code disableGrim}
 * suppresses check flag recording ({@code Check.recordFlag}), packet
 * modification ({@code Check.shouldModifyPackets}), setbacks
 * ({@code SetbackTeleportUtil.isExempt} / {@code blockMovementsUntilResync}),
 * movement prediction flags ({@code MovementCheckRunner}) and reach/blocker
 * checks, while leaving the player in {@code PlayerDataManager.playerDataMap}
 * so {@code shouldCheck(user)} stays true and {@code GrimPlayer} is not
 * removed. Clearing simply restores the player's previous value (including
 * preserving a permission-granted {@code grim.disabled}).</p>
 *
 * <p>All timer work and disconnect restoration is dispatched back onto the
 * owning {@link MinecraftServer} thread; the {@code relicbound-grimac}
 * scheduler never mutates GrimAC state directly. Deadlines use monotonic
 * {@link System#nanoTime()} values so a shorter later grant can never shorten
 * a longer active exemption window.</p>
 *
 * <p>The GrimAC {@code disableGrim} window is hard-capped at
 * {@link #MAX_GRIM_DISABLE_MILLIS} (1200 ms) even when a caller requests a
 * longer burst, while the vanilla movement-check exemption still honors the
 * full requested duration (including the long grants used by tests and
 * high-latency bursts). Every actual GrimAC grant emits a structured INFO log
 * with player/requested/effective values, throttled per player so audit lines
 * cannot flood the log.</p>
 *
 * <p>If GrimAC is absent, renamed, or not started, every call is a silent
 * no-op and the server continues to run without it.</p>
 */
public final class GrimExemption {
    private static final String GRIM_API_CLASS = "ac.grim.grimac.GrimAPI";
    private static final String PLAYER_DATA_MANAGER = "ac.grim.grimac.utils.anticheat.PlayerDataManager";
    private static final String PACKET_USER = "com.github.retrooper.packetevents.protocol.player.User";

    /** Minimum effective window (matches the existing 100 ms floor). */
    public static final long MIN_GRIM_DISABLE_MILLIS = 100L;
    /** Hard upper bound for how long {@code disableGrim} may stay true per grant. */
    public static final long MAX_GRIM_DISABLE_MILLIS = 1200L;
    /** Per-player throttle for structured grant audit lines. */
    static final long GRIM_GRANT_LOG_INTERVAL_SECONDS = 5L;
    private static final long GRIM_GRANT_LOG_INTERVAL_NANOS =
            TimeUnit.SECONDS.toNanos(GRIM_GRANT_LOG_INTERVAL_SECONDS);
    private static final Map<UUID, Long> LAST_GRANT_LOG_NANOS = new ConcurrentHashMap<>();

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "relicbound-grimac");
                t.setDaemon(true);
                return t;
            });
    private static final Map<UUID, ExemptionState> ACTIVE = new ConcurrentHashMap<>();
    /**
     * Monotonic ({@link System#nanoTime()}) deadline until which the vanilla
     * player movement check is suppressed for a player. Tracked independently
     * of GrimAC availability so the bridge works even when GrimAC is absent.
     */
    private static final Map<UUID, Long> VANILLA_MOVE_EXEMPT_UNTIL = new ConcurrentHashMap<>();
    private static final AtomicLong GENERATION = new AtomicLong();

    private static volatile boolean bound = false;
    private static volatile boolean bindAttempted = false;
    private static volatile String bindError = "";

    private static Field apiInstance;
    private static Method getPlayerDataManager;
    private static Method getPlayer;
    private static Class<?> playerDataManagerClass;
    private static Class<?> userClass;
    private static Method isExemptUser;
    private static Field grimPlayerUser;
    private static Field disableGrimField;
    /**
     * Optional GrimAC 2.3.75 prediction-state hooks. Bound separately from the
     * core {@code disableGrim} hook so a future rename degrades to a plain
     * exemption instead of disabling the entire bridge.
     */
    private static Field grimPlayerCheckManager;
    private static Method sendTransactionMethod;
    private static Class<?> offsetHandlerClass;
    private static Method checkManagerGet;
    private static Field offsetHandlerAdvantageGained;

    private record ExemptionState(long generation,
                                  long deadlineNanos,
                                  Object grimPlayer,
                                  boolean previousDisableGrim) {
    }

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
     * and monotonic deadline so an earlier clear cannot cut a newer exemption
     * short.
     */
    public static void grant(ServerPlayer player) {
        if (player == null || RelicboundMod.CONFIG == null
                || !RelicboundMod.CONFIG.enableGrimExemptions) return;
        grantForMillis(player, RelicboundMod.CONFIG.grimExemptionMillis);
    }

    /**
     * Effective {@code disableGrim} window for a requested duration: clamped
     * to [{@link #MIN_GRIM_DISABLE_MILLIS}, {@link #MAX_GRIM_DISABLE_MILLIS}]
     * so GrimAC checking can never be disabled for an unbounded burst. The
     * vanilla movement exemption is not clamped and keeps the requested
     * duration.
     */
    public static long effectiveGrimWindowMillis(long requestedMillis) {
        return Math.max(MIN_GRIM_DISABLE_MILLIS,
                Math.min(MAX_GRIM_DISABLE_MILLIS, requestedMillis));
    }

    /**
     * Grants an exemption with an explicit duration. Used by long-lived weapon
     * abilities (ziplines, sanctuaries) that need a window longer than the
     * configured default. Vanilla movement-exemption bookkeeping honors the
     * full requested duration while the GrimAC {@code disableGrim} window is
     * capped at {@link #MAX_GRIM_DISABLE_MILLIS} ms. Never shortens an
     * already-active window.
     */
    public static void grantForMillis(ServerPlayer player, long durationMs) {
        if (player == null || RelicboundMod.CONFIG == null
                || !RelicboundMod.CONFIG.enableGrimExemptions) return;
        int millis = (int) Math.min(Integer.MAX_VALUE, Math.max(100L, durationMs));
        UUID uuid = player.getUUID();
        long durationNanos = TimeUnit.MILLISECONDS.toNanos(millis);
        long now = System.nanoTime();
        long requestedDeadline = now + durationNanos;
        // Record the vanilla movement-check bridge before checking whether
        // GrimAC is installed/bound; keep the longest active deadline. This
        // bookkeeping intentionally keeps the full requested duration.
        VANILLA_MOVE_EXEMPT_UNTIL.compute(uuid, (key, existing) ->
                existing == null || requestedDeadline - existing > 0L
                        ? requestedDeadline : existing);
        if (!isAvailable()) return;
        MinecraftServer server = player.level() == null ? null : player.level().getServer();
        if (server == null) return;
        try {
            Object api = apiInstance.get(null);
            if (api == null) return;
            Object manager = getPlayerDataManager.invoke(api);
            if (manager == null) return;
            Object grimPlayer = getPlayer.invoke(manager, uuid);
            if (grimPlayer == null) return;
            Object user = grimPlayerUser.get(grimPlayer);
            if (user == null) return;

            ExemptionState existing = ACTIVE.get(uuid);
            boolean sameGrimPlayer = existing != null && existing.grimPlayer() == grimPlayer;
            if (!sameGrimPlayer && existing == null
                    && (boolean) isExemptUser.invoke(manager, user)) {
                // Never touch an exemption GrimAC applied for its own reasons
                // before we ever touched this player.
                return;
            }

            // GrimAC 2.3.75 keeps running OffsetHandler.onPredictionComplete
            // while disableGrim is true, accumulating advantageGained up to
            // maxCeiling (4.0). Clear that burst BEFORE/while exempt and open
            // a fresh transaction boundary whenever checking is active, so an
            // exemption can never exit into a setback/violation storm.
            resetPredictionState(grimPlayer);

            long effectiveMillis = effectiveGrimWindowMillis(millis);
            long grimDeadline = now + TimeUnit.MILLISECONDS.toNanos(effectiveMillis);
            long remainingEffective = grimDeadline - now;
            if (sameGrimPlayer && existing.deadlineNanos() - now >= remainingEffective) {
                // A longer (or equal) active window already exists; keep it
                // and its original clear timer. Just make sure the flag is set.
                if (!disableGrimField.getBoolean(grimPlayer)) {
                    disableGrimField.setBoolean(grimPlayer, true);
                }
                return;
            }

            boolean previousDisableGrim = sameGrimPlayer
                    ? existing.previousDisableGrim()
                    : disableGrimField.getBoolean(grimPlayer);
            if (!disableGrimField.getBoolean(grimPlayer)) {
                disableGrimField.setBoolean(grimPlayer, true);
            }

            long generation = GENERATION.incrementAndGet();
            ExemptionState state = new ExemptionState(
                    generation, grimDeadline, grimPlayer, previousDisableGrim);
            ACTIVE.put(uuid, state);
            scheduleExpiry(uuid, generation, effectiveMillis, server);
            logGrantThrottled(player, millis, effectiveMillis, now);
        } catch (Throwable t) {
            // A GrimAC internal rename must never break a relic ability.
            bindError = t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : ": " + t.getMessage());
        }
    }

    /** Alias used by duel/tournament teleport & countdown hooks. */
    public static void exemptBriefly(ServerPlayer player) {
        grant(player);
    }

    public static boolean isVanillaMoveExempt(ServerPlayer player) {
        return player != null && isVanillaMoveExempt(player.getUUID());
    }

    public static boolean isVanillaMoveExempt(UUID playerId) {
        if (playerId == null) return false;
        Long deadline = VANILLA_MOVE_EXEMPT_UNTIL.get(playerId);
        if (deadline == null) return false;
        if (deadline - System.nanoTime() > 0L) return true;
        VANILLA_MOVE_EXEMPT_UNTIL.remove(playerId, deadline);
        return false;
    }

    /**
     * Clear exemption bookkeeping and restore {@code disableGrim} when a
     * player disconnects. Safe to call from any thread; restoration is always
     * dispatched back onto the server thread.
     */
    public static void onPlayerDisconnect(ServerPlayer player) {
        if (player == null) return;
        UUID playerId = player.getUUID();
        VANILLA_MOVE_EXEMPT_UNTIL.remove(playerId);
        MinecraftServer server = player.level() == null ? null : player.level().getServer();
        onPlayerDisconnect(server, playerId);
    }

    public static void onPlayerDisconnect(MinecraftServer server, ServerPlayer player) {
        if (player == null) return;
        VANILLA_MOVE_EXEMPT_UNTIL.remove(player.getUUID());
        onPlayerDisconnect(server, player.getUUID());
    }

    public static void onPlayerDisconnect(UUID playerId) {
        if (playerId == null) return;
        VANILLA_MOVE_EXEMPT_UNTIL.remove(playerId);
        onPlayerDisconnect(null, playerId);
    }

    public static void onPlayerDisconnect(MinecraftServer server, UUID playerId) {
        if (playerId == null) return;
        VANILLA_MOVE_EXEMPT_UNTIL.remove(playerId);
        LAST_GRANT_LOG_NANOS.remove(playerId);
        ExemptionState state = ACTIVE.remove(playerId);
        if (state == null) return;
        if (server != null) {
            try {
                server.execute(() -> restore(playerId, state));
            } catch (RuntimeException ignored) {
                // Server is shutting down; bookkeeping is already cleared.
            }
        }
    }

    /** Logs an actual GrimAC grant at most once per player per throttle window. */
    private static void logGrantThrottled(ServerPlayer player, long requestedMillis,
                                          long effectiveMillis, long nowNanos) {
        UUID uuid = player.getUUID();
        boolean[] shouldLog = {false};
        LAST_GRANT_LOG_NANOS.compute(uuid, (key, last) -> {
            if (last == null || nowNanos - last >= GRIM_GRANT_LOG_INTERVAL_NANOS) {
                shouldLog[0] = true;
                return nowNanos;
            }
            return last;
        });
        if (shouldLog[0]) {
            RelicboundMod.LOGGER.info(
                    "[GrimExemption] Granted disableGrim to {} ({}) requested={}ms effective={}ms",
                    player.getName().getString(), uuid, requestedMillis, effectiveMillis);
        }
    }

    private static void scheduleExpiry(UUID uuid, long generation, long delayMillis,
                                       MinecraftServer server) {
        EXECUTOR.schedule(() -> {
            if (server == null) {
                // No MinecraftServer reference means the owning server is gone.
                // Never mutate GrimAC from this scheduler thread; just drop the
                // matching bookkeeping entry.
                ExemptionState state = ACTIVE.get(uuid);
                if (state != null && state.generation() == generation) {
                    ACTIVE.remove(uuid, state);
                }
                return;
            }
            try {
                server.execute(() -> expire(uuid, generation, server));
            } catch (RuntimeException ignored) {
                ExemptionState state = ACTIVE.get(uuid);
                if (state != null && state.generation() == generation) {
                    ACTIVE.remove(uuid, state);
                }
            }
        }, Math.max(1L, delayMillis), TimeUnit.MILLISECONDS);
    }

    /** Runs on the MinecraftServer thread only. */
    private static void expire(UUID uuid, long generation, MinecraftServer server) {
        ExemptionState state = ACTIVE.get(uuid);
        if (state == null || state.generation() != generation) return;
        long remainingNanos = state.deadlineNanos() - System.nanoTime();
        if (remainingNanos > 0L) {
            long remainingMillis = Math.max(1L,
                    TimeUnit.NANOSECONDS.toMillis(remainingNanos));
            scheduleExpiry(uuid, generation, remainingMillis, server);
            return;
        }
        ACTIVE.remove(uuid, state);
        restore(uuid, state);
    }

    /** Runs on the MinecraftServer thread only. */
    private static void restore(UUID uuid, ExemptionState state) {
        if (ACTIVE.containsKey(uuid)) return;
        try {
            Object api = apiInstance.get(null);
            if (api == null) return;
            Object manager = getPlayerDataManager.invoke(api);
            if (manager == null) return;
            Object current = getPlayer.invoke(manager, uuid);
            // Never touch a different/reconnected GrimPlayer that reused the UUID.
            if (current != state.grimPlayer()) return;
            disableGrimField.setBoolean(current, state.previousDisableGrim());
            if (!state.previousDisableGrim()) {
                // Drop offsets accumulated while disableGrim was true and
                // start GrimAC with a clean transaction boundary.
                resetPredictionState(current);
            }
        } catch (Throwable ignored) {
            // Player may have disconnected or GrimAC reloaded; nothing to clear.
        }
    }

    /**
     * Clears GrimAC's accumulated prediction offset and, when the player is
     * being actively checked again, sends a fresh transaction. Reflection is
     * intentionally defensive: any GrimAC internal rename simply skips this
     * secondary cleanup.
     */
    static void resetPredictionState(Object grimPlayer) {
        if (grimPlayer == null) return;
        try {
            if (offsetHandlerClass != null && offsetHandlerAdvantageGained != null
                    && grimPlayerCheckManager != null && checkManagerGet != null) {
                Object checkManager = grimPlayerCheckManager.get(grimPlayer);
                if (checkManager != null) {
                    Object offsetHandler = checkManagerGet.invoke(checkManager, offsetHandlerClass);
                    if (offsetHandler != null) {
                        offsetHandlerAdvantageGained.setDouble(offsetHandler, 0.0);
                    }
                }
            }
        } catch (Throwable ignored) {
            // GrimAC internals changed; never let cleanup break an ability.
        }
        try {
            if (disableGrimField != null && !disableGrimField.getBoolean(grimPlayer)
                    && sendTransactionMethod != null) {
                sendTransactionMethod.invoke(grimPlayer);
            }
        } catch (Throwable ignored) {
            // Transaction send is best-effort.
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

                Class<?> grimPlayerClass = Class.forName("ac.grim.grimac.player.GrimPlayer", false,
                        GrimExemption.class.getClassLoader());
                grimPlayerUser = grimPlayerClass.getField("user");
                disableGrimField = grimPlayerClass.getField("disableGrim");
                try {
                    grimPlayerCheckManager = grimPlayerClass.getField("checkManager");
                    Class<?> checkManagerClass = Class.forName(
                            "ac.grim.grimac.manager.CheckManager", false,
                            GrimExemption.class.getClassLoader());
                    checkManagerGet = checkManagerClass.getMethod("get", Class.class);
                    offsetHandlerClass = Class.forName(
                            "ac.grim.grimac.checks.impl.prediction.OffsetHandler", false,
                            GrimExemption.class.getClassLoader());
                    offsetHandlerAdvantageGained =
                            offsetHandlerClass.getDeclaredField("advantageGained");
                    offsetHandlerAdvantageGained.setAccessible(true);
                    sendTransactionMethod = grimPlayerClass.getMethod("sendTransaction");
                } catch (Throwable ignored) {
                    // Optional prediction-state cleanup hooks unavailable.
                    grimPlayerCheckManager = null;
                    checkManagerGet = null;
                    offsetHandlerClass = null;
                    offsetHandlerAdvantageGained = null;
                    sendTransactionMethod = null;
                }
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
