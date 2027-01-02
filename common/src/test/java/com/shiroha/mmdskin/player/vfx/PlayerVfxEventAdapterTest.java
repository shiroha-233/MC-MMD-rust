package com.shiroha.mmdskin.player.vfx;

import com.shiroha.mmdskin.model.runtime.ModelRequestKey;
import com.shiroha.mmdskin.model.runtime.ModelSubjectKind;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxFeatureGate;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxManifestLoader;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxPropCommand;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Pure-Java unit tests for Phase 1 Workstream B lifecycle and event sampling. */
class PlayerVfxEventAdapterTest {
    private static final String FISHING_MANIFEST = """
            {
              "schema_version": 1,
              "sockets": {
                "chest": {"bone": "上半身2"}
              },
              "effects": [
                {
                  "id": "box",
                  "type": "attached_prop",
                  "when": {"state": "fishing", "fade_out": 0.25},
                  "socket": "chest",
                  "asset": "props/gacha_box.pmx",
                  "animation": {"file": "props/open.vmd", "play_on": "fishing_biting", "playback": "once_hold"}
                }
              ]
            }
            """;

    private static final String ATTACK_HURT_MANIFEST = """
            {
              "schema_version": 1,
              "sockets": {
                "chest": {"bone": "上半身2"}
              },
              "effects": [
                {
                  "id": "atk_box",
                  "type": "attached_prop",
                  "when": {"event": "attack", "duration": 0.5},
                  "socket": "chest",
                  "asset": "props/a.pmx"
                },
                {
                  "id": "hurt_box",
                  "type": "attached_prop",
                  "when": {"event": "hurt", "duration": 0.5},
                  "socket": "chest",
                  "asset": "props/b.pmx"
                }
              ]
            }
            """;

    private static final class RecordingBridge implements VfxPropLifecycleBridge {
        final List<OwnerKey> disposedOwners = new ArrayList<>();
        final List<ModelRequestKey> disposedSubs = new ArrayList<>();
        final List<VfxPropCommand> commands = new ArrayList<>();
        final PlayerVfxEventAdapter enqueueTarget;
        int reloadAllCalls;
        int levelClosedCalls;
        int tickDrainCalls;

        RecordingBridge(PlayerVfxEventAdapter enqueueTarget) {
            this.enqueueTarget = enqueueTarget;
        }

        @Override
        public void onOwnerCommands(OwnerKey ownerKey, Path actorRoot, String ownerModelName,
                                    List<VfxPropCommand> cmds) {
            commands.addAll(cmds);
        }

        @Override
        public void onOwnerDisposed(OwnerKey ownerKey) {
            disposedOwners.add(ownerKey);
            if (enqueueTarget != null) {
                enqueueTarget.enqueueDeferredReload(ModelRequestKey.vfxProp(
                        ownerKey.worldGeneration(), ownerKey.playerUuid(), ownerKey.selectionGeneration(),
                        "box", "TestActor", "props/a.pmx"));
            }
        }

        @Override
        public void onSubModelDisposed(ModelRequestKey propKey) {
            disposedSubs.add(propKey);
        }

        @Override
        public void onRepositoryReloadAll() {
            reloadAllCalls++;
        }

        @Override
        public void onLevelRendererClosed() {
            levelClosedCalls++;
        }

        @Override
        public void tickDrain() {
            tickDrainCalls++;
        }
    }

    private static VfxPlanBinder.BoundPlan bindManifest(String json, VfxFeatureGate gate) {
        var res = VfxManifestLoader.loadFromBytes(json.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        VfxManifest manifest = assertInstanceOf(VfxManifest.LoadResult.Valid.class, res).manifest();
        return VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, gate, List.of());
    }

    @Test
    void zeroOverheadWhenManifestAbsentDoesNotAllocateOrTrack() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        RecordingBridge bridge = new RecordingBridge(null);
        adapter.configure(k -> fail("No reload expected"), bridge);
        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();
        int[] factoryCalls = {0};

        var result = adapter.resolveOrBind(world, uuid, player, model, 42L,
                Path.of("actor"), "TestActor", "model.pmx", false, false,
                owner -> {
                    factoryCalls[0]++;
                    return bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1);
                });

        assertNull(result);
        assertEquals(0, factoryCalls[0]);
        assertEquals(0, adapter.trackedPlayerCount());
        assertFalse(adapter.isTracked(uuid));

        int[] samplerCalls = {0};
        adapter.onClientTick(world, true, 10L, false, ref -> {
            samplerCalls[0]++;
            return null;
        });
        assertEquals(0, samplerCalls[0]);
        assertTrue(bridge.disposedOwners.isEmpty());
    }

    @Test
    void pauseFreezesClockAndSuppressesPulseGeneration() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        RecordingBridge bridge = new RecordingBridge(null);
        adapter.configure(k -> { }, bridge);
        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();
        Object hook = new Object();

        var binding = adapter.resolveOrBind(world, uuid, player, model, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(binding);

        adapter.onClientTick(world, true, 20L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook, false, false, 0, 0));
        double frozenTime = adapter.clockSeconds();
        assertEquals(1.0, frozenTime, 1e-6);

        // Pause for 40 ticks with biting=true -> clock frozen & NO bite pulse generated.
        adapter.onClientTick(world, true, 60L, true, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook, true, false, 0, 0));
        assertEquals(frozenTime, adapter.clockSeconds(), 1e-6);
        assertEquals(0L, binding.instance().biteTotal());
        assertTrue(adapter.isPaused());

        // Resume at tick 61 -> advances by exactly 1 tick (0.05s), NO catch-up burst!
        adapter.onClientTick(world, true, 61L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook, true, false, 0, 0));
        assertEquals(frozenTime + 0.05, adapter.clockSeconds(), 1e-6);
        assertEquals(1L, binding.instance().biteTotal());
        assertTrue(bridge.tickDrainCalls >= 3);
    }

    @Test
    void worldSwitchResetsClockAndDisposesOldGenerationEvenWithLowerGameTime() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        List<ModelRequestKey> reloaded = new ArrayList<>();
        RecordingBridge bridge = new RecordingBridge(adapter);
        adapter.configure(reloaded::add, bridge);

        Object worldA = new Object();
        Object worldB = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();

        var bindA = adapter.resolveOrBind(worldA, uuid, player, model, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(bindA);
        long genA = adapter.worldGeneration();

        adapter.onClientTick(worldA, true, 1000L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, null, false, false, 0, 0));
        assertEquals(50.0, adapter.clockSeconds(), 1e-6);

        // Switch to worldB with playerPresent=false -> MUST still detect world change & clean up!
        adapter.onClientTick(worldB, false, 0L, false, ref -> null);
        assertTrue(adapter.worldGeneration() > genA);
        assertTrue(bindA.instance().isDisposed());
        assertEquals(0, adapter.trackedPlayerCount());
        assertEquals(List.of(bindA.ownerKey()), bridge.disposedOwners);
        assertEquals(1, reloaded.size());
        assertEquals(0, adapter.deferredReloadQueueSize());

        // Enter worldB with lower gameTime=10 -> clock must NOT stall!
        adapter.onClientTick(worldB, true, 10L, false, ref -> null);
        assertEquals(0.5, adapter.clockSeconds(), 1e-6);
        adapter.onClientTick(worldB, true, 11L, false, ref -> null);
        assertEquals(0.55, adapter.clockSeconds(), 1e-6);
    }

    @Test
    void respawnAndStageTakeoverAndModelSwitchInvalidateImmediately() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        RecordingBridge bridge = new RecordingBridge(null);
        adapter.configure(k -> { }, bridge);
        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player1 = new Object();
        Object player2 = new Object();
        Object model1 = new Object();
        Object model2 = new Object();

        // Initial bind
        var b1 = adapter.resolveOrBind(world, uuid, player1, model1, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(b1);

        // Same-UUID respawn (new player object identity) -> immediately disposes old owner
        var b2 = adapter.resolveOrBind(world, uuid, player2, model1, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(b2);
        assertNotEquals(b1.ownerKey(), b2.ownerKey());
        assertTrue(b1.instance().isDisposed());

        // Model/variant identity switch -> immediately disposes b2
        var b3 = adapter.resolveOrBind(world, uuid, player2, model2, 11L,
                Path.of("actor"), "TestActor", "alt.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(b3);
        assertTrue(b2.instance().isDisposed());
        assertTrue(b3.ownerKey().selectionGeneration() > b2.ownerKey().selectionGeneration());

        // Stage takeover during tick -> immediately disposes b3 without waiting for cache timeout
        adapter.onClientTick(world, true, 1L, false, ref ->
                new PlayerVfxSample(uuid, player2, false, true, model2, 11L, "TestActor", "alt.pmx",
                        true, true, false, false, false, null, false, false, 0, 0));
        assertTrue(b3.instance().isDisposed());
        assertEquals(0, adapter.trackedPlayerCount());

        // Attempting to bind while stage takeover is active returns null
        assertNull(adapter.resolveOrBind(world, uuid, player2, model2, 11L,
                Path.of("actor"), "TestActor", "alt.pmx", true, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1)));
    }

    @Test
    void deferredReloadAndRepositoryReloadAllNeverSynchronouslyReload() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        List<ModelRequestKey> reloaded = new ArrayList<>();
        RecordingBridge bridge = new RecordingBridge(adapter);
        adapter.configure(reloaded::add, bridge);

        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();
        ModelRequestKey parentKey = new ModelRequestKey(ModelSubjectKind.PLAYER, uuid.toString(), "TestActor");
        ModelRequestKey propKey = ModelRequestKey.vfxProp(1L, uuid, 1L, "box", "TestActor", "props/a.pmx");

        var binding = adapter.resolveOrBind(world, uuid, player, model, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(binding);

        // Sub-model disposal forwards to onSubModelDisposed without synchronous reloadSubject.
        adapter.onManagedModelDisposed(propKey, new Object());
        assertEquals(List.of(propKey), bridge.disposedSubs);
        assertTrue(reloaded.isEmpty());

        // Parent disposed via repository extension: MUST enqueue, NOT synchronously call reloadSubject!
        adapter.onManagedModelDisposed(parentKey, model);
        assertTrue(binding.instance().isDisposed());
        assertTrue(reloaded.isEmpty(), "onManagedModelDisposed must never call reloadSubject synchronously");
        assertEquals(1, adapter.deferredReloadQueueSize());

        // Duplicate dispose is idempotent.
        adapter.onManagedModelDisposed(parentKey, model);
        assertEquals(1, bridge.disposedOwners.size());

        // Tick drains deferred queue safely.
        adapter.onClientTick(world, false, 2L, false, ref -> null);
        assertEquals(1, reloaded.size());
        assertEquals(0, adapter.deferredReloadQueueSize());

        // ReloadAll clears queues and does NOT invoke reloadSubject.
        reloaded.clear();
        var binding2 = adapter.resolveOrBind(world, uuid, player, model, 12L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(binding2);
        adapter.enqueueDeferredReload(propKey);
        assertEquals(1, adapter.deferredReloadQueueSize());
        adapter.onRepositoryReloadAll();
        assertTrue(binding2.instance().isDisposed());
        assertEquals(0, adapter.deferredReloadQueueSize());
        assertTrue(reloaded.isEmpty(), "onRepositoryReloadAll must clear queues without calling reloadSubject");
        assertEquals(1, bridge.reloadAllCalls);

        // Idempotent disconnect & levelRendererClosed.
        adapter.onDisconnect();
        adapter.onDisconnect();
        adapter.onLevelRendererClosed();
        adapter.onLevelRendererClosed();
        assertEquals(0, adapter.trackedPlayerCount());
        assertEquals(2, bridge.levelClosedCalls);
    }

    @Test
    void swingRestartHurtRisingEdgeAndRemoteHookSwitch() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        RecordingBridge bridge = new RecordingBridge(null);
        adapter.configure(k -> { }, bridge);
        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();

        var b = adapter.resolveOrBind(world, uuid, player, model, 5L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(ATTACK_HURT_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(b);

        // Baseline: already swinging and hurt=5 -> must NOT replay!
        adapter.onClientTick(world, true, 1L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 5L, "TestActor", "model.pmx",
                        false, true, false, false, false, null, false, true, 2, 5));
        assertFalse(b.instance().evaluate(adapter.clockSeconds()).effect("atk_box").visible());
        assertFalse(b.instance().evaluate(adapter.clockSeconds()).effect("hurt_box").visible());

        // Continuous swing restart (swingTime drops from 2 -> 0 while swinging stays true) + hurt countdown (5 -> 4).
        adapter.onClientTick(world, true, 2L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 5L, "TestActor", "model.pmx",
                        false, true, false, false, false, null, false, true, 0, 4));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("atk_box").visible());
        assertFalse(b.instance().evaluate(adapter.clockSeconds()).effect("hurt_box").visible());

        // Re-hit: hurtTime rises from 4 -> 10.
        adapter.onClientTick(world, true, 3L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 5L, "TestActor", "model.pmx",
                        false, true, false, false, false, null, false, false, 0, 10));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("hurt_box").visible());

        // Remote already-biting hook baseline + same-tick hook switch (no replay on new hook!).
        var fb = adapter.resolveOrBind(world, UUID.randomUUID(), player, model, 6L,
                Path.of("actor"), "TestActor", "model.pmx", false, true,
                owner -> bindManifest(FISHING_MANIFEST, VfxFeatureGate.PHASE_1));
        assertNotNull(fb);
        Object hook1 = new Object();
        Object hook2 = new Object();
        UUID fishUuid = fb.ownerKey().playerUuid();

        adapter.onClientTick(world, true, 4L, false, ref -> {
            if (ref.ownerKey().playerUuid().equals(fishUuid)) {
                return new PlayerVfxSample(fishUuid, player, false, true, model, 6L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook1, true, false, 0, 0);
            }
            return new PlayerVfxSample(uuid, player, false, true, model, 5L, "TestActor", "model.pmx",
                    false, true, false, false, false, null, false, false, 0, 0);
        });
        assertEquals(0L, fb.instance().biteTotal(), "First observation of already-biting remote hook must not replay");

        adapter.onClientTick(world, true, 5L, false, ref -> {
            if (ref.ownerKey().playerUuid().equals(fishUuid)) {
                return new PlayerVfxSample(fishUuid, player, false, true, model, 6L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook2, true, false, 0, 0);
            }
            return new PlayerVfxSample(uuid, player, false, true, model, 5L, "TestActor", "model.pmx",
                    false, true, false, false, false, null, false, false, 0, 0);
        });
        assertEquals(0L, fb.instance().biteTotal(), "Hook switch to already-biting hook must not replay");
    }

    @Test
    void renderTimeSecondsInterpolatesWithoutMutatingClockAndFreezesOnPause() {
        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        Object world = new Object();

        adapter.onClientTick(world, true, 20L, false, ref -> null);
        assertEquals(1.0, adapter.clockSeconds(), 1e-9);

        assertEquals(1.0, adapter.renderTimeSeconds(0.0), 1e-9);
        assertEquals(1.025, adapter.renderTimeSeconds(0.5), 1e-9);
        assertEquals(1.05, adapter.renderTimeSeconds(1.0), 1e-9);
        // Clamps out-of-range and non-finite partial ticks safely.
        assertEquals(1.0, adapter.renderTimeSeconds(-0.5), 1e-9);
        assertEquals(1.05, adapter.renderTimeSeconds(2.0), 1e-9);
        assertEquals(1.0, adapter.renderTimeSeconds(Double.NaN), 1e-9);
        assertEquals(1.0, adapter.renderTimeSeconds(Double.POSITIVE_INFINITY), 1e-9);
        // Logical clock must remain completely unmutated.
        assertEquals(1.0, adapter.clockSeconds(), 1e-9);

        // Frozen while paused regardless of partialTick.
        adapter.onClientTick(world, true, 25L, true, ref -> null);
        assertEquals(1.0, adapter.clockSeconds(), 1e-9);
        assertEquals(1.0, adapter.renderTimeSeconds(0.75), 1e-9);
        assertEquals(1.0, adapter.renderTimeSeconds(1.0), 1e-9);

        // Resuming advances from exact baseline.
        adapter.onClientTick(world, true, 26L, false, ref -> null);
        assertEquals(1.05, adapter.clockSeconds(), 1e-9);
        assertEquals(1.075, adapter.renderTimeSeconds(0.5), 1e-9);
    }

    @Test
    void updateMorphWeightsPreservesFishingStateAndSurvivesNextClientTick() {
        String morphManifest = """
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "glow", "type": "material_override", "when": {"morph": "发光", "source": "effective", "on": 0.05, "off": 0.03}, "target": {"model": "owner", "name": "Body"}, "emission": {"color": [1, 1, 1], "intensity": {"by": "weight", "from": 0, "to": 2}}}
                  ]
                }
                """;
        var res = VfxManifestLoader.loadFromBytes(morphManifest.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        VfxManifest manifest = assertInstanceOf(VfxManifest.LoadResult.Valid.class, res).manifest();
        var plan = VfxPlanBinder.bind(manifest,
                new VfxModelCatalog(List.of("上半身2"), List.of("Body"), List.of("发光")),
                null, VfxFeatureGate.PHASE_2, List.of());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("glow").status());

        PlayerVfxEventAdapter adapter = new PlayerVfxEventAdapter();
        adapter.configure(k -> { }, VfxPropLifecycleBridge.NOOP);
        Object world = new Object();
        UUID uuid = UUID.randomUUID();
        Object player = new Object();
        Object model = new Object();
        Object hook = new Object();

        var b = adapter.resolveOrBind(world, uuid, player, model, 10L,
                Path.of("actor"), "TestActor", "model.pmx", false, true, owner -> plan);
        assertNotNull(b);

        // Start fishing at tick 20.
        adapter.onClientTick(world, true, 20L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook, false, false, 0, 0));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("box").visible());
        assertFalse(b.instance().evaluate(adapter.clockSeconds()).effect("glow").visible());

        // Submit evaluated morph weights -> turns glow ON without dropping fishing box.
        assertTrue(adapter.updateMorphWeights(b.ownerKey(), java.util.Map.of(),
                java.util.Map.of("发光", 0.5f), adapter.clockSeconds()));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("box").visible());
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("glow").visible());
        assertEquals(0.5f, b.instance().evaluate(adapter.clockSeconds()).effect("glow").morphWeight(), 1e-5f);

        // Next client tick MUST preserve cached morph weights (no flicker off).
        adapter.onClientTick(world, true, 21L, false, ref ->
                new PlayerVfxSample(uuid, player, false, true, model, 10L, "TestActor", "model.pmx",
                        false, true, false, false, false, hook, false, false, 0, 0));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("box").visible());
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("glow").visible());

        // Paused morph updates are ignored.
        adapter.onClientTick(world, true, 22L, true, ref -> null);
        assertFalse(adapter.updateMorphWeights(b.ownerKey(), java.util.Map.of(),
                java.util.Map.of("发光", 0.0f), adapter.clockSeconds()));
        assertTrue(b.instance().evaluate(adapter.clockSeconds()).effect("glow").visible());
    }

    @Test
    void phase1GateDisablesPhase2To5PrimitivesCleanly() {
        String mixed = """
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "glow", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "name": "Body"}, "opacity": 0.5}
                  ]
                }
                """;
        var plan = bindManifest(mixed, VfxFeatureGate.PHASE_1);
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("box").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("glow").status());
    }
}
