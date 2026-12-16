package com.relicbound.mixin;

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
    private static final String GRIMAC_MOD_ID = "grimac";
    private static final String PACKETEVENTS_MOD_ID = "packetevents";
    private static final String INVENTORYSORTER_MOD_ID = "inventorysorter";
    private static final String TRAVELERSBACKPACK_MOD_ID = "travelersbackpack";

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
        if (isWaystonesMixin(mixinClassName)) {
            return FabricLoader.getInstance().isModLoaded(WAYSTONES_MOD_ID);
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
        return true;
    }

    /** True for the two optional Waystones hooks (never for unrelated mixins). */
    static boolean isWaystonesMixin(String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("WaystonesWarpPlateMixin")
                || simpleName.equals("WaystonesWarpPortalMixin")
                || mixinClassName.contains("Waystones");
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
                || mixinClassName.contains("TravelersBackpack");
    }

    /** Alias with the explicit guard suffix used by config/test tooling. */
    static boolean isTravelersBackpackGuardMixin(String mixinClassName) {
        return isTravelersBackpackMixin(mixinClassName);
    }

    /** True for the optional GrimAC/PacketEvents compatibility guards. */
    static boolean isGrimPacketEventsMixin(String mixinClassName) {
        String simpleName = mixinClassName.substring(mixinClassName.lastIndexOf('.') + 1);
        return simpleName.equals("GrimPacketEventsGuardMixin")
                || simpleName.equals("PacketEventsEncoderGuardMixin")
                || simpleName.equals("GrimItemConversionGuardMixin")
                || simpleName.equals("PacketEventsInventoryReencodeGuardMixin")
                || mixinClassName.contains("GrimPacketEvents")
                || mixinClassName.contains("PacketEventsEncoderGuard")
                || mixinClassName.contains("GrimItemConversion")
                || mixinClassName.contains("PacketEventsInventoryReencode");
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
