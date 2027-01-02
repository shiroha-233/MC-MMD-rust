package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.util.AssetsUtil;

/** 无效果的变体不声明额外 sampler，不占用原有光影包的纹理预算。 */
public final class FxShaderSource {
    public static final String DISABLED = """
            bool mmdFxRayEnabled() { return false; }
            float mmdFxAlpha(float a, float materialAlpha, vec2 uv) { return a; }
            vec3 mmdFxAlbedo(vec3 a, vec2 uv) { return a; }
            vec3 mmdFxNormal(vec3 n, vec3 p, vec2 uv) { return n; }
            vec3 mmdFxMaterialLight(vec3 lit, vec3 a, vec3 n, vec3 p, vec3 l, vec2 uv, vec3 e) { return lit; }
            vec3 mmdFxGlass(vec3 lit, vec3 a, vec3 n, vec3 p, vec2 uv, float alpha) { return lit; }
            """;
    public static final String STYLEPACK_DISABLED = """
            bool mmdFxStyleEnabled() { return false; }
            vec3 mmdFxStyleLight(vec3 lit, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir, vec2 uv, vec3 illumination, float shadowMask, vec3 baseNormal, float eyeIrisCue) { return lit; }
            vec3 mmdFxStyleLight(vec3 lit, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir, vec2 uv, vec3 illumination, float shadowMask, vec3 baseNormal) { return lit; }
            vec3 mmdFxStyleToneMap(vec3 color) { return color; }
            vec3 mmdFxStyleOutlineColor(vec3 baseOutline, vec3 albedo, vec3 normal, vec3 viewPos, vec3 lightDir) { return baseOutline; }
            bool mmdFxStyleOutlineEnabled() { return true; }
            """;
    public static final String STYLEPACK_VERT_DISABLED = """
            float mmdFxStyleOutlineWidthScale() { return 1.0; }
            """;

    public static String material(FxEffect effect) {
        return effect != null && effect.kind() == FxEffect.Kind.RAY_MATERIAL
                ? "#define MMD_FX_RAY\n" + (FxProgram.isGlass(effect) ? "#define MMD_FX_GLASS\n" : "")
                    + AssetsUtil.getAssetsAsString("shader/fx_material.glsl") : DISABLED;
    }

    public static String stylePack(FxProgram program) {
        return program != null && program.hasStylePack()
                ? "#define MMD_FX_STYLEPACK\n" + AssetsUtil.getAssetsAsString("shader/fx_stylepack.glsl")
                : STYLEPACK_DISABLED;
    }

    public static String stylePackOutlineVert(FxProgram program) {
        return program != null && program.hasStylePack() ? """
                uniform bool FxStyleEnabled;
                uniform vec4 FxStyleOutlineParams;
                float mmdFxStyleOutlineWidthScale() {
                    if (!FxStyleEnabled) return 1.0;
                    if (FxStyleOutlineParams.x < 0.5) return 0.0;
                    return clamp(FxStyleOutlineParams.y / 1.4, 0.0, 4.0);
                }
                """ : STYLEPACK_VERT_DISABLED;
    }

    public static String apply(String body, FxProgram program) {
        if (program.enabled()) body = body.replace("#version 330 core", "#version 330 core\n#define MMD_FX_COMBINED");
        String material = program.hasRay() ? "#define MMD_FX_RAY\n" + (program.hasGlass() ? "#define MMD_FX_GLASS\n" : "")
                + AssetsUtil.getAssetsAsString("shader/fx_material.glsl") : DISABLED;
        return body.replace("/* MMD_FX_MATERIAL */", material)
                .replace("/* MMD_FX_STYLEPACK */", stylePack(program))
                .replace("/* MMD_FX_COLOR */", program.colorFunction());
    }

    public static String applyOutline(String body, FxProgram program) {
        if (program != null && program.hasStylePack()) {
            body = body.replace("#version 330 core", "#version 330 core\n#define MMD_FX_STYLEPACK_OUTLINE");
        }
        return body.replace("/* MMD_FX_STYLEPACK */", stylePack(program));
    }

    public static String applyOutlineVertex(String body, FxProgram program) {
        return body.replace("/* MMD_FX_STYLEPACK_VERT */", stylePackOutlineVert(program));
    }

    private FxShaderSource() { }
}
