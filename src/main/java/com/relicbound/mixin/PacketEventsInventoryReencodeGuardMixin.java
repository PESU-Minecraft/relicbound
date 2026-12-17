package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Keeps item-carrying outbound packets byte-for-byte vanilla.
 *
 * <p>After listener dispatch, PacketEvents checks
 * {@code PacketSendEvent.getLastUsedWrapper()}. When it is non-null the encoder
 * clears the whole buffer and rewrites the packet from that wrapper. A wrapper
 * built from a modded item that PacketEvents cannot resolve is lossy: its item
 * fields default to {@code ItemStack.EMPTY}, so the rewrite sends AIR and the
 * real weapon disappears from the client hotbar even though the server still
 * has it.</p>
 *
 * <p>{@code SET_SLOT}, {@code WINDOW_ITEMS}, {@code SET_PLAYER_INVENTORY} and
 * {@code ENTITY_EQUIPMENT} always carry a real player item/armor stack, and
 * GrimAC only reads them for latency compensation. Returning {@code null} from
 * this redirect makes PacketEvents restore the original reader index and
 * forward the untouched vanilla bytes, which is exactly what the client needs.
 * Real packet cancellation (e.g. GrimAC's {@code CancelPacketException}) is
 * handled before this point and is never affected.</p>
 *
 * <p>All event/wrapper access is delegated to
 * {@link GrimPacketEventsGuardRules}, whose {@code ClassValue<MethodHandle>}
 * caches keep this {@code @Pseudo} mixin free of compile-time PacketEvents
 * types while avoiding per-packet reflection.</p>
 */
@Pseudo
@Mixin(targets = "com.github.retrooper.packetevents.util.PacketEventsImplHelper", remap = false)
public class PacketEventsInventoryReencodeGuardMixin {
    @Redirect(
            method = "handleClientBoundPacket(Ljava/lang/Object;Lcom/github/retrooper/packetevents/protocol/player/User;Ljava/lang/Object;Ljava/lang/Object;ZLcom/github/retrooper/packetevents/protocol/ConnectionState;Z)Lcom/github/retrooper/packetevents/event/PacketSendEvent;",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/github/retrooper/packetevents/event/PacketSendEvent;getLastUsedWrapper()Lcom/github/retrooper/packetevents/wrapper/PacketWrapper;"
            ),
            require = 0,
            remap = false
    )
    @Coerce
    private static Object relicbound$keepRawItemPacket(@Coerce Object event) {
        Object wrapper = GrimPacketEventsGuardRules.lastUsedWrapper(event);
        if (wrapper == null) return null;
        String packetType = GrimPacketEventsGuardRules.resolvePacketTypeName(event);
        if (!GrimPacketEventsGuardRules.shouldBypassWrapperReencode(packetType)) {
            return wrapper;
        }
        GrimPacketEventsGuardRules.logSuppressedReencode(packetType);
        return null;
    }
}
