package com.relicbound.relic;

import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure math checks for the relic VFX display transforms. No server or level is
 * needed: {@link RelicWeaponEngine#javelinRotation(Vec3, float)} is a pure
 * quaternion builder and is the only engine code exercised here.
 *
 * <p>{@code DisplayRenderer.ItemDisplayRenderer.submitInner} calls
 * {@code poseStack.mulPose(Axis.YP.rotation(PI))} after the Display
 * transformation, so a sprite vertex is rendered as
 * {@code Q_display * Ry(PI) * v}. The tests therefore pre-rotate the flat sprite
 * vectors by {@code Ry(PI)} exactly like the vanilla renderer does.</p>
 */
class RelicVfxMathTest {

    /** Normalised top-right blade tip the flat handheld sprite must point with. */
    private static final Vector3f SPRITE_TIP = new Vector3f(1.0f, 1.0f, 0.0f).normalize();
    /** Sprite edge/normal perpendicular to the blade, used to observe axial spin. */
    private static final Vector3f SPRITE_EDGE = new Vector3f(1.0f, -1.0f, 0.0f).normalize();

    private static final float[] SPINS = {0.0f, 0.65f, 1.57f, 3.14f, 4.2f};

    private static final List<Vec3> DIRECTIONS = List.of(
            new Vec3(1, 0, 0),
            new Vec3(-1, 0, 0),
            new Vec3(0, 0, 1),
            new Vec3(0, 0, -1),
            new Vec3(0, 1, 0),
            new Vec3(0, -1, 0),
            new Vec3(1, 1, 0),
            new Vec3(-1, 1, 0),
            new Vec3(1, -1, 0),
            new Vec3(-1, -1, 0),
            new Vec3(1, 0, 1),
            new Vec3(-1, 0, -1),
            new Vec3(0.4, 0.8, 0.2),
            new Vec3(-0.3, -0.9, 0.55),
            new Vec3(1.0, -1.0, 1.0),
            new Vec3(-1.0, 1.0, -1.0)
    );

    @Test
    void spriteTipPointsAlongFlightDirectionForEverySpin() {
        for (Vec3 raw : DIRECTIONS) {
            Vec3 dir = raw.normalize();
            Vector3f expected = vec(dir);
            for (float spin : SPINS) {
                Vector3f tip = displayVertex(
                        RelicWeaponEngine.javelinRotation(dir, spin), SPRITE_TIP);
                float dot = tip.dot(expected);
                assertTrue(dot > 0.999f,
                        "blade tip must point along dir=" + dir + " at spin=" + spin
                                + " (dot=" + dot + ", tip=" + tip + ")");
            }
        }
    }

    @Test
    void spinRotatesEdgeAroundDirectionWithoutTiltingTip() {
        Vec3 dir = new Vec3(-0.4, 0.7, 0.55).normalize();
        Vector3f axis = vec(dir);
        Vector3f zeroSpinEdge = displayVertex(
                RelicWeaponEngine.javelinRotation(dir, 0.0f), SPRITE_EDGE);

        assertEquals(0.0f, zeroSpinEdge.dot(axis), 1.0E-4f,
                "edge must stay perpendicular to the flight axis");

        for (float spin : SPINS) {
            Vector3f edge = displayVertex(
                    RelicWeaponEngine.javelinRotation(dir, spin), SPRITE_EDGE);
            assertEquals(0.0f, edge.dot(axis), 1.0E-4f,
                    "spin must not tilt the edge off the flight axis at spin=" + spin);
            assertEquals(Math.cos(spin), edge.dot(zeroSpinEdge), 1.0E-3f,
                    "edge should rotate around dir by exactly spin=" + spin);

            Vector3f tip = displayVertex(
                    RelicWeaponEngine.javelinRotation(dir, spin), SPRITE_TIP);
            assertTrue(tip.dot(axis) > 0.999f,
                    "tip must remain on dir while spinning at spin=" + spin);
        }
    }

    @Test
    void zeroDirectionFallsBackToForwardSafely() {
        var q = RelicWeaponEngine.javelinRotation(Vec3.ZERO, 1.2f);
        float length = (float) Math.sqrt(q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w);
        assertEquals(1.0f, length, 1.0E-4f, "quaternion must stay normalised");

        Vector3f tip = displayVertex(q, SPRITE_TIP);
        assertTrue(tip.dot(new Vector3f(0.0f, 0.0f, 1.0f)) > 0.999f,
                "zero direction should degrade to +Z");
        assertTrue(Float.isFinite(tip.x) && Float.isFinite(tip.y) && Float.isFinite(tip.z),
                "zero direction must not produce NaN");
    }

    /** Applies the vanilla ItemDisplayRenderer's {@code Ry(PI)} then the Display quaternion. */
    private static Vector3f displayVertex(Quaternionf displayRotation, Vector3f spriteVertex) {
        Vector3f displaySpace = new Quaternionf()
                .rotateY((float) Math.PI)
                .transform(new Vector3f(spriteVertex));
        return displayRotation.transform(displaySpace);
    }

    private static Vector3f vec(Vec3 v) {
        return new Vector3f((float) v.x, (float) v.y, (float) v.z);
    }
}
