package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure-Java evaluator producing immutable per-frame {@link VfxMaterialSnapshot}s for either
 * the owner model ({@code "owner"}) or a specific attached prop ({@code effectId}).
 * <p>
 * Implements {@code manifest-v1.md} §3.3 stacking, clamping, curve evaluation, fade-out dissolve
 * isolation, and capability gating without mutating any shared model or effect-pack state.
 */
public final class VfxMaterialEvaluator {
    private static final float MAX_EMISSION = (float) VfxLimits.MAX_EMISSION_INTENSITY;
    private static final float MAX_EDGE_WIDTH = (float) VfxLimits.MAX_EDGE_WIDTH;

    @FunctionalInterface
    public interface TextureResolver {
        /** Returns a valid OpenGL texture ID (> 0) for {@code relativePath}, or {@code 0} if unavailable. */
        int resolve(String relativePath);
    }

    private VfxMaterialEvaluator() {
    }

    public static VfxMaterialSnapshot evaluate(String targetModelId,
                                               VfxPlanBinder.BoundPlan plan,
                                               VfxRuntimePorts.FrameState frameState,
                                               double nowSeconds,
                                               boolean unlit,
                                               VfxManifest.PropBlend propBlend,
                                               boolean dissolveSupported,
                                               TextureResolver textureResolver,
                                               VfxDiagnostic.Collector diagnostics) {
        String safeTarget = targetModelId == null || targetModelId.isEmpty()
                ? VfxLimits.OWNER_MODEL_ID : targetModelId;
        VfxManifest.PropBlend safeBlend = propBlend != null ? propBlend : VfxManifest.PropBlend.SURFACE;
        if (plan == null || frameState == null) {
            return unlit || safeBlend != VfxManifest.PropBlend.SURFACE
                    ? new VfxMaterialSnapshot(Map.of(), unlit, safeBlend, unlit, false)
                    : VfxMaterialSnapshot.EMPTY;
        }

        String modelFile = plan.manifest().modelFile();
        Map<Integer, Accumulator> accByMat = new LinkedHashMap<>();

        for (VfxPlanBinder.BoundEffect bound : plan.effects().values()) {
            if (!bound.isUsable()) {
                continue;
            }
            if (!(bound.def() instanceof VfxManifest.MaterialOverrideEffect matDef)) {
                continue;
            }
            if (!safeTarget.equals(matDef.target().model())) {
                continue;
            }
            VfxPlanBinder.BoundMaterialTarget target = bound.materialTarget();
            if (target == null || target.status() != VfxPlanBinder.BindingStatus.BOUND || target.materialIndex() < 0) {
                continue;
            }
            VfxRuntimePorts.EffectSnapshot snap = frameState.effect(matDef.id());
            if (snap == null || !snap.visible()) {
                continue;
            }
            float g = clamp01(snap.alpha());
            Accumulator acc = accByMat.computeIfAbsent(target.materialIndex(), k -> new Accumulator());
            if (acc.appliedCount >= VfxLimits.MAX_MATERIAL_OVERRIDES_PER_MATERIAL) {
                recordDiag(diagnostics, VfxDiagnostic.warn(
                        modelFile, matDef.id(), "$.effects." + matDef.id(),
                        VfxDiagnostic.Code.BUDGET_CLAMPED,
                        "Exceeded max " + VfxLimits.MAX_MATERIAL_OVERRIDES_PER_MATERIAL + " overrides on material " + target.materialIndex(),
                        "isolate_excess_override"));
                continue;
            }
            acc.appliedCount++;

            // 1. Opacity: mix(1, opacity, g) multiplied across overrides.
            if (matDef.opacity() != null) {
                float rawOpacity = clamp01(evaluateScalar(matDef.opacity(), snap));
                float factor = 1.0f + (rawOpacity - 1.0f) * g;
                acc.opacity *= clamp01(factor);
            }

            // 2. UV scroll: speed * elapsed, wrapped mod 1.0 to preserve float precision.
            if (matDef.uvScroll() != null) {
                double elapsed = Math.max(0.0, nowSeconds);
                acc.uvX = wrapUnit(acc.uvX + matDef.uvScroll().x() * elapsed);
                acc.uvY = wrapUnit(acc.uvY + matDef.uvScroll().y() * elapsed);
            }

            // 3. Emission: sRGB -> linear * intensity * g, max 2 distinct masks, total intensity <= 8.0.
            if (matDef.emission() != null) {
                applyEmission(modelFile, matDef.id(), matDef.emission(), snap, g, textureResolver, diagnostics, acc);
            }

            // 4. Dissolve: first active definition wins; capability-gated per channel.
            if (matDef.dissolve() != null) {
                applyDissolve(modelFile, matDef.id(), matDef.dissolve(), snap, g,
                        dissolveSupported, textureResolver, diagnostics, acc);
            }
        }

        if (accByMat.isEmpty()) {
            return unlit || safeBlend != VfxManifest.PropBlend.SURFACE
                    ? new VfxMaterialSnapshot(Map.of(), unlit, safeBlend, unlit, false)
                    : VfxMaterialSnapshot.EMPTY;
        }

        Map<Integer, VfxMaterialSnapshot.MaterialOverride> resolved = new LinkedHashMap<>();
        boolean anyNonOpacity = unlit;
        boolean anyDissolve = false;

        for (Map.Entry<Integer, Accumulator> entry : accByMat.entrySet()) {
            Accumulator acc = entry.getValue();
            // Clamp total summed emission intensity to <= 8.0 without changing hue ratio.
            float totalIntensity = acc.totalEmissionIntensity;
            float emissionScale = totalIntensity > MAX_EMISSION && totalIntensity > 0.0f
                    ? (MAX_EMISSION / totalIntensity) : 1.0f;

            VfxMaterialSnapshot.EmissionMask mask0 = acc.masks.size() >= 1 ? acc.masks.get(0).scaled(emissionScale) : null;
            VfxMaterialSnapshot.EmissionMask mask1 = acc.masks.size() >= 2 ? acc.masks.get(1).scaled(emissionScale) : null;

            VfxMaterialSnapshot.MaterialOverride ov = new VfxMaterialSnapshot.MaterialOverride(
                    acc.opacity,
                    (float) acc.uvX,
                    (float) acc.uvY,
                    acc.baseR * emissionScale,
                    acc.baseG * emissionScale,
                    acc.baseB * emissionScale,
                    mask0,
                    mask1,
                    acc.dissolveEnabled,
                    acc.dissolveTextureId,
                    acc.dissolveTexturePath,
                    acc.dissolveThreshold,
                    acc.dissolveEdgeWidth,
                    acc.dissolveEdgeR,
                    acc.dissolveEdgeG,
                    acc.dissolveEdgeB,
                    unlit);
            if (ov.hasNonOpacityEffect()) {
                anyNonOpacity = true;
            }
            if (ov.hasActiveDissolve()) {
                anyDissolve = true;
            }
            resolved.put(entry.getKey(), ov);
        }

        return new VfxMaterialSnapshot(resolved, unlit, safeBlend, anyNonOpacity, anyDissolve);
    }

    private static void applyEmission(String modelFile,
                                      String effectId,
                                      VfxManifest.EmissionDef def,
                                      VfxRuntimePorts.EffectSnapshot snap,
                                      float g,
                                      TextureResolver textureResolver,
                                      VfxDiagnostic.Collector diagnostics,
                                      Accumulator acc) {
        float rawIntensity = Math.max(0.0f, Math.min(MAX_EMISSION, evaluateScalar(def.intensity(), snap)));
        float effectiveIntensity = rawIntensity * g;
        if (effectiveIntensity <= 0.0f) {
            return;
        }
        float lr = srgbToLinear(def.color().r());
        float lg = srgbToLinear(def.color().g());
        float lb = srgbToLinear(def.color().b());
        float er = lr * effectiveIntensity;
        float eg = lg * effectiveIntensity;
        float eb = lb * effectiveIntensity;

        String maskPath = def.mask();
        if (maskPath == null || maskPath.isEmpty()) {
            acc.baseR += er;
            acc.baseG += eg;
            acc.baseB += eb;
            acc.totalEmissionIntensity += effectiveIntensity;
            return;
        }

        int texId = textureResolver != null ? textureResolver.resolve(maskPath) : 0;
        if (texId <= 0) {
            // Missing mask MUST disable that emission instead of lighting the entire garment.
            recordDiag(diagnostics, VfxDiagnostic.warn(
                    modelFile, effectId, "$.effects." + effectId + ".emission.mask",
                    VfxDiagnostic.Code.TARGET_UNVERIFIED,
                    "Emission mask texture unavailable: " + maskPath,
                    "disable_emission"));
            return;
        }

        for (MaskAccum m : acc.masks) {
            if (maskPath.equals(m.path)) {
                m.r += er;
                m.g += eg;
                m.b += eb;
                acc.totalEmissionIntensity += effectiveIntensity;
                return;
            }
        }
        if (acc.masks.size() >= VfxLimits.MAX_DISTINCT_EMISSION_MASKS_PER_MATERIAL) {
            recordDiag(diagnostics, VfxDiagnostic.warn(
                    modelFile, effectId, "$.effects." + effectId + ".emission.mask",
                    VfxDiagnostic.Code.BUDGET_CLAMPED,
                    "Exceeded max " + VfxLimits.MAX_DISTINCT_EMISSION_MASKS_PER_MATERIAL + " distinct emission masks on material",
                    "isolate_excess_mask"));
            return;
        }
        acc.masks.add(new MaskAccum(maskPath, texId, er, eg, eb));
        acc.totalEmissionIntensity += effectiveIntensity;
    }

    private static void applyDissolve(String modelFile,
                                      String effectId,
                                      VfxManifest.DissolveDef def,
                                      VfxRuntimePorts.EffectSnapshot snap,
                                      float g,
                                      boolean dissolveSupported,
                                      TextureResolver textureResolver,
                                      VfxDiagnostic.Collector diagnostics,
                                      Accumulator acc) {
        if (acc.dissolveClaimed) {
            recordDiag(diagnostics, VfxDiagnostic.warn(
                    modelFile, effectId, "$.effects." + effectId + ".dissolve",
                    VfxDiagnostic.Code.DUPLICATE_ID,
                    "Multiple active dissolve definitions on the same material; first wins",
                    "skip_conflicting_dissolve"));
            return;
        }
        acc.dissolveClaimed = true;
        if (!dissolveSupported) {
            recordDiag(diagnostics, VfxDiagnostic.warn(
                    modelFile, effectId, "$.effects." + effectId + ".dissolve",
                    VfxDiagnostic.Code.TARGET_UNVERIFIED,
                    "Current render/shadow pass cannot guarantee dissolve cutout parity",
                    "disable_dissolve_only"));
            return;
        }
        int texId = textureResolver != null ? textureResolver.resolve(def.texture()) : 0;
        if (texId <= 0) {
            recordDiag(diagnostics, VfxDiagnostic.warn(
                    modelFile, effectId, "$.effects." + effectId + ".dissolve.texture",
                    VfxDiagnostic.Code.TARGET_UNVERIFIED,
                    "Dissolve texture unavailable: " + def.texture(),
                    "disable_dissolve_only"));
            return;
        }

        // CRITICAL: fade_out-driven dissolve evaluates directly (no envelope decay multiply!)
        // so the prop never flashes back visible at the end of fade_out.
        boolean fadeOutDriven = def.threshold() instanceof VfxManifest.CurveScalar cs
                && cs.by() == VfxManifest.CurveDriver.FADE_OUT;
        float rawThreshold = clamp01(evaluateScalar(def.threshold(), snap));
        float threshold = fadeOutDriven ? rawThreshold : clamp01(rawThreshold * g);

        acc.dissolveEnabled = true;
        acc.dissolveTextureId = texId;
        acc.dissolveTexturePath = def.texture();
        acc.dissolveThreshold = threshold;
        acc.dissolveEdgeWidth = Math.max(0.0f, Math.min(MAX_EDGE_WIDTH, def.edgeWidth()));
        if (def.edgeColor() != null) {
            acc.dissolveEdgeR = srgbToLinear(def.edgeColor().r());
            acc.dissolveEdgeG = srgbToLinear(def.edgeColor().g());
            acc.dissolveEdgeB = srgbToLinear(def.edgeColor().b());
        }
    }

    public static float evaluateScalar(VfxManifest.ScalarValue scalar, VfxRuntimePorts.EffectSnapshot snap) {
        if (scalar == null) {
            return 0.0f;
        }
        if (scalar instanceof VfxManifest.ConstantScalar c) {
            return Float.isFinite(c.value()) ? c.value() : 0.0f;
        }
        if (scalar instanceof VfxManifest.CurveScalar cs) {
            float driver = switch (cs.by()) {
                case WEIGHT -> snap.morphWeight();
                case PROGRESS -> snap.progress();
                case FADE_OUT -> snap.fadeOutProgress();
            };
            float v = cs.evaluate(driver);
            return Float.isFinite(v) ? v : 0.0f;
        }
        return 0.0f;
    }

    /** IEC 61966-2-1 sRGB to linear conversion. */
    public static float srgbToLinear(float c) {
        float clamped = clamp01(c);
        if (clamped <= 0.04045f) {
            return clamped / 12.92f;
        }
        return (float) Math.pow((clamped + 0.055) / 1.055, 2.4);
    }

    public static double wrapUnit(double value) {
        if (!Double.isFinite(value)) {
            return 0.0;
        }
        double mod = value % 1.0;
        if (mod < 0.0) {
            mod += 1.0;
        }
        return mod >= 1.0 ? 0.0 : mod;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    private static void recordDiag(VfxDiagnostic.Collector collector, VfxDiagnostic diag) {
        if (collector != null) {
            collector.add(diag);
        }
    }

    private static final class MaskAccum {
        final String path;
        final int texId;
        float r, g, b;

        MaskAccum(String path, int texId, float r, float g, float b) {
            this.path = path;
            this.texId = texId;
            this.r = r;
            this.g = g;
            this.b = b;
        }

        VfxMaterialSnapshot.EmissionMask scaled(float s) {
            return new VfxMaterialSnapshot.EmissionMask(path, texId, r * s, g * s, b * s);
        }
    }

    private static final class Accumulator {
        int appliedCount;
        float opacity = 1.0f;
        double uvX;
        double uvY;
        float baseR, baseG, baseB;
        float totalEmissionIntensity;
        final List<MaskAccum> masks = new ArrayList<>(2);
        boolean dissolveClaimed;
        boolean dissolveEnabled;
        int dissolveTextureId;
        String dissolveTexturePath;
        float dissolveThreshold;
        float dissolveEdgeWidth;
        float dissolveEdgeR = 1.0f, dissolveEdgeG = 1.0f, dissolveEdgeB = 1.0f;
    }
}
