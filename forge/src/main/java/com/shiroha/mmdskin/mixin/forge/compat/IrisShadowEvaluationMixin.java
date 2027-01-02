package com.shiroha.mmdskin.mixin.forge.compat;

import com.shiroha.mmdskin.compat.iris.IrisCompat;
import com.shiroha.mmdskin.compat.iris.IrisTerrainShadow;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.forge.YsmCompat;
import com.shiroha.mmdskin.render.pipeline.WorldEntityEvaluationPrepass;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.concurrent.atomic.AtomicBoolean;

/** Iris 阴影视锥完成后、实体提交前准备 MMD 姿态（可选 @Pseudo 兼容）。 */
@Pseudo
@Mixin(targets = "net.irisshaders.iris.shadows.ShadowRenderer", remap = false)
public abstract class IrisShadowEvaluationMixin {
    private static final AtomicBoolean HIT_LOGGED = new AtomicBoolean();

    @Inject(method = "renderShadows", at = @At("HEAD"), require = 0, remap = false)
    private void mmdskin$beginTerrainShadow(CallbackInfo ci) {
        IrisTerrainShadow.beginFrame(this, ConfigManager.isToonRenderingEnabled()
                && ConfigManager.isToonWholeModelLightingEnabled());
    }

    @Inject(method = "renderShadows", at = {
            @At(value = "INVOKE", target = "Lnet/irisshaders/iris/mixin/LevelRendererAccessor;invokeRenderChunkLayer(Lnet/minecraft/client/renderer/RenderType;Lcom/mojang/blaze3d/vertex/PoseStack;DDDLorg/joml/Matrix4f;)V",
                    ordinal = 2, shift = At.Shift.AFTER),
            @At(value = "INVOKE", target = "Lnet/irisshaders/iris/mixin/LevelRendererAccessor;invokeRenderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
                    ordinal = 2, shift = At.Shift.AFTER),
            @At(value = "INVOKE", target = "Lnet/irisshaders/iris/mixin/LevelRendererAccessor;invokeRenderSectionLayer(Lnet/minecraft/class_1921;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V",
                    ordinal = 2, shift = At.Shift.AFTER)
    }, require = 0, remap = false)
    private void mmdskin$captureTerrainShadow(@Coerce Object level, net.minecraft.client.Camera camera, CallbackInfo ci) {
        IrisTerrainShadow.capture(this);
        IrisTerrainShadow.captureTransmission(this, level, camera);
    }

    @Inject(method = "destroy", at = @At("HEAD"), require = 0, remap = false)
    private void mmdskin$releaseTerrainShadow(CallbackInfo ci) {
        IrisTerrainShadow.destroy(this);
    }

    @Inject(method = {
            "renderEntities(Lnet/irisshaders/iris/mixin/LevelRendererAccessor;Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;Lnet/minecraft/client/renderer/MultiBufferSource$BufferSource;Lcom/mojang/blaze3d/vertex/PoseStack;FLnet/minecraft/client/renderer/culling/Frustum;DDD)I",
            "renderEntities(Lnet/irisshaders/iris/mixin/LevelRendererAccessor;Lnet/minecraft/class_898;Lnet/minecraft/class_4597$class_4598;Lnet/minecraft/class_4587;FLnet/minecraft/class_4604;DDD)I"
    }, at = @At("HEAD"), require = 0, remap = false)
    private void mmdskin$prepareShadowEntities(@Coerce Object levelAccessor,
            EntityRenderDispatcher dispatcher, MultiBufferSource.BufferSource buffers,
            com.mojang.blaze3d.vertex.PoseStack poseStack, float partialTick, Frustum frustum,
            double cameraX, double cameraY, double cameraZ,
            CallbackInfoReturnable<Integer> cir) {
        if (!HIT_LOGGED.getAndSet(true))
            org.apache.logging.log4j.LogManager.getLogger().info("[MMD] Iris 阴影求值入口已接入");
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return;
        float realDelta = IrisCompat.shadowRealTickDelta(partialTick);
        WorldEntityEvaluationPrepass.prepareShadow(mc.level.entitiesForRendering(), dispatcher, frustum,
                cameraX, cameraY, cameraZ, partialTick, realDelta, YsmCompat::isYsmModelActive,
                entity -> com.shiroha.mmdskin.forge.maid.MaidRenderEventHandler.isTouhouLittleMaidLoaded()
                        && com.shiroha.mmdskin.compat.maid.render.MaidRenderOwnership.isVanillaRendererPath(
                                entity, dispatcher.getRenderer(entity)),
                (entity, tick) -> net.minecraft.util.Mth.lerp(tick, entity.yRotO, entity.getYRot()));
    }
}
