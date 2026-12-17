package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.relicbound.util.JsonSaveQueue;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Duel ratings, win/loss records and recent match history.
 *
 * <p>Ratings are tracked per kit, so a player can be a sword specialist without
 * their crystal rating being dragged along. The store is persisted to
 * {@code world/data/relicbound_duel_stats.json} with the debounced save queue; the
 * server-stop hook calls {@link #saveNow(MinecraftServer)} for a final
 * synchronous write.</p>
 */
public class DuelStatsStore {
    public static final int DEFAULT_RATING = 1400;
    public static final int K_FACTOR = 32;

    // Config is copied in on server start. Pure model methods must never touch
    // RelicboundMod (its static RELICS field needs Minecraft bootstrap).
    private static volatile int defaultRating = DEFAULT_RATING;
    private static volatile int kFactor = K_FACTOR;

    public static void configure(int rating, int k) {
        defaultRating = Math.max(100, Math.min(4000, rating));
        kFactor = Math.max(1, Math.min(200, k));
    }

    private static int configuredDefaultRating() {
        return defaultRating;
    }

    private static int configuredKFactor() {
        return kFactor;
    }

    /** Keeps the recent-match list bounded so the JSON cannot grow forever. */
    public static final int MAX_RECENT_MATCHES = 25;

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String FILE_NAME = "relicbound_duel_stats.json";

    private final Map<UUID, PlayerStats> players = new LinkedHashMap<>();
    private transient boolean dirty = false;

    // ------------------------------------------------------------------
    // Data model
    // ------------------------------------------------------------------

    /** One completed duel as shown in the player's match history. */
    public record MatchRecord(
            String opponentName,
            String kitId,
            boolean won,
            boolean rated,
            int eloDelta,
            long timestampMs,
            int durationSec,
            double winnerHp) {
    }

    /** Lifetime statistics plus global and per-kit ratings for one player. */
    public static class PlayerStats {
        public UUID uuid;
        public String name;
        public int wins;
        public int losses;
        public int currentStreak;
        public int bestStreak;
        public boolean requestsEnabled = true;
        /** Global Elo across every kit; kept alongside per-kit ratings. */
        public int rating = configuredDefaultRating();
        public Map<String, Integer> ratings = new LinkedHashMap<>();
        /** Completed matches per kit, used for placement badges. */
        public Map<String, Integer> kitMatches = new LinkedHashMap<>();
        public List<MatchRecord> recentMatches = new ArrayList<>();

        public PlayerStats() {
        }

        public PlayerStats(UUID uuid, String name, int wins, int losses, int currentStreak,
                           int bestStreak, boolean requestsEnabled,
                           Map<String, Integer> ratings, List<MatchRecord> recentMatches) {
            this.uuid = uuid;
            this.name = name;
            this.wins = wins;
            this.losses = losses;
            this.currentStreak = currentStreak;
            this.bestStreak = bestStreak;
            this.requestsEnabled = requestsEnabled;
            this.rating = configuredDefaultRating();
            this.ratings = ratings == null ? new LinkedHashMap<>() : ratings;
            this.kitMatches = new LinkedHashMap<>();
            this.recentMatches = recentMatches == null ? new ArrayList<>() : recentMatches;
        }

        public int totalMatches() {
            return wins + losses;
        }
    }

    private static final class StatsFile {
        int version = 1;
        List<PlayerStats> players = new ArrayList<>();
    }

    // ------------------------------------------------------------------
    // Persistence
    // ------------------------------------------------------------------

    public synchronized void load(MinecraftServer server) {
        players.clear();
        dirty = false;
        Path file = path(server);
        if (!Files.exists(file)) return;
        try {
            StatsFile loaded = GSON.fromJson(Files.readString(file), StatsFile.class);
            if (loaded == null || loaded.players == null) return;
            boolean migrated = false;
            for (PlayerStats stats : loaded.players) {
                if (stats == null || stats.uuid == null) continue;
                migrated |= sanitize(stats);
                players.put(stats.uuid, stats);
            }
            if (migrated) dirty = true;
            RelicboundMod.LOGGER.info("[Duel] Loaded {} player stats record(s)", players.size());
        } catch (Exception e) {
            RelicboundMod.LOGGER.error("[Duel] Failed to read duel stats from {}", file, e);
            backupCorrupt(file);
        }
    }

    public synchronized boolean isDirty() {
        return dirty;
    }

    public synchronized void save(MinecraftServer server) {
        JsonSaveQueue.schedule(path(server), GSON.toJson(snapshotFile()));
        dirty = false;
    }

    /** Final synchronous write used on SERVER_STOPPING. */
    public synchronized void saveNow(MinecraftServer server) {
        if (!JsonSaveQueue.writeNowChecked(path(server), GSON.toJson(snapshotFile()))) {
            RelicboundMod.LOGGER.error("[Duel] Could not write duel stats to {}", path(server));
        } else {
            dirty = false;
        }
    }

    private StatsFile snapshotFile() {
        StatsFile data = new StatsFile();
        data.players = new ArrayList<>(players.values());
        return data;
    }

    private static Path path(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve(FILE_NAME);
    }

    private static void backupCorrupt(Path file) {
        try {
            if (!Files.exists(file)) return;
            Files.copy(file, file.resolveSibling(file.getFileName() + ".bak"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Duel] Could not back up unreadable stats file {}", file, e);
        }
    }

    private static boolean sanitize(PlayerStats stats) {
        boolean changed = false;
        if (stats.name == null) { stats.name = ""; changed = true; }
        if (stats.wins < 0) { stats.wins = 0; changed = true; }
        if (stats.losses < 0) { stats.losses = 0; changed = true; }
        if (stats.currentStreak < 0) { stats.currentStreak = 0; changed = true; }
        if (stats.bestStreak < stats.currentStreak) {
            stats.bestStreak = stats.currentStreak;
            changed = true;
        }
        // Old JSON files predate the global rating field (Gson leaves it 0).
        if (stats.rating <= 0) {
            stats.rating = configuredDefaultRating();
            changed = true;
        } else if (stats.rating < 100) {
            stats.rating = 100;
            changed = true;
        }
        if (stats.ratings == null) { stats.ratings = new LinkedHashMap<>(); changed = true; }
        if (stats.kitMatches == null) { stats.kitMatches = new LinkedHashMap<>(); changed = true; }
        if (stats.kitMatches.entrySet().removeIf(e -> e.getKey() == null || e.getValue() == null
                || e.getValue() < 0)) {
            changed = true;
        }
        if (stats.recentMatches == null) { stats.recentMatches = new ArrayList<>(); changed = true; }
        while (stats.recentMatches.size() > MAX_RECENT_MATCHES) {
            stats.recentMatches.remove(stats.recentMatches.size() - 1);
            changed = true;
        }
        return changed;
    }

    // ------------------------------------------------------------------
    // Player + rating access
    // ------------------------------------------------------------------

    public synchronized PlayerStats getOrCreate(UUID uuid, String name) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null) {
            if (uuid == null) return null;
            stats = new PlayerStats();
            stats.uuid = uuid;
            stats.name = name == null ? "" : name;
            players.put(uuid, stats);
            dirty = true;
            return stats;
        }
        if (name != null && !name.isBlank() && !name.equals(stats.name)) {
            stats.name = name;
            dirty = true;
        }
        return stats;
    }

    public synchronized PlayerStats getStats(UUID uuid) {
        return uuid == null ? null : players.get(uuid);
    }

    public synchronized int getRating(UUID uuid, String kitId) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null) return configuredDefaultRating();
        return stats.ratings.getOrDefault(normalizeKey(kitId), configuredDefaultRating());
    }

    public synchronized int getGlobalRating(UUID uuid) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null) return configuredDefaultRating();
        return stats.rating > 0 ? stats.rating : configuredDefaultRating();
    }

    public synchronized int getKitMatches(UUID uuid, String kitId) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null || stats.kitMatches == null) return 0;
        return stats.kitMatches.getOrDefault(normalizeKey(kitId), 0);
    }

    /** Returns the placement badge while under three matches in this kit. */
    public synchronized String placementBadge(UUID uuid, String kitId) {
        int played = getKitMatches(uuid, kitId);
        return played < 3 ? "Placement: " + played + "/3" : null;
    }

    public synchronized void setRating(UUID uuid, String kitId, int rating) {
        PlayerStats stats = getOrCreate(uuid, "");
        if (stats == null) return;
        stats.ratings.put(normalizeKey(kitId), Math.max(100, rating));
        dirty = true;
    }

    /** Convenience overload used by match code that already has the player's name. */
    public synchronized void setRating(MinecraftServer server, UUID uuid, String name,
                                       String kitId, int rating) {
        PlayerStats stats = getOrCreate(uuid, name);
        if (stats == null) return;
        stats.ratings.put(normalizeKey(kitId), Math.max(0, rating));
        dirty = true;
        save(server);
    }

    /** Resets one kit rating, or every kit rating when {@code kitId} is "all". */
    public synchronized void resetRating(UUID uuid, String kitId) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null) return;
        if ("all".equalsIgnoreCase(kitId)) {
            stats.ratings.clear();
            stats.kitMatches.clear();
            stats.rating = configuredDefaultRating();
        } else {
            String key = normalizeKey(kitId);
            stats.ratings.remove(key);
            stats.kitMatches.remove(key);
        }
        dirty = true;
    }

    /**
     * Clears lifetime win/loss, streaks and match history. Per-kit ratings are
     * intentionally kept; use {@link #resetRating(UUID, String)} for those.
     */
    public synchronized void resetStats(UUID uuid) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        if (stats == null) return;
        stats.wins = 0;
        stats.losses = 0;
        stats.currentStreak = 0;
        stats.bestStreak = 0;
        stats.recentMatches.clear();
        dirty = true;
    }

    // ------------------------------------------------------------------
    // Match recording
    // ------------------------------------------------------------------

    /**
     * Pure scoring core: applies the result to two stats objects and returns
     * {@code {winnerDelta, loserDelta}}. The loser's rating is floored at 100,
     * so a very large upset can produce a smaller loss than the winner's gain.
     */
    public int[] recordMatch(PlayerStats winner, PlayerStats loser, String kitId,
                             boolean rated, long timestampMs, int durationSec, double winnerHp) {
        if (winner == null || loser == null) return new int[]{0, 0};
        sanitize(winner);
        sanitize(loser);
        String key = normalizeKey(kitId);

        int winnerDelta = 0;
        int loserDelta = 0;
        if (rated) {
            int fallback = configuredDefaultRating();
            int winnerRating = winner.ratings.getOrDefault(key, fallback);
            int loserRating = loser.ratings.getOrDefault(key, fallback);
            winnerDelta = computeEloDelta(winnerRating, loserRating, configuredKFactor());
            int newLoserRating = Math.max(100, loserRating - winnerDelta);
            loserDelta = newLoserRating - loserRating;
            winner.ratings.put(key, winnerRating + winnerDelta);
            loser.ratings.put(key, newLoserRating);

            // Keep the global rating in lockstep using the same result.
            int winnerGlobal = winner.rating > 0 ? winner.rating : fallback;
            int loserGlobal = loser.rating > 0 ? loser.rating : fallback;
            int globalWinnerDelta = computeEloDelta(winnerGlobal, loserGlobal,
                    configuredKFactor());
            int newLoserGlobal = Math.max(100, loserGlobal - globalWinnerDelta);
            winner.rating = winnerGlobal + globalWinnerDelta;
            loser.rating = newLoserGlobal;
        }
        winner.kitMatches.merge(key, 1, Integer::sum);
        loser.kitMatches.merge(key, 1, Integer::sum);

        winner.wins++;
        winner.currentStreak++;
        winner.bestStreak = Math.max(winner.bestStreak, winner.currentStreak);
        loser.losses++;
        loser.currentStreak = 0;

        long at = timestampMs <= 0 ? System.currentTimeMillis() : timestampMs;
        winner.recentMatches.add(0, new MatchRecord(loser.name, key, true, rated,
                winnerDelta, at, durationSec, winnerHp));
        loser.recentMatches.add(0, new MatchRecord(winner.name, key, false, rated,
                loserDelta, at, durationSec, winnerHp));
        trim(winner.recentMatches);
        trim(loser.recentMatches);
        dirty = true;
        return new int[]{winnerDelta, loserDelta};
    }

    public synchronized int[] recordMatch(MinecraftServer server, PlayerStats winner,
                                          PlayerStats loser, String kitId, boolean rated,
                                          int durationSec, double winnerHp) {
        int[] deltas = recordMatch(winner, loser, kitId, rated,
                System.currentTimeMillis(), durationSec, winnerHp);
        save(server);
        return deltas;
    }

    /** Convenience overload for command/listener code that only has identities. */
    public synchronized int[] recordMatch(MinecraftServer server,
                                          UUID winnerId, String winnerName,
                                          UUID loserId, String loserName,
                                          String kitId, boolean rated,
                                          int durationSec, double winnerHp) {
        PlayerStats winner = getOrCreate(winnerId, winnerName);
        PlayerStats loser = getOrCreate(loserId, loserName);
        return recordMatch(server, winner, loser, kitId, rated, durationSec, winnerHp);
    }

    private static void trim(List<MatchRecord> matches) {
        while (matches.size() > MAX_RECENT_MATCHES) {
            matches.remove(matches.size() - 1);
        }
    }

    // ------------------------------------------------------------------
    // Preferences
    // ------------------------------------------------------------------

    public synchronized boolean toggleRequests(UUID uuid) {
        PlayerStats stats = getOrCreate(uuid, "");
        if (stats == null) return false;
        stats.requestsEnabled = !stats.requestsEnabled;
        dirty = true;
        return stats.requestsEnabled;
    }

    /** Unknown players default to accepting requests. */
    public synchronized boolean acceptsRequests(UUID uuid) {
        PlayerStats stats = uuid == null ? null : players.get(uuid);
        return stats == null || stats.requestsEnabled;
    }

    // ------------------------------------------------------------------
    // Leaderboards
    // ------------------------------------------------------------------

    public synchronized List<PlayerStats> topByRating(String kitId, int limit) {
        String key = normalizeKey(kitId);
        Comparator<PlayerStats> byRating = Comparator
                .comparingInt((PlayerStats stats) ->
                        stats.ratings.getOrDefault(key, configuredDefaultRating()))
                .reversed();
        Comparator<PlayerStats> byWins = Comparator
                .comparingInt((PlayerStats stats) -> stats.wins)
                .reversed();
        return ranked(byRating
                        .thenComparing(byWins)
                        .thenComparing(stats -> stats.name == null ? "" : stats.name),
                limit);
    }

    public synchronized List<PlayerStats> topByWins(int limit) {
        return ranked(Comparator.comparingInt((PlayerStats stats) -> stats.wins).reversed()
                        .thenComparing(stats -> stats.name == null ? "" : stats.name),
                limit);
    }

    public synchronized List<PlayerStats> topByLosses(int limit) {
        return ranked(Comparator.comparingInt((PlayerStats stats) -> stats.losses).reversed()
                        .thenComparing(stats -> stats.name == null ? "" : stats.name),
                limit);
    }

    private List<PlayerStats> ranked(Comparator<PlayerStats> comparator, int limit) {
        if (limit <= 0) return List.of();
        return players.values().stream()
                .sorted(comparator)
                .limit(limit)
                .toList();
    }

    // ------------------------------------------------------------------
    // Elo
    // ------------------------------------------------------------------

    /**
     * Standard logistic Elo gain for the winner. A win is always worth at least
     * one point, even when the winner was overwhelmingly favoured.
     */
    public static int computeEloDelta(int winnerRating, int loserRating, int kFactor) {
        double expected = 1.0 / (1.0 + Math.pow(10.0,
                (loserRating - winnerRating) / 400.0));
        long delta = Math.round(kFactor * (1.0 - expected));
        return (int) Math.max(1L, delta);
    }

    private static String normalizeKey(String kitId) {
        if (kitId == null || kitId.isBlank()) return DuelKitRegistry.OWN_INVENTORY_ID;
        return DuelKit.normalizeId(kitId);
    }
}
