package com.relicbound.util;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure (Minecraft-free) parser for the relic tuning JSON.
 *
 * <p>Nested JSON objects are flattened to dot-separated keys so the runtime can
 * overlay a server file on top of the shipped resource defaults. Only numbers
 * and booleans are kept; metadata keys prefixed with {@code _} and free-form
 * strings are ignored. This class is deliberately validator-heavy so a broken
 * hand-edited file is rejected before it can change a live value.</p>
 */
public final class TuningData {
    private final Map<String, Double> values;

    private TuningData(Map<String, Double> values) {
        this.values = Collections.unmodifiableMap(values);
    }

    public static TuningData empty() {
        return new TuningData(Map.of());
    }

    /**
     * Parses a JSON object into a flat {@code dot.path -> number} map.
     *
     * @throws JsonParseException when the text is not valid JSON
     * @throws IllegalArgumentException when the root is not an object or a leaf
     *                                  is a non-numeric array/string
     */
    public static TuningData parse(String json) {
        if (json == null || json.isBlank()) {
            throw new JsonParseException("empty tuning JSON");
        }
        JsonElement root = JsonParser.parseString(json);
        if (!root.isJsonObject()) {
            throw new JsonParseException("tuning JSON root must be an object");
        }
        Map<String, Double> flat = new LinkedHashMap<>();
        flatten("", root.getAsJsonObject(), flat);
        return new TuningData(flat);
    }

    private static void flatten(String prefix, JsonObject object, Map<String, Double> out) {
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
            String name = entry.getKey();
            // "_readme" and friends are documentation only.
            if (name.startsWith("_")) continue;
            String key = prefix.isEmpty() ? name : prefix + "." + name;
            JsonElement value = entry.getValue();
            if (value == null || value.isJsonNull()) continue;
            if (value.isJsonObject()) {
                flatten(key, value.getAsJsonObject(), out);
            } else if (value.isJsonArray()) {
                throw new JsonParseException("tuning value must be numeric, found array at " + key);
            } else if (value.isJsonPrimitive()) {
                JsonPrimitive primitive = value.getAsJsonPrimitive();
                if (primitive.isNumber()) {
                    out.put(key, sanitize(key, primitive.getAsDouble()));
                } else if (primitive.isBoolean()) {
                    out.put(key, primitive.getAsBoolean() ? 1.0 : 0.0);
                } else {
                    throw new JsonParseException("tuning value must be numeric, found string at " + key);
                }
            }
        }
    }

    /**
     * Guards values that are used as loop intervals or divisors. A zero or
     * negative value in a hand-edited override would otherwise spin a tick
     * loop forever (or divide by zero), so clamp at load time.
     */
    static double sanitize(String key, double value) {
        int dot = key.lastIndexOf('.');
        String leaf = dot >= 0 ? key.substring(dot + 1) : key;
        if (leaf.equals("pulse_interval_ticks")) {
            return !Double.isFinite(value) || value < 1.0 ? 1.0 : value;
        }
        if (leaf.contains("step") || leaf.contains("divisor")) {
            return !Double.isFinite(value) || value < 0.05 ? 0.05 : value;
        }
        return value;
    }

    /** Copies every parsed value over {@code target}. */
    public void overlay(Map<String, Double> target) {
        target.putAll(values);
    }

    public boolean has(String key) {
        return values.containsKey(key);
    }

    public double get(String key) {
        Double value = values.get(key);
        if (value == null) {
            throw new IllegalArgumentException("missing tuning key: " + key);
        }
        return value;
    }

    public Map<String, Double> numbers() {
        return values;
    }

    public int size() {
        return values.size();
    }
}
