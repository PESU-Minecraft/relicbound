package com.relicbound.util;

import com.google.gson.JsonParseException;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TuningDataTest {
    @Test
    void parsesAndFlattensNestedObjects() {
        TuningData data = TuningData.parse("""
                {
                  "_readme": ["ignored"],
                  "phantom_blade": {
                    "ability2_cooldown_seconds": 9,
                    "mythic_ability2_cooldown_seconds": 7,
                    "blink": { "target_range": 10.0, "primed_backstab_millis": 2500 }
                  },
                  "flag": true
                }
                """);
        assertEquals(9.0, data.get("phantom_blade.ability2_cooldown_seconds"));
        assertEquals(7.0, data.get("phantom_blade.mythic_ability2_cooldown_seconds"));
        assertEquals(10.0, data.get("phantom_blade.blink.target_range"));
        assertEquals(1.0, data.get("flag"));
        assertFalse(data.has("_readme"));
        assertEquals(5, data.size());
    }

    @Test
    void overlayReplacesBaseValues() {
        TuningData base = TuningData.parse("{\"a\":{\"b\":1.0,\"c\":2.0}}");
        TuningData override = TuningData.parse("{\"a\":{\"b\":5.0,\"d\":3.0}}");
        Map<String, Double> merged = new LinkedHashMap<>(base.numbers());
        override.overlay(merged);
        assertEquals(5.0, merged.get("a.b"));
        assertEquals(2.0, merged.get("a.c"));
        assertEquals(3.0, merged.get("a.d"));
    }

    @Test
    void rejectsBadJson() {
        assertThrows(JsonParseException.class, () -> TuningData.parse("{ not json"));
        assertThrows(JsonParseException.class, () -> TuningData.parse(""));
        assertThrows(JsonParseException.class, () -> TuningData.parse("[]"));
        assertThrows(JsonParseException.class, () -> TuningData.parse("{\"a\":[1,2]}"));
        assertThrows(JsonParseException.class, () -> TuningData.parse("{\"a\":\"5.0\"}"));
    }

    @Test
    void missingKeyIsExplicit() {
        TuningData data = TuningData.parse("{\"a\":1.0}");
        assertTrue(data.has("a"));
        assertThrows(IllegalArgumentException.class, () -> data.get("missing"));
    }

    @Test
    void clampsZeroOrNegativePulseIntervalsAndSteps() {
        TuningData data = TuningData.parse("""
                {
                  "bloodfang_mace": { "fissure": { "pulse_interval_ticks": 0 } },
                  "dawnbreaker": { "sanctuary": { "pulse_interval_ticks": -5 } },
                  "whisperwind": {
                    "zip": { "step": 0.0 },
                    "javelin": { "substep": -1.0 }
                  },
                  "soulreaper_bow": { "piercer": { "step": 0.001 } },
                  "custom": { "divisor": 0 }
                }
                """);
        assertEquals(1.0, data.get("bloodfang_mace.fissure.pulse_interval_ticks"));
        assertEquals(1.0, data.get("dawnbreaker.sanctuary.pulse_interval_ticks"));
        assertEquals(0.05, data.get("whisperwind.zip.step"));
        assertEquals(0.05, data.get("whisperwind.javelin.substep"));
        assertEquals(0.05, data.get("soulreaper_bow.piercer.step"));
        assertEquals(0.05, data.get("custom.divisor"));
    }

    @Test
    void sanePulseIntervalsAndStepsAreNotChanged() {
        TuningData data = TuningData.parse("""
                {"fissure":{"pulse_interval_ticks":10},"zip":{"step":0.75},"wave":{"step":0.45}}
                """);
        assertEquals(10.0, data.get("fissure.pulse_interval_ticks"));
        assertEquals(0.75, data.get("zip.step"));
        assertEquals(0.45, data.get("wave.step"));
    }
}
