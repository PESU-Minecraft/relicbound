package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConnectionListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.BooleanSupplier;

/**
 * Flushes each connected channel once at the end of the server tick after
 * worlds, {@code PlayerList.tick()} and the normal connection tick pass.
 *
 * <p>Verified MC 26.2 bytecode: {@code MinecraftServer.tickServer} returns at
 * its normal tail after {@code tickChildren}, whose final steps are
 * {@code tickConnection()} and {@code PlayerList.tick()}. It also has an
 * early {@code return} after {@code tickConnection()} when
 * {@code pause-when-empty-seconds} pauses an empty server, so this injector
 * targets {@code RETURN} instead of {@code TAIL} to flush on that path too.
 * {@code ServerConnectionListener.getConnections()} returns the active
 * connection list; the listener's own {@code tick()} synchronizes on that list
 * and skips {@code isConnecting()} channels. The same guard is used here
 * before calling {@code Connection.flushChannel()}, which schedules a flush on
 * the channel event loop without relying on VMP's disabled per-connection
 * flush call.</p>
 */
@Mixin(MinecraftServer.class)
public class ServerTickFlushMixin {
    @Inject(method = "tickServer(Ljava/util/function/BooleanSupplier;)V", at = @At("RETURN"))
    private void relicbound$flushNetworkOncePerTick(BooleanSupplier hasTimeLeft, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.coalesceNetworkFlushes) return;
        MinecraftServer server = (MinecraftServer) (Object) this;
        ServerConnectionListener listener = server.getConnection();
        if (listener == null) return;
        List<Connection> connections = listener.getConnections();
        if (connections == null) return;
        synchronized (connections) {
            for (int i = 0, size = connections.size(); i < size; i++) {
                Connection connection = connections.get(i);
                if (connection == null || connection.isConnecting() || !connection.isConnected()) continue;
                connection.flushChannel();
            }
        }
    }
}
