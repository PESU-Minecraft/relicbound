package com.relicbound.util;

/**
 * Pure quest counter rules. Quest progress only ever moves forward and is
 * clamped to the quest target; a completed/claimed quest never regresses.
 */
public final class QuestProgress {
    private QuestProgress() {
    }

    /** Adds {@code delta} but never exceeds {@code target}. */
    public static int advance(int current, int delta, int target) {
        if (delta <= 0) return clamp(current, target);
        long next = (long) current + delta;
        return (int) Math.min(Math.max(0, target), Math.max(0L, next));
    }

    /** Raises progress to at least {@code value}, capped at {@code target}. */
    public static int raise(int current, int value, int target) {
        return Math.min(Math.max(0, target), Math.max(Math.max(0, current), value));
    }

    public static boolean completed(int previous, int next, int target) {
        return previous < target && next >= target;
    }

    public static boolean isComplete(int progress, int target) {
        return target > 0 && progress >= target;
    }

    private static int clamp(int value, int target) {
        return Math.min(Math.max(0, target), Math.max(0, value));
    }
}
