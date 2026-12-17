package com.relicbound.util;

import net.minecraft.network.ConnectionProtocol;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.PacketType;
import net.minecraft.network.protocol.login.ClientboundLoginCompressionPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Regression tests for the player-login zlib crash:
 * {@code ClientboundLoginCompressionPacket} must never be coalesced because
 * vanilla's non-null-listener {@code writeAndFlush(Object)} path must run its
 * {@code setupCompression} completion listener before
 * {@code ClientboundLoginFinishedPacket} is encoded. Coalescing is restricted
 * to server-side PLAY void-promise writes in the first place.
 */
class NetworkFlushCoalesceTest {
    private static final Path MIXIN_DIR = Path.of("src/main/java/com/relicbound/mixin");

    @Test
    void flushCoalesceMixinNeverRedirectsSingleArgWriteAndFlush() throws Exception {
        String source = Files.readString(
                MIXIN_DIR.resolve("NetworkFlushCoalesceMixin.java"), StandardCharsets.UTF_8);

        assertFalse(source.contains("writeAndFlush(Ljava/lang/Object;)Lio/netty/channel/ChannelFuture;"),
                "the listener-bearing Channel.writeAndFlush(Object) call must stay vanilla");
        assertFalse(source.contains("relicbound$coalesceSingleFlush"),
                "the old single-argument writeAndFlush redirect must be removed");
        assertTrue(source.contains(
                        "writeAndFlush(Ljava/lang/Object;Lio/netty/channel/ChannelPromise;)Lio/netty/channel/ChannelFuture;"),
                "only the void-promise writeAndFlush(Object, ChannelPromise) call may be redirected");
        assertTrue(source.contains("private volatile PacketListener packetListener;"),
                "the mixin must shadow Connection.packetListener");
        assertTrue(source.contains("@Shadow"),
                "packetListener must be a @Shadow field");
        assertTrue(source.contains("NetworkFlushPolicy.shouldCoalesce"),
                "the redirect must delegate to the tested pure policy helper");
    }

    @Test
    void flushCoalesceMixinHasExactlyOneRedirectOnVoidPromiseBranch() throws Exception {
        String source = Files.readString(
                MIXIN_DIR.resolve("NetworkFlushCoalesceMixin.java"), StandardCharsets.UTF_8);
        int redirects = source.split("@Redirect\\s*\\(", -1).length - 1;
        assertTrue(redirects == 1, "expected exactly one @Redirect (void-promise branch), got " + redirects);
        int writeAndFlushTargets = source.split(
                "target = \"Lio/netty/channel/Channel;writeAndFlush", -1).length - 1;
        assertTrue(writeAndFlushTargets == 1,
                "expected exactly one writeAndFlush target, got " + writeAndFlushTargets);
    }

    @Test
    void tickFlushMixinUsesReturnSoPausedServerEarlyReturnFlushes() throws Exception {
        String source = Files.readString(
                MIXIN_DIR.resolve("ServerTickFlushMixin.java"), StandardCharsets.UTF_8);
        assertTrue(source.contains("@At(\"RETURN\")"),
                "tickServer injector must run at RETURN to cover pause-when-empty early return");
        assertFalse(source.contains("@At(\"TAIL\")"),
                "tickServer injector must not miss the early return via TAIL");
        assertTrue(source.contains("isConnecting()") && source.contains("isConnected()"),
                "connection guards must remain intact");
    }

    @Test
    void configDisabledNeverCoalesces() throws Exception {
        ServerGamePacketListenerImpl playListener = allocate(ServerGamePacketListenerImpl.class);
        assertFalse(NetworkFlushPolicy.shouldCoalesce(
                false, playListener, new FakePacket(false)));
    }

    @Test
    void nullListenerNeverCoalesces() {
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, null, new FakePacket(false)));
    }

    @Test
    void nonPlayListenersNeverCoalesce() throws Exception {
        PacketListener loginLike = new StubPacketListener();
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, loginLike, new FakePacket(false)));
        assertFalse(NetworkFlushPolicy.shouldCoalesce(
                true, loginLike, new ClientboundLoginCompressionPacket(256)));
        assertFalse(NetworkFlushPolicy.shouldCoalesce(
                true, loginLike, new ClientboundLoginCompressionPacket(-1)));

        // Client-side packet listener must never be treated as server PLAY.
        Class<?> clientListener = Class.forName(
                "net.minecraft.client.multiplayer.ClientPacketListener",
                false, NetworkFlushCoalesceTest.class.getClassLoader());
        assertFalse(ServerGamePacketListenerImpl.class.isAssignableFrom(clientListener));
        PacketListener clientLike = new StubPacketListener() {
            @Override
            public PacketFlow flow() {
                return PacketFlow.CLIENTBOUND;
            }

            @Override
            public ConnectionProtocol protocol() {
                return ConnectionProtocol.PLAY;
            }
        };
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, clientLike, new FakePacket(false)));
    }

    @Test
    void loginCompressionPacketNeverCoalescesEvenWhenNonTerminal() throws Exception {
        ServerGamePacketListenerImpl playListener = allocate(ServerGamePacketListenerImpl.class);
        ClientboundLoginCompressionPacket compression = new ClientboundLoginCompressionPacket(256);
        assertFalse(compression.isTerminal(), "login compression packet is non-terminal in vanilla");
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, playListener, compression),
                "login compression must never be coalesced");
    }

    @Test
    void terminalPacketsNeverCoalesce() throws Exception {
        ServerGamePacketListenerImpl playListener = allocate(ServerGamePacketListenerImpl.class);
        FakePacket terminal = new FakePacket(true);
        assertTrue(terminal.isTerminal());
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, playListener, terminal));
    }

    @Test
    void nonPacketObjectsNeverCoalesce() throws Exception {
        ServerGamePacketListenerImpl playListener = allocate(ServerGamePacketListenerImpl.class);
        assertFalse(NetworkFlushPolicy.shouldCoalesce(true, playListener, "not a packet"));
    }

    @Test
    void serverPlayNonTerminalPacketCoalesces() throws Exception {
        ServerGamePacketListenerImpl playListener = allocate(ServerGamePacketListenerImpl.class);
        assertTrue(playListener instanceof PacketListener);
        assertTrue(NetworkFlushPolicy.shouldCoalesce(
                true, playListener, new FakePacket(false)));
    }

    private static <T> T allocate(Class<T> type) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field theUnsafe = unsafeClass.getDeclaredField("theUnsafe");
        theUnsafe.setAccessible(true);
        Object unsafe = theUnsafe.get(null);
        Method allocateInstance = unsafeClass.getMethod("allocateInstance", Class.class);
        return type.cast(allocateInstance.invoke(unsafe, type));
    }

    private static final class FakePacket implements Packet<PacketListener> {
        private final boolean terminal;

        FakePacket(boolean terminal) {
            this.terminal = terminal;
        }

        @Override
        public PacketType<? extends Packet<PacketListener>> type() {
            return null;
        }

        @Override
        public void handle(PacketListener listener) {
        }

        @Override
        public boolean isTerminal() {
            return terminal;
        }
    }

    private static class StubPacketListener implements PacketListener {
        @Override
        public PacketFlow flow() {
            return PacketFlow.SERVERBOUND;
        }

        @Override
        public ConnectionProtocol protocol() {
            return ConnectionProtocol.LOGIN;
        }

        @Override
        public void onDisconnect(DisconnectionDetails details) {
        }

        @Override
        public boolean isAcceptingMessages() {
            return true;
        }
    }
}
