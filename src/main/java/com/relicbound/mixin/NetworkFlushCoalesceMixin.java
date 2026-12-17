package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.util.NetworkFlushPolicy;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Coalesces non-terminal outbound server PLAY packets into the once-per-tick
 * flush performed by {@link ServerTickFlushMixin}.
 *
 * <p>Verified MC 26.2 bytecode: {@code Connection.doSendPacket(Packet,
 * ChannelFutureListener, boolean)} has exactly four write sites. When
 * {@code flush == true} the non-null-listener branch invokes
 * {@code Channel.writeAndFlush(Object)} and the void-promise branch invokes
 * {@code Channel.writeAndFlush(Object, ChannelPromise)}; when
 * {@code flush == false} vanilla already calls {@code Channel.write(...)}.
 * The non-null-listener branch is intentionally left untouched: vanilla uses
 * its completion listener for protocol-critical work such as
 * {@code setupCompression} after {@code ClientboundLoginCompressionPacket};
 * deferring that flush lets {@code ClientboundLoginFinishedPacket} race
 * ahead uncompressed and breaks login with a zlib inflate error.</p>
 *
 * <p>Only the void-promise branch coalesces, and only when all of the
 * following hold: the optimization flag is enabled, the connection's active
 * listener is a server-side PLAY listener ({@code ServerGamePacketListenerImpl},
 * so handshake/status/login/configuration and all client connections are
 * no-ops), and the message is a non-terminal packet. Terminal packets keep
 * immediate {@code writeAndFlush} semantics. Disabling the flag restores
 * vanilla behavior exactly.</p>
 */
@Mixin(Connection.class)
public class NetworkFlushCoalesceMixin {
    @Shadow
    private volatile PacketListener packetListener;

    @Redirect(method = "doSendPacket(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At(value = "INVOKE",
                    target = "Lio/netty/channel/Channel;writeAndFlush(Ljava/lang/Object;Lio/netty/channel/ChannelPromise;)Lio/netty/channel/ChannelFuture;"))
    private ChannelFuture relicbound$coalesceVoidPromiseFlush(Channel channel, Object msg,
                                                               ChannelPromise promise) {
        boolean enabled = RelicboundMod.CONFIG != null
                && RelicboundMod.CONFIG.coalesceNetworkFlushes;
        if (NetworkFlushPolicy.shouldCoalesce(enabled, this.packetListener, msg)) {
            return channel.write(msg, promise);
        }
        return channel.writeAndFlush(msg, promise);
    }
}
