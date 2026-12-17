package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * Throttles Tom's Simple Storage terminal beacon scans.
 *
 * <p>Verified against {@code toms_storage_fabric-26.2-2.11.4.jar} bytecode:
 * {@code StorageTerminalBlockEntity.updateServer()} runs the beacon search
 * when {@code level.getGameTime() % 40L ==
 * Math.abs(worldPosition.hashCode()) % 40}. The scan is an
 * {@code AABB(8.0).betweenClosedStream()} over a 17x17x17 block volume calling
 * {@code Blocks.BEACON} and {@code BeaconLevelCalc.calcBeaconLevel}. The
 * redirect rewrites the game-time operand so the equality only holds once per
 * 200 ticks at the hash-derived phase
 * {@code Math.abs(hashCode()) % 200}; non-scan ticks return a remainder that
 * can never equal the mod's offset remainder, preserving the original
 * condition's semantics exactly when enabled. With the flag disabled the
 * original game time is returned untouched.</p>
 */
@Pseudo
@Mixin(targets = "com.tom.storagemod.block.entity.StorageTerminalBlockEntity", remap = false)
public class TomsStorageBeaconPerfMixin {
    @Redirect(method = "updateServer()V",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/level/Level;getGameTime()J"),
            require = 0, remap = false)
    private long relicbound$throttleBeaconScan(Level level) {
        long gameTime = level.getGameTime();
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeThirdPartyTickHogs) {
            return gameTime;
        }
        BlockEntity self = (BlockEntity) (Object) this;
        BlockPos pos = self.getBlockPos();
        int absHash = Math.abs(pos.hashCode());
        long offset = absHash % 40;
        long throttledPhase = absHash % 200;
        long sentinelRemainder = (offset == 0L) ? 1L : 0L;
        if (gameTime >= 0L && gameTime % 200L == throttledPhase) {
            // The caller applies % 40; returning the offset (0..39 for valid
            // non-negative hashes) makes that comparison true on this tick.
            return offset;
        }
        // A remainder different from offset makes the caller's comparison
        // false on every non-scan tick (including negative-offset edge cases).
        return sentinelRemainder;
    }
}
