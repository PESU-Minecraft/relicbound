package com.relicbound.util;

import com.relicbound.relic.RelicType;

import java.util.Locale;

/**
 * Pure, registry-free personality helpers shared by the live manager and JUnit.
 *
 * <p>Everything here is plain string/number logic: no Minecraft registries, no
 * server bootstrap and no item lookups. That keeps the Allusions x r/PESU
 * easter eggs, ability-kill copy and provenance rules unit-testable without a
 * running game.</p>
 */
public final class RelicPersonality {

    /** Player name that first forged/claimed this relic instance. */
    public static final String FORGED_BY_KEY = "relicbound_forged_by";
    /** Lifetime SMP PvP kill count tracked on the active combat relic. */
    public static final String PVP_KILLS_KEY = "relicbound_pvp_kills";
    /** How many times a Mythic has changed hands (theft / claim / pickup). */
    public static final String STOLEN_COUNT_KEY = "relicbound_stolen_count";
    /** Previous Mythic holder displayed in the theft provenance line. */
    public static final String LAST_TAKEN_FROM_KEY = "relicbound_last_taken_from";
    /** Player-kill count that earns the "★ Pride of PESU" title. */
    public static final int PRIDE_OF_PESU_THRESHOLD = 15;

    private RelicPersonality() {
    }

    /** A secret anvil reskin: optional model override plus a flavour subtitle. */
    public record ReskinMatch(String modelKey, String subtitle) {
    }

    /**
     * Resolves a secret anvil rename for one relic.
     *
     * <p>Sister-weapon reskins only match their owning relic. The PESU memes are
     * global and work on every valid relic, but never change the item model.</p>
     *
     * @param relicId    stable relic id ({@code phantom_blade}, {@code ...})
     * @param customName anvil-renamed display name, may be {@code null}
     * @return the match, or {@code null} when the name is not an easter egg
     */
    public static ReskinMatch resolveAnvilEasterEgg(String relicId, String customName) {
        if (relicId == null || customName == null) return null;
        RelicType type = RelicType.byId(relicId);
        if (type == null) return null;
        String name = normalize(customName);
        if (name.isEmpty()) return null;

        ReskinMatch sister = switch (type) {
            case PHANTOM_BLADE -> name.equals("yamato")
                    ? new ReskinMatch("yamato", "Foolishness.") : null;
            case STORMCALLER_AXE -> name.equals("gorehowl")
                    ? new ReskinMatch("gorehowl", "Blood and thunder.") : null;
            case BLOODFANG_MACE -> name.equals("sulfuras")
                    ? new ReskinMatch("sulfuras", "BY FIRE BE PURGED.") : null;
            case SOULREAPER_BOW -> name.equals("ginrei kojaku") || name.equals("ginreikojaku")
                    ? new ReskinMatch("ginrei_kojaku", "Heilig Pfeil.") : null;
            case WHISPERWIND -> name.equals("gae bolg") || name.equals("gaebolg")
                    ? new ReskinMatch("gae_bolg", "Always pierces the heart.") : null;
            case ARCHITECT_SCEPTER -> name.equals("//wand") || name.equals("wand")
                    ? new ReskinMatch("worldedit_wand", "First position set.") : null;
            case FORGEHEART -> name.equals("deep silk") || name.equals("deepsilk")
                    ? new ReskinMatch("deep_silk", "Echoes of the Deep Dark.") : null;
            case ZEPHYR_BOOTS -> name.equals("terraspark") || name.equals("terraspark boots")
                    ? new ReskinMatch("terraspark", "Walk on water. Sprint on air.") : null;
            case BLIGHT_SCYTHE -> name.equals("crescent rose") || name.equals("crescentrose")
                    ? new ReskinMatch("crescent_rose", "It's also a gun.") : null;
            case DAWNBREAKER -> name.equals("radiance") || name.equals("absolute radiance")
                    ? new ReskinMatch("radiance", "The light\u2026 unforgotten.") : null;
        };
        if (sister != null) return sister;

        // Global PESU memes: subtitle only, never a model swap.
        if (name.equals("rowlet") || name.equals("rowlet-owl")) {
            return new ReskinMatch(null, "I'm not gonna sugarcoat it.");
        }
        if (name.equals("74.9%") || name.equals("74.9")) {
            return new ReskinMatch(null, "Not eligible for ESA.");
        }
        if (name.equals("esa")) {
            return new ReskinMatch(null, "Studying starts tomorrow.");
        }
        return null;
    }

    /** Trim, collapse internal whitespace, and case-fold for comparison. */
    private static String normalize(String value) {
        return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    /** Rare ability-kill flavour text, one variant per relic interaction. */
    public enum AbilityKillKind {
        SOUL_PIERCER_WALLBANG,
        SOUL_PIERCER,
        BLACKHAND_SLAM,
        PHANTOM_BACKSTAB,
        BLIGHT_EXECUTE,
        DAWNBREAKER_SANCTUARY,
        ARCANITE_BOUNCE,
        ARCANITE_CLEAVE,
        WHISPERWIND_STRIKE
    }

    /** Formats the broadcast line for a rare ability kill. */
    public static String formatAbilityKillMessage(AbilityKillKind kind, String victim, String killer) {
        return formatAbilityKillMessage(kind, victim, killer, 0);
    }

    /**
     * Formats the broadcast line for a rare ability kill, with a variant seed.
     *
     * <p>Only {@link AbilityKillKind#DAWNBREAKER_SANCTUARY} currently alternates
     * (odd seeds pick the PESU-app line); every other kind has exactly one line.</p>
     */
    public static String formatAbilityKillMessage(AbilityKillKind kind, String victim,
                                                  String killer, int variantSeed) {
        if (kind == null) return "";
        String v = victim == null ? "" : victim;
        String k = killer == null ? "" : killer;
        return switch (kind) {
            case SOUL_PIERCER_WALLBANG -> v + " forgot walls work about as well as PESU Wi-Fi against " + k;
            case SOUL_PIERCER -> v + " was told 'Goodbye.' by " + k + "'s Soulreaper Bow";
            case BLACKHAND_SLAM -> v + " was shifted down a grade bucket by " + k + "'s Blackhand";
            case PHANTOM_BACKSTAB -> v + " got marked absent permanently by " + k;
            case BLIGHT_EXECUTE -> v + " fell short of the 75% cutoff against " + k;
            case DAWNBREAKER_SANCTUARY -> Math.floorMod(variantSeed, 2) == 1
                    ? v + " tried to show their PESU app to " + k
                    : v + " forgot their lanyard in " + k + "'s Sanctuary";
            case ARCANITE_BOUNCE -> v + " was collateral damage in " + k + "'s GJB rush";
            case ARCANITE_CLEAVE -> v + " got swept in " + k + "'s GJB canteen rush";
            case WHISPERWIND_STRIKE -> v + " hesitated against " + k + "'s Whisperwind";
        };
    }

    /** Clutch callout boundary: alive but at or below 1.5 hearts. */
    public static boolean isClutchKill(float killerHealth) {
        return killerHealth > 0.0f && killerHealth <= 3.0f;
    }

    /** True once a relic has earned the server PvP title. */
    public static boolean isPrideOfPesu(int pvpKills) {
        return pvpKills >= PRIDE_OF_PESU_THRESHOLD;
    }
}
