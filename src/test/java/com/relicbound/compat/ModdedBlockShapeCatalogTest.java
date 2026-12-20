package com.relicbound.compat;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ModdedBlockShapeCatalogTest {
    @BeforeAll
    static void bootstrapMinecraft() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void fullCubeMatchesPlainStoneExactly() {
        ModdedBlockShapeCatalog.Match match =
                ModdedBlockShapeCatalog.find(Shapes.box(0, 0, 0, 1, 1, 1));
        assertEquals(ModdedBlockShapeCatalog.MatchKind.EXACT, match.kind());
        assertEquals("STONE", match.spec().stateTypeField());
        assertEquals(0.0, match.mismatch(), 1e-9);
    }

    @Test
    void slabAndStairShapesMatchOrientedVanillaStates() {
        VoxelShape slab = Shapes.box(0, 0, 0, 1, 0.5, 1);
        ModdedBlockShapeCatalog.Match slabMatch = ModdedBlockShapeCatalog.find(slab);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.EXACT, slabMatch.kind());
        assertEquals("SMOOTH_STONE_SLAB", slabMatch.spec().stateTypeField());
        assertTrue(slabMatch.spec().displayName().contains("type=bottom"));

        VoxelShape stair = Shapes.or(
                Shapes.box(0, 0, 0, 1, 0.5, 1),
                Shapes.box(0, 0.5, 0, 1, 1, 0.5));
        ModdedBlockShapeCatalog.Match stairMatch = ModdedBlockShapeCatalog.find(stair);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.EXACT, stairMatch.kind());
        assertEquals("STONE_STAIRS", stairMatch.spec().stateTypeField());
        assertTrue(stairMatch.spec().displayName().contains("facing=north"));
        assertTrue(stairMatch.spec().displayName().contains("half=bottom"));
    }

    @Test
    void customLanternLikeShapeUsesNearestNeutralProxyInsteadOfFullCube() {
        VoxelShape shape = Shapes.box(0.1875, 0, 0.1875, 0.8125, 0.9375, 0.8125);
        ModdedBlockShapeCatalog.Match match = ModdedBlockShapeCatalog.find(shape);
        assertNotNull(match.spec());
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, match.kind());
        assertTrue(match.mismatch() < 1.0);
    }

    @Test
    void shapeOverhangingBelowZeroIsClippedAndStillMatchesShapeAwareProxy() {
        // Farmer's Delight cooking pot on a tray extends 1/16 below the block.
        VoxelShape shape = Shapes.or(
                Shapes.box(0, -0.0625, 0, 1, 0, 1),
                Shapes.box(0.125, 0, 0.125, 0.875, 0.625, 0.875));
        ModdedBlockShapeCatalog.Match match = ModdedBlockShapeCatalog.find(shape);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, match.kind());
        assertTrue(match.mismatch() < 1.0);
    }

    @Test
    void smallButtonAndPieShapesPreferNearestSmallProxyOverFullCube() {
        VoxelShape button = Shapes.box(0.3125, 0, 0.375, 0.6875, 0.0625, 0.625);
        ModdedBlockShapeCatalog.Match buttonMatch = ModdedBlockShapeCatalog.find(button);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, buttonMatch.kind());
        assertTrue(buttonMatch.mismatch() < 1.0);

        VoxelShape pie = Shapes.box(0.5, 0, 0.125, 0.875, 0.25, 0.5);
        ModdedBlockShapeCatalog.Match pieMatch = ModdedBlockShapeCatalog.find(pie);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, pieMatch.kind());
        assertTrue(pieMatch.mismatch() < 1.0);
    }

    @Test
    void veryThinPlateStillMapsToShapeAwareProxy() {
        VoxelShape shape = Shapes.box(0.125, 0, 0.125, 0.875, 0.02, 0.875);
        ModdedBlockShapeCatalog.Match match = ModdedBlockShapeCatalog.find(shape);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, match.kind());
        assertTrue(match.mismatch() < 1.0);
    }

    @Test
    void pathShapeMatchesDirtPathAndLanternUsesChorusPlantProxy() {
        ModdedBlockShapeCatalog.Match path =
                ModdedBlockShapeCatalog.find(Shapes.box(0, 0, 0, 1, 0.9375, 1));
        assertEquals(ModdedBlockShapeCatalog.MatchKind.EXACT, path.kind());
        assertEquals("DIRT_PATH", path.spec().stateTypeField());

        ModdedBlockShapeCatalog.Match lantern =
                ModdedBlockShapeCatalog.find(Shapes.box(0.1875, 0, 0.1875, 0.8125, 0.9375, 0.8125));
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, lantern.kind());
        assertEquals("CHORUS_PLANT", lantern.spec().stateTypeField());
        assertTrue(lantern.mismatch() <= 0.07, () -> "unexpected lantern match " + lantern);
    }

    @Test
    void elevatedFullFootprintShapePrefersCloserTopSlabOverFullCube() {
        // Occupies y in [0.5,1.5]: IoU with the y in [0,1] full cube is 1/3,
        // while a top slab has IoU 1/2. The old 24-cell denominator wrongly
        // counted the full cube as IoU 2/3 and forced fallback here.
        ModdedBlockShapeCatalog.Match match =
                ModdedBlockShapeCatalog.find(Shapes.box(0, 0.5, 0, 1, 1.5, 1));
        assertEquals(ModdedBlockShapeCatalog.MatchKind.NEAREST, match.kind());
        assertEquals("SMOOTH_STONE_SLAB", match.spec().stateTypeField());
        assertEquals(0.5, match.mismatch(), 1e-9);
    }

    @Test
    void outOfBoundsShapeIsClippedToSupportedExtentInsteadOfCrashing() {
        VoxelShape wide = Shapes.box(0, 0, 0, 2, 1, 1);
        ModdedBlockShapeCatalog.Match match = ModdedBlockShapeCatalog.find(wide);
        assertNotNull(match.spec());
        assertTrue(match.spec().stateTypeField().equals("STONE")
                || match.kind() == ModdedBlockShapeCatalog.MatchKind.NEAREST);

        VoxelShape below = Shapes.box(0, -2, 0, 1, -1, 1);
        ModdedBlockShapeCatalog.Match belowMatch = ModdedBlockShapeCatalog.find(below);
        assertEquals(ModdedBlockShapeCatalog.MatchKind.FALLBACK_FULL, belowMatch.kind());
        assertEquals("STONE", belowMatch.spec().stateTypeField());
    }
}
