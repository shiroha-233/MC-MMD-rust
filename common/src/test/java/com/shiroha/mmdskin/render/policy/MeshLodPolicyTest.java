package com.shiroha.mmdskin.render.policy;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MeshLodPolicyTest {

    @Test
    void skipsLodAtOrBelow15000Vertices() {
        var atThreshold = MeshLodPolicy.resolveForVertices(3, 15_000, 4.0, true, false, false, false, true);
        assertEquals(0, atThreshold.mainLod());
        assertEquals(0, atThreshold.outlineLod());
        assertFalse(atThreshold.skipOutline());
        assertTrue(atThreshold.allowSplitOutline());
        assertTrue(atThreshold.allowOutlineSupersampling());

        // 15,000 顶点及以下即便是远景也保持 LOD0
        var farAtThreshold = MeshLodPolicy.resolveForVertices(3, 15_000, 20.0 * 20.0, false, false, false, false, true);
        assertEquals(0, farAtThreshold.mainLod());
        assertTrue(farAtThreshold.skipOutline());
    }

    @Test
    void enablesLodAbove15000VerticesWithQualityNearAndFastShadowDistance() {
        int verts = 50_000;

        // 15,001 顶点即启用 LOD
        var justAbove = MeshLodPolicy.resolveForVertices(3, 15_001, 4.0, true, false, false, false, false);
        assertEquals(0, justAbove.mainLod());
        assertEquals(1, justAbove.outlineLod());

        // 阴影通道直接用最低面数 LOD2 且跳过描边
        var shadow = MeshLodPolicy.resolveForVertices(3, verts, 4.0, true, false, false, true, false);
        assertEquals(2, shadow.mainLod());
        assertTrue(shadow.skipOutline());
        assertFalse(shadow.allowOutlineSupersampling());

        // 第一人称保持 LOD0，光影下对高模禁用描边超采样
        var fpShader = MeshLodPolicy.resolveForVertices(3, verts, 0.0, true, true, false, false, true);
        assertEquals(0, fpShader.mainLod());
        assertFalse(fpShader.allowOutlineSupersampling());

        // 近景：主模保持压缩后 LOD0（保证最高画质），描边降 LOD1，光影下关闭超采样与双遍拆分
        var localVanilla = MeshLodPolicy.resolveForVertices(3, verts, 0.0, true, false, false, false, false);
        assertEquals(0, localVanilla.mainLod());
        assertEquals(1, localVanilla.outlineLod());
        assertFalse(localVanilla.allowSplitOutline());
        assertTrue(localVanilla.allowOutlineSupersampling());

        var localShader = MeshLodPolicy.resolveForVertices(3, verts, 0.0, true, false, false, false, true);
        assertEquals(0, localShader.mainLod());
        assertEquals(1, localShader.outlineLod());
        assertFalse(localShader.allowSplitOutline());
        assertFalse(localShader.allowOutlineSupersampling());

        // 中距离（10 格）：主模 LOD1，描边在光影下 LOD2
        var medShader = MeshLodPolicy.resolveForVertices(3, verts, 100.0, false, false, false, false, true);
        assertEquals(1, medShader.mainLod());
        assertEquals(2, medShader.outlineLod());
        assertFalse(medShader.skipOutline());

        // 光影下 17 格跳过描边
        var skipShader = MeshLodPolicy.resolveForVertices(3, verts, 289.0, false, false, false, false, true);
        assertTrue(skipShader.skipOutline());

        // 远景（25 格）：主模 LOD2，跳过描边
        var far = MeshLodPolicy.resolveForVertices(3, verts, 625.0, false, false, false, false, false);
        assertEquals(2, far.mainLod());
        assertTrue(far.skipOutline());

        // 描边 LOD 不得低于（更精细于）主通道 LOD
        for (var d : new MeshLodPolicy.Decision[]{
                justAbove, shadow, fpShader, localVanilla, localShader, medShader, skipShader, far}) {
            assertTrue(d.outlineLod() >= d.mainLod());
        }
    }

    @Test
    void offPropertyForcesLod0ForCloseInspection() {
        System.setProperty("mmdskin.meshLodMode", "off");
        try {
            var forced = MeshLodPolicy.resolveForVertices(3, 80_000, 4.0, true, false, false, false, true);
            assertEquals(0, forced.mainLod());
            assertEquals(0, forced.outlineLod());
            assertTrue(forced.allowSplitOutline());
            assertTrue(forced.allowOutlineSupersampling());
        } finally {
            System.clearProperty("mmdskin.meshLodMode");
        }
    }
}
