package com.shiroha.mmdskin.asset.catalog;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ModelCatalogEntryGltfTest {
    @Test
    void scansGlbAndGltfWithExpectedPriorityAndFormatDescriptions(@TempDir Path root) throws Exception {
        // 1. 仅含 .glb（多个时优先选择 model.glb）
        Path charGlb = Files.createDirectories(root.resolve("char_glb"));
        Files.writeString(charGlb.resolve("alpha.glb"), "glb1");
        Files.writeString(charGlb.resolve("model.glb"), "glb2");

        // 2. 仅含 .gltf
        Path charGltf = Files.createDirectories(root.resolve("char_gltf"));
        Files.writeString(charGltf.resolve("rigged.gltf"), "{}");

        // 3. .vrm 优先于 .glb / .gltf
        Path charVrmWins = Files.createDirectories(root.resolve("char_vrm_wins"));
        Files.writeString(charVrmWins.resolve("avatar.vrm"), "vrm");
        Files.writeString(charVrmWins.resolve("model.glb"), "glb");

        // 4. .pmx 优先于 .glb
        Path charPmxWins = Files.createDirectories(root.resolve("char_pmx_wins"));
        Files.writeString(charPmxWins.resolve("model.pmx"), "pmx");
        Files.writeString(charPmxWins.resolve("model.glb"), "glb");

        ModelCatalogEntry glbEntry = ModelCatalogEntry.scanModelFolder(charGlb.toFile());
        assertNotNull(glbEntry);
        assertTrue(glbEntry.isGLTF());
        assertFalse(glbEntry.isVRM());
        assertFalse(glbEntry.isPMD());
        assertEquals("model.glb", glbEntry.getModelFileName());
        assertEquals("GLB", glbEntry.getFormatDescription());

        ModelCatalogEntry gltfEntry = ModelCatalogEntry.scanModelFolder(charGltf.toFile());
        assertNotNull(gltfEntry);
        assertTrue(gltfEntry.isGLTF());
        assertEquals("rigged.gltf", gltfEntry.getModelFileName());
        assertEquals("GLTF", gltfEntry.getFormatDescription());

        ModelCatalogEntry vrmEntry = ModelCatalogEntry.scanModelFolder(charVrmWins.toFile());
        assertNotNull(vrmEntry);
        assertTrue(vrmEntry.isVRM());
        assertFalse(vrmEntry.isGLTF());
        assertEquals("VRM", vrmEntry.getFormatDescription());

        ModelCatalogEntry pmxEntry = ModelCatalogEntry.scanModelFolder(charPmxWins.toFile());
        assertNotNull(pmxEntry);
        assertFalse(pmxEntry.isGLTF());
        assertFalse(pmxEntry.isVRM());
        assertEquals("PMX", pmxEntry.getFormatDescription());
    }
}
