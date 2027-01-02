package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ToonHighlightHeadroomTest {

    private static final String MODERN_VERTEX = """
            void main() {
                sunVec = normalize(sunPosition);
            }
            """;

    private static final String MODERN_FRAGMENT = """
            uniform mat4 gbufferModelView;
            vec2 texCoord;
            vec2 lmCoord;
            vec3 ViewToPlayer(vec3 pos) { return pos; }
            void DoLighting(inout vec3 color, inout vec3 shadowMult, vec3 playerPos, vec3 viewPos, float lViewPos, vec3 geoNormal, vec2 lightmap, bool noSmoothLighting, bool noDirectionalShading, bool noVanillaAO, bool centerShadowBias, int subsurfaceMode, float smoothnessG, float highlightMult, float emission) {}
            void main() {
                vec3 color = vec3(1.0);
                vec3 shadowMult = vec3(1.0);
                DoLighting(color, shadowMult, vec3(0.0), vec3(0.0), 1.0, vec3(0.0, 1.0, 0.0), lmCoord, false, true, true, true, 0, 0.0, 0.0, 0.0);
            }
            """;

    @Test
    void spaAndMaterialSpecularUseHeadroomAttenuatedAddition() throws IOException {
        String surfaceLighting = readResource("/assets/mmdskin/shader/toon_surface_lighting.glsl");
        String mainBody = readResource("/assets/mmdskin/shader/toon_main_body.frag.glsl");

        assertTrue(surfaceLighting.contains("vec3 toonAddHighlight(vec3 base, vec3 addition, vec3 envelope)"),
                "Expected shared toonAddHighlight helper in toon_surface_lighting.glsl");
        assertTrue(surfaceLighting.contains("mix(base, compressed * limit, hasAddition)"),
                "Zero addition pixels must preserve exact base color without darkening");
        assertTrue(surfaceLighting.contains("surface = toonAddHighlight(surface, specularContribution, vec3(1.0));"),
                "MaterialSpecular highlight should attenuate by headroom before illumination multiply");
        assertFalse(surfaceLighting.contains("surface + MaterialSpecular * highlight"),
                "Unbounded MaterialSpecular addition must not remain in toon_surface_lighting.glsl");

        assertTrue(mainBody.contains("toonAddHighlight(finalColor, max(sphereColor, vec3(0.0)) * toonSurfaceIllumination, toonSurfaceIllumination)"),
                "SphereMode == 2 SPA highlight should use illumination-bounded headroom attenuation");
        assertTrue(mainBody.contains("mix(1.0, sphereStrength, smoothstep(0.0, 0.15, max(albedo.r, max(albedo.g, albedo.b))))"),
                "Black-albedo SPA-only materials must preserve full sphere contribution under ToonShaderSphereSuppression");
        assertFalse(mainBody.contains(": finalColor + sphereColor * toonSurfaceIllumination;"),
                "Unbounded SPA addition must not remain in toon_main_body.frag.glsl");
    }

    @Test
    void modernComplementaryLightingCapsAndRemapsBlocklight() {
        String lighting = ComplementaryToonLighting.createModern(MODERN_FRAGMENT, MODERN_VERTEX);
        assertFalse(lighting.isEmpty(), "Expected modern Complementary lighting snippet to compile from fixture");
        assertTrue(lighting.contains("lmCoord = clamp((ToonLightmap - vec2(0.03125)) * 1.06667, vec2(0.0), vec2(0.9, 1.0));"),
                "Modern Complementary DoLighting input must zero out level-0 blocklight and cap max entity blocklight at 0.9");
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = ToonHighlightHeadroomTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
