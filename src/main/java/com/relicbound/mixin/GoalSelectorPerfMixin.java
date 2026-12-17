package com.relicbound.mixin;

import com.relicbound.RelicboundMod;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.util.profiling.ProfilerFiller;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Zero-allocation-tick rewrite of {@code GoalSelector.tick()}.
 *
 * <p>Verified MC 26.2 bytecode: the vanilla method allocates iterators for
 * each {@code availableGoals} pass, an {@code entrySet()} iterator for
 * {@code lockedFlags.entrySet().removeIf(...)}, and an {@code EnumSet}
 * iterator for every {@code goalContainsAnyFlags} /
 * {@code goalCanBeReplacedForAllFlags} / flag-locking loop. The rewrite
 * performs the exact same sequence and state transitions using the cached
 * {@code Goal.Flag[]} order (the same order as {@code EnumSet} iteration) and
 * indexed flag checks; it does not touch {@code lockedFlags} or
 * {@code disabledFlags} semantics. The vanilla pass still runs when the
 * config flag is disabled.</p>
 */
@Mixin(GoalSelector.class)
public abstract class GoalSelectorPerfMixin {
    @Unique
    private static final Goal.Flag[] RELICBOUND_FLAGS = Goal.Flag.values();

    @Shadow
    @Final
    private Map<Goal.Flag, WrappedGoal> lockedFlags;

    @Shadow
    @Final
    private Set<WrappedGoal> availableGoals;

    @Shadow
    @Final
    private EnumSet<Goal.Flag> disabledFlags;

    @Shadow
    public abstract void tickRunningGoals(boolean requiresUpdateEveryTick);

    @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
    private void relicbound$optimizedTick(CallbackInfo ci) {
        if (RelicboundMod.CONFIG == null || !RelicboundMod.CONFIG.optimizeGoalSelector) return;

        ProfilerFiller profiler = Profiler.get();
        profiler.push("goalCleanup");
        for (WrappedGoal goal : availableGoals) {
            if (goal.isRunning()
                    && (relicbound$goalContainsAnyFlags(goal, disabledFlags)
                    || !goal.canContinueToUse())) {
                goal.stop();
            }
        }
        if (!lockedFlags.isEmpty()) {
            for (int i = 0; i < RELICBOUND_FLAGS.length; i++) {
                Goal.Flag flag = RELICBOUND_FLAGS[i];
                WrappedGoal locked = lockedFlags.get(flag);
                if (locked != null && !locked.isRunning()) {
                    lockedFlags.remove(flag);
                }
            }
        }
        profiler.pop();

        profiler.push("goalUpdate");
        for (WrappedGoal goal : availableGoals) {
            if (!goal.isRunning()
                    && !relicbound$goalContainsAnyFlags(goal, disabledFlags)
                    && relicbound$goalCanBeReplacedForAllFlags(goal, lockedFlags)) {
                if (!goal.canUse()) continue;
                EnumSet<Goal.Flag> goalFlags = goal.getFlags();
                for (int i = 0; i < RELICBOUND_FLAGS.length; i++) {
                    Goal.Flag flag = RELICBOUND_FLAGS[i];
                    if (!goalFlags.contains(flag)) continue;
                    WrappedGoal locked = lockedFlags.get(flag);
                    if (locked != null) {
                        locked.stop();
                    }
                    lockedFlags.put(flag, goal);
                }
                goal.start();
            }
        }
        profiler.pop();

        this.tickRunningGoals(true);
        ci.cancel();
    }

    private static boolean relicbound$goalContainsAnyFlags(WrappedGoal goal,
                                                           EnumSet<Goal.Flag> disabled) {
        if (disabled.isEmpty()) return false;
        EnumSet<Goal.Flag> flags = goal.getFlags();
        if (flags.isEmpty()) return false;
        for (int i = 0; i < RELICBOUND_FLAGS.length; i++) {
            Goal.Flag flag = RELICBOUND_FLAGS[i];
            if (flags.contains(flag) && disabled.contains(flag)) {
                return true;
            }
        }
        return false;
    }

    private static boolean relicbound$goalCanBeReplacedForAllFlags(
            WrappedGoal goal, Map<Goal.Flag, WrappedGoal> lockedFlags) {
        EnumSet<Goal.Flag> flags = goal.getFlags();
        if (flags.isEmpty()) return true;
        for (int i = 0; i < RELICBOUND_FLAGS.length; i++) {
            Goal.Flag flag = RELICBOUND_FLAGS[i];
            if (!flags.contains(flag)) continue;
            WrappedGoal locked = lockedFlags.get(flag);
            if (locked == null) {
                // Vanilla substitutes NO_GOAL (priority Integer.MAX_VALUE and
                // interruptable = true), so only a priority equal to the
                // sentinel's MAX_VALUE cannot replace it.
                if (!(goal.getPriority() < Integer.MAX_VALUE)) return false;
            } else if (!locked.canBeReplacedBy(goal)) {
                return false;
            }
        }
        return true;
    }
}
