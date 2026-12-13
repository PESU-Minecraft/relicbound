package com.relicbound.tournament;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.core.BlockPos;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * A parkour map bundled with the mod. The manifest lives at
 * {@code /data/relicbound/parkour/courses.json} and describes where each
 * course spawns players, where its sequential checkpoints are, and where the
 * finish pad sits.
 *
 * <p>Two delivery modes are supported:
 * <ul>
 *   <li><b>Structure paste</b> ({@code preloaded == false}): coordinates are
 *       relative to the structure's minimum corner, exactly like a structure
 *       block's relative offsets. The manager adds the paste origin when it
 *       converts them to world positions.</li>
 *   <li><b>Preloaded dimension</b> ({@code preloaded == true}): the course
 *       already exists in the configured {@link #dimension()}, so coordinates
 *       are absolute world coordinates and the manager never pastes, clears
 *       or overwrites a single block.</li>
 * </ul>
 *
 * <p>This record deliberately does not touch {@code RelicboundMod} statics
 * so it can be loaded by plain JUnit tests without bootstrapping Minecraft.
 */
public record ParkourCourse(
        String id,
        String name,
        String structure,
        Point spawn,
        List<Checkpoint> checkpoints,
        Finish finish,
        int globalFallBelowY,
        boolean resetOnLava,
        boolean resetOnWater,
        String dimension,
        boolean preloaded,
        String fallbackStructure) {

    private static final Logger LOGGER = LoggerFactory.getLogger(ParkourCourse.class);
    private static final Gson GSON = new GsonBuilder().create();
    private static final String MANIFEST_RESOURCE = "/data/relicbound/parkour/courses.json";

    /** Dimension used by Option 1 preloaded courses. */
    public static final String DEFAULT_DIMENSION = "relicbound:parkour";

    /** Finish pads smaller than this (or missing a radius) get a 3-block radius. */
    public static final double DEFAULT_FINISH_RADIUS = 3.0;

    /**
     * Minimum horizontal detection radius used at the finish. A pad narrower
     * than 7 blocks would otherwise be easy to miss when landing on its edge.
     */
    public static final double MIN_FINISH_DETECTION_RADIUS = 3.5;

    /**
     * Generous, jump-friendly finish test shared by tournament races and solo
     * practice: within {@code max(radius, 3.5)} blocks horizontally and between
     * two blocks below and four above the pad's feet-level Y.
     */
    public static boolean isWithinFinish(int px, int py, int pz,
                                         int fx, int fy, int fz, double radius) {
        int dy = py - fy;
        if (dy < -2 || dy > 4) return false;
        double r = Math.max(radius, MIN_FINISH_DETECTION_RADIUS);
        double dx = px - fx;
        double dz = pz - fz;
        return dx * dx + dz * dz <= r * r;
    }

    /** Horizontal checkpoint radius (blocks) shared by races and practice. */
    public static final double CHECKPOINT_RADIUS = 3.5;
    /** Maximum steps above a checkpoint plate that still count as standing on it. */
    public static final double CHECKPOINT_MAX_ABOVE = 4.0;
    /** Maximum steps below a checkpoint plate that still count as landing on it. */
    public static final double CHECKPOINT_MAX_BELOW = 2.0;

    /**
     * Generous checkpoint test used by both tournament races and solo practice.
     * A player walking or jumping onto a gate pressure plate (the plate block is
     * at {@code cp.getY()}, so their feet are one block higher) must always
     * trigger. Horizontal distance uses the block coordinates directly, so a
     * wide 4-block gap is deliberately excluded.
     */
    public static boolean isAtCheckpoint(double px, double py, double pz, BlockPos cp) {
        if (cp == null) return false;
        double dx = px - cp.getX();
        double dz = pz - cp.getZ();
        if (dx * dx + dz * dz > CHECKPOINT_RADIUS * CHECKPOINT_RADIUS) return false;
        double dy = py - cp.getY();
        return dy >= -CHECKPOINT_MAX_BELOW && dy <= CHECKPOINT_MAX_ABOVE;
    }

    public ParkourCourse {
        // Gson may hand us a null list for a hand-edited manifest.
        checkpoints = checkpoints == null ? List.of() : List.copyOf(checkpoints);
    }

    public record Point(int x, int y, int z, float yaw, float pitch) {
    }

    public record Checkpoint(int x, int y, int z, float yaw, int fallBelowY) {
    }

    public record Finish(int x, int y, int z, double radius) {
    }

    public record Manifest(List<ParkourCourse> courses) {
    }

    /**
     * Reads, sanitizes and returns every bundled course. Never throws: a missing
     * or malformed manifest logs a warning and yields an empty list so the
     * tournament falls back to the procedural Sky Gauntlet.
     */
    public static List<ParkourCourse> loadAll() {
        try (InputStream in = ParkourCourse.class.getResourceAsStream(MANIFEST_RESOURCE)) {
            if (in == null) {
                LOGGER.warn("[Parkour] Course manifest {} is missing; using the procedural course.", MANIFEST_RESOURCE);
                return List.of();
            }
            Manifest manifest = GSON.fromJson(
                    new InputStreamReader(in, StandardCharsets.UTF_8), Manifest.class);
            if (manifest == null || manifest.courses() == null) {
                LOGGER.warn("[Parkour] Course manifest {} is empty or invalid.", MANIFEST_RESOURCE);
                return List.of();
            }
            List<ParkourCourse> courses = new ArrayList<>();
            for (ParkourCourse course : manifest.courses()) {
                ParkourCourse clean = sanitize(course);
                if (clean != null) courses.add(clean);
            }
            return List.copyOf(courses);
        } catch (Exception e) {
            LOGGER.warn("[Parkour] Failed to read course manifest {} — using the procedural course.",
                    MANIFEST_RESOURCE, e);
            return List.of();
        }
    }

    private static ParkourCourse sanitize(ParkourCourse course) {
        if (course == null || course.id() == null || course.id().isBlank()) {
            LOGGER.warn("[Parkour] Skipping a course with a blank id.");
            return null;
        }
        String id = course.id().trim();
        String name = course.name() == null || course.name().isBlank() ? id : course.name().trim();
        String dimension = course.dimension() == null || course.dimension().isBlank()
                ? DEFAULT_DIMENSION : course.dimension().trim();
        String fallback = course.fallbackStructure() == null || course.fallbackStructure().isBlank()
                ? "" : course.fallbackStructure().trim();
        String structure = course.structure() == null || course.structure().isBlank()
                ? "" : course.structure().trim();
        if (structure.isEmpty() && course.preloaded() && !fallback.isEmpty()) {
            structure = fallback;
        }
        if (structure.isEmpty() && !course.preloaded()) {
            LOGGER.warn("[Parkour] Skipping course '{}': no structure id.", id);
            return null;
        }
        if (course.spawn() == null) {
            LOGGER.warn("[Parkour] Skipping course '{}': no spawn point.", id);
            return null;
        }
        if (course.finish() == null) {
            LOGGER.warn("[Parkour] Skipping course '{}': no finish point.", id);
            return null;
        }
        Finish finish = course.finish();
        if (!(finish.radius() > 0.0) || Double.isNaN(finish.radius()) || Double.isInfinite(finish.radius())) {
            finish = new Finish(finish.x(), finish.y(), finish.z(), DEFAULT_FINISH_RADIUS);
        }
        Point spawn = course.spawn();
        if (Float.isNaN(spawn.pitch()) || Float.isInfinite(spawn.pitch())) {
            spawn = new Point(spawn.x(), spawn.y(), spawn.z(), spawn.yaw(), 0.0f);
        }
        return new ParkourCourse(id, name, structure, spawn,
                course.checkpoints(), finish, course.globalFallBelowY(),
                course.resetOnLava(), course.resetOnWater(),
                dimension, course.preloaded(), fallback);
    }

    /** Case-insensitive, trimmed lookup by manifest id. */
    public static Optional<ParkourCourse> findById(String id) {
        if (id == null) return Optional.empty();
        String needle = id.trim().toLowerCase(Locale.ROOT);
        if (needle.isEmpty()) return Optional.empty();
        for (ParkourCourse course : loadAll()) {
            if (course.id().toLowerCase(Locale.ROOT).equals(needle)) {
                return Optional.of(course);
            }
        }
        return Optional.empty();
    }

    /** Manifest ids in file order, for command suggestions. */
    public static List<String> availableIds() {
        List<ParkourCourse> courses = loadAll();
        List<String> ids = new ArrayList<>(courses.size());
        for (ParkourCourse course : courses) {
            ids.add(course.id());
        }
        return List.copyOf(ids);
    }
}
