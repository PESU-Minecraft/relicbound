package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.monster.ElderGuardian;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.pathfinder.Path;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Set;

/**
 * Backoff for repeated unreachable pathfinding goals.
 *
 * <p>Verified MC 26.2 bytecode: {@code createPath(Set&lt;BlockPos&gt;, int,
 * boolean, int, float)} returns null when unreachable, after calling
 * {@code PathFinder.findPath(..., float, int reachRange, float)} where the
 * fourth int argument is {@code reachRange}. When a single-target path fails
 * while the mob has not moved away, repeated pathfinder searches from the same
 * spot are suppressed for an escalating 5/10/20 tick window. Any successful
 * path, {@code stop()} or {@code recomputePath()} clears the backoff. Boss
 * mobs are excluded so raid/boss AI always paths immediately.</p>
 */
@Mixin(PathNavigation.class)
public abstract class PathNavigationPerfMixin {
    private static final TagKey<EntityType<?>> RELICBOUND_BOSSES =
            TagKey.create(Registries.ENTITY_TYPE, Identifier.fromNamespaceAndPath("relicbound", "bosses"));

    @Shadow
    @Final
    protected Mob mob;

    @Shadow
    @Final
    protected Level level;

    @Shadow
    protected Path path;

    @Unique
    private long relicbound$lastFailedTarget;

    @Unique
    private int relicbound$lastFailedReachRange;

    @Unique
    private long relicbound$failUntilTick;

    @Unique
    private double relicbound$failX;
    @Unique
    private double relicbound$failY;
    @Unique
    private double relicbound$failZ;

    @Unique
    private int relicbound$failBackoffTicks;

    @Inject(method = "createPath(Ljava/util/Set;IZIF)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("HEAD"), cancellable = true)
    private void relicbound$backoffUnreachablePath(Set<BlockPos> targets, int maxPathLength,
                                                    boolean above, int reachRange, float pathLength,
                                                    CallbackInfoReturnable<Path> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizePathfindingBackoff) return;
        if (targets == null || targets.size() != 1 || this.mob == null) return;
        if (this.relicbound$isBossMob()) return;
        long now = this.level.getGameTime();
        if (this.relicbound$failUntilTick <= now) return;
        if (this.path != null && this.path.canReach()) return;
        BlockPos target = targets.iterator().next();
        if (target == null || target.asLong() != this.relicbound$lastFailedTarget
                || reachRange != this.relicbound$lastFailedReachRange) {
            return;
        }
        if (this.mob.distanceToSqr(this.relicbound$failX, this.relicbound$failY, this.relicbound$failZ) >= 0.25) {
            return;
        }
        cir.setReturnValue(null);
    }

    @Inject(method = "createPath(Ljava/util/Set;IZIF)Lnet/minecraft/world/level/pathfinder/Path;",
            at = @At("RETURN"))
    private void relicbound$recordPathOutcome(Set<BlockPos> targets, int maxPathLength,
                                               boolean above, int reachRange, float pathLength,
                                               CallbackInfoReturnable<Path> cir) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizePathfindingBackoff) return;
        if (targets == null || targets.size() != 1 || this.mob == null) return;
        if (this.relicbound$isBossMob()) {
            this.relicbound$resetPathBackoff();
            return;
        }
        Path result = cir.getReturnValue();
        if (result != null && result.canReach()) {
            this.relicbound$resetPathBackoff();
            return;
        }
        BlockPos target = targets.iterator().next();
        if (target == null) return;
        long targetKey = target.asLong();
        if (targetKey == this.relicbound$lastFailedTarget
                && reachRange == this.relicbound$lastFailedReachRange
                && this.relicbound$failBackoffTicks > 0) {
            this.relicbound$failBackoffTicks = Math.min(20, this.relicbound$failBackoffTicks * 2);
        } else {
            this.relicbound$failBackoffTicks = 5;
        }
        this.relicbound$lastFailedTarget = targetKey;
        this.relicbound$lastFailedReachRange = reachRange;
        this.relicbound$failX = this.mob.getX();
        this.relicbound$failY = this.mob.getY();
        this.relicbound$failZ = this.mob.getZ();
        this.relicbound$failUntilTick = this.level.getGameTime() + this.relicbound$failBackoffTicks;
    }

    @Inject(method = "stop()V", at = @At("HEAD"))
    private void relicbound$resetBackoffOnStop(CallbackInfo ci) {
        if (RelicboundMod.CONFIG != null && RelicboundMod.CONFIG.optimizePathfindingBackoff) {
            this.relicbound$resetPathBackoff();
        }
    }

    @Inject(method = "recomputePath()V", at = @At("HEAD"))
    private void relicbound$resetBackoffOnRecompute(CallbackInfo ci) {
        if (RelicboundMod.CONFIG != null && RelicboundMod.CONFIG.optimizePathfindingBackoff) {
            this.relicbound$resetPathBackoff();
        }
    }

    @Unique
    private void relicbound$resetPathBackoff() {
        this.relicbound$failUntilTick = 0L;
        this.relicbound$failBackoffTicks = 0;
        this.relicbound$lastFailedTarget = Long.MIN_VALUE;
        this.relicbound$lastFailedReachRange = 0;
        this.relicbound$failX = 0.0;
        this.relicbound$failY = 0.0;
        this.relicbound$failZ = 0.0;
    }

    @Unique
    private boolean relicbound$isBossMob() {
        Mob self = this.mob;
        if (self == null) return true;
        try {
            if (self.getType().builtInRegistryHolder().is(RELICBOUND_BOSSES)) return true;
        } catch (Throwable ignored) {
            // Minimal test environments may not bind registry holders.
        }
        if (self instanceof EnderDragon || self instanceof WitherBoss
                || self instanceof Warden || self instanceof ElderGuardian) {
            return true;
        }
        if (RelicboundMod.CONFIG != null) {
            try {
                Identifier id = BuiltInRegistries.ENTITY_TYPE.getKey(self.getType());
                if (id != null) {
                    String key = id.toString();
                    if (RelicboundMod.CONFIG.bossEntityIds != null
                            && RelicboundMod.CONFIG.bossEntityIds.contains(key)) {
                        return true;
                    }
                    if (RelicboundMod.CONFIG.mythicBossEntityIds != null
                            && RelicboundMod.CONFIG.mythicBossEntityIds.contains(key)) {
                        return true;
                    }
                }
            } catch (Throwable ignored) {
                // Registry not bootstrapped in unit tests.
            }
        }
        return false;
    }
}
