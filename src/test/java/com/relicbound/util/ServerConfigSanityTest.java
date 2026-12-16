package com.relicbound.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Repo-level sanity checks for the shipped server scripts and configs that
 * Wave 1/2 hardened (worldgen type, backups, eye-structure density, GrimAC
 * punishments, grave exclusions and OPAC default player flags).
 */
class ServerConfigSanityTest {

    @Test
    void serverPropertiesUsesWoverWorldType() throws Exception {
        Map<String, String> props = readProperties(Path.of("server/server.properties"));
        String levelType = props.get("level-type");
        assertNotNull(levelType, "server.properties must set level-type");
        assertTrue(levelType.equals("wover\\:normal") || levelType.equals("wover:normal"),
                "level-type must be wover\\:normal (or wover:normal), got " + levelType);
    }

    @Test
    void backupScriptIncludesEasyAuthAndLuckPermsDatabases() throws Exception {
        String script = Files.readString(Path.of("server/backup.sh"));
        assertTrue(script.contains("EasyAuth/easyauth.db"),
                "backup.sh must include EasyAuth/easyauth.db");
        assertTrue(script.contains("mods/luckperms/luckperms-h2-v2.mv.db"),
                "backup.sh must include mods/luckperms/luckperms-h2-v2.mv.db");
    }

    @Test
    void sparseStructuresKeepsEyeProgressionStructuresAtVanillaFactorOne() throws Exception {
        String json5 = Files.readString(Path.of("server/config/sparsestructures.json5"));
        Pattern entry = Pattern.compile(
                "\\{\\s*structure:\\s*\"([^\"]+)\"\\s*,\\s*factor:\\s*([0-9]+(?:\\.[0-9]+)?)\\s*}");
        Matcher matcher = entry.matcher(json5);
        Map<String, Double> factors = new LinkedHashMap<>();
        while (matcher.find()) {
            factors.put(matcher.group(1), Double.parseDouble(matcher.group(2)));
        }
        Set<String> eyeStructures = Set.of(
                "minecraft:mansion",
                "minecraft:desert_pyramid",
                "minecraft:jungle_pyramid",
                "minecraft:pillager_outpost",
                "minecraft:mineshaft",
                "minecraft:igloo",
                "minecraft:fortress",
                "minecraft:bastion_remnant",
                "minecraft:monument",
                "minecraft:ancient_city",
                "minecraft:ruined_portal",
                "minecraft:shipwreck",
                "minecraft:buried_treasure",
                "minecraft:stronghold",
                "minecraft:swamp_hut"
        );
        for (String structure : eyeStructures) {
            assertTrue(factors.containsKey(structure),
                    "sparsestructures.json5 missing eye-source override for " + structure);
            assertEquals(1.0, factors.get(structure), 1.0E-9,
                    structure + " must stay at vanilla factor 1 for eye progression");
        }
        assertFalse(factors.isEmpty());
    }

    @Test
    void grimPunishmentsNeverKickForSimulationOrReach() throws Exception {
        Map<String, List<String>> commands = parseGrimPunishments(
                Files.readAllLines(Path.of("server/config/GrimAC/punishments.yml")));
        for (String group : List.of("Simulation", "Reach")) {
            List<String> groupCommands = commands.get(group);
            assertNotNull(groupCommands, "GrimAC punishments must define " + group);
            assertFalse(groupCommands.isEmpty(), group + " must have alert/log commands");
            for (String command : groupCommands) {
                String low = command.toLowerCase(java.util.Locale.ROOT);
                assertFalse(low.contains("kick"),
                        group + " must not kick players: " + command);
                assertFalse(low.contains("ban"),
                        group + " must not ban players: " + command);
                assertTrue(command.contains("[alert]") || command.contains("[log]"),
                        group + " commands must stay alert/log-only: " + command);
            }
        }
    }

    private static Map<String, List<String>> parseGrimPunishments(List<String> lines) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        String group = null;
        boolean inCommands = false;
        Pattern groupPattern = Pattern.compile("^  ([A-Za-z0-9_]+):\\s*$");
        Pattern commandsKey = Pattern.compile("^    commands:\\s*$");
        Pattern otherKey = Pattern.compile("^    [A-Za-z0-9_-]+:.*$");
        Pattern commandItem = Pattern.compile("^      -\\s+\"?(.*?)\"?\\s*$");
        for (String line : lines) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            Matcher g = groupPattern.matcher(line);
            if (g.matches()) {
                group = g.group(1);
                inCommands = false;
                out.computeIfAbsent(group, ignored -> new ArrayList<>());
                continue;
            }
            if (commandsKey.matcher(line).matches()) {
                inCommands = true;
                continue;
            }
            if (otherKey.matcher(line).matches()) {
                inCommands = false;
                continue;
            }
            if (inCommands && group != null) {
                Matcher item = commandItem.matcher(line);
                if (item.matches()) out.get(group).add(item.group(1).trim());
            }
        }
        return out;
    }

    @Test
    void universalGravesBlacklistsParkourDimension() throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(Path.of("server/config/universal-graves/config.json"))).getAsJsonObject();
        JsonArray worlds = config.getAsJsonObject("placement")
                .getAsJsonArray("blacklisted_worlds");
        assertNotNull(worlds, "universal-graves placement.blacklisted_worlds missing");
        Set<String> values = new LinkedHashSet<>();
        for (var element : worlds) values.add(element.getAsString());
        assertTrue(values.contains("relicbound:parkour"),
                "graves must never generate inside relicbound:parkour, got " + values);
    }

    @Test
    void opacDefaultPlayerConfigExistsWithAllFourLocationFlagsTrue() throws Exception {
        Path file = Path.of("server/defaultconfigs/openpartiesandclaims-default-player-config.toml");
        assertTrue(Files.isRegularFile(file),
                "server/defaultconfigs/openpartiesandclaims-default-player-config.toml must exist");
        Map<String, String> values = readTomlScalars(file);
        for (String key : List.of(
                "shareLocationWithParty",
                "shareLocationWithMutualAllyParties",
                "receiveLocationsFromParty",
                "receiveLocationsFromMutualAllyParties")) {
            assertTrue(values.containsKey(key), "OPAC default player config missing " + key);
            assertEquals("true", values.get(key), key + " must default to true");
        }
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
}
