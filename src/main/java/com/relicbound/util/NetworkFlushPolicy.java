package com.relicbound.util;

import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Pure decision helper for {@code NetworkFlushCoalesceMixin}.
 *
 * <p>Only the void-promise {@code writeAndFlush(Object, ChannelPromise)}
 * path of {@code Connection.doSendPacket} may defer flushing to the once-per-
 * tick server flush. The non-null-listener {@code writeAndFlush(Object)} path
 * is never coalesced because vanilla relies on its flush completing before
 * the next packet (notably {@code setupCompression} before
 * {@code ClientboundLoginFinishedPacket}).</p>
 *
 * <p>Coalescing is additionally restricted to the server-side PLAY phase
 * ({@code ServerGamePacketListenerImpl}) so handshake, status, login and
 * configuration traffic, as well as every client-side connection, always use
 * vanilla flush behavior. Login compression in particular must never be
 * coalesced.</p>
 */
public final class NetworkFlushPolicy {
    private NetworkFlushPolicy() {
    }

    public static boolean shouldCoalesce(boolean configEnabled,
                                         PacketListener listener,
                                         Object msg) {
        if (!configEnabled) {
            return false;
        }
        if (!(listener instanceof ServerGamePacketListenerImpl)) {
            return false;
        }
        if (msg instanceof ClientboundLoginCompressionPacket) {
            return false;
        }
        return msg instanceof Packet<?> packet && !packet.isTerminal();
    }
}
