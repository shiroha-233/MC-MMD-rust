package com.shiroha.mmdskin.mixin.fabric;

import com.shiroha.mmdskin.player.vfx.FishingHookBitingAccess;
import net.minecraft.world.entity.projectile.FishingHook;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Exposes FishingHook's synced biting flag on Fabric via the shared common interface. */
@Mixin(FishingHook.class)
public interface FishingHookAccessor extends FishingHookBitingAccess {
    @Override
    @Accessor("biting")
    boolean mmdskin$isBiting();
}
