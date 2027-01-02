package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.vertex.PoseStack;
import com.shiroha.mmdskin.bridge.runtime.NativeAnimationPort;
import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import com.shiroha.mmdskin.bridge.runtime.PropMotionHandle;
import com.shiroha.mmdskin.model.port.ModelRepositoryPort;
import com.shiroha.mmdskin.model.runtime.AnimationLibrary;
import com.shiroha.mmdskin.model.runtime.ManagedModel;
import com.shiroha.mmdskin.model.runtime.ModelInstance;
import com.shiroha.mmdskin.model.runtime.ModelRenderProperties;
import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.player.vfx.PlayerVfxEventAdapter;
import com.shiroha.mmdskin.player.vfx.PlayerVfxSample;
import com.shiroha.mmdskin.render.backend.BaseModelInstance;
import com.shiroha.mmdskin.render.pipeline.LightingHelper;
import com.shiroha.mmdskin.render.pipeline.RenderFrameClock;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.PropKey;
import com.shiroha.mmdskin.vfx.VfxFeatureGate;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxPropCommand;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts;
import net.minecraft.world.entity.Entity;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;

class VfxPropIntegrationTest {
    @TempDir
    Path tempDir;

    private Object prevDefaultAnimDir;
    private Object prevCustomAnimDir;

    @BeforeEach
    void seedAnimationDirs() throws Exception {
        Field defField = AnimationLibrary.class.getDeclaredField("defaultAnimDir");
        defField.setAccessible(true);
        Field customField = AnimationLibrary.class.getDeclaredField("customAnimDir");
        customField.setAccessible(true);
        prevDefaultAnimDir = defField.get(null);
        prevCustomAnimDir = customField.get(null);
        defField.set(null, tempDir.toString());
        customField.set(null, tempDir.toString());
    }

    @AfterEach
    void restoreAnimationDirs() throws Exception {
        Field defField = AnimationLibrary.class.getDeclaredField("defaultAnimDir");
        defField.setAccessible(true);
        Field customField = AnimationLibrary.class.getDeclaredField("customAnimDir");
        customField.setAccessible(true);
        defField.set(null, prevDefaultAnimDir);
        customField.set(null, prevCustomAnimDir);
    }

    @Test
    void renderSceneVfxPropHasExpectedFlags() {
        assertEquals(RenderScene.SceneType.WORLD, RenderScene.VFX_PROP.sceneType());
        assertTrue(RenderScene.VFX_PROP.isWorldScene());
        assertTrue(RenderScene.VFX_PROP.isVfxProp());
        assertFalse(RenderScene.VFX_PROP.appliesModelRootTransform());
        assertFalse(RenderScene.VFX_PROP.allowsPhysics());
        assertTrue(RenderScene.VFX_PROP.allowsOutline());
        assertTrue(RenderScene.VFX_PROP.allowsDraw());

        // Existing presets remain unaffected.
        assertFalse(RenderScene.WORLD.isVfxProp());
        assertTrue(RenderScene.WORLD.appliesModelRootTransform());
        assertFalse(RenderScene.HELD_ITEM.isVfxProp());
        assertTrue(RenderScene.HELD_ITEM.appliesModelRootTransform());
    }

    @Test
    void c3PreparedMotionAttachSeekAndIdempotentClose() {
        FakeAnimationPort animPort = new FakeAnimationPort();
        FakeModelInstance model = new FakeModelInstance(77L);

        PropMotionHandle.PreparedPropMotion prepared = PropMotionHandle.prepare(animPort, tempDir.resolve("open.vmd"));
        assertEquals(101L, prepared.animation());
        assertEquals(30.0f, prepared.endFrame());
        assertFalse(prepared.isClosed());
        assertFalse(prepared.isConsumed());

        PropMotionHandle handle = PropMotionHandle.attachPrepared(animPort, model, 77L, prepared);
        assertTrue(prepared.isConsumed());
        assertEquals(0, animPort.deleted.size());
        assertEquals(List.of("change:101@0", "change:0@1", "change:0@2", "loop:0=false", "speed:0=0.0", "resetPhysics"),
                model.calls);

        // Closing consumed PreparedPropMotion must NOT delete the attached handle.
        prepared.close();
        assertEquals(0, animPort.deleted.size());

        handle.seek(15.0f);
        handle.seek(15.0f); // deduplicated
        handle.seek(30.0f);
        assertEquals(List.of("seek:77@0=15.0", "seek:77@0=30.0"), animPort.seeks);

        handle.close();
        handle.close(); // idempotent
        assertEquals(List.of(101L), animPort.deleted);
    }

    @Test
    void c3UnattachedPreparedMotionCloseIsIdempotentAndMismatchRejects() {
        FakeAnimationPort animPort = new FakeAnimationPort();
        PropMotionHandle.PreparedPropMotion prepared1 = PropMotionHandle.prepare(animPort, tempDir.resolve("a.vmd"));
        prepared1.close();
        prepared1.close();
        assertEquals(List.of(101L), animPort.deleted);

        PropMotionHandle.PreparedPropMotion prepared2 = PropMotionHandle.prepare(animPort, tempDir.resolve("b.vmd"));
        FakeModelInstance model = new FakeModelInstance(88L);
        assertThrows(IllegalStateException.class,
                () -> PropMotionHandle.attachPrepared(animPort, model, 999L, prepared2));
        assertTrue(prepared2.isClosed());
        assertEquals(List.of(101L, 102L), animPort.deleted);
    }

    @Test
    void baseModelInstanceVfxPropForcesFirstFrameEvalWithZeroDeltaAndDeduplicates() {
        VfxTestBaseModel prop = new VfxTestBaseModel(55L);
        assertEquals(0L, prop.completedEvaluationRevision());

        RenderFrameClock.begin();
        prop.render(null, 0.0f, 0.0f, new Vector3f(), 0.0f, new PoseStack(), 0, RenderScene.VFX_PROP);
        prop.render(null, 0.0f, 0.0f, new Vector3f(), 0.0f, new PoseStack(), 0, RenderScene.VFX_PROP);

        assertEquals(1, prop.updateCount);
        assertEquals(0.0f, prop.lastDelta);
        assertEquals(1L, prop.completedEvaluationRevision());
        assertEquals(2, prop.drawCount);
        assertEquals(List.of(false), prop.physicsStates);

        // Bumping pose input revision forces re-evaluation even within the same frame.
        prop.markVfxPoseDirty();
        prop.render(null, 0.0f, 0.0f, new Vector3f(), 0.0f, new PoseStack(), 0, RenderScene.VFX_PROP);
        assertEquals(2, prop.updateCount);
        assertEquals(2L, prop.completedEvaluationRevision());
        assertEquals(3, prop.drawCount);
    }

    @Test
    void ownerAndPropScopesGuardSubmissionAndRestoreThreadLocals() {
        assertNull(VfxOwnerScope.current());
        assertNull(VfxPropRenderScope.currentLightData());

        LightingHelper.LightData ownerLight = new LightingHelper.LightData(8, 12, 1.0f, 0.75f);
        try (VfxOwnerScope scope = VfxOwnerScope.open(0.5f)) {
            assertFalse(scope.isSubmitted());
            assertEquals(0.5f, scope.ownerGlobalAlpha());

            Matrix4f root = new Matrix4f().translation(1.0f, 2.0f, 3.0f);
            scope.markSubmitted(root, ownerLight);
            root.identity(); // caller mutation must not corrupt captured copy

            assertTrue(scope.isSubmitted());
            assertEquals(1.0f, scope.ownerRootPoseA().m30());
            assertEquals(ownerLight, scope.ownerLightData());

            try (VfxPropRenderScope propScope = VfxPropRenderScope.open(ownerLight)) {
                assertEquals(ownerLight, VfxPropRenderScope.currentLightData());
            }
            assertNull(VfxPropRenderScope.currentLightData());
        }
        assertNull(VfxOwnerScope.current());
    }

    @Test
    void c3PropControllerEnforcesCapsAndStrictDeferredTeardownOrder() throws Exception {
        Files.createDirectories(tempDir.resolve("props"));
        Files.write(tempDir.resolve("props/gacha_box.pmx"), new byte[]{1, 2, 3});
        Files.write(tempDir.resolve("props/open.vmd"), new byte[]{1, 2, 3});

        FakeAnimationPort animPort = new FakeAnimationPort();
        List<String> reloaded = new CopyOnWriteArrayList<>();
        List<Runnable> deferredTasks = new ArrayList<>();
        Executor manualExecutor = deferredTasks::add;

        FakeModelInstance fakeProp = new FakeModelInstance(300L);
        ModelRepositoryPort repo = new ModelRepositoryPort() {
            @Override public ManagedModel acquire(ModelRequestKey key) {
                return new ManagedModel(key, key.modelName(), fakeProp, new Properties(), ModelRenderProperties.DEFAULT);
            }
            @Override public boolean isPending(ModelRequestKey key) { return false; }
            @Override public void reloadModel(String modelName) { }
            @Override public void reloadSubject(ModelRequestKey requestKey) { reloaded.add(requestKey.cacheKey()); }
            @Override public void reloadAll() { }
            @Override public void tick() { }
        };

        VfxPropController controller = new VfxPropController(
                repo, animPort, stubMatrixPort(), NativeModelQueryPort.noop(), manualExecutor, 4, 32);

        OwnerKey owner = new OwnerKey(1L, UUID.randomUUID(), 1L);
        // Open 5 props for the same owner -> 5th must be capped at 4.
        for (int i = 1; i <= 5; i++) {
            PropKey pk = new PropKey(owner, "p" + i, "props/box.pmx");
            controller.onOwnerCommands(owner, tempDir, "Actor", List.of(
                    new VfxPropCommand.OpenProp(pk, 1L, 0.0, "props/open.vmd")));
        }
        assertEquals(4, controller.activePropCountForOwner(owner));
        assertEquals(4, controller.activePropCount());
        assertEquals(4, deferredTasks.size());

        // Complete p1 preparation, attach on render thread, then release -> must close VMD before deferred reload.
        PropKey p1 = new PropKey(owner, "p1", "props/box.pmx");
        deferredTasks.get(0).run();
        ManagedModel ready = controller.acquireReadyProp(owner, "p1", null, 0.0, 0.0);
        assertNotNull(ready);

        controller.onOwnerCommands(owner, tempDir, "Actor", List.of(
                new VfxPropCommand.ReleaseProp(p1, 1L, 1.0, "done")));
        // Deferred reload has NOT fired yet.
        assertEquals(0, reloaded.size());
        assertEquals(1, controller.pendingDeferredReloadCount());
        assertEquals(1, animPort.deleted.size());

        controller.tickDrain();
        assertEquals(1, reloaded.size());
        assertEquals(0, controller.pendingDeferredReloadCount());

        // Late VMD completion for an invalidated prop must close immediately without attaching.
        PropKey p2 = new PropKey(owner, "p2", "props/box.pmx");
        controller.onOwnerCommands(owner, tempDir, "Actor", List.of(
                new VfxPropCommand.DisposeProp(p2, 1L, 1.0, "switch")));
        deferredTasks.get(1).run();
        assertEquals(2, animPort.deleted.size());
        controller.tickDrain();
        assertEquals(2, reloaded.size());
        assertEquals(0, controller.pendingDeferredReloadCount());

        // onSubModelDisposed must NOT enqueue recursive reloadSubject.
        ModelRequestKey p3Key = ModelRequestKey.vfxProp(
                owner.worldGeneration(), owner.playerUuid(), owner.selectionGeneration(),
                "p3", "Actor", "props/box.pmx");
        controller.onSubModelDisposed(p3Key);
        assertEquals(0, controller.pendingDeferredReloadCount());
        controller.tickDrain();
        assertEquals(2, reloaded.size());

        // onRepositoryReloadAll must clear queued reloads without invoking reloadSubject.
        PropKey p4 = new PropKey(owner, "p4", "props/box.pmx");
        controller.onOwnerCommands(owner, tempDir, "Actor", List.of(
                new VfxPropCommand.ReleaseProp(p4, 1L, 1.0, "fade_done")));
        assertEquals(1, controller.pendingDeferredReloadCount());
        controller.onRepositoryReloadAll();
        assertEquals(0, controller.pendingDeferredReloadCount());
        controller.tickDrain();
        assertEquals(2, reloaded.size());
        assertEquals(0, controller.activePropCount());
    }

    @Test
    void endToEndAdapterToControllerLateReadySeeks15AndHookSwitchKeepsLiveProp() throws Exception {
        Files.createDirectories(tempDir.resolve("props"));
        Files.write(tempDir.resolve("props/gacha_box.pmx"), new byte[]{1, 2, 3});
        Files.write(tempDir.resolve("props/open.vmd"), new byte[]{1, 2, 3});

        FakeAnimationPort animPort = new FakeAnimationPort();
        List<Runnable> bgTasks = new ArrayList<>();
        List<String> reloaded = new CopyOnWriteArrayList<>();
        FakeModelInstance fakeProp = new FakeModelInstance(500L);
        boolean[] modelAvailable = {false};

        ModelRepositoryPort repo = new ModelRepositoryPort() {
            @Override public ManagedModel acquire(ModelRequestKey key) {
                return modelAvailable[0]
                        ? new ManagedModel(key, key.modelName(), fakeProp, new Properties(), ModelRenderProperties.DEFAULT)
                        : null;
            }
            @Override public boolean isPending(ModelRequestKey key) { return !modelAvailable[0]; }
            @Override public void reloadModel(String modelName) { }
            @Override public void reloadSubject(ModelRequestKey requestKey) { reloaded.add(requestKey.cacheKey()); }
            @Override public void reloadAll() { }
            @Override public void tick() { }
        };

        VfxPropController controller = new VfxPropController(
                repo, animPort, stubMatrixPort(), NativeModelQueryPort.noop(), bgTasks::add, 4, 32);
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        adapter.configure(repo::reloadSubject, controller);

        Object world = new Object();
        Object player = new Object();
        Object modelId = new Object();
        UUID uuid = UUID.randomUUID();
        long modelHandle = 42L;

        VfxManifest manifest = new VfxManifest(
                1,
                "model.pmx",
                "vfx.json",
                Map.of("chest", new VfxManifest.SocketDef(
                        "chest", "owner", "上半身2", VfxManifest.Vec3.ZERO, VfxManifest.Vec3.ZERO)),
                List.of(new VfxManifest.PropEffect(
                        "box",
                        new VfxManifest.StateWhen(VfxManifest.StateSignal.FISHING, 0.0f, 0.25f),
                        "chest",
                        "props/gacha_box.pmx",
                        1.0f,
                        VfxManifest.PropLighting.TOON_LIT,
                        VfxManifest.PropBlend.SURFACE,
                        new VfxManifest.AnimationDef(
                                "props/open.vmd",
                                VfxManifest.EventSignal.FISHING_BITING,
                                VfxManifest.PlaybackMode.ONCE_HOLD))));

        VfxModelCatalog catalog = new VfxModelCatalog(
                List.of("上半身2"),
                List.of(),
                List.of());

        PlayerVfxEventAdapter.BoundEntry bound = adapter.resolveOrBind(
                world, uuid, player, modelId, modelHandle, tempDir, "Actor", "model.pmx", false, true,
                ownerKey -> VfxPlanBinder.bind(
                        manifest, catalog, VfxPlanBinder.AssetVerifier.forPackageRoot(tempDir),
                        VfxFeatureGate.ALL_ENABLED, List.of()));
        assertNotNull(bound);

        Object hookA = new Object();
        Object hookB = new Object();
        Object[] activeHook = {null};
        boolean[] hookBiting = {false};

        PlayerVfxEventAdapter.PlayerSampler sampler = ref -> new PlayerVfxSample(
                uuid, player, false, true, modelId, modelHandle, "Actor", "model.pmx",
                false, false, false, false, false,
                activeHook[0], hookBiting[0],
                false, 0, 0);

        // Tick 0: baseline (no hook)
        adapter.onClientTick(world, true, 0L, false, sampler);
        assertEquals(0, controller.activePropCount());

        // Tick 10: cast hookA -> OpenProp MUST be emitted even before sub-model is ready!
        activeHook[0] = hookA;
        adapter.onClientTick(world, true, 10L, false, sampler);
        assertEquals(1, controller.activePropCount());
        assertEquals(1, bgTasks.size());

        // Tick 30: biting rising edge while prop is still loading
        hookBiting[0] = true;
        adapter.onClientTick(world, true, 30L, false, sampler);

        // Tick 40: sub-model and VMD finally become ready -> MUST seek straight to frame 15.0 (NOT 0.0)!
        modelAvailable[0] = true;
        bgTasks.get(0).run();
        adapter.onClientTick(world, true, 40L, false, sampler);
        double t40 = adapter.clockSeconds();
        VfxRuntimePorts.EffectSnapshot preSnap = bound.instance().evaluate(t40).effect("box");
        assertNotNull(preSnap);
        ManagedModel ready = controller.acquireReadyProp(bound.ownerKey(), "box", bound.instance(), preSnap.animFrame(), t40);
        assertNotNull(ready);
        assertEquals(List.of("seek:500@0=15.0"), animPort.seeks);

        // Tick 41: switch directly from hookA -> hookB in the same tick; deferred reload MUST NOT evict live hookB prop!
        activeHook[0] = hookB;
        hookBiting[0] = false;
        adapter.onClientTick(world, true, 41L, false, sampler);
        controller.tickDrain();
        assertEquals(1, controller.activePropCount());
        assertEquals(0, reloaded.size());
    }

    private static NativeMatrixPort stubMatrixPort() {
        return new NativeMatrixPort() {
            @Override public long createMatrix() { return 0; }
            @Override public void deleteMatrix(long matrixHandle) { }
            @Override public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) { }
            @Override public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) { return false; }
        };
    }

    private static final class FakeAnimationPort implements NativeAnimationPort {
        final AtomicLong nextId = new AtomicLong(101L);
        final List<Long> deleted = new CopyOnWriteArrayList<>();
        final List<String> seeks = new ArrayList<>();

        @Override public long loadAnimation(long modelHandle, String animationPath) { return nextId.getAndIncrement(); }
        @Override public void deleteAnimation(long animationHandle) { deleted.add(animationHandle); }
        @Override public void mergeAnimation(long mergedAnimationHandle, long sourceAnimationHandle) { }
        @Override public boolean hasCameraData(long animationHandle) { return false; }
        @Override public boolean hasBoneData(long animationHandle) { return true; }
        @Override public boolean hasMorphData(long animationHandle) { return false; }
        @Override public float getAnimationMaxFrame(long animationHandle) { return 30.0f; }
        @Override public void seekLayer(long modelHandle, long layer, float frame) {
            seeks.add("seek:" + modelHandle + "@" + layer + "=" + frame);
        }
        @Override public void getCameraTransform(long animationHandle, float frame, ByteBuffer targetBuffer) { }
    }

    private static final class FakeModelInstance implements ModelInstance {
        final long handle;
        final List<String> calls = new ArrayList<>();

        FakeModelInstance(long handle) { this.handle = handle; }

        @Override public void render(Entity entityIn, float entityYaw, float entityPitch, Vector3f entityTrans,
                                     float tickDelta, PoseStack mat, int packedLight, RenderScene context) { }
        @Override public void changeAnim(long anim, long layer) { calls.add("change:" + anim + "@" + layer); }
        @Override public void transitionAnim(long anim, long layer, float transitionTime) { }
        @Override public void setLayerLoop(long layer, boolean loop) { calls.add("loop:" + layer + "=" + loop); }
        @Override public void setLayerSpeed(long layer, float speed) { calls.add("speed:" + layer + "=" + speed); }
        @Override public void setLayerWeight(long layer, float weight) { }
        @Override public void resetPhysics() { calls.add("resetPhysics"); }
        @Override public long getModelHandle() { return handle; }
        @Override public String getModelDir() { return ""; }
        @Override public boolean setLayerBoneMask(int layer, String rootBoneName) { return false; }
        @Override public boolean setLayerBoneExclude(int layer, String rootBoneName) { return false; }
        @Override public long getRamUsage() { return 0; }
        @Override public void dispose() { }
    }

    private static final class VfxTestBaseModel extends BaseModelInstance {
        int updateCount;
        int drawCount;
        float lastDelta = Float.NaN;
        final List<Boolean> physicsStates = new ArrayList<>();
        final AtomicInteger diagCalls = new AtomicInteger();

        VfxTestBaseModel(long handle) {
            this.model = handle;
            this.nativeRenderBackendPort = (NativeRenderBackendPort) Proxy.newProxyInstance(
                    NativeRenderBackendPort.class.getClassLoader(),
                    new Class<?>[]{NativeRenderBackendPort.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "setPhysicsEnabled" -> { physicsStates.add((Boolean) args[1]); yield null; }
                        case "poseInputRevision" -> 1L;
                        case "updateModelProfiled" -> false;
                        case "takeRustLogs", "takePhysicsDebugDiagnostic", "getIssueDebugDiagnostic" -> {
                            diagCalls.incrementAndGet();
                            yield "";
                        }
                        default -> throw new AssertionError("Unexpected call: " + method.getName());
                    });
        }

        @Override protected void onUpdate(float deltaTime) {
            updateCount++;
            lastDelta = deltaTime;
        }

        @Override protected void doRenderModel(Entity entityIn, float entityYaw, float entityPitch,
                                                 Vector3f entityTrans, PoseStack mat, int packedLight,
                                                 RenderScene context) {
            drawCount++;
        }

        @Override public void dispose() { }
    }
}
