package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the shipped resource defaults so a refactor cannot silently change a
 * weapon value. These are the exact numbers the mod shipped with before the
 * tuning file was introduced.
 */
class RelicTuningDefaultsTest {
    @Test
    void shippedResourceLoads() {
        assertTrue(RelicTuning.has("phantom_blade.blink.target_range"));
        assertTrue(RelicTuning.has("bloodfang_mace.cinder.damage"));
        assertTrue(RelicTuning.has("global.melee_passive_gate_ticks"));
    }

    @Test
    void baseAndMythicCooldownsMatchLiveValues() {
        assertEquals(9, RelicTuning.abilityCooldown("phantom_blade", 2, false));
        assertEquals(7, RelicTuning.abilityCooldown("phantom_blade", 2, true));
        assertEquals(11, RelicTuning.abilityCooldown("stormcaller_axe", 2, false));
        assertEquals(9, RelicTuning.abilityCooldown("stormcaller_axe", 2, true));
        assertEquals(12, RelicTuning.abilityCooldown("bloodfang_mace", 2, false));
        assertEquals(10, RelicTuning.abilityCooldown("bloodfang_mace", 2, true));
        assertEquals(11, RelicTuning.abilityCooldown("soulreaper_bow", 2, false));
        assertEquals(9, RelicTuning.abilityCooldown("soulreaper_bow", 2, true));
        assertEquals(14, RelicTuning.abilityCooldown("dawnbreaker", 2, false));
        assertEquals(10, RelicTuning.abilityCooldown("whisperwind", 2, false));
        assertEquals(10, RelicTuning.abilityCooldown("blight_scythe", 2, false));
        assertEquals(15, RelicTuning.abilityCooldown("zephyr_boots", 1, false));
        assertEquals(12, RelicTuning.abilityCooldown("zephyr_boots", 2, false));
    }

    @Test
    void representativeWeaponNumbersMatch() {
        assertEquals(10.0, RelicTuning.w("phantom_blade").d("blink.target_range"));
        assertEquals(12.0, RelicTuning.w("phantom_blade").d("blink.target_range", true));
        assertEquals(5.0, RelicTuning.w("phantom_blade").d("backstab_damage"));
        assertEquals(6.5, RelicTuning.w("phantom_blade").d("backstab_damage", true));

        assertEquals(5.5, RelicTuning.w("stormcaller_axe").d("crescent.damage"));
        assertEquals(7.0, RelicTuning.w("stormcaller_axe").d("crescent.damage", true));
        assertEquals(4, RelicTuning.w("stormcaller_axe").i("tempest.max_targets"));
        assertEquals(6, RelicTuning.w("stormcaller_axe").i("tempest.max_targets", true));

        assertEquals(5.5, RelicTuning.w("bloodfang_mace").d("slam.radius"));
        assertEquals(6.5, RelicTuning.w("bloodfang_mace").d("slam.radius", true));
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("fall_cap"));
        assertEquals(2.0, RelicTuning.w("bloodfang_mace").d("spam_fall_cap"));

        assertEquals(0.25, RelicTuning.w("blight_scythe").d("execute.threshold"));
        assertEquals(6.0, RelicTuning.w("blight_scythe").d("harvest.max_heal"));

        assertEquals(34.0, RelicTuning.w("soulreaper_bow").d("piercer.range", true));
        assertEquals(6.0, RelicTuning.w("soulreaper_bow").d("piercer.mark_bonus", true));

        assertEquals(14, RelicTuning.abilityCooldown("dawnbreaker", 2, true));
        assertEquals(4, RelicTuning.w("dawnbreaker").i("melee.wave_every_hits"));
        assertEquals(5.5, RelicTuning.w("dawnbreaker").d("sanctuary.radius"));
        assertEquals(40, RelicTuning.w("dawnbreaker").i("sanctuary.snare_ticks"));
        assertEquals(1, RelicTuning.w("dawnbreaker").i("sanctuary.snare_amplifier"));
    }
}
