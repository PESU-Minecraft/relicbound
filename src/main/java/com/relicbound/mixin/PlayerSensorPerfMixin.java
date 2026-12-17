package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.sensing.PlayerSensor;
import net.minecraft.world.entity.ai.sensing.Sensor;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * Allocation-reduced replacement for {@code PlayerSensor.doTick}.
 *
 * <p>Verified MC 26.2 bytecode: vanilla streams {@code level.players()} three
 * times, filtering {@code EntitySelector.NO_SPECTATORS}
 * ({@code !entity.isSpectator()}) and {@code entity.closerThan(player,
 * getFollowDistance(entity))}, stable-sorts by
 * {@code entity.distanceToSqr(player)}, then streams visible/attackable
 * subsets. This injector keeps the exact same predicates, ordering and memory
 * values using indexed loops, skips sorting for zero/one candidate, and uses a
 * shared zero-allocation empty list for the common no-player-in-range case.</p>
 */
@Mixin(PlayerSensor.class)
public abstract class PlayerSensorPerfMixin {
    private static final List<Player> RELICBOUND_EMPTY_PLAYERS = List.of();

    @Shadow
    protected abstract double getFollowDistance(LivingEntity entity);

    @Inject(method = "doTick", at = @At("HEAD"), cancellable = true)
    private void relicbound$fastDoTick(ServerLevel level, LivingEntity entity, CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeBrainSensors) return;

        Brain<?> brain = entity.getBrain();
        List<ServerPlayer> players = level.players();
        double followDistance = this.getFollowDistance(entity);

        // Allocate the list only once the first in-range player is found so
        // the empty/no-player-in-range case stays allocation-free.
        List<Player> nearest = null;
        for (int i = 0, size = players.size(); i < size; i++) {
            ServerPlayer player = players.get(i);
            if (player.isSpectator()) continue;
            if (!entity.closerThan(player, followDistance)) continue;
            if (nearest == null) {
                nearest = new ArrayList<>(Math.min(8, Math.max(1, size)));
            }
            nearest.add(player);
        }

        if (nearest == null) {
            brain.setMemory(MemoryModuleType.NEAREST_PLAYERS, RELICBOUND_EMPTY_PLAYERS);
            brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_PLAYER, (Player) null);
            brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYERS,
                    RELICBOUND_EMPTY_PLAYERS);
            brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER, (Player) null);
            ci.cancel();
            return;
        }

        // Stable insertion sort matching Stream.sorted(Comparator.comparingDouble(...)):
        // equal distances keep their level.players() encounter order.
        if (nearest.size() > 1) {
            for (int i = 1; i < nearest.size(); i++) {
                Player player = nearest.get(i);
                double distance = entity.distanceToSqr(player);
                int j = i - 1;
                while (j >= 0
                        && Double.compare(entity.distanceToSqr(nearest.get(j)), distance) > 0) {
                    nearest.set(j + 1, nearest.get(j));
                    j--;
                }
                nearest.set(j + 1, player);
            }
        }
        brain.setMemory(MemoryModuleType.NEAREST_PLAYERS, nearest);

        List<Player> visible = new ArrayList<>(nearest.size());
        for (int i = 0, size = nearest.size(); i < size; i++) {
            Player player = nearest.get(i);
            if (Sensor.isEntityTargetable(level, entity, player)) {
                visible.add(player);
            }
        }
        brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_PLAYER,
                visible.isEmpty() ? null : visible.get(0));

        List<Player> attackable = null;
        for (int i = 0, size = visible.size(); i < size; i++) {
            Player player = visible.get(i);
            if (Sensor.isEntityAttackable(level, entity, player)) {
                if (attackable == null) attackable = new ArrayList<>();
                attackable.add(player);
            }
        }
        List<Player> attackableMemory = attackable == null
                ? RELICBOUND_EMPTY_PLAYERS
                : List.copyOf(attackable);
        brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYERS, attackableMemory);
        brain.setMemory(MemoryModuleType.NEAREST_VISIBLE_ATTACKABLE_PLAYER,
                attackableMemory.isEmpty() ? null : attackableMemory.get(0));

        ci.cancel();
    }
}
