package com.relicbound.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RelicTuningReloadTest {
    @TempDir
    Path tempDir;

    @Test
    void appliesOverrideThenKeepsValuesOnBadJson() throws IOException {
        Path override = tempDir.resolve("relics.json");
        try {
            Files.writeString(override, """
                    {"phantom_blade":{"blink":{"target_range":15.0}}}
                    """);
            RelicTuning.ReloadResult applied = RelicTuning.reloadFrom(override);
            assertTrue(applied.ok(), applied.error());
            assertEquals(15.0, RelicTuning.w("phantom_blade").d("blink.target_range"));

            // A malformed edit must not partially apply or reset live values.
            Files.writeString(override, "{ this is not json");
            RelicTuning.ReloadResult rejected = RelicTuning.reloadFrom(override);
            assertFalse(rejected.ok());
            assertEquals(15.0, RelicTuning.w("phantom_blade").d("blink.target_range"));
        } finally {
            // Restore the shipped defaults for the rest of the test suite.
            RelicTuning.reloadFrom(null);
        }
        assertEquals(10.0, RelicTuning.w("phantom_blade").d("blink.target_range"));
    }
}
