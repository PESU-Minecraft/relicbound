package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelPromise;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Coalesces non-terminal outbound packet writes into the once-per-tick flush
 * performed by {@link ServerTickFlushMixin}.
 *
 * <p>Verified MC 26.2 bytecode: {@code Connection.doSendPacket(Packet,
 * ChannelFutureListener, boolean)} has exactly four write sites. When
 * {@code flush == true} the non-null-listener branch invokes
 * {@code Channel.writeAndFlush(Object)} and the void-promise branch invokes
 * {@code Channel.writeAndFlush(Object, ChannelPromise)}; when
 * {@code flush == false} vanilla already calls {@code Channel.write(...)}.
 * Only non-terminal packets are coalesced; terminal packets keep immediate
 * {@code writeAndFlush} semantics. Disabling the flag restores vanilla
 * behavior exactly. VMP's no-flush mixin only redirects old flush calls inside
 * {@code Connection.tick()} (the network event loop thread), not these writes
 * or the main-thread {@code flushChannel()} path.</p>
 */
@Mixin(Connection.class)
public class NetworkFlushCoalesceMixin {
    @Redirect(method = "doSendPacket(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At(value = "INVOKE",
                    target = "Lio/netty/channel/Channel;writeAndFlush(Ljava/lang/Object;)Lio/netty/channel/ChannelFuture;"))
    private ChannelFuture relicbound$coalesceSingleFlush(Channel channel, Object msg) {
        if (RelicboundMod.CONFIG != null
                && RelicboundMod.CONFIG.coalesceNetworkFlushes
                && msg instanceof Packet<?> packet
                && !packet.isTerminal()) {
            return channel.write(msg);
        }
        return channel.writeAndFlush(msg);
    }

    @Redirect(method = "doSendPacket(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At(value = "INVOKE",
                    target = "Lio/netty/channel/Channel;writeAndFlush(Ljava/lang/Object;Lio/netty/channel/ChannelPromise;)Lio/netty/channel/ChannelFuture;"))
    private ChannelFuture relicbound$coalesceVoidPromiseFlush(Channel channel, Object msg,
                                                               ChannelPromise promise) {
        if (RelicboundMod.CONFIG != null
                && RelicboundMod.CONFIG.coalesceNetworkFlushes
                && msg instanceof Packet<?> packet
                && !packet.isTerminal()) {
            return channel.write(msg, promise);
        }
        return channel.writeAndFlush(msg, promise);
    }
}
