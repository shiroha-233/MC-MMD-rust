package com.shiroha.mmdskin.player.vfx;

import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxInstance;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;

import java.nio.file.Path;
import java.util.Objects;

/** Active per-owner VFX binding returned to the render coordinator. */
public record PlayerVfxBinding(
        OwnerKey ownerKey,
        VfxInstance instance,
        VfxPlanBinder.BoundPlan plan,
        Path actorRoot,
        String ownerModelName,
        String selectedModelFile,
        long modelHandle,
        ManagedModel managedModel
) {
    public PlayerVfxBinding {
        Objects.requireNonNull(ownerKey, "ownerKey");
        Objects.requireNonNull(instance, "instance");
        Objects.requireNonNull(plan, "plan");
        Objects.requireNonNull(ownerModelName, "ownerModelName");
    }
}
