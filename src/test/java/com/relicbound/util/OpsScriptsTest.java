package com.relicbound.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Exercise the POSIX sh ops scripts end-to-end in temp fixtures: backup
 * verification/sidecars/rotation, quiesce wrapper resume guarantees, restore
 * drill validation, and launch preflight checks.
 */
class OpsScriptsTest {
    private static final Path ROOT = Path.of("").toAbsolutePath().normalize();
    private static final Path BACKUP = ROOT.resolve("server/backup.sh");
    private static final Path QUIESCE = ROOT.resolve("server/quiesce-backup.sh");
    private static final Path RESTORE = ROOT.resolve("server/restore-drill.sh");
    private static final Path PREFLIGHT = ROOT.resolve("server/preflight-world.sh");

    @TempDir
    Path tempDir;

    private record RunResult(int exitCode, String output) {
        void assertOk(String context) {
            assertEquals(0, exitCode, context + " failed:\n" + output);
        }
    }

    @Test
    void shellScriptsPassSyntaxChecks() throws Exception {
        for (Path script : List.of(BACKUP, QUIESCE, RESTORE, PREFLIGHT)) {
            assertTrue(Files.isRegularFile(script), "missing script " + script);
            RunResult sh = run(ROOT, Map.of(), "sh", "-n", script.toString());
            sh.assertOk("sh -n " + script.getFileName());
            if (Files.isExecutable(Path.of("/bin/bash")) || Files.exists(Path.of("/bin/bash"))) {
                RunResult bash = run(ROOT, Map.of(), "bash", "-n", script.toString());
                bash.assertOk("bash -n " + script.getFileName());
            }
        }
    }

    @Test
    void backupCreatesVerifiedArchiveWithAtomicSha256AndRotatesSidecars() throws Exception {
        Path serverDir = tempDir.resolve("server");
        createBackupFixture(serverDir);
        Path backups = tempDir.resolve("backups");
        long now = System.currentTimeMillis();
        Map<String, Long> oldArchives = new LinkedHashMap<>();
        oldArchives.put("relicbound-20000101T000000Z.tar.gz", now - 30_000L);
        oldArchives.put("relicbound-20000102T000000Z.tar.gz", now - 20_000L);
        oldArchives.put("relicbound-20000103T000000Z.tar.gz", now - 10_000L);
        for (Map.Entry<String, Long> entry : oldArchives.entrySet()) {
            createOldArchive(backups, entry.getKey(), entry.getValue());
        }

        Map<String, String> env = new HashMap<>();
        env.put("SERVER_DIR", serverDir.toString());
        env.put("BACKUP_DIR", backups.toString());
        env.put("KEEP", "3");
        env.put("MIN_FREE_MB", "0");
        RunResult result = run(ROOT, env, "sh", BACKUP.toString());
        result.assertOk("backup.sh");

        Set<String> oldNames = oldArchives.keySet();
        Path newArchive;
        try (Stream<Path> stream = Files.list(backups)) {
            List<Path> fresh = stream
                    .filter(p -> !oldNames.contains(p.getFileName().toString()))
                    .filter(p -> p.getFileName().toString().startsWith("relicbound-"))
                    .filter(p -> p.getFileName().toString().endsWith(".tar.gz"))
                    .toList();
            assertEquals(1, fresh.size(), "expected one new archive, got " + fresh);
            newArchive = fresh.get(0);
        }
        assertTrue(newArchive.getFileName().toString()
                        .matches("relicbound-[0-9]{8}T[0-9]{6}Z\\.tar\\.gz"),
                "unexpected archive name " + newArchive.getFileName());
        Path sidecar = Path.of(newArchive + ".sha256");
        assertTrue(Files.isRegularFile(sidecar), "missing SHA-256 sidecar " + sidecar);

        String expectedHash = sha256(newArchive);
        String sidecarText = Files.readString(sidecar);
        assertEquals(expectedHash + "  " + newArchive.getFileName() + "\n", sidecarText,
                "sidecar must use standard '<hash>  <basename>' format");

        RunResult list = run(ROOT, Map.of(), "tar", "-tzf", newArchive.toString());
        list.assertOk("tar -tzf new archive");
        for (String expectedEntry : List.of(
                "server.properties",
                "world/region/r.0.0.mca",
                "EasyAuth/easyauth.db",
                "mods/luckperms/luckperms-h2-v2.mv.db")) {
            assertTrue(list.output().lines().anyMatch(expectedEntry::equals),
                    "new archive missing " + expectedEntry + ":\n" + list.output());
        }

        assertFalse(Files.exists(backups.resolve("relicbound-20000101T000000Z.tar.gz")),
                "oldest archive should be rotated out at KEEP=3");
        assertFalse(Files.exists(backups.resolve("relicbound-20000101T000000Z.tar.gz.sha256")),
                "oldest archive sidecar should be rotated out with it");
        assertTrue(Files.exists(backups.resolve("relicbound-20000102T000000Z.tar.gz")));
        assertTrue(Files.exists(backups.resolve("relicbound-20000102T000000Z.tar.gz.sha256")));
        assertTrue(Files.exists(backups.resolve("relicbound-20000103T000000Z.tar.gz")));
        assertTrue(Files.exists(backups.resolve("relicbound-20000103T000000Z.tar.gz.sha256")));

        String log = Files.readString(backups.resolve("backup.log"));
        assertTrue(log.contains("created " + newArchive + " ("),
                "backup.log should record creation:\n" + log);
        assertTrue(log.contains("rotated out " + backups.resolve("relicbound-20000101T000000Z.tar.gz")),
                "backup.log should record rotation:\n" + log);
        assertTrue(log.contains("backup complete"), "backup.log should record completion:\n" + log);
    }

    @Test
    void backupLowSpaceRotationRemovesSidecarsAndSkipsWhenStillLow() throws Exception {
        Path serverDir = tempDir.resolve("server");
        createBackupFixture(serverDir);
        Path backups = tempDir.resolve("backups");
        createOldArchive(backups, "relicbound-20000101T000000Z.tar.gz", System.currentTimeMillis() - 20_000L);
        createOldArchive(backups, "relicbound-20000102T000000Z.tar.gz", System.currentTimeMillis() - 10_000L);

        Map<String, String> env = new HashMap<>();
        env.put("SERVER_DIR", serverDir.toString());
        env.put("BACKUP_DIR", backups.toString());
        env.put("KEEP", "3");
        env.put("MIN_FREE_MB", "999999999");
        RunResult result = run(ROOT, env, "sh", BACKUP.toString());
        assertNotEquals(0, result.exitCode, "low-space skip must exit nonzero:\n" + result.output());

        assertTrue(Files.exists(backups.resolve("relicbound-20000102T000000Z.tar.gz")),
                "low-space rotation should keep the newest existing archive");
        assertTrue(Files.exists(backups.resolve("relicbound-20000102T000000Z.tar.gz.sha256")),
                "low-space rotation should keep the newest archive sidecar");
        assertFalse(Files.exists(backups.resolve("relicbound-20000101T000000Z.tar.gz")),
                "low-space rotation should delete older archives");
        assertFalse(Files.exists(backups.resolve("relicbound-20000101T000000Z.tar.gz.sha256")),
                "low-space rotation must delete matching sidecar");
        try (Stream<Path> stream = Files.list(backups)) {
            assertEquals(1, stream.filter(p -> p.getFileName().toString().endsWith(".tar.gz")).count(),
                    "low-space skip must leave only the previously newest archive");
        }
        assertTrue(Files.readString(backups.resolve("backup.log")).contains("skipping backup"),
                "backup.log should record low-space skip");
    }

    @Test
    void backupVerificationFailureLeavesNoArchive() throws Exception {
        Path serverDir = tempDir.resolve("server-broken");
        Files.createDirectories(serverDir.resolve("world/region"));
        Files.writeString(serverDir.resolve("world/region/r.0.0.mca"), "region");
        Path backups = tempDir.resolve("backups-broken");

        Map<String, String> env = new HashMap<>();
        env.put("SERVER_DIR", serverDir.toString());
        env.put("BACKUP_DIR", backups.toString());
        env.put("KEEP", "3");
        env.put("MIN_FREE_MB", "0");
        RunResult result = run(ROOT, env, "sh", BACKUP.toString());
        assertNotEquals(0, result.exitCode, "missing server.properties must fail verification");
        assertTrue(result.output().contains("backup verification failed"),
                "expected verification error, got:\n" + result.output());
        try (Stream<Path> stream = Files.list(backups)) {
            assertTrue(stream.noneMatch(p -> p.getFileName().toString().endsWith(".tar.gz")
                            || p.getFileName().toString().endsWith(".sha256")),
                    "failed verification must not publish archive or sidecar");
        }
        assertTrue(Files.readString(backups.resolve("backup.log")).contains("verification failed"));
    }

    @Test
    void quiesceWrapperRunsHooksAndAlwaysResumesOnce() throws Exception {
        Path events = tempDir.resolve("events.log");
        Path fakeBackup = tempDir.resolve("fake-backup.sh");
        Files.writeString(fakeBackup, """
                #!/bin/sh
                echo "backup:$*" >> "$EVENTS"
                exit "${FAKE_BACKUP_RC:-0}"
                """);
        Map<String, String> env = new HashMap<>();
        env.put("EVENTS", events.toString());
        env.put("BACKUP_SCRIPT", fakeBackup.toString());
        env.put("QUIESCE_CMD", "echo quiesce >> \"$EVENTS\"");
        env.put("RESUME_CMD", "echo resume >> \"$EVENTS\"");
        env.put("FAKE_BACKUP_RC", "0");

        RunResult ok = run(ROOT, env, "sh", QUIESCE.toString(), "--flag", "arg two");
        ok.assertOk("quiesce-backup.sh success path");
        assertEquals(List.of("quiesce", "backup:--flag arg two", "resume"),
                Files.readAllLines(events));

        Files.deleteIfExists(events);
        env.put("FAKE_BACKUP_RC", "7");
        RunResult failedBackup = run(ROOT, env, "sh", QUIESCE.toString());
        assertEquals(7, failedBackup.exitCode,
                "backup failure exit code should propagate:\n" + failedBackup.output());
        assertEquals(List.of("quiesce", "backup:", "resume"), Files.readAllLines(events),
                "resume must still run exactly once when backup fails");

        Files.deleteIfExists(events);
        env.remove("FAKE_BACKUP_RC");
        env.put("QUIESCE_CMD", "exit 9");
        RunResult failedQuiesce = run(ROOT, env, "sh", QUIESCE.toString());
        assertNotEquals(0, failedQuiesce.exitCode, "quiesce failure must exit nonzero");
        assertFalse(Files.exists(events) && Files.readString(events).contains("backup:"),
                "backup must not run when quiesce fails");
        assertFalse(Files.exists(events) && Files.readString(events).contains("resume"),
                "resume must not run when quiesce never succeeded");
    }

    @Test
    void quiesceWrapperDefaultSystemdStopsAndStartsEvenOnBackupFailure() throws Exception {
        Path events = tempDir.resolve("events-systemd.log");
        Path fakeBackup = tempDir.resolve("fake-backup-systemd.sh");
        Files.writeString(fakeBackup, """
                #!/bin/sh
                echo "backup:$*" >> "$EVENTS"
                exit "${FAKE_BACKUP_RC:-0}"
                """);
        Path fakeSystemctl = tempDir.resolve("systemctl");
        Files.writeString(fakeSystemctl, """
                #!/bin/sh
                echo "systemctl:$*" >> "$EVENTS"
                case "$1" in
                  stop) exit "${FAKE_STOP_RC:-0}" ;;
                  start) exit "${FAKE_START_RC:-0}" ;;
                esac
                exit 0
                """);
        assertTrue(fakeSystemctl.toFile().setExecutable(true), "chmod fake systemctl");

        Map<String, String> env = new HashMap<>();
        env.put("EVENTS", events.toString());
        env.put("BACKUP_SCRIPT", fakeBackup.toString());
        env.put("SYSTEMCTL", fakeSystemctl.toString());
        env.put("SYSTEMCTL_UNIT", "test-unit");
        env.put("FAKE_BACKUP_RC", "7");

        RunResult failedBackup = run(ROOT, env, "sh", QUIESCE.toString());
        assertEquals(7, failedBackup.exitCode, "systemd backup failure should propagate");
        assertEquals(List.of(
                        "systemctl:stop test-unit",
                        "backup:",
                        "systemctl:start test-unit"),
                Files.readAllLines(events),
                "systemd mode must stop, run backup, then start once on failure");

        Files.deleteIfExists(events);
        env.put("FAKE_STOP_RC", "1");
        RunResult failedStop = run(ROOT, env, "sh", QUIESCE.toString());
        assertNotEquals(0, failedStop.exitCode, "failed systemd stop must exit nonzero");
        assertEquals(List.of("systemctl:stop test-unit"), Files.readAllLines(events),
                "failed stop must not run backup or start");
    }

    @Test
    void restoreDrillPassesOnSyntheticArchiveAndVerifiesSidecar() throws Exception {
        Path archive = createSyntheticArchive("relicbound-drill.tar.gz", "testworld", true);
        String hash = sha256(archive);
        Files.writeString(Path.of(archive + ".sha256"),
                hash + "  " + archive.getFileName() + "\n");

        Path scratch = tempDir.resolve("explicit-scratch");
        RunResult ok = run(ROOT, Map.of(), "sh", RESTORE.toString(),
                archive.toString(), scratch.toString());
        ok.assertOk("restore-drill explicit scratch");
        assertTrue(ok.output().contains("PASS: restore drill succeeded"), ok.output());
        assertTrue(ok.output().contains("world 'testworld'"), ok.output());
        assertTrue(Files.isRegularFile(scratch.resolve("testworld/level.dat")));
        assertTrue(Files.isRegularFile(scratch.resolve("testworld/region/r.0.0.mca")));
        assertTrue(Files.isRegularFile(scratch.resolve("config/test.yml")));
        assertTrue(Files.isRegularFile(scratch.resolve("EasyAuth/easyauth.db")));

        Path autoScratchBase = tempDir.resolve("auto-scratch");
        Files.createDirectories(autoScratchBase);
        Map<String, String> autoEnv = new HashMap<>();
        autoEnv.put("TMPDIR", autoScratchBase.toString());
        RunResult auto = run(ROOT, autoEnv, "sh", RESTORE.toString(), archive.toString());
        auto.assertOk("restore-drill auto scratch");
        try (Stream<Path> stream = Files.list(autoScratchBase)) {
            assertEquals(0, stream.count(),
                    "auto-created scratch must be removed on success without --keep");
        }

        RunResult keep = run(ROOT, autoEnv, "sh", RESTORE.toString(), archive.toString(), "--keep");
        keep.assertOk("restore-drill --keep");
        Matcher keptPath = Pattern.compile("Scratch kept at: (.+)").matcher(keep.output());
        assertTrue(keptPath.find(), "restore --keep should print scratch path:\n" + keep.output());
        Path kept = Path.of(keptPath.group(1).trim());
        assertTrue(Files.isDirectory(kept), "kept scratch directory should exist: " + kept);
        deleteRecursively(kept);

        Files.writeString(Path.of(archive + ".sha256"), "0".repeat(64) + "  "
                + archive.getFileName() + "\n");
        RunResult badHash = run(ROOT, Map.of(), "sh", RESTORE.toString(), archive.toString());
        assertNotEquals(0, badHash.exitCode, "bad sidecar must fail drill");
        assertTrue(badHash.output().contains("SHA-256 verification failed"), badHash.output());
    }

    @Test
    void restoreDrillFailsWhenWorldDirectoryIsMissing() throws Exception {
        Path archive = createSyntheticArchive("relicbound-noworld.tar.gz", "missingworld", false);
        RunResult result = run(ROOT, Map.of(), "sh", RESTORE.toString(), archive.toString());
        assertNotEquals(0, result.exitCode, "missing world directory must fail drill");
        assertTrue(result.output().contains("missing in backup"), result.output());
    }

    @Test
    void preflightRunsCleanOnRepoFixture() throws Exception {
        RunResult result = run(ROOT, Map.of(), "sh", PREFLIGHT.toString());
        result.assertOk("preflight on repo fixture");
        assertTrue(result.output().contains("PREFLIGHT RESULT: PASS"), result.output());
        assertTrue(result.output().contains("FAIL=0"), result.output());
        assertTrue(result.output().contains("PASS: server.properties op-permission-level=2"),
                result.output());
        assertTrue(result.output().contains("PASS: OPAC default player config"), result.output());
        assertTrue(result.output().contains("PASS: parkour archive contains all 4"), result.output());
        assertTrue(result.output().contains("worldborder set 20000"), result.output());
        assertTrue(result.output().contains("worldborder get"), result.output());
        assertTrue(result.output().contains("/oclaims admin-mode"), result.output());
        assertTrue(result.output().contains("(1600, 230, -1600)"), result.output());
        assertTrue(result.output().contains("chunky radius 2500"), result.output());
    }

    @Test
    void preflightChecksWorldFixtureAndParsesWorldBorderNbt() throws Exception {
        Path world = tempDir.resolve("world");
        Files.createDirectories(world.resolve("serverconfig"));
        Files.copy(ROOT.resolve(
                        "server/defaultconfigs/openpartiesandclaims-default-player-config.toml"),
                world.resolve("serverconfig/openpartiesandclaims-default-player-config.toml"));
        Path parkour = world.resolve("dimensions/relicbound/parkour/region");
        Files.createDirectories(parkour);
        for (String region : List.of("r.0.-1.mca", "r.0.0.mca", "r.1.1.mca", "r.1.2.mca")) {
            Files.writeString(parkour.resolve(region), "region");
        }
        writeWorldBorderNbt(world.resolve("data/worldborder.dat"), 20000.0, 0.0, 0.0);

        RunResult ok = run(ROOT, Map.of(), "sh", PREFLIGHT.toString(), world.toString());
        ok.assertOk("preflight on clean world fixture");
        assertTrue(ok.output().contains("PASS: world OPAC serverconfig copy matches"),
                ok.output());
        assertTrue(ok.output().contains("PASS: world parkour region has all 4"),
                ok.output());
        assertTrue(ok.output().contains("PASS: worldborder.dat diameter=20000"),
                ok.output());
        assertTrue(ok.output().contains("PASS: worldborder.dat centered near 0,0"),
                ok.output());

        writeWorldBorderNbt(world.resolve("data/worldborder.dat"), 10000.0, 5000.0, 0.0);
        Files.writeString(world.resolve(
                        "serverconfig/openpartiesandclaims-default-player-config.toml"),
                "[playerConfig.parties]\n"
                        + "shareLocationWithParty = false\n"
                        + "shareLocationWithMutualAllyParties = true\n"
                        + "receiveLocationsFromParty = true\n"
                        + "receiveLocationsFromMutualAllyParties = true\n");
        RunResult stale = run(ROOT, Map.of(), "sh", PREFLIGHT.toString(), world.toString());
        assertNotEquals(0, stale.exitCode, "stale world state must fail preflight:\n" + stale.output());
        assertTrue(stale.output().contains("FAIL: world OPAC serverconfig copy is stale"),
                stale.output());
        assertTrue(stale.output().contains("is below ~19000"), stale.output());
        assertTrue(stale.output().contains("is not near 0,0"), stale.output());
        assertTrue(stale.output().contains("PREFLIGHT RESULT: FAIL"), stale.output());
    }

    private void createBackupFixture(Path serverDir) throws IOException {
        Files.createDirectories(serverDir.resolve("world/region"));
        Files.createDirectories(serverDir.resolve("config"));
        Files.createDirectories(serverDir.resolve("EasyAuth"));
        Files.createDirectories(serverDir.resolve("mods/luckperms"));
        Files.writeString(serverDir.resolve("server.properties"), "level-name=world\n");
        Files.writeString(serverDir.resolve("world/region/r.0.0.mca"), "region");
        Files.writeString(serverDir.resolve("config/test.yml"), "config");
        Files.writeString(serverDir.resolve("EasyAuth/easyauth.db"), "db");
        Files.writeString(serverDir.resolve("mods/luckperms/luckperms-h2-v2.mv.db"), "lp");
    }

    private static void createOldArchive(Path backups, String name, long mtimeMillis)
            throws IOException {
        Files.createDirectories(backups);
        Path archive = backups.resolve(name);
        Path sidecar = backups.resolve(name + ".sha256");
        Files.writeString(archive, "old archive placeholder");
        Files.writeString(sidecar, "oldhash  " + name + "\n");
        Files.setLastModifiedTime(archive, FileTime.fromMillis(mtimeMillis));
        Files.setLastModifiedTime(sidecar, FileTime.fromMillis(mtimeMillis));
    }

    private Path createSyntheticArchive(String name, String levelName, boolean includeWorld)
            throws Exception {
        Path source = tempDir.resolve("archive-src-" + name);
        Files.createDirectories(source.resolve("config"));
        Files.createDirectories(source.resolve("EasyAuth"));
        Files.createDirectories(source.resolve("mods/luckperms"));
        Files.writeString(source.resolve("server.properties"), "level-name=" + levelName + "\n");
        Files.writeString(source.resolve("config/test.yml"), "config");
        Files.writeString(source.resolve("EasyAuth/easyauth.db"), "db");
        Files.writeString(source.resolve("mods/luckperms/luckperms-h2-v2.mv.db"), "lp");
        List<String> items = new ArrayList<>(List.of(
                "server.properties", "config", "EasyAuth", "mods"));
        if (includeWorld) {
            Files.createDirectories(source.resolve("testworld/region"));
            Files.writeString(source.resolve("testworld/level.dat"), "level");
            Files.writeString(source.resolve("testworld/region/r.0.0.mca"), "region");
            items.add("testworld");
        }
        Path archive = tempDir.resolve(name);
        List<String> command = new ArrayList<>(List.of(
                "tar", "-czf", archive.toString(), "-C", source.toString()));
        command.addAll(items);
        RunResult tar = run(ROOT, Map.of(), command.toArray(String[]::new));
        tar.assertOk("create synthetic archive");
        return archive;
    }

    private static void writeWorldBorderNbt(Path file, double size, double centerX, double centerZ)
            throws IOException {
        Files.createDirectories(file.getParent());
        try (GZIPOutputStream gzip = new GZIPOutputStream(Files.newOutputStream(file));
             DataOutputStream out = new DataOutputStream(gzip)) {
            out.writeByte(10);
            writeNbtString(out, "");
            out.writeByte(10);
            writeNbtString(out, "Data");
            writeNbtDouble(out, "BorderSize", size);
            writeNbtDouble(out, "BorderCenterX", centerX);
            writeNbtDouble(out, "BorderCenterZ", centerZ);
            out.writeByte(0);
            out.writeByte(0);
        }
    }

    private static void writeNbtDouble(DataOutputStream out, String name, double value)
            throws IOException {
        out.writeByte(6);
        writeNbtString(out, name);
        out.writeDouble(value);
    }

    private static void writeNbtString(DataOutputStream out, String value) throws IOException {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeShort(bytes.length);
        out.write(bytes);
    }

    private static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(digest.digest(Files.readAllBytes(file)));
    }

    private static void deleteRecursively(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static RunResult run(Path cwd, Map<String, String> env, String... command)
            throws Exception {
        ProcessBuilder builder = new ProcessBuilder(command);
        builder.directory(cwd.toFile());
        builder.redirectErrorStream(true);
        Map<String, String> environment = builder.environment();
        // Keep ambient test/host variables from leaking into script fixtures.
        for (String key : List.of(
                "WORLD_DIR", "SERVER_DIR", "BACKUP_DIR", "KEEP", "MIN_FREE_MB",
                "CONSOLE_FIFO", "QUIESCE_CMD", "RESUME_CMD", "SYSTEMCTL_UNIT",
                "BACKUP_SCRIPT", "TMPDIR")) {
            environment.remove(key);
        }
        environment.putAll(env);
        Process process = builder.start();
        process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int exitCode = process.waitFor();
        return new RunResult(exitCode, output);
    }
}
