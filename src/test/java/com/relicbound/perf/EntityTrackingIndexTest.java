package com.relicbound.perf;

import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure unit tests for the per-{@code ChunkMap} online-player chunk index. The
 * fake players are allocated without running the {@code ServerPlayer}
 * constructor; the index only reads {@code getX()} and {@code getZ()}.
 */
class EntityTrackingIndexTest {
    private static int nextEntityId = 1;

    @BeforeAll
    static void bootstrapMinecraft() {
        // Loading ServerPlayer/Entity initializes vanilla registries, which
        // requires the shared Minecraft bootstrap in plain JUnit.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void rebuildBucketsPlayersByChunkAndFlattensThem() throws Exception {
        EntityTrackingIndex index = new EntityTrackingIndex();
        assertFalse(index.isBuilt(), "a fresh index must not report built");

        ServerPlayer alice = fakePlayer(0.5, 64.0, 0.5);       // chunk 0,0
        ServerPlayer bob = fakePlayer(8.5, 64.0, 1.5);         // chunk 0,0
        ServerPlayer carol = fakePlayer(-0.5, 64.0, -16.5);    // chunk -1,-2
        ServerPlayer dave = fakePlayer(32.5, 64.0, 48.5);      // chunk 2,3
        index.rebuild(List.of(alice, bob, carol, dave));

        assertTrue(index.isBuilt(), "rebuild must mark the index built");
        assertEquals(3, index.bucketCount(), "three distinct player chunks must make three buckets");
        assertEquals(4, index.flatPlayerCount(), "every player must appear once in the flat list");

        ObjectArrayList<ServerPlayer> origin = index.playersInChunk(0, 0);
        assertNotNull(origin, "chunk 0,0 must have a bucket");
        assertEquals(2, origin.size(), "both origin-chunk players must be bucketed together");
        assertTrue(origin.contains(alice) && origin.contains(bob));
        assertNull(index.playersInChunk(99, 99), "unknown chunks must return null");

        ObjectArrayList<ServerPlayer> neg = index.playersInChunk(-1, -2);
        assertNotNull(neg, "negative chunk coordinates must bucket correctly");
        assertEquals(1, neg.size());
        assertSame(carol, neg.get(0));
        assertSame(dave, index.playersInChunk(2, 3).get(0));

        List<ServerPlayer> flat = new ArrayList<>();
        for (int i = 0; i < index.flatPlayerCount(); i++) flat.add(index.flatPlayerAt(i));
        assertTrue(flat.containsAll(List.of(alice, bob, carol, dave)),
                "flat player list must include every rebuilt player");
        assertEquals(4, flat.size());
    }

    @Test
    void radiusQueryAroundEntityChunkOnlyReturnsNearbyBuckets() throws Exception {
        EntityTrackingIndex index = new EntityTrackingIndex();
        ServerPlayer centerChunk = fakePlayer(0.5, 64.0, 0.5);          // 0,0
        ServerPlayer edgeChunk = fakePlayer(3 * 16 + 0.5, 64.0, 0.5);    // 3,0
        ServerPlayer diagonal = fakePlayer(3 * 16 + 0.5, 64.0, 2 * 16 + 0.5); // 3,2
        ServerPlayer farChunk = fakePlayer(100 * 16 + 0.5, 64.0, 0.5);   // 100,0
        index.rebuild(List.of(centerChunk, edgeChunk, diagonal, farChunk));

        int entityChunkX = 1;
        int entityChunkZ = 1;
        int chunkRadius = 2;
        List<ServerPlayer> nearby = new ArrayList<>();
        for (int i = 0; i < index.bucketCount(); i++) {
            long key = index.chunkKeyAt(i);
            int cx = ChunkPos.getX(key);
            int cz = ChunkPos.getZ(key);
            if (Math.abs(cx - entityChunkX) > chunkRadius
                    || Math.abs(cz - entityChunkZ) > chunkRadius) {
                continue;
            }
            ObjectArrayList<ServerPlayer> bucket = index.bucketAt(i);
            for (int j = 0; j < bucket.size(); j++) nearby.add(bucket.get(j));
        }

        assertTrue(nearby.contains(centerChunk), "(0,0) must be inside a radius-2 square around (1,1)");
        assertTrue(nearby.contains(edgeChunk), "(3,0) is exactly on the chunk-square border");
        assertTrue(nearby.contains(diagonal), "(3,2) must be inside the square");
        assertFalse(nearby.contains(farChunk), "(100,0) must be excluded from a radius-2 query");
        assertEquals(3, nearby.size(), "radius query must return exactly the three nearby players");
    }

    @Test
    void fullRebuildClearsStaleTeleportsDisconnectsAndDimensionSwaps() throws Exception {
        EntityTrackingIndex index = new EntityTrackingIndex();
        ServerPlayer player = fakePlayer(0.5, 64.0, 0.5); // chunk 0,0
        index.rebuild(List.of(player));
        assertEquals(1, index.bucketCount());
        assertNotNull(index.playersInChunk(0, 0));

        // Teleport: same player object, new chunk on the next tick's rebuild.
        moveFakePlayer(player, 20 * 16 + 0.5, 64.0, 5 * 16 + 0.5);
        index.rebuild(List.of(player));
        assertNull(index.playersInChunk(0, 0),
                "old chunk bucket must be cleared after a teleport rebuild");
        assertNotNull(index.playersInChunk(20, 5),
                "new chunk bucket must hold the teleported player");
        assertSame(player, index.playersInChunk(20, 5).get(0));
        assertEquals(1, index.flatPlayerCount());

        // Disconnect: player list becomes empty; no stale bucket remains.
        index.rebuild(List.of());
        assertTrue(index.isBuilt());
        assertEquals(0, index.bucketCount(), "disconnect rebuild must leave no active buckets");
        assertEquals(0, index.flatPlayerCount(), "disconnect rebuild must empty the flat list");
        assertNull(index.playersInChunk(20, 5), "disconnected player bucket must be gone");

        // Dimension swap: each dimension owns its own index. The old-dimension
        // index is rebuilt from an empty player list while the new dimension
        // index sees the player at the same chunk coordinates.
        EntityTrackingIndex oldDimension = new EntityTrackingIndex();
        EntityTrackingIndex newDimension = new EntityTrackingIndex();
        ServerPlayer traveller = fakePlayer(32.5, 70.0, 48.5); // chunk 2,3
        oldDimension.rebuild(List.of(traveller));
        assertNotNull(oldDimension.playersInChunk(2, 3));
        oldDimension.rebuild(List.of()); // traveller left this dimension
        newDimension.rebuild(List.of(traveller));
        assertEquals(0, oldDimension.bucketCount(),
                "old dimension index must not keep a stale dimension-swapped player");
        assertNull(oldDimension.playersInChunk(2, 3));
        assertNotNull(newDimension.playersInChunk(2, 3),
                "new dimension index must bucket the player in its own index");
        assertSame(traveller, newDimension.playersInChunk(2, 3).get(0));
    }

    @Test
    void bucketStorageIsReusedAcrossRebuildsWithoutStaleEntries() throws Exception {
        EntityTrackingIndex index = new EntityTrackingIndex();
        ServerPlayer first = fakePlayer(0.5, 64.0, 0.5);     // chunk 0,0
        ServerPlayer second = fakePlayer(16.5, 64.0, 0.5);   // chunk 1,0
        index.rebuild(List.of(first, second));

        ObjectArrayList<ServerPlayer> bucketA = index.bucketAt(0);
        ObjectArrayList<ServerPlayer> bucketB = index.bucketAt(1);
        long firstKey = index.chunkKeyAt(0);
        assertNotNull(bucketA);
        assertNotNull(bucketB);
        assertTrue(bucketA != bucketB);

        // Next tick: both players leave; rebuild with one player in a fresh
        // chunk. The bucket list instance must be recycled from the free pool
        // and must not carry stale players.
        ServerPlayer third = fakePlayer(48.5, 64.0, 0.5); // chunk 3,0
        index.rebuild(List.of(third));
        assertEquals(1, index.bucketCount());
        ObjectArrayList<ServerPlayer> reusedBucket = index.bucketAt(0);
        assertTrue(reusedBucket == bucketA || reusedBucket == bucketB,
                "rebuild must reuse a previously allocated bucket list");
        assertEquals(1, reusedBucket.size(),
                "reused bucket must be cleared before new players are added");
        assertSame(third, reusedBucket.get(0));
        assertFalse(reusedBucket.contains(first));
        assertFalse(reusedBucket.contains(second));
        assertFalse(index.chunkKeyAt(0) == firstKey,
                "active chunk keys must be rebuilt, not carried over");

        // Null entries are skipped and do not allocate buckets.
        index.rebuild(java.util.Arrays.asList(null, third, null));
        assertEquals(1, index.bucketCount(), "null players must be ignored");
        assertEquals(1, index.flatPlayerCount(), "null players must not enter the flat list");
        assertSame(third, index.flatPlayerAt(0));
    }

    private static ServerPlayer fakePlayer(double x, double y, double z) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        ServerPlayer player = (ServerPlayer) allocate.invoke(unsafe, ServerPlayer.class);
        Field idField = Entity.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.setInt(player, nextEntityId++);
        setPosition(player, x, y, z);
        return player;
    }

    private static void moveFakePlayer(ServerPlayer player, double x, double y, double z)
            throws Exception {
        setPosition(player, x, y, z);
    }

    private static void setPosition(ServerPlayer player, double x, double y, double z)
            throws Exception {
        Field position = Entity.class.getDeclaredField("position");
        position.setAccessible(true);
        position.set(player, new Vec3(x, y, z));
    }
}
