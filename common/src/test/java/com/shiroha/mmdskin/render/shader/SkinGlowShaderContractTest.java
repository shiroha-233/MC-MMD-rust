package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SkinGlowShaderContractTest {

    @Test
    void skinGlowUsesCameraFacingResponseAndLinearMultiScaleComposite() throws IOException {
        String mainBody = readResource("/assets/mmdskin/shader/toon_main_body.frag.glsl");
        String composite = readResource("/assets/mmdskin/shader/skin_glow_composite.frag.glsl");

        assertTrue(mainBody.contains("uniform mat4 ProjMat;"),
                "Expected ProjMat declaration for orthographic-safe view direction");
        assertTrue(mainBody.contains("vec3 toonViewDirection(vec3 pos)")
                        && mainBody.contains("float toonSkinFacing(vec3 n, vec3 pos)"),
                "Expected shared view direction and facing helpers in toon_main_body.frag.glsl");
        assertTrue(mainBody.contains("float facingGlow = mix(0.12, 1.0, pow(ndotv, 1.4));"),
                "SkinGlowCapture should modulate halo emission by camera-facing angle while retaining whole-body base");
        assertTrue(mainBody.contains("float bodyFacing = mix(0.60, 1.0, smoothstep(0.05, 0.95, ndotv));"),
                "Main pass skin glow should apply gentle whole-body + facing modulation");
        assertTrue(mainBody.contains("vec3 softHeadroom = 1.0 / (1.0 + 1.8 * linearColor);"),
                "Main pass skin glow should compress headroom to prevent white blowout");

        assertTrue(composite.contains("uniform sampler2D GlowNear;")
                        && composite.contains("uniform sampler2D GlowMid;")
                        && composite.contains("uniform sampler2D GlowWide;")
                        && composite.contains("uniform sampler2D SceneColor;"),
                "Composite shader should combine multi-scale glow pyramid and SceneColor");
        assertTrue(composite.contains("vec3 dstLinear = OutputEncoding == 0 ? pow(dst, vec3(2.2))")
                        && composite.contains("vec3 headroom = 1.0 / (1.0 + 1.6 * dstLinear);"),
                "Composite shader should decode destination to linear space and attenuate by headroom");
        assertFalse(composite.contains("encodedGlow * 0.75"),
                "Old gamma-space additive composite output must not remain");
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = SkinGlowShaderContractTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
