// StylePack v1.0. Explicit lighting_model selects the texture-free game curves.
uniform bool FxStyleEnabled;
uniform float FxStyleSkinGlow;
uniform vec4 FxStyleToonParams;    // x: toonSteps, y: transitionSoftness, z: rampRow, w: hasRampTex
uniform vec4 FxStyleShadowTint;    // xyz: shadowTint, w: shadowSaturationBoost
uniform vec4 FxStyleRimParams;     // x: rimMode (0=fresnel, 1=depth_offset), y: rimPower, z: rimIntensity, w: rimLitMask
uniform vec4 FxStyleRimColor;      // xyz: rimColor, w: skinSssIntensity
uniform vec4 FxStyleHairParams;    // x: hairSpecModel (0=none, 1=angel_ring, 2=kajiya_kay), y: angelRingIntensity, z: angelRingWidth, w: faceSphereNormalBlend
uniform vec4 FxStyleHairColor;     // xyz: angelRingColor, w: emissiveBoost
uniform vec4 FxStyleOutlineParams; // x: outlineEnabled, y: outlineWidthPx, z: outlineAlbedoMix, w: useSdf
uniform vec4 FxStyleOutlineTint;   // xyz: outlineTint, w: sdfSoftness
uniform vec4 FxStyleToneMapParams; // x: toneMapOp (0=none, 1=aces, 2=agx, 3=stylized_filmic, 4=anime_aces, 5=soft_clip), y: exposure, z: vibrance, w: hasSdfTex
uniform vec4 FxStyleMaterialParams;// x: categoryCode (0..9, 9=neon), y: metallicBoost, z: bangsShadow, w: leatherHint
uniform vec4 FxStyleShadowWarm;    // xyz: shadowWarmTint, w: rampCoolWarmMix
uniform vec4 FxStyleRimShadow;     // xyz: rimShadowColor, w: rimShadowIntensity
uniform vec4 FxStyleHsrParams;     // x: rimDepthFresnelSoftness, y: rimShadowPower, z: specularStepThreshold, w: specularStepRoughness
uniform vec4 FxStyleHsrFlags;      // x: hairViewFlowSpecular, y: eyeAlwaysLit, z: isStocking, w: stockingPower
uniform vec4 FxStyleStockingDark;  // xyz: stockingDarkTint, w: isEye
uniform vec4 FxStyleStockingSheer;   // xyz: stockingSheerTint, w: softBandWeight
uniform vec4 FxStyleStockingOptics;  // x: stockingBaseOpacity, y: stockingEdgeBias, z: stockingAnisoIntensity, w: stockingAnisoPower
uniform vec4 FxStyleBangsShadow;     // xyz: bangsShadowTint, w: bangsShadowOffsetPx
uniform vec4 FxStyleHairDepthInfo;   // x: valid (1/0), y: width, z: height, w: throughHairAlpha
uniform vec4 FxStyleOutlineAuto;     // x: outlineModeCode (0..6), y: stockingWhiteHint (-1/0/1), z: lightingModelCode, w: roughness
#ifndef MMD_FX_STYLEPACK_OUTLINE
uniform vec4 FxStyleDepthViewport;   // x, y, width, height
uniform vec4 FxStyleDepthInfo;       // x: valid (1/0), y: width, z: height, w: unused
uniform sampler2D FxStyleRamp;
uniform sampler2D FxStyleFaceSdf;
uniform sampler2D FxStyleDepthTex;
uniform sampler2D FxStyleHairDepthTex;
#endif

bool mmdFxStyleEnabled() {
#ifdef MMD_FX_STYLEPACK
    return FxStyleEnabled;
#else
    return false;
#endif
}

bool mmdFxStyleOutlineEnabled() {
    return !mmdFxStyleEnabled() || (FxStyleOutlineParams.x >= 0.5 && FxStyleOutlineAuto.x < 5.5);
}

float mmdFxStyleToonBand(float ndl, float rawSteps, float rawSoftness) {
    float steps = max(clamp(rawSteps, 2.0, 5.0) - 1.0, 1.0);
    float antialias = clamp(fwidth(ndl), 0.002, 0.015);
    float softness = clamp(rawSoftness, 0.01, 1.0);
    float width = max(antialias, softness * 0.45 / steps);
    float ramp = 0.0;
    for (int i = 0; i < 4; ++i) {
        if (float(i) >= steps) break;
        float boundary = (float(i) + 0.5) / steps;
        float start = smoothstep(boundary - width, boundary + width, 0.0);
        float end = smoothstep(boundary - width, boundary + width, 1.0);
        float value = smoothstep(boundary - width, boundary + width, ndl);
        ramp += (value - start) / max(end - start, 0.0001) / steps;
    }
    return clamp(ramp, 0.0, 1.0);
}

vec3 mmdFxStyleSaturateShadow(vec3 albedo, vec3 tint, float boost) {
    float luma = dot(albedo, vec3(0.2126, 0.7152, 0.0722));
    vec3 saturated = mix(vec3(luma), albedo, clamp(boost, 0.5, 2.0));
    return max(saturated * tint, vec3(0.0));
}

#ifndef MMD_FX_STYLEPACK_OUTLINE
float mmdFxStyleLinearViewDist(float depth01) {
    float ndcZ = depth01 * 2.0 - 1.0;
    float denom = ndcZ * ProjMat[2][3] - ProjMat[2][2];
    float safeDenom = abs(denom) < 0.00001 ? (denom < 0.0 ? -0.00001 : 0.00001) : denom;
    return abs((ndcZ * ProjMat[3][3] - ProjMat[3][2]) / safeDenom);
}

float mmdFxStyleSampleDepthRim(vec3 geomN, vec3 viewDir) {
    vec2 viewportSize = max(FxStyleDepthViewport.zw, vec2(1.0));
    vec2 uv = clamp((gl_FragCoord.xy - FxStyleDepthViewport.xy) / viewportSize, vec2(0.0), vec2(1.0));
    vec2 texel = 1.0 / viewportSize;
    vec2 dir = length(geomN.xy) > 0.001 ? normalize(geomN.xy) : vec2(1.0, 0.0);
    float pxOffset = mix(1.0, 2.0, 1.0 - clamp(dot(geomN, viewDir), 0.0, 1.0));

    float centerDist = mmdFxStyleLinearViewDist(texture(FxStyleDepthTex, uv).r);
    vec2 uvA = clamp(uv + dir * texel * pxOffset, texel * 0.5, vec2(1.0) - texel * 0.5);
    vec2 uvB = clamp(uv + dir * texel * (pxOffset * 0.5), texel * 0.5, vec2(1.0) - texel * 0.5);
    float neighborDist = max(
            mmdFxStyleLinearViewDist(texture(FxStyleDepthTex, uvA).r),
            mmdFxStyleLinearViewDist(texture(FxStyleDepthTex, uvB).r)
    );
    float jump = neighborDist - centerDist;
    float threshold = max(0.06, centerDist * 0.024);
    float depthEdge = smoothstep(threshold * 0.45, threshold * 1.65, jump);
    float grazing = smoothstep(0.10, 0.55, 1.0 - clamp(dot(geomN, viewDir), 0.0, 1.0));
    return clamp(max(depthEdge, depthEdge * 0.85 + grazing * 0.15), 0.0, 1.0);
}

float mmdFxStyleSampleBangsShadow(vec3 viewPos, vec3 lightDir) {
    if (FxStyleHairDepthInfo.x < 0.5) return 0.0;
    float offsetPx = max(FxStyleBangsShadow.w, 0.0);
    if (offsetPx <= 0.001) return 0.0;
    vec2 viewportSize = FxStyleDepthViewport.z > 0.5 && FxStyleDepthViewport.w > 0.5
            ? FxStyleDepthViewport.zw
            : max(FxStyleHairDepthInfo.yz, vec2(1.0));
    vec2 uv = clamp((gl_FragCoord.xy - FxStyleDepthViewport.xy) / viewportSize, vec2(0.0), vec2(1.0));
    vec2 texel = 1.0 / viewportSize;
    bool orthographic = abs(ProjMat[2][3]) < 0.000001 && abs(ProjMat[3][3] - 1.0) < 0.000001;
    float scaledOffset = orthographic ? offsetPx : clamp(offsetPx / max(-viewPos.z, 0.45), 1.5, 18.0);
    vec2 dir = length(lightDir.xy) > 0.01 ? -normalize(lightDir.xy) : vec2(0.55, 0.83);
    if (FxStyleOutlineAuto.z > 0.5) dir = -dir; // Trace from receiver back toward the key.
    vec2 offsetUv = clamp(uv + dir * texel * scaledOffset, texel * 0.5, vec2(1.0) - texel * 0.5);
    float hairD = texture(FxStyleHairDepthTex, offsetUv).r;
    if (hairD >= 0.9999) return 0.0;
    float faceDist = mmdFxStyleLinearViewDist(gl_FragCoord.z);
    float hairDist = mmdFxStyleLinearViewDist(hairD);
    float delta = faceDist - hairDist;
    return (delta > 0.002 && delta < 0.35) ? 1.0 : 0.0;
}

float mmdFxStyleThroughHairFactor(vec3 viewPos) {
    if (FxStyleHairDepthInfo.w <= 0.001) return 0.0;
    if (FxStyleHairDepthInfo.x < 0.5 || FxStyleDepthInfo.x < 0.5) return -1.0;
    vec2 viewportSize = FxStyleDepthViewport.z > 0.5 && FxStyleDepthViewport.w > 0.5
            ? FxStyleDepthViewport.zw
            : max(FxStyleHairDepthInfo.yz, vec2(1.0));
    vec2 uv = clamp((gl_FragCoord.xy - FxStyleDepthViewport.xy) / viewportSize, vec2(0.0), vec2(1.0));
    float hairD = texture(FxStyleHairDepthTex, uv).r;
    float sceneD = texture(FxStyleDepthTex, uv).r;
    if (hairD >= 0.9999) return -1.0;
    float hairDist = mmdFxStyleLinearViewDist(hairD);
    float sceneDist = mmdFxStyleLinearViewDist(sceneD);
    float fragDist = mmdFxStyleLinearViewDist(gl_FragCoord.z);
    if (abs(hairDist - sceneDist) < 0.025 && fragDist > hairDist + 0.001 && fragDist - hairDist < 0.35) {
        return clamp(FxStyleHairDepthInfo.w, 0.0, 0.85);
    }
    return -1.0;
}

// Opt-in game models. Match mmd-render/src/game_lighting.rs. Reuse the host's
// irradiance, never divide an already toon-shaded pixel by painted albedo.
uniform mat4 ModelViewMat;
const int FX_GENSHIN_RAMP = 1;
const int FX_HSR_RAMP = 2;
const int FX_ZZZ_STUDIO = 3;

vec3 fxUnit(vec3 v) {
    return v * inversesqrt(max(dot(v, v), 1e-10));
}

float fxGameBand(int model, float x, bool face) {
    float w = max(0.5 * FxStyleToonParams.y, clamp(fwidth(x) * 0.5, 0.006, 0.025));
    float hard;
    if (model == FX_GENSHIN_RAMP) {
        float end = face ? 0.43 : 0.46;
        hard = mix(0.22 * smoothstep(0.04, end, x), 1.0, smoothstep(end - w, end + w, x));
    } else if (model == FX_HSR_RAMP) {
        float u = 0.25 + 0.75 * x;
        float center = face ? 0.60 : 0.645;
        hard = 0.16 * smoothstep(0.28, 0.55, u) +
                0.84 * smoothstep(center - 0.75 * w, center + 0.75 * w, u);
    } else if (face) {
        hard = smoothstep(0.475 - w, 0.475 + w, x);
    } else {
        float bounce = FxStyleToonParams.x >= 3.0 ? smoothstep(0.30 - w, 0.30 + w, x)
                : smoothstep(0.12, 0.46, x);
        hard = 0.18 * bounce + 0.74 * smoothstep(0.565 - w, 0.565 + w, x)
                + 0.08 * smoothstep(0.66, 0.93, x);
    }
    float band = mix(hard, smoothstep(0.18, 0.84, x), FxStyleStockingSheer.w);
    float steps = FxStyleToonParams.x - 1.0;
    if (steps > 1.0) {
        float detail = 0.0;
        for (int i = 0; i < 4; ++i) {
            if (float(i) >= steps) break;
            float center = (float(i) + 0.5) / steps;
            detail += smoothstep(center - w, center + w, x) / steps;
        }
        band = mix(band, detail, 0.35);
    }
    return band;
}

vec3 fxGameStocking(vec3 base, vec3 diffuse, vec3 n, vec3 h, float nv, float band) {
    float density = min(1.0, FxStyleStockingOptics.x + pow(1.0 - nv, FxStyleHsrFlags.w) * FxStyleStockingOptics.y);
    float luma = dot(base, vec3(0.2126, 0.7152, 0.0722));
    float white = abs(FxStyleOutlineAuto.y) > 0.5 ? step(0.0, FxStyleOutlineAuto.y) : smoothstep(0.50, 0.75, luma);
    vec3 skin = vec3(0.88, 0.71, 0.65) * FxStyleStockingSheer.rgb;
    vec3 center = mix(skin, base, 0.68 * smoothstep(0.08, 0.68, luma)) * (0.79 + 0.21 * band);
    vec3 edge = diffuse * mix(FxStyleStockingDark.rgb, vec3(0.85, 0.87, 0.93), white);
    vec3 across = fxUnit(vec3(n.x, n.y * 0.3, nv));
    vec3 axis = fxUnit(vec3(h.x, h.y * 0.14, h.z));
    float stripe = pow(clamp(dot(across, axis), 0.0, 1.0), FxStyleStockingOptics.w);
    float sheen = stripe * FxStyleStockingOptics.z * (0.25 + 0.75 * band) * nv;
    return mix(center, edge, density) + vec3(1.0, 0.95, 0.98) * sheen * (1.0 - 0.6 * white);
}

float fxRibbon(float arc, float center, float w) {
    return 1.0 - smoothstep(w * 0.35, w, abs(arc - center));
}

vec3 fxGameSpecular(int model, int category, vec3 base, vec3 n, vec3 h, float band) {
    float nh = clamp(dot(n, h), 0.0, 1.0);
    float mask = smoothstep(0.05, 0.85, band);
    vec3 room = 1.0 - 0.78 * clamp(base, 0.0, 1.0);
    if (category == 3) {
        float w = FxStyleHairParams.z;
        float arc = n.y - 0.19 * n.x * n.x;
        float amount;
        if (model == FX_GENSHIN_RAMP) {
            amount = fxRibbon(arc, 0.36, w) * smoothstep(0.50, 0.96, nh);
        } else if (model == FX_HSR_RAMP) {
            float center = 0.26 + FxStyleHsrFlags.x * 0.13 * h.y;
            amount = (fxRibbon(arc, center, w) + 0.33 * fxRibbon(arc, center + 1.7 * w, 0.46 * w))
                    * smoothstep(0.35, 0.96, nh);
        } else {
            amount = smoothstep(0.77, 0.95, nh) * (0.33 + 0.67 * fxRibbon(arc, 0.33, w));
        }
        return FxStyleHairColor.rgb * room * (amount * FxStyleHairParams.y * mask);
    }
    float t = FxStyleHsrParams.z;
    if (t <= 0.0) return vec3(0.0);
    float power = 58.0 - 46.0 * FxStyleOutlineAuto.w;
    float spec = smoothstep(t - FxStyleHsrParams.w, t + FxStyleHsrParams.w, pow(nh, power));
    float metallic = FxStyleMaterialParams.y;
    float energy = spec * (category == 6 ? 0.17 + 0.38 * metallic : 0.045) * mask;
    if (category == 6) {
        float strip = 1.0 - smoothstep(0.08, 0.42, abs(2.0 * n.y * n.z - 0.42));
        float weight = model == FX_GENSHIN_RAMP ? 0.17 : (model == FX_HSR_RAMP ? 0.07 : 0.31);
        energy += strip * weight * metallic * (0.35 + 0.65 * band);
    }
    return mix(base, vec3(1.0), model == FX_HSR_RAMP ? 0.26 : 0.63) * room * energy;
}

vec3 fxGameLight(int model, int category, vec3 base, vec3 n, vec3 v, vec3 l,
                 vec3 viewPos, vec2 uv, vec3 illumination, float irisCue) {
    float x = clamp(0.5 + 0.5 * dot(n, l), 0.0, 1.0);
    float nv = clamp(abs(dot(n, v)), 0.0, 1.0);
    bool face = category == 1;
    bool sdf = face && FxStyleOutlineParams.w > 0.5 && FxStyleToneMapParams.w > 0.5;
    if (face) {
        // PMX has no mandatory face map. Use the model basis as fallback, keeping
        // pose-dependent horizontal curvature and filtering vertical nose normals.
        vec3 front = fxUnit(ModelViewMat[2].xyz);
        vec3 up = fxUnit(ModelViewMat[1].xyz);
        vec3 key = l - up * dot(l, up);
        if (sdf) {
            float side = dot(key, cross(front, up));
            vec2 suv = side < 0.0 ? vec2(1.0 - uv.x, uv.y) : uv;
            float threshold = 0.5 - 0.5 * dot(front, fxUnit(key));
            float w = FxStyleOutlineTint.w;
            x = smoothstep(threshold - w, threshold + w, texture(FxStyleFaceSdf, suv).r);
        } else {
            vec3 cheek = mix(n, front, 0.58 * FxStyleHairParams.w);
            cheek = fxUnit(cheek - up * dot(cheek, up));
            key /= max(length(key), 0.15);
            float head = dot(front, key);
            float facing = mix(head, dot(cheek, key), smoothstep(-0.52, -0.06, head));
            x = clamp(0.53 + 0.5 * facing, 0.0, 1.0);
        }
    }
    bool ramp = FxStyleToonParams.w > 0.5;
    float band = sdf || ramp ? x : fxGameBand(model, x, face);
    if (toonHasShadowVisibility) band *= mix(0.25, 1.0, clamp(toonSunVisibility, 0.0, 1.0));
    vec3 cool = FxStyleShadowTint.rgb;
    vec3 tint = mix(cool, cool * FxStyleShadowWarm.rgb / 0.9, FxStyleShadowWarm.w);
    vec3 shadow = min(vec3(1.0), mmdFxStyleSaturateShadow(base * tint, vec3(1.0), FxStyleShadowTint.w));
    vec3 surface = mix(shadow, base, band);
    if (ramp) {
        vec2 pad = 0.5 / vec2(textureSize(FxStyleRamp, 0));
        surface = base * texture(FxStyleRamp, clamp(vec2(x, FxStyleToonParams.z), pad, 1.0 - pad)).rgb;
    }
    vec3 h = fxUnit(l + v);
    if (category == 8) surface = fxGameStocking(base, surface, n, h, nv, band);
    if (category == 2 || irisCue > 0.35) {
        float eye = category == 2 ? 1.0 : clamp(irisCue, 0.0, 1.0);
        surface = mix(surface, base, eye * FxStyleHsrFlags.y);
        surface *= 1.0 - vec3(0.22, 0.18, 0.08) * smoothstep(0.15, 0.45, n.y) * eye;
        float bounce = 0.22 * (1.0 - smoothstep(-0.45, 0.0, n.y)) * eye;
        vec3 gray = vec3(dot(base, vec3(0.2126, 0.7152, 0.0722)));
        surface += max(mix(gray, base, 1.12), vec3(0.0)) * vec3(1.0, 1.0, 1.08) * bounce;
    }
    surface += base * vec3(1.0, 0.38, 0.24) * (1.2 * band * (1.0 - band) * FxStyleRimColor.w);
    surface += fxGameSpecular(model, category, base, n, h, band);
    if (face && FxStyleMaterialParams.z > 0.5) {
        float hit = mmdFxStyleSampleBangsShadow(viewPos, l);
        surface = mix(surface, mmdFxStyleSaturateShadow(surface * FxStyleBangsShadow.rgb, vec3(1.0), 1.08), hit);
    }
    float fresnel = 1.0 - nv;
    bool depth = FxStyleRimParams.x > 0.5 && FxStyleDepthInfo.x > 0.5;
    float rim = pow(fresnel, FxStyleRimParams.y) * (depth ? 0.30 : 1.0);
    if (depth) {
        float edge = mmdFxStyleSampleDepthRim(n, v);
        rim += edge * 0.85 * pow(max(fresnel, 0.001), FxStyleHsrParams.x);
    }
    surface += FxStyleRimColor.rgb * rim * FxStyleRimParams.z * mix(1.0, band, FxStyleRimParams.w);
    vec3 emission = base * FxStyleHairColor.w * (category == 9 ? 1.0 : 0.75 + 0.25 * nv);
    vec3 result = surface * max(illumination, vec3(0.0)) + emission;
    if (FxStyleRimShadow.w > 0.0) {
        vec3 offsetView = fxUnit(v + vec3(0.08, -0.05, 0.0));
        float edge = pow(1.0 - clamp(dot(n, offsetView), 0.0, 1.0), FxStyleHsrParams.y);
        result *= mix(vec3(1.0), FxStyleRimShadow.rgb, smoothstep(0.25, 0.92, edge) * FxStyleRimShadow.w * 0.45);
    }
    return result;
}

vec3 mmdFxStyleGgxSpecular(vec3 albedo, vec3 geomN, vec3 lightDir, vec3 viewDir, float metallic, float roughness) {
    vec3 halfVec = normalize(lightDir + viewDir);
    float a = clamp(roughness * roughness, 0.015, 0.9);
    float a2 = a * a;
    float nDotH = max(dot(geomN, halfVec), 0.0);
    float nDotV = max(dot(geomN, viewDir), 0.001);
    float nDotL = max(dot(geomN, lightDir), 0.0);

    float denom = (nDotH * nDotH) * (a2 - 1.0) + 1.0;
    float distGgx = a2 / max(3.14159265 * denom * denom, 0.0001);
    float rPlus = roughness + 1.0;
    float k = (rPlus * rPlus) * 0.125;
    float geomV = nDotV / (nDotV * (1.0 - k) + k);
    float geomL = nDotL / (nDotL * (1.0 - k) + k);
    float geom = geomV * geomL;

    vec3 specTint = max(MaterialSpecular, vec3(0.55));
    vec3 f0 = mix(vec3(0.04) * specTint, clamp(albedo * specTint, vec3(0.04), vec3(1.0)), metallic);
    vec3 fresnel = f0 + (1.0 - f0) * pow(1.0 - max(dot(halfVec, viewDir), 0.0), 5.0);

    vec3 directSpec = (distGgx * geom * fresnel) / max(4.0 * nDotV * nDotL, 0.001);
    directSpec = clamp(directSpec * nDotL, vec3(0.0), vec3(1.8));

    // 风格化各向环境高光反射，避免金属在阴暗区域失去质感
    vec3 reflDir = reflect(-viewDir, geomN);
    float skyBand = smoothstep(-0.15, 0.55, reflDir.y);
    vec3 envRefl = mix(vec3(0.14, 0.16, 0.22), vec3(0.95, 0.97, 1.0), skyBand);
    return directSpec + fresnel * envRefl * mix(0.28, 0.72, metallic) * (1.0 - roughness * 0.55);
}

vec3 mmdFxStyleLight(vec3 lit, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir,
                     vec2 uv, vec3 illumination, float shadowMask, vec3 baseNormal, float eyeIrisCue) {
    if (!mmdFxStyleEnabled()) return lit;

    int category = int(FxStyleMaterialParams.x + 0.5);
    float metallicBoost = clamp(FxStyleMaterialParams.y, 0.0, 1.0);
    bool bangsShadow = FxStyleMaterialParams.z > 0.5;
    bool leatherHint = FxStyleMaterialParams.w > 0.5;

    int lightingModel = int(FxStyleOutlineAuto.z + 0.5);
    if (lightingModel != 0) {
        bool ortho = abs(ProjMat[2][3]) < 0.000001 && abs(ProjMat[3][3] - 1.0) < 0.000001;
        vec3 view = ortho ? vec3(0.0, 0.0, 1.0) : fxUnit(-viewPos);
        vec3 gameKey = dot(toonSurfaceKey, toonSurfaceKey) > 0.00001 ? toonSurfaceKey : lightDir;
        return fxGameLight(lightingModel, category, albedo, fxUnit(normal), view, fxUnit(gameKey),
                viewPos, uv, illumination, eyeIrisCue);
    }

    // 保留 Iris 宿主环境照明与阴影遮罩（兼容 UsePackLighting 与通用环境光）
    vec3 envIllum = UsePackLighting
            ? clamp(lit / max(albedo, vec3(0.03)), vec3(0.0), vec3(4.0))
            : max(illumination, vec3(0.0));
    float envLitMask = UsePackLighting
            ? clamp(dot(envIllum, vec3(0.2126, 0.7152, 0.0722)), 0.0, 1.0)
            : (1.0 - clamp(shadowMask, 0.0, 1.0));

    // 面部球面法线混合，柔化立体几何阴影
    float sphereBlend = clamp(FxStyleHairParams.w, 0.0, 1.0);
    vec3 safeBaseN = length(baseNormal) > 0.0001 ? normalize(baseNormal) : vec3(0.0, 0.0, 1.0);
    vec3 geomN = length(normal) > 0.0001 ? normalize(normal) : safeBaseN;
    vec3 faceSphereNormal = normalize(vec3(safeBaseN.x, safeBaseN.y * 0.65 + 0.15, max(safeBaseN.z, 0.25)));
    vec3 n = normalize(mix(geomN, faceSphereNormal, sphereBlend));
    vec3 l = normalize(lightDir);
    bool orthographic = abs(ProjMat[2][3]) < 0.000001 && abs(ProjMat[3][3] - 1.0) < 0.000001;
    vec3 viewDir = orthographic ? vec3(0.0, 0.0, 1.0) : normalize(-viewPos);

    // 软硬结合双层漫反射：皮肤/脸部保留柔顺体积过渡，深层衣褶/下巴/刘海保持硬切界限
    float halfLambert = clamp(dot(n, l) * 0.5 + 0.5, 0.0, 1.0);
    float combinedNdl = mix(halfLambert, min(halfLambert, envLitMask), 0.42);
    float multiBand = mmdFxStyleToonBand(combinedNdl, FxStyleToonParams.x, FxStyleToonParams.y);
    float hardCutWidth = clamp(FxStyleToonParams.y * 0.22, 0.006, 0.045);
    float hardCut = smoothstep(0.45 - hardCutWidth, 0.45 + hardCutWidth,
            mix(halfLambert, min(halfLambert, envLitMask), 0.55));
    float underChinCrease = smoothstep(-0.32, -0.04, geomN.y) * smoothstep(0.22, 0.62, envLitMask);
    float softBandWeight = clamp(FxStyleStockingSheer.w, 0.0, 1.0);
    bool skinSurface = category == 1 || category == 4;
    bool receiveBangsShadow = (category == 1) && bangsShadow;
    float hardMix = (category == 3 && bangsShadow) ? 0.52 : (skinSurface ? 0.18 : 0.34);
    float band = mix(multiBand, hardCut, hardMix) * mix(0.68, 1.0, underChinCrease);
    if (skinSurface && softBandWeight > 0.0) {
        // Keep the diffuse transition independent of the skin's emission level.
        float softVolume = smoothstep(0.18, 0.84, halfLambert);
        band = mix(multiBand, softVolume, softBandWeight) * mix(0.82, 1.0, underChinCrease);
    } else if (softBandWeight > 0.001) {
        float softVolume = smoothstep(0.16, 0.88, halfLambert) * envLitMask;
        band = mix(band, softVolume, softBandWeight * underChinCrease);
    }

    // 面部 SDF 阴影阈值混合（支持外部 SDF 贴图与无贴图内置解析 SDF）
    if (FxStyleOutlineParams.w > 0.5) {
        float sdfSoft = max(FxStyleOutlineTint.w, 0.008);
        if (FxStyleToneMapParams.w > 0.5) {
            vec2 sdfUv = l.x >= 0.0 ? uv : vec2(1.0 - uv.x, uv.y);
            float sdfValue = texture(FxStyleFaceSdf, sdfUv).r;
            float lightAngle = clamp(dot(normalize(vec2(l.x, l.z) + vec2(0.0, 0.0001)), vec2(0.0, 1.0)) * 0.5 + 0.5, 0.0, 1.0);
            float sdfBand = smoothstep(lightAngle - sdfSoft, lightAngle + sdfSoft, sdfValue);
            band = mix(band, sdfBand * envLitMask, 0.85);
        } else if (category == 1) {
            vec2 lHoriz = normalize(vec2(l.x, l.z) + vec2(0.0, 0.0001));
            vec2 fHoriz = normalize(vec2(faceSphereNormal.x, max(faceSphereNormal.z, 0.05)));
            float analyticSdf = clamp(dot(fHoriz, lHoriz) * 0.5 + 0.55, 0.0, 1.0);
            float analyticBand = smoothstep(0.42 - sdfSoft, 0.42 + sdfSoft, analyticSdf * mix(0.75, 1.0, underChinCrease));
            band = mix(band, analyticBand * envLitMask, 0.55 * (1.0 - softBandWeight));
        }
    }

    // 眼部常亮提亮（减少面部阴影对虹膜的遮蔽）
    if ((FxStyleStockingDark.w > 0.5 || category == 2 || eyeIrisCue > 0.35) && FxStyleHsrFlags.y > 0.01) {
        float eyeWeight = (FxStyleStockingDark.w > 0.5 || category == 2) ? 1.0 : clamp(eyeIrisCue, 0.0, 1.0);
        band = mix(band, max(band, 0.90), clamp(FxStyleHsrFlags.y * eyeWeight, 0.0, 1.0));
    }

    // Cool/Warm 双阴影插值偏色与饱和度增强 + 可选 Ramp 查找表采样
    vec3 effectiveTint = mix(FxStyleShadowTint.rgb, FxStyleShadowWarm.rgb, clamp(FxStyleShadowWarm.w, 0.0, 1.0) * (1.0 - band));
    vec3 shadowColor = mmdFxStyleSaturateShadow(albedo, effectiveTint, FxStyleShadowTint.w);
    vec3 surface = mix(shadowColor, albedo, band);
    if (FxStyleToonParams.w > 0.5) {
        vec3 rampSample = texture(FxStyleRamp, vec2(clamp(band, 0.01, 0.99), clamp(FxStyleToonParams.z, 0.01, 0.99))).rgb;
        surface *= mix(vec3(1.0), rampSample * 1.15, 0.65);
    }

    // 屏幕空间刘海投影（仅面部接收，保持高饱和洁净阴影色相）
    if (receiveBangsShadow) {
        float bangsHit = mmdFxStyleSampleBangsShadow(viewPos, l);
        if (bangsHit > 0.0) {
            vec3 bangsShadowColor = mmdFxStyleSaturateShadow(albedo, FxStyleBangsShadow.rgb, 1.08);
            surface = mix(surface, bangsShadowColor, bangsHit * 0.88);
        }
    }

    // 丝袜 NoV 透肉、自动黑白丝检测、暗边偏色与纵向各向异性高光
    float NoV = clamp(dot(geomN, viewDir), 0.0, 1.0);
    if (FxStyleHsrFlags.z > 0.5 || category == 8) {
        float fresnel = pow(1.0 - NoV, max(FxStyleHsrFlags.w, 0.5));
        float stockingWeight = clamp(FxStyleStockingOptics.x + fresnel * FxStyleStockingOptics.y, 0.0, 1.0);
        float baseLuma = dot(albedo, vec3(0.2126, 0.7152, 0.0722));
        float whiteFactor = FxStyleOutlineAuto.y > 0.5 ? 1.0
                : (FxStyleOutlineAuto.y < -0.5 ? 0.0 : smoothstep(0.50, 0.75, baseLuma));
        vec3 sheerBase = mix(vec3(0.88, 0.71, 0.65), albedo, smoothstep(0.10, 0.55, baseLuma));
        vec3 sheerSkin = sheerBase * FxStyleStockingSheer.rgb * (0.55 + 0.45 * band);
        vec3 darkEdge = surface * FxStyleStockingDark.rgb;
        vec3 darkResult = mix(sheerSkin, darkEdge, stockingWeight);
        vec3 whiteCenter = mix(albedo, vec3(0.97, 0.87, 0.84), 0.32) * (0.65 + 0.35 * band);
        vec3 whiteEdge = surface * vec3(0.85, 0.87, 0.93);
        vec3 whiteResult = mix(whiteCenter, whiteEdge, stockingWeight);
        surface = mix(darkResult, whiteResult, whiteFactor);
        if (FxStyleStockingOptics.z > 0.001) {
            vec3 legT = normalize(vec3(0.0, 1.0, 0.0) - geomN * geomN.y + vec3(0.0001, 0.0, 0.0));
            vec3 halfVec = normalize(l + viewDir);
            float tDotH = clamp(dot(legT, halfVec), -1.0, 1.0);
            float sinTH = sqrt(max(1.0 - tDotH * tDotH, 0.0));
            float aniso = pow(sinTH, max(FxStyleStockingOptics.w, 4.0))
                    * FxStyleStockingOptics.z * (0.25 + 0.75 * band) * (0.35 + 0.65 * NoV);
            surface += vec3(aniso);
        }
    }

    // 布料/金属/丝袜阶梯高光
    if (FxStyleHsrParams.z > 0.01) {
        vec3 halfVec = normalize(l + viewDir);
        float NoH = clamp(dot(geomN, halfVec), 0.0, 1.0);
        float specPow = mix(64.0, 8.0, clamp(FxStyleHsrParams.w, 0.02, 1.0));
        float rawSpec = pow(NoH, specPow);
        float steppedSpec = smoothstep(FxStyleHsrParams.z - 0.05, FxStyleHsrParams.z + 0.05, rawSpec);
        surface += vec3(steppedSpec * 0.35 * smoothstep(0.10, 0.55, band));
    }

    // 皮肤明暗交界次表面散射暖色溢出
    float sssIntensity = clamp(FxStyleRimColor.w, 0.0, 1.0);
    if (sssIntensity > 0.0) {
        float terminator = band * (1.0 - band) * 4.0;
        surface += albedo * vec3(1.0, 0.38, 0.24) * terminator * sssIntensity * 0.30;
    }

    // 眼部高对比结构：上睫毛冷色硬阴影 + 虹膜底部通透反光
    float albedoLuma = dot(albedo, vec3(0.2126, 0.7152, 0.0722));
    if (category == 2 || eyeIrisCue > 0.35) {
        float irisWeight = max(clamp(eyeIrisCue, 0.0, 1.0),
                category == 2 ? (1.0 - smoothstep(0.58, 0.90, albedoLuma)) : 0.0);
        float upperEyelashMask = smoothstep(0.02, 0.15, safeBaseN.y);
        vec3 coolLashShadow = albedo * FxStyleShadowTint.rgb * vec3(0.76, 0.78, 0.92);
        surface = mix(surface, coolLashShadow, upperEyelashMask * (0.42 + 0.28 * irisWeight));

        float lowerIrisMask = irisWeight * (1.0 - smoothstep(-0.22, 0.06, safeBaseN.y))
                * smoothstep(0.15, 0.65, dot(safeBaseN, viewDir));
        surface += albedo * (0.28 + clamp(FxStyleHairColor.w, 0.0, 2.0) * 0.42)
                * vec3(0.95, 1.02, 1.08) * lowerIrisMask;
    }

    // 局部 PBR 微表面高光 (GGX)：作用于金属材质、metallic_boost > 0 或皮衣/漆皮材质
    bool useGgx = (category == 6) || (metallicBoost > 0.04) || leatherHint;
    if (useGgx) {
        float metallic = (category == 6 || metallicBoost > 0.04)
                ? clamp(max(metallicBoost, category == 6 ? 0.55 : 0.0), 0.0, 1.0)
                : clamp(metallicBoost * 0.2, 0.0, 0.2);
        float baseRoughness = clamp(0.42 - log2(clamp(MaterialSpecularPower, 1.0, 128.0)) * 0.045, 0.12, 0.44);
        float roughness = leatherHint ? min(baseRoughness, 0.25) : baseRoughness;
        surface = mix(surface, surface * 0.62, metallic * 0.75);
        surface += mmdFxStyleGgxSpecular(albedo, geomN, l, viewDir, metallic, roughness)
                * mix(0.65, 1.0, envLitMask);
    }

    // 头发高光（视角绑定天使环 AngelRing / Kajiya-Kay 各向异性）
    int hairModel = int(FxStyleHairParams.x + 0.5);
    float hairIntensity = clamp(FxStyleHairParams.y, 0.0, 2.0);
    if (hairModel > 0 && hairIntensity > 0.0) {
        float specAmount = 0.0;
        if (hairModel == 1) {
            vec3 viewRingAxis = normalize(mix(normalize(vec3(0.0, 0.40, 0.92)), normalize(l + viewDir * 2.0), 0.22));
            float strand = sin(geomN.x * 13.0 + uv.x * 25.0 + geomN.y * 6.0);
            float strandRipple = strand * 0.035;
            float ringDist = abs(dot(geomN, viewRingAxis) + strandRipple - 0.74);
            float crownMask = smoothstep(-0.24, 0.20, geomN.y);
            specAmount = (1.0 - smoothstep(0.0, max(FxStyleHairParams.z, 0.02), ringDist)) * crownMask;
            specAmount *= 0.16 + 0.44 * smoothstep(-0.55, 0.95, strand);
        } else {
            vec3 halfVec = normalize(l + viewDir);
            vec3 tangent = normalize(cross(geomN, vec3(1.0, 0.0, 0.0)) + vec3(0.0, 0.001, 0.0));
            float tdoth = dot(tangent, halfVec);
            specAmount = pow(sqrt(max(1.0 - tdoth * tdoth, 0.0)), 28.0);
        }
        if (FxStyleHsrFlags.x > 0.5) {
            specAmount *= mix(1.0, 0.65 + 0.55 * NoV, 0.75);
        }
        vec3 headroom = hairModel == 1 ? 1.0 - 0.75 * clamp(albedo, 0.0, 1.0) : vec3(1.0);
        surface += FxStyleHairColor.rgb * headroom * specAmount * hairIntensity * smoothstep(0.10, 0.55, band);
    }

    // RimShadow 内暗边 + 屏幕空间深度差边缘光（结合深度纹理检测 1~2px 突变与 Fresnel 柔化，不可用时自动回退 Fresnel）
    float fresnel = 1.0 - NoV;
    if (FxStyleRimShadow.w > 0.01) {
        float rimShadowBand = pow(fresnel, max(FxStyleHsrParams.y, 0.5)) * (1.0 - band * 0.65);
        surface = mix(surface, surface * FxStyleRimShadow.rgb, clamp(rimShadowBand * FxStyleRimShadow.w, 0.0, 0.75));
    }
    float rimIntensity = clamp(FxStyleRimParams.z, 0.0, 2.0);
    if (rimIntensity > 0.0) {
        bool depthOffsetMode = FxStyleRimParams.x >= 0.5;
        float rimBand;
        if (depthOffsetMode && FxStyleDepthInfo.x > 0.5) {
            rimBand = mmdFxStyleSampleDepthRim(geomN, viewDir);
            if (FxStyleHsrParams.x > 0.001) {
                rimBand *= pow(max(fresnel, 0.001), clamp(FxStyleHsrParams.x, 0.0, 8.0));
            }
        } else {
            float rimPow = pow(fresnel, max(FxStyleRimParams.y * (depthOffsetMode ? 0.8 : 1.0), 0.5));
            float depthSoft = clamp(FxStyleHsrParams.x, 0.0, 1.0);
            rimBand = depthOffsetMode
                    ? smoothstep(0.45 - depthSoft * 0.18, 0.52 + depthSoft * 0.20, rimPow)
                    : smoothstep(0.35, 0.65, rimPow);
        }
        float rimMask = mix(1.0, band, clamp(FxStyleRimParams.w, 0.0, 1.0));
        surface += FxStyleRimColor.rgb * rimBand * rimIntensity * rimMask * 0.68;
    }

    float emission = clamp(FxStyleHairColor.w, 0.0, 2.0);
    float emissionScale = category == 9 ? 1.0 : 0.35;
    vec3 shaded = surface * envIllum + albedo * emission * emissionScale;
    return max(shaded, vec3(0.0));
}

vec3 mmdFxStyleLight(vec3 lit, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir,
                     vec2 uv, vec3 illumination, float shadowMask, vec3 baseNormal) {
    return mmdFxStyleLight(lit, albedo, normal, viewPos, lightDir, uv, illumination, shadowMask, baseNormal, 0.0);
}
#endif

vec3 mmdFxStyleToneMap(vec3 color) {
    if (!mmdFxStyleEnabled()) return color;
    if (FxStyleToneMapParams.x > 4.5) {
        vec3 x = max(color * clamp(FxStyleToneMapParams.y, 0.1, 4.0), vec3(0.0));
        vec3 over = max(x - 0.90, vec3(0.0));
        vec3 mapped = min(x, vec3(0.90)) + over / (1.0 + 10.0 * over);
        float sat = max(mapped.r, max(mapped.g, mapped.b)) - min(mapped.r, min(mapped.g, mapped.b));
        float vib = FxStyleToneMapParams.z;
        float amount = vib >= 1.0 ? 1.0 + (vib - 1.0) * (1.0 - sat * 0.65) : max(vib, 0.0);
        float lum = dot(mapped, vec3(0.2126, 0.7152, 0.0722));
        return clamp(mix(vec3(lum), mapped, amount), 0.0, 1.0);
    }
    vec3 linearColor = pow(max(color, vec3(0.0)), vec3(2.2)) * max(FxStyleToneMapParams.y, 0.01);

    // 鲜艳度 (Vibrance)：优先提升低饱和度像素，保护高饱和区域不过爆
    float vibrance = clamp(FxStyleToneMapParams.z, 0.0, 3.0);
    if (abs(vibrance - 1.0) > 0.001) {
        float luma = dot(linearColor, vec3(0.2126, 0.7152, 0.0722));
        float maxC = max(linearColor.r, max(linearColor.g, linearColor.b));
        float minC = min(linearColor.r, min(linearColor.g, linearColor.b));
        float sat = maxC - minC;
        float weight = (vibrance - 1.0) * (1.0 - clamp(sat, 0.0, 1.0));
        linearColor = max(mix(vec3(luma), linearColor, 1.0 + weight), vec3(0.0));
    }

    int op = int(FxStyleToneMapParams.x + 0.5);
    if (op == 1) {
        // ACES Filmic
        linearColor = (linearColor * (2.51 * linearColor + 0.03))
                / (linearColor * (2.43 * linearColor + 0.59) + 0.14);
    } else if (op == 2) {
        // AgX 近似高光柔和滚降
        vec3 x = linearColor * 0.88;
        linearColor = x / (x + vec3(0.68)) * 1.48;
    } else if (op == 3) {
        // StylizedFilmic (ZZZ/高对比动漫曲线)
        vec3 x = max(linearColor - vec3(0.004), vec3(0.0));
        linearColor = (x * (6.2 * x + 0.5)) / (x * (6.2 * x + 1.7) + 0.06);
        return clamp(linearColor, 0.0, 1.0);
    } else if (op == 4) {
        // AnimeAces (HSR 专用柔和亮部保留曲线)
        linearColor = (linearColor * (2.80 * linearColor + 0.40)) / (linearColor * (2.10 * linearColor + 0.50) + 1.50);
    }

    return pow(clamp(linearColor, 0.0, 1.0), vec3(1.0 / 2.2));
}

vec3 mmdFxStyleOutlineColor(vec3 baseOutline, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir) {
    if (!mmdFxStyleEnabled() || FxStyleOutlineParams.x < 0.5) return baseOutline;
    int mode = int(FxStyleOutlineAuto.x + 0.5);
    if (mode == 6) return vec3(0.0);

    vec3 safeBase = clamp(albedo, vec3(0.0), vec3(1.0));
    float luma = dot(safeBase, vec3(0.2126, 0.7152, 0.0722));
    float maxC = max(safeBase.r, max(safeBase.g, safeBase.b));
    float minC = min(safeBase.r, min(safeBase.g, safeBase.b));
    float chroma = maxC - minC;
    float warmth = safeBase.r - safeBase.b;
    int category = int(FxStyleMaterialParams.x + 0.5);

    vec3 targetTint = clamp(FxStyleOutlineTint.rgb, vec3(0.0), vec3(1.0));
    float albedoMix = clamp(FxStyleOutlineParams.z, 0.0, 1.0);
    bool neutralK = false;

    if (mode == 1) {
        targetTint = vec3(0.37, 0.22, 0.20);
    } else if (mode == 2) {
        targetTint = vec3(0.27, 0.31, 0.37);
    } else if (mode == 3) {
        targetTint = vec3(0.20, 0.22, 0.30);
        albedoMix *= 0.35;
    } else if (mode == 4) {
        albedoMix = max(albedoMix, 0.90);
        neutralK = true;
    } else if (mode == 5) {
        targetTint = clamp(FxStyleOutlineTint.rgb, vec3(0.0), vec3(1.0));
    } else {
        // mode == 0: auto material outline type detection
        if (category == 1 || category == 4) {
            targetTint = vec3(0.37, 0.22, 0.20);
        } else if (category == 3) {
            if (maxC < 0.16) {
                targetTint = vec3(0.20, 0.22, 0.30);
                albedoMix *= 0.35;
            } else if (luma > 0.58 && warmth < 0.10) {
                targetTint = vec3(0.27, 0.31, 0.37);
            } else if (warmth >= 0.10) {
                targetTint = vec3(0.38, 0.22, 0.18);
                albedoMix = max(albedoMix, 0.78);
            } else {
                targetTint = vec3(0.24, 0.28, 0.36);
            }
        } else if (category == 8) {
            if (luma > 0.62) {
                targetTint = vec3(0.46, 0.48, 0.56);
            } else {
                targetTint = vec3(0.20, 0.22, 0.30);
                albedoMix *= 0.35;
            }
        } else if (category == 5 || category == 6 || category == 0) {
            if (maxC < 0.16) {
                targetTint = vec3(0.20, 0.22, 0.30);
                albedoMix *= 0.35;
            } else if (luma > 0.72 && chroma < 0.14) {
                targetTint = vec3(0.34, 0.38, 0.46);
            } else if (warmth >= 0.12) {
                targetTint = vec3(0.36, 0.23, 0.20);
            } else {
                targetTint = vec3(0.24, 0.26, 0.34);
            }
        } else {
            targetTint = clamp(FxStyleOutlineTint.rgb, vec3(0.0), vec3(1.0));
        }
    }

    // 二次方彩色描边：C_outline = C_base^2 * k_tint，同时保持暗色材质可读轮廓
    vec3 quadBase = safeBase * safeBase;
    float maxTint = max(targetTint.r, max(targetTint.g, targetTint.b));
    vec3 tintChroma = maxTint > 0.001 ? targetTint / maxTint : vec3(0.85, 0.80, 1.0);
    vec3 kTint = neutralK ? vec3(0.58) : mix(vec3(0.55), tintChroma * 0.62, 0.78);
    vec3 quadraticOutline = clamp(quadBase * kTint, vec3(0.0), vec3(1.0));
    float darkWeight = 1.0 - smoothstep(0.02, 0.15, maxC);
    vec3 darkLift = targetTint * 0.85;
    vec3 albedoOutline = mix(quadraticOutline, max(quadraticOutline, darkLift), darkWeight);
    return mix(targetTint, albedoOutline, albedoMix);
}
