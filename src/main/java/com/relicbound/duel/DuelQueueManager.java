package com.relicbound.duel;

import com.relicbound.RelicboundMod;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Persistent queue configuration, matchmaking and clickable queue signs.
 *
 * <p>Queue definitions live in {@code config/relicbound/duel_queues.json};
 * sign locations live in {@code world/data/relicbound_duel_signs.json}. Queued
 * players are intentionally memory-only: a restart is treated as leaving every
 * queue.</p>
 */
public final class DuelQueueManager {

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final String DEFAULT_KIT = "sword";

    public static final class QueueConfig {
        public String name;
        public String displayName;
        public String kitId;
        public int teamSize = 1;
        public boolean rated;
        public int maxDifference = 100;
        public boolean enabled = true;

        public QueueConfig() {
        }

        QueueConfig(String name, String kitId, int teamSize, boolean rated, int maxDifference) {
            this.name = name;
            this.kitId = kitId;
            this.teamSize = teamSize;
            this.rated = rated;
            this.maxDifference = maxDifference;
            this.displayName = prettify(name);
        }
    }

    private static final class QueueFile {
        int version = 1;
        Map<String, QueueConfig> queues = new LinkedHashMap<>();
    }

    public static final class SignData {
        public String dimension;
        public int x;
        public int y;
        public int z;
        public String queueName;

        public SignData() {
        }

        SignData(String dimension, BlockPos pos, String queueName) {
            this.dimension = dimension;
            this.x = pos.getX();
            this.y = pos.getY();
            this.z = pos.getZ();
            this.queueName = queueName;
        }

        boolean matches(String dim, BlockPos pos) {
            return dimension.equals(dim) && x == pos.getX() && y == pos.getY() && z == pos.getZ();
        }
    }

    private static final class SignFile {
        int version = 1;
        List<SignData> signs = new ArrayList<>();
    }

    private final DuelManager manager;
    private final Map<String, QueueConfig> queues = new LinkedHashMap<>();
    private final Map<String, List<UUID>> waiting = new HashMap<>();
    private final List<SignData> signs = new ArrayList<>();
    private long lastSignRefresh;
    private boolean loaded;

    public DuelQueueManager(DuelManager manager) {
        this.manager = manager;
    }

    // ------------------------------------------------------------------
    // Persistence / defaults
    // ------------------------------------------------------------------

    public void load(MinecraftServer server) {
        queues.clear();
        waiting.clear();
        signs.clear();
        Path queuePath = queuePath();
        boolean first = !Files.exists(queuePath);
        if (!first) {
            try {
                QueueFile file = GSON.fromJson(Files.readString(queuePath), QueueFile.class);
                if (file != null && file.queues != null) queues.putAll(file.queues);
            } catch (Exception e) {
                RelicboundMod.LOGGER.warn("[Duel] Failed to read duel_queues.json; using defaults", e);
                backup(queuePath);
            }
        }
        if (queues.isEmpty()) {
            seedDefaults();
            saveQueues();
        }
        for (QueueConfig config : queues.values()) {
            config.name = normalizeName(config.name);
            if (config.displayName == null || config.displayName.isBlank()) {
                config.displayName = prettify(config.name);
            }
            if (config.kitId == null || config.kitId.isBlank()) config.kitId = DEFAULT_KIT;
            config.teamSize = Math.max(1, Math.min(8, config.teamSize));
            config.maxDifference = Math.max(0, Math.min(1000, config.maxDifference));
        }
        loadSigns(server);
        loaded = true;
    }

    public void save(MinecraftServer server) {
        saveQueues();
        saveSigns(server);
    }

    private void seedDefaults() {
        seed("unranked_sword", "sword", 1, false);
        seed("ranked_sword", "sword", 1, true);
        seed("unranked_nethpot", "nethpot", 1, false);
        seed("ranked_nethpot", "nethpot", 1, true);
        seed("unranked_axe", "axe", 1, false);
        seed("unranked_uhc", "uhc", 1, false);
        seed("unranked_mace", "mace", 1, false);
        seed("unranked_crystal", "crystal", 1, false);
        seed("unranked_sumo", "sumo", 1, false);
        seed("unranked_relics", "relics", 1, false);
        seed("unranked_own", DuelKitRegistry.OWN_INVENTORY_ID, 1, false);
        seed("2v2_sword", "sword", 2, false);
        seed("2v2_nethpot", "nethpot", 2, false);
    }

    private void seed(String name, String kitId, int teamSize, boolean rated) {
        queues.put(name, new QueueConfig(name, kitId, teamSize, rated, configuredMaxDifference()));
    }

    private static int configuredMaxDifference() {
        return RelicboundMod.CONFIG == null ? 100
                : Math.max(0, Math.min(1000, RelicboundMod.CONFIG.duelMaxEloDifference));
    }

    private void saveQueues() {
        Path path = queuePath();
        try {
            Files.createDirectories(path.getParent());
            QueueFile file = new QueueFile();
            file.queues = queues;
            Files.writeString(path, GSON.toJson(file));
        } catch (IOException e) {
            RelicboundMod.LOGGER.error("[Duel] Failed to save duel_queues.json", e);
        }
    }

    private void loadSigns(MinecraftServer server) {
        Path path = signPath(server);
        if (!Files.exists(path)) return;
        try {
            SignFile file = GSON.fromJson(Files.readString(path), SignFile.class);
            if (file != null && file.signs != null) signs.addAll(file.signs);
        } catch (Exception e) {
            RelicboundMod.LOGGER.warn("[Duel] Failed to read relicbound_duel_signs.json", e);
            backup(path);
        }
    }

    private void saveSigns(MinecraftServer server) {
        Path path = signPath(server);
        try {
            Files.createDirectories(path.getParent());
            SignFile file = new SignFile();
            file.signs = signs;
            Files.writeString(path, GSON.toJson(file));
        } catch (IOException e) {
            RelicboundMod.LOGGER.error("[Duel] Failed to save relicbound_duel_signs.json", e);
        }
    }

    private static Path queuePath() {
        return FabricLoader.getInstance().getConfigDir()
                .resolve("relicbound").resolve("duel_queues.json");
    }

    private static Path signPath(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve("data").resolve("relicbound_duel_signs.json");
    }

    private static void backup(Path path) {
        try {
            if (!Files.exists(path)) return;
            Files.copy(path, path.resolveSibling(path.getFileName() + ".bak"),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            RelicboundMod.LOGGER.warn("[Duel] Failed to back up {}", path.getFileName());
        }
    }

    // ------------------------------------------------------------------
    // Admin CRUD
    // ------------------------------------------------------------------

    public boolean createQueue(MinecraftServer server, String name, int betInfoIgnoredOrSize,
                               int size, String kitId) {
        String id = normalizeName(name);
        if (id.isEmpty()) return false;
        if (queues.containsKey(id)) return false;
        int teamSize = Math.max(1, Math.min(8, size));
        String resolvedKit = kitId == null || kitId.isBlank() ? DEFAULT_KIT : kitId.trim();
        if (!DuelKitRegistry.OWN_INVENTORY_ID.equals(resolvedKit)
                && manager.kits.getKit(resolvedKit) == null) {
            return false;
        }
        // betInfoIgnoredOrSize is accepted for command compatibility; the queue
        // itself never holds a wager stake (betting is a per-match GUI flow).
        queues.put(id, new QueueConfig(id, resolvedKit, teamSize, false, configuredMaxDifference()));
        saveQueues();
        return true;
    }

    public boolean deleteQueue(MinecraftServer server, String name) {
        String id = normalizeName(name);
        QueueConfig removed = queues.remove(id);
        if (removed == null) return false;
        waiting.remove(id);
        signs.removeIf(sign -> id.equals(sign.queueName));
        saveQueues();
        saveSigns(server);
        return true;
    }

    public boolean setQueueOptions(MinecraftServer server, String name, boolean rated, int maxDifference) {
        QueueConfig config = queues.get(normalizeName(name));
        if (config == null) return false;
        config.rated = rated;
        config.maxDifference = Math.max(0, Math.min(1000, maxDifference));
        saveQueues();
        return true;
    }

    private static String normalizeName(String name) {
        if (name == null) return "";
        return name.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_\\-]", "_");
    }

    private static String prettify(String name) {
        String[] parts = name.split("[_\\-]");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            if (part.isBlank()) continue;
            if (!out.isEmpty()) out.append(' ');
            out.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return out.isEmpty() ? name : out.toString();
    }

    // ------------------------------------------------------------------
    // Queue membership
    // ------------------------------------------------------------------

    public QueueConfig getQueue(String name) {
        return queues.get(normalizeName(name));
    }

    public List<QueueConfig> allQueues() {
        return new ArrayList<>(queues.values());
    }

    public int queuedCount(String name) {
        List<UUID> list = waiting.get(normalizeName(name));
        return list == null ? 0 : list.size();
    }

    public boolean isQueued(UUID playerId, String queueName) {
        List<UUID> list = waiting.get(normalizeName(queueName));
        return list != null && list.contains(playerId);
    }

    public boolean isQueuedAnywhere(UUID playerId) {
        for (List<UUID> list : waiting.values()) {
            if (list.contains(playerId)) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Party queue planning (pure, unit-testable)
    // ------------------------------------------------------------------

    static final String PARTY_NON_LEADER_MESSAGE =
            "[Queue] Only your party leader can queue the party.";

    /** Result of validating one party queue request before any mutation. */
    record PartyQueuePlan(boolean ok, String error, List<UUID> members) {
        static PartyQueuePlan reject(String error) {
            return new PartyQueuePlan(false, error, List.of());
        }

        static PartyQueuePlan enqueue(List<UUID> members) {
            return new PartyQueuePlan(true, null, List.copyOf(members));
        }
    }

    /**
     * Validates a party queue request without touching the queue roster.
     *
     * @param requester       the command sender (must be the party leader)
     * @param party           the caller's party
     * @param onlineMembers   party UUIDs that are online, leader first
     * @param teamSize        the target queue's team size
     * @param blockedMembers  online members that failed validation
     */
    static PartyQueuePlan planPartyQueue(UUID requester, DuelPartyManager.DuelParty party,
                                         List<UUID> onlineMembers, int teamSize,
                                         Set<UUID> blockedMembers) {
        if (party == null) return PartyQueuePlan.reject(PARTY_NON_LEADER_MESSAGE);
        if (!party.leader.equals(requester)) {
            return PartyQueuePlan.reject(PARTY_NON_LEADER_MESSAGE);
        }
        if (onlineMembers.size() > teamSize) {
            return PartyQueuePlan.reject("[Queue] Party size exceeds queue team size ("
                    + teamSize + ").");
        }
        if (blockedMembers != null && !blockedMembers.isEmpty()) {
            // Each blocked member already received a specific chat reason.
            return PartyQueuePlan.reject(null);
        }
        List<UUID> members = new ArrayList<>();
        for (UUID id : onlineMembers) {
            if (id != null && !members.contains(id)) members.add(id);
        }
        return PartyQueuePlan.enqueue(members);
    }

    /** Removes the members from every queue, then adds them to one queue. */
    static int enqueueAtomically(Map<String, List<UUID>> waiting, String queueName,
                                 List<UUID> members) {
        if (members == null || members.isEmpty()) return 0;
        for (List<UUID> list : waiting.values()) {
            list.removeAll(members);
        }
        List<UUID> queue = waiting.computeIfAbsent(queueName, ignored -> new ArrayList<>());
        int added = 0;
        for (UUID id : members) {
            if (!queue.contains(id)) {
                queue.add(id);
                added++;
            }
        }
        return added;
    }

    public boolean joinQueue(MinecraftServer server, ServerPlayer player, String queueName) {
        if (player == null) return false;
        if (player.isDeadOrDying()) {
            reject(player, "[Duel] You cannot queue while dead or dying.");
            return false;
        }
        QueueConfig config = queues.get(normalizeName(queueName));
        if (config == null || !config.enabled) {
            player.sendSystemMessage(Component.literal("[Duel] Unknown queue: " + queueName)
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        DuelPartyManager.DuelParty party = manager.parties.getParty(player.getUUID());
        if (config.teamSize > 1 && party != null) {
            // A team queue is owned by the party leader: one command queues the
            // whole online party atomically, or nothing at all.
            if (!party.leader.equals(player.getUUID())) {
                reject(player, PARTY_NON_LEADER_MESSAGE);
                return false;
            }
            return joinPartyQueue(server, player, config, party);
        }
        if (isQueuedAnywhere(player.getUUID())) {
            player.sendSystemMessage(Component.literal("[Duel] You are already in a queue.")
                    .withStyle(ChatFormatting.RED));
            return false;
        }
        if (!manager.canJoinQueue(player, config.kitId, config.teamSize)) {
            return false;
        }
        enqueueAtomically(waiting, config.name, List.of(player.getUUID()));
        player.sendSystemMessage(Component.literal("[Duel] Queued for " + config.displayName
                        + " (" + config.teamSize + "v" + config.teamSize + ")")
                .withStyle(ChatFormatting.GREEN));
        playSound(player, SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 1.5f);
        refreshSigns(server, true);
        return true;
    }

    /**
     * Queues every online party member, all-or-nothing.
     *
     * <p>Validation happens before any map mutation, so a single blocked
     * teammate leaves the queue roster completely untouched. Stale entries are
     * cleared in the same pass, which keeps a party in exactly one queue.</p>
     */
    private boolean joinPartyQueue(MinecraftServer server, ServerPlayer leader,
                                   QueueConfig config, DuelPartyManager.DuelParty party) {
        List<ServerPlayer> onlineMembers = onlinePartyMembers(server, party);
        Set<UUID> blocked = new LinkedHashSet<>();
        for (ServerPlayer member : onlineMembers) {
            if (!manager.canJoinQueue(member, config.kitId, config.teamSize)) {
                blocked.add(member.getUUID());
            }
        }
        List<UUID> onlineIds = onlineMembers.stream().map(ServerPlayer::getUUID).toList();
        PartyQueuePlan plan = planPartyQueue(leader.getUUID(), party, onlineIds,
                config.teamSize, blocked);
        if (!plan.ok()) {
            if (plan.error() != null) reject(leader, plan.error());
            return false;
        }
        if (plan.members().isEmpty()) return false;
        enqueueAtomically(waiting, config.name, plan.members());
        for (ServerPlayer member : onlineMembers) {
            boolean queuedByLeader = !member.getUUID().equals(leader.getUUID());
            member.sendSystemMessage(Component.literal((queuedByLeader
                            ? "[Duel] Your party leader queued you for "
                            : "[Duel] Queued your party for ")
                            + config.displayName
                            + " (" + config.teamSize + "v" + config.teamSize + ")")
                    .withStyle(ChatFormatting.GREEN));
            playSound(member, SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 1.5f);
        }
        refreshSigns(server, true);
        return true;
    }

    public boolean leaveQueue(MinecraftServer server, ServerPlayer player, String queueNameOrNull) {
        if (player == null) return false;
        String onlyQueue = queueNameOrNull == null ? null : normalizeName(queueNameOrNull);
        DuelPartyManager.DuelParty party = manager.parties.getParty(player.getUUID());
        boolean partyLeader = party != null && party.leader.equals(player.getUUID());
        if (party != null && !partyLeader) {
            // A non-leader must never peel only themselves out of a team queue,
            // which would strand the rest of the party as a partial team.
            boolean inTeamQueue = false;
            for (Map.Entry<String, List<UUID>> entry : waiting.entrySet()) {
                if (onlyQueue != null && !entry.getKey().equals(onlyQueue)) continue;
                QueueConfig config = queues.get(entry.getKey());
                if (config != null && config.teamSize > 1 && entry.getValue().contains(player.getUUID())) {
                    inTeamQueue = true;
                    break;
                }
            }
            if (inTeamQueue) {
                reject(player, "[Duel] Only your party leader can leave a team queue. "
                        + "Use /party leave to leave the party.");
                return false;
            }
        }
        Set<UUID> affected = new LinkedHashSet<>();
        for (Map.Entry<String, List<UUID>> entry : waiting.entrySet()) {
            if (onlyQueue != null && !entry.getKey().equals(onlyQueue)) continue;
            QueueConfig config = queues.get(entry.getKey());
            boolean teamQueue = config != null && config.teamSize > 1;
            if (partyLeader && teamQueue) {
                // Leaving a team queue is all-or-nothing for the party, so the
                // remaining members can never be matched as a partial team.
                affected.addAll(removeMembersAtomically(entry.getValue(), party.members));
            } else if (entry.getValue().remove(player.getUUID())) {
                affected.add(player.getUUID());
            }
        }
        if (affected.isEmpty()) return false;
        for (UUID id : affected) {
            ServerPlayer target = online(server, id);
            if (target == null) continue;
            target.sendSystemMessage(Component.literal(id.equals(player.getUUID())
                            ? "[Duel] Left the queue."
                            : "[Duel] Your party leader left the queue.")
                    .withStyle(ChatFormatting.YELLOW));
        }
        refreshSigns(server, true);
        return true;
    }

    /** Removes every listed member from one queue and returns who was queued. */
    static Set<UUID> removeMembersAtomically(List<UUID> queued, Collection<UUID> members) {
        Set<UUID> removed = new LinkedHashSet<>();
        if (queued == null || members == null) return removed;
        for (UUID id : members) {
            if (queued.remove(id)) removed.add(id);
        }
        return removed;
    }

    private static void reject(ServerPlayer player, String message) {
        if (message != null) {
            player.sendSystemMessage(Component.literal(message).withStyle(ChatFormatting.RED));
        }
    }

    /** Online party members in stable order, party leader first. */
    private static List<ServerPlayer> onlinePartyMembers(MinecraftServer server,
                                                         DuelPartyManager.DuelParty party) {
        List<ServerPlayer> members = new ArrayList<>();
        ServerPlayer leader = online(server, party.leader);
        if (leader != null) members.add(leader);
        for (UUID id : party.members) {
            if (id.equals(party.leader)) continue;
            ServerPlayer member = online(server, id);
            if (member != null) members.add(member);
        }
        return members;
    }

    public void removePlayer(MinecraftServer server, UUID playerId) {
        boolean removed = false;
        for (List<UUID> list : waiting.values()) {
            if (list.remove(playerId)) removed = true;
        }
        if (removed) refreshSigns(server, true);
    }

    public boolean hasQueuedPlayers() {
        for (List<UUID> list : waiting.values()) {
            if (list != null && !list.isEmpty()) return true;
        }
        return false;
    }

    // ------------------------------------------------------------------
    // Tick / matchmaking
    // ------------------------------------------------------------------

    public void tick(MinecraftServer server) {
        if (!loaded) return;
        long now = server.getTickCount();
        if (now % 20 == 0) {
            removeOffline(server);
            refreshSigns(server, false);
        }
        if (now % 20 == 10) {
            matchmake(server);
        }
    }

    private void removeOffline(MinecraftServer server) {
        for (List<UUID> list : waiting.values()) {
            list.removeIf(id -> server.getPlayerList().getPlayer(id) == null);
        }
        // A party is queued as a unit by its leader. If leadership vanished
        // while the rest stayed online, drop the orphans instead of letting
        // matchmaking field a partial team behind an offline leader.
        for (List<UUID> list : waiting.values()) {
            list.removeIf(id -> {
                DuelPartyManager.DuelParty party = manager.parties.getParty(id);
                if (party == null || party.size() <= 1 || party.leader.equals(id)) return false;
                return !isQueuedAnywhere(party.leader);
            });
        }
    }

    private void matchmake(MinecraftServer server) {
        for (QueueConfig config : new ArrayList<>(queues.values())) {
            if (!config.enabled) continue;
            List<UUID> list = waiting.get(config.name);
            if (list == null || list.isEmpty()) continue;
            if (config.teamSize <= 1) {
                matchmakeSolo(server, config, list);
            } else {
                matchmakeTeams(server, config, list);
            }
        }
    }

    private void matchmakeSolo(MinecraftServer server, QueueConfig config, List<UUID> list) {
        while (true) {
            ServerPlayer bestA = null;
            ServerPlayer bestB = null;
            int bestDiff = Integer.MAX_VALUE;
            for (int i = 0; i < list.size(); i++) {
                ServerPlayer a = online(server, list.get(i));
                if (a == null || !eligible(server, a, config)) continue;
                for (int j = i + 1; j < list.size(); j++) {
                    ServerPlayer b = online(server, list.get(j));
                    if (b == null || !eligible(server, b, config)) continue;
                    if (manager.areAllies(a.getUUID(), b.getUUID())) continue;
                    int diff = Math.abs(rating(a, config) - rating(b, config));
                    if (diff > config.maxDifference) continue;
                    if (diff < bestDiff) {
                        bestDiff = diff;
                        bestA = a;
                        bestB = b;
                    }
                }
            }
            if (bestA == null || bestB == null) return;
            if (startMatch(server, config, List.of(bestA), List.of(bestB))) {
                list.remove(bestA.getUUID());
                list.remove(bestB.getUUID());
            } else {
                // Arena unavailable: do not spin on the same pair every tick.
                return;
            }
        }
    }

    private void matchmakeTeams(MinecraftServer server, QueueConfig config, List<UUID> list) {
        int size = config.teamSize;
        List<List<ServerPlayer>> teams = new ArrayList<>();
        Set<UUID> used = new LinkedHashSet<>();
        for (UUID id : new ArrayList<>(list)) {
            if (used.contains(id)) continue;
            ServerPlayer leader = online(server, id);
            if (leader == null || !eligible(server, leader, config)) continue;
            DuelPartyManager.DuelParty leaderParty = manager.parties.getParty(id);
            List<ServerPlayer> partyMembers = leaderParty == null
                    ? List.of() : onlinePartyMembers(server, leaderParty);
            if (leaderParty != null && leaderParty.size() > 1) {
                // Only the leader's entry may form the team, and only when the
                // whole online party is queued; never field a partial party.
                if (!leaderParty.leader.equals(id)) continue;
                if (partyMembers.size() > size) continue;
                boolean complete = true;
                for (ServerPlayer member : partyMembers) {
                    if (!list.contains(member.getUUID())) {
                        complete = false;
                        break;
                    }
                }
                if (!complete) continue;
            }
            List<ServerPlayer> team = new ArrayList<>();
            team.add(leader);
            used.add(id);
            // Prefer real party members, then fill with solo queuers.
            for (UUID otherId : new ArrayList<>(list)) {
                if (team.size() >= size) break;
                if (used.contains(otherId)) continue;
                ServerPlayer other = online(server, otherId);
                if (other == null || !eligible(server, other, config)) continue;
                if (leaderParty == null || !leaderParty.members.contains(other.getUUID())) continue;
                team.add(other);
                used.add(otherId);
            }
            for (UUID otherId : new ArrayList<>(list)) {
                if (team.size() >= size) break;
                if (used.contains(otherId)) continue;
                ServerPlayer other = online(server, otherId);
                if (other == null || !eligible(server, other, config)) continue;
                DuelPartyManager.DuelParty party = manager.parties.getParty(other.getUUID());
                boolean solo = party == null || party.size() <= 1;
                if (!solo && !manager.parties.areTeammates(leader.getUUID(), other.getUUID())) continue;
                team.add(other);
                used.add(otherId);
            }
            if (team.size() == size) teams.add(team);
        }
        for (int i = 0; i + 1 < teams.size(); i += 2) {
            List<ServerPlayer> a = teams.get(i);
            List<ServerPlayer> b = teams.get(i + 1);
            if (startMatch(server, config, a, b)) {
                list.removeAll(a.stream().map(ServerPlayer::getUUID).toList());
                list.removeAll(b.stream().map(ServerPlayer::getUUID).toList());
            }
        }
    }

    private boolean startMatch(MinecraftServer server, QueueConfig config,
                               List<ServerPlayer> teamA, List<ServerPlayer> teamB) {
        if (server == null || config == null || teamA == null || teamB == null
                || teamA.isEmpty() || teamB.isEmpty()) return false;
        if (DuelKitRegistry.OWN_INVENTORY_ID.equals(config.kitId)
                && RelicboundMod.CONFIG != null
                && !RelicboundMod.CONFIG.duelOwnInventoryEnabled) {
            return false;
        }
        DuelKit kit = DuelKitRegistry.OWN_INVENTORY_ID.equals(config.kitId)
                ? null
                : manager.kits.getKit(config.kitId);
        if (kit == null && !DuelKitRegistry.OWN_INVENTORY_ID.equals(config.kitId)) return false;
        Set<UUID> seen = new LinkedHashSet<>();
        for (List<ServerPlayer> team : List.of(teamA, teamB)) {
            for (ServerPlayer player : team) {
                if (player == null || player.isDeadOrDying()) return false;
                if (!seen.add(player.getUUID())) return false;
                if (!manager.canStartMatch(player)) return false;
                if (kit != null && !manager.hasKitPermission(player, kit)) return false;
            }
        }
        DuelArenaSlot slot = manager.arenas.allocateSlot(server, null, kit);
        if (slot == null) return false;
        return manager.startMatch(server, config.kitId, config.rated,
                config.teamSize > 1, slot, teamA, teamB, null) != null;
    }

    private boolean eligible(MinecraftServer server, ServerPlayer player, QueueConfig config) {
        return !manager.isInActiveDuelOrEdit(player.getUUID())
                && manager.canJoinQueueSilently(player, config.kitId);
    }

    private static ServerPlayer online(MinecraftServer server, UUID id) {
        return server.getPlayerList().getPlayer(id);
    }

    private int rating(ServerPlayer player, QueueConfig config) {
        try {
            return manager.stats.getRating(player.getUUID(),
                    config == null ? DuelKitRegistry.OWN_INVENTORY_ID : config.kitId);
        } catch (RuntimeException e) {
            return DuelStatsStore.DEFAULT_RATING;
        }
    }

    // ------------------------------------------------------------------
    // Signs
    // ------------------------------------------------------------------

    public boolean addSign(MinecraftServer server, ServerPlayer player, BlockPos pos, String queueName) {
        QueueConfig config = queues.get(normalizeName(queueName));
        if (config == null) return false;
        if (!(player.level().getBlockEntity(pos) instanceof SignBlockEntity)) return false;
        String dim = player.level().dimension().identifier().toString();
        signs.removeIf(sign -> sign.matches(dim, pos));
        signs.add(new SignData(dim, pos, config.name));
        saveSigns(server);
        updateSign(server, signs.get(signs.size() - 1), config);
        return true;
    }

    public boolean removeSign(MinecraftServer server, BlockPos pos) {
        String dim = server.overworld().dimension().identifier().toString();
        return removeSign(server, dim, pos);
    }

    public boolean removeSign(MinecraftServer server, ServerPlayer player, BlockPos pos) {
        return removeSign(server, player.level().dimension().identifier().toString(), pos);
    }

    private boolean removeSign(MinecraftServer server, String dimension, BlockPos pos) {
        boolean removed = signs.removeIf(sign -> sign.matches(dimension, pos));
        if (removed) saveSigns(server);
        return removed;
    }

    public boolean isSign(BlockPos pos) {
        String dim = null;
        for (SignData sign : signs) {
            if (sign.x == pos.getX() && sign.y == pos.getY() && sign.z == pos.getZ()) return true;
        }
        return false;
    }

    public boolean onSignClick(MinecraftServer server, ServerPlayer player, BlockPos pos) {
        String dim = player.level().dimension().identifier().toString();
        for (SignData sign : signs) {
            if (!sign.matches(dim, pos)) continue;
            QueueConfig config = queues.get(sign.queueName);
            if (config == null) {
                player.sendSystemMessage(Component.literal("[Duel] This sign points to a deleted queue.")
                        .withStyle(ChatFormatting.RED));
                return true;
            }
            if (isQueued(player.getUUID(), config.name)) {
                leaveQueue(server, player, config.name);
            } else {
                joinQueue(server, player, config.name);
            }
            return true;
        }
        return false;
    }

    /** Wave 2 command alias. */
    public void updateSigns(MinecraftServer server) {
        refreshSigns(server, true);
    }

    public void refreshSigns(MinecraftServer server, boolean force) {
        long now = server.getTickCount();
        if (!force && now - lastSignRefresh < 20) return;
        lastSignRefresh = now;
        for (SignData sign : new ArrayList<>(signs)) {
            QueueConfig config = queues.get(sign.queueName);
            if (config == null) continue;
            updateSign(server, sign, config);
        }
    }

    private void updateSign(MinecraftServer server, SignData data, QueueConfig config) {
        Identifier id = Identifier.tryParse(data.dimension);
        if (id == null) return;
        ServerLevel level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (level == null) return;
        BlockPos pos = new BlockPos(data.x, data.y, data.z);
        if (!(level.getBlockEntity(pos) instanceof SignBlockEntity sign)) return;
        int inQueue = queuedCount(config.name);
        int active = manager.activeMatchCount(config.kitId, config.teamSize);
        SignText text = sign.getFrontText();
        text = text.setMessage(0, Component.literal("DUEL QUEUE")
                .withStyle(ChatFormatting.GOLD, ChatFormatting.BOLD));
        text = text.setMessage(1, Component.literal(config.displayName)
                .withStyle(ChatFormatting.AQUA));
        text = text.setMessage(2, Component.literal("Kit: " + config.kitId)
                .withStyle(ChatFormatting.GRAY));
        text = text.setMessage(3, Component.literal("In Queue: " + inQueue + " | Active: " + active)
                .withStyle(ChatFormatting.GREEN));
        if (sign.setText(text, true)) {
            sign.setChanged();
            level.sendBlockUpdated(pos, sign.getBlockState(), sign.getBlockState(), 3);
        }
    }

    private static void playSound(ServerPlayer player, net.minecraft.sounds.SoundEvent sound,
                                  float volume, float pitch) {
        player.level().playSound(null, player.blockPosition(), sound, SoundSource.PLAYERS, volume, pitch);
    }

    /** Used by /duels sign list. */
    public List<SignData> signs() {
        return new ArrayList<>(signs);
    }

    /** Sorted ratings for a queue, used by the queue GUI. */
    public List<ServerPlayer> queuedPlayers(MinecraftServer server, String queueName) {
        List<UUID> list = waiting.get(normalizeName(queueName));
        if (list == null) return List.of();
        List<ServerPlayer> out = new ArrayList<>();
        for (UUID id : list) {
            ServerPlayer p = online(server, id);
            if (p != null) out.add(p);
        }
        QueueConfig config = queues.get(normalizeName(queueName));
        out.sort(Comparator.comparingInt(p -> rating(p, config)));
        return out;
    }
}
