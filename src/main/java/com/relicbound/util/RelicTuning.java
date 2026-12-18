package com.relicbound.util;

import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Data-driven weapon tuning for the Relicbound combat relics.
 *
 * <p>Load order:</p>
 * <ol>
 *   <li>the shipped resource default {@code /relicbound/relics.json};</li>
 *   <li>the server override {@code config/relicbound/relics.json} (optional).</li>
 * </ol>
 *
 * <p>The runtime override is reloaded by {@code /relics reload}. A malformed
 * override is rejected and the previously active values are kept, so a typo can
 * never brick combat mid-session. All accessors are typed and default to the
 * exact values the mod shipped with.</p>
 */
public final class RelicTuning {
    private static final Logger LOGGER = LoggerFactory.getLogger("relicbound-tuning");
    private static final String RESOURCE_PATH = "/relicbound/relics.json";
    private static final String RUNTIME_FILE = "relicbound/relics.json";

    private static volatile Map<String, Double> defaults = Map.of();
    private static volatile Map<String, Double> values = Map.of();
    private static volatile String lastError = "";

    static {
        Map<String, Double> loaded = loadResourceDefaults();
        defaults = loaded;
        values = loaded;
    }

    private RelicTuning() {
    }

    /** Called once from the mod initializer to load the shipped default + override. */
    public static void init() {
        ReloadResult result = reload();
        if (result.ok()) {
            LOGGER.info("Relic tuning loaded: {} values ({})", result.valueCount(), result.source());
        } else {
            LOGGER.error("Relic tuning failed to load, using shipped defaults: {}", result.error());
        }
    }

    /**
     * Re-reads the shipped resource default and overlays the runtime file.
     * On any parse/IO error the previous value map is kept untouched.
     */
    public static ReloadResult reload() {
        return reloadFrom(runtimeConfigPath());
    }

    /** Testable core: overlay one runtime file on the shipped defaults. */
    static synchronized ReloadResult reloadFrom(Path runtime) {
        Map<String, Double> resourceDefaults = loadResourceDefaults();
        if (!resourceDefaults.isEmpty()) {
            defaults = resourceDefaults;
        }
        Map<String, Double> merged = new LinkedHashMap<>(defaults);
        String source = "resource default";

        if (runtime != null && Files.exists(runtime)) {
            try {
                TuningData data = TuningData.parse(Files.readString(runtime, StandardCharsets.UTF_8));
                data.overlay(merged);
                source = runtime.toString();
            } catch (IOException | RuntimeException e) {
                lastError = "could not read " + runtime + ": " + e.getMessage();
                LOGGER.error("Rejected relic tuning override {}: {}", runtime, e.getMessage());
                return new ReloadResult(false, values.size(), runtime.toString(), lastError);
            }
        }

        // Final defence: even shipped/legacy maps get the loop-interval and
        // divisor floors before they become live tuning values.
        merged.replaceAll(TuningData::sanitize);

        if (merged.isEmpty()) {
            lastError = "no tuning values available (resource default missing?)";
            LOGGER.error(lastError);
            return new ReloadResult(false, values.size(), source, lastError);
        }

        values = Collections.unmodifiableMap(merged);
        lastError = "";
        return new ReloadResult(true, values.size(), source, "");
    }

    public static String lastError() {
        return lastError;
    }

    public static Path runtimeConfigPath() {
        try {
            return FabricLoader.getInstance().getConfigDir().resolve(RUNTIME_FILE);
        } catch (Throwable ignored) {
            // Unit tests (and non-Fabric tooling) have no initialized loader.
            return null;
        }
    }

    /** Typed, prefixed accessor for one weapon, e.g. {@code w("phantom_blade").d("blink.target_range")}. */
    public static View w(String weaponId) {
        return new View(weaponId + ".");
    }

    public static double d(String key) {
        Double value = values.get(key);
        if (value == null) value = defaults.get(key);
        if (value == null) {
            throw new IllegalArgumentException("missing relic tuning key: " + key);
        }
        return value;
    }

    public static int i(String key) {
        return (int) Math.round(d(key));
    }

    public static boolean b(String key) {
        return d(key) != 0.0;
    }

    public static boolean has(String key) {
        return values.containsKey(key) || defaults.containsKey(key);
    }

    /** Ability cooldown in seconds, with the mythic sibling when one is configured. */
    public static int abilityCooldown(String relicId, int abilitySlot, boolean mythic) {
        String base = relicId + ".ability" + abilitySlot + "_cooldown_seconds";
        if (mythic) {
            String mythicKey = relicId + ".mythic_ability" + abilitySlot + "_cooldown_seconds";
            if (has(mythicKey)) return i(mythicKey);
        }
        return has(base) ? i(base) : 0;
    }

    private static Map<String, Double> loadResourceDefaults() {
        try (InputStream in = RelicTuning.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in == null) {
                LOGGER.error("Missing shipped tuning resource {}", RESOURCE_PATH);
                return Map.of();
            }
            try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                TuningData data = TuningData.parse(readAll(reader));
                return Collections.unmodifiableMap(new LinkedHashMap<>(data.numbers()));
            }
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not parse shipped tuning resource {}: {}", RESOURCE_PATH, e.getMessage());
            return Map.of();
        }
    }

    private static String readAll(Reader reader) throws IOException {
        StringBuilder sb = new StringBuilder();
        char[] buffer = new char[4096];
        int read;
        while ((read = reader.read(buffer)) >= 0) {
            sb.append(buffer, 0, read);
        }
        return sb.toString();
    }

    public record ReloadResult(boolean ok, int valueCount, String source, String error) {
    }

    /** A weapon-scoped view that also understands {@code mythic_*} sibling keys. */
    public static final class View {
        private final String prefix;

        private View(String prefix) {
            this.prefix = prefix;
        }

        public double d(String key) {
            return RelicTuning.d(prefix + key);
        }

        /** Uses {@code mythic_<leaf>} when it exists, otherwise the base value. */
        public double d(String key, boolean mythic) {
            return RelicTuning.d(resolve(key, mythic));
        }

        public int i(String key) {
            return (int) Math.round(d(key));
        }

        public int i(String key, boolean mythic) {
            return (int) Math.round(d(key, mythic));
        }

        public boolean b(String key) {
            return d(key) != 0.0;
        }

        public boolean has(String key) {
            return RelicTuning.has(prefix + key);
        }

        private String resolve(String key, boolean mythic) {
            if (mythic) {
                int dot = key.lastIndexOf('.');
                String mythicKey = dot >= 0
                        ? key.substring(0, dot + 1) + "mythic_" + key.substring(dot + 1)
                        : "mythic_" + key;
                if (RelicTuning.has(prefix + mythicKey)) {
                    return prefix + mythicKey;
                }
            }
            return prefix + key;
        }
    }
}
