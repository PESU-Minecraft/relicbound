package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Optional GrimAC/PacketEvents compatibility guard.
 *
 * <p>PacketEvents 2.15.x (bundled inside GrimAC) only knows vanilla item,
 * block, particle and registry data. GrimAC listeners construct
 * {@code WrapperPlayServer*} objects inside {@code PacketSendEvent} /
 * {@code PacketReceiveEvent} dispatch. A wrapper that touches modded data
 * throws from its constructor, and {@code PacketWrapper} wraps that failure in
 * a {@code PacketProcessException}.
 *
 * <p>There are exactly two outcomes when that exception escapes:
 * <ul>
 *   <li>{@code EventContainer.callEvent} stores the {@code PacketProcessException}
 *       and rethrows it after the listener loop (other {@link Throwable}s are
 *       logged and swallowed). This is why the fatal failure is silent in the
 *       server log.</li>
 *   <li>{@code io.github.retrooper.packetevents.handler.PacketEncoder.exceptionCaught}
 *       sees {@code PacketProcessException}, calls {@code ctx.channel().close()}
 *       without a useful {@code DisconnectionDetails}, and the player is dropped
 *       with "Connection reset by peer".</li>
 * </ul>
 *
 * <p>This mixin intercepts the single {@code EventContainer.callEvent} dispatch
 * point. For outbound ({@code PacketSendEvent}) traffic it is always safe to
 * skip the anti-cheat wrapper and forward the raw packet: GrimAC never derives
 * movement decisions from outbound data. For inbound ({@code PacketReceiveEvent})
 * traffic it only tolerates item/inventory/entity-metadata packet types and a
 * clearly modded-registry/NBT decode failure, so movement, attack, position,
 * keep-alive and bad-packet checks keep their original behaviour.
 *
 * <p>{@code CancelPacketException} and {@code InvalidDisconnectPacketSend} are
 * always rethrown so GrimAC's own protection logic keeps working.
 *
 * <p>The target is a {@code @Pseudo} mixin and this class deliberately has no
 * compile-time PacketEvents imports: PacketEvents is a bundled dependency that
 * is not on this mod's compile classpath, and event classes are reached
 * reflectively with cached {@link Method} handles.
 */
@Pseudo
@Mixin(targets = "com.github.retrooper.packetevents.event.EventManager", remap = false)
public class GrimPacketEventsGuardMixin {
    private static final Logger LOGGER = Logger.getLogger("relicbound");

    private static final String PACKET_SEND_EVENT =
            "com.github.retrooper.packetevents.event.PacketSendEvent";
    private static final String PACKET_RECEIVE_EVENT =
            "com.github.retrooper.packetevents.event.PacketReceiveEvent";

    private static final ConcurrentHashMap<Class<?>, Method> CALL_EVENT_METHODS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Class<?>, Method> SET_LAST_WRAPPER_METHODS = new ConcurrentHashMap<>();

    /**
     * Redirects the single {@code EventContainer.callEvent(PacketEvent, Runnable)}
     * dispatch inside
     * {@code EventManager.callEvent(PacketEvent, Runnable, boolean)}. All other
     * {@code callEvent} overloads are left untouched.
     */
    @Redirect(
            method = "callEvent(Lcom/github/retrooper/packetevents/event/PacketEvent;Ljava/lang/Runnable;Z)V",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/github/retrooper/packetevents/event/EventContainer;callEvent(Lcom/github/retrooper/packetevents/event/PacketEvent;Ljava/lang/Runnable;)V"
            ),
            require = 0,
            remap = false
    )
    private void relicbound$guardModdedDecodeFailure(@Coerce Object container,
                                                        @Coerce Object event,
                                                        Runnable resetBuffer) {
        Object buffer = GrimPacketEventsGuardRules.eventBuffer(event);
        int readerIndex = GrimPacketEventsGuardRules.captureReaderIndex(buffer);
        try {
            invokeCallEvent(container, event, resetBuffer);
        } catch (RuntimeException failure) {
            if (GrimPacketEventsGuardRules.containsAny(
                    failure, GrimPacketEventsGuardRules.PROTECTED_FAILURES)) {
                // GrimAC cancellation / disconnect feedback must keep its semantics.
                throw failure;
            }

            boolean outbound = isInstanceOf(event.getClass(), PACKET_SEND_EVENT);
            boolean inbound = isInstanceOf(event.getClass(), PACKET_RECEIVE_EVENT);
            if (!outbound && !inbound) {
                throw failure;
            }

            String packetType = GrimPacketEventsGuardRules.resolvePacketTypeName(event);
            if (!GrimPacketEventsGuardRules.shouldForwardFailure(outbound, packetType, failure)) {
                throw failure;
            }

            if (!clearLastUsedWrapper(event)) {
                // Without clearing the wrapper the helper could try to re-encode
                // through the half-decoded wrapper; keep vanilla failure behaviour.
                throw failure;
            }
            GrimPacketEventsGuardRules.logOnce(outbound, packetType, failure);
            // Returning normally lets PacketEventsImplHelper restore the reader
            // index and forward the raw, untouched packet.
        } finally {
            // PacketEvents calls resetBuffer after every listener, but a failed
            // decode can leave the reader parked on the modded item id. Reset it
            // once more (and restore our snapshot as a belt-and-braces fallback)
            // so the original vanilla/Fabric bytes are always forwarded intact.
            runResetBuffer(resetBuffer);
            GrimPacketEventsGuardRules.restoreReaderIndex(buffer, readerIndex);
        }
    }

    private static void runResetBuffer(Runnable resetBuffer) {
        if (resetBuffer == null) return;
        try {
            resetBuffer.run();
        } catch (RuntimeException e) {
            LOGGER.log(Level.FINE,
                    "relicbound: PacketEvents buffer reset failed", e);
        }
    }

    private static void invokeCallEvent(Object container, Object event, Runnable resetBuffer) {
        Method method = CALL_EVENT_METHODS.computeIfAbsent(container.getClass(),
                type -> findMethod(type, "callEvent", 2));
        try {
            method.invoke(container, event, resetBuffer);
        } catch (InvocationTargetException e) {
            rethrow(e.getCause());
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("relicbound: cannot dispatch PacketEvents callEvent", e);
        }
    }

    private static boolean clearLastUsedWrapper(Object event) {
        try {
            Method method = SET_LAST_WRAPPER_METHODS.computeIfAbsent(event.getClass(),
                    type -> findMethod(type, "setLastUsedWrapper", 1));
            method.invoke(event, (Object) null);
            return true;
        } catch (ReflectiveOperationException | RuntimeException e) {
            LOGGER.log(Level.FINE,
                    "relicbound: could not clear PacketEvents lastUsedWrapper", e);
            return false;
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

    private static void rethrow(Throwable cause) {
        if (cause instanceof RuntimeException runtime) throw runtime;
        if (cause instanceof Error error) throw error;
        throw new IllegalStateException(cause);
    }

    private static boolean isInstanceOf(Class<?> type, String className) {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            if (current.getName().equals(className)) {
                return true;
            }
        }
        return false;
    }
}
