package com.relicbound.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * Client-only preferences stored in {@code config/relicbound-client.json}.
 * The HUD defaults to the historical bottom-right corner unless the player
 * chooses another corner (or "off") via {@code /relicbound hud <corner>}.
 */
public final class RelicboundClientConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "relicbound-client.json";

    public String hudCorner = "bottom_right";
    public int hudOffsetX = 0;
    public int hudOffsetY = 0;

    private static volatile RelicboundClientConfig instance;

    public static RelicboundClientConfig get() {
        RelicboundClientConfig current = instance;
        if (current != null) return current;
        synchronized (RelicboundClientConfig.class) {
            if (instance == null) {
                instance = load();
            }
            return instance;
        }
    }

    public static void reload() {
        synchronized (RelicboundClientConfig.class) {
            instance = load();
        }
    }

    public RelicHudLayout.Corner corner() {
        return RelicHudLayout.configuredCorner(hudCorner);
    }

    public static boolean setHudCorner(String raw) {
        RelicHudLayout.Corner parsed = RelicHudLayout.parseCorner(raw);
        if (parsed == null && !RelicHudLayout.isOff(raw)) {
            return false;
        }
        RelicboundClientConfig cfg = get();
        cfg.hudCorner = RelicHudLayout.canonicalName(parsed);
        save(cfg);
        return true;
    }

    public static boolean setHudOffset(int x, int y) {
        RelicboundClientConfig cfg = get();
        cfg.hudOffsetX = clampOffset(x);
        cfg.hudOffsetY = clampOffset(y);
        save(cfg);
        return true;
    }

    public static Path configPath() {
        return FabricLoader.getInstance().getConfigDir().resolve(FILE_NAME);
    }

    private static RelicboundClientConfig load() {
        RelicboundClientConfig cfg = new RelicboundClientConfig();
        Path path = configPath();
        if (Files.isRegularFile(path)) {
            try {
                RelicboundClientConfig loaded = GSON.fromJson(
                        Files.readString(path), RelicboundClientConfig.class);
                if (loaded != null) cfg = loaded;
            } catch (Exception ignored) {
                // A malformed client config must never block game startup.
            }
        } else {
            save(cfg);
        }
        cfg.sanitize();
        return cfg;
    }

    private void sanitize() {
        hudCorner = RelicHudLayout.canonicalName(RelicHudLayout.configuredCorner(hudCorner));
        hudOffsetX = clampOffset(hudOffsetX);
        hudOffsetY = clampOffset(hudOffsetY);
    }

    private static int clampOffset(int value) {
        return Math.max(-1000, Math.min(1000, value));
    }

    private static void save(RelicboundClientConfig cfg) {
        Path path = configPath();
        try {
            Files.createDirectories(path.getParent());
            Path tmp = path.resolveSibling(FILE_NAME + ".tmp");
            Files.writeString(tmp, GSON.toJson(cfg));
            try {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ignored) {
            // Keep the in-memory setting if the config directory is read-only.
        }
    }
}
