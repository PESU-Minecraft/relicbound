package com.relicbound.util;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Persistence edge cases: the newest snapshot must win, flush must be
 * synchronous, and shutdown must not leave a debounced write in memory.
 */
class JsonSaveQueueTest {
    @TempDir
    Path tempDir;

    @AfterEach
    void resumeQueueForOtherTests() {
        JsonSaveQueue.resume();
        JsonSaveQueue.flushAll();
    }

    @Test
    void writeNowSupersedesPendingDebouncedSnapshot() throws IOException {
        Path file = tempDir.resolve("state.json");
        JsonSaveQueue.schedule(file, "{\"v\":1}");
        JsonSaveQueue.writeNow(file, "{\"v\":2}");

        assertEquals("{\"v\":2}", Files.readString(file));
        // A worker that was already in flight must not replace the newer save.
        JsonSaveQueue.flushAll();
        assertEquals("{\"v\":2}", Files.readString(file));
    }

    @Test
    void lastScheduledSnapshotWins() throws IOException {
        Path file = tempDir.resolve("quests.json");
        JsonSaveQueue.schedule(file, "{\"v\":1}");
        JsonSaveQueue.schedule(file, "{\"v\":2}");
        JsonSaveQueue.flush(file);

        assertEquals("{\"v\":2}", Files.readString(file));
        assertEquals(0, JsonSaveQueue.pendingCount());
    }

    @Test
    void shutdownWritesQueuedAndLateSchedules() throws IOException {
        Path queued = tempDir.resolve("queued.json");
        JsonSaveQueue.schedule(queued, "{\"v\":\"queued\"}");
        JsonSaveQueue.shutdown();
        assertEquals("{\"v\":\"queued\"}", Files.readString(queued));

        // A schedule that races with stop is written synchronously rather than
        // being left in the in-memory queue.
        Path late = tempDir.resolve("late.json");
        JsonSaveQueue.schedule(late, "{\"v\":\"late\"}");
        assertTrue(Files.exists(late));
        assertEquals("{\"v\":\"late\"}", Files.readString(late));
        assertEquals(0, JsonSaveQueue.pendingCount());
    }

    @Test
    void resumeAfterShutdownQueuesAndFlushesAgain() throws IOException {
        Path file = tempDir.resolve("reloaded.json");
        JsonSaveQueue.shutdown();

        // Integrated-server reload: resume() must restore the debounced worker,
        // so a new schedule is queued (not written synchronously) and the
        // subsequent flush persists it cleanly in the same JVM.
        JsonSaveQueue.resume();
        assertTrue(JsonSaveQueue.isWorkerAlive());
        JsonSaveQueue.schedule(file, "{\"v\":\"after-resume\"}");
        assertEquals(1, JsonSaveQueue.pendingCount());
        assertFalse(Files.exists(file),
                "resume() should re-enable the asynchronous debounce, not write immediately");

        JsonSaveQueue.flushAll();
        assertEquals(0, JsonSaveQueue.pendingCount());
        assertEquals("{\"v\":\"after-resume\"}", Files.readString(file));
    }
}
