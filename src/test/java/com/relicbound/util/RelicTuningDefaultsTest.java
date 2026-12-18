package com.relicbound.util;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the shipped resource defaults so a refactor cannot silently change a
 * weapon value. These are the exact values in the merged weapon ecosystem
 * tuning file (Wave B1/B2 final streamlined 5-Second Rule kits).
 */
class RelicTuningDefaultsTest {
    @Test
    void shippedResourceLoads() {
        assertTrue(RelicTuning.has("phantom_blade.blink.target_range"));
        assertTrue(RelicTuning.has("bloodfang_mace.cinder.damage"));
        assertTrue(RelicTuning.has("global.melee_passive_gate_ticks"));
        // Utility relics stay intact after the tuning-fragment merge.
        assertEquals(15, RelicTuning.abilityCooldown("zephyr_boots", 1, false));
        assertEquals(12, RelicTuning.abilityCooldown("zephyr_boots", 2, false));
        assertTrue(RelicTuning.has("forgeheart.max_fell_logs"));
        assertEquals(32, RelicTuning.w("forgeheart").i("max_fell_logs"));
    }

    @Test
    void baseAndMythicCooldownsMatchLiveValues() {
        assertEquals(8, RelicTuning.abilityCooldown("phantom_blade", 2, false));
        assertEquals(7, RelicTuning.abilityCooldown("phantom_blade", 2, true));
        assertEquals(9, RelicTuning.abilityCooldown("stormcaller_axe", 2, false));
        assertEquals(8, RelicTuning.abilityCooldown("stormcaller_axe", 2, true));
        assertEquals(13, RelicTuning.abilityCooldown("bloodfang_mace", 2, false));
        assertEquals(11, RelicTuning.abilityCooldown("bloodfang_mace", 2, true));
        assertEquals(14, RelicTuning.abilityCooldown("soulreaper_bow", 2, false));
        assertEquals(12, RelicTuning.abilityCooldown("soulreaper_bow", 2, true));
        assertEquals(18, RelicTuning.abilityCooldown("dawnbreaker", 2, false));
        assertEquals(18, RelicTuning.abilityCooldown("dawnbreaker", 2, true));
        assertEquals(10, RelicTuning.abilityCooldown("whisperwind", 2, false));
        assertEquals(10, RelicTuning.abilityCooldown("whisperwind", 2, true));
        assertEquals(10, RelicTuning.abilityCooldown("blight_scythe", 2, false));
        assertEquals(10, RelicTuning.abilityCooldown("blight_scythe", 2, true));
    }

    @Test
    void stormcallerTuningMatchesStreamlinedKit() {
        assertEquals(3, RelicTuning.w("stormcaller_axe").i("charge.cap"));
        assertEquals(4, RelicTuning.w("stormcaller_axe").i("charge.mythic_cap"));
        assertEquals(1, RelicTuning.w("stormcaller_axe").i("charge.melee_gain"));
        assertEquals(200, RelicTuning.w("stormcaller_axe").i("charge.out_of_combat_ticks"));
        assertEquals(4.0, RelicTuning.w("stormcaller_axe").d("arc.range"));
        assertEquals(4.5, RelicTuning.w("stormcaller_axe").d("arc.mythic_range"));
        assertEquals(3.0, RelicTuning.w("stormcaller_axe").d("arc.bonus_damage"));
        assertEquals(3.5, RelicTuning.w("stormcaller_axe").d("arc.bonus_damage", true));
        assertEquals(2, RelicTuning.w("stormcaller_axe").i("tempest.cast_ticks"));
        assertEquals(10.0, RelicTuning.w("stormcaller_axe").d("tempest.range"));
        assertEquals(3.0, RelicTuning.w("stormcaller_axe").d("tempest.primary_base"));
        assertEquals(1.5, RelicTuning.w("stormcaller_axe").d("tempest.primary_per_charge"));
        assertEquals(0.6, RelicTuning.w("stormcaller_axe").d("tempest.chain_falloff"));
        assertEquals(3, RelicTuning.w("stormcaller_axe").i("tempest.max_targets"));
        assertEquals(4, RelicTuning.w("stormcaller_axe").i("tempest.max_targets", true));
        assertEquals(3.0, RelicTuning.w("stormcaller_axe").d("tempest.afterstorm_seconds"));
        assertEquals(0.5, RelicTuning.w("stormcaller_axe").d("tempest.afterstorm_damage_multiplier"));
        assertFalse(RelicTuning.has("stormcaller_axe.tempest.slowness_ticks"));
        assertFalse(RelicTuning.has("stormcaller_axe.charge.conductive_bonus_gain"));
    }

    @Test
    void phantomBladeTuningMatchesStreamlinedKit() {
        assertEquals(9.0, RelicTuning.w("phantom_blade").d("blink.target_range"));
        assertEquals(10.0, RelicTuning.w("phantom_blade").d("blink.target_range", true));
        assertEquals(6.5, RelicTuning.w("phantom_blade").d("blink.forward_range"));
        assertEquals(7.5, RelicTuning.w("phantom_blade").d("blink.forward_range", true));
        assertEquals(4, RelicTuning.w("phantom_blade").i("blink.cast_ticks"));
        assertEquals(1.3, RelicTuning.w("phantom_blade").d("blink.behind_offset"));
        assertEquals(3.5, RelicTuning.w("phantom_blade").d("shadow_strike.bonus_damage"));
        assertEquals(4.0, RelicTuning.w("phantom_blade").d("shadow_strike.bonus_damage", true));
        assertEquals(1500, RelicTuning.w("phantom_blade").i("shadow_strike.primed_millis"));
        assertEquals(1000, RelicTuning.w("phantom_blade").i("blink.grim_exemption_millis"));
        assertEquals(1000, RelicTuning.w("phantom_blade").i("snapback.grim_exemption_millis"));
        assertEquals(80, RelicTuning.w("phantom_blade").i("snapback.marker_ticks"));
        assertEquals(2, RelicTuning.w("phantom_blade").i("snapback.recast_ticks"));
        assertEquals(60, RelicTuning.w("phantom_blade").i("snapback.cut_scar_ticks"));
        assertEquals(1.0, RelicTuning.w("phantom_blade").d("snapback.cut_scar_damage"));
        assertEquals(50, RelicTuning.w("phantom_blade").i("flourish.duration_ticks"));
        assertEquals(70, RelicTuning.w("phantom_blade").i("flourish.duration_ticks", true));
        assertEquals(0.4, RelicTuning.w("phantom_blade").d("flourish.refund_fraction"));
        assertEquals(0.6, RelicTuning.w("phantom_blade").d("flourish.refund_fraction", true));
        assertEquals(2.5, RelicTuning.w("phantom_blade").d("flourish.refund_floor_seconds"));
        assertEquals(6, RelicTuning.w("phantom_blade").i("judgement_slash.delay_ticks"));
        assertEquals(2.5, RelicTuning.w("phantom_blade").d("judgement_slash.radius"));
        assertEquals(4.0, RelicTuning.w("phantom_blade").d("judgement_slash.damage"));
        assertFalse(RelicTuning.has("phantom_blade.focus.max_stacks"));
    }

    @Test
    void bloodfangMaceTuningMatchesStreamlinedKit() {
        assertEquals(13, RelicTuning.w("bloodfang_mace").i("vault.cooldown_seconds"));
        assertEquals(11, RelicTuning.w("bloodfang_mace").i("vault.cooldown_seconds", true));
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("slam.radius"));
        assertEquals(5.0, RelicTuning.w("bloodfang_mace").d("slam.radius", true));
        assertEquals(4.0, RelicTuning.w("bloodfang_mace").d("slam.damage"));
        assertEquals(5.0, RelicTuning.w("bloodfang_mace").d("slam.damage", true));
        assertEquals(1.8, RelicTuning.w("bloodfang_mace").d("slam.vertical_inflate"));
        assertEquals(0.5, RelicTuning.w("bloodfang_mace").d("slam.shield_damage_multiplier"));
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("fall_cap"));
        assertEquals(2.0, RelicTuning.w("bloodfang_mace").d("spam_fall_cap"));
        assertEquals(3, RelicTuning.w("bloodfang_mace").i("cinder.base_hits"));
        assertEquals(3, RelicTuning.w("bloodfang_mace").i("cinder.base_hits", true));
        assertEquals(2000, RelicTuning.w("bloodfang_mace").i("vault.grim_exemption_millis"));
        assertEquals(6, RelicTuning.w("bloodfang_mace").i("cinder.fuse_blast_ticks"));
        assertEquals(4.0, RelicTuning.w("bloodfang_mace").d("cinder.damage"));
        assertEquals(4.5, RelicTuning.w("bloodfang_mace").d("cinder.damage", true));
        assertEquals(3.0, RelicTuning.w("bloodfang_mace").d("vault.headroom"));
        assertEquals(8.0, RelicTuning.w("bloodfang_mace").d("vault.max_preview_distance"));
        assertEquals(0, RelicTuning.w("bloodfang_mace").i("fissure.fire_ticks"));
        assertEquals(4.2, RelicTuning.w("bloodfang_mace").d("fissure.ring_radius"));
        assertFalse(RelicTuning.has("bloodfang_mace.cinder.maim_multiplier"));
        assertFalse(RelicTuning.has("bloodfang_mace.slam.landing_lock_ticks"));
    }

    @Test
    void soulreaperBowTuningMatchesStreamlinedKit() {
        assertEquals(1, RelicTuning.w("soulreaper_bow").i("mark.max_stacks"));
        assertEquals(1, RelicTuning.w("soulreaper_bow").i("mark.max_stacks", true));
        assertEquals(6000.0, RelicTuning.w("soulreaper_bow").d("mark.duration_ms"));
        assertEquals(8000.0, RelicTuning.w("soulreaper_bow").d("mark.duration_ms", true));
        assertEquals(2.5, RelicTuning.w("soulreaper_bow").d("mark.detonate_per_stack"));
        assertEquals(3.5, RelicTuning.w("soulreaper_bow").d("mark.detonate_per_stack", true));
        assertEquals(1.25, RelicTuning.w("soulreaper_bow").d("mark.ricochet_damage"));
        assertEquals(1.75, RelicTuning.w("soulreaper_bow").d("mark.ricochet_damage", true));
        assertEquals(0.5, RelicTuning.w("soulreaper_bow").d("mark.cross_archer_fraction"));
        assertEquals(28.0, RelicTuning.w("soulreaper_bow").d("piercer.max_range"));
        assertEquals(34.0, RelicTuning.w("soulreaper_bow").d("piercer.max_range", true));
        assertEquals(1.35, RelicTuning.w("soulreaper_bow").d("piercer.hitbox_radius"), 1.0E-9);
        assertEquals(1.70, RelicTuning.w("soulreaper_bow").d("piercer.hitbox_radius", true), 1.0E-9);
        assertEquals(14, RelicTuning.w("soulreaper_bow").i("piercer.cooldown_seconds"));
        assertEquals(12, RelicTuning.w("soulreaper_bow").i("piercer.cooldown_seconds", true));
        assertEquals(5.0, RelicTuning.w("soulreaper_bow").d("piercer.base_damage"));
        assertEquals(6.0, RelicTuning.w("soulreaper_bow").d("piercer.base_damage", true));
        assertEquals(2.0, RelicTuning.w("soulreaper_bow").d("piercer.mark_damage_per_stack"));
        assertEquals(2.5, RelicTuning.w("soulreaper_bow").d("piercer.mark_damage_per_stack", true));
        assertEquals(0.55, RelicTuning.w("soulreaper_bow").d("piercer.wall_attenuation"));
        assertEquals(100.0, RelicTuning.w("soulreaper_bow").d("piercer.blast_resistance_stop"));
        assertEquals(6, RelicTuning.w("soulreaper_bow").i("windup.ticks"));
        assertEquals(0.45, RelicTuning.w("soulreaper_bow").d("windup.slow_fraction"));
        assertEquals(0.5, RelicTuning.w("soulreaper_bow").d("windup.refund_fraction"));
        assertEquals(80, RelicTuning.w("soulreaper_bow").i("licht.duration_ticks"));
        assertEquals(3, RelicTuning.w("soulreaper_bow").i("licht.arrows"));
    }

    @Test
    void whisperwindTuningMatchesStreamlinedKit() {
        assertEquals(3, RelicTuning.w("whisperwind").i("momentum.max_stacks"));
        assertEquals(10, RelicTuning.w("whisperwind").i("momentum.gain_icd_ticks"));
        assertEquals(0.6, RelicTuning.w("whisperwind").d("momentum.physical_per_stack"));
        assertEquals(0.03, RelicTuning.w("whisperwind").d("momentum.speed_per_stack"));
        assertEquals(2.0, RelicTuning.w("whisperwind").d("momentum.counter_thrust_bonus"));
        assertEquals(10, RelicTuning.w("whisperwind").i("r.cooldown_seconds"));
        assertEquals(3, RelicTuning.w("whisperwind").i("javelin.windup_ticks"));
        assertEquals(18.0, RelicTuning.w("whisperwind").d("javelin.max_range"));
        assertEquals(40, RelicTuning.w("whisperwind").i("javelin.entity_pin_ticks"));
        assertEquals(50, RelicTuning.w("whisperwind").i("javelin.terrain_pin_ticks"));
        assertEquals(50, RelicTuning.w("whisperwind").i("javelin.shield_pin_ticks"));
        assertEquals(0.35, RelicTuning.w("whisperwind").d("javelin.impale_refund_fraction"));
        assertEquals(0.2, RelicTuning.w("whisperwind").d("javelin.combat_refund_fraction"));
        assertEquals(14, RelicTuning.w("whisperwind").i("zip.max_flight_ticks"));
        assertEquals(0.45, RelicTuning.w("whisperwind").d("zip.wall_step_assist"));
        assertFalse(RelicTuning.has("whisperwind.melee.dead_zone_radius"));
    }

    @Test
    void dawnbreakerTuningMatchesStreamlinedKit() {
        assertEquals(3, RelicTuning.w("dawnbreaker").i("brand.every_hits"));
        assertEquals(2.5, RelicTuning.w("dawnbreaker").d("brand.bonus_damage"));
        assertEquals(2.5, RelicTuning.w("dawnbreaker").d("brand.burst_damage"));
        assertEquals(4.0, RelicTuning.w("dawnbreaker").d("brand.ally_heal"));
        assertEquals(1.5, RelicTuning.w("dawnbreaker").d("brand.solo_spark"));
        assertEquals(4.0, RelicTuning.w("dawnbreaker").d("smite.bonus_damage"));
        assertEquals(18, RelicTuning.w("dawnbreaker").i("sunspire.cooldown_seconds"));
        assertEquals(6, RelicTuning.w("dawnbreaker").i("sunspire.windup_ticks"));
        assertEquals(0, RelicTuning.w("dawnbreaker").i("sunspire.arm_ticks"));
        assertEquals(160, RelicTuning.w("dawnbreaker").i("sunspire.duration_ticks"));
        assertEquals(4.5, RelicTuning.w("dawnbreaker").d("sunspire.radius"));
        assertEquals(30, RelicTuning.w("dawnbreaker").i("sunspire.enemy_initial_slow_ticks"));
        assertEquals(1, RelicTuning.w("dawnbreaker").i("sunspire.enemy_initial_slow_amplifier"));
        assertEquals(3, RelicTuning.w("dawnbreaker").i("sunspire.sunburn_max_stacks"));
        assertEquals(3, RelicTuning.w("dawnbreaker").i("sunspire.desecrate_hits"));
        assertEquals(4, RelicTuning.w("dawnbreaker").i("sunspire.broken_oath_penalty_seconds"));
        assertEquals(0.35, RelicTuning.w("dawnbreaker").d("sunspire.recall_refund_fraction"));
        assertEquals(60, RelicTuning.w("dawnbreaker").i("sunspire.exit_speed_ticks"));
    }

    @Test
    void blightScytheTuningMatchesStreamlinedKit() {
        assertEquals(2.0, RelicTuning.w("blight_scythe").d("tip.min_distance"));
        assertEquals(1.5, RelicTuning.w("blight_scythe").d("tip.bonus_damage"));
        assertEquals(3, RelicTuning.w("blight_scythe").i("blight.max_stacks"));
        assertEquals(6000.0, RelicTuning.w("blight_scythe").d("blight.duration_millis"));
        assertEquals(0.25, RelicTuning.w("blight_scythe").d("execute.base_threshold"));
        assertEquals(0.04, RelicTuning.w("blight_scythe").d("execute.threshold_per_stack"));
        assertEquals(1500.0, RelicTuning.w("blight_scythe").d("execute.icd_millis"));
        assertEquals(2.5, RelicTuning.w("blight_scythe").d("execute.damage_0"));
        assertEquals(3.5, RelicTuning.w("blight_scythe").d("execute.damage_1"));
        assertEquals(4.5, RelicTuning.w("blight_scythe").d("execute.damage_2"));
        assertEquals(5.5, RelicTuning.w("blight_scythe").d("execute.damage_3"));
        assertEquals(7.0, RelicTuning.w("blight_scythe").d("execute.boss_cap"));
        assertEquals(10, RelicTuning.w("blight_scythe").i("ability2_cooldown_seconds"));
        assertEquals(2.5, RelicTuning.w("blight_scythe").d("outbound.damage"));
        assertEquals(1.0, RelicTuning.w("blight_scythe").d("apex.damage"));
        assertEquals(3.5, RelicTuning.w("blight_scythe").d("returning.damage"));
        assertEquals(4, RelicTuning.w("blight_scythe").i("windup.ticks"));
        assertEquals(5, RelicTuning.w("blight_scythe").i("apex.ticks"));
        assertEquals(1.5, RelicTuning.w("blight_scythe").d("heal.first"));
        assertEquals(0.75, RelicTuning.w("blight_scythe").d("heal.per_extra"));
        assertEquals(4.0, RelicTuning.w("blight_scythe").d("heal.cap"));
        assertEquals(1.6, RelicTuning.w("blight_scythe").d("catch.radius"));
        assertEquals(0.25, RelicTuning.w("blight_scythe").d("catch.refund_fraction"));
        assertFalse(RelicTuning.has("blight_scythe.catch.advancing_dot_threshold"));
        assertFalse(RelicTuning.has("blight_scythe.catch.advancing_refund_fraction"));
        assertFalse(RelicTuning.has("blight_scythe.catch.recovery_ticks"));
    }
}
