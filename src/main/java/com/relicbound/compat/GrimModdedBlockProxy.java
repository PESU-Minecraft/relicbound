package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * PacketEvents/GrimAC compatibility bridge for modded block states.
 *
 * <p>GrimAC's PacketEvents copy only ships vanilla block-state mappings.
 * Chunk palettes and outbound block updates carrying a modded global state id
 * decode to {@code WrappedBlockState.AIR}; GrimAC then believes modded
 * terrain is air, rejecting movement on it and cancelling block breaks via
 * checks such as {@code AirLiquidBreak}. This bridge maps modded server block
 * states with collision to a benign solid vanilla proxy ({@code STONE}) and
 * leaves non-colliding modded states as air for movement parity. Block-break
 * checks for modded targets are skipped separately so proxy hardness never
 * false-flags/cancels tool-dependent blocks.</p>
 *
 * <p>All PacketEvents/GrimAC classes are optional server-side runtime types
 * and are accessed reflectively; the class is safe on the client where they
 * are absent.</p>
 */
public final class GrimModdedBlockProxy {
    private static final String MINECRAFT_NAMESPACE = "minecraft";

    private static final ConcurrentHashMap<Integer, BlockKind> BLOCK_KINDS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Object> STONE_PROXIES =
            new ConcurrentHashMap<>();
    private static final Set<Object> MARKED_MODDED_BREAKS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile boolean bridgeResolved;
    private static volatile Field stoneField;
    private static volatile Method createBlockState;
    private static volatile Method cloneState;

    private enum BlockKind {
        VANILLA,
        NON_COLLIDING_MODDED,
        COLLIDING_MODDED
    }

    private GrimModdedBlockProxy() {
    }

    /**
     * Returns {@code mapped} for vanilla/unknown entries, otherwise a solid
     * vanilla proxy state for modded blocks that have collision, or the
     * original AIR mapping for non-colliding modded blocks (plants, etc.).
     */
    public static Object proxyModdedBlockState(Object clientVersion, int globalId,
                                               Object mapped, boolean copy) {
        if (clientVersion == null || globalId <= 0) return mapped;
        BlockKind kind;
        try {
            kind = BLOCK_KINDS.computeIfAbsent(globalId, GrimModdedBlockProxy::classifyGlobalId);
        } catch (RuntimeException ignored) {
            return mapped;
        }
        if (kind != BlockKind.COLLIDING_MODDED) return mapped;

        Object proxy = stoneProxy(clientVersion);
        if (proxy == null) return mapped;
        if (!copy) return proxy;
        Object cloned = cloneProxy(proxy);
        return cloned != null ? cloned : proxy;
    }

    /** Package-private for unit testing the proxy-selection policy. */
    static boolean shouldProxyModdedBlock(boolean modded, boolean collisionEmpty) {
        return modded && !collisionEmpty;
    }

    /** True when the target of a GrimAC {@code BlockBreak} is a modded block. */
    public static boolean isModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return false;
        try {
            Object grimPlayer = GrimPacketEventsGuardRules.readField(blockBreak, "player");
            if (grimPlayer == null) return false;
            Object platformPlayer = GrimPacketEventsGuardRules.readField(grimPlayer, "platformPlayer");
            Object nativePlayer = GrimPacketEventsGuardRules.invokeNoArg(platformPlayer, "getNative");
            if (!(nativePlayer instanceof ServerPlayer serverPlayer)) return false;

            Object position = GrimPacketEventsGuardRules.readField(blockBreak, "position");
            if (position == null) return false;
            Object x = GrimPacketEventsGuardRules.readField(position, "x");
            Object y = GrimPacketEventsGuardRules.readField(position, "y");
            Object z = GrimPacketEventsGuardRules.readField(position, "z");
            if (!(x instanceof Integer ix) || !(y instanceof Integer iy) || !(z instanceof Integer iz)) {
                return false;
            }
            BlockPos pos = new BlockPos(ix, iy, iz);
            ServerLevel level = serverPlayer.level();
            LevelChunk chunk = level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4);
            BlockState state = chunk != null
                    ? chunk.getBlockState(pos)
                    : level.getBlockState(pos);
            Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
            return id != null && !MINECRAFT_NAMESPACE.equals(id.getNamespace());
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Remembers a modded digging event so its deferred post-flying checks are
     * also skipped even if the server has already turned the block into air.
     */
    public static void markModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return;
        synchronized (MARKED_MODDED_BREAKS) {
            MARKED_MODDED_BREAKS.add(blockBreak);
        }
    }

    /** Returns and clears the modded marker for this exact digging event. */
    public static boolean consumeModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return false;
        synchronized (MARKED_MODDED_BREAKS) {
            return MARKED_MODDED_BREAKS.remove(blockBreak);
        }
    }

    private static BlockKind classifyGlobalId(int globalId) {
        try {
            BlockState state = blockStateById(globalId);
            if (state == null || !isModdedBlock(state)) return BlockKind.VANILLA;

            boolean collisionEmpty = false;
            try {
                VoxelShape shape = state.getCollisionShape(
                        EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
                collisionEmpty = shape != null && shape.isEmpty();
            } catch (Throwable ignored) {
                // Be conservative: treat an unknown shape as colliding.
            }
            return shouldProxyModdedBlock(true, collisionEmpty)
                    ? BlockKind.COLLIDING_MODDED
                    : BlockKind.NON_COLLIDING_MODDED;
        } catch (Throwable ignored) {
            return BlockKind.VANILLA;
        }
    }

    private static BlockState blockStateById(int globalId) {
        try {
            return Block.BLOCK_STATE_REGISTRY.byId(globalId);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private static boolean isModdedBlock(BlockState state) {
        Identifier id = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        return id != null && !MINECRAFT_NAMESPACE.equals(id.getNamespace());
    }

    private static Object stoneProxy(Object clientVersion) {
        Object cached = STONE_PROXIES.get(clientVersion);
        if (cached != null) return cached;
        Object created = createStoneProxy(clientVersion);
        if (created == null) return null;
        Object existing = STONE_PROXIES.putIfAbsent(clientVersion, created);
        return existing != null ? existing : created;
    }

    private static Object createStoneProxy(Object clientVersion) {
        resolveBridge();
        Field field = stoneField;
        Method create = createBlockState;
        if (field == null || create == null) return null;
        try {
            Object stoneType = field.get(null);
            if (stoneType == null) return null;
            return create.invoke(stoneType, clientVersion);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object cloneProxy(Object proxy) {
        Method clone = cloneState;
        if (clone == null) return null;
        try {
            return clone.invoke(proxy);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void resolveBridge() {
        if (bridgeResolved) return;
        synchronized (GrimModdedBlockProxy.class) {
            if (bridgeResolved) return;
            try {
                Class<?> stateTypes = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.type.StateTypes");
                Class<?> stateType = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.type.StateType");
                Class<?> clientVersionClass = Class.forName(
                        "com.github.retrooper.packetevents.protocol.player.ClientVersion");
                Class<?> wrappedState = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState");
                stoneField = stateTypes.getField("STONE");
                createBlockState = stateType.getMethod("createBlockState", clientVersionClass);
                cloneState = wrappedState.getMethod("clone");
            } catch (Throwable ignored) {
                stoneField = null;
                createBlockState = null;
                cloneState = null;
            } finally {
                bridgeResolved = true;
            }
        }
    }
}
