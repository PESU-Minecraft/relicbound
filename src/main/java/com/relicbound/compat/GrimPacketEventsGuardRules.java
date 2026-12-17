package com.relicbound.compat;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Pure, reflection-only rules for the GrimAC/PacketEvents guard.
 *
 * <p>This class lives in {@code com.relicbound.compat}, <em>not</em> in the
 * mixin package. Mixin refuses to load any class from a configured mixin
 * package through the normal class loader ("is in a defined mixin package ...
 * and cannot be referenced directly"), so a helper referenced by a mixin must
 * live outside {@code com.relicbound.mixin}. Keeping it separate also means
 * Mixin forbids no non-private static fields here and the rules can be
 * unit-tested without PacketEvents on the test classpath.</p>
 */
public final class GrimPacketEventsGuardRules {
    private static final Logger LOGGER = Logger.getLogger("relicbound");

    /** Failures that must never be swallowed, even when wrapped in a decode exception. */
    public static final Set<String> PROTECTED_FAILURES = Set.of(
            "CancelPacketException",
            "InvalidDisconnectPacketSend"
    );

    /** Only the NBT codec failure class itself is a reliable inbound signal. */
    private static final Set<String> NBT_DECODE_FAILURES = Set.of(
            "NbtCodecException"
    );

    /**
     * Message fragments that clearly identify a modded-registry / unknown-item
     * decode, e.g. "Unknown registry key ...", "No item type mapped...",
     * "Can't resolve #1539 (V_26_2) in 'minecraft:item'", "empty item stack
     * template". Bare NPE/IAE messages never match.
     *
     * <p>The {@code resolve #} entry is the exact S2.8 shape.
     * {@code PacketWrapper.readMappedEntity} routes through
     * {@code IRegistry.apply}, which calls {@code getByIdOrThrow} and throws
     * {@code IllegalArgumentException("Can't resolve #<id> (<version>) in
     * '<registry>'")} for a modded item id. That message contains neither
     * "unknown" nor "mapped", so it used to escape the guard, reach
     * {@code PacketEncoder.exceptionCaught} and kick the player with
     * "Invalid packet". The registry-key tokens keep the check tied to a
     * registry lookup while covering every modded registry (item, block,
     * entity type, particle type, data component type).</p>
     */
    private static final String[] MODDED_DECODE_TOKENS = {
            // Unresolved registry / item / block / particle lookups only. Bare
            // words like "unknown", "missing", "mapped" or "registry" used to
            // swallow genuinely malformed protocol errors, so every token below
            // is tied to a concrete registry/item/block/particle failure phrase.
            "can't resolve",
            "cannot resolve",
            "unable to resolve",
            "unmapped",
            "unknown registry entry",
            "unknown registry key",
            "unknown registry id",
            "missing registry entry",
            "no item type mapped",
            "no block type mapped",
            "no particle type mapped",
            "no entity type mapped",
            "itemtypes.getmapped",
            "statetypes.getmapped",
            "blockstatetypes.getmapped",
            "particlestypes.getmapped",
            "getmappedbyid",
            "resolve #",                 // IRegistry.getByIdOrThrow: "Can't resolve #<id> (<ver>) in '<registry>'"
            "in 'minecraft:item'",
            "in 'minecraft:block'",
            "in 'minecraft:block_state'",
            "in 'minecraft:block_entity_type'",
            "in 'minecraft:entity_type'",
            "in 'minecraft:enchantment'",
            "in 'minecraft:particle_type'",
            "in 'minecraft:data_component_type'",
            "in 'minecraft:worldgen/biome'",
            "in 'minecraft:mob_effect'",
            "in 'minecraft:sound_event'",
            "in 'minecraft:painting_variant'",
            "syncedtags.getblocks",
            "failed to encode itemstack", // GrimAC Fabric*ConversionUtil
            "empty item stack template",
            "nbtcodecexception",
            "betterend:amber_sphere",
            "relicbound:"
    };

    /**
     * Registry-resolution prefixes emitted by {@code IRegistry}'s
     * {@code getByIdOrThrow} / {@code getByNameOrThrow}. Kept separate from
     * {@link #MODDED_DECODE_TOKENS} so the check is explicit about the
     * "Can't resolve ... in '&lt;registry&gt;'" shape used by PacketEvents 2.15+
     * (both the numeric {@code #id} form and the named form).
     */
    private static final String[] UNRESOLVED_REGISTRY_PREFIXES = {
            "can't resolve #",
            "cannot resolve #",
            "unable to resolve #",
            "can't resolve '",
            "cannot resolve '",
            "unable to resolve '"
    };

    /**
     * Real {@code PacketType.Play.Server} / {@code PacketType.Configuration.Server}
     * names that carry modded item, block-state, registry, recipe, tag or
     * advancement data. These are the exact values returned by
     * {@code event.getPacketType().getName()} (which is {@code Enum.name()}).
     *
     * <p>This set is used for tests and log classification only. Outbound
     * failures are forwarded for <em>every</em> packet type because outbound
     * data never feeds GrimAC's movement verdicts; a future PacketEvents packet
     * type must not be able to reconnect the silent-close bug.</p>
     */
    public static final Set<String> KNOWN_MODDED_OUTBOUND_PACKETS = Set.of(
            // configuration state
            "REGISTRY_DATA",
            "CONFIGURATION_END",
            "UPDATE_TAGS",
            "DECLARE_COMMANDS",
            "UPDATE_ENABLED_FEATURES",
            "RESOURCE_PACK_SEND",
            "SELECT_KNOWN_PACKS",
            "SERVER_LINKS",
            "SHOW_DIALOG",
            // play state
            "WINDOW_ITEMS",
            "SET_SLOT",
            "INVENTORY",
            "OPEN_WINDOW",
            "MERCHANT_OFFERS",
            "SET_COOLDOWN",
            "ENTITY_EQUIPMENT",
            "ENTITY_METADATA",
            "ENTITY_PROPERTIES",
            "SPAWN_ENTITY",
            "SPAWN_LIVING_ENTITY",
            "SPAWN_PLAYER",
            "SPAWN_EXPERIENCE_ORB",
            "CHUNK_DATA",
            "MAP_CHUNK_BULK",
            "TAGS",
            "DECLARE_RECIPES",
            "UPDATE_RECIPES",
            "UPDATE_ADVANCEMENTS",
            "JOIN_GAME",
            "RESPAWN",
            "BLOCK_ENTITY_DATA",
            "BLOCK_ENTITY",
            "MAP_DATA",
            "PARTICLE",
            "UPDATE_ATTRIBUTES",
            "PLAYER_INFO",
            "PLAYER_INFO_UPDATE",
            "PLAYER_INFO_REMOVE",
            "BOSS_BAR",
            "SCOREBOARD_OBJECTIVE",
            "TEAMS",
            "SET_TITLE_TEXT",
            "SET_TITLE_SUBTITLE",
            "ACTION_BAR",
            "SYSTEM_CHAT",
            "CHAT_MESSAGE"
    );

    /**
     * Inbound packet types that can carry an item stack or inventory payload.
     * Movement/attack/position/keep-alive packets are intentionally absent so
     * GrimAC's anti-cheat checks are never weakened.
     */
    public static final Set<String> GUARDED_INBOUND_PACKETS = Set.of(
            "CLICK_WINDOW",
            "CLICK_WINDOW_BUTTON",
            "CREATIVE_INVENTORY_ACTION",
            "HELD_ITEM_CHANGE",
            "PLAYER_BLOCK_PLACEMENT",
            "USE_ITEM",
            "USE_ITEM_ON",
            "PLAYER_DIGGING",
            "SET_BEACON_EFFECT",
            "EDIT_BOOK",
            "PICK_ITEM",
            "PICK_ITEM_FROM_BLOCK",
            "PICK_ITEM_FROM_ENTITY",
            "NAME_ITEM",
            "SELECT_TRADE",
            "SET_DISPLAYED_RECIPE",
            "RECIPE_BOOK_DATA",
            "SET_RECIPE_BOOK_STATE",
            "ADVANCEMENT_TAB",
            "INTERACT_ENTITY",
            "QUERY_BLOCK_NBT",
            "QUERY_ENTITY_NBT",
            "SLOT_STATE_CHANGE",
            "SELECT_BUNDLE_ITEM",
            "CUSTOM_CLICK_ACTION"
    );

    /**
     * Outbound packets that carry a real item stack for the player's own
     * inventory or equipment. PacketEvents re-encodes an outbound packet from
     * its cached wrapper whenever a listener touched it; when that wrapper was
     * built from a modded item whose registry id PacketEvents cannot resolve,
     * the re-encode writes {@code ItemStack.EMPTY} (AIR) and the weapon vanishes
     * from the client hotbar. For these packet types the raw vanilla bytes are
     * always the safe source of truth.
     */
    public static final Set<String> INVENTORY_RESYNC_PACKETS = Set.of(
            "SET_SLOT",
            "WINDOW_ITEMS",
            "SET_PLAYER_INVENTORY",
            "ENTITY_EQUIPMENT"
    );

    /** Sentinel wrapper so ClassValue never caches a raw null lookup. */
    private record HandleRef(MethodHandle handle) {
        static final HandleRef NONE = new HandleRef(null);
    }

    private record EventAccess(MethodHandle getPacketType, MethodHandle getByteBuf,
                               MethodHandle getLastUsedWrapper) {
    }

    private record PacketTypeAccess(MethodHandle getName) {
    }

    private record BufferAccess(MethodHandle getter, MethodHandle setter) {
    }

    private static final ClassValue<EventAccess> EVENT_ACCESS = new ClassValue<>() {
        @Override
        protected EventAccess computeValue(Class<?> type) {
            return new EventAccess(
                    optionalHandle(type, "getPacketType", 0),
                    optionalHandle(type, "getByteBuf", 0),
                    optionalHandle(type, "getLastUsedWrapper", 0));
        }
    };

    private static final ClassValue<PacketTypeAccess> PACKET_TYPE_ACCESS = new ClassValue<>() {
        @Override
        protected PacketTypeAccess computeValue(Class<?> type) {
            return new PacketTypeAccess(optionalHandle(type, "getName", 0));
        }
    };

    private static final ClassValue<BufferAccess> BUFFER_ACCESS = new ClassValue<>() {
        @Override
        protected BufferAccess computeValue(Class<?> type) {
            return new BufferAccess(
                    optionalHandle(type, "readerIndex", 0),
                    optionalHandle(type, "readerIndex", 1));
        }
    };

    private static final ClassValue<HandleRef> IS_EMPTY_METHODS = new ClassValue<>() {
        @Override
        protected HandleRef computeValue(Class<?> type) {
            MethodHandle handle = optionalHandle(type, "isEmpty", 0);
            return handle == null ? HandleRef.NONE : new HandleRef(handle);
        }
    };

    private static final ClassValue<HandleRef> FROM_FABRIC_ITEM_STACK_METHODS = new ClassValue<>() {
        @Override
        protected HandleRef computeValue(Class<?> type) {
            return new HandleRef(requiredHandle(type, "fromFabricItemStack", 1));
        }
    };

    private static final ClassValue<HandleRef> CALL_EVENT_METHODS = new ClassValue<>() {
        @Override
        protected HandleRef computeValue(Class<?> type) {
            return new HandleRef(requiredHandle(type, "callEvent", 2));
        }
    };

    private static final ClassValue<HandleRef> SET_LAST_WRAPPER_METHODS = new ClassValue<>() {
        @Override
        protected HandleRef computeValue(Class<?> type) {
            MethodHandle handle = optionalHandle(type, "setLastUsedWrapper", 1);
            return handle == null ? HandleRef.NONE : new HandleRef(handle);
        }
    };

    private static final Set<String> LOGGED_FAILURES = ConcurrentHashMap.newKeySet();
    /** One vanilla inventory resync request per player per second at most. */
    private static final long VANILLA_RESYNC_THROTTLE_MS = 1000L;
    private static final ConcurrentHashMap<UUID, Long> LAST_VANILLA_RESYNC = new ConcurrentHashMap<>();

    private GrimPacketEventsGuardRules() {
    }

    /**
     * Outbound failures are always safe to forward. Inbound failures are only
     * forwarded for item/inventory/entity-metadata packets and a decode failure
     * that names modded registry/NBT data.
     */
    public static boolean shouldForwardFailure(boolean outbound, String packetType, Throwable failure) {
        if (outbound) {
            return true;
        }
        return isGuardedInboundPacket(packetType) && isModdedInboundDecodeFailure(failure);
    }

    public static boolean isGuardedInboundPacket(String packetType) {
        return packetType != null && GUARDED_INBOUND_PACKETS.contains(packetType);
    }

    /** True when the name is a real PacketType name known to carry modded data. */
    public static boolean isKnownModdedOutboundPacket(String packetType) {
        return packetType != null && KNOWN_MODDED_OUTBOUND_PACKETS.contains(packetType);
    }

    /** True for outbound packets whose payload is a real player item stack. */
    public static boolean isInventoryResyncPacket(String packetType) {
        return packetType != null && INVENTORY_RESYNC_PACKETS.contains(packetType);
    }

    /**
     * PacketEvents must forward these packets raw, even when a listener left a
     * decoded wrapper behind. A modded item cannot be faithfully re-encoded, so
     * re-encoding can only risk erasing it with AIR.
     */
    public static boolean shouldBypassWrapperReencode(String packetType) {
        return isInventoryResyncPacket(packetType);
    }

    /**
     * Exact corruption shape: a non-empty native (Minecraft) stack converted to
     * an empty PacketEvents stack because the modded item id could not be
     * resolved. GrimAC must never use that AIR value in a resync.
     */
    public static boolean isCorruptEmptyConversion(boolean nativeEmpty, boolean convertedEmpty) {
        return !nativeEmpty && convertedEmpty;
    }

    /** Reflective {@code ItemStack.isEmpty()} for either stack implementation. */
    public static boolean isStackEmpty(Object stack) {
        if (stack == null) return true;
        MethodHandle method = IS_EMPTY_METHODS.get(stack.getClass()).handle();
        if (method == null) return false;
        try {
            return (boolean) method.invoke(stack);
        } catch (Throwable e) {
            return false;
        }
    }

    /** Short, safe description of a stack for one-time diagnostics. */
    public static String describeStack(Object stack) {
        if (stack == null) return "null";
        if (isStackEmpty(stack)) return "empty";
        try {
            String text = String.valueOf(stack);
            return text.length() > 120 ? text.substring(0, 120) + "..." : text;
        } catch (RuntimeException e) {
            return stack.getClass().getSimpleName();
        }
    }

    /**
     * Throttled permission to schedule one clean vanilla inventory resync for a
     * player after a corrupt modded conversion. Runs at most once per second so
     * a per-tick inventory read cannot spam full-state packets.
     */
    public static boolean shouldRequestVanillaResync(UUID playerId, long nowMs) {
        if (playerId == null) return false;
        final boolean[] granted = {false};
        LAST_VANILLA_RESYNC.compute(playerId, (id, previous) -> {
            if (previous != null && nowMs - previous < VANILLA_RESYNC_THROTTLE_MS) {
                return previous;
            }
            granted[0] = true;
            return nowMs;
        });
        return granted[0];
    }

    /** The event's cached wrapper, resolved without a PacketEvents class dependency. */
    public static Object lastUsedWrapper(Object event) {
        if (event == null) return null;
        MethodHandle method = EVENT_ACCESS.get(event.getClass()).getLastUsedWrapper();
        if (method == null) return null;
        try {
            return method.invoke(event);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Clears {@code ProtocolPacketEvent.lastUsedWrapper} once on the exception
     * recovery path. Uses a ClassValue-cached MethodHandle; never throws.
     */
    public static boolean clearLastUsedWrapper(Object event) {
        if (event == null) return false;
        MethodHandle method = SET_LAST_WRAPPER_METHODS.get(event.getClass()).handle();
        if (method == null) return false;
        try {
            method.invoke(event, (Object) null);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    /** Dispatches {@code EventContainer.callEvent(event, resetBuffer)} via a cached MethodHandle. */
    public static void invokeCallEvent(Object container, Object event, Runnable resetBuffer) {
        if (container == null) {
            throw new IllegalStateException("relicbound: cannot dispatch PacketEvents callEvent");
        }
        MethodHandle method = CALL_EVENT_METHODS.get(container.getClass()).handle();
        try {
            method.invoke(container, event, resetBuffer);
        } catch (Throwable cause) {
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IllegalStateException(
                    "relicbound: cannot dispatch PacketEvents callEvent", cause);
        }
    }

    private static Method findMethodOrNull(Class<?> type, String name, int parameterCount) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == parameterCount) {
                return method;
            }
        }
        return null;
    }

    private static MethodHandle optionalHandle(Class<?> type, String name, int parameterCount) {
        return unreflectOrNull(findMethodOrNull(type, name, parameterCount));
    }

    private static MethodHandle requiredHandle(Class<?> type, String name, int parameterCount) {
        Method method = findMethod(type, name, parameterCount);
        MethodHandle handle = unreflectOrNull(method);
        if (handle == null) {
            throw new IllegalStateException(
                    "relicbound: PacketEvents method " + name + "(" + parameterCount
                            + " args) is not accessible on " + type.getName());
        }
        return handle;
    }

    private static MethodHandle unreflectOrNull(Method method) {
        if (method == null) return null;
        try {
            return MethodHandles.publicLookup().unreflect(method);
        } catch (IllegalAccessException | RuntimeException publicFailure) {
            try {
                if (method.trySetAccessible()) {
                    return MethodHandles.lookup().unreflect(method);
                }
            } catch (IllegalAccessException | RuntimeException ignored) {
                // Try the declaring class's private lookup as a last resort.
            }
            try {
                return MethodHandles.privateLookupIn(
                        method.getDeclaringClass(), MethodHandles.lookup()).unreflect(method);
            } catch (IllegalAccessException | RuntimeException ignored) {
                // Fall back to an equivalent public declaration on a supertype
                // (e.g. a package-private Netty ByteBuf implementation).
                return accessibleEquivalent(method.getDeclaringClass(),
                        method.getName(), method.getParameterTypes());
            }
        }
    }

    private static MethodHandle accessibleEquivalent(Class<?> type, String name,
                                                     Class<?>[] parameterTypes) {
        if (type == null) return null;
        try {
            Method declared = type.getMethod(name, parameterTypes);
            return MethodHandles.publicLookup().unreflect(declared);
        } catch (NoSuchMethodException | IllegalAccessException | RuntimeException ignored) {
            // Keep walking supertypes below.
        }
        for (Class<?> iface : type.getInterfaces()) {
            MethodHandle handle = accessibleEquivalent(iface, name, parameterTypes);
            if (handle != null) return handle;
        }
        return accessibleEquivalent(type.getSuperclass(), name, parameterTypes);
    }

    /**
     * Resolves the exact {@code PacketType.getName()} value (the enum constant
     * name), not a wrapper/listener class name. {@code getName()} is a default
     * method on {@code PacketTypeCommon}; {@code String.valueOf()} is only the
     * fallback for older PacketEvents builds.
     */
    public static String resolvePacketTypeName(Object event) {
        Object type = getPacketType(event);
        if (type == null) {
            return "UNKNOWN";
        }
        MethodHandle method = PACKET_TYPE_ACCESS.get(type.getClass()).getName();
        if (method != null) {
            try {
                Object name = method.invoke(type);
                if (name != null) {
                    return String.valueOf(name);
                }
            } catch (Throwable ignored) {
                // Fall back to the enum toString() below.
            }
        }
        return String.valueOf(type);
    }

    /**
     * Returns the raw Netty {@code ByteBuf} carried by a PacketEvents protocol
     * event, or {@code null} when this event/build has no buffer. Never throws:
     * the guard has to keep working on older PacketEvents builds.
     */
    public static Object eventBuffer(Object event) {
        if (event == null) return null;
        MethodHandle method = EVENT_ACCESS.get(event.getClass()).getByteBuf();
        if (method == null) return null;
        try {
            return method.invoke(event);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Snapshot {@code ByteBuf.readerIndex()} so it can be restored after a
     * failed decode. Returns {@code -1} when unavailable.
     */
    public static int captureReaderIndex(Object buffer) {
        if (buffer == null) return -1;
        MethodHandle getter = BUFFER_ACCESS.get(buffer.getClass()).getter();
        if (getter == null) return -1;
        try {
            return (int) getter.invoke(buffer);
        } catch (Throwable e) {
            return -1;
        }
    }

    /**
     * Restore {@code ByteBuf.readerIndex(int)} to a previously captured value.
     * This is what keeps the original vanilla/Fabric packet bytes intact when
     * PacketEvents has advanced the reader over a modded item id before failing.
     *
     * @return true when the index was restored
     */
    public static boolean restoreReaderIndex(Object buffer, int readerIndex) {
        if (buffer == null || readerIndex < 0) return false;
        MethodHandle setter = BUFFER_ACCESS.get(buffer.getClass()).setter();
        if (setter == null) return false;
        try {
            setter.invoke(buffer, readerIndex);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }

    private static Object getPacketType(Object event) {
        if (event == null) return null;
        MethodHandle method = EVENT_ACCESS.get(event.getClass()).getPacketType();
        if (method == null) return null;
        try {
            return method.invoke(event);
        } catch (Throwable e) {
            return null;
        }
    }

    private static Method findMethod(Class<?> type, String name, int parameterCount) {
        for (Method method : type.getMethods()) {
            if (method.getName().equals(name)
                    && method.getParameterCount() == parameterCount) {
                return method;
            }
        }
        throw new IllegalStateException(
                "relicbound: PacketEvents method " + name + "(" + parameterCount
                        + " args) not found on " + type.getName());
    }

    /**
     * Inbound failures are only a known modded-registry decode when the NBT
     * codec itself failed, or the exception chain's message names the missing
     * registry / item type / template. A plain failed cast or NPE is rethrown.
     */
    public static boolean isModdedInboundDecodeFailure(Throwable failure) {
        if (containsAny(failure, NBT_DECODE_FAILURES)) {
            return true;
        }
        return matchesModdedDecodeText(throwableChainText(failure));
    }

    private static boolean matchesModdedDecodeText(String combined) {
        // Exact PacketEvents IRegistry shape first: "Can't resolve #1539
        // (V_26_2) in 'minecraft:item'" or "Can't resolve 'mod:id' in
        // 'minecraft:item'". These are always modded client/server registry
        // mismatches, never genuine protocol corruption.
        for (String prefix : UNRESOLVED_REGISTRY_PREFIXES) {
            if (combined.contains(prefix)) return true;
        }
        for (String token : MODDED_DECODE_TOKENS) {
            if (combined.contains(token)) return true;
        }
        return false;
    }

    /**
     * Safety net used by {@link PacketEventsEncoderGuardMixin}. Only a
     * {@code PacketProcessException} whose chain names modded registry, item,
     * block-state or particle data is safe to suppress; every other encoder
     * fault keeps PacketEvents' normal close/kick behaviour.
     *
     * <p>This is the second half of the S2.8 fix: even if the inbound dispatch
     * guard cannot forward a wrapper failure (e.g. a future PacketEvents build
     * changes the call shape), a modded-item
     * {@code "Can't resolve #<id> ... in 'minecraft:item'"} failure must never
     * reach PacketEvents' {@code "Invalid packet"} disconnect.</p>
     */
    public static boolean shouldSuppressEncoderClose(Throwable throwable) {
        if (throwable == null || containsAny(throwable, PROTECTED_FAILURES)) {
            return false;
        }
        if (!containsAny(throwable, Set.of("PacketProcessException"))) {
            return false;
        }
        if (containsAny(throwable, NBT_DECODE_FAILURES)) {
            return true;
        }
        return matchesModdedDecodeText(throwableChainText(throwable));
    }

    private static String throwableChainText(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth++ < 32) {
            text.append(current.getClass().getSimpleName()).append(' ');
            String message = current.getMessage();
            if (message != null) text.append(message).append(' ');
            Throwable cause = current.getCause();
            if (cause == current) break;
            current = cause;
        }
        return text.toString().toLowerCase(Locale.ROOT);
    }

    public static boolean containsAny(Throwable throwable, Set<String> simpleNames) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth++ < 32) {
            if (simpleNames.contains(current.getClass().getSimpleName())) {
                return true;
            }
            Throwable cause = current.getCause();
            if (cause == current) break;
            current = cause;
        }
        return false;
    }

    public static void logOnce(boolean outbound, String packetType, Throwable failure) {
        logOnceThrottled(outbound ? "outbound" : "inbound", packetType, failure);
    }

    static void logOnceThrottled(String direction, String packetType, Throwable failure) {
        String key = direction + ":" + packetType;
        if (!LOGGED_FAILURES.add(key)) {
            return;
        }
        String detail = isKnownModdedOutboundPacket(packetType)
                ? "modded data" : "a packet process failure";
        LOGGER.log(Level.INFO,
                "relicbound: GrimAC/PacketEvents could not decode " + detail
                        + " on " + direction + " packet " + packetType
                        + "; forwarding the raw packet unchanged. Further reports for this"
                        + " packet type are suppressed. (" + failure.getClass().getSimpleName() + ")");
    }

    public static void logSuppressedEncoderClose(Throwable throwable) {
        String key = "encoder-close:" + throwable.getClass().getSimpleName();
        if (!LOGGED_FAILURES.add(key)) {
            return;
        }
        LOGGER.log(Level.WARNING,
                "relicbound: suppressed a PacketEvents encoder channel close caused by a"
                        + " modded-registry decode failure; the connection stays open."
                        + " Further reports for this failure type are suppressed."
                        + " (" + throwable.getClass().getSimpleName() + ")");
    }

    /**
     * Logs the exact S5/x modded-item conversion failure once per stack shape.
     * The conversion itself returns AIR; the guard then requests a clean vanilla
     * inventory sync so the client keeps the real item.
     */
    public static void logCorruptItemConversion(String stackText) {
        String key = "conversion:" + stackText;
        if (!LOGGED_FAILURES.add(key)) return;
        LOGGER.log(Level.WARNING,
                "relicbound: GrimAC could not convert modded ItemStack [" + stackText + "] to"
                        + " PacketEvents; suppressing the empty resync and requesting a vanilla"
                        + " inventory sync so the real item stays on the client.");
    }

    public static void logVanillaResync(UUID playerId) {
        String key = "vanilla-resync:" + playerId;
        if (!LOGGED_FAILURES.add(key)) return;
        LOGGER.log(Level.INFO,
                "relicbound: queued a clean vanilla inventory sync for " + playerId
                        + " after a corrupt modded-item conversion.");
    }

    /** One-time diagnostic when a corrupted re-encode is replaced by raw bytes. */
    public static void logSuppressedReencode(String packetType) {
        String key = "reencode:" + packetType;
        if (!LOGGED_FAILURES.add(key)) return;
        LOGGER.log(Level.INFO,
                "relicbound: kept the raw vanilla bytes for outbound " + packetType
                        + " instead of a PacketEvents re-encode built from a modded item.");
    }

    /** Reads a declared field (or inherited) reflectively; {@code null} when absent. */
    public static Object readField(Object target, String name) {
        if (target == null || name == null) return null;
        for (Class<?> type = target.getClass(); type != null; type = type.getSuperclass()) {
            try {
                java.lang.reflect.Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (NoSuchFieldException ignored) {
                // Keep walking the hierarchy.
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
        return null;
    }

    /** Invokes a public no-arg method through a MethodHandle; {@code null} when absent. */
    public static Object invokeNoArg(Object target, String name) {
        if (target == null || name == null) return null;
        MethodHandle method = unreflectOrNull(findMethodOrNull(target.getClass(), name, 0));
        if (method == null) return null;
        try {
            return method.invoke(target);
        } catch (Throwable e) {
            return null;
        }
    }

    /**
     * Invokes GrimAC's {@code IFabricConversionUtil.fromFabricItemStack(Object)}
     * reflectively for the {@code readContents} redirect. The returned object is
     * a PacketEvents {@code ItemStack} (kept as {@link Object} so the rules
     * stay free of PacketEvents compile-time types).
     */
    public static Object invokeFabricItemStackConversion(Object conversionUtil, Object nativeStack) {
        if (conversionUtil == null) return null;
        try {
            MethodHandle method = FROM_FABRIC_ITEM_STACK_METHODS
                    .get(conversionUtil.getClass()).handle();
            return method.invoke(conversionUtil, nativeStack);
        } catch (RuntimeException e) {
            throw e;
        } catch (Error e) {
            throw e;
        } catch (Throwable cause) {
            throw new IllegalStateException(
                    "relicbound: fromFabricItemStack failed", cause);
        }
    }
}
