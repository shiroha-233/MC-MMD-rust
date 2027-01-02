package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.asset.catalog.VfxPropAssetResolver;
import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.bridge.runtime.PropMotionHandle;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.vfx.VfxPropLifecycleBridge;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.PropKey;
import com.shiroha.mmdskin.vfx.VfxAssetResolver;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxInstance;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPropCommand;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Owns per-{@code (OwnerKey, effectId)} VFX attached prop acquisition, background VMD preparation,
 * render-thread {@link PropMotionHandle} attachment/seek/freeze, strict budget caps (4 per owner,
 * 32 global), and deterministic deferred teardown.
 * <p>
 * Never touches {@code StagePropAnimationController} or {@code HeldItemPmxRenderer}.
 * Never calls {@code reloadSubject} synchronously inside {@code onManagedModelDisposed}.
 * Never blocks the render thread waiting on a background VMD {@code Future}.
 */
public final class VfxPropController implements VfxPropLifecycleBridge, AutoCloseable {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);

    private static volatile VfxPropController instance;

    private final ModelRepositoryPort repositoryPort;
    private final NativeAnimationPort animationPort;
    private final NativeModelQueryPort queryPort;
    private final VfxPoseReader poseReader;
    private final Executor vmdExecutor;
    private final ExecutorService ownedExecutor;

    private final Map<PropKey, PropEntry> entriesByProp = new LinkedHashMap<>();
    private final Map<ModelRequestKey, PropKey> propByRequestKey = new LinkedHashMap<>();
    private final Queue<ModelRequestKey> deferredReloadQueue = new ConcurrentLinkedQueue<>();
    private final Set<ModelRequestKey> queuedReloadSet = ConcurrentHashMap.newKeySet();
    private VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();

    private final int maxPropsPerOwner;
    private final int maxPropsGlobal;

    public VfxPropController(ModelRepositoryPort repositoryPort,
                             NativeAnimationPort animationPort,
                             NativeMatrixPort matrixPort,
                             NativeModelQueryPort queryPort) {
        this(repositoryPort, animationPort, matrixPort, queryPort,
                createDefaultExecutor(), VfxLimits.MAX_PROPS_PER_OWNER, VfxLimits.MAX_PROPS_GLOBAL);
    }

    public VfxPropController(ModelRepositoryPort repositoryPort,
                             NativeAnimationPort animationPort,
                             NativeMatrixPort matrixPort,
                             NativeModelQueryPort queryPort,
                             Executor vmdExecutor,
                             int maxPropsPerOwner,
                             int maxPropsGlobal) {
        this.repositoryPort = Objects.requireNonNull(repositoryPort, "repositoryPort");
        this.animationPort = Objects.requireNonNull(animationPort, "animationPort");
        this.queryPort = Objects.requireNonNull(queryPort, "queryPort");
        this.poseReader = new VfxPoseReader(
                Objects.requireNonNull(matrixPort, "matrixPort"),
                this.queryPort);
        if (vmdExecutor == null) {
            this.ownedExecutor = createDefaultExecutor();
            this.vmdExecutor = this.ownedExecutor;
        } else {
            this.ownedExecutor = vmdExecutor instanceof ExecutorService es ? es : null;
            this.vmdExecutor = vmdExecutor;
        }
        this.maxPropsPerOwner = Math.max(0, maxPropsPerOwner);
        this.maxPropsGlobal = Math.max(0, maxPropsGlobal);
    }

    public static void install(VfxPropController controller) {
        instance = controller;
    }

    public static VfxPropController active() {
        return instance;
    }

    public VfxPoseReader poseReader() {
        return poseReader;
    }

    public VfxDiagnostic.Collector diagnostics() {
        return diagnostics;
    }

    public synchronized int activePropCount() {
        return entriesByProp.size();
    }

    public synchronized int activePropCountForOwner(OwnerKey ownerKey) {
        if (ownerKey == null) return 0;
        int count = 0;
        for (PropEntry entry : entriesByProp.values()) {
            if (ownerKey.equals(entry.propKey.ownerKey())) {
                count++;
            }
        }
        return count;
    }

    public int pendingDeferredReloadCount() {
        return deferredReloadQueue.size();
    }

    @Override
    public synchronized void onOwnerCommands(OwnerKey ownerKey,
                                             Path actorRoot,
                                             String ownerModelName,
                                             List<VfxPropCommand> commands) {
        if (ownerKey == null || commands == null || commands.isEmpty()) {
            return;
        }
        for (VfxPropCommand cmd : commands) {
            if (cmd instanceof VfxPropCommand.OpenProp open) {
                handleOpen(ownerKey, actorRoot, ownerModelName, open);
            } else if (cmd instanceof VfxPropCommand.SeekProp seek) {
                handleSeek(seek);
            } else if (cmd instanceof VfxPropCommand.SetAlpha alpha) {
                handleAlpha(alpha);
            } else if (cmd instanceof VfxPropCommand.ReleaseProp release) {
                teardownEntry(release.propKey(), release.generation(), true);
            } else if (cmd instanceof VfxPropCommand.DisposeProp dispose) {
                teardownEntry(dispose.propKey(), dispose.generation(), false);
            } else if (cmd instanceof VfxPropCommand.CancelLateTask cancel) {
                handleCancelLate(cancel);
            }
        }
    }

    @Override
    public synchronized void onOwnerDisposed(OwnerKey ownerKey) {
        if (ownerKey == null) return;
        VfxPrimitiveRuntime.release(ownerKey);
        VfxTextureResolver.releaseOwner(ownerKey);
        List<PropKey> toRemove = new ArrayList<>();
        for (PropEntry entry : entriesByProp.values()) {
            if (ownerKey.equals(entry.propKey.ownerKey())) {
                toRemove.add(entry.propKey);
            }
        }
        for (PropKey key : toRemove) {
            teardownEntryUnchecked(key, true);
        }
    }

    @Override
    public synchronized void onSubModelDisposed(ModelRequestKey propKey) {
        if (propKey == null) return;
        PropKey key = propByRequestKey.remove(propKey);
        if (key == null) return;
        PropEntry entry = entriesByProp.remove(key);
        if (entry == null) return;
        // ModelCache already disposed the native model handle; just invalidate and close VMD handle.
        // Do NOT re-enqueue reloadSubject to avoid recursive/double dispose.
        closeEntryResources(entry);
    }

    @Override
    public synchronized void onRepositoryReloadAll() {
        // ModelCache.clear() already disposed native model handles; close animation handles
        // and discard queued reloads WITHOUT invoking reloadSubject.
        for (PropEntry entry : entriesByProp.values()) {
            closeEntryResources(entry);
        }
        entriesByProp.clear();
        propByRequestKey.clear();
        deferredReloadQueue.clear();
        queuedReloadSet.clear();
        poseReader.clear();
        VfxTextureResolver.clear();
        VfxPrimitiveRuntime.clear();
        diagnostics = new VfxDiagnostic.Collector();
    }

    @Override
    public synchronized void onLevelRendererClosed() {
        for (PropEntry entry : entriesByProp.values()) {
            enqueueDeferredReload(entry.requestKey);
            closeEntryResources(entry);
        }
        entriesByProp.clear();
        propByRequestKey.clear();
        poseReader.clear();
        VfxTextureResolver.clear();
        VfxPrimitiveRuntime.clear();
    }

    @Override
    public void tickDrain() {
        List<ModelRequestKey> toReload = new ArrayList<>();
        synchronized (this) {
            ModelRequestKey key;
            while ((key = deferredReloadQueue.poll()) != null) {
                queuedReloadSet.remove(key);
                // Never evict a prop key that was reopened (e.g. same-tick hook switch or quick recast).
                if (!propByRequestKey.containsKey(key)) {
                    toReload.add(key);
                }
            }
        }
        for (ModelRequestKey key : toReload) {
            try {
                repositoryPort.reloadSubject(key);
            } catch (RuntimeException failure) {
                LOGGER.warn("[MMD VFX] Failed deferred prop reload for {}: {}", key.cacheKey(), failure.getMessage());
            }
        }
    }

    /**
     * Render-thread poll for a single prop effect of {@code ownerKey}.
     * Acquires the sub-model non-blockingly, attaches background-prepared VMD when ready,
     * seeks to {@code requestedFrame} (freezing on exit/fade), and marks pose dirty when changed.
     *
     * @return ready {@link ManagedModel} to draw this frame, or {@code null} if loading/capped/invalid
     */
    public synchronized ManagedModel acquireReadyProp(OwnerKey ownerKey,
                                                      String effectId,
                                                      VfxInstance vfxInstance,
                                                      Double evalAnimFrame,
                                                      double nowSeconds) {
        PropEntry entry = findEntry(ownerKey, effectId);
        if (entry == null || entry.invalidated) {
            return null;
        }
        ManagedModel managed = repositoryPort.acquire(entry.requestKey);
        if (managed == null || managed.modelInstance() == null) {
            return null;
        }
        ModelInstance model = managed.modelInstance();
        long modelHandle = model.getModelHandle();
        if (modelHandle == 0L) {
            return null;
        }

        // Handle model instance replacement safely.
        if (entry.attachedModelHandle != 0L
                && (entry.attachedModelHandle != modelHandle || entry.attachedModelIdentity != managed)) {
            closeMotionHandleOnly(entry);
            entry.attachedModelHandle = 0L;
            entry.attachedModelIdentity = null;
            entry.appliedSeekFrame = null;
            entry.readyReported = false;
        }

        if (entry.attachedModelHandle == 0L) {
            boolean hasAnim = entry.animationFile != null && !entry.animationFile.isEmpty();
            if (hasAnim) {
                PropMotionHandle.PreparedPropMotion prepared = entry.takePreparedMotion();
                if (prepared != null) {
                    try {
                        entry.motionHandle = PropMotionHandle.attachPrepared(
                                animationPort, model, modelHandle, prepared);
                        entry.attachedModelHandle = modelHandle;
                        entry.attachedModelIdentity = managed;
                        entry.appliedSeekFrame = null;
                        if (model instanceof BaseModelInstance base) {
                            base.markVfxPoseDirty();
                        }
                    } catch (RuntimeException failure) {
                        entry.motionPrepareFailed = true;
                        entry.attachedModelHandle = modelHandle;
                        entry.attachedModelIdentity = managed;
                        LOGGER.warn("[MMD VFX] Failed attaching prepared VMD '{}' for effect '{}': {}",
                                entry.animationFile, effectId, failure.getMessage());
                    }
                } else if (entry.motionPrepareFailed) {
                    // Degrade gracefully to static PMX when VMD is missing/invalid.
                    entry.attachedModelHandle = modelHandle;
                    entry.attachedModelIdentity = managed;
                    if (model instanceof BaseModelInstance base) {
                        base.markVfxPoseDirty();
                    }
                } else {
                    // VMD still preparing on background thread; do NOT block main thread.
                    return null;
                }
            } else {
                entry.attachedModelHandle = modelHandle;
                entry.attachedModelIdentity = managed;
                if (model instanceof BaseModelInstance base) {
                    base.markVfxPoseDirty();
                }
            }
        }

        Double effectiveAnimFrame = evalAnimFrame;
        if (!entry.readyReported && vfxInstance != null) {
            entry.readyReported = true;
            bindPropSubModelCatalog(vfxInstance, effectId, modelHandle);
            double endFrame = entry.motionHandle != null ? entry.motionHandle.endFrame() : 0.0;
            boolean accepted = vfxInstance.markPropReady(effectId, entry.generation, endFrame, nowSeconds);
            if (!accepted || entry.invalidated) {
                return null;
            }
            // Re-evaluate after markPropReady updates VfxTimeline.animEndFrame so late-ready props
            // seek directly to the continuous-time frame instead of stale frame 0.0.
            VfxRuntimePorts.EffectSnapshot fresh = vfxInstance.evaluate(nowSeconds).effect(effectId);
            if (fresh == null || !fresh.visible()) {
                return null;
            }
            effectiveAnimFrame = fresh.animFrame();
        }

        // Seek using continuous timeline frame when available, otherwise last SeekProp command.
        Double targetFrame = effectiveAnimFrame != null ? effectiveAnimFrame : entry.requestedFrame;
        if (entry.motionHandle != null && targetFrame != null && Double.isFinite(targetFrame)) {
            float f = (float) Math.max(0.0, targetFrame);
            if (entry.appliedSeekFrame == null || Float.compare(f, entry.appliedSeekFrame.floatValue()) != 0) {
                try {
                    entry.motionHandle.seek(f);
                    entry.appliedSeekFrame = (double) f;
                    if (model instanceof BaseModelInstance base) {
                        base.markVfxPoseDirty();
                    }
                } catch (RuntimeException failure) {
                    LOGGER.warn("[MMD VFX] Failed seeking prop '{}' to frame {}: {}",
                            effectId, f, failure.getMessage());
                }
            }
        }

        return managed;
    }

    public synchronized float propAlpha(OwnerKey ownerKey, String effectId) {
        PropEntry entry = findEntry(ownerKey, effectId);
        return entry == null ? 0.0f : entry.alpha;
    }

    public synchronized boolean hasActiveProps(OwnerKey ownerKey) {
        if (ownerKey == null) return false;
        for (PropEntry entry : entriesByProp.values()) {
            if (!entry.invalidated && ownerKey.equals(entry.propKey.ownerKey())) {
                return true;
            }
        }
        return false;
    }

    @Override
    public synchronized void close() {
        onLevelRendererClosed();
        tickDrain();
        if (ownedExecutor != null) {
            ownedExecutor.shutdownNow();
        }
    }

    private void handleOpen(OwnerKey ownerKey, Path actorRoot, String ownerModelName, VfxPropCommand.OpenProp open) {
        PropKey propKey = open.propKey();
        PropEntry existing = entriesByProp.get(propKey);
        if (existing != null && !existing.invalidated) {
            existing.generation = open.generation();
            existing.alpha = 1.0f;
            existing.readyReported = false;
            if (open.animationFile() != null && !open.animationFile().equals(existing.animationFile)) {
                closeMotionHandleOnly(existing);
                existing.discardPreparedMotion();
                existing.animationFile = open.animationFile();
                existing.motionPrepareFailed = false;
                existing.appliedSeekFrame = null;
                startPrepareMotion(existing, open.generation());
            }
            return;
        }

        // Enforce strict per-owner and global prop caps BEFORE submitting any load.
        if (activePropCountForOwner(ownerKey) >= maxPropsPerOwner) {
            recordBudgetClamped(ownerModelName, propKey.effectId(),
                    "Per-owner prop cap reached (" + maxPropsPerOwner + ")");
            return;
        }
        if (entriesByProp.size() >= maxPropsGlobal) {
            recordBudgetClamped(ownerModelName, propKey.effectId(),
                    "Global prop cap reached (" + maxPropsGlobal + ")");
            return;
        }

        String safeModelName = ownerModelName != null && !ownerModelName.isBlank() ? ownerModelName : "unknown";
        ModelRequestKey requestKey = ModelRequestKey.vfxProp(
                ownerKey.worldGeneration(),
                ownerKey.playerUuid(),
                ownerKey.selectionGeneration(),
                propKey.effectId(),
                safeModelName,
                propKey.normalizedAssetPath());
        // Cancel any queued deferred reload from an earlier generation (same-tick hook switch / recast).
        cancelDeferredReload(requestKey);
        PropEntry entry = new PropEntry(propKey, requestKey, actorRoot, safeModelName, open.generation(), open.animationFile());
        entriesByProp.put(propKey, entry);
        propByRequestKey.put(requestKey, propKey);

        if (entry.animationFile != null && !entry.animationFile.isEmpty()) {
            startPrepareMotion(entry, open.generation());
        }
    }

    private void handleSeek(VfxPropCommand.SeekProp seek) {
        PropEntry entry = entriesByProp.get(seek.propKey());
        if (entry == null || entry.invalidated || seek.generation() != entry.generation) {
            return;
        }
        entry.requestedFrame = seek.frame();
    }

    private void handleAlpha(VfxPropCommand.SetAlpha alpha) {
        PropEntry entry = entriesByProp.get(alpha.propKey());
        if (entry == null || entry.invalidated || alpha.generation() != entry.generation) {
            return;
        }
        entry.alpha = clamp01(alpha.alpha());
    }

    private void handleCancelLate(VfxPropCommand.CancelLateTask cancel) {
        PropEntry entry = entriesByProp.get(cancel.propKey());
        if (entry == null) {
            return;
        }
        if (cancel.generation() == entry.generation && entry.attachedModelHandle == 0L) {
            teardownEntryUnchecked(cancel.propKey(), true);
        }
    }

    private void teardownEntry(PropKey propKey, long generation, boolean matchGeneration) {
        PropEntry entry = entriesByProp.get(propKey);
        if (entry == null) {
            return;
        }
        if (matchGeneration && entry.generation != generation) {
            return;
        }
        teardownEntryUnchecked(propKey, true);
    }

    /**
     * Strict teardown order per {@code implementation_plan.md} §2.3:
     * 1. Invalidate entry request
     * 2. Close {@link PropMotionHandle} and any unattached prepared motion
     * 3. Enqueue deferred {@code reloadSubject(propKey)}
     */
    private void teardownEntryUnchecked(PropKey propKey, boolean scheduleReload) {
        PropEntry entry = entriesByProp.remove(propKey);
        if (entry == null) {
            return;
        }
        propByRequestKey.remove(entry.requestKey);
        closeEntryResources(entry);
        if (scheduleReload) {
            enqueueDeferredReload(entry.requestKey);
        }
    }

    private void closeEntryResources(PropEntry entry) {
        // Step 1: invalidate first so background tasks discard late results.
        entry.invalidated = true;
        // Step 2: close unattached prepared VMD and attached PropMotionHandle.
        entry.discardPreparedMotion();
        closeMotionHandleOnly(entry);
        if (entry.attachedModelHandle != 0L) {
            poseReader.evict(entry.attachedModelHandle, entry.attachedModelIdentity);
            entry.attachedModelHandle = 0L;
            entry.attachedModelIdentity = null;
        }
    }

    private static void closeMotionHandleOnly(PropEntry entry) {
        PropMotionHandle handle = entry.motionHandle;
        entry.motionHandle = null;
        if (handle != null) {
            try {
                handle.close();
            } catch (RuntimeException failure) {
                LOGGER.warn("[MMD VFX] Failed closing PropMotionHandle for {}: {}",
                        entry.propKey.effectId(), failure.getMessage());
            }
        }
    }

    private void bindPropSubModelCatalog(VfxInstance vfxInstance, String effectId, long modelHandle) {
        if (vfxInstance == null || vfxInstance.plan() == null || modelHandle == 0L) {
            return;
        }
        try {
            String rawBones = queryPort.getBoneNames(modelHandle);
            List<String> bones = parseJsonStringArray(rawBones);
            int matCount = Math.max(0, queryPort.getMaterialCount(modelHandle));
            List<String> materials = new ArrayList<>(matCount);
            for (int i = 0; i < matCount; i++) {
                String name = queryPort.getMaterialName(modelHandle, i);
                materials.add(name == null ? "" : name);
            }
            int morphCount = Math.max(0, queryPort.getMorphCount(modelHandle));
            List<String> morphs = new ArrayList<>(morphCount);
            for (int i = 0; i < morphCount; i++) {
                String name = queryPort.getMorphName(modelHandle, i);
                morphs.add(name == null ? "" : name);
            }
            vfxInstance.plan().bindSubModel(effectId, new VfxModelCatalog(bones, materials, morphs));
        } catch (RuntimeException failure) {
            LOGGER.warn("[MMD VFX] Failed binding sub-model catalog for prop '{}': {}",
                    effectId, failure.getMessage());
        }
    }

    private static List<String> parseJsonStringArray(String rawJson) {
        if (rawJson == null || rawJson.isBlank()) {
            return List.of();
        }
        try {
            String[] parsed = new com.google.gson.Gson().fromJson(rawJson, String[].class);
            if (parsed == null || parsed.length == 0) {
                return List.of();
            }
            List<String> out = new ArrayList<>(parsed.length);
            for (String s : parsed) {
                out.add(s == null ? "" : s);
            }
            return out;
        } catch (RuntimeException ignored) {
            return List.of();
        }
    }

    private void enqueueDeferredReload(ModelRequestKey requestKey) {
        if (requestKey != null && queuedReloadSet.add(requestKey)) {
            deferredReloadQueue.add(requestKey);
        }
    }

    private void cancelDeferredReload(ModelRequestKey requestKey) {
        if (requestKey != null && queuedReloadSet.remove(requestKey)) {
            deferredReloadQueue.remove(requestKey);
        }
    }

    private void startPrepareMotion(PropEntry entry, long targetGeneration) {
        if (entry.actorRoot == null || entry.animationFile == null || entry.animationFile.isEmpty()) {
            entry.motionPrepareFailed = true;
            return;
        }
        VfxAssetResolver.AssetResult resolved = VfxPropAssetResolver.resolvePropVmd(entry.actorRoot, entry.animationFile);
        if (!(resolved instanceof VfxAssetResolver.AssetResult.Resolved ok)) {
            entry.motionPrepareFailed = true;
            String reason = resolved instanceof VfxAssetResolver.AssetResult.Rejected rej
                    ? rej.reason()
                    : "VMD could not be resolved";
            LOGGER.warn("[MMD VFX] VMD rejected for effect '{}': {}", entry.propKey.effectId(), reason);
            return;
        }
        Path vmdPath = ok.realPath();
        entry.motionPrepareInFlight = true;
        try {
            vmdExecutor.execute(() -> {
                PropMotionHandle.PreparedPropMotion prepared = null;
                try {
                    prepared = PropMotionHandle.prepare(animationPort, vmdPath);
                    synchronized (VfxPropController.this) {
                        entry.motionPrepareInFlight = false;
                        if (entry.invalidated || entry.generation != targetGeneration) {
                            prepared.close();
                            prepared = null;
                            return;
                        }
                        entry.discardPreparedMotion();
                        entry.preparedMotion = prepared;
                        prepared = null;
                    }
                } catch (RuntimeException failure) {
                    if (prepared != null) {
                        try { prepared.close(); } catch (RuntimeException ignored) { }
                    }
                    synchronized (VfxPropController.this) {
                        entry.motionPrepareInFlight = false;
                        if (!entry.invalidated && entry.generation == targetGeneration) {
                            entry.motionPrepareFailed = true;
                        }
                    }
                    LOGGER.warn("[MMD VFX] Failed preparing VMD '{}' for effect '{}': {}",
                            entry.animationFile, entry.propKey.effectId(), failure.getMessage());
                }
            });
        } catch (RuntimeException reject) {
            entry.motionPrepareInFlight = false;
            entry.motionPrepareFailed = true;
        }
    }

    private PropEntry findEntry(OwnerKey ownerKey, String effectId) {
        if (ownerKey == null || effectId == null) return null;
        for (Iterator<PropEntry> it = entriesByProp.values().iterator(); it.hasNext(); ) {
            PropEntry entry = it.next();
            if (ownerKey.equals(entry.propKey.ownerKey()) && effectId.equals(entry.propKey.effectId())) {
                return entry;
            }
        }
        return null;
    }

    private void recordBudgetClamped(String modelFile, String effectId, String reason) {
        VfxDiagnostic diag = VfxDiagnostic.warn(
                modelFile,
                effectId,
                "$.effects." + effectId,
                VfxDiagnostic.Code.BUDGET_CLAMPED,
                reason,
                "defer_prop_load");
        if (diagnostics.add(diag)) {
            LOGGER.warn("[MMD VFX] {} (model={}, effect={})", reason, modelFile, effectId);
        }
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) return 0.0f;
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    private static ExecutorService createDefaultExecutor() {
        return Executors.newFixedThreadPool(2, runnable -> {
            Thread t = new Thread(runnable, "mmd-vfx-vmd-prep-" + WORKER_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        });
    }

    private static final class PropEntry {
        final PropKey propKey;
        final ModelRequestKey requestKey;
        final Path actorRoot;
        final String ownerModelName;
        volatile long generation;
        volatile boolean invalidated;
        String animationFile;
        volatile PropMotionHandle.PreparedPropMotion preparedMotion;
        volatile boolean motionPrepareInFlight;
        volatile boolean motionPrepareFailed;
        PropMotionHandle motionHandle;
        long attachedModelHandle;
        Object attachedModelIdentity;
        float alpha = 1.0f;
        Double requestedFrame;
        Double appliedSeekFrame;
        boolean readyReported;

        PropEntry(PropKey propKey, ModelRequestKey requestKey, Path actorRoot, String ownerModelName,
                  long generation, String animationFile) {
            this.propKey = propKey;
            this.requestKey = requestKey;
            this.actorRoot = actorRoot;
            this.ownerModelName = ownerModelName;
            this.generation = generation;
            this.animationFile = animationFile;
        }

        PropMotionHandle.PreparedPropMotion takePreparedMotion() {
            PropMotionHandle.PreparedPropMotion p = preparedMotion;
            preparedMotion = null;
            return p;
        }

        void discardPreparedMotion() {
            PropMotionHandle.PreparedPropMotion p = takePreparedMotion();
            if (p != null) {
                try { p.close(); } catch (RuntimeException ignored) { }
            }
        }
    }
}
