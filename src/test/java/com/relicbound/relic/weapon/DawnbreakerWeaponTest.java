package com.relicbound.relic.weapon;

import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Pure rule tests for the Dawnbreaker ("Radiance") redesign. */
class DawnbreakerWeaponTest {

    @Test
    void radiantBrandCadenceHitsEveryThirdQualifyingHit() {
        int combo = 0;
        boolean[] expected = {false, false, true, false, false, true};
        for (int i = 0; i < expected.length; i++) {
            boolean finisher = DawnbreakerWeapon.isBrandFinisher(combo, 3);
            assertEquals(expected[i], finisher, "finisher flag at hit " + (i + 1));
            combo = DawnbreakerWeapon.brandComboAfterHit(combo, 3);
        }
        assertEquals(0, combo, "counter resets after the 6th hit's finisher");
    }

    @Test
    void radiantBrandHealsLowestHpInjuredAlly() {
        UUID healthy = UUID.randomUUID();
        UUID low = UUID.randomUUID();
        UUID lower = UUID.randomUUID();
        UUID highestInjured = UUID.randomUUID();

        UUID selected = DawnbreakerWeapon.selectLowestHpAlly(List.of(
                new DawnbreakerWeapon.HealCandidate(healthy, 20.0f, 20.0f),
                new DawnbreakerWeapon.HealCandidate(low, 12.0f, 20.0f),
                new DawnbreakerWeapon.HealCandidate(lower, 4.0f, 20.0f),
                new DawnbreakerWeapon.HealCandidate(highestInjured, 17.0f, 20.0f)));
        assertEquals(lower, selected);

        assertNull(DawnbreakerWeapon.selectLowestHpAlly(List.of(
                new DawnbreakerWeapon.HealCandidate(healthy, 20.0f, 20.0f))),
                "no injured ally => solo self-spark fallback path");
    }

    @Test
    void weaknessIsGatedAndRespects30TickIcd() {
        int icd = DawnbreakerWeapon.weaknessIcdTicks();
        int duration = DawnbreakerWeapon.weaknessDurationTicks();
        assertEquals(30, icd);
        assertEquals(40, duration);

        assertFalse(DawnbreakerWeapon.shouldApplyWeakness(false, false, -1L, 100L, icd),
                "open 1v1 versus a normal player never gets Weakness");
        assertTrue(DawnbreakerWeapon.shouldApplyWeakness(true, false, -1L, 100L, icd),
                "undead/boss target qualifies");
        assertTrue(DawnbreakerWeapon.shouldApplyWeakness(false, true, -1L, 100L, icd),
                "target inside a Dawnbreaker sanctuary qualifies");

        assertFalse(DawnbreakerWeapon.shouldApplyWeakness(true, false, 100L, 129L, icd),
                "29 ticks after last application is still on ICD");
        assertTrue(DawnbreakerWeapon.shouldApplyWeakness(true, false, 100L, 130L, icd),
                "30 ticks after last application is ready");
    }

    @Test
    void desecrateRequiresThreeHitsWithin60TicksAndShatterAddsBrokenOath() {
        DawnbreakerWeapon.DesecrateWindow window = new DawnbreakerWeapon.DesecrateWindow();
        assertEquals(1, window.record(100L, 60));
        assertEquals(2, window.record(140L, 60));
        assertEquals(3, window.record(160L, 60), "third hit inside 60t shatters");

        DawnbreakerWeapon.DesecrateWindow stale = new DawnbreakerWeapon.DesecrateWindow();
        assertEquals(1, stale.record(0L, 60));
        assertEquals(2, stale.record(50L, 60));
        assertEquals(1, stale.record(61L, 60), "hits outside the 60t window restart at 1");

        assertEquals(4, DawnbreakerWeapon.brokenOathPenaltySeconds(),
                "shattering the Sunspire applies Broken Oath (+4s cooldown)");
    }

    @Test
    void recallRefunds35PercentAndGrants60TickSpeed() {
        assertEquals(0.35, DawnbreakerWeapon.recallRefundFraction(), 1.0E-9);
        assertEquals(60, DawnbreakerWeapon.recallSpeedTicks());
    }

    @Test
    void leashBreaksAfter60TickGraceOutside12Blocks() {
        Vec3 center = new Vec3(0.0, 64.0, 0.0);
        assertFalse(DawnbreakerWeapon.isOutsideLeash(center, new Vec3(12.0, 64.0, 0.0), 12.0));
        assertTrue(DawnbreakerWeapon.isOutsideLeash(center, new Vec3(12.01, 64.0, 0.0), 12.0));

        int grace = 0;
        for (int i = 0; i < 60; i++) {
            grace = DawnbreakerWeapon.advanceLeashGrace(grace, true);
            assertFalse(DawnbreakerWeapon.leashExpired(grace, 60),
                    "grace survives through tick " + (i + 1));
        }
        grace = DawnbreakerWeapon.advanceLeashGrace(grace, true);
        assertTrue(DawnbreakerWeapon.leashExpired(grace, 60),
                "zone expires once the owner stays outside > 60t");
        assertEquals(0, DawnbreakerWeapon.advanceLeashGrace(grace, false),
                "returning inside resets the leash grace");
    }

    @Test
    void sunburnRampsOneToThreeAndResetsOnExit() {
        DawnbreakerWeapon.SunburnMeter meter = new DawnbreakerWeapon.SunburnMeter();
        for (int i = 0; i < 19; i++) {
            assertEquals(0, meter.advance(true, 20, 3));
        }
        assertEquals(1, meter.advance(true, 20, 3));
        for (int i = 0; i < 19; i++) {
            assertEquals(0, meter.advance(true, 20, 3));
        }
        assertEquals(2, meter.advance(true, 20, 3));
        for (int i = 0; i < 19; i++) {
            assertEquals(0, meter.advance(true, 20, 3));
        }
        assertEquals(3, meter.advance(true, 20, 3));
        for (int i = 0; i < 19; i++) {
            assertEquals(0, meter.advance(true, 20, 3));
        }
        assertEquals(3, meter.advance(true, 20, 3), "stacks cap at 3");

        assertEquals(0, meter.advance(false, 20, 3));
        assertEquals(0, meter.stacks(), "leaving the zone resets Sunburn stacks");
        for (int i = 0; i < 19; i++) {
            assertEquals(0, meter.advance(true, 20, 3));
        }
        assertEquals(1, meter.advance(true, 20, 3), "re-entry starts again at 1");
    }

    @Test
    void sunspireAttributeModifiersUseFixedIdsAndNeverStack() {
        Map<Identifier, AttributeModifier> regular = DawnbreakerWeapon.allyAttributeModifiers(
                false, 2.0, 1.0, 1.0);
        assertEquals(2, regular.size());
        AttributeModifier damage = regular.get(DawnbreakerWeapon.SUNSPIRE_DAMAGE_ID);
        AttributeModifier armor = regular.get(DawnbreakerWeapon.SUNSPIRE_ARMOR_ID);
        assertEquals(2.0, damage.amount());
        assertEquals(AttributeModifier.Operation.ADD_VALUE, damage.operation());
        assertEquals(1.0, armor.amount());
        assertEquals(AttributeModifier.Operation.ADD_VALUE, armor.operation());

        Map<Identifier, AttributeModifier> merged = new LinkedHashMap<>();
        merged.putAll(regular);
        merged.putAll(DawnbreakerWeapon.allyAttributeModifiers(true, 2.0, 1.0, 1.0));
        assertEquals(3, merged.size(), "bearer adds only the extra +1 armor id");
        assertEquals(1.0, merged.get(DawnbreakerWeapon.SUNSPIRE_BEARER_ARMOR_ID).amount());

        // A second overlapping Dawnbreaker updates the same identifiers.
        merged.putAll(DawnbreakerWeapon.allyAttributeModifiers(true, 2.0, 1.0, 1.0));
        assertEquals(3, merged.size(), "two Dawnbreakers never double-stack modifiers");
        assertEquals(2.0, merged.get(DawnbreakerWeapon.SUNSPIRE_DAMAGE_ID).amount());
        double bearerArmorTotal = merged.get(DawnbreakerWeapon.SUNSPIRE_ARMOR_ID).amount()
                + merged.get(DawnbreakerWeapon.SUNSPIRE_BEARER_ARMOR_ID).amount();
        assertEquals(2.0, bearerArmorTotal, "Sunspire Bearer has +2.0 total armor");
    }

    @Test
    void zoneGeometryUsesDynamicRadiusAndVerticalBand() {
        Vec3 center = new Vec3(0.0, 64.0, 0.0);
        assertTrue(DawnbreakerWeapon.isInsideZone(center, 4.5, 3.0, 2.0,
                new Vec3(4.4, 64.0, 0.0)));
        assertFalse(DawnbreakerWeapon.isInsideZone(center, 4.5, 3.0, 2.0,
                new Vec3(4.6, 64.0, 0.0)));
        assertTrue(DawnbreakerWeapon.isInsideZone(center, 4.5, 3.0, 2.0,
                new Vec3(0.0, 66.0, 0.0)));
        assertFalse(DawnbreakerWeapon.isInsideZone(center, 4.5, 3.0, 2.0,
                new Vec3(0.0, 66.1, 0.0)));
    }
}
