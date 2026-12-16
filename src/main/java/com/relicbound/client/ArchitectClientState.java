package com.relicbound.client;
import com.relicbound.net.ArchitectSyncPayload;

import net.minecraft.core.BlockPos;

/** Latest server-authoritative builder state, cached for the client GUI and ghost preview. */
public final class ArchitectClientState {
    private static volatile ArchitectSyncPayload current = ArchitectSyncPayload.empty();
    private static volatile int version = 0;

    public static boolean set(ArchitectSyncPayload payload) {
        ArchitectSyncPayload previous = current;
        current = payload;
        if (!payload.equals(previous)) {
            version++;
            return true;
        }
        return false;
    }

    /** Clears all cached builder state (fill corners, material, shape, size, mode) on disconnect. */
    public static void reset() {
        current = ArchitectSyncPayload.empty();
        version++;
    }

    public static ArchitectSyncPayload get() {
        return current;
    }

    public static int version() {
        return version;
    }

    public static BlockPos parsePos(String value) {
        if (value == null || value.isBlank()) return null;
        String[] parts = value.split(",");
        if (parts.length != 3) return null;
        try {
            return new BlockPos(Integer.parseInt(parts[0].trim()),
                    Integer.parseInt(parts[1].trim()),
                    Integer.parseInt(parts[2].trim()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static String formatPos(BlockPos pos) {
        return pos == null ? "" : pos.getX() + "," + pos.getY() + "," + pos.getZ();
    }

    private ArchitectClientState() {}
}
