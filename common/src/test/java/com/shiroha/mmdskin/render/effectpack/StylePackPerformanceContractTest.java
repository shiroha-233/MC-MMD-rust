package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.render.material.ModelMaterial;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.scene.RenderScene;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class StylePackPerformanceContractTest {
    @TempDir Path temp;

    @Test
    void resolvedMaterialSameStyleValuesComparesByContentNotArrayIdentity() {
        FxEffect.StylePackData zzz = StylePackImporter.builtin("builtin:zzz").stylePack();
        FxEffect.StylePackData.ResolvedMaterial a = zzz.resolveMaterial(0, "Skin");
        FxEffect.StylePackData.ResolvedMaterial b = zzz.resolveMaterial(1, "Body_Skin");
        FxEffect.StylePackData.ResolvedMaterial c = zzz.resolveMaterial(2, "Hair");

        assertNotSame(a, b);
        assertTrue(a.sameStyleValues(b));
        assertTrue(a.sameStyleValues(a));
        assertFalse(a.sameStyleValues(null));
        assertFalse(a.sameStyleValues(c));

        FxEffect.StylePackData.ResolvedMaterial diffTint = new FxEffect.StylePackData.ResolvedMaterial(
                a.category(), a.toonSteps(), a.transitionSoftness(),
                new float[]{0.1f, 0.2f, 0.3f}, a.shadowSaturationBoost(),
                a.rimMode(), a.rimPower(), a.rimIntensity(), a.rimColor(), a.rimLitMask(),
                a.outlineEnabled(), a.outlineWidthPx(), a.outlineAlbedoMix(), a.outlineTint(), a.outlineHueShift(),
                a.toneMapOp(), a.exposure(), a.vibrance(), a.faceSphereNormalBlend(), a.useSdf(), a.sdfSoftness(),
                a.hairSpecularModel(), a.angelRingIntensity(), a.angelRingWidth(), a.angelRingColor(),
                a.emissiveBoost(), a.skinSssIntensity(), a.metallicBoost(), a.rampTexture(), a.rampRow(),
                a.sdfTexture(), a.bangsShadow(), a.shadowWarmTint(), a.rampCoolWarmMix(),
                a.rimDepthFresnelSoftness(), a.rimShadowIntensity(), a.rimShadowPower(), a.rimShadowColor(),
                a.softBandWeight(), a.roughnessOverride(), a.specularStepThreshold(), a.specularStepRoughness(),
                a.hairViewFlowSpecular(), a.eyeAlwaysLit(), a.stockingDarkTint(), a.stockingSheerTint(),
                a.stockingPower(), a.bangsShadowTint(), a.bangsShadowOffsetPx(), a.throughHairAlpha(),
                a.stockingBaseOpacity(), a.stockingEdgeBias(), a.stockingAnisoIntensity(), a.stockingAnisoPower(),
                a.outlineMode(), a.stockingWhiteHint());
        assertFalse(a.sameStyleValues(diffTint));
    }

    @Test
    void willRequireToonAndPaperDollKeyTrackStylePackAndCelLook() throws Exception {
        Path config = temp.resolve("effectpacks.json");
        EffectPackRuntime runtime = new EffectPackRuntime(temp.resolve("lib"), config, Runnable::run, Runnable::run);
        EffectPackSettings s = runtime.settings();

        assertFalse(runtime.willRequireToon(RenderScene.WORLD, "hero"));
        assertFalse(runtime.willRequireToon(RenderScene.PAPERDOLL, "hero"));
        Object baseKey = runtime.paperDollCacheKey("hero");

        s.characters = "builtin:zzz";
        assertTrue(runtime.willRequireToon(RenderScene.WORLD, "hero"));
        assertTrue(runtime.willRequireToon(RenderScene.PAPERDOLL, "hero"));
        assertFalse(runtime.willRequireToon(RenderScene.HELD_ITEM, "hero"));
        Object zzzKey = runtime.paperDollCacheKey("hero");
        assertNotEquals(baseKey, zzzKey);
        assertEquals(zzzKey, runtime.paperDollCacheKey("hero"));

        s.styleOverrides.outlineWidthScale = 0.0f;
        assertNotEquals(zzzKey, runtime.paperDollCacheKey("hero"));
        try (var scope = runtime.enter(RenderScene.WORLD, "hero")) {
            assertFalse(runtime.needsStyleOutline());
        }
        s.styleOverrides.outlineWidthScale = 1.0f;
        try (var scope = runtime.enter(RenderScene.WORLD, "hero")) {
            assertTrue(runtime.needsStyleOutline());
        }

        s.characters = "";
        s.characterCel = CelLook.of("warm");
        assertTrue(runtime.willRequireToon(RenderScene.PAPERDOLL, "hero"));
        Object celKey = runtime.paperDollCacheKey("hero");
        assertNotEquals(zzzKey, celKey);

        s.setCelDaylight(true);
        assertTrue(runtime.willRequireToon(RenderScene.PAPERDOLL, "hero"));
        assertNotEquals(celKey, runtime.paperDollCacheKey("hero"));
    }

    @Test
    void peekConfigReturnsDefaultSafelyWithoutMutatingCopyIsolation() {
        var peeked = ModelConfigManager.peekConfig("");
        assertNotNull(peeked);
        var copy = ModelConfigManager.getConfig("");
        copy.modelScale = 1.75f;
        assertEquals(1.0f, peeked.modelScale);
        assertSame(peeked, ModelConfigManager.peekConfig(null));
    }

    @Test
    void subMeshPreScansIgnoreHiddenOrZeroAlphaMaterials() throws Exception {
        Path config = temp.resolve("effectpacks.json");
        EffectPackRuntime runtime = new EffectPackRuntime(temp.resolve("lib"), config, Runnable::run, Runnable::run);
        runtime.settings().characters = "builtin:zzz";

        ModelMaterial cloth = mat("Cloth");
        ModelMaterial skin = mat("Skin");
        ModelMaterial hair = mat("Hair");
        ModelMaterial eye = mat("Eye");
        ModelMaterial[] mats = {cloth, skin, hair, eye};

        ByteBuffer buf = ByteBuffer.allocateDirect(4 * 20).order(ByteOrder.nativeOrder());
        putSubMesh(buf, 0, 0, 0, 3, 1.0f, true);
        putSubMesh(buf, 1, 1, 3, 3, 1.0f, false); // hidden
        putSubMesh(buf, 2, 2, 6, 3, 0.0f, true);  // zero alpha
        putSubMesh(buf, 3, 3, 9, 3, 1.0f, true);  // eye (through hair)

        var field = EffectPackRuntime.class.getDeclaredField("instance");
        field.setAccessible(true);
        Object previous = field.get(null);
        field.set(null, runtime);
        try (var scope = runtime.enter(RenderScene.WORLD, "hero")) {
            assertFalse(SubMeshDrawHelper.hasAnySkinOrNeonGlow(buf, 4, mats, (id, a) -> a, null));
            assertFalse(SubMeshDrawHelper.hasAnyStyleHair(buf, 4, mats, (id, a) -> a, null));
            assertTrue(SubMeshDrawHelper.hasAnyStyleThroughHair(buf, 4, mats, (id, a) -> a, null));

            // Make skin and hair visible with alpha 1
            putSubMesh(buf, 1, 1, 3, 3, 1.0f, true);
            putSubMesh(buf, 2, 2, 6, 3, 1.0f, true);
            assertTrue(SubMeshDrawHelper.hasAnySkinOrNeonGlow(buf, 4, mats, (id, a) -> a, null));
            assertTrue(SubMeshDrawHelper.hasAnyStyleHair(buf, 4, mats, (id, a) -> a, null));
        } finally {
            field.set(null, previous);
        }
    }

    private static ModelMaterial mat(String name) {
        ModelMaterial m = new ModelMaterial();
        m.name = name;
        return m;
    }

    private static void putSubMesh(ByteBuffer buf, int slot, int materialId, int begin, int count, float alpha, boolean visible) {
        int base = slot * 20;
        buf.putInt(base, materialId);
        buf.putInt(base + 4, begin);
        buf.putInt(base + 8, count);
        buf.putFloat(base + 12, alpha);
        buf.put(base + 16, (byte) (visible ? 1 : 0));
        buf.put(base + 17, (byte) 0);
    }
}
