package com.relicbound.duel;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory duel parties and their short-lived invitations.
 *
 * <p>Party state is deliberately not persisted: a party is a session concept,
 * and a server restart should never leave a group half-formed. The UUID-only
 * methods are the real implementation; the {@link ServerPlayer} overloads add
 * name resolution and chat feedback, which keeps the core testable without a
 * running server.</p>
 */
public class DuelPartyManager {
    public static final int MAX_SIZE = 10;
    public static final long INVITE_TIMEOUT_MS = 30_000L;
    public static final long IDLE_DISBAND_MS = 10 * 60_000L;

    /** A party is a leader plus up to nine other members. */
    public static class DuelParty {
        public UUID leader;
        public final LinkedHashSet<UUID> members = new LinkedHashSet<>();
        public boolean friendlyFire;
        public long lastActivityMs;

        public DuelParty(UUID leader, long now) {
            this.leader = leader;
            this.lastActivityMs = now;
            this.members.add(leader);
        }

        public int size() {
            return members.size();
        }
    }

    private static final class Invite {
        final UUID leader;
        final long createdAtMs;

        Invite(UUID leader, long createdAtMs) {
            this.leader = leader;
            this.createdAtMs = createdAtMs;
        }
    }

    /** Members and leaders both map to the same party object. */
    private final Map<UUID, DuelParty> partiesByMember = new HashMap<>();
    /** Only the newest invite per target is retained, which keeps accept simple. */
    private final Map<UUID, Invite> invitesByTarget = new HashMap<>();
    private final Set<UUID> invitesDisabled = new HashSet<>();

    // ------------------------------------------------------------------
    // Core UUID-only API
    // ------------------------------------------------------------------

    public DuelParty getParty(UUID playerId) {
        return playerId == null ? null : partiesByMember.get(playerId);
    }

    public boolean isLeader(UUID playerId) {
        DuelParty party = getParty(playerId);
        return party != null && playerId.equals(party.leader);
    }

    /**
     * True when both players are members of the same party, regardless of the
     * party's friendly-fire toggle. Matchmaking and ally checks must stay
     * accurate even when friendly fire is enabled.
     */
    public boolean areTeammates(UUID a, UUID b) {
        if (a == null || b == null) return false;
        DuelParty party = partiesByMember.get(a);
        return party != null && party.members.contains(b);
    }

    /** True when friendly fire is allowed for this player's party. */
    public boolean isFriendlyFireEnabled(UUID playerId) {
        DuelParty party = getParty(playerId);
        return party == null || party.friendlyFire;
    }

    public boolean acceptsInvites(UUID playerId) {
        return playerId != null && !invitesDisabled.contains(playerId);
    }

    boolean toggleInvites(UUID playerId) {
        if (playerId == null) return false;
        if (!invitesDisabled.remove(playerId)) {
            invitesDisabled.add(playerId);
            return false;
        }
        return true;
    }

    boolean invite(UUID leaderId, UUID targetId, long now) {
        if (leaderId == null || targetId == null || leaderId.equals(targetId)) return false;
        DuelParty party = partiesByMember.get(leaderId);
        if (party == null) {
            // The first invite implicitly forms a one-person party; this keeps
            // /duel party invite working without a separate "create" step.
            party = new DuelParty(leaderId, now);
            partiesByMember.put(leaderId, party);
        }
        if (!leaderId.equals(party.leader)) return false;
        if (party.members.contains(targetId)) return false;
        if (party.members.size() >= MAX_SIZE) return false;
        if (partiesByMember.containsKey(targetId)) return false;
        if (!acceptsInvites(targetId)) return false;

        invitesByTarget.put(targetId, new Invite(leaderId, now));
        touch(party, now);
        return true;
    }

    boolean acceptInvite(UUID targetId, UUID leaderId, long now) {
        if (targetId == null) return false;
        Invite invite = invitesByTarget.get(targetId);
        if (invite == null) return false;
        if (now - invite.createdAtMs > INVITE_TIMEOUT_MS) {
            invitesByTarget.remove(targetId);
            return false;
        }
        if (leaderId != null && !leaderId.equals(invite.leader)) return false;

        UUID actualLeader = invite.leader;
        DuelParty party = partiesByMember.get(actualLeader);
        if (party == null || !actualLeader.equals(party.leader)) {
            invitesByTarget.remove(targetId);
            return false;
        }
        if (targetId.equals(actualLeader)) return false;
        if (party.members.size() >= MAX_SIZE) return false;
        if (partiesByMember.containsKey(targetId)) return false;

        party.members.add(targetId);
        partiesByMember.put(targetId, party);
        invitesByTarget.remove(targetId);
        touch(party, now);
        return true;
    }

    /** Accepts whatever invite is currently pending for the target. */
    boolean acceptInvite(UUID targetId, long now) {
        Invite invite = targetId == null ? null : invitesByTarget.get(targetId);
        return invite != null && acceptInvite(targetId, invite.leader, now);
    }

    boolean leave(UUID memberId, long now) {
        if (memberId == null) return false;
        DuelParty party = partiesByMember.remove(memberId);
        if (party == null) return false;
        party.members.remove(memberId);
        invitesByTarget.remove(memberId);
        if (party.members.isEmpty()) return true;
        if (memberId.equals(party.leader)) {
            party.leader = party.members.iterator().next();
        }
        touch(party, now);
        return true;
    }

    boolean kick(UUID leaderId, UUID targetId, long now) {
        if (leaderId == null || targetId == null || leaderId.equals(targetId)) return false;
        DuelParty party = partiesByMember.get(leaderId);
        if (party == null || !leaderId.equals(party.leader)) return false;
        if (!party.members.remove(targetId)) return false;
        partiesByMember.remove(targetId);
        invitesByTarget.remove(targetId);
        touch(party, now);
        return true;
    }

    boolean transfer(UUID leaderId, UUID targetId, long now) {
        if (leaderId == null || targetId == null || leaderId.equals(targetId)) return false;
        DuelParty party = partiesByMember.get(leaderId);
        if (party == null || !leaderId.equals(party.leader)) return false;
        if (!party.members.contains(targetId)) return false;
        party.leader = targetId;
        touch(party, now);
        return true;
    }

    boolean disband(UUID leaderId, long now) {
        if (leaderId == null) return false;
        DuelParty party = partiesByMember.get(leaderId);
        if (party == null || !leaderId.equals(party.leader)) return false;
        disbandParty(party, now);
        return true;
    }

    boolean toggleFriendlyFire(UUID leaderId, long now) {
        DuelParty party = getParty(leaderId);
        if (party == null || !leaderId.equals(party.leader)) return false;
        party.friendlyFire = !party.friendlyFire;
        touch(party, now);
        return party.friendlyFire;
    }

    /** Removes a disconnecting player, transferring leadership if necessary. */
    void onPlayerDisconnect(UUID playerId, long now) {
        if (playerId == null) return;
        invitesByTarget.remove(playerId);
        leave(playerId, now);
    }

    /** Expires stale invites and idle parties. Called once per server tick/second. */
    void tick(long now) {
        invitesByTarget.entrySet().removeIf(entry ->
                now - entry.getValue().createdAtMs > INVITE_TIMEOUT_MS);

        List<DuelParty> expired = new ArrayList<>();
        for (DuelParty party : new HashSet<>(partiesByMember.values())) {
            if (now - party.lastActivityMs >= IDLE_DISBAND_MS) expired.add(party);
        }
        for (DuelParty party : expired) disbandParty(party, now);
    }

    private void disbandParty(DuelParty party, long now) {
        for (UUID member : party.members) {
            partiesByMember.remove(member);
        }
        invitesByTarget.entrySet().removeIf(entry -> party.members.contains(entry.getKey())
                || party.leader.equals(entry.getValue().leader));
        party.members.clear();
        party.lastActivityMs = now;
    }

    private static void touch(DuelParty party, long now) {
        party.lastActivityMs = now;
    }

    // ------------------------------------------------------------------
    // Player-facing wrappers
    // ------------------------------------------------------------------

    public boolean toggleInvites(ServerPlayer player) {
        boolean enabled = toggleInvites(player.getUUID());
        msg(player, enabled
                ? "Duel invites enabled."
                : "Duel invites disabled. Your party can still invite you.");
        return true;
    }

    public boolean invite(MinecraftServer server, ServerPlayer leader, ServerPlayer target) {
        boolean ok = invite(leader.getUUID(), target.getUUID(), System.currentTimeMillis());
        if (ok) {
            msg(leader, "Invited " + target.getName().getString() + " to your party.");
            msg(target, leader.getName().getString()
                    + " invited you to a party. Use /party accept.");
        } else {
            msg(leader, "Could not invite " + target.getName().getString()
                    + " (full party, already grouped, invites off, or pending invite).");
        }
        return ok;
    }

    public boolean accept(MinecraftServer server, ServerPlayer target, String leaderNameOrNull) {
        UUID leaderId = null;
        if (leaderNameOrNull != null && !leaderNameOrNull.isBlank()) {
            ServerPlayer leader = server.getPlayerList().getPlayerByName(leaderNameOrNull);
            if (leader == null) {
                msg(target, "That party leader is not online.");
                return false;
            }
            leaderId = leader.getUUID();
        }
        boolean ok = leaderId == null
                ? acceptInvite(target.getUUID(), System.currentTimeMillis())
                : acceptInvite(target.getUUID(), leaderId, System.currentTimeMillis());
        if (!ok) {
            msg(target, "No valid party invite found (it may have expired).");
            return false;
        }
        DuelParty party = getParty(target.getUUID());
        if (party != null) {
            msg(target, "Joined the party.");
            msgTo(server, party.leader, target.getName().getString() + " joined the party.");
        }
        return true;
    }

    public boolean leave(MinecraftServer server, ServerPlayer player) {
        DuelParty party = getParty(player.getUUID());
        UUID previousLeader = party == null ? null : party.leader;
        boolean ok = leave(player.getUUID(), System.currentTimeMillis());
        if (!ok) {
            msg(player, "You are not in a party.");
            return false;
        }
        msg(player, "Left the party.");
        DuelParty remaining = previousLeader == null ? null : getParty(previousLeader);
        if (remaining != null && !remaining.leader.equals(player.getUUID())) {
            msgTo(server, remaining.leader, "You are now the party leader.");
        }
        return true;
    }

    public boolean kick(MinecraftServer server, ServerPlayer leader, String targetName) {
        ServerPlayer target = server.getPlayerList().getPlayerByName(targetName);
        if (target == null) {
            msg(leader, "That player is not online.");
            return false;
        }
        boolean ok = kick(leader.getUUID(), target.getUUID(), System.currentTimeMillis());
        if (!ok) {
            msg(leader, "Could not kick " + targetName + " (not in your party).");
            return false;
        }
        msg(leader, "Kicked " + targetName + " from the party.");
        msg(target, "You were kicked from the party.");
        return true;
    }

    public boolean transfer(MinecraftServer server, ServerPlayer leader, String targetName) {
        ServerPlayer target = server.getPlayerList().getPlayerByName(targetName);
        if (target == null) {
            msg(leader, "That player is not online.");
            return false;
        }
        boolean ok = transfer(leader.getUUID(), target.getUUID(), System.currentTimeMillis());
        if (!ok) {
            msg(leader, "Could not transfer leadership (you must be leader and they must be in your party).");
            return false;
        }
        msg(leader, "Transferred party leadership to " + targetName + ".");
        msg(target, "You are now the party leader.");
        return true;
    }

    public boolean disband(MinecraftServer server, ServerPlayer leader) {
        boolean ok = disband(leader.getUUID(), System.currentTimeMillis());
        msg(leader, ok ? "Party disbanded." : "You are not the party leader.");
        return ok;
    }

    public boolean toggleFriendlyFire(ServerPlayer leader) {
        if (!isLeader(leader.getUUID())) {
            msg(leader, "You are not the party leader.");
            return false;
        }
        boolean enabled = toggleFriendlyFire(leader.getUUID(), System.currentTimeMillis());
        msg(leader, "Friendly fire " + (enabled ? "enabled." : "disabled."));
        return true;
    }

    public void onPlayerDisconnect(MinecraftServer server, UUID playerId) {
        onPlayerDisconnect(playerId, System.currentTimeMillis());
    }

    public void tick(MinecraftServer server) {
        tick(System.currentTimeMillis());
    }

    // ------------------------------------------------------------------
    // Chat helpers
    // ------------------------------------------------------------------

    private static void msg(ServerPlayer player, String text) {
        if (player == null) return;
        player.sendSystemMessage(Component.literal("[Duel] " + text)
                .withStyle(ChatFormatting.AQUA));
    }

    private static void msgTo(MinecraftServer server, UUID playerId, String text) {
        if (server == null || playerId == null) return;
        msg(server.getPlayerList().getPlayer(playerId), text);
    }
}
