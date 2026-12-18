package com.relicbound.mixin;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies that every {@code @Mixin(targets = "...")} @Pseudo mixin declared
 * by Relicbound points at a real class shipped in {@code server/mods}, including
 * classes nested several JiJ layers deep (e.g. PacketEvents inside GrimAC).
 */
class MixinTargetsJarTest {
    private static final Path MIXIN_CONFIG = Path.of("src/main/resources/relicbound.mixins.json");
    private static final Path MIXIN_SOURCE_DIR = Path.of("src/main/java/com/relicbound/mixin");
    private static final Path MODS_DIR = Path.of("server/mods");
    private static final Path MODS_MANIFEST = Path.of("server/mods-manifest.tsv");
    private static final String SKIP_UNSYNCED_MODS =
            "server/mods is not synced with server/mods-manifest.tsv "
                    + "(run server/sync-mods.sh to verify shipped mod JAR targets)";

    private static final Pattern MIXIN_ANNOTATION =
            Pattern.compile("@Mixin\\s*\\(([^)]*)\\)", Pattern.DOTALL);
    private static final Pattern TARGETS_ATTRIBUTE =
            Pattern.compile("targets\\s*=\\s*\"([^\"]+)\"");

    private record MixinTarget(String mixin, String source, List<String> targets) {
    }

    private static List<String> configuredMixins() throws IOException {
        JsonObject config = JsonParser.parseString(Files.readString(MIXIN_CONFIG)).getAsJsonObject();
        Set<String> names = new LinkedHashSet<>();
        for (String section : List.of("mixins", "server", "client")) {
            JsonElement element = config.get(section);
            if (element == null || !element.isJsonArray()) continue;
            JsonArray array = element.getAsJsonArray();
            for (JsonElement entry : array) {
                if (entry != null && !entry.isJsonNull()) names.add(entry.getAsString());
            }
        }
        return new ArrayList<>(names);
    }

    private static List<MixinTarget> scanMixinSources() throws IOException {
        List<MixinTarget> out = new ArrayList<>();
        try (var stream = Files.list(MIXIN_SOURCE_DIR)) {
            List<Path> files = stream.filter(path -> path.toString().endsWith(".java"))
                    .sorted().toList();
            for (Path file : files) {
                String source = Files.readString(file, StandardCharsets.UTF_8);
                Matcher annotation = MIXIN_ANNOTATION.matcher(source);
                while (annotation.find()) {
                    String body = annotation.group(1);
                    Matcher targets = TARGETS_ATTRIBUTE.matcher(body);
                    List<String> values = new ArrayList<>();
                    while (targets.find()) values.add(targets.group(1));
                    if (!values.isEmpty()) {
                        out.add(new MixinTarget(file.getFileName().toString().replace(".java", ""),
                                source, values));
                    }
                }
            }
        }
        return out;
    }

    @Test
    void everyConfiguredMixinHasASourceAndStringTargetsArePseudoMixins() throws IOException {
        List<String> configured = configuredMixins();
        assertFalse(configured.isEmpty(), "relicbound.mixins.json must list mixins");
        for (String name : configured) {
            assertTrue(Files.isRegularFile(MIXIN_SOURCE_DIR.resolve(name + ".java")),
                    "configured mixin source is missing: " + name);
        }

        List<MixinTarget> targeted = scanMixinSources();
        assertFalse(targeted.isEmpty(), "expected @Mixin(targets = ...) declarations");
        for (MixinTarget mixin : targeted) {
            assertTrue(configured.contains(mixin.mixin()),
                    "string-target mixin must be declared in relicbound.mixins.json: " + mixin.mixin());
            assertTrue(mixin.source().contains("@Pseudo"),
                    mixin.mixin() + " targets a runtime-optional class and must be @Pseudo");
            for (String target : mixin.targets()) {
                assertFalse(target.isBlank(), mixin.mixin() + " has a blank @Mixin target");
                assertFalse(target.startsWith("L") || target.endsWith(";"),
                        mixin.mixin() + " targets attribute must be an internal class name, got " + target);
            }
        }
    }

    @Test
    void packetEventsInventoryReencodeGuardTargetsVerifiedHelperPackage() throws IOException {
        MixinTarget mixin = scanMixinSources().stream()
                .filter(candidate -> candidate.mixin().equals("PacketEventsInventoryReencodeGuardMixin"))
                .findFirst()
                .orElseThrow();
        assertEquals(List.of("com.github.retrooper.packetevents.util.PacketEventsImplHelper"),
                mixin.targets(),
                "the PacketEvents inventory reencode guard must target the real helper class");
    }

    /**
     * Returns true only when {@code modsDir} appears to be a fully synced
     * server mods directory, not a clean CI checkout that contains only the
     * git-tracked {@code LuckPerms-Fabric-5.5.85.jar}. Requires at least half
     * of the manifest JAR entries (and at least two JARs) so deleting a single
     * mod locally still runs the JAR scan while a clean checkout skips it.
     */
    static boolean hasSyncedServerMods(Path modsDir, Path manifestPath) throws IOException {
        if (!Files.isDirectory(modsDir) || !Files.isRegularFile(manifestPath)) return false;
        long expectedCount = 0;
        for (String line : Files.readAllLines(manifestPath, StandardCharsets.UTF_8)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            expectedCount++;
        }
        long jarCount;
        try (var files = Files.list(modsDir)) {
            jarCount = files.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".jar"))
                    .count();
        }
        return expectedCount > 0 && jarCount >= Math.max(2, expectedCount / 2);
    }

    @Test
    void hasSyncedServerModsDistinguishesCleanCheckoutFromSyncedModsDir(@TempDir Path tempDir)
            throws IOException {
        Path manifest = tempDir.resolve("mods-manifest.tsv");
        StringBuilder text = new StringBuilder("# test manifest\n");
        for (int i = 0; i < 10; i++) {
            text.append("mod-").append(i).append(".jar\tsize\tsha512\tpack\thttps://example.invalid\n");
        }
        Files.writeString(manifest, text.toString(), StandardCharsets.UTF_8);

        Path missingDir = tempDir.resolve("missing-mods-dir");
        assertFalse(hasSyncedServerMods(missingDir, manifest),
                "missing server/mods directory must not count as synced");

        Path emptyDir = Files.createDirectory(tempDir.resolve("empty-mods-dir"));
        assertFalse(hasSyncedServerMods(emptyDir, manifest),
                "empty server/mods directory must not count as synced");

        Path cleanCheckout = Files.createDirectory(tempDir.resolve("clean-checkout-mods-dir"));
        Files.writeString(cleanCheckout.resolve("LuckPerms-Fabric-5.5.85.jar"), "");
        assertFalse(hasSyncedServerMods(cleanCheckout, manifest),
                "clean checkout with only git-tracked LuckPerms must not count as synced");

        Path syncedDir = Files.createDirectory(tempDir.resolve("synced-mods-dir"));
        for (int i = 0; i < 5; i++) {
            Files.writeString(syncedDir.resolve("mod-" + i + ".jar"), "");
        }
        assertTrue(hasSyncedServerMods(syncedDir, manifest),
                "directory with at least half the manifest JARs must count as synced");
        assertFalse(hasSyncedServerMods(syncedDir, tempDir.resolve("missing-manifest.tsv")),
                "missing manifest must not count as synced");
    }

    @Test
    void thirdPartyPerfPseudoMixinsTargetShippedModClasses() throws IOException {
        Map<String, String> expectedTargets = new LinkedHashMap<>();
        expectedTargets.put("FarmersDelightBasketPerfMixin",
                "vectorwing.farmersdelight.common.block.entity.BasketBlockEntity");
        expectedTargets.put("TomsStorageBeaconPerfMixin",
                "com.tom.storagemod.block.entity.StorageTerminalBlockEntity");
        expectedTargets.put("TravelersBackpackOcelotPerfMixin",
                "com.tiviacz.travelersbackpack.common.BackpackAbilities");

        List<MixinTarget> targeted = scanMixinSources();
        for (Map.Entry<String, String> entry : expectedTargets.entrySet()) {
            MixinTarget mixin = targeted.stream()
                    .filter(candidate -> candidate.mixin().equals(entry.getKey()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError(
                            "missing @Mixin(targets=...) source for " + entry.getKey()));
            assertEquals(List.of(entry.getValue()), mixin.targets(),
                    entry.getKey() + " must target " + entry.getValue()
                            + " (BasketBlockEntity / StorageTerminalBlockEntity / BackpackAbilities)");
            assertTrue(mixin.source().contains("@Pseudo"),
                    entry.getKey() + " must remain @Pseudo");
        }

        Assumptions.assumeTrue(hasSyncedServerMods(MODS_DIR, MODS_MANIFEST), SKIP_UNSYNCED_MODS);

        Set<String> shippedClasses = new LinkedHashSet<>();
        try (var jars = Files.list(MODS_DIR)) {
            List<Path> jarFiles = jars.filter(path -> path.toString().endsWith(".jar"))
                    .sorted().toList();
            for (Path jar : jarFiles) {
                try (InputStream in = Files.newInputStream(jar)) {
                    indexJarStream(in, shippedClasses, 0);
                }
            }
        }
        for (Map.Entry<String, String> entry : expectedTargets.entrySet()) {
            String internal = entry.getValue().replace('.', '/') + ".class";
            assertTrue(shippedClasses.contains(internal),
                    entry.getKey() + " target class missing from server/mods jars: " + internal);
        }
    }

    @Test
    void everyStringTargetClassExistsInShippedModJars() throws IOException {
        List<MixinTarget> targeted = scanMixinSources();
        Map<String, String> requiredInternalNames = new LinkedHashMap<>();
        for (MixinTarget mixin : targeted) {
            for (String target : mixin.targets()) {
                requiredInternalNames.put(target.replace('.', '/') + ".class", mixin.mixin());
            }
        }
        assertFalse(requiredInternalNames.isEmpty(), "no string target mixins found");

        Assumptions.assumeTrue(hasSyncedServerMods(MODS_DIR, MODS_MANIFEST), SKIP_UNSYNCED_MODS);

        Set<String> shippedClasses = new LinkedHashSet<>();
        try (var jars = Files.list(MODS_DIR)) {
            List<Path> jarFiles = jars.filter(path -> path.toString().endsWith(".jar"))
                    .sorted().toList();
            assertFalse(jarFiles.isEmpty(), "server/mods must contain shipped JARs");
            for (Path jar : jarFiles) {
                try (InputStream in = Files.newInputStream(jar)) {
                    indexJarStream(in, shippedClasses, 0);
                }
            }
        }

        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> entry : requiredInternalNames.entrySet()) {
            if (!shippedClasses.contains(entry.getKey())) {
                missing.add(entry.getValue() + " -> " + entry.getKey());
            }
        }
        assertTrue(missing.isEmpty(),
                "every @Mixin string target must exist in server/mods (including nested JiJ jars): "
                        + missing);
    }

    /** Recursively walks a JAR stream, indexing top-level classes and META-INF/jars/*.jar. */
    private static void indexJarStream(InputStream stream, Set<String> classes, int depth)
            throws IOException {
        if (depth > 8) return;
        try (ZipInputStream zip = new ZipInputStream(stream)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String name = entry.getName();
                if (entry.isDirectory()) continue;
                if (name.endsWith(".class")) {
                    classes.add(name.startsWith("/") ? name.substring(1) : name);
                } else if (depth < 8 && name.startsWith("META-INF/jars/") && name.endsWith(".jar")) {
                    byte[] nested = readAllBytes(zip);
                    indexJarStream(new ByteArrayInputStream(nested), classes, depth + 1);
                }
            }
        }
    }

    private static byte[] readAllBytes(InputStream input) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = input.read(buffer)) >= 0) {
            out.write(buffer, 0, read);
        }
        return out.toByteArray();
    }
}
