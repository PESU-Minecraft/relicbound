package com.relicbound.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelicHudLayoutTest {

    @Test
    void parsesCanonicalAliasesAndOffStates() {
        assertEquals(RelicHudLayout.Corner.TOP_LEFT, RelicHudLayout.parseCorner("top_left"));
        assertEquals(RelicHudLayout.Corner.TOP_LEFT, RelicHudLayout.parseCorner("top-left"));
        assertEquals(RelicHudLayout.Corner.TOP_RIGHT, RelicHudLayout.parseCorner(" TOP-RIGHT "));
        assertEquals(RelicHudLayout.Corner.BOTTOM_LEFT, RelicHudLayout.parseCorner("bottom_left"));
        assertEquals(RelicHudLayout.Corner.BOTTOM_RIGHT, RelicHudLayout.parseCorner("br"));
        assertNull(RelicHudLayout.parseCorner("off"));
        assertNull(RelicHudLayout.parseCorner("not-a-corner"));
        assertTrue(RelicHudLayout.isOff("off"));
        assertTrue(RelicHudLayout.isOff("hidden"));
        assertFalse(RelicHudLayout.isOff("top_right"));
        assertNull(RelicHudLayout.configuredCorner("off"));
        assertEquals(RelicHudLayout.Corner.BOTTOM_RIGHT,
                RelicHudLayout.configuredCorner("garbage"));
        assertEquals("off", RelicHudLayout.canonicalName(null));
        assertEquals("top_left", RelicHudLayout.canonicalName(RelicHudLayout.Corner.TOP_LEFT));
    }

    @Test
    void panelPositionsRespectCornerMarginOffsetsAndScreenBounds() {
        int screenW = 640;
        int screenH = 360;
        int panelW = 180;
        int panelH = 60;
        assertEquals(8, RelicHudLayout.panelX(RelicHudLayout.Corner.TOP_LEFT, screenW, panelW, 8, 0));
        assertEquals(screenW - panelW - 8,
                RelicHudLayout.panelX(RelicHudLayout.Corner.BOTTOM_RIGHT, screenW, panelW, 8, 0));
        assertEquals(18, RelicHudLayout.panelX(RelicHudLayout.Corner.TOP_LEFT, screenW, panelW, 8, 10));

        // Clamp offsets inside the visible screen.
        int right = RelicHudLayout.panelX(RelicHudLayout.Corner.TOP_RIGHT, screenW, panelW, 8, 1000);
        assertEquals(screenW - panelW - 4, right);
        int left = RelicHudLayout.panelX(RelicHudLayout.Corner.TOP_LEFT, screenW, panelW, 8, -1000);
        assertEquals(4, left);

        assertEquals(4, RelicHudLayout.clampPanelY(0, panelH, screenH, -1000));
        assertEquals(screenH - panelH - 4,
                RelicHudLayout.clampPanelY(screenH, panelH, screenH, 1000));
        assertEquals(30, RelicHudLayout.clampPanelY(20, panelH, screenH, 10));
        assertTrue(RelicHudLayout.isTop(RelicHudLayout.Corner.TOP_RIGHT));
        assertFalse(RelicHudLayout.isTop(RelicHudLayout.Corner.BOTTOM_RIGHT));
        assertTrue(RelicHudLayout.isLeft(RelicHudLayout.Corner.BOTTOM_LEFT));
        assertFalse(RelicHudLayout.isLeft(RelicHudLayout.Corner.TOP_RIGHT));
    }
}
