package com.relicbound.util;

import java.util.Set;

/**
 * Pure anti-dupe fingerprint rules for relic instance UIDs.
 */
public final class UidDedupe {
    private UidDedupe() {
    }

    /**
     * Registers {@code uid} in the per-scan ledger.
     *
     * @return true when the same non-empty UID was already seen this scan
     *         (i.e. this stack is a duplicate); empty/null UIDs are never
     *         treated as duplicates because they cannot be fingerprinted.
     */
    public static boolean isDuplicate(Set<String> seenThisScan, String uid) {
        if (uid == null || uid.isEmpty()) return false;
        return !seenThisScan.add(uid);
    }

    /** Reclaimed instance UIDs must never re-enter the pool. */
    public static boolean isReclaimed(Set<String> reclaimedUids, String uid) {
        return uid != null && !uid.isEmpty() && reclaimedUids.contains(uid);
    }
}
