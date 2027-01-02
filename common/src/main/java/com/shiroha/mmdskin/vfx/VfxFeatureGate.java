package com.shiroha.mmdskin.vfx;

/**
 * Feature gate controlling which VFX primitives and modes are enabled at bind time.
 * Phase 1 disables Phase 2–5 features with explicit {@link VfxDiagnostic.Code#FEATURE_PENDING} diagnostics
 * instead of silently ignoring them.
 */
public record VfxFeatureGate(
        boolean attachedPropEnabled,
        boolean propNonDefaultLightingOrBlendEnabled,
        boolean materialOverrideEnabled,
        boolean nativeParticlesEnabled,
        boolean bedrockParticlesEnabled,
        boolean ribbonTrailEnabled
) {
    public static final VfxFeatureGate ALL_ENABLED = new VfxFeatureGate(true, true, true, true, true, true);

    public static final VfxFeatureGate PHASE_1 = new VfxFeatureGate(true, false, false, false, false, false);

    public static final VfxFeatureGate PHASE_2 = new VfxFeatureGate(true, true, true, false, false, false);

    public String pendingReason(VfxManifest.EffectDef effect) {
        if (effect instanceof VfxManifest.PropEffect prop) {
            if (!attachedPropEnabled) {
                return "attached_prop is disabled in current phase";
            }
            if (!propNonDefaultLightingOrBlendEnabled
                    && (prop.lighting() != VfxManifest.PropLighting.TOON_LIT
                    || prop.blend() != VfxManifest.PropBlend.SURFACE)) {
                return "attached_prop lighting=" + prop.lighting() + " / blend=" + prop.blend()
                        + " requires Phase 2";
            }
            return null;
        }
        if (effect instanceof VfxManifest.MaterialOverrideEffect) {
            return materialOverrideEnabled ? null : "material_override requires Phase 2";
        }
        if (effect instanceof VfxManifest.ParticleEmitterEffect particle) {
            if (particle.isBedrock()) {
                return bedrockParticlesEnabled ? null : "bedrock particle importer requires Phase 5";
            }
            return nativeParticlesEnabled ? null : "particle_emitter requires Phase 3";
        }
        if (effect instanceof VfxManifest.RibbonTrailEffect) {
            return ribbonTrailEnabled ? null : "ribbon_trail requires Phase 4";
        }
        throw new IllegalStateException("Unexpected EffectDef: " + effect);
    }
}
