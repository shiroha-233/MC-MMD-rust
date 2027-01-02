package com.shiroha.mmdskin.render.effectpack;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 导入后的效果语义；与 OpenGL、Minecraft 和原始 FX 执行环境解耦。 */
public record FxEffect(String id, String name, Path root, Kind kind,
                       Map<String, Channel> channels, float alpha, String colorFunction,
                       List<String> notes, FxWorldGraph graph, StylePackData stylePack) {
    public FxEffect(String id, String name, Path root, Kind kind, Map<String, Channel> channels,
                    float alpha, String colorFunction, List<String> notes) {
        this(id, name, root, kind, channels, alpha, colorFunction, notes, null, null);
    }

    public FxEffect(String id, String name, Path root, Kind kind, Map<String, Channel> channels,
                    float alpha, String colorFunction, List<String> notes, FxWorldGraph graph) {
        this(id, name, root, kind, channels, alpha, colorFunction, notes, graph, null);
    }

    public FxEffect(String id, String name, Path root, Kind kind, Map<String, Channel> channels,
                    float alpha, String colorFunction, List<String> notes, StylePackData stylePack) {
        this(id, name, root, kind, channels, alpha, colorFunction, notes, null, stylePack);
    }

    public enum Kind { RAY_MATERIAL, COLOR_FILTER, WORLD_GRAPH, STYLE_PACK }

    public record Channel(int source, String file, float[] value, int uvFlip, float[] repeat,
                          int type, int component, int scaleMode, int flags) {
        // CUSTOM_A/B flags bit 0: invert color. EMISSIVE value[3] holds linear intensity.
        public Channel(int source, String file, float[] value, int uvFlip, float[] repeat,
                       int type, int component, int scaleMode) {
            this(source, file, value, uvFlip, repeat, type, component, scaleMode, 0);
        }
        public Channel withFlags(int flags) {
            return new Channel(source, file, value, uvFlip, repeat, type, component, scaleMode, flags);
        }
    }

    /** StylePack v1.0 不可变角色风格语义，与 mmd-lite-core 的 StylePackIr 同构。 */
    public static final class StylePackData {
        public record MaterialProfile(
                String category,
                Integer toonSteps,
                Float transitionSoftness,
                float[] shadowTint,
                boolean useSdf,
                String sdfTexture,
                float sdfSoftness,
                float faceSphereNormalBlend,
                String specularModel,
                float angelRingIntensity,
                float angelRingWidth,
                float[] angelRingColor,
                boolean bangsShadow,
                float emissiveBoost,
                float skinSssIntensity,
                float rimIntensityScale,
                float outlineWidthScale,
                float metallicBoost,
                Float rampRow,
                float softBandWeight,
                Float roughnessOverride,
                float rimShadowScale,
                float specularStepThreshold,
                float specularStepRoughness,
                boolean hairViewFlowSpecular,
                float eyeAlwaysLit,
                float[] stockingDarkTint,
                float[] stockingSheerTint,
                float stockingPower,
                float[] outlineTint,
                float[] bangsShadowTint,
                float bangsShadowOffsetPx,
                float throughHairAlpha,
                float stockingBaseOpacity,
                float stockingEdgeBias,
                float stockingAnisoIntensity,
                float stockingAnisoPower,
                String outlineMode
        ) {
            public MaterialProfile(
                    String category, Integer toonSteps, Float transitionSoftness, float[] shadowTint,
                    boolean useSdf, String sdfTexture, float sdfSoftness, float faceSphereNormalBlend,
                    String specularModel, float angelRingIntensity, float angelRingWidth, float[] angelRingColor,
                    boolean bangsShadow, float emissiveBoost, float skinSssIntensity,
                    float rimIntensityScale, float outlineWidthScale, float metallicBoost, Float rampRow) {
                this(category, toonSteps, transitionSoftness, shadowTint, useSdf, sdfTexture, sdfSoftness,
                        faceSphereNormalBlend, specularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        bangsShadow, emissiveBoost, skinSssIntensity, rimIntensityScale, outlineWidthScale,
                        metallicBoost, rampRow, 0.0f, null, 1.0f, 0.0f, 0.15f, false, 0.0f,
                        new float[]{0.22f, 0.18f, 0.26f}, new float[]{0.95f, 0.84f, 0.80f}, 2.4f,
                        null, new float[]{0.86f, 0.72f, 0.72f}, 5.0f, 0.0f, 0.42f, 0.62f, 0.0f, 18.0f, "auto");
            }

            public MaterialProfile(
                    String category, Integer toonSteps, Float transitionSoftness, float[] shadowTint,
                    boolean useSdf, String sdfTexture, float sdfSoftness, float faceSphereNormalBlend,
                    String specularModel, float angelRingIntensity, float angelRingWidth, float[] angelRingColor,
                    boolean bangsShadow, float emissiveBoost, float skinSssIntensity,
                    float rimIntensityScale, float outlineWidthScale, float metallicBoost, Float rampRow,
                    float softBandWeight, Float roughnessOverride, float rimShadowScale,
                    float specularStepThreshold, float specularStepRoughness, boolean hairViewFlowSpecular,
                    float eyeAlwaysLit, float[] stockingDarkTint, float[] stockingSheerTint, float stockingPower) {
                this(category, toonSteps, transitionSoftness, shadowTint, useSdf, sdfTexture, sdfSoftness,
                        faceSphereNormalBlend, specularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        bangsShadow, emissiveBoost, skinSssIntensity, rimIntensityScale, outlineWidthScale,
                        metallicBoost, rampRow, softBandWeight, roughnessOverride, rimShadowScale,
                        specularStepThreshold, specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        null, new float[]{0.86f, 0.72f, 0.72f}, 5.0f, 0.0f, 0.42f, 0.62f, 0.0f, 18.0f, "auto");
            }

            public MaterialProfile(
                    String category, Integer toonSteps, Float transitionSoftness, float[] shadowTint,
                    boolean useSdf, String sdfTexture, float sdfSoftness, float faceSphereNormalBlend,
                    String specularModel, float angelRingIntensity, float angelRingWidth, float[] angelRingColor,
                    boolean bangsShadow, float emissiveBoost, float skinSssIntensity,
                    float rimIntensityScale, float outlineWidthScale, float metallicBoost, Float rampRow,
                    float softBandWeight, Float roughnessOverride, float rimShadowScale,
                    float specularStepThreshold, float specularStepRoughness, boolean hairViewFlowSpecular,
                    float eyeAlwaysLit, float[] stockingDarkTint, float[] stockingSheerTint, float stockingPower,
                    float[] outlineTint, float[] bangsShadowTint, float bangsShadowOffsetPx,
                    float throughHairAlpha, float stockingBaseOpacity, float stockingEdgeBias,
                    float stockingAnisoIntensity, float stockingAnisoPower) {
                this(category, toonSteps, transitionSoftness, shadowTint, useSdf, sdfTexture, sdfSoftness,
                        faceSphereNormalBlend, specularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        bangsShadow, emissiveBoost, skinSssIntensity, rimIntensityScale, outlineWidthScale,
                        metallicBoost, rampRow, softBandWeight, roughnessOverride, rimShadowScale,
                        specularStepThreshold, specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        outlineTint, bangsShadowTint, bangsShadowOffsetPx, throughHairAlpha,
                        stockingBaseOpacity, stockingEdgeBias, stockingAnisoIntensity, stockingAnisoPower, "auto");
            }

            public MaterialProfile {
                category = category == null || category.isBlank() ? "default" : category.toLowerCase(Locale.ROOT);
                shadowTint = shadowTint == null ? null : copyVec3(shadowTint, new float[]{0.80f, 0.78f, 0.88f});
                specularModel = specularModel == null || specularModel.isBlank() ? "none" : specularModel.toLowerCase(Locale.ROOT);
                angelRingColor = copyVec3(angelRingColor, new float[]{1.0f, 0.98f, 0.96f});
                stockingDarkTint = copyVec3(stockingDarkTint, new float[]{0.22f, 0.18f, 0.26f});
                stockingSheerTint = copyVec3(stockingSheerTint, new float[]{0.95f, 0.84f, 0.80f});
                outlineTint = outlineTint == null ? null : copyVec3(outlineTint, new float[]{0.12f, 0.10f, 0.14f});
                bangsShadowTint = copyVec3(bangsShadowTint, new float[]{0.86f, 0.72f, 0.72f});
                outlineMode = outlineMode == null || outlineMode.isBlank() ? "auto" : outlineMode.toLowerCase(Locale.ROOT);
            }

            @Override public float[] shadowTint() { return shadowTint == null ? null : shadowTint.clone(); }
            @Override public float[] angelRingColor() { return angelRingColor.clone(); }
            @Override public float[] stockingDarkTint() { return stockingDarkTint.clone(); }
            @Override public float[] stockingSheerTint() { return stockingSheerTint.clone(); }
            @Override public float[] outlineTint() { return outlineTint == null ? null : outlineTint.clone(); }
            @Override public float[] bangsShadowTint() { return bangsShadowTint.clone(); }

            public static MaterialProfile defaults(String category) {
                return new MaterialProfile(category, null, null, null, false, null, 0.05f,
                        "face".equals(category) ? 0.72f : 0.0f, "none", 0.0f, 0.2f,
                        new float[]{1.0f, 0.98f, 0.96f}, false, 0.0f, 0.0f, 1.0f, 1.0f, 0.0f, null);
            }
        }

        public record BindingRule(List<Integer> indices, List<String> names, List<String> keywords, String profile) {
            public BindingRule {
                indices = indices == null ? List.of() : List.copyOf(indices);
                names = names == null ? List.of() : List.copyOf(names);
                keywords = keywords == null ? List.of() : List.copyOf(keywords);
                profile = profile == null ? "default" : profile;
            }

            public boolean matches(int materialIndex, String materialName) {
                if (indices.contains(materialIndex)) return true;
                String lower = materialName == null ? "" : materialName.trim().toLowerCase(Locale.ROOT);
                for (String n : names) {
                    if (n != null && n.trim().toLowerCase(Locale.ROOT).equals(lower)) return true;
                }
                for (String kw : keywords) {
                    if (kw != null && !kw.isEmpty() && lower.contains(kw.toLowerCase(Locale.ROOT))) return true;
                }
                return false;
            }
        }

        public record ResolvedMaterial(
                String category,
                int toonSteps,
                float transitionSoftness,
                float[] shadowTint,
                float shadowSaturationBoost,
                String rimMode,
                float rimPower,
                float rimIntensity,
                float[] rimColor,
                float rimLitMask,
                boolean outlineEnabled,
                float outlineWidthPx,
                float outlineAlbedoMix,
                float[] outlineTint,
                float outlineHueShift,
                String toneMapOp,
                float exposure,
                float vibrance,
                float faceSphereNormalBlend,
                boolean useSdf,
                float sdfSoftness,
                String hairSpecularModel,
                float angelRingIntensity,
                float angelRingWidth,
                float[] angelRingColor,
                float emissiveBoost,
                float skinSssIntensity,
                float metallicBoost,
                String rampTexture,
                float rampRow,
                String sdfTexture,
                boolean bangsShadow,
                float[] shadowWarmTint,
                float rampCoolWarmMix,
                float rimDepthFresnelSoftness,
                float rimShadowIntensity,
                float rimShadowPower,
                float[] rimShadowColor,
                float softBandWeight,
                Float roughnessOverride,
                float specularStepThreshold,
                float specularStepRoughness,
                boolean hairViewFlowSpecular,
                float eyeAlwaysLit,
                float[] stockingDarkTint,
                float[] stockingSheerTint,
                float stockingPower,
                float[] bangsShadowTint,
                float bangsShadowOffsetPx,
                float throughHairAlpha,
                float stockingBaseOpacity,
                float stockingEdgeBias,
                float stockingAnisoIntensity,
                float stockingAnisoPower,
                String outlineMode,
                float stockingWhiteHint
        ) {
            public ResolvedMaterial(
                    String category, int toonSteps, float transitionSoftness, float[] shadowTint,
                    float shadowSaturationBoost, String rimMode, float rimPower, float rimIntensity,
                    float[] rimColor, float rimLitMask, boolean outlineEnabled, float outlineWidthPx,
                    float outlineAlbedoMix, float[] outlineTint, float outlineHueShift, String toneMapOp,
                    float exposure, float vibrance, float faceSphereNormalBlend, boolean useSdf,
                    float sdfSoftness, String hairSpecularModel, float angelRingIntensity,
                    float angelRingWidth, float[] angelRingColor, float emissiveBoost,
                    float skinSssIntensity, float metallicBoost, String rampTexture,
                    float rampRow, String sdfTexture) {
                this(category, toonSteps, transitionSoftness, shadowTint, shadowSaturationBoost,
                        rimMode, rimPower, rimIntensity, rimColor, rimLitMask, outlineEnabled,
                        outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift, toneMapOp,
                        exposure, vibrance, faceSphereNormalBlend, useSdf, sdfSoftness,
                        hairSpecularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        emissiveBoost, skinSssIntensity, metallicBoost, rampTexture, rampRow,
                        sdfTexture, false);
            }

            public ResolvedMaterial(
                    String category, int toonSteps, float transitionSoftness, float[] shadowTint,
                    float shadowSaturationBoost, String rimMode, float rimPower, float rimIntensity,
                    float[] rimColor, float rimLitMask, boolean outlineEnabled, float outlineWidthPx,
                    float outlineAlbedoMix, float[] outlineTint, float outlineHueShift, String toneMapOp,
                    float exposure, float vibrance, float faceSphereNormalBlend, boolean useSdf,
                    float sdfSoftness, String hairSpecularModel, float angelRingIntensity,
                    float angelRingWidth, float[] angelRingColor, float emissiveBoost,
                    float skinSssIntensity, float metallicBoost, String rampTexture,
                    float rampRow, String sdfTexture, boolean bangsShadow) {
                this(category, toonSteps, transitionSoftness, shadowTint, shadowSaturationBoost,
                        rimMode, rimPower, rimIntensity, rimColor, rimLitMask, outlineEnabled,
                        outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift, toneMapOp,
                        exposure, vibrance, faceSphereNormalBlend, useSdf, sdfSoftness,
                        hairSpecularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        emissiveBoost, skinSssIntensity, metallicBoost, rampTexture, rampRow,
                        sdfTexture, bangsShadow,
                        new float[]{0.90f, 0.80f, 0.84f}, 0.0f, 0.0f, 0.0f, 2.6f,
                        new float[]{0.68f, 0.62f, 0.78f}, 0.0f, null, 0.0f, 0.15f, false, 0.0f,
                        new float[]{0.22f, 0.18f, 0.26f}, new float[]{0.95f, 0.84f, 0.80f}, 2.4f);
            }

            public ResolvedMaterial(
                    String category, int toonSteps, float transitionSoftness, float[] shadowTint,
                    float shadowSaturationBoost, String rimMode, float rimPower, float rimIntensity,
                    float[] rimColor, float rimLitMask, boolean outlineEnabled, float outlineWidthPx,
                    float outlineAlbedoMix, float[] outlineTint, float outlineHueShift, String toneMapOp,
                    float exposure, float vibrance, float faceSphereNormalBlend, boolean useSdf,
                    float sdfSoftness, String hairSpecularModel, float angelRingIntensity,
                    float angelRingWidth, float[] angelRingColor, float emissiveBoost,
                    float skinSssIntensity, float metallicBoost, String rampTexture,
                    float rampRow, String sdfTexture,
                    float[] shadowWarmTint, float rampCoolWarmMix, float rimDepthFresnelSoftness,
                    float rimShadowIntensity, float rimShadowPower, float[] rimShadowColor,
                    float softBandWeight, Float roughnessOverride, float specularStepThreshold,
                    float specularStepRoughness, boolean hairViewFlowSpecular, float eyeAlwaysLit,
                    float[] stockingDarkTint, float[] stockingSheerTint, float stockingPower) {
                this(category, toonSteps, transitionSoftness, shadowTint, shadowSaturationBoost,
                        rimMode, rimPower, rimIntensity, rimColor, rimLitMask, outlineEnabled,
                        outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift, toneMapOp,
                        exposure, vibrance, faceSphereNormalBlend, useSdf, sdfSoftness,
                        hairSpecularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        emissiveBoost, skinSssIntensity, metallicBoost, rampTexture, rampRow,
                        sdfTexture, false,
                        shadowWarmTint, rampCoolWarmMix, rimDepthFresnelSoftness,
                        rimShadowIntensity, rimShadowPower, rimShadowColor,
                        softBandWeight, roughnessOverride, specularStepThreshold,
                        specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        new float[]{0.86f, 0.72f, 0.72f}, 5.0f, 0.0f, 0.42f, 0.62f, 0.0f, 18.0f, "auto", 0.0f);
            }

            public ResolvedMaterial(
                    String category, int toonSteps, float transitionSoftness, float[] shadowTint,
                    float shadowSaturationBoost, String rimMode, float rimPower, float rimIntensity,
                    float[] rimColor, float rimLitMask, boolean outlineEnabled, float outlineWidthPx,
                    float outlineAlbedoMix, float[] outlineTint, float outlineHueShift, String toneMapOp,
                    float exposure, float vibrance, float faceSphereNormalBlend, boolean useSdf,
                    float sdfSoftness, String hairSpecularModel, float angelRingIntensity,
                    float angelRingWidth, float[] angelRingColor, float emissiveBoost,
                    float skinSssIntensity, float metallicBoost, String rampTexture,
                    float rampRow, String sdfTexture, boolean bangsShadow,
                    float[] shadowWarmTint, float rampCoolWarmMix, float rimDepthFresnelSoftness,
                    float rimShadowIntensity, float rimShadowPower, float[] rimShadowColor,
                    float softBandWeight, Float roughnessOverride, float specularStepThreshold,
                    float specularStepRoughness, boolean hairViewFlowSpecular, float eyeAlwaysLit,
                    float[] stockingDarkTint, float[] stockingSheerTint, float stockingPower) {
                this(category, toonSteps, transitionSoftness, shadowTint, shadowSaturationBoost,
                        rimMode, rimPower, rimIntensity, rimColor, rimLitMask, outlineEnabled,
                        outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift, toneMapOp,
                        exposure, vibrance, faceSphereNormalBlend, useSdf, sdfSoftness,
                        hairSpecularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        emissiveBoost, skinSssIntensity, metallicBoost, rampTexture, rampRow,
                        sdfTexture, bangsShadow,
                        shadowWarmTint, rampCoolWarmMix, rimDepthFresnelSoftness,
                        rimShadowIntensity, rimShadowPower, rimShadowColor,
                        softBandWeight, roughnessOverride, specularStepThreshold,
                        specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        new float[]{0.86f, 0.72f, 0.72f}, 5.0f, 0.0f, 0.42f, 0.62f, 0.0f, 18.0f, "auto", 0.0f);
            }

            public ResolvedMaterial(
                    String category, int toonSteps, float transitionSoftness, float[] shadowTint,
                    float shadowSaturationBoost, String rimMode, float rimPower, float rimIntensity,
                    float[] rimColor, float rimLitMask, boolean outlineEnabled, float outlineWidthPx,
                    float outlineAlbedoMix, float[] outlineTint, float outlineHueShift, String toneMapOp,
                    float exposure, float vibrance, float faceSphereNormalBlend, boolean useSdf,
                    float sdfSoftness, String hairSpecularModel, float angelRingIntensity,
                    float angelRingWidth, float[] angelRingColor, float emissiveBoost,
                    float skinSssIntensity, float metallicBoost, String rampTexture,
                    float rampRow, String sdfTexture, boolean bangsShadow,
                    float[] shadowWarmTint, float rampCoolWarmMix, float rimDepthFresnelSoftness,
                    float rimShadowIntensity, float rimShadowPower, float[] rimShadowColor,
                    float softBandWeight, Float roughnessOverride, float specularStepThreshold,
                    float specularStepRoughness, boolean hairViewFlowSpecular, float eyeAlwaysLit,
                    float[] stockingDarkTint, float[] stockingSheerTint, float stockingPower,
                    float[] bangsShadowTint, float bangsShadowOffsetPx, float throughHairAlpha,
                    float stockingBaseOpacity, float stockingEdgeBias, float stockingAnisoIntensity,
                    float stockingAnisoPower) {
                this(category, toonSteps, transitionSoftness, shadowTint, shadowSaturationBoost,
                        rimMode, rimPower, rimIntensity, rimColor, rimLitMask, outlineEnabled,
                        outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift, toneMapOp,
                        exposure, vibrance, faceSphereNormalBlend, useSdf, sdfSoftness,
                        hairSpecularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        emissiveBoost, skinSssIntensity, metallicBoost, rampTexture, rampRow,
                        sdfTexture, bangsShadow,
                        shadowWarmTint, rampCoolWarmMix, rimDepthFresnelSoftness,
                        rimShadowIntensity, rimShadowPower, rimShadowColor,
                        softBandWeight, roughnessOverride, specularStepThreshold,
                        specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        bangsShadowTint, bangsShadowOffsetPx, throughHairAlpha,
                        stockingBaseOpacity, stockingEdgeBias, stockingAnisoIntensity, stockingAnisoPower,
                        "auto", 0.0f);
            }

            public ResolvedMaterial {
                shadowTint = copyVec3(shadowTint, new float[]{0.80f, 0.78f, 0.88f});
                rimColor = copyVec3(rimColor, new float[]{0.95f, 0.97f, 1.0f});
                outlineTint = copyVec3(outlineTint, new float[]{0.12f, 0.10f, 0.14f});
                angelRingColor = copyVec3(angelRingColor, new float[]{1.0f, 0.98f, 0.96f});
                shadowWarmTint = copyVec3(shadowWarmTint, new float[]{0.90f, 0.80f, 0.84f});
                rimShadowColor = copyVec3(rimShadowColor, new float[]{0.68f, 0.62f, 0.78f});
                stockingDarkTint = copyVec3(stockingDarkTint, new float[]{0.22f, 0.18f, 0.26f});
                stockingSheerTint = copyVec3(stockingSheerTint, new float[]{0.95f, 0.84f, 0.80f});
                bangsShadowTint = copyVec3(bangsShadowTint, new float[]{0.86f, 0.72f, 0.72f});
                outlineMode = outlineMode == null || outlineMode.isBlank() ? "auto" : outlineMode.toLowerCase(Locale.ROOT);
            }

            @Override public float[] shadowTint() { return shadowTint.clone(); }
            @Override public float[] rimColor() { return rimColor.clone(); }
            @Override public float[] outlineTint() { return outlineTint.clone(); }
            @Override public float[] angelRingColor() { return angelRingColor.clone(); }
            @Override public float[] shadowWarmTint() { return shadowWarmTint.clone(); }
            @Override public float[] rimShadowColor() { return rimShadowColor.clone(); }
            @Override public float[] stockingDarkTint() { return stockingDarkTint.clone(); }
            @Override public float[] stockingSheerTint() { return stockingSheerTint.clone(); }
            @Override public float[] bangsShadowTint() { return bangsShadowTint.clone(); }

            float[] shadowTintRaw() { return shadowTint; }
            float[] rimColorRaw() { return rimColor; }
            float[] outlineTintRaw() { return outlineTint; }
            float[] angelRingColorRaw() { return angelRingColor; }
            float[] shadowWarmTintRaw() { return shadowWarmTint; }
            float[] rimShadowColorRaw() { return rimShadowColor; }
            float[] stockingDarkTintRaw() { return stockingDarkTint; }
            float[] stockingSheerTintRaw() { return stockingSheerTint; }
            float[] bangsShadowTintRaw() { return bangsShadowTint; }

            public boolean sameStyleValues(ResolvedMaterial other) {
                if (this == other) return true;
                if (other == null) return false;
                return toonSteps == other.toonSteps
                        && Float.compare(transitionSoftness, other.transitionSoftness) == 0
                        && Float.compare(shadowSaturationBoost, other.shadowSaturationBoost) == 0
                        && Float.compare(rimPower, other.rimPower) == 0
                        && Float.compare(rimIntensity, other.rimIntensity) == 0
                        && Float.compare(rimLitMask, other.rimLitMask) == 0
                        && outlineEnabled == other.outlineEnabled
                        && Float.compare(outlineWidthPx, other.outlineWidthPx) == 0
                        && Float.compare(outlineAlbedoMix, other.outlineAlbedoMix) == 0
                        && Float.compare(outlineHueShift, other.outlineHueShift) == 0
                        && Float.compare(exposure, other.exposure) == 0
                        && Float.compare(vibrance, other.vibrance) == 0
                        && Float.compare(faceSphereNormalBlend, other.faceSphereNormalBlend) == 0
                        && useSdf == other.useSdf
                        && Float.compare(sdfSoftness, other.sdfSoftness) == 0
                        && Float.compare(angelRingIntensity, other.angelRingIntensity) == 0
                        && Float.compare(angelRingWidth, other.angelRingWidth) == 0
                        && Float.compare(emissiveBoost, other.emissiveBoost) == 0
                        && Float.compare(skinSssIntensity, other.skinSssIntensity) == 0
                        && Float.compare(metallicBoost, other.metallicBoost) == 0
                        && Float.compare(rampRow, other.rampRow) == 0
                        && bangsShadow == other.bangsShadow
                        && Float.compare(rampCoolWarmMix, other.rampCoolWarmMix) == 0
                        && Float.compare(rimDepthFresnelSoftness, other.rimDepthFresnelSoftness) == 0
                        && Float.compare(rimShadowIntensity, other.rimShadowIntensity) == 0
                        && Float.compare(rimShadowPower, other.rimShadowPower) == 0
                        && Float.compare(softBandWeight, other.softBandWeight) == 0
                        && Float.compare(specularStepThreshold, other.specularStepThreshold) == 0
                        && Float.compare(specularStepRoughness, other.specularStepRoughness) == 0
                        && hairViewFlowSpecular == other.hairViewFlowSpecular
                        && Float.compare(eyeAlwaysLit, other.eyeAlwaysLit) == 0
                        && Float.compare(stockingPower, other.stockingPower) == 0
                        && Float.compare(bangsShadowOffsetPx, other.bangsShadowOffsetPx) == 0
                        && Float.compare(throughHairAlpha, other.throughHairAlpha) == 0
                        && Float.compare(stockingBaseOpacity, other.stockingBaseOpacity) == 0
                        && Float.compare(stockingEdgeBias, other.stockingEdgeBias) == 0
                        && Float.compare(stockingAnisoIntensity, other.stockingAnisoIntensity) == 0
                        && Float.compare(stockingAnisoPower, other.stockingAnisoPower) == 0
                        && Float.compare(stockingWhiteHint, other.stockingWhiteHint) == 0
                        && java.util.Objects.equals(category, other.category)
                        && java.util.Objects.equals(rimMode, other.rimMode)
                        && java.util.Objects.equals(toneMapOp, other.toneMapOp)
                        && java.util.Objects.equals(hairSpecularModel, other.hairSpecularModel)
                        && java.util.Objects.equals(rampTexture, other.rampTexture)
                        && java.util.Objects.equals(sdfTexture, other.sdfTexture)
                        && java.util.Objects.equals(roughnessOverride, other.roughnessOverride)
                        && java.util.Objects.equals(outlineMode, other.outlineMode)
                        && java.util.Arrays.equals(shadowTint, other.shadowTint)
                        && java.util.Arrays.equals(rimColor, other.rimColor)
                        && java.util.Arrays.equals(outlineTint, other.outlineTint)
                        && java.util.Arrays.equals(angelRingColor, other.angelRingColor)
                        && java.util.Arrays.equals(shadowWarmTint, other.shadowWarmTint)
                        && java.util.Arrays.equals(rimShadowColor, other.rimShadowColor)
                        && java.util.Arrays.equals(stockingDarkTint, other.stockingDarkTint)
                        && java.util.Arrays.equals(stockingSheerTint, other.stockingSheerTint)
                        && java.util.Arrays.equals(bangsShadowTint, other.bangsShadowTint);
            }

            public int categoryCode() {
                return switch (category) {
                    case "face" -> 1;
                    case "eye" -> 2;
                    case "hair" -> 3;
                    case "skin" -> 4;
                    case "cloth" -> 5;
                    case "metal" -> 6;
                    case "transparent" -> 7;
                    case "stocking" -> 8;
                    case "neon" -> 9;
                    default -> 0;
                };
            }

            public int outlineModeCode() {
                return switch (outlineMode) {
                    case "warm_skin" -> 1;
                    case "cool_slate" -> 2;
                    case "dark_indigo" -> 3;
                    case "albedo_match" -> 4;
                    case "custom" -> 5;
                    case "off" -> 6;
                    default -> 0;
                };
            }
        }

        private final int schemaVersion;
        private final String packId;
        private final String author;
        private final String version;
        private final String channelPacking;
        private final String presetFamily;
        private final int lightingModelCode;
        private final int toonSteps;
        private final float transitionSoftness;
        private final float[] shadowTint;
        private final float[] shadowWarmTint;
        private final float rampCoolWarmMix;
        private final float shadowSaturationBoost;
        private final float rimDepthFresnelSoftness;
        private final float rimShadowIntensity;
        private final float rimShadowPower;
        private final float[] rimShadowColor;
        private final String rimMode;
        private final float rimPower;
        private final float rimIntensity;
        private final float[] rimColor;
        private final float rimLitMask;
        private final boolean outlineEnabled;
        private final float outlineWidthPx;
        private final float outlineAlbedoMix;
        private final float[] outlineTint;
        private final float outlineHueShift;
        private final String toneMapOp;
        private final float exposure;
        private final float vibrance;
        private final float bloomThreshold;
        private final float bloomIntensity;
        private final float skinGlow;
        private final float faceSphereNormalBlend;
        private final boolean useSdf;
        private final float sdfSoftness;
        private final String hairSpecularModel;
        private final float angelRingIntensity;
        private final float angelRingWidth;
        private final float[] angelRingColor;
        private final float emissiveBoost;
        private final float skinSssIntensity;
        private final String rampTexture;
        private final String sdfTexture;
        private final Map<String, MaterialProfile> profiles;
        private final List<BindingRule> bindings;

        public StylePackData(
                int schemaVersion,
                String packId,
                String author,
                String version,
                String channelPacking,
                String presetFamily,
                int toonSteps,
                float transitionSoftness,
                float[] shadowTint,
                float shadowSaturationBoost,
                String rimMode,
                float rimPower,
                float rimIntensity,
                float[] rimColor,
                float rimLitMask,
                boolean outlineEnabled,
                float outlineWidthPx,
                float outlineAlbedoMix,
                float[] outlineTint,
                float outlineHueShift,
                String toneMapOp,
                float exposure,
                float vibrance,
                float bloomThreshold,
                float bloomIntensity,
                float faceSphereNormalBlend,
                boolean useSdf,
                float sdfSoftness,
                String hairSpecularModel,
                float angelRingIntensity,
                float angelRingWidth,
                float[] angelRingColor,
                float emissiveBoost,
                float skinSssIntensity,
                String rampTexture,
                String sdfTexture,
                Map<String, MaterialProfile> profiles,
                List<BindingRule> bindings
        ) {
            this(schemaVersion, packId, author, version, channelPacking, presetFamily, "classic", toonSteps, transitionSoftness,
                    shadowTint, new float[]{0.90f, 0.80f, 0.84f}, 0.0f, shadowSaturationBoost,
                    0.0f, 0.0f, 2.6f, new float[]{0.68f, 0.62f, 0.78f},
                    rimMode, rimPower, rimIntensity, rimColor, rimLitMask,
                    outlineEnabled, outlineWidthPx, outlineAlbedoMix, outlineTint, outlineHueShift,
                    toneMapOp, exposure, vibrance, bloomThreshold, bloomIntensity, 0.0f,
                    faceSphereNormalBlend, useSdf, sdfSoftness, hairSpecularModel, angelRingIntensity,
                    angelRingWidth, angelRingColor, emissiveBoost, skinSssIntensity,
                    rampTexture, sdfTexture, profiles, bindings);
        }

        public StylePackData(
                int schemaVersion,
                String packId,
                String author,
                String version,
                String channelPacking,
                String presetFamily,
                String lightingModel,
                int toonSteps,
                float transitionSoftness,
                float[] shadowTint,
                float[] shadowWarmTint,
                float rampCoolWarmMix,
                float shadowSaturationBoost,
                float rimDepthFresnelSoftness,
                float rimShadowIntensity,
                float rimShadowPower,
                float[] rimShadowColor,
                String rimMode,
                float rimPower,
                float rimIntensity,
                float[] rimColor,
                float rimLitMask,
                boolean outlineEnabled,
                float outlineWidthPx,
                float outlineAlbedoMix,
                float[] outlineTint,
                float outlineHueShift,
                String toneMapOp,
                float exposure,
                float vibrance,
                float bloomThreshold,
                float bloomIntensity,
                float skinGlow,
                float faceSphereNormalBlend,
                boolean useSdf,
                float sdfSoftness,
                String hairSpecularModel,
                float angelRingIntensity,
                float angelRingWidth,
                float[] angelRingColor,
                float emissiveBoost,
                float skinSssIntensity,
                String rampTexture,
                String sdfTexture,
                Map<String, MaterialProfile> profiles,
                List<BindingRule> bindings
        ) {
            this.schemaVersion = schemaVersion;
            this.packId = packId == null ? "custom-style" : packId;
            this.author = author == null ? "community" : author;
            this.version = version == null ? "1.0.0" : version;
            this.channelPacking = channelPacking == null ? "standard_pmx" : channelPacking;
            this.presetFamily = presetFamily == null ? "custom" : presetFamily;
            // Family names are metadata. Only an explicit lighting_model changes the shader.
            this.lightingModelCode = switch (lightingModel) {
                case "genshin_ramp" -> 1;
                case "hsr_ramp" -> 2;
                case "zzz_studio" -> 3;
                default -> 0;
            };
            this.toonSteps = Math.max(2, Math.min(5, toonSteps));
            this.transitionSoftness = clamp(transitionSoftness, 0.01f, 1.0f);
            this.shadowTint = copyVec3(shadowTint, new float[]{0.80f, 0.78f, 0.88f});
            this.shadowWarmTint = copyVec3(shadowWarmTint, new float[]{0.90f, 0.80f, 0.84f});
            this.rampCoolWarmMix = clamp(rampCoolWarmMix, 0.0f, 1.0f);
            this.shadowSaturationBoost = clamp(shadowSaturationBoost, 0.5f, 2.0f);
            this.rimDepthFresnelSoftness = clamp(rimDepthFresnelSoftness, 0.0f, 8.0f);
            this.rimShadowIntensity = clamp(rimShadowIntensity, 0.0f, 1.0f);
            this.rimShadowPower = clamp(rimShadowPower, 0.5f, 12.0f);
            this.rimShadowColor = copyVec3(rimShadowColor, new float[]{0.68f, 0.62f, 0.78f});
            this.rimMode = rimMode == null ? "fresnel" : rimMode;
            this.rimPower = clamp(rimPower, 0.5f, 16.0f);
            this.rimIntensity = clamp(rimIntensity, 0.0f, 2.0f);
            this.rimColor = copyVec3(rimColor, new float[]{0.95f, 0.97f, 1.0f});
            this.rimLitMask = clamp(rimLitMask, 0.0f, 1.0f);
            this.outlineEnabled = outlineEnabled;
            this.outlineWidthPx = clamp(outlineWidthPx, 0.0f, 8.0f);
            this.outlineAlbedoMix = clamp(outlineAlbedoMix, 0.0f, 1.0f);
            this.outlineTint = copyVec3(outlineTint, new float[]{0.12f, 0.10f, 0.14f});
            this.outlineHueShift = outlineHueShift;
            this.toneMapOp = toneMapOp == null ? "none" : toneMapOp;
            this.exposure = clamp(exposure, 0.1f, 8.0f);
            this.vibrance = clamp(vibrance, 0.0f, 3.0f);
            this.bloomThreshold = bloomThreshold;
            this.bloomIntensity = bloomIntensity;
            this.skinGlow = clamp(skinGlow, 0.0f, 1.0f);
            this.faceSphereNormalBlend = clamp(faceSphereNormalBlend, 0.0f, 1.0f);
            this.useSdf = useSdf;
            this.sdfSoftness = clamp(sdfSoftness, 0.005f, 0.5f);
            this.hairSpecularModel = hairSpecularModel == null ? "none" : hairSpecularModel;
            this.angelRingIntensity = clamp(angelRingIntensity, 0.0f, 2.0f);
            this.angelRingWidth = clamp(angelRingWidth, 0.02f, 0.9f);
            this.angelRingColor = copyVec3(angelRingColor, new float[]{1.0f, 0.98f, 0.96f});
            this.emissiveBoost = clamp(emissiveBoost, 0.0f, 2.0f);
            this.skinSssIntensity = clamp(skinSssIntensity, 0.0f, 1.0f);
            this.rampTexture = blankToNull(rampTexture);
            this.sdfTexture = blankToNull(sdfTexture);
            this.profiles = profiles == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(profiles));
            this.bindings = bindings == null ? List.of() : List.copyOf(bindings);
        }

        public int schemaVersion() { return schemaVersion; }
        public String packId() { return packId; }
        public String author() { return author; }
        public String version() { return version; }
        public String channelPacking() { return channelPacking; }
        public String presetFamily() { return presetFamily; }
        public int lightingModelCode() { return lightingModelCode; }
        public int toonSteps() { return toonSteps; }
        public float transitionSoftness() { return transitionSoftness; }
        public float[] shadowTint() { return shadowTint.clone(); }
        public float[] shadowWarmTint() { return shadowWarmTint.clone(); }
        public float rampCoolWarmMix() { return rampCoolWarmMix; }
        public float shadowSaturationBoost() { return shadowSaturationBoost; }
        public float rimDepthFresnelSoftness() { return rimDepthFresnelSoftness; }
        public float rimShadowIntensity() { return rimShadowIntensity; }
        public float rimShadowPower() { return rimShadowPower; }
        public float[] rimShadowColor() { return rimShadowColor.clone(); }
        public String rimMode() { return rimMode; }
        public float rimPower() { return rimPower; }
        public float rimIntensity() { return rimIntensity; }
        public float[] rimColor() { return rimColor.clone(); }
        public float rimLitMask() { return rimLitMask; }
        public boolean outlineEnabled() { return outlineEnabled; }
        public float outlineWidthPx() { return outlineWidthPx; }
        public float outlineAlbedoMix() { return outlineAlbedoMix; }
        public float[] outlineTint() { return outlineTint.clone(); }
        public float outlineHueShift() { return outlineHueShift; }
        public String toneMapOp() { return toneMapOp; }
        public float exposure() { return exposure; }
        public float vibrance() { return vibrance; }
        public float bloomThreshold() { return bloomThreshold; }
        public float bloomIntensity() { return bloomIntensity; }
        public float skinGlow() { return skinGlow; }
        public float faceSphereNormalBlend() { return faceSphereNormalBlend; }
        public boolean useSdf() { return useSdf; }
        public float sdfSoftness() { return sdfSoftness; }
        public String hairSpecularModel() { return hairSpecularModel; }
        public float angelRingIntensity() { return angelRingIntensity; }
        public float angelRingWidth() { return angelRingWidth; }
        public float[] angelRingColor() { return angelRingColor.clone(); }
        public float emissiveBoost() { return emissiveBoost; }
        public float skinSssIntensity() { return skinSssIntensity; }
        public String rampTexture() { return rampTexture; }
        public String sdfTexture() { return sdfTexture; }
        public Map<String, MaterialProfile> profiles() { return profiles; }
        public List<BindingRule> bindings() { return bindings; }

        public List<String> referencedTextures() {
            var list = new java.util.ArrayList<String>();
            if (rampTexture != null && !list.contains(rampTexture)) list.add(rampTexture);
            if (sdfTexture != null && !list.contains(sdfTexture)) list.add(sdfTexture);
            for (MaterialProfile profile : profiles.values()) {
                if (profile.sdfTexture() != null && !list.contains(profile.sdfTexture())) list.add(profile.sdfTexture());
            }
            return List.copyOf(list);
        }

        /** 三级材质语义解析：0) 单模型覆盖 -> 1) 显式 bindings -> 2) 部位分类映射 profiles -> 3) 默认值。 */
        public ResolvedMaterial resolveMaterial(int materialIndex, String materialName) {
            return resolveMaterial(materialIndex, materialName, null);
        }

        public ResolvedMaterial resolveMaterial(int materialIndex, String materialName,
                                                com.shiroha.mmdskin.config.ModelConfigData modelConfig) {
            MaterialProfile profile = null;
            String detectedCategory = classifyCategory(materialName);
            String overrideCat = null;
            if (modelConfig != null && modelConfig.materialCategoryOverrides != null && !modelConfig.materialCategoryOverrides.isEmpty()) {
                overrideCat = modelConfig.materialCategoryOverrides.get(Integer.toString(materialIndex));
                if (overrideCat == null && materialName != null) {
                    overrideCat = modelConfig.materialCategoryOverrides.get(materialName.trim().toLowerCase(Locale.ROOT));
                }
            }
            if (overrideCat != null && !overrideCat.isBlank()) {
                String catKey = overrideCat.trim().toLowerCase(Locale.ROOT);
                MaterialProfile byOverride = profiles.get(catKey);
                profile = byOverride != null ? byOverride : MaterialProfile.defaults(catKey);
            }
            if (profile == null) {
                for (BindingRule rule : bindings) {
                    if (rule.matches(materialIndex, materialName)) {
                        MaterialProfile matched = profiles.get(rule.profile());
                        if (matched != null) {
                            profile = matched;
                            break;
                        }
                    }
                }
            }
            if (profile == null) {
                MaterialProfile byCategory = profiles.get(detectedCategory);
                if (byCategory != null) {
                    profile = byCategory;
                } else {
                    profile = MaterialProfile.defaults(detectedCategory);
                }
            }

            String cat = profile.category();
            boolean resolvedOutlineEnabled = outlineEnabled;
            float resolvedOutlineWidthPx = clamp(outlineWidthPx * profile.outlineWidthScale(), 0.0f, 8.0f);
            String resolvedOutlineMode = profile.outlineMode();
            boolean resolvedBangsShadow = profile.bangsShadow();
            float resolvedBangsShadowOffsetPx = clamp(profile.bangsShadowOffsetPx(), 0.0f, 24.0f);
            float resolvedEmissiveBoost = clamp(profile.emissiveBoost(), 0.0f, 2.0f);
            float resolvedEyeAlwaysLit = clamp(profile.eyeAlwaysLit(), 0.0f, 1.0f);
            float[] resolvedStockingDark = profile.stockingDarkTint();
            float[] resolvedStockingSheer = profile.stockingSheerTint();
            float resolvedStockingPower = clamp(profile.stockingPower(), 0.5f, 8.0f);
            float resolvedStockingBaseOpacity = clamp(profile.stockingBaseOpacity(), 0.0f, 1.0f);
            float resolvedStockingEdgeBias = clamp(profile.stockingEdgeBias(), 0.0f, 1.5f);
            float resolvedStockingAnisoIntensity = clamp(profile.stockingAnisoIntensity(), 0.0f, 1.5f);
            float resolvedStockingAnisoPower = clamp(profile.stockingAnisoPower(), 4.0f, 64.0f);
            float resolvedStockingWhiteHint = 0.0f;

            boolean excludedThroughHair = isExcludedThroughHairLabel(materialName);
            float rawThroughHair = excludedThroughHair ? 0.0f : profile.throughHairAlpha();
            if (!excludedThroughHair && rawThroughHair <= 0.0f && isThroughHairLabel(materialName)) {
                MaterialProfile eyeProfile = profiles.get("eye");
                if (eyeProfile != null) rawThroughHair = eyeProfile.throughHairAlpha();
            }

            if (modelConfig != null) {
                if ("stocking".equals(cat)) {
                    switch (modelConfig.stockingPreset == null ? "auto" : modelConfig.stockingPreset) {
                        case "sheer_black_20d" -> {
                            resolvedStockingBaseOpacity = 0.25f;
                            resolvedStockingEdgeBias = 0.80f;
                            resolvedStockingPower = 2.5f;
                            resolvedStockingAnisoIntensity = 0.32f;
                            resolvedStockingDark = new float[]{0.62f, 0.56f, 0.68f};
                            resolvedStockingSheer = new float[]{1.06f, 0.94f, 0.92f};
                            resolvedStockingWhiteHint = -1.0f;
                        }
                        case "medium_black_40d" -> {
                            resolvedStockingBaseOpacity = 0.48f;
                            resolvedStockingEdgeBias = 0.64f;
                            resolvedStockingPower = 2.1f;
                            resolvedStockingAnisoIntensity = 0.24f;
                            resolvedStockingDark = new float[]{0.68f, 0.63f, 0.74f};
                            resolvedStockingSheer = new float[]{1.03f, 0.96f, 0.95f};
                            resolvedStockingWhiteHint = -1.0f;
                        }
                        case "opaque_80d" -> {
                            resolvedStockingBaseOpacity = 0.76f;
                            resolvedStockingEdgeBias = 0.40f;
                            resolvedStockingPower = 1.7f;
                            resolvedStockingAnisoIntensity = 0.14f;
                            resolvedStockingDark = new float[]{0.74f, 0.70f, 0.78f};
                            resolvedStockingSheer = new float[]{1.00f, 0.98f, 0.98f};
                            resolvedStockingWhiteHint = -1.0f;
                        }
                        case "sheer_white" -> {
                            resolvedStockingBaseOpacity = 0.35f;
                            resolvedStockingEdgeBias = 0.68f;
                            resolvedStockingPower = 2.3f;
                            resolvedStockingAnisoIntensity = 0.22f;
                            resolvedStockingDark = new float[]{0.85f, 0.87f, 0.93f};
                            resolvedStockingSheer = new float[]{1.02f, 0.94f, 0.92f};
                            resolvedStockingWhiteHint = 1.0f;
                        }
                        case "off" -> {
                            cat = "cloth";
                            resolvedStockingBaseOpacity = 0.0f;
                            resolvedStockingEdgeBias = 0.0f;
                            resolvedStockingAnisoIntensity = 0.0f;
                            resolvedStockingWhiteHint = 0.0f;
                        }
                        default -> { }
                    }
                }
                if ("hair".equals(cat) && modelConfig.hairOutlineMode != null && !"auto".equals(modelConfig.hairOutlineMode)) {
                    resolvedOutlineMode = modelConfig.hairOutlineMode;
                    if ("off".equals(resolvedOutlineMode)) {
                        resolvedOutlineEnabled = false;
                    }
                }
                if ("face".equals(cat)) {
                    float scale = clamp(modelConfig.faceOutlineScale, 0.0f, 2.0f);
                    resolvedOutlineWidthPx = clamp(resolvedOutlineWidthPx * scale, 0.0f, 8.0f);
                    if (scale <= 0.0f) resolvedOutlineEnabled = false;
                    if ("on".equals(modelConfig.bangsShadowMode)) resolvedBangsShadow = true;
                    else if ("off".equals(modelConfig.bangsShadowMode)) resolvedBangsShadow = false;
                    resolvedBangsShadowOffsetPx = clamp(resolvedBangsShadowOffsetPx * clamp(modelConfig.bangsShadowOffsetScale, 0.25f, 2.5f), 0.0f, 24.0f);
                }
                boolean throughHairEligible = !excludedThroughHair && ("eye".equals(cat) || isThroughHairLabel(materialName));
                if (throughHairEligible) {
                    if ("off".equals(modelConfig.throughHairMode)) {
                        rawThroughHair = 0.0f;
                    } else if (modelConfig.throughHairAlphaOverride >= 0.0f) {
                        rawThroughHair = clamp(modelConfig.throughHairAlphaOverride, 0.0f, 0.75f);
                    } else if ("on".equals(modelConfig.throughHairMode)) {
                        rawThroughHair = Math.max(rawThroughHair, 0.45f);
                    }
                }
                if ("eye".equals(cat)) {
                    float eyeScale = clamp(modelConfig.eyeLitScale, 0.0f, 1.5f);
                    resolvedEyeAlwaysLit = clamp(resolvedEyeAlwaysLit * eyeScale, 0.0f, 1.0f);
                    resolvedEmissiveBoost = clamp(resolvedEmissiveBoost * eyeScale, 0.0f, 2.0f);
                }
            }
            if ("off".equals(resolvedOutlineMode)) {
                resolvedOutlineEnabled = false;
            }

            float defaultRow = switch (cat) {
                case "face" -> 0.12f;
                case "skin" -> 0.25f;
                case "hair" -> 0.45f;
                case "stocking" -> 0.55f;
                case "cloth" -> 0.65f;
                case "metal" -> 0.85f;
                default -> 0.5f;
            };
            int steps = Math.max(2, Math.min(5, profile.toonSteps() != null ? profile.toonSteps() : toonSteps));
            float softness = clamp(profile.transitionSoftness() != null ? profile.transitionSoftness() : transitionSoftness, 0.01f, 1.0f);
            float[] tint = profile.shadowTint() != null ? profile.shadowTint() : shadowTint;
            float[] resolvedOutlineTint = profile.outlineTint() != null ? profile.outlineTint() : outlineTint;
            String activeSdfTex = profile.useSdf() ? (profile.sdfTexture() != null ? profile.sdfTexture() : sdfTexture) : null;

            return new ResolvedMaterial(
                    cat,
                    steps,
                    softness,
                    tint,
                    shadowSaturationBoost,
                    rimMode,
                    rimPower,
                    clamp(rimIntensity * profile.rimIntensityScale(), 0.0f, 2.0f),
                    rimColor,
                    rimLitMask,
                    resolvedOutlineEnabled,
                    resolvedOutlineWidthPx,
                    outlineAlbedoMix,
                    resolvedOutlineTint,
                    outlineHueShift,
                    toneMapOp,
                    exposure,
                    vibrance,
                    clamp(profile.faceSphereNormalBlend(), 0.0f, 1.0f),
                    profile.useSdf(),
                    clamp(profile.sdfSoftness(), 0.005f, 0.5f),
                    profile.specularModel(),
                    clamp(profile.angelRingIntensity(), 0.0f, 2.0f),
                    clamp(profile.angelRingWidth(), 0.02f, 0.9f),
                    profile.angelRingColor(),
                    resolvedEmissiveBoost,
                    clamp(profile.skinSssIntensity(), 0.0f, 1.0f),
                    clamp(profile.metallicBoost(), 0.0f, 1.0f),
                    rampTexture,
                    clamp(profile.rampRow() != null ? profile.rampRow() : defaultRow, 0.0f, 1.0f),
                    activeSdfTex,
                    resolvedBangsShadow,
                    shadowWarmTint,
                    rampCoolWarmMix,
                    rimDepthFresnelSoftness,
                    clamp(rimShadowIntensity * profile.rimShadowScale(), 0.0f, 1.0f),
                    rimShadowPower,
                    rimShadowColor,
                    clamp(profile.softBandWeight(), 0.0f, 1.0f),
                    profile.roughnessOverride(),
                    clamp(profile.specularStepThreshold(), 0.0f, 1.0f),
                    clamp(profile.specularStepRoughness(), 0.01f, 0.5f),
                    profile.hairViewFlowSpecular(),
                    resolvedEyeAlwaysLit,
                    resolvedStockingDark,
                    resolvedStockingSheer,
                    resolvedStockingPower,
                    profile.bangsShadowTint(),
                    resolvedBangsShadowOffsetPx,
                    clamp(rawThroughHair, 0.0f, 0.85f),
                    resolvedStockingBaseOpacity,
                    resolvedStockingEdgeBias,
                    resolvedStockingAnisoIntensity,
                    resolvedStockingAnisoPower,
                    resolvedOutlineMode,
                    resolvedStockingWhiteHint
            );
        }

        public static String classifyCategory(String materialName) {
            String lower = materialName == null ? "" : materialName.toLowerCase(Locale.ROOT);
            if (containsAny(lower, "glass", "alpha", "lash", "まつ毛", "睫毛")) return "transparent";
            if (containsAny(lower, "eye", "iris", "pupil", "hitomi", "目", "瞳", "眼", "白目", "ハイライト")) return "eye";
            if (containsAny(lower, "face", "head", "kao", "顔", "かお", "脸", "面", "cheek", "mouth", "lip")) return "face";
            if (containsAny(lower, "hair", "kami", "bangs", "ahoge", "ponytail", "twin", "髪", "かみ", "毛", "发")) return "hair";
            if (containsAny(lower, "stocking", "tights", "pantyhose", "legwear", "nylon", "hose", "丝袜", "黒スト", "白スト", "ストッキング", "タイツ", "パンスト", "ニーソ")) return "stocking";
            // metal 置于 skin（含 "arm"）之前，避免 "armor" 被误判为皮肤
            if (containsAny(lower, "metal", "armor", "gold", "silver", "steel", "iron", "weapon", "sword", "belt", "buckle", "button", "金属", "金", "銀", "鉄", "甲", "武器")) return "metal";
            if (containsAny(lower, "skin", "hada", "body", "neck", "leg", "arm", "hand", "肌", "はだ", "肤", "体")) return "skin";
            if (containsAny(lower, "cloth", "coat", "shirt", "skirt", "dress", "jacket", "ribbon", "sock", "shoe", "leather", "服", "衣", "袖", "スカート", "リボン", "靴", "布", "革", "皮")) return "cloth";
            return "default";
        }

        /** 识别需要排除透发渲染的眼白与眼镜材质。 */
        private static boolean isExcludedThroughHairLabel(String materialName) {
            String lower = materialName == null ? "" : materialName.toLowerCase(Locale.ROOT);
            return containsAny(lower, "sclera", "eyewhite", "whiteeye", "白目", "眼白", "glass", "lens", "spectacle");
        }

        /** 识别需要参与透发眉眼渲染的眉毛/睫毛/眼线材质，排除眼白与眼镜。 */
        public static boolean isThroughHairLabel(String materialName) {
            if (isExcludedThroughHairLabel(materialName)) {
                return false;
            }
            String lower = materialName == null ? "" : materialName.toLowerCase(Locale.ROOT);
            return containsAny(lower, "brow", "eyebrow", "眉", "まゆ", "lash", "eyelash", "まつ毛", "まつげ", "睫毛", "eyeline", "アイライン");
        }

        /** 识别皮衣/漆皮/皮革类高光材质，驱动局部 GGX 微表面反射。 */
        public static boolean hasLeatherHint(String materialName) {
            String lower = materialName == null ? "" : materialName.toLowerCase(Locale.ROOT);
            return containsAny(lower, "leather", "latex", "vinyl", "pvc", "patent", "jacket", "boot",
                    "皮衣", "漆皮", "皮革", "合皮", "革", "レザー", "エナメル");
        }

        private static boolean containsAny(String haystack, String... needles) {
            for (String n : needles) if (haystack.contains(n)) return true;
            return false;
        }

        private static float[] copyVec3(float[] src, float[] fallback) {
            if (src == null || src.length != 3) return fallback.clone();
            return new float[]{src[0], src[1], src[2]};
        }

        private static float clamp(float v, float min, float max) {
            return Math.max(min, Math.min(max, v));
        }

        private static String blankToNull(String value) {
            return value == null || value.isBlank() ? null : value;
        }
    }

    public boolean supportsWorld() { return kind == Kind.COLOR_FILTER || kind == Kind.WORLD_GRAPH; }
    public static final String IDENTITY = "vec4 mmdFxColor(vec4 c) { return c; }";
}
