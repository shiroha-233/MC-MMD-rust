package com.shiroha.mmdskin.render.backend.gpu;

import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferUploader;
import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.config.ConfigManager;
import com.shiroha.mmdskin.render.port.IrisBackend;
import com.shiroha.mmdskin.render.material.SubMeshDrawHelper;
import com.shiroha.mmdskin.render.material.TranslucentDrawOrder;
import com.shiroha.mmdskin.render.outline.OutlineRenderPass;
import com.shiroha.mmdskin.render.outline.OutlineRenderDiagnostics;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.pipeline.GpuTimerQueryPool;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler;
import com.shiroha.mmdskin.render.pipeline.RenderPerformanceProfiler.TransferKind;
import com.shiroha.mmdskin.render.pipeline.TranslucentDiagnostics;
import com.shiroha.mmdskin.render.pipeline.transparency.WorldTransparencyPipeline;
import com.shiroha.mmdskin.render.policy.MeshLodPolicy;
import com.shiroha.mmdskin.render.policy.RenderPriorityService;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.render.shader.SkinningComputeShader;
import com.shiroha.mmdskin.render.shader.ToonRenderHelper;
import com.shiroha.mmdskin.render.shader.ToonShaderCpu;
import com.shiroha.mmdskin.render.shader.ToonShaderBase;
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

/** 文件职责：执行 GPU skinning 模型实例的渲染流程。 */
final class GpuSkinningModelRenderer {
    private static final Logger logger = LogManager.getLogger();
    private static final IrisBackend IRIS = IrisBackend.current();
    private static final long FIRST_PERSON_DIAGNOSTIC_INTERVAL_NANOS = 5_000_000_000L;
    private static long lastFirstPersonDiagnosticNanos;

    private GpuSkinningModelRenderer() {
    }

    static void render(GpuSkinningModelInstance target,
                       Entity entityIn,
                       float entityYaw,
                       float entityPitch,
                       Vector3f entityTrans,
                       PoseStack deliverStack,
                       RenderScene context) {
        RenderPerformanceProfiler profiler = RenderPerformanceProfiler.get();
        boolean samplingEnabled = profiler.isSamplingEnabled();
        if (!samplingEnabled) GpuTimerQueryPool.releasePendingWhenSamplingDisabled();
        try (TranslucentDiagnostics.Scope ignored = TranslucentDiagnostics.beginModel(
                target.nativeModelHandle(), target.getModelName(), "GPU_COMPUTE",
                samplingEnabled ? sceneKey(context) : "OTHER");
             var deferredVfxMat = context != null && context.isFirstPerson()
                     ? com.shiroha.mmdskin.render.vfx.VfxRenderCoordinator.openDeferredBodyMaterialIfPresent(target.nativeModelHandle())
                     : null;
             var worldTransparency = WorldTransparencyPipeline.modelScene(context, target.getModelName());
             var effects = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().enter(context, target.getModelName())) {
            renderInternal(target, entityIn, entityYaw, entityPitch, entityTrans, deliverStack, context);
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

    private static void renderInternal(GpuSkinningModelInstance target,
                       Entity entityIn,
                       float entityYaw,
                       float entityPitch,
                       Vector3f entityTrans,
                       PoseStack deliverStack,
                       RenderScene context) {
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

        boolean firstPersonView = context != null && context.isFirstPerson();
        boolean localPlayer = entityIn instanceof net.minecraft.world.entity.player.Player player
                && minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
        double distanceSq = isGuiScene ? 0.0d : RenderPriorityService.get().distanceSqToCamera(entityIn, localPlayer);
        MeshLodPolicy.Decision lodDecision = MeshLodPolicy.resolveForVertices(
                target.lodLevelCount, target.vertexCount, distanceSq,
                localPlayer, firstPersonView, isGuiScene, IRIS.isShadowPass(), IRIS.isShaderPackActive());
        int activeLod = firstPersonView ? 0 : Math.min(lodDecision.mainLod(), Math.max(0, target.lodLevelCount - 1));
        target.currentMainLod = activeLod;
        target.currentLodDecision = lodDecision;

        updateGpuStateIfDirty(target, nativeBackend, modelHandle, activeLod);
        boolean firstPersonIndexReady = firstPersonView
                && refreshFirstPersonIndices(target, nativeBackend, modelHandle, deliverStack);
        refreshSubMeshData(target, nativeBackend, modelHandle, activeLod, firstPersonIndexReady);
        target.currentTranslucentOrder = target.translucentOrders.get(isGuiScene, firstPersonIndexReady, activeLod);

        boolean useToon = initializeToonShaderIfNeeded(!isGuiScene, context != null && context.isWorldScene());
        if (!useToon && com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().requiresToon()) {
            com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().problem("surface-route",
                    "当前光影输出协议或程序编译未通过，模型效果未应用；可在效果包诊断和客户端日志中检查。");
        }
        float toonIntensity = isGuiScene ? 1.0f
                : (IRIS.isShaderPackActive() ? light.intensity() * 0.8f : light.intensity());

        target.modelViewMatBuff.clear();
        target.projMatBuff.clear();
        target.composeModelViewMatrix(deliverStack).get(target.modelViewMatBuff);
        RenderSystem.getProjectionMatrix().get(target.projMatBuff);

        if (OutlineRenderDiagnostics.shouldSample(ConfigManager.getIssueDiagnosticFlags(), modelHandle,
                context, System.nanoTime())) {
            target.modelViewMatBuff.position(0);
            target.projMatBuff.position(0);
            OutlineRenderDiagnostics.log(modelHandle, target.getModelName(), "GPU/Compute", context,
                    useToon && GpuSkinningModelInstance.toonShaderCpu != null
                            && GpuSkinningModelInstance.toonShaderCpu.isInitialized(),
                    target.projMatBuff, target.modelViewMatBuff, target.modelScaleValue(),
                    target.subMeshDataBuf, target.subMeshCount,
                    (materialId, baseAlpha) -> diagnosticOutlineAlpha(target, materialId, baseAlpha));
        }

        target.currentDeliverStack = deliverStack;

        long drawTimer = RenderPerformanceProfiler.get().startTimer();
        boolean drawQueryStarted = GpuTimerQueryPool.draw().begin();
        try {
            if (useToon && GpuSkinningModelInstance.toonShaderCpu != null && GpuSkinningModelInstance.toonShaderCpu.isInitialized()) {
                renderToon(target, minecraft, light, toonIntensity, firstPersonIndexReady, !isGuiScene, context);
            } else {
                renderNormal(target, minecraft, light, firstPersonIndexReady, deliverStack, isGuiScene, context);
            }
        } finally {
            if (drawQueryStarted) GpuTimerQueryPool.draw().end();
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_DRAW, drawTimer);
        }
    }

    private static boolean refreshFirstPersonIndices(GpuSkinningModelInstance target,
                                                     NativeRenderBackendPort nativeBackend,
                                                     long modelHandle,
                                                     PoseStack deliverStack) {
        if (target.firstPersonIndexBufferObject <= 0 || target.firstPersonIndexBuffer == null
                || target.firstPersonMatrixBuffer == null) {
            return false;
        }
        // Rust 只局部蒙皮预计算的头颈候选，避免 GPU readback。
        target.firstPersonMatrixFloatBuffer.position(0);
        // 裁剪计算必须与最终着色器使用同一套相机视图矩阵。
        target.composeModelViewMatrix(deliverStack).get(target.firstPersonMatrixFloatBuffer);
        target.firstPersonMatrixFloatBuffer.position(16);
        RenderSystem.getProjectionMatrix().get(target.firstPersonMatrixFloatBuffer);
        target.firstPersonIndexBuffer.clear();
        int indexCount = nativeBackend.refreshFirstPersonIndices(
                modelHandle, target.firstPersonMatrixBuffer, true, target.firstPersonIndexBuffer);
        diagnoseFirstPersonIndices(nativeBackend, modelHandle, indexCount);
        if (indexCount <= 0) {
            return false;
        }
        target.firstPersonIndexBuffer.position(0);
        target.firstPersonIndexBuffer.limit(indexCount * target.indexElementSize);
        // EBO 绑定属于当前 VAO 状态。此处发生在绑定 MMD VAO 之前，不能污染 Minecraft 正在使用的 VAO。
        GL46C.glNamedBufferSubData(target.firstPersonIndexBufferObject, 0, target.firstPersonIndexBuffer);
        target.firstPersonIndexRevision++;
        RenderPerformanceProfiler.get().recordTransfer(TransferKind.FIRST_PERSON_INDEX,
                (long) indexCount * target.indexElementSize);
        return true;
    }

    /** 低频记录最终上传的第一人称几何量，用于区分网格为空与姿态离屏。 */
    private static void diagnoseFirstPersonIndices(NativeRenderBackendPort nativeBackend,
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
        logger.info("MMD 第一人称索引: backend=GPU, kept={}, original={}, ratio={}",
                firstPersonIndexCount, originalIndexCount,
                String.format(java.util.Locale.ROOT, "%.4f", ratio));
    }

    private static boolean initializeToonShaderIfNeeded(boolean irisEntityScene, boolean worldScene) {
        // 阴影通道复用 Iris 程序；GPU 蒙皮结果仍作为普通顶点输入。
        if (IRIS.isShadowPass() || (!ConfigManager.isToonRenderingEnabled()
                && !com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.get().requiresToon())) {
            return false;
        }
        if (GpuSkinningModelInstance.toonShaderCpu == null) {
            synchronized (GpuSkinningModelInstance.class) {
                if (GpuSkinningModelInstance.toonShaderCpu == null) {
                    ToonShaderCpu shader = new ToonShaderCpu();
                    if (!shader.init()) {
                        logger.warn("ToonShaderCpu initialization failed, falling back to standard shading");
                        return false;
                    }
                    GpuSkinningModelInstance.toonShaderCpu = shader;
                }
            }
        }
        return irisEntityScene
                ? IRIS.prepareToon(GpuSkinningModelInstance.toonShaderCpu, worldScene)
                : GpuSkinningModelInstance.toonShaderCpu.selectOutputProfile(
                        com.shiroha.mmdskin.render.shader.ToonOutputProfile.vanilla());
    }

    private static void updateGpuStateIfDirty(GpuSkinningModelInstance target,
                                              NativeRenderBackendPort nativeBackend,
                                              long modelHandle,
                                              int requiredLod) {
        long currentRevision = target.nativeUpdateRevisionValue();
        boolean needsUpload = target.lodTracker.needsUpload(currentRevision);
        boolean needsSkinning = target.lodTracker.needsSkinning(currentRevision, requiredLod);

        if (!needsUpload) {
            RenderPerformanceProfiler profiler = RenderPerformanceProfiler.get();
            profiler.recordAvoidedUpload(TransferKind.BONE, target.lastBoneUploadBytes);
            profiler.recordAvoidedUpload(TransferKind.VERTEX_MORPH, target.lastVertexMorphUploadBytes);
            profiler.recordAvoidedUpload(TransferKind.UV_MORPH, target.lastUvMorphUploadBytes);
            profiler.recordAvoidedUpload(TransferKind.MATERIAL_MORPH, target.lastMaterialMorphTransferBytes);
            if (!needsSkinning) {
                return;
            }
        }

        if (needsUpload) {
            long boneTimer = RenderPerformanceProfiler.get().startTimer();
            GpuSkinningModelUploader.uploadBoneMatrices(target);
            RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_BONE_UPLOAD, boneTimer);

            if (target.vertexMorphCount > 0 || target.uvMorphCount > 0) {
                long morphTimer = RenderPerformanceProfiler.get().startTimer();
                if (target.vertexMorphCount > 0) {
                    GpuSkinningModelUploader.uploadMorphData(target);
                }
                if (target.uvMorphCount > 0) {
                    GpuSkinningModelUploader.uploadUvMorphData(target);
                }
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MORPH_UPLOAD, morphTimer);
            }

            if (target.materialMorphResultCountValue() > 0) {
                long materialMorphTimer = RenderPerformanceProfiler.get().startTimer();
                target.loadMaterialMorphResults();
                target.lastMaterialMorphTransferBytes = (long) target.materialMorphResultCountValue() * 56L * Float.BYTES;
                RenderPerformanceProfiler.get().recordTransfer(TransferKind.MATERIAL_MORPH,
                        target.lastMaterialMorphTransferBytes);
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_MATERIAL_MORPH_FETCH, materialMorphTimer);
            }
            target.lodTracker.markUploaded(currentRevision);
        }

        if (needsSkinning) {
            SkinningComputeShader.DispatchParams dispatchParams = target.cachedDispatchParams;
            if (requiredLod > 0
                    && target.lodActiveVertexBuffers != null
                    && requiredLod < target.lodActiveVertexBuffers.length
                    && target.lodActiveVertexBuffers[requiredLod] != 0
                    && target.lodActiveVertexCounts[requiredLod] > 0) {
                dispatchParams = dispatchParams.withActiveVertices(
                        target.lodActiveVertexBuffers[requiredLod],
                        target.lodActiveVertexCounts[requiredLod]);
            }
            long computeTimer = RenderPerformanceProfiler.get().startTimer();
            boolean computeQueryStarted = GpuTimerQueryPool.compute().begin();
            try {
                GpuSkinningModelInstance.computeShader.dispatch(dispatchParams);
            } finally {
                if (computeQueryStarted) GpuTimerQueryPool.compute().end();
                RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_COMPUTE_DISPATCH, computeTimer);
            }
            target.lodTracker.markSkinned(currentRevision, requiredLod);
        }
    }

    private static void refreshSubMeshData(GpuSkinningModelInstance target,
                                           NativeRenderBackendPort nativeBackend,
                                           long modelHandle,
                                           int lodLevel,
                                           boolean firstPersonIndexReady) {
        // 可见性属于单次 Draw，不能跟随动画 revision 缓存。
        long subMeshTimer = RenderPerformanceProfiler.get().startTimer();
        target.subMeshDataBuf.clear();
        int copiedSubMeshes = nativeBackend.batchGetSubMeshDataForLod(
                modelHandle,
                target.subMeshDataBuf,
                lodLevel,
                firstPersonIndexReady);
        RenderPerformanceProfiler.get().recordTransfer(TransferKind.SUB_MESH, (long) copiedSubMeshes * 20L);
        RenderPerformanceProfiler.get().endTimer(RenderPerformanceProfiler.SECTION_SUB_MESH_FETCH, subMeshTimer);
    }

    private static void cleanupVertexAttributes(GpuSkinningModelInstance target) {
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
    }

    private static void renderNormal(GpuSkinningModelInstance target,
                                     Minecraft minecraft,
                                     LightingHelper.LightData light,
                                     boolean firstPersonIndexReady,
                                     PoseStack deliverStack,
                                     boolean guiScene, RenderScene context) {
        ShaderInstance shader = RenderSystem.getShader();
        if (shader == null) {
            logger.error("[GPU skinning] RenderSystem.getShader() returned null; skipping render");
            return;
        }
        target.shaderProgram = shader.getId();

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
        try {
            // 保留 Iris 按缓冲设置的混合状态，不能在 apply 后重置。
            target.setUniforms(shader, deliverStack);
            shader.apply();
            GlStateManager._glUseProgram(target.shaderProgram);
            if (!IRIS.isIrisProgram(shader)) {
                RenderSystem.enableBlend();
                RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA,
                        GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA, GlStateManager.SourceFactor.ONE,
                        GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);
            }
            target.updateLocation(target.shaderProgram);
            if (target.modelViewLocation != -1) {
                RenderSystem.glUniformMatrix4(target.modelViewLocation, false, target.modelViewMatBuff);
            }
            if (target.projMatLocation != -1) {
                RenderSystem.glUniformMatrix4(target.projMatLocation, false, target.projMatBuff);
            }
            int activeIndexBufferObject = firstPersonIndexReady
                    ? target.firstPersonIndexBufferObject : target.lodIndexBuffers[target.currentMainLod];
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, activeIndexBufferObject);
            int blockBrightness = LightingHelper.computeBlockBrightness(light.blockLight());
            int skyBrightness = LightingHelper.computeSkyBrightness(light.skyLight(), light.skyDarken(), irisActive);
            uploadLightBufferIfNeeded(target, blockBrightness, skyBrightness);
            bindVertexAttributes(target, !guiScene);
            IRIS.recordEntityDiagnostics(shader, light);
            drawAllSubMeshes(target, minecraft, null, context);
            if (target.shouldRenderPelvisVeil(context)) {
                target.renderPelvisVeil(deliverStack, context, light.intensity(),
                        IRIS.entityColorOutputSlot(shader), IRIS.entityColorOutputEncoding(shader));
            }
        } finally {
            try {
                clearRenderState(target);
            } finally {
                IRIS.clearProgram(shader, shadowDraw, shadowRead);
            }
        }
    }

    private static void bindVertexAttributes(GpuSkinningModelInstance target, boolean irisEntityScene) {
        if (irisEntityScene && target.I_uv1Location != -1) {
            // 所有顶点读同一组整数覆盖坐标，不修改全局常量属性。
            GL46C.glEnableVertexAttribArray(target.I_uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv1Location, 2, GL46C.GL_INT, 0, 8L);
            GL46C.glVertexAttribDivisor(target.I_uv1Location, 1);
        }
        if (target.uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.uv2Location, 2, GL46C.GL_INT, 0, 0);
            GL46C.glVertexAttribDivisor(target.uv2Location, 1);
        }
        if (irisEntityScene && target.I_uv2Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv2Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv2BufferObject);
            GL46C.glVertexAttribIPointer(target.I_uv2Location, 2, GL46C.GL_INT, 0, 0);
            GL46C.glVertexAttribDivisor(target.I_uv2Location, 1);
        }
        if (target.colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glVertexAttribDivisor(target.colorLocation, 1);
        }
        if (irisEntityScene && target.I_colorLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_colorLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.colorBufferObject);
            GL46C.glVertexAttribPointer(target.I_colorLocation, 4, GL46C.GL_FLOAT, false, 0, 0);
            GL46C.glVertexAttribDivisor(target.I_colorLocation, 1);
        }
        if (target.positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(target.positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(target.normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        int activeUvBuffer = target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject;
        if (target.uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, activeUvBuffer);
            GL46C.glVertexAttribPointer(target.uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (target.uv1Location != -1) {
            GL46C.glEnableVertexAttribArray(target.uv1Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.uv1BufferObject);
            GL46C.glVertexAttribIPointer(target.uv1Location, 2, GL46C.GL_INT, 0, 8L);
            GL46C.glVertexAttribDivisor(target.uv1Location, 1);
        }
        if (irisEntityScene && target.I_positionLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_positionLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
            GL46C.glVertexAttribPointer(target.I_positionLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (irisEntityScene && target.I_normalLocation != -1) {
            GL46C.glEnableVertexAttribArray(target.I_normalLocation);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
            GL46C.glVertexAttribPointer(target.I_normalLocation, 3, GL46C.GL_FLOAT, false, 0, 0);
        }
        if (irisEntityScene && target.I_uv0Location != -1) {
            GL46C.glEnableVertexAttribArray(target.I_uv0Location);
            GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, activeUvBuffer);
            GL46C.glVertexAttribPointer(target.I_uv0Location, 2, GL46C.GL_FLOAT, false, 0, 0);
        }
    }

    private static void clearRenderState(GpuSkinningModelInstance target) {
        cleanupVertexAttributes(target);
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

    private static void uploadLightBufferIfNeeded(GpuSkinningModelInstance target, int blockBrightness, int skyBrightness) {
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

    private static void renderToon(GpuSkinningModelInstance target,
                                   Minecraft minecraft,
                                   LightingHelper.LightData light,
                                   float lightIntensity,
                                   boolean firstPersonIndexReady,
                                   boolean irisEntityScene, RenderScene context) {
        BufferUploader.reset();
        GL46C.glBindVertexArray(target.vertexArrayObject);
        RenderSystem.enableBlend();
        RenderSystem.enableDepthTest();
        RenderSystem.blendEquation(GL46C.GL_FUNC_ADD);
        RenderSystem.blendFuncSeparate(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA);

        ShaderInstance irisShader = irisEntityScene ? IRIS.preparedEntityShader() : null;
        ShaderInstance hostShader = irisShader != null ? irisShader : RenderSystem.getShader();
        try {
            // 先设普通混合，再让 Iris 应用每个缓冲的混合规则。
            if (irisShader != null) {
                target.setUniforms(irisShader, target.currentDeliverStack);
                irisShader.apply();
            }

            int activeIndexBufferObject = firstPersonIndexReady
                    ? target.firstPersonIndexBufferObject
                    : target.lodIndexBuffers[target.currentMainLod];
            GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, activeIndexBufferObject);

            GpuSkinningModelInstance.toonShaderCpu.useMain();
            int toonPosLoc = GpuSkinningModelInstance.toonShaderCpu.getPositionLocation();
            int toonNorLoc = GpuSkinningModelInstance.toonShaderCpu.getNormalLocation();
            int uvLoc = GpuSkinningModelInstance.toonShaderCpu.getUv0Location();

            if (toonPosLoc != -1) {
                GL46C.glEnableVertexAttribArray(toonPosLoc);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedPositionsBuffer);
                GL46C.glVertexAttribPointer(toonPosLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
            }
            if (toonNorLoc != -1) {
                GL46C.glEnableVertexAttribArray(toonNorLoc);
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, target.skinnedNormalsBuffer);
                GL46C.glVertexAttribPointer(toonNorLoc, 3, GL46C.GL_FLOAT, false, 0, 0);
            }
            if (uvLoc != -1) {
                GL46C.glEnableVertexAttribArray(uvLoc);
                int toonUvBuffer = target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject;
                GL46C.glBindBuffer(GL46C.GL_ARRAY_BUFFER, toonUvBuffer);
                GL46C.glVertexAttribPointer(uvLoc, 2, GL46C.GL_FLOAT, false, 0, 0);
            }

            GpuSkinningModelInstance.toonShaderCpu.setProjectionMatrix(target.projMatBuff);
            GpuSkinningModelInstance.toonShaderCpu.setModelViewMatrix(target.modelViewMatBuff);
            ToonRenderHelper.setupToonUniforms(GpuSkinningModelInstance.toonShaderCpu, lightIntensity, target.light0Direction, target.getGlobalAlpha());
            target.setupToonTerrainShadow(GpuSkinningModelInstance.toonShaderCpu, context);
            GpuSkinningModelInstance.toonShaderCpu.setEnvironmentLighting(irisShader == null ? 0 : irisShader.getId(),
                    irisShader, light.blockLight(), light.skyLight());

            try {
                var fxRuntime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
                boolean styleActive = fxRuntime != null && fxRuntime.enabled() && fxRuntime.program().hasStylePack();
                boolean allowScreenSpaceStyle = context == null || !context.isInventoryScene();
                target.bindEyeEmission(GpuSkinningModelInstance.toonShaderCpu, target.vertexCount,
                        GpuSkinningModelInstance.toonConfig.getEyeEmission(),
                        GpuSkinningModelInstance.toonConfig.getEyeEmission() > 0.0f || styleActive);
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
                                GpuSkinningModelInstance.toonShaderCpu, fullDepthDraw, hairDepthDraw)
                        : null) {
                    drawAllSubMeshes(target, minecraft, GpuSkinningModelInstance.toonShaderCpu, context);
                    if (hasThroughHair) {
                        drawStyleThroughHair(target, minecraft);
                    }
                    if (allowScreenSpaceStyle
                            && (GpuSkinningModelInstance.toonConfig.getSkinEmission() > 0.0f
                                    || (styleActive && fxRuntime.program().hasStyleGlow()))
                            && SubMeshDrawHelper.hasAnySkinOrNeonGlow(target.subMeshDataBuf, target.subMeshCount,
                                    target.mats, target::effectiveMaterialAlpha, target.materialMorphData())) {
                        com.shiroha.mmdskin.render.outline.SkinGlowPass.draw(GpuSkinningModelInstance.toonShaderCpu,
                                () -> drawSkinGlow(target, minecraft, true),
                                () -> drawSkinGlow(target, minecraft, false));
                    }
                }
            } finally {
                try {
                    target.clearEyeEmission(GpuSkinningModelInstance.toonShaderCpu);
                } finally {
                    if (toonPosLoc != -1) GL46C.glDisableVertexAttribArray(toonPosLoc);
                    if (toonNorLoc != -1) GL46C.glDisableVertexAttribArray(toonNorLoc);
                    if (uvLoc != -1) GL46C.glDisableVertexAttribArray(uvLoc);
                }
            }

            var fxRuntime = com.shiroha.mmdskin.render.effectpack.EffectPackRuntime.active();
            boolean styleActive = fxRuntime != null && fxRuntime.enabled() && fxRuntime.program().hasStylePack();
            if ((GpuSkinningModelInstance.toonConfig.isOutlineEnabled() || (styleActive && fxRuntime.needsStyleOutline()))
                    && (context == null || context.allowsOutline())) {
                renderOutlinePass(target, firstPersonIndexReady, context != null && context.isInventoryScene());
            }
            if (target.shouldRenderPelvisVeil(context)) {
                target.renderPelvisVeil(target.currentDeliverStack, context, light.intensity(),
                        GpuSkinningModelInstance.toonShaderCpu.getOutlineColorSlot(),
                        GpuSkinningModelInstance.toonShaderCpu.getColorOutputEncoding());
            }

        } finally {
            try {
                // 与 CPU 路径一致，清理原版/Iris 宿主的程序缓存。
                GpuSkinningModelInstance.toonShaderCpu.releaseTerrainShadowBinding();
                IRIS.clearProgram(hostShader, -1, -1);
            } finally {
                GL46C.glUseProgram(0);
                clearRenderState(target);
            }
        }
    }

    private static void renderOutlinePass(GpuSkinningModelInstance target, boolean firstPersonIndexReady, boolean guiScene) {
        MeshLodPolicy.Decision decision = target.currentLodDecision;
        if (decision != null && decision.skipOutline()) {
            return;
        }
        int outlineLod = firstPersonIndexReady ? 0 : (decision != null
                ? Math.min(decision.outlineLod(), Math.max(0, target.lodLevelCount - 1))
                : target.currentMainLod);
        boolean splitOutline = !guiScene && (decision == null || decision.allowSplitOutline());
        boolean allowSupersampling = !guiScene && (decision == null || decision.allowOutlineSupersampling());
        boolean switchLod = !firstPersonIndexReady
                && outlineLod != target.currentMainLod
                && target.outlineSubMeshDataBuf != null
                && target.lodIndexBuffers != null
                && outlineLod < target.lodIndexBuffers.length;

        long timer = RenderPerformanceProfiler.get().startTimer();
        int prevEbo = target.lodIndexBuffers[target.currentMainLod];
        ByteBuffer outlineSubMeshes = target.subMeshDataBuf;
        try {
            if (switchLod) {
                target.outlineSubMeshDataBuf.clear();
                target.nativeBackendPort().batchGetSubMeshDataForLod(
                        target.nativeModelHandle(), target.outlineSubMeshDataBuf, outlineLod, false);
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, target.lodIndexBuffers[outlineLod]);
                outlineSubMeshes = target.outlineSubMeshDataBuf;
            }
            OutlineRenderPass.drawModel(GpuSkinningModelInstance.toonShaderCpu, new OutlineRenderPass.Inputs(
                    target.skinnedPositionsBuffer, target.skinnedNormalsBuffer,
                    target.skinnedUvBuffer > 0 ? target.skinnedUvBuffer : target.uv0BufferObject, outlineSubMeshes,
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

    private static void drawAllSubMeshes(GpuSkinningModelInstance target, Minecraft minecraft) {
        drawAllSubMeshes(target, minecraft, null, null);
    }

    private static void drawAllSubMeshes(GpuSkinningModelInstance target, Minecraft minecraft, ToonShaderBase eyeShader, RenderScene context) {
        boolean firstPerson = GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING) == target.firstPersonIndexBufferObject;
        boolean guiScene = context != null && context.isInventoryScene();
        boolean paperDoll = context != null && context.isPaperDoll();
        int missingTextureId = minecraft.getTextureManager()
                .getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE)
                .getId();
        long timer = RenderPerformanceProfiler.get().startTimer();
        try {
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
                TranslucentDrawOrder.Inputs.gpu(
                        target.skinnedPositionsBuffer, target.vertexCount, target.modelViewMatBuff,
                        target.projMatBuff, target.nativeUpdateRevisionValue(),
                        firstPerson,
                        target.uv0Buffer, target.uv0BufferObject, target.skinnedUvBuffer,
                        target.uvMorphCount > 0).withIndices(
                                firstPerson ? target.firstPersonIndexBuffer
                                        : target.lodIndexCpuBuffers[target.currentMainLod],
                                firstPerson ? target.firstPersonIndexRevision : (long) target.currentMainLod),
                guiScene, paperDoll);
        } finally {
            RenderPerformanceProfiler.get().endTimer(target.currentProfileScene.bodySection, timer);
        }
    }

    private static void drawSkinGlow(GpuSkinningModelInstance target, Minecraft minecraft, boolean depthOnly) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        int currentEbo = GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        boolean firstPerson = currentEbo == target.firstPersonIndexBufferObject;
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
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, currentEbo);
            }
        }
    }

    private static void drawStyleHairDepth(GpuSkinningModelInstance target, Minecraft minecraft) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        int currentEbo = GL46C.glGetInteger(GL46C.GL_ELEMENT_ARRAY_BUFFER_BINDING);
        boolean firstPerson = currentEbo == target.firstPersonIndexBufferObject;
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
                GL46C.glBindBuffer(GL46C.GL_ELEMENT_ARRAY_BUFFER, currentEbo);
            }
        }
    }

    private static void drawStyleThroughHair(GpuSkinningModelInstance target, Minecraft minecraft) {
        int missing = minecraft.getTextureManager().getTexture(TextureManager.INTENTIONAL_MISSING_TEXTURE).getId();
        SubMeshDrawHelper.drawStyleThroughHair(target.subMeshDataBuf, target.subMeshCount, target.indexElementSize,
                target.indexType, id -> target.mats[id].tex == 0 ? missing : target.mats[id].tex,
                target::effectiveMaterialAlpha, target.mats, target.materialMorphData());
    }

    private static float diagnosticOutlineAlpha(GpuSkinningModelInstance target, int id, float baseAlpha) {
        if (id < 0 || id >= target.mats.length) return 0.0f;
        var material = target.mats[id];
        return material != null && material.isFacialFeature() ? 0.0f : target.effectiveMaterialAlpha(id, baseAlpha);
    }
}
