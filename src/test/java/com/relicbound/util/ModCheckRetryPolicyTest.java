package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Unit tests for the client handshake retry policy (pure, no Minecraft). */
class ModCheckRetryPolicyTest {

    @Test
    void firstAttemptIsImmediate() {
        assertTrue(ModCheckRetryPolicy.canAttempt(0, 1_000L, 0L));
    }

    @Test
    void cadenceBlocksSendsBeforeTwoSeconds() {
        long next = ModCheckRetryPolicy.nextAttemptAt(10_000L);
        assertEquals(12_000L, next);
        assertFalse(ModCheckRetryPolicy.canAttempt(1, 11_999L, next));
        assertTrue(ModCheckRetryPolicy.canAttempt(1, 12_000L, next));
    }

    @Test
    void exhaustedAfterMaxAttempts() {
        assertFalse(ModCheckRetryPolicy.exhausted(ModCheckRetryPolicy.MAX_ATTEMPTS - 1));
        assertTrue(ModCheckRetryPolicy.exhausted(ModCheckRetryPolicy.MAX_ATTEMPTS));
        assertFalse(ModCheckRetryPolicy.canAttempt(
                ModCheckRetryPolicy.MAX_ATTEMPTS, 999_999L, 0L));
    }

    @Test
    void windowOutlastsEasyAuthAndServerTimeout() {
        // EasyAuth kicks unauthenticated players after 60s and the server's
        // mod-check timeout is 90s; the client retry window must outlast both.
        assertTrue(ModCheckRetryPolicy.totalWindowSeconds() >= 90L,
                "retry window must exceed the 90s server timeout");
        assertEquals(120L, ModCheckRetryPolicy.totalWindowSeconds());
    }

    @Test
    void maxAttemptsMatchesLongServerWindow() {
        assertEquals(60, ModCheckRetryPolicy.MAX_ATTEMPTS);
    }
}
