package com.shiroha.mmdskin.player.vfx;

import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxClock;
import com.shiroha.mmdskin.vfx.VfxInstance;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxPropCommand;
import com.shiroha.mmdskin.vfx.VfxStateSnapshot;

import java.lang.ref.WeakReference;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Pure-Java lifecycle and event sampling coordinator for VFX-enabled players.
 *
 * <p>Zero-overhead invariant (A1): players without a valid bound VFX manifest are never inserted
 * into {@link #trackedPlayers}, never allocate a {@link VfxInstance}, and are never sampled on tick.</p>
 */
public final class PlayerVfxEventAdapter {
    /** Handle passed to the client runtime sampler for each already-tracked player. */
    public record TrackedPlayerRef(
            OwnerKey ownerKey,
            Object playerIdentity,
            Object managedModelIdentity,
            long modelHandle,
            String ownerModelName,
            String selectedModelFile
    ) { }

    @FunctionalInterface
    public interface PlayerSampler {
        PlayerVfxSample sample(TrackedPlayerRef ref);
    }

    /** Callback returning a freshly bound plan only when an owner needs binding. */
    @FunctionalInterface
    public interface PlanFactory {
        VfxPlanBinder.BoundPlan createPlan(OwnerKey ownerKey);
    }

    /** Result of {@link #resolveOrBind}. */
    public record BoundEntry(
            OwnerKey ownerKey,
            VfxInstance instance,
            VfxPlanBinder.BoundPlan plan,
            Path actorRoot,
            String ownerModelName,
            String selectedModelFile,
            long modelHandle
    ) { }

    private VfxClock clock = new VfxClock();
    private final Map<UUID, TrackedPlayer> trackedPlayers = new LinkedHashMap<>();

    private final Object reloadQueueLock = new Object();
    private final Deque<ModelRequestKey> deferredReloadQueue = new ArrayDeque<>();
    private final Set<String> deferredReloadKeys = new HashSet<>();

    private volatile VfxPropLifecycleBridge propLifecycleBridge = VfxPropLifecycleBridge.NOOP;
    private volatile Consumer<ModelRequestKey> reloadSubjectSink;

    private Object currentWorldToken;
    private boolean worldInitialized;
    private long worldGeneration = 1L;
    private long nextSelectionGeneration = 1L;
    private long nextHookToken = 1L;

    private volatile boolean clearingRepository;
    private boolean drainingReloads;

    public void configure(Consumer<ModelRequestKey> reloadSubjectSink, VfxPropLifecycleBridge bridge) {
        this.reloadSubjectSink = reloadSubjectSink;
        this.propLifecycleBridge = bridge != null ? bridge : VfxPropLifecycleBridge.NOOP;
    }

    public VfxPropLifecycleBridge propLifecycleBridge() {
        return propLifecycleBridge;
    }

    public long worldGeneration() {
        return worldGeneration;
    }

    public double clockSeconds() {
        return clock.nowSeconds();
    }

    /**
     * Read-only interpolated render timestamp for the current frame.
     * Frozen at {@link #clockSeconds()} while paused; never mutates the logical {@link VfxClock}.
     */
    public double renderTimeSeconds(double partialTick) {
        double base = clock.nowSeconds();
        if (clock.isPaused() || !Double.isFinite(partialTick)) {
            return base;
        }
        double clamped = Math.max(0.0, Math.min(1.0, partialTick));
        return base + clamped / VfxLimits.TICKS_PER_SECOND;
    }

    public boolean isPaused() {
        return clock.isPaused();
    }

    public int trackedPlayerCount() {
        return trackedPlayers.size();
    }

    public boolean isTracked(UUID playerUuid) {
        return playerUuid != null && trackedPlayers.containsKey(playerUuid);
    }

    public int deferredReloadQueueSize() {
        synchronized (reloadQueueLock) {
            return deferredReloadQueue.size();
        }
    }

    public Collection<OwnerKey> trackedOwnerKeys() {
        if (trackedPlayers.isEmpty()) {
            return List.of();
        }
        List<OwnerKey> keys = new ArrayList<>(trackedPlayers.size());
        for (TrackedPlayer entry : trackedPlayers.values()) {
            keys.add(entry.ownerKey);
        }
        return Collections.unmodifiableList(keys);
    }

    /**
     * Enqueues a deferred {@code reloadSubject} request for safe draining outside
     * {@code ModelCache.clear()} or {@code onManagedModelDisposed}.
     */
    public void enqueueDeferredReload(ModelRequestKey propKey) {
        if (propKey == null || clearingRepository) {
            return;
        }
        String cacheKey = propKey.cacheKey();
        synchronized (reloadQueueLock) {
            if (clearingRepository) {
                return;
            }
            if (deferredReloadKeys.add(cacheKey)) {
                deferredReloadQueue.addLast(propKey);
            }
        }
    }

    /** Drains queued deferred {@code reloadSubject} requests without holding internal locks. */
    public void drainDeferredReloads() {
        if (drainingReloads || clearingRepository) {
            return;
        }
        Consumer<ModelRequestKey> sink = reloadSubjectSink;
        if (sink == null) {
            return;
        }
        drainingReloads = true;
        try {
            while (!clearingRepository) {
                ModelRequestKey next;
                synchronized (reloadQueueLock) {
                    next = deferredReloadQueue.pollFirst();
                    if (next != null) {
                        deferredReloadKeys.remove(next.cacheKey());
                    }
                }
                if (next == null) {
                    break;
                }
                sink.accept(next);
            }
        } finally {
            drainingReloads = false;
        }
    }

    /**
     * Detects world reference change (clearing the old generation immediately).
     * Returns {@code true} if the world changed during this call.
     */
    public boolean syncWorld(Object worldToken) {
        if (!worldInitialized) {
            worldInitialized = true;
            currentWorldToken = worldToken;
            return false;
        }
        if (worldToken == currentWorldToken) {
            return false;
        }
        currentWorldToken = worldToken;
        cleanupWorldGeneration("world_changed", true, false);
        return true;
    }

    /**
     * Runs one client tick.
     *
     * <p>Always checks world reference change and drains deferred reloads + prop bridge even when
     * {@code playerPresent} is {@code false} or {@code paused} is {@code true}.</p>
     */
    public void onClientTick(Object worldToken, boolean playerPresent, long gameTime, boolean paused,
                             PlayerSampler sampler) {
        syncWorld(worldToken);
        drainDeferredReloads();
        propLifecycleBridge.tickDrain();

        if (worldToken == null || !playerPresent) {
            return;
        }

        clock.setPaused(paused);
        clock.advanceToTick(gameTime, 0.0);
        if (paused || trackedPlayers.isEmpty() || sampler == null) {
            return;
        }

        double nowSeconds = clock.nowSeconds();
        List<TrackedPlayer> snapshot = new ArrayList<>(trackedPlayers.values());
        for (TrackedPlayer entry : snapshot) {
            // Skip if already removed by an earlier callback in this tick.
            if (trackedPlayers.get(entry.ownerKey.playerUuid()) != entry) {
                continue;
            }
            Object playerIdentity = entry.playerRef.get();
            Object modelIdentity = entry.managedModelRef.get();
            if (playerIdentity == null || modelIdentity == null) {
                disposeEntry(entry, nowSeconds, "weak_ref_cleared");
                continue;
            }

            TrackedPlayerRef ref = new TrackedPlayerRef(
                    entry.ownerKey,
                    playerIdentity,
                    modelIdentity,
                    entry.modelHandle,
                    entry.ownerModelName,
                    entry.selectedModelFile);
            PlayerVfxSample sample = sampler.sample(ref);
            if (sample == null || sample.removed() || !sample.inCurrentWorld()
                    || sample.stageTakeover()
                    || sample.playerIdentity() != playerIdentity
                    || sample.managedModelIdentity() != modelIdentity
                    || sample.modelHandle() == 0L
                    || sample.modelHandle() != entry.modelHandle
                    || !Objects.equals(sample.ownerModelName(), entry.ownerModelName)
                    || !Objects.equals(sample.selectedModelFile(), entry.selectedModelFile)) {
                String reason = sample == null ? "player_unavailable"
                        : sample.stageTakeover() ? "stage_takeover"
                        : (sample.removed() || !sample.inCurrentWorld()) ? "player_removed"
                        : "selection_changed";
                disposeEntry(entry, nowSeconds, reason);
                continue;
            }

            String hookId = resolveHookToken(entry, sample.validHookIdentity());
            long swingCount = updateSwingCounter(entry, sample.swinging(), sample.swingTime());
            entry.lastIdle = sample.idle();
            entry.lastSprint = sample.sprint();
            entry.lastUseItem = sample.useItem();
            entry.lastInWater = sample.inWater();
            entry.lastHookBiting = hookId != null && sample.hookBiting();
            entry.lastHurtTime = sample.hurtTime();

            VfxStateSnapshot vfxSnapshot = VfxStateSnapshot.builder()
                    .idle(sample.idle())
                    .sprint(sample.sprint())
                    .useItem(sample.useItem())
                    .inWater(sample.inWater())
                    .hook(hookId, entry.lastHookBiting)
                    .swingCount(swingCount)
                    .hurtTime(sample.hurtTime())
                    .build();
            if (!entry.lastRawMorphWeights.isEmpty() || !entry.lastEffectiveMorphWeights.isEmpty()) {
                vfxSnapshot = new VfxStateSnapshot(
                        vfxSnapshot.idle(), vfxSnapshot.sprint(), vfxSnapshot.useItem(), vfxSnapshot.inWater(),
                        vfxSnapshot.hookIdentity(), vfxSnapshot.hookBiting(), vfxSnapshot.swingCount(),
                        vfxSnapshot.hurtTime(), entry.lastRawMorphWeights, entry.lastEffectiveMorphWeights);
            }
            entry.instance.updateState(vfxSnapshot, nowSeconds, false);
            flushPendingCommands(entry);
        }

        // Flush any deferred reloads enqueued during disposal above.
        drainDeferredReloads();
    }

    /**
     * Submits evaluated raw and effective morph weights for an already-bound owner once per
     * completed pose evaluation revision, without mutating the logical clock or re-running ticks.
     */
    public boolean updateMorphWeights(OwnerKey ownerKey,
                                      Map<String, Float> rawWeights,
                                      Map<String, Float> effectiveWeights,
                                      double nowSeconds) {
        if (ownerKey == null || clock.isPaused()) {
            return false;
        }
        TrackedPlayer entry = trackedPlayers.get(ownerKey.playerUuid());
        if (entry == null || !entry.ownerKey.equals(ownerKey) || entry.instance.isDisposed()) {
            return false;
        }
        Map<String, Float> safeRaw = rawWeights == null || rawWeights.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(rawWeights));
        Map<String, Float> safeEffective = effectiveWeights == null || effectiveWeights.isEmpty()
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(effectiveWeights));
        entry.lastRawMorphWeights = safeRaw;
        entry.lastEffectiveMorphWeights = safeEffective;

        double evalTime = Double.isFinite(nowSeconds) ? nowSeconds : clock.nowSeconds();
        String hookId = entry.lastHookToken;
        VfxStateSnapshot snapshot = new VfxStateSnapshot(
                entry.lastIdle,
                entry.lastSprint,
                entry.lastUseItem,
                entry.lastInWater,
                hookId,
                hookId != null && entry.lastHookBiting,
                entry.swingCount,
                entry.lastHurtTime,
                safeRaw,
                safeEffective);
        entry.instance.updateState(snapshot, evalTime, false);
        flushPendingCommands(entry);
        return true;
    }

    /**
     * Resolves an existing tracked binding or creates a new one if {@code hasManifest} is true.
     *
     * <p>When {@code hasManifest} is {@code false}, immediately invalidates any stale entry for the
     * UUID and returns {@code null} without allocating a {@link VfxInstance} or inserting into
     * {@link #trackedPlayers}.</p>
     */
    public BoundEntry resolveOrBind(Object worldToken,
                                    UUID playerUuid,
                                    Object playerIdentity,
                                    Object managedModelIdentity,
                                    long modelHandle,
                                    Path actorRoot,
                                    String ownerModelName,
                                    String selectedModelFile,
                                    boolean stageTakeover,
                                    boolean hasManifest,
                                    PlanFactory planFactory) {
        syncWorld(worldToken);
        if (playerUuid == null || playerIdentity == null || managedModelIdentity == null
                || modelHandle == 0L || ownerModelName == null) {
            return null;
        }

        TrackedPlayer existing = trackedPlayers.get(playerUuid);
        if (stageTakeover || !hasManifest) {
            if (existing != null) {
                disposeEntry(existing, clock.nowSeconds(), stageTakeover ? "stage_takeover" : "manifest_absent");
            }
            return null;
        }

        if (existing != null && matchesBinding(existing, playerIdentity, managedModelIdentity,
                modelHandle, actorRoot, ownerModelName, selectedModelFile)) {
            return existing.asBoundEntry();
        }

        if (existing != null) {
            disposeEntry(existing, clock.nowSeconds(), "selection_changed");
        }

        if (planFactory == null) {
            return null;
        }
        OwnerKey ownerKey = new OwnerKey(worldGeneration, playerUuid, nextSelectionGeneration++);
        VfxPlanBinder.BoundPlan plan = planFactory.createPlan(ownerKey);
        if (plan == null) {
            return null;
        }

        List<VfxPropCommand> commandBuffer = new ArrayList<>();
        VfxInstance instance = new VfxInstance(ownerKey, plan, commandBuffer::add);
        TrackedPlayer created = new TrackedPlayer(
                ownerKey,
                playerIdentity,
                managedModelIdentity,
                modelHandle,
                actorRoot,
                ownerModelName,
                selectedModelFile,
                instance,
                plan,
                commandBuffer);
        trackedPlayers.put(playerUuid, created);
        return created.asBoundEntry();
    }

    /**
     * Handles disposal of a {@code ManagedModel} coming from {@code ModelRepositoryExtensionPort}.
     * Distinguishes sub-model ({@code VFX_PROP}), parent owner model, and already-reclaimed entries.
     * NEVER calls {@code reloadSubject} synchronously.
     */
    public void onManagedModelDisposed(ModelRequestKey requestKey, Object managedModelIdentity) {
        if (requestKey == null) {
            return;
        }
        if (requestKey.isVfxProp()) {
            propLifecycleBridge.onSubModelDisposed(requestKey);
            return;
        }
        if (managedModelIdentity == null || trackedPlayers.isEmpty()) {
            return;
        }
        double now = clock.nowSeconds();
        List<TrackedPlayer> toDispose = null;
        for (TrackedPlayer entry : trackedPlayers.values()) {
            Object trackedModel = entry.managedModelRef.get();
            if (trackedModel == null || trackedModel == managedModelIdentity) {
                if (toDispose == null) {
                    toDispose = new ArrayList<>(1);
                }
                toDispose.add(entry);
            }
        }
        if (toDispose != null) {
            for (TrackedPlayer entry : toDispose) {
                disposeEntry(entry, now, trackedPlayers.get(entry.ownerKey.playerUuid()) == entry
                        ? "owner_model_disposed" : "already_reclaimed");
            }
        }
    }

    /** Idempotent cleanup on repository reloadAll: clears queues without calling {@code reloadSubject}. */
    public void onRepositoryReloadAll() {
        clearingRepository = true;
        try {
            synchronized (reloadQueueLock) {
                deferredReloadQueue.clear();
                deferredReloadKeys.clear();
            }
            double now = clock.nowSeconds();
            List<TrackedPlayer> snapshot = new ArrayList<>(trackedPlayers.values());
            trackedPlayers.clear();
            for (TrackedPlayer entry : snapshot) {
                entry.instance.dispose(now, "repository_reload_all");
                flushPendingCommands(entry);
                propLifecycleBridge.onOwnerDisposed(entry.ownerKey);
            }
            propLifecycleBridge.onRepositoryReloadAll();
            // Clear again in case any listener attempted to enqueue during reloadAll.
            synchronized (reloadQueueLock) {
                deferredReloadQueue.clear();
                deferredReloadKeys.clear();
            }
        } finally {
            clearingRepository = false;
        }
    }

    /** Idempotent cleanup on disconnect/logout. */
    public void onDisconnect() {
        currentWorldToken = null;
        worldInitialized = false;
        cleanupWorldGeneration("disconnect", true, false);
        clock.setPaused(false);
    }

    /** Idempotent cleanup on {@code LevelRenderer.close()}. */
    public void onLevelRendererClosed() {
        cleanupWorldGeneration("level_renderer_closed", true, true);
    }

    /** Invalidates a specific owner immediately (e.g., manual reload or error path). */
    public void invalidateOwner(UUID playerUuid, String reason) {
        if (playerUuid == null) {
            return;
        }
        TrackedPlayer entry = trackedPlayers.get(playerUuid);
        if (entry != null) {
            disposeEntry(entry, clock.nowSeconds(), reason == null ? "owner_invalidated" : reason);
        }
    }

    private void cleanupWorldGeneration(String reason, boolean bumpWorldGen, boolean notifyLevelRendererClosed) {
        double now = clock.nowSeconds();
        if (bumpWorldGen) {
            worldGeneration++;
        }
        List<TrackedPlayer> snapshot = new ArrayList<>(trackedPlayers.values());
        trackedPlayers.clear();
        for (TrackedPlayer entry : snapshot) {
            entry.instance.dispose(now, reason);
            flushPendingCommands(entry);
            propLifecycleBridge.onOwnerDisposed(entry.ownerKey);
        }
        if (notifyLevelRendererClosed) {
            propLifecycleBridge.onLevelRendererClosed();
        }
        if (bumpWorldGen) {
            // Reset clock baseline so entering a new world with a lower gameTime never stalls time.
            this.clock = new VfxClock();
        }
        drainDeferredReloads();
        propLifecycleBridge.tickDrain();
    }

    private void disposeEntry(TrackedPlayer entry, double nowSeconds, String reason) {
        if (trackedPlayers.get(entry.ownerKey.playerUuid()) == entry) {
            trackedPlayers.remove(entry.ownerKey.playerUuid());
        }
        entry.instance.dispose(nowSeconds, reason);
        flushPendingCommands(entry);
        propLifecycleBridge.onOwnerDisposed(entry.ownerKey);
    }

    private void flushPendingCommands(TrackedPlayer entry) {
        if (entry.pendingCommands.isEmpty()) {
            return;
        }
        List<VfxPropCommand> batch = List.copyOf(entry.pendingCommands);
        entry.pendingCommands.clear();
        propLifecycleBridge.onOwnerCommands(entry.ownerKey, entry.actorRoot, entry.ownerModelName, batch);
    }

    private boolean matchesBinding(TrackedPlayer existing,
                                   Object playerIdentity,
                                   Object managedModelIdentity,
                                   long modelHandle,
                                   Path actorRoot,
                                   String ownerModelName,
                                   String selectedModelFile) {
        return existing.ownerKey.worldGeneration() == worldGeneration
                && existing.playerRef.get() == playerIdentity
                && existing.managedModelRef.get() == managedModelIdentity
                && existing.modelHandle == modelHandle
                && Objects.equals(existing.actorRoot, actorRoot)
                && Objects.equals(existing.ownerModelName, ownerModelName)
                && Objects.equals(existing.selectedModelFile, selectedModelFile);
    }

    private String resolveHookToken(TrackedPlayer entry, Object hookIdentity) {
        if (hookIdentity == null) {
            entry.lastHookRef = null;
            entry.lastHookToken = null;
            return null;
        }
        Object prev = entry.lastHookRef != null ? entry.lastHookRef.get() : null;
        if (prev != hookIdentity) {
            entry.lastHookRef = new WeakReference<>(hookIdentity);
            entry.lastHookToken = worldGeneration + ":hook:" + (nextHookToken++);
        }
        return entry.lastHookToken;
    }

    private static long updateSwingCounter(TrackedPlayer entry, boolean swinging, int swingTime) {
        if (!entry.swingBaselineInitialized) {
            entry.swingBaselineInitialized = true;
            entry.lastSwinging = swinging;
            entry.lastSwingTime = swingTime;
            return entry.swingCount;
        }
        if (swinging && (!entry.lastSwinging || swingTime < entry.lastSwingTime)) {
            entry.swingCount++;
        }
        entry.lastSwinging = swinging;
        entry.lastSwingTime = swingTime;
        return entry.swingCount;
    }

    private static final class TrackedPlayer {
        final OwnerKey ownerKey;
        final WeakReference<Object> playerRef;
        final WeakReference<Object> managedModelRef;
        final long modelHandle;
        final Path actorRoot;
        final String ownerModelName;
        final String selectedModelFile;
        final VfxInstance instance;
        final VfxPlanBinder.BoundPlan plan;
        final List<VfxPropCommand> pendingCommands;

        WeakReference<Object> lastHookRef;
        String lastHookToken;

        boolean swingBaselineInitialized;
        boolean lastSwinging;
        int lastSwingTime;
        long swingCount;

        boolean lastIdle = true;
        boolean lastSprint;
        boolean lastUseItem;
        boolean lastInWater;
        boolean lastHookBiting;
        int lastHurtTime;
        Map<String, Float> lastRawMorphWeights = Map.of();
        Map<String, Float> lastEffectiveMorphWeights = Map.of();

        TrackedPlayer(OwnerKey ownerKey,
                      Object playerIdentity,
                      Object managedModelIdentity,
                      long modelHandle,
                      Path actorRoot,
                      String ownerModelName,
                      String selectedModelFile,
                      VfxInstance instance,
                      VfxPlanBinder.BoundPlan plan,
                      List<VfxPropCommand> pendingCommands) {
            this.ownerKey = ownerKey;
            this.playerRef = new WeakReference<>(playerIdentity);
            this.managedModelRef = new WeakReference<>(managedModelIdentity);
            this.modelHandle = modelHandle;
            this.actorRoot = actorRoot;
            this.ownerModelName = ownerModelName;
            this.selectedModelFile = selectedModelFile;
            this.instance = instance;
            this.plan = plan;
            this.pendingCommands = pendingCommands;
        }

        BoundEntry asBoundEntry() {
            return new BoundEntry(ownerKey, instance, plan, actorRoot, ownerModelName,
                    selectedModelFile, modelHandle);
        }
    }
}
