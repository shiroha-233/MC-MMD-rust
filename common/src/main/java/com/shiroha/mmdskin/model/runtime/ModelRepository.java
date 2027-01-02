package com.shiroha.mmdskin.model.runtime;

import com.shiroha.mmdskin.config.ModelConfigData;
import com.shiroha.mmdskin.config.ModelConfigManager;
import com.shiroha.mmdskin.model.port.ModelDiagnosticsPort;
import com.shiroha.mmdskin.model.port.ModelRepositoryExtensionPort;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.port.ModelRuntimeAccessPort;
import com.shiroha.mmdskin.model.runtime.cache.ModelCache;
import com.shiroha.mmdskin.model.runtime.loading.ModelLoadCoordinator;
import com.shiroha.mmdskin.model.runtime.loading.ModelPropertiesLoader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** 文件职责：统一管理模型实例的异步加载、缓存、重载与诊断。 */
public final class ModelRepository implements ModelRepositoryPort, ModelDiagnosticsPort {
    private static final Logger logger = LogManager.getLogger();

    private final ModelRuntimeAccessPort runtimeAccessPort;
    private final ModelRepositoryExtensionPort extensionPort;
    private final ModelCache<ManagedModel> modelCache = new ModelCache<>("MMDModel");
    private final ModelLoadCoordinator loadCoordinator;
    private final AtomicInteger totalModelsLoaded = new AtomicInteger();

    public ModelRepository(ModelRuntimeAccessPort runtimeAccessPort) {
        this(runtimeAccessPort, new ModelRepositoryExtensionPort() {
        });
    }

    public ModelRepository(ModelRuntimeAccessPort runtimeAccessPort,
                           ModelRepositoryExtensionPort extensionPort) {
        if (runtimeAccessPort == null) {
            throw new IllegalArgumentException("runtimeAccessPort cannot be null");
        }
        this.runtimeAccessPort = runtimeAccessPort;
        this.extensionPort = extensionPort != null ? extensionPort : new ModelRepositoryExtensionPort() {
        };
        this.loadCoordinator = new ModelLoadCoordinator(runtimeAccessPort);
    }

    @Override
    public ManagedModel peek(ModelRequestKey requestKey) {
        if (requestKey == null) return null;
        ModelCache.CacheEntry<ManagedModel> entry = modelCache.get(requestKey.cacheKey());
        return entry == null ? null : entry.value;
    }

    @Override
    public ManagedModel acquire(ModelRequestKey requestKey) {
        if (requestKey == null || "unknown".equals(requestKey.modelName())) {
            return null;
        }

        ModelCache.CacheEntry<ManagedModel> cached = modelCache.get(requestKey.cacheKey());
        if (cached != null) {
            return cached.value;
        }

        if (runtimeAccessPort.isRenderingShadows()) {
            return null;
        }

        ManagedModel loadedModel = loadCoordinator.resolveOrQueue(
                requestKey,
                result -> finalizeLoadedModel(requestKey, result));
        if (loadedModel != null) {
            modelCache.put(requestKey.cacheKey(), loadedModel);
            totalModelsLoaded.incrementAndGet();
        }
        return loadedModel;
    }

    @Override
    public boolean isPending(ModelRequestKey requestKey) {
        return requestKey != null && loadCoordinator.isPending(requestKey.cacheKey());
    }

    @Override
    public void reloadModel(String modelName) {
        if (modelName == null || modelName.isBlank()) {
            return;
        }
        loadCoordinator.removeMatching(key -> matchesModelKey(key, modelName), this::cleanupLoadedResult);
        runtimeAccessPort.clearPreloadedTextures();
        modelCache.removeMatching(key -> matchesModelKey(key, modelName), this::disposeModel);
    }

    private static boolean matchesModelKey(String key, String modelName) {
        return key.endsWith(":" + modelName) || key.contains(":" + modelName + ":pmx:");
    }

    @Override
    public void reloadSubject(ModelRequestKey requestKey) {
        if (requestKey == null) {
            return;
        }
        loadCoordinator.removeMatching(key -> key.equals(requestKey.cacheKey()), this::cleanupLoadedResult);
        modelCache.removeMatching(key -> key.equals(requestKey.cacheKey()), this::disposeModel);
    }

    @Override
    public void reloadAll() {
        loadCoordinator.cancelAll(this::cleanupLoadedResult);
        modelCache.clear(this::disposeModel);
        extensionPort.onRepositoryReloadAll();
        runtimeAccessPort.clearPreloadedTextures();
    }

    @Override
    public void tick() {
        modelCache.tick(this::disposeModel);
        runtimeAccessPort.tickTextures();
    }

    @Override
    public List<ManagedModel> loadedModels() {
        Set<Long> seenHandles = new HashSet<>();
        List<ManagedModel> result = new ArrayList<>();
        modelCache.forEach((key, entry) -> collectModel(entry.value, seenHandles, result));
        try {
            for (ManagedModel externalModel : extensionPort.additionalLoadedModels()) {
                collectModel(externalModel, seenHandles, result);
            }
        } catch (Exception e) {
            logger.warn("Failed to collect external managed models", e);
        }
        return result;
    }

    @Override
    public int loadedWorldModelCount() {
        final int[] count = {0};
        modelCache.forEach((key, entry) -> {
            if (count[0] >= 2 || entry == null || entry.value == null
                    || entry.value.modelInstance() == null
                    || entry.value.modelInstance().getModelHandle() == 0L) return;
            if (entry.value.requestKey().subjectKind() != ModelSubjectKind.PAPERDOLL
                    && !entry.value.requestKey().isHeldItem()
                    && !entry.value.requestKey().isVfxProp()) count[0]++;
        });
        if (count[0] >= 2) return count[0];
        try {
            for (ManagedModel externalModel : extensionPort.additionalLoadedModels()) {
                if (externalModel == null || externalModel.modelInstance() == null
                        || externalModel.modelInstance().getModelHandle() == 0L
                        || externalModel.requestKey().subjectKind() == ModelSubjectKind.PAPERDOLL
                        || externalModel.requestKey().isHeldItem()
                        || externalModel.requestKey().isVfxProp()) continue;
                if (++count[0] >= 2) return count[0];
            }
        } catch (Exception e) {
            logger.warn("Failed to count external managed models", e);
        }
        return count[0];
    }

    @Override
    public int totalModelsLoaded() {
        return totalModelsLoaded.get();
    }

    @Override
    public int pendingReleaseCount() {
        return modelCache.pendingSize();
    }

    private ManagedModel finalizeLoadedModel(ModelRequestKey requestKey, ModelLoadCoordinator.AsyncLoadResult result) {
        try {
            ModelInstance modelInstance = runtimeAccessPort.createModelFromHandle(
                    result.modelHandle,
                    result.modelInfo.getFolderPath(),
                    result.modelInfo.isPMD());
            if (modelInstance == null) {
                cleanupLoadedResult(result);
                return null;
            }

            ManagedModel managedModel = createManagedModel(requestKey, modelInstance, result);
            return managedModel;
        } catch (Exception e) {
            logger.error("Failed to finalize model: {}", requestKey, e);
            cleanupLoadedResult(result);
            return null;
        }
    }

    private ManagedModel createManagedModel(ModelRequestKey requestKey,
                                            ModelInstance modelInstance,
                                            ModelLoadCoordinator.AsyncLoadResult result) {
        if (requestKey.isVfxProp()) {
            ManagedModel managedModel = new ManagedModel(
                    requestKey,
                    requestKey.modelName(),
                    modelInstance,
                    new Properties(),
                    ModelRenderProperties.DEFAULT,
                    result.modelInfo,
                    result.vfxManifestResult,
                    result.resolvedActorRoot);
            runtimeAccessPort.configureVfxPropPose(modelInstance.getModelHandle());
            return managedModel;
        }
        if (requestKey.subjectKind() == ModelSubjectKind.SCENE) {
            Properties properties = new Properties();
            ModelPropertiesLoader.loadFromDirectory(modelInstance.getModelDir(), properties);
            ManagedModel managedModel = new ManagedModel(
                    requestKey,
                    requestKey.modelName(),
                    modelInstance,
                    properties,
                    ModelRenderProperties.from(properties),
                    result.modelInfo,
                    result.vfxManifestResult,
                    result.resolvedActorRoot);
            modelInstance.resetPhysics();
            runtimeAccessPort.configurePropPose(modelInstance.getModelHandle());
            return managedModel;
        }
        ModelConfigData config = ModelConfigManager.getConfig(requestKey.modelName());
        Properties properties = loadProperties(requestKey.modelName());
        ManagedModel managedModel = new ManagedModel(
                requestKey,
                requestKey.modelName(),
                modelInstance,
                properties,
                ModelRenderProperties.from(properties),
                result.modelInfo,
                result.vfxManifestResult,
                result.resolvedActorRoot);
        // Prop PMX is independent geometry, not an alternate character skeleton.
        // Do not apply the character idle VMD or material indices to this model.
        if (requestKey.isHeldItem()) {
            // A prop's authored VMD must not be overwritten by character blink/look automation.
            runtimeAccessPort.configurePropPose(modelInstance.getModelHandle());
        } else {
            initializePhysicsOptions(modelInstance, config);
            modelInstance.changeAnim(managedModel.idleAnimation(), 0);
            applyMaterialVisibility(modelInstance.getModelHandle(), requestKey.modelName(), config);
        }
        return managedModel;
    }

    void initializePhysicsOptions(ModelInstance modelInstance, ModelConfigData config) {
        modelInstance.resetPhysics();
        // 新实例按已保存配置初始化尾巴物理。
        try {
            runtimeAccessPort.setTailPhysicsOptions(
                    modelInstance.getModelHandle(), config.tailIdleLiftEnabled, config.tailMovementBoostEnabled);
        } catch (Exception e) {
            logger.warn("Failed to apply tail physics options for {}", modelInstance.getModelName(), e);
        }
    }

    private Properties loadProperties(String modelName) {
        Properties properties = new Properties();
        ModelPropertiesLoader.load(modelName, properties);
        return properties;
    }

    private void applyMaterialVisibility(long modelHandle, String modelName, ModelConfigData config) {
        try {
            if (config.hiddenMaterials.isEmpty()) {
                return;
            }
            int materialCount = runtimeAccessPort.getMaterialCount(modelHandle);
            for (int index : config.hiddenMaterials) {
                if (index >= 0 && index < materialCount) {
                    runtimeAccessPort.setMaterialVisible(modelHandle, index, false);
                }
            }
        } catch (Exception e) {
            logger.warn("Failed to apply material visibility for {}", modelName, e);
        }
    }

    private void collectModel(ManagedModel model, Set<Long> seenHandles, List<ManagedModel> target) {
        if (model == null || model.modelInstance() == null) {
            return;
        }
        long handle = model.modelInstance().getModelHandle();
        if (handle != 0 && seenHandles.add(handle)) {
            target.add(model);
        }
    }

    private void disposeModel(ManagedModel model) {
        try {
            extensionPort.onManagedModelDisposed(model);
        } catch (Exception e) {
            logger.warn("Failed to notify model repository extension for {}", model != null ? model.modelName() : "unknown", e);
        }
        try {
            model.dispose();
        } catch (Exception e) {
            logger.error("Failed to dispose model {}", model != null ? model.modelName() : "unknown", e);
        }
    }

    private void cleanupLoadedResult(ModelLoadCoordinator.AsyncLoadResult result) {
        if (result != null && result.modelHandle != 0L) {
            runtimeAccessPort.deleteModel(result.modelHandle);
        }
    }
}
