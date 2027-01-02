package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.render.pipeline.LightingHelper;

/**
 * Thread-local scope supplying the parent owner's sampled {@link LightingHelper.LightData}
 * to a VFX prop render call so remote players' props do not fall back to {@code mc.player} lighting.
 */
public final class VfxPropRenderScope implements AutoCloseable {
    private static final ThreadLocal<VfxPropRenderScope> CURRENT = new ThreadLocal<>();

    private final VfxPropRenderScope previous;
    private final LightingHelper.LightData lightData;

    private VfxPropRenderScope(VfxPropRenderScope previous, LightingHelper.LightData lightData) {
        this.previous = previous;
        this.lightData = lightData;
    }

    public static VfxPropRenderScope open(LightingHelper.LightData lightData) {
        VfxPropRenderScope scope = new VfxPropRenderScope(CURRENT.get(), lightData);
        CURRENT.set(scope);
        return scope;
    }

    public static LightingHelper.LightData currentLightData() {
        VfxPropRenderScope scope = CURRENT.get();
        return scope == null ? null : scope.lightData;
    }

    @Override
    public void close() {
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
    }
}
