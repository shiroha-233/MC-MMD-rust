package com.shiroha.mmdskin.vfx;

import java.util.Objects;

/**
 * Unique identity of an independent attached prop instance.
 * Two players using the same model, or one player mounting the same PMX twice under distinct
 * effect IDs, always receive separate {@code PropKey}s, animation cursors, and fade states.
 */
public record PropKey(
        OwnerKey ownerKey,
        String effectId,
        String normalizedAssetPath
) {
    public PropKey {
        Objects.requireNonNull(ownerKey, "ownerKey");
        Objects.requireNonNull(effectId, "effectId");
        Objects.requireNonNull(normalizedAssetPath, "normalizedAssetPath");
        if (effectId.isEmpty()) {
            throw new IllegalArgumentException("effectId must not be empty");
        }
        if (normalizedAssetPath.isEmpty()) {
            throw new IllegalArgumentException("normalizedAssetPath must not be empty");
        }
    }

    public String asCacheKey() {
        return ownerKey.asStableId() + ":" + effectId + ":" + normalizedAssetPath;
    }
}
