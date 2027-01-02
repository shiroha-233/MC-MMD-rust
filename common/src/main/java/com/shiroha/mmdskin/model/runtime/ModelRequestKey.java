package com.shiroha.mmdskin.model.runtime;

import java.util.Objects;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/** 文件职责：为模型仓储提供强类型请求键，替代旧的字符串拼接缓存键。 */
public record ModelRequestKey(ModelSubjectKind subjectKind, String subjectId, String modelName, String pmxVariant) {
    public ModelRequestKey(ModelSubjectKind subjectKind, String subjectId, String modelName) {
        this(subjectKind, subjectId, modelName, "");
    }

    public ModelRequestKey {
        subjectKind = Objects.requireNonNull(subjectKind, "subjectKind");
        subjectId = normalize(subjectId);
        modelName = normalize(modelName);
        pmxVariant = pmxVariant == null ? "" : pmxVariant;
    }

    /** Player identity always resolves to the character PMX, independent of held items. */
    public static ModelRequestKey player(Player player, String modelName) {
        return new ModelRequestKey(ModelSubjectKind.PLAYER, playerSubjectId(player), modelName);
    }

    /** A separate cache identity for a PMX prop anchored to the character's main hand. */
    public static ModelRequestKey heldItem(Player player, String modelName, String pmxFile) {
        return new ModelRequestKey(ModelSubjectKind.OTHER, "held-item/" + playerSubjectId(player),
                modelName, pmxFile);
    }

    /** A stage may mutate animation, bone parents and physics without touching the ordinary held prop. */
    public static ModelRequestKey stageProp(UUID player, String session, String modelName, String pmxFile) {
        return new ModelRequestKey(ModelSubjectKind.OTHER,"held-item/stage/"+player+"/"+session,modelName,pmxFile);
    }

    public boolean isHeldItem() {
        return subjectKind == ModelSubjectKind.OTHER && subjectId.startsWith("held-item/");
    }

    /** Independent per-owner/per-effect prop PMX owned by the Model VFX runtime. */
    public static ModelRequestKey vfxProp(long worldGeneration,
                                          UUID playerUuid,
                                          long selectionGeneration,
                                          String effectId,
                                          String ownerModelName,
                                          String normalizedAssetPath) {
        String uuidPart = playerUuid != null ? playerUuid.toString() : "unknown";
        String effectPart = normalize(effectId);
        // Use '/' rather than ':' so ModelRepository.matchesModelKey keeps exact segment boundaries.
        String subjectId = "vfx-prop/" + worldGeneration + "/" + uuidPart + "/" + selectionGeneration + "/" + effectPart;
        return new ModelRequestKey(ModelSubjectKind.VFX_PROP, subjectId, ownerModelName, normalizedAssetPath);
    }

    public boolean isVfxProp() {
        return subjectKind == ModelSubjectKind.VFX_PROP;
    }

    public static ModelRequestKey mob(Entity entity, String modelName) {
        return new ModelRequestKey(ModelSubjectKind.MOB, entitySubjectId(entity), modelName);
    }

    public static ModelRequestKey paperDoll(Player player, String modelName) {
        return new ModelRequestKey(ModelSubjectKind.PAPERDOLL, playerSubjectId(player), modelName);
    }

    public static ModelRequestKey maid(UUID maidId, String modelName) {
        return new ModelRequestKey(ModelSubjectKind.MAID, maidId != null ? maidId.toString() : "unknown", modelName);
    }

    public static ModelRequestKey scene(String sceneId, String modelName) {
        return new ModelRequestKey(ModelSubjectKind.SCENE, sceneId, modelName);
    }

    public String cacheKey() {
        String key = subjectKind.name() + ":" + subjectId + ":" + modelName;
        return pmxVariant.isEmpty() ? key : key + ":pmx:" + pmxVariant;
    }

    private static String playerSubjectId(Player player) {
        return player != null ? entitySubjectId(player) : "unknown";
    }

    private static String entitySubjectId(Entity entity) {
        if (entity == null) {
            return "unknown";
        }
        String uuid = entity.getStringUUID();
        if (uuid != null && !uuid.isBlank()) {
            return uuid;
        }
        return entity.getName().getString();
    }

    private static String normalize(String value) {
        if (value == null || value.isBlank()) {
            return "unknown";
        }
        return value;
    }
}
