package com.relicbound.mixin;

import com.relicbound.compat.GrimPacketEventsGuardRules;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Stops GrimAC's modded-item conversion from producing a phantom AIR weapon.
 *
 * <p>{@code Fabric261ConversionUtil.fromFabricItemStack} encodes the native
 * stack with the vanilla codec and decodes it with PacketEvents. PacketEvents
 * only knows vanilla item ids, so a relic such as {@code relicbound:soulreaper_bow}
 * throws {@code "Can't resolve #3868 (V_26_2) in 'minecraft:item'"}, the error
 * is logged as {@code "Failed to encode ItemStack"}, and the method returns
 * {@code ItemStack.EMPTY}. GrimAC then believes the player is holding AIR; its
 * compensated inventory diverges, it requests a resync, and a PacketEvents
 * re-encode of {@code SET_SLOT}/{@code WINDOW_ITEMS} can write AIR over the real
 * hotbar weapon.</p>
 *
 * <p>{@code AbstractFabricPlatformInventory.convert} is the single-item
 * player-context choke point for that conversion, and
 * {@code readContents()} performs the same raw
 * {@code IFabricConversionUtil.fromFabricItemStack} call in a loop for the
 * full inventory. Both paths are guarded: when a non-empty native stack
 * converts to an empty PacketEvents stack, this mixin (a) logs the exact shape
 * once and (b) schedules a clean vanilla full-state sync on the server thread,
 * so the client always receives the server's authoritative (modded) item. The
 * companion {@link PacketEventsInventoryReencodeGuardMixin} additionally keeps
 * those packets raw instead of trusting a lossy re-encode.</p>
 *
 * <p>{@code @Pseudo} + {@code remap = false}: GrimAC is an optional runtime mod
 * and is not on this project's compile classpath. All reflection and decisions
 * live in {@link GrimPacketEventsGuardRules}; this class only bridges to the
 * Minecraft {@link ServerPlayer}.</p>
 */
@Pseudo
@Mixin(targets = "ac.grim.grimac.platform.fabric.player.AbstractFabricPlatformInventory",
        remap = false)
public class GrimItemConversionGuardMixin {
    private static final Logger LOGGER = Logger.getLogger("relicbound");

    /**
     * {@code convert(Object nativeStack)} returns a PacketEvents
     * {@code ItemStack}, which is not on our compile classpath, so the return
     * callback is typed as {@link Object}.
     */
    @Inject(method = "convert", at = @At("RETURN"), require = 0, remap = false)
    private void relicbound$guardModdedConversion(Object nativeStack,
                                                   CallbackInfoReturnable<Object> callbackInfo) {
        relicbound$handleConvertedStack(nativeStack, callbackInfo.getReturnValue());
    }

    /**
     * {@code readContents()} bypasses {@code convert(Object)} and calls
     * {@code IFabricConversionUtil.fromFabricItemStack} directly per slot.
     * Redirect that call so every slot goes through the same corruption check
     * before the full inventory array is handed back to GrimAC.
     */
    @Redirect(
            method = "readContents",
            at = @At(
                    value = "INVOKE",
                    target = "Lac/grim/grimac/platform/fabric/utils/convert/IFabricConversionUtil;fromFabricItemStack(Ljava/lang/Object;)Lcom/github/retrooper/packetevents/protocol/item/ItemStack;"
            ),
            require = 0,
            remap = false
    )
    @Coerce
    private Object relicbound$guardReadContentsConversion(@Coerce Object conversionUtil,
                                                           @Coerce Object nativeStack) {
        Object converted = GrimPacketEventsGuardRules.invokeFabricItemStackConversion(
                conversionUtil, nativeStack);
        relicbound$handleConvertedStack(nativeStack, converted);
        return converted;
    }

    private void relicbound$handleConvertedStack(Object nativeStack, Object converted) {
        boolean nativeEmpty = GrimPacketEventsGuardRules.isStackEmpty(nativeStack);
        boolean convertedEmpty = GrimPacketEventsGuardRules.isStackEmpty(converted);
        if (!GrimPacketEventsGuardRules.isCorruptEmptyConversion(nativeEmpty, convertedEmpty)) {
            return;
        }

        GrimPacketEventsGuardRules.logCorruptItemConversion(
                GrimPacketEventsGuardRules.describeStack(nativeStack));

        Object platformPlayer = GrimPacketEventsGuardRules.readField(this, "fabricPlatformPlayer");
        Object nativePlayer = GrimPacketEventsGuardRules.invokeNoArg(platformPlayer, "getNative");
        if (!(nativePlayer instanceof ServerPlayer player)) return;
        if (!GrimPacketEventsGuardRules.shouldRequestVanillaResync(
                player.getUUID(), System.currentTimeMillis())) {
            return;
        }
        MinecraftServer server = player.level() == null ? null : player.level().getServer();
        if (server == null) return;
        GrimPacketEventsGuardRules.logVanillaResync(player.getUUID());
        server.execute(() -> {
            try {
                // Full authoritative player inventory + the currently open menu.
                player.inventoryMenu.broadcastFullState();
                if (player.containerMenu != null && player.containerMenu != player.inventoryMenu) {
                    player.containerMenu.sendAllDataToRemote();
                }
            } catch (RuntimeException e) {
                LOGGER.log(Level.FINE,
                        "relicbound: clean vanilla inventory resync failed", e);
            }
        });
    }
}
