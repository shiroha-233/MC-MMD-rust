package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.render.material.ProgramSamplerLayout;
import com.shiroha.mmdskin.render.outline.StyleDepthPass;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import org.lwjgl.opengl.GL46C;

/** 一次绘制中复用纹理单元；普通提交逐材质切换，批量提交由材质表选择效果。 */
public final class FxMaterialBinding implements AutoCloseable {
    private static final Map<Integer, ProgramLocations> CACHE = new HashMap<>();

    private record ProgramLocations(
            int enabled, int selection, int scene, int sceneEnabled, int sceneViewport,
            int styleEnabled, int styleSkinGlow,
            int styleToonParams, int styleShadowTint, int styleRimParams, int styleRimColor,
            int styleHairParams, int styleHairColor, int styleOutlineParams, int styleOutlineTint, int styleToneMapParams,
            int styleMaterialParams,
            int styleShadowWarm, int styleRimShadow, int styleHsrParams, int styleHsrFlags, int styleStockingDark, int styleStockingSheer,
            int styleStockingOptics, int styleBangsShadow, int styleOutlineAuto,
            int styleRamp, int styleFaceSdf,
            int styleDepthTex, int styleDepthViewport, int styleDepthInfo,
            int styleHairDepthTex, int styleHairDepthInfo,
            int[] samplers, int[] sources, int[] values, int[] options, int[] repeats
    ) {}

    public static void forget(int program) {
        CACHE.remove(program);
    }

    private static ProgramLocations locationsFor(int program) {
        ProgramLocations cached = CACHE.get(program);
        if (cached != null) return cached;
        int enabled = GL46C.glGetUniformLocation(program, "FxMaterialEnabled");
        int selection = GL46C.glGetUniformLocation(program, "FxSelection");
        int scene = GL46C.glGetUniformLocation(program, "FxSceneColor");
        int sceneEnabled = GL46C.glGetUniformLocation(program, "FxSceneEnabled");
        int sceneViewport = scene >= 0 ? GL46C.glGetUniformLocation(program, "FxSceneViewport") : -1;

        int styleEnabled = GL46C.glGetUniformLocation(program, "FxStyleEnabled");
        int styleSkinGlow = GL46C.glGetUniformLocation(program, "FxStyleSkinGlow");
        int styleToonParams = GL46C.glGetUniformLocation(program, "FxStyleToonParams");
        int styleShadowTint = GL46C.glGetUniformLocation(program, "FxStyleShadowTint");
        int styleRimParams = GL46C.glGetUniformLocation(program, "FxStyleRimParams");
        int styleRimColor = GL46C.glGetUniformLocation(program, "FxStyleRimColor");
        int styleHairParams = GL46C.glGetUniformLocation(program, "FxStyleHairParams");
        int styleHairColor = GL46C.glGetUniformLocation(program, "FxStyleHairColor");
        int styleOutlineParams = GL46C.glGetUniformLocation(program, "FxStyleOutlineParams");
        int styleOutlineTint = GL46C.glGetUniformLocation(program, "FxStyleOutlineTint");
        int styleToneMapParams = GL46C.glGetUniformLocation(program, "FxStyleToneMapParams");
        int styleMaterialParams = GL46C.glGetUniformLocation(program, "FxStyleMaterialParams");
        int styleShadowWarm = GL46C.glGetUniformLocation(program, "FxStyleShadowWarm");
        int styleRimShadow = GL46C.glGetUniformLocation(program, "FxStyleRimShadow");
        int styleHsrParams = GL46C.glGetUniformLocation(program, "FxStyleHsrParams");
        int styleHsrFlags = GL46C.glGetUniformLocation(program, "FxStyleHsrFlags");
        int styleStockingDark = GL46C.glGetUniformLocation(program, "FxStyleStockingDark");
        int styleStockingSheer = GL46C.glGetUniformLocation(program, "FxStyleStockingSheer");
        int styleStockingOptics = GL46C.glGetUniformLocation(program, "FxStyleStockingOptics");
        int styleBangsShadow = GL46C.glGetUniformLocation(program, "FxStyleBangsShadow");
        int styleOutlineAuto = GL46C.glGetUniformLocation(program, "FxStyleOutlineAuto");
        int styleRamp = GL46C.glGetUniformLocation(program, "FxStyleRamp");
        int styleFaceSdf = GL46C.glGetUniformLocation(program, "FxStyleFaceSdf");
        int styleDepthTex = GL46C.glGetUniformLocation(program, "FxStyleDepthTex");
        int styleDepthViewport = GL46C.glGetUniformLocation(program, "FxStyleDepthViewport");
        int styleDepthInfo = GL46C.glGetUniformLocation(program, "FxStyleDepthInfo");
        int styleHairDepthTex = GL46C.glGetUniformLocation(program, "FxStyleHairDepthTex");
        int styleHairDepthInfo = GL46C.glGetUniformLocation(program, "FxStyleHairDepthInfo");

        int[] samplers = new int[FxMaterialData.CHANNELS.length];
        int[] sources = new int[FxMaterialData.CHANNELS.length];
        int[] values = new int[FxMaterialData.CHANNELS.length];
        int[] options = new int[FxMaterialData.CHANNELS.length];
        int[] repeats = new int[FxMaterialData.CHANNELS.length];
        Arrays.fill(samplers, -1);
        Arrays.fill(sources, -1);
        Arrays.fill(values, -1);
        Arrays.fill(options, -1);
        Arrays.fill(repeats, -1);
        if (enabled >= 0) {
            for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) {
                samplers[i] = GL46C.glGetUniformLocation(program, "FxMap" + i);
                sources[i] = GL46C.glGetUniformLocation(program, "FxSources[" + i + "]");
                values[i] = GL46C.glGetUniformLocation(program, "FxValues[" + i + "]");
                options[i] = GL46C.glGetUniformLocation(program, "FxOptions[" + i + "]");
                repeats[i] = GL46C.glGetUniformLocation(program, "FxRepeat[" + i + "]");
            }
        }
        ProgramLocations created = new ProgramLocations(
                enabled, selection, scene, sceneEnabled, sceneViewport,
                styleEnabled, styleSkinGlow,
                styleToonParams, styleShadowTint, styleRimParams, styleRimColor,
                styleHairParams, styleHairColor, styleOutlineParams, styleOutlineTint, styleToneMapParams,
                styleMaterialParams,
                styleShadowWarm, styleRimShadow, styleHsrParams, styleHsrFlags, styleStockingDark, styleStockingSheer,
                styleStockingOptics, styleBangsShadow, styleOutlineAuto,
                styleRamp, styleFaceSdf,
                styleDepthTex, styleDepthViewport, styleDepthInfo,
                styleHairDepthTex, styleHairDepthInfo,
                samplers, sources, values, options, repeats);
        if (program > 0 && CACHE.size() < 128) CACHE.put(program, created);
        return created;
    }

    private final int program, enabled, selection;
    private final int[] samplers, previousUniforms = new int[FxMaterialData.CHANNELS.length];
    private final int[] sources, values, options, repeats;
    private int[] units = new int[0], previousTextures = new int[0], previousSamplers = new int[0];
    private FxEffect applied;
    private FxEffect.StylePackData.ResolvedMaterial appliedStyle;
    private boolean appliedLeatherHint;
    private boolean appliedOnce;
    private final int scene, sceneEnabled, sceneViewport;
    private int previousSceneUnit;

    private final int styleEnabled, styleSkinGlow;
    private final int styleToonParams, styleShadowTint, styleRimParams, styleRimColor;
    private final int styleHairParams, styleHairColor, styleOutlineParams, styleOutlineTint, styleToneMapParams;
    private final int styleMaterialParams;
    private final int styleShadowWarm, styleRimShadow, styleHsrParams, styleHsrFlags, styleStockingDark, styleStockingSheer;
    private final int styleStockingOptics, styleBangsShadow, styleOutlineAuto;
    private final int styleRamp, styleFaceSdf;
    private final int styleDepthTex, styleDepthViewport, styleDepthInfo;
    private final int styleHairDepthTex, styleHairDepthInfo;
    private int previousStyleRampUniform, previousStyleSdfUniform, previousStyleDepthUniform, previousStyleHairDepthUniform;
    private int styleRampUnitIndex = -1, styleSdfUnitIndex = -1, styleDepthUnitIndex = -1, styleHairDepthUnitIndex = -1;
    private StyleDepthPass.Capture depthCapture = StyleDepthPass.Capture.EMPTY;
    private StyleDepthPass.Capture hairDepthCapture = StyleDepthPass.Capture.EMPTY;

    public FxMaterialBinding(boolean shadow) {
        this(shadow, !shadow);
    }

    public FxMaterialBinding(boolean shadow, boolean bindStyleDepth) {
        program = GL46C.glGetInteger(GL46C.GL_CURRENT_PROGRAM);
        ProgramLocations loc = locationsFor(program);
        enabled = loc.enabled;
        selection = loc.selection;
        scene = loc.scene;
        sceneEnabled = loc.sceneEnabled;
        sceneViewport = loc.sceneViewport;
        previousSceneUnit = scene < 0 ? 0 : GL46C.glGetUniformi(program, scene);

        styleEnabled = loc.styleEnabled;
        styleSkinGlow = loc.styleSkinGlow;
        styleToonParams = loc.styleToonParams;
        styleShadowTint = loc.styleShadowTint;
        styleRimParams = loc.styleRimParams;
        styleRimColor = loc.styleRimColor;
        styleHairParams = loc.styleHairParams;
        styleHairColor = loc.styleHairColor;
        styleOutlineParams = loc.styleOutlineParams;
        styleOutlineTint = loc.styleOutlineTint;
        styleToneMapParams = loc.styleToneMapParams;
        styleMaterialParams = loc.styleMaterialParams;
        styleShadowWarm = loc.styleShadowWarm;
        styleRimShadow = loc.styleRimShadow;
        styleHsrParams = loc.styleHsrParams;
        styleHsrFlags = loc.styleHsrFlags;
        styleStockingDark = loc.styleStockingDark;
        styleStockingSheer = loc.styleStockingSheer;
        styleStockingOptics = loc.styleStockingOptics;
        styleBangsShadow = loc.styleBangsShadow;
        styleOutlineAuto = loc.styleOutlineAuto;
        styleRamp = loc.styleRamp;
        styleFaceSdf = loc.styleFaceSdf;
        styleDepthTex = loc.styleDepthTex;
        styleDepthViewport = loc.styleDepthViewport;
        styleDepthInfo = loc.styleDepthInfo;
        styleHairDepthTex = loc.styleHairDepthTex;
        styleHairDepthInfo = loc.styleHairDepthInfo;
        samplers = loc.samplers;
        sources = loc.sources;
        values = loc.values;
        options = loc.options;
        repeats = loc.repeats;
        previousStyleRampUniform = styleRamp < 0 ? 0 : GL46C.glGetUniformi(program, styleRamp);
        previousStyleSdfUniform = styleFaceSdf < 0 ? 0 : GL46C.glGetUniformi(program, styleFaceSdf);
        previousStyleDepthUniform = styleDepthTex < 0 ? 0 : GL46C.glGetUniformi(program, styleDepthTex);
        previousStyleHairDepthUniform = styleHairDepthTex < 0 ? 0 : GL46C.glGetUniformi(program, styleHairDepthTex);

        if (sceneEnabled >= 0) GL46C.glUniform1i(sceneEnabled, 0);
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (selection >= 0) GL46C.glUniform1i(selection, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (styleDepthInfo >= 0) GL46C.glUniform4f(styleDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);
        if (styleHairDepthInfo >= 0) GL46C.glUniform4f(styleHairDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);

        var runtime = EffectPackRuntime.active();
        if (shadow || runtime == null || (enabled < 0 && selection < 0 && styleEnabled < 0)) return;

        int rayCount = 0;
        boolean glass = false;
        if (enabled >= 0) {
            for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) {
                previousUniforms[i] = samplers[i] < 0 ? 0 : GL46C.glGetUniformi(program, samplers[i]);
            }
            rayCount = runtime.program().effects().stream().filter(e -> e.kind() == FxEffect.Kind.RAY_MATERIAL)
                    .mapToInt(e -> (int) e.channels().values().stream().filter(c -> c.source() == 1).count()).max().orElse(0);
            glass = scene >= 0 && runtime.program().hasGlass();
            if (runtime.program().hasRay()) rayCount = Math.max(1, rayCount);
        }

        boolean needRamp = styleEnabled >= 0 && styleRamp >= 0 && runtime.program().hasStyleRamp();
        boolean needSdf = styleEnabled >= 0 && styleFaceSdf >= 0 && runtime.program().hasStyleSdf();
        if (bindStyleDepth && styleEnabled >= 0 && styleDepthTex >= 0 && runtime.needsStyleFullDepth()) {
            depthCapture = StyleDepthPass.currentCapture();
        }
        if (bindStyleDepth && styleEnabled >= 0 && styleHairDepthTex >= 0 && runtime.needsStyleHairDepth()) {
            hairDepthCapture = StyleDepthPass.currentHairCapture();
        }
        boolean needDepth = depthCapture.valid();
        boolean needHairDepth = hairDepthCapture.valid();
        int totalUnits = rayCount + (glass ? 1 : 0) + (needRamp ? 1 : 0) + (needSdf ? 1 : 0)
                + (needDepth ? 1 : 0) + (needHairDepth ? 1 : 0);

        if (totalUnits > 0) {
            int[] owned = java.util.Arrays.copyOf(samplers, samplers.length + 5);
            owned[samplers.length] = scene;
            owned[samplers.length + 1] = styleRamp;
            owned[samplers.length + 2] = styleFaceSdf;
            owned[samplers.length + 3] = styleDepthTex;
            owned[samplers.length + 4] = styleHairDepthTex;
            units = ProgramSamplerLayout.effectUnits(program, owned, totalUnits);
            if (units.length == 0) {
                runtime.problem("samplers", "当前程序没有足够的空闲 sampler，材质扩展效果未应用。");
            } else {
                previousTextures = new int[units.length];
                previousSamplers = new int[units.length];
                int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
                for (int i = 0; i < units.length; i++) {
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + units[i]);
                    previousTextures[i] = GL46C.glGetInteger(GL46C.GL_TEXTURE_BINDING_2D);
                    previousSamplers[i] = GL46C.glGetIntegeri(GL46C.GL_SAMPLER_BINDING, units[i]);
                }
                GL46C.glActiveTexture(active);
                int cursor = rayCount;
                if (glass && cursor < units.length) {
                    int unit = units[cursor++];
                    int[] viewport = new int[4];
                    GL46C.glGetIntegerv(GL46C.GL_VIEWPORT, viewport);
                    try {
                        if (FxSceneColor.capture(unit, viewport)) {
                            GL46C.glUniform1i(scene, unit);
                            GL46C.glUniform1i(sceneEnabled, 1);
                            if (sceneViewport >= 0) GL46C.glUniform4f(sceneViewport, viewport[0], viewport[1], viewport[2], viewport[3]);
                        } else runtime.problem("glass-scene", "当前颜色目标无法用于玻璃折射；保留表面反射和 PMX 透明度。");
                    } catch (RuntimeException | Error failure) { close(); throw failure; }
                    finally { GL46C.glActiveTexture(active); }
                }
                if (needRamp && cursor < units.length) styleRampUnitIndex = cursor++;
                if (needSdf && cursor < units.length) styleSdfUnitIndex = cursor++;
                if (needDepth && cursor < units.length) {
                    styleDepthUnitIndex = cursor++;
                    int unit = units[styleDepthUnitIndex];
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                    GL46C.glBindSampler(unit, 0);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, depthCapture.texture());
                    GL46C.glActiveTexture(active);
                    GL46C.glUniform1i(styleDepthTex, unit);
                    if (styleDepthViewport >= 0) {
                        GL46C.glUniform4f(styleDepthViewport, depthCapture.viewportX(), depthCapture.viewportY(),
                                depthCapture.viewportWidth(), depthCapture.viewportHeight());
                    }
                    if (styleDepthInfo >= 0) {
                        GL46C.glUniform4f(styleDepthInfo, 1.0f, depthCapture.viewportWidth(), depthCapture.viewportHeight(), 0.0f);
                    }
                }
                if (needHairDepth && cursor < units.length) {
                    styleHairDepthUnitIndex = cursor++;
                    int unit = units[styleHairDepthUnitIndex];
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                    GL46C.glBindSampler(unit, 0);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, hairDepthCapture.texture());
                    GL46C.glActiveTexture(active);
                    GL46C.glUniform1i(styleHairDepthTex, unit);
                    if (styleHairDepthInfo >= 0) {
                        GL46C.glUniform4f(styleHairDepthInfo, 1.0f, hairDepthCapture.viewportWidth(), hairDepthCapture.viewportHeight(), 0.0f);
                    }
                }
            }
        }
        try { apply(FxMaterialData.capture(-1, "")); }
        catch (RuntimeException | Error failure) { close(); throw failure; }
    }

    public void apply(FxMaterialData data) {
        FxEffect effect = data.effect();
        FxEffect.StylePackData.ResolvedMaterial resolvedStyle = data.resolvedStyle();
        boolean leatherHint = data.leatherHint();
        boolean sameStyle = appliedStyle == resolvedStyle
                || (appliedStyle != null && resolvedStyle != null && appliedStyle.sameStyleValues(resolvedStyle));
        if (appliedOnce && effect == applied && sameStyle && appliedLeatherHint == leatherHint) return;
        appliedOnce = true;
        applied = effect;
        appliedStyle = resolvedStyle;
        appliedLeatherHint = leatherHint;

        if (selection >= 0) GL46C.glUniform1i(selection, data.selection());
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (effect == null) return;

        if (effect.kind() == FxEffect.Kind.STYLE_PACK && styleEnabled >= 0 && resolvedStyle != null) {
            applyStylePack(data, resolvedStyle);
            return;
        }

        if (enabled < 0 || effect.kind() != FxEffect.Kind.RAY_MATERIAL || units.length == 0) return;
        int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        try {
            int next = 0;
            for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) {
                FxEffect.Channel channel = effect.channels().get(FxMaterialData.CHANNELS[i]);
                int from = channel == null ? (i == 9 ? -1 : 0) : channel.source(), unit = units[0];
                if (from == 1) {
                    unit = units[next++];
                    GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                    GL46C.glBindSampler(unit, 0);
                    GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.textures()[i]);
                }
                if (samplers[i] >= 0) GL46C.glUniform1i(samplers[i], unit);
                GL46C.glUniform1i(sources[i], from);
                float[] value = channel == null ? new float[]{0} : channel.value();
                float x = value[0];
                float extra = channel == null ? 0 : i == 6 ? (value.length > 3 ? value[3] : 1) : channel.flags();
                GL46C.glUniform4f(values[i], x, value.length > 1 ? value[1] : x, value.length > 2 ? value[2] : x, extra);
                GL46C.glUniform4i(options[i], channel == null ? 0 : channel.uvFlip(), channel == null ? 0 : channel.type(),
                        channel == null ? 0 : channel.component(), channel == null ? 0 : channel.scaleMode());
                GL46C.glUniform2f(repeats[i], channel == null ? 1 : channel.repeat()[0], channel == null ? 1 : channel.repeat()[1]);
            }
            GL46C.glUniform1i(enabled, 1);
        } finally { GL46C.glActiveTexture(active); }
    }

    private void applyStylePack(FxMaterialData data, FxEffect.StylePackData.ResolvedMaterial style) {
        EffectPackRuntime runtime = EffectPackRuntime.active();
        EffectPackSettings.StyleOverrides overrides = runtime != null ? runtime.settings().styleOverrides : null;

        int toonSteps = overrides != null && overrides.toonSteps > 0 ? overrides.toonSteps : style.toonSteps();
        float softness = clamp(style.transitionSoftness() * (overrides != null ? overrides.transitionSoftnessScale : 1.0f), 0.01f, 1.0f);
        float outlineWidth = clamp(style.outlineWidthPx() * (overrides != null ? overrides.outlineWidthScale : 1.0f), 0.0f, 8.0f);
        float rimIntensity = clamp(style.rimIntensity() * (overrides != null ? overrides.rimIntensityScale : 1.0f), 0.0f, 2.0f);
        float exposure = clamp(style.exposure() * (overrides != null ? overrides.exposureScale : 1.0f), 0.1f, 8.0f);

        boolean hasRamp = styleRamp >= 0 && styleRampUnitIndex >= 0 && data.styleRampTexture() > 0;
        boolean hasSdf = styleFaceSdf >= 0 && styleSdfUnitIndex >= 0 && style.useSdf() && data.styleSdfTexture() > 0;

        int active = hasRamp || hasSdf ? GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE) : -1;
        try {
            if (hasRamp) {
                int unit = units[styleRampUnitIndex];
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                GL46C.glBindSampler(unit, 0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.styleRampTexture());
                GL46C.glUniform1i(styleRamp, unit);
            }
            if (hasSdf) {
                int unit = units[styleSdfUnitIndex];
                GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + unit);
                GL46C.glBindSampler(unit, 0);
                GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, data.styleSdfTexture());
                GL46C.glUniform1i(styleFaceSdf, unit);
            }
        } finally {
            if (active >= 0) GL46C.glActiveTexture(active);
        }

        if (styleSkinGlow >= 0) GL46C.glUniform1f(styleSkinGlow, data.effect().stylePack().skinGlow());
        if (styleToonParams >= 0) {
            GL46C.glUniform4f(styleToonParams, toonSteps, softness, style.rampRow(), hasRamp ? 1.0f : 0.0f);
        }
        if (styleShadowTint >= 0) {
            float[] tint = style.shadowTintRaw();
            GL46C.glUniform4f(styleShadowTint, tint[0], tint[1], tint[2], style.shadowSaturationBoost());
        }
        if (styleRimParams >= 0) {
            float mode = "depth_offset".equals(style.rimMode()) ? 1.0f : 0.0f;
            GL46C.glUniform4f(styleRimParams, mode, style.rimPower(), rimIntensity, style.rimLitMask());
        }
        if (styleRimColor >= 0) {
            float[] color = style.rimColorRaw();
            GL46C.glUniform4f(styleRimColor, color[0], color[1], color[2], style.skinSssIntensity());
        }
        if (styleHairParams >= 0) {
            float specModel = "angel_ring".equals(style.hairSpecularModel()) ? 1.0f
                    : "kajiya_kay".equals(style.hairSpecularModel()) ? 2.0f : 0.0f;
            GL46C.glUniform4f(styleHairParams, specModel, style.angelRingIntensity(), style.angelRingWidth(), style.faceSphereNormalBlend());
        }
        if (styleHairColor >= 0) {
            float[] hairColor = style.angelRingColorRaw();
            GL46C.glUniform4f(styleHairColor, hairColor[0], hairColor[1], hairColor[2], style.emissiveBoost());
        }
        if (styleOutlineParams >= 0) {
            boolean outlineOn = style.outlineEnabled() && !"off".equals(style.outlineMode()) && outlineWidth > 0.0f;
            GL46C.glUniform4f(styleOutlineParams, outlineOn ? 1.0f : 0.0f, outlineWidth,
                    style.outlineAlbedoMix(), style.useSdf() ? 1.0f : 0.0f);
        }
        if (styleOutlineAuto >= 0) {
            GL46C.glUniform4f(styleOutlineAuto, style.outlineModeCode(), style.stockingWhiteHint(),
                    data.effect().stylePack().lightingModelCode(),
                    style.roughnessOverride() == null ? 0.48f : Math.max(0.05f, Math.min(1.0f, style.roughnessOverride())));
        }
        if (styleOutlineTint >= 0) {
            float[] oTint = style.outlineTintRaw();
            GL46C.glUniform4f(styleOutlineTint, oTint[0], oTint[1], oTint[2], style.sdfSoftness());
        }
        if (styleToneMapParams >= 0) {
            float op = switch (style.toneMapOp()) {
                case "aces" -> 1.0f;
                case "agx" -> 2.0f;
                case "stylized_filmic" -> 3.0f;
                case "anime_aces" -> 4.0f;
                case "soft_clip" -> 5.0f;
                default -> 0.0f;
            };
            GL46C.glUniform4f(styleToneMapParams, op, exposure, style.vibrance(), hasSdf ? 1.0f : 0.0f);
        }
        if (styleMaterialParams >= 0) {
            GL46C.glUniform4f(styleMaterialParams,
                    style.categoryCode(),
                    style.metallicBoost(),
                    style.bangsShadow() ? 1.0f : 0.0f,
                    data.leatherHint() ? 1.0f : 0.0f);
        }
        if (styleShadowWarm >= 0) {
            float[] warm = style.shadowWarmTintRaw();
            GL46C.glUniform4f(styleShadowWarm, warm[0], warm[1], warm[2], style.rampCoolWarmMix());
        }
        if (styleRimShadow >= 0) {
            float[] rsColor = style.rimShadowColorRaw();
            GL46C.glUniform4f(styleRimShadow, rsColor[0], rsColor[1], rsColor[2], style.rimShadowIntensity());
        }
        if (styleHsrParams >= 0) {
            GL46C.glUniform4f(styleHsrParams, style.rimDepthFresnelSoftness(), style.rimShadowPower(),
                    style.specularStepThreshold(), style.specularStepRoughness());
        }
        if (styleHsrFlags >= 0) {
            GL46C.glUniform4f(styleHsrFlags, style.hairViewFlowSpecular() ? 1.0f : 0.0f, style.eyeAlwaysLit(),
                    "stocking".equals(style.category()) ? 1.0f : 0.0f, style.stockingPower());
        }
        if (styleStockingDark >= 0) {
            float[] sd = style.stockingDarkTintRaw();
            GL46C.glUniform4f(styleStockingDark, sd[0], sd[1], sd[2], "eye".equals(style.category()) ? 1.0f : 0.0f);
        }
        if (styleStockingSheer >= 0) {
            float[] ss = style.stockingSheerTintRaw();
            GL46C.glUniform4f(styleStockingSheer, ss[0], ss[1], ss[2], style.softBandWeight());
        }
        if (styleStockingOptics >= 0) {
            GL46C.glUniform4f(styleStockingOptics, style.stockingBaseOpacity(), style.stockingEdgeBias(),
                    style.stockingAnisoIntensity(), style.stockingAnisoPower());
        }
        if (styleBangsShadow >= 0) {
            float[] bs = style.bangsShadowTintRaw();
            GL46C.glUniform4f(styleBangsShadow, bs[0], bs[1], bs[2], style.bangsShadowOffsetPx());
        }
        GL46C.glUniform1i(styleEnabled, 1);
    }

    public void setThroughHairAlpha(float alpha) {
        if (styleHairDepthInfo >= 0) {
            if (hairDepthCapture.valid()) {
                GL46C.glUniform4f(styleHairDepthInfo, 1.0f, hairDepthCapture.viewportWidth(),
                        hairDepthCapture.viewportHeight(), clamp(alpha, 0.0f, 0.85f));
            } else {
                GL46C.glUniform4f(styleHairDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);
            }
        }
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override public void close() {
        if (sceneEnabled >= 0) GL46C.glUniform1i(sceneEnabled, 0);
        if (enabled >= 0) GL46C.glUniform1i(enabled, 0);
        if (selection >= 0) GL46C.glUniform1i(selection, 0);
        if (styleEnabled >= 0) GL46C.glUniform1i(styleEnabled, 0);
        if (styleDepthInfo >= 0) GL46C.glUniform4f(styleDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);
        if (styleHairDepthInfo >= 0) GL46C.glUniform4f(styleHairDepthInfo, 0.0f, 0.0f, 0.0f, 0.0f);
        if (units.length == 0) return;
        if (scene >= 0) GL46C.glUniform1i(scene, previousSceneUnit);
        if (styleRamp >= 0) GL46C.glUniform1i(styleRamp, previousStyleRampUniform);
        if (styleFaceSdf >= 0) GL46C.glUniform1i(styleFaceSdf, previousStyleSdfUniform);
        if (styleDepthTex >= 0) GL46C.glUniform1i(styleDepthTex, previousStyleDepthUniform);
        if (styleHairDepthTex >= 0) GL46C.glUniform1i(styleHairDepthTex, previousStyleHairDepthUniform);
        int active = GL46C.glGetInteger(GL46C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < units.length; i++) {
            GL46C.glActiveTexture(GL46C.GL_TEXTURE0 + units[i]);
            GL46C.glBindTexture(GL46C.GL_TEXTURE_2D, previousTextures[i]);
            GL46C.glBindSampler(units[i], previousSamplers[i]);
        }
        for (int i = 0; i < FxMaterialData.CHANNELS.length; i++) if (samplers[i] >= 0) GL46C.glUniform1i(samplers[i], previousUniforms[i]);
        GL46C.glActiveTexture(active);
    }
}
