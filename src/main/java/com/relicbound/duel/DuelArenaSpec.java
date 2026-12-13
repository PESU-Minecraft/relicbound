package com.relicbound.duel;

import net.minecraft.core.BlockPos;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Definition of a duel arena: a bundled structure, one of the two procedural
 * arenas, or an admin-created world-bound arena.
 *
 * <p>Coordinates in this class are <em>relative to the paste origin</em>, the
 * same convention used by structure blocks. {@link DuelArenaPool} translates
 * them into world coordinates for each of the eight sky slots.</p>
 *
 * <p>Fields are intentionally public and non-final so the admin CRUD layer can
 * serialise the object with Gson. Treat a spec as immutable once it has been
 * handed to a live {@link DuelArenaSlot} — {@link #copy()} exists for that
 * reason.</p>
 */
public class DuelArenaSpec {

    /** Stable id used by commands, config and kits. */
    public String id;
    public String displayName;
    /** Item id used by menus, e.g. {@code minecraft:blaze_powder}. */
    public String iconItemId;

    /**
     * Structure id relative to the {@code relicbound} namespace, e.g.
     * {@code pvp_arena/fire}. {@code null} for procedural arenas.
     */
    public String structure;

    public int sizeX;
    public int sizeY;
    public int sizeZ;

    /** Spawn points relative to the paste origin. */
    public BlockPos spawn1Rel;
    public float spawn1Yaw;
    public BlockPos spawn2Rel;
    public float spawn2Yaw;
    public BlockPos spectatorRel;

    /**
     * Y level (relative to the origin) below which a sumo player is eliminated.
     * {@code -1} for arenas that do not use a kill plane.
     */
    public int sumoKillRelY = -1;

    /** Whether players may place/break blocks during a round. */
    public boolean allowBuilding;

    public boolean enabled = true;

    // ------------------------------------------------------------------
    // Admin world-bound mode (/duels create + /duels set <name> <1|2>)
    // ------------------------------------------------------------------

    /** When true the arena lives at fixed world coordinates, not a sky slot. */
    public boolean worldBound;
    /** Dimension id, e.g. {@code minecraft:overworld}. */
    public String dimension;
    public BlockPos worldPos1;
    public float worldYaw1;
    public BlockPos worldPos2;
    public float worldYaw2;

    /** Gson. */
    public DuelArenaSpec() {
    }

    public DuelArenaSpec(String id, String displayName, String iconItemId,
                         String structure, int sizeX, int sizeY, int sizeZ) {
        this.id = id;
        this.displayName = displayName == null || displayName.isBlank() ? id : displayName;
        this.iconItemId = iconItemId;
        this.structure = structure;
        this.sizeX = sizeX;
        this.sizeY = sizeY;
        this.sizeZ = sizeZ;
    }

    // ------------------------------------------------------------------
    // Basic queries
    // ------------------------------------------------------------------

    public boolean isProcedural() {
        return structure == null || structure.isBlank();
    }

    public boolean isWorldBound() {
        return worldBound;
    }

    /** Fully qualified structure id for the structure manager. */
    public String structureId() {
        if (isProcedural()) return null;
        String raw = structure.trim();
        return raw.contains(":") ? raw : "relicbound:" + raw;
    }

    public BlockPos centerRel() {
        return new BlockPos(sizeX / 2, 0, sizeZ / 2);
    }

    /**
     * Minimum world corner for a world-bound arena. The two admin spawn points
     * are expanded by a small margin so players cannot immediately walk out of
     * the recorded volume.
     */
    public BlockPos worldBoundMin() {
        if (!worldBound || worldPos1 == null || worldPos2 == null) {
            return worldPos1 == null ? BlockPos.ZERO : worldPos1;
        }
        int minX = Math.min(worldPos1.getX(), worldPos2.getX()) - 8;
        int maxX = Math.max(worldPos1.getX(), worldPos2.getX()) + 8;
        int minZ = Math.min(worldPos1.getZ(), worldPos2.getZ()) - 8;
        int maxZ = Math.max(worldPos1.getZ(), worldPos2.getZ()) + 8;
        int minY = Math.min(worldPos1.getY(), worldPos2.getY()) - 2;
        int maxY = Math.max(worldPos1.getY(), worldPos2.getY()) + 40;
        sizeX = Math.max(16, maxX - minX + 1);
        sizeZ = Math.max(16, maxZ - minZ + 1);
        sizeY = Math.max(32, maxY - minY + 1);
        return new BlockPos(minX, minY, minZ);
    }

    /** Recomputes relative spawns after both world points are known. */
    public void recomputeWorldBoundGeometry() {
        if (!worldBound || worldPos1 == null || worldPos2 == null) return;
        BlockPos min = worldBoundMin();
        spawn1Rel = worldPos1.subtract(min);
        spawn2Rel = worldPos2.subtract(min);
        spawn1Yaw = worldYaw1;
        spawn2Yaw = worldYaw2;
        int midY = Math.max(spawn1Rel.getY(), spawn2Rel.getY()) + 12;
        spectatorRel = new BlockPos(
                (spawn1Rel.getX() + spawn2Rel.getX()) / 2,
                Math.min(sizeY - 2, midY),
                (spawn1Rel.getZ() + spawn2Rel.getZ()) / 2);
        sumoKillRelY = -1;
    }

    public boolean isValid() {
        return id != null && !id.isBlank()
                && sizeX > 0 && sizeY > 0 && sizeZ > 0
                && spawn1Rel != null && spawn2Rel != null
                && (worldBound || spectatorRel != null);
    }

    public DuelArenaSpec copy() {
        DuelArenaSpec out = new DuelArenaSpec();
        out.id = id;
        out.displayName = displayName;
        out.iconItemId = iconItemId;
        out.structure = structure;
        out.sizeX = sizeX;
        out.sizeY = sizeY;
        out.sizeZ = sizeZ;
        out.spawn1Rel = spawn1Rel;
        out.spawn1Yaw = spawn1Yaw;
        out.spawn2Rel = spawn2Rel;
        out.spawn2Yaw = spawn2Yaw;
        out.spectatorRel = spectatorRel;
        out.sumoKillRelY = sumoKillRelY;
        out.allowBuilding = allowBuilding;
        out.enabled = enabled;
        out.worldBound = worldBound;
        out.dimension = dimension;
        out.worldPos1 = worldPos1;
        out.worldYaw1 = worldYaw1;
        out.worldPos2 = worldPos2;
        out.worldYaw2 = worldYaw2;
        return out;
    }

    // ------------------------------------------------------------------
    // Built-in pool
    // ------------------------------------------------------------------

    public static final String FIRE = "fire";
    public static final String ICE = "ice";
    public static final String PLAINS = "plains";
    public static final String WATER = "water";
    public static final String FLAT_PRACTICE = "flat_practice";
    public static final String SUMO_RING = "sumo_ring";

    private static final Map<String, DuelArenaSpec> BUILT_INS = createBuiltIns();

    private static Map<String, DuelArenaSpec> createBuiltIns() {
        Map<String, DuelArenaSpec> out = new LinkedHashMap<>();
        add(out, structureArena(FIRE, "Fire Arena", "minecraft:blaze_powder",
                "pvp_arena/fire", 76, 31, 79, false));
        add(out, structureArena(ICE, "Ice Arena", "minecraft:blue_ice",
                "pvp_arena/ice", 85, 43, 84, false));
        add(out, structureArena(PLAINS, "Plains Arena", "minecraft:grass_block",
                "pvp_arena/plains", 79, 34, 80, true));
        add(out, structureArena(WATER, "Water Arena", "minecraft:heart_of_the_sea",
                "pvp_arena/water", 77, 30, 70, false));
        add(out, flatPractice());
        add(out, sumoRing());
        return Collections.unmodifiableMap(out);
    }

    private static DuelArenaSpec structureArena(String id, String name, String icon,
                                                String structure, int sizeX, int sizeY, int sizeZ,
                                                boolean allowBuilding) {
        DuelArenaSpec spec = new DuelArenaSpec(id, name, icon, structure, sizeX, sizeY, sizeZ);
        int cx = sizeX / 2;
        int cz = sizeZ / 2;
        // The bundled arenas share a flat centre plateau. Opposing spawns sit
        // five blocks either side of centre and face inward along the X axis.
        spec.spawn1Rel = new BlockPos(cx - 5, 7, cz);
        spec.spawn1Yaw = -90.0f; // east
        spec.spawn2Rel = new BlockPos(cx + 5, 7, cz);
        spec.spawn2Yaw = 90.0f; // west
        spec.spectatorRel = new BlockPos(cx, 16, cz);
        spec.sumoKillRelY = -1;
        spec.allowBuilding = allowBuilding;
        spec.enabled = true;
        return spec;
    }

    private static DuelArenaSpec flatPractice() {
        DuelArenaSpec spec = new DuelArenaSpec(FLAT_PRACTICE, "Flat Practice",
                "minecraft:smooth_quartz", null, 41, 22, 41);
        // Spawns are 24 blocks apart along X, at z = 20, facing each other.
        spec.spawn1Rel = new BlockPos(8, 4, 20);
        spec.spawn1Yaw = -90.0f; // east
        spec.spawn2Rel = new BlockPos(32, 4, 20);
        spec.spawn2Yaw = 90.0f; // west
        spec.spectatorRel = new BlockPos(20, 16, 20);
        spec.sumoKillRelY = -1;
        spec.allowBuilding = true;
        spec.enabled = true;
        return spec;
    }

    private static DuelArenaSpec sumoRing() {
        DuelArenaSpec spec = new DuelArenaSpec(SUMO_RING, "Sumo Ring",
                "minecraft:sandstone", null, 29, 18, 29);
        // Ring centre is (14, 8, 14); spawns are eight blocks apart.
        spec.spawn1Rel = new BlockPos(10, 9, 14);
        spec.spawn1Yaw = -90.0f; // east
        spec.spawn2Rel = new BlockPos(18, 9, 14);
        spec.spawn2Yaw = 90.0f; // west
        spec.spectatorRel = new BlockPos(14, 14, 14);
        spec.sumoKillRelY = 5;
        spec.allowBuilding = false;
        spec.enabled = true;
        return spec;
    }

    private static void add(Map<String, DuelArenaSpec> map, DuelArenaSpec spec) {
        map.put(spec.id, spec);
    }

    /** Built-in specs keyed by id, in display order. */
    public static Map<String, DuelArenaSpec> builtIns() {
        return BUILT_INS;
    }

    /** Copies of every built-in spec so callers can toggle them freely. */
    public static List<DuelArenaSpec> builtInList() {
        List<DuelArenaSpec> out = new ArrayList<>(BUILT_INS.size());
        for (DuelArenaSpec spec : BUILT_INS.values()) out.add(spec.copy());
        return out;
    }

    /** Fresh copy of a built-in spec, or {@code null} when unknown. */
    public static DuelArenaSpec builtIn(String id) {
        if (id == null) return null;
        DuelArenaSpec spec = BUILT_INS.get(id.trim().toLowerCase(Locale.ROOT));
        return spec == null ? null : spec.copy();
    }

    public static boolean isBuiltInId(String id) {
        return id != null && BUILT_INS.containsKey(id.trim().toLowerCase(Locale.ROOT));
    }

    @Override
    public String toString() {
        return "DuelArenaSpec{" + id + ", " + sizeX + "x" + sizeY + "x" + sizeZ
                + (worldBound ? ", worldBound" : "") + "}";
    }
}
