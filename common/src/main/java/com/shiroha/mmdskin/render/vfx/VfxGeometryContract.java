package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4f;

/**
 * Pure-Java validation, sorting and target-selection rules for VFX particle and ribbon geometry.
 * Kept free of OpenGL calls so unit tests can run headlessly.
 */
public final class VfxGeometryContract {
    public static final int PARTICLE_STRIDE = 14;
    public static final int RIBBON_STRIDE = 9;
    public static final float CUTOUT_THRESHOLD = 0.5f;

    public static final int MODE_CUTOUT = 0;
    public static final int MODE_ALPHA = 1;
    public static final int MODE_ADDITIVE = 2;

    private VfxGeometryContract() {
    }

    public static int modeFor(VfxManifest.BlendMode blend) {
        if (blend == null) return MODE_ALPHA;
        return switch (blend) {
            case CUTOUT -> MODE_CUTOUT;
            case ADDITIVE -> MODE_ADDITIVE;
            case ALPHA -> MODE_ALPHA;
        };
    }

    /** Returns the number of valid instances (clamped to data length and non-negative count). */
    public static int validParticleCount(float[] data, int count) {
        if (data == null || count <= 0) return 0;
        long available = data.length / PARTICLE_STRIDE;
        int n = (int) Math.min((long) count, available);
        int valid = 0;
        while (valid < n && finiteParticle(data, valid * PARTICLE_STRIDE)) {
            valid++;
        }
        return valid;
    }

    /**
     * Compacts valid particles to the front of a packed destination array so malformed trailing
     * entries never stop valid earlier entries from rendering.
     */
    public static int packValidParticles(float[] src, int requestedCount, float[] dst) {
        if (src == null || dst == null || requestedCount <= 0) return 0;
        int limit = (int) Math.min((long) requestedCount, src.length / PARTICLE_STRIDE);
        int limitByDst = dst.length / PARTICLE_STRIDE;
        if (limit > limitByDst) limit = limitByDst;
        int out = 0;
        for (int i = 0; i < limit; i++) {
            int base = i * PARTICLE_STRIDE;
            if (!finiteParticle(src, base)) continue;
            int dstBase = out * PARTICLE_STRIDE;
            if (dstBase != base) {
                System.arraycopy(src, base, dst, dstBase, PARTICLE_STRIDE);
            }
            out++;
        }
        return out;
    }

    private static boolean finiteParticle(float[] data, int base) {
        for (int k = 0; k < PARTICLE_STRIDE; k++) {
            float v = data[base + k];
            if (!Float.isFinite(v)) return false;
        }
        // Width and height must not be negative (zero-size quads simply rasterize nothing).
        return data[base + 3] >= 0.0f && data[base + 4] >= 0.0f;
    }

    /** Returns vertex count aligned to complete endpoint pairs. */
    public static int validRibbonVertices(float[] data, int count) {
        if (data == null || count < 4) return 0;
        int aligned = count & ~1;
        int maxVertices = (data.length / RIBBON_STRIDE) & ~1;
        if (aligned > maxVertices) aligned = maxVertices;
        if (aligned < 4) return 0;
        for (int i = 0; i < aligned * RIBBON_STRIDE; i++) {
            if (!Float.isFinite(data[i])) {
                // Trim to the complete pair boundary before the first non-finite float.
                int pairBefore = (i / (2 * RIBBON_STRIDE)) * 2;
                return pairBefore >= 4 ? pairBefore : 0;
            }
        }
        return aligned;
    }

    /** View-space Z (negative in front of camera) for a particle center. */
    public static float viewSpaceZ(float[] data, int particleIndex, Matrix4f view) {
        int base = particleIndex * PARTICLE_STRIDE;
        float x = data[base], y = data[base + 1], z = data[base + 2];
        return view.m02() * x + view.m12() * y + view.m22() * z + view.m32();
    }

    /** Computes view-space Z for each packed particle; returns view Z per original slot. */
    public static float[] particleViewZ(float[] packedData, int count, Matrix4f view) {
        float[] z = new float[count];
        float m02 = view.m02(), m12 = view.m12(), m22 = view.m22(), m32 = view.m32();
        for (int i = 0; i < count; i++) {
            int b = i * PARTICLE_STRIDE;
            z[i] = m02 * packedData[b] + m12 * packedData[b + 1] + m22 * packedData[b + 2] + m32;
        }
        return z;
    }

    /**
     * Back-to-front order for immediate alpha blending: smallest view Z (farthest along -Z) first.
     * Ties preserve original order for deterministic output.
     */
    public static int[] backToFrontOrder(float[] viewZ) {
        Integer[] idx = new Integer[viewZ.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> {
            int cmp = Float.compare(viewZ[a], viewZ[b]);
            return cmp != 0 ? cmp : Integer.compare(a, b);
        });
        int[] out = new int[idx.length];
        for (int i = 0; i < idx.length; i++) out[i] = idx[i];
        return out;
    }

    public static void reorderParticles(float[] src, float[] dst, int[] order) {
        for (int i = 0; i < order.length; i++) {
            System.arraycopy(src, order[i] * PARTICLE_STRIDE, dst, i * PARTICLE_STRIDE, PARTICLE_STRIDE);
        }
    }

    /**
     * Immediate blend state for draw buffer slot 0 (indexed).
     */
    public record ImmediateBlend(boolean blendEnabled, boolean depthWrite,
                                 int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                                 boolean writeAlpha) {
    }

    public static ImmediateBlend immediateBlend(VfxManifest.BlendMode mode, boolean irisTarget) {
        return switch (mode == null ? VfxManifest.BlendMode.ALPHA : mode) {
            case CUTOUT -> new ImmediateBlend(false, true,
                    0, 0, 0, 0, !irisTarget);
            case ADDITIVE -> new ImmediateBlend(true, false,
                    0x0302, 1, 0, 1, !irisTarget); // SRC_ALPHA=0x0302, ONE=1, ZERO=0: dst alpha preserved
            case ALPHA -> new ImmediateBlend(true, false,
                    0x0302, 0x0303, 1, 0x0303, !irisTarget); // SRC_ALPHA, ONE_MINUS_SRC_ALPHA, ONE, ONE_MINUS_SRC_ALPHA
        };
    }

    /**
     * Chooses the draw buffer value to bind temporarily for a single-output shader so other MRT
     * attachments cannot receive undefined fragment values. Returns -1 if target is unverified.
     * Pure decision table tested without a GL context.
     */
    public static int selectImmediateDrawBuffer(int[] drawBuffers, int colorSlot, boolean irisTarget,
                                                 boolean hasPrimaryColorOutput, int maxDrawBuffers) {
        if (drawBuffers == null || drawBuffers.length == 0 || maxDrawBuffers <= 0) return -1;
        if (colorSlot < 0 || colorSlot >= drawBuffers.length || colorSlot >= maxDrawBuffers) return -1;
        int target = drawBuffers[colorSlot];
        if (target == 0 /* GL_NONE */) return -1;
        if (!irisTarget) {
            // Vanilla target must already direct draw buffer 0 to its primary color storage.
            return colorSlot == 0 ? target : -1;
        }
        // Iris: require confirmed primary color output mapping and non-NONE attachment at that slot.
        return hasPrimaryColorOutput ? target : -1;
    }

    /** Exact match for vanilla fog.glsl linear_fog factor (smoothstep inside [start, end)). */
    public static float fogFactor(float distance, float start, float end) {
        if (!(end > start)) return 0.0f;
        if (distance <= start) return 0.0f;
        if (distance < end) {
            float t = (distance - start) / (end - start);
            return t * t * (3.0f - 2.0f * t);
        }
        return 1.0f;
    }

    public static float[] encodeLinearToOutput(float r, float g, float b, int outputEncoding) {
        float pr = Math.max(r, 0.0f);
        float pg = Math.max(g, 0.0f);
        float pb = Math.max(b, 0.0f);
        if (outputEncoding == 1) {
            return new float[]{(float) Math.pow(pr, 1.1), (float) Math.pow(pg, 1.1), (float) Math.pow(pb, 1.1)};
        }
        float exp = outputEncoding == 2 ? 2.2f : (1.0f / 2.2f);
        return new float[]{(float) Math.pow(pr, exp), (float) Math.pow(pg, exp), (float) Math.pow(pb, exp)};
    }
}