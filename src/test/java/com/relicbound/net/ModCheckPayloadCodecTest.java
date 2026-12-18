package com.relicbound.net;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.util.ModWhitelist;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Real-wire regression tests for all nine Relicbound network payloads.
 *
 * <p>Regression: commit {@code abf5b0d} capped every {@code ModCheckPayload}
 * list string at 512 characters, but real JiJ mega-JARs (Fabric API = 1,084
 * chars, Fabric Language Kotlin = 596 chars) exceeded it, throwing
 * {@code EncoderException: String too big} on every real client join. These
 * tests encode the actual shipped client JAR set through the real Minecraft
 * codecs and verify compatibility with the shipped server whitelist config.</p>
 */
class ModCheckPayloadCodecTest {
    private static final Path CLIENT_ZIP = Path.of("dist/PESU-MC-S4-26.2-client-mods.zip");
    private static final Path MRPACK_DIST = Path.of("dist/PESU-MC-S4-26.2.mrpack");
    private static final Path MRPACK_PACK = Path.of("pack/PESU-MC-S4-26.2.mrpack");
    private static final Path SERVER_CONFIG = Path.of("server/config/relicbound.json");
    private static final String SKIP_REAL_ZIP =
            "git-ignored dist/PESU-MC-S4-26.2-client-mods.zip is not present; "
                    + "run pack/export_client_mods_zip.py to exercise real-ZIP codec tests";
    private static final List<String> REAL_FABRIC_API_MODULES = List.of(
            "fabric-advancement-api-v1", "fabric-api-base", "fabric-api-lookup-api-v1",
            "fabric-biome-api-v1", "fabric-block-api-v1", "fabric-block-getter-api-v2",
            "fabric-command-api-v2", "fabric-content-registries-v0", "fabric-convention-tags-v2",
            "fabric-crash-report-info-v1", "fabric-creative-tab-api-v1",
            "fabric-data-attachment-api-v1", "fabric-data-generation-api-v1",
            "fabric-debug-api-v1", "fabric-dimensions-v1", "fabric-entity-events-v1",
            "fabric-events-interaction-v0", "fabric-game-rule-api-v1", "fabric-item-api-v1",
            "fabric-key-mapping-api-v1", "fabric-lifecycle-events-v1", "fabric-loot-api-v3",
            "fabric-menu-api-v1", "fabric-message-api-v1", "fabric-model-loading-api-v1",
            "fabric-networking-api-v1", "fabric-object-builder-api-v1", "fabric-particles-v1",
            "fabric-permission-api-v1", "fabric-recipe-api-v1", "fabric-registry-sync-v0",
            "fabric-renderer-api-v1", "fabric-renderer-indigo", "fabric-rendering-fluids-v1",
            "fabric-rendering-v1", "fabric-resource-conditions-api-v1",
            "fabric-resource-loader-v0", "fabric-resource-loader-v1", "fabric-screen-api-v1",
            "fabric-serialization-api-v1", "fabric-sound-api-v1", "fabric-tag-api-v1",
            "fabric-transfer-api-v1", "fabric-transitive-access-wideners-v1");
    /** Minecraft's ServerboundCustomPayloadPacket hard wire cap. */
    private static final int SERVERBOUND_MAX_BYTES = 32_767;
    /** Minecraft's ClientboundCustomPayloadPacket wire cap. */
    private static final int CLIENTBOUND_MAX_BYTES = 1_048_576;

    private static final Pattern MOD_ID_PATTERN = Pattern.compile("\"id\"\\s*:\\s*\"([^\"]+)\"");

    private record JarInfo(String name, String hash, List<String> ownerIds,
                           String rawOwners, String compactOwners) {
    }

    private record PackData(List<String> modIds, List<JarInfo> jars) {
    }

    private static PackData pack;

    @BeforeAll
    static void loadRealPack() throws Exception {
        pack = Files.isRegularFile(CLIENT_ZIP) ? loadPack() : null;
    }

    // ------------------------------------------------------------------
    // 1. Uncollapsed real-pack payload round-trips on the real wire
    // ------------------------------------------------------------------

    @Test
    void uncollapsedRealPackPayloadRoundTripsWithinServerboundCap() {
        Assumptions.assumeTrue(pack != null, SKIP_REAL_ZIP);
        PackData data = pack;
        assertEquals(78, data.jars().size(), "shipped client pack must contain 78 JARs");

        JarInfo fabricApi = jarStartingWith(data, "fabric-api-");
        JarInfo fabricKotlin = jarStartingWith(data, "fabric-language-kotlin-");
        assertTrue(fabricApi.rawOwners().length() > ModCheckPayload.MAX_STRING_LENGTH,
                "fixture must exercise the >512 char Fabric API owner regression, got "
                        + fabricApi.rawOwners().length());
        assertTrue(fabricKotlin.rawOwners().length() > ModCheckPayload.MAX_STRING_LENGTH,
                "fixture must exercise the >512 char Fabric Language Kotlin owner regression, got "
                        + fabricKotlin.rawOwners().length());

        ModCheckPayload payload = buildPayload(data, false);
        RegistryFriendlyByteBuf buf = newBuf();
        ModCheckPayload.CODEC.encode(buf, payload);
        int wireBytes = buf.readableBytes();
        System.out.println("[ModCheckPayloadCodecTest] uncollapsed wire bytes = " + wireBytes
                + " (fabric-api owners=" + fabricApi.rawOwners().length()
                + ", fabric-language-kotlin owners=" + fabricKotlin.rawOwners().length() + ")");
        assertTrue(wireBytes <= SERVERBOUND_MAX_BYTES,
                "uncollapsed real-pack payload is " + wireBytes
                        + " bytes, exceeding the " + SERVERBOUND_MAX_BYTES + "-byte serverbound cap");

        ModCheckPayload decoded = ModCheckPayload.CODEC.decode(buf);
        assertEquals(payload, decoded, "uncollapsed payload must survive the real wire codec");
        assertEquals(0, buf.readableBytes(), "codec must consume the whole payload");
    }

    // ------------------------------------------------------------------
    // 2. Compacted client-path payload round-trips and passes the server whitelist
    // ------------------------------------------------------------------

    @Test
    void compactedClientPayloadRoundTripsSmallerAndPassesBothWhitelistModes() throws Exception {
        Assumptions.assumeTrue(pack != null, SKIP_REAL_ZIP);
        PackData data = pack;
        ModCheckPayload uncollapsed = buildPayload(data, false);
        ModCheckPayload compacted = buildPayload(data, true);

        RegistryFriendlyByteBuf uncollapsedBuf = newBuf();
        ModCheckPayload.CODEC.encode(uncollapsedBuf, uncollapsed);
        int uncollapsedBytes = uncollapsedBuf.readableBytes();

        RegistryFriendlyByteBuf buf = newBuf();
        ModCheckPayload.CODEC.encode(buf, compacted);
        int compactedBytes = buf.readableBytes();
        System.out.println("[ModCheckPayloadCodecTest] compacted wire bytes = " + compactedBytes
                + " (saved " + (uncollapsedBytes - compactedBytes) + " bytes)");
        assertTrue(compactedBytes <= SERVERBOUND_MAX_BYTES,
                "compacted payload is " + compactedBytes + " bytes, exceeding serverbound cap");
        assertTrue(compactedBytes < uncollapsedBytes,
                "compacted payload (" + compactedBytes + ") must be strictly smaller than raw ("
                        + uncollapsedBytes + ")");

        ModCheckPayload decoded = ModCheckPayload.CODEC.decode(buf);
        assertEquals(compacted, decoded, "compacted payload must survive the real wire codec");
        assertEquals(0, buf.readableBytes(), "codec must consume the whole compacted payload");

        JsonObject config = JsonParser.parseString(Files.readString(SERVER_CONFIG)).getAsJsonObject();
        List<String> blocked = stringList(config.get("blockedModIds"));
        List<String> allowedMods = stringList(config.get("allowedModIds"));
        List<String> allowedOptional = stringList(config.get("allowedOptionalModIds"));
        List<String> required = stringList(config.get("requiredCoreModIds"));
        List<String> allowedHashes = stringList(config.get("allowedJarHashes"));

        List<String> optionA = ModWhitelist.evaluate(
                decoded.modIds(), decoded.jarHashes(), decoded.jarOwners(), decoded.jarNames(),
                blocked, allowedMods, allowedOptional, required, allowedHashes,
                false, true);
        assertTrue(optionA.isEmpty(),
                "shipped config Option A (strictWhitelistMode=false) must accept the real pack, got "
                        + optionA);

        List<String> strict = ModWhitelist.evaluate(
                decoded.modIds(), decoded.jarHashes(), decoded.jarOwners(), decoded.jarNames(),
                blocked, allowedMods, allowedOptional, required, allowedHashes,
                true, true);
        assertTrue(strict.isEmpty(),
                "shipped config Strict Mode (strictWhitelistMode=true) must accept the real pack, got "
                        + strict);
    }

    // ------------------------------------------------------------------
    // 2b. CI-safe tracked mrpack/config payload regression
    // ------------------------------------------------------------------

    @Test
    void trackedPackManifestSizedPayloadWithMegaJarsRoundTripsAndPassesShippedConfig()
            throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(SERVER_CONFIG)).getAsJsonObject();
        List<String> blocked = stringList(config.get("blockedModIds"));
        List<String> allowedMods = stringList(config.get("allowedModIds"));
        List<String> allowedOptional = stringList(config.get("allowedOptionalModIds"));
        List<String> required = stringList(config.get("requiredCoreModIds"));
        List<String> allowedHashes = stringList(config.get("allowedJarHashes"));
        assertEquals(78, allowedHashes.size(), "shipped config must pin 78 JAR hashes");

        JsonObject index = loadTrackedMrpackIndex();
        List<String> names = new ArrayList<>();
        for (JsonElement element : index.getAsJsonArray("files")) {
            String path = element.getAsJsonObject().get("path").getAsString();
            if (path.startsWith("mods/") && path.endsWith(".jar")) {
                names.add(path.substring("mods/".length()));
            }
        }
        assertEquals(77, names.size(), "tracked mrpack must declare 77 mods/*.jar entries");
        names.add("relicbound-1.0.0.jar");
        assertEquals(78, names.size(), "78 JAR names must match the 78 pinned hashes");

        List<String> fabricApiOwners = new ArrayList<>();
        fabricApiOwners.add("fabric-api");
        fabricApiOwners.addAll(REAL_FABRIC_API_MODULES);
        for (String id : allowedMods) {
            if (id.startsWith("fabric-")) fabricApiOwners.add(id);
        }
        fabricApiOwners = new ArrayList<>(new TreeSet<>(fabricApiOwners));
        String fabricRawOwners = String.join(",", fabricApiOwners);
        assertTrue(fabricRawOwners.length() > ModCheckPayload.MAX_STRING_LENGTH,
                "fixture must exercise the >512 char Fabric API owner regression, got "
                        + fabricRawOwners.length());

        List<String> kotlinOwners = new ArrayList<>();
        kotlinOwners.add("fabric-language-kotlin");
        for (String id : allowedMods) {
            String lower = id.toLowerCase(Locale.ROOT);
            if (id.startsWith("org_jetbrains_") || id.startsWith("org_jsoup_")
                    || (lower.contains("kotlin") && !id.equals("fabric-language-kotlin"))) {
                kotlinOwners.add(id);
            }
        }
        kotlinOwners = new ArrayList<>(new TreeSet<>(kotlinOwners));
        String kotlinRawOwners = String.join(",", kotlinOwners);
        assertTrue(kotlinRawOwners.length() > ModCheckPayload.MAX_STRING_LENGTH,
                "fixture must exercise the >512 char Fabric Language Kotlin owner regression, got "
                        + kotlinRawOwners.length());

        List<String> modIds = new ArrayList<>(new TreeSet<>(concat(
                List.of("minecraft", "java", "fabricloader", "fabric-api", "mixinextras",
                        "relicbound"),
                allowedMods)));
        List<JarInfo> jars = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            String name = names.get(i);
            List<String> owners;
            if (name.startsWith("fabric-api-")) {
                owners = fabricApiOwners;
            } else if (name.startsWith("fabric-language-kotlin-")) {
                owners = kotlinOwners;
            } else if (name.equals("relicbound-1.0.0.jar")) {
                owners = List.of("relicbound");
            } else {
                owners = List.of("minecraft");
            }
            String rawOwners = String.join(",", owners);
            String compactOwners = ModCheckPayload.formatJarOwners(owners);
            jars.add(new JarInfo(name, allowedHashes.get(i), owners, rawOwners, compactOwners));
        }
        PackData data = new PackData(List.copyOf(modIds), List.copyOf(jars));

        ModCheckPayload uncollapsed = buildPayload(data, false);
        ModCheckPayload compacted = buildPayload(data, true);

        RegistryFriendlyByteBuf uncollapsedBuf = newBuf();
        ModCheckPayload.CODEC.encode(uncollapsedBuf, uncollapsed);
        int uncollapsedBytes = uncollapsedBuf.readableBytes();
        assertTrue(uncollapsedBytes <= SERVERBOUND_MAX_BYTES,
                "uncollapsed tracked-pack payload is " + uncollapsedBytes
                        + " bytes, exceeding the " + SERVERBOUND_MAX_BYTES + "-byte serverbound cap");
        ModCheckPayload uncollapsedDecoded = ModCheckPayload.CODEC.decode(uncollapsedBuf);
        assertEquals(uncollapsed, uncollapsedDecoded,
                "uncollapsed tracked-pack payload must survive the real wire codec");
        assertEquals(0, uncollapsedBuf.readableBytes(),
                "codec must consume the whole uncollapsed payload");

        RegistryFriendlyByteBuf compactedBuf = newBuf();
        ModCheckPayload.CODEC.encode(compactedBuf, compacted);
        int compactedBytes = compactedBuf.readableBytes();
        assertTrue(compactedBytes <= SERVERBOUND_MAX_BYTES,
                "compacted tracked-pack payload is " + compactedBytes
                        + " bytes, exceeding the " + SERVERBOUND_MAX_BYTES + "-byte serverbound cap");
        assertTrue(compactedBytes < uncollapsedBytes,
                "compacted tracked-pack payload (" + compactedBytes
                        + ") must be strictly smaller than raw (" + uncollapsedBytes + ")");
        ModCheckPayload compactedDecoded = ModCheckPayload.CODEC.decode(compactedBuf);
        assertEquals(compacted, compactedDecoded,
                "compacted tracked-pack payload must survive the real wire codec");
        assertEquals(0, compactedBuf.readableBytes(),
                "codec must consume the whole compacted payload");

        for (ModCheckPayload decoded : List.of(uncollapsedDecoded, compactedDecoded)) {
            List<String> optionA = ModWhitelist.evaluate(
                    decoded.modIds(), decoded.jarHashes(), decoded.jarOwners(), decoded.jarNames(),
                    blocked, allowedMods, allowedOptional, required, allowedHashes,
                    false, true);
            assertTrue(optionA.isEmpty(),
                    "shipped config Option A (strictWhitelistMode=false) must accept the "
                            + "tracked pack payload, got " + optionA);

            List<String> strict = ModWhitelist.evaluate(
                    decoded.modIds(), decoded.jarHashes(), decoded.jarOwners(), decoded.jarNames(),
                    blocked, allowedMods, allowedOptional, required, allowedHashes,
                    true, true);
            assertTrue(strict.isEmpty(),
                    "shipped config Strict Mode (strictWhitelistMode=true) must accept the "
                            + "tracked pack payload, got " + strict);
        }
    }

    // ------------------------------------------------------------------
    // 3. Hostile / edge-case bounds
    // ------------------------------------------------------------------

    @Test
    void formatJarOwnersKeepsNonFabricApiOwnersBundledWithFabricApi() {
        String formatted = ModCheckPayload.formatJarOwners(
                List.of("fabric-api", "fabric-api-base", "fabric-networking-api-v1", "wurst"));
        Set<String> tokens = Set.of(formatted.split(","));
        assertTrue(tokens.contains("wurst"), "cheat owner must survive filtering: " + formatted);
        assertTrue(tokens.contains("fabric-api"), "fabric-api must be kept: " + formatted);
        assertTrue(tokens.contains("fabric-api-base"),
                "non-versioned fabric-api-base is not a redundant module: " + formatted);
        assertFalse(tokens.contains("fabric-networking-api-v1"),
                "redundant fabric-*-vN module should be omitted: " + formatted);
    }

    @Test
    void formatJarOwnersBoundsSyntheticMegaJarOnCommaBoundary() {
        List<String> huge = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            huge.add("synthetic-owner-mod-" + i);
        }
        String bounded = ModCheckPayload.formatJarOwners(huge);
        assertFalse(bounded.isEmpty(), "bounded owner string must retain tokens that fit");
        assertTrue(bounded.length() <= ModCheckPayload.MAX_OWNER_STRING_LENGTH,
                "bounded owner string is " + bounded.length() + " chars");
        assertTrue(bounded.length() > ModCheckPayload.MAX_OWNER_STRING_LENGTH - 64,
                "fixture should actually exercise the clamp, got length " + bounded.length());
        assertFalse(bounded.endsWith(","), "clamp must end on a comma boundary");
        Set<String> inputs = new HashSet<>(huge);
        for (String token : bounded.split(",")) {
            assertTrue(inputs.contains(token), "clamp must never cut mid-token: " + token);
        }
        assertEquals("", ModCheckPayload.formatJarOwners(
                        List.of("x".repeat(ModCheckPayload.MAX_OWNER_STRING_LENGTH + 1))),
                "a single token longer than the bound cannot fit without being cut mid-token");

        // Direct construction with an oversized element is clamped so encoding
        // valid client-side payloads can never throw EncoderException.
        ModCheckPayload clamped = new ModCheckPayload(
                List.of("relicbound"),
                List.of("a".repeat(64)),
                List.of("x".repeat(ModCheckPayload.MAX_OWNER_STRING_LENGTH + 500)),
                List.of("relicbound-1.0.0.jar"));
        RegistryFriendlyByteBuf buf = newBuf();
        ModCheckPayload.CODEC.encode(buf, clamped);
        assertTrue(buf.readableBytes() <= SERVERBOUND_MAX_BYTES);
        ModCheckPayload decoded = ModCheckPayload.CODEC.decode(buf);
        assertEquals(ModCheckPayload.MAX_OWNER_STRING_LENGTH, decoded.jarOwners().get(0).length());
        assertEquals(1, decoded.jarOwners().size());
    }

    @Test
    void decodingOversizedOwnerStringStillThrowsDecoderException() {
        RegistryFriendlyByteBuf hostile = newBuf();
        hostile.writeVarInt(0); // modIds
        hostile.writeVarInt(0); // jarHashes
        hostile.writeVarInt(1); // jarOwners
        hostile.writeUtf("x".repeat(ModCheckPayload.MAX_OWNER_STRING_LENGTH + 1));
        hostile.writeVarInt(0); // jarNames
        assertThrows(DecoderException.class, () -> ModCheckPayload.CODEC.decode(hostile),
                "hostile wire string above MAX_OWNER_STRING_LENGTH must be rejected while decoding");
    }

    // ------------------------------------------------------------------
    // 4. Every other Relicbound payload round-trips on the real wire
    // ------------------------------------------------------------------

    @Test
    void allOtherRelicboundPayloadsRoundTripThroughRealCodecs() {
        // Serverbound payloads
        roundTrip(ArchitectActionPayload.CODEC, new ArchitectActionPayload("shape:FILL"),
                SERVERBOUND_MAX_BYTES, "architect_action");
        roundTrip(QuestActionPayload.CODEC, new QuestActionPayload("claim:quest_0"),
                SERVERBOUND_MAX_BYTES, "quest_action");
        roundTrip(ZephyrDashPayload.CODEC, new ZephyrDashPayload(),
                SERVERBOUND_MAX_BYTES, "zephyr_dash");

        // Clientbound payloads
        roundTrip(ModCheckAckPayload.CODEC, new ModCheckAckPayload(true),
                CLIENTBOUND_MAX_BYTES, "mod_check_ack");

        ArchitectSyncPayload architect = new ArchitectSyncPayload(
                "relicbound:architects_scepter", 32, 2, 5, 1, true, "minecraft:stone",
                "minecraft:oak_planks", true, "Ready to build");
        roundTrip(ArchitectSyncPayload.CODEC, architect, CLIENTBOUND_MAX_BYTES, "architect_sync");

        ArchitectSyncPayload architectNulls = new ArchitectSyncPayload(
                null, 4, 1, 3, 0, false, null, null, true, null);
        ArchitectSyncPayload architectNullsDecoded = roundTrip(
                ArchitectSyncPayload.CODEC, architectNulls, CLIENTBOUND_MAX_BYTES,
                "architect_sync null-coercion");
        assertEquals("", architectNulls.materialId());
        assertEquals("", architectNulls.fillA());
        assertEquals("", architectNulls.fillB());
        assertEquals("", architectNulls.status());
        assertEquals("", architectNullsDecoded.materialId());
        assertEquals("", architectNullsDecoded.fillA());
        assertEquals("", architectNullsDecoded.fillB());
        assertEquals("", architectNullsDecoded.status());

        RelicboundHudPayload hud = new RelicboundHudPayload(
                "BLOOD MOON", "Spawn | 04:20", "Bloodfang Mace", "Crimson Cleave", 3, 12,
                "Blood Nova", 0, 30, "Hunting nearby bosses", "BLOOD_MOON");
        roundTrip(RelicboundHudPayload.CODEC, hud, CLIENTBOUND_MAX_BYTES, "hud");

        RelicboundHudPayload hudNulls = new RelicboundHudPayload(
                null, null, null, null, 0, 0, null, 0, 0, null, null);
        RelicboundHudPayload hudNullsDecoded = roundTrip(
                RelicboundHudPayload.CODEC, hudNulls, CLIENTBOUND_MAX_BYTES, "hud null-coercion");
        assertEquals("", hudNulls.eventTitle());
        assertEquals("", hudNulls.eventSubtitle());
        assertEquals("", hudNulls.relicName());
        assertEquals("", hudNulls.ability1Name());
        assertEquals("", hudNulls.ability2Name());
        assertEquals("", hudNulls.status());
        assertEquals("", hudNulls.eventKind());
        assertEquals("", hudNullsDecoded.eventTitle());
        assertEquals("", hudNullsDecoded.eventSubtitle());
        assertEquals("", hudNullsDecoded.relicName());
        assertEquals("", hudNullsDecoded.ability1Name());
        assertEquals("", hudNullsDecoded.ability2Name());
        assertEquals("", hudNullsDecoded.status());
        assertEquals("", hudNullsDecoded.eventKind());

        List<QuestSyncPayload.QuestEntry> entries = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            entries.add(new QuestSyncPayload.QuestEntry(
                    "quest_" + i,
                    i % 7,
                    "Quest Title " + i,
                    "Complete the objective in chapter " + (i % 7)
                            + " by collecting relics and defeating bosses across the island. "
                            + "Bonus objectives unlock extra shards and cosmetics.",
                    "Reward: 100 shards + rare relic cache #" + i,
                    i * 3,
                    100,
                    i % 2 == 0,
                    i % 5 == 0,
                    i % 2 == 0 ? "minecraft:book" : "relicbound:relic_" + (i % 10)));
        }
        QuestSyncPayload quests = new QuestSyncPayload(true, entries, "Daily reset in 07:42:13");
        roundTrip(QuestSyncPayload.CODEC, quests, CLIENTBOUND_MAX_BYTES, "quest_sync");

        List<String> leaderboardLines = new ArrayList<>();
        for (int i = 0; i < 64; i++) {
            leaderboardLines.add(String.format(Locale.ROOT, "%2d. Player%-3d — House %d — %d relics",
                    i + 1, i, i % 5, 200 - i * 3));
        }
        RelicGuideOpenPayload guide = new RelicGuideOpenPayload(
                "relicbound:bloodfang_mace", true, leaderboardLines);
        RelicGuideOpenPayload guideDecoded = roundTrip(
                RelicGuideOpenPayload.CODEC, guide, CLIENTBOUND_MAX_BYTES, "relic_guide_open");
        assertEquals(64, guideDecoded.leaderboardLines().size());
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec,
                                   T payload, int maxBytes, String label) {
        RegistryFriendlyByteBuf buf = newBuf();
        codec.encode(buf, payload);
        int wireBytes = buf.readableBytes();
        assertTrue(wireBytes <= maxBytes,
                label + " encoded to " + wireBytes + " bytes, exceeding " + maxBytes);
        T decoded = codec.decode(buf);
        assertEquals(payload, decoded, label + " must round-trip exactly");
        assertEquals(0, buf.readableBytes(), label + " must consume the whole buffer");
        return decoded;
    }

    private static RegistryFriendlyByteBuf newBuf() {
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
    }

    private static ModCheckPayload buildPayload(PackData data, boolean compact) {
        List<String> hashes = new ArrayList<>(data.jars().size());
        List<String> owners = new ArrayList<>(data.jars().size());
        List<String> names = new ArrayList<>(data.jars().size());
        for (JarInfo jar : data.jars()) {
            hashes.add(jar.hash());
            owners.add(compact ? jar.compactOwners() : jar.rawOwners());
            names.add(jar.name());
        }
        return new ModCheckPayload(data.modIds(), hashes, owners, names);
    }

    private static JarInfo jarStartingWith(PackData data, String prefix) {
        return data.jars().stream()
                .filter(jar -> jar.name().startsWith(prefix))
                .findFirst()
                .orElseThrow(() -> new AssertionError("missing JAR starting with " + prefix));
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> out = new ArrayList<>(first.size() + second.size());
        out.addAll(first);
        out.addAll(second);
        return out;
    }

    private static JsonObject loadTrackedMrpackIndex() throws IOException {
        Path mrpack = Files.isRegularFile(MRPACK_DIST) ? MRPACK_DIST : MRPACK_PACK;
        try (ZipFile zip = new ZipFile(mrpack.toFile())) {
            ZipEntry entry = zip.getEntry("modrinth.index.json");
            assertTrue(entry != null, "mrpack is missing modrinth.index.json: " + mrpack);
            try (InputStream in = zip.getInputStream(entry)) {
                return JsonParser.parseString(
                        new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            }
        }
    }

    private static PackData loadPack() throws Exception {
        assertTrue(Files.isRegularFile(CLIENT_ZIP),
                "real client-mods zip must exist for this regression test: "
                        + CLIENT_ZIP.toAbsolutePath());
        Set<String> allModIds = new TreeSet<>(List.of(
                "minecraft", "java", "fabricloader", "mixinextras"));
        List<JarInfo> jars = new ArrayList<>();
        try (ZipFile zip = new ZipFile(CLIENT_ZIP.toFile())) {
            List<ZipEntry> entries = new ArrayList<>();
            Enumeration<? extends ZipEntry> enumeration = zip.entries();
            while (enumeration.hasMoreElements()) {
                ZipEntry entry = enumeration.nextElement();
                if (!entry.isDirectory()
                        && entry.getName().toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    entries.add(entry);
                }
            }
            entries.sort(Comparator.comparing(ZipEntry::getName));
            for (ZipEntry entry : entries) {
                byte[] bytes;
                try (InputStream in = zip.getInputStream(entry)) {
                    bytes = in.readAllBytes();
                }
                String hash = HexFormat.of().formatHex(
                        MessageDigest.getInstance("SHA-256").digest(bytes));
                Set<String> ownerIds = new TreeSet<>();
                scanModIds(bytes, ownerIds, 0);
                allModIds.addAll(ownerIds);
                List<String> ownerList = List.copyOf(ownerIds);
                jars.add(new JarInfo(
                        entry.getName(),
                        hash,
                        ownerList,
                        String.join(",", ownerList),
                        ModCheckPayload.formatJarOwners(ownerList)));
            }
        }
        return new PackData(List.copyOf(allModIds), List.copyOf(jars));
    }

    private static void scanModIds(byte[] jarBytes, Set<String> ids, int depth)
            throws IOException {
        if (depth > 8) {
            throw new IOException("nested JAR depth exceeded");
        }
        try (ZipInputStream zis = new ZipInputStream(new ByteArrayInputStream(jarBytes))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                if (name.equals("fabric.mod.json")) {
                    String json = new String(zis.readAllBytes(), StandardCharsets.UTF_8);
                    String id = extractModId(json);
                    if (id != null && !id.isBlank()) ids.add(id);
                } else if (name.startsWith("META-INF/jars/")
                        && name.toLowerCase(Locale.ROOT).endsWith(".jar")) {
                    scanModIds(zis.readAllBytes(), ids, depth + 1);
                }
            }
        }
    }

    private static String extractModId(String json) {
        try {
            JsonElement element = JsonParser.parseString(json);
            if (element.isJsonObject()) {
                JsonElement id = element.getAsJsonObject().get("id");
                if (id != null && id.isJsonPrimitive()) return id.getAsString();
            }
        } catch (RuntimeException ignored) {
            // A few fabric.mod.json files use lenient JSON quirks; fall back
            // to a top-level shaped regex matching the packaging checker.
        }
        Matcher matcher = MOD_ID_PATTERN.matcher(json);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static List<String> stringList(JsonElement element) {
        List<String> out = new ArrayList<>();
        if (element == null || !element.isJsonArray()) return out;
        for (JsonElement item : element.getAsJsonArray()) {
            if (item != null && !item.isJsonNull()) out.add(item.getAsString());
        }
        return out;
    }
}
