package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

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
 * through cached {@code ClassValue<MethodHandle>} lookups.
 */
@Pseudo
@Mixin(targets = "com.github.retrooper.packetevents.event.EventManager", remap = false)
public class GrimPacketEventsGuardMixin {
    private static final Logger LOGGER = Logger.getLogger("relicbound");

    private static final String PACKET_SEND_EVENT =
            "com.github.retrooper.packetevents.event.PacketSendEvent";
    private static final String PACKET_RECEIVE_EVENT =
            "com.github.retrooper.packetevents.event.PacketReceiveEvent";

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
            GrimPacketEventsGuardRules.invokeCallEvent(container, event, resetBuffer);
            // Happy path: PacketEvents already resets the buffer after each
            // listener, so there is nothing to restore on every normal packet.
        } catch (RuntimeException | Error failure) {
            // Recovery path only: a failed decode can leave the reader parked
            // on the modded item id. Reset it once more (and restore our
            // snapshot as a belt-and-braces fallback) so the original
            // vanilla/Fabric bytes are always forwarded intact.
            runResetBuffer(resetBuffer);
            GrimPacketEventsGuardRules.restoreReaderIndex(buffer, readerIndex);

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

    private static boolean clearLastUsedWrapper(Object event) {
        if (GrimPacketEventsGuardRules.clearLastUsedWrapper(event)) return true;
        LOGGER.log(Level.FINE,
                "relicbound: could not clear PacketEvents lastUsedWrapper");
        return false;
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
