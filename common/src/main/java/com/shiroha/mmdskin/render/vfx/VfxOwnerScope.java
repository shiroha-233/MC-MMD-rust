package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import org.joml.Matrix4f;

/**
 * Thread-local scope opened around a world owner draw in {@code PlayerModelRenderCoordinator}.
 * Only when a real renderer backend actually applies the owner's root transform (not shadow,
 * not GUI/inventory, not a VFX prop) does it call {@link #markSubmitted(Matrix4f, LightingHelper.LightData)}.
 */
public final class VfxOwnerScope implements AutoCloseable {
    private static final ThreadLocal<VfxOwnerScope> CURRENT = new ThreadLocal<>();

    private final VfxOwnerScope previous;
    private final float ownerGlobalAlpha;
    private boolean submitted;
    private Matrix4f ownerRootPoseA;
    private LightingHelper.LightData ownerLightData;

    private VfxOwnerScope(VfxOwnerScope previous, float ownerGlobalAlpha) {
        this.previous = previous;
        this.ownerGlobalAlpha = clamp01(ownerGlobalAlpha);
    }

    public static VfxOwnerScope open(float ownerGlobalAlpha) {
        VfxOwnerScope scope = new VfxOwnerScope(CURRENT.get(), ownerGlobalAlpha);
        CURRENT.set(scope);
        return scope;
    }

    public static VfxOwnerScope current() {
        return CURRENT.get();
    }

    public void markSubmitted(Matrix4f rootPoseA, LightingHelper.LightData lightData) {
        if (rootPoseA == null) {
            return;
        }
        if (this.ownerRootPoseA == null) {
            this.ownerRootPoseA = new Matrix4f(rootPoseA);
        } else {
            this.ownerRootPoseA.set(rootPoseA);
        }
        this.ownerLightData = lightData;
        this.submitted = true;
    }

    public boolean isSubmitted() {
        return submitted && ownerRootPoseA != null;
    }

    public Matrix4f ownerRootPoseA() {
        return ownerRootPoseA;
    }

    public LightingHelper.LightData ownerLightData() {
        return ownerLightData;
    }

    public float ownerGlobalAlpha() {
        return ownerGlobalAlpha;
    }

    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) return 0.0f;
        return Math.max(0.0f, Math.min(1.0f, value));
    }
}
