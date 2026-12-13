package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CooldownMathTest {
    @Test
    void expiryAddsWholeSeconds() {
        assertEquals(1_000L, CooldownMath.expiry(0L, 1));
        assertEquals(12_000L, CooldownMath.expiry(2_000L, 10));
    }

    @Test
    void remainingSecondsRoundsUp() {
        assertEquals(10, CooldownMath.remainingSeconds(10_000L, 0L));
        assertEquals(1, CooldownMath.remainingSeconds(10_000L, 9_001L));
        assertEquals(1, CooldownMath.remainingSeconds(10_000L, 9_999L));
        assertEquals(0, CooldownMath.remainingSeconds(10_000L, 10_000L));
        assertEquals(0, CooldownMath.remainingSeconds(10_000L, 12_000L));
    }

    @Test
    void refundKeepsFractionOfRemainingTime() {
        // 10s left, refund 50% -> 5s left.
        assertEquals(15_000L, CooldownMath.refund(20_000L, 10_000L, 0.5));
        // 10s left, refund 25% -> 7.5s left.
        assertEquals(17_500L, CooldownMath.refund(20_000L, 10_000L, 0.25));
        // Full refund clears immediately.
        assertEquals(10_000L, CooldownMath.refund(20_000L, 10_000L, 1.0));
        // Over-refund clamps to a full clear.
        assertEquals(10_000L, CooldownMath.refund(20_000L, 10_000L, 2.0));
        // Negative refunds are a no-op.
        assertEquals(20_000L, CooldownMath.refund(20_000L, 10_000L, -1.0));
        // An already-expired cooldown stays expired.
        assertEquals(5_000L, CooldownMath.refund(5_000L, 10_000L, 0.5));
    }
}
