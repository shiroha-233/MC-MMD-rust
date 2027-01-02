package com.shiroha.mmdskin.player.vfx;

import java.util.Objects;
import java.util.UUID;

/**
 * Pure-Java observable state sample for one tracked player on a single client tick.
 * Contains no Minecraft class references so the adapter can be unit tested headlessly.
 */
public record PlayerVfxSample(
        UUID playerUuid,
        Object playerIdentity,
        boolean removed,
        boolean inCurrentWorld,
        Object managedModelIdentity,
        long modelHandle,
        String ownerModelName,
        String selectedModelFile,
        boolean stageTakeover,
        boolean idle,
        boolean sprint,
        boolean useItem,
        boolean inWater,
        Object validHookIdentity,
        boolean hookBiting,
        boolean swinging,
        int swingTime,
        int hurtTime
) {
    public PlayerVfxSample {
        Objects.requireNonNull(playerUuid, "playerUuid");
    }
}
