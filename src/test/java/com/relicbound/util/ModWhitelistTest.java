package com.relicbound.util;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Strict-whitelist client verification: the allowlists are subset checks, so a
 * player who omits an optional mod is still accepted, while unknown mod ids or
 * JAR hashes are rejected with a descriptive message.
 */
class ModWhitelistTest {
    private static final List<String> BLOCKED = List.of("freecam", "xray", "baritone");
    private static final List<String> ALLOWED_MODS = List.of(
            "sodium", "ambientsounds", "waystones", "travelersbackpack");
    private static final List<String> ALLOWED_HASHES = List.of(
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
            "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc");

    private static List<String> verify(List<String> mods, List<String> hashes) {
        return ModWhitelist.evaluate(mods, hashes, BLOCKED, ALLOWED_MODS, ALLOWED_HASHES, true);
    }

    @Test
    void fullAllowedModIdsAndHashesAreAccepted() {
        List<String> mismatches = verify(
                List.of("minecraft", "java", "fabricloader", "fabric-api", "mixinextras",
                        "relicbound", "sodium", "ambientsounds", "waystones", "travelersbackpack"),
                ALLOWED_HASHES);
        assertTrue(mismatches.isEmpty(), "expected acceptance, got " + mismatches);
    }

    @Test
    void validSubsetWithOptionalAmbientSoundsOmittedIsAccepted() {
        // AmbientSounds is optional; a client that does not install it still
        // sends a legitimate subset of the whitelist.
        List<String> mismatches = verify(
                List.of("minecraft", "fabric-api", "sodium", "waystones", "travelersbackpack"),
                ALLOWED_HASHES.subList(0, 2));
        assertTrue(mismatches.isEmpty(), "expected acceptance, got " + mismatches);
    }

    @Test
    void unknownModIdIsRejectedAndNamed() {
        List<String> mismatches = verify(
                List.of("sodium", "waystones", "evilcheat"),
                ALLOWED_HASHES);
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).contains("evilcheat"),
                "kick message must name the unknown mod id: " + mismatches);
    }

    @Test
    void unknownJarHashIsRejectedUnderStrictMode() {
        String rogue = "d".repeat(64);
        List<String> hashes = new java.util.ArrayList<>(ALLOWED_HASHES);
        hashes.add(rogue);

        List<String> mismatches = verify(List.of("sodium"), hashes);
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).contains("unapproved JAR"),
                "kick message must flag the unapproved JAR: " + mismatches);
        assertTrue(mismatches.get(0).contains(rogue.substring(0, 16)),
                "kick message must quote the unapproved hash: " + mismatches);
    }

    @Test
    void missingHashListIsRejected() {
        List<String> mismatches = verify(List.of("sodium"), List.of());
        assertEquals(List.of("no client JAR hashes sent"), mismatches);
    }

    @Test
    void legitimateFabricCoreAndApiModulesAreAccepted() {
        List<String> mismatches = verify(
                List.of("minecraft", "java", "fabricloader", "fabric-api",
                        "fabric-language-kotlin", "fabric-api-base",
                        "fabric-lifecycle-events-v1", "fabric-networking-api-v1",
                        "fabric-command-api-v2", "fabric-rendering-fluids-v1",
                        "mixinextras", "relicbound", "sodium"),
                ALLOWED_HASHES);
        assertTrue(mismatches.isEmpty(), "expected Fabric modules to be accepted, got " + mismatches);
    }

    @Test
    void fakeFabricPrefixedCheatsAreRejected() {
        // The old `startsWith("fabric")` exemption accepted these silently.
        for (String fake : List.of("fabricutils", "fabriccheat", "fabric-client",
                "fabricutils-v1", "fabriccheats-v1")) {
            List<String> mismatches = verify(List.of(fake), ALLOWED_HASHES);
            assertEquals(1, mismatches.size(),
                    "expected " + fake + " to be rejected, got " + mismatches);
            assertTrue(mismatches.get(0).contains(fake),
                    "kick message must name " + fake + ": " + mismatches);
        }
    }

    @Test
    void fabricExemptionIsStrictAboutVersionedModuleShape() {
        assertTrue(ModWhitelist.isFabricModId("fabric-api"));
        assertTrue(ModWhitelist.isFabricModId("fabric-lifecycle-events-v1"));
        assertTrue(ModWhitelist.isFabricModId("fabric-api-base"));
        assertTrue(ModWhitelist.isFabricModId("fabricloader"));
        assertFalse(ModWhitelist.isFabricModId("fabricutils"));
        assertFalse(ModWhitelist.isFabricModId("fabric-cheats"));
        assertFalse(ModWhitelist.isFabricModId("fabriclifecycle"));
    }

    @Test
    void blockedModWinsEvenWhenWhitelisted() {
        // A hacked-client id is never accepted, even if an operator listed it.
        List<String> mismatches = ModWhitelist.evaluate(
                List.of("freecammc"), List.of(), BLOCKED,
                List.of("freecammc"), List.of(), true);
        assertFalse(mismatches.isEmpty());
        assertTrue(mismatches.get(0).startsWith("blocked mod: "), mismatches.toString());
    }
}
