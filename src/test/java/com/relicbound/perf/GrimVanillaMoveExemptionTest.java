package com.relicbound.perf;

import com.relicbound.RelicboundMod;
import com.relicbound.config.RelicboundConfig;
import com.relicbound.util.GrimExemption;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the GrimAC-independent vanilla movement exemption bookkeeping.
 * GrimAC is not on the unit-test classpath, so grants only exercise the
 * internal deadline map.
 */
class GrimVanillaMoveExemptionTest {
    @TempDir
    Path tempDir;
    private RelicboundConfig previousConfig;

    @BeforeAll
    static void bootstrapMinecraft() {
        // RelicboundMod's static managers touch block/sound registries; plain
        // JUnit has no Minecraft bootstrap, so initialize it once first.
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @BeforeEach
    void enableGrimExemptions() throws Exception {
        // RelicboundConfig resolves its config path through FabricLoader during
        // class init. Plain JUnit has no running loader, so give the lightweight
        // loader singleton a temporary config directory before touching it.
        Class<?> impl = Class.forName("net.fabricmc.loader.impl.FabricLoaderImpl");
        Object loader = impl.getField("INSTANCE").get(null);
        Field configDir = impl.getDeclaredField("configDir");
        configDir.setAccessible(true);
        if (configDir.get(loader) == null) {
            configDir.set(loader, tempDir);
        }
        previousConfig = RelicboundMod.CONFIG;
        RelicboundConfig config = previousConfig == null
                ? new RelicboundConfig() : previousConfig;
        config.enableGrimExemptions = true;
        RelicboundMod.CONFIG = config;
        deadlines().clear();
    }

    @AfterEach
    void restoreConfig() throws Exception {
        deadlines().clear();
        RelicboundMod.CONFIG = previousConfig;
    }

    @Test
    void grantForMillisActivatesVanillaMoveExemptionWithoutGrimAc() throws Exception {
        assertFalse(GrimExemption.isAvailable(),
                "unit-test classpath must not contain GrimAC for this test");
        UUID id = UUID.randomUUID();
        ServerPlayer player = fakePlayer(id);

        assertFalse(GrimExemption.isVanillaMoveExempt(player));
        assertFalse(GrimExemption.isVanillaMoveExempt(id));

        GrimExemption.grantForMillis(player, 5_000L);

        assertTrue(GrimExemption.isVanillaMoveExempt(player),
                "grant must activate vanilla move exemption without GrimAC");
        assertTrue(GrimExemption.isVanillaMoveExempt(id),
                "exemption must be addressable by player UUID too");
        Long deadline = deadlines().get(id);
        assertNotNull(deadline, "monotonic deadline must be recorded");
        assertTrue(deadline - System.nanoTime() > 0L, "deadline must be in the future");
    }

    @Test
    void shorterLaterGrantNeverShortensLongerDeadline() throws Exception {
        UUID id = UUID.randomUUID();
        ServerPlayer player = fakePlayer(id);

        GrimExemption.grantForMillis(player, 60_000L);
        Long firstDeadline = deadlines().get(id);
        assertNotNull(firstDeadline);
        assertTrue(GrimExemption.isVanillaMoveExempt(player));

        GrimExemption.grantForMillis(player, 100L);
        Long afterShorter = deadlines().get(id);
        assertEquals(firstDeadline, afterShorter,
                "a shorter grant must not shorten the active deadline");
        assertTrue(GrimExemption.isVanillaMoveExempt(player));

        GrimExemption.grantForMillis(player, 120_000L);
        Long afterLonger = deadlines().get(id);
        assertNotNull(afterLonger);
        assertTrue(afterLonger > firstDeadline,
                "a longer grant must extend the active deadline");
    }

    @Test
    void allOnPlayerDisconnectOverloadsClearVanillaMoveExemption() throws Exception {
        // (ServerPlayer)
        UUID id1 = UUID.randomUUID();
        ServerPlayer player1 = fakePlayer(id1);
        GrimExemption.grantForMillis(player1, 5_000L);
        assertTrue(GrimExemption.isVanillaMoveExempt(id1));
        GrimExemption.onPlayerDisconnect(player1);
        assertFalse(GrimExemption.isVanillaMoveExempt(id1));
        assertFalse(deadlines().containsKey(id1));

        // (MinecraftServer, ServerPlayer)
        UUID id2 = UUID.randomUUID();
        ServerPlayer player2 = fakePlayer(id2);
        GrimExemption.grantForMillis(player2, 5_000L);
        assertTrue(GrimExemption.isVanillaMoveExempt(id2));
        GrimExemption.onPlayerDisconnect(null, player2);
        assertFalse(GrimExemption.isVanillaMoveExempt(id2));
        assertFalse(deadlines().containsKey(id2));

        // (UUID)
        UUID id3 = UUID.randomUUID();
        ServerPlayer player3 = fakePlayer(id3);
        GrimExemption.grantForMillis(player3, 5_000L);
        assertTrue(GrimExemption.isVanillaMoveExempt(id3));
        GrimExemption.onPlayerDisconnect(id3);
        assertFalse(GrimExemption.isVanillaMoveExempt(id3));
        assertFalse(deadlines().containsKey(id3));

        // (MinecraftServer, UUID)
        UUID id4 = UUID.randomUUID();
        ServerPlayer player4 = fakePlayer(id4);
        GrimExemption.grantForMillis(player4, 5_000L);
        assertTrue(GrimExemption.isVanillaMoveExempt(id4));
        GrimExemption.onPlayerDisconnect(null, id4);
        assertFalse(GrimExemption.isVanillaMoveExempt(id4));
        assertFalse(deadlines().containsKey(id4));
    }

    /** Allocates a ServerPlayer without running its constructor and stamps a UUID. */
    private static ServerPlayer fakePlayer(UUID id) throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field unsafeField = unsafeClass.getDeclaredField("theUnsafe");
        unsafeField.setAccessible(true);
        Object unsafe = unsafeField.get(null);
        Method allocate = unsafeClass.getMethod("allocateInstance", Class.class);
        ServerPlayer player = (ServerPlayer) allocate.invoke(unsafe, ServerPlayer.class);
        Field uuidField = Entity.class.getDeclaredField("uuid");
        uuidField.setAccessible(true);
        uuidField.set(player, id);
        return player;
    }

    @SuppressWarnings("unchecked")
    private static Map<UUID, Long> deadlines() throws Exception {
        Field field = GrimExemption.class.getDeclaredField("VANILLA_MOVE_EXEMPT_UNTIL");
        field.setAccessible(true);
        return (Map<UUID, Long>) field.get(null);
    }
}
