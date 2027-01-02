#version 330 core
in vec2 uv;
uniform sampler2D GlowNear;
uniform sampler2D GlowMid;
uniform sampler2D GlowWide;
uniform sampler2D SceneDepth;
uniform sampler2D VisibleEmission;
uniform sampler2D SceneColor;
uniform int OutputEncoding;
layout(location = 0) out vec4 Color;

void main() {
    vec4 sampleGlow = texture(GlowNear, uv) * 0.25
            + texture(GlowMid, uv) * 0.40
            + texture(GlowWide, uv) * 0.35;
    vec3 glow = max(sampleGlow.rgb, vec3(0.0));
    float weight = dot(glow, vec3(0.2126, 0.7152, 0.0722));
    if (weight <= 0.00001) discard;
    float sourceDepth = sampleGlow.a / weight;
    ivec2 size = textureSize(VisibleEmission, 0);
    ivec2 pixel = clamp(ivec2(uv * vec2(size)), ivec2(0), size - ivec2(1));
    // The emitter already passed the depth test during capture. Apply the blurred
    // depth only outside its visible coverage, where the halo can cross other objects.
    vec3 emission = texelFetch(VisibleEmission, pixel, 0).rgb;
    if (!any(greaterThan(emission, vec3(0.0))) && texelFetch(SceneDepth, pixel, 0).r + 0.00002 < sourceDepth) discard;

    vec4 sceneSample = texelFetch(SceneColor, pixel, 0);
    vec3 dst = max(sceneSample.rgb, vec3(0.0));
    vec3 dstLinear = OutputEncoding == 0 ? pow(dst, vec3(2.2))
            : OutputEncoding == 1 ? dst * dst : dst;

    // 线性空间柔光发散：随场景已有亮度压缩余量，避免亮部泛白与 gamma 空间硬边光圈。
    vec3 radiance = glow * 0.32;
    vec3 headroom = 1.0 / (1.0 + 1.6 * dstLinear);
    vec3 outLinear = dstLinear + radiance * headroom;

    vec3 encoded = OutputEncoding == 0 ? pow(max(outLinear, vec3(0.0)), vec3(1.0 / 2.2))
            : OutputEncoding == 1 ? sqrt(max(outLinear, vec3(0.0))) : outLinear;
    Color = vec4(encoded, sceneSample.a);
}
