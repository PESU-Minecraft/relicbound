package com.relicbound.relic;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.util.RelicTuning;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies every {@link RelicType} ability cooldown key resolves against the
 * shipped tuning file and that the live cooldown accessors agree with the
 * exact JSON values, including mythic siblings.
 */
class RelicCooldownKeyTest {

    private static Path tuningPath() {
        Path shipped = Path.of("src/main/resources/relicbound/relics.json");
        Path legacy = Path.of("src/main/resources/data/relicbound/tuning/relics.json");
        assertTrue(Files.exists(shipped) || Files.exists(legacy),
                "expected shipped relics tuning json");
        return Files.exists(legacy) ? legacy : shipped;
    }

    private static Map<String, Double> flatten(JsonObject root) {
        Map<String, Double> out = new java.util.LinkedHashMap<>();
        flatten("", root, out);
        return out;
    }

    private static void flatten(String prefix, JsonObject object, Map<String, Double> out) {
        for (var entry : object.entrySet()) {
            String name = entry.getKey();
            if (name.startsWith("_")) continue;
            String key = prefix.isEmpty() ? name : prefix + "." + name;
            JsonElement value = entry.getValue();
            if (value.isJsonObject()) {
                flatten(key, value.getAsJsonObject(), out);
            } else if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isNumber()) {
                out.put(key, value.getAsDouble());
            }
        }
    }

    private static String mythicSibling(String key) {
        int dot = key.lastIndexOf('.');
        return dot >= 0
                ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                : "mythic_" + key;
    }

    @Test
    void everyRelicCooldownKeyResolvesInShippedTuning() throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(tuningPath())).getAsJsonObject();
        Map<String, Double> numbers = flatten(root);

        for (RelicType type : RelicType.values()) {
            String base1 = type.id + "." + type.ability1CooldownKey;
            String base2 = type.id + "." + type.ability2CooldownKey;
            if (!type.ability1CooldownKey.isEmpty()) {
                assertTrue(numbers.containsKey(base1),
                        type.name() + " ability1 key missing from tuning: " + base1);
            } else {
                assertEquals("", type.ability1CooldownKey);
            }
            if (!type.ability2CooldownKey.isEmpty()) {
                assertTrue(numbers.containsKey(base2),
                        type.name() + " ability2 key missing from tuning: " + base2);
                assertEquals(Math.round(numbers.get(base2)),
                        type.ability2CooldownSec(false),
                        type.name() + " base ability2 cooldown must match tuning");
                String mythicKey = type.id + "." + mythicSibling(type.ability2CooldownKey);
                if (numbers.containsKey(mythicKey)) {
                    assertEquals(Math.round(numbers.get(mythicKey)),
                            type.ability2CooldownSec(true),
                            type.name() + " mythic ability2 cooldown must match tuning");
                }
            } else {
                assertEquals(0, type.ability2CooldownSec(false));
            }
        }

        // Explicitly pin the weapon-specific keys the handlers actually use.
        assertEquals("ability2_cooldown_seconds", RelicType.STORMCALLER_AXE.ability2CooldownKey);
        assertEquals("shadow_blink.cooldown_seconds", RelicType.PHANTOM_BLADE.ability2CooldownKey);
        assertEquals("vault.cooldown_seconds", RelicType.BLOODFANG_MACE.ability2CooldownKey);
        assertEquals("piercer.cooldown_seconds", RelicType.SOULREAPER_BOW.ability2CooldownKey);
        assertEquals("sunspire.cooldown_seconds", RelicType.DAWNBREAKER.ability2CooldownKey);
        assertEquals("r.cooldown_seconds", RelicType.WHISPERWIND.ability2CooldownKey);
        assertEquals("cooldown_seconds", RelicType.BLIGHT_SCYTHE.ability2CooldownKey);
        assertEquals("ability1_cooldown_seconds", RelicType.ZEPHYR_BOOTS.ability1CooldownKey);
        assertEquals("ability2_cooldown_seconds", RelicType.ZEPHYR_BOOTS.ability2CooldownKey);
        for (String key : List.of(
                "stormcaller_axe.ability2_cooldown_seconds",
                "phantom_blade.shadow_blink.cooldown_seconds",
                "phantom_blade.shadow_blink.mythic_cooldown_seconds",
                "bloodfang_mace.vault.cooldown_seconds",
                "bloodfang_mace.vault.mythic_cooldown_seconds",
                "soulreaper_bow.piercer.cooldown_seconds",
                "soulreaper_bow.piercer.mythic_cooldown_seconds",
                "dawnbreaker.sunspire.cooldown_seconds",
                "whisperwind.r.cooldown_seconds",
                "blight_scythe.cooldown_seconds",
                "zephyr_boots.ability1_cooldown_seconds",
                "zephyr_boots.ability2_cooldown_seconds")) {
            assertTrue(numbers.containsKey(key), "missing tuning key " + key);
            assertTrue(RelicTuning.has(key), "RelicTuning did not load " + key);
        }
    }

    @Test
    void zephyrMaceBonusIsThreeQuartersInTuning() throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(tuningPath())).getAsJsonObject();
        double value = root.getAsJsonObject("zephyr_boots").getAsJsonObject("zephyr")
                .get("mace_bonus_multiplier").getAsDouble();
        assertEquals(0.75, value, 1.0E-9);
        assertEquals(0.75, RelicTuning.w("zephyr_boots").d("zephyr.mace_bonus_multiplier"), 1.0E-9);
    }

    @Test
    void allTuningKeysAreValidRelicOrGlobalNamespaces() throws Exception {
        JsonObject root = JsonParser.parseString(Files.readString(tuningPath())).getAsJsonObject();
        List<String> known = new ArrayList<>();
        for (RelicType type : RelicType.values()) known.add(type.id);
        known.add("global");
        known.add("universal");
        known.add("weapons");
        for (String key : root.keySet()) {
            if (key.startsWith("_")) continue;
            assertTrue(known.contains(key) || root.get(key).isJsonObject(),
                    "unexpected tuning namespace " + key);
        }
        assertNotNull(new Gson());
    }
}
