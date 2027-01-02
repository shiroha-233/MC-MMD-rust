package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.util.AssetsUtil;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.opengl.GL46C;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryStack;

import java.nio.FloatBuffer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Toon 着色器抽象基类。
 */
public abstract class ToonShaderBase {
    protected static final Logger logger = LogManager.getLogger();
    private static final int LIGHTING_DEBUG_MODE = Math.max(0, Math.min(9, Integer.getInteger("mmdskin.toonDebug", 0)));

    protected int mainProgram = 0;
    protected int outlineProgram = 0;
    protected boolean initialized = false;
    private final Map<String, Programs> variants = new LinkedHashMap<>();
    private final Set<String> failedVariants = new HashSet<>();
    private String activeProfile;
    private ToonUniformBridge lightingBridge;
    private final CelUniforms cel = new CelUniforms();
    private final GenericToonLighting genericLighting = new GenericToonLighting();
    private final ToonOutlineLighting outlineLighting = new ToonOutlineLighting();
    private final TerrainShadowBinding terrainShadow = new TerrainShadowBinding();
    private boolean terrainReceiver, packLightingReady;
    private float worldShadowSoftness = 1.5f;
    private int worldShadowSoftnessLocation = -1;
    private int packLightingLocation = -1;
    private int lightmapLocation = -1;
    private boolean lightingSyncWarned;
    private final Matrix4f outputViewToWorld = new Matrix4f();
    private float outputFar = 1.0f;
    private int mainOutputMatrixLocation = -1, mainOutputFarLocation = -1;
    private int eyeEmissionLocation = -1;
    private int eyeMaterialMaskLocation = -1;
    private int skinEmissionLocation = -1;
    private float skinEmission = 0.0f;
    private int skinGlowCaptureLocation = -1;
    private int colorOutputEncoding;
    private int outlinePremultipliedLocation = -1;
    private int outlineOcclusionLocation = -1;
    private int outlineColorSlot;
    private int disableTransparencyLocation = -1, outlineDisableTransparencyLocation = -1;

    private record CommonLocations(
            int projMatLocation, int modelViewMatLocation, int sampler0Location,
            int lightIntensityLocation, int toonLevelsLocation, int toonTransitionSoftnessLocation,
            int shaderFlatnessLocation, int baseBrightnessLocation, int shadowBrightnessLocation,
            int shaderSphereSuppressionLocation, int worldShadowSoftnessLocation,
            int rimPowerLocation, int rimIntensityLocation, int shadowColorLocation,
            int specularPowerLocation, int specularIntensityLocation, int lightDirLocation,
            int alphaCutoffLocation, int hairAlphaCutoffLocation,
            int disableTransparencyLocation, int outlineDisableTransparencyLocation,
            int globalAlphaLocation, int packLightingLocation, int lightmapLocation,
            int mainOutputMatrixLocation, int mainOutputFarLocation,
            int eyeEmissionLocation, int skinEmissionLocation, int skinGlowCaptureLocation,
            int eyeMaterialMaskLocation, int outlinePremultipliedLocation, int outlineOcclusionLocation,
            int outlineProjMatLocation, int outlineModelViewMatLocation, int outlineWidthLocation,
            int outlineColorLocation, int outlineAlphaLocation, int outlineSamplerLocation,
            int outlineAlphaCutoffLocation, int outlineUseTextureAlphaLocation,
            int outlineAutoMaterialColorLocation, int outlineMaterialDiffuseLocation,
            int outlineSkinMaterialLocation, int outlineRegionLocation,
            int outlineBodyMaskLocation, int outlineMaskOriginLocation,
            int positionLocation, int normalLocation, int uv0Location,
            int outlinePositionLocation, int outlineNormalLocation, int outlineUvLocation,
            int outlineEdgeScaleLocation
    ) {}

    private record Programs(int main, int outline, ToonUniformBridge mainBridge, ToonUniformBridge outlineBridge,
                            CommonLocations locations) {}

    protected static final String MAIN_FRAGMENT_SHADER_BODY =
            AssetsUtil.getAssetsAsString("shader/toon_main_body.frag.glsl");

    protected static final String OUTLINE_FRAGMENT_SHADER_BODY =
            AssetsUtil.getAssetsAsString("shader/toon_outline_body.frag.glsl");
    private static final String SURFACE_LIGHTING =
            AssetsUtil.getAssetsAsString("shader/toon_surface_lighting.glsl");
    private static final String VFX_SURFACE =
            AssetsUtil.getAssetsAsString("shader/vfx_surface.glsl");

    protected int projMatLocation = -1;
    protected int modelViewMatLocation = -1;
    protected int sampler0Location = -1;
    protected int lightIntensityLocation = -1;
    protected int toonLevelsLocation = -1;
    protected int toonTransitionSoftnessLocation = -1;
    private int shaderFlatnessLocation = -1;
    private int baseBrightnessLocation = -1;
    private int shadowBrightnessLocation = -1;
    private int shaderSphereSuppressionLocation = -1;
    protected int rimPowerLocation = -1;
    protected int rimIntensityLocation = -1;
    protected int shadowColorLocation = -1;
    protected int specularPowerLocation = -1;
    protected int specularIntensityLocation = -1;
    protected int lightDirLocation = -1;
    protected int alphaCutoffLocation = -1;
    private int hairAlphaCutoffLocation = -1;
    protected int globalAlphaLocation = -1;

    protected int outlineProjMatLocation = -1;
    protected int outlineModelViewMatLocation = -1;
    protected int outlineWidthLocation = -1;
    protected int outlineColorLocation = -1;
    protected int outlineAlphaLocation = -1;
    protected int outlineSamplerLocation = -1;
    protected int outlineAlphaCutoffLocation = -1;
    protected int outlineUseTextureAlphaLocation = -1;
    protected int outlineAutoMaterialColorLocation = -1;
    protected int outlineMaterialDiffuseLocation = -1;
    private int outlineSkinMaterialLocation = -1;
    private int outlineRegionLocation = -1;
    private int outlineBodyMaskLocation = -1;
    private int outlineMaskOriginLocation = -1;

    protected int positionLocation = -1;
    protected int normalLocation = -1;
    protected int uv0Location = -1;
    protected int outlinePositionLocation = -1;
    protected int outlineNormalLocation = -1;
    protected int outlineUvLocation = -1;
    protected int outlineEdgeScaleLocation = -1;

    protected abstract String getMainVertexShader();

    protected abstract String getOutlineVertexShader();

    protected abstract void onInitialized();

    protected abstract String getShaderName();

    public boolean init() {
        return initialized || selectOutputProfile(ToonOutputProfile.vanilla());
    }

    public boolean selectOutputProfile(ToonOutputProfile profile) {
        boolean knownFailure = failedVariants.contains(profile.id());
        if (selectProfileVariant(profile)) return true;
        if (!profile.isSupported() || profile.lightingSource().isEmpty()) return false;
        if (!knownFailure) logger.warn("Toon 原包照明编译失败，保留输出协议并使用通用环境光: {}", profile.id());
        return selectProfileVariant(profile.withoutPackLighting());
    }

    private boolean selectProfileVariant(ToonOutputProfile profile) {
        if (!profile.isSupported()) return false;
        var effects = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
        String key = profile.id() + (effects == null ? "" : effects.variantKey());
        if (initialized && key.equals(activeProfile)) return true;
        if (failedVariants.contains(key)) return false;
        try {
            Programs programs = variants.get(key);
            if (programs == null) {
                var fxProgram = effects == null ? com.shiroha.mmdskin.render.effectpack.FxProgram.EMPTY : effects.program();
                String fragment = outputSource(com.shiroha.mmdskin.render.effectpack.FxShaderSource.apply(MAIN_FRAGMENT_SHADER_BODY,
                        fxProgram), profile);
                int main = 0;
                if (!fxProgram.hasStylePack() && supportsBatchProfile(profile.id()) && TranslucentBatchShader.supported()) {
                    main = compileProgram(getMainVertexShader(), TranslucentBatchShader.source(fragment),
                            getShaderName() + "主着色器/材质批量/" + key);
                    if (main != 0) TranslucentBatchShader.register(main);
                    else logger.warn("Toon 批量材质编译失败，使用兼容提交路径");
                }
                if (main == 0) main = compileProgram(getMainVertexShader(), fragment,
                        getShaderName() + "主着色器/" + key);
                if (main == 0) {
                    if (effects != null && effects.enabled()) effects.problem("compile:" + key, "材质组合着色器编译失败；详见客户端日志");
                    failedVariants.add(key);
                    return false;
                }
                String outlineVert = com.shiroha.mmdskin.render.effectpack.FxShaderSource.applyOutlineVertex(getOutlineVertexShader(), fxProgram);
                String outlineFrag = outlineSource(com.shiroha.mmdskin.render.effectpack.FxShaderSource.applyOutline(OUTLINE_FRAGMENT_SHADER_BODY, fxProgram), profile);
                int outline = compileProgram(outlineVert, outlineFrag,
                        getShaderName() + "描边着色器/" + key);
                if (outline == 0) {
                    TranslucentBatchShader.forget(main);
                    GL46C.glDeleteProgram(main);
                    failedVariants.add(key);
                    return false;
                }
                ToonUniformBridge mainBridge = profile.lightingSource().isEmpty() ? null : new ToonUniformBridge(profile.lightingSource());
                ToonUniformBridge outlineBridge = profile.lightingSource().isEmpty() ? null : new ToonUniformBridge(profile.lightingSource());
                CommonLocations locs = captureCommonLocations(main, outline);
                programs = new Programs(main, outline, mainBridge, outlineBridge, locs);
                variants.put(key, programs);
            }
            terrainShadow.close();
            packLightingReady = false;
            boolean programChanged = mainProgram != programs.main() || outlineProgram != programs.outline();
            mainProgram = programs.main();
            outlineProgram = programs.outline();
            activeProfile = key;
            if (LIGHTING_DEBUG_MODE > 0) logger.info("Toon lighting debug={} ToonOutputProfile={}", LIGHTING_DEBUG_MODE, key);
            outlineColorSlot = profile.colorOutputSlot();
            colorOutputEncoding = profile.colorOutputEncoding();
            lightingBridge = programs.mainBridge();
            lightingSyncWarned = false;
            // 每个变体的 uniform 位置独立，切换时直接应用已缓存位置。
            if (programChanged) {
                applyCommonLocations(programs.locations());
                cel.select(mainProgram);
                genericLighting.select(mainProgram);
            }
            outlineLighting.select(outlineProgram, programs.outlineBridge());
            if (programChanged) {
                onInitialized();
            }
            initialized = true;
            trimVariants();
            return true;
        } catch (Exception e) {
            failedVariants.add(key);
            logger.error("{} 输出策略初始化异常: {}", getShaderName(), key, e);
            return false;
        }
    }

    static String outputSource(String body, ToonOutputProfile profile) {
        return body.replace("#version 330 core", "#version 330 core"
                        + (LIGHTING_DEBUG_MODE == 0 ? "" : "\n#define TOON_LIGHTING_DEBUG " + LIGHTING_DEBUG_MODE))
                .replace("/* MMD_FX_MATERIAL */", com.shiroha.mmdskin.render.effectpack.FxShaderSource.DISABLED)
                .replace("/* MMD_FX_STYLEPACK */", com.shiroha.mmdskin.render.effectpack.FxShaderSource.STYLEPACK_DISABLED)
                .replace("/* MMD_FX_COLOR */", com.shiroha.mmdskin.render.effectpack.FxEffect.IDENTITY)
                .replace("/* TOON_SURFACE_LIGHTING */", SURFACE_LIGHTING)
                .replace("/* VFX_SURFACE */", VFX_SURFACE == null ? "" : VFX_SURFACE)
                .replace("/* TOON_OUTPUT_DECLARATIONS */", profile.fragmentDeclarations())
                .replace("/* TOON_OUTPUT_WRITER */", profile.fragmentWriter())
                .replace("/* TOON_LIGHTING */", profile.lightingSource().isEmpty()
                        ? "vec3 applyPackLighting(vec3 raw, vec3 n, vec3 p) { return raw; }"
                        : profile.lightingSource());
    }

    private static boolean supportsBatchProfile(String key) {
        // 光影变体只有在 MRT/照明契约通过校验后才能参与材质合批。
        return key.equals(ToonOutputProfile.vanilla().id()) || key.startsWith("bsl:")
                || key.startsWith("complementary_modern:");
    }

    static String outlineSource(String body, ToonOutputProfile profile) {
        return body.replace("/* TOON_SURFACE_LIGHTING */", SURFACE_LIGHTING)
                .replace("/* MMD_FX_STYLEPACK */", com.shiroha.mmdskin.render.effectpack.FxShaderSource.STYLEPACK_DISABLED)
                .replace("/* VFX_SURFACE */", VFX_SURFACE == null ? "" : VFX_SURFACE)
                .replace("/* TOON_OUTPUT_DECLARATIONS */", "layout(location = 0) out vec4 outlineColor;\n")
                .replace("/* TOON_OUTPUT_WRITER */", profile.outlineWriter())
                .replace("/* TOON_LIGHTING */", profile.lightingSource().isEmpty()
                        ? "vec3 applyPackLighting(vec3 raw, vec3 n, vec3 p) { return raw; }"
                        : profile.lightingSource());
    }

    public int getOutlineColorSlot() { return outlineColorSlot; }

    public void setOutlinePremultiplied(boolean value) {
        if (outlinePremultipliedLocation >= 0) GL46C.glUniform1i(outlinePremultipliedLocation, value ? 1 : 0);
    }

    public void setOutlineOcclusion(boolean value) {
        if (outlineOcclusionLocation >= 0) GL46C.glUniform1i(outlineOcclusionLocation, value ? 1 : 0);
    }

    public void setOutlineFollowLighting(boolean value) {
        outlineLighting.setEnabled(value);
    }

    public void setEyeEmission(float value) {
        if (eyeEmissionLocation >= 0) GL46C.glUniform1f(eyeEmissionLocation, value);
    }

    /** 设置当前材质的眼部发光遮罩模式。 */
    public void setEyeMaterialMask(float value) {
        if (eyeMaterialMaskLocation >= 0) GL46C.glUniform1f(eyeMaterialMaskLocation, value);
    }

    public void setSkinEmission(float value) {
        skinEmission = finiteUnit(value);
        if (skinEmissionLocation >= 0) GL46C.glUniform1f(skinEmissionLocation, skinEmission);
    }

    public void setSkinGlowCapture(int pass) {
        if (skinGlowCaptureLocation >= 0) GL46C.glUniform1i(skinGlowCaptureLocation, pass);
    }

    public int getColorOutputEncoding() { return colorOutputEncoding; }

    private void trimVariants() {
        // 限制不同布局占用的 GPU 程序数，保留无光影变体。
        var iterator = variants.entrySet().iterator();
        while (variants.size() > 16 && iterator.hasNext()) {
            var entry = iterator.next();
            if (entry.getKey().equals(activeProfile) || entry.getKey().equals(ToonOutputProfile.vanilla().id())) continue;
            deletePrograms(entry.getValue());
            iterator.remove();
        }
    }

    private void deletePrograms(Programs programs) {
        TranslucentBatchShader.forget(programs.main());
        com.shiroha.mmdskin.render.material.ProgramSamplerLayout.forget(programs.main());
        com.shiroha.mmdskin.render.material.ProgramSamplerLayout.forget(programs.outline());
        cel.forget(programs.main());
        genericLighting.forget(programs.main());
        outlineLighting.forget(programs.outline());
        terrainShadow.forget(programs.main());
        terrainShadow.forget(programs.outline());
        GL46C.glDeleteProgram(programs.main());
        GL46C.glDeleteProgram(programs.outline());
    }

    private static CommonLocations captureCommonLocations(int main, int outline) {
        return new CommonLocations(
                GL46C.glGetUniformLocation(main, "ProjMat"),
                GL46C.glGetUniformLocation(main, "ModelViewMat"),
                GL46C.glGetUniformLocation(main, "Sampler0"),
                GL46C.glGetUniformLocation(main, "LightIntensity"),
                GL46C.glGetUniformLocation(main, "ToonLevels"),
                GL46C.glGetUniformLocation(main, "ToonTransitionSoftness"),
                GL46C.glGetUniformLocation(main, "ToonShaderFlatness"),
                GL46C.glGetUniformLocation(main, "ToonBaseBrightness"),
                GL46C.glGetUniformLocation(main, "ToonShadowBrightness"),
                GL46C.glGetUniformLocation(main, "ToonShaderSphereSuppression"),
                GL46C.glGetUniformLocation(main, "ToonWorldShadowSoftness"),
                GL46C.glGetUniformLocation(main, "RimPower"),
                GL46C.glGetUniformLocation(main, "RimIntensity"),
                GL46C.glGetUniformLocation(main, "ShadowColor"),
                GL46C.glGetUniformLocation(main, "SpecularPower"),
                GL46C.glGetUniformLocation(main, "SpecularIntensity"),
                GL46C.glGetUniformLocation(main, "LightDir"),
                GL46C.glGetUniformLocation(main, "AlphaCutoff"),
                GL46C.glGetUniformLocation(main, "HairAlphaCutoff"),
                GL46C.glGetUniformLocation(main, "DisableTransparency"),
                GL46C.glGetUniformLocation(outline, "DisableTransparency"),
                GL46C.glGetUniformLocation(main, "GlobalAlpha"),
                GL46C.glGetUniformLocation(main, "UsePackLighting"),
                GL46C.glGetUniformLocation(main, "ToonLightmap"),
                GL46C.glGetUniformLocation(main, "ToonViewToWorld"),
                GL46C.glGetUniformLocation(main, "ToonFar"),
                GL46C.glGetUniformLocation(main, "EyeEmission"),
                GL46C.glGetUniformLocation(main, "SkinEmission"),
                GL46C.glGetUniformLocation(main, "SkinGlowCapture"),
                GL46C.glGetUniformLocation(main, "EyeMaterialMask"),
                GL46C.glGetUniformLocation(outline, "Premultiplied"),
                GL46C.glGetUniformLocation(outline, "OcclusionPass"),
                GL46C.glGetUniformLocation(outline, "ProjMat"),
                GL46C.glGetUniformLocation(outline, "ModelViewMat"),
                GL46C.glGetUniformLocation(outline, "OutlineWidth"),
                GL46C.glGetUniformLocation(outline, "OutlineColor"),
                GL46C.glGetUniformLocation(outline, "OutlineAlpha"),
                GL46C.glGetUniformLocation(outline, "Sampler0"),
                GL46C.glGetUniformLocation(outline, "AlphaCutoff"),
                GL46C.glGetUniformLocation(outline, "UseTextureAlpha"),
                GL46C.glGetUniformLocation(outline, "AutoMaterialColor"),
                GL46C.glGetUniformLocation(outline, "MaterialDiffuse"),
                GL46C.glGetUniformLocation(outline, "OutlineSkinMaterial"),
                GL46C.glGetUniformLocation(outline, "OutlineRegion"),
                GL46C.glGetUniformLocation(outline, "OutlineBodyMask"),
                GL46C.glGetUniformLocation(outline, "OutlineMaskOrigin"),
                GL46C.glGetAttribLocation(main, "Position"),
                GL46C.glGetAttribLocation(main, "Normal"),
                GL46C.glGetAttribLocation(main, "UV0"),
                GL46C.glGetAttribLocation(outline, "Position"),
                GL46C.glGetAttribLocation(outline, "Normal"),
                GL46C.glGetAttribLocation(outline, "UV0"),
                GL46C.glGetAttribLocation(outline, "EdgeScale")
        );
    }

    private void applyCommonLocations(CommonLocations loc) {
        projMatLocation = loc.projMatLocation;
        modelViewMatLocation = loc.modelViewMatLocation;
        sampler0Location = loc.sampler0Location;
        lightIntensityLocation = loc.lightIntensityLocation;
        toonLevelsLocation = loc.toonLevelsLocation;
        toonTransitionSoftnessLocation = loc.toonTransitionSoftnessLocation;
        shaderFlatnessLocation = loc.shaderFlatnessLocation;
        baseBrightnessLocation = loc.baseBrightnessLocation;
        shadowBrightnessLocation = loc.shadowBrightnessLocation;
        shaderSphereSuppressionLocation = loc.shaderSphereSuppressionLocation;
        worldShadowSoftnessLocation = loc.worldShadowSoftnessLocation;
        rimPowerLocation = loc.rimPowerLocation;
        rimIntensityLocation = loc.rimIntensityLocation;
        shadowColorLocation = loc.shadowColorLocation;
        specularPowerLocation = loc.specularPowerLocation;
        specularIntensityLocation = loc.specularIntensityLocation;
        lightDirLocation = loc.lightDirLocation;
        alphaCutoffLocation = loc.alphaCutoffLocation;
        hairAlphaCutoffLocation = loc.hairAlphaCutoffLocation;
        disableTransparencyLocation = loc.disableTransparencyLocation;
        outlineDisableTransparencyLocation = loc.outlineDisableTransparencyLocation;
        globalAlphaLocation = loc.globalAlphaLocation;
        packLightingLocation = loc.packLightingLocation;
        lightmapLocation = loc.lightmapLocation;
        mainOutputMatrixLocation = loc.mainOutputMatrixLocation;
        mainOutputFarLocation = loc.mainOutputFarLocation;
        eyeEmissionLocation = loc.eyeEmissionLocation;
        skinEmissionLocation = loc.skinEmissionLocation;
        skinGlowCaptureLocation = loc.skinGlowCaptureLocation;
        eyeMaterialMaskLocation = loc.eyeMaterialMaskLocation;
        outlinePremultipliedLocation = loc.outlinePremultipliedLocation;
        outlineOcclusionLocation = loc.outlineOcclusionLocation;
        outlineProjMatLocation = loc.outlineProjMatLocation;
        outlineModelViewMatLocation = loc.outlineModelViewMatLocation;
        outlineWidthLocation = loc.outlineWidthLocation;
        outlineColorLocation = loc.outlineColorLocation;
        outlineAlphaLocation = loc.outlineAlphaLocation;
        outlineSamplerLocation = loc.outlineSamplerLocation;
        outlineAlphaCutoffLocation = loc.outlineAlphaCutoffLocation;
        outlineUseTextureAlphaLocation = loc.outlineUseTextureAlphaLocation;
        outlineAutoMaterialColorLocation = loc.outlineAutoMaterialColorLocation;
        outlineMaterialDiffuseLocation = loc.outlineMaterialDiffuseLocation;
        outlineSkinMaterialLocation = loc.outlineSkinMaterialLocation;
        outlineRegionLocation = loc.outlineRegionLocation;
        outlineBodyMaskLocation = loc.outlineBodyMaskLocation;
        outlineMaskOriginLocation = loc.outlineMaskOriginLocation;
        positionLocation = loc.positionLocation;
        normalLocation = loc.normalLocation;
        uv0Location = loc.uv0Location;
        outlinePositionLocation = loc.outlinePositionLocation;
        outlineNormalLocation = loc.outlineNormalLocation;
        outlineUvLocation = loc.outlineUvLocation;
        outlineEdgeScaleLocation = loc.outlineEdgeScaleLocation;
    }

    protected int compileProgram(String vertexSource, String fragmentSource, String name) {
        return ShaderCompiler.compileRenderProgram(vertexSource, fragmentSource, name);
    }

    public void useMain() {
        if (mainProgram > 0) {
            GL46C.glUseProgram(mainProgram);
            var runtime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
            cel.upload(runtime == null ? null : runtime.celLook());
            setSkinGlowCapture(0);
            GL46C.glUniform1f(worldShadowSoftnessLocation, worldShadowSoftness);
            GL46C.glUniform1f(baseBrightnessLocation, outlineLighting.baseBrightness);
            if (shadowBrightnessLocation >= 0) GL46C.glUniform1f(shadowBrightnessLocation, outlineLighting.shadowBrightness);
            if (skinEmissionLocation >= 0) GL46C.glUniform1f(skinEmissionLocation, skinEmission);
            terrainShadow.bind(mainProgram, terrainReceiver && packLightingReady, worldShadowSoftness);
            ToonConfig config = ToonConfig.getInstance();
            setAlphaCutoff(config.getAlphaCutoff());
            setHairAlphaCutoff(config.getHairAlphaCutoff());
            setDisableTransparency(ToonConfig.getInstance().isTransparencyDisabled());
            uploadOutputUniforms(mainOutputMatrixLocation, mainOutputFarLocation);
        }
    }

    public void useOutline() {
        if (outlineProgram > 0) {
            GL46C.glUseProgram(outlineProgram);
            terrainShadow.bind(outlineProgram, terrainReceiver && packLightingReady, worldShadowSoftness);
            if (outlineDisableTransparencyLocation >= 0) GL46C.glUniform1i(outlineDisableTransparencyLocation,
                    ToonConfig.getInstance().isTransparencyDisabled() ? 1 : 0);
            outlineLighting.upload();
            setOutlinePremultiplied(false);
            if (outlineMaterialDiffuseLocation >= 0) GL46C.glUniform3f(outlineMaterialDiffuseLocation, 1.0f, 1.0f, 1.0f);
            if (outlineSamplerLocation >= 0) GL46C.glUniform1i(outlineSamplerLocation, 0);
        }
    }

    public boolean setEnvironmentLighting(int originalProgram, int blockLight, int skyLight) {
        return setEnvironmentLighting(originalProgram, null, blockLight, skyLight);
    }

    public boolean setEnvironmentLighting(int originalProgram, Object shaderIdentity, int blockLight, int skyLight) {
        // 5.x 的主体反射法线在世界空间；描边通过独立颜色 pass 合成，不写材质缓冲。
        if (mainOutputMatrixLocation >= 0 || mainOutputFarLocation >= 0) {
            readOutputUniforms(originalProgram);
            uploadOutputUniforms(mainOutputMatrixLocation, mainOutputFarLocation);
        }
        boolean copied = lightingBridge != null && lightingBridge.copy(originalProgram, mainProgram, shaderIdentity);
        packLightingReady = copied;
        genericLighting.upload(copied ? 0 : originalProgram, shaderIdentity);
        if (!copied && lightingBridge != null && originalProgram > 0 && packLightingLocation >= 0 && !lightingSyncWarned) {
            lightingSyncWarned = true;
            logger.warn("Toon 环境光 uniform 同步失败，保留 Toon 并使用通用环境光: profile={}, sourceProgram={}, reason={}",
                    activeProfile, originalProgram, lightingBridge.failureReason());
        }
        if (packLightingLocation >= 0) GL46C.glUniform1i(packLightingLocation, copied ? 1 : 0);
        // 与实体 UV2 的 (level * 16 + 8) / 256 约定一致。
        if (lightmapLocation >= 0) GL46C.glUniform2f(lightmapLocation,
                (blockLight * 16 + 8) / 256.0f, (skyLight * 16 + 8) / 256.0f);
        outlineLighting.syncEnvironment(originalProgram, shaderIdentity, blockLight, skyLight, copied, mainProgram);
        terrainShadow.bind(mainProgram, terrainReceiver && copied, worldShadowSoftness);
        return copied;
    }

    private void readOutputUniforms(int source) {
        outputViewToWorld.identity();
        outputFar = 1.0f;
        if (source <= 0) return;
        try (MemoryStack stack = MemoryStack.stackPush()) {
            FloatBuffer matrix = stack.mallocFloat(16);
            int inverse = GL46C.glGetUniformLocation(source, "gbufferModelViewInverse");
            int view = GL46C.glGetUniformLocation(source, "gbufferModelView");
            if (inverse >= 0) {
                GL46C.glGetUniformfv(source, inverse, matrix);
                outputViewToWorld.set(matrix);
            } else if (view >= 0) {
                GL46C.glGetUniformfv(source, view, matrix);
                outputViewToWorld.set(matrix).invert();
            }
            int far = GL46C.glGetUniformLocation(source, "far");
            if (far >= 0) outputFar = Math.max(GL46C.glGetUniformf(source, far), 1.0f);
        }
    }

    private void uploadOutputUniforms(int matrix, int far) {
        if (matrix >= 0) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                GL46C.glUniformMatrix4fv(matrix, false, outputViewToWorld.get(stack.mallocFloat(16)));
            }
        }
        if (far >= 0) GL46C.glUniform1f(far, outputFar);
    }

    public void setProjectionMatrix(FloatBuffer matrix) {
        if (projMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(projMatLocation, false, matrix);
        }
    }

    public void setModelViewMatrix(FloatBuffer matrix) {
        if (modelViewMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(modelViewMatLocation, false, matrix);
        }
    }

    public void setSampler0(int textureUnit) {
        if (sampler0Location >= 0) {
            GL46C.glUniform1i(sampler0Location, textureUnit);
        }
    }

    public void setLightIntensity(float intensity) {
        outlineLighting.intensity = intensity;
        if (lightIntensityLocation >= 0) {
            GL46C.glUniform1f(lightIntensityLocation, intensity);
        }
    }

    public void setToonLevels(int levels) {
        outlineLighting.levels = Math.max(2, Math.min(5, levels));
        if (toonLevelsLocation >= 0) {
            GL46C.glUniform1i(toonLevelsLocation, Math.max(2, Math.min(5, levels)));
        }
    }

    /** 0 保留原抗锯齿宽度，最高支持 200% 过渡柔和度。 */
    public void setTransitionSoftness(float softness) {
        outlineLighting.softness = Float.isFinite(softness) ? Math.max(0, Math.min(2, softness)) : 1.2f;
        if (toonTransitionSoftnessLocation >= 0) {
            float value = Float.isFinite(softness) ? Math.max(0, Math.min(2, softness)) : 1.2f;
            GL46C.glUniform1f(toonTransitionSoftnessLocation, value);
        }
    }

    public void setShaderStyle(float flatness, float sphereSuppression) {
        outlineLighting.flatness = finiteUnit(flatness);
        GL46C.glUniform1f(shaderFlatnessLocation, outlineLighting.flatness);
        GL46C.glUniform1f(shaderSphereSuppressionLocation, finiteUnit(sphereSuppression));
    }

    public void setBaseBrightness(float brightness) {
        outlineLighting.baseBrightness = finiteUnit(brightness);
        GL46C.glUniform1f(baseBrightnessLocation, outlineLighting.baseBrightness);
    }

    public void setShadowBrightness(float brightness) {
        outlineLighting.shadowBrightness = finiteUnit(brightness);
        if (shadowBrightnessLocation >= 0) GL46C.glUniform1f(shadowBrightnessLocation, outlineLighting.shadowBrightness);
    }

    public void setTerrainShadowReceiver(boolean enabled) {
        terrainReceiver = enabled;
        packLightingReady = false;
    }

    public void setWorldShadowSoftness(float softness) {
        worldShadowSoftness = Float.isFinite(softness) ? Math.max(0, Math.min(4, softness)) : 1.5f;
        outlineLighting.worldShadowSoftness = worldShadowSoftness;
        GL46C.glUniform1f(worldShadowSoftnessLocation, worldShadowSoftness);
    }

    public void releaseTerrainShadowBinding() {
        terrainShadow.close();
    }

    private static float finiteUnit(float value) {
        return Float.isFinite(value) ? Math.max(0.0f, Math.min(1.0f, value)) : 0.0f;
    }

    public void setRimLight(float power, float intensity) {
        if (rimPowerLocation >= 0) {
            GL46C.glUniform1f(rimPowerLocation, power);
        }
        if (rimIntensityLocation >= 0) {
            GL46C.glUniform1f(rimIntensityLocation, intensity);
        }
    }

    public void setShadowColor(float r, float g, float b) {
        outlineLighting.shadowR = r; outlineLighting.shadowG = g; outlineLighting.shadowB = b;
        if (shadowColorLocation >= 0) {
            GL46C.glUniform3f(shadowColorLocation, r, g, b);
        }
    }

    public void setSpecular(float power, float intensity) {
        if (specularPowerLocation >= 0) {
            GL46C.glUniform1f(specularPowerLocation, power);
        }
        if (specularIntensityLocation >= 0) {
            GL46C.glUniform1f(specularIntensityLocation, intensity);
        }
    }

    public void setLightDirection(float x, float y, float z) {
        outlineLighting.lightX = x; outlineLighting.lightY = y; outlineLighting.lightZ = z;
        if (lightDirLocation >= 0) {
            GL46C.glUniform3f(lightDirLocation, x, y, z);
        }
    }

    public void setAlphaCutoff(float cutoff) {
        if (alphaCutoffLocation >= 0) {
            GL46C.glUniform1f(alphaCutoffLocation, cutoff);
        }
    }

    public void setHairAlphaCutoff(float cutoff) {
        if (hairAlphaCutoffLocation >= 0) GL46C.glUniform1f(hairAlphaCutoffLocation, cutoff);
    }

    public void setOutlineProjectionMatrix(FloatBuffer matrix) {
        if (outlineProjMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(outlineProjMatLocation, false, matrix);
        }
    }

    public void setOutlineModelViewMatrix(FloatBuffer matrix) {
        if (outlineModelViewMatLocation >= 0) {
            matrix.position(0);
            GL46C.glUniformMatrix4fv(outlineModelViewMatLocation, false, matrix);
        }
    }

    public void setOutlineWidth(float width) {
        if (outlineWidthLocation >= 0) {
            GL46C.glUniform1f(outlineWidthLocation, width);
        }
    }

    public void setOutlineColor(float r, float g, float b) {
        if (outlineColorLocation >= 0) {
            GL46C.glUniform3f(outlineColorLocation, r, g, b);
        }
    }

    public void setOutlineAlpha(float alpha) {
        if (outlineAlphaLocation >= 0) {
            GL46C.glUniform1f(outlineAlphaLocation, Math.max(0.0f, Math.min(1.0f, alpha)));
        }
    }

    public void setOutlineAlphaCutoff(float cutoff) {
        if (outlineAlphaCutoffLocation >= 0) GL46C.glUniform1f(outlineAlphaCutoffLocation, cutoff);
    }

    public void setOutlineUseTextureAlpha(boolean enabled) {
        if (outlineUseTextureAlphaLocation >= 0) GL46C.glUniform1i(outlineUseTextureAlphaLocation, enabled ? 1 : 0);
    }

    public void setOutlineAutoMaterialColor(boolean enabled) {
        if (outlineAutoMaterialColorLocation >= 0) {
            GL46C.glUniform1i(outlineAutoMaterialColorLocation, enabled ? 1 : 0);
        }
    }

    public void setOutlineMaterialDiffuse(float r, float g, float b) {
        if (outlineMaterialDiffuseLocation >= 0) {
            GL46C.glUniform3f(outlineMaterialDiffuseLocation, r, g, b);
        }
    }

    public void setOutlineSkinMaterial(boolean skin) {
        if (outlineSkinMaterialLocation >= 0) GL46C.glUniform1i(outlineSkinMaterialLocation, skin ? 1 : 0);
    }

    public void setOutlineRegion(int region) {
        if (outlineRegionLocation >= 0) GL46C.glUniform1i(outlineRegionLocation, region);
    }

    public int getOutlineBodyMaskLocation() {
        return outlineBodyMaskLocation;
    }

    public void setOutlineBodyMask(int unit, int viewportX, int viewportY) {
        if (outlineBodyMaskLocation >= 0) GL46C.glUniform1i(outlineBodyMaskLocation, unit);
        if (outlineMaskOriginLocation >= 0) GL46C.glUniform2i(outlineMaskOriginLocation, viewportX, viewportY);
    }

    public void setDisableTransparency(boolean disabled) {
        if (disableTransparencyLocation >= 0) GL46C.glUniform1i(disableTransparencyLocation, disabled ? 1 : 0);
    }

    public void setGlobalAlpha(float alpha) {
        if (globalAlphaLocation >= 0) {
            GL46C.glUniform1f(globalAlphaLocation, alpha);
        }
    }

    public int getMainProgram() { return mainProgram; }
    public int getOutlineProgram() { return outlineProgram; }

    public int getPositionLocation() { return positionLocation; }
    public int getNormalLocation() { return normalLocation; }
    public int getUv0Location() { return uv0Location; }

    public int getOutlinePositionLocation() { return outlinePositionLocation; }
    public int getOutlineNormalLocation() { return outlineNormalLocation; }
    public int getOutlineUvLocation() { return outlineUvLocation; }
    public int getOutlineEdgeScaleLocation() { return outlineEdgeScaleLocation; }

    public boolean isInitialized() { return initialized; }

    public void cleanup() {
        terrainShadow.release();
        com.shiroha.mmdskin.render.material.ToonTransparencyLayers.cleanup();
        com.shiroha.mmdskin.render.outline.OutlineCoverage.release();
        com.shiroha.mmdskin.render.outline.SkinGlowPass.release();
        com.shiroha.mmdskin.render.outline.StyleDepthPass.release();
        com.shiroha.mmdskin.ui.paperdoll.PaperDollRenderer.releaseCache();
        variants.values().forEach(this::deletePrograms);
        variants.clear();
        cel.clear();
        genericLighting.clear();
        outlineLighting.clear();
        failedVariants.clear();
        mainProgram = 0;
        outlineProgram = 0;
        activeProfile = null;
        initialized = false;
    }
}
