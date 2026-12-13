package com.relicbound.util;
import com.relicbound.RelicboundMod;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Debounced, asynchronous JSON persistence.
 *
 * <p>Calls to {@link #schedule(Path, String)} snapshot the JSON on the calling
 * (server) thread and hand the expensive disk write to one daemon worker.
 * Repeated schedules for the same file are collapsed into a single write five
 * seconds after the last change. Every write still uses a temp file plus an
 * atomic move, so a crash can never leave a half-written save behind.</p>
 *
 * <p>{@link #flushAll()} is called from SERVER_STOPPING and writes every
 * pending snapshot synchronously before the server process exits.</p>
 */
public final class JsonSaveQueue {
    public static final long DEBOUNCE_MILLIS = 5_000L;

    private static final ScheduledExecutorService EXECUTOR =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "relicbound-json-save");
                t.setDaemon(true);
                return t;
            });

    private static final Map<Path, Pending> PENDING = new ConcurrentHashMap<>();
    /**
     * Serialises removal + write of one path. Holding this for the whole
     * "take snapshot, then write" sequence is what prevents a scheduled worker
     * that started before {@link #writeNow} from overwriting the newer save
     * after it.
     */
    private static final Object WRITE_LOCK = new Object();
    /** Set by {@link #shutdown()} so late schedules are written synchronously. */
    private static volatile boolean shuttingDown = false;

    private JsonSaveQueue() {
    }

    private static final class Pending {
        final String json;
        volatile ScheduledFuture<?> future;

        Pending(String json) {
            this.json = json;
        }
    }

    /** Schedules a debounced write, replacing any earlier snapshot for the same file. */
    public static void schedule(Path path, String json) {
        if (path == null || json == null) return;
        Path key = path.toAbsolutePath().normalize();
        if (shuttingDown) {
            // No worker can be relied on during stop; write synchronously.
            writeNowChecked(key, json);
            return;
        }
        Pending next = new Pending(json);
        Pending previous = PENDING.put(key, next);
        if (previous != null && previous.future != null) {
            previous.future.cancel(false);
        }
        try {
            next.future = EXECUTOR.schedule(() -> flush(key), DEBOUNCE_MILLIS, TimeUnit.MILLISECONDS);
        } catch (RuntimeException e) {
            // A rejected task (shutdown) must not lose the data.
            PENDING.remove(key, next);
            writeChecked(key, json);
        }
    }

    /** Drops a pending snapshot without writing it (used before a synchronous save). */
    public static void cancel(Path path) {
        if (path == null) return;
        synchronized (WRITE_LOCK) {
            Pending removed = PENDING.remove(path.toAbsolutePath().normalize());
            if (removed != null && removed.future != null) removed.future.cancel(false);
        }
    }

    /** Writes one pending snapshot immediately (no-op when nothing is queued). */
    public static void flush(Path path) {
        if (path == null) return;
        Path key = path.toAbsolutePath().normalize();
        synchronized (WRITE_LOCK) {
            Pending pending = PENDING.remove(key);
            if (pending == null) return;
            if (pending.future != null) pending.future.cancel(false);
            writeLocked(key, pending.json);
        }
    }

    /** Writes every pending snapshot synchronously. Safe to call from SERVER_STOPPING. */
    public static void flushAll() {
        List<Path> keys = new ArrayList<>(PENDING.keySet());
        for (Path key : keys) {
            synchronized (WRITE_LOCK) {
                Pending pending = PENDING.remove(key);
                if (pending == null) continue;
                if (pending.future != null) pending.future.cancel(false);
                writeLocked(key, pending.json);
            }
        }
        // Wait for any write that was already in flight on the worker thread
        // before the caller lets the JVM exit.
        synchronized (WRITE_LOCK) {
            // Barrier only; writeLocked() holds this lock for the whole file move.
        }
    }

    /**
     * Final shutdown flush. Sets a flag first so a schedule that races with
     * server stop is written synchronously instead of being left in memory.
     */
    public static void shutdown() {
        shuttingDown = true;
        flushAll();
    }

    /** Re-enables the asynchronous worker for an integrated-server reload in the same JVM. */
    public static void resume() {
        shuttingDown = false;
    }

    /**
     * Cancels any queued snapshot for this path and writes {@code json} now.
     * Used for lifecycle boundaries (server start/stop) and crash-critical
     * writes such as the tournament vault, where deferring is unsafe.
     */
    public static void writeNow(Path path, String json) {
        writeNowChecked(path, json);
    }

    /** Same as {@link #writeNow} but reports success (used by the crash vault). */
    public static boolean writeNowChecked(Path path, String json) {
        if (path == null || json == null) return false;
        Path key = path.toAbsolutePath().normalize();
        synchronized (WRITE_LOCK) {
            Pending pending = PENDING.remove(key);
            if (pending != null && pending.future != null) pending.future.cancel(false);
            // The caller's JSON is the newest snapshot; a worker that already
            // removed the old pending entry is either waiting for this lock or
            // has finished, so it can never write stale data after us.
            return writeLocked(key, json);
        }
    }

    /** Lightweight round-trip check used by {@code /relic selftest}. */
    public static String selfTest(Path testPath) {
        try {
            String payload = "{\"selftest\":true,\"at\":" + System.currentTimeMillis() + "}";
            schedule(testPath, payload);
            if (pendingCount() <= 0) return "FAIL save queue (nothing queued)";
            flushAll();
            if (pendingCount() != 0) return "FAIL save queue (pending after flush)";
            String read = Files.readString(testPath);
            Files.deleteIfExists(testPath);
            Files.deleteIfExists(testPath.resolveSibling(testPath.getFileName() + ".tmp"));
            boolean ok = payload.equals(read) && isWorkerAlive();
            return (ok ? "PASS" : "FAIL") + " save queue (debounce="
                    + (DEBOUNCE_MILLIS / 1000) + "s, worker=" + (isWorkerAlive() ? "up" : "down") + ")";
        } catch (Exception e) {
            return "FAIL save queue (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
        }
    }

    public static int pendingCount() {
        return PENDING.size();
    }

    public static boolean isWorkerAlive() {
        return !EXECUTOR.isShutdown();
    }

    private static boolean writeChecked(Path path, String json) {
        synchronized (WRITE_LOCK) {
            return writeLocked(path, json);
        }
    }

    /** Caller must hold {@link #WRITE_LOCK}. */
    private static boolean writeLocked(Path path, String json) {
        try {
            Files.createDirectories(path.getParent());
            Path temp = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(temp, json);
            try {
                Files.move(temp, path,
                        StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException e) {
            RelicboundMod.LOGGER.error("Failed to save {}", path, e);
            return false;
        }
    }
}
