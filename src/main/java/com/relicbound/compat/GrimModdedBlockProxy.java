package com.relicbound.compat;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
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
 * leaves non-colliding modded states as air for movement parity. Both kinds of
 * proxy carry the mixin-added {@code relicbound$moddedProxy} marker so the
 * break guard can recognize a modded target directly from the deserialized
 * {@code BlockBreak.block} state without touching a server chunk off-thread.
 * Block-break checks for modded targets are skipped separately so proxy
 * hardness never false-flags/cancels tool-dependent blocks.</p>
 *
 * <p>All PacketEvents/GrimAC classes are optional server-side runtime types
 * and are accessed reflectively; the class is safe on the client where they
 * are absent.</p>
 */
public final class GrimModdedBlockProxy {
    private static final String MINECRAFT_NAMESPACE = "minecraft";
    private static final String PROXY_MARKER_FIELD = "relicbound$moddedProxy";

    private static final ConcurrentHashMap<Integer, BlockKind> BLOCK_KINDS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Object> STONE_PROXIES =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Object, Object> AIR_PROXIES =
            new ConcurrentHashMap<>();
    private static final Set<Object> MARKED_MODDED_BREAKS =
            Collections.newSetFromMap(new WeakHashMap<>());

    private static volatile boolean bridgeResolved;
    private static volatile Field stoneField;
    private static volatile Method createBlockState;
    private static volatile Method cloneState;

    private static volatile boolean markerFieldResolved;
    private static volatile Field proxyMarkerField;

    private enum BlockKind {
        VANILLA,
        NON_COLLIDING_MODDED,
        COLLIDING_MODDED
    }

    private GrimModdedBlockProxy() {
    }

    /**
     * Returns {@code mapped} for vanilla/unknown entries, otherwise a marked
     * proxy state: solid for modded blocks that have collision, or an AIR
     * clone for non-colliding modded blocks (plants, etc.).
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
        if (kind == BlockKind.VANILLA) return mapped;

        Object prototype = kind == BlockKind.COLLIDING_MODDED
                ? stoneProxy(clientVersion)
                : airProxy(clientVersion, mapped);
        if (prototype == null) return mapped;
        if (!copy) return prototype;

        Object cloned = cloneProxy(prototype);
        if (cloned == null) return prototype;
        setModdedProxyMarker(cloned);
        return cloned;
    }

    /** Package-private for unit testing the proxy-selection policy. */
    static boolean shouldProxyModdedBlock(boolean modded, boolean collisionEmpty) {
        return modded && !collisionEmpty;
    }

    /**
     * True when the target of a GrimAC {@code BlockBreak} is a modded block.
     * Uses only the proxy marker on the already-decoded block state, so it is
     * safe to call from the Netty packet thread.
     */
    public static boolean isModdedBlockBreak(Object blockBreak) {
        if (blockBreak == null) return false;
        try {
            Object block = GrimPacketEventsGuardRules.readField(blockBreak, "block");
            return isModdedProxy(block);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** True when the state carries the marker added by the PacketEvents mixin. */
    public static boolean isModdedProxy(Object state) {
        if (state == null) return false;
        Field field = proxyMarkerField();
        if (field == null) return false;
        try {
            return field.getBoolean(state);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /** Diagnostic helper: whether the mixin-added marker field is resolvable. */
    public static boolean isProxyMarkerAvailable() {
        return proxyMarkerField() != null;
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
        setModdedProxyMarker(created);
        Object existing = STONE_PROXIES.putIfAbsent(clientVersion, created);
        return existing != null ? existing : created;
    }

    private static Object airProxy(Object clientVersion, Object mapped) {
        Object cached = AIR_PROXIES.get(clientVersion);
        if (cached != null) return cached;
        Object created = cloneProxy(mapped);
        if (created == null) return null;
        setModdedProxyMarker(created);
        Object existing = AIR_PROXIES.putIfAbsent(clientVersion, created);
        return existing != null ? existing : created;
    }

    private static boolean setModdedProxyMarker(Object proxy) {
        if (proxy == null) return false;
        Field field = proxyMarkerField();
        if (field == null) return false;
        try {
            field.setBoolean(proxy, true);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Field proxyMarkerField() {
        if (markerFieldResolved) return proxyMarkerField;
        synchronized (GrimModdedBlockProxy.class) {
            if (markerFieldResolved) return proxyMarkerField;
            try {
                Class<?> wrappedState = Class.forName(
                        "com.github.retrooper.packetevents.protocol.world.states.WrappedBlockState");
                Field found = null;
                for (Field candidate : wrappedState.getDeclaredFields()) {
                    if (candidate.getType() == boolean.class
                            && (candidate.getName().equals(PROXY_MARKER_FIELD)
                            || candidate.getName().contains("moddedProxy"))) {
                        found = candidate;
                        break;
                    }
                }
                if (found != null) {
                    found.setAccessible(true);
                    proxyMarkerField = found;
                }
            } catch (Throwable ignored) {
                proxyMarkerField = null;
            } finally {
                markerFieldResolved = true;
            }
        }
        return proxyMarkerField;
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
        if (proxy == null) return null;
        resolveBridge();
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
