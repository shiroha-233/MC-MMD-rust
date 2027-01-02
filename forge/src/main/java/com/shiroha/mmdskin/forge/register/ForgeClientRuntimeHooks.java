package com.shiroha.mmdskin.forge.register;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.compat.maid.runtime.MaidMMDModelManager;
import com.shiroha.mmdskin.compat.maid.ui.VerifiedMaidDirectory;
import com.shiroha.mmdskin.debug.client.PerformanceHud;
import com.shiroha.mmdskin.forge.network.MmdSkinNetworkPack;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.player.runtime.MmdSkinRendererPlayerHelper;
import com.shiroha.mmdskin.player.vfx.PlayerVfxClientRuntime;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.stage.client.StageClientRuntime;
import com.shiroha.mmdskin.stage.client.camera.MMDCameraController;
import com.shiroha.mmdskin.ui.QuickModelSwitcher;
import com.shiroha.mmdskin.ui.config.ModelSelectorConfig;
import com.shiroha.mmdskin.ui.network.NetworkOpCode;
import com.shiroha.mmdskin.ui.notice.UsageNotice;
import com.shiroha.mmdskin.ui.wheel.ConfigWheelScreen;
import com.shiroha.mmdskin.ui.wheel.MaidConfigWheelScreen;
import java.util.UUID;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RenderGuiEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;

/** 文件职责：承接 Forge 客户端运行时事件并执行业务钩子。 */
@OnlyIn(Dist.CLIENT)
final class ForgeClientRuntimeHooks {
    private final KeyMapping keyConfigWheel;
    private final KeyMapping keyMaidConfigWheel;
    private final KeyMapping[] keyQuickModels;

    private boolean configWheelKeyWasDown;
    private boolean maidConfigWheelKeyWasDown;

    ForgeClientRuntimeHooks(KeyMapping keyConfigWheel, KeyMapping keyMaidConfigWheel, KeyMapping[] keyQuickModels) {
        this.keyConfigWheel = keyConfigWheel;
        this.keyMaidConfigWheel = keyMaidConfigWheel;
        this.keyQuickModels = keyQuickModels;
    }

    void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }

        Minecraft minecraft = Minecraft.getInstance();
        // Must run before the player == null check so world switches & deferred reloads always drain.
        PlayerVfxClientRuntime.get().onClientTick(minecraft);
        if (minecraft.player == null) {
            return;
        }

        UsageNotice.tick(minecraft);

        ClientRenderRuntime.get().modelRepository().tick();
        StageClientRuntime.get().animSyncHelper().tickPending();

        if (minecraft.screen == null || minecraft.screen instanceof ConfigWheelScreen) {
            boolean keyDown = keyConfigWheel.isDown();
            if (keyDown && !configWheelKeyWasDown) {
                minecraft.setScreen(new ConfigWheelScreen(keyConfigWheel));
            }
            configWheelKeyWasDown = keyDown;
        } else {
            configWheelKeyWasDown = false;
        }

        if (minecraft.screen == null) {
            for (int i = 0; i < keyQuickModels.length; i++) {
                while (keyQuickModels[i].consumeClick()) {
                    QuickModelSwitcher.switchToSlot(i);
                }
            }
        }

        if (minecraft.screen == null || minecraft.screen instanceof MaidConfigWheelScreen) {
            boolean keyDown = keyMaidConfigWheel.isDown();
            if (keyDown && !maidConfigWheelKeyWasDown) {
                tryOpenMaidConfigWheel(minecraft);
            }
            maidConfigWheelKeyWasDown = keyDown;
        } else {
            maidConfigWheelKeyWasDown = false;
        }
    }

    void onPlayerLoggedIn(ClientPlayerNetworkEvent.LoggingIn event) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) {
            return;
        }
        String selectedModel = ModelSelectorConfig.getInstance().getPlayerModelByUuidOrName(minecraft.player.getUUID(), minecraft.player.getName().getString());
        if (selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME)) {
            PlayerModelSyncService.broadcastLocalModelSelection(minecraft.player.getUUID(), selectedModel);
        }
        MmdSkinRegisterCommon.channel.sendToServer(
            new MmdSkinNetworkPack(NetworkOpCode.REQUEST_ALL_MODELS, minecraft.player.getUUID(), ""));
    }

    void onPlayerLoggedOut(ClientPlayerNetworkEvent.LoggingOut event) {
        PlayerVfxClientRuntime.get().onDisconnect();
        com.mojang.blaze3d.systems.RenderSystem.recordRenderCall(com.shiroha.mmdskin.render.outline.OutlineCoverage::release);
        MaidMMDModelManager.clearAll();
        VerifiedMaidDirectory.clearSession();
        MMDCameraController.getInstance().exitStageMode();
        PlayerModelSyncService.onDisconnect();
        MmdSkinRendererPlayerHelper.onDisconnect();
        StageClientRuntime.get().sessionService().onDisconnect();
    }

    void onPlayerDeath(LivingDeathEvent event) {
        exitStageModeIfLocalPlayer(event.getEntity().getUUID());
    }

    void onRenderGui(RenderGuiEvent.Post event) {
        PerformanceHud.render(event.getGuiGraphics());
        com.shiroha.mmdskin.ui.paperdoll.PaperDollRenderer.renderHud(event.getGuiGraphics(), event.getPartialTick());
    }

    void onRenderScreen(net.minecraftforge.client.event.ScreenEvent.Render.Post event) {
        com.shiroha.mmdskin.ui.paperdoll.PaperDollRenderer.renderInScreen(event.getGuiGraphics(), event.getScreen(), event.getPartialTick());
    }

    void onPlayerRespawn(PlayerEvent.PlayerRespawnEvent event) {
        exitStageModeIfLocalPlayer(event.getEntity().getUUID());
    }

    private void exitStageModeIfLocalPlayer(UUID playerId) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player != null && playerId.equals(minecraft.player.getUUID())) {
            MMDCameraController controller = MMDCameraController.getInstance();
            if (controller.isInStageMode()) {
                controller.exitStageMode();
            }
        }
    }

    private void tryOpenMaidConfigWheel(Minecraft minecraft) {
        HitResult hitResult = minecraft.hitResult;
        if (hitResult == null || hitResult.getType() != HitResult.Type.ENTITY) {
            return;
        }

        Entity target = ((EntityHitResult) hitResult).getEntity();
        String className = target.getClass().getName();
        if (className.contains("EntityMaid") || className.contains("touhoulittlemaid")) {
            String maidName = target.getName().getString();
            minecraft.setScreen(new MaidConfigWheelScreen(target.getUUID(), target.getId(), maidName, keyMaidConfigWheel));
        }
    }
}
