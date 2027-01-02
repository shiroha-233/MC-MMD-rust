package com.shiroha.mmdskin.model.port;

import com.shiroha.mmdskin.model.runtime.ModelInstance;

/** 文件职责：收口模型仓储与加载流程需要的运行时能力边界。 */
public interface ModelRuntimeAccessPort {

    boolean isRenderingShadows();

    ModelInstance createModelFromHandle(long modelHandle, String modelDir, boolean isPmd);

    long loadPmxModel(String modelFilePath, String modelDir, long layerCount);

    long loadPmdModel(String modelFilePath, String modelDir, long layerCount);

    long loadVrmModel(String modelFilePath, String modelDir, long layerCount);

    default long loadGltfModel(String modelFilePath, String modelDir, long layerCount) {
        return 0L;
    }

    int getMaterialCount(long modelHandle);

    String getMaterialTexturePath(long modelHandle, int materialIndex);

    default String getMaterialSphereTexturePath(long modelHandle, int materialIndex) { return ""; }

    default int getMaterialSphereTextureMode(long modelHandle, int materialIndex) { return 0; }

    void setMaterialVisible(long modelHandle, int materialIndex, boolean visible);

    void preloadTexture(String texturePath);

    default void preloadTexture(String texturePath, String kind, String context) {
        preloadTexture(texturePath);
    }

    void clearPreloadedTextures();

    void tickTextures();

    void deleteModel(long modelHandle);

    default void setTailPhysicsOptions(long modelHandle, boolean idleLift, boolean movementBoost) {
    }

    default void configurePropPose(long modelHandle) { }

    default void configureVfxPropPose(long modelHandle) {
        configurePropPose(modelHandle);
    }
}
