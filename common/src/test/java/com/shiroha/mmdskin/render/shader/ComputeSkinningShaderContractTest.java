package com.shiroha.mmdskin.render.shader;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ComputeSkinningShaderContractTest {

    @Test
    void usesSparseCsrMorphAndOptionalActiveVertexSubsetDispatch() throws IOException {
        String source = readResource("/assets/mmdskin/shader/compute_skinning.comp.glsl");

        assertTrue(source.contains("layout(std430, binding = 5) readonly buffer MorphOffsets")
                && source.contains("uint morphOffsets[];"),
                "Vertex morph offsets should use uint CSR layout");
        assertTrue(source.contains("layout(std430, binding = 10) readonly buffer UvMorphOffsets")
                && source.contains("uint uvMorphOffsets[];"),
                "UV morph offsets should use uint CSR layout");
        assertTrue(source.contains("uintBitsToFloat(morphOffsets[base + 1u])")
                && source.contains("uintBitsToFloat(uvMorphOffsets[base + 1u])"),
                "CSR float deltas must decode via uintBitsToFloat");
        assertTrue(source.contains("layout(std430, binding = 13) readonly buffer ActiveVertexIndices")
                && source.contains("uniform int ActiveVertexCount;"),
                "Expected optional active-vertex SSBO binding 13 and ActiveVertexCount uniform");
        assertTrue(source.contains("if (ActiveVertexCount > 0)")
                && source.contains("vid = activeVertexIndices[tid];")
                && source.contains("if (vid >= uint(VertexCount)) return;"),
                "Active vertex dispatch must guard both tid and vid bounds");
        assertFalse(source.contains("m < 128") || source.contains("m < 32"),
                "Old dense morph count limits (128 / 32) must not remain");
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = ComputeSkinningShaderContractTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
