package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4f;

/**
 * Pure-Java matrix math for VFX attached props matching {@code implementation_plan.md} §4.3:
 * <pre>
 * L = T(offset_pmx) * Rx * Ry * Rz
 * socketPose = A * B * L
 * desiredPropPose = socketPose * S(k)
 * </pre>
 * Rotations are converted from degrees to radians exactly once. No held-item 10x multiplier is applied.
 */
public final class VfxPropMath {
    private static final float DEG_TO_RAD = (float) (Math.PI / 180.0);

    private VfxPropMath() {
    }

    /** Computes {@code L = T(offset) * Rx(rotX) * Ry(rotY) * Rz(rotZ)}. */
    public static Matrix4f computeLocalOffset(VfxManifest.Vec3 offset, VfxManifest.Vec3 rotationDeg, Matrix4f dest) {
        Matrix4f out = dest != null ? dest : new Matrix4f();
        float tx = offset != null ? offset.x() : 0.0f;
        float ty = offset != null ? offset.y() : 0.0f;
        float tz = offset != null ? offset.z() : 0.0f;
        float rx = rotationDeg != null ? rotationDeg.x() * DEG_TO_RAD : 0.0f;
        float ry = rotationDeg != null ? rotationDeg.y() * DEG_TO_RAD : 0.0f;
        float rz = rotationDeg != null ? rotationDeg.z() * DEG_TO_RAD : 0.0f;

        out.identity()
                .translate(tx, ty, tz)
                .rotateX(rx)
                .rotateY(ry)
                .rotateZ(rz);
        return out;
    }

    /** Computes {@code socketPose = A * B * L}. */
    public static Matrix4f computeSocketPose(Matrix4f ownerRootA, Matrix4f boneGlobalB, Matrix4f localOffsetL, Matrix4f dest) {
        Matrix4f out = dest != null ? dest : new Matrix4f();
        ownerRootA.mul(boneGlobalB, out);
        out.mul(localOffsetL);
        return out;
    }

    /** Computes {@code desiredPropPose = A * B * L * S(scale)}. */
    public static Matrix4f computeDesiredPropPose(Matrix4f ownerRootA,
                                                  Matrix4f boneGlobalB,
                                                  Matrix4f localOffsetL,
                                                  float uniformScale,
                                                  Matrix4f dest) {
        Matrix4f out = computeSocketPose(ownerRootA, boneGlobalB, localOffsetL, dest);
        out.scale(uniformScale);
        return out;
    }

    /** Convenience overload using manifest offset/rotation definitions. */
    public static Matrix4f computeDesiredPropPose(Matrix4f ownerRootA,
                                                  Matrix4f boneGlobalB,
                                                  VfxManifest.Vec3 offset,
                                                  VfxManifest.Vec3 rotationDeg,
                                                  float uniformScale,
                                                  Matrix4f dest) {
        Matrix4f local = computeLocalOffset(offset, rotationDeg, new Matrix4f());
        return computeDesiredPropPose(ownerRootA, boneGlobalB, local, uniformScale, dest);
    }

    /** Validates that every entry of a 4x4 matrix is finite. */
    public static boolean isFinite(Matrix4f m) {
        return m != null
                && Float.isFinite(m.m00()) && Float.isFinite(m.m01()) && Float.isFinite(m.m02()) && Float.isFinite(m.m03())
                && Float.isFinite(m.m10()) && Float.isFinite(m.m11()) && Float.isFinite(m.m12()) && Float.isFinite(m.m13())
                && Float.isFinite(m.m20()) && Float.isFinite(m.m21()) && Float.isFinite(m.m22()) && Float.isFinite(m.m23())
                && Float.isFinite(m.m30()) && Float.isFinite(m.m31()) && Float.isFinite(m.m32()) && Float.isFinite(m.m33());
    }
}
