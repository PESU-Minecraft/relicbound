package com.relicbound.mixin;

import com.relicbound.tournament.TournamentManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.level.NaturalSpawner;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Disables natural mob spawning inside {@code relicbound:parkour} only.
 *
 * <p>The parkour course is a hand-built .mca region with no mob-proofing, and
 * saved hostile mobs (especially the Spiral's shulkers/creepers) would fall
 * onto the course and knock racers off. The Overworld, Nether and End are
 * untouched: both entry points return immediately unless the level is the
 * custom parkour dimension.</p>
 *
 * <p>Verified against Minecraft 26.2:</p>
 * <ul>
 *   <li>{@code spawnForChunk(ServerLevel, LevelChunk, SpawnState, List<MobCategory>)}</li>
 *   <li>{@code spawnCategoryForChunk(MobCategory, ServerLevel, LevelChunk,
 *       SpawnPredicate, AfterSpawnCallback)}</li>
 * </ul>
 */
@Mixin(NaturalSpawner.class)
public abstract class ParkourMobBlockMixin {

    @Inject(method = "spawnForChunk", at = @At("HEAD"), cancellable = true)
    private static void relicbound$blockParkourChunkSpawns(ServerLevel level, LevelChunk chunk,
                                                           NaturalSpawner.SpawnState spawnState,
                                                           java.util.List<MobCategory> categories,
                                                           CallbackInfo ci) {
        if (level != null && level.dimension().equals(TournamentManager.PARKOUR_DIMENSION)) {
            ci.cancel();
        }
    }

    @Inject(method = "spawnCategoryForChunk", at = @At("HEAD"), cancellable = true)
    private static void relicbound$blockParkourCategorySpawns(MobCategory category,
                                                              ServerLevel level, LevelChunk chunk,
                                                              NaturalSpawner.SpawnPredicate predicate,
                                                              NaturalSpawner.AfterSpawnCallback callback,
                                                              CallbackInfo ci) {
        if (level != null && level.dimension().equals(TournamentManager.PARKOUR_DIMENSION)) {
            ci.cancel();
        }
    }
}
