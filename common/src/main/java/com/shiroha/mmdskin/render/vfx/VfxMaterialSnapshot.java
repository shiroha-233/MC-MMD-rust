package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest;

import java.util.Map;

/**
 * Immutable per-model, per-frame snapshot of evaluated dynamic VFX surface overrides.
 * Never mutates {@code ModelConfigData}, {@code FxEffect}, {@code EffectPackRuntime.materialData},
 * or shared textures.
 */
public final class VfxMaterialSnapshot {
    public static final VfxMaterialSnapshot EMPTY =
            new VfxMaterialSnapshot(Map.of(), false, VfxManifest.PropBlend.SURFACE, false, false);

    public record EmissionMask(String relativePath, int textureId, float r, float g, float b) { }

    public record MaterialOverride(
            float opacityMultiplier,
            float uvOffsetX,
            float uvOffsetY,
            float baseEmissionR,
            float baseEmissionG,
            float baseEmissionB,
            EmissionMask mask0,
            EmissionMask mask1,
            boolean dissolveEnabled,
            int dissolveTextureId,
            String dissolveTexturePath,
            float dissolveThreshold,
            float dissolveEdgeWidth,
            float dissolveEdgeR,
            float dissolveEdgeG,
            float dissolveEdgeB,
            boolean unlit
    ) {
        public boolean hasEmission() {
            return baseEmissionR != 0.0f || baseEmissionG != 0.0f || baseEmissionB != 0.0f
                    || mask0 != null || mask1 != null;
        }

        public boolean hasUvScroll() {
            return uvOffsetX != 0.0f || uvOffsetY != 0.0f;
        }

        public boolean hasActiveDissolve() {
            return dissolveEnabled && dissolveThreshold > 0.0f;
        }

        /** Non-opacity channels require splitting out of {@code TranslucentDrawOrder} batching. */
        public boolean hasNonOpacityEffect() {
            return hasEmission() || hasUvScroll() || hasActiveDissolve() || unlit;
        }

        public boolean forcesAlphaSource() {
            return opacityMultiplier < 0.999f || hasActiveDissolve();
        }
    }

    private final Map<Integer, MaterialOverride> byMaterialIndex;
    private final boolean unlit;
    private final VfxManifest.PropBlend propBlend;
    private final boolean hasNonOpacityOverride;
    private final boolean hasDissolve;

    public VfxMaterialSnapshot(Map<Integer, MaterialOverride> byMaterialIndex,
                               boolean unlit,
                               VfxManifest.PropBlend propBlend,
                               boolean hasNonOpacityOverride,
                               boolean hasDissolve) {
        this.byMaterialIndex = byMaterialIndex == null || byMaterialIndex.isEmpty()
                ? Map.of() : Map.copyOf(byMaterialIndex);
        this.unlit = unlit;
        this.propBlend = propBlend != null ? propBlend : VfxManifest.PropBlend.SURFACE;
        this.hasNonOpacityOverride = hasNonOpacityOverride || unlit;
        this.hasDissolve = hasDissolve;
    }

    public boolean isEmpty() {
        return byMaterialIndex.isEmpty() && !unlit && propBlend == VfxManifest.PropBlend.SURFACE;
    }

    public boolean hasNonOpacityOverride() {
        return hasNonOpacityOverride;
    }

    public boolean hasDissolve() {
        return hasDissolve;
    }

    public boolean unlit() {
        return unlit;
    }

    public VfxManifest.PropBlend propBlend() {
        return propBlend;
    }

    public boolean isAdditiveProp() {
        return propBlend == VfxManifest.PropBlend.ADDITIVE;
    }

    public boolean isForcedAlphaProp() {
        return propBlend == VfxManifest.PropBlend.ALPHA;
    }

    public MaterialOverride resolve(int materialIndex) {
        return byMaterialIndex.get(materialIndex);
    }

    public Map<Integer, MaterialOverride> overrides() {
        return byMaterialIndex;
    }
}
