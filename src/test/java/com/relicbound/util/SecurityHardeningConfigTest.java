package com.relicbound.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.config.RelicboundConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Locks the post-review security hardening decisions: narrowed LuckPerms
 * nodes, gamemaster OP level, Option A client-mod policy, stricter EasyAuth
 * passwords, disabled GrimAC persistence, and the capped GrimAC exemption.
 */
class SecurityHardeningConfigTest {
    @TempDir
    Path tempDir;

    @Test
    void luckPermsModGroupCannotPurgeLedgerOrUseDisabledGrimHistory() throws Exception {
        String setup = Files.readString(Path.of("server/config/luckperms/setup-groups.txt"));
        assertFalse(setup.contains("ledger.commands.purge"),
                "mod group must not be able to purge audit logs via ledger.commands.purge");
        assertFalse(setup.contains("grim.history"),
                "no grim.history* nodes should be granted while persistent history is disabled");
        assertTrue(setup.contains("/lp group mod permission set ledger.commands.rollback true"),
                "moderators must keep rollback access");
        assertTrue(setup.contains("/lp group mod permission set grim.alerts true"),
                "moderators must keep live GrimAC alerts");
        assertTrue(setup.contains("op-permission-level=2"),
                "setup-groups must describe the level-2 op policy");
        assertTrue(setup.contains("COMMANDS_GAMEMASTER"),
                "setup-groups must reference the MC 26.2 COMMANDS_GAMEMASTER level");
        assertTrue(setup.contains("\"level\": 2"),
                "setup-groups must document curated level-2 staff ops.json entries");
        assertTrue(setup.contains("\"level\": 3"),
                "setup-groups must document curated level-3 admin ops.json entries");
        assertTrue(setup.contains("\"level\": 4"),
                "setup-groups must document the curated level-4 owner ops.json entry");
    }

    @Test
    void serverPropertiesOpPermissionLevelIsGamemaster() throws Exception {
        Map<String, String> props = readProperties(Path.of("server/server.properties"));
        assertEquals("2", props.get("op-permission-level"),
                "op-permission-level must be 2 so plain /op grants COMMANDS_GAMEMASTER");
    }

    @Test
    void clientModCheckStaysOptionAWithRequiredCoreIntegrity() throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(Path.of("server/config/relicbound.json"))).getAsJsonObject();
        assertFalse(config.get("strictWhitelistMode").getAsBoolean(),
                "strictWhitelistMode must stay false so players with extra mods can play");
        assertTrue(config.get("enableClientModCheck").getAsBoolean(),
                "enableClientModCheck must stay true");
        assertTrue(config.get("requireCoreJarIntegrity").getAsBoolean(),
                "requireCoreJarIntegrity must stay true");
        JsonArray required = config.getAsJsonArray("requiredCoreModIds");
        assertNotNull(required, "requiredCoreModIds must be present");
        assertEquals(5, required.size(), "requiredCoreModIds must contain the 5 core mods");

        RelicboundConfig defaults = newRelicboundConfigDefaults();
        assertFalse(defaults.strictWhitelistMode, "default strictWhitelistMode must stay false");
        assertTrue(defaults.enableClientModCheck, "default enableClientModCheck must stay true");
        assertTrue(defaults.requireCoreJarIntegrity, "default requireCoreJarIntegrity must stay true");
        assertNotNull(defaults.requiredCoreModIds);
        assertEquals(5, defaults.requiredCoreModIds.size());
    }

    @Test
    void easyAuthRequiresMinimumEightCharacterPasswords() throws Exception {
        Map<String, String> extended = readTomlScalars(
                Path.of("server/config/EasyAuth/extended.conf"));
        assertEquals("8", extended.get("min-password-length"),
                "EasyAuth min-password-length must be 8");

        String main = Files.readString(Path.of("server/config/EasyAuth/main.conf"));
        assertTrue(main.contains("min-password-length = 8"),
                "main.conf comment must document min-password-length = 8");
        assertFalse(main.contains("min-password-length = 6"),
                "main.conf must not retain the stale 6-character comment");

        String readme = Files.readString(Path.of("server/config/EasyAuth/README.md"));
        assertTrue(readme.contains("min-password-length=8"),
                "EasyAuth README must document minimum 8 characters");
        assertTrue(readme.contains("minimum 8 characters"),
                "EasyAuth README must describe the 8-character minimum");
        assertFalse(readme.contains("min-password-length=6"),
                "EasyAuth README must not retain the stale 6-character minimum");
        assertFalse(readme.contains("/register pass pass"),
                "EasyAuth README examples must use an 8+ character password");
    }

    @Test
    void grimDatastoreStaysDisabledWithProductionServerName() throws Exception {
        Map<String, String> yaml = readYamlScalars(
                Files.readAllLines(Path.of("server/config/GrimAC/database.yml")));
        assertEquals("false", yaml.get("database.enabled"),
                "GrimAC database.enabled must remain false without sqlite-jdbc");
        assertEquals("PESU-MC-S4", yaml.get("database.server-name"),
                "GrimAC database.yml server-name must be PESU-MC-S4");

        String readme = Files.readString(Path.of("server/config/GrimAC/README.md"));
        assertTrue(readme.contains("database.enabled: false"),
                "GrimAC README must document database.enabled: false");
        assertTrue(readme.contains("persistent `/grim history` is unavailable"),
                "GrimAC README must clearly state persistent history is unavailable");
        assertTrue(readme.contains("/grim alerts"),
                "GrimAC README must point staff at live alerts");
        assertTrue(readme.contains("logs/latest.log"),
                "GrimAC README must point staff at the server log");
        assertTrue(readme.contains("Ledger"),
                "GrimAC README must point staff at Ledger");
    }

    @Test
    void grimExemptionWindowIsTightenedAndCappedOnlyForGrimAc() throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(Path.of("server/config/relicbound.json"))).getAsJsonObject();
        int shippedMillis = config.get("grimExemptionMillis").getAsInt();
        assertTrue(shippedMillis >= 750 && shippedMillis <= 1000,
                "shipped grimExemptionMillis must be tightened to 750-1000 ms, got " + shippedMillis);

        RelicboundConfig defaults = newRelicboundConfigDefaults();
        assertEquals(1000, defaults.grimExemptionMillis,
                "RelicboundConfig default grimExemptionMillis must be 1000 ms");
        assertEquals(defaults.grimExemptionMillis, shippedMillis,
                "relicbound.json grimExemptionMillis must match the Java default");

        assertEquals(1200L, GrimExemption.MAX_GRIM_DISABLE_MILLIS,
                "actual GrimAC disableGrim window must be capped at 1200 ms");
        assertEquals(1200L, GrimExemption.effectiveGrimWindowMillis(60_000L),
                "long 60s grants must clamp to 1200 ms for GrimAC");
        assertEquals(1200L, GrimExemption.effectiveGrimWindowMillis(2_000L),
                "legacy 2000 ms call sites must clamp to 1200 ms for GrimAC");
        assertEquals(1000L, GrimExemption.effectiveGrimWindowMillis(1_000L),
                "grants below the cap must pass through unchanged");
        assertEquals(100L, GrimExemption.effectiveGrimWindowMillis(10L),
                "effective GrimAC window must keep the 100 ms floor");

        String source = Files.readString(Path.of("src/main/java/com/relicbound/util/GrimExemption.java"));
        assertTrue(source.contains("RelicboundMod.LOGGER.info"),
                "actual GrimAC grants must emit a structured info log");
        assertTrue(source.contains("requested={}ms effective={}ms"),
                "grant log must include requested and effective durations");
        assertTrue(source.contains("LAST_GRANT_LOG_NANOS"),
                "grant logging must be throttled");
    }

    private RelicboundConfig newRelicboundConfigDefaults() throws Exception {
        Class<?> impl = Class.forName("net.fabricmc.loader.impl.FabricLoaderImpl");
        Object loader = impl.getField("INSTANCE").get(null);
        Field configDir = impl.getDeclaredField("configDir");
        configDir.setAccessible(true);
        if (configDir.get(loader) == null) {
            configDir.set(loader, tempDir);
        }
        return new RelicboundConfig();
    }

    private static Map<String, String> readProperties(Path path) throws Exception {
        Map<String, String> out = new HashMap<>();
        for (String line : Files.readAllLines(path)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            out.put(trimmed.substring(0, eq).trim(), trimmed.substring(eq + 1).trim());
        }
        return out;
    }

    private static Map<String, String> readTomlScalars(Path path) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        for (String line : Files.readAllLines(path)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("[")) continue;
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            int hash = value.indexOf(" #");
            if (hash >= 0) value = value.substring(0, hash).trim();
            if (value.endsWith(",")) value = value.substring(0, value.length() - 1).trim();
            out.put(key, value);
        }
        return out;
    }

    private static Map<String, String> readYamlScalars(List<String> lines) {
        Map<String, String> out = new LinkedHashMap<>();
        List<String> keys = new ArrayList<>();
        List<Integer> indents = new ArrayList<>();
        for (String line : lines) {
            if (line.isBlank()) continue;
            String trimmed = line.trim();
            if (trimmed.startsWith("#") || trimmed.startsWith("- ") || trimmed.equals("-")) continue;
            int indent = line.length() - line.stripLeading().length();
            int colon = trimmed.indexOf(':');
            if (colon <= 0) continue;
            String key = trimmed.substring(0, colon).trim();
            String value = trimmed.substring(colon + 1).trim();
            int comment = value.indexOf(" #");
            if (comment >= 0) value = value.substring(0, comment).trim();
            if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
                value = value.substring(1, value.length() - 1);
            }
            while (!indents.isEmpty() && indents.get(indents.size() - 1) >= indent) {
                indents.remove(indents.size() - 1);
                keys.remove(keys.size() - 1);
            }
            if (value.isEmpty()) {
                keys.add(key);
                indents.add(indent);
            } else {
                String path = keys.isEmpty() ? key : String.join(".", keys) + "." + key;
                out.put(path, value);
            }
        }
        return out;
    }
}
