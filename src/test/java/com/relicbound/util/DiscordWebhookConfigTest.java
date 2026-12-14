package com.relicbound.util;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.event.EventManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pins the opt-in Discord event webhook defaults, payload escaping and the
 * pure boss-phase threshold helper. No network calls or Minecraft server are
 * created.
 */
class DiscordWebhookConfigTest {
    @TempDir
    Path tempDir;

    /**
     * RelicboundConfig resolves its config path through FabricLoader during
     * class init. Plain JUnit has no running loader, so give the lightweight
     * loader singleton a temporary config directory before touching it.
     */
    @BeforeEach
    void prepareConfigDirectory() throws Exception {
        Class<?> impl = Class.forName("net.fabricmc.loader.impl.FabricLoaderImpl");
        Object loader = impl.getField("INSTANCE").get(null);
        Field configDir = impl.getDeclaredField("configDir");
        configDir.setAccessible(true);
        if (configDir.get(loader) == null) {
            configDir.set(loader, tempDir);
        }
    }

    @Test
    void configDefaultsDisableAndBlankTheDiscordWebhook() {
        RelicboundConfig config = new RelicboundConfig();
        assertFalse(config.discordEventWebhookEnabled,
                "the event webhook must be strictly opt-in");
        assertNotNull(config.discordEventWebhookUrl,
                "the webhook URL must default to an empty string, never null");
        assertTrue(config.discordEventWebhookUrl.isBlank(),
                "the webhook URL must default to blank");
    }

    @Test
    void webhookIsInactiveByDefault() {
        assertFalse(DiscordEventWebhook.isActive(),
                "DiscordEventWebhook must perform no network traffic by default");
        // Every helper must be a silent no-op while disabled.
        DiscordEventWebhook.postBossDefeated("MYTHIC BOSS", "Tester");
        DiscordEventWebhook.postBloodMoon(true);
    }

    @Test
    void buildPayloadJsonEscapesQuotesNewlinesAndControlChars() {
        String content = "Boss \"Alpha\"\\line1\nline2\r\t\u0001 end";
        String json = DiscordEventWebhook.buildPayloadJson(content);

        assertFalse(json.contains("\n"), "raw newline must be escaped");
        assertFalse(json.contains("\r"), "raw carriage return must be escaped");
        assertTrue(json.contains("\\\""), "quotes must be escaped");
        assertTrue(json.contains("\\n"), "newlines must be escaped");
        assertTrue(json.contains("\\u0001"), "control chars must be escaped");

        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
        assertTrue(parsed.has("content"));
        assertEquals(content, parsed.get("content").getAsString(),
                "valid JSON must round-trip the exact content string");
    }

    @Test
    void buildPayloadJsonHandlesNullAsEmptyContent() {
        String json = DiscordEventWebhook.buildPayloadJson(null);
        JsonObject parsed = JsonParser.parseString(json).getAsJsonObject();
        assertEquals("", parsed.get("content").getAsString());
    }

    @Test
    void shippedServerConfigKeepsWebhookInactiveAndWhitelistPinned() throws Exception {
        Path configPath = Path.of("server/config/relicbound.json");
        JsonObject config = JsonParser.parseString(Files.readString(configPath)).getAsJsonObject();
        assertFalse(config.get("discordEventWebhookEnabled").getAsBoolean(),
                "shipped config must keep the Discord webhook disabled");
        assertEquals("", config.get("discordEventWebhookUrl").getAsString(),
                "shipped config must keep the Discord webhook URL blank");
        assertFalse(config.get("strictWhitelistMode").getAsBoolean(),
                "strictWhitelistMode must stay false");
        assertTrue(config.get("requireCoreJarIntegrity").getAsBoolean(),
                "requireCoreJarIntegrity must stay true");
        assertEquals(78, config.getAsJsonArray("allowedJarHashes").size(),
                "allowedJarHashes must stay 1-to-1 with the 78-mod client allowlist");
        assertEquals(78, Files.readAllLines(Path.of("server/client-allowlist-sha256.tsv")).stream()
                .filter(line -> !line.isBlank() && !line.startsWith("#")).count(),
                "client allowlist must have exactly 78 rows");
        assertEquals(158, config.getAsJsonArray("allowedModIds").size(),
                "allowedModIds must stay pinned at 158 entries");
    }

    @Test
    void shippedAndServerTuningFilesAreByteIdentical() throws Exception {
        byte[] shipped = Files.readAllBytes(Path.of("src/main/resources/relicbound/relics.json"));
        byte[] server = Files.readAllBytes(Path.of("server/config/relicbound/relics.json"));
        assertTrue(java.util.Arrays.equals(shipped, server),
                "shipped and server relics.json must stay byte-identical");
    }

    @Test
    void bossPhaseThresholdsMapToExactPhases() {
        assertEquals(0, EventManager.bossPhaseForHealthFraction(1.00));
        assertEquals(0, EventManager.bossPhaseForHealthFraction(0.51));
        assertEquals(1, EventManager.bossPhaseForHealthFraction(0.50));
        assertEquals(1, EventManager.bossPhaseForHealthFraction(0.49));
        assertEquals(1, EventManager.bossPhaseForHealthFraction(0.26));
        assertEquals(2, EventManager.bossPhaseForHealthFraction(0.25));
        assertEquals(2, EventManager.bossPhaseForHealthFraction(0.10));
        assertEquals(2, EventManager.bossPhaseForHealthFraction(0.00));
        assertEquals(0, EventManager.bossPhaseForHealthFraction(Double.NaN));
    }
}
