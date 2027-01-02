// Shared dynamic VFX surface parameters for toon_main_body and toon_outline_body.
// When VfxEnabled == 0, every helper is a zero-cost no-op preserving bit-exact original output.
uniform int VfxEnabled;
uniform int VfxUnlit;
uniform vec2 VfxUvOffset;
uniform vec3 VfxEmissionColor;
uniform int VfxEmissionMaskCount;
uniform sampler2D VfxEmissionMask0;
uniform vec3 VfxEmissionMaskColor0;
uniform sampler2D VfxEmissionMask1;
uniform vec3 VfxEmissionMaskColor1;
uniform int VfxDissolveEnabled;
uniform sampler2D VfxDissolveMap;
uniform float VfxDissolveThreshold;
uniform float VfxDissolveEdgeWidth;
uniform vec3 VfxDissolveEdgeColor;

vec2 vfxApplyUvScroll(vec2 uv) {
    return VfxEnabled != 0 ? (uv + VfxUvOffset) : uv;
}

// Non-color data texture (.r): t <= 0 keeps all with zero edge glow; t >= 1 discards all.
// Returns edge-glow factor on the kept side [t, t + edgeWidth].
float vfxTestDissolve(vec2 vfxUv) {
    if (VfxEnabled == 0 || VfxDissolveEnabled == 0) {
        return 0.0;
    }
    float t = clamp(VfxDissolveThreshold, 0.0, 1.0);
    if (t >= 1.0) {
        discard;
    }
    if (t <= 0.0) {
        return 0.0;
    }
    float n = texture(VfxDissolveMap, vfxUv).r;
    if (n < t) {
        discard;
    }
    if (VfxDissolveEdgeWidth <= 0.0) {
        return 0.0;
    }
    return 1.0 - smoothstep(t, t + VfxDissolveEdgeWidth, n);
}

vec3 vfxComputeEmissionLinear(vec2 vfxUv, float dissolveEdge) {
    if (VfxEnabled == 0) {
        return vec3(0.0);
    }
    vec3 emission = VfxEmissionColor;
    if (VfxEmissionMaskCount >= 1) {
        emission += VfxEmissionMaskColor0 * texture(VfxEmissionMask0, vfxUv).r;
    }
    if (VfxEmissionMaskCount >= 2) {
        emission += VfxEmissionMaskColor1 * texture(VfxEmissionMask1, vfxUv).r;
    }
    if (dissolveEdge > 0.0) {
        emission += VfxDissolveEdgeColor * dissolveEdge;
    }
    return emission;
}
