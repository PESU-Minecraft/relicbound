package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Last-mile safety net for the PacketEvents encoder bundled inside GrimAC.
 *
 * <p>{@link GrimPacketEventsGuardMixin} prevents modded-registry
 * {@code PacketProcessException}s from escaping listener dispatch. If a future
 * PacketEvents code path still lets one escape, {@code PacketEncoder.exceptionCaught}
 * would call {@code ctx.channel().close()} without sending a
 * {@code ClientboundDisconnectPacket}. That leaves clients with
 * "Connection reset by peer" and the server with a null
 * {@code DisconnectionDetails}.
 *
 * <p>This mixin cancels only that specific class of failure (a
 * {@code PacketProcessException} whose chain names modded registry, item,
 * block-state or particle data). Real protocol errors, cancelled packets and
 * explicit invalid-disconnect feedback are left untouched.
 *
 * <p>Note: in PacketEvents 2.15.1 ({@code packetevents-fabric-common}) only
 * {@code PacketEncoder} overrides {@code exceptionCaught}; {@code PacketDecoder}
 * inherits Netty's default and has no {@code "Invalid packet"} kick of its own.
 * An inbound decode failure is fired down the pipeline and reaches this same
 * {@code PacketEncoder.exceptionCaught}, so this single safety net covers both
 * outbound item packets ({@code WINDOW_ITEMS}, {@code SET_SLOT}, ...) and
 * inbound item packets ({@code CLICK_WINDOW}, {@code CREATIVE_INVENTORY_ACTION},
 * ...).
 */
@Pseudo
@Mixin(targets = "io.github.retrooper.packetevents.handler.PacketEncoder", remap = false)
public class PacketEventsEncoderGuardMixin {
    @Inject(method = "exceptionCaught", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void relicbound$avoidSilentEncoderClose(@Coerce Object ctx,
                                                       @Coerce Throwable throwable,
                                                       CallbackInfo callbackInfo) {
        if (GrimPacketEventsGuardRules.shouldSuppressEncoderClose(throwable)) {
            GrimPacketEventsGuardRules.logSuppressedEncoderClose(throwable);
            callbackInfo.cancel();
        }
    }
}
