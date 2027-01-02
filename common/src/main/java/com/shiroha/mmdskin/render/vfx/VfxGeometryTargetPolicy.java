package com.shiroha.mmdskin.render.vfx;

import org.lwjgl.opengl.GL46C;

/**
 * Decides the immediate color target slot and protects Iris auxiliary MRT channels.
 * The draw FBO must bind its scene color at {@code GL_DRAW_BUFFER0} ({@code GL_COLOR_ATTACHMENT0}
 * or {@code GL_BACK}); otherwise additive/alpha submission is skipped rather than guessed.
 */
final class VfxGeometryTargetPolicy {
    record ImmediateTarget(boolean allowed, int drawBuffer, boolean writeAlpha, int outputEncoding) {
    }

    private VfxGeometryTargetPolicy() {
    }

    static ImmediateTarget resolveImmediate(int[] drawBuffers, int drawFbo, int drawBuffer0,
                                            boolean irisActive, boolean shadowPass,
                                            boolean irisPrimaryColorOutput, int outputEncoding) {
        if (drawBuffers == null || drawBuffers.length == 0) {
            return new ImmediateTarget(false, 0, false, 0);
        }
        if (shadowPass || drawBuffer0 != GL46C.GL_COLOR_ATTACHMENT0
                || drawBuffers[0] != GL46C.GL_COLOR_ATTACHMENT0) {
            return new ImmediateTarget(false, 0, false, 0);
        }
        if (irisActive && !irisPrimaryColorOutput) {
            return new ImmediateTarget(false, 0, false, 0);
        }
        int enc = irisActive ? clampEncoding(outputEncoding) : 0;
        // Keep host alpha channel untouched on shader-pack targets and cutout opaque alpha.
        return new ImmediateTarget(true, GL46C.GL_COLOR_ATTACHMENT0, !irisActive, enc);
    }

    static int clampEncoding(int encoding) {
        return encoding >= 0 && encoding <= 2 ? encoding : 0;
    }
}
