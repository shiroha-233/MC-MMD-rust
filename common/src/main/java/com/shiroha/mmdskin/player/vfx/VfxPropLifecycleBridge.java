package com.shiroha.mmdskin.player.vfx;

import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxPropCommand;

import java.nio.file.Path;
import java.util.List;

/** Decoupling bridge from player VFX lifecycle events to the prop render controller. */
public interface VfxPropLifecycleBridge {
    VfxPropLifecycleBridge NOOP = new VfxPropLifecycleBridge() {
        @Override
        public void onOwnerCommands(OwnerKey ownerKey, Path actorRoot, String ownerModelName,
                                    List<VfxPropCommand> commands) {
        }

        @Override
        public void onOwnerDisposed(OwnerKey ownerKey) {
        }

        @Override
        public void onSubModelDisposed(ModelRequestKey propKey) {
        }

        @Override
        public void onRepositoryReloadAll() {
        }

        @Override
        public void onLevelRendererClosed() {
        }

        @Override
        public void tickDrain() {
        }
    };

    void onOwnerCommands(OwnerKey ownerKey, Path actorRoot, String ownerModelName, List<VfxPropCommand> commands);

    void onOwnerDisposed(OwnerKey ownerKey);

    void onSubModelDisposed(ModelRequestKey propKey);

    void onRepositoryReloadAll();

    void onLevelRendererClosed();

    void tickDrain();
}
