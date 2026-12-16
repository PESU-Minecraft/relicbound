package com.relicbound.util;

import com.relicbound.RelicboundMod;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Best-effort outgoing Discord webhook for Relicbound world events.
 *
 * <p>This is deliberately opt-in and silent by default: no network traffic
 * happens unless {@code discordEventWebhookEnabled} is true and
 * {@code discordEventWebhookUrl} is an {@code https://} URL. Requests run on a
 * daemon thread through {@link HttpClient#sendAsync} and every failure is
 * swallowed so a slow or unreachable Discord endpoint can never stall server
 * ticks or startup.</p>
 */
public final class DiscordEventWebhook {
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .executor(runnable -> {
                Thread thread = new Thread(runnable, "relicbound-discord-webhook");
                thread.setDaemon(true);
                thread.start();
            })
            .build();

    private DiscordEventWebhook() {
    }

    /** True only when explicitly enabled AND a non-blank https webhook URL is configured. */
    public static boolean isActive() {
        try {
            if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.discordEventWebhookEnabled) {
                return false;
            }
            String url = RelicboundMod.CONFIG.discordEventWebhookUrl;
            return url != null && url.trim().startsWith("https://");
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void postBossWarning(String bossName, int minutesUntil) {
        postMessage("**Boss incoming:** " + safe(bossName) + " spawns in "
                + Math.max(0, minutesUntil) + " minute(s)!");
    }

    public static void postBossSpawn(String bossName, int x, int y, int z) {
        postMessage("**Boss spawned:** " + safe(bossName) + " at (" + x + ", " + y + ", " + z + ")!");
    }

    public static void postBossDefeated(String bossName, String mvpName) {
        postMessage("**Boss defeated:** " + safe(bossName) + " — MVP: " + safe(mvpName) + "!");
    }

    private static volatile boolean lastBloodMoonWasMythic = false;

    public static void postBloodMoon(boolean started) {
        if (started) {
            boolean mythic = RelicboundMod.EVENTS != null
                    && RelicboundMod.EVENTS.getActiveEvent()
                    == com.relicbound.event.EventManager.EventKind.MYTHIC_BLOOD_MOON;
            lastBloodMoonWasMythic = mythic;
            postBloodMoon(started, mythic);
        } else {
            postBloodMoon(started, lastBloodMoonWasMythic);
            lastBloodMoonWasMythic = false;
        }
    }

    public static void postBloodMoon(boolean started, boolean mythic) {
        if (mythic) {
            postMythicBloodMoon(started);
            return;
        }
        postMessage(started
                ? "**Blood Moon** has risen! Hostile mobs are enraged and drop double loot."
                : "**Blood Moon** has ended. The night is calm again.");
    }

    public static void postMythicBloodMoon(boolean started) {
        postMessage(started
                ? "**MYTHIC BLOOD MOON** has risen! Mobs are hyper-enraged (Strength II + Speed II) and loot rewards are boosted."
                : "**MYTHIC BLOOD MOON** has ended. The night is calm again.");
    }

    public static void postTournamentStart(String kind, String detail) {
        postMessage("**Tournament started:** " + safe(kind)
                + (detail == null || detail.isBlank() ? "" : " — " + detail));
    }

    public static void postTournamentWinner(String kind, String winnerName, String metric) {
        postMessage("**Tournament winner:** " + safe(winnerName) + " won " + safe(kind)
                + (metric == null || metric.isBlank() ? "" : " (" + metric + ")"));
    }

    public static void postMythicHolderChange(String relicName, String newHolderName, String reason) {
        postMessage("**Mythic holder change:** " + safe(newHolderName) + " now holds MYTHIC "
                + safe(relicName) + (reason == null || reason.isBlank() ? "" : " — " + reason));
    }

    /** Fire-and-forget webhook post. Never throws and never blocks the caller. */
    public static void postMessage(String content) {
        if (!isActive()) return;
        try {
            String json = buildPayloadJson(content);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(RelicboundMod.CONFIG.discordEventWebhookUrl.trim()))
                    .timeout(TIMEOUT)
                    .header("Content-Type", "application/json; charset=utf-8")
                    .header("User-Agent", "Relicbound/26.2")
                    .POST(HttpRequest.BodyPublishers.ofString(json, StandardCharsets.UTF_8))
                    .build();
            CLIENT.sendAsync(request, HttpResponse.BodyHandlers.discarding())
                    .whenComplete((response, error) -> {
                        try {
                            if (error != null) {
                                RelicboundMod.LOGGER.debug("[DiscordWebhook] Post failed: {}",
                                        error.getMessage());
                            } else if (response != null && response.statusCode() >= 300) {
                                RelicboundMod.LOGGER.debug("[DiscordWebhook] HTTP {}",
                                        response.statusCode());
                            }
                        } catch (Throwable ignored) {
                            // Never let logging/completion failures escape.
                        }
                    });
        } catch (Throwable ignored) {
            // Malformed URL, no executor, security manager, etc.: stay silent.
        }
    }

    /** Package-private JSON builder kept pure so JUnit can verify escaping. */
    static String buildPayloadJson(String content) {
        String safeContent = content == null ? "" : content;
        StringBuilder sb = new StringBuilder(safeContent.length() + 24);
        sb.append("{\"content\":\"");
        for (int i = 0; i < safeContent.length(); i++) {
            char c = safeContent.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append("\"}");
        return sb.toString();
    }

    private static String safe(String value) {
        return value == null || value.isBlank() ? "Unknown" : value.trim();
    }
}
