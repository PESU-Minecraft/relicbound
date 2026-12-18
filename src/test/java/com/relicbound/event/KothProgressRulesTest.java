package com.relicbound.event;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.config.RelicboundConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure JUnit coverage for the shared King of the Hill hill meter.
 * {@link KothProgressRules#tick} and {@link KothProgressRules#selectLead} are
 * the exact production helpers called by {@code EventManager.tickKoth}.
 */
class KothProgressRulesTest {
    private static final double CAP = 90.0;
    private static final int GRACE = 5;
    private static final int RATE = 50;

    @TempDir
    Path tempDir;

    @BeforeEach
    void prepareConfigDirectory() throws Exception {
        Class<?> impl = Class.forName("net.fabricmc.loader.impl.FabricLoaderImpl");
        Object loader = impl.getField("INSTANCE").get(null);
        Field configDir = impl.getDeclaredField("configDir");
        configDir.setAccessible(true);
        if (configDir.get(loader) == null) {
            configDir.set(loader, tempDir);
        }
    }

    @Test
    void progressPersistsAndContinuesAfterHolderLeavesForAnAlly() {
        UUID oldHolder = UUID.randomUUID();
        UUID allyA = UUID.randomUUID();
        UUID allyB = UUID.randomUUID();

        // Build progress while the old holder is on the hill.
        double progress = 40.0;
        for (int i = 0; i < 3; i++) {
            KothProgressRules.TickResult step = KothProgressRules.tick(
                    progress, 0, false, false, CAP, GRACE, RATE);
            progress = step.progress();
            assertFalse(step.won());
        }
        assertEquals(43.0, progress, 1.0E-9, "uncontested capture gains 1 capture-sec/s");

        // Holder leaves; an empty tick inside grace does not reset the meter.
        KothProgressRules.TickResult graceTick = KothProgressRules.tick(
                progress, 0, true, false, CAP, GRACE, RATE);
        assertEquals(43.0, graceTick.progress(), 1.0E-9,
                "holder leaving must not reset shared progress");
        assertEquals(1, graceTick.emptySeconds());
        assertEquals(KothProgressRules.Phase.GRACE, graceTick.phase());

        // An ally remains / arrives: progress continues from 43, and the lead
        // relays away from the departed holder to a current ring player.
        List<String> ring = List.of("allyA", "allyB");
        String lead = KothProgressRules.selectLead(ring, oldHolder,
                name -> name.equals("allyA") ? allyA : allyB);
        assertEquals("allyA", lead, "departed holder must relay lead to a ring player");
        KothProgressRules.TickResult continueTick = KothProgressRules.tick(
                graceTick.progress(), graceTick.emptySeconds(), false, false,
                CAP, GRACE, RATE);
        assertEquals(44.0, continueTick.progress(), 1.0E-9,
                "ally capture must continue from current progress, not restart at 0");
        assertEquals(0, continueTick.emptySeconds(), "occupied ring clears the empty timer");
        assertEquals(KothProgressRules.Phase.CAPTURING, continueTick.phase());

        // Incumbent holder still in the ring stays the lead even if not first.
        List<String> ordered = List.of("allyA", "allyB");
        String incumbent = KothProgressRules.selectLead(ordered, allyB,
                name -> name.equals("allyA") ? allyA : allyB);
        assertEquals("allyB", incumbent, "incumbent holder in ring must remain lead");
        assertNull(KothProgressRules.selectLead(List.of(), allyB, ignored -> null),
                "empty ring has no lead");
    }

    @Test
    void differentNonAlliedPlayerUncontestedContinuesSharedMeter() {
        UUID oldHolder = UUID.randomUUID();
        UUID enemy = UUID.randomUUID();
        // Even though the original owner is gone and a hostile player is now
        // alone (uncontested), the shared hill meter continues from its value.
        String lead = KothProgressRules.selectLead(List.of("enemy"), oldHolder, ignored -> enemy);
        assertEquals("enemy", lead);
        KothProgressRules.TickResult step = KothProgressRules.tick(
                61.0, 0, false, false, CAP, GRACE, RATE);
        assertEquals(62.0, step.progress(), 1.0E-9,
                "an uncontested enemy inherits and continues the shared meter");
        assertFalse(step.won());
    }

    @Test
    void emptyRingHoldsDuringGraceThenDecaysSlowly() {
        double progress = 30.0;
        int emptySeconds = 0;
        for (int i = 1; i <= GRACE; i++) {
            KothProgressRules.TickResult step = KothProgressRules.tick(
                    progress, emptySeconds, true, false, CAP, GRACE, RATE);
            progress = step.progress();
            emptySeconds = step.emptySeconds();
            assertEquals(30.0, progress, 1.0E-9,
                    "progress must be unchanged during grace tick " + i);
            assertEquals(i, emptySeconds);
            assertEquals(KothProgressRules.Phase.GRACE, step.phase());
            assertFalse(step.won());
        }
        // First tick after grace decays at 50% of capture speed (0.5/sec).
        KothProgressRules.TickResult firstDecay = KothProgressRules.tick(
                progress, emptySeconds, true, false, CAP, GRACE, RATE);
        assertEquals(29.5, firstDecay.progress(), 1.0E-9,
                "after grace the meter decays slowly, not snapping to 0");
        assertEquals(GRACE + 1, firstDecay.emptySeconds());
        assertEquals(KothProgressRules.Phase.DECAYING, firstDecay.phase());
        KothProgressRules.TickResult secondDecay = KothProgressRules.tick(
                firstDecay.progress(), firstDecay.emptySeconds(), true, false,
                CAP, GRACE, RATE);
        assertEquals(29.0, secondDecay.progress(), 1.0E-9);
    }

    @Test
    void emptyRingDecayFloorsAtZeroAndBecomesNeutral() {
        double progress = 1.2;
        int emptySeconds = 0;
        for (int i = 0; i < GRACE; i++) {
            KothProgressRules.TickResult hold = KothProgressRules.tick(
                    progress, emptySeconds, true, false, CAP, GRACE, RATE);
            progress = hold.progress();
            emptySeconds = hold.emptySeconds();
        }
        KothProgressRules.TickResult d1 = KothProgressRules.tick(
                progress, emptySeconds, true, false, CAP, GRACE, RATE);
        assertEquals(0.7, d1.progress(), 1.0E-9);
        KothProgressRules.TickResult d2 = KothProgressRules.tick(
                d1.progress(), d1.emptySeconds(), true, false, CAP, GRACE, RATE);
        assertEquals(0.2, d2.progress(), 1.0E-9);
        KothProgressRules.TickResult d3 = KothProgressRules.tick(
                d2.progress(), d2.emptySeconds(), true, false, CAP, GRACE, RATE);
        assertEquals(0.0, d3.progress(), 1.0E-9, "decay must floor at 0.0");
        assertEquals(KothProgressRules.Phase.NEUTRAL, d3.phase());
        KothProgressRules.TickResult after = KothProgressRules.tick(
                d3.progress(), d3.emptySeconds(), true, false, CAP, GRACE, RATE);
        assertEquals(0.0, after.progress(), 1.0E-9, "neutral hill must not go negative");

        // Grace 0 decays on the very first empty tick.
        KothProgressRules.TickResult immediate = KothProgressRules.tick(
                1.0, 0, true, false, CAP, 0, 100);
        assertEquals(0.0, immediate.progress(), 1.0E-9);
        assertEquals(KothProgressRules.Phase.NEUTRAL, immediate.phase());
    }

    @Test
    void contestedRingPausesProgressWithoutDecay() {
        double progress = 35.5;
        for (int i = 0; i < 4; i++) {
            KothProgressRules.TickResult step = KothProgressRules.tick(
                    progress, 3, false, true, CAP, GRACE, RATE);
            assertEquals(35.5, step.progress(), 1.0E-9,
                    "contested ring must neither increase nor decay progress");
            assertEquals(0, step.emptySeconds(), "contested ring resets empty timer");
            assertEquals(KothProgressRules.Phase.CONTESTED, step.phase());
            assertFalse(step.won());
        }
        KothProgressRules.TickResult atCap = KothProgressRules.tick(
                CAP, 0, false, true, CAP, GRACE, RATE);
        assertEquals(CAP, atCap.progress(), 1.0E-9);
        assertFalse(atCap.won(), "contested ring must not award at cap");
        assertEquals(KothProgressRules.Phase.CONTESTED, atCap.phase());
    }

    @Test
    void uncontestedCaptureWinsAtCap() {
        KothProgressRules.TickResult almost = KothProgressRules.tick(
                89.0, 0, false, false, CAP, GRACE, RATE);
        assertEquals(90.0, almost.progress(), 1.0E-9);
        assertTrue(almost.won(), "reaching the cap while uncontested wins");
        assertEquals(KothProgressRules.Phase.CAPTURING, almost.phase());

        KothProgressRules.TickResult below = KothProgressRules.tick(
                88.99, 0, false, false, CAP, GRACE, RATE);
        assertEquals(89.99, below.progress(), 1.0E-9);
        assertFalse(below.won());
    }

    @Test
    void configDefaultsAndSanitizeClamps() throws Exception {
        RelicboundConfig defaults = new RelicboundConfig();
        assertEquals(90, defaults.kothCaptureSeconds);
        assertEquals(5, defaults.kothDecayGraceSeconds,
                "kothDecayGraceSeconds must default to 5");
        assertEquals(50, defaults.kothDecayRatePercent,
                "kothDecayRatePercent must default to 50");

        JsonObject shipped = JsonParser.parseString(Files.readString(
                Path.of("server/config/relicbound.json"))).getAsJsonObject();
        assertEquals(5, shipped.get("kothDecayGraceSeconds").getAsInt(),
                "server config must ship kothDecayGraceSeconds=5");
        assertEquals(50, shipped.get("kothDecayRatePercent").getAsInt(),
                "server config must ship kothDecayRatePercent=50");

        Method sanitize = RelicboundConfig.class.getDeclaredMethod("sanitize");
        sanitize.setAccessible(true);

        RelicboundConfig low = new RelicboundConfig();
        low.kothDecayGraceSeconds = -10;
        low.kothDecayRatePercent = 0;
        sanitize.invoke(low);
        assertEquals(0, low.kothDecayGraceSeconds, "grace lower clamp is 0");
        assertEquals(10, low.kothDecayRatePercent, "decay rate lower clamp is 10%");

        RelicboundConfig high = new RelicboundConfig();
        high.kothDecayGraceSeconds = 999;
        high.kothDecayRatePercent = 500;
        sanitize.invoke(high);
        assertEquals(60, high.kothDecayGraceSeconds, "grace upper clamp is 60");
        assertEquals(100, high.kothDecayRatePercent, "decay rate upper clamp is 100%");
    }
}
