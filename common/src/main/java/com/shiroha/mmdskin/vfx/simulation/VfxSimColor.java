package com.shiroha.mmdskin.vfx.simulation;

/** Color and numeric helpers for pure-Java VFX simulation. */
final class VfxSimColor {
    private VfxSimColor() {
    }

    /** IEC 61966-2-1 sRGB to linear conversion, clamped to [0, 1]. */
    static float srgbToLinear(float c) {
        float v = Math.max(0f, Math.min(1f, c));
        return v <= 0.04045f ? v / 12.92f : (float) Math.pow((v + 0.055f) / 1.055f, 2.4);
    }

    static float clamp01(float v) {
        return v < 0f ? 0f : Math.min(1f, v);
    }

    static float lerp(float from, float to, float t) {
        return from + (to - from) * t;
    }
}
