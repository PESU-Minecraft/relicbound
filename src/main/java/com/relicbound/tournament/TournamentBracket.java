package com.relicbound.tournament;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * Pure, deterministic single-elimination 1v1 bracket state machine.
 *
 * <p>The bracket is built for the next power-of-two size at or above the
 * participant count. Missing slots become BYEs in the opening round: those
 * players are advanced immediately into the second round, so no phantom bout
 * is ever scheduled or exposed by {@link #nextPendingBout()}.</p>
 *
 * <p>This class has no Minecraft dependencies so the whole progression can be
 * exercised by plain JUnit tests.</p>
 */
public final class TournamentBracket {

    /** One bout in one round. Players may be null only for a BYE side in round 1. */
    public static final class Bout {
        private final int roundIndex;
        private final int boutIndex;
        private UUID playerA;
        private UUID playerB;
        private UUID winnerId;
        private boolean bye;

        private Bout(int roundIndex, int boutIndex, UUID playerA, UUID playerB) {
            this.roundIndex = roundIndex;
            this.boutIndex = boutIndex;
            this.playerA = playerA;
            this.playerB = playerB;
        }

        /** Public data constructor; the bracket normally owns bout mutation. */
        public Bout(int roundIndex, int boutIndex, UUID playerA, UUID playerB,
                    UUID winnerId, boolean bye) {
            this(roundIndex, boutIndex, playerA, playerB);
            this.winnerId = winnerId;
            this.bye = bye;
        }

        public int roundIndex() { return roundIndex; }
        public int boutIndex() { return boutIndex; }
        public UUID playerA() { return playerA; }
        public UUID playerB() { return playerB; }
        public UUID winnerId() { return winnerId; }
        public boolean bye() { return bye; }
        public boolean isResolved() { return winnerId != null; }
        public boolean contains(UUID playerId) {
            return playerId != null && (playerId.equals(playerA) || playerId.equals(playerB));
        }

        public UUID opponentOf(UUID playerId) {
            if (playerId == null) return null;
            if (playerId.equals(playerA)) return playerB;
            if (playerId.equals(playerB)) return playerA;
            return null;
        }

        @Override
        public String toString() {
            return "Bout{round=" + roundIndex + ", index=" + boutIndex
                    + ", a=" + playerA + ", b=" + playerB
                    + ", winner=" + winnerId + (bye ? ", bye" : "") + '}';
        }
    }

    /** Outcome of {@link #forfeit(UUID)}. */
    public record ForfeitResult(
            boolean applied,
            boolean wasActiveBout,
            Bout bout,
            UUID awardedWinner,
            UUID champion,
            Bout nextBout) {

        static ForfeitResult notApplied(UUID champion, Bout nextBout) {
            return new ForfeitResult(false, false, null, null, champion, nextBout);
        }
    }

    private final List<UUID> participants;
    private final List<List<Bout>> rounds = new ArrayList<>();
    private final int totalRounds;
    private final int bracketSize;
    private final int byeCount;
    private final Set<UUID> forfeited = new LinkedHashSet<>();
    private Bout activeBout = null;
    private UUID champion = null;

    /** Builds a bracket using the caller-supplied seed order. */
    public TournamentBracket(List<UUID> seededParticipants) {
        this(seededParticipants, null);
    }

    /**
     * Builds a bracket using the caller-supplied seed order, optionally
     * shuffling a defensive copy first (a seeded {@link Random} makes the
     * shuffle reproducible).
     */
    public TournamentBracket(List<UUID> seededParticipants, Random random) {
        Objects.requireNonNull(seededParticipants, "seededParticipants");
        List<UUID> seeded = new ArrayList<>(seededParticipants);
        if (random != null) Collections.shuffle(seeded, random);
        if (seeded.size() < 2) {
            throw new IllegalArgumentException("A bracket needs at least 2 participants, got " + seeded.size());
        }
        Set<UUID> unique = new LinkedHashSet<>();
        for (UUID id : seeded) {
            if (id == null) throw new IllegalArgumentException("Participants must not be null");
            if (!unique.add(id)) throw new IllegalArgumentException("Duplicate participant: " + id);
        }
        this.participants = List.copyOf(seeded);

        int size = 1;
        int roundCount = 0;
        while (size < seeded.size()) {
            size <<= 1;
            roundCount++;
        }
        this.bracketSize = size;
        this.totalRounds = roundCount;
        this.byeCount = size - seeded.size();

        for (int r = 0; r < totalRounds; r++) {
            int boutsInRound = bracketSize >> (r + 1);
            List<Bout> list = new ArrayList<>(boutsInRound);
            for (int i = 0; i < boutsInRound; i++) {
                list.add(new Bout(r, i, null, null));
            }
            rounds.add(list);
        }

        // Standard tournament seeding (1 v 8, 4 v 5, 2 v 7, 3 v 6 for 8 slots)
        // spreads BYEs evenly instead of stacking them in one half.
        List<Integer> seedOrder = standardSeedOrder(bracketSize);
        List<UUID> slots = new ArrayList<>(bracketSize);
        for (int seed : seedOrder) {
            slots.add(seed <= seeded.size() ? seeded.get(seed - 1) : null);
        }

        List<Bout> opening = rounds.get(0);
        for (int i = 0; i < opening.size(); i++) {
            Bout bout = opening.get(i);
            bout.playerA = slots.get(i * 2);
            bout.playerB = slots.get(i * 2 + 1);
            if (bout.playerA == null && bout.playerB == null) {
                // Cannot happen for N >= 2, but keep the state machine safe.
                bout.bye = true;
            } else if (bout.playerA == null || bout.playerB == null) {
                bout.bye = true;
                bout.winnerId = bout.playerA != null ? bout.playerA : bout.playerB;
            }
        }

        // Advance opening-round BYEs into the next round immediately.
        for (Bout bout : opening) {
            if (bout.winnerId != null) {
                advanceWinner(bout.roundIndex, bout.boutIndex, bout.winnerId);
            }
        }
    }

    private static List<Integer> standardSeedOrder(int size) {
        List<Integer> seeds = new ArrayList<>();
        seeds.add(1);
        while (seeds.size() < size) {
            int roundSize = seeds.size() * 2;
            List<Integer> next = new ArrayList<>(roundSize);
            for (int seed : seeds) {
                next.add(seed);
                next.add(roundSize + 1 - seed);
            }
            seeds = next;
        }
        return seeds;
    }

    /** Participants in their resolved seed order. */
    public List<UUID> participants() {
        return participants;
    }

    /** Size of the padded power-of-two bracket (participants + BYEs). */
    public int bracketSize() {
        return bracketSize;
    }

    /** Number of opening-round BYEs. */
    public int byeCount() {
        return byeCount;
    }

    public int totalRounds() {
        return totalRounds;
    }

    /** Bouts stored for a round (including already-resolved opening BYEs). */
    public Bout bout(int roundIndex, int boutIndex) {
        return rounds.get(roundIndex).get(boutIndex);
    }

    public int boutCount(int roundIndex) {
        return rounds.get(roundIndex).size();
    }

    /** Round of the active bout, else the next pending bout, else {@link #totalRounds()}. */
    public int currentRoundIndex() {
        if (activeBout != null) return activeBout.roundIndex();
        Bout next = nextPendingBout();
        return next != null ? next.roundIndex() : totalRounds();
    }

    public Bout currentBout() {
        return activeBout;
    }

    /** First bout with two real players that has not been played yet. */
    public Bout nextPendingBout() {
        for (List<Bout> round : rounds) {
            for (Bout bout : round) {
                if (bout.winnerId == null && bout.playerA != null && bout.playerB != null) {
                    return bout;
                }
            }
        }
        return null;
    }

    /** Marks the next pending bout active and returns it, or null when complete. */
    public Bout startNextBout() {
        if (activeBout != null && activeBout.winnerId == null) return activeBout;
        Bout next = nextPendingBout();
        activeBout = next;
        return next;
    }

    /**
     * Records the winner of the active bout. Returns the next ready bout, or
     * null when the bracket (or the current round of play) has no more bouts.
     */
    public Bout recordBoutResult(UUID winnerId) {
        Bout bout = activeBout;
        if (bout == null) return nextPendingBout();
        if (bout.winnerId != null) {
            activeBout = null;
            return nextPendingBout();
        }
        if (!bout.contains(winnerId)) {
            throw new IllegalArgumentException("Winner " + winnerId + " is not part of bout " + bout);
        }
        activeBout = null;
        resolveBout(bout, winnerId, false);
        autoResolveForfeits();
        return nextPendingBout();
    }

    /**
     * Forfeits a player.
     *
     * <ul>
     *   <li>If the player is in the active bout, the opponent wins it
     *       immediately and is advanced.</li>
     *   <li>If the player is already waiting in a later round, they are marked
     *       as forfeited. Their future opponent receives an automatic BYE win
     *       as soon as that bout is reached.</li>
     * </ul>
     */
    public ForfeitResult forfeit(UUID playerId) {
        if (playerId == null) return ForfeitResult.notApplied(champion, nextPendingBout());

        if (activeBout != null && activeBout.winnerId == null && activeBout.contains(playerId)) {
            Bout bout = activeBout;
            UUID winner = bout.opponentOf(playerId);
            activeBout = null;
            if (winner != null) {
                resolveBout(bout, winner, false);
                autoResolveForfeits();
            }
            return new ForfeitResult(true, true, bout, winner, champion, nextPendingBout());
        }

        Bout holding = findUnresolvedBout(playerId);
        if (holding == null) {
            return ForfeitResult.notApplied(champion, nextPendingBout());
        }

        forfeited.add(playerId);
        autoResolveForfeits();
        UUID awarded = holding.winnerId != null ? holding.winnerId : null;
        return new ForfeitResult(true, false, holding, awarded, champion, nextPendingBout());
    }

    /** True while the player can still become champion (playing or waiting). */
    public boolean isStillIn(UUID playerId) {
        if (playerId == null || champion != null) return false;
        return findUnresolvedBout(playerId) != null;
    }

    public boolean isComplete() {
        return champion != null;
    }

    public UUID getChampion() {
        return champion;
    }

    /** "Round 1", "Quarterfinals", "Semifinals" or "Finals" for a round. */
    public static String roundLabel(int roundIndex, int totalRounds) {
        if (totalRounds <= 0) return "Round " + (roundIndex + 1);
        int roundsRemaining = totalRounds - roundIndex;
        if (roundsRemaining <= 1) return "Finals";
        if (roundsRemaining == 2) return "Semifinals";
        if (roundsRemaining == 3) return "Quarterfinals";
        return "Round " + (roundIndex + 1);
    }

    /** Human-readable bracket state, using the supplied UUID -> name lookup. */
    public String formatSummary(Function<UUID, String> nameLookup) {
        StringBuilder out = new StringBuilder();
        out.append("Bracket (").append(participants.size()).append(" players, ")
                .append(byeCount).append(" byes, ").append(totalRounds).append(" rounds)\n");
        for (int r = 0; r < totalRounds; r++) {
            out.append(roundLabel(r, totalRounds)).append('\n');
            for (Bout bout : rounds.get(r)) {
                if (bout.playerA == null && bout.playerB == null) continue;
                out.append("  ").append(display(nameLookup, bout.playerA))
                        .append(" vs ").append(display(nameLookup, bout.playerB));
                if (bout.winnerId != null) {
                    out.append(" -> ").append(display(nameLookup, bout.winnerId));
                } else {
                    out.append(" (pending)");
                }
                if (bout.bye) out.append(" [bye]");
                out.append('\n');
            }
        }
        out.append("Champion: ")
                .append(champion != null ? display(nameLookup, champion) : "TBD");
        return out.toString();
    }

    private Bout findUnresolvedBout(UUID playerId) {
        if (activeBout != null && activeBout.winnerId == null && activeBout.contains(playerId)) {
            return activeBout;
        }
        for (List<Bout> round : rounds) {
            for (Bout bout : round) {
                if (bout.winnerId == null && bout.contains(playerId)) return bout;
            }
        }
        return null;
    }

    private void resolveBout(Bout bout, UUID winnerId, boolean bye) {
        if (bout.winnerId != null) return;
        if (winnerId == null || !bout.contains(winnerId)) {
            throw new IllegalArgumentException("Winner " + winnerId + " is not part of bout " + bout);
        }
        bout.winnerId = winnerId;
        bout.bye = bye;
        advanceWinner(bout.roundIndex, bout.boutIndex, winnerId);
    }

    private void advanceWinner(int roundIndex, int boutIndex, UUID winnerId) {
        int nextRound = roundIndex + 1;
        if (nextRound >= totalRounds) {
            champion = winnerId;
            return;
        }
        Bout next = rounds.get(nextRound).get(boutIndex / 2);
        if (boutIndex % 2 == 0) {
            next.playerA = winnerId;
        } else {
            next.playerB = winnerId;
        }
    }

    /**
     * Resolves any ready bout that contains a forfeited waiting player, so a
     * future opponent always receives the automatic pass without stalling the
     * bracket. Loops because resolving can populate the next round.
     */
    private void autoResolveForfeits() {
        boolean changed = true;
        while (changed) {
            changed = false;
            for (List<Bout> round : rounds) {
                for (Bout bout : round) {
                    if (bout.winnerId != null) continue;
                    if (bout.playerA == null || bout.playerB == null) continue;
                    boolean aOut = forfeited.contains(bout.playerA);
                    boolean bOut = forfeited.contains(bout.playerB);
                    if (!aOut && !bOut) continue;
                    UUID winner = aOut && !bOut ? bout.playerB
                            : bOut && !aOut ? bout.playerA
                            : bout.playerA;
                    resolveBout(bout, winner, true);
                    changed = true;
                }
            }
        }
    }

    private static String display(Function<UUID, String> nameLookup, UUID id) {
        if (id == null) return "TBD";
        if (nameLookup == null) return id.toString();
        String name = nameLookup.apply(id);
        return name != null ? name : id.toString();
    }
}
