package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * Temporary, rate-limited diagnostics for the modded-block break path.
 *
 * <p>GrimAC's console alerts and verbose output are disabled on the production
 * server, so packet cancellations are otherwise invisible in {@code latest.log}.
 * These probes log only modded targets (or GrimAC cancellation calls) with a
 * searchable {@code [ModdedBlockDiag]} prefix and at most one line per distinct
 * event shape.</p>
 */
public final class ModdedBlockBreakDiagnostics {
    private static final Logger LOGGER = Logger.getLogger("relicbound");
    private static final Set<String> LOGGED = ConcurrentHashMap.newKeySet();
    private static final Set<String> DESTROY_ENTERED = ConcurrentHashMap.newKeySet();
    private static final int MAX_LOGGED_KEYS = 250;

    private ModdedBlockBreakDiagnostics() {
    }

    public static void logGrimBreak(Object blockBreak, boolean modded, boolean skipped) {
        if (!modded || atCap()) return;
        String action = String.valueOf(GrimPacketEventsGuardRules.readField(blockBreak, "action"));
        String pos = describePosition(blockBreak);
        String block = describeState(GrimPacketEventsGuardRules.readField(blockBreak, "block"));
        String message = "GrimAC CheckManager.onBlockBreak action=" + action
                + " target=" + pos
                + " proxyBlock=" + block
                + " moddedProxy=" + modded
                + " skippedListeners=" + skipped
                + " markerField=" + GrimModdedBlockProxy.isProxyMarkerAvailable();
        logOnce("grim:" + action + ":" + pos + ":" + block + ":" + skipped, message);
    }

    public static void logGrimCancel(Object blockBreak) {
        if (atCap()) return;
        String action = String.valueOf(GrimPacketEventsGuardRules.readField(blockBreak, "action"));
        String pos = describePosition(blockBreak);
        Object block = GrimPacketEventsGuardRules.readField(blockBreak, "block");
        String caller = immediateCaller();
        boolean modded = GrimModdedBlockProxy.isModdedBlockBreak(blockBreak);
        String message = "GrimAC BlockBreak.cancel caller=" + caller
                + " action=" + action
                + " target=" + pos
                + " proxyBlock=" + describeState(block)
                + " moddedProxy=" + modded
                + " markerField=" + GrimModdedBlockProxy.isProxyMarkerAvailable();
        logOnce("cancel:" + caller + ":" + action + ":" + pos + ":" + modded, message);
    }

    public static void logServerActionHead(ServerPlayer player, ServerLevel level, BlockPos pos,
                                           Object action, int sequence) {
        if (player == null || level == null || pos == null || atCap()) return;
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        if (!isModdedBlock(state)) return;
        String message = "ServerPlayerGameMode action=" + action
                + " target=" + formatPos(pos)
                + " state=" + describeBlockState(state)
                + " gameMode=" + player.gameMode.getGameModeForPlayer()
                + " sequence=" + sequence
                + " markerField=" + GrimModdedBlockProxy.isProxyMarkerAvailable();
        logOnce("server-head:" + player.getUUID() + ":" + action + ":" + pos + ":" + state, message);
    }

    public static void logServerActionReturn(ServerPlayer player, ServerLevel level, BlockPos pos,
                                             Object action) {
        if (player == null || level == null || pos == null || atCap()) return;
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        if (!isModdedBlock(state)) return;
        String message = "ServerPlayerGameMode action=" + action
                + " target=" + formatPos(pos)
                + " returnedWithBlockStillPresent state=" + describeBlockState(state)
                + " gameMode=" + player.gameMode.getGameModeForPlayer();
        logOnce("server-return:" + player.getUUID() + ":" + action + ":" + pos + ":" + state, message);
    }

    public static void logServerDestroyEnter(ServerPlayer player, ServerLevel level, BlockPos pos) {
        if (player == null || level == null || pos == null || atCap()) return;
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        if (!isModdedBlock(state)) return;
        DESTROY_ENTERED.add(destroyKey(player, pos));
        String message = "ServerPlayerGameMode.destroyBlock enter target=" + formatPos(pos)
                + " state=" + describeBlockState(state)
                + " gameMode=" + player.gameMode.getGameModeForPlayer();
        logOnce("destroy-enter:" + player.getUUID() + ":" + pos + ":" + state, message);
    }

    public static void logServerDestroyResult(ServerPlayer player, ServerLevel level, BlockPos pos,
                                              boolean result) {
        if (player == null || level == null || pos == null) return;
        boolean moddedTarget = DESTROY_ENTERED.remove(destroyKey(player, pos));
        if (atCap()) return;
        if (result) {
            if (!moddedTarget) return;
            String message = "ServerPlayerGameMode.destroyBlock result=true target=" + formatPos(pos)
                    + " gameMode=" + player.gameMode.getGameModeForPlayer();
            logOnce("destroy-true:" + player.getUUID() + ":" + pos, message);
            return;
        }
        if (!level.isLoaded(pos)) return;
        BlockState state = level.getBlockState(pos);
        if (!moddedTarget && !isModdedBlock(state)) return;
        String message = "ServerPlayerGameMode.destroyBlock REJECTED result=false target="
                + formatPos(pos)
                + " state=" + describeBlockState(state)
                + " gameMode=" + player.gameMode.getGameModeForPlayer();
        logOnce("destroy-false:" + player.getUUID() + ":" + pos + ":" + state, message);
    }

    private static String destroyKey(ServerPlayer player, BlockPos pos) {
        return player.getUUID() + ":" + pos.asLong();
    }

    private static boolean isModdedBlock(BlockState state) {
        if (state == null) return false;
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id != null && !"minecraft".equals(id.getNamespace());
    }

    private static String describePosition(Object blockBreak) {
        Object position = GrimPacketEventsGuardRules.readField(blockBreak, "position");
        if (position == null) return "<none>";
        Object x = GrimPacketEventsGuardRules.readField(position, "x");
        Object y = GrimPacketEventsGuardRules.readField(position, "y");
        Object z = GrimPacketEventsGuardRules.readField(position, "z");
        return x + "," + y + "," + z;
    }

    private static String describeState(Object wrappedState) {
        if (wrappedState == null) return "null";
        Object type = GrimPacketEventsGuardRules.invokeNoArg(wrappedState, "getType");
        String typeName = type == null ? "null" : String.valueOf(type);
        return typeName + "(moddedProxy=" + GrimModdedBlockProxy.isModdedProxy(wrappedState) + ")";
    }

    private static String describeBlockState(BlockState state) {
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return (id == null ? state.toString() : id.toString())
                + "{class=" + state.getBlock().getClass().getName() + "}";
    }

    private static String formatPos(BlockPos pos) {
        return pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private static String immediateCaller() {
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        for (StackTraceElement element : trace) {
            String cls = element.getClassName();
            if (cls.equals(ModdedBlockBreakDiagnostics.class.getName())) continue;
            if (cls.equals("java.lang.Thread")) continue;
            if (cls.equals("ac.grim.grimac.utils.anticheat.update.BlockBreak")) continue;
            return cls + "#" + element.getMethodName();
        }
        return "<unknown>";
    }

    private static boolean atCap() {
        return LOGGED.size() >= MAX_LOGGED_KEYS;
    }

    private static void logOnce(String key, String message) {
        if (atCap()) return;
        if (!LOGGED.add(key)) return;
        LOGGER.info("relicbound: [ModdedBlockDiag] " + message);
    }
}
