package com.relicbound.mixin;

import net.fabricmc.api.EnvType;
import net.fabricmc.loader.api.FabricLoader;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin config plugin that gates the optional pseudo-mixins.
 *
 * <p>{@code WaystonesWarpPlateMixin} and {@code WaystonesWarpPortalMixin} target
 * classes that only exist when Waystones is installed. {@code @Pseudo} alone
 * keeps them from crashing, but Mixin still walks the target list and logs
 * {@code ClassNotFoundException} warnings on every boot of a server that does
 * not ship Waystones. Applying the mixins only when the mod is present keeps
 * the log clean (and avoids pointless transformation work) without introducing
 * a hard dependency.</p>
 *
 * <p>{@code GrimPacketEventsGuardMixin} targets the PacketEvents
 * {@code EventManager} bundled inside GrimAC. It is only applied when GrimAC
 * itself is loaded; a standalone PacketEvents install has no GrimAC decode
 * bug to work around.</p>
 *
 * <p>This class is loaded very early by the Mixin subsystem, so it must not
 * touch Minecraft or PacketEvents classes. It only reads Fabric Loader's mod
 * list.</p>
 */
public class RelicboundMixinPlugin implements IMixinConfigPlugin {
    private static final String WAYSTONES_MOD_ID = "waystones";
    private static final String BETTERCOMBAT_MOD_ID = "bettercombat";
    private static final String GRIMAC_MOD_ID = "grimac";
    private static final String PACKETEVENTS_MOD_ID = "packetevents";
    private static final String INVENTORYSORTER_MOD_ID = "inventorysorter";
    private static final String TRAVELERSBACKPACK_MOD_ID = "travelersbackpack";
    private static final String FARMERSDELIGHT_MOD_ID = "farmersdelight";
    private static final String TOMS_STORAGE_MOD_ID = "toms_storage";

    @Override
    public void onLoad(String mixinPackage) {
        // No-op: nothing to initialise before mixins are applied.
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        if (mixinClassName == null) return true;
        if (isCoreOptimizationMixin(mixinClassName)) {
            return true;
        }
        if (isWaystonesMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(WAYSTONES_MOD_ID);
        }
        if (isBetterCombatMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(BETTERCOMBAT_MOD_ID);
        }
        if (isGrimPacketEventsMixin(mixinClassName)) {
            FabricLoader loader = FabricLoader.getInstance();
            return shouldApplyGrimMixin(loader.isModLoaded(GRIMAC_MOD_ID),
                    loader.isModLoaded(PACKETEVENTS_MOD_ID));
        }
        if (isInventorySorterMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(INVENTORYSORTER_MOD_ID);
        }
        if (isTravelersBackpackMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(TRAVELERSBACKPACK_MOD_ID);
        }
        if (isFarmersDelightMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(FARMERSDELIGHT_MOD_ID);
        }
        if (isTomsStorageMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(TOMS_STORAGE_MOD_ID);
        }
        if (isClientSwingLockMixin(mixinClassName)) {
            // Client-only mixin: never load Minecraft on a dedicated server.
            return FabricLoader.getInstance().getEnvironmentType() == EnvType.CLIENT;
        }
        return true;
    }

    /** True for the two optional Waystones hooks (never for unrelated mixins). */
    static boolean isWaystonesMixin(String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("WaystonesWarpPlateMixin")
                || simpleName.equals("WaystonesWarpPortalMixin")
                || mixinClassName.contains("Waystones");
    }

    /** True for the optional Better Combat relic-weapon-only whitelist. */
    static boolean isBetterCombatMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("BetterCombatWeaponWhitelistMixin")
                || mixinClassName.contains("BetterCombatWeaponWhitelist");
    }

    /** True for the optional Inventory Sorter server-side sort guard. */
    static boolean isInventorySorterMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("InventorySorterGuardMixin")
                || mixinClassName.contains("InventorySorter");
    }

    /** Alias with the explicit guard suffix used by config/test tooling. */
    static boolean isInventorySorterGuardMixin(String mixinClassName) {
        return isInventorySorterMixin(mixinClassName);
    }

    /** True for the optional Traveler's Backpack action-tag guard. */
    static boolean isTravelersBackpackMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("TravelersBackpackGuardMixin")
                || simpleName.equals("TravelersBackpackOcelotPerfMixin")
                || mixinClassName.contains("TravelersBackpack");
    }

    /** True for the optional Farmer's Delight basket tick-hog backoff. */
    static boolean isFarmersDelightMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("FarmersDelightBasketPerfMixin")
                || mixinClassName.contains("FarmersDelight");
    }

    /** True for the optional Tom's Simple Storage beacon scan throttle. */
    static boolean isTomsStorageMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("TomsStorageBeaconPerfMixin")
                || mixinClassName.contains("TomsStorage")
                || mixinClassName.contains("toms_storage");
    }

    /** True for the client-only Blight Scythe swing-lock mixin. */
    static boolean isClientSwingLockMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("BlightScytheSwingLockMixin")
                || mixinClassName.contains("BlightScytheSwingLock");
    }

    /** Alias with the explicit guard suffix used by config/test tooling. */
    static boolean isTravelersBackpackGuardMixin(String mixinClassName) {
        return isTravelersBackpackMixin(mixinClassName);
    }

    /**
     * Core performance fast paths target vanilla classes only and must always
     * be applied regardless of which optional compatibility mods are loaded.
     */
    static boolean isCoreOptimizationMixin(String mixinClassName) {
        if (mixinClassName == null) return false;
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("RecipeManagerCacheMixin")
                || simpleName.equals("SelectableRecipeCacheMixin")
                || simpleName.equals("VanillaMoveExemptionMixin")
                || simpleName.equals("ArmorStandPerfMixin")
                || simpleName.equals("PlayerSensorPerfMixin")
                || simpleName.equals("GolemSensorPerfMixin")
                || simpleName.equals("GroundedArrowPerfMixin")
                || simpleName.equals("GoalSelectorPerfMixin")
                || simpleName.equals("ChunkMapPerfMixin")
                || simpleName.equals("TrackedEntityPerfMixin")
                || simpleName.equals("EntityBlockEffectsPerfMixin")
                || simpleName.equals("NetworkFlushCoalesceMixin")
                || simpleName.equals("ServerTickFlushMixin")
                || simpleName.equals("PathNavigationPerfMixin")
                || simpleName.equals("NearestItemSensorPerfMixin")
                || simpleName.equals("VillagerBehaviorPerfMixin")
                || simpleName.equals("PoiCompetitorScanPerfMixin")
                || simpleName.equals("InsideBrownianWalkPerfMixin")
                || simpleName.equals("InteractWithDoorPerfMixin")
                || simpleName.equals("AnimalPanicPerfMixin")
                || simpleName.equals("LivingEntityIdlePerfMixin")
                || simpleName.equals("EntityIdlePerfMixin");
    }

    /** True for the optional GrimAC/PacketEvents compatibility guards. */
    static boolean isGrimPacketEventsMixin(String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("GrimPacketEventsGuardMixin")
                || simpleName.equals("PacketEventsEncoderGuardMixin")
                || simpleName.equals("GrimItemConversionGuardMixin")
                || simpleName.equals("GrimFabricConversionProxyMixin")
                || simpleName.equals("PacketEventsInventoryReencodeGuardMixin")
                || simpleName.equals("PacketEventsModdedBlockStateMixin")
                || simpleName.equals("GrimModdedBlockBreakGuardMixin")
                || simpleName.equals("GrimCollisionDataOverrideMixin")
                || simpleName.equals("GrimInsideBlockOverrideMixin")
                || simpleName.equals("GrimStepOnOverrideMixin")
                || simpleName.equals("GrimElytraMovementMixin")
                || simpleName.equals("GrimHangGliderMovementMixin")
                || simpleName.equals("GrimBlockBreakCancelLogMixin")
                || mixinClassName.contains("GrimPacketEvents")
                || mixinClassName.contains("PacketEventsEncoderGuard")
                || mixinClassName.contains("GrimItemConversion")
                || mixinClassName.contains("GrimFabricConversion")
                || mixinClassName.contains("PacketEventsInventoryReencode")
                || mixinClassName.contains("PacketEventsModdedBlockState")
                || mixinClassName.contains("GrimModdedBlockBreak")
                || mixinClassName.contains("GrimCollisionDataOverride")
                || mixinClassName.contains("GrimInsideBlockOverride")
                || mixinClassName.contains("GrimStepOnOverride")
                || mixinClassName.contains("GrimElytraMovement")
                || mixinClassName.contains("GrimHangGliderMovement")
                || mixinClassName.contains("GrimBlockBreakCancelLog");
    }

    /**
     * The guard exists to patch the PacketEvents copy bundled inside GrimAC.
     * GrimAC declares PacketEvents as a dependency, so both mods must be loaded
     * before the mixins are applied. Requiring both guarantees the guard can
     * never touch an unrelated standalone PacketEvents installation.
     */
    static boolean shouldApplyGrimMixin(boolean grimLoaded, boolean packetEventsLoaded) {
        return grimLoaded && packetEventsLoaded;
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
        // No target remapping.
    }

    @Override
    public List<String> getMixins() {
        // Mixins are declared in relicbound.mixins.json.
        return null;
    }

    @Override
    public void preApply(String targetClassName, org.objectweb.asm.tree.ClassNode targetClass,
                         String mixinClassName, IMixinInfo mixinInfo) {
        // No pre-apply transformation.
    }

    @Override
    public void postApply(String targetClassName, org.objectweb.asm.tree.ClassNode targetClass,
                          String mixinClassName, IMixinInfo mixinInfo) {
        // No post-apply transformation.
    }
}
