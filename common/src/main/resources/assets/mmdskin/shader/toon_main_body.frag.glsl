#version 330 core

in vec2 texCoord0;
in vec3 viewNormal;
in vec3 viewPos;
in vec3 viewLightDir;
in float eyeMask;

uniform sampler2D Sampler0;
uniform sampler2D SphereTexture;
uniform int SphereMode;
uniform vec4 SphereMul;
uniform vec4 SphereAdd;
uniform float ToonShaderSphereSuppression;
uniform float AlphaCutoff;
uniform float HairAlphaCutoff;
uniform bool HairMaterial;
uniform bool SkinMaterial;
uniform bool DisableTransparency;
uniform int ToonTransparencyMode; // 0 普通，1 取深度，2 深层余量，3 选中层
uniform bool ToonTransparencyHasPrevious;
uniform sampler2D ToonTransparencyDepth;
uniform sampler2D ToonTransparencyCoverage;
uniform vec4 MaterialColor;
uniform vec3 MaterialSpecular;
uniform float MaterialSpecularPower;
uniform int AlphaPass; // 0: 全部（阴影），1: 实心，2: 半透明
#define TOON_MATERIAL_LIGHTING
uniform float EyeEmission;
uniform float EyeMaterialMask;
uniform float SkinEmission;
uniform int SkinGlowCapture;
uniform mat4 ProjMat;

/* TOON_BATCH_MATERIALS */
/* MMD_FX_COLOR */
/* MMD_FX_MATERIAL */
/* TOON_SURFACE_LIGHTING */
/* MMD_FX_STYLEPACK */
/* VFX_SURFACE */
/* TOON_OUTPUT_DECLARATIONS */
/* TOON_OUTPUT_WRITER */

vec3 toonSafeNormalize(vec3 v) {
    float len = length(v);
    return len > 0.00001 ? v / len : vec3(0.0, 0.0, 1.0);
}

vec3 toonViewDirection(vec3 pos) {
    bool orthographic = abs(ProjMat[2][3]) < 0.000001 && abs(ProjMat[3][3] - 1.0) < 0.000001;
    return orthographic ? vec3(0.0, 0.0, 1.0) : normalize(-pos);
}

float toonSkinFacing(vec3 n, vec3 pos) {
    return saturate(dot(n, toonViewDirection(pos)));
}

// 色调、阴影、主光、高光、双向边缘光和方向，与 Blender 卡渲节点组共用参数。
uniform vec4 MmdCel[7];

vec3 mmdCelLight(vec3 lit, vec3 raw, vec3 n, vec3 viewDir) {
    if (MmdCel[0].w < 0.5) return lit;
    const vec3 luma = vec3(0.2126, 0.7152, 0.0722);
    float real = smoothstep(0.48, 0.96, dot(lit, luma) / max(dot(raw, luma), 0.04));
    float fake = smoothstep(-0.12, 0.055, dot(n, MmdCel[2].xyz));
    float band = mix(real, fake, MmdCel[2].w);
    vec3 shadow = mix(vec3(1.0), MmdCel[1].rgb, (1.0 - band) * MmdCel[1].w);
    shadow += vec3(0.8, 0.32, 0.04) * band * (1.0 - band) * MmdCel[5].w;
    vec3 base = max((lit - 0.5) * MmdCel[6].z + 0.5, vec3(0.0)) * MmdCel[0].rgb * (MmdCel[0].w - 1.0);
    int channel = int(MmdCel[6].w);
    float mask = channel == 0 ? 1.0 : raw[clamp(channel - 1, 0, 2)];
    float spec = smoothstep(0.94, 0.985, dot(n, MmdCel[3].xyz)) * mask * MmdCel[3].w;
    float side = dot(n.xy, MmdCel[6].xy);
    vec3 rim = MmdCel[4].rgb * (0.18 + 0.82 * max(side, 0.0)) + MmdCel[5].rgb * max(-side, 0.0);
    return base * shadow + spec + rim * pow(1.0 - clamp(dot(n, viewDir), 0.0, 1.0), MmdCel[4].w);
}

void main() {
    vec2 vfxUv = vfxApplyUvScroll(texCoord0);
#ifdef MMD_BATCH_MATERIALS
    mmdLoadMaterial();
    if (MmdBatchEnabled) mmdPrepareSphere(normalize(viewNormal));
    vec4 texColor = mmdDiffuse(vfxUv);
    if (mmdCull) discard;
#else
    vec4 texColor = texture(Sampler0, vfxUv);
#endif
    // Dissolve MUST run before AlphaPass, layer peeling, SkinGlowCapture, and depth writes.
    float vfxDissolveEdge = vfxTestDissolve(vfxUv);
    float finalAlpha = mmdFxAlpha(texColor.a * MaterialColor.a, MaterialColor.a, texCoord0);
    // 独立覆盖全局阈值；先裁切，再执行实心对照及透明分层。
    float cutoff = max(0.001, HairMaterial ? HairAlphaCutoff : AlphaCutoff);
    if (finalAlpha < cutoff) {
        discard;
    }
    // 保留透明孔洞，将仍可见的半透明像素作为实心绘制。
    if (DisableTransparency) finalAlpha = 1.0;

    if (AlphaPass == 1 && finalAlpha < 0.999) discard;
    if (AlphaPass == 2 && finalAlpha >= 0.999) discard;

    if (ToonTransparencyMode != 0) {
        if (ToonTransparencyMode == 1 && !ToonTransparencyHasPrevious) {
            toonOutput0 = vec4(gl_FragCoord.z);
            return;
        }
        // R32F 原始深度以 2 标记空层，保留远平面 z=1；不受宿主 D24 量化影响。
        if (texelFetch(ToonTransparencyCoverage, ivec2(gl_FragCoord.xy), 0).r > 1.0) discard;
        float layerDepth = texelFetch(ToonTransparencyDepth, ivec2(gl_FragCoord.xy), 0).r;
        uint fragmentKey = floatBitsToUint(gl_FragCoord.z);
        uint layerKey = floatBitsToUint(layerDepth);
        if ((ToonTransparencyMode == 1 && ToonTransparencyHasPrevious)
                || ToonTransparencyMode == 2) {
            if (fragmentKey <= layerKey) discard;
        } else if (ToonTransparencyMode == 3) {
            if (fragmentKey != layerKey) discard;
        }
        // 深度采集仅写内部 R32F，不计算光照或写宿主颜色目标。
        if (ToonTransparencyMode == 1) {
            toonOutput0 = vec4(gl_FragCoord.z);
            return;
        }
    }

    vec3 albedo = mmdFxAlbedo(texColor.rgb * MaterialColor.rgb, texCoord0);
    float skinGlow = SkinMaterial ? clamp(SkinEmission, 0.0, 1.0) : 0.0;
    float neonGlow = 0.0;
#ifdef MMD_FX_STYLEPACK
    if (mmdFxStyleEnabled()) {
        int category = int(FxStyleMaterialParams.x + 0.5);
        bool skin = SkinMaterial && (category == 0 || category == 1 || category == 4);
        skinGlow = skin ? (SkinEmission > 0.0 ? skinGlow : FxStyleSkinGlow) : 0.0;
        if (category == 9) neonGlow = clamp(FxStyleHairColor.w, 0.0, 2.0);
    }
#endif
    if (SkinGlowCapture != 0) {
        if (SkinGlowCapture == 1 && finalAlpha < 0.5) discard;
        if (SkinGlowCapture == 2 && skinGlow <= 0.0 && neonGlow <= 0.0) discard;
        if (SkinGlowCapture == 1) {
            toonOutput0 = vec4(0.0);
            return;
        }
        vec3 captureNormal = mmdFxNormal(toonSafeNormalize(viewNormal), viewPos, texCoord0);
        float ndotv = toonSkinFacing(captureNormal, viewPos);
        // 整发光体底光 + 正对镜头微微发散：正对相机时发散最强，掠射轮廓自然回落。
        float facingGlow = mix(0.12, 1.0, pow(ndotv, 1.4));
        vec3 glow = pow(max(albedo, vec3(0.0)), vec3(2.2)) * (skinGlow * facingGlow + neonGlow) * finalAlpha;
        float weight = dot(glow, vec3(0.2126, 0.7152, 0.0722));
        toonOutput0 = vec4(glow, weight * gl_FragCoord.z);
        return;
    }
    vec3 normal = mmdFxNormal(toonSafeNormalize(viewNormal), viewPos, texCoord0);
    vec3 lightDir = normalize(viewLightDir);
    float ramp = toonDiffuseRamp(saturate(dot(normal, lightDir)));
    vec3 finalColor;
    if (VfxEnabled != 0 && VfxUnlit != 0) {
        finalColor = albedo;
    } else {
        if (UsePackLighting) {
            finalColor = applyPackLighting(albedo, normal, viewPos);
        } else if (ToonGenericEnvironment) {
            finalColor = applyGenericEnvironment(albedo, normal, viewPos, lightDir);
        } else {
            finalColor = shadeToonSurface(albedo, normal, lightDir, viewPos,
                    vec3(max(LightIntensity, 0.0)), ramp);
        }
        finalColor = mmdFxMaterialLight(finalColor, albedo, normal, viewPos, lightDir, texCoord0, toonSurfaceIllumination);
        if (mmdFxStyleEnabled()) {
            float styleEyeCue = EyeMaterialMask < 0.0 ? 0.0 : max(saturate(eyeMask), saturate(EyeMaterialMask));
            finalColor = mmdFxStyleLight(finalColor, albedo, normal, viewPos, lightDir,
                    texCoord0, toonSurfaceIllumination, toonSurfaceShadowMask, toonSafeNormalize(viewNormal), styleEyeCue);
        }
        float sphereStrength = (UsePackLighting || ToonGenericEnvironment)
                ? 1.0 - saturate(ToonShaderSphereSuppression) : 1.0;
        // 当底色接近纯黑（如珍珠等全靠 SPA 着色的材质）时，球面贴图即为唯一表面颜色，不应随球面抑制压黑。
        float effectiveSphereStrength = SphereMode == 2
                ? mix(1.0, sphereStrength, smoothstep(0.0, 0.15, max(albedo.r, max(albedo.g, albedo.b))))
                : sphereStrength;
        if ((SphereMode == 1 || SphereMode == 2) && effectiveSphereStrength > 0.0) {
            // 纹理解码已经翻转 Y；视空间法线映射让球面效果随视角变化。
#ifdef MMD_BATCH_MATERIALS
            vec2 halfTexel = 0.5 / vec2(mmdSphereSize());
#else
            vec2 halfTexel = 0.5 / vec2(textureSize(SphereTexture, 0));
#endif
            vec2 sphereUv = clamp(normal.xy * 0.5 + 0.5, halfTexel, vec2(1.0) - halfTexel);
#ifdef MMD_BATCH_MATERIALS
            vec3 sphereColor = mmdSphere(sphereUv).rgb;
#else
            vec3 sphereColor = texture(SphereTexture, sphereUv).rgb;
#endif
            sphereColor = mix(vec3(1.0), sphereColor * SphereMul.rgb, SphereMul.a);
            sphereColor = clamp(sphereColor + (sphereColor - vec3(1.0)) * SphereAdd.a, 0.0, 1.0) + SphereAdd.rgb;
            // SPA 保留黑底加色并按照明余量柔和压缩高光肩部，避免亮色贴图顶爆死白；表面 alpha 不变。
            vec3 sphereResult = SphereMode == 1 ? finalColor * sphereColor
                    : toonAddHighlight(finalColor, max(sphereColor, vec3(0.0)) * toonSurfaceIllumination, toonSurfaceIllumination)
                      + min(sphereColor, vec3(0.0)) * toonSurfaceIllumination;
            finalColor = mix(finalColor, sphereResult, effectiveSphereStrength);
        }
        finalColor = toonApplyShadowBrightness(finalColor, albedo, toonSurfaceShadowMask);
    }
    // 合并眼瞳遮罩与线性空间发光。
    float emissionMask = EyeMaterialMask < 0.0 ? 0.0 : max(saturate(eyeMask), saturate(EyeMaterialMask));
    float emission = emissionMask * clamp(EyeEmission, 0.0, 3.0);
    if (emission > 0.0) {
        // 发光在线性空间相加，避免被输出的 gamma 转换再次指数放大，影响自动曝光。
        vec3 linearColor = pow(max(finalColor, vec3(0.0)), vec3(2.2));
        linearColor += pow(max(albedo, vec3(0.0)), vec3(2.2)) * emission;
        finalColor = pow(linearColor, vec3(1.0 / 2.2));
    }
    if (skinGlow > 0.0) {
        float ndotv = toonSkinFacing(normal, viewPos);
        // 整发光体本体自发光：保持通透底光，正对镜头处更柔润，强余量压缩防止亮部泛白。
        float bodyFacing = mix(0.60, 1.0, smoothstep(0.05, 0.95, ndotv));
        vec3 linearColor = pow(max(finalColor, vec3(0.0)), vec3(2.2));
        vec3 linearAlbedo = pow(max(albedo, vec3(0.0)), vec3(2.2));
        vec3 softHeadroom = 1.0 / (1.0 + 1.8 * linearColor);
        linearColor += linearAlbedo * (0.30 * skinGlow * bodyFacing) * softHeadroom;
        finalColor = pow(linearColor, vec3(1.0 / 2.2));
    }
    if (VfxEnabled != 0) {
        vec3 vfxEmission = vfxComputeEmissionLinear(vfxUv, vfxDissolveEdge);
        if (dot(vfxEmission, vec3(1.0)) > 0.0) {
            vec3 linearColor = pow(max(finalColor, vec3(0.0)), vec3(2.2));
            linearColor += vfxEmission;
            finalColor = pow(linearColor, vec3(1.0 / 2.2));
        }
    }
    if (finalAlpha < 0.001) {
        discard;
    }

    finalColor = mmdFxGlass(finalColor, albedo, normal, viewPos, texCoord0, finalAlpha);
    if (mmdFxStyleEnabled()) {
        finalColor = mmdFxStyleToneMap(finalColor);
    }
    finalColor = mmdFxColor(vec4(finalColor, finalAlpha)).rgb;
    finalColor = mmdCelLight(finalColor, albedo, normal, toonViewDirection(viewPos));
#ifdef MMD_FX_STYLEPACK
    if (mmdFxStyleEnabled()) {
        float throughHairFactor = mmdFxStyleThroughHairFactor(viewPos);
        if (throughHairFactor < 0.0) {
            discard;
        }
        if (throughHairFactor > 0.0) {
            finalColor = mix(finalColor, max(finalColor, vec3(0.18)), 0.15);
            finalAlpha *= throughHairFactor;
        }
    }
#endif
#ifdef TOON_LIGHTING_DEBUG
    finalColor = toonLightingDebugColor(finalColor, normal);
#endif
    writeToonOutputs(finalColor, albedo, normal, finalAlpha);
}
