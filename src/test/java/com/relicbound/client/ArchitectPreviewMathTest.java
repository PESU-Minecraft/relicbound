package com.relicbound.client;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Pure-math checks for the Architect's Scepter 3D preview: face winding,
 * orthographic framing, affine UV inversion and scanline silhouette coverage.
 */
class ArchitectPreviewMathTest {

    @Test
    void faceVertsAreOutwardWoundCyclicQuads() {
        for (int f = 0; f < ArchitectScreen.FACE_NORMAL.length; f++) {
            int[] normal = ArchitectScreen.FACE_NORMAL[f];
            int[] verts = ArchitectScreen.FACE_VERTS[f];
            assertEquals(4, verts.length, "face " + f + " must have 4 corners");

            int nonZero = 0;
            int axis = -1;
            for (int a = 0; a < 3; a++) {
                if (normal[a] != 0) {
                    nonZero++;
                    axis = a;
                    assertEquals(1, Math.abs(normal[a]), "normal component must be unit");
                }
            }
            assertEquals(1, nonZero, "face normal must be one-hot: " + f);
            int expectedBit = normal[axis] > 0 ? 1 : 0;

            boolean[] seen = new boolean[8];
            for (int i = 0; i < 4; i++) {
                int bits = verts[i];
                assertTrue(bits >= 0 && bits < 8, "corner bit index out of range");
                assertFalse(seen[bits], "face " + f + " repeats corner " + bits);
                seen[bits] = true;

                int coord = (bits >> axis) & 1;
                assertEquals(expectedBit, coord,
                        "face " + f + " corner " + bits + " must lie on the normal plane");

                int next = verts[(i + 1) & 3];
                assertEquals(1, Integer.bitCount(bits ^ next),
                        "face " + f + " edge " + i + " must connect adjacent corners");
            }

            int[][] p = new int[4][3];
            for (int i = 0; i < 4; i++) {
                p[i][0] = (verts[i] & 1) != 0 ? 1 : 0;
                p[i][1] = (verts[i] & 2) != 0 ? 1 : 0;
                p[i][2] = (verts[i] & 4) != 0 ? 1 : 0;
            }
            int[] e1 = {p[1][0] - p[0][0], p[1][1] - p[0][1], p[1][2] - p[0][2]};
            int[] e2 = {p[3][0] - p[0][0], p[3][1] - p[0][1], p[3][2] - p[0][2]};
            int[] cross = {
                    e1[1] * e2[2] - e1[2] * e2[1],
                    e1[2] * e2[0] - e1[0] * e2[2],
                    e1[0] * e2[1] - e1[1] * e2[0]
            };
            assertArrayEquals(normal, cross,
                    "face " + f + " (v1-v0) x (v3-v0) must equal outward normal");
        }
    }

    @Test
    void orthographicProjectionAndAffineQuadsStayInBoundsWithContiguousSilhouette() {
        int[][] shapes = {{3, 1, 3}, {3, 3, 3}};
        int clipX0 = 20;
        int clipY0 = 16;
        int canvasW = 180;
        int canvasH = 200;
        int clipX1 = clipX0 + canvasW;
        int clipY1 = clipY0 + canvasH;

        for (int[] shape : shapes) {
            int sx = shape[0];
            int sy = shape[1];
            int sz = shape[2];
            ArchitectScreen.Camera cam = ArchitectScreen.fitCamera(
                    -0.65f, 0.55f, sx, sy, sz, clipX0, clipY0, canvasW, canvasH);

            float centerOffX = (sx - 1) * 0.5f;
            float centerOffY = (sy - 1) * 0.5f;
            float centerOffZ = (sz - 1) * 0.5f;

            List<List<int[]>> rowSpans = new ArrayList<>(canvasH);
            for (int y = 0; y < canvasH; y++) rowSpans.add(new ArrayList<>());

            float[] cornerPx = new float[8];
            float[] cornerPy = new float[8];
            float[] qx = new float[4];
            float[] qy = new float[4];
            int visibleFaces = 0;

            for (int gx = 0; gx < sx; gx++) {
                for (int gy = 0; gy < sy; gy++) {
                    for (int gz = 0; gz < sz; gz++) {
                        float wx = gx - centerOffX;
                        float wy = gy - centerOffY;
                        float wz = gz - centerOffZ;
                        for (int bits = 0; bits < 8; bits++) {
                            float cox = (bits & 1) != 0 ? 0.5f : -0.5f;
                            float coy = (bits & 2) != 0 ? 0.5f : -0.5f;
                            float coz = (bits & 4) != 0 ? 0.5f : -0.5f;
                            cornerPx[bits] = cam.projX(wx + cox, wy + coy, wz + coz);
                            cornerPy[bits] = cam.projY(wx + cox, wy + coy, wz + coz);
                            assertTrue(cornerPx[bits] >= clipX0 - 1E-3f && cornerPx[bits] <= clipX1 + 1E-3f,
                                    "projected x outside clip: " + cornerPx[bits]);
                            assertTrue(cornerPy[bits] >= clipY0 - 1E-3f && cornerPy[bits] <= clipY1 + 1E-3f,
                                    "projected y outside clip: " + cornerPy[bits]);
                        }

                        for (int f = 0; f < 6; f++) {
                            int[] nrm = ArchitectScreen.FACE_NORMAL[f];
                            int nx = nrm[0], ny = nrm[1], nz = nrm[2];
                            int ax = gx + nx, ay = gy + ny, az = gz + nz;
                            if (ax >= 0 && ax < sx && ay >= 0 && ay < sy && az >= 0 && az < sz) {
                                continue;
                            }
                            if (nx * cam.camX + ny * cam.camY + nz * cam.camZ <= 0.0001f) continue;

                            int[] verts = ArchitectScreen.FACE_VERTS[f];
                            for (int k = 0; k < 4; k++) {
                                qx[k] = cornerPx[verts[k]];
                                qy[k] = cornerPy[verts[k]];
                            }
                            float[] inv = ArchitectScreen.affineQuadInverse(qx, qy);
                            assertNotNull(inv, "visible face must have non-degenerate Jacobian");
                            assertTrue(Math.abs(inv[0]) > 1E-4f, "determinant must be non-zero");
                            visibleFaces++;

                            // Verify the inverse recovers (u, 1-v) basis coordinates for every corner.
                            for (int k = 0; k < 4; k++) {
                                float expectA = (k == 1 || k == 2) ? 1f : 0f;
                                float expectB = (k == 2 || k == 3) ? 1f : 0f;
                                float dx = qx[k] - qx[0];
                                float dy = qy[k] - qy[0];
                                float a = inv[1] * dx + inv[2] * dy;
                                float b = inv[3] * dx + inv[4] * dy;
                                assertEquals(expectA, a, 1E-3f, "affine a at corner " + k);
                                assertEquals(expectB, b, 1E-3f, "affine b at corner " + k);
                            }

                            float minYf = Math.min(Math.min(qy[0], qy[1]), Math.min(qy[2], qy[3]));
                            float maxYf = Math.max(Math.max(qy[0], qy[1]), Math.max(qy[2], qy[3]));
                            int yStart = Math.max(clipY0, (int) Math.floor(minYf));
                            int yEnd = Math.min(clipY1, (int) Math.ceil(maxYf));
                            int rows = yEnd - yStart;
                            if (rows <= 0) continue;
                            float[] mins = new float[rows];
                            float[] maxs = new float[rows];
                            ArchitectScreen.computeQuadScanlines(qx, qy, yStart, rows, mins, maxs);
                            for (int r = 0; r < rows; r++) {
                                if (mins[r] >= maxs[r]) continue;
                                int xa = (int) Math.ceil(mins[r] - 0.5f);
                                int xb = (int) Math.floor(maxs[r] - 0.5f) + 1;
                                if (xb <= xa) {
                                    xa = Math.round((mins[r] + maxs[r]) * 0.5f);
                                    xb = xa + 1;
                                }
                                xa = Math.max(clipX0, xa);
                                xb = Math.min(clipX1, xb);
                                if (xa < xb) {
                                    rowSpans.get(yStart + r - clipY0).add(new int[]{xa, xb});
                                }
                            }
                        }
                    }
                }
            }

            assertTrue(visibleFaces > 0, "shape must have visible faces");
            int coveredPixels = 0;
            for (int y = 0; y < canvasH; y++) {
                List<int[]> spans = rowSpans.get(y);
                if (spans.isEmpty()) continue;
                spans.sort(Comparator.comparingInt(s -> s[0]));
                int end = spans.get(0)[1];
                coveredPixels += end - spans.get(0)[0];
                for (int i = 1; i < spans.size(); i++) {
                    int[] next = spans.get(i);
                    assertTrue(next[0] <= end + 0,
                            "gap between adjacent face scanline spans on row " + (clipY0 + y)
                                    + ": previous ends " + end + ", next starts " + next[0]);
                    if (next[1] > end) {
                        coveredPixels += next[1] - end;
                        end = next[1];
                    }
                }
            }
            assertTrue(coveredPixels > 0, "rasterized silhouette must cover pixels");
        }
    }

    @Test
    void degenerateQuadsReturnNullTransform() {
        float[] xs = {4f, 4f, 9f, 9f};
        float[] ys = {4f, 4f, 9f, 9f};
        assertNull(ArchitectScreen.affineQuadInverse(xs, ys));
    }
}
