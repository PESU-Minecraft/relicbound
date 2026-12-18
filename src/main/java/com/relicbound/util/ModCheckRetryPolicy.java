package com.relicbound.util;

/**
 * Pure retry policy for the client mod-check handshake.
 *
 * <p>The client cannot know whether a send actually reached the server:
 * EasyAuth cancels serverbound custom payloads from unauthenticated players,
 * and the play channel may not be negotiated yet. It therefore re-sends on a
 * fixed cadence until the server sends {@code ModCheckAckPayload}, or until a
 * bounded number of attempts is reached.</p>
 */
public final class ModCheckRetryPolicy {
    /** Cadence between handshake sends. */
    public static final long RETRY_INTERVAL_MILLIS = 2_000L;
    /**
     * 60 attempts x 2s = 120s of retries. The server's mod-check timeout is
     * 150s ({@code RelicboundMod.MOD_CHECK_TIMEOUT_MILLIS = 150_000L}), so this
     * client retry window is intentionally bounded below that cap; the server
     * timeout remains authoritative for unresponsive clients.
     */
    public static final int MAX_ATTEMPTS = 60;

    private ModCheckRetryPolicy() {
    }

    /** True when another send is allowed and the cadence has elapsed. */
    public static boolean canAttempt(int attempts, long nowMillis, long nextAttemptAtMillis) {
        return attempts < MAX_ATTEMPTS && nowMillis >= nextAttemptAtMillis;
    }

    /** True once every allowed attempt has been consumed. */
    public static boolean exhausted(int attempts) {
        return attempts >= MAX_ATTEMPTS;
    }

    /** Timestamp for the next attempt. */
    public static long nextAttemptAt(long nowMillis) {
        return nowMillis + RETRY_INTERVAL_MILLIS;
    }

    /** Seconds covered by the full retry window (for log messages). */
    public static long totalWindowSeconds() {
        return MAX_ATTEMPTS * RETRY_INTERVAL_MILLIS / 1000L;
    }
}
