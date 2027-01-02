package com.shiroha.mmdskin.player.vfx;

import com.google.gson.Gson;
import com.shiroha.mmdskin.asset.catalog.ModelCatalogEntry;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.config.UIConstants;
import com.shiroha.mmdskin.config.VfxSettings;
import com.shiroha.mmdskin.model.port.ModelRepositoryExtensionPort;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.animation.AnimationStateManager;
import com.shiroha.mmdskin.player.runtime.EntityAnimState;
import com.shiroha.mmdskin.player.sync.PlayerModelSyncService;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.world.entity.projectile.FishingHook;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Client-side singleton runtime connecting Minecraft tick/lifecycle hooks, player model selection,
 * and {@link PlayerVfxEventAdapter}.
 */
public final class PlayerVfxClientRuntime {
    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new Gson();
    private static final PlayerVfxClientRuntime INSTANCE = new PlayerVfxClientRuntime();

    private final PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
    private final ModelRepositoryExtensionPort repositoryExtension = new ModelRepositoryExtensionPort() {
        @Override
        public void onManagedModelDisposed(ManagedModel model) {
            if (model == null) {
                return;
            }
            adapter.onManagedModelDisposed(model.requestKey(), model);
        }

        @Override
        public void onRepositoryReloadAll() {
            adapter.onRepositoryReloadAll();
        }
    };

    private volatile ModelRepositoryPort modelRepository;
    private long settingsRevision = -1;

    private void refreshPolicy() {
        long next = VfxSettings.revision();
        if (next == settingsRevision) return;
        settingsRevision = next;
        for (OwnerKey owner : List.copyOf(adapter.trackedOwnerKeys())) {
            adapter.invalidateOwner(owner.playerUuid(), "vfx_settings_changed");
        }
    }

    private PlayerVfxClientRuntime() {
    }

    public static PlayerVfxClientRuntime get() {
        return INSTANCE;
    }

    /** Configures repository and prop controller collaborators (called from {@code ClientRenderRuntime}). */
    public void configure(ModelRepositoryPort modelRepository, VfxPropLifecycleBridge propLifecycleBridge) {
        this.modelRepository = modelRepository;
        this.adapter.configure(
                modelRepository != null ? modelRepository::reloadSubject : null,
                propLifecycleBridge);
    }

    public ModelRepositoryExtensionPort repositoryExtension() {
        return repositoryExtension;
    }

    public VfxPropLifecycleBridge propLifecycleBridge() {
        return adapter.propLifecycleBridge();
    }

    public long worldGeneration() {
        return adapter.worldGeneration();
    }

    public double currentLogicalTimeSeconds() {
        return adapter.clockSeconds();
    }

    /** Read-only sub-tick interpolated render timestamp (frozen while paused, never mutates clock). */
    public double renderTimeSeconds(float tickDelta) {
        return adapter.renderTimeSeconds(tickDelta);
    }

    public int trackedPlayerCount() {
        return adapter.trackedPlayerCount();
    }

    public void enqueueDeferredReload(ModelRequestKey propKey) {
        adapter.enqueueDeferredReload(propKey);
    }

    /**
     * Updates evaluated raw/effective morph weights for {@code ownerKey} once per completed pose
     * evaluation revision without triggering duplicate ticks or mutating the logical clock.
     */
    public boolean updateMorphWeights(OwnerKey ownerKey,
                                      Map<String, Float> rawWeights,
                                      Map<String, Float> effectiveWeights,
                                      double nowSeconds) {
        return adapter.updateMorphWeights(ownerKey, rawWeights, effectiveWeights, nowSeconds);
    }

    /**
     * Unified client tick entrypoint for both Fabric and NeoForge.
     * Must be invoked BEFORE any {@code player == null} early return so world switches and
     * deferred {@code reloadSubject} queues always drain.
     */
    public void onClientTick(Minecraft minecraft) {
        if (minecraft == null) {
            return;
        }
        refreshPolicy();
        ClientLevel level = minecraft.level;
        boolean playerPresent = minecraft.player != null;
        long gameTime = level != null ? level.getGameTime() : 0L;
        boolean paused = minecraft.isPaused();
        adapter.onClientTick(level, playerPresent, gameTime, paused,
                ref -> sampleTrackedPlayer(minecraft, level, ref));
    }

    /**
     * Resolves or binds an active VFX binding for rendering.
     *
     * <p>Zero-overhead fast path (A1): returns {@code null} immediately when the player's
     * {@link ManagedModel} has an absent or rejected VFX manifest.</p>
     */
    public PlayerVfxBinding resolveOrBindForRender(AbstractClientPlayer player,
                                                   ManagedModel managedModel,
                                                   NativeModelQueryPort queryPort) {
        if (player == null || managedModel == null) {
            return null;
        }
        VfxManifest.LoadResult loadResult = managedModel.vfxManifestResult();
        if (!(loadResult instanceof VfxManifest.LoadResult.Valid valid)) {
            if (adapter.trackedPlayerCount() > 0) {
                adapter.invalidateOwner(player.getUUID(), "manifest_absent");
            }
            return null;
        }

        refreshPolicy();
        if (!VfxSettings.enabled(managedModel.modelName(), player.isLocalPlayer())) {
            adapter.invalidateOwner(player.getUUID(), "vfx_disabled");
            return null;
        }
        ModelInstance modelInstance = managedModel.modelInstance();
        long modelHandle = modelInstance != null ? modelInstance.getModelHandle() : 0L;
        if (modelHandle == 0L) {
            adapter.invalidateOwner(player.getUUID(), "zero_model_handle");
            return null;
        }

        boolean stageTakeover = managedModel.entityState() != null && managedModel.entityState().playStageAnim;
        ModelCatalogEntry resolvedInfo = managedModel.resolvedModelInfo();
        String ownerModelName = managedModel.modelName();
        String selectedModelFile = resolvedInfo != null && resolvedInfo.getModelFileName() != null
                ? resolvedInfo.getModelFileName()
                : valid.manifest().modelFile();
        Path actorRoot = managedModel.resolvedActorRoot();

        PlayerVfxEventAdapter.BoundEntry bound = adapter.resolveOrBind(
                player.level(),
                player.getUUID(),
                player,
                managedModel,
                modelHandle,
                actorRoot,
                ownerModelName,
                selectedModelFile,
                stageTakeover,
                true,
                ownerKey -> bindPlan(ownerKey, valid, actorRoot, modelHandle, queryPort));
        if (bound == null) {
            return null;
        }

        return new PlayerVfxBinding(
                bound.ownerKey(),
                bound.instance(),
                bound.plan(),
                bound.actorRoot(),
                bound.ownerModelName(),
                bound.selectedModelFile(),
                bound.modelHandle(),
                managedModel);
    }

    public void onDisconnect() {
        adapter.onDisconnect();
    }

    public void onLevelRendererClosed() {
        adapter.onLevelRendererClosed();
    }

    public static boolean isValidOwnedHook(FishingHook hook, AbstractClientPlayer player) {
        return hook != null
                && player != null
                && !hook.isRemoved()
                && hook.isAlive()
                && hook.level() == player.level()
                && hook.getPlayerOwner() == player;
    }

    public static boolean isHookBiting(FishingHook hook) {
        return hook instanceof FishingHookBitingAccess access && access.mmdskin$isBiting();
    }

    public static VfxModelCatalog buildModelCatalog(long modelHandle, NativeModelQueryPort queryPort) {
        if (modelHandle == 0L || queryPort == null) {
            return VfxModelCatalog.empty();
        }
        List<String> bones = parseBoneNamesJson(queryPort.getBoneNames(modelHandle));
        int materialCount = Math.max(0, queryPort.getMaterialCount(modelHandle));
        List<String> materials = new ArrayList<>(materialCount);
        for (int i = 0; i < materialCount; i++) {
            String name = queryPort.getMaterialName(modelHandle, i);
            materials.add(name != null ? name : "");
        }
        int morphCount = Math.max(0, queryPort.getMorphCount(modelHandle));
        List<String> morphs = new ArrayList<>(morphCount);
        for (int i = 0; i < morphCount; i++) {
            String name = queryPort.getMorphName(modelHandle, i);
            morphs.add(name != null ? name : "");
        }
        return new VfxModelCatalog(bones, materials, morphs);
    }

    private static List<String> parseBoneNamesJson(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            String[] parsed = GSON.fromJson(json, String[].class);
            if (parsed == null || parsed.length == 0) {
                return List.of();
            }
            List<String> names = new ArrayList<>(parsed.length);
            for (String s : parsed) {
                names.add(s != null ? s : "");
            }
            return names;
        } catch (Exception e) {
            LOGGER.warn("[VFX] Failed to parse bone names JSON", e);
            return List.of();
        }
    }

    private VfxPlanBinder.BoundPlan bindPlan(OwnerKey ownerKey,
                                             VfxManifest.LoadResult.Valid valid,
                                             Path actorRoot,
                                             long modelHandle,
                                             NativeModelQueryPort queryPort) {
        VfxModelCatalog catalog = buildModelCatalog(modelHandle, queryPort);
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bindPrepared(valid, catalog, actorRoot);
        logDiagnosticsOnce(ownerKey, plan.diagnostics());
        return plan;
    }

    private static void logDiagnosticsOnce(OwnerKey ownerKey, List<VfxDiagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) {
            return;
        }
        for (VfxDiagnostic d : diagnostics) {
            if (d.code() == VfxDiagnostic.Code.FEATURE_PENDING) {
                LOGGER.debug("[VFX] owner={} model={} effect={} path={} code={} reason={} action={}",
                        ownerKey.asStableId(), d.modelFile(), d.effectId(), d.fieldPath(),
                        d.code(), d.reason(), d.degradationAction());
            } else if (d.severity() == VfxDiagnostic.Severity.ERROR) {
                LOGGER.error("[VFX] owner={} model={} effect={} path={} code={} reason={} action={}",
                        ownerKey.asStableId(), d.modelFile(), d.effectId(), d.fieldPath(),
                        d.code(), d.reason(), d.degradationAction());
            } else {
                LOGGER.warn("[VFX] owner={} model={} effect={} path={} code={} reason={} action={}",
                        ownerKey.asStableId(), d.modelFile(), d.effectId(), d.fieldPath(),
                        d.code(), d.reason(), d.degradationAction());
            }
        }
    }

    private PlayerVfxSample sampleTrackedPlayer(Minecraft minecraft,
                                                ClientLevel level,
                                                PlayerVfxEventAdapter.TrackedPlayerRef ref) {
        if (level == null
                || !(ref.playerIdentity() instanceof AbstractClientPlayer player)
                || !(ref.managedModelIdentity() instanceof ManagedModel trackedModel)) {
            return null;
        }
        boolean inCurrentWorld = player.level() == level && level.getEntity(player.getId()) == player;
        boolean removed = player.isRemoved() || !player.isAlive();
        if (removed || !inCurrentWorld) {
            return new PlayerVfxSample(ref.ownerKey().playerUuid(), player, removed, inCurrentWorld,
                    trackedModel, ref.modelHandle(), ref.ownerModelName(), ref.selectedModelFile(),
                    false, false, false, false, false, null, false, false, 0, 0);
        }

        // Verify current selected model identity via cheap peek (zero loading / zero disk I/O).
        ModelRepositoryPort repo = this.modelRepository;
        if (repo != null) {
            String playerName = player.getName().getString();
            boolean isLocal = minecraft.player != null && minecraft.player.getUUID().equals(player.getUUID());
            String selectedModel = PlayerModelSyncService.getPlayerModel(player.getUUID(), playerName, isLocal);
            if (selectedModel == null || selectedModel.isEmpty()
                    || selectedModel.equals(UIConstants.DEFAULT_MODEL_NAME)) {
                return null;
            }
            ManagedModel currentModel = repo.peek(ModelRequestKey.player(player, selectedModel));
            if (currentModel != trackedModel) {
                return null;
            }
        }

        ModelInstance modelInstance = trackedModel.modelInstance();
        long currentHandle = modelInstance != null ? modelInstance.getModelHandle() : 0L;
        boolean stageTakeover = trackedModel.entityState() != null && trackedModel.entityState().playStageAnim;
        if (currentHandle == 0L || currentHandle != ref.modelHandle() || stageTakeover) {
            return new PlayerVfxSample(ref.ownerKey().playerUuid(), player, false, true,
                    trackedModel, currentHandle, trackedModel.modelName(), ref.selectedModelFile(),
                    stageTakeover, false, false, false, false, null, false, false, 0, 0);
        }

        EntityAnimState.State loco = AnimationStateManager.sampleBaseLocomotionState(player);
        boolean idle = loco == EntityAnimState.State.Idle;
        boolean sprint = loco == EntityAnimState.State.Sprint;

        FishingHook hook = player.fishing;
        boolean validHook = isValidOwnedHook(hook, player);
        boolean hookBiting = validHook && isHookBiting(hook);

        ModelCatalogEntry resolvedInfo = trackedModel.resolvedModelInfo();
        String selectedModelFile = resolvedInfo != null && resolvedInfo.getModelFileName() != null
                ? resolvedInfo.getModelFileName()
                : ref.selectedModelFile();

        return new PlayerVfxSample(
                ref.ownerKey().playerUuid(),
                player,
                false,
                true,
                trackedModel,
                currentHandle,
                trackedModel.modelName(),
                selectedModelFile,
                false,
                idle,
                sprint,
                player.isUsingItem(),
                player.isInWater(),
                validHook ? hook : null,
                hookBiting,
                player.swinging,
                player.swingTime,
                player.hurtTime);
    }
}
