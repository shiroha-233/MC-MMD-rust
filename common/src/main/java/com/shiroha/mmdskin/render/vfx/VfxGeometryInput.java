package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4f;

/**
 * Pure-Java validation and bounds for VFX geometry submission.
 * Keeps malformed host buffers and counts out of OpenGL without per-particle allocation.
 */
final class VfxGeometryInput {
    static final int PARTICLE_STRIDE = 14;
    static final int RIBBON_VERTEX_STRIDE = 9;
    static final int MAX_PARTICLES_PER_DRAW = 65536;
    static final int MAX_RIBBON_VERTICES_PER_DRAW = 131072;
    static final float CUTOFF_THRESHOLD = 0.5f;
    static final float MIN_ALPHA = 0.001f;

    enum RejectReason {
        ACCEPTED,
        NULL_OR_INVALID_MATRIX,
        INVALID_BLEND,
        INVALID_TEXTURE,
        NULL_DATA,
        NON_POSITIVE_COUNT,
        COUNT_EXCEEDS_BUFFER,
        RIBBON_TOO_FEW_VERTICES
    }

    record Check(RejectReason reason, int acceptedCount) {
        boolean accepted() {
            return reason == RejectReason.ACCEPTED;
        }
    }

    private VfxGeometryInput() {
    }

    static Check checkParticles(Matrix4f view, Matrix4f projection, VfxManifest.BlendMode blend,
                                int texture, float[] data, int count) {
        return check(view, projection, blend, texture, data, count, PARTICLE_STRIDE,
                MAX_PARTICLES_PER_DRAW, 1, RejectReason.ACCEPTED);
    }

    static Check checkRibbon(Matrix4f view, Matrix4f projection, VfxManifest.BlendMode blend,
                             int texture, float[] data, int count) {
        Check base = check(view, projection, blend, texture, data, count, RIBBON_VERTEX_STRIDE,
                MAX_RIBBON_VERTICES_PER_DRAW, 2, RejectReason.RIBBON_TOO_FEW_VERTICES);
        return base;
    }

    private static Check check(Matrix4f view, Matrix4f projection, VfxManifest.BlendMode blend,
                               int texture, float[] data, int count, int stride, int maxCount,
                               int minCount, RejectReason tooSmallReason) {
        if (!isUsableMatrix(view) || !isUsableMatrix(projection)) {
            return new Check(RejectReason.NULL_OR_INVALID_MATRIX, 0);
        }
        if (blend == null) {
            return new Check(RejectReason.INVALID_BLEND, 0);
        }
        if (texture <= 0 || texture == Integer.MAX_VALUE) {
            return new Check(RejectReason.INVALID_TEXTURE, 0);
        }
        if (data == null) {
            return new Check(RejectReason.NULL_DATA, 0);
        }
        if (count <= 0 || count < minCount) {
            return new Check(count <= 0 ? RejectReason.NON_POSITIVE_COUNT : tooSmallReason, 0);
        }
        long capacity = (long) data.length / stride;
        if (count > capacity) {
            return new Check(RejectReason.COUNT_EXCEEDS_BUFFER, 0);
        }
        return new Check(RejectReason.ACCEPTED, Math.min(count, maxCount));
    }

    private static boolean isUsableMatrix(Matrix4f m) {
        if (m == null) return false;
        for (int c = 0; c < 4; c++) {
            for (int r = 0; r < 4; r++) {
                if (!Float.isFinite(m.get(r, c))) return false;
            }
        }
        return true;
    }

    /** Finds the first fully finite particle record at or after {@code start}, or -1. */
    static int nextFiniteParticle(float[] data, int from, int end) {
        for (int i = from; i < end; i++) {
            int base = i * PARTICLE_STRIDE;
            boolean ok = true;
            for (int k = 0; k < PARTICLE_STRIDE; k++) {
                if (!Float.isFinite(data[base + k])) { ok = false; break; }
            }
            if (ok) return i;
        }
        return -1;
    }

    /** Counts leading finite vertices; stops before the first non-finite vertex. */
    static int finiteRibbonPrefix(float[] data, int count) {
        int valid = 0;
        for (int i = 0; i < count; i++) {
            int base = i * RIBBON_VERTEX_STRIDE;
            boolean ok = true;
            for (int k = 0; k < RIBBON_VERTEX_STRIDE; k++) {
                if (!Float.isFinite(data[base + k])) { ok = false; break; }
            }
            if (!ok) break;
            valid++;
        }
        return valid;
    }
}
