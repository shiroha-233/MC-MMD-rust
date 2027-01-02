package com.shiroha.mmdskin.mixin.forge;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.compat.vr.VRArmHider;
import com.shiroha.mmdskin.forge.YsmCompat;
import com.shiroha.mmdskin.player.render.PlayerWorldEvaluationPrepass;
import com.shiroha.mmdskin.player.runtime.FirstPersonManager;
import com.shiroha.mmdskin.player.vfx.PlayerVfxClientRuntime;
import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyHooks;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import net.minecraft.client.Camera;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** LevelRenderer Mixin，用于在 MMD 第一人称与 VR 场景下决定本地玩家是否强制渲染。 */
@Mixin(LevelRenderer.class)
public abstract class LevelRendererMixin {
    @Shadow private Frustum cullingFrustum;
    @Shadow private Frustum capturedFrustum;
    @Shadow public abstract boolean isChunkCompiled(BlockPos pos);

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void mmdskin$beginWorldTransparency(PoseStack poseStack, float partialTick, long finishNanoTime,
            boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer, LightTexture lightTexture,
            Matrix4f projectionMatrix, CallbackInfo ci) {
        WorldTransparencyHooks.beginFrame(((LevelRenderer) (Object) this).getTranslucentTarget() != null);
    }

    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void mmdskin$endWorldTransparency(CallbackInfo ci) {
        WorldTransparencyPipeline.endFrame();
    }

    // This accessor runs after Iris's "translucent" profiler hooks flush entity batches.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/RenderType;translucent()Lnet/minecraft/client/renderer/RenderType;"))
    private void mmdskin$capturePreTranslucentDepth(CallbackInfo ci) {
        WorldTransparencyPipeline.beforeWorldTranslucency();
    }

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void mmdskin$releaseWorldTransparency(CallbackInfo ci) {
        WorldTransparencyPipeline.release();
    }

    @Inject(method = "close", at = @At("HEAD"), remap = false)
    private void mmdskin$releaseResourcesOnClose(CallbackInfo ci) {
        WorldTransparencyPipeline.release();
        PlayerVfxClientRuntime.get().onLevelRendererClosed();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/multiplayer/ClientLevel;entitiesForRendering()Ljava/lang/Iterable;", ordinal = 0), require = 0)
    private void mmdskin$prepareIndependentModels(PoseStack poseStack, float partialTick, long finishNanoTime,
            boolean renderBlockOutline, Camera camera, GameRenderer gameRenderer, LightTexture lightTexture,
            Matrix4f projectionMatrix, CallbackInfo ci) {
        if (capturedFrustum == null) {
            PlayerWorldEvaluationPrepass.prepare(camera, cullingFrustum,
                partialTick, this::isChunkCompiled, YsmCompat::isYsmModelActive,
                entity -> com.shiroha.mmdskin.forge.maid.MaidRenderEventHandler.isTouhouLittleMaidLoaded()
                        && com.shiroha.mmdskin.compat.maid.render.MaidRenderOwnership.isVanillaRendererPath(
                                entity, net.minecraft.client.Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity)),
                (entity, tick) -> net.minecraft.util.Mth.lerp(tick, entity.yRotO, entity.getYRot()));
        }
    }

    @Redirect(
        method = "renderLevel",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;isDetached()Z", ordinal = 0)
    )
    private boolean onCameraIsDetached(Camera camera) {
        if (IrisCompat.isRenderingShadows()) {
            return camera.isDetached();
        }

        Entity entity = camera.getEntity();
        if (!(entity instanceof AbstractClientPlayer player)) {
            return camera.isDetached();
        }

        String playerName = player.getName().getString();
        String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, true);

        boolean isMmdDefault = selectedModel == null || selectedModel.isEmpty()
                || selectedModel.equals("默认 (原版渲染)");
        boolean isMmdActive = !isMmdDefault;
        boolean isVanilaMmdModel = isMmdActive && (selectedModel.equals("VanillaModel")
                || selectedModel.equalsIgnoreCase("vanilla")
                || selectedModel.equals("VanilaModel")
                || selectedModel.equalsIgnoreCase("vanila"));

        if (isMmdActive && !isVanilaMmdModel && VRArmHider.isLocalPlayerInVR()) {
            return true;
        }

        if (FirstPersonManager.shouldRenderFirstPerson() && isMmdActive && !isVanilaMmdModel) {

            if (YsmCompat.isYsmModelActive(player)) {
                if (YsmCompat.isDisableSelfModel()) {
                    // MMD 第一人称需要稳定进入玩家渲染入口，不能随抬头角度被世界 pass 剔除。
                    return true;
                }
                return false;
            }

            // 第一人称网格会自行裁掉头部，这里只负责保证本地 MMD 模型参与渲染。
            return true;
        }

        return camera.isDetached();
    }
}
