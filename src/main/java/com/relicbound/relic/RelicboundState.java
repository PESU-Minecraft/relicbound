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

    /** Players who have already received the first-join onboarding card. */
    public Set<UUID> welcomedPlayers = new HashSet<>();
    /** Lifetime boss kills credited to each player. */
    public Map<UUID, Integer> bossKills = new HashMap<>();
    /** Lifetime boss MVP awards credited to each player. */
    public Map<UUID, Integer> bossMvps = new HashMap<>();
    /** Last known display name for leaderboard / Discord rendering. */
    public Map<UUID, String> playerNames = new HashMap<>();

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

    /** Repairs null collections and null entries from hand-edited or older state files. */
    public void sanitize() {
        if (relicOwners == null) relicOwners = new HashMap<>();
        if (mythicOwners == null) mythicOwners = new HashMap<>();
        if (reclaimedRelicUids == null) reclaimedRelicUids = new HashSet<>();
        if (welcomedPlayers == null) welcomedPlayers = new HashSet<>();
        if (bossKills == null) bossKills = new HashMap<>();
        if (bossMvps == null) bossMvps = new HashMap<>();
        if (playerNames == null) playerNames = new HashMap<>();

        relicOwners.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        mythicOwners.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        bossKills.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        bossMvps.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        playerNames.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null);
        reclaimedRelicUids.removeIf(Objects::isNull);
        welcomedPlayers.removeIf(Objects::isNull);
    }

    /** Marks a player welcomed; returns true only the first time they join. */
    public synchronized boolean markWelcomedIfNew(UUID uuid, String name) {
        if (uuid == null) return false;
        sanitize();
        rememberName(uuid, name);
        return welcomedPlayers.add(uuid);
    }

    /** Credits one boss kill (and remembers the player's display name). */
    public synchronized void recordBossKill(UUID uuid, String name) {
        if (uuid == null) return;
        sanitize();
        rememberName(uuid, name);
        bossKills.merge(uuid, 1, Integer::sum);
    }

    /** Credits one boss MVP award (and remembers the player's display name). */
    public synchronized void recordBossMvp(UUID uuid, String name) {
        if (uuid == null) return;
        sanitize();
        rememberName(uuid, name);
        bossMvps.merge(uuid, 1, Integer::sum);
    }

    /** Records an absolute leaderboard tally for one player. */
    public synchronized void recordLeaderboardEntries(UUID uuid, String name, int kills, int mvps) {
        if (uuid == null) return;
        sanitize();
        rememberName(uuid, name);
        bossKills.put(uuid, Math.max(0, kills));
        bossMvps.put(uuid, Math.max(0, mvps));
    }

    /** Replaces the persisted boss leaderboard kill/MVP maps. */
    public synchronized void recordLeaderboardEntries(Map<UUID, Integer> kills,
                                                      Map<UUID, Integer> mvps) {
        recordLeaderboardEntries(kills, mvps, null);
    }

    /** Replaces the persisted boss leaderboard maps with the supplied entries. */
    public synchronized void recordLeaderboardEntries(Map<UUID, Integer> kills,
                                                      Map<UUID, Integer> mvps,
                                                      Map<UUID, String> names) {
        sanitize();
        bossKills.clear();
        if (kills != null) {
            for (Map.Entry<UUID, Integer> e : kills.entrySet()) {
                if (e.getKey() != null) bossKills.put(e.getKey(), Math.max(0, e.getValue() == null ? 0 : e.getValue()));
            }
        }
        bossMvps.clear();
        if (mvps != null) {
            for (Map.Entry<UUID, Integer> e : mvps.entrySet()) {
                if (e.getKey() != null) bossMvps.put(e.getKey(), Math.max(0, e.getValue() == null ? 0 : e.getValue()));
            }
        }
        if (names != null) {
            for (Map.Entry<UUID, String> e : names.entrySet()) {
                if (e.getKey() != null) rememberName(e.getKey(), e.getValue());
            }
        }
    }

    /** Read-only snapshot of boss kills. */
    public synchronized Map<UUID, Integer> getBossKills() {
        sanitize();
        return Collections.unmodifiableMap(new LinkedHashMap<>(bossKills));
    }

    /** Read-only snapshot of boss MVP awards. */
    public synchronized Map<UUID, Integer> getBossMvps() {
        sanitize();
        return Collections.unmodifiableMap(new LinkedHashMap<>(bossMvps));
    }

    /** Read-only snapshot of remembered player names. */
    public synchronized Map<UUID, String> getPlayerNames() {
        sanitize();
        return Collections.unmodifiableMap(new LinkedHashMap<>(playerNames));
    }

    /** Last known display name for a UUID, falling back to the raw UUID. */
    public synchronized String displayName(UUID uuid) {
        if (uuid == null) return "Unknown";
        sanitize();
        String name = playerNames.get(uuid);
        return name == null || name.isBlank() ? uuid.toString() : name;
    }

    private void rememberName(UUID uuid, String name) {
        if (uuid != null && name != null && !name.isBlank()) {
            playerNames.put(uuid, name.trim());
        }
    }

    public static RelicboundState load(MinecraftServer server) {
        Path path = getPath(server);
        if (Files.exists(path)) {
            try {
                RelicboundState state = GSON.fromJson(Files.readString(path), RelicboundState.class);
                if (state != null) {
                    state.sanitize();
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
        if (server == null) return;
        sanitize();
        JsonSaveQueue.writeNowChecked(getPath(server), GSON.toJson(this));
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
