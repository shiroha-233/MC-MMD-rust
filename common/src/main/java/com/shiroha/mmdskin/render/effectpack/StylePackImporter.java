package com.shiroha.mmdskin.render.effectpack;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** 沙箱化的声明式风格包 (.stylepack.json, schema_version == 1) 导入器，与 mmd-lite-core 同构。 */
public final class StylePackImporter {
    public static final int SCHEMA_VERSION = 1;
    private static final long MAX_SINGLE_TEX_BYTES = 32L * 1024 * 1024;
    private static final int MAX_PROFILES = 64;
    private static final int MAX_BINDINGS = 256;
    private static final Set<String> ALLOWED_TEX_EXTS = Set.of("png", "tga", "bmp", "jpg", "jpeg");
    private static final Set<String> PRESET_FAMILIES = Set.of("zzz", "hsr", "genshin", "mmd_classic", "pbr_anime", "custom");
    private static final Set<String> CHANNEL_PACKINGS = Set.of("standard_pmx", "hsr_ilm", "zzz_mask", "genshin_ilm");
    private static final Set<String> CATEGORIES = Set.of("face", "eye", "hair", "skin", "cloth", "metal", "stocking", "neon", "transparent", "default");
    private static final Set<String> RIM_MODES = Set.of("fresnel", "depth_offset");
    private static final Set<String> SPECULAR_MODELS = Set.of("none", "angel_ring", "kajiya_kay");
    private static final Set<String> TONEMAP_OPS = Set.of("none", "aces", "agx", "stylized_filmic", "anime_aces", "soft_clip");
    private static final Set<String> LIGHTING_MODELS = Set.of("classic", "genshin_ramp", "hsr_ramp", "zzz_studio");
    private static final Set<String> OUTLINE_MODES = Set.of("auto", "warm_skin", "cool_slate", "dark_indigo", "albedo_match", "custom", "off");

    private StylePackImporter() { }

    public static FxEffect parse(Path root, Path file, String source, String id) throws IOException {
        return parse(root, file, source, id, new FxSource.Budget());
    }

    public static FxEffect parse(Path root, Path file, String source, String id, FxSource.Budget budget) throws IOException {
        if (source == null || source.isBlank()) throw new IOException("StylePack 内容为空");
        final JsonObject json;
        try {
            JsonElement parsed = JsonParser.parseString(source);
            if (!parsed.isJsonObject()) throw new IOException("StylePack 根节点必须为 JSON 对象");
            json = parsed.getAsJsonObject();
        } catch (JsonParseException e) {
            throw new IOException("无效 StylePack JSON: " + e.getMessage(), e);
        }

        if (!json.has("schema_version") || !json.get("schema_version").isJsonPrimitive()) {
            throw new IOException("StylePack 缺少整数 schema_version");
        }
        int schemaVersion;
        try {
            schemaVersion = json.get("schema_version").getAsInt();
        } catch (RuntimeException e) {
            throw new IOException("StylePack schema_version 必须为整数", e);
        }
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IOException("不支持的 StylePack schema_version: " + schemaVersion + " (仅支持 1)");
        }

        String packId = stringField(json, "id", "custom-style");
        if (packId.isBlank()) throw new IOException("StylePack id 不能为空");
        String displayName = stringField(json, "name", file.getFileName().toString());
        if (displayName.isBlank()) displayName = file.getFileName().toString();
        String author = stringField(json, "author", "community");
        String version = stringField(json, "version", "1.0.0");
        String presetFamily = enumField(json, "preset_family", "custom", PRESET_FAMILIES);
        String channelPacking = enumField(json, "channel_packing", "standard_pmx", CHANNEL_PACKINGS);

        JsonObject global = objectField(json, "global");
        int toonSteps = intField(global, "toon_steps", 2);
        if (toonSteps < 1 || toonSteps > 8) throw new IOException("toon_steps 越界: " + toonSteps);
        float transitionSoftness = floatField(global, "transition_softness", 0.15f);
        float[] shadowTint = vec3Field(global, "shadow_tint", new float[]{0.80f, 0.78f, 0.88f});
        float[] shadowWarmTint = vec3Field(global, "shadow_warm_tint", new float[]{0.90f, 0.80f, 0.84f});
        float rampCoolWarmMix = floatField(global, "ramp_cool_warm_mix", 0.0f);
        float shadowSaturationBoost = floatField(global, "shadow_saturation_boost", 1.05f);
        float rimDepthFresnelSoftness = floatField(global, "rim_depth_fresnel_softness", 0.0f);
        float rimShadowIntensity = floatField(global, "rim_shadow_intensity", 0.0f);
        float rimShadowPower = floatField(global, "rim_shadow_power", 2.6f);
        float[] rimShadowColor = vec3Field(global, "rim_shadow_color", new float[]{0.68f, 0.62f, 0.78f});

        JsonObject rim = objectField(global, "rim");
        String rimMode = enumField(rim, "mode", "fresnel", RIM_MODES);
        float rimPower = floatField(rim, "power", 3.5f);
        float rimIntensity = floatField(rim, "intensity", 0.35f);
        float[] rimColor = vec3Field(rim, "color", new float[]{0.95f, 0.97f, 1.0f});
        float rimLitMask = floatField(rim, "lit_mask", 0.5f);

        JsonObject outline = objectField(global, "outline");
        boolean outlineEnabled = booleanField(outline, "enabled", true);
        float outlineWidthPx = floatField(outline, "width_px", 1.4f);
        float outlineAlbedoMix = floatField(outline, "albedo_mix", 0.5f);
        float[] outlineTint = vec3Field(outline, "tint", new float[]{0.12f, 0.10f, 0.14f});
        float outlineHueShift = floatField(outline, "hue_shift", 0.0f);

        JsonObject tonemap = objectField(global, "tonemap");
        String toneMapOp = enumField(tonemap, "op", "none", TONEMAP_OPS);
        float exposure = floatField(tonemap, "exposure", 1.0f);
        float vibrance = floatField(tonemap, "vibrance", 1.0f);
        float bloomThreshold = floatField(tonemap, "bloom_threshold", 0.9f);
        float bloomIntensity = floatField(tonemap, "bloom_intensity", 0.0f);

        String rampTexture = resolveTexture(root, file, nullableStringField(global, "ramp_texture"));

        Map<String, FxEffect.StylePackData.MaterialProfile> profiles = new LinkedHashMap<>();
        JsonObject profilesObj = objectField(json, "profiles");
        if (profilesObj != null) {
            if (profilesObj.size() > MAX_PROFILES) throw new IOException("StylePack profiles 数量超限: " + profilesObj.size());
            for (Map.Entry<String, JsonElement> entry : profilesObj.entrySet()) {
                if (!entry.getValue().isJsonObject()) throw new IOException("profile 必须为对象: " + entry.getKey());
                JsonObject p = entry.getValue().getAsJsonObject();
                String category = enumField(p, "category", "default", CATEGORIES);
                Integer pSteps = p.has("toon_steps") && !p.get("toon_steps").isJsonNull() ? intField(p, "toon_steps", toonSteps) : null;
                Float pSoftness = p.has("transition_softness") && !p.get("transition_softness").isJsonNull() ? floatField(p, "transition_softness", transitionSoftness) : null;
                float[] pShadowTint = p.has("shadow_tint") && !p.get("shadow_tint").isJsonNull() ? vec3Field(p, "shadow_tint", shadowTint) : null;
                boolean useSdf = booleanField(p, "use_sdf", false);
                String sdfTex = resolveTexture(root, file, nullableStringField(p, "sdf_texture"));
                float sdfSoftness = floatField(p, "sdf_softness", 0.05f);
                float faceSphereNormalBlend = floatField(p, "face_sphere_normal_blend", 0.0f);
                String specularModel = enumField(p, "specular_model", "none", SPECULAR_MODELS);
                float angelRingIntensity = floatField(p, "angel_ring_intensity", 0.0f);
                float angelRingWidth = floatField(p, "angel_ring_width", 0.2f);
                float[] angelRingColor = vec3Field(p, "angel_ring_color", new float[]{1.0f, 0.98f, 0.96f});
                boolean bangsShadow = booleanField(p, "bangs_shadow", false);
                float emissiveBoost = floatField(p, "emissive_boost", 0.0f);
                float skinSssIntensity = floatField(p, "skin_sss_intensity", 0.0f);
                float rimIntensityScale = floatField(p, "rim_intensity_scale", 1.0f);
                float outlineWidthScale = floatField(p, "outline_width_scale", 1.0f);
                float metallicBoost = floatField(p, "metallic_boost", 0.0f);
                Float rampRow = p.has("ramp_row") && !p.get("ramp_row").isJsonNull() ? floatField(p, "ramp_row", 0.5f) : null;
                float softBandWeight = floatField(p, "soft_band_weight", 0.0f);
                Float roughnessOverride = p.has("roughness_override") && !p.get("roughness_override").isJsonNull() ? floatField(p, "roughness_override", 0.5f) : null;
                float rimShadowScale = floatField(p, "rim_shadow_scale", 1.0f);
                float specularStepThreshold = floatField(p, "specular_step_threshold", 0.0f);
                float specularStepRoughness = floatField(p, "specular_step_roughness", 0.15f);
                boolean hairViewFlowSpecular = booleanField(p, "hair_view_flow_specular", false);
                float eyeAlwaysLit = floatField(p, "eye_always_lit", 0.0f);
                float[] stockingDarkTint = vec3Field(p, "stocking_dark_tint", new float[]{0.22f, 0.18f, 0.26f});
                float[] stockingSheerTint = vec3Field(p, "stocking_sheer_tint", new float[]{0.95f, 0.84f, 0.80f});
                float stockingPower = floatField(p, "stocking_power", 2.4f);
                float[] profileOutlineTint = p.has("outline_tint") && !p.get("outline_tint").isJsonNull() ? vec3Field(p, "outline_tint", outlineTint) : null;
                float[] bangsShadowTint = vec3Field(p, "bangs_shadow_tint", new float[]{0.86f, 0.72f, 0.72f});
                float bangsShadowOffsetPx = floatField(p, "bangs_shadow_offset_px", 5.0f);
                float throughHairAlpha = floatField(p, "through_hair_alpha", 0.0f);
                float stockingBaseOpacity = floatField(p, "stocking_base_opacity", 0.42f);
                float stockingEdgeBias = floatField(p, "stocking_edge_bias", 0.62f);
                float stockingAnisoIntensity = floatField(p, "stocking_aniso_intensity", 0.0f);
                float stockingAnisoPower = floatField(p, "stocking_aniso_power", 18.0f);
                String outlineMode = enumField(p, "outline_mode", "auto", OUTLINE_MODES);
                profiles.put(entry.getKey(), new FxEffect.StylePackData.MaterialProfile(
                        category, pSteps, pSoftness, pShadowTint, useSdf, sdfTex, sdfSoftness,
                        faceSphereNormalBlend, specularModel, angelRingIntensity, angelRingWidth, angelRingColor,
                        bangsShadow, emissiveBoost, skinSssIntensity, rimIntensityScale, outlineWidthScale,
                        metallicBoost, rampRow, softBandWeight, roughnessOverride, rimShadowScale,
                        specularStepThreshold, specularStepRoughness, hairViewFlowSpecular, eyeAlwaysLit,
                        stockingDarkTint, stockingSheerTint, stockingPower,
                        profileOutlineTint, bangsShadowTint, bangsShadowOffsetPx, throughHairAlpha,
                        stockingBaseOpacity, stockingEdgeBias, stockingAnisoIntensity, stockingAnisoPower,
                        outlineMode
                ));
            }
        }

        List<FxEffect.StylePackData.BindingRule> bindings = new ArrayList<>();
        if (json.has("bindings") && !json.get("bindings").isJsonNull()) {
            if (!json.get("bindings").isJsonArray()) throw new IOException("StylePack bindings 必须为数组");
            JsonArray arr = json.getAsJsonArray("bindings");
            if (arr.size() > MAX_BINDINGS) throw new IOException("StylePack bindings 数量超限: " + arr.size());
            for (JsonElement elem : arr) {
                if (!elem.isJsonObject()) throw new IOException("binding 条目必须为对象");
                JsonObject b = elem.getAsJsonObject();
                JsonObject match = objectField(b, "match");
                List<Integer> indices = intListField(match, "indices");
                List<String> names = stringListField(match, "names");
                List<String> keywords = stringListField(match, "keywords");
                String profile = stringField(b, "profile", "default");
                bindings.add(new FxEffect.StylePackData.BindingRule(indices, names, keywords, profile));
            }
        }

        FxEffect.StylePackData.MaterialProfile face = profiles.get("face");
        FxEffect.StylePackData.MaterialProfile hair = profiles.get("hair");
        FxEffect.StylePackData.MaterialProfile skin = profiles.get("skin");
        FxEffect.StylePackData.MaterialProfile eye = profiles.get("eye");

        FxEffect.StylePackData data = new FxEffect.StylePackData(
                schemaVersion,
                packId,
                author,
                version,
                channelPacking,
                presetFamily,
                enumField(global, "lighting_model", "classic", LIGHTING_MODELS),
                toonSteps,
                transitionSoftness,
                shadowTint,
                shadowWarmTint,
                rampCoolWarmMix,
                shadowSaturationBoost,
                rimDepthFresnelSoftness,
                rimShadowIntensity,
                rimShadowPower,
                rimShadowColor,
                rimMode,
                rimPower,
                rimIntensity,
                rimColor,
                rimLitMask,
                outlineEnabled,
                outlineWidthPx,
                outlineAlbedoMix,
                outlineTint,
                outlineHueShift,
                toneMapOp,
                exposure,
                vibrance,
                bloomThreshold,
                bloomIntensity,
                floatField(global, "skin_glow", 0.0f),
                face != null ? face.faceSphereNormalBlend() : 0.0f,
                face != null && face.useSdf(),
                face != null ? face.sdfSoftness() : 0.05f,
                hair != null ? hair.specularModel() : "none",
                hair != null ? hair.angelRingIntensity() : 0.0f,
                hair != null ? hair.angelRingWidth() : 0.2f,
                hair != null ? hair.angelRingColor() : new float[]{1.0f, 0.98f, 0.96f},
                eye != null ? eye.emissiveBoost() : 0.0f,
                skin != null ? skin.skinSssIntensity() : 0.0f,
                rampTexture,
                face != null ? face.sdfTexture() : null,
                profiles,
                bindings
        );

        return new FxEffect(
                id,
                displayName,
                root,
                FxEffect.Kind.STYLE_PACK,
                Map.of(),
                1.0f,
                FxEffect.IDENTITY,
                List.of("StylePack v1.0 (" + presetFamily + ", " + channelPacking + ")；按材质部位自适应分档、描边与色调映射。"),
                data
        );
    }

    /** 提取 StylePack JSON 中声明的所有贴图相对路径（用于单文件导入依赖收集）。 */
    public static List<String> referencedTextures(String source) throws IOException {
        try {
            JsonElement parsed = JsonParser.parseString(source);
            if (!parsed.isJsonObject()) throw new IOException("StylePack 根节点必须为 JSON 对象");
            JsonObject json = parsed.getAsJsonObject();
            var list = new ArrayList<String>();
            JsonObject global = objectField(json, "global");
            String ramp = nullableStringField(global, "ramp_texture");
            if (ramp != null) list.add(ramp);
            JsonObject profilesObj = objectField(json, "profiles");
            if (profilesObj != null) {
                for (var entry : profilesObj.entrySet()) {
                    if (entry.getValue().isJsonObject()) {
                        String sdf = nullableStringField(entry.getValue().getAsJsonObject(), "sdf_texture");
                        if (sdf != null && !list.contains(sdf)) list.add(sdf);
                    }
                }
            }
            return List.copyOf(list);
        } catch (JsonParseException e) {
            throw new IOException("无效 StylePack JSON: " + e.getMessage(), e);
        }
    }

    public static FxEffect builtin(String id) {
        if (id == null) return null;
        String key = id.trim().toLowerCase(Locale.ROOT);
        if (key.startsWith("builtin:")) key = key.substring("builtin:".length());
        return switch (key) {
            case "zzz", "zenless" -> Builtins.ZZZ;
            case "hsr", "starrail" -> Builtins.HSR;
            case "genshin", "gi" -> Builtins.GENSHIN;
            case "mmd", "classic", "mmd_classic" -> builtinMmdClassic();
            default -> null;
        };
    }

    public static List<FxEffect> builtinPresets() {
        return List.of(Builtins.ZZZ, Builtins.HSR, Builtins.GENSHIN, builtinMmdClassic());
    }

    // These texture-free presets are also embedded in mmd-stylepack. Parse once per class loader.
    private static final class Builtins {
        static final FxEffect ZZZ = loadBuiltin("zzz");
        static final FxEffect HSR = loadBuiltin("hsr");
        static final FxEffect GENSHIN = loadBuiltin("genshin");
    }

    private static FxEffect loadBuiltin(String name) {
        String file = name + ".stylepack.json";
        try (var stream = StylePackImporter.class.getResourceAsStream("/assets/mmdskin/stylepacks/" + file)) {
            if (stream == null) throw new IOException("Missing built-in StylePack " + file);
            String source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
            if (!referencedTextures(source).isEmpty()) {
                throw new IOException("Built-in StylePacks must be self-contained");
            }
            return parse(null, Path.of(file), source, "builtin:" + name);
        } catch (IOException e) {
            throw new IllegalStateException("Invalid built-in StylePack " + file, e);
        }
    }

    private static FxEffect builtinMmdClassic() {
        var profiles = new LinkedHashMap<String, FxEffect.StylePackData.MaterialProfile>();
        profiles.put("face", new FxEffect.StylePackData.MaterialProfile("face", null, null, null, false, null, 0.05f, 0.35f, "none", 0f, 0.2f, null, false, 0f, 0f, 1.0f, 0.8f, 0f, null));
        var data = new FxEffect.StylePackData(1, "builtin:mmd", "mmd-lite-core", "1.0.0", "standard_pmx", "mmd_classic",
                2, 0.25f, new float[]{0.76f, 0.76f, 0.80f}, 1.0f,
                "fresnel", 4.5f, 0.12f, new float[]{1.0f, 1.0f, 1.0f}, 0.50f,
                true, 1.4f, 0.15f, new float[]{0.05f, 0.05f, 0.06f}, 0.0f,
                "none", 1.0f, 1.0f, 0.95f, 0.0f,
                0.35f, false, 0.05f, "none", 0.0f, 0.2f, new float[]{1.0f, 0.98f, 0.96f},
                0.0f, 0.0f, null, null, profiles, List.of());
        return new FxEffect("builtin:mmd", "传统 MMD 风格 (Classic)", null, FxEffect.Kind.STYLE_PACK, Map.of(), 1f, FxEffect.IDENTITY,
                List.of("内置预设：传统 MMD 风格 (标准 PMX 明暗 + 低边缘光)"), data);
    }

    private static String resolveTexture(Path root, Path file, String ref) throws IOException {
        if (ref == null || ref.isBlank()) return null;
        String ext = extension(ref);
        if (!ALLOWED_TEX_EXTS.contains(ext)) {
            throw new IOException("不支持的 StylePack 贴图扩展名 '" + ext + "': " + ref);
        }
        Path base = file != null && file.getParent() != null ? file.getParent() : root;
        Path resolved = FxPaths.resolve(root, base, ref);
        if (!Files.isRegularFile(resolved)) {
            throw new IOException("缺失 StylePack 贴图: " + ref);
        }
        if (Files.size(resolved) > MAX_SINGLE_TEX_BYTES) {
            throw new IOException("StylePack 贴图超过 32 MiB 限制: " + ref);
        }
        return root.toAbsolutePath().normalize().relativize(resolved).toString().replace('\\', '/');
    }

    private static String extension(String path) {
        String normalized = path.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String file = slash >= 0 ? normalized.substring(slash + 1) : normalized;
        int dot = file.lastIndexOf('.');
        return dot >= 0 ? file.substring(dot + 1).toLowerCase(Locale.ROOT) : "";
    }

    private static JsonObject objectField(JsonObject obj, String key) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        if (!obj.get(key).isJsonObject()) throw new IOException("字段必须为对象: " + key);
        return obj.getAsJsonObject(key);
    }

    private static String stringField(JsonObject obj, String key, String fallback) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        if (!obj.get(key).isJsonPrimitive() || !obj.get(key).getAsJsonPrimitive().isString())
            throw new IOException("字段必须为字符串: " + key);
        return obj.get(key).getAsString();
    }

    private static String nullableStringField(JsonObject obj, String key) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return null;
        String value = stringField(obj, key, "");
        return value.isBlank() ? null : value;
    }

    private static String enumField(JsonObject obj, String key, String fallback, Set<String> allowed) throws IOException {
        String value = stringField(obj, key, fallback).trim().toLowerCase(Locale.ROOT);
        if (!allowed.contains(value)) throw new IOException("未识别的 " + key + " 值: " + value);
        return value;
    }

    private static int intField(JsonObject obj, String key, int fallback) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            return obj.get(key).getAsInt();
        } catch (RuntimeException e) {
            throw new IOException("字段必须为整数: " + key, e);
        }
    }

    private static float floatField(JsonObject obj, String key, float fallback) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        try {
            float v = obj.get(key).getAsFloat();
            if (!Float.isFinite(v)) throw new IOException("字段必须为有限浮点数: " + key);
            return v;
        } catch (RuntimeException e) {
            throw new IOException("字段必须为数字: " + key, e);
        }
    }

    private static boolean booleanField(JsonObject obj, String key, boolean fallback) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback;
        if (!obj.get(key).isJsonPrimitive() || !obj.get(key).getAsJsonPrimitive().isBoolean())
            throw new IOException("字段必须为布尔值: " + key);
        return obj.get(key).getAsBoolean();
    }

    private static float[] vec3Field(JsonObject obj, String key, float[] fallback) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return fallback.clone();
        if (!obj.get(key).isJsonArray()) throw new IOException("字段必须为长度 3 的数组: " + key);
        JsonArray arr = obj.getAsJsonArray(key);
        if (arr.size() != 3) throw new IOException("字段必须为长度 3 的数组: " + key);
        float[] out = new float[3];
        for (int i = 0; i < 3; i++) {
            try {
                float v = arr.get(i).getAsFloat();
                if (!Float.isFinite(v)) throw new IOException("颜色分量必须为有限浮点数: " + key);
                out[i] = v;
            } catch (RuntimeException e) {
                throw new IOException("颜色分量必须为数字: " + key, e);
            }
        }
        return out;
    }

    private static List<Integer> intListField(JsonObject obj, String key) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return List.of();
        if (!obj.get(key).isJsonArray()) throw new IOException("字段必须为整数数组: " + key);
        var out = new ArrayList<Integer>();
        for (JsonElement e : obj.getAsJsonArray(key)) {
            try {
                out.add(e.getAsInt());
            } catch (RuntimeException ex) {
                throw new IOException("数组元素必须为整数: " + key, ex);
            }
        }
        return List.copyOf(out);
    }

    private static List<String> stringListField(JsonObject obj, String key) throws IOException {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return List.of();
        if (!obj.get(key).isJsonArray()) throw new IOException("字段必须为字符串数组: " + key);
        var out = new ArrayList<String>();
        for (JsonElement e : obj.getAsJsonArray(key)) {
            if (!e.isJsonPrimitive() || !e.getAsJsonPrimitive().isString())
                throw new IOException("数组元素必须为字符串: " + key);
            out.add(e.getAsString());
        }
        return List.copyOf(out);
    }
}
