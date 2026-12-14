package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the shipped resource defaults so a refactor cannot silently change a
 * weapon value. These are the exact values in the merged weapon ecosystem
 * tuning file.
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
        assertEquals(8, RelicTuning.abilityCooldown("phantom_blade", 2, false));
        assertEquals(7, RelicTuning.abilityCooldown("phantom_blade", 2, true));
        assertEquals(9, RelicTuning.abilityCooldown("stormcaller_axe", 2, false));
        assertEquals(8, RelicTuning.abilityCooldown("stormcaller_axe", 2, true));
        assertEquals(14, RelicTuning.abilityCooldown("bloodfang_mace", 2, false));
        assertEquals(12, RelicTuning.abilityCooldown("bloodfang_mace", 2, true));
        assertEquals(14, RelicTuning.abilityCooldown("soulreaper_bow", 2, false));
        assertEquals(12, RelicTuning.abilityCooldown("soulreaper_bow", 2, true));
        assertEquals(20, RelicTuning.abilityCooldown("dawnbreaker", 2, false));
        assertEquals(20, RelicTuning.abilityCooldown("dawnbreaker", 2, true));
        assertEquals(12, RelicTuning.abilityCooldown("whisperwind", 2, false));
        assertEquals(12, RelicTuning.abilityCooldown("whisperwind", 2, true));
        assertEquals(9, RelicTuning.abilityCooldown("blight_scythe", 2, false));
        assertEquals(9, RelicTuning.abilityCooldown("blight_scythe", 2, true));
        assertEquals(15, RelicTuning.abilityCooldown("zephyr_boots", 1, false));
        assertEquals(12, RelicTuning.abilityCooldown("zephyr_boots", 2, false));
    }

    @Test
    void representativeWeaponNumbersMatch() {
        // Phantom Blade
        assertEquals(8.0, RelicTuning.w("phantom_blade").d("blink.target_range"));
        assertEquals(9.5, RelicTuning.w("phantom_blade").d("blink.target_range", true));
        assertEquals(3.0, RelicTuning.w("phantom_blade").d("backstab_damage"));
        assertEquals(4.0, RelicTuning.w("phantom_blade").d("backstab_damage", true));
        assertEquals(3, RelicTuning.w("phantom_blade").i("focus.max_stacks"));
        assertEquals(3.5, RelicTuning.w("phantom_blade").d("focus.consume_damage"));
        assertEquals(3, RelicTuning.w("phantom_blade").i("flicker.refund_floor_seconds"));
        assertEquals(80, RelicTuning.w("phantom_blade").i("shadow_blink.marker_ticks"));

        // Stormcaller Axe
        assertEquals(5, RelicTuning.w("stormcaller_axe").i("charge.max"));
        assertEquals(6, RelicTuning.w("stormcaller_axe").i("charge.mythic_max"));
        assertEquals(4.0, RelicTuning.w("stormcaller_axe").d("arc.range"));
        assertEquals(4.5, RelicTuning.w("stormcaller_axe").d("arc.mythic_full_range"));
        assertEquals(2.2, RelicTuning.w("stormcaller_axe").d("arc.inner_range"));
        assertEquals(4.4, RelicTuning.w("stormcaller_axe").d("arc.outer_bonus"));
        assertEquals(4.8, RelicTuning.w("stormcaller_axe").d("arc.outer_bonus", true));
        assertEquals(3, RelicTuning.w("stormcaller_axe").i("tempest.max_targets"));
        assertEquals(4, RelicTuning.w("stormcaller_axe").i("tempest.max_targets", true));
        assertEquals(4, RelicTuning.w("stormcaller_axe").i("tempest.cast_telegraph_ticks"));
        assertEquals(2.0, RelicTuning.w("stormcaller_axe").d("tempest.damage_base"));
        assertEquals(1.4, RelicTuning.w("stormcaller_axe").d("tempest.damage_per_charge"));
        assertEquals(0.60, RelicTuning.w("stormcaller_axe").d("tempest.chain_falloff"));
        assertEquals(2, RelicTuning.w("stormcaller_axe").i("tempest.mythic_whiff_retain"));

        // Bloodfang Mace
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("slam.radius"));
        assertEquals(5.0, RelicTuning.w("bloodfang_mace").d("slam.radius", true));
        assertEquals(4.0, RelicTuning.w("bloodfang_mace").d("slam.damage"));
        assertEquals(5.0, RelicTuning.w("bloodfang_mace").d("slam.damage", true));
        assertEquals(1.8, RelicTuning.w("bloodfang_mace").d("slam.vertical_inflate"));
        assertEquals(9, RelicTuning.w("bloodfang_mace").i("slam.landing_lock_ticks"));
        assertEquals(0.5, RelicTuning.w("bloodfang_mace").d("slam.shield_damage_multiplier"));
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("fall_cap"));
        assertEquals(2.0, RelicTuning.w("bloodfang_mace").d("spam_fall_cap"));
        assertEquals(1.1, RelicTuning.w("bloodfang_mace").d("cinder.maim_multiplier"));
        assertEquals(3, RelicTuning.w("bloodfang_mace").i("cinder.base_hits"));
        assertEquals(2, RelicTuning.w("bloodfang_mace").i("cinder.base_hits", true));
        assertEquals(7, RelicTuning.w("bloodfang_mace").i("cinder.fuse_ticks"));
        assertEquals(0, RelicTuning.w("bloodfang_mace").i("fissure.fire_ticks"));

        // Soulreaper Bow
        assertEquals(28.0, RelicTuning.w("soulreaper_bow").d("piercer.max_range"));
        assertEquals(34.0, RelicTuning.w("soulreaper_bow").d("piercer.max_range", true));
        assertEquals(6.0, RelicTuning.w("soulreaper_bow").d("piercer.base_damage"));
        assertEquals(7.0, RelicTuning.w("soulreaper_bow").d("piercer.base_damage", true));
        assertEquals(2.5, RelicTuning.w("soulreaper_bow").d("piercer.mark_damage_per_stack"));
        assertEquals(3.0, RelicTuning.w("soulreaper_bow").d("piercer.mark_damage_per_stack", true));
        assertEquals(0.55, RelicTuning.w("soulreaper_bow").d("piercer.wall_attenuation"));
        assertEquals(100.0, RelicTuning.w("soulreaper_bow").d("piercer.blast_resistance_stop"));
        assertEquals(8, RelicTuning.w("soulreaper_bow").i("windup.ticks"));
        assertEquals(0.5, RelicTuning.w("soulreaper_bow").d("windup.refund_fraction"));
        assertEquals(0.5, RelicTuning.w("soulreaper_bow").d("mark.cross_archer_fraction"));

        // Dawnbreaker
        assertEquals(3, RelicTuning.w("dawnbreaker").i("brand.every_hits"));
        assertEquals(4.0, RelicTuning.w("dawnbreaker").d("brand.ally_heal"));
        assertEquals(20, RelicTuning.w("dawnbreaker").i("sunspire.cooldown_seconds"));
        assertEquals(160, RelicTuning.w("dawnbreaker").i("sunspire.duration_ticks"));
        assertEquals(4.5, RelicTuning.w("dawnbreaker").d("sunspire.radius"));
        assertEquals(3, RelicTuning.w("dawnbreaker").i("sunspire.sunburn_max_stacks"));
        assertEquals(3, RelicTuning.w("dawnbreaker").i("sunspire.desecrate_hits"));
        assertEquals(4, RelicTuning.w("dawnbreaker").i("sunspire.broken_oath_penalty_seconds"));
        assertEquals(0.35, RelicTuning.w("dawnbreaker").d("sunspire.recall_refund_fraction"));
        assertEquals(60, RelicTuning.w("dawnbreaker").i("sunspire.exit_speed_ticks"));

        // Whisperwind
        assertEquals(3, RelicTuning.w("whisperwind").i("momentum.max_stacks"));
        assertEquals(0.5, RelicTuning.w("whisperwind").d("momentum.physical_per_stack"));
        assertEquals(1.2, RelicTuning.w("whisperwind").d("melee.dead_zone_radius"));
        assertEquals(6, RelicTuning.w("whisperwind").i("javelin.windup_ticks"));
        assertEquals(30, RelicTuning.w("whisperwind").i("javelin.entity_pin_ticks"));
        assertEquals(50, RelicTuning.w("whisperwind").i("javelin.terrain_pin_ticks"));
        assertEquals(0.35, RelicTuning.w("whisperwind").d("javelin.impale_refund_fraction"));
        assertEquals(14, RelicTuning.w("whisperwind").i("zip.max_flight_ticks"));
        assertEquals(0.45, RelicTuning.w("whisperwind").d("zip.wall_step_assist"));

        // Blight Scythe
        assertEquals(2.2, RelicTuning.w("blight_scythe").d("tip.min_distance"));
        assertEquals(1.5, RelicTuning.w("blight_scythe").d("tip.bonus_damage"));
        assertEquals(0.25, RelicTuning.w("blight_scythe").d("execute.base_threshold"));
        assertEquals(0.04, RelicTuning.w("blight_scythe").d("execute.threshold_per_stack"));
        assertEquals(8.0, RelicTuning.w("blight_scythe").d("execute.boss_cap"));
        assertEquals(4.0, RelicTuning.w("blight_scythe").d("heal.cap"));
        assertEquals(0.08, RelicTuning.w("blight_scythe").d("catch.advancing_dot_threshold"));
        assertEquals(0.35, RelicTuning.w("blight_scythe").d("catch.advancing_refund_fraction"));
        assertEquals(7, RelicTuning.w("blight_scythe").i("catch.recovery_ticks"));
    }
}
