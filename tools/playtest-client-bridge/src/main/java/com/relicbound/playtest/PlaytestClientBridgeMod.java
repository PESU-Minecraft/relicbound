package com.relicbound.playtest;

import net.fabricmc.api.ClientModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Dev-only client entrypoint for the Relicbound headless playtest bridge.
 *
 * <p>The bridge is a strict no-op unless the JVM is started with
 * {@code -Drelicbound.playtest.bridgePort=<port>} where {@code port > 0}. It is only
 * ever intended to run inside disposable staging clients, never in the
 * production client pack.</p>
 */
public final class PlaytestClientBridgeMod implements ClientModInitializer {
    public static final String PORT_PROPERTY = "relicbound.playtest.bridgePort";

    private static final Logger LOG = LoggerFactory.getLogger("relicbound-playtest-bridge");

    private BridgeHttpServer server;

    @Override
    public void onInitializeClient() {
        int port = parsePort(System.getProperty(PORT_PROPERTY));
        if (port <= 0) {
            LOG.info("[relicbound-playtest-bridge] disabled (pass -D{}=<port> to enable)", PORT_PROPERTY);
            return;
        }

        try {
            server = new BridgeHttpServer(port);
            server.start();
            LOG.info("[relicbound-playtest-bridge] listening on http://127.0.0.1:{}", port);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                BridgeHttpServer current = server;
                if (current != null) {
                    current.stop();
                }
            }, "relicbound-playtest-bridge-stop"));
        } catch (Throwable t) {
            LOG.error("[relicbound-playtest-bridge] failed to start on 127.0.0.1:{}", port, t);
        }
    }

    static int parsePort(String raw) {
        if (raw == null) {
            return -1;
        }
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
