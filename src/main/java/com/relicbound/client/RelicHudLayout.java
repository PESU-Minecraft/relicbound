package com.relicbound.client;

import java.util.Locale;

/** Pure corner/offset layout helper for the Relicbound HUD. */
public final class RelicHudLayout {
    public enum Corner {
        TOP_LEFT,
        TOP_RIGHT,
        BOTTOM_LEFT,
        BOTTOM_RIGHT
    }

    private static final String OFF = "off";

    private RelicHudLayout() {
    }

    /** Parses a corner name; returns null for explicit "off" or invalid input. */
    public static Corner parseCorner(String raw) {
        if (raw == null) return null;
        return switch (normalize(raw)) {
            case "top_left", "topleft", "tl" -> Corner.TOP_LEFT;
            case "top_right", "topright", "tr" -> Corner.TOP_RIGHT;
            case "bottom_left", "bottomleft", "bl" -> Corner.BOTTOM_LEFT;
            case "bottom_right", "bottomright", "br" -> Corner.BOTTOM_RIGHT;
            default -> null;
        };
    }

    public static boolean isOff(String raw) {
        String normalized = normalize(raw);
        return normalized.equals("off") || normalized.equals("none")
                || normalized.equals("hidden") || normalized.equals("disabled")
                || normalized.isEmpty();
    }

    /** Returns the effective corner; unknown values fall back to bottom_right. */
    public static Corner configuredCorner(String raw) {
        if (isOff(raw)) return null;
        Corner corner = parseCorner(raw);
        return corner != null ? corner : Corner.BOTTOM_RIGHT;
    }

    public static String canonicalName(Corner corner) {
        if (corner == null) return OFF;
        return switch (corner) {
            case TOP_LEFT -> "top_left";
            case TOP_RIGHT -> "top_right";
            case BOTTOM_LEFT -> "bottom_left";
            case BOTTOM_RIGHT -> "bottom_right";
        };
    }

    public static boolean isTop(Corner corner) {
        return corner == Corner.TOP_LEFT || corner == Corner.TOP_RIGHT;
    }

    public static boolean isLeft(Corner corner) {
        return corner == Corner.TOP_LEFT || corner == Corner.BOTTOM_LEFT;
    }

    /** X position for a panel anchored to the configured corner, with offset + bounds clamp. */
    public static int panelX(Corner corner, int screenWidth, int panelWidth, int margin, int offsetX) {
        int base = isLeft(corner) ? margin : screenWidth - panelWidth - margin;
        int max = Math.max(4, screenWidth - panelWidth - 4);
        return Math.max(4, Math.min(max, base + offsetX));
    }

    /** Clamps a panel Y position after applying the configured vertical offset. */
    public static int clampPanelY(int baseY, int panelHeight, int screenHeight, int offsetY) {
        int max = Math.max(4, screenHeight - panelHeight - 4);
        return Math.max(4, Math.min(max, baseY + offsetY));
    }

    private static String normalize(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT)
                .replace('-', '_')
                .replace(' ', '_');
    }
}
