package com.relicbound.event;

import java.util.UUID;

/**
 * Pure state transition for the shared King of the Hill hill meter.
 *
 * <p>The meter belongs to the hill, not to a single player: it is stored as
 * capture-seconds in {@code 0..kothCaptureSeconds} and advances only while the
 * ring is uncontested. An empty ring pauses the meter for
 * {@code kothDecayGraceSeconds}, then slowly decays it at
 * {@code kothDecayRatePercent} of capture speed down to a 0.0 floor. A
 * contested ring pauses the meter (no gain and no decay).</p>
 *
 * <p>This helper is the production logic called by
 * {@code EventManager.tickKoth}; keep it free of Minecraft server types so the
 * rules stay deterministically testable in plain JUnit.</p>
 */
public final class KothProgressRules {
    public static final double CAPTURE_PER_SECOND = 1.0;
    public static final int DEFAULT_DECAY_GRACE_SECONDS = 5;
    public static final int DEFAULT_DECAY_RATE_PERCENT = 50;
    public static final int MIN_DECAY_GRACE_SECONDS = 0;
    public static final int MAX_DECAY_GRACE_SECONDS = 60;
    public static final int MIN_DECAY_RATE_PERCENT = 10;
    public static final int MAX_DECAY_RATE_PERCENT = 100;

    public enum Phase {
        /** Uncontested ring: progress is increasing. */
        CAPTURING,
        /** Hostile players on the hill: progress is paused. */
        CONTESTED,
        /** Empty ring, still inside the grace period: progress is frozen. */
        GRACE,
        /** Empty ring, after grace: progress is decaying toward 0. */
        DECAYING,
        /** Progress 0.0 and holder cleared (neutral hill). */
        NEUTRAL
    }

    /**
     * Result of one once-per-second hill tick.
     *
     * @param progress     clamped shared meter in capture-seconds
     * @param emptySeconds consecutive ticks the ring has been empty (0 when occupied)
     * @param phase        resulting display/state phase
     * @param won          true when an uncontested tick reached the capture cap
     */
    public record TickResult(double progress, int emptySeconds, Phase phase, boolean won) {
    }

    private KothProgressRules() {
    }

    /** Sanitizes the configured grace period to its documented 0..60s range. */
    public static int sanitizeGraceSeconds(int value) {
        return Math.max(MIN_DECAY_GRACE_SECONDS, Math.min(MAX_DECAY_GRACE_SECONDS, value));
    }

    /** Sanitizes the configured decay rate to its documented 10..100% range. */
    public static int sanitizeDecayRatePercent(int value) {
        return Math.max(MIN_DECAY_RATE_PERCENT, Math.min(MAX_DECAY_RATE_PERCENT, value));
    }

    /**
     * Picks the current ring lead: keep the incumbent holder when they are
     * still in the ring, otherwise relay the display/lead to the first ring
     * player (ally or enemy). Returns null for an empty ring.
     */
    public static <T> T selectLead(java.util.List<T> ring, UUID currentHolder,
                                   java.util.function.Function<T, UUID> idOf) {
        if (ring == null || ring.isEmpty()) return null;
        if (currentHolder != null) {
            for (T candidate : ring) {
                if (currentHolder.equals(idOf.apply(candidate))) return candidate;
            }
        }
        return ring.get(0);
    }

    /**
     * Advances the shared meter by one second.
     *
     * @param progress          current meter in capture-seconds
     * @param emptySeconds      consecutive empty-ring ticks already elapsed
     * @param ringEmpty         true when no eligible player is in the ring
     * @param contested         true when 2+ non-allied players are in the ring
     * @param captureSeconds    capture duration cap (config kothCaptureSeconds)
     * @param decayGraceSeconds grace before decay starts (config kothDecayGraceSeconds)
     * @param decayRatePercent  decay speed as % of capture speed (config kothDecayRatePercent)
     * @return the next state; never mutates the caller's state
     */
    public static TickResult tick(double progress,
                                  int emptySeconds,
                                  boolean ringEmpty,
                                  boolean contested,
                                  double captureSeconds,
                                  int decayGraceSeconds,
                                  int decayRatePercent) {
        double cap = (Double.isFinite(captureSeconds) && captureSeconds >= 1.0)
                ? captureSeconds : 1.0;
        double current = Double.isFinite(progress)
                ? Math.max(0.0, Math.min(cap, progress)) : 0.0;
        int grace = sanitizeGraceSeconds(decayGraceSeconds);
        int ratePercent = sanitizeDecayRatePercent(decayRatePercent);

        if (!ringEmpty) {
            if (contested) {
                // Hostile ring: pause both capture and decay; holder is left untouched.
                return new TickResult(current, 0, Phase.CONTESTED, false);
            }
            double next = Math.min(cap, current + CAPTURE_PER_SECOND);
            return new TickResult(next, 0, Phase.CAPTURING, next >= cap);
        }

        int empty = emptySeconds >= Integer.MAX_VALUE
                ? Integer.MAX_VALUE : Math.max(0, emptySeconds) + 1;
        if (empty <= grace) {
            return new TickResult(current, empty,
                    current <= 0.0 ? Phase.NEUTRAL : Phase.GRACE, false);
        }
        double decay = CAPTURE_PER_SECOND * (ratePercent / 100.0);
        double next = Math.max(0.0, current - decay);
        return new TickResult(next, empty,
                next <= 0.0 ? Phase.NEUTRAL : Phase.DECAYING, false);
    }
}
