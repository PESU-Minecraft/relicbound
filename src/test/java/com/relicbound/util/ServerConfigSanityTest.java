package com.relicbound.util;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.config.RelicboundConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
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
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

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
    private static final List<String> ZERO_COMPROMISE_FLAGS = List.of(
            "enableRecipeLookupCache",
            "enableVanillaMoveExemption",
            "optimizeArmorStands",
            "optimizeBrainSensors",
            "optimizeGroundedArrows",
            "optimizeGoalSelector",
            "optimizeEntityTracking",
            "optimizeEntityBlockEffects",
            "coalesceNetworkFlushes",
            "optimizeBrainBehaviors",
            "optimizeIdleEntityTick");

    @TempDir
    Path tempDir;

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
    void styledPlayerListHeaderShowsServerNameNotModName() throws Exception {
        Path configPath = Path.of("server/config/styledplayerlist/config.json");
        Path stylePath = Path.of("server/config/styledplayerlist/styles/default.json");
        assertTrue(Files.isRegularFile(configPath),
                "server/config/styledplayerlist/config.json must be shipped");
        assertTrue(Files.isRegularFile(stylePath),
                "server/config/styledplayerlist/styles/default.json must be shipped");
        JsonObject config = JsonParser.parseString(Files.readString(configPath)).getAsJsonObject();
        JsonObject style = JsonParser.parseString(Files.readString(stylePath)).getAsJsonObject();
        assertEquals("default", config.get("default_style").getAsString(),
                "styledplayerlist must keep the shipped default style selected");
        String header = style.getAsJsonArray("list_header").toString();
        assertFalse(header.contains("Styled Player List"),
                "tab-list header must not advertise the Styled Player List mod name");
        assertTrue(header.contains("PESU MC S4"),
                "tab-list header must show the server name");
        assertTrue(header.contains("%server:online%") && header.contains("%server:max_players%"),
                "tab-list header must keep the live player count placeholders");
    }

    @Test
    void grimPunishmentsNeverKickForSimulationOrReach() throws Exception {
        Map<String, List<String>> commands = parseGrimPunishments(
                Files.readAllLines(Path.of("server/config/GrimAC/punishments.yml")));
        for (String group : List.of("Simulation", "Reach", "Hitboxes", "Misc")) {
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
    void relicboundConfigEnablesRelicOnlyBetterCombatWhitelistByDefault() throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(Path.of("server/config/relicbound.json"))).getAsJsonObject();
        assertTrue(config.has("betterCombatOnlyRelicWeapons"),
                "relicbound.json must declare betterCombatOnlyRelicWeapons");
        assertTrue(config.get("betterCombatOnlyRelicWeapons").getAsBoolean(),
                "betterCombatOnlyRelicWeapons must default to true so only Relicbound weapons animate");
    }

    @Test
    void relicboundConfigDoesNotAdvertiseHealthTimeoutDuels() throws Exception {
        JsonObject config = JsonParser.parseString(
                Files.readString(Path.of("server/config/relicbound.json"))).getAsJsonObject();
        assertFalse(config.has("duelMaxDurationSeconds"),
                "duels must not expose a health-winner timeout; finish by elimination/forfeit");
    }

    @Test
    void betterCombatServerConfigUsesFullSpeedAttackingForGrimParity() throws Exception {
        Path file = Path.of("server/config/bettercombat/server.json5");
        assertTrue(Files.isRegularFile(file),
                "server/config/bettercombat/server.json5 must exist");
        String json5 = Files.readString(file);
        Matcher speed = Pattern.compile(
                "\"movement_speed_while_attacking\"\\s*:\\s*([0-9]+(?:\\.[0-9]+)?)")
                .matcher(json5);
        assertTrue(speed.find(), "bettercombat server.json5 missing movement_speed_while_attacking");
        assertEquals(1.0, Double.parseDouble(speed.group(1)), 1.0E-9,
                "movement_speed_while_attacking must be 1.0 so swinging never slows movement");
        Matcher smooth = Pattern.compile(
                "\"movement_speed_applied_smoothly\"\\s*:\\s*(true|false)").matcher(json5);
        assertTrue(smooth.find(), "bettercombat server.json5 missing movement_speed_applied_smoothly");
        assertFalse(Boolean.parseBoolean(smooth.group(1)),
                "movement_speed_applied_smoothly must be false");
        assertTrue(json5.contains("\"upswing_multiplier\": 0.5"),
                "bettercombat server.json5 must keep clean upstream defaults otherwise");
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

    @Test
    void serverPropertiesAllowsInitial20kBorderAndDropsStale77RelicsMotd() throws Exception {
        Path path = Path.of("server/server.properties");
        Map<String, String> props = readProperties(path);
        String maxWorldSizeRaw = props.get("max-world-size");
        assertNotNull(maxWorldSizeRaw, "server.properties must set max-world-size");
        int maxWorldSize = Integer.parseInt(maxWorldSizeRaw);
        assertTrue(maxWorldSize >= 20000,
                "max-world-size must be >= 20000 so worldborder set 20000 (±10,000 radius) "
                        + "is never clipped, got " + maxWorldSize);
        String raw = Files.readString(path);
        assertFalse(raw.contains("77 Relics"),
                "server.properties MOTD must not contain stale '77 Relics' text");
    }

    @Test
    void distMrpackSummaryDropsStaleCastleParkourCourse() throws Exception {
        Path mrpack = Path.of("dist/PESU-MC-S4-26.2.mrpack");
        assertTrue(Files.isRegularFile(mrpack),
                "tracked dist/PESU-MC-S4-26.2.mrpack must exist");
        String index;
        try (ZipFile zip = new ZipFile(mrpack.toFile())) {
            ZipEntry entry = zip.getEntry("modrinth.index.json");
            assertNotNull(entry, "dist .mrpack must contain root modrinth.index.json");
            try (var in = zip.getInputStream(entry)) {
                index = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        assertFalse(index.contains("Castle parkour"),
                "modrinth.index.json inside dist/PESU-MC-S4-26.2.mrpack must not contain "
                        + "the stale 'Castle parkour' summary");
    }

    @Test
    void serverPropertiesPinsZeroCompromiseSettings() throws Exception {
        Map<String, String> props = readProperties(Path.of("server/server.properties"));
        assertEquals("false", props.get("sync-chunk-writes"),
                "sync-chunk-writes must be false");
        assertEquals("lz4", props.get("region-file-compression"),
                "region-file-compression must be lz4");
        assertEquals("wover\\:normal", props.get("level-type"),
                "level-type must stay wover\\:normal");
        assertEquals("12", props.get("simulation-distance"),
                "simulation-distance must be 12");
        assertEquals("12", props.get("view-distance"),
                "view-distance must be 12 (>= simulation-distance)");
        assertEquals("1000000", props.get("max-chained-neighbor-updates"),
                "max-chained-neighbor-updates must stay at vanilla 1000000");
        assertEquals("100", props.get("max-players"),
                "max-players must match the pesumc.top 100-player capacity");
        assertEquals("60", props.get("pause-when-empty-seconds"),
                "pause-when-empty-seconds must stay 60");
    }

    @Test
    void systemdServiceUsesZgcFlagsForProductionHost() throws Exception {
        List<String> activeLines = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("server/pesu-mc-s4.service"))) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith(";")) continue;
            activeLines.add(line);
        }
        String active = String.join("\n", activeLines);
        assertTrue(active.contains("-XX:+UseZGC"),
                "systemd service must use Java 25 Generational ZGC");
        assertTrue(active.contains("-XX:SoftMaxHeapSize=14G"),
                "systemd service must set -XX:SoftMaxHeapSize=14G");
        assertTrue(active.contains("-XX:+UseCompactObjectHeaders"),
                "systemd service must enable Compact Object Headers");
        assertTrue(active.contains("-XX:+UseTransparentHugePages"),
                "systemd service must enable Transparent Huge Pages");
        assertTrue(active.contains("-XX:+AlwaysPreTouch"),
                "systemd service must enable AlwaysPreTouch");
        assertTrue(active.contains("-XX:ConcGCThreads=2"),
                "systemd service must cap ZGC concurrent threads at 2");
        assertTrue(active.contains("Environment=MALLOC_ARENA_MAX=2"),
                "systemd service must cap MALLOC_ARENA_MAX at 2");
        assertFalse(active.contains("-XX:+ZGenerational"),
                "systemd service must not use the removed legacy ZGenerational flag");
        Matcher heap = Pattern.compile("-Xms([0-9]+[GgMm])\\s+-Xmx([0-9]+[GgMm])").matcher(active);
        assertTrue(heap.find(), "systemd service must set both -Xms and -Xmx");
        assertEquals(heap.group(1), heap.group(2),
                "systemd service must use equal -Xms and -Xmx (expected 16G/16G)");
        assertEquals("16G", heap.group(1), "systemd service heap must be 16G");
    }

    @Test
    void serverCoreConfigUsesZeroGameplayCompromiseDefaults() throws Exception {
        Path configPath = Path.of("server/config/servercore/config.yml");
        List<String> lines = Files.readAllLines(configPath);
        Map<String, String> scalars = readYamlScalars(lines);
        assertEquals("false", scalars.get("features.lobotomize-villagers.enabled"),
                "ServerCore villager lobotomy must be disabled by default");
        assertEquals("false", scalars.get("breeding-cap.enabled"),
                "ServerCore breeding-cap must be disabled by default");
        assertEquals("false", scalars.get("activation-range.enabled"),
                "ServerCore activation-range must be disabled by default");
        assertEquals("300", scalars.get("features.autosave-interval-seconds"),
                "ServerCore autosave interval must stay 300 seconds");
        assertEquals("false", scalars.get("dynamic.enabled"),
                "ServerCore dynamic MSPT trimming must be disabled for zero gameplay compromise");
        assertEquals("35", scalars.get("dynamic.target-mspt"),
                "ServerCore dynamic target MSPT baseline must stay 35");
        assertEquals("12", scalars.get("dynamic.default-values.CHUNK_TICK_DISTANCE"),
                "ServerCore chunk-tick distance must match simulation-distance=12");
        assertEquals("100", scalars.get("dynamic.default-values.MOBCAP_PERCENTAGE"),
                "ServerCore mobcap percentage must stay at vanilla 100%");

        Set<String> excluded = readYamlList(lines, "excluded-entity-types");
        JsonArray bossValues = JsonParser.parseString(Files.readString(
                        Path.of("src/main/resources/data/relicbound/tags/entity_type/bosses.json")))
                .getAsJsonObject().getAsJsonArray("values");
        assertNotNull(bossValues, "bosses.json must contain a values array");
        List<String> bossIds = new ArrayList<>();
        for (var element : bossValues) {
            if (element.isJsonPrimitive()) {
                bossIds.add(element.getAsString());
            } else if (element.isJsonObject() && element.getAsJsonObject().has("id")) {
                bossIds.add(element.getAsJsonObject().get("id").getAsString());
            }
        }
        assertFalse(bossIds.isEmpty(), "bosses.json must list boss entity ids");
        for (String bossId : bossIds) {
            assertTrue(excluded.contains(bossId),
                    "ServerCore activation-range excluded-entity-types missing boss " + bossId
                            + ", got " + excluded);
        }

        Map<String, String> optimizations = readYamlScalars(
                Files.readAllLines(Path.of("server/config/servercore/optimizations.yml")));
        assertEquals("false", optimizations.get("fast-biome-lookups"),
                "ServerCore fast-biome-lookups must be false for vanilla biome parity");
        assertEquals("true", optimizations.get("reduce-sync-loads"),
                "ServerCore reduce-sync-loads must stay true");
        assertEquals("true", optimizations.get("cache-ticking-chunks"),
                "ServerCore cache-ticking-chunks must stay true");
    }

    @Test
    void entityViewDistanceAndRecipeCooldownConfigsAreSafe() throws Exception {
        JsonObject view = JsonParser.parseString(Files.readString(
                        Path.of("server/config/entity-view-distance.json")))
                .getAsJsonObject();
        assertEquals("disabled", view.get("mode").getAsString(),
                "entity-view-distance must be disabled by default");
        JsonObject distances = view.getAsJsonObject("entityViewDistance");
        assertNotNull(distances, "entity-view-distance must define entityViewDistance");
        assertFalse(distances.has("minecraft:player"),
                "entity-view-distance must not restrict minecraft:player tracking");

        Map<String, String> recipeCooldown = readTomlScalars(
                Path.of("server/config/recipecooldown.toml"));
        assertEquals("true", recipeCooldown.get("enabled"),
                "RecipeCooldown must be enabled");
    }

    @Test
    void relicboundConfigEnablesAllElevenZeroCompromiseFlags() throws Exception {
        JsonObject config = JsonParser.parseString(Files.readString(
                        Path.of("server/config/relicbound.json"))).getAsJsonObject();
        for (String flag : ZERO_COMPROMISE_FLAGS) {
            assertTrue(config.has(flag), "server/config/relicbound.json missing " + flag);
            assertTrue(config.get(flag).getAsBoolean(), flag + " must be true");
        }
    }

    @Test
    void relicboundConfigDisablesDelayedGameplayThrottlesByDefault() throws Exception {
        JsonObject config = JsonParser.parseString(Files.readString(
                        Path.of("server/config/relicbound.json"))).getAsJsonObject();
        for (String flag : List.of("optimizePathfindingBackoff", "optimizeThirdPartyTickHogs")) {
            assertTrue(config.has(flag), "server/config/relicbound.json missing " + flag);
            assertFalse(config.get(flag).getAsBoolean(), flag + " must be false by default");
        }
    }

    @Test
    void relicboundConfigJavaDefaultsMatchZeroCompromiseSettings() throws Exception {
        Class<?> impl = Class.forName("net.fabricmc.loader.impl.FabricLoaderImpl");
        Object loader = impl.getField("INSTANCE").get(null);
        Field configDir = impl.getDeclaredField("configDir");
        configDir.setAccessible(true);
        if (configDir.get(loader) == null) {
            configDir.set(loader, tempDir);
        }
        RelicboundConfig defaults = new RelicboundConfig();
        assertTrue(defaults.enableRecipeLookupCache);
        assertTrue(defaults.enableVanillaMoveExemption);
        assertTrue(defaults.optimizeArmorStands);
        assertTrue(defaults.optimizeBrainSensors);
        assertTrue(defaults.optimizeGroundedArrows);
        assertTrue(defaults.optimizeGoalSelector);
        assertTrue(defaults.optimizeEntityTracking);
        assertTrue(defaults.optimizeEntityBlockEffects);
        assertTrue(defaults.coalesceNetworkFlushes);
        assertTrue(defaults.optimizeBrainBehaviors);
        assertTrue(defaults.optimizeIdleEntityTick);
        assertFalse(defaults.optimizePathfindingBackoff,
                "optimizePathfindingBackoff must default to false");
        assertFalse(defaults.optimizeThirdPartyTickHogs,
                "optimizeThirdPartyTickHogs must default to false");
    }

    @Test
    void ledgerConfigBatchesAndBlacklistsAmbientSourcesAndParkour() throws Exception {
        Path file = Path.of("server/config/ledger.toml");
        assertTrue(Files.isRegularFile(file), "server/config/ledger.toml must exist");
        Map<String, String> values = readTomlScalars(file);
        assertEquals("4000", values.get("batchSize"), "ledger batchSize must be 4000");
        assertEquals("40", values.get("batchDelay"), "ledger batchDelay must be 40");
        assertEquals("30", values.get("autoPurgeDays"), "ledger autoPurgeDays must be 30");
        String sources = values.get("sourceBlacklist");
        assertNotNull(sources, "ledger sourceBlacklist must be present");
        assertTrue(sources.contains("\"decay\""),
                "ledger sourceBlacklist must include decay, got " + sources);
        assertFalse(sources.contains("\"player\""),
                "ledger sourceBlacklist must never include player, got " + sources);
        assertFalse(sources.contains("\"explosion\""),
                "ledger sourceBlacklist must never include explosion, got " + sources);
        String worlds = values.get("worldBlacklist");
        assertNotNull(worlds, "ledger worldBlacklist must be present");
        assertTrue(worlds.contains("\"relicbound:parkour\""),
                "ledger worldBlacklist must include relicbound:parkour, got " + worlds);
    }

    @Test
    void tomsStorageConfigUsesVanillaScanAndHopperDefaults() throws Exception {
        Path file = Path.of("server/config/toms_storage.json");
        assertTrue(Files.isRegularFile(file), "server/config/toms_storage.json must exist");
        JsonObject config = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        assertEquals(16, config.get("invConnectorScanRange").getAsInt(),
                "toms_storage invConnectorScanRange must be 16");
        assertFalse(config.get("onlyTrims").getAsBoolean(),
                "toms_storage onlyTrims must be false");
        assertFalse(config.get("runMultithreaded").getAsBoolean(),
                "toms_storage runMultithreaded must be false");
        assertEquals(10, config.get("basicHopperCooldown").getAsInt(),
                "toms_storage basicHopperCooldown must be 10");
    }

    @Test
    void travelersBackpackConfigRestoresMagnetAndRefillTickRates() throws Exception {
        Path file = Path.of("server/config/travelersbackpack-server.toml");
        assertTrue(Files.isRegularFile(file),
                "server/config/travelersbackpack-server.toml must exist");
        Map<String, String> scoped = readTomlScopedScalars(file);
        assertEquals("10",
                scoped.get("server.backpackUpgrades.magnetUpgradeSettings.tickRate"),
                "travelersbackpack magnet tickRate must be 10");
        assertEquals("5",
                scoped.get("server.backpackUpgrades.refillUpgradeSettings.tickRate"),
                "travelersbackpack refill tickRate must be 5");
    }

    @Test
    void grimConfigDisablesConsoleAlertsAndUpdateChecks() throws Exception {
        Path file = Path.of("server/config/GrimAC/config.yml");
        assertTrue(Files.isRegularFile(file),
                "server/config/GrimAC/config.yml must exist");
        Map<String, String> scalars = readYamlScalars(Files.readAllLines(file));
        assertEquals("false", scalars.get("alerts.print-to-console"),
                "GrimAC alerts.print-to-console must be false");
        assertEquals("false", scalars.get("verbose.print-to-console"),
                "GrimAC verbose.print-to-console must be false");
        assertEquals("false", scalars.get("check-for-updates"),
                "GrimAC check-for-updates must be false");
        assertEquals("false", scalars.get("Reach.block-impossible-hits"),
                "GrimAC Reach must not cancel valid Better Combat/modded hitbox hits");
    }

    @Test
    void opacServerConfigKeepsTwentyTickAutosave() throws Exception {
        Path file = Path.of("server/config/openpartiesandclaims-server.toml");
        assertTrue(Files.isRegularFile(file),
                "server/config/openpartiesandclaims-server.toml must exist");
        Map<String, String> scoped = readTomlScopedScalars(file);
        assertEquals("20", scoped.get("serverConfig.autosaveInterval"),
                "OPAC serverConfig autosaveInterval must be 20");
    }

    @Test
    void easyAuthExtendedConfigPinsNatSafeLimitsAndStrictSecurity() throws Exception {
        Map<String, String> conf = readTomlScalars(
                Path.of("server/config/EasyAuth/extended.conf"));
        assertEquals("110", conf.get("max-concurrent-sessions-per-ip"),
                "EasyAuth max-concurrent-sessions-per-ip must be 110 (headroom above max-players=100)");
        assertEquals("250", conf.get("max-accounts-per-ip"),
                "EasyAuth max-accounts-per-ip must be 250 for campus NAT");
        assertEquals("false", conf.get("allow-all-packets"),
                "EasyAuth allow-all-packets must stay false");
        assertEquals("8", conf.get("min-password-length"),
                "EasyAuth min-password-length must stay 8");
    }

    @Test
    void modsManifestContainsAllNineServerPerfJarsAndExcludesOfflineChunkyJasione()
            throws Exception {
        List<String> files = new ArrayList<>();
        for (String line : Files.readAllLines(Path.of("server/mods-manifest.tsv"))) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            int tab = trimmed.indexOf('\t');
            if (tab > 0) files.add(trimmed.substring(0, tab).toLowerCase(java.util.Locale.ROOT));
        }
        for (String expected : List.of(
                "achievementoptimizer",
                "structure_layout_optimizer",
                "resourcefulconfig",
                "entity-view-distance",
                "crashexploitfixer",
                "recipecooldown",
                "quick-pack",
                "disconnect-packet-fix",
                "railoptimization")) {
            assertTrue(files.stream().anyMatch(name -> name.contains(expected)),
                    "mods-manifest.tsv missing server perf jar matching '" + expected + "'");
        }
        assertFalse(files.stream().anyMatch(name -> name.contains("chunky-offline")),
                "mods-manifest.tsv must not contain chunky-offline");
        assertFalse(files.stream().anyMatch(name -> name.contains("jasione")),
                "mods-manifest.tsv must not contain jasione");
    }

    @Test
    void backupScriptUsesRightSizedRetentionAndMinFreeGuard() throws Exception {
        String script = Files.readString(Path.of("server/backup.sh"));
        assertTrue(script.contains("KEEP=${KEEP:-3}"),
                "backup.sh must default to KEEP=3 for the 100 GB production disk");
        assertTrue(Pattern.compile("MIN_FREE_MB\\s*=\\s*\"?\\$\\{MIN_FREE_MB:-5120\"?")
                        .matcher(script).find(),
                "backup.sh must default MIN_FREE_MB to 5120 (5 GB free-space floor)");
        long guardRefs = Pattern.compile("MIN_FREE_MB").matcher(script).results().count();
        assertTrue(guardRefs >= 2,
                "backup.sh must both define MIN_FREE_MB and enforce it in the free-space guard");
        assertTrue(Pattern.compile("\\bdf\\s").matcher(script).find(),
                "backup.sh MIN_FREE_MB guard must measure free space with df");
    }

    @Test
    void easyAuthMainConfDoesNotContainStaleNeverExpirePhrase() throws Exception {
        String main = Files.readString(Path.of("server/config/EasyAuth/main.conf"));
        assertFalse(main.contains("0 = never expire"),
                "main.conf must not contain the stale '(0 = never expire)' text");
        assertTrue(main.contains("session-timeout = 0"),
                "main.conf must keep session-timeout = 0 for shared-PC safety");
    }

    @Test
    void grimReadmeDoesNotClaimSimulationOrReachAutoKickAndReflectsDisabledDatastore()
            throws Exception {
        String readme = Files.readString(Path.of("server/config/GrimAC/README.md"));
        assertFalse(readme.contains("Simulation kicks"),
                "GrimAC README must not claim Simulation auto-kicks");
        assertFalse(readme.contains("Reach at 40"),
                "GrimAC README must not claim Reach auto-kicks at 40");
        assertFalse(readme.contains("Hitboxes at 60"),
                "GrimAC README must not claim Hitboxes auto-kick at 60");
        assertFalse(readme.contains("Misc at 120"),
                "GrimAC README must not claim Misc auto-kicks at 120");
        assertTrue(readme.contains("database.enabled: false"),
                "GrimAC README must reflect database.enabled: false");
        assertTrue(readme.contains("Reach.block-impossible-hits: false"),
                "GrimAC README must document that Reach does not cancel hit packets");
    }

    @Test
    void launchDocsDropKEEP48AndGrimHistoryCommand() throws Exception {
        String launch = Files.readString(Path.of("docs/LAUNCH_CHECKLIST.md"));
        String ops = Files.readString(Path.of("docs/SERVER_OPS.md"));
        assertFalse(launch.contains("KEEP=48"),
                "docs/LAUNCH_CHECKLIST.md must not recommend KEEP=48 on a 100 GB disk");
        assertFalse(ops.contains("KEEP=48"),
                "docs/SERVER_OPS.md must not recommend KEEP=48 on a 100 GB disk");
        assertFalse(launch.contains("/grim history"),
                "docs/LAUNCH_CHECKLIST.md must not instruct staff to run /grim history");
        assertTrue(launch.contains("KEEP=3"),
                "docs/LAUNCH_CHECKLIST.md must document the KEEP=3 default");
        assertTrue(launch.contains("MIN_FREE_MB=5120"),
                "docs/LAUNCH_CHECKLIST.md must document the MIN_FREE_MB=5120 floor");
        assertTrue(launch.contains("/grim alerts"),
                "docs/LAUNCH_CHECKLIST.md must point staff at live /grim alerts");
        assertTrue(launch.contains("grep -i grim logs/latest.log"),
                "docs/LAUNCH_CHECKLIST.md must point staff at the server log grep");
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

    private static Set<String> readYamlList(List<String> lines, String listKey) {
        Set<String> out = new LinkedHashSet<>();
        boolean inList = false;
        int keyIndent = -1;
        for (String line : lines) {
            if (line.isBlank()) continue;
            String trimmed = line.trim();
            if (trimmed.startsWith("#")) continue;
            int indent = line.length() - line.stripLeading().length();
            if (!inList) {
                if (trimmed.equals(listKey + ":")) {
                    inList = true;
                    keyIndent = indent;
                }
                continue;
            }
            if (indent <= keyIndent) break;
            if (trimmed.startsWith("- ")) {
                String value = trimmed.substring(2).trim();
                int comment = value.indexOf(" #");
                if (comment >= 0) value = value.substring(0, comment).trim();
                out.add(value);
            }
        }
        return out;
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

    /** Parses simple TOML scalars with their section prefix (section.key). */
    private static Map<String, String> readTomlScopedScalars(Path path) throws Exception {
        Map<String, String> out = new LinkedHashMap<>();
        String section = "";
        for (String line : Files.readAllLines(path)) {
            String trimmed = line.trim();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) continue;
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                section = trimmed.substring(1, trimmed.length() - 1).trim();
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String key = trimmed.substring(0, eq).trim();
            String value = trimmed.substring(eq + 1).trim();
            int hash = value.indexOf(" #");
            if (hash >= 0) value = value.substring(0, hash).trim();
            if (value.endsWith(",")) value = value.substring(0, value.length() - 1).trim();
            out.put(section.isEmpty() ? key : section + "." + key, value);
        }
        return out;
    }
}
