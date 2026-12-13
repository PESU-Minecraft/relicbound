package com.relicbound.util;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UidDedupeTest {
    @Test
    void firstSightingIsLegalSecondIsDuplicate() {
        Set<String> seen = new HashSet<>();
        assertFalse(UidDedupe.isDuplicate(seen, "abc"));
        assertFalse(UidDedupe.isDuplicate(seen, "def"));
        assertTrue(UidDedupe.isDuplicate(seen, "abc"));
    }

    @Test
    void emptyAndNullUidsCannotBeFingerprinted() {
        Set<String> seen = new HashSet<>();
        assertFalse(UidDedupe.isDuplicate(seen, null));
        assertFalse(UidDedupe.isDuplicate(seen, ""));
        assertTrue(seen.isEmpty());
    }

    @Test
    void reclaimedUidsAreRejected() {
        Set<String> reclaimed = Set.of("gone");
        assertTrue(UidDedupe.isReclaimed(reclaimed, "gone"));
        assertFalse(UidDedupe.isReclaimed(reclaimed, "live"));
        assertFalse(UidDedupe.isReclaimed(reclaimed, ""));
        assertFalse(UidDedupe.isReclaimed(reclaimed, null));
    }
}
