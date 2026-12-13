package com.relicbound.util;

import java.util.Locale;
import java.util.Set;

/**
 * Pure helpers for the optional modpack content used by quests and the
 * Structure Hunt event.
 *
 * <p>Nothing here loads a mod class or requires a mod at runtime. Callers pass
 * registry IDs (for example {@code mes:enderkeep_courtyard}) and only the
 * namespace is inspected, so an unrelated datapack table is never matched by
 * accident.</p>
 */
public final class ContentTargets {
    private ContentTargets() {
    }

    /** Structure namespaces shipped by Dungeons &amp; Taverns, Repurposed Structures and Moog's End Structures. */
    public static final Set<String> MODDED_STRUCTURE_NAMESPACES =
            Set.of("mes", "nova_structures", "repurposed_structures");

    /** Biome namespaces shipped by Better End, Better Nether and Biomes O' Plenty. */
    public static final Set<String> MODDED_BIOME_NAMESPACES =
            Set.of("betterend", "betternether", "biomesoplenty");

    /** Lootr container block paths that actually contain loot. */
    private static final Set<String> LOOTR_CONTAINER_PATHS = Set.of(
            "chest", "trapped_chest", "barrel", "shulker_box",
            "copper_chest", "exposed_copper_chest", "weathered_copper_chest",
            "oxidized_copper_chest", "decorated_pot", "suspicious_sand",
            "suspicious_gravel"
    );

    /** Returns the namespace of an ID such as {@code betterend:shadow_forest}. */
    public static String namespace(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        if (colon <= 0) return "";
        return id.substring(0, colon).toLowerCase(Locale.ROOT);
    }

    /** Returns the path of an ID, or the whole string when it has no namespace. */
    public static String path(String id) {
        if (id == null) return "";
        int colon = id.indexOf(':');
        String path = colon >= 0 ? id.substring(colon + 1) : id;
        return path.toLowerCase(Locale.ROOT);
    }

    public static boolean isModdedStructureNamespace(String namespace) {
        return namespace != null && MODDED_STRUCTURE_NAMESPACES.contains(namespace.toLowerCase(Locale.ROOT));
    }

    public static boolean isModdedBiomeNamespace(String namespace) {
        return namespace != null && MODDED_BIOME_NAMESPACES.contains(namespace.toLowerCase(Locale.ROOT));
    }

    public static boolean isBetterEndBiome(String biomeId) {
        return "betterend".equals(namespace(biomeId));
    }

    /** True only for Lootr loot containers, not decorative blocks or trophies. */
    public static boolean isLootrContainer(String blockId) {
        return "lootr".equals(namespace(blockId))
                && LOOTR_CONTAINER_PATHS.contains(path(blockId));
    }
}
