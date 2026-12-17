package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import com.relicbound.util.GrimExemption;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Bridges relic movement/teleport exemptions into vanilla's own movement
 * check gate.
 *
 * <p>Verified in MC 26.2 bytecode: {@code ServerGamePacketListenerImpl}
 * declares {@code private boolean shouldCheckPlayerMovement(boolean)} and
 * calls it from {@code handleMovePlayer(ServerboundMovePlayerPacket)}. When
 * the gate returns {@code false}, vanilla skips its "moved too quickly" /
 * "moved wrongly" correction (without touching GrimAC's own checks at all).
 * The exemption window is tracked in {@link GrimExemption} even when GrimAC
 * is not installed.</p>
 */
@Mixin(ServerGamePacketListenerImpl.class)
public class VanillaMoveExemptionMixin {
    @Shadow
    public ServerPlayer player;

    @Inject(method = "shouldCheckPlayerMovement(Z)Z", at = @At("HEAD"), cancellable = true)
    private void relicbound$exemptVanillaMoveCheck(boolean isFallFlying,
                                                   CallbackInfoReturnable<Boolean> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.enableVanillaMoveExemption) return;
        if (GrimExemption.isVanillaMoveExempt(this.player)) {
            cir.setReturnValue(false);
        }
    }
}
