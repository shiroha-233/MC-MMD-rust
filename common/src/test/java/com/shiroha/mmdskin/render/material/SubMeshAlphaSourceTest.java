package com.shiroha.mmdskin.render.material;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SubMeshAlphaSourceTest {

    private static ByteBuffer submeshes(int count, int matId, float alpha, boolean visible) {
        ByteBuffer buf = ByteBuffer.allocateDirect(count * 20).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < count; i++) {
            buf.putInt(matId);
            buf.putInt(0);
            buf.putInt(30);
            buf.putFloat(alpha);
            buf.put((byte) (visible ? 1 : 0));
            buf.put((byte) 0);
            buf.put((byte) 0);
            buf.put((byte) 0);
        }
        buf.flip();
        return buf;
    }

    @Test
    void skipsAlphaPassWhenAllVisibleMaterialsAreSolidRgb() {
        ModelMaterial solid = new ModelMaterial();
        solid.hasAlpha = false;
        solid.hasTranslucentPixels = false;
        ModelMaterial[] mats = { solid };
        var cache = new DrawMaterialCache(mats, null, (id, base) -> base, id -> 1);

        assertFalse(SubMeshDrawHelper.hasAnyAlphaSource(submeshes(1, 0, 1.0f, true), 1, mats, cache));
    }

    @Test
    void enablesAlphaPassForTranslucentAlphaOrTextureAlpha() {
        ModelMaterial solid = new ModelMaterial();
        ModelMaterial alphaTex = new ModelMaterial();
        alphaTex.hasAlpha = true;
        ModelMaterial[] mats = { solid, alphaTex };

        var cache1 = new DrawMaterialCache(mats, null, (id, base) -> base, id -> 1);
        assertTrue(SubMeshDrawHelper.hasAnyAlphaSource(submeshes(1, 1, 1.0f, true), 1, mats, cache1));

        var cache2 = new DrawMaterialCache(mats, null, (id, base) -> 0.5f, id -> 1);
        assertTrue(SubMeshDrawHelper.hasAnyAlphaSource(submeshes(1, 0, 1.0f, true), 1, mats, cache2));

        // 不可见材质不触发透明通道
        var cache3 = new DrawMaterialCache(mats, null, (id, base) -> base, id -> 1);
        assertFalse(SubMeshDrawHelper.hasAnyAlphaSource(submeshes(1, 1, 1.0f, false), 1, mats, cache3));
    }
}
