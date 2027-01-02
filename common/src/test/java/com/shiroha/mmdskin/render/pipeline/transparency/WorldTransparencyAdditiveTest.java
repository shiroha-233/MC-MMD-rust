package com.shiroha.mmdskin.render.pipeline.transparency;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Pure-Java verification for Phase 2C additive OIT nodes (E1), overflow isolation, and diagnostics. */
class WorldTransparencyAdditiveTest {
    private record SimNode(float r, float g, float b, float encodedAlpha, float depth) {}
    private record SimResult(float r, float g, float b, float a, boolean discarded) {}

    /** Mirrors the exact math in {@code world_transparency_resolve.frag.glsl}. */
    private static SimResult resolve(List<SimNode> frontToBack, float opaqueDepth) {
        if (frontToBack.size() == 1) {
            SimNode n = frontToBack.get(0);
            if (n.depth > opaqueDepth) {
                return new SimResult(0f, 0f, 0f, 0f, true);
            }
            if (n.encodedAlpha < 0.0f) {
                float mag = -n.encodedAlpha;
                return new SimResult(n.r * mag, n.g * mag, n.b * mag, 0.0f, false);
            }
            return new SimResult(n.r * n.encodedAlpha, n.g * n.encodedAlpha, n.b * n.encodedAlpha,
                    n.encodedAlpha, false);
        }
        float cR = 0f, cG = 0f, cB = 0f;
        float T = 1.0f;
        boolean anyVisible = false;
        for (SimNode n : frontToBack) {
            if (n.depth > opaqueDepth) continue;
            if (n.encodedAlpha < 0.0f) {
                float mag = -n.encodedAlpha;
                cR += T * mag * n.r;
                cG += T * mag * n.g;
                cB += T * mag * n.b;
                anyVisible = true;
            } else if (n.encodedAlpha > 0.0f) {
                float a = n.encodedAlpha;
                cR += T * a * n.r;
                cG += T * a * n.g;
                cB += T * a * n.b;
                T *= (1.0f - a);
                anyVisible = true;
            }
            if (T <= 0.00001f) break;
        }
        if (!anyVisible) {
            return new SimResult(0f, 0f, 0f, 0f, true);
        }
        return new SimResult(cR, cG, cB, 1.0f - T, false);
    }

    /** Host blend: GL_ONE, GL_ONE_MINUS_SRC_ALPHA (premultiplied). */
    private static float[] blendOver(float[] dst, SimResult src) {
        if (src.discarded) return dst;
        float inv = 1.0f - src.a;
        return new float[]{
                src.r + inv * dst[0],
                src.g + inv * dst[1],
                src.b + inv * dst[2],
                src.a + inv * dst[3]
        };
    }

    private static String loadShader(String name) throws IOException {
        try (var stream = WorldTransparencyAdditiveTest.class.getResourceAsStream("/assets/mmdskin/shader/" + name)) {
            assertNotNull(stream, "Missing shader resource: " + name);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void e1FrontBlackBackAdditiveYieldsPointThree() {
        float[] bg = {0.2f, 0.2f, 0.2f, 1.0f};
        SimResult res = resolve(List.of(
                new SimNode(0f, 0f, 0f, 0.5f, 0.3f),
                new SimNode(1f, 1f, 1f, -0.4f, 0.5f)
        ), 1.0f);
        assertFalse(res.discarded);
        float[] out = blendOver(bg, res);
        assertEquals(0.3f, out[0], 0.002f);
        assertEquals(0.3f, out[1], 0.002f);
        assertEquals(0.3f, out[2], 0.002f);
        assertEquals(1.0f, out[3], 0.002f);
    }

    @Test
    void e1FrontAdditiveBackBlackYieldsPointFive() {
        float[] bg = {0.2f, 0.2f, 0.2f, 1.0f};
        SimResult res = resolve(List.of(
                new SimNode(1f, 1f, 1f, -0.4f, 0.3f),
                new SimNode(0f, 0f, 0f, 0.5f, 0.5f)
        ), 1.0f);
        assertFalse(res.discarded);
        float[] out = blendOver(bg, res);
        assertEquals(0.5f, out[0], 0.002f);
        assertEquals(0.5f, out[1], 0.002f);
        assertEquals(0.5f, out[2], 0.002f);
        assertEquals(1.0f, out[3], 0.002f);
    }

    @Test
    void e1PureAdditiveSingleAndMultiNodeYieldPointSixWithZeroCoverage() {
        float[] bg = {0.2f, 0.2f, 0.2f, 0.75f};

        // Single-node fast path
        SimResult single = resolve(List.of(new SimNode(1f, 1f, 1f, -0.4f, 0.4f)), 1.0f);
        assertFalse(single.discarded);
        assertEquals(0.0f, single.a, 1e-6f);
        float[] outSingle = blendOver(bg, single);
        assertEquals(0.6f, outSingle[0], 0.002f);
        assertEquals(0.75f, outSingle[3], 0.002f);

        // Multi-node path (0.15 + 0.25 = 0.4)
        SimResult multi = resolve(List.of(
                new SimNode(1f, 1f, 1f, -0.15f, 0.3f),
                new SimNode(1f, 1f, 1f, -0.25f, 0.5f)
        ), 1.0f);
        assertFalse(multi.discarded);
        assertEquals(0.0f, multi.a, 1e-6f);
        float[] outMulti = blendOver(bg, multi);
        assertEquals(0.6f, outMulti[0], 0.002f);
        assertEquals(0.75f, outMulti[3], 0.002f);

        // Occluded additive node is discarded
        SimResult occluded = resolve(List.of(new SimNode(1f, 1f, 1f, -0.4f, 0.9f)), 0.5f);
        assertTrue(occluded.discarded);
    }

    @Test
    void captureAndResolveShadersPreserveLayoutAndIsolateAdditiveOverflow() throws IOException {
        String capture = loadShader("world_transparency_capture.glsl");
        assertTrue(capture.contains("void mmdStore(vec4 color)"));
        assertTrue(capture.contains("void mmdStoreAdditive(vec4 color)"));
        assertTrue(capture.contains("packHalf2x16(vec2(rgb.b, -alpha))"));
        assertTrue(capture.contains("atomicAdd(mmdReserved1, 1u);"));
        // Verify mmdStoreAdditive never touches mmdPixels[pixel].opacity / alpha in overflow branch.
        int addStart = capture.indexOf("void mmdStoreAdditive");
        String addBody = capture.substring(addStart);
        assertFalse(addBody.contains(".opacity"));
        assertFalse(addBody.contains(".alpha"));
        assertFalse(addBody.contains("atomicAdd(mmdOverflow"));

        String resolve = loadShader("world_transparency_resolve.frag.glsl");
        assertTrue(resolve.contains("if (color.a < 0.0)"));
        assertTrue(resolve.contains("if (!anyVisible) discard;"));
        assertTrue(resolve.contains("fragColor = vec4(C, 1.0 - T);"));
    }

    @Test
    void programKeyAndDiagnosticsDecodeNegativeAlphaCleanly() {
        var normalKey = new WorldTransparencyPipeline.ProgramKey(17, false);
        var additiveKey = new WorldTransparencyPipeline.ProgramKey(17, true);
        assertNotEquals(normalKey, additiveKey);
        assertEquals(new WorldTransparencyPipeline.ProgramKey(17, true), additiveKey);

        var norm = WorldTransparencyPixelDiagnostics.decodeEncodedAlpha(0.5f);
        assertFalse(norm.additive());
        assertEquals(0.5f, norm.magnitude(), 1e-6f);

        var add = WorldTransparencyPixelDiagnostics.decodeEncodedAlpha(-0.4f);
        assertTrue(add.additive());
        assertEquals(0.4f, add.magnitude(), 1e-6f);
    }
}
