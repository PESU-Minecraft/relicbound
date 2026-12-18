package com.relicbound.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
    private static final String ROGUE_HASH = "d".repeat(64);
    private static final List<String> CORE_MODS = List.of("sodium", "waystones");
    private static final List<String> OPTIONAL_MODS = List.of("ambientsounds", "fabricskyboxes");

    private static List<String> verify(List<String> mods, List<String> hashes) {
        return ModWhitelist.evaluate(mods, hashes, BLOCKED, ALLOWED_MODS, ALLOWED_HASHES, true);
    }

    /** 8-arg helper: core mods + optional mods + JAR owner attribution. */
    private static List<String> verifyOptional(List<String> mods, List<String> hashes,
                                               List<String> owners) {
        return ModWhitelist.evaluate(mods, hashes, owners, BLOCKED,
                CORE_MODS, OPTIONAL_MODS, ALLOWED_HASHES, true);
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

    // ------------------------------------------------------------------
    // Optional-mod JAR ownership (8-arg evaluate)
    // ------------------------------------------------------------------

    @Test
    void optionalModWithUnpinnedHashIsAcceptedWhenOwnerMatches() {
        List<String> mismatches = verifyOptional(
                List.of("minecraft", "fabric-api", "sodium", "ambientsounds"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("minecraft", "ambientsounds"));
        // sodium uses the pinned hash; the ambientsounds JAR hash is not pinned
        // but its owner is explicitly trusted, so it is waived.
        assertTrue(mismatches.isEmpty(), "expected optional JAR acceptance, got " + mismatches);
    }

    @Test
    void optionalModBundlingJijLibrariesIsAccepted() {
        for (String nested : List.of("fabric-resource-loader-v0", "mixinextras")) {
            List<String> mismatches = verifyOptional(
                    List.of("minecraft", "sodium", "ambientsounds"),
                    List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                    List.of("sodium", "ambientsounds," + nested));
            assertTrue(mismatches.isEmpty(),
                    "expected nested " + nested + " to be tolerated, got " + mismatches);
        }
    }

    @Test
    void tamperedRelicboundJarIsRejectedEvenWhenListedOptional() {
        List<String> mismatches = ModWhitelist.evaluate(
                List.of("minecraft", "relicbound", "ambientsounds"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("minecraft", "relicbound"),
                BLOCKED,
                CORE_MODS,
                List.of("relicbound", "ambientsounds"),
                ALLOWED_HASHES,
                true);
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void tamperedCoreModJarIsRejectedEvenWhenListedOptional() {
        List<String> mismatches = ModWhitelist.evaluate(
                List.of("minecraft", "xaerominimap"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("minecraft", "xaerominimap"),
                BLOCKED,
                List.of("xaerominimap"),
                List.of("xaerominimap"),
                ALLOWED_HASHES,
                true);
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void tamperedFabricApiJarIsRejected() {
        List<String> mismatches = ModWhitelist.evaluate(
                List.of("minecraft", "fabric-api", "ambientsounds"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("minecraft", "fabric-api"),
                BLOCKED,
                CORE_MODS,
                List.of("fabric-api", "ambientsounds"),
                ALLOWED_HASHES,
                true);
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void unclaimedJarIsStillRejected() {
        List<String> mismatches = verifyOptional(
                List.of("minecraft", "sodium"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("sodium", ""));
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void fakeJarClaimingOnlyMixinextrasIsRejected() {
        List<String> mismatches = verifyOptional(
                List.of("minecraft", "sodium"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("sodium", "mixinextras"));
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void mixedJarWithUnapprovedOwnerIsRejected() {
        List<String> mismatches = verifyOptional(
                List.of("minecraft", "sodium", "ambientsounds"),
                List.of(ALLOWED_HASHES.get(0), ROGUE_HASH),
                List.of("sodium", "ambientsounds,evilmod"));
        assertEquals(1, mismatches.size(), "expected one mismatch, got " + mismatches);
        assertTrue(mismatches.get(0).startsWith("unapproved JAR: "), mismatches.toString());
    }

    @Test
    void blacklistedModInOptionalListIsStillRejected() {
        List<String> mismatches = ModWhitelist.evaluate(
                List.of("minecraft", "freecammc", "ambientsounds"),
                List.of(ALLOWED_HASHES.get(0), ALLOWED_HASHES.get(1)),
                List.of("minecraft", "ambientsounds"),
                BLOCKED,
                CORE_MODS,
                List.of("freecammc", "ambientsounds"),
                ALLOWED_HASHES,
                true);
        assertFalse(mismatches.isEmpty(), "blacklisted mod must always be rejected");
        assertTrue(mismatches.get(0).startsWith("blocked mod: "), mismatches.toString());
    }

    @Test
    void extractUsedOptionalModIdsReturnsSortedClientOptionalIds() {
        List<String> used = ModWhitelist.extractUsedOptionalModIds(
                List.of("minecraft", "fabric-api", "sodium", "waystones",
                        "fabricskyboxes", "ambientsounds", "AmbientSounds"),
                CORE_MODS,
                List.of("sodium", "relicbound", "minecraft", "mixinextras",
                        "ambientsounds", "fabricskyboxes"));
        assertEquals(List.of("ambientsounds", "fabricskyboxes"), used);
    }

    @Test
    void extractUsedOptionalModIdsIsEmptyWithoutOptionalMods() {
        assertTrue(ModWhitelist.extractUsedOptionalModIds(
                List.of("minecraft", "sodium"), CORE_MODS, OPTIONAL_MODS).isEmpty());
    }

    // ------------------------------------------------------------------
    // Option A: 3-layer required-core + blacklist + audit (11-arg evaluate)
    // ------------------------------------------------------------------

    private static final List<String> REQUIRED_CORE_MODS = List.of(
            "relicbound", "bettercombat", "xaerominimap", "xaeroworldmap",
            "openpartiesandclaims");
    private static final String RB_HASH = "1".repeat(64);
    private static final String BETTERCOMBAT_HASH = "2".repeat(64);
    private static final String MINIMAP_HASH = "3".repeat(64);
    private static final String WORLDMAP_HASH = "4".repeat(64);
    private static final String OPAC_HASH = "5".repeat(64);
    private static final String SODIUM_HASH = "6".repeat(64);
    private static final String IRIS_HASH = "7".repeat(64);
    private static final String LUNAR_MOD_HASH = "8".repeat(64);
    private static final String REPLAY_HASH = "9".repeat(64);
    private static final String OTHER_OFFICIAL_HASH = "c".repeat(64);
    private static final String LUNAR_SODIUM_HASH = "a".repeat(64);
    private static final String LUNAR_IRIS_HASH = "b".repeat(64);
    private static final String TAMPERED_HASH = "e".repeat(64);

    private static final List<String> OFFICIAL_MODS = List.of(
            "minecraft", "java", "fabricloader", "fabric-api", "mixinextras",
            "relicbound", "bettercombat", "xaerominimap", "xaeroworldmap",
            "openpartiesandclaims", "sodium", "iris", "litematica", "betterf3",
            "waystones", "travelersbackpack");
    private static final List<String> OFFICIAL_OWNERS = List.of(
            "minecraft", "sodium", "fabric-loader", "fabric-api", "mixinextras",
            "relicbound", "bettercombat", "xaerominimap", "xaeroworldmap",
            "openpartiesandclaims", "sodium", "iris", "litematica", "betterf3",
            "waystones", "travelersbackpack");
    private static final List<String> OFFICIAL_NAMES = List.of(
            "minecraft", "java", "fabric-loader-0.20.1.jar", "fabric-api-0.141.0.jar",
            "mixinextras-0.4.1.jar", "relicbound-1.0.0.jar", "bettercombat-3.2.4.jar",
            "xaerominimap-26.6.3.jar", "xaeroworldmap-1.47.3.jar",
            "openpartiesandclaims-0.34.1.jar", "sodium-0.9.2.jar", "iris-1.11.4.jar",
            "litematica-0.19.50.jar", "betterf3-11.0.3.jar", "waystones-26.2.jar",
            "travelersbackpack-26.2.jar");
    private static final List<String> OFFICIAL_HASHES = List.of(
            "0".repeat(64), SODIUM_HASH, "0".repeat(63) + "1", "0".repeat(63) + "2",
            "0".repeat(63) + "3", RB_HASH, BETTERCOMBAT_HASH, MINIMAP_HASH,
            WORLDMAP_HASH, OPAC_HASH, SODIUM_HASH, IRIS_HASH, OTHER_OFFICIAL_HASH,
            OTHER_OFFICIAL_HASH, OTHER_OFFICIAL_HASH, OTHER_OFFICIAL_HASH);

    private static List<String> optionA(List<String> mods, List<String> hashes,
                                        List<String> owners, List<String> names) {
        return optionA(mods, hashes, owners, names, false);
    }

    private static List<String> optionA(List<String> mods, List<String> hashes,
                                        List<String> owners, List<String> names,
                                        boolean strict) {
        return ModWhitelist.evaluate(mods, hashes, owners, names, BLOCKED,
                OFFICIAL_MODS, List.of(), REQUIRED_CORE_MODS, OFFICIAL_HASHES,
                strict, true);
    }

    @Test
    void optionAPristineOfficialPackIsAccepted() {
        List<String> mismatches = optionA(OFFICIAL_MODS, OFFICIAL_HASHES,
                OFFICIAL_OWNERS, OFFICIAL_NAMES);
        assertTrue(mismatches.isEmpty(), "expected Option A acceptance, got " + mismatches);
    }

    @Test
    void optionAExtraLunarAndReplayModsPassAndAppearInAudit() {
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.add("lunar");
        mods.add("replaymod");
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.add(LUNAR_MOD_HASH);
        hashes.add(REPLAY_HASH);
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.add("lunar");
        owners.add("replaymod");
        List<String> names = new java.util.ArrayList<>(OFFICIAL_NAMES);
        names.add("lunar-client-26.2.jar");
        names.add("replaymod-1.0.0.jar");

        List<String> mismatches = optionA(mods, hashes, owners, names);
        assertTrue(mismatches.isEmpty(), "extra non-core mods must pass, got " + mismatches);

        ModWhitelist.AuditReport audit = ModWhitelist.collectAuditReport(
                mods, hashes, owners, names, OFFICIAL_MODS, List.of(), OFFICIAL_HASHES);
        assertFalse(audit.isEmpty());
        assertTrue(audit.extraModIds().contains("lunar"), audit.toString());
        assertTrue(audit.extraModIds().contains("replaymod"), audit.toString());
        assertTrue(audit.extraJars().stream().anyMatch(j -> j.startsWith("lunar-client-26.2.jar")),
                audit.toString());
        assertTrue(audit.extraJars().stream().anyMatch(j -> j.startsWith("replaymod-1.0.0.jar")),
                audit.toString());
    }

    @Test
    void optionALunarBundledSodiumAndIrisPassAndAppearInAudit() {
        // Lunar ships its own sodium/iris JARs whose hashes are not pinned to
        // the official Modrinth build. They are non-core, so Option A accepts
        // them and merely reports them in the audit log.
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.set(OFFICIAL_MODS.indexOf("sodium"), LUNAR_SODIUM_HASH);
        hashes.set(OFFICIAL_MODS.indexOf("iris"), LUNAR_IRIS_HASH);
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.set(OFFICIAL_MODS.indexOf("sodium"), "lunar");
        owners.set(OFFICIAL_MODS.indexOf("iris"), "lunar");

        List<String> mismatches = optionA(OFFICIAL_MODS, hashes, owners, OFFICIAL_NAMES);
        assertTrue(mismatches.isEmpty(), "Lunar sodium/iris must pass Option A, got " + mismatches);

        ModWhitelist.AuditReport audit = ModWhitelist.collectAuditReport(
                OFFICIAL_MODS, hashes, owners, OFFICIAL_NAMES,
                OFFICIAL_MODS, List.of(), OFFICIAL_HASHES);
        assertTrue(audit.extraModIds().isEmpty(), audit.toString());
        assertTrue(audit.extraJars().stream().anyMatch(j -> j.startsWith("sodium-0.9.2.jar")),
                audit.toString());
        assertTrue(audit.extraJars().stream().anyMatch(j -> j.startsWith("iris-1.11.4.jar")),
                audit.toString());
    }

    @Test
    void optionATamperedRelicboundJarIsRejected() {
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.set(OFFICIAL_MODS.indexOf("relicbound"), TAMPERED_HASH);
        List<String> mismatches = optionA(OFFICIAL_MODS, hashes, OFFICIAL_OWNERS, OFFICIAL_NAMES);
        assertFalse(mismatches.isEmpty());
        assertTrue(mismatches.stream().anyMatch(m -> m.startsWith("modified core JAR:")
                        && m.contains("relicbound")),
                mismatches.toString());
    }

    @Test
    void optionAMissingRequiredModsAreRejected() {
        for (String core : List.of("xaerominimap", "bettercombat")) {
            List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
            mods.remove(core);
            List<String> mismatches = optionA(mods, OFFICIAL_HASHES,
                    OFFICIAL_OWNERS, OFFICIAL_NAMES);
            assertTrue(mismatches.contains("missing required mod: " + core),
                    "expected missing " + core + ", got " + mismatches);
        }
    }

    @Test
    void optionATamperedRequiredCoreJarsAreRejected() {
        for (String core : List.of("xaerominimap", "bettercombat")) {
            List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
            hashes.set(OFFICIAL_MODS.indexOf(core), TAMPERED_HASH);
            List<String> mismatches = optionA(OFFICIAL_MODS, hashes,
                    OFFICIAL_OWNERS, OFFICIAL_NAMES);
            assertTrue(mismatches.stream().anyMatch(m -> m.startsWith("modified core JAR:")
                            && m.contains(core)),
                    "expected tampered " + core + ", got " + mismatches);
        }
    }

    @Test
    void optionAMissingRelicboundJarIsRejected() {
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.remove("relicbound");
        List<String> mismatches = optionA(mods, OFFICIAL_HASHES, OFFICIAL_OWNERS, OFFICIAL_NAMES);
        assertTrue(mismatches.contains("missing required mod: relicbound"), mismatches.toString());
    }

    @Test
    void optionABlacklistedJarFilenameIsRejectedEvenWithHarmlessModId() {
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.add("harmlesshud");
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.add(TAMPERED_HASH);
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.add("harmlesshud");
        List<String> names = new java.util.ArrayList<>(OFFICIAL_NAMES);
        names.add("Wurst-Client-26.2.jar");

        List<String> mismatches = optionA(mods, hashes, owners, names);
        assertTrue(mismatches.contains("blocked JAR: Wurst-Client-26.2.jar"), mismatches.toString());
    }

    @Test
    void optionABlacklistedCheatTokenOwnerIsRejected() {
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.add("meteor-client");
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.add("harmlesshud");
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.add(TAMPERED_HASH);
        List<String> names = new java.util.ArrayList<>(OFFICIAL_NAMES);
        names.add("harmlesshud.jar");

        List<String> mismatches = optionA(mods, hashes, owners, names);
        assertTrue(mismatches.contains("blocked mod: meteor-client"), mismatches.toString());
    }

    @Test
    void optionABlacklistedCheatSubstringModIdIsRejected() {
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.add("wurstclient");
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.add(TAMPERED_HASH);
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.add("wurstclient");
        List<String> names = new java.util.ArrayList<>(OFFICIAL_NAMES);
        names.add("wurstclient.jar");

        List<String> mismatches = optionA(mods, hashes, owners, names);
        assertTrue(mismatches.contains("blocked mod: wurstclient"), mismatches.toString());
    }

    @Test
    void optionAStrictModeStillRejectsUnknownMods() {
        List<String> mods = new java.util.ArrayList<>(OFFICIAL_MODS);
        mods.add("evilcheat");
        List<String> hashes = new java.util.ArrayList<>(OFFICIAL_HASHES);
        hashes.add(TAMPERED_HASH);
        List<String> owners = new java.util.ArrayList<>(OFFICIAL_OWNERS);
        owners.add("evilcheat");
        List<String> names = new java.util.ArrayList<>(OFFICIAL_NAMES);
        names.add("evilcheat.jar");

        List<String> mismatches = optionA(mods, hashes, owners, names, true);
        assertTrue(mismatches.contains("mod not whitelisted: evilcheat"), mismatches.toString());
        assertTrue(mismatches.contains("unapproved JAR: " + TAMPERED_HASH.substring(0, 16) + "..."),
                mismatches.toString());
    }


    // ------------------------------------------------------------------
    // Real shipped pack + config regression checks
    // ------------------------------------------------------------------

    private static List<String> stringList(com.google.gson.JsonArray array) {
        List<String> out = new ArrayList<>();
        if (array == null) return out;
        for (JsonElement element : array) {
            if (element != null && !element.isJsonNull()) out.add(element.getAsString());
        }
        return out;
    }

    private static JsonObject loadModrinthIndex() throws IOException {
        Path extracted = Path.of("pack/extracted/modrinth.index.json");
        if (Files.isRegularFile(extracted)) {
            return JsonParser.parseString(Files.readString(extracted)).getAsJsonObject();
        }
        Path distMrpack = Path.of("dist/PESU-MC-S4-26.2.mrpack");
        Path mrpack = Files.isRegularFile(distMrpack)
                ? distMrpack
                : Path.of("pack/PESU-MC-S4-26.2.mrpack");
        return loadModrinthIndexFromMrpack(mrpack);
    }

    static JsonObject loadModrinthIndexFromMrpack(Path mrpack) throws IOException {
        try (ZipFile zip = new ZipFile(mrpack.toFile())) {
            ZipEntry entry = zip.getEntry("modrinth.index.json");
            assertTrue(entry != null, "mrpack is missing modrinth.index.json: " + mrpack);
            try (InputStream in = zip.getInputStream(entry)) {
                return JsonParser.parseString(
                        new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }
    }

    @Test
    void trackedMrpackContainsModrinthIndexWith77ModJars() throws Exception {
        JsonObject index = loadModrinthIndexFromMrpack(Path.of("dist/PESU-MC-S4-26.2.mrpack"));
        int modJars = 0;
        for (JsonElement element : index.getAsJsonArray("files")) {
            String path = element.getAsJsonObject().get("path").getAsString();
            if (path.startsWith("mods/") && path.endsWith(".jar")) modJars++;
        }
        assertEquals(77, modJars, "tracked mrpack must declare 77 mods/*.jar entries");
    }

    @Test
    void realPackStrictWhitelistAcceptsPostHogAndRejectsParallelArraysAndEmptyHashes() throws Exception {
        JsonObject config = JsonParser.parseString(Files.readString(
                Path.of("server/config/relicbound.json"))).getAsJsonObject();
        JsonObject index = loadModrinthIndex();

        List<String> allowedMods = stringList(config.getAsJsonArray("allowedModIds"));
        List<String> blocked = stringList(config.getAsJsonArray("blockedModIds"));
        List<String> required = stringList(config.getAsJsonArray("requiredCoreModIds"));
        List<String> allowedHashes = stringList(config.getAsJsonArray("allowedJarHashes"));
        assertTrue(allowedMods.contains("com_posthog_java_posthog"),
                "server config must whitelist the PostHog library mod id");
        assertEquals(78, allowedHashes.size(), "pinned client JAR hash count");

        List<String> clients = new ArrayList<>(List.of(
                "minecraft", "java", "fabricloader", "fabric-api", "mixinextras", "relicbound"));
        clients.addAll(allowedMods);
        assertTrue(clients.contains("com_posthog_java_posthog"));

        List<String> names = new ArrayList<>();
        for (JsonElement element : index.getAsJsonArray("files")) {
            String path = element.getAsJsonObject().get("path").getAsString();
            if (path.startsWith("mods/")) names.add(path.substring("mods/".length()));
        }
        // The client overrides ship the mod JAR itself, bringing the real pack
        // allowlist to 78 JARs (77 Modrinth mods + relicbound override).
        names.add("relicbound-1.0.0.jar");
        assertEquals(78, names.size(), "real pack JAR name list must match the 78 pinned hashes");

        List<String> owners = new ArrayList<>(allowedHashes.size());
        for (int i = 0; i < allowedHashes.size(); i++) {
            owners.add(i == 0 ? "relicbound" : "minecraft");
        }

        List<String> accepted = ModWhitelist.evaluate(clients, allowedHashes, owners, names,
                blocked, allowedMods, List.of(), required, allowedHashes, true, true);
        assertTrue(accepted.isEmpty(), "the real pack config must pass strict verification, got " + accepted);

        List<String> ownerMismatch = ModWhitelist.evaluate(clients, allowedHashes,
                owners.subList(0, owners.size() - 1), names,
                blocked, allowedMods, List.of(), required, allowedHashes, true, true);
        assertTrue(ownerMismatch.stream().anyMatch(m ->
                        m.startsWith("JAR owner list size")),
                "owner/hash length mismatch must fail closed: " + ownerMismatch);

        List<String> nameMismatch = ModWhitelist.evaluate(clients, allowedHashes, owners,
                names.subList(0, names.size() - 1),
                blocked, allowedMods, List.of(), required, allowedHashes, true, true);
        assertTrue(nameMismatch.stream().anyMatch(m ->
                        m.startsWith("JAR name list size")),
                "name/hash length mismatch must fail closed: " + nameMismatch);

        List<String> coreClients = new ArrayList<>(required);
        coreClients.add("relicbound");
        List<String> emptyAllowedHashes = ModWhitelist.evaluate(coreClients,
                List.of(), List.of(), List.of(),
                blocked, allowedMods, List.of(), required, List.of(), false, true);
        assertTrue(emptyAllowedHashes.stream().anyMatch(m ->
                        m.contains("server configuration error: allowedJarHashes is empty")
                                && m.contains("core JAR integrity")),
                "requireCoreJarIntegrity with no pinned hashes must fail closed: " + emptyAllowedHashes);

        List<String> missingHashes = ModWhitelist.evaluate(coreClients,
                List.of(), List.of(), List.of(),
                blocked, allowedMods, List.of(), required, allowedHashes, false, true);
        assertTrue(missingHashes.contains("no client JAR hashes sent"),
                "missing client hashes must be rejected under core integrity: " + missingHashes);
    }

    @Test
    void auditReportIsEmptyForPristinePack() {
        ModWhitelist.AuditReport audit = ModWhitelist.collectAuditReport(
                OFFICIAL_MODS, OFFICIAL_HASHES, OFFICIAL_OWNERS, OFFICIAL_NAMES,
                OFFICIAL_MODS, List.of(), OFFICIAL_HASHES);
        assertTrue(audit.isEmpty(), audit.toString());
    }
}
