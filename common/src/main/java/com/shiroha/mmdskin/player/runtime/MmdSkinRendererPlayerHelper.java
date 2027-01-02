package com.shiroha.mmdskin.player.runtime;

import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.animation.PendingAnimSignalCache;
import com.shiroha.mmdskin.player.model.PlayerModelResolver;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.stage.client.sync.StageAnimSyncHelper;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * 玩家动画控制辅助类。
 */
public final class MmdSkinRendererPlayerHelper {
    private static final float STAGE_TRANSITION_TIME = 0.3f;

    public static boolean isUsingMmdModel(Player player) {
        if (player == null) return false;
        String playerName = player.getName().getString();
        Minecraft mc = Minecraft.getInstance();
        boolean isLocalPlayer = mc.player != null && mc.player.getUUID().equals(player.getUUID());
        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, isLocalPlayer);
        return selectedModel != null && !selectedModel.isEmpty() && !selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME);
    }

    private MmdSkinRendererPlayerHelper() {
    }

    public static void ResetPhysics(Player player) {
        if (player == null) return;
        RemoteVpdActions.cancel(player.getUUID());
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) return;

        resetModelAnimationState(player, resolved.model());
    }

    public static void CustomAnim(Player player, String id) {
        tryCustomAnim(player, id);
    }

    public static boolean tryCustomAnim(Player player, String id) {
        if (player == null || id == null || id.isEmpty()) return false;
        PlayerModelResolver.Result resolved = PlayerModelResolver.resolve(player);
        if (resolved == null) {
            if (id.startsWith(com.shiroha.mmdskin.asset.catalog.AnimationInfo.VPD_ACTION_PREFIX)) {
                reportVpdResult(player, "", new com.shiroha.mmdskin.expression.ExpressionApplicationService.VpdResult(
                        com.shiroha.mmdskin.expression.ExpressionApplicationService.VpdStatus.MODEL_MISSING, 0, 0));
            }
            return false;
        }

        ManagedModel managedModel = resolved.model();
        ModelInstance model = managedModel.modelInstance();
        if (id.equals(com.shiroha.mmdskin.asset.catalog.AnimationInfo.RESET_POSE_ACTION)) {
            boolean restored = com.shiroha.mmdskin.expression.ExpressionApplicationService.apply(model.getModelHandle(),
                    com.shiroha.mmdskin.expression.ExpressionSelection.resetPose(), resolved.playerName());
            if (restored) VpdPosePlayback.resumeAfterReset(managedModel);
            return restored;
        }
        if (id.startsWith(com.shiroha.mmdskin.asset.catalog.AnimationInfo.VPD_ACTION_PREFIX)) {
            var pose = com.shiroha.mmdskin.asset.catalog.AnimationInfo.findPoseAction(id, managedModel.requestKey().modelName());
            var result = pose == null
                    ? new com.shiroha.mmdskin.expression.ExpressionApplicationService.VpdResult(
                            com.shiroha.mmdskin.expression.ExpressionApplicationService.VpdStatus.MISSING_FILE, 0, 0)
                    : VpdPosePlayback.apply(managedModel, pose.getFilePath(), resolved.playerName());
            reportVpdResult(player, pose == null ? id : pose.getFileName(), result);
            return result.applied();
        }
        long animation=managedModel.animationLibrary().animation(id);
        if(animation==0) return false;
        PlayerMotionHandoff.leaveStage(model,managedModel.entityState(),() -> {
            var stage=com.shiroha.mmdskin.stage.client.StageClientRuntime.peek();
            if(stage!=null) {
                if(player==Minecraft.getInstance().player && stage.cameraController().isActive()) stage.cameraController().exitStageMode();
                stage.animSyncHelper().end(player.getUUID());
            }
        });
        com.shiroha.mmdskin.expression.ExpressionApplicationService.apply(model.getModelHandle(),
                com.shiroha.mmdskin.expression.ExpressionSelection.resetPose(), resolved.playerName());
        managedModel.entityState().playVpdPose = false;
        managedModel.entityState().playCustomAnim = true;

        managedModel.entityState().invalidateStateLayers();
        model.changeAnim(animation, 0);
        model.setLayerLoop(1, true);
        model.changeAnim(0, 1);
        model.changeAnim(0, 2);
        return true;
    }

    public static void startStageAnimation(ManagedModel modelData, long animHandle) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null || animHandle == 0) return;
        modelData.entityState().stageActionRevision++;

        VpdPosePlayback.leave(modelData);
        ModelInstance model = modelData.modelInstance();
        clearOverlayLayers(model);
        if (com.shiroha.mmdskin.config.ConfigManager.isStagePhysicsResetOnFirstFrame()) {
            model.resetPhysics();
        }
        modelData.entityState().invalidateStateLayers();
        model.transitionAnim(animHandle, 0, STAGE_TRANSITION_TIME);
        // 舞台帧由 StageAnimSyncHelper 外部 seek，禁止 native elapsed 再推进一次。
        model.setLayerSpeed(0, 0.0f);
        modelData.entityState().playCustomAnim = true;
        modelData.entityState().playStageAnim = true;
    }

    public static void resetModelAnimationState(ManagedModel modelData) {
        resetModelAnimationState(null, modelData);
    }

    public static void resetModelAnimationState(Player player, ManagedModel modelData) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null) return;
        modelData.entityState().stageActionRevision++;

        VpdPosePlayback.leave(modelData);
        ModelInstance model = modelData.modelInstance();
        model.setLayerSpeed(0, 1.0f);
        modelData.entityState().playCustomAnim = false;
        modelData.entityState().playStageAnim = false;
        model.changeAnim(modelData.idleAnimation(), 0);
        clearOverlayLayers(model);
        model.resetPhysics();
        modelData.entityState().invalidateStateLayers();

        if (player instanceof AbstractClientPlayer clientPlayer) {
            AnimationStateManager.updateAnimationState(clientPlayer, modelData);
        }
    }

    public static void suppressDefaultAnimationState(ManagedModel modelData) {
        if (modelData == null || modelData.modelInstance() == null || modelData.entityState() == null) return;
        modelData.entityState().stageActionRevision++;

        VpdPosePlayback.leave(modelData);
        ModelInstance model = modelData.modelInstance();
        model.setLayerSpeed(0, 1.0f);
        modelData.entityState().playCustomAnim = false;
        modelData.entityState().playStageAnim = false;
        model.changeAnim(0, 0);
        clearOverlayLayers(model);
        model.resetPhysics();
        modelData.entityState().invalidateStateLayers();
    }

    private static void clearOverlayLayers(ModelInstance model) {
        model.setLayerLoop(1, true);
        model.changeAnim(0, 1);
        model.changeAnim(0, 2);
    }

    public static void reportVpdResult(Player player, String file, com.shiroha.mmdskin.expression.ExpressionApplicationService.VpdResult result) {
        Minecraft minecraft = Minecraft.getInstance();
        if (player != minecraft.player) return;
        String key = "message.mmdskin.vpd." + result.status().name().toLowerCase(java.util.Locale.ROOT);
        minecraft.gui.getChat().addMessage(net.minecraft.network.chat.Component.translatable(key, file, result.bones(), result.morphs())
                .withStyle(result.applied() ? net.minecraft.ChatFormatting.GREEN : net.minecraft.ChatFormatting.RED));
    }

    public static void onDisconnect() {
        StageAnimSyncHelper.onDisconnect();
        PendingAnimSignalCache.onDisconnect();
    }
}
