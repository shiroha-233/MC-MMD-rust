package com.shiroha.mmdskin.vfx;

import java.util.Objects;
import java.util.UUID;

/**
 * Unique identity of a single VFX owner generation.
 * Changes on world switch, respawn/reload, or PMX variant switch so stale state is never reused.
 */
public record OwnerKey(
        long worldGeneration,
        UUID playerUuid,
        long selectionGeneration
) {
    public OwnerKey {
        Objects.requireNonNull(playerUuid, "playerUuid");
    }

    public String asStableId() {
        return worldGeneration + ":" + playerUuid + ":" + selectionGeneration;
    }
}
