// 主体与描边共用照明；描边单独关闭高光与边缘光。
uniform float LightIntensity;
uniform int ToonLevels;
uniform float ToonTransitionSoftness;
uniform float ToonShaderFlatness;
uniform float ToonBaseBrightness;
uniform float ToonShadowBrightness;
uniform float RimPower;
uniform float RimIntensity;
uniform vec3 ShadowColor;
uniform float SpecularPower;
uniform float SpecularIntensity;
uniform bool UsePackLighting;
uniform vec2 ToonLightmap;
uniform bool ToonGenericEnvironment;
uniform bool ToonHasEnvironmentDirection;
uniform vec3 ToonEnvironmentDirection;
uniform vec3 ToonEnvironmentSkyTint;
uniform float ToonEnvironmentWeather;
uniform bool ToonTerrainShadowEnabled;
uniform sampler2DShadow ToonTerrainShadowDepth;
uniform bool ToonTerrainShadowTransmissionEnabled;
uniform sampler2DShadow ToonTerrainShadowTranslucentDepth;
uniform sampler2D ToonTerrainShadowColor;
uniform float ToonWorldShadowSoftness;
bool toonHasTerrainShadowSample = false;

float toonFilteredTerrainShadow(vec3 p) {
    toonHasTerrainShadowSample = true;
    vec2 radius = clamp(ToonWorldShadowSoftness, 0.0, 4.0)
            / vec2(textureSize(ToonTerrainShadowDepth, 0));
    float shadow = 0.0;
    for (int y = -1; y <= 1; y++) {
        for (int x = -1; x <= 1; x++) {
            float weight = (x == 0 ? 2.0 : 1.0) * (y == 0 ? 2.0 : 1.0);
            shadow += texture(ToonTerrainShadowDepth, vec3(p.xy + vec2(x, y) * radius, p.z)) * weight;
        }
    }
    return shadow * 0.0625;
}

#ifdef TOON_MATERIAL_LIGHTING
// 复用本片段照明，供 SPA 加色衰减，避免重复阴影采样。
vec3 toonSurfaceIllumination = vec3(1.0);
vec3 toonSurfaceKey = vec3(0.0);
float toonSurfaceShadowMask = 0.0;
#endif

float saturate(float value) {
    return clamp(value, 0.0, 1.0);
}

// 随表面已有亮度余量衰减高光/SPA 加色，并在接近上限时柔和压缩肩部，避免亮色区域顶爆纯白。
vec3 toonAddHighlight(vec3 base, vec3 addition, vec3 envelope) {
    vec3 safeAdd = max(addition, vec3(0.0));
    vec3 safeBase = max(base, vec3(0.0));
    vec3 limit = max(max(envelope, safeBase), vec3(1.0));
    vec3 b = safeBase / limit;
    vec3 a = safeAdd / limit;
    vec3 weighted = a / (vec3(1.0) + 0.8 * b + 1.6 * b * b);
    vec3 x = b + weighted;
    vec3 knee = max(vec3(0.82), b);
    vec3 head = max(vec3(1.0) - knee, vec3(0.0));
    vec3 excess = max(x - knee, vec3(0.0)) / max(head, vec3(0.0001));
    vec3 compressed = min(x, knee) + head * (excess / (vec3(1.0) + excess));
    vec3 hasAddition = step(vec3(1e-6), safeAdd);
    return mix(base, compressed * limit, hasAddition);
}

float toonShaderFlatnessAmount() {
    return (UsePackLighting || ToonGenericEnvironment) ? saturate(ToonShaderFlatness) : 0.0;
}

float toonSunlightStrength = 0.0;
float toonSunlightCoverageStrength = 0.0;
float toonSunVisibility = 0.0;
float toonDirectLightWeight = 0.0;
bool toonHasShadowVisibility = false;
float toonOpaqueSunVisibilitySum = 0.0;
float toonOpaqueSunVisibilityWeight = 0.0;

#ifdef TOON_LIGHTING_DEBUG
float toonDebugNdotL = 0.0;
float toonDebugBand = 0.0;
float toonDebugDirect = -1.0;
vec3 toonDebugIllumination = vec3(0.0);
#endif

void toonPrepareSunlight(vec3 sun, vec3 light, vec3 up) {
    // Only a verified pack shadow path may enable sunlight fill.
    float daylight = step(0.5, dot(normalize(sun), normalize(light)));
    float elevation = smoothstep(0.05, 0.35, dot(normalize(light), normalize(up)));
    float skylight = saturate((ToonLightmap.y * 256.0 - 8.0) / 240.0);
    toonSunlightCoverageStrength = toonShaderFlatnessAmount() * daylight * elevation;
    // Keep the lightmap guard for an unverified/fallback shadow path. A real fragment
    // terrain sample below replaces this model-level estimate with geometric coverage.
    toonSunlightStrength = toonSunlightCoverageStrength * smoothstep(0.75, 0.95, skylight);
    toonSunVisibility = 0.0;
    toonDirectLightWeight = 0.0;
    toonHasShadowVisibility = false;
    toonOpaqueSunVisibilitySum = 0.0;
    toonOpaqueSunVisibilityWeight = 0.0;
    toonHasTerrainShadowSample = false;
}

void toonRecordOpaqueSunVisibility(float visibility, float weight) {
    toonHasTerrainShadowSample = true;
    toonOpaqueSunVisibilitySum += visibility * weight;
    toonOpaqueSunVisibilityWeight += weight;
}

float toonShadowSampleNdotL(float ndl) {
    if (ToonTerrainShadowEnabled) return 1.0;
    // A continuous floor bounds BSL's 1/NdotL bias on both sides of the terminator.
    return toonSunlightStrength > 0.0 ? max(ndl, 0.2) : ndl;
}

vec3 toonShadowSampleNormal(vec3 normal) {
    // The terrain map contains no model surfaces, so mesh-normal acne offsets are unnecessary.
    return ToonTerrainShadowEnabled ? vec3(0.0) : normal;
}

// Fill changes available direct-light energy, never the surface's Toon band selector.
// Keep this inside the pack diffuse term so cast shadow, weather and time still attenuate it.
float toonSunDiffuseFill(float ramp) {
    float exposed = ToonTerrainShadowEnabled && toonHasTerrainShadowSample
            ? saturate(toonSunVisibility) : smoothstep(0.8, 1.0, toonSunVisibility);
    return mix(ramp, 1.0, toonSunlightStrength * exposed);
}

// 100% 内保留色块平坦区，更高柔和度继续扩宽交界。
float toonDiffuseRamp(float ndl) {
#ifdef MMD_FX_RAY
    if (mmdFxRayEnabled()) return ndl;
#endif
    float steps = float(clamp(ToonLevels, 2, 5) - 1);
    float antialiasWidth = clamp(fwidth(ndl), 0.002, 0.015);
    float softness = clamp(ToonTransitionSoftness, 0.0, 2.0);
    float width = max(antialiasWidth, softness * 0.45 / steps);
    float ramp = 0.0;
    for (int i = 0; i < 4; ++i) {
        if (float(i) >= steps) break;
        float boundary = (float(i) + 0.5) / steps;
        // 扩宽越过照度端点时归一化，保留最暗/最亮颜色。
        float start = smoothstep(boundary - width, boundary + width, 0.0);
        float end = smoothstep(boundary - width, boundary + width, 1.0);
        float value = smoothstep(boundary - width, boundary + width, ndl);
        ramp += (value - start) / (end - start) / steps;
    }
    return ramp;
}

float toonSunDiffuseRamp(float ndl, vec3 shadow) {
    float transmittedLight = saturate(min(shadow.r, min(shadow.g, shadow.b)));
    // Glass absorption changes light energy, while opaque terrain determines exposure.
    // Use the same PCF samples as the pack; do not treat colored transmission as occlusion.
    toonSunVisibility = toonOpaqueSunVisibilityWeight > 0.0
            ? saturate(toonOpaqueSunVisibilitySum / toonOpaqueSunVisibilityWeight) : transmittedLight;
    if (ToonTerrainShadowEnabled && toonHasTerrainShadowSample)
        toonSunlightStrength = toonSunlightCoverageStrength;
    toonHasShadowVisibility = true;
    float direct = toonSunDiffuseFill(toonDiffuseRamp(ndl));
    toonDirectLightWeight = saturate(transmittedLight * direct);
#ifdef TOON_LIGHTING_DEBUG
    toonDebugDirect = direct;
#endif
    return direct;
}

vec3 toonApplyBaseBrightness(vec3 shaded, vec3 albedo) {
    // A material-colored floor, not white emission; zero preserves the original output.
    return max(shaded, max(albedo, vec3(0.0)) * clamp(ToonBaseBrightness, 0.0, 1.0));
}

vec3 toonApplyShadowBrightness(vec3 shaded, vec3 albedo, float shadowMask) {
    float amount = clamp(ToonShadowBrightness, 0.0, 1.0) * saturate(shadowMask);
    return mix(shaded, max(shaded, max(albedo, vec3(0.0))), amount);
}

vec3 shadeToonSurface(vec3 albedo, vec3 n, vec3 light, vec3 p, vec3 illumination, float ramp) {
    float shadowMask = 1.0 - saturate(toonHasShadowVisibility ? toonDirectLightWeight : ramp);
#ifdef TOON_MATERIAL_LIGHTING
    toonSurfaceShadowMask = shadowMask;
    // Iris and generic environments can supply a different key than the vertex light.
    toonSurfaceKey = light;
#endif
    if (ToonTerrainShadowEnabled && toonHasShadowVisibility) {
        // The sun-facing band must not darken ambient-only surfaces along PMX normal seams.
        // Weight by available direct light: visibility alone would darken ambient in the
        // penumbra before a grazing surface receives any direct light, creating a dark halo.
        ramp = mix(1.0, ramp, toonDirectLightWeight);
    }
#ifdef TOON_LIGHTING_DEBUG
    toonDebugNdotL = dot(n, light);
    toonDebugBand = ramp;
    toonDebugIllumination = max(illumination, vec3(0.0));
#endif
    vec3 surfaceIllumination = max(illumination, vec3(0.0));
#ifdef MMD_FX_RAY
    if (mmdFxRayEnabled()) {
        toonSurfaceIllumination = surfaceIllumination;
        return toonApplyBaseBrightness(
                albedo * mix(clamp(ShadowColor, 0.0, 1.0), vec3(1.0), ramp) * toonSurfaceIllumination, albedo);
    }
#endif
    vec3 tint = mix(clamp(ShadowColor, 0.0, 1.0), vec3(1.0), ramp);
    vec3 surface = albedo * tint;
    vec3 view = normalize(-p);
    vec3 halfVector = light + view;
    float specAngle = saturate(dot(n, halfVector / max(length(halfVector), 0.0001)));
    // 以半高宽切出高光色块，幂次只控制色块面积。
    float power = max(SpecularPower, 1.0);
#ifdef TOON_MATERIAL_LIGHTING
    power = max(MaterialSpecularPower * power / 96.0, 1.0);
#endif
    float spec = pow(specAngle, power);
    float specWidth = clamp(fwidth(spec), 0.005, 0.05);
    float highlight = smoothstep(0.5 - specWidth, 0.5 + specWidth, spec);
    float litMask = smoothstep(0.0, 0.1, ramp);
    float detailStrength = 1.0 - toonShaderFlatnessAmount();
#ifdef TOON_MATERIAL_LIGHTING
    vec3 specularContribution = max(MaterialSpecular, vec3(0.0)) * (highlight * SpecularIntensity * litMask * detailStrength);
    surface = toonAddHighlight(surface, specularContribution, vec3(1.0));
#else
    surface = mix(surface, vec3(1.0), saturate(highlight * SpecularIntensity * litMask * detailStrength));
#endif

    float rim = pow(1.0 - saturate(dot(view, n)), max(RimPower, 0.1));
    float rimWidth = clamp(fwidth(rim), 0.005, 0.05);
    float rimBand = smoothstep(0.5 - rimWidth, 0.5 + rimWidth, rim);
#ifdef TOON_MATERIAL_LIGHTING
    surface = mix(surface, MaterialColor.rgb, saturate(rimBand * RimIntensity * detailStrength));
#else
    surface = mix(surface, vec3(1.0), saturate(rimBand * RimIntensity * detailStrength));
#endif
    // 光照只乘一次；高光与边缘光在暗处同样衰减。
#ifdef TOON_MATERIAL_LIGHTING
    toonSurfaceIllumination = surfaceIllumination;
#endif
    vec3 shaded = toonApplyBaseBrightness(surface * surfaceIllumination, albedo);
#ifdef TOON_MATERIAL_LIGHTING
    return shaded;
#else
    return toonApplyShadowBrightness(shaded, albedo, shadowMask);
#endif
}

#ifdef TOON_LIGHTING_DEBUG
// Compiled out unless explicitly requested; the normal output writer still owns alpha/G-buffer.
vec3 toonLightingDebugColor(vec3 color, vec3 normal) {
#if TOON_LIGHTING_DEBUG == 1
    return normal * 0.5 + 0.5;
#elif TOON_LIGHTING_DEBUG == 2
    return vec3(toonDebugNdotL * 0.5 + 0.5);
#elif TOON_LIGHTING_DEBUG == 3
    return vec3(toonDebugBand);
#elif TOON_LIGHTING_DEBUG == 4
    return vec3(toonSunlightStrength);
#elif TOON_LIGHTING_DEBUG == 5
    return vec3(toonSunVisibility);
#elif TOON_LIGHTING_DEBUG == 6
    return vec3(toonDebugDirect < 0.0 ? toonDebugBand : toonDebugDirect);
#elif TOON_LIGHTING_DEBUG == 7
    return toonDebugIllumination;
#elif TOON_LIGHTING_DEBUG == 9
    return vec3(UsePackLighting ? 1.0 : 0.0, ToonGenericEnvironment ? 1.0 : 0.0, 0.0);
#else
    return color;
#endif
}
#endif

/* TOON_LIGHTING */

vec3 applyGenericEnvironment(vec3 raw, vec3 n, vec3 p, vec3 fallbackDirection) {
    vec3 light = ToonHasEnvironmentDirection ? ToonEnvironmentDirection : fallbackDirection;
    vec2 levels = clamp((ToonLightmap * 256.0 - 8.0) / 240.0, 0.0, 1.0);
    float blockWeight = levels.x * levels.x;
    float skyWeight = levels.y * levels.y;
    float total = max(blockWeight + skyWeight, 0.0001);
    vec3 tint = (ToonEnvironmentSkyTint * skyWeight * ToonEnvironmentWeather
              + vec3(1.0, 0.82, 0.65) * blockWeight) / total;
    // 没有有效光照等级时沿用场景的最低亮度，不能把 GUI 或暗处置为未定义颜色。
    if (blockWeight + skyWeight < 0.0001) tint = vec3(1.0);
    return shadeToonSurface(raw, n, light, p, tint * max(LightIntensity, 0.0),
            toonDiffuseRamp(saturate(dot(n, light))));
}
