package com.relicbound.tournament;

import net.minecraft.server.MinecraftServer;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure/reflective checks for the solo parkour medal table and the 15-theme
 * Build Challenge rotation. The tournament manager is allocated without its
 * Fabric event-registering constructor because these methods only touch pure
 * instance counters and the static theme table.
 */
class TournamentMedalAndThemeTest {

    @Test
    void parkourMedalShardsFollowGoldSilverBronzeCutoffs() {
        assertEquals(3, TournamentManager.parkourMedalShards(0.0));
        assertEquals(3, TournamentManager.parkourMedalShards(119.999));
        assertEquals(2, TournamentManager.parkourMedalShards(120.0));
        assertEquals(2, TournamentManager.parkourMedalShards(179.999));
        assertEquals(1, TournamentManager.parkourMedalShards(180.0));
        assertEquals(1, TournamentManager.parkourMedalShards(299.999));
        assertEquals(0, TournamentManager.parkourMedalShards(300.0));
        assertEquals(0, TournamentManager.parkourMedalShards(9999.0));
        // Non-finite or negative timings never award a medal.
        assertEquals(0, TournamentManager.parkourMedalShards(-1.0));
        assertEquals(0, TournamentManager.parkourMedalShards(Double.NaN));
        assertEquals(0, TournamentManager.parkourMedalShards(Double.POSITIVE_INFINITY));
    }

    @Test
    void parkourMedalLabelsMatchTheSameCutoffs() {
        assertEquals("Gold", TournamentManager.parkourMedalLabel(0.0));
        assertEquals("Gold", TournamentManager.parkourMedalLabel(119.999));
        assertEquals("Silver", TournamentManager.parkourMedalLabel(120.0));
        assertEquals("Silver", TournamentManager.parkourMedalLabel(179.999));
        assertEquals("Bronze", TournamentManager.parkourMedalLabel(180.0));
        assertEquals("Bronze", TournamentManager.parkourMedalLabel(299.999));
        assertEquals("", TournamentManager.parkourMedalLabel(300.0));
        assertEquals("", TournamentManager.parkourMedalLabel(-1.0));
        assertEquals("", TournamentManager.parkourMedalLabel(Double.NaN));
        assertEquals("", TournamentManager.parkourMedalLabel(Double.NEGATIVE_INFINITY));
    }

    @Test
    void buildThemeRotationHasFifteenUniqueThemesAndNeverRepeatsImmediately() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        TournamentManager manager = (TournamentManager) allocate.invoke(unsafe, TournamentManager.class);

        Field themesField = TournamentManager.class.getDeclaredField("BUILD_THEMES");
        themesField.setAccessible(true);
        String[] themes = (String[]) themesField.get(null);
        assertNotNull(themes);
        assertEquals(15, themes.length, "Build Challenge must ship exactly 15 themes");
        Set<String> unique = new HashSet<>();
        for (String theme : themes) {
            assertNotNull(theme);
            assertFalse(theme.isBlank());
            assertTrue(unique.add(theme), "duplicate Build Challenge theme: " + theme);
        }

        Method next = TournamentManager.class.getDeclaredMethod("nextBuildTheme", MinecraftServer.class);
        next.setAccessible(true);
        String previous = null;
        Set<String> observed = new HashSet<>();
        for (int i = 0; i < 120; i++) {
            String chosen = (String) next.invoke(manager, new Object[]{null});
            assertNotNull(chosen);
            assertTrue(unique.contains(chosen), "rotation emitted unknown theme " + chosen);
            assertNotEquals(previous, chosen, "theme repeated immediately at pick " + i);
            previous = chosen;
            observed.add(chosen);
        }
        assertTrue(observed.size() >= 2, "rotation must actually vary between challenges");
    }
}
