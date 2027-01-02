/* 文件职责：集中封装渲染运行时需要的 native 调用。 */
package com.shiroha.mmdskin.bridge.runtime;

import com.shiroha.mmdskin.NativeFunc;
import com.shiroha.mmdskin.config.PhysicsConfigSnapshot;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** 文件职责：集中封装渲染运行时需要的 native 调用。 */
public final class NativeRuntimeBridge implements
        NativeRuntimePort,
        NativeModelPort,
        NativeModelLoadPort,
        NativeRenderBackendPort,
        NativeMatrixPort,
        NativeModelQueryPort,
        NativeMorphPort,
        NativeBoneOverridePort,
        NativeTaczArmTargetPort,
        NativeScenePort,
        PlatformCapabilityPort {
    private static final Logger logger = LogManager.getLogger();
    private static final int MAX_ENVIRONMENT_BLOCK_COUNT = 16;
    private static final int ENVIRONMENT_BLOCK_STRIDE_BYTES = 6 * Float.BYTES;
    private static volatile boolean evaluationProfilingAvailable = true;
    private static volatile boolean environmentCollisionAvailable = true;
    private static volatile boolean locomotionAvailable = true;
    private static final NativeParallelEvaluation parallelEvaluation = NativeParallelEvaluation.create();
    private static final long CAPABILITY_VFX_POSE_V1 = 0x10L;
    private static volatile int vfxPoseBatchState = 0; // 0=unknown, 1=supported, -1=unsupported

    @Override
    public boolean updateModelProfiled(long handle, float delta, boolean cpuSkinning, ByteBuffer output) {
        if (parallelEvaluation.update(handle, delta, cpuSkinning, output)) {
            NativePoseInputs.changed(handle);
            return true;
        }
        if (!evaluationProfilingAvailable) return false;
        try {
            if (!nativeFunc().UpdateModelProfiled(handle, delta, cpuSkinning, output)) return false;
            NativePoseInputs.changed(handle);
            return true;
        } catch (UnsatisfiedLinkError missing) {
            evaluationProfilingAvailable = false;
            logger.info("当前原生库未提供内部求值计时，继续使用兼容更新路径");
            return false;
        }
    }

    @Override public long poseInputRevision(long handle) { return NativePoseInputs.revision(handle); }
    @Override public boolean hasExternalPoseInput(long handle) { return NativePoseInputs.hasExternalPose(handle); }

    private NativeFunc nativeFunc() {
        return NativeFunc.GetInst();
    }

    @Override
    public void applyPhysicsConfig(PhysicsConfigSnapshot physicsConfig) {
        if (physicsConfig == null) {
            throw new IllegalArgumentException("physicsConfig cannot be null");
        }
        NativePoseInputs.configurationChanged();
        try {
            nativeFunc().SetPhysicsConfig(
                    physicsConfig.enabled(),
                    physicsConfig.gravityY(),
                    physicsConfig.physicsFps(),
                    physicsConfig.maxSubstepCount(),
                    physicsConfig.inertiaStrength(),
                    physicsConfig.maxLinearVelocity(),
                    physicsConfig.maxAngularVelocity(),
                    physicsConfig.jointsEnabled(),
                    physicsConfig.kinematicFilter(),
                    physicsConfig.collisionEnabled(),
                    physicsConfig.collisionStabilityMode().nativeValue(),
                    physicsConfig.staticColliderScale(),
                    physicsConfig.debugLog());
            nativeFunc().SetBodyColliderFillConfig(
                    physicsConfig.autoUpperBodyColliders(), physicsConfig.autoLowerBodyColliders());
            applyEnvironmentCollisionConfig(physicsConfig);
            if (PhysicsSolverNative.apply(physicsConfig.solverIterations())) {
                logger.info("物理 solver 迭代次数已应用: {}", physicsConfig.solverIterations());
            }
        } catch (UnsatisfiedLinkError e) {
            logger.warn("物理配置 JNI 方法未找到，请重新编译 Rust 库");
        }
    }

    @Override
    public long createMatrix() {
        return nativeFunc().CreateMat();
    }

    @Override
    public void deleteMatrix(long matrixHandle) {
        nativeFunc().DeleteMat(matrixHandle);
    }

    @Override
    public boolean setLayerBoneMask(long modelHandle, int layer, String rootBoneName) {
        NativePoseInputs.changed(modelHandle);
        return nativeFunc().SetLayerBoneMask(modelHandle, layer, rootBoneName);
    }

    @Override
    public boolean setLayerBoneExclude(long modelHandle, int layer, String rootBoneName) {
        NativePoseInputs.changed(modelHandle);
        return nativeFunc().SetLayerBoneExclude(modelHandle, layer, rootBoneName);
    }

    @Override
    public long getModelMemoryUsage(long modelHandle) {
        return nativeFunc().GetModelMemoryUsage(modelHandle);
    }

    @Override
    public void changeModelAnimation(long modelHandle, long animationHandle, long layer) {
        NativePoseInputs.animationChanged(modelHandle, layer);
        nativeFunc().ChangeModelAnim(modelHandle, animationHandle, layer);
    }

    @Override
    public void transitionLayerTo(long modelHandle, long layer, long animationHandle, float transitionTime) {
        NativePoseInputs.animationChanged(modelHandle, layer);
        nativeFunc().TransitionLayerTo(modelHandle, layer, animationHandle, transitionTime);
    }

    @Override
    public void setLayerLoop(long modelHandle, long layer, boolean loop) {
        NativePoseInputs.assign(modelHandle, "loop." + layer, loop ? 1 : 0);
        nativeFunc().SetLayerLoop(modelHandle, layer, loop);
    }

    @Override
    public void setLayerSpeed(long modelHandle, long layer, float speed) {
        NativePoseInputs.assign(modelHandle, "speed." + layer, NativePoseInputs.bits(speed));
        nativeFunc().SetLayerSpeed(modelHandle, layer, speed);
    }

    @Override
    public void setLayerWeight(long modelHandle, long layer, float weight) {
        NativePoseInputs.assign(modelHandle, "weight." + layer, NativePoseInputs.bits(weight));
        nativeFunc().SetLayerWeight(modelHandle, layer, weight);
    }

    @Override
    public void resetModelPhysics(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ResetModelPhysics(modelHandle);
    }

    @Override
    public void setPhysicsEnabled(long modelHandle, boolean enabled) {
        NativePoseInputs.assign(modelHandle, "physics", enabled ? 1 : 0);
        nativeFunc().SetPhysicsEnabled(modelHandle, enabled);
    }

    @Override
    public void updateModel(long modelHandle, float deltaTime) {
        NativePoseInputs.changed(modelHandle);
        if (!parallelEvaluation.update(modelHandle, deltaTime, true, null)) nativeFunc().UpdateModel(modelHandle, deltaTime);
    }

    @Override
    public void updateAnimationOnly(long modelHandle, float deltaTime) {
        NativePoseInputs.changed(modelHandle);
        if (!parallelEvaluation.update(modelHandle, deltaTime, false, null)) nativeFunc().UpdateAnimationOnly(modelHandle, deltaTime);
    }

    @Override
    public String takePhysicsDebugDiagnostic(long modelHandle) {
        return nativeFunc().TakePhysicsDebugDiagnostic(modelHandle);
    }

    @Override
    public String getIssueDebugDiagnostic(long modelHandle, int flags) {
        return nativeFunc().GetIssueDebugDiagnostic(modelHandle, flags);
    }

    @Override
    public String takeRustLogs() {
        return nativeFunc().TakeRustLogs();
    }

    @Override
    public long loadPmxModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelPMX(modelFilePath, modelDir, layerCount);
    }

    @Override
    public long loadPmdModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelPMD(modelFilePath, modelDir, layerCount);
    }

    @Override
    public long loadVrmModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelVRM(modelFilePath, modelDir, layerCount);
    }

    @Override
    public long loadGltfModel(String modelFilePath, String modelDir, long layerCount) {
        return nativeFunc().LoadModelGLTF(modelFilePath, modelDir, layerCount);
    }

    @Override
    public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) {
        if (mainHand) {
            nativeFunc().GetRightHandMat(modelHandle, handMatrixHandle);
        } else {
            nativeFunc().GetLeftHandMat(modelHandle, handMatrixHandle);
        }
    }

    @Override
    public boolean populateBoneMatrix(long modelHandle, long matrixHandle, String boneName) {
        return nativeFunc().GetBoneMatByName(modelHandle, matrixHandle, boneName);
    }

    @Override
    public boolean setPropPhysicsAttachment(long propHandle, long ownerHandle, ByteBuffer transform) {
        return nativeFunc().SetPropPhysicsAttachment(propHandle, ownerHandle, transform);
    }

    @Override public boolean setPropBoneParents(long model, int[] indices, float[] matrices) {
        NativePoseInputs.externalPose(model);
        return nativeFunc().SetPropBoneParents(model,indices,matrices);
    }
    @Override public boolean setPropBoneWindows(long model, int[] indices, float[] windows) {
        if (indices == null || windows == null || windows.length != indices.length * 2) return false;
        NativePoseInputs.externalPose(model);
        return nativeFunc().SetPropBoneWindows(model,indices,windows);
    }
    @Override public int setPropBindings(long model, int[] parentIndices, float[] matrices,
                                         int[] windowIndices, float[] windows) {
        int result = nativeFunc().SetPropBindings(model, parentIndices, matrices, windowIndices, windows);
        if (result == 0) NativePoseInputs.externalPose(model);
        return result;
    }
    @Override public boolean getPropBonePose(long model, int index, ByteBuffer matrices) {
        return nativeFunc().GetPropBonePosePacket(model, index, matrices, 192) == 3;
    }
    @Override public boolean evaluatePropPose(long model) {
        return nativeFunc().EvaluatePropPose(model);
    }

    @Override
    public boolean supportsVfxPoseBatch() {
        int state = vfxPoseBatchState;
        if (state != 0) {
            return state > 0;
        }
        synchronized (NativeRuntimeBridge.class) {
            if (vfxPoseBatchState != 0) {
                return vfxPoseBatchState > 0;
            }
            try {
                long caps = nativeFunc().GetEvaluationCapabilities();
                if ((caps & CAPABILITY_VFX_POSE_V1) != 0L) {
                    vfxPoseBatchState = 1;
                    return true;
                }
                vfxPoseBatchState = -1;
                logger.warn("当前原生库未声明 CopyVfxPose 能力位 (0x10)，VFX Morph 驱动效果将降级禁用（不会回退为 raw）");
                return false;
            } catch (LinkageError missing) {
                vfxPoseBatchState = -1;
                logger.warn("当前原生库缺少 GetEvaluationCapabilities/CopyVfxPose 导出，VFX Morph 驱动效果将降级禁用");
                return false;
            }
        }
    }

    @Override
    public int copyVfxPose(long model, int[] boneIndices, int[] rawMorphIndices,
                           int[] effectiveMorphIndices, ByteBuffer out, int byteLength) {
        if (!supportsVfxPoseBatch()) {
            return -7;
        }
        try {
            return nativeFunc().CopyVfxPose(model, boneIndices, rawMorphIndices, effectiveMorphIndices, out, byteLength);
        } catch (LinkageError missing) {
            vfxPoseBatchState = -1;
            logger.warn("调用 CopyVfxPose 失败（原生库符号缺失），已熔断禁用 VFX 批量姿态读取");
            return -7;
        }
    }

    @Override
    public boolean setTaczArmTargets(long modelHandle, float[] columnMajorMatrices, int validMask) {
        NativePoseInputs.externalPose(modelHandle);
        if (!isValidTaczArmTargetPacket(columnMajorMatrices, validMask)) {
            // Java 前置校验失败也要清掉上一帧尚未消费的目标。
            clearTaczArmTargets(modelHandle);
            return false;
        }
        return nativeFunc().SetTaczArmTargets(modelHandle, columnMajorMatrices, validMask);
    }

    /** 在跨 JNI 前拒绝不完整或非有限矩阵；完整刚体校验仍由 Rust 执行。 */
    static boolean isValidTaczArmTargetPacket(float[] columnMajorMatrices, int validMask) {
        if (columnMajorMatrices == null || columnMajorMatrices.length != 32
                || validMask == 0 || (validMask & ~0b11) != 0) {
            return false;
        }
        for (float value : columnMajorMatrices) {
            if (!Float.isFinite(value)) {
                return false;
            }
        }
        return true;
    }

    @Override
    public void clearTaczArmTargets(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ClearTaczArmTargets(modelHandle);
    }

    @Override
    public int getLastTaczArmApplyResult(long modelHandle) {
        return nativeFunc().GetLastTaczArmApplyResult(modelHandle);
    }

    @Override
    public boolean getLastTaczArmDiagnostics(long modelHandle, float[] output) {
        return output != null && output.length == 24
                && nativeFunc().GetLastTaczArmDiagnostics(modelHandle, output);
    }

    @Override
    public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyMatToBuffer(matrixHandle, targetBuffer);
    }

    @Override
    public void setFirstPersonMode(long modelHandle, boolean enabled) {
        NativePoseInputs.assign(modelHandle, "firstPerson", enabled ? 1 : 0);
        nativeFunc().SetFirstPersonMode(modelHandle, enabled);
    }

    @Override
    public void getEyeBonePosition(long modelHandle, float[] output) {
        nativeFunc().GetEyeBonePosition(modelHandle, output);
    }

    @Override
    public void getFirstPersonCameraAnchorPosition(long modelHandle, float[] output) {
        nativeFunc().GetFirstPersonCameraAnchorPosition(modelHandle, output);
    }

    @Override
    public void applyVrTrackingInput(long modelHandle, float[] trackingData) {
        NativePoseInputs.externalPose(modelHandle);
        nativeFunc().ApplyVRTrackingInput(modelHandle, trackingData);
    }

    @Override
    public void setVrEnabled(long modelHandle, boolean enabled) {
        NativePoseInputs.assign(modelHandle, "vr", enabled ? 1 : 0);
        nativeFunc().SetVREnabled(modelHandle, enabled);
    }

    @Override
    public void setVrIkParams(long modelHandle, float armIkStrength) {
        NativePoseInputs.assign(modelHandle, "vrStrength", NativePoseInputs.bits(armIkStrength));
        nativeFunc().SetVRIKParams(modelHandle, armIkStrength);
    }

    @Override
    public boolean isAndroid() {
        return NativeFunc.isAndroid();
    }

    @Override
    public int getMaterialCount(long modelHandle) {
        return (int) nativeFunc().GetMaterialCount(modelHandle);
    }

    @Override
    public void setMaterialVisible(long modelHandle, int materialIndex, boolean visible) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().SetMaterialVisible(modelHandle, materialIndex, visible);
    }

    @Override
    public void setAllMaterialsVisible(long modelHandle, boolean visible) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().SetAllMaterialsVisible(modelHandle, visible);
    }

    @Override
    public void deleteModel(long modelHandle) {
        nativeFunc().DeleteModel(modelHandle);
        NativePoseInputs.forget(modelHandle);
    }

    @Override
    public int getBoneCount(long modelHandle) {
        return nativeFunc().GetBoneCount(modelHandle);
    }

    @Override
    public long getVertexCount(long modelHandle) {
        return nativeFunc().GetVertexCount(modelHandle);
    }

    @Override
    public long getIndexCount(long modelHandle) {
        return nativeFunc().GetIndexCount(modelHandle);
    }

    @Override
    public String getBoneNames(long modelHandle) {
        return nativeFunc().GetBoneNames(modelHandle);
    }

    @Override
    public int getIndexElementSize(long modelHandle) {
        return (int) nativeFunc().GetIndexElementSize(modelHandle);
    }

    @Override
    public long getIndexDataAddress(long modelHandle) {
        return nativeFunc().GetIndices(modelHandle);
    }

    @Override
    public long getFirstPersonIndexCount(long modelHandle) {
        return nativeFunc().GetFirstPersonIndexCount(modelHandle);
    }

    @Override
    public long getFirstPersonIndexDataAddress(long modelHandle) {
        return nativeFunc().GetFirstPersonIndices(modelHandle);
    }

    @Override
    public int refreshFirstPersonIndices(long modelHandle, ByteBuffer matrices,
                                         boolean gpuSkinning, ByteBuffer indices) {
        return nativeFunc().RefreshFirstPersonIndices(modelHandle, matrices, gpuSkinning, indices);
    }

    @Override
    public long getPositionDataAddress(long modelHandle) {
        return nativeFunc().GetPoss(modelHandle);
    }

    @Override
    public long getNormalDataAddress(long modelHandle) {
        return nativeFunc().GetNormals(modelHandle);
    }

    @Override
    public long getUvDataAddress(long modelHandle) {
        return nativeFunc().GetUVs(modelHandle);
    }

    @Override
    public void copyNativeDataToBuffer(ByteBuffer targetBuffer, long sourceAddress, int size) {
        nativeFunc().CopyDataToByteBuffer(targetBuffer, sourceAddress, size);
    }

    @Override
    public int copyBonePositionsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyBonePositionsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyOriginalPositionsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyOriginalPositionsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copyOriginalNormalsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyOriginalNormalsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    private static volatile boolean edgeScalesAvailable = true;

    @Override
    public int copyVertexEdgeScalesToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        if (!edgeScalesAvailable) return 0;
        try {
            return nativeFunc().CopyEdgeScalesToBuffer(modelHandle, targetBuffer, vertexCount);
        } catch (UnsatisfiedLinkError missing) {
            edgeScalesAvailable = false;
            logger.info("当前原生库未提供 CopyEdgeScalesToBuffer，描边宽度回退至均匀 1.0x");
            return 0;
        }
    }

    @Override
    public int copyBoneIndicesToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyBoneIndicesToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copyBoneWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer, int vertexCount) {
        return nativeFunc().CopyBoneWeightsToBuffer(modelHandle, targetBuffer, vertexCount);
    }

    @Override
    public int copySkinningMatricesToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopySkinningMatricesToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyRealtimeUvsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyRealtimeUVsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int getVertexMorphCount(long modelHandle) {
        return nativeFunc().GetVertexMorphCount(modelHandle);
    }

    @Override
    public int getUvMorphCount(long modelHandle) {
        return nativeFunc().GetUvMorphCount(modelHandle);
    }

    @Override
    public long getGpuMorphOffsetsSize(long modelHandle) {
        return nativeFunc().GetGpuMorphOffsetsSize(modelHandle);
    }

    @Override
    public long copyGpuMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuMorphOffsetsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyGpuMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuMorphWeightsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public long getGpuUvMorphOffsetsSize(long modelHandle) {
        return nativeFunc().GetGpuUvMorphOffsetsSize(modelHandle);
    }

    @Override
    public long copyGpuUvMorphOffsetsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuUvMorphOffsetsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int copyGpuUvMorphWeightsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyGpuUvMorphWeightsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public void initGpuSkinningData(long modelHandle) {
        nativeFunc().InitGpuSkinningData(modelHandle);
    }

    @Override
    public void initGpuMorphData(long modelHandle) {
        nativeFunc().InitGpuMorphData(modelHandle);
    }

    @Override
    public void initGpuUvMorphData(long modelHandle) {
        nativeFunc().InitGpuUvMorphData(modelHandle);
    }

    @Override
    public int getMorphCount(long modelHandle) {
        return (int) nativeFunc().GetMorphCount(modelHandle);
    }

    @Override
    public String getMorphName(long modelHandle, int morphIndex) {
        return nativeFunc().GetMorphName(modelHandle, morphIndex);
    }

    @Override
    public String getMaterialName(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialName(modelHandle, materialIndex);
    }

    @Override
    public String getMaterialTexturePath(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialTex(modelHandle, materialIndex);
    }

    @Override
    public String getMaterialSphereTexturePath(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSpTex(modelHandle, materialIndex);
    }

    @Override
    public int getMaterialSphereTextureMode(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSpTextureMode(modelHandle, materialIndex);
    }

    @Override
    public float[] getMaterialDiffuseColor(long modelHandle, int materialIndex) {
        long address = nativeFunc().GetMaterialDiffuse(modelHandle, materialIndex);
        float[] color = new float[] {1.0f, 1.0f, 1.0f, 1.0f};
        if (address != 0L) {
            ByteBuffer buffer = ByteBuffer.allocateDirect(4 * Float.BYTES).order(ByteOrder.nativeOrder());
            nativeFunc().CopyDataToByteBuffer(buffer, address, 4 * Float.BYTES);
            buffer.asFloatBuffer().get(color);
        }
        return color;
    }

    @Override
    public float[] getMaterialAmbientColor(long modelHandle, int materialIndex) {
        return readMaterialColor(nativeFunc().GetMaterialAmbient(modelHandle, materialIndex),
                new float[] {0.5f, 0.5f, 0.5f});
    }

    @Override
    public float[] getMaterialSpecularColor(long modelHandle, int materialIndex) {
        return readMaterialColor(nativeFunc().GetMaterialSpecular(modelHandle, materialIndex),
                new float[] {0.0f, 0.0f, 0.0f});
    }

    @Override
    public float getMaterialSpecularPower(long modelHandle, int materialIndex) {
        return nativeFunc().GetMaterialSpecularPower(modelHandle, materialIndex);
    }

    private float[] readMaterialColor(long address, float[] fallback) {
        if (address != 0L) {
            ByteBuffer buffer = ByteBuffer.allocateDirect(fallback.length * Float.BYTES)
                    .order(ByteOrder.nativeOrder());
            nativeFunc().CopyDataToByteBuffer(buffer, address, buffer.capacity());
            buffer.asFloatBuffer().get(fallback);
        }
        return fallback;
    }

    @Override
    public boolean isMaterialVisible(long modelHandle, int materialIndex) {
        return nativeFunc().IsMaterialVisible(modelHandle, materialIndex);
    }

    @Override
    public int getMaterialMorphResultCount(long modelHandle) {
        return nativeFunc().GetMaterialMorphResultCount(modelHandle);
    }

    @Override
    public int copyMaterialMorphResultsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
        return nativeFunc().CopyMaterialMorphResultsToBuffer(modelHandle, targetBuffer);
    }

    @Override
    public int getSubMeshCount(long modelHandle) {
        return (int) nativeFunc().GetSubMeshCount(modelHandle);
    }

    @Override
    public int batchGetSubMeshData(long modelHandle, ByteBuffer targetBuffer, boolean firstPersonView) {
        return nativeFunc().BatchGetSubMeshData(modelHandle, targetBuffer, firstPersonView);
    }

    @Override
    public int getLodLevelCount(long modelHandle) {
        return nativeFunc().GetLodLevelCount(modelHandle);
    }

    @Override
    public int getLodIndexCount(long modelHandle, int lodLevel) {
        return nativeFunc().GetLodIndexCount(modelHandle, lodLevel);
    }

    @Override
    public int copyLodIndicesToBuffer(long modelHandle, int lodLevel, ByteBuffer targetBuffer) {
        return nativeFunc().CopyLodIndicesToBuffer(modelHandle, lodLevel, targetBuffer);
    }

    @Override
    public int getLodActiveVertexCount(long modelHandle, int lodLevel) {
        return nativeFunc().GetLodActiveVertexCount(modelHandle, lodLevel);
    }

    @Override
    public int copyLodActiveVerticesToBuffer(long modelHandle, int lodLevel, ByteBuffer targetBuffer) {
        return nativeFunc().CopyLodActiveVerticesToBuffer(modelHandle, lodLevel, targetBuffer);
    }

    @Override
    public int batchGetSubMeshDataForLod(long modelHandle, ByteBuffer targetBuffer, int lodLevel, boolean firstPersonView) {
        return nativeFunc().BatchGetSubMeshDataForLod(modelHandle, targetBuffer, lodLevel, firstPersonView);
    }

    @Override
    public void setLodCacheDir(String dir) {
        nativeFunc().SetLodCacheDir(dir);
    }

    @Override
    public void resetAllMorphs(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ResetAllMorphs(modelHandle);
    }

    @Override
    public void setMorphWeight(long modelHandle, int morphIndex, float weight) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().SetMorphWeight(modelHandle, morphIndex, weight);
    }

    @Override
    public void syncGpuMorphWeights(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().SyncGpuMorphWeights(modelHandle);
    }

    @Override
    public int applyVpdMorph(long modelHandle, String filePath) {
        NativePoseInputs.changed(modelHandle);
        return nativeFunc().ApplyVpdMorph(modelHandle, filePath);
    }

    @Override public long prepareVpdPose(String filePath) {
        return nativeFunc().PrepareVpdPose(filePath);
    }

    @Override public int applyPreparedVpdPose(long modelHandle, long poseHandle) {
        NativePoseInputs.changed(modelHandle);
        return nativeFunc().ApplyPreparedVpdPose(modelHandle, poseHandle);
    }

    @Override public void deletePreparedVpdPose(long poseHandle) {
        nativeFunc().DeletePreparedVpdPose(poseHandle);
    }

    @Override
    public void clearVpdPose(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ClearVpdPose(modelHandle);
    }

    @Override
    public boolean setBoneOverride(long modelHandle, int boneIndex,
                                   float tx, float ty, float tz,
                                   float qx, float qy, float qz, float qw) {
        NativePoseInputs.externalPose(modelHandle);
        return nativeFunc().SetBoneOverride(modelHandle, boneIndex, tx, ty, tz, qx, qy, qz, qw);
    }

    @Override
    public boolean setBoneOverrideByName(long modelHandle, String boneName,
                                         float tx, float ty, float tz,
                                         float qx, float qy, float qz, float qw) {
        NativePoseInputs.externalPose(modelHandle);
        return nativeFunc().SetBoneOverrideByName(modelHandle, boneName, tx, ty, tz, qx, qy, qz, qw);
    }

    @Override
    public void clearBoneOverrides(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ClearBoneOverrides(modelHandle);
    }

    @Override
    public int setBoneOverrideBatch(long modelHandle, int[] boneIndices, float[] transforms) {
        NativePoseInputs.externalPose(modelHandle);
        return nativeFunc().SetBoneOverrideBatch(modelHandle, boneIndices, transforms);
    }

    @Override
    public void setExternalIkOverride(long modelHandle, String ikName, boolean enabled) {
        NativePoseInputs.externalPose(modelHandle);
        nativeFunc().SetExternalIkOverride(modelHandle, ikName, enabled);
    }

    @Override
    public void clearExternalIkOverrides(long modelHandle) {
        NativePoseInputs.changed(modelHandle);
        nativeFunc().ClearExternalIkOverrides(modelHandle);
    }

    @Override
    public void setHeadAngle(long modelHandle, float x, float y, float z, boolean worldSpace) {
        NativePoseInputs.assign(modelHandle, "head", NativePoseInputs.bits(x), NativePoseInputs.bits(y), NativePoseInputs.bits(z), worldSpace ? 1 : 0);
        nativeFunc().SetHeadAngle(modelHandle, x, y, z, worldSpace);
    }

    @Override
    public void setModelPositionAndYaw(long modelHandle, float x, float y, float z, float yawRadians) {
        NativePoseInputs.assign(modelHandle, "root", NativePoseInputs.bits(x), NativePoseInputs.bits(y), NativePoseInputs.bits(z), NativePoseInputs.bits(yawRadians));
        nativeFunc().SetModelPositionAndYaw(modelHandle, x, y, z, yawRadians);
    }

    @Override
    public void setTailPhysicsScale(long modelHandle, float blocksPerModelUnit) {
        nativeFunc().SetTailPhysicsScale(modelHandle, blocksPerModelUnit);
    }

    @Override
    public void setAutoBlinkEnabled(long modelHandle, boolean enabled) {
        NativePoseInputs.assign(modelHandle, "blink", enabled ? 1 : 0);
        nativeFunc().SetAutoBlinkEnabled(modelHandle, enabled);
    }

    @Override
    public void setEyeTrackingEnabled(long modelHandle, boolean enabled) {
        NativePoseInputs.assign(modelHandle, "eyeTracking", enabled ? 1 : 0);
        nativeFunc().SetEyeTrackingEnabled(modelHandle, enabled);
    }

    @Override
    public void setEyeMaxAngle(long modelHandle, float maxAngle) {
        NativePoseInputs.assign(modelHandle, "eyeMax", NativePoseInputs.bits(maxAngle));
        nativeFunc().SetEyeMaxAngle(modelHandle, maxAngle);
    }

    @Override
    public void setTailPhysicsOptions(long modelHandle, boolean idleLift, boolean movementBoost) {
        NativePoseInputs.assign(modelHandle, "tail", idleLift ? 1 : 0, movementBoost ? 1 : 0);
        nativeFunc().SetTailPhysicsOptions(modelHandle, idleLift, movementBoost);
    }

    @Override
    public void setEyeAngle(long modelHandle, float eyeX, float eyeY) {
        NativePoseInputs.assign(modelHandle, "eye", NativePoseInputs.bits(eyeX), NativePoseInputs.bits(eyeY));
        nativeFunc().SetEyeAngle(modelHandle, eyeX, eyeY);
    }

    @Override
    public void setModelLocomotion(long handle, int mode, boolean grounded, boolean terrain,
                                long tick, long frame, int world, int blockX, int blockY, int blockZ, float yaw,
                                float x, float y, float z, float entityX, float entityY, float entityZ, float dx, float dy, float dz,
                                float scale, ByteBuffer surfaces, int count) {
        if (!locomotionAvailable || handle == 0L) return;
        try {
            nativeFunc().SetModelLocomotion(handle, mode, grounded, terrain, tick, frame, world,
                    blockX, blockY, blockZ, yaw, x, y, z, entityX, entityY, entityZ, dx, dy, dz, scale, surfaces, count);
        } catch (UnsatisfiedLinkError missing) {
            locomotionAvailable = false;
            logger.warn("移动姿态 JNI 方法未找到，请重新编译 Rust 库");
        }
    }

    @Override
    public void setModelEnvironmentColliders(long modelHandle,
                                             float groundY,
                                             float modelScale,
                                             boolean allowFootIk,
                                             float leftFootSurfaceY,
                                             float rightFootSurfaceY,
                                             ByteBuffer blockAabbs,
                                             int blockCount) {
        if (!environmentCollisionAvailable || modelHandle == 0L
                || !Float.isFinite(modelScale) || modelScale <= 0.0f) {
            return;
        }
        float safeGroundY = Float.isInfinite(groundY) ? Float.NaN : groundY;
        float safeLeftFootY = Float.isInfinite(leftFootSurfaceY) ? Float.NaN : leftFootSurfaceY;
        float safeRightFootY = Float.isInfinite(rightFootSurfaceY) ? Float.NaN : rightFootSurfaceY;

        ByteBuffer safeBuffer = null;
        int safeCount = 0;
        if (blockAabbs != null && blockAabbs.isDirect() && blockCount > 0) {
            int maxFitCount = blockAabbs.capacity() / ENVIRONMENT_BLOCK_STRIDE_BYTES;
            safeCount = Math.min(Math.min(blockCount, MAX_ENVIRONMENT_BLOCK_COUNT), maxFitCount);
            if (safeCount > 0) {
                safeBuffer = blockAabbs;
            }
        }

        try {
            nativeFunc().SetModelEnvironmentColliders(
                    modelHandle,
                    safeGroundY,
                    modelScale,
                    allowFootIk,
                    safeLeftFootY,
                    safeRightFootY,
                    safeBuffer,
                    safeCount);
        } catch (UnsatisfiedLinkError missing) {
            environmentCollisionAvailable = false;
            logger.warn("环境碰撞 JNI 方法未找到，请重新编译 Rust 库");
        }
    }

    private void applyEnvironmentCollisionConfig(PhysicsConfigSnapshot physicsConfig) {
        if (!environmentCollisionAvailable) {
            return;
        }
        try {
            nativeFunc().SetEnvironmentCollisionConfig(
                    physicsConfig.groundCollisionEnabled(),
                    physicsConfig.blockCollisionEnabled(),
                    physicsConfig.footIkEnabled());
        } catch (UnsatisfiedLinkError missing) {
            environmentCollisionAvailable = false;
            logger.warn("环境碰撞配置 JNI 方法未找到，请重新编译 Rust 库");
        }
    }
}
