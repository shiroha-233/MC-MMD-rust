package com.shiroha.mmdskin.vfx;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Lifecycle tests covering B2, B3, B4, B5, and A6 from {@code verification.md}. */
class VfxRuntimeLifecycleTest {
    private static VfxManifest parse(String json) {
        var res = VfxManifestLoader.loadFromBytes(json.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        return assertInstanceOf(VfxManifest.LoadResult.Valid.class, res).manifest();
    }

    private static final String FISHING_WITH_SPARK_JSON = """
            {
              "schema_version": 1,
              "sockets": {
                "chest": {"bone": "上半身2"},
                "lid": {"model": "box", "bone": "ふた"}
              },
              "effects": [
                {
                  "id": "box",
                  "type": "attached_prop",
                  "when": {"state": "fishing", "fade_out": 0.25},
                  "socket": "chest",
                  "asset": "props/gacha_box.pmx",
                  "animation": {"file": "props/open.vmd", "play_on": "fishing_biting", "playback": "once_hold"}
                },
                {
                  "id": "spark",
                  "type": "particle_emitter",
                  "when": {"event": "fishing_biting", "duration": 0.1},
                  "socket": "lid",
                  "max_particles": 32,
                  "emitter": {
                    "space": "world", "blend": "additive", "texture": "textures/spark.png",
                    "burst": 24, "lifetime": [0.35, 0.8], "speed": [0.8, 1.6],
                    "size": [0.045, 0.008], "color_start": [1,1,1,1], "color_end": [1,1,1,0]
                  }
                }
              ]
            }
            """;

    @Test void b2LateReadyPropSeeksToCurrentFrameStaleReadyRejectedAndExpiredBurstDropped() {
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var ownerCatalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(manifest, ownerCatalog, null, VfxFeatureGate.ALL_ENABLED, List.of());
        OwnerKey owner = new OwnerKey(1L, UUID.randomUUID(), 1L);
        List<VfxPropCommand> cmds = new ArrayList<>();
        VfxInstance instance = new VfxInstance(owner, plan, cmds::add, false, 30.0);
        VfxClock clock = new VfxClock();

        instance.updateState(VfxStateSnapshot.idleFishing(null, false), clock.advanceToTick(0), false);
        instance.updateState(VfxStateSnapshot.idleFishing("a", false), clock.advanceToTick(10), false);
        long hookAGen = instance.currentGeneration("box");

        // Bite occurs at tick 30 while box is NOT yet ready.
        instance.updateState(VfxStateSnapshot.idleFishing("a", true), clock.advanceToTick(30), false);
        assertEquals(1, instance.biteTotal());
        assertTrue(cmds.stream().noneMatch(VfxPropCommand.TriggerBurst.class::isInstance));

        // Box becomes ready at tick 40 (0.5s after bite -> frame 15.0). Spark (0.1s duration) has EXPIRED!
        boolean accepted = instance.markPropReady("box", hookAGen, 30.0, clock.advanceToTick(40));
        assertTrue(accepted);
        assertTrue(cmds.stream().anyMatch(c ->
                c instanceof VfxPropCommand.SeekProp s && Math.abs(s.frame() - 15.0) < 1e-4));
        assertEquals(1L, instance.expiredBurstCount());
        assertTrue(cmds.stream().noneMatch(VfxPropCommand.TriggerBurst.class::isInstance));

        // End hook "a" at tick 62 and cast hook "b" at tick 68; stale ready for hookAGen must be cancelled!
        instance.updateState(VfxStateSnapshot.idleFishing(null, false), clock.advanceToTick(62), false);
        instance.updateState(VfxStateSnapshot.idleFishing(null, false), clock.advanceToTick(67), false);
        instance.updateState(VfxStateSnapshot.idleFishing("b", false), clock.advanceToTick(68), false);

        cmds.clear();
        assertFalse(instance.markPropReady("box", hookAGen, 30.0, clock.nowSeconds()));
        assertTrue(cmds.stream().anyMatch(c ->
                c instanceof VfxPropCommand.CancelLateTask cancel && cancel.generation() == hookAGen));
    }

    @Test void b2ValidLateReadyBurstWithinWindowFiresOnceWithAgeOffset() {
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var ownerCatalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(manifest, ownerCatalog, null, VfxFeatureGate.ALL_ENABLED, List.of());
        List<VfxPropCommand> cmds = new ArrayList<>();
        VfxInstance instance = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, cmds::add, false, 30.0);
        VfxClock clock = new VfxClock();

        instance.updateState(VfxStateSnapshot.idleFishing(null, false), clock.advanceToTick(0), false);
        instance.updateState(VfxStateSnapshot.idleFishing("a", false), clock.advanceToTick(10), false);
        long gen = instance.currentGeneration("box");
        instance.updateState(VfxStateSnapshot.idleFishing("a", true), clock.advanceToTick(30), false);

        // Ready 1 tick (0.05s) later — inside 0.1s event duration.
        assertTrue(instance.markPropReady("box", gen, 30.0, clock.advanceToTick(31)));
        var bursts = cmds.stream().filter(VfxPropCommand.TriggerBurst.class::isInstance)
                .map(VfxPropCommand.TriggerBurst.class::cast).toList();
        assertEquals(1, bursts.size());
        assertEquals(24, bursts.get(0).count());
        assertEquals(0.05, bursts.get(0).ageOffsetSeconds(), 1e-4);
    }

    @Test void b3PauseFreezesClockWithoutCatchUpAndSkipsPulseGeneration() {
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var plan = VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        VfxInstance instance = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, null, true, 30.0);
        VfxClock clock = new VfxClock();

        instance.updateState(VfxStateSnapshot.idleFishing(null, false), clock.advanceToTick(0), false);
        instance.updateState(VfxStateSnapshot.idleFishing("a", false), clock.advanceToTick(10), false);
        instance.updateState(VfxStateSnapshot.idleFishing("a", true), clock.advanceToTick(30), false);
        double frozenTime = clock.nowSeconds();

        clock.setPaused(true);
        assertEquals(frozenTime, clock.advanceToTick(70), 1e-9);
        assertEquals(frozenTime, clock.advanceBySeconds(2.0), 1e-9);
        var pausedPulses = instance.updateState(VfxStateSnapshot.idleFishing("a", false), clock.nowSeconds(), true);
        assertTrue(pausedPulses.isEmpty());

        clock.setPaused(false);
        double resumed = clock.advanceBySeconds(0.5);
        assertEquals(frozenTime + 0.5, resumed, 1e-9);
        assertEquals(15.0, instance.evaluate(resumed).effect("box").animFrame(), 1e-4);
    }

    @Test void b4SignalsMorphHysteresisAndSmoothReentryDuringFadeOut() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "use_fx", "type": "attached_prop", "when": {"state": "use_item", "fade_in": 0.5, "fade_out": 0.5}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "atk_fx", "type": "material_override", "when": {"event": "attack", "duration": 0.3}, "target": {"model": "owner", "name": "Body"}, "opacity": 0.5},
                    {"id": "hurt_fx", "type": "material_override", "when": {"event": "hurt", "duration": 0.3}, "target": {"model": "owner", "name": "Body"}, "opacity": 0.5},
                    {"id": "glow_fx", "type": "material_override", "when": {"morph": "发光", "source": "effective", "on": 0.05, "off": 0.03}, "target": {"model": "owner", "name": "Body"}, "emission": {"color": [1,1,1], "intensity": {"by": "weight", "from": 0, "to": 2}}}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2"), List.of("Body"), List.of("发光"));
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());
        VfxInstance instance = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, null, true, 30.0);

        // Baseline: morph at 0.02 (off).
        instance.updateState(VfxStateSnapshot.builder().effectiveMorph("发光", 0.02f).build(), 0.0, false);
        assertFalse(instance.evaluate(0.0).effect("glow_fx").visible());

        // C5 hysteresis sequence: 0.02 (off), 0.06 (on), 0.04 (stays on), 0.03 (off).
        instance.updateState(VfxStateSnapshot.builder().effectiveMorph("发光", 0.06f).build(), 0.1, false);
        assertTrue(instance.evaluate(0.1).effect("glow_fx").visible());
        instance.updateState(VfxStateSnapshot.builder().effectiveMorph("发光", 0.04f).build(), 0.2, false);
        assertTrue(instance.evaluate(0.2).effect("glow_fx").visible());
        instance.updateState(VfxStateSnapshot.builder().effectiveMorph("发光", 0.03f).build(), 0.3, false);
        assertFalse(instance.evaluate(0.3).effect("glow_fx").visible());

        // Smooth fade_in / fade_out / re-entry during fade_out on use_item.
        instance.updateState(VfxStateSnapshot.builder().useItem(true).build(), 1.0, false);
        assertEquals(0.0f, instance.evaluate(1.0).effect("use_fx").alpha(), 1e-4);
        assertEquals(1.0f, instance.evaluate(1.5).effect("use_fx").alpha(), 1e-4);
        instance.updateState(VfxStateSnapshot.builder().useItem(false).build(), 1.5, false);
        assertEquals(0.6f, instance.evaluate(1.7).effect("use_fx").alpha(), 1e-4);
        // Re-enter mid-fade at 1.7 (alpha=0.6): resumes smoothly from 0.6 toward 1.0!
        instance.updateState(VfxStateSnapshot.builder().useItem(true).build(), 1.7, false);
        assertEquals(0.6f, instance.evaluate(1.7).effect("use_fx").alpha(), 1e-4);
        assertEquals(0.8f, instance.evaluate(1.8).effect("use_fx").alpha(), 1e-4);
        assertEquals(1.0f, instance.evaluate(1.9).effect("use_fx").alpha(), 1e-4);

        // Attack swing counter fires each swing; hurt triggers on 0->pos and rising re-hit, NOT countdown.
        var p1 = instance.updateState(VfxStateSnapshot.builder().swingCount(1).hurtTime(10).build(), 2.0, false);
        assertEquals(2, p1.size());
        var p2 = instance.updateState(VfxStateSnapshot.builder().swingCount(1).hurtTime(9).build(), 2.05, false);
        assertTrue(p2.isEmpty(), "Hurt countdown must not re-trigger");
        var p3 = instance.updateState(VfxStateSnapshot.builder().swingCount(2).hurtTime(10).build(), 2.10, false);
        assertEquals(2, p3.size(), "New swing + rising hurtTime must both trigger");
    }

    @Test void b5RemoteAlreadyBitingBaselineAndFadeOutDissolveCurveNeverFlashesBack() {
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var plan = VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        VfxInstance instance = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, null, true, 30.0);

        // First observation: remote player ALREADY fishing & biting. Must NOT replay old bite!
        var initPulses = instance.updateState(VfxStateSnapshot.idleFishing("remote_hook", true), 0.0, false);
        assertTrue(initPulses.isEmpty());
        assertEquals(0L, instance.biteTotal());
        assertEquals(0L, instance.playTotal());
        assertTrue(instance.evaluate(0.0).effect("box").visible());
        assertEquals(0.0, instance.evaluate(0.0).effect("box").animFrame(), 1e-4);

        // Verify dissolve fade_out curve increases monotonically from 0 -> 1 without envelope multiplication!
        VfxTimeline dissolveTimeline = new VfxTimeline(
                new VfxManifest.StateWhen(VfxManifest.StateSignal.FISHING, 0.0f, 0.25f), null);
        VfxManifest.CurveScalar curve = new VfxManifest.CurveScalar(VfxManifest.CurveDriver.FADE_OUT, 0.0f, 1.0f);
        dissolveTimeline.setConditionActive(true, 0.0);
        assertEquals(0.0f, dissolveTimeline.evaluateChannel(curve, true, 0.5), 1e-4);
        dissolveTimeline.setConditionActive(false, 1.0);
        assertEquals(0.0f, dissolveTimeline.evaluateChannel(curve, true, 1.0), 1e-4);
        assertEquals(0.5f, dissolveTimeline.evaluateChannel(curve, true, 1.125), 1e-4);
        assertEquals(0.96f, dissolveTimeline.evaluateChannel(curve, true, 1.24), 1e-4);
        assertEquals(1.0f, dissolveTimeline.evaluateChannel(curve, true, 1.25), 1e-4);
    }

    @Test void a6DualPlayersDualPropsAndHundredLifecycleCyclesStayIsolated() {
        VfxManifest dualPropManifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "box_left", "type": "attached_prop", "when": {"state": "fishing", "fade_out": 0.25}, "socket": "chest", "asset": "props/gacha_box.pmx"},
                    {"id": "box_right", "type": "attached_prop", "when": {"state": "fishing", "fade_out": 0.25}, "socket": "chest", "asset": "props/gacha_box.pmx"}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(dualPropManifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        UUID playerA = UUID.randomUUID();
        UUID playerB = UUID.randomUUID();
        OwnerKey ownerA = new OwnerKey(1L, playerA, 1L);
        OwnerKey ownerB = new OwnerKey(1L, playerB, 1L);
        PropKey aLeft = new PropKey(ownerA, "box_left", "props/gacha_box.pmx");
        PropKey aRight = new PropKey(ownerA, "box_right", "props/gacha_box.pmx");
        PropKey bLeft = new PropKey(ownerB, "box_left", "props/gacha_box.pmx");
        assertNotEquals(aLeft.asCacheKey(), aRight.asCacheKey());
        assertNotEquals(aLeft.asCacheKey(), bLeft.asCacheKey());

        // World switch & same-UUID respawn produce distinct OwnerKeys.
        assertNotEquals(ownerA, new OwnerKey(2L, playerA, 1L));
        assertNotEquals(ownerA, new OwnerKey(1L, playerA, 2L));

        // 100x start/cancel/reload cycles cleanly dispose every opened prop handle.
        int totalOpens = 0;
        int totalDisposes = 0;
        for (int cycle = 0; cycle < 100; cycle++) {
            List<VfxPropCommand> cmds = new ArrayList<>();
            OwnerKey cycleOwner = new OwnerKey(1L, playerA, cycle);
            VfxInstance inst = new VfxInstance(cycleOwner, plan, cmds::add, true, 30.0);
            inst.updateState(VfxStateSnapshot.idleFishing(null, false), 0.0, false);
            inst.updateState(VfxStateSnapshot.idleFishing("h" + cycle, false), 0.05, false);
            inst.dispose(0.1, "reload");
            inst.dispose(0.1, "reload_idempotent");

            long opens = cmds.stream().filter(VfxPropCommand.OpenProp.class::isInstance).count();
            long disposes = cmds.stream().filter(VfxPropCommand.DisposeProp.class::isInstance).count();
            assertEquals(2, opens);
            assertEquals(2, disposes);
            totalOpens += opens;
            totalDisposes += disposes;
        }
        assertEquals(200, totalOpens);
        assertEquals(200, totalDisposes);
    }

    @Test void timelinePlaybackModesOnceResetLoopAndZeroLength() {
        var resetAnim = new VfxManifest.AnimationDef("a.vmd", null, VfxManifest.PlaybackMode.ONCE_RESET);
        var resetTl = new VfxTimeline(new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0f, 0f), resetAnim);
        resetTl.setAnimEndFrame(30.0);
        resetTl.setConditionActive(true, 0.0);
        assertEquals(15.0, resetTl.evaluate(0.5).animFrame(), 1e-4);
        assertEquals(30.0, resetTl.evaluate(1.0).animFrame(), 1e-4);
        assertEquals(0.0, resetTl.evaluate(1.05).animFrame(), 1e-4);

        var loopAnim = new VfxManifest.AnimationDef("a.vmd", null, VfxManifest.PlaybackMode.LOOP);
        var loopTl = new VfxTimeline(new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0f, 0f), loopAnim);
        loopTl.setAnimEndFrame(30.0);
        loopTl.setConditionActive(true, 0.0);
        assertEquals(15.0, loopTl.evaluate(1.5).animFrame(), 1e-4);

        var zeroTl = new VfxTimeline(new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0f, 0f), loopAnim);
        zeroTl.setAnimEndFrame(0.0);
        zeroTl.setConditionActive(true, 0.0);
        assertEquals(0.0, zeroTl.evaluate(2.0).animFrame(), 1e-4);
    }

    @Test void verifierRegressionsPauseTickSyncPendingBurstDeferredDisableSeqAndNonFiniteMorph() {
        // 1. VfxClock: advanceToTick during pause must NOT burst after unpause; advanceBySeconds + advanceToTick safe.
        VfxClock clock = new VfxClock();
        assertEquals(1.5, clock.advanceToTick(30), 1e-9);
        clock.setPaused(true);
        assertEquals(1.5, clock.advanceToTick(70), 1e-9);
        clock.setPaused(false);
        assertEquals(1.55, clock.advanceToTick(71), 1e-9);

        VfxClock secFirst = new VfxClock();
        assertEquals(0.5, secFirst.advanceBySeconds(0.5), 1e-9);
        assertEquals(0.5, secFirst.advanceToTick(100), 1e-9);
        assertEquals(0.55, secFirst.advanceToTick(101), 1e-9);

        // 2. Pending burst on hook "a" must be discarded when switching to hook "b" within spark duration.
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var plan = VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        List<VfxPropCommand> cmds = new ArrayList<>();
        VfxInstance inst = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, cmds::add, false, 30.0);
        inst.updateState(VfxStateSnapshot.idleFishing(null, false), 0.0, false);
        inst.updateState(VfxStateSnapshot.idleFishing("a", false), 0.5, false);
        inst.updateState(VfxStateSnapshot.idleFishing("a", true), 1.5, false); // queues spark burst
        inst.updateState(VfxStateSnapshot.idleFishing("b", false), 1.52, false); // hook switch inside 0.1s window
        long hookBGen = inst.currentGeneration("box");
        assertTrue(inst.markPropReady("box", hookBGen, 30.0, 1.54));
        assertTrue(cmds.stream().noneMatch(VfxPropCommand.TriggerBurst.class::isInstance),
                "Pending burst from hook 'a' must never fire on hook 'b'");
        assertEquals(1L, inst.expiredBurstCount());

        // 3. Deferred plan.bindSubModel() disabling dependent spark must prevent TriggerBurst & visible=true.
        var plan2 = VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        List<VfxPropCommand> cmds2 = new ArrayList<>();
        VfxInstance inst2 = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 2L), plan2, cmds2::add, false, 30.0);
        // Prop catalog lacks lid bone "ふた" -> spark becomes DISABLED in deferred Pass 2.
        plan2.bindSubModel("box", new VfxModelCatalog(List.of("root"), List.of(), List.of()));
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan2.effect("spark").status());
        inst2.updateState(VfxStateSnapshot.idleFishing(null, false), 0.0, false);
        inst2.updateState(VfxStateSnapshot.idleFishing("a", false), 0.5, false);
        inst2.markPropReady("box", inst2.currentGeneration("box"), 30.0, 0.55);
        inst2.updateState(VfxStateSnapshot.idleFishing("a", true), 1.0, false);
        assertNull(inst2.evaluate(1.0).effect("spark"));
        assertTrue(cmds2.stream().noneMatch(VfxPropCommand.TriggerBurst.class::isInstance));

        // 4. External high sequence number advances internal generator; event prop restart pairs Dispose+Open.
        VfxManifest restartManifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "atk_prop", "type": "attached_prop", "when": {"event": "attack", "duration": 0.5}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "m", "type": "material_override", "when": {"morph": "发光", "source": "effective"}, "target": {"model": "owner", "name": "Body"}, "opacity": 0.5}
                  ]
                }
                """);
        var plan3 = VfxPlanBinder.bind(restartManifest,
                new VfxModelCatalog(List.of("上半身2"), List.of("Body"), List.of("发光")),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        List<VfxPropCommand> cmds3 = new ArrayList<>();
        VfxInstance inst3 = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 3L), plan3, cmds3::add, true, 30.0);
        inst3.updateState(VfxStateSnapshot.builder().effectiveMorph("发光", Float.NaN).build(), 0.0, false);
        assertTrue(inst3.submitEventPulse(
                new VfxEventPulse(100L, VfxManifest.EventSignal.ATTACK, 0.1, null), false));
        // Second attack via state update must NOT be dropped due to seq<=100, and must Dispose old gen before Open.
        var pulses = inst3.updateState(VfxStateSnapshot.builder().swingCount(1).effectiveMorph("发光", Float.NaN).build(),
                0.2, false);
        assertEquals(1, pulses.size());
        assertTrue(pulses.get(0).seq() > 100L);
        long opens = cmds3.stream().filter(VfxPropCommand.OpenProp.class::isInstance).count();
        long disposes = cmds3.stream().filter(VfxPropCommand.DisposeProp.class::isInstance).count();
        assertEquals(2, opens);
        assertEquals(1, disposes);
        // Non-finite morph emits deduplicated MORPH_UNAVAILABLE diagnostic.
        assertEquals(1, plan3.diagnostics().stream()
                .filter(d -> d.code() == VfxDiagnostic.Code.MORPH_UNAVAILABLE).count());
    }

    @Test void asyncPropEmitsOpenBeforeReadyWithoutDuplicateOpenAndResetsPerGeneration() {
        VfxManifest manifest = parse(FISHING_WITH_SPARK_JSON);
        var plan = VfxPlanBinder.bind(manifest, new VfxModelCatalog(List.of("上半身2"), List.of(), List.of()),
                null, VfxFeatureGate.ALL_ENABLED, List.of());
        List<VfxPropCommand> cmds = new ArrayList<>();
        VfxInstance inst = new VfxInstance(new OwnerKey(1L, UUID.randomUUID(), 1L), plan, cmds::add, false, 30.0);

        inst.updateState(VfxStateSnapshot.idleFishing(null, false), 0.0, false);
        inst.updateState(VfxStateSnapshot.idleFishing("a", false), 0.5, false);
        long gen1 = inst.currentGeneration("box");

        // OpenProp MUST fire immediately even though propReady=false; SeekProp/SetAlpha wait for markPropReady.
        assertEquals(1, cmds.stream().filter(VfxPropCommand.OpenProp.class::isInstance).count());
        assertEquals(0, cmds.stream().filter(VfxPropCommand.SeekProp.class::isInstance).count());

        // markPropReady emits SeekProp/SetAlpha without duplicating OpenProp.
        assertTrue(inst.markPropReady("box", gen1, 30.0, 0.55));
        assertEquals(1, cmds.stream().filter(VfxPropCommand.OpenProp.class::isInstance).count());
        assertEquals(1, cmds.stream().filter(VfxPropCommand.SeekProp.class::isInstance).count());

        // Hook switch disposes gen1, resets propReady=false, and opens gen2 cleanly.
        cmds.clear();
        inst.updateState(VfxStateSnapshot.idleFishing("b", false), 0.6, false);
        long gen2 = inst.currentGeneration("box");
        assertNotEquals(gen1, gen2);
        assertEquals(1, cmds.stream().filter(c -> c instanceof VfxPropCommand.DisposeProp d && d.generation() == gen1).count());
        assertEquals(1, cmds.stream().filter(c -> c instanceof VfxPropCommand.OpenProp o && o.generation() == gen2).count());
        assertEquals(0, cmds.stream().filter(VfxPropCommand.SeekProp.class::isInstance).count(),
                "gen2 must wait for markPropReady before seeking");

        // Cancelling before gen2 becomes ready must still emit DisposeProp so pending load can be cancelled.
        cmds.clear();
        inst.dispose(0.7, "world_switch");
        assertEquals(1, cmds.stream().filter(c -> c instanceof VfxPropCommand.DisposeProp d && d.generation() == gen2).count());
    }
}
