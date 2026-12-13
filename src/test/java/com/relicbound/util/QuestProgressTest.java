package com.relicbound.util;

import com.relicbound.quest.QuestManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class QuestProgressTest {
    @Test
    void advanceClampsToTarget() {
        assertEquals(5, QuestProgress.advance(0, 5, 30));
        assertEquals(30, QuestProgress.advance(25, 10, 30));
        assertEquals(30, QuestProgress.advance(30, 10, 30));
    }

    @Test
    void advanceNeverRegresses() {
        assertEquals(10, QuestProgress.advance(10, 0, 30));
        assertEquals(10, QuestProgress.advance(10, -5, 30));
        assertEquals(0, QuestProgress.advance(-5, 1, 30));
    }

    @Test
    void raiseOnlyMovesForward() {
        assertEquals(12, QuestProgress.raise(5, 12, 30));
        assertEquals(12, QuestProgress.raise(12, 5, 30));
        assertEquals(30, QuestProgress.raise(12, 99, 30));
    }

    @Test
    void completionFiresOnlyOnCrossingBoundary() {
        assertTrue(QuestProgress.completed(29, 30, 30));
        assertTrue(QuestProgress.completed(0, 1, 1));
        assertFalse(QuestProgress.completed(30, 30, 30));
        assertFalse(QuestProgress.completed(10, 20, 30));
        assertTrue(QuestProgress.isComplete(30, 30));
        assertFalse(QuestProgress.isComplete(29, 30));
        assertFalse(QuestProgress.isComplete(0, 0));
    }

    @Test
    void reloadClearsPreviousQuestState(@TempDir Path dir) throws Exception {
        Path save = dir.resolve("relicbound_quests.json");
        Files.writeString(save, "{\"uuid-old\":{\"progress\":{\"c2_slay30\":5}}}");

        QuestManager manager = new QuestManager();
        manager.loadFromPath(save, msg -> {});
        assertEquals(1, manager.loadedPlayerCount());
        assertTrue(manager.hasLoadedPlayer("uuid-old"));

        // A second load must not keep stale players from the first world.
        Files.writeString(save, "{\"uuid-new\":{\"progress\":{\"c2_slay30\":1}}}");
        manager.loadFromPath(save, msg -> {});
        assertEquals(1, manager.loadedPlayerCount());
        assertTrue(manager.hasLoadedPlayer("uuid-new"));
        assertFalse(manager.hasLoadedPlayer("uuid-old"));
    }

    @Test
    void corruptSaveIsBackedUpBeforeReset(@TempDir Path dir) throws Exception {
        Path save = dir.resolve("relicbound_quests.json");
        Files.writeString(save, "{ this is not valid json");

        QuestManager manager = new QuestManager();
        manager.loadFromPath(save, msg -> {});
        assertEquals(0, manager.loadedPlayerCount());
        assertTrue(Files.exists(save), "the original corrupt file is left for inspection");

        try (Stream<Path> files = Files.list(dir)) {
            assertTrue(files.anyMatch(p ->
                            p.getFileName().toString().startsWith("relicbound_quests.json.corrupt.")),
                    "a timestamped corrupt copy should be written before resetting");
        }
    }
}
