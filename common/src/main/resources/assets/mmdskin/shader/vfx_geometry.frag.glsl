#version 330 core

uniform sampler2D Sampler0;
uniform sampler2D LightmapTex;
uniform float LightStrength;
uniform float FogStart;
uniform float FogEnd;
uniform vec4 FogColor;
uniform int FogShape;
uniform float CutoutThreshold;
uniform int BlendMode; // 0=cutout, 1=alpha, 2=additive
uniform int OutputEncoding; // 0=gamma, 1=sqrt-linear(pow 1.1), 2=linear(pow 2.2)

in vec2 vUv;
in vec4 vColor;
in vec3 vViewPos;

layout(location = 0) out vec4 fragColor;

vec3 linearToOutput(vec3 linearColor) {
    vec3 c = max(linearColor, vec3(0.0));
    if (OutputEncoding == 1) return pow(c, vec3(1.1));
    if (OutputEncoding == 2) return pow(c, vec3(2.2));
    return pow(c, vec3(1.0 / 2.2));
}

float fogValue(float distance) {
    if (distance <= FogStart) return 0.0;
    if (distance < FogEnd) return smoothstep(FogStart, FogEnd, distance);
    return 1.0;
}

void main() {
    vec4 texel = texture(Sampler0, vUv);
    vec4 base = texel * vColor;
    float alpha = clamp(base.a, 0.0, 1.0);

    if (BlendMode == 0) {
        if (alpha < CutoutThreshold) discard;
        alpha = 1.0;
    } else if (BlendMode == 2) {
        if (alpha < 0.001) discard;
    } else if (alpha < 0.001) {
        discard;
    }

    vec3 linearRgb = pow(max(base.rgb, vec3(0.0)), vec3(2.2));
    if (BlendMode != 2) {
        vec3 lightRgb = texture(LightmapTex, vec2(0.5)).rgb;
        linearRgb *= mix(vec3(1.0), max(lightRgb, vec3(0.03)), clamp(LightStrength, 0.0, 1.0));
    }

    float dist = length(vViewPos);
    float fogFactor = fogValue(dist);
    linearRgb = mix(linearRgb, pow(max(FogColor.rgb, vec3(0.0)), vec3(2.2)), fogFactor * clamp(FogColor.a, 0.0, 1.0));

    vec3 outRgb = linearToOutput(linearRgb);
    if (BlendMode == 0) outRgb = clamp(outRgb, vec3(0.0), vec3(1.0));
    fragColor = vec4(outRgb, alpha);
}

