package com.relicbound.mixin;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimFabricConversionProxyMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimFabricConversionProxyMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "PacketEventsInventoryReencodeGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.PacketEventsInventoryReencodeGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "PacketEventsModdedBlockStateMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.PacketEventsModdedBlockStateMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "GrimModdedBlockBreakGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimModdedBlockBreakGuardMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "GrimCollisionDataOverrideMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimCollisionDataOverrideMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "GrimBlockBreakCancelLogMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimBlockBreakCancelLogMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimStepOnOverrideMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimStepOnOverrideMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimElytraMovementMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimElytraMovementMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin("GrimHangGliderMovementMixin"));
        assertTrue(RelicboundMixinPlugin.isGrimPacketEventsMixin(
                "com.relicbound.mixin.GrimHangGliderMovementMixin"));
    }

    @Test
    void betterCombatWhitelistMixinIsDetectedBySimpleAndQualifiedName() {
        assertTrue(RelicboundMixinPlugin.isBetterCombatMixin("BetterCombatWeaponWhitelistMixin"));
        assertTrue(RelicboundMixinPlugin.isBetterCombatMixin(
                "com.relicbound.mixin.BetterCombatWeaponWhitelistMixin"));
        assertFalse(RelicboundMixinPlugin.isBetterCombatMixin("GrimPacketEventsGuardMixin"));
        assertFalse(RelicboundMixinPlugin.isBetterCombatMixin("ServerExplosionMixin"));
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
    void coreOptimizationMixinsAreAlwaysEnabled() {
        RelicboundMixinPlugin plugin = new RelicboundMixinPlugin();
        for (String name : List.of(
                "RecipeManagerCacheMixin",
                "SelectableRecipeCacheMixin",
                "VanillaMoveExemptionMixin",
                "ArmorStandPerfMixin",
                "PlayerSensorPerfMixin",
                "GolemSensorPerfMixin",
                "GroundedArrowPerfMixin",
                "GoalSelectorPerfMixin",
                "ChunkMapPerfMixin",
                "TrackedEntityPerfMixin",
                "EntityBlockEffectsPerfMixin",
                "NetworkFlushCoalesceMixin",
                "ServerTickFlushMixin",
                "PathNavigationPerfMixin",
                "NearestItemSensorPerfMixin",
                "VillagerBehaviorPerfMixin",
                "PoiCompetitorScanPerfMixin",
                "InsideBrownianWalkPerfMixin",
                "InteractWithDoorPerfMixin",
                "AnimalPanicPerfMixin",
                "LivingEntityIdlePerfMixin",
                "EntityIdlePerfMixin")) {
            assertTrue(RelicboundMixinPlugin.isCoreOptimizationMixin(name),
                    name + " must be treated as a core optimization mixin");
            assertTrue(plugin.shouldApplyMixin(
                            "net.minecraft.world.item.crafting.RecipeManager",
                            "com.relicbound.mixin." + name),
                    name + " must always be applied (qualified name)");
            assertTrue(plugin.shouldApplyMixin(
                            "net.minecraft.world.item.crafting.RecipeManager", name),
                    name + " must always be applied (simple name)");
        }
    }

    @Test
    void thirdPartyPerfMixinsAreRegisteredAndModGatedOffWhenAbsent() throws Exception {
        RelicboundMixinPlugin plugin = new RelicboundMixinPlugin();
        List<String> modPerfMixins = List.of(
                "FarmersDelightBasketPerfMixin",
                "TomsStorageBeaconPerfMixin",
                "TravelersBackpackOcelotPerfMixin");
        for (String name : modPerfMixins) {
            assertFalse(RelicboundMixinPlugin.isCoreOptimizationMixin(name),
                    name + " must not be an unconditionally applied core mixin");
            assertFalse(plugin.shouldApplyMixin(
                            "net.minecraft.world.level.block.entity.BlockEntity",
                            "com.relicbound.mixin." + name),
                    name + " must be mod-gated off when its mod is absent (qualified name)");
            assertFalse(plugin.shouldApplyMixin(
                            "net.minecraft.world.level.block.entity.BlockEntity", name),
                    name + " must be mod-gated off when its mod is absent (simple name)");
        }
        assertTrue(RelicboundMixinPlugin.isFarmersDelightMixin("FarmersDelightBasketPerfMixin"));
        assertTrue(RelicboundMixinPlugin.isTomsStorageMixin("TomsStorageBeaconPerfMixin"));
        assertTrue(RelicboundMixinPlugin.isTravelersBackpackMixin("TravelersBackpackOcelotPerfMixin"));
        assertTrue(RelicboundMixinPlugin.isTravelersBackpackMixin(
                "TravelersBackpackOcelotPerfMixin"));
        assertTrue(RelicboundMixinPlugin.isTravelersBackpackMixin(
                "com.relicbound.mixin.TravelersBackpackOcelotPerfMixin"));
        try (InputStream in = RelicboundMixinPluginTest.class
                .getResourceAsStream("/relicbound.mixins.json")) {
            assertNotNull(in, "relicbound.mixins.json must be on the test classpath");
            String json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String name : List.of(
                    "ChunkMapPerfMixin",
                    "TrackedEntityPerfMixin",
                    "EntityBlockEffectsPerfMixin",
                    "NetworkFlushCoalesceMixin",
                    "ServerTickFlushMixin",
                    "PathNavigationPerfMixin",
                    "NearestItemSensorPerfMixin",
                    "VillagerBehaviorPerfMixin",
                    "PoiCompetitorScanPerfMixin",
                    "InsideBrownianWalkPerfMixin",
                    "InteractWithDoorPerfMixin",
                    "AnimalPanicPerfMixin",
                    "LivingEntityIdlePerfMixin",
                    "EntityIdlePerfMixin",
                    "FarmersDelightBasketPerfMixin",
                    "TomsStorageBeaconPerfMixin",
                    "TravelersBackpackOcelotPerfMixin")) {
                assertTrue(json.contains("\"" + name + "\""),
                        name + " must be listed in relicbound.mixins.json");
            }
        }
    }

    @Test
    void blightScytheSwingLockMixinIsDeclaredClientOnly() throws Exception {
        try (InputStream in = RelicboundMixinPluginTest.class
                .getResourceAsStream("/relicbound.mixins.json")) {
            assertNotNull(in, "relicbound.mixins.json must be on the test classpath");
            JsonObject config = JsonParser.parseString(
                    new String(in.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
            assertTrue(config.getAsJsonArray("client").toString()
                            .contains("\"BlightScytheSwingLockMixin\""),
                    "BlightScytheSwingLockMixin must be in the client-only mixin list");
            assertFalse(config.getAsJsonArray("mixins").toString()
                            .contains("\"BlightScytheSwingLockMixin\""),
                    "BlightScytheSwingLockMixin must never be in the common mixin list");
            assertTrue(config.getAsJsonArray("client").toString()
                    .contains("\"BlightScytheSwingLockMixin\""));
        }
        assertTrue(RelicboundMixinPlugin.isClientSwingLockMixin("BlightScytheSwingLockMixin"));
        assertTrue(RelicboundMixinPlugin.isClientSwingLockMixin(
                "com.relicbound.mixin.BlightScytheSwingLockMixin"));
        assertFalse(RelicboundMixinPlugin.isClientSwingLockMixin("ServerExplosionMixin"));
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
                    "GrimFabricConversionProxyMixin",
                    "PacketEventsInventoryReencodeGuardMixin",
                    "PacketEventsModdedBlockStateMixin",
                    "GrimModdedBlockBreakGuardMixin",
                    "GrimCollisionDataOverrideMixin",
                    "GrimInsideBlockOverrideMixin",
                    "GrimStepOnOverrideMixin",
                    "GrimElytraMovementMixin",
                    "GrimHangGliderMovementMixin",
                    "GrimBlockBreakCancelLogMixin",
                    "ServerBlockBreakDiagMixin",
                    "ParkourMobBlockMixin",
                    "RecipeManagerCacheMixin",
                    "SelectableRecipeCacheMixin",
                    "VanillaMoveExemptionMixin",
                    "ArmorStandPerfMixin",
                    "PlayerSensorPerfMixin",
                    "GolemSensorPerfMixin",
                    "GroundedArrowPerfMixin",
                    "GoalSelectorPerfMixin")) {
                assertTrue(json.contains("\"" + name + "\""),
                        name + " must be listed in relicbound.mixins.json");
            }
        }
    }
}
