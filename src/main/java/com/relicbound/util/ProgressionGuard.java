package com.relicbound.util;

import com.relicbound.RelicboundMod;
import com.relicbound.tournament.TournamentManager;

import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Central, mixin-safe progression/action gate.
 *
 * <p>This class deliberately lives in {@code com.relicbound.util}, not in
 * {@code com.relicbound.mixin}: Sponge Mixin forbids transformed classes from
 * directly referencing types inside the mixin package, so every mixin in the
 * mod must call a helper outside that package.</p>
 *
 * <p>The decision logic is split into tiny pure predicates
 * ({@link #evaluateProgressionSuppression} and {@link #evaluateActionLock}) so
 * JUnit can exhaustively test every branch without a live
 * {@link ServerPlayer} or a bootstrapped Minecraft registry.</p>
 */
public final class ProgressionGuard {

    /** Dimension that hosts parkour (and the isolated kit-edit void chamber). */
    public static final String PARKOUR_DIMENSION_ID = "relicbound:parkour";
    private static final String PARKOUR_NAMESPACE = "relicbound";
    private static final String PARKOUR_PATH = "parkour";

    /**
     * Players whose inventory is being swapped by a vault/kit operation. While
     * set, every vanilla inventory trigger is treated as programmatic and must
     * not award advancements, recipes or stats.
     */
    private static final Set<UUID> SWAPPING_INVENTORY = ConcurrentHashMap.newKeySet();

    private ProgressionGuard() {
    }

    // ------------------------------------------------------------------
    // Inventory swap marker
    // ------------------------------------------------------------------

    public static void beginInventorySwap(UUID uuid) {
        if (uuid != null) SWAPPING_INVENTORY.add(uuid);
    }

    public static void endInventorySwap(UUID uuid) {
        if (uuid != null) SWAPPING_INVENTORY.remove(uuid);
    }

    public static boolean isSwappingInventory(UUID uuid) {
        return uuid != null && SWAPPING_INVENTORY.contains(uuid);
    }

    // ------------------------------------------------------------------
    // Pure predicates (unit-testable)
    // ------------------------------------------------------------------

    /**
     * Pure progression-suppression decision.
     *
     * @param dimensionId the player's current dimension id as
     *                    {@code namespace:path} (may be {@code null})
     */
    public static boolean evaluateProgressionSuppression(boolean swappingInventory,
                                                         boolean inKitEdit,
                                                         boolean inBetting,
                                                         boolean spectating,
                                                         boolean inMatch,
                                                         boolean tournamentParticipant,
                                                         String dimensionId) {
        return evaluateProgressionSuppression(swappingInventory, inKitEdit, inBetting,
                spectating, inMatch, tournamentParticipant, isParkourDimension(dimensionId));
    }

    public static boolean evaluateProgressionSuppression(boolean swappingInventory,
                                                         boolean inKitEdit,
                                                         boolean inBetting,
                                                         boolean spectating,
                                                         boolean inMatch,
                                                         boolean tournamentParticipant,
                                                         boolean inParkourDimension) {
        return swappingInventory
                || inKitEdit
                || inBetting
                || spectating
                || inMatch
                || tournamentParticipant
                || inParkourDimension;
    }

    /** Pure action-lock decision: block item drops and item/entity uses. */
    public static boolean evaluateActionLock(boolean inKitEdit,
                                             boolean inBetting,
                                             boolean spectating,
                                             boolean inDuelCountdown) {
        return inKitEdit || inBetting || spectating || inDuelCountdown;
    }

    public static boolean isParkourDimension(String dimensionId) {
        return PARKOUR_DIMENSION_ID.equals(dimensionId);
    }

    /** True while this player has an active isolated test-range session. */
    public static boolean isInTestRange(UUID id) {
        return id != null && RelicboundMod.TEST_RANGE != null
                && RelicboundMod.TEST_RANGE.isInTestRange(id);
    }

    /**
     * Drops are blocked during action-locked sessions, inside the test range,
     * and for Build Challenge participants while building/voting, so test or
     * plot items can never be thrown out of the session.
     */
    public static boolean isDropLocked(ServerPlayer player) {
        if (player == null) return false;
        UUID id = player.getUUID();
        return isActionLocked(player)
                || isInTestRange(id)
                || isInBuildChallenge(id);
    }

    /** True while the player is an active participant in a running/voting Build Challenge. */
    public static boolean isInBuildChallenge(UUID id) {
        return id != null
                && RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isBuildBlockProtectionActive()
                && RelicboundMod.TOURNAMENTS.isParticipant(id);
    }

    public static boolean isParkourDimension(Identifier dimensionId) {
        return dimensionId != null
                && PARKOUR_NAMESPACE.equals(dimensionId.getNamespace())
                && PARKOUR_PATH.equals(dimensionId.getPath());
    }

    // ------------------------------------------------------------------
    // Live player decisions
    // ------------------------------------------------------------------

    /**
     * True while vanilla progression (advancements, recipes, statistics) must
     * be suppressed for this player.
     */
    public static boolean shouldSuppressProgression(ServerPlayer player) {
        if (player == null) return false;
        UUID id = player.getUUID();
        boolean inKitEdit = false;
        boolean inBetting = false;
        boolean spectating = false;
        boolean inMatch = false;
        if (RelicboundMod.DUELS != null) {
            inKitEdit = RelicboundMod.DUELS.isInKitEdit(id);
            inBetting = RelicboundMod.DUELS.isInBetting(id);
            spectating = RelicboundMod.DUELS.isSpectating(id);
            inMatch = RelicboundMod.DUELS.isInMatch(id);
        }
        boolean tournamentParticipant = RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isParticipant(id);
        ResourceKey<Level> dimension = player.level() == null
                ? null : player.level().dimension();
        boolean inParkour = dimension != null
                && TournamentManager.PARKOUR_DIMENSION.equals(dimension);
        boolean previewing = RelicboundMod.TOURNAMENTS != null
                && RelicboundMod.TOURNAMENTS.isPreviewing(id);
        return evaluateProgressionSuppression(isSwappingInventory(id), inKitEdit,
                inBetting, spectating, inMatch, tournamentParticipant, inParkour)
                || isInTestRange(id)
                || previewing;
    }

    /**
     * True while item drops, item uses, block uses and entity interactions must
     * be rejected. Active fighting is intentionally not locked; only the
     * countdown/endgame/kit-editor/betting/spectator states are.
     */
    public static boolean isActionLocked(ServerPlayer player) {
        if (player == null) return false;
        UUID id = player.getUUID();
        boolean inKitEdit = false;
        boolean inBetting = false;
        boolean spectating = false;
        boolean inDuelCountdown = false;
        if (RelicboundMod.DUELS != null) {
            inKitEdit = RelicboundMod.DUELS.isInKitEdit(id);
            inBetting = RelicboundMod.DUELS.isInBetting(id);
            spectating = RelicboundMod.DUELS.isSpectating(id);
            inDuelCountdown = RelicboundMod.DUELS.isInDuelCountdown(player);
        }
        return evaluateActionLock(inKitEdit, inBetting, spectating, inDuelCountdown);
    }

    /**
     * Push the authoritative server inventory back to the client. Called after
     * a rejected drop/use so a client-side prediction can never remove an item
     * from the visible inventory.
     */
    public static void syncInventory(ServerPlayer player) {
        if (player == null) return;
        player.inventoryMenu.sendAllDataToRemote();
        player.containerMenu.sendAllDataToRemote();
    }
}
