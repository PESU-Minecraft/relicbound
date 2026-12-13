package com.relicbound.mixin;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Unit tests for the pure gating helpers in {@link RelicboundMixinPlugin}. These do
 * not touch Fabric Loader, Minecraft or PacketEvents, so they run in plain
 * JUnit.
 */
class RelicboundMixinPluginTest {

    @Test
    void waystonesMixinsAreDetectedBySimpleAndQualifiedName() {
        assertTrue(RelicboundMixinPlugin.isWaystonesMixin("WaystonesWarpPlateMixin"));
        assertTrue(RelicboundMixinPlugin.isWaystonesMixin("WaystonesWarpPortalMixin"));
        assertTrue(RelicboundMixinPlugin.isWaystonesMixin(
                "com.relicbound.mixin.WaystonesWarpPlateMixin"));
        assertTrue(RelicboundMixinPlugin.isWaystonesMixin(
                "com.relicbound.mixin.WaystonesWarpPortalMixin"));
    }

    @Test
    void waystonesDetectionIgnoresUnrelatedMixins() {
        assertFalse(RelicboundMixinPlugin.isWaystonesMixin("ServerExplosionMixin"));
        assertFalse(RelicboundMixinPlugin.isWaystonesMixin("GrimPacketEventsGuardMixin"));
        assertFalse(RelicboundMixinPlugin.isWaystonesMixin(
                "com.relicbound.mixin.ServerExplosionMixin"));
    }

    @Test
    void grimPacketEventsMixinIsDetectedBySimpleAndQualifiedName() {
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimPacketEventsGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimPacketEventsGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimItemConversionGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimItemConversionGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "PacketEventsInventoryReencodeGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.PacketEventsInventoryReencodeGuardMixin"));
    }

    @Test
    void grimPacketEventsDetectionIgnoresUnrelatedMixins() {
        assertFalse(RelicboundMixinPlugin.isGrimPacketEventsMixin("ServerExplosionMixin"));
        assertFalse(RelicboundMixinPlugin.isGrimPacketEventsMixin("WaystonesWarpPlateMixin"));
        assertFalse(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.WaystonesWarpPortalMixin"));
    }

    @Test
    void grimMixinAppliesOnlyWhenGrimAndPacketEventsAreLoaded() {
        // GrimAC always loads its bundled PacketEvents, but require both so the
        // guard can never touch an unrelated standalone PacketEvents install.
        assertFalse(RelicboundMixinPlugin.shouldApplyGrimMixin(false, false));
        assertFalse(RelicboundMixinPlugin.shouldApplyGrimMixin(false, true));
        assertFalse(RelicboundMixinPlugin.shouldApplyGrimMixin(true, false));
        assertTrue(RelicboundMixinPlugin.shouldApplyGrimMixin(true, true));
    }

    @Test
    void progressionLockdownMixinsAreCoreAndNeverTreatedAsOptionalHooks() {
        List<String> coreMixins = List.of(
                "ProgressionSuppressionMixin",
                "ServerPlayerLockdownMixin",
                "PlayerDropLockdownMixin",
                "ActionUseLockdownMixin",
                "ContainerThrowLockdownMixin",
                "ParkourMobBlockMixin");
        for (String name : coreMixins) {
            assertFalse(RelicboundMixinPlugin.isWaystonesMixin(name),
                    name + " must not require Waystones");
            assertFalse(RelicboundMixinPlugin.isGrimPacketEventsMixin(name),
                    name + " must not require GrimAC/PacketEvents");
        }
    }

    @Test
    void containerThrowLockdownMixinIsAllowedByThePlugin() {
        // Core mixins bypass the optional-mod gates entirely: shouldApplyMixin
        // returns true without touching FabricLoader.
        RelicboundMixinPlugin plugin = new RelicboundMixinPlugin();
        assertTrue(plugin.shouldApplyMixin(
                        "net.minecraft.world.inventory.AbstractContainerMenu",
                        "com.relicbound.mixin.ContainerThrowLockdownMixin"),
                "ContainerThrowLockdownMixin must always be applied");
        assertTrue(plugin.shouldApplyMixin(
                        "net.minecraft.world.inventory.AbstractContainerMenu",
                        "ContainerThrowLockdownMixin"),
                "simple mixin names must be allowed too");
    }

    @Test
    void progressionLockdownMixinsAreRegisteredInTheMixinConfig() throws Exception {
        try (InputStream in = RelicboundMixinPluginTest.class
                .getResourceAsStream("/relicbound.mixins.json")) {
            assertNotNull(in, "relicbound.mixins.json must be on the test classpath");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String name : List.of(
                    "ProgressionSuppressionMixin",
                    "ServerPlayerLockdownMixin",
                    "PlayerDropLockdownMixin",
                    "ActionUseLockdownMixin",
                    "KitEditItemPickupMixin",
                    "ContainerThrowLockdownMixin",
                    "GrimItemConversionGuardMixin",
                    "PacketEventsInventoryReencodeGuardMixin",
                    "ParkourMobBlockMixin")) {
                assertTrue(json.contains("\"" + name + "\""),
                        name + " must be listed in relicbound.mixins.json");
            }
        }
    }
}
