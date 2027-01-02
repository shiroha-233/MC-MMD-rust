/* 文件职责：保存单个模型的独立配置数据并提供归一化边界。 */
package com.shiroha.mmdskin.config;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.annotations.SerializedName;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 单个模型的独立配置数据
 */

public class ModelConfigData {
    private static final Logger logger = LogManager.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    public static final float DEFAULT_EYE_MAX_ANGLE = 0.1745f;
    public static final float MIN_EYE_MAX_ANGLE = 0.05f;
    public static final float MAX_EYE_MAX_ANGLE = 1.0f;
    public static final float DEFAULT_MODEL_SCALE = 1.0f;
    public static final float MIN_MODEL_SCALE = 0.5f;
    public static final float MAX_MODEL_SCALE = 2.0f;
    public static final float DEFAULT_HELD_ITEM_SCALE = 1.0f;
    public static final float MIN_HELD_ITEM_SCALE = 0.25f;
    public static final float MAX_HELD_ITEM_SCALE = 2.0f;
    public static final String DEFAULT_IDLE_POSE_STYLE = "natural";
    public static final List<String> IDLE_POSE_STYLES = List.of("natural", "cute", "mature");

    public boolean eyeTrackingEnabled = true;

    public boolean tailIdleLiftEnabled = true;

    public boolean tailMovementBoostEnabled = true;

    /** Shared locomotion style. Keep the original field name for saved model configs. */
    public String idlePoseStyle = DEFAULT_IDLE_POSE_STYLE;

    public float eyeMaxAngle = DEFAULT_EYE_MAX_ANGLE;

    public float modelScale = DEFAULT_MODEL_SCALE;

    @SerializedName(value = "heldItemScale", alternate = {"firstPersonHeldBlockScale"})
    public float heldItemScale = DEFAULT_HELD_ITEM_SCALE;

    /** Selected PMX in this model folder, or empty for automatic selection. */
    public String mainPmxFile = "";

    /** Prop PMX basename or folder/basename under EntityPlayer; empty disables replacement. */
    public String heldPmxFile = "";
    public boolean heldPmxPhysicsEnabled = true;
    /** Empty uses the existing main-hand attachment; otherwise an exact character bone name. */
    public String heldPmxBone = "";
    /** Optional prop-only VMD in the prop's model folder or anims subfolder. */
    public String heldPmxStageMotion = "";

    /** Extra PMX prop transformation in the selected attachment bone coordinates. */
    public float heldPmxScale = 1.0f;
    public float heldPmxOffsetX = 0.0f;
    public float heldPmxOffsetY = 0.0f;
    public float heldPmxOffsetZ = 0.0f;
    public float heldPmxRotX = 0.0f;
    public float heldPmxRotY = 0.0f;
    public float heldPmxRotZ = 0.0f;

    public static final Set<String> STYLE_CATEGORIES = Set.of(
            "face", "eye", "hair", "skin", "stocking", "cloth", "metal", "neon", "transparent", "default");
    public static final Set<String> STOCKING_PRESETS = Set.of(
            "auto", "sheer_black_20d", "medium_black_40d", "opaque_80d", "sheer_white", "off");
    public static final Set<String> HAIR_OUTLINE_MODES = Set.of(
            "auto", "warm_skin", "cool_slate", "dark_indigo", "albedo_match", "off");
    public static final Set<String> FEATURE_TOGGLES = Set.of("auto", "on", "off");

    public Set<Integer> hiddenMaterials = new HashSet<>();

    public Map<String, String> materialCategoryOverrides = new LinkedHashMap<>();
    public String stockingPreset = "auto";
    public String hairOutlineMode = "auto";
    public float faceOutlineScale = 1.0f;
    public String bangsShadowMode = "auto";
    public float bangsShadowOffsetScale = 1.0f;
    public String throughHairMode = "auto";
    public float throughHairAlphaOverride = -1.0f;
    public float eyeLitScale = 1.0f;

    public static ModelConfigData load(File configFile) {
        if (!configFile.exists()) {
            return new ModelConfigData();
        }

        try (Reader reader = new InputStreamReader(new FileInputStream(configFile), StandardCharsets.UTF_8)) {
            ModelConfigData config = GSON.fromJson(reader, ModelConfigData.class);
            if (config == null) {
                return new ModelConfigData();
            }
            return config.normalizeInPlace();
        } catch (Exception e) {
            logger.warn("加载模型配置失败: {}, 使用默认配置", e.getMessage());
            return new ModelConfigData();
        }
    }

    public ModelConfigData copy() {
        ModelConfigData c = new ModelConfigData();
        c.eyeTrackingEnabled = this.eyeTrackingEnabled;
        c.tailIdleLiftEnabled = this.tailIdleLiftEnabled;
        c.tailMovementBoostEnabled = this.tailMovementBoostEnabled;
        c.idlePoseStyle = this.idlePoseStyle;
        c.eyeMaxAngle = this.eyeMaxAngle;
        c.modelScale = this.modelScale;
        c.heldItemScale = this.heldItemScale;
        c.mainPmxFile = this.mainPmxFile;
        c.heldPmxFile = this.heldPmxFile;
        c.heldPmxPhysicsEnabled = this.heldPmxPhysicsEnabled;
        c.heldPmxBone = this.heldPmxBone;
        c.heldPmxStageMotion = this.heldPmxStageMotion;
        c.heldPmxScale = this.heldPmxScale;
        c.heldPmxOffsetX = this.heldPmxOffsetX;
        c.heldPmxOffsetY = this.heldPmxOffsetY;
        c.heldPmxOffsetZ = this.heldPmxOffsetZ;
        c.heldPmxRotX = this.heldPmxRotX;
        c.heldPmxRotY = this.heldPmxRotY;
        c.heldPmxRotZ = this.heldPmxRotZ;
        c.hiddenMaterials = this.hiddenMaterials == null ? new HashSet<>() : new HashSet<>(this.hiddenMaterials);
        c.materialCategoryOverrides = this.materialCategoryOverrides == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(this.materialCategoryOverrides);
        c.stockingPreset = this.stockingPreset;
        c.hairOutlineMode = this.hairOutlineMode;
        c.faceOutlineScale = this.faceOutlineScale;
        c.bangsShadowMode = this.bangsShadowMode;
        c.bangsShadowOffsetScale = this.bangsShadowOffsetScale;
        c.throughHairMode = this.throughHairMode;
        c.throughHairAlphaOverride = this.throughHairAlphaOverride;
        c.eyeLitScale = this.eyeLitScale;
        return c;
    }

    public ModelConfigData normalizedCopy() {
        return copy().normalizeInPlace();
    }

    public String idleAnimationKey() {
        return motionAnimationKey("idle");
    }

    public String walkAnimationKey() {
        return motionAnimationKey("walk");
    }

    public String motionAnimationKey(String base) {
        if (idlePoseStyle == null) {
            return base;
        }
        return switch (idlePoseStyle) {
            case "cute" -> base + "_cute";
            case "mature" -> base + "_mature";
            default -> base;
        };
    }

    public ModelConfigData normalizeInPlace() {
        eyeMaxAngle = clampOrDefault(eyeMaxAngle, MIN_EYE_MAX_ANGLE, MAX_EYE_MAX_ANGLE, DEFAULT_EYE_MAX_ANGLE);
        modelScale = clampOrDefault(modelScale, MIN_MODEL_SCALE, MAX_MODEL_SCALE, DEFAULT_MODEL_SCALE);
        idlePoseStyle = normalizeEnum(idlePoseStyle, IDLE_POSE_STYLES, DEFAULT_IDLE_POSE_STYLE);
        heldItemScale = clampOrDefault(
                heldItemScale,
                MIN_HELD_ITEM_SCALE,
                MAX_HELD_ITEM_SCALE,
                DEFAULT_HELD_ITEM_SCALE);
        mainPmxFile = normalizePmxFileName(mainPmxFile);
        heldPmxFile = normalizeHeldPmxReference(heldPmxFile);
        heldPmxBone = normalizeBoneName(heldPmxBone);
        heldPmxStageMotion = normalizeVmdFileName(heldPmxStageMotion);
        heldPmxScale = clampOrDefault(heldPmxScale, 0.01f, 20.0f, 1.0f);
        heldPmxOffsetX = clampOrDefault(heldPmxOffsetX, -20.0f, 20.0f, 0.0f);
        heldPmxOffsetY = clampOrDefault(heldPmxOffsetY, -20.0f, 20.0f, 0.0f);
        heldPmxOffsetZ = clampOrDefault(heldPmxOffsetZ, -20.0f, 20.0f, 0.0f);
        heldPmxRotX = clampOrDefault(heldPmxRotX, -360.0f, 360.0f, 0.0f);
        heldPmxRotY = clampOrDefault(heldPmxRotY, -360.0f, 360.0f, 0.0f);
        heldPmxRotZ = clampOrDefault(heldPmxRotZ, -360.0f, 360.0f, 0.0f);
        hiddenMaterials = normalizeHiddenMaterials(hiddenMaterials);
        materialCategoryOverrides = normalizeCategoryOverrides(materialCategoryOverrides);
        stockingPreset = normalizeEnum(stockingPreset, STOCKING_PRESETS, "auto");
        hairOutlineMode = normalizeEnum(hairOutlineMode, HAIR_OUTLINE_MODES, "auto");
        faceOutlineScale = clampOrDefault(faceOutlineScale, 0.0f, 2.0f, 1.0f);
        bangsShadowMode = normalizeEnum(bangsShadowMode, FEATURE_TOGGLES, "auto");
        bangsShadowOffsetScale = clampOrDefault(bangsShadowOffsetScale, 0.25f, 2.5f, 1.0f);
        throughHairMode = normalizeEnum(throughHairMode, FEATURE_TOGGLES, "auto");
        throughHairAlphaOverride = !Float.isFinite(throughHairAlphaOverride) || throughHairAlphaOverride < 0.0f
                ? -1.0f : Math.min(0.75f, throughHairAlphaOverride);
        eyeLitScale = clampOrDefault(eyeLitScale, 0.0f, 1.5f, 1.0f);
        return this;
    }

    public void save(File configFile) {
        PathConstants.ensureDirectoryExists(configFile.getParentFile());

        try (Writer writer = new OutputStreamWriter(new FileOutputStream(configFile), StandardCharsets.UTF_8)) {
            GSON.toJson(this, writer);
            logger.debug("模型配置已保存: {}", configFile.getName());
        } catch (IOException e) {
            logger.error("保存模型配置失败: {}", e.getMessage());
        }
    }

    /** Reject paths and non-PMX file names before accessing local model files. */
    public static String normalizePmxFileName(String fileName) {
        if (fileName == null || fileName.isBlank()) return "";
        if (!fileName.equals(fileName.trim()) || fileName.indexOf('/') >= 0
                || fileName.indexOf('\\') >= 0 || fileName.equals(".") || fileName.equals("..")
                || hasInvalidAssetPathCharacters(fileName)
                || !fileName.toLowerCase(java.util.Locale.ROOT).endsWith(".pmx")) return "";
        return fileName;
    }

    /** A prop may reference one sibling model folder, never an arbitrary filesystem path. */
    public static String normalizeHeldPmxReference(String value) {
        if (value == null || value.length() > 512) return "";
        int separator = value.indexOf('/');
        if (separator < 0) return normalizePmxFileName(value);
        String folder = value.substring(0, separator);
        String file = value.substring(separator + 1);
        if (folder.isBlank() || !folder.equals(folder.trim()) || folder.endsWith(".")
                || folder.contains("\\") || hasInvalidAssetPathCharacters(folder)
                || normalizePmxFileName(file).isEmpty()) return "";
        return value;
    }

    private static float clampOrDefault(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }

    public static String normalizeBoneName(String value) {
        return value == null || value.length() > 256 || value.chars().anyMatch(Character::isISOControl) ? "" : value.trim();
    }

    public static String normalizeVmdFileName(String value) {
        if (value == null || value.isBlank() || !value.equals(value.trim()) || value.contains("/")
                || value.contains("\\") || hasInvalidAssetPathCharacters(value)
                || !value.toLowerCase(java.util.Locale.ROOT).endsWith(".vmd")) return "";
        return value;
    }

    private static boolean hasInvalidAssetPathCharacters(String value) {
        return value.codePoints().anyMatch(c -> Character.isISOControl(c)
                || (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)
                || "<>:\"|?*".indexOf(c) >= 0);
    }

    private static Set<Integer> normalizeHiddenMaterials(Set<Integer> source) {
        if (source == null || source.isEmpty()) {
            return new HashSet<>();
        }
        Set<Integer> normalized = new HashSet<>();
        for (Integer index : source) {
            if (index != null && index >= 0) {
                normalized.add(index);
            }
        }
        return normalized;
    }

    private static String normalizeEnum(String value, Collection<String> allowed, String fallback) {
        if (value == null || value.isBlank()) return fallback;
        String lower = value.trim().toLowerCase(Locale.ROOT);
        return allowed.contains(lower) ? lower : fallback;
    }

    private static Map<String, String> normalizeCategoryOverrides(Map<String, String> source) {
        if (source == null || source.isEmpty()) return new LinkedHashMap<>();
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, String> entry : source.entrySet()) {
            if (entry.getKey() == null || entry.getValue() == null) continue;
            String key = entry.getKey().trim().toLowerCase(Locale.ROOT);
            String val = entry.getValue().trim().toLowerCase(Locale.ROOT);
            if (!key.isEmpty() && STYLE_CATEGORIES.contains(val)) {
                out.put(key, val);
            }
        }
        return out;
    }
}
