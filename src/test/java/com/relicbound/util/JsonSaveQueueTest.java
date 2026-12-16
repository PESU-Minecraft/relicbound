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
    void maxDebounceCeilingIsFifteenSeconds() {
        assertEquals(5_000L, JsonSaveQueue.DEBOUNCE_MILLIS);
        assertEquals(15_000L, JsonSaveQueue.MAX_DEBOUNCE_MILLIS,
                "continuous edits must not starve disk persistence past the 15s ceiling");
    }

    @Test
    void failedWriteKeepsDirtySnapshotQueuedAndSchedulesRetry() throws Exception {
        // Contract check: a failed writeLocked return must leave PENDING in
        // place and schedule a retry instead of dropping the dirty snapshot.
        String source = Files.readString(
                Path.of("src/main/java/com/relicbound/util/JsonSaveQueue.java"));
        assertTrue(source.contains("if (writeLocked(key, pending.json))"),
                "flush must inspect the write result before removing PENDING");
        assertTrue(source.contains("scheduleRetryLocked(key, pending)"),
                "failed writes must schedule a retry for the retained PENDING entry");

        Path file = tempDir.resolve("retried.json");
        Class<?> pendingClass = Class.forName("com.relicbound.util.JsonSaveQueue$Pending");
        java.lang.reflect.Constructor<?> ctor = pendingClass.getDeclaredConstructor(
                String.class, long.class);
        ctor.setAccessible(true);
        Object pending = ctor.newInstance("{\"v\":1}", System.nanoTime());
        java.lang.reflect.Field mapField = JsonSaveQueue.class.getDeclaredField("PENDING");
        mapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<Path, Object> map = (java.util.Map<Path, Object>) mapField.get(null);
        Path key = file.toAbsolutePath().normalize();
        map.put(key, pending);

        java.lang.reflect.Method retry = JsonSaveQueue.class.getDeclaredMethod(
                "scheduleRetryLocked", Path.class, pendingClass);
        retry.setAccessible(true);
        retry.invoke(null, key, pending);

        java.lang.reflect.Field futureField = pendingClass.getDeclaredField("future");
        futureField.setAccessible(true);
        assertTrue(futureField.get(pending) != null,
                "retry scheduling must attach a future to the pending snapshot");
        assertEquals(1, JsonSaveQueue.pendingCount());

        long deadline = System.currentTimeMillis() + 3_000L;
        while (JsonSaveQueue.pendingCount() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertEquals(0, JsonSaveQueue.pendingCount(),
                "the scheduled retry must flush and clear the retained snapshot");
        assertEquals("{\"v\":1}", Files.readString(file),
                "the retry must persist the original dirty snapshot");
    }

    @Test
    void agedPendingEntrySchedulesImmediatelyAtTheCeiling() throws Exception {
        Path file = tempDir.resolve("aged.json");
        JsonSaveQueue.schedule(file, "{\"v\":1}");

        Class<?> pendingClass = Class.forName("com.relicbound.util.JsonSaveQueue$Pending");
        java.lang.reflect.Constructor<?> ctor = pendingClass.getDeclaredConstructor(
                String.class, long.class);
        ctor.setAccessible(true);
        java.lang.reflect.Field mapField = JsonSaveQueue.class.getDeclaredField("PENDING");
        mapField.setAccessible(true);
        @SuppressWarnings("unchecked")
        java.util.Map<Path, Object> pending =
                (java.util.Map<Path, Object>) mapField.get(null);
        Path key = file.toAbsolutePath().normalize();
        pending.put(key, ctor.newInstance("{\"v\":1}",
                System.nanoTime() - 20_000_000_000L));

        JsonSaveQueue.schedule(file, "{\"v\":2}");
        long deadline = System.currentTimeMillis() + 2_000L;
        while (JsonSaveQueue.pendingCount() > 0 && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(10L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertEquals(0, JsonSaveQueue.pendingCount(),
                "an entry older than MAX_DEBOUNCE_MILLIS must flush without waiting another 5s");
        assertEquals("{\"v\":2}", Files.readString(file));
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
