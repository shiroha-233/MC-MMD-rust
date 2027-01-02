package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest.*;
import com.shiroha.mmdskin.vfx.VfxPlanBinder.BoundEffect;
import com.shiroha.mmdskin.vfx.VfxPlanBinder.BoundPlan;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts.CommandSink;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts.EffectSnapshot;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts.FrameState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Per-owner pure-Java VFX runtime instance.
 * Handles state/event edge detection, hook-switch reset & baseline establishment, monotonic event
 * sequence deduplication, deferred prop readiness (late seek / stale cancellation / expired bursts),
 * idempotent evaluation for repeated draws, and clean deterministic disposal.
 */
public final class VfxInstance {
    private final OwnerKey ownerKey;
    private final BoundPlan plan;
    private final CommandSink commandSink;
    private final boolean propsInitiallyReady;
    private final Map<String, EffectSlot> slots = new LinkedHashMap<>();

    private boolean baselineInitialized;
    private boolean disposed;
    private String lastHookId;
    private boolean lastHookBiting;
    private long lastSwingCount;
    private int lastHurtTime;
    private long nextEventSeq = 1L;
    private long lastAcceptedSeq = Long.MIN_VALUE;
    private final Set<Long> seenEventSeqs = new LinkedHashSet<>();
    private static final int MAX_SEEN_SEQ_CACHE = 512;

    private long biteTotal;
    private long playTotal;
    private long expiredBurstCount;

    public VfxInstance(OwnerKey ownerKey, BoundPlan plan, CommandSink commandSink) {
        this(ownerKey, plan, commandSink, false, 0.0);
    }

    public VfxInstance(OwnerKey ownerKey, BoundPlan plan, CommandSink commandSink,
                       boolean propsInitiallyReady, double defaultEndFrame) {
        this.ownerKey = Objects.requireNonNull(ownerKey, "ownerKey");
        this.plan = Objects.requireNonNull(plan, "plan");
        this.commandSink = commandSink != null ? commandSink : cmd -> { };
        this.propsInitiallyReady = propsInitiallyReady;

        for (BoundEffect be : plan.effects().values()) {
            if (be.status() == VfxPlanBinder.BindingStatus.DISABLED) {
                continue;
            }
            EffectDef def = be.def();
            AnimationDef anim = def instanceof PropEffect pe ? pe.animation() : null;
            VfxTimeline timeline = new VfxTimeline(def.when(), anim);
            PropKey propKey = null;
            String depPropId = dependencyPropId(def);
            if (def instanceof PropEffect pe) {
                propKey = new PropKey(ownerKey, pe.id(), pe.asset());
                if (defaultEndFrame > 0.0) {
                    timeline.setAnimEndFrame(defaultEndFrame);
                }
            }
            EffectSlot slot = new EffectSlot(def, timeline, propKey, depPropId);
            if (def instanceof PropEffect && propsInitiallyReady) {
                slot.propReady = true;
            }
            slots.put(def.id(), slot);
        }
    }

    public OwnerKey ownerKey() {
        return ownerKey;
    }

    public BoundPlan plan() {
        return plan;
    }

    public boolean isDisposed() {
        return disposed;
    }

    public long biteTotal() {
        return biteTotal;
    }

    public long playTotal() {
        return playTotal;
    }

    public long expiredBurstCount() {
        return expiredBurstCount;
    }

    public double activeStartTime(String effectId) {
        EffectSlot slot = slots.get(effectId);
        return slot == null ? Double.NaN : slot.timeline.activeStartTime();
    }

    public long currentGeneration(String effectId) {
        EffectSlot slot = slots.get(effectId);
        return slot == null ? -1L : slot.timeline.generation();
    }

    /**
     * Updates observable state for one logical tick at {@code nowSeconds}.
     * On first invocation establishes edge baselines without replaying historical one-shot events.
     * Ignored when {@code paused} is true or after disposal.
     */
    public List<VfxEventPulse> updateState(VfxStateSnapshot snapshot, double nowSeconds, boolean paused) {
        if (disposed || paused || snapshot == null || !Double.isFinite(nowSeconds)) {
            return List.of();
        }
        List<VfxEventPulse> emitted = new ArrayList<>();

        // First advance active/fade timelines continuously up to `nowSeconds` and clean up deferred disables.
        for (EffectSlot slot : slots.values()) {
            if (cleanupIfDisabled(slot, nowSeconds)) {
                continue;
            }
            VfxTimeline.Phase before = slot.timeline.phase();
            slot.timeline.advanceTo(nowSeconds);
            handleNaturalEnd(slot, before, nowSeconds);
        }

        String hookId = snapshot.hookIdentity();
        if (hookId != null && hookId.isEmpty()) {
            hookId = null;
        }
        boolean hookBiting = hookId != null && snapshot.hookBiting();

        if (!baselineInitialized) {
            baselineInitialized = true;
            lastHookId = hookId;
            lastHookBiting = hookBiting;
            lastSwingCount = snapshot.swingCount();
            lastHurtTime = snapshot.hurtTime();
            // Continuous states and morphs evaluate immediately on baseline init; one-shot events do NOT replay.
            applyContinuousConditions(snapshot, nowSeconds, false);
            return List.of();
        }

        // Detect hook appearance / end / switch.
        boolean hookChanged = !Objects.equals(lastHookId, hookId);
        boolean hookSwitched = lastHookId != null && hookId != null && hookChanged;
        boolean newHookAfterNone = lastHookId == null && hookId != null;

        if (hookSwitched) {
            // Per manifest-v1.md §2.1 & verification.md §1: end old hook first, reset old prop immediately,
            // and establish baseline for the new hook WITHOUT replaying pre-existing biting!
            VfxEventPulse endPulse = nextPulse(EventSignal.FISHING_END, nowSeconds, lastHookId);
            if (acceptPulseInternal(endPulse)) {
                emitted.add(endPulse);
            }
            resetFishingPropsForNewHook(nowSeconds, "hook_switch");
            VfxEventPulse startPulse = nextPulse(EventSignal.FISHING_START, nowSeconds, hookId);
            if (acceptPulseInternal(startPulse)) {
                emitted.add(startPulse);
            }
            lastHookId = hookId;
            lastHookBiting = hookBiting;
        } else if (hookChanged) {
            if (newHookAfterNone) {
                // If a previous hook's prop is still fading out, a new hook must reset its clock & action.
                resetFishingPropsForNewHook(nowSeconds, "new_hook");
                VfxEventPulse startPulse = nextPulse(EventSignal.FISHING_START, nowSeconds, hookId);
                if (acceptPulseInternal(startPulse)) {
                    emitted.add(startPulse);
                }
                // First observation of a hook establishes baseline for biting without replaying history.
                lastHookId = hookId;
                lastHookBiting = hookBiting;
            } else {
                // hookId became null.
                VfxEventPulse endPulse = nextPulse(EventSignal.FISHING_END, nowSeconds, lastHookId);
                if (acceptPulseInternal(endPulse)) {
                    emitted.add(endPulse);
                }
                lastHookId = null;
                lastHookBiting = false;
            }
        } else if (hookId != null) {
            // Same hook: rising edge on biting only.
            if (!lastHookBiting && hookBiting) {
                VfxEventPulse bitePulse = nextPulse(EventSignal.FISHING_BITING, nowSeconds, hookId);
                if (acceptPulseInternal(bitePulse)) {
                    emitted.add(bitePulse);
                }
            }
            lastHookBiting = hookBiting;
        }

        // Detect attack swing counter increases (handles continuous rapid swings).
        if (snapshot.swingCount() > lastSwingCount) {
            long swings = snapshot.swingCount() - lastSwingCount;
            // Cap to prevent pathological jump spam while preserving real multi-swing ticks.
            long emitCount = Math.min(swings, 8L);
            for (long i = 0; i < emitCount; i++) {
                VfxEventPulse attackPulse = nextPulse(EventSignal.ATTACK, nowSeconds, null);
                if (acceptPulseInternal(attackPulse)) {
                    emitted.add(attackPulse);
                }
            }
        }
        lastSwingCount = snapshot.swingCount();

        // Detect hurt rising edge (0 -> >0, or re-hit where hurtTime rises again).
        if (snapshot.hurtTime() > 0 && (lastHurtTime <= 0 || snapshot.hurtTime() > lastHurtTime)) {
            VfxEventPulse hurtPulse = nextPulse(EventSignal.HURT, nowSeconds, null);
            if (acceptPulseInternal(hurtPulse)) {
                emitted.add(hurtPulse);
            }
        }
        lastHurtTime = snapshot.hurtTime();

        // Apply continuous state and morph conditions AFTER updating hook state.
        applyContinuousConditions(snapshot, nowSeconds, hookSwitched || newHookAfterNone);

        // Dispatch pulses: event-triggered effects first, then prop animation triggers on active props.
        // Note: on hook switch, fishing_biting was NOT emitted so pre-existing biting never replays.
        for (VfxEventPulse pulse : emitted) {
            dispatchPulse(pulse);
        }

        // Emit frame/alpha updates for active ready props.
        emitActivePropUpdates(nowSeconds);

        return List.copyOf(emitted);
    }

    /**
     * Injects an external event pulse with explicit sequence number deduplication.
     * Returns {@code true} if accepted, {@code false} if duplicate, paused, or disposed.
     */
    public boolean submitEventPulse(VfxEventPulse pulse, boolean paused) {
        if (disposed || paused || pulse == null) {
            return false;
        }
        if (!acceptPulseInternal(pulse)) {
            return false;
        }
        dispatchPulse(pulse);
        emitActivePropUpdates(pulse.timeSeconds());
        return true;
    }

    /**
     * Marks a prop model as loaded & ready for {@code propGeneration}.
     * If {@code propGeneration} is stale or the prop is no longer active/fading, emits
     * {@link VfxPropCommand.CancelLateTask} and does NOT revive the old event.
     * If valid and currently playing, immediately seeks to the continuous-time frame.
     */
    public boolean markPropReady(String propEffectId, long propGeneration, double endFrame, double nowSeconds) {
        if (disposed) {
            return false;
        }
        EffectSlot slot = slots.get(propEffectId);
        if (slot == null || !(slot.def instanceof PropEffect pe)) {
            return false;
        }
        if (cleanupIfDisabled(slot, nowSeconds)) {
            commandSink.accept(new VfxPropCommand.CancelLateTask(
                    slot.propKey, propGeneration, nowSeconds, "binding_disabled"));
            return false;
        }
        slot.timeline.advanceTo(nowSeconds);
        if (propGeneration != slot.timeline.generation() || !slot.timeline.isVisible()) {
            commandSink.accept(new VfxPropCommand.CancelLateTask(
                    slot.propKey, propGeneration, nowSeconds,
                    propGeneration != slot.timeline.generation() ? "stale_generation" : "no_longer_visible"));
            return false;
        }

        slot.propReady = true;
        slot.timeline.setAnimEndFrame(endFrame);
        emitPropOpenAndSeek(slot, pe, nowSeconds);

        // Complete Pass 2 deferred bursts on emitters attached to this prop (ignoring expired/disabled bursts!).
        for (EffectSlot dep : slots.values()) {
            if (!propEffectId.equals(dep.dependencyPropId)) {
                continue;
            }
            if (cleanupIfDisabled(dep, nowSeconds)) {
                continue;
            }
            if (dep.pendingBurstCount > 0 && dep.def.when() instanceof EventWhen ew) {
                double age = nowSeconds - dep.pendingBurstStartTime;
                if (age >= 0.0 && age < ew.duration()) {
                    commandSink.accept(new VfxPropCommand.TriggerBurst(
                            new PropKey(ownerKey, dep.def.id(), "emitter:" + dep.def.id()),
                            dep.pendingBurstGeneration, nowSeconds, dep.pendingBurstCount, age));
                } else {
                    expiredBurstCount++;
                }
                dep.pendingBurstCount = 0;
            }
        }
        return true;
    }

    /** Marks a prop load as failed, cancelling any pending bursts that depend on it. */
    public void markPropFailed(String propEffectId, long propGeneration, double nowSeconds, String reason) {
        EffectSlot slot = slots.get(propEffectId);
        if (slot == null || !(slot.def instanceof PropEffect)) {
            return;
        }
        if (propGeneration != slot.timeline.generation()) {
            commandSink.accept(new VfxPropCommand.CancelLateTask(
                    slot.propKey, propGeneration, nowSeconds, "stale_failed"));
            return;
        }
        slot.propReady = false;
        commandSink.accept(new VfxPropCommand.CancelLateTask(
                slot.propKey, propGeneration, nowSeconds, reason == null ? "load_failed" : reason));
        for (EffectSlot dep : slots.values()) {
            if (propEffectId.equals(dep.dependencyPropId) && dep.pendingBurstCount > 0) {
                dep.pendingBurstCount = 0;
                expiredBurstCount++;
            }
        }
    }

    /**
     * Pure, idempotent evaluation at {@code nowSeconds}. Safe to call 0, 1, 2, or 10 times
     * per logical timestamp (e.g., repeated world draws, VR eyes, shadows, prepass).
     */
    public FrameState evaluate(double nowSeconds) {
        Map<String, EffectSnapshot> snapshots = new LinkedHashMap<>();
        for (EffectSlot slot : slots.values()) {
            if (isEffectDisabled(slot)) {
                continue;
            }
            VfxTimeline.EvalResult eval = slot.timeline.evaluate(nowSeconds);
            snapshots.put(slot.def.id(), new EffectSnapshot(
                    slot.def.id(),
                    eval.phase(),
                    eval.visible(),
                    eval.alpha(),
                    eval.animFrame(),
                    eval.progress(),
                    eval.fadeOutProgress(),
                    eval.morphWeight(),
                    eval.generation(),
                    eval.playTotal()
            ));
        }
        return new FrameState(ownerKey, nowSeconds, biteTotal, playTotal, expiredBurstCount, snapshots);
    }

    /** Immediately invalidates and disposes every active prop and effect state (idempotent). */
    public void dispose(double nowSeconds, String reason) {
        if (disposed) {
            return;
        }
        disposed = true;
        String safeReason = reason == null ? "owner_disposed" : reason;
        for (EffectSlot slot : slots.values()) {
            if (slot.propKey != null && slot.openedGeneration > 0) {
                commandSink.accept(new VfxPropCommand.DisposeProp(
                        slot.propKey, slot.openedGeneration, nowSeconds, safeReason));
                slot.openedGeneration = -1L;
            }
            slot.propReady = false;
            slot.pendingBurstCount = 0;
            slot.timeline.dispose();
        }
    }

    private void applyContinuousConditions(VfxStateSnapshot snapshot, double nowSeconds, boolean skipFishingReset) {
        for (EffectSlot slot : slots.values()) {
            if (cleanupIfDisabled(slot, nowSeconds)) {
                continue;
            }
            WhenDef when = slot.def.when();
            if (when instanceof StateWhen sw) {
                if (skipFishingReset && sw.state() == StateSignal.FISHING) {
                    continue;
                }
                boolean active = switch (sw.state()) {
                    case ALWAYS -> true;
                    case IDLE -> snapshot.idle();
                    case SPRINT -> snapshot.sprint();
                    case FISHING -> snapshot.isFishing();
                    case USE_ITEM -> snapshot.useItem();
                    case IN_WATER -> snapshot.inWater();
                };
                VfxTimeline.Phase before = slot.timeline.phase();
                slot.timeline.setConditionActive(active, nowSeconds);
                VfxTimeline.Phase after = slot.timeline.phase();
                if (slot.def instanceof PropEffect pe && before != after) {
                    if (after == VfxTimeline.Phase.ACTIVE) {
                        emitPropOpenAndSeek(slot, pe, nowSeconds);
                    } else if (after == VfxTimeline.Phase.ENDED) {
                        clearDependentPendingBursts(slot.def.id());
                        if (!propsInitiallyReady) {
                            slot.propReady = false;
                        }
                        if (slot.openedGeneration > 0) {
                            commandSink.accept(new VfxPropCommand.ReleaseProp(
                                    slot.propKey, slot.openedGeneration, nowSeconds, "state_ended"));
                            slot.openedGeneration = -1L;
                        }
                    }
                }
            } else if (when instanceof MorphWhen mw) {
                Float raw = snapshot.rawMorphWeightOrNull(mw.source(), mw.morph());
                float weight;
                if (raw != null && !Float.isFinite(raw)) {
                    plan.diagnosticCollector().add(VfxDiagnostic.warn(
                            plan.manifest().modelFile(), slot.def.id(),
                            "$.effects." + slot.def.id() + ".when.morph",
                            VfxDiagnostic.Code.MORPH_UNAVAILABLE,
                            "Non-finite morph weight '" + raw + "' for morph '" + mw.morph() + "'",
                            "Treat morph weight as 0.0"));
                    weight = 0.0f;
                } else {
                    weight = snapshot.morphWeight(mw.source(), mw.morph());
                }
                VfxTimeline.Phase before = slot.timeline.phase();
                slot.timeline.updateMorphCondition(weight, nowSeconds);
                VfxTimeline.Phase after = slot.timeline.phase();
                if (slot.def instanceof PropEffect pe && before != after) {
                    if (after == VfxTimeline.Phase.ACTIVE) {
                        emitPropOpenAndSeek(slot, pe, nowSeconds);
                    } else if (after == VfxTimeline.Phase.ENDED) {
                        clearDependentPendingBursts(slot.def.id());
                        if (!propsInitiallyReady) {
                            slot.propReady = false;
                        }
                        if (slot.openedGeneration > 0) {
                            commandSink.accept(new VfxPropCommand.ReleaseProp(
                                    slot.propKey, slot.openedGeneration, nowSeconds, "morph_ended"));
                            slot.openedGeneration = -1L;
                        }
                    }
                }
            }
        }
    }

    private void resetFishingPropsForNewHook(double nowSeconds, String reason) {
        for (EffectSlot slot : slots.values()) {
            if (cleanupIfDisabled(slot, nowSeconds)) {
                continue;
            }
            if (slot.def.when() instanceof StateWhen sw && sw.state() == StateSignal.FISHING) {
                if (slot.def instanceof PropEffect) {
                    clearDependentPendingBursts(slot.def.id());
                }
                if (slot.propKey != null && slot.openedGeneration > 0) {
                    commandSink.accept(new VfxPropCommand.DisposeProp(
                            slot.propKey, slot.openedGeneration, nowSeconds, reason));
                    slot.openedGeneration = -1L;
                }
                if (slot.def instanceof PropEffect && !propsInitiallyReady) {
                    slot.propReady = false;
                }
                slot.timeline.forceResetForHookSwitch(nowSeconds);
                if (slot.def instanceof PropEffect pe) {
                    emitPropOpenAndSeek(slot, pe, nowSeconds);
                }
            }
        }
    }

    private void dispatchPulse(VfxEventPulse pulse) {
        if (pulse.event() == EventSignal.FISHING_BITING) {
            biteTotal++;
        }
        double now = pulse.timeSeconds();
        for (EffectSlot slot : slots.values()) {
            if (cleanupIfDisabled(slot, now)) {
                continue;
            }
            // 1. Trigger event-based effect activations.
            if (slot.def.when() instanceof EventWhen ew && ew.event() == pulse.event()) {
                slot.timeline.triggerEvent(now);
                if (slot.def instanceof ParticleEmitterEffect pe
                        && pe.emitter() != null && pe.emitter().burst() != null) {
                    int burst = Math.min(pe.emitter().burst(), pe.maxParticles());
                    if (slot.dependencyPropId == null || isPropReady(slot.dependencyPropId)) {
                        commandSink.accept(new VfxPropCommand.TriggerBurst(
                                new PropKey(ownerKey, pe.id(), "emitter:" + pe.id()),
                                slot.timeline.generation(), now, burst, 0.0));
                    } else {
                        // Keep latest burst for this generation until prop loads (or expires!).
                        slot.pendingBurstCount = burst;
                        slot.pendingBurstStartTime = now;
                        slot.pendingBurstGeneration = slot.timeline.generation();
                    }
                }
                if (slot.def instanceof PropEffect pe) {
                    emitPropOpenAndSeek(slot, pe, now);
                }
            }

            // 2. Dispatch animation pulse to currently ACTIVE attached props.
            if (slot.def instanceof PropEffect pe) {
                if (slot.timeline.triggerAnimationPulse(pulse.event(), now)) {
                    playTotal++;
                    emitPropOpenAndSeek(slot, pe, now);
                }
            }
        }
    }

    private void emitActivePropUpdates(double nowSeconds) {
        for (EffectSlot slot : slots.values()) {
            if (cleanupIfDisabled(slot, nowSeconds)) {
                continue;
            }
            if (!(slot.def instanceof PropEffect) || !slot.propReady) {
                continue;
            }
            VfxTimeline.EvalResult eval = slot.timeline.evaluate(nowSeconds);
            if (eval.visible() && slot.openedGeneration == eval.generation()) {
                if (eval.animFrame() != null) {
                    commandSink.accept(new VfxPropCommand.SeekProp(
                            slot.propKey, eval.generation(), nowSeconds, eval.animFrame()));
                }
                commandSink.accept(new VfxPropCommand.SetAlpha(
                        slot.propKey, eval.generation(), nowSeconds, eval.alpha()));
            }
        }
    }

    private void emitPropOpenAndSeek(EffectSlot slot, PropEffect pe, double nowSeconds) {
        VfxTimeline.EvalResult eval = slot.timeline.evaluate(nowSeconds);
        if (!eval.visible()) {
            return;
        }
        if (slot.openedGeneration != eval.generation()) {
            if (slot.openedGeneration > 0) {
                commandSink.accept(new VfxPropCommand.DisposeProp(
                        slot.propKey, slot.openedGeneration, nowSeconds, "restarted"));
            }
            if (!propsInitiallyReady) {
                slot.propReady = false;
            }
            slot.openedGeneration = eval.generation();
            commandSink.accept(new VfxPropCommand.OpenProp(
                    slot.propKey, eval.generation(), nowSeconds,
                    pe.animation() == null ? null : pe.animation().file()));
        }
        // Only emit SeekProp/SetAlpha once the async prop model has actually become ready.
        if (slot.propReady) {
            if (eval.animFrame() != null) {
                commandSink.accept(new VfxPropCommand.SeekProp(
                        slot.propKey, eval.generation(), nowSeconds, eval.animFrame()));
            }
            commandSink.accept(new VfxPropCommand.SetAlpha(
                    slot.propKey, eval.generation(), nowSeconds, eval.alpha()));
        }
    }

    private void handleNaturalEnd(EffectSlot slot, VfxTimeline.Phase before, double nowSeconds) {
        if ((before == VfxTimeline.Phase.ACTIVE || before == VfxTimeline.Phase.FADE_OUT)
                && slot.timeline.phase() == VfxTimeline.Phase.ENDED) {
            if (slot.def instanceof PropEffect) {
                clearDependentPendingBursts(slot.def.id());
                if (!propsInitiallyReady) {
                    slot.propReady = false;
                }
            }
            if (slot.propKey != null && slot.openedGeneration > 0) {
                commandSink.accept(new VfxPropCommand.ReleaseProp(
                        slot.propKey, slot.openedGeneration, nowSeconds, "fade_out_complete"));
                slot.openedGeneration = -1L;
            }
        }
    }

    private void clearDependentPendingBursts(String propEffectId) {
        for (EffectSlot dep : slots.values()) {
            if (propEffectId.equals(dep.dependencyPropId) && dep.pendingBurstCount > 0) {
                dep.pendingBurstCount = 0;
                expiredBurstCount++;
            }
        }
    }

    private boolean isEffectDisabled(EffectSlot slot) {
        BoundEffect be = plan.effect(slot.def.id());
        return be == null || be.status() == VfxPlanBinder.BindingStatus.DISABLED;
    }

    private boolean cleanupIfDisabled(EffectSlot slot, double nowSeconds) {
        if (!isEffectDisabled(slot)) {
            return false;
        }
        if (slot.propKey != null && slot.openedGeneration > 0) {
            commandSink.accept(new VfxPropCommand.DisposeProp(
                    slot.propKey, slot.openedGeneration, nowSeconds, "binding_disabled"));
            slot.openedGeneration = -1L;
        }
        slot.propReady = false;
        slot.pendingBurstCount = 0;
        if (slot.timeline.isVisible()) {
            slot.timeline.dispose();
        }
        return true;
    }

    private boolean isPropReady(String propEffectId) {
        EffectSlot slot = slots.get(propEffectId);
        return slot != null && !isEffectDisabled(slot) && slot.propReady && slot.timeline.isVisible();
    }

    private VfxEventPulse nextPulse(EventSignal signal, double nowSeconds, String hookIdentity) {
        return new VfxEventPulse(nextEventSeq++, signal, nowSeconds, hookIdentity);
    }

    private boolean acceptPulseInternal(VfxEventPulse pulse) {
        long seq = pulse.seq();
        if (seenEventSeqs.contains(seq)) {
            return false;
        }
        if (lastAcceptedSeq != Long.MIN_VALUE && seq <= lastAcceptedSeq) {
            return false;
        }
        if (seenEventSeqs.size() >= MAX_SEEN_SEQ_CACHE) {
            var it = seenEventSeqs.iterator();
            if (it.hasNext()) {
                it.next();
                it.remove();
            }
        }
        seenEventSeqs.add(seq);
        lastAcceptedSeq = seq;
        if (seq >= nextEventSeq && seq < Long.MAX_VALUE) {
            nextEventSeq = seq + 1L;
        }
        return true;
    }

    private String dependencyPropId(EffectDef def) {
        if (def instanceof ParticleEmitterEffect pe) {
            VfxPlanBinder.BoundSocket socket = plan.socket(pe.socket());
            if (socket != null && !VfxLimits.OWNER_MODEL_ID.equals(socket.def().model())) {
                return socket.def().model();
            }
        } else if (def instanceof RibbonTrailEffect rt) {
            VfxPlanBinder.BoundSocket socket = plan.socket(rt.socketStart());
            if (socket != null && !VfxLimits.OWNER_MODEL_ID.equals(socket.def().model())) {
                return socket.def().model();
            }
        } else if (def instanceof MaterialOverrideEffect mo) {
            if (!VfxLimits.OWNER_MODEL_ID.equals(mo.target().model())) {
                return mo.target().model();
            }
        }
        return null;
    }

    private static final class EffectSlot {
        final EffectDef def;
        final VfxTimeline timeline;
        final PropKey propKey;
        final String dependencyPropId;

        boolean propReady;
        long openedGeneration = -1L;

        int pendingBurstCount;
        double pendingBurstStartTime;
        long pendingBurstGeneration;

        EffectSlot(EffectDef def, VfxTimeline timeline, PropKey propKey, String dependencyPropId) {
            this.def = def;
            this.timeline = timeline;
            this.propKey = propKey;
            this.dependencyPropId = dependencyPropId;
        }
    }
}
