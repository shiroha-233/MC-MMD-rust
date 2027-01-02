package com.shiroha.mmdskin.render.shader;

import com.shiroha.mmdskin.render.effectpack.FxProgram;
import com.shiroha.mmdskin.render.effectpack.FxShaderSource;
import com.shiroha.mmdskin.render.effectpack.StylePackImporter;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StylePackShaderContractTest {

    @Test
    void stylePackShaderPipelineCoversDualDiffuseGgxQuadraticOutlineDepthRimEyeAndAngelRing() throws IOException {
        String fxStyle = readResource("/assets/mmdskin/shader/fx_stylepack.glsl");
        String mainFrag = readResource("/assets/mmdskin/shader/toon_main_body.frag.glsl");
        String outlineVert = readResource("/assets/mmdskin/shader/toon_outline_body.vert.glsl");
        String outlineFrag = readResource("/assets/mmdskin/shader/toon_outline_body.frag.glsl");

        // 软硬结合双层漫反射 + 解析/贴图 SDF
        assertTrue(fxStyle.contains("float hardCut = smoothstep("));
        assertTrue(fxStyle.contains("float softVolume = smoothstep("));
        assertTrue(fxStyle.contains("float underChinCrease = smoothstep("));
        assertTrue(fxStyle.contains("float analyticSdf ="));

        // 局部 GGX 微表面高光（金属 + 皮衣材质）
        assertTrue(fxStyle.contains("vec3 mmdFxStyleGgxSpecular("));
        assertTrue(fxStyle.contains("bool leatherHint = FxStyleMaterialParams.w > 0.5;"));

        // 屏幕空间深度差边缘光 + Fresnel 回退 + HSR RimShadow & 柔和度协同
        assertTrue(fxStyle.contains("uniform sampler2D FxStyleDepthTex;"));
        assertTrue(fxStyle.contains("float mmdFxStyleSampleDepthRim("));
        assertTrue(fxStyle.contains("if (depthOffsetMode && FxStyleDepthInfo.x > 0.5)"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleShadowWarm;"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleRimShadow;"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleHsrParams;"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleHsrFlags;"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleStockingDark;"));
        assertTrue(fxStyle.contains("uniform vec4 FxStyleStockingSheer;"));
        assertTrue(fxStyle.contains("float rimShadowBand ="));
        assertTrue(fxStyle.contains("rimBand *= pow(max(fresnel, 0.001), clamp(FxStyleHsrParams.x, 0.0, 8.0));"));

        // HSR 丝袜 NoV 透肉、阶梯高光、眼部提亮、头发流动高光与 AnimeAces
        assertTrue(fxStyle.contains("vec3 darkEdge = surface * FxStyleStockingDark.rgb;"));
        assertTrue(fxStyle.contains("float steppedSpec = smoothstep("));
        assertTrue(fxStyle.contains("FxStyleHsrFlags.y > 0.01"));
        assertTrue(fxStyle.contains("FxStyleHsrFlags.x > 0.5"));
        assertTrue(fxStyle.contains("else if (op == 4)"));
        assertTrue(fxStyle.contains("2.80 * linearColor + 0.40"));
        assertTrue(fxStyle.contains("2.10 * linearColor + 0.50"));

        // 眼部上睫毛冷阴 + 虹膜底部反光；视角绑定头发天使环
        assertTrue(fxStyle.contains("upperEyelashMask"));
        assertTrue(fxStyle.contains("lowerIrisMask"));
        assertTrue(fxStyle.contains("vec3 viewRingAxis = normalize(mix("));

        // 二次方彩色描边 C_outline = C_base^2 * k_tint + 顶点变宽 EdgeScale
        assertTrue(fxStyle.contains("vec3 quadBase = safeBase * safeBase;"));
        assertTrue(fxStyle.contains("vec3 quadraticOutline = clamp(quadBase * kTint,"));
        assertTrue(outlineVert.contains("layout(location = 3) in float EdgeScale;"));
        assertTrue(outlineVert.contains("expansion *= mmdFxStyleOutlineWidthScale() * clamp(EdgeScale, 0.0, 4.0);"));
        assertTrue(outlineFrag.contains("mmdFxStyleOutlineColor("));
        assertTrue(outlineFrag.contains("mmdFxStyleToneMap("));

        // 主片段着色器插槽注入与禁用桩回退校验
        assertTrue(mainFrag.contains("/* MMD_FX_STYLEPACK */"));
        assertTrue(mainFrag.contains("mmdFxStyleLight("));
        assertTrue(mainFrag.contains("mmdFxStyleToneMap("));

        FxProgram disabledProgram = FxProgram.EMPTY;
        String disabledMain = ToonShaderBase.outputSource(FxShaderSource.apply(mainFrag, disabledProgram), ToonOutputProfile.vanilla());
        assertFalse(disabledMain.contains("/* MMD_FX_STYLEPACK */"));
        assertFalse(disabledMain.contains("FxStyleDepthTex"));

        FxProgram zzzProgram = FxProgram.of(List.of(StylePackImporter.builtin("builtin:zzz")));
        assertTrue(zzzProgram.hasStylePack());
        assertTrue(zzzProgram.hasStyleDepthRim());

        FxProgram hsrProgram = FxProgram.of(List.of(StylePackImporter.builtin("builtin:hsr")));
        assertTrue(hsrProgram.hasStylePack());
        assertTrue(hsrProgram.hasStyleDepthRim());
        String appliedHsrMain = FxShaderSource.apply(mainFrag, hsrProgram);
        assertTrue(appliedHsrMain.contains("FxStyleRimShadow"));
        assertTrue(appliedHsrMain.contains("FxStyleStockingDark"));

        String appliedMain = FxShaderSource.apply(mainFrag, zzzProgram);
        assertTrue(appliedMain.contains("#define MMD_FX_STYLEPACK"));
        assertTrue(appliedMain.contains("mmdFxStyleGgxSpecular"));

        String appliedOutlineFrag = FxShaderSource.applyOutline(outlineFrag, zzzProgram);
        assertTrue(appliedOutlineFrag.contains("#define MMD_FX_STYLEPACK_OUTLINE"));
        int guardStart = appliedOutlineFrag.indexOf("#ifndef MMD_FX_STYLEPACK_OUTLINE");
        int depthDecl = appliedOutlineFrag.indexOf("uniform sampler2D FxStyleDepthTex;");
        int guardEnd = appliedOutlineFrag.indexOf("#endif", guardStart);
        assertTrue(guardStart >= 0 && depthDecl > guardStart && guardEnd > depthDecl,
                "Depth sampler must remain guarded out of outline fragment shader");

        String appliedOutlineVert = FxShaderSource.applyOutlineVertex(outlineVert, zzzProgram);
        assertTrue(appliedOutlineVert.contains("uniform vec4 FxStyleOutlineParams;"));
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = StylePackShaderContractTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
