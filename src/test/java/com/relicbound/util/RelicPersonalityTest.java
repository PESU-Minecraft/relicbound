package com.relicbound.util;

import com.relicbound.util.RelicPersonality.AbilityKillKind;
import com.relicbound.util.RelicPersonality.ReskinMatch;

import net.minecraft.nbt.CompoundTag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelicPersonalityTest {

    // ------------------------------------------------------------------
    // Secret anvil reskins
    // ------------------------------------------------------------------

    @Test
    void sisterReskinsMatchTheirOwningRelic() {
        assertReskin("phantom_blade", "yamato", "yamato", "Foolishness.");
        assertReskin("stormcaller_axe", "gorehowl", "gorehowl", "Blood and thunder.");
        assertReskin("bloodfang_mace", "sulfuras", "sulfuras", "BY FIRE BE PURGED.");
        assertReskin("soulreaper_bow", "ginrei kojaku", "ginrei_kojaku", "Heilig Pfeil.");
        assertReskin("whisperwind", "gae bolg", "gae_bolg", "Always pierces the heart.");
        assertReskin("architect_scepter", "//wand", "worldedit_wand", "First position set.");
        assertReskin("forgeheart", "deep silk", "deep_silk", "Echoes of the Deep Dark.");
        assertReskin("zephyr_boots", "terraspark", "terraspark", "Walk on water. Sprint on air.");
        assertReskin("blight_scythe", "crescent rose", "crescent_rose", "It's also a gun.");
        assertReskin("dawnbreaker", "radiance", "radiance", "The light\u2026 unforgotten.");
    }

    @Test
    void aliasesWhitespaceAndCaseAreNormalized() {
        assertReskin("soulreaper_bow", "GinreiKojaku", "ginrei_kojaku", "Heilig Pfeil.");
        assertReskin("whisperwind", "  GAE   BOLG  ", "gae_bolg", "Always pierces the heart.");
        assertReskin("architect_scepter", "WAND", "worldedit_wand", "First position set.");
        assertReskin("forgeheart", "DeepSilk", "deep_silk", "Echoes of the Deep Dark.");
        assertReskin("zephyr_boots", "Terraspark Boots", "terraspark", "Walk on water. Sprint on air.");
        assertReskin("blight_scythe", "CrescentRose", "crescent_rose", "It's also a gun.");
        assertReskin("dawnbreaker", "Absolute Radiance", "radiance", "The light\u2026 unforgotten.");
    }

    @Test
    void reskinOnlyAppliesToItsOwningRelic() {
        assertNull(RelicPersonality.resolveAnvilEasterEgg("dawnbreaker", "yamato"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("blight_scythe", "gorehowl"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("phantom_blade", "gorehowl"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("zephyr_boots", "deep silk"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("unknown_relic", "yamato"));
    }

    @Test
    void crescentRoseAndRadianceRejectWrongRelic() {
        assertNull(RelicPersonality.resolveAnvilEasterEgg("dawnbreaker", "crescent rose"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("dawnbreaker", "crescentrose"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("blight_scythe", "radiance"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("blight_scythe", "absolute radiance"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("phantom_blade", "crescent rose"));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("phantom_blade", "radiance"));
    }

    @Test
    void blankOrNullNamesNeverMatch() {
        assertNull(RelicPersonality.resolveAnvilEasterEgg("phantom_blade", null));
        assertNull(RelicPersonality.resolveAnvilEasterEgg("phantom_blade", "   "));
        assertNull(RelicPersonality.resolveAnvilEasterEgg(null, "yamato"));
    }

    // ------------------------------------------------------------------
    // PESU secret subtitles (global, model-neutral)
    // ------------------------------------------------------------------

    @Test
    void pesuSubtitlesAreGlobalAndNeverSwapModels() {
        for (String relicId : new String[]{"phantom_blade", "dawnbreaker", "blight_scythe", "forgeheart"}) {
            assertSubtitleOnly(relicId, "Rowlet", "I'm not gonna sugarcoat it.");
            assertSubtitleOnly(relicId, "rowlet-owl", "I'm not gonna sugarcoat it.");
            assertSubtitleOnly(relicId, "74.9%", "Not eligible for ESA.");
            assertSubtitleOnly(relicId, "74.9", "Not eligible for ESA.");
            assertSubtitleOnly(relicId, "ESA", "Studying starts tomorrow.");
        }
    }

    // ------------------------------------------------------------------
    // Ability-kill copy
    // ------------------------------------------------------------------

    @Test
    void allAbilityKillMessagesFormatExactly() {
        assertEquals("Bobby forgot walls work about as well as PESU Wi-Fi against Alice",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.SOUL_PIERCER_WALLBANG, "Bobby", "Alice"));
        assertEquals("Bobby was told 'Goodbye.' by Alice's Soulreaper Bow",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.SOUL_PIERCER, "Bobby", "Alice"));
        assertEquals("Bobby was shifted down a grade bucket by Alice's Blackhand",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.BLACKHAND_SLAM, "Bobby", "Alice"));
        assertEquals("Bobby got marked absent permanently by Alice",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.PHANTOM_BACKSTAB, "Bobby", "Alice"));
        assertEquals("Bobby fell short of the 75% cutoff against Alice",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.BLIGHT_EXECUTE, "Bobby", "Alice"));
        assertEquals("Bobby forgot their lanyard in Alice's Sanctuary",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.DAWNBREAKER_SANCTUARY, "Bobby", "Alice"));
        assertEquals("Bobby was collateral damage in Alice's GJB rush",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.ARCANITE_BOUNCE, "Bobby", "Alice"));
        assertEquals("Bobby got swept in Alice's GJB canteen rush",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.ARCANITE_CLEAVE, "Bobby", "Alice"));
        assertEquals("Bobby hesitated against Alice's Whisperwind",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.WHISPERWIND_STRIKE, "Bobby", "Alice"));
    }

    // ------------------------------------------------------------------
    // Thresholds
    // ------------------------------------------------------------------

    @Test
    void dawnbreakerSanctuaryAlternatesVariants() {
        assertEquals("Bobby forgot their lanyard in Alice's Sanctuary",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.DAWNBREAKER_SANCTUARY, "Bobby", "Alice", 0));
        assertEquals("Bobby tried to show their PESU app to Alice",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.DAWNBREAKER_SANCTUARY, "Bobby", "Alice", 1));
        assertEquals("Bobby forgot their lanyard in Alice's Sanctuary",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.DAWNBREAKER_SANCTUARY, "Bobby", "Alice", 2));
        assertEquals("Bobby tried to show their PESU app to Alice",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.DAWNBREAKER_SANCTUARY, "Bobby", "Alice", -1));
        // Non-alternating kinds ignore the seed entirely.
        assertEquals("Bobby hesitated against Alice's Whisperwind",
                RelicPersonality.formatAbilityKillMessage(
                        AbilityKillKind.WHISPERWIND_STRIKE, "Bobby", "Alice", 1));
    }

    @Test
    void clutchKillBoundaries() {
        assertFalse(RelicPersonality.isClutchKill(0.0f));
        assertTrue(RelicPersonality.isClutchKill(0.5f));
        assertTrue(RelicPersonality.isClutchKill(3.0f));
        assertFalse(RelicPersonality.isClutchKill(3.1f));
    }

    @Test
    void prideOfPesuThreshold() {
        assertFalse(RelicPersonality.isPrideOfPesu(14));
        assertTrue(RelicPersonality.isPrideOfPesu(15));
        assertTrue(RelicPersonality.isPrideOfPesu(16));
    }

    // ------------------------------------------------------------------
    // Kit-edit safe provenance normalization
    // ------------------------------------------------------------------

    @Test
    void withoutUidStripsProvenanceAndUidOnly() {
        CompoundTag tag = new CompoundTag();
        tag.putString(RelicUidIdentity.UID_KEY, "uid-1");
        tag.putString(RelicPersonality.FORGED_BY_KEY, "Alice");
        tag.putInt(RelicPersonality.PVP_KILLS_KEY, 7);
        tag.putInt(RelicPersonality.STOLEN_COUNT_KEY, 2);
        tag.putString(RelicPersonality.LAST_TAKEN_FROM_KEY, "Bobby");
        tag.putString("relicbound_relic_id", "phantom_blade");

        CompoundTag stripped = RelicUidIdentity.withoutUid(tag);
        assertNotNull(stripped);
        assertFalse(stripped.contains(RelicUidIdentity.UID_KEY));
        assertFalse(stripped.contains(RelicPersonality.FORGED_BY_KEY));
        assertFalse(stripped.contains(RelicPersonality.PVP_KILLS_KEY));
        assertFalse(stripped.contains(RelicPersonality.STOLEN_COUNT_KEY));
        assertFalse(stripped.contains(RelicPersonality.LAST_TAKEN_FROM_KEY));
        assertEquals("phantom_blade", stripped.getStringOr("relicbound_relic_id", ""));
        // The original tag is never mutated.
        assertTrue(tag.contains(RelicPersonality.FORGED_BY_KEY));
        assertTrue(tag.contains(RelicUidIdentity.UID_KEY));
    }

    @Test
    void sameTagIgnoringUidIgnoresHistoryButNotContent() {
        CompoundTag pristine = new CompoundTag();
        pristine.putString("relicbound_relic_id", "phantom_blade");

        CompoundTag lived = new CompoundTag();
        lived.putString("relicbound_relic_id", "phantom_blade");
        lived.putString(RelicUidIdentity.UID_KEY, "uid-9");
        lived.putString(RelicPersonality.FORGED_BY_KEY, "Alice");
        lived.putInt(RelicPersonality.PVP_KILLS_KEY, 15);
        lived.putInt(RelicPersonality.STOLEN_COUNT_KEY, 3);
        lived.putString(RelicPersonality.LAST_TAKEN_FROM_KEY, "Bobby");

        assertTrue(RelicUidIdentity.sameTagIgnoringUid(pristine, lived));
        CompoundTag historyOnly = new CompoundTag();
        historyOnly.putString(RelicUidIdentity.UID_KEY, "uid-10");
        historyOnly.putString(RelicPersonality.FORGED_BY_KEY, "Alice");
        assertTrue(RelicUidIdentity.sameTagIgnoringUid(null, historyOnly));
        assertFalse(RelicUidIdentity.sameTagIgnoringUid(null, lived));

        lived.putString("relicbound_relic_id", "blight_scythe");
        assertFalse(RelicUidIdentity.sameTagIgnoringUid(pristine, lived));
    }

    private static void assertReskin(String relicId, String customName,
                                     String modelKey, String subtitle) {
        ReskinMatch match = RelicPersonality.resolveAnvilEasterEgg(relicId, customName);
        assertNotNull(match, relicId + " / " + customName);
        assertEquals(modelKey, match.modelKey(), relicId + " / " + customName);
        assertEquals(subtitle, match.subtitle(), relicId + " / " + customName);
    }

    private static void assertSubtitleOnly(String relicId, String customName, String subtitle) {
        ReskinMatch match = RelicPersonality.resolveAnvilEasterEgg(relicId, customName);
        assertNotNull(match, relicId + " / " + customName);
        assertNull(match.modelKey(), relicId + " / " + customName);
        assertEquals(subtitle, match.subtitle(), relicId + " / " + customName);
    }
}
