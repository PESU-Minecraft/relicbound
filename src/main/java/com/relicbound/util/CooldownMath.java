package com.relicbound.util;

/**
 * Pure cooldown arithmetic shared by the relic manager. Extracted so the
 * rounding/refund rules can be unit-tested without a Minecraft server.
 */
public final class CooldownMath {
    private CooldownMath() {
    }

    /** Absolute expiry timestamp for a fresh cooldown of {@code seconds}. */
    public static long expiry(long nowMillis, int seconds) {
        return nowMillis + Math.max(0, seconds) * 1000L;
    }

    /** Ceiling seconds remaining, or 0 when the cooldown is over. */
    public static int remainingSeconds(long untilMillis, long nowMillis) {
        long remaining = untilMillis - nowMillis;
        if (remaining <= 0L) return 0;
        return (int) ((remaining + 999L) / 1000L);
    }

    /**
     * Returns the new expiry after refunding {@code fraction} (0..1) of the
     * remaining cooldown. A fraction of 1.0 (or more) returns {@code nowMillis},
     * which callers treat as "cleared".
     */
    public static long refund(long untilMillis, long nowMillis, double fraction) {
        if (untilMillis <= nowMillis) return untilMillis;
        double clamped = Math.max(0.0, Math.min(1.0, fraction));
        if (clamped >= 1.0) return nowMillis;
        long remaining = untilMillis - nowMillis;
        return nowMillis + (long) (remaining * (1.0 - clamped));
    }
}
