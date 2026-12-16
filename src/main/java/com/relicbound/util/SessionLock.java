package com.relicbound.util;

import com.relicbound.RelicboundMod;
import com.relicbound.tournament.TournamentVault;

import net.minecraft.server.level.ServerPlayer;

import java.util.UUID;

/**
 * Central overview of every exclusive gameplay session that swaps, clones,
 * vaults or otherwise protects a player's real survival inventory.
 *
 * <p>All checks are defensive against nullable runtime managers so the helper
 * is safe to call during server startup/shutdown and from optional-mod hooks.</p>
 */
public final class SessionLock {
    private SessionLock() {
    }

    /**
     * True while the player is inside any exclusive Relicbound session,
     * including tournament signup/preview and the isolated test range.
     */
    public static boolean hasExclusiveSession(ServerPlayer p) {
        if (p == null) return false;
        UUID id = p.getUUID();
        if (RelicboundMod.DUELS != null
                && (RelicboundMod.DUELS.isInMatch(id)
                    || RelicboundMod.DUELS.isInKitEdit(id)
                    || RelicboundMod.DUELS.isInBetting(id)
                    || RelicboundMod.DUELS.isSpectating(id))) {
            return true;
        }
        if (RelicboundMod.TOURNAMENTS != null
                && (RelicboundMod.TOURNAMENTS.isParticipant(id)
                    || RelicboundMod.TOURNAMENTS.isPreviewing(id))) {
            return true;
        }
        return RelicboundMod.TEST_RANGE != null && RelicboundMod.TEST_RANGE.isInTestRange(p);
    }

    /**
     * True whenever the player's live inventory is a temporary/cloned/vaulted
     * copy rather than their real survival inventory.
     *
     * <p>Tournament {@code Phase.SIGNUP} players are deliberately excluded:
     * they are registered via {@code isParticipant} but keep their own survival
     * inventory in the world until {@code beginMatch} snapshots it into the
     * tournament vault. Running/voting participants are detected by the live
     * tournament vault snapshot.</p>
     */
    public static boolean isProtectedTemporaryInventory(ServerPlayer p) {
        if (p == null) return false;
        UUID id = p.getUUID();
        if (RelicboundMod.TEST_RANGE != null && RelicboundMod.TEST_RANGE.isInTestRange(p)) {
            return true;
        }
        if (RelicboundMod.DUELS != null
                && (RelicboundMod.DUELS.isInKitEdit(id)
                    || RelicboundMod.DUELS.isInBetting(id)
                    || RelicboundMod.DUELS.isSpectating(id)
                    || RelicboundMod.DUELS.isInMatch(id))) {
            return true;
        }
        if (RelicboundMod.TOURNAMENTS != null) {
            if (RelicboundMod.TOURNAMENTS.isPreviewing(id)) return true;
            if (RelicboundMod.TOURNAMENTS.isParticipant(id) && hasTournamentMatchSnapshot(id)) {
                return true;
            }
        }
        return false;
    }

    /** Human-readable label for the player's active session, or {@code null}. */
    public static String activeSessionName(ServerPlayer p) {
        if (p == null) return null;
        UUID id = p.getUUID();
        if (RelicboundMod.TEST_RANGE != null && RelicboundMod.TEST_RANGE.isInTestRange(p)) {
            return "Test Range";
        }
        if (RelicboundMod.DUELS != null) {
            if (RelicboundMod.DUELS.isInKitEdit(id)) return "Kit Editor";
            if (RelicboundMod.DUELS.isInMatch(id)) return "Duel";
            if (RelicboundMod.DUELS.isInBetting(id)) return "Duel Betting";
            if (RelicboundMod.DUELS.isSpectating(id)) return "Duel Spectating";
        }
        if (RelicboundMod.TOURNAMENTS != null) {
            if (RelicboundMod.TOURNAMENTS.isPreviewing(id)) return "Tournament Preview";
            if (RelicboundMod.TOURNAMENTS.isParticipant(id)) {
                return hasTournamentMatchSnapshot(id) ? "Tournament" : "Tournament Signup";
            }
        }
        return null;
    }

    /**
     * Checks whether the player may enter another exclusive session.
     *
     * @return a player-facing denial reason, or {@code null} when entry is allowed.
     */
    public static String canEnterExclusiveSession(ServerPlayer p, boolean allowInCombat,
                                                  String targetSession) {
        String target = targetSession == null || targetSession.isBlank()
                ? "that session" : targetSession.trim();
        if (p == null) return "No player was provided.";
        if (p.isDeadOrDying()) {
            return "You cannot enter " + target + " while dead or dying.";
        }
        UUID id = p.getUUID();
        if (RelicboundMod.TOURNAMENTS != null && RelicboundMod.TOURNAMENTS.isPreviewing(id)) {
            return "Leave your tournament preview before entering " + target + ".";
        }
        if (hasExclusiveSession(p)) {
            String active = activeSessionName(p);
            return "You are already in " + (active == null ? "another session" : active)
                    + "; finish it before entering " + target + ".";
        }
        if (!allowInCombat && RelicboundMod.EVENTS != null
                && RelicboundMod.EVENTS.isCombatTagged(id)) {
            return "You cannot enter " + target + " while in PvP combat.";
        }
        if (RelicboundMod.EVENTS != null && RelicboundMod.EVENTS.isBountyTarget(p)) {
            return "You cannot enter " + target + " while you are the active Bounty Hunt target.";
        }
        return null;
    }

    private static boolean hasTournamentMatchSnapshot(UUID id) {
        if (id == null || RelicboundMod.TOURNAMENTS == null) return false;
        String wanted = id.toString();
        for (TournamentVault.SavedPlayer saved : RelicboundMod.TOURNAMENTS.vaultEntries()) {
            if (saved != null && wanted.equals(saved.uuid)) return true;
        }
        return false;
    }
}
