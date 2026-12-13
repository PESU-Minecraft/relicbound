package com.relicbound.util;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Data-driven Relic Shard loot injection into modded structure chests.
 *
 * <p>The server file {@code config/relicbound/loot.json} lists loot-table
 * IDs with a per-open chance and a stack-size range. Unknown tables are simply
 * never matched, so the file is safe to share between packs with different
 * structure mods. Only the first entry for a table is kept.</p>
 */
public final class RelicLootConfig {
    private static final Logger LOGGER = LoggerFactory.getLogger("relicbound-loot");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String RUNTIME_FILE = "relicbound/loot.json";
    private static final int MAX_STACK = 64;

    public record Entry(String lootTable, double chance, int min, int max) {
    }

    private static volatile List<Entry> entries = defaults();

    private RelicLootConfig() {
    }

    /** Loads the runtime file, writing the shipped defaults on first launch. */
    public static synchronized void init() {
        Path path = runtimePath();
        if (path == null) {
            entries = defaults();
            return;
        }
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.getParent());
                Files.writeString(path, defaultJson(), StandardCharsets.UTF_8);
                LOGGER.info("Wrote default relic loot config to {}", path);
            }
            entries = parse(Files.readString(path, StandardCharsets.UTF_8));
            LOGGER.info("Relic loot injection loaded {} table entries from {}", entries.size(), path);
        } catch (IOException | RuntimeException e) {
            entries = defaults();
            LOGGER.error("Could not read {} — using shipped loot defaults: {}", path, e.getMessage());
        }
    }

    public static List<Entry> current() {
        return entries;
    }

    public static Path runtimePath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(RUNTIME_FILE);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Parses either a bare array or an object containing a
     * {@code loot_tables}, {@code entries} or {@code tables} array.
     */
    public static List<Entry> parse(String json) {
        if (json == null || json.isBlank()) {
            throw new JsonParseException("empty loot config");
        }
        JsonElement root = JsonParser.parseString(json);
        JsonArray array;
        if (root.isJsonArray()) {
            array = root.getAsJsonArray();
        } else if (root.isJsonObject()) {
            array = findArray(root.getAsJsonObject());
        } else {
            throw new JsonParseException("loot config root must be an array or object");
        }
        if (array == null) {
            throw new JsonParseException("loot config object needs a loot_tables array");
        }

        List<Entry> parsed = new ArrayList<>();
        for (JsonElement element : array) {
            if (!element.isJsonObject()) continue;
            JsonObject object = element.getAsJsonObject();
            String table = string(object, "loot_table");
            if (table == null) table = string(object, "table");
            if (table == null) continue;
            double chance = number(object, "chance", 1.0);
            int min = integer(object, "min", 1);
            int max = integer(object, "max", min);
            parsed.add(new Entry(table, chance, min, max));
        }
        return sanitize(parsed);
    }

    /** Clamps values, removes duplicate tables (first wins) and bad entries. */
    public static List<Entry> sanitize(List<Entry> raw) {
        if (raw == null || raw.isEmpty()) return List.of();
        Map<String, Entry> byTable = new LinkedHashMap<>();
        for (Entry entry : raw) {
            if (entry == null) continue;
            String table = entry.lootTable() == null ? "" : entry.lootTable().trim();
            if (table.isEmpty() || table.indexOf(':') <= 0) continue;
            table = table.toLowerCase(Locale.ROOT);
            double chance = Math.max(0.0, Math.min(1.0, entry.chance()));
            if (chance <= 0.0) continue;
            int min = Math.max(1, Math.min(MAX_STACK, entry.min()));
            int max = Math.max(min, Math.min(MAX_STACK, entry.max()));
            byTable.putIfAbsent(table, new Entry(table, chance, min, max));
        }
        return Collections.unmodifiableList(new ArrayList<>(byTable.values()));
    }

    /** Shipped defaults for the structure mods in the PESU S4 pack. */
    public static List<Entry> defaults() {
        return List.of(
                // Moog's End Structures — rare End treasure only.
                new Entry("mes:end_rare", 0.12, 1, 2),
                new Entry("mes:end_uncommon", 0.06, 1, 1),
                new Entry("mes:bloody_mary_treasure", 0.12, 1, 2),
                new Entry("mes:royal_mega_ship_treasure", 0.15, 1, 2),
                new Entry("mes:astral_hideaway_chest", 0.10, 1, 1),
                new Entry("mes:manuscript_shrine_chest", 0.10, 1, 1),

                // Dungeons & Taverns (nova_structures data namespace).
                new Entry("nova_structures:chests/end_castle/greater_loot", 0.15, 1, 2),
                new Entry("nova_structures:chests/end_castle/lesser_loot", 0.06, 1, 1),
                new Entry("nova_structures:chests/lone_citadel/c_vault_boss", 0.18, 1, 2),
                new Entry("nova_structures:chests/lone_citadel/c_vault", 0.08, 1, 1),
                new Entry("nova_structures:chests/creeping_crypt/vault_creeping", 0.12, 1, 2),
                new Entry("nova_structures:chests/catacomb/catacomb_generic", 0.04, 1, 1),
                new Entry("nova_structures:chests/nether_keep/vault_keep", 0.10, 1, 2),
                new Entry("nova_structures:chests/illager_hideout_tresure", 0.06, 1, 1),

                // Repurposed Structures — deep/end-tier chests.
                new Entry("repurposed_structures:chests/cities/nether", 0.10, 1, 2),
                new Entry("repurposed_structures:chests/pyramids/end", 0.12, 1, 2),
                new Entry("repurposed_structures:chests/strongholds/nether_library", 0.08, 1, 1),
                new Entry("repurposed_structures:chests/dungeons/deep", 0.05, 1, 1),
                new Entry("repurposed_structures:chests/mansions/jungle", 0.06, 1, 1)
        );
    }

    /** The exact JSON written to run/config on first launch. */
    public static String defaultJson() {
        JsonObject root = new JsonObject();
        root.addProperty("_comment",
                "Relic Shard injection. chance is per chest open (0..1); min/max are the stack size.");
        JsonArray array = new JsonArray();
        for (Entry entry : defaults()) {
            JsonObject object = new JsonObject();
            object.addProperty("loot_table", entry.lootTable());
            object.addProperty("chance", entry.chance());
            object.addProperty("min", entry.min());
            object.addProperty("max", entry.max());
            array.add(object);
        }
        root.add("loot_tables", array);
        return GSON.toJson(root) + System.lineSeparator();
    }

    private static JsonArray findArray(JsonObject object) {
        for (String key : List.of("loot_tables", "entries", "tables")) {
            JsonElement element = object.get(key);
            if (element != null && element.isJsonArray()) return element.getAsJsonArray();
        }
        return null;
    }

    private static String string(JsonObject object, String key) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            return null;
        }
        String value = element.getAsString().trim();
        return value.isEmpty() ? null : value;
    }

    private static double number(JsonObject object, String key, double fallback) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        return element.getAsDouble();
    }

    private static int integer(JsonObject object, String key, int fallback) {
        JsonElement element = object.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            return fallback;
        }
        return element.getAsInt();
    }
}
