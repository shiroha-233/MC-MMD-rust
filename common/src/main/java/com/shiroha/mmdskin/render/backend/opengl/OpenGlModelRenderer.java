package com.shiroha.mmdskin.render.backend.opengl;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.bootstrap.ClientRenderRuntime;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import com.shiroha.mmdskin.render.shader.ToonRenderHelper;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.pipeline.GpuTimerQueryPool;
import com.shiroha.mmdskin.render.pipeline.TranslucentDiagnostics;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler.TransferKind;
import com.shiroha.mmdskin.render.policy.MeshLodPolicy;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.material.TranslucentDrawOrder;
import com.shiroha.mmdskin.render.outline.OutlineRenderPass;
import com.shiroha.mmdskin.render.outline.OutlineRenderDiagnostics;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.world.entity.Entity;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL46C;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;

final class OpenGlModelRenderer {
    private static final Logger logger = LogManager.getLogger();
    private static final IrisBackend IRIS = IrisBackend.current();
    private static final long FIRST_PERSON_DIAGNOSTIC_INTERVAL_NANOS = 5_000_000_000L;
    private static long lastFirstPersonDiagnosticNanos;

    private OpenGlModelRenderer() {
    }

    static void render(OpenGlModelInstance target, Entity entityIn, float entityYaw, float entityPitch,
                       Vector3f entityTrans, PoseStack deliverStack, int packedLight, RenderScene context) {
        RenderPerformanceProfiler profiler = RenderPerformanceProfiler.get();
        boolean samplingEnabled = profiler.isSamplingEnabled();
        if (!samplingEnabled) GpuTimerQueryPool.releasePendingWhenSamplingDisabled();
        try (TranslucentDiagnostics.Scope ignored = TranslucentDiagnostics.beginModel(
                target.nativeModelHandle(), target.getModelName(), "CPU",
                samplingEnabled ? sceneKey(context) : "OTHER");
             var deferredVfxMat = context != null && context.isFirstPerson()
                     ? com.shiroha.mmdskin.render.vfx.VfxRenderCoordinator.openDeferredBodyMaterialIfPresent(target.nativeModelHandle())
                     : null;
             var worldTransparency = WorldTransparencyPipeline.modelScene(context, target.getModelName());
             var effects = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().enter(context, target.getModelName())) {
            renderInternal(target, entityIn, entityYaw, entityPitch, entityTrans, deliverStack, packedLight, context);
        }
    }

    private static String sceneKey(RenderScene context) {
        if (IRIS.isShadowPass()) return "SHADOW";
        if (context == null) return "OTHER";
        if (context.isFirstPerson()) return "FIRST_PERSON";
        if (context.isPaperDoll()) return "PAPERDOLL";
        if (context.isInventoryScene()) return "INVENTORY";
        if (context.isHeldItem() || context.sceneType() == RenderScene.SceneType.ITEM) return "ITEM";
        if (context.sceneType() == RenderScene.SceneType.WORLD) return "WORLD";
        return "OTHER";
    }

    private static void renderInternal(OpenGlModelInstance target, Entity entityIn, float entityYaw, float entityPitch,
                       Vector3f entityTrans, PoseStack deliverStack, int packedLight, RenderScene context) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean isGuiScene = context != null && context.isInventoryScene();
        boolean isVfxProp = context != null && context.isVfxProp();
        target.currentProfileScene = RenderPerformanceProfiler.scene(context);
        LightingHelper.LightData light;
        if (isGuiScene) {
            light = new LightingHelper.LightData(15, 15, 0, 1.0f);
        } else if (isVfxProp) {
            LightingHelper.LightData inherited = com.shiroha.mmdskin.render.vfx.VfxPropRenderScope.currentLightData();
            light = inherited != null ? inherited : LightingHelper.sampleLight(entityIn, minecraft);
        } else {
            light = LightingHelper.sampleLight(entityIn, minecraft);
        }
        var workingQuat = target.workingQuaternion();
        var nativeBackend = target.nativeBackendPort();
        long modelHandle = target.nativeModelHandle();
        boolean firstPersonView = context != null && context.isFirstPerson();

        if (isGuiScene) {
            target.light0Direction.set(0.2f, 0.5f, 1.0f).normalize();
            target.light1Direction.set(-0.2f, 0.5f, 1.0f).normalize();
        } else {
            target.light0Direction.set(1.0f, 0.75f, 0.0f).normalize();
            target.light1Direction.set(-1.0f, 0.75f, 0.0f).normalize();
            // 光照方向使用实体世界 yaw，与模型根的逆向坐标变换配对。
            float yawRad = entityYaw * ((float) Math.PI / 180F);
            target.light0Direction.rotate(workingQuat.identity().rotateY(yawRad));
            target.light1Direction.rotate(workingQuat.identity().rotateY(yawRad));
        }

        if (context == null || context.appliesModelRootTransform()) {
            target.applyModelRootTransform(deliverStack, entityYaw, entityPitch, entityTrans);
            if (!isGuiScene && !IRIS.isShadowPass() && !isVfxProp) {
                var ownerScope = com.shiroha.mmdskin.render.vfx.VfxOwnerScope.current();
                if (ownerScope != null) {
                    ownerScope.markSubmitted(deliverStack.last().pose(), light);
                }
            }
        }

        boolean firstPersonIndexReady = firstPersonView
                && refreshFirstPersonIndices(target, nativeBackend, modelHandle, deliverStack);
        boolean localPlayer = entityIn instanceof net.minecraft.world.entity.player.Player player
                && minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
        double distanceSq = isGuiScene ? 0.0d : RenderPriorityService.get().distanceSqToCamera(entityIn, localPlayer);
        MeshLodPolicy.Decision lodDecision = MeshLodPolicy.resolveForVertices(
                target.lodLevelCount, target.vertexCount, distanceSq,
                localPlayer, firstPersonView, isGuiScene, IRIS.isShadowPass(), IRIS.isShaderPackActive());
        int activeLod = firstPersonIndexReady ? 0 : Math.min(lodDecision.mainLod(), Math.max(0, target.lodLevelCount - 1));
        target.currentMainLod = activeLod;
        target.currentLodDecision = lodDecision;

        target.currentTranslucentOrder = target.translucentOrders.get(isGuiScene, firstPersonIndexReady, activeLod);
        // EBO 与子网格范围必须来自同一份布局；本帧刷新失败时一起回退。
        target.activeIndexBufferObject = firstPersonIndexReady
                ? target.firstPersonIndexBufferObject
                : (target.lodIndexBuffers != null ? target.lodIndexBuffers[activeLod] : target.indexBufferObject);

        updateMaterialMorphIfDirty(target);

        long subMeshTimer = RenderPerformanceProfiler.get().startTimer();
        target.subMeshDataBuf.clear();
        int copiedSubMeshes = nativeBackend.batchGetSubMeshDataForLod(
                modelHandle,
                target.subMeshDataBuf,
                activeLod,
                firstPersonIndexReady);
        RenderPerformanceProfiler.get().recordTransfer(TransferKind.SUB_MESH, (long) copiedSubMeshes * 20L);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_SUB_MESH_FETCH, subMeshTimer);

        boolean useToon = initializeToonShaderIfNeeded(!isGuiScene, context != null && context.isWorldScene());
        if (!useToon && com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().requiresToon()) {
            com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().problem("surface-route",
                    "当前光影输出协议或程序编译未通过，模型效果未应用；可在效果包诊断和客户端日志中检查。");
        }
        int diagnosticFlags = ConfigManager.getIssueDiagnosticFlags();
        if (OutlineRenderDiagnostics.shouldSample(diagnosticFlags, modelHandle, context, System.nanoTime())) {
            target.modelViewMatBuff.clear();
            target.projMatBuff.clear();
            target.composeModelViewMatrix(deliverStack).get(target.modelViewMatBuff);
            RenderSystem.getProjectionMatrix().get(target.projMatBuff);
            target.modelViewMatBuff.position(0);
            target.projMatBuff.position(0);
            OutlineRenderDiagnostics.log(modelHandle, target.getModelName(), "CPU/OpenGL", context,
                    useToon, target.projMatBuff, target.modelViewMatBuff, target.modelScaleValue(),
                    target.subMeshDataBuf, target.subMeshCount,
                    (materialId, baseAlpha) -> diagnosticOutlineAlpha(target, materialId, baseAlpha));
        }
        float toonIntensity = isGuiScene ? 1.0f
                : (IRIS.isShaderPackActive() ? light.intensity() * 0.8f : light.intensity());
        boolean drawQueryStarted = GpuTimerQueryPool.draw().begin();
        if (useToon) {
            long drawTimer = RenderPerformanceProfiler.get().startTimer();
            try {
                renderToon(target, minecraft, light, toonIntensity, deliverStack, !isGuiScene, context);
            } finally {
                if (drawQueryStarted) GpuTimerQueryPool.draw().end();
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
            }
            return;
        }

        long drawTimer = RenderPerformanceProfiler.get().startTimer();
        try {
            renderStandard(target, minecraft, light, deliverStack, isGuiScene, context);
        } finally {
            if (drawQueryStarted) GpuTimerQueryPool.draw().end();
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
        }
    }

    private static boolean refreshFirstPersonIndices(OpenGlModelInstance target,
                                                     com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort nativeBackend,
                                                     long modelHandle,
                                                     PoseStack deliverStack) {
        if (target.firstPersonIndexBufferObject <= 0 || target.firstPersonIndexBuffer == null
                || target.firstPersonMatrixBuffer == null) {
            return false;
        }
        // 传入的矩阵与随后 shader 使用的矩阵完全相同，避免重新推导实体/相机坐标。
        target.firstPersonMatrixFloatBuffer.position(0);
        // 裁剪计算必须与最终着色器使用同一套相机视图矩阵。
        target.composeModelViewMatrix(deliverStack).get(target.firstPersonMatrixFloatBuffer);
        target.firstPersonMatrixFloatBuffer.position(16);
        RenderSystem.getProjectionMatrix().get(target.firstPersonMatrixFloatBuffer);
        target.firstPersonIndexBuffer.clear();
        int indexCount = nativeBackend.refreshFirstPersonIndices(
                modelHandle, target.firstPersonMatrixBuffer, false, target.firstPersonIndexBuffer);
        diagnoseFirstPersonIndices(nativeBackend, modelHandle, indexCount);
        if (indexCount <= 0) {
            return false;
        }
        target.firstPersonIndexBuffer.position(0);
        target.firstPersonIndexBuffer.limit(indexCount * target.indexElementSize);
        // EBO 绑定属于当前 VAO 状态。使用 DSA 上传，避免破坏 Minecraft 动画方块共用的 VAO。
        GL46C.glNamedBufferSubData(target.firstPersonIndexBufferObject, 0, target.firstPersonIndexBuffer);
        RenderPerformanceProfiler.get().recordTransfer(TransferKind.FIRST_PERSON_INDEX,
                (long) indexCount * target.indexElementSize);
        target.firstPersonIndexBuffer.clear();
        return true;
    }

    /** 低频记录最终上传的第一人称几何量，用于区分网格为空与姿态离屏。 */
    private static void diagnoseFirstPersonIndices(
            com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort nativeBackend,
            long modelHandle, int firstPersonIndexCount) {
        if (!ConfigManager.isPhysicsDebugLog()) {
            return;
        }
        long now = System.nanoTime();
        if (now - lastFirstPersonDiagnosticNanos < FIRST_PERSON_DIAGNOSTIC_INTERVAL_NANOS) {
            return;
        }
        lastFirstPersonDiagnosticNanos = now;
        long originalIndexCount = nativeBackend.getIndexCount(modelHandle);
        double ratio = originalIndexCount > 0
                ? (double) firstPersonIndexCount / (double) originalIndexCount
                : 0.0;
        logger.info("MMD 第一人称索引: backend=OpenGL, kept={}, original={}, ratio={}",
                firstPersonIndexCount, originalIndexCount,
                String.format(java.util.Locale.ROOT, "%.4f", ratio));
    }

    private static boolean initializeToonShaderIfNeeded(boolean irisEntityScene, boolean worldScene) {
        // 阴影通道必须保留 Iris 的深度输出程序，跳过 Toon 与描边。
        if (IRIS.isShadowPass() || (!ConfigManager.isToonRenderingEnabled()
                && !com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().requiresToon())) {
            return false;
        }

        if (OpenGlModelInstance.toonShaderCpu == null) {
            synchronized (OpenGlModelInstance.class) {
                if (OpenGlModelInstance.toonShaderCpu == null) {
                    ToonShaderCpu shader = new ToonShaderCpu();
                    if (!shader.init()) {
                        logger.warn("ToonShaderCpu 初始化失败");
                        return false;
                    }
                    OpenGlModelInstance.toonShaderCpu = shader;
                }
            }
        }

        return irisEntityScene
                ? IRIS.prepareToon(OpenGlModelInstance.toonShaderCpu, worldScene)
                : OpenGlModelInstance.toonShaderCpu.selectOutputProfile(
                        com.shiroha.mmdskin.render.shader.ToonOutputProfile.vanilla());
    }

    private static void updateMaterialMorphIfDirty(OpenGlModelInstance target) {
        if (target.materialMorphResultCountValue() <= 0) {
            return;
        }
        long currentRevision = target.nativeUpdateRevisionValue();
        if (target.lastMaterialMorphRevision == currentRevision) {
            RenderPerformanceProfiler.get().recordAvoidedUpload(
                    TransferKind.MATERIAL_MORPH, target.lastMaterialMorphTransferBytes);
            return;
        }

        long timer = RenderPerformanceProfiler.get().startTimer();
        target.loadMaterialMorphResults();
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MATERIAL_MORPH_FETCH, timer);
        target.lastMaterialMorphTransferBytes =
                (long) target.materialMorphResultCountValue() * 56L * Float.BYTES;
        RenderPerformanceProfiler.get().recordTransfer(
                TransferKind.MATERIAL_MORPH, target.lastMaterialMorphTransferBytes);
        target.lastMaterialMorphRevision = currentRevision;
    }

    private static void renderStandard(OpenGlModelInstance target, Minecraft minecraft,
                                       LightingHelper.LightData light, PoseStack deliverStack,
                                       boolean guiScene, RenderScene context) {
        boolean irisActive = IRIS.isShaderPackActive();
        float colorFactor = irisActive ? 1.0f : light.intensity();
        float alphaFactor = target.getGlobalAlpha();
        RenderSystem.setShaderColor(colorFactor, colorFactor, colorFactor, alphaFactor);

        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        boolean shadowPass = IRIS.isShadowPass();
        int shadowDraw = shadowPass ? GL46C.glGetInteger(GL46C.GL_DRAW_FRAMEBUFFER_BINDING) : -1;
        int shadowRead = shadowPass ? GL46C.glGetInteger(GL46C.GL_READ_FRAMEBUFFER_BINDING) : -1;
        ShaderInstance activeShader = null;
        try {
            // 普通混合先设置，随后由 Iris 应用各 G-buffer 的覆盖规则。
            if (!bindActiveShader(target, deliverStack)) return;
            ShaderInstance currentShader = RenderSystem.getShader();
            if (currentShader != null && currentShader.getId() == target.shaderProgram) {
                activeShader = currentShader;
            }
            if (!IRIS.isIrisProgram(activeShader)) {
                RenderSystem.enableBlend();
                RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                        GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE,
                        GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            }
            target.updateLocation(target.shaderProgram);
            uploadDynamicBuffers(target, light.blockLight(), light.skyLight(), light.skyDarken(), irisActive);
            uploadMatrixUniforms(target, deliverStack);
            bindStandardAttributes(target);
            bindCustomShaderAttributes(target);
            // GUI/纸娃娃使用原版实体 shader，不能注入 Iris 世界实体属性。
            if (!guiScene && IRIS.isIrisProgram(activeShader)) bindIrisAttributes(target);
            IRIS.recordEntityDiagnostics(activeShader, light);
            drawSubMeshes(target, minecraft, null, context);
            if (target.shouldRenderPelvisVeil(context)) {
                target.renderPelvisVeil(deliverStack, context, light.intensity(),
                        IRIS.entityColorOutputSlot(activeShader), IRIS.entityColorOutputEncoding(activeShader));
            }
        } finally {
            try {
                clearStandardRenderState(target);
            } finally {
                IRIS.clearProgram(activeShader, shadowDraw, shadowRead);
            }
        }
    }

    private static boolean bindActiveShader(OpenGlModelInstance target, PoseStack deliverStack) {
        int shaderPipelineMode = ClientRenderRuntime.get().renderBackendRegistry().shaderPipelineMode();
        // 自定义 MMD shader 模式也不能覆盖 Iris 的阴影程序。
        if (IRIS.isShadowPass() || shaderPipelineMode == 0) {
            ShaderInstance mcShader = RenderSystem.getShader();
            if (mcShader == null) {
                return false;
            }
            target.shaderProgram = mcShader.getId();
            target.setUniforms(mcShader, deliverStack);
            mcShader.apply();
            GlStateManager._glUseProgram(target.shaderProgram);
            return true;
        }

        if (shaderPipelineMode == 1) {
            target.shaderProgram = OpenGlModelInstance.MMDShaderProgram;
            GlStateManager._glUseProgram(target.shaderProgram);
            return true;
        }

        return false;
    }

    private static void uploadDynamicBuffers(OpenGlModelInstance target, int blockLight, int skyLight,
                                             float skyDarken, boolean irisActive) {
        long currentRevision = target.nativeUpdateRevisionValue();
        if (target.lastPositionRevision != currentRevision) {
            var nativeBackend = target.nativeBackendPort();
            long modelHandle = target.nativeModelHandle();
            int posAndNorSize = target.vertexCount * 12;

            long posData = nativeBackend.getPositionDataAddress(modelHandle);
            nativeBackend.copyNativeDataToBuffer(target.posBuffer, posData, posAndNorSize);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.posBuffer);

            long normalData = nativeBackend.getNormalDataAddress(modelHandle);
            nativeBackend.copyNativeDataToBuffer(target.norBuffer, normalData, posAndNorSize);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.norBuffer);

            if (target.hasUvMorph) {
                int uv0Size = target.vertexCount * 8;
                long uv0Data = nativeBackend.getUvDataAddress(modelHandle);
                nativeBackend.copyNativeDataToBuffer(target.uv0Buffer, uv0Data, uv0Size);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
                GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.uv0Buffer);
            }

            long vertexUploadBytes = (long) posAndNorSize * 2L
                    + (target.hasUvMorph ? (long) target.vertexCount * 8L : 0L);
            RenderPerformanceProfiler.get().recordTransfer(TransferKind.CPU_VERTEX, vertexUploadBytes);

            target.lastPositionRevision = currentRevision;
        } else {
            long avoidedBytes = (long) target.vertexCount * 12L * 2L
                    + (target.hasUvMorph ? (long) target.vertexCount * 8L : 0L);
            RenderPerformanceProfiler.get().recordAvoidedUpload(TransferKind.CPU_VERTEX, avoidedBytes);
        }

        int blockBrightness = LightingHelper.computeBlockBrightness(blockLight);
        int skyBrightness = LightingHelper.computeSkyBrightness(skyLight, skyDarken, irisActive);
        uploadLightBufferIfNeeded(target, blockBrightness, skyBrightness);
    }

    private static void uploadLightBufferIfNeeded(OpenGlModelInstance target, int blockBrightness, int skyBrightness) {
        if (target.lastBlockBrightness == blockBrightness && target.lastSkyBrightness == skyBrightness) {
            return;
        }

        target.uv2Buffer.clear();
        target.uv2Buffer.putInt(0, blockBrightness);
        target.uv2Buffer.putInt(4, skyBrightness);
        target.uv2Buffer.position(0);
        target.uv2Buffer.limit(8);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
        GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.uv2Buffer);
        RenderPerformanceProfiler.get().recordTransfer(TransferKind.LIGHT, 8L);
        target.lastBlockBrightness = blockBrightness;
        target.lastSkyBrightness = skyBrightness;
    }

    private static void uploadMatrixUniforms(OpenGlModelInstance target, PoseStack deliverStack) {
        target.modelViewMatBuff.clear();
        target.projMatBuff.clear();
        target.composeModelViewMatrix(deliverStack).get(target.modelViewMatBuff);
        RenderSystem.getProjectionMatrix().get(target.projMatBuff);

        if (target.modelViewLocation != -1) {
            RenderSystem.glUniformMatrix4(target.modelViewLocation, false, target.modelViewMatBuff);
        }
        if (target.projMatLocation != -1) {
            RenderSystem.glUniformMatrix4(target.projMatLocation, false, target.projMatBuff);
        }
        if (target.K_modelViewLocation != -1) {
            RenderSystem.glUniformMatrix4(target.K_modelViewLocation, false, target.modelViewMatBuff);
        }
        if (target.K_projMatLocation != -1) {
            RenderSystem.glUniformMatrix4(target.K_projMatLocation, false, target.projMatBuff);
        }

        if (target.light0Location != -1) {
            target.light0Buff.clear();
            target.light0Buff.put(target.light0Direction.x);
            target.light0Buff.put(target.light0Direction.y);
            target.light0Buff.put(target.light0Direction.z);
            target.light0Buff.flip();
            RenderSystem.glUniform3(target.light0Location, target.light0Buff);
        }
        if (target.light1Location != -1) {
            target.light1Buff.clear();
            target.light1Buff.put(target.light1Direction.x);
            target.light1Buff.put(target.light1Direction.y);
            target.light1Buff.put(target.light1Direction.z);
            target.light1Buff.flip();
            RenderSystem.glUniform3(target.light1Location, target.light1Buff);
        }
        if (target.sampler0Location != -1) {
            GL46C.glUniform1i(target.sampler0Location, 0);
        }
        boolean minecraftProgram = RenderSystem.getShader() != null
                && RenderSystem.getShader().getId() == target.shaderProgram;
        if (!minecraftProgram && target.sampler1Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE1);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.sampler1Location, 1);
        }
        if (!minecraftProgram && target.sampler2Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE2);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.sampler2Location, 2);
        }
    }

    private static void bindStandardAttributes(OpenGlModelInstance target) {
        if (target.uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.uv2Location, 2, GL46C.GL_INT, 0, 0);
            GL46C.glVertexAttribDivisor(target.uv2Location, 1);
        }
        if (target.colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glVertexAttribDivisor(target.colorLocation, 1);
        }
        if (target.positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv1Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            boolean mcProgram = RenderSystem.getShader() != null && RenderSystem.getShader().getId() == target.shaderProgram;
            GL46C.glVertexAttribIPointer(target.uv1Location, 2, GL46C.GL_INT, 0, mcProgram ? 8L : 0L);
            GL46C.glVertexAttribDivisor(target.uv1Location, 1);
        }

        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.activeIndexBufferObject);
    }

    private static void bindCustomShaderAttributes(OpenGlModelInstance target) {
        if (target.K_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.K_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.K_uv2Location, 2, GL46C.GL_INT, 0, 0);
            GL46C.glVertexAttribDivisor(target.K_uv2Location, 1);
        }
        if (target.K_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.K_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.K_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.K_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.K_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.K_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.K_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.K_projMatLocation != -1) {
            target.projMatBuff.position(0);
            RenderSystem.glUniformMatrix4(target.K_projMatLocation, false, target.projMatBuff);
        }
        if (target.K_modelViewLocation != -1) {
            target.modelViewMatBuff.position(0);
            RenderSystem.glUniformMatrix4(target.K_modelViewLocation, false, target.modelViewMatBuff);
        }
        if (target.K_sampler0Location != -1) {
            GL46C.glUniform1i(target.K_sampler0Location, 0);
        }
        if (target.K_sampler2Location != -1) {
            RenderSystem.activeTexture(GL46C.GL_TEXTURE2);
            RenderSystem.bindTexture(target.lightMapMaterial.tex);
            GL46C.glUniform1i(target.K_sampler2Location, 2);
        }
        if (target.KAIMyLocationV != -1) {
            GL46C.glUniform1i(target.KAIMyLocationV, 1);
        }
        if (target.KAIMyLocationF != -1) {
            GL46C.glUniform1i(target.KAIMyLocationF, 1);
        }
    }

    private static void bindIrisAttributes(OpenGlModelInstance target) {
        if (target.I_uv1Location != -1) {
            // 单次非实例绘制也只读第 0 实例，避免改全局常量属性。
            GL46C.glEnableVertexAttribArray(target.I_uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv1Location, 2, GL46C.GL_INT, 0, 8L);
            GL46C.glVertexAttribDivisor(target.I_uv1Location, 1);
        }
        if (target.I_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv2Location, 2, GL46C.GL_INT, 0, 0);
            GL46C.glVertexAttribDivisor(target.I_uv2Location, 1);
        }
        if (target.I_colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.I_colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glVertexAttribDivisor(target.I_colorLocation, 1);
        }
        if (target.I_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(target.I_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(target.I_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.I_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(target.I_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
    }

    private static void drawSubMeshes(OpenGlModelInstance target, Minecraft minecraft) {
        drawSubMeshes(target, minecraft, null, null);
    }

    private static void drawSubMeshes(OpenGlModelInstance target, Minecraft minecraft, ToonShaderBase eyeShader, RenderScene context) {
        long timer = RenderPerformanceProfiler.get().startTimer();
        try {
        int missingTextureId = minecraft.getTextureManager()
                .getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE)
                .getId();
        boolean firstPerson = GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING) == target.firstPersonIndexBufferObject;
        boolean guiScene = context != null && context.isInventoryScene();
        boolean paperDoll = context != null && context.isPaperDoll();
        var cpuInputs = TranslucentDrawOrder.Inputs.cpu(
                target.posBuffer, target.vertexBufferObject, target.vertexCount, target.modelViewMatBuff,
                target.projMatBuff, target.nativeUpdateRevisionValue(),
                firstPerson,
                target.uv0Buffer, target.texcoordBufferObject, target.hasUvMorph);
        if (!firstPerson && target.lodIndexCpuBuffers != null && target.currentMainLod < target.lodIndexCpuBuffers.length) {
            cpuInputs = cpuInputs.withIndices(target.lodIndexCpuBuffers[target.currentMainLod], (long) target.currentMainLod);
        }
        SubMeshDrawHelper.draw(
                target.subMeshDataBuf,
                target.subMeshCount,
                target.indexElementSize,
                target.indexType,
                materialId -> target.mats[materialId].tex == 0 ? missingTextureId : target.mats[materialId].tex,
                target::effectiveMaterialAlpha,
                target.mats,
                target.materialMorphData(),
                IRIS.isShadowPass(),
                materialId -> {
                    if (eyeShader != null) {
                        var material = target.mats[materialId];
                        eyeShader.setEyeMaterialMask(material == null ? 0.0f : material.eyeEmissionMaskMode());
                    }
                }, target.currentTranslucentOrder,
                cpuInputs, guiScene, paperDoll);
        } finally {
            RenderPerformanceProfiler.get().endTimer(target.currentProfileScene.bodySection, timer);
        }
    }

    private static void clearStandardRenderState(OpenGlModelInstance target) {
        if (target.KAIMyLocationV != -1) GL46C.glUniform1i(target.KAIMyLocationV, 0);
        if (target.KAIMyLocationF != -1) GL46C.glUniform1i(target.KAIMyLocationF, 0);

        if (target.positionLocation != -1) GL46C.glDisableVertexAttribArray(target.positionLocation);
        if (target.normalLocation != -1) GL46C.glDisableVertexAttribArray(target.normalLocation);
        if (target.uv0Location != -1) GL46C.glDisableVertexAttribArray(target.uv0Location);
        if (target.uv1Location != -1) {
            GL46C.glDisableVertexAttribArray(target.uv1Location);
            GL46C.glVertexAttribDivisor(target.uv1Location, 0);
        }
        if (target.uv2Location != -1) {
            GL46C.glDisableVertexAttribArray(target.uv2Location);
            GL46C.glVertexAttribDivisor(target.uv2Location, 0);
        }
        if (target.colorLocation != -1) {
            GL46C.glDisableVertexAttribArray(target.colorLocation);
            GL46C.glVertexAttribDivisor(target.colorLocation, 0);
        }
        if (target.K_positionLocation != -1) GL46C.glDisableVertexAttribArray(target.K_positionLocation);
        if (target.K_normalLocation != -1) GL46C.glDisableVertexAttribArray(target.K_normalLocation);
        if (target.K_uv0Location != -1) GL46C.glDisableVertexAttribArray(target.K_uv0Location);
        if (target.K_uv2Location != -1) {
            GL46C.glDisableVertexAttribArray(target.K_uv2Location);
            GL46C.glVertexAttribDivisor(target.K_uv2Location, 0);
        }
        if (target.I_positionLocation != -1) GL46C.glDisableVertexAttribArray(target.I_positionLocation);
        if (target.I_normalLocation != -1) GL46C.glDisableVertexAttribArray(target.I_normalLocation);
        if (target.I_uv0Location != -1) GL46C.glDisableVertexAttribArray(target.I_uv0Location);
        if (target.I_uv1Location != -1) {
            GL46C.glDisableVertexAttribArray(target.I_uv1Location);
            GL46C.glVertexAttribDivisor(target.I_uv1Location, 0);
        }
        if (target.I_uv2Location != -1) {
            GL46C.glDisableVertexAttribArray(target.I_uv2Location);
            GL46C.glVertexAttribDivisor(target.I_uv2Location, 0);
        }
        if (target.I_colorLocation != -1) {
            GL46C.glDisableVertexAttribArray(target.I_colorLocation);
            GL46C.glVertexAttribDivisor(target.I_colorLocation, 0);
        }
        // 先解绑 VAO，再解绑缓冲区，避免污染 VAO 内部的 EBO 绑定
        GL46C.glBindVertexArray(0);
        GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
        GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, 0);
        RenderSystem.activeTexture(GL46C.GL_TEXTURE0);

        // 严格恢复 Blaze3D 的默认面剔除与混合状态，避免方块实体以双面无剔除或 Alpha 混合模式渲染
        RenderSystem.enableCull();
        GL46C.glCullFace(GL46C.GL_BACK);
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
    }

    private static void renderToon(OpenGlModelInstance target, Minecraft minecraft, LightingHelper.LightData light, float lightIntensity,
                                   PoseStack deliverStack, boolean irisEntityScene, RenderScene context) {
        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        // Iris 全局开启不代表 GUI 当前 shader 是 Iris 实体程序。
        ShaderInstance irisShader = irisEntityScene ? IRIS.preparedEntityShader() : null;
        ShaderInstance hostShader = irisShader != null ? irisShader : RenderSystem.getShader();
        try {
            if (irisShader != null) {
                target.setUniforms(irisShader, deliverStack);
                irisShader.apply();
            }

            long currentRevision = target.nativeUpdateRevisionValue();
            if (target.lastPositionRevision != currentRevision) {
                var nativeBackend = target.nativeBackendPort();
                long modelHandle = target.nativeModelHandle();
                int posAndNorSize = target.vertexCount * 12;
                long posData = nativeBackend.getPositionDataAddress(modelHandle);
                nativeBackend.copyNativeDataToBuffer(target.posBuffer, posData, posAndNorSize);
                long normalData = nativeBackend.getNormalDataAddress(modelHandle);
                nativeBackend.copyNativeDataToBuffer(target.norBuffer, normalData, posAndNorSize);

                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
                GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.posBuffer);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
                GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.norBuffer);
                if (target.hasUvMorph) {
                    int uv0Size = target.vertexCount * 8;
                    long uv0Data = nativeBackend.getUvDataAddress(modelHandle);
                    nativeBackend.copyNativeDataToBuffer(target.uv0Buffer, uv0Data, uv0Size);
                    GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
                    GL46C.glBufferSubData(GL46C.GL_ARRAY_BUFFER, 0, target.uv0Buffer);
                }

                long vertexUploadBytes = (long) posAndNorSize * 2L
                        + (target.hasUvMorph ? (long) target.vertexCount * 8L : 0L);
                RenderPerformanceProfiler.get().recordTransfer(TransferKind.CPU_VERTEX, vertexUploadBytes);

                target.lastPositionRevision = currentRevision;
            } else {
                long avoidedBytes = (long) target.vertexCount * 12L * 2L
                        + (target.hasUvMorph ? (long) target.vertexCount * 8L : 0L);
                RenderPerformanceProfiler.get().recordAvoidedUpload(TransferKind.CPU_VERTEX, avoidedBytes);
            }

            target.modelViewMatBuff.clear();
            target.projMatBuff.clear();
            target.composeModelViewMatrix(deliverStack).get(target.modelViewMatBuff);
            RenderSystem.getProjectionMatrix().get(target.projMatBuff);
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.activeIndexBufferObject);

            renderToonMainPass(target, minecraft, lightIntensity, light, irisShader, context);

            var fxRuntime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
            boolean styleActive = fxRuntime != null && fxRuntime.enabled() && fxRuntime.program().hasStylePack();
            if ((OpenGlModelInstance.toonConfig.isOutlineEnabled() || (styleActive && fxRuntime.needsStyleOutline()))
                    && (context == null || context.allowsOutline())) {
                renderOutlinePass(target, context != null && context.isInventoryScene());
            }
            if (target.shouldRenderPelvisVeil(context)) {
                target.renderPelvisVeil(deliverStack, context, light.intensity(),
                        OpenGlModelInstance.toonShaderCpu.getOutlineColorSlot(),
                        OpenGlModelInstance.toonShaderCpu.getColorOutputEncoding());
            }
        } finally {
            try {
                // 原版宿主也须清理程序缓存，保证 Toon 之后的 apply 会重新绑定。
                OpenGlModelInstance.toonShaderCpu.releaseTerrainShadowBinding();
                IRIS.clearProgram(hostShader, -1, -1);
            } finally {
                GL46C.glBindVertexArray(0);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, 0);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, 0);
                GL46C.glUseProgram(0);
                RenderSystem.activeTexture(GL46C.GL_TEXTURE0);

                RenderSystem.enableCull();
                GL46C.glCullFace(GL46C.GL_BACK);
                RenderSystem.depthMask(true);
                RenderSystem.enableDepthTest();
                RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
                RenderSystem.defaultBlendFunc();
                RenderSystem.disableBlend();
                RenderSystem.setShaderColor(1.0f, 1.0f, 1.0f, 1.0f);
            }
        }
    }

    private static void renderOutlinePass(OpenGlModelInstance target, boolean guiScene) {
        MeshLodPolicy.Decision decision = target.currentLodDecision;
        if (decision != null && decision.skipOutline()) {
            return;
        }
        boolean firstPerson = target.activeIndexBufferObject == target.firstPersonIndexBufferObject;
        int outlineLod = firstPerson ? 0 : (decision != null
                ? Math.min(decision.outlineLod(), Math.max(0, target.lodLevelCount - 1))
                : target.currentMainLod);
        boolean splitOutline = !guiScene && (decision == null || decision.allowSplitOutline());
        boolean allowSupersampling = !guiScene && (decision == null || decision.allowOutlineSupersampling());
        boolean switchLod = !firstPerson
                && outlineLod != target.currentMainLod
                && target.outlineSubMeshDataBuf != null
                && target.lodIndexBuffers != null
                && outlineLod < target.lodIndexBuffers.length;

        long timer = RenderPerformanceProfiler.get().startTimer();
        int prevEbo = target.activeIndexBufferObject;
        ByteBuffer outlineSubMeshes = target.subMeshDataBuf;
        try {
            if (switchLod) {
                target.outlineSubMeshDataBuf.clear();
                target.nativeBackendPort().batchGetSubMeshDataForLod(
                        target.nativeModelHandle(), target.outlineSubMeshDataBuf, outlineLod, false);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.lodIndexBuffers[outlineLod]);
                outlineSubMeshes = target.outlineSubMeshDataBuf;
            }
            OutlineRenderPass.drawModel(OpenGlModelInstance.toonShaderCpu, new OutlineRenderPass.Inputs(
                    target.vertexBufferObject, target.normalBufferObject, target.texcoordBufferObject, outlineSubMeshes,
                    target.subMeshCount, target.indexElementSize, target.indexType,
                    target.projMatBuff, target.modelViewMatBuff, target.modelScaleValue(), target.edgeScaleBufferObject),
                    (materialId, baseAlpha) -> materialId >= 0 && materialId < target.mats.length
                            ? target.effectiveMaterialAlpha(materialId, baseAlpha) : 0.0f,
                    materialId -> materialId >= 0 && materialId < target.mats.length ? target.mats[materialId] : null,
                    splitOutline, allowSupersampling);
        } finally {
            if (switchLod) {
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, prevEbo);
            }
            RenderPerformanceProfiler.get().endTimer(target.currentProfileScene.outlineSection, timer);
        }
    }

    private static void renderToonMainPass(OpenGlModelInstance target, Minecraft minecraft, float lightIntensity,
                                          LightingHelper.LightData light, ShaderInstance irisShader, RenderScene context) {
        OpenGlModelInstance.toonShaderCpu.useMain();
        int posLoc = OpenGlModelInstance.toonShaderCpu.getPositionLocation();
        int norLoc = OpenGlModelInstance.toonShaderCpu.getNormalLocation();
        int uvLoc = OpenGlModelInstance.toonShaderCpu.getUv0Location();

        if (posLoc != -1) {
            GL46C.glEnableVertexAttribArray(posLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.vertexBufferObject);
            GL46C.glVertexAttribPointer(posLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (norLoc != -1) {
            GL46C.glEnableVertexAttribArray(norLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.normalBufferObject);
            GL46C.glVertexAttribPointer(norLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (uvLoc != -1) {
            GL46C.glEnableVertexAttribArray(uvLoc);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.texcoordBufferObject);
            GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
        }

        OpenGlModelInstance.toonShaderCpu.setProjectionMatrix(target.projMatBuff);
        OpenGlModelInstance.toonShaderCpu.setModelViewMatrix(target.modelViewMatBuff);
        ToonRenderHelper.setupToonUniforms(OpenGlModelInstance.toonShaderCpu, lightIntensity, target.light0Direction, target.getGlobalAlpha());
        target.setupToonTerrainShadow(OpenGlModelInstance.toonShaderCpu, context);
        OpenGlModelInstance.toonShaderCpu.setEnvironmentLighting(irisShader == null ? 0 : irisShader.getId(),
                irisShader, light.blockLight(), light.skyLight());

        try {
            var fxRuntime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
            boolean styleActive = fxRuntime != null && fxRuntime.enabled() && fxRuntime.program().hasStylePack();
            boolean allowScreenSpaceStyle = context == null || !context.isInventoryScene();
            target.bindEyeEmission(OpenGlModelInstance.toonShaderCpu, target.vertexCount,
                    OpenGlModelInstance.toonConfig.getEyeEmission(),
                    OpenGlModelInstance.toonConfig.getEyeEmission() > 0.0f || styleActive);
            boolean hasThroughHair = allowScreenSpaceStyle && styleActive && fxRuntime.needsStyleThroughHair()
                    && SubMeshDrawHelper.hasAnyStyleThroughHair(target.subMeshDataBuf, target.subMeshCount,
                            target.mats, target::effectiveMaterialAlpha, target.materialMorphData());
            boolean hasStyleHair = allowScreenSpaceStyle && styleActive && fxRuntime.needsStyleHairDepth()
                    && SubMeshDrawHelper.hasAnyStyleHair(target.subMeshDataBuf, target.subMeshCount,
                            target.mats, target::effectiveMaterialAlpha, target.materialMorphData());
            Runnable fullDepthDraw = allowScreenSpaceStyle && styleActive
                    && (fxRuntime.program().hasStyleDepthRim() || hasThroughHair)
                    ? () -> drawSkinGlow(target, minecraft, true) : null;
            Runnable hairDepthDraw = hasStyleHair ? () -> drawStyleHairDepth(target, minecraft) : null;
            try (var styleDepth = allowScreenSpaceStyle
                    ? com.shiroha.mmdskin.render.outline.StyleDepthPass.open(
                            OpenGlModelInstance.toonShaderCpu, fullDepthDraw, hairDepthDraw)
                    : null) {
                drawSubMeshes(target, minecraft, OpenGlModelInstance.toonShaderCpu, context);
                if (hasThroughHair) {
                    drawStyleThroughHair(target, minecraft);
                }
                if (allowScreenSpaceStyle
                        && (OpenGlModelInstance.toonConfig.getSkinEmission() > 0.0f
                                || (styleActive && fxRuntime.program().hasStyleGlow()))
                        && SubMeshDrawHelper.hasAnySkinOrNeonGlow(target.subMeshDataBuf, target.subMeshCount,
                                target.mats, target::effectiveMaterialAlpha, target.materialMorphData())) {
                    com.shiroha.mmdskin.render.outline.SkinGlowPass.draw(OpenGlModelInstance.toonShaderCpu,
                            () -> drawSkinGlow(target, minecraft, true),
                            () -> drawSkinGlow(target, minecraft, false));
                }
            }
        } finally {
            try {
                target.clearEyeEmission(OpenGlModelInstance.toonShaderCpu);
            } finally {
                if (posLoc != -1) GL46C.glDisableVertexAttribArray(posLoc);
                if (norLoc != -1) GL46C.glDisableVertexAttribArray(norLoc);
                if (uvLoc != -1) GL46C.glDisableVertexAttribArray(uvLoc);
            }
        }
    }

    private static void drawSkinGlow(OpenGlModelInstance target, Minecraft minecraft, boolean depthOnly) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        boolean firstPerson = target.activeIndexBufferObject == target.firstPersonIndexBufferObject;
        MeshLodPolicy.Decision decision = target.currentLodDecision;
        int depthLod = !firstPerson && depthOnly && decision != null
                ? Math.min(decision.outlineLod(), Math.max(0, target.lodLevelCount - 1))
                : target.currentMainLod;
        boolean switchLod = depthOnly && !firstPerson
                && depthLod != target.currentMainLod
                && target.outlineSubMeshDataBuf != null
                && target.lodIndexBuffers != null
                && depthLod < target.lodIndexBuffers.length;
        ByteBuffer subMeshes = target.subMeshDataBuf;
        try {
            if (switchLod) {
                target.outlineSubMeshDataBuf.clear();
                target.nativeBackendPort().batchGetSubMeshDataForLod(
                        target.nativeModelHandle(), target.outlineSubMeshDataBuf, depthLod, false);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.lodIndexBuffers[depthLod]);
                subMeshes = target.outlineSubMeshDataBuf;
            }
            SubMeshDrawHelper.drawSkinGlow(subMeshes, target.subMeshCount, target.indexElementSize,
                    target.indexType, id -> target.mats[id].tex == 0 ? missing : target.mats[id].tex,
                    target::effectiveMaterialAlpha, target.mats, target.materialMorphData(), depthOnly);
        } finally {
            if (switchLod) {
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.activeIndexBufferObject);
            }
        }
    }

    private static void drawStyleHairDepth(OpenGlModelInstance target, Minecraft minecraft) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        boolean firstPerson = target.activeIndexBufferObject == target.firstPersonIndexBufferObject;
        MeshLodPolicy.Decision decision = target.currentLodDecision;
        int depthLod = !firstPerson && decision != null
                ? Math.min(decision.outlineLod(), Math.max(0, target.lodLevelCount - 1))
                : target.currentMainLod;
        boolean switchLod = !firstPerson
                && depthLod != target.currentMainLod
                && target.outlineSubMeshDataBuf != null
                && target.lodIndexBuffers != null
                && depthLod < target.lodIndexBuffers.length;
        ByteBuffer subMeshes = target.subMeshDataBuf;
        try {
            if (switchLod) {
                target.outlineSubMeshDataBuf.clear();
                target.nativeBackendPort().batchGetSubMeshDataForLod(
                        target.nativeModelHandle(), target.outlineSubMeshDataBuf, depthLod, false);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.lodIndexBuffers[depthLod]);
                subMeshes = target.outlineSubMeshDataBuf;
            }
            SubMeshDrawHelper.drawStyleHairDepth(subMeshes, target.subMeshCount, target.indexElementSize,
                    target.indexType, id -> target.mats[id].tex == 0 ? missing : target.mats[id].tex,
                    target::effectiveMaterialAlpha, target.mats, target.materialMorphData());
        } finally {
            if (switchLod) {
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.activeIndexBufferObject);
            }
        }
    }

    private static void drawStyleThroughHair(OpenGlModelInstance target, Minecraft minecraft) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        SubMeshDrawHelper.drawStyleThroughHair(target.subMeshDataBuf, target.subMeshCount, target.indexElementSize,
                target.indexType, id -> target.mats[id].tex == 0 ? missing : target.mats[id].tex,
                target::effectiveMaterialAlpha, target.mats, target.materialMorphData());
    }

    private static float diagnosticOutlineAlpha(OpenGlModelInstance target, int id, float baseAlpha) {
        if (id < 0 || id >= target.mats.length) return 0.0f;
        var material = target.mats[id];
        return material != null && material.isFacialFeature() ? 0.0f : target.effectiveMaterialAlpha(id, baseAlpha);
    }
}
