package com.relicbound.mixin;

import com.relicbound.compat.ModdedBlockBreakDiagnostics;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Temporary server-side diagnostic probe for modded block breaking. It records
 * when survival digging actions reach vanilla and whether destroyBlock accepts
 * or rejects the target block.
 */
@Mixin(ServerPlayerGameMode.class)
public class ServerBlockBreakDiagMixin {
    @Shadow
    protected ServerLevel level;

    @Shadow
    @Final
    protected ServerPlayer player;

    @Inject(
            method = "handleBlockBreakAction(Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;"
                    + "Lnet/minecraft/core/Direction;II)V",
            at = @At("HEAD")
    )
    private void relicbound$diagActionHead(BlockPos pos,
                                           ServerboundPlayerActionPacket.Action action,
                                           Direction direction,
                                           int sequence,
                                           int maxY,
                                           CallbackInfo callbackInfo) {
        ModdedBlockBreakDiagnostics.logServerActionHead(player, level, pos, action, sequence);
    }

    @Inject(
            method = "handleBlockBreakAction(Lnet/minecraft/core/BlockPos;"
                    + "Lnet/minecraft/network/protocol/game/ServerboundPlayerActionPacket$Action;"
                    + "Lnet/minecraft/core/Direction;II)V",
            at = @At("RETURN")
    )
    private void relicbound$diagActionReturn(BlockPos pos,
                                             ServerboundPlayerActionPacket.Action action,
                                             Direction direction,
                                             int sequence,
                                             int maxY,
                                             CallbackInfo callbackInfo) {
        ModdedBlockBreakDiagnostics.logServerActionReturn(player, level, pos, action);
    }

    @Inject(
            method = "destroyBlock(Lnet/minecraft/core/BlockPos;)Z",
            at = @At("HEAD")
    )
    private void relicbound$diagDestroyEnter(BlockPos pos,
                                             CallbackInfoReturnable<Boolean> callbackInfo) {
        ModdedBlockBreakDiagnostics.logServerDestroyEnter(player, level, pos);
    }

    @Inject(
            method = "destroyBlock(Lnet/minecraft/core/BlockPos;)Z",
            at = @At("RETURN")
    )
    private void relicbound$diagDestroyReturn(BlockPos pos,
                                              CallbackInfoReturnable<Boolean> callbackInfo) {
        ModdedBlockBreakDiagnostics.logServerDestroyResult(
                player, level, pos, Boolean.TRUE.equals(callbackInfo.getReturnValue()));
    }
}
