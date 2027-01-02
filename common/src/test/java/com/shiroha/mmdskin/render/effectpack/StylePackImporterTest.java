package com.shiroha.mmdskin.render.effectpack;

import com.shiroha.mmdskin.render.scene.RenderScene;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class StylePackImporterTest {
    @TempDir Path temporary;

    @Test void parsesValidStylePackWithTexturesAndResolvesThreeTiers() throws Exception {
        Path packRoot = temporary.resolve("library/zzz_pack");
        Files.createDirectories(packRoot.resolve("textures"));
        Files.write(packRoot.resolve("textures/ramp.png"), new byte[]{1, 2, 3});
        Files.write(packRoot.resolve("textures/face_sdf.png"), new byte[]{4, 5, 6});

        String json = """
                {
                  "schema_version": 1,
                  "id": "zzz-custom",
                  "name": "绝区零测试风格",
                  "author": "mmd-lite-core",
                  "version": "1.0.0",
                  "preset_family": "zzz",
                  "channel_packing": "zzz_mask",
                  "global": {
                    "toon_steps": 3,
                    "transition_softness": 0.08,
                    "shadow_tint": [0.72, 0.68, 0.90],
                    "shadow_saturation_boost": 1.28,
                    "rim": { "mode": "depth_offset", "power": 4.0, "intensity": 0.68, "color": [0.92, 0.96, 1.0], "lit_mask": 0.45 },
                    "outline": { "enabled": true, "width_px": 1.8, "albedo_mix": 0.68, "tint": [0.10, 0.08, 0.15], "hue_shift": -0.02 },
                    "tonemap": { "op": "stylized_filmic", "exposure": 1.06, "vibrance": 1.18 },
                    "ramp_texture": "textures/ramp.png"
                  },
                  "profiles": {
                    "face": {
                      "category": "face",
                      "use_sdf": true,
                      "sdf_texture": "textures/face_sdf.png",
                      "sdf_softness": 0.04,
                      "face_sphere_normal_blend": 0.85,
                      "outline_width_scale": 0.85
                    },
                    "hair": {
                      "category": "hair",
                      "specular_model": "angel_ring",
                      "angel_ring_intensity": 0.58,
                      "angel_ring_width": 0.16,
                      "angel_ring_color": [0.96, 0.98, 1.0]
                    },
                    "metal": {
                      "category": "metal",
                      "toon_steps": 4,
                      "rim_intensity_scale": 1.35
                    }
                  },
                  "bindings": [
                    { "match": { "indices": [4], "keywords": ["buckle"] }, "profile": "metal" }
                  ]
                }
                """;
        Path file = packRoot.resolve("zzz.stylepack.json");
        Files.writeString(file, json);

        FxPackLibrary.Scan scan = FxPackLibrary.scan(temporary.resolve("library"));
        assertTrue(scan.failures().isEmpty(), scan.failures().toString());
        assertEquals(1, scan.effects().size());

        FxEffect effect = scan.effects().get(0);
        assertEquals(FxEffect.Kind.STYLE_PACK, effect.kind());
        assertFalse(effect.supportsWorld());
        assertEquals("绝区零测试风格", effect.name());

        FxEffect.StylePackData data = effect.stylePack();
        assertNotNull(data);
        assertEquals("zzz", data.presetFamily());
        assertEquals(3, data.toonSteps());
        assertEquals(0.08f, data.transitionSoftness(), 1e-5f);
        assertArrayEquals(new float[]{0.72f, 0.68f, 0.90f}, data.shadowTint(), 1e-5f);
        assertEquals(1.28f, data.shadowSaturationBoost(), 1e-5f);
        assertEquals("depth_offset", data.rimMode());
        assertEquals("stylized_filmic", data.toneMapOp());
        assertEquals("textures/ramp.png", data.rampTexture());
        assertEquals("textures/face_sdf.png", data.sdfTexture());
        assertTrue(data.useSdf());
        assertEquals("angel_ring", data.hairSpecularModel());

        var face = data.resolveMaterial(0, "顔");
        assertEquals("face", face.category());
        assertTrue(face.useSdf());
        assertEquals("textures/face_sdf.png", face.sdfTexture());
        assertEquals(0.85f, face.faceSphereNormalBlend(), 1e-5f);
        assertEquals(1.8f * 0.85f, face.outlineWidthPx(), 1e-5f);

        var hair = data.resolveMaterial(1, "前髪");
        assertEquals("hair", hair.category());
        assertEquals("angel_ring", hair.hairSpecularModel());
        assertEquals(0.58f, hair.angelRingIntensity(), 1e-5f);

        var overridden = data.resolveMaterial(4, "上着");
        assertEquals("metal", overridden.category());
        assertEquals(4, overridden.toonSteps());
        assertEquals(0.68f * 1.35f, overridden.rimIntensity(), 1e-4f);
    }

    @Test void fallsBackToSafeDefaultsWhenOptionalFieldsAreOmitted() throws Exception {
        Path packRoot = temporary.resolve("library/minimal");
        Files.createDirectories(packRoot);
        Path file = packRoot.resolve("minimal.stylepack.json");
        Files.writeString(file, "{\"schema_version\": 1, \"id\": \"minimal-pack\"}");

        FxEffect effect = StylePackImporter.parse(packRoot, file, Files.readString(file), "minimal/minimal.stylepack.json");
        FxEffect.StylePackData data = effect.stylePack();
        assertNotNull(data);
        assertEquals("custom", data.presetFamily());
        assertEquals("standard_pmx", data.channelPacking());
        assertEquals(2, data.toonSteps());
        assertEquals(0.15f, data.transitionSoftness(), 1e-5f);
        assertArrayEquals(new float[]{0.80f, 0.78f, 0.88f}, data.shadowTint(), 1e-5f);
        assertEquals(1.05f, data.shadowSaturationBoost(), 1e-5f);
        assertEquals("fresnel", data.rimMode());
        assertEquals(3.5f, data.rimPower(), 1e-5f);
        assertEquals(0.35f, data.rimIntensity(), 1e-5f);
        assertTrue(data.outlineEnabled());
        assertEquals(1.4f, data.outlineWidthPx(), 1e-5f);
        assertEquals("none", data.toneMapOp());
        assertEquals(1.0f, data.exposure(), 1e-5f);
        assertEquals(1.0f, data.vibrance(), 1e-5f);
        assertNull(data.rampTexture());
        assertNull(data.sdfTexture());

        // 未声明 face profile 时，面部自动获得默认 0.72 球面法线混合及新字段安全默认值
        var face = data.resolveMaterial(0, "Face");
        assertEquals("face", face.category());
        assertEquals(0.72f, face.faceSphereNormalBlend(), 1e-5f);
        assertArrayEquals(data.outlineTint(), face.outlineTint(), 1e-5f);
        assertArrayEquals(new float[]{0.86f, 0.72f, 0.72f}, face.bangsShadowTint(), 1e-5f);
        assertEquals(5.0f, face.bangsShadowOffsetPx(), 1e-5f);
        assertEquals(0.0f, face.throughHairAlpha(), 1e-5f);
        assertEquals(0.42f, face.stockingBaseOpacity(), 1e-5f);
        assertEquals(0.62f, face.stockingEdgeBias(), 1e-5f);
        assertEquals(0.0f, face.stockingAnisoIntensity(), 1e-5f);
        assertEquals(18.0f, face.stockingAnisoPower(), 1e-5f);
        assertFalse(FxProgram.of(List.of(effect)).hasStyleBangsShadow());
        assertFalse(FxProgram.of(List.of(effect)).hasStyleThroughHair());
    }

    @Test void resolvesAnimeStyleFieldsPerCategoryOutlineThroughHairAndProgramFlags() {
        var hsrEffect = StylePackImporter.builtin("hsr");
        var zzzEffect = StylePackImporter.builtin("zzz");
        var giEffect = StylePackImporter.builtin("genshin");
        var mmdEffect = StylePackImporter.builtin("mmd");

        assertTrue(FxProgram.of(List.of(hsrEffect)).hasStyleBangsShadow());
        assertTrue(FxProgram.of(List.of(hsrEffect)).hasStyleThroughHair());
        assertFalse(FxProgram.of(List.of(mmdEffect)).hasStyleBangsShadow());
        assertFalse(FxProgram.of(List.of(mmdEffect)).hasStyleThroughHair());

        assertEquals("soft_clip", giEffect.stylePack().toneMapOp());
        assertTrue(zzzEffect.stylePack().transitionSoftness() > hsrEffect.stylePack().transitionSoftness());
        assertTrue(zzzEffect.stylePack().rimIntensity() > hsrEffect.stylePack().rimIntensity());

        for (var effect : List.of(hsrEffect, zzzEffect, giEffect)) {
            var pack = effect.stylePack();
            var face = pack.resolveMaterial(0, "Face");
            var skin = pack.resolveMaterial(1, "Skin");
            var hair = pack.resolveMaterial(2, "Hair");
            var cloth = pack.resolveMaterial(3, "Cloth");
            var stocking = pack.resolveMaterial(4, "leg_stocking");
            var iris = pack.resolveMaterial(5, "Iris");
            var eyebrow = pack.resolveMaterial(6, "Eyebrow");
            var browJp = pack.resolveMaterial(7, "眉");
            var lashJp = pack.resolveMaterial(8, "まつ毛");
            var sclera = pack.resolveMaterial(9, "Sclera");
            var whiteEye = pack.resolveMaterial(10, "白目");

            assertTrue(face.bangsShadow());
            assertFalse(hair.bangsShadow());
            assertTrue(face.bangsShadowOffsetPx() > 0.0f);
            assertEquals("auto", face.outlineMode());
            assertEquals(0, face.outlineModeCode());
            assertEquals("auto", skin.outlineMode());
            assertEquals("auto", hair.outlineMode());
            assertEquals("auto", cloth.outlineMode());
            assertEquals("auto", stocking.outlineMode());
            assertArrayEquals(face.outlineTint(), skin.outlineTint(), 1e-5f);
            assertFalse(java.util.Arrays.equals(face.outlineTint(), hair.outlineTint()));

            assertTrue(stocking.stockingBaseOpacity() > 0.0f && stocking.stockingBaseOpacity() < 1.0f);
            assertTrue(stocking.stockingEdgeBias() > 0.0f);
            assertTrue(stocking.stockingAnisoIntensity() > 0.0f);
            assertTrue(stocking.stockingAnisoPower() >= 4.0f);

            assertTrue(iris.throughHairAlpha() > 0.0f);
            assertEquals(iris.throughHairAlpha(), eyebrow.throughHairAlpha(), 1e-5f);
            assertEquals(iris.throughHairAlpha(), browJp.throughHairAlpha(), 1e-5f);
            assertEquals(iris.throughHairAlpha(), lashJp.throughHairAlpha(), 1e-5f);
            assertEquals(0.0f, sclera.throughHairAlpha(), 1e-5f);
            assertEquals(0.0f, whiteEye.throughHairAlpha(), 1e-5f);
        }
    }

    @Test void modelConfigStyleOverridesControlCategoryStockingOutlineBangsThroughHairAndEyeLit() {
        var hsr = StylePackImporter.builtin("hsr").stylePack();
        var cfg = new com.shiroha.mmdskin.config.ModelConfigData();
        cfg.materialCategoryOverrides.put("0", "stocking");
        cfg.materialCategoryOverrides.put("custom_ribbon", "neon");
        cfg.stockingPreset = "sheer_white";
        cfg.hairOutlineMode = "cool_slate";
        cfg.faceOutlineScale = 1.5f;
        cfg.bangsShadowMode = "off";
        cfg.bangsShadowOffsetScale = 1.5f;
        cfg.throughHairMode = "on";
        cfg.throughHairAlphaOverride = 0.60f;
        cfg.eyeLitScale = 1.2f;
        cfg.normalizeInPlace();

        var overriddenByIdx = hsr.resolveMaterial(0, "plain_cloth", cfg);
        assertEquals("stocking", overriddenByIdx.category());
        assertEquals(1.0f, overriddenByIdx.stockingWhiteHint(), 1e-5f);
        assertEquals(0.35f, overriddenByIdx.stockingBaseOpacity(), 1e-5f);

        var overriddenByName = hsr.resolveMaterial(9, "Custom_Ribbon", cfg);
        assertEquals("neon", overriddenByName.category());

        var hair = hsr.resolveMaterial(1, "Hair", cfg);
        assertEquals("cool_slate", hair.outlineMode());
        assertEquals(2, hair.outlineModeCode());
        assertTrue(hair.outlineEnabled());

        var face = hsr.resolveMaterial(2, "Face", cfg);
        assertFalse(face.bangsShadow());
        assertEquals(hsr.resolveMaterial(2, "Face").outlineWidthPx() * 1.5f, face.outlineWidthPx(), 1e-4f);
        assertEquals(hsr.resolveMaterial(2, "Face").bangsShadowOffsetPx() * 1.5f, face.bangsShadowOffsetPx(), 1e-4f);

        var eye = hsr.resolveMaterial(3, "Iris", cfg);
        assertEquals(0.60f, eye.throughHairAlpha(), 1e-5f);
        assertEquals(1.0f, eye.eyeAlwaysLit(), 1e-5f);

        var sclera = hsr.resolveMaterial(4, "白目", cfg);
        assertEquals(0.0f, sclera.throughHairAlpha(), 1e-5f);

        // Verify remaining stocking presets + hair outline off + face outline 0
        cfg.stockingPreset = "sheer_black_20d";
        assertEquals(-1.0f, hsr.resolveMaterial(0, "stocking", cfg).stockingWhiteHint(), 1e-5f);
        assertEquals(0.25f, hsr.resolveMaterial(0, "stocking", cfg).stockingBaseOpacity(), 1e-5f);

        cfg.stockingPreset = "medium_black_40d";
        assertEquals(0.48f, hsr.resolveMaterial(0, "stocking", cfg).stockingBaseOpacity(), 1e-5f);

        cfg.stockingPreset = "opaque_80d";
        assertEquals(0.76f, hsr.resolveMaterial(0, "stocking", cfg).stockingBaseOpacity(), 1e-5f);

        cfg.stockingPreset = "off";
        var stockingOff = hsr.resolveMaterial(0, "stocking", cfg);
        assertEquals("cloth", stockingOff.category());
        assertEquals(0.0f, stockingOff.stockingBaseOpacity(), 1e-5f);

        cfg.hairOutlineMode = "off";
        var hairOff = hsr.resolveMaterial(1, "Hair", cfg);
        assertFalse(hairOff.outlineEnabled());
        assertEquals(6, hairOff.outlineModeCode());

        cfg.faceOutlineScale = 0.0f;
        assertFalse(hsr.resolveMaterial(2, "Face", cfg).outlineEnabled());

        cfg.throughHairMode = "off";
        assertEquals(0.0f, hsr.resolveMaterial(3, "Iris", cfg).throughHairAlpha(), 1e-5f);
    }

    @Test void rejectsPathTraversalAndMissingOrUnsafeTextures() throws Exception {
        Path library = temporary.resolve("library");
        Path packRoot = library.resolve("evil");
        Files.createDirectories(packRoot);
        Files.write(temporary.resolve("secret.png"), new byte[]{9});

        String parentEscape = """
                {
                  "schema_version": 1,
                  "id": "evil-traversal",
                  "global": { "ramp_texture": "../../secret.png" }
                }
                """;
        Path file = packRoot.resolve("bad.stylepack.json");
        Files.writeString(file, parentEscape);
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, parentEscape, "evil/bad.stylepack.json"));

        String absWin = """
                {
                  "schema_version": 1,
                  "id": "evil-abs",
                  "profiles": { "face": { "category": "face", "use_sdf": true, "sdf_texture": "C:\\\\secret.png" } }
                }
                """;
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, absWin, "evil/bad.stylepack.json"));

        String badExt = """
                {
                  "schema_version": 1,
                  "id": "evil-ext",
                  "global": { "ramp_texture": "payload.exe" }
                }
                """;
        Files.write(packRoot.resolve("payload.exe"), new byte[]{1});
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, badExt, "evil/bad.stylepack.json"));

        String missingTex = """
                {
                  "schema_version": 1,
                  "id": "missing-tex",
                  "global": { "ramp_texture": "textures/not_found.png" }
                }
                """;
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, missingTex, "evil/bad.stylepack.json"));

        String badSchema = "{\"schema_version\": 2, \"id\": \"future\"}";
        assertThrows(IOException.class, () -> StylePackImporter.parse(packRoot, file, badSchema, "evil/bad.stylepack.json"));

        FxPackLibrary.Scan scan = FxPackLibrary.scan(library);
        assertTrue(scan.effects().isEmpty());
        assertEquals(1, scan.failures().size());
    }

    @Test void parsesShippedPresetFixturesAndImportsZipArchiveWithTraversalProtection() throws Exception {
        for (String fixture : List.of("zzz_urban.stylepack.json", "hsr_starrail.stylepack.json", "genshin_teyvat.stylepack.json")) {
            String src = readResource("/stylepacks/" + fixture);
            Path root = temporary.resolve("fixtures");
            Files.createDirectories(root);
            FxEffect parsed = StylePackImporter.parse(root, root.resolve(fixture), src, "fixtures/" + fixture);
            assertEquals(FxEffect.Kind.STYLE_PACK, parsed.kind());
            assertNotNull(parsed.stylePack());
            assertTrue(parsed.stylePack().profiles().containsKey("face"));
            assertTrue(parsed.stylePack().profiles().containsKey("hair"));
        }

        String hsrSrc = readResource("/stylepacks/hsr_starrail.stylepack.json");
        Path hsrRoot = temporary.resolve("fixtures-hsr");
        Files.createDirectories(hsrRoot);
        FxEffect hsrFixture = StylePackImporter.parse(hsrRoot, hsrRoot.resolve("hsr_starrail.stylepack.json"), hsrSrc, "fixtures/hsr_starrail.stylepack.json");
        FxEffect.StylePackData hsrData = hsrFixture.stylePack();
        assertNotNull(hsrData);
        assertEquals("anime_aces", hsrData.toneMapOp());
        assertEquals("depth_offset", hsrData.rimMode());
        assertEquals(1.6f, hsrData.rimDepthFresnelSoftness(), 1e-4f);
        assertEquals(0.42f, hsrData.rampCoolWarmMix(), 1e-4f);
        assertEquals(0.28f, hsrData.rimShadowIntensity(), 1e-4f);
        assertTrue(hsrData.profiles().containsKey("stocking"));
        var metalArmor = hsrData.resolveMaterial(0, "Metal_Armor");
        assertEquals("metal", metalArmor.category());
        assertNotNull(metalArmor.roughnessOverride());
        assertEquals(0.24f, metalArmor.roughnessOverride(), 1e-4f);
        assertEquals(0.20f, hsrData.resolveMaterial(1, "Coat_Cloth").softBandWeight(), 1e-4f);
        assertEquals("stocking", hsrData.resolveMaterial(2, "leg_stocking").category());
        assertEquals("skin", hsrData.resolveMaterial(3, "skin_leg").category());

        // .zip 风格包导入与跨目录 Slip 拒绝
        Path zipGood = temporary.resolve("good_style.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zipGood))) {
            out.putNextEntry(new ZipEntry("pack/hero.stylepack.json"));
            out.write(readResource("/stylepacks/zzz_urban.stylepack.json").getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        Path library = temporary.resolve("zip-lib");
        Path dest = FxPackLibrary.importPack(zipGood, library);
        FxPackLibrary.Scan scan = FxPackLibrary.scan(library);
        assertTrue(Files.isDirectory(dest));
        assertTrue(scan.failures().isEmpty());
        assertEquals(1, scan.effects().size());
        assertEquals(FxEffect.Kind.STYLE_PACK, scan.effects().get(0).kind());

        Path zipEvil = temporary.resolve("evil_slip.zip");
        try (var out = new ZipOutputStream(Files.newOutputStream(zipEvil))) {
            out.putNextEntry(new ZipEntry("../escape.stylepack.json"));
            out.write("{\"schema_version\":1,\"id\":\"slip\"}".getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        assertThrows(IOException.class, () -> FxPackLibrary.importPack(zipEvil, library));
    }

    @Test void screenModelSwitchesBuiltinsImportsExternalAndPersistsOverrides() throws Exception {
        Path library = temporary.resolve("library");
        Path config = temporary.resolve("config/effectpacks.json");
        Path inputDir = temporary.resolve("external");
        Files.createDirectories(inputDir.resolve("tex"));
        Files.write(inputDir.resolve("tex/ramp.png"), new byte[]{1, 2});
        Files.writeString(inputDir.resolve("custom.stylepack.json"), """
                {
                  "schema_version": 1,
                  "id": "ext-style",
                  "name": "外部风格包",
                  "preset_family": "genshin",
                  "global": { "ramp_texture": "tex/ramp.png", "outline": { "width_px": 2.0 } }
                }
                """);

        var settings = EffectPackSettings.load(config);
        var model = new StylePackScreenModel(library, config, settings, FxPackLibrary.scan(library), null, null);

        model.selectPreset("builtin:zzz");
        assertEquals("zzz", model.activeStyleData().presetFamily());
        var zzzMatches = model.previewMaterialMatches(List.of("顔", "前髪", "目", "皮衣_jacket", "金属装飾"));
        assertEquals("face", zzzMatches.get(0).matchedCategory());
        assertEquals("hair", zzzMatches.get(1).matchedCategory());
        assertEquals("eye", zzzMatches.get(2).matchedCategory());
        assertTrue(FxEffect.StylePackData.hasLeatherHint("皮衣_jacket"));
        assertEquals("metal", zzzMatches.get(4).matchedCategory());

        var importRes = model.importExternalPack(inputDir.resolve("custom.stylepack.json"));
        assertTrue(importRes.success(), importRes.message());
        assertEquals("外部风格包", model.activeEffect().name());

        model.setToonStepsOverride(4);
        model.setOutlineWidthScale(1.5f);
        model.setRimIntensityScale(0.8f);
        model.save();

        var reloaded = EffectPackSettings.load(config);
        assertEquals(importRes.selectedId(), reloaded.characters);
        assertEquals(4, reloaded.styleOverrides.toonSteps);
        assertEquals(1.5f, reloaded.styleOverrides.outlineWidthScale, 1e-5f);
        assertEquals(0.8f, reloaded.styleOverrides.rimIntensityScale, 1e-5f);

        FxProgram program = FxProgram.of(List.of(model.activeEffect()));
        assertTrue(program.hasStylePack());
        assertTrue(program.hasStyleRamp());
        assertFalse(program.key().isEmpty());
    }

    @Test void gameLightingIsExplicitAndBindsFaceHairAndDetails() throws Exception {
        var legacy = StylePackImporter.parse(null, Path.of("old.stylepack.json"),
                "{\"schema_version\":1,\"id\":\"old\",\"preset_family\":\"hsr\"}", "old");
        assertEquals(0, legacy.stylePack().lightingModelCode());
        assertEquals(0, StylePackImporter.builtin("mmd").stylePack().lightingModelCode());
        int code = 0;
        for (String key : List.of("genshin", "hsr", "zzz")) {
            var pack = StylePackImporter.builtin(key).stylePack();
            assertEquals(++code, pack.lightingModelCode());
            assertEquals("face", pack.resolveMaterial(0, "颜2").category());
            assertEquals("hair", pack.resolveMaterial(1, "髮+").category());
            assertEquals("cloth", pack.resolveMaterial(2, "发饰").category());
            assertEquals("metal", pack.resolveMaterial(3, "Armor").category());
            assertFalse(pack.resolveMaterial(4, "眉睫").outlineEnabled());
            assertFalse(pack.resolveMaterial(5, "Iris").outlineEnabled());
            assertEquals(0f, pack.resolveMaterial(6, "眼镜").throughHairAlpha());
            assertEquals(0f, pack.resolveMaterial(7, "眉睫").emissiveBoost());
        }
    }

    @Test void embeddedPresetsKeepGlowSeparateFromTheShadowBoundary() {
        var hsr = StylePackImporter.builtin("hsr").stylePack();
        var zzz = StylePackImporter.builtin("zzz").stylePack();
        var gi = StylePackImporter.builtin("genshin").stylePack();
        assertEquals(0.13f, hsr.skinGlow());
        assertEquals(0.065f, zzz.skinGlow());
        assertEquals(0.085f, gi.skinGlow());
        assertEquals("soft_clip", zzz.toneMapOp());
        assertTrue(hsr.resolveMaterial(0, "Skin").transitionSoftness() < gi.resolveMaterial(0, "Skin").transitionSoftness());
        assertTrue(gi.resolveMaterial(0, "Skin").transitionSoftness() < zzz.resolveMaterial(0, "Skin").transitionSoftness());
        for (var pack : List.of(hsr, zzz, gi)) {
            assertEquals(8, pack.resolveMaterial(0, "Silk L").categoryCode());
            assertNotEquals(8, pack.resolveMaterial(1, "Silk scarf").categoryCode());
            assertEquals("cloth", pack.resolveMaterial(2, "Milk pleats").category());
            assertEquals(9, pack.resolveMaterial(3, "Neon trim").categoryCode());
            assertEquals(9, pack.resolveMaterial(4, "自发光").categoryCode());
            assertTrue(pack.resolveMaterial(5, "Iris").emissiveBoost() < 0.1f);
            assertEquals(0.0f, pack.resolveMaterial(6, "Catchlight").emissiveBoost());
        }
        assertFalse(FxProgram.of(List.of(StylePackImporter.builtin("mmd"))).hasStyleGlow());
        assertTrue(FxProgram.of(List.of(StylePackImporter.builtin("zzz"))).hasStyleGlow());
    }

    @Test void runtimeResolvesBuiltinPresetsAndPerMaterialStyleOverrides() throws Exception {
        Path library = temporary.resolve("rt-lib");
        Path config = temporary.resolve("rt-cfg/effectpacks.json");
        Files.createDirectories(library);
        var runtime = new EffectPackRuntime(library, config, Runnable::run, Runnable::run);

        assertEquals(4, StylePackImporter.builtinPresets().size());
        runtime.settings().characters = "builtin:zzz";
        runtime.settings().bind(false, "EllenJoe", 2, "Hair", "builtin:hsr");
        runtime.settings().bind(false, "EllenJoe", 5, "InvisibleHelper", "");
        runtime.save();

        try (var scope = runtime.enter(RenderScene.WORLD, "EllenJoe")) {
            assertTrue(runtime.enabled());
            assertTrue(runtime.program().hasStylePack());
            assertTrue(runtime.program().hasStyleDepthRim());
            assertEquals("builtin:zzz", runtime.materialEffect(0, "顔").id());
            assertEquals("builtin:hsr", runtime.materialEffect(2, "Hair").id());
            assertNull(runtime.materialEffect(5, "InvisibleHelper"));
        }
    }

    @Test void parsesHsrPresetWithStockingAndSoftClipFields() throws Exception {
        FxEffect hsr = StylePackImporter.builtin("builtin:hsr");
        assertNotNull(hsr);
        FxEffect.StylePackData data = hsr.stylePack();
        assertNotNull(data);
        assertEquals("soft_clip", data.toneMapOp());
        assertEquals("depth_offset", data.rimMode());
        assertEquals(0.31f, data.rampCoolWarmMix(), 1e-4f);
        assertEquals(0.28f, data.rimShadowIntensity(), 1e-4f);
        assertEquals(1.15f, data.rimDepthFresnelSoftness(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial stocking = data.resolveMaterial(0, "黑丝袜_stocking");
        assertEquals("stocking", stocking.category());
        assertEquals(8, stocking.categoryCode());
        assertEquals(2.5f, stocking.stockingPower(), 1e-4f);
        assertEquals(0.0f, stocking.specularStepThreshold(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial eye = data.resolveMaterial(1, "Iris_眼瞳");
        assertEquals("eye", eye.category());
        assertEquals(0.965f, eye.eyeAlwaysLit(), 1e-4f);

        FxEffect.StylePackData.ResolvedMaterial hair = data.resolveMaterial(2, "Hair_前发");
        assertEquals("hair", hair.category());
        assertTrue(hair.hairViewFlowSpecular());
        assertFalse(hair.bangsShadow());

        assertEquals("stocking", FxEffect.StylePackData.classifyCategory("leg_tights"));
        assertEquals("skin", FxEffect.StylePackData.classifyCategory("leg_skin"));

        Path hsrLib = temporary.resolve("hsr_lib/hsr_pack");
        Files.createDirectories(hsrLib);
        Files.writeString(hsrLib.resolve("hsr_custom.stylepack.json"), """
                {
                  "schema_version": 1,
                  "id": "hsr-test",
                  "name": "HSR 深度特性测试",
                  "global": {
                    "ramp_cool_warm_mix": 0.42,
                    "rim_shadow_intensity": 0.28,
                    "rim_depth_fresnel_softness": 0.55,
                    "rim": { "mode": "depth_offset" },
                    "tonemap": { "op": "anime_aces" }
                  },
                  "profiles": {
                    "stocking": {
                      "category": "stocking",
                      "stocking_power": 2.6,
                      "specular_step_threshold": 0.60,
                      "soft_band_weight": 0.25
                    }
                  }
                }
                """);
        FxPackLibrary.Scan scan = FxPackLibrary.scan(temporary.resolve("hsr_lib"));
        assertTrue(scan.failures().isEmpty(), scan.failures().toString());
        FxEffect loaded = scan.effects().get(0);
        assertEquals("anime_aces", loaded.stylePack().toneMapOp());
        FxEffect.StylePackData.ResolvedMaterial customStocking = loaded.stylePack().resolveMaterial(0, "leg_stocking");
        assertEquals("stocking", customStocking.category());
        assertEquals(2.6f, customStocking.stockingPower(), 1e-4f);
        assertEquals(0.25f, customStocking.softBandWeight(), 1e-4f);
    }

    private static String readResource(String path) throws IOException {
        try (InputStream stream = StylePackImporterTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing classpath resource: " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
