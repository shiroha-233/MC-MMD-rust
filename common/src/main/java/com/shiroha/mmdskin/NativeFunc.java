/* 文件职责：声明 Java 调用 Rust 引擎的 JNI 边界。 */
package com.shiroha.mmdskin;

import java.nio.ByteBuffer;

public class NativeFunc {
    private static volatile NativeFunc inst;
    private static final Object lock = new Object();

    public static boolean isAndroid() { return NativeLibraryLoader.isAndroid(); }

    public static NativeFunc GetInst() {
        if (inst == null) {
            synchronized (lock) {
                if (inst == null) {
                    NativeFunc newInst = new NativeFunc();
                    NativeLibraryLoader.loadAndVerify(newInst);
                    inst = newInst;
                }
            }
        }
        return inst;
    }

    public native String GetVersion();

    public native String TakeRustLogs();

    public native byte ReadByte(long data, long pos);

    public native void CopyDataToByteBuffer(ByteBuffer buffer, long data, long pos);

    public native long LoadModelPMX(String filename, String dir, long layerCount);

    public native long LoadModelPMD(String filename, String dir, long layerCount);

    public native long LoadModelVRM(String filename, String dir, long layerCount);

    public native long LoadModelGLTF(String filename, String dir, long layerCount);

    public native boolean IsVrmModel(long model);

    public native void DeleteModel(long model);

    public native void UpdateModel(long model, float deltaTime);

    /** Optional v1 telemetry; 8 native-order longs, without retaining the direct buffer. */
    public native boolean UpdateModelProfiled(long model, float deltaTime, boolean cpuSkinning, java.nio.ByteBuffer output);

    /** 按次预算 ABI v1；能力不存在时保留旧入口。 */
    public native long GetEvaluationCapabilities();

    /** false 表示执行前拒绝；开始更新后不能返回 false 触发重跑。 */
    public native boolean UpdateModelParallel(long model, float deltaTime, boolean cpuSkinning,
                                              int threadBudget, boolean physicsParallel, ByteBuffer output);

    public native long GetVertexCount(long model);

    public native long GetPoss(long model);

    public native long GetNormals(long model);

    public native long GetUVs(long model);

    public native long GetEdgeScales(long model);

    public native int CopyEdgeScalesToBuffer(long model, ByteBuffer buffer, int vertexCount);

    public native long GetIndexElementSize(long model);

    public native long GetIndexCount(long model);

    public native long GetIndices(long model);

    public native long GetFirstPersonIndexCount(long model);

    public native long GetFirstPersonIndices(long model);

    public native int RefreshFirstPersonIndices(long model, ByteBuffer matrices,
                                                boolean gpuSkinning, ByteBuffer indices);

    public native long GetMaterialCount(long model);

    public native String GetMaterialTex(long model, long pos);

    public native String GetMaterialSpTex(long model, long pos);

    public native String GetMaterialToonTex(long model, long pos);

    public native long GetMaterialAmbient(long model, long pos);

    public native long GetMaterialDiffuse(long model, long pos);

    public native long GetMaterialSpecular(long model, long pos);

    public native float GetMaterialSpecularPower(long model, long pos);

    public native float GetMaterialAlpha(long model, long pos);

    public native long GetMaterialTextureMulFactor(long model, long pos);

    public native long GetMaterialTextureAddFactor(long model, long pos);

    public int GetMaterialSpTextureMode(long model, long pos) {
        GetInst(); // 先确保原生库已加载。
        return com.shiroha.mmdskin.bridge.runtime.SphereMaterialNative.getMode(model, Math.toIntExact(pos));
    }

    public native long GetMaterialSpTextureMulFactor(long model, long pos);

    public native long GetMaterialSpTextureAddFactor(long model, long pos);

    public native long GetMaterialToonTextureMulFactor(long model, long pos);

    public native long GetMaterialToonTextureAddFactor(long model, long pos);

    public native boolean GetMaterialBothFace(long model, long pos);

    public native long GetSubMeshCount(long model);

    public native int GetSubMeshMaterialID(long model, long pos);

    public native int GetSubMeshBeginIndex(long model, long pos);

    public native int GetSubMeshVertexCount(long model, long pos);

    public native void ChangeModelAnim(long model, long anim, long layer);

    public native void TransitionLayerTo(long model, long layer, long anim, float transitionTime);

    public native void SetLayerLoop(long model, long layer, boolean loop);

    /** 设置动画层播放速度；舞台逐帧 seek 时使用 0，避免同帧再次按 elapsed 推进。 */
    public native void SetLayerSpeed(long model, long layer, float speed);

    public native void SetLayerWeight(long model, long layer, float weight);

    public native boolean IsLayerAnimationFinished(long model, long layer);

    public native boolean SetLayerBoneMask(long model, long layer, String rootBoneName);

    public native boolean SetLayerBoneExclude(long model, long layer, String rootBoneName);

    public native void SeekLayer(long model, long layer, float frame);

    public native void ResetModelPhysics(long model);

    public native long CreateMat();

    public native void DeleteMat(long mat);

    public native boolean CopyMatToBuffer(long mat, java.nio.ByteBuffer buffer);

    public native void GetRightHandMat(long model, long mat);

    public native void GetLeftHandMat(long model, long mat);

    /** 提交本帧 TaCZ 手部模型局部目标；validMask 位 0 为左手、位 1 为右手。 */
    public native boolean SetTaczArmTargets(long model, float[] matrices, int validMask);

    /** 清除尚未被 native 更新周期取走的 TaCZ 瞬态双臂目标。 */
    public native void ClearTaczArmTargets(long model);

    /** 读取并清除最近一次更新结果：低 2 位为收到目标，高 2 位为成功应用。 */
    public native int GetLastTaczArmApplyResult(long model);

    /** 读取并清除左右手最终挂点诊断；output 必须恰有 24 项。 */
    public native boolean GetLastTaczArmDiagnostics(long model, float[] output);

    public native long LoadTexture(String filename);
    public native long LoadTextureLimited(String filename, int pixelLimit);

    public native void DeleteTexture(long tex);

    public native int GetTextureX(long tex);

    public native int GetTextureY(long tex);

    public native long GetTextureData(long tex);

    public native boolean TextureHasAlpha(long tex);

    public native long LoadAnimation(long model, String filename);

    public native void DeleteAnimation(long anim);

    public native boolean PreloadFbxFile(String path);

    public native String ListFbxStacks(String path);

    public native void ClearFbxCache();

    public native boolean HasCameraData(long anim);

    public native float GetAnimMaxFrame(long anim);

    public native void GetCameraTransform(long anim, float frame, ByteBuffer buffer);

    public native boolean HasBoneData(long anim);

    public native boolean HasMorphData(long anim);

    public native void MergeAnimation(long target, long source);

    public native void SetHeadAngle(long model, float x, float y, float z, boolean flag);

    public native void SetModelTransform(long model,
        float m00, float m01, float m02, float m03,
        float m10, float m11, float m12, float m13,
        float m20, float m21, float m22, float m23,
        float m30, float m31, float m32, float m33);

    public native void SetModelPositionAndYaw(long model, float posX, float posY, float posZ, float yaw);

    public boolean SetPropPhysicsAttachment(long prop, long owner, ByteBuffer transform) {
        return SetPropPhysicsAttachment(prop, owner, transform, 64);
    }
    public native boolean SetPropPhysicsAttachment(long prop, long owner, ByteBuffer transform, int byteLength);
    /** Atomically replaces all parent matrices and switch windows; zero means success. */
    public native int SetPropBindings(long model, int[] parentIndices, float[] matrices,
                                      int[] windowIndices, float[] windows);
    /** Fixed 192-byte (global/local/rest) packet; returns 3 matrices or a negative error code. */
    public native int GetPropBonePosePacket(long model, int boneIndex, ByteBuffer matrices, int byteLength);
    /**
     * Atomically samples evaluated bone globals and raw/effective morph weights into a little-endian
     * direct ByteBuffer without stepping physics. Returns bytes written or negative error code.
     */
    public native int CopyVfxPose(long model, int[] boneIndices, int[] rawMorphIndices,
                                  int[] effectiveMorphIndices, ByteBuffer out, int byteLength);
    public native boolean SetPropBoneParents(long model, int[] indices, float[] matrices);
    /** 每骨骼两帧窗口：previous, next；索引对应模型骨骼。 */
    public native boolean SetPropBoneWindows(long model, int[] indices, float[] windows);
    public native boolean GetPropBonePose(long model, int boneIndex, ByteBuffer matrices);
    public native boolean EvaluatePropPose(long model);

    public native void SetEyeAngle(long model, float eyeX, float eyeY);

    public native void SetEyeMaxAngle(long model, float maxAngle);

    public native void SetTailPhysicsScale(long model, float blocksPerModelUnit);

    public native void SetTailPhysicsOptions(long model, boolean idleLift, boolean movementBoost);

    public native void SetEyeTrackingEnabled(long model, boolean enabled);

    public native boolean IsEyeTrackingEnabled(long model);

    public native void SetAutoBlinkEnabled(long model, boolean enabled);

    public native boolean IsAutoBlinkEnabled(long model);

    public native void SetBlinkParams(long model, float interval, float duration);

    public native boolean InitPhysics(long model);

    public native void ResetPhysics(long model);

    public native void SetPhysicsEnabled(long model, boolean enabled);

    public native boolean IsPhysicsEnabled(long model);

    public native boolean HasPhysics(long model);

    public native String GetPhysicsDebugInfo(long model);

    public native String TakePhysicsDebugDiagnostic(long model);

    public native boolean IsMaterialVisible(long model, int index);

    public native void SetMaterialVisible(long model, int index, boolean visible);

    public native int SetMaterialVisibleByName(long model, String name, boolean visible);

    public native void SetAllMaterialsVisible(long model, boolean visible);

    public native String GetMaterialName(long model, int index);

    public native String GetMaterialNames(long model);

    public native int GetBoneCount(long model);

    public native long GetSkinningMatrices(long model);

    public native int CopySkinningMatricesToBuffer(long model, java.nio.ByteBuffer buffer);

    public native long GetBoneIndices(long model);

    public native int CopyBoneIndicesToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native long GetBoneWeights(long model);

    public native int CopyBoneWeightsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native long GetOriginalPositions(long model);

    public native int CopyOriginalPositionsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native long GetOriginalNormals(long model);

    public native int CopyOriginalNormalsToBuffer(long model, java.nio.ByteBuffer buffer, int vertexCount);

    public native String GetGpuSkinningDebugInfo(long model);

    public native void UpdateAnimationOnly(long model, float deltaTime);

    public native void InitGpuSkinningData(long model);

    public native void InitGpuMorphData(long model);

    public native int GetVertexMorphCount(long model);

    public native long GetGpuMorphOffsets(long model);

    public native long GetGpuMorphOffsetsSize(long model);

    public native long GetGpuMorphWeights(long model);

    public native void SyncGpuMorphWeights(long model);

    public native long CopyGpuMorphOffsetsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyGpuMorphWeightsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native boolean IsGpuMorphInitialized(long model);

    public native int ApplyVpdMorph(long model, String filename);
    public native long PrepareVpdPose(String filename);
    public native int ApplyPreparedVpdPose(long model, long pose);
    public native void DeletePreparedVpdPose(long pose);
    public native void ClearVpdPose(long model);
    public native boolean GetBoneMatByName(long model, long matrix, String boneName);
    public native float GetCameraEndFrame(long animation);
    public native float GetMotionEndFrame(long animation);

    public native boolean SetBoneOverride(long model, int boneIndex,
        float tx, float ty, float tz,
        float qx, float qy, float qz, float qw);

    public native boolean SetBoneOverrideByName(long model, String boneName,
        float tx, float ty, float tz,
        float qx, float qy, float qz, float qw);

    public native void ClearBoneOverrides(long model);

    public native int SetBoneOverrideBatch(long model, int[] boneIndices, float[] transforms);

    public native void SetExternalIkOverride(long model, String ikName, boolean enabled);

    public native void ClearExternalIkOverrides(long model);

    public native void ResetAllMorphs(long model);

    public native boolean SetMorphWeightByName(long model, String morphName, float weight);

    public native long GetMorphCount(long model);

    public native String GetMorphName(long model, int index);

    public native float GetMorphWeight(long model, int index);

    public native void SetMorphWeight(long model, int index, float weight);

    public native void InitGpuUvMorphData(long model);

    public native int GetUvMorphCount(long model);

    public native long GetGpuUvMorphOffsetsSize(long model);

    public native long CopyGpuUvMorphOffsetsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyGpuUvMorphWeightsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int GetMaterialMorphResultCount(long model);

    public native int CopyMaterialMorphResultsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int BatchGetSubMeshData(long model, java.nio.ByteBuffer buffer, boolean firstPersonView);

    public native int GetLodLevelCount(long model);

    public native int GetLodIndexCount(long model, int lodLevel);

    public native int CopyLodIndicesToBuffer(long model, int lodLevel, java.nio.ByteBuffer buffer);

    public native int GetLodActiveVertexCount(long model, int lodLevel);

    public native int CopyLodActiveVerticesToBuffer(long model, int lodLevel, java.nio.ByteBuffer buffer);

    public native int BatchGetSubMeshDataForLod(long model, java.nio.ByteBuffer buffer, int lodLevel, boolean firstPersonView);

    public native void SetLodCacheDir(String dir);

    /** 只读问题诊断快照；flags 的低三位选择类别，0x100 请求静态详情。 */
    public native String GetIssueDebugDiagnostic(long model, int flags);

    public native void SetPhysicsConfig(
        boolean enabled,
        float gravityY,
        float physicsFps,
        int maxSubstepCount,
        float inertiaStrength,
        float maxLinearVelocity,
        float maxAngularVelocity,
        boolean jointsEnabled,
        boolean kinematicFilter,
        boolean collisionEnabled,
        int collisionStabilityMode,
        float staticColliderScale,
        boolean debugLog
    );

    /** 修改补充刚体设置，并让已加载模型在下一帧重建物理。 */
    public native void SetBodyColliderFillConfig(boolean upperEnabled, boolean lowerEnabled);

    /** 配置环境地面碰撞、方块碰撞与台阶双足 IK 开关。 */
    public native void SetEnvironmentCollisionConfig(
        boolean groundEnabled,
        boolean blockEnabled,
        boolean footIkEnabled
    );

    /** 下发实体周边地面高度、双足支撑面高度与方块 AABB（DirectByteBuffer，最多 16 块）。 */
    public native void SetModelLocomotion(long handle, int mode, boolean grounded, boolean terrain,
                                long tick, long frame, int world, int blockX, int blockY, int blockZ, float yaw,
                                float x, float y, float z, float entityX, float entityY, float entityZ, float dx, float dy, float dz,
                                float scale, ByteBuffer surfaces, int count);

    public native void SetModelEnvironmentColliders(
        long modelHandle,
        float groundY,
        float modelScale,
        boolean allowFootIk,
        float leftFootSurfaceY,
        float rightFootSurfaceY,
        java.nio.ByteBuffer blockAabbs,
        int blockCount
    );

    public native void SetFirstPersonMode(long model, boolean enabled);

    public native boolean IsFirstPersonMode(long model);

    public native float GetHeadBonePositionY(long model);

    public native void GetEyeBonePosition(long model, float[] out);

    public native void GetFirstPersonCameraAnchorPosition(long model, float[] out);

    public native String GetBoneNames(long model);

    public native int CopyBonePositionsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native int CopyRealtimeUVsToBuffer(long model, java.nio.ByteBuffer buffer);

    public native long GetModelMemoryUsage(long model);

    public native void SetVRTrackingData(long model, float[] trackingData);

    public native void ApplyVRTrackingInput(long model, float[] trackingData);

    public native void SetVREnabled(long model, boolean enabled);

    public native void SetVRIKParams(long model, float armIKStrength);

    public native void SetVRHandMode(long model, int mode);
}
