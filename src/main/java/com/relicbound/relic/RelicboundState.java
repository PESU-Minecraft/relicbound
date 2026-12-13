package com.relicbound.relic;
import com.relicbound.RelicboundMod;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.util.JsonSaveQueue;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

public class RelicboundState {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public long worldStartEpochMs = 0;
    public boolean relicsForceUnlocked = false;
    public Map<String, OwnerRecord> relicOwners = new HashMap<>();
    public Map<String, MythicRecord> mythicOwners = new HashMap<>();
    /** Instance UIDs of relics that were reclaimed and must never re-enter the pool. */
    public Set<String> reclaimedRelicUids = new HashSet<>();

    public static class MythicRecord {
        public String uuid;
        public String name;
        public String instanceUid;
        public long claimedEpochMs;
        public long lastSeenEpochMs;

        public MythicRecord() {}

        public MythicRecord(UUID uuid, String name, String instanceUid, long now) {
            this.uuid = uuid.toString();
            this.name = name;
            this.instanceUid = instanceUid;
            this.claimedEpochMs = now;
            this.lastSeenEpochMs = now;
        }
    }

    public static class OwnerRecord {
        public String uuid;
        public String name;
        public String instanceUid;
        public long claimedEpochMs;
        public long lastSeenEpochMs;

        public OwnerRecord() {}

        public OwnerRecord(UUID uuid, String name, long now) {
            this(uuid, name, "", now);
        }

        public OwnerRecord(UUID uuid, String name, String instanceUid, long now) {
            this.uuid = uuid.toString();
            this.name = name;
            this.instanceUid = instanceUid == null ? "" : instanceUid;
            this.claimedEpochMs = now;
            this.lastSeenEpochMs = now;
        }
    }

    /**
     * Server age in whole weeks: 1 for days 0-6, 2 for days 7-13, 3+ after that.
     * Used to scale event rewards as the server matures.
     */
    public int getServerWeek() {
        long start = worldStartEpochMs > 0 ? worldStartEpochMs : System.currentTimeMillis();
        long elapsedMs = Math.max(0, System.currentTimeMillis() - start);
        long days = elapsedMs / 86_400_000L;
        if (days < 7) return 1;
        if (days < 14) return 2;
        return 3;
    }

    public boolean areRelicsUnlocked(RelicboundConfig cfg) {
        if (relicsForceUnlocked) return true;
        // A zero/negative epoch means the world clock was never initialised
        // (corrupt or hand-edited state). Do not treat that as "unlocked since
        // 1970" — the grace period simply has not started yet.
        if (worldStartEpochMs <= 0) return false;
        long elapsedMs = System.currentTimeMillis() - worldStartEpochMs;
        return elapsedMs >= cfg.relicGracePeriodHours * 3600_000L;
    }

    public long remainingGraceMinutes(RelicboundConfig cfg) {
        if (worldStartEpochMs <= 0) {
            return Math.max(0, cfg.relicGracePeriodHours * 60L);
        }
        if (areRelicsUnlocked(cfg)) return 0;
        long target = worldStartEpochMs + cfg.relicGracePeriodHours * 3600_000L;
        return Math.max(0, (target - System.currentTimeMillis()) / 60_000L);
    }

    public List<RelicType> getUnclaimedRelics() {
        List<RelicType> list = new ArrayList<>();
        for (RelicType t : RelicType.values()) {
            // Architect's Scepter is strictly per-player, never server-unique.
            if (t == RelicType.ARCHITECT_SCEPTER) continue;
            if (!relicOwners.containsKey(t.id)) {
                list.add(t);
            }
        }
        return list;
    }

    public List<RelicType> getUnclaimedMythics() {
        List<RelicType> list = new ArrayList<>();
        for (RelicType t : RelicManager.MYTHIC_POOL) {
            if (!mythicOwners.containsKey(t.id)) {
                list.add(t);
            }
        }
        return list;
    }

    public static RelicboundState load(MinecraftServer server) {
        Path path = getPath(server);
        if (Files.exists(path)) {
            try {
                RelicboundState state = GSON.fromJson(Files.readString(path), RelicboundState.class);
                if (state != null) {
                    if (state.relicOwners == null) state.relicOwners = new HashMap<>();
                    if (state.mythicOwners == null) state.mythicOwners = new HashMap<>();
                    if (state.reclaimedRelicUids == null) state.reclaimedRelicUids = new HashSet<>();
                    if (state.worldStartEpochMs <= 0) {
                        state.worldStartEpochMs = System.currentTimeMillis();
                        state.saveNow(server);
                    }
                    return state;
                }
            } catch (Exception e) {
                RelicboundMod.LOGGER.error("Failed to load relicbound_state.json", e);
                backupCorruptState(path);
            }
        }
        RelicboundState fresh = new RelicboundState();
        fresh.worldStartEpochMs = System.currentTimeMillis();
        fresh.saveNow(server);
        return fresh;
    }

    /** Debounced, asynchronous save used by frequent runtime updates. */
    public void save(MinecraftServer server) {
        JsonSaveQueue.schedule(getPath(server), GSON.toJson(this));
    }

    /** Immediate atomic save for lifecycle boundaries and explicit admin actions. */
    public void saveNow(MinecraftServer server) {
        JsonSaveQueue.writeNow(getPath(server), GSON.toJson(this));
    }

    private static void backupCorruptState(Path path) {
        try {
            if (!Files.exists(path)) return;
            Path backup = path.resolveSibling(path.getFileName() + ".bak");
            Files.copy(path, backup, StandardCopyOption.REPLACE_EXISTING);
            RelicboundMod.LOGGER.warn("Backed up unreadable relicbound_state.json to {}", backup);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("Failed to back up unreadable relicbound_state.json", e);
        }
    }

    private static Path getPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("relicbound_state.json");
    }
}
