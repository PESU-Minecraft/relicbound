package com.relicbound.mixin;

import com.relicbound.util.ProgressionGuard;
import com.relicbound.util.SessionLock;

import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Blocks Traveler's Backpack serverbound action-tag handling while the player
 * is in an exclusive Relicbound session or action-locked state.
 *
 * <p>{@code ServerboundActionTagPacket.handle(packet, context)} runs on the
 * network thread and immediately dispatches the real action via
 * {@code context.server().execute(() -> lambda$handle$0(context, packet))}.
 * The lambda is the server-thread handler that reads the NBT action tag and
 * mutates the backpack/inventory. Injecting at its HEAD keeps the session and
 * progression checks on the server thread and cancels before any upgrade
 * removal, sorting, tool swap, sleeping bag placement, tank fill or stack
 * movement can occur.</p>
 *
 * <p>{@code @Pseudo} + {@code require = 0}: Traveler's Backpack is optional and
 * a future update that renames the synthetic lambda must simply leave the
 * mod un-transformed instead of crashing mixin application.</p>
 */
@Pseudo
@Mixin(targets = "com.tiviacz.travelersbackpack.network.ServerboundActionTagPacket",
        remap = false)
public class TravelersBackpackGuardMixin {

    @Inject(
            method = "lambda$handle$0("
                    + "Lnet/fabricmc/fabric/api/networking/v1/ServerPlayNetworking$Context;"
                    + "Lcom/tiviacz/travelersbackpack/network/ServerboundActionTagPacket;)V",
            at = @At("HEAD"),
            cancellable = true,
            require = 0,
            remap = false
    )
    private static void relicbound$blockLockedBackpackAction(
            ServerPlayNetworking.Context context,
            @Coerce Object packet,
            CallbackInfo callbackInfo) {
        if (context == null) return;
        ServerPlayer player = context.player();
        if (player == null) return;
        if (SessionLock.isProtectedTemporaryInventory(player) || ProgressionGuard.isActionLocked(player)) {
            player.sendOverlayMessage(Component.literal(
                            "Backpack actions are disabled during this session.")
                    .withStyle(ChatFormatting.RED));
            callbackInfo.cancel();
        }
    }
}
