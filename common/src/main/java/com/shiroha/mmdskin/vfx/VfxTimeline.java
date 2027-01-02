package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest.*;

/**
 * Continuous-time state machine for a single VFX effect implementing {@code manifest-v1.md} §2.2 & §3.2:
 * {@code IDLE -> ACTIVE -> FADE_OUT -> ENDED}, linear fade envelope {@code g}, smooth re-entry during
 * fade_out, morph hysteresis ({@code off < on}), animation frame solver ({@code once_hold},
 * {@code once_reset}, {@code loop}), and freeze-on-fade-out frame capture.
 */
public final class VfxTimeline {
    public enum Phase {
        IDLE,
        ACTIVE,
        FADE_OUT,
        ENDED
    }

    private final WhenDef when;
    private final AnimationDef animation;

    private Phase phase = Phase.IDLE;
    private long generation;
    private double activeStartTime;
    private float reentryBaseAlpha;
    private double fadeStartTime;
    private float fadeStartAlpha;

    private boolean conditionActive;
    private float currentMorphWeight;
    private float lastActiveMorphWeight;

    private boolean animPlaying;
    private double animStartTime;
    private double frozenAnimFrame;
    private boolean hasFrozenFrame;
    private double animEndFrame;
    private int playTotal;

    public VfxTimeline(WhenDef when, AnimationDef animation) {
        this.when = when;
        this.animation = animation;
    }

    public Phase phase() {
        return phase;
    }

    public long generation() {
        return generation;
    }

    public boolean isVisible() {
        return phase == Phase.ACTIVE || phase == Phase.FADE_OUT;
    }

    public boolean isActiveOrFading() {
        return isVisible();
    }

    public boolean isAnimPlaying() {
        return animPlaying;
    }

    public int playTotal() {
        return playTotal;
    }

    public double animStartTime() {
        return animStartTime;
    }

    public double activeStartTime() {
        return activeStartTime;
    }

    public double animEndFrame() {
        return animEndFrame;
    }

    public void setAnimEndFrame(double endFrame) {
        this.animEndFrame = Double.isFinite(endFrame) && endFrame > 0.0 ? endFrame : 0.0;
    }

    /** Updates morph hysteresis using {@code 0 <= off < on <= 1}. Returns updated boolean condition. */
    public boolean updateMorphCondition(float rawOrEffectiveWeight, double now) {
        if (!(when instanceof MorphWhen mw)) {
            return conditionActive;
        }
        float w = Float.isFinite(rawOrEffectiveWeight)
                ? Math.max(0.0f, Math.min(1.0f, rawOrEffectiveWeight))
                : 0.0f;
        currentMorphWeight = w;
        boolean next = conditionActive;
        if (!conditionActive && w >= mw.on()) {
            next = true;
        } else if (conditionActive && w <= mw.off()) {
            next = false;
        }
        if (next) {
            lastActiveMorphWeight = w;
        }
        setConditionActive(next, now);
        return next;
    }

    /** Drives a state- or morph-based timeline condition transition at {@code now}. */
    public void setConditionActive(boolean active, double now) {
        if (when instanceof EventWhen) {
            return;
        }
        // First advance continuous time so fade_out completion / current alpha are accurate at `now`.
        advanceTo(now);
        boolean wasActive = conditionActive;
        conditionActive = active;

        if (active) {
            if (phase == Phase.IDLE || phase == Phase.ENDED) {
                enterActiveFresh(now);
            } else if (phase == Phase.FADE_OUT) {
                // Re-entry during fade_out continues smoothly from the current envelope `g`.
                float gNow = computeAlphaAt(now);
                phase = Phase.ACTIVE;
                activeStartTime = now;
                reentryBaseAlpha = when.fadeIn() > 0.0f ? gNow : 1.0f;
                fadeStartTime = 0.0;
                fadeStartAlpha = 0.0f;
                // Unfreeze animation if it was frozen during fade_out? Per spec, if play_on is enter, stay or resume.
                if (hasFrozenFrame) {
                    hasFrozenFrame = false;
                    animStartTime = now - frozenAnimFrame / VfxLimits.VMD_FPS;
                }
            }
        } else if (wasActive || phase == Phase.ACTIVE) {
            beginFadeOut(now);
        }
    }

    /** Triggers an event-based timeline activation at {@code now} (restarts active timer). */
    public void triggerEvent(double now) {
        if (!(when instanceof EventWhen)) {
            return;
        }
        enterActiveFresh(now);
    }

    /**
     * Triggers the animation if configured with a matching {@code play_on} event while this effect is ACTIVE.
     * Returns {@code true} if playback started/restarted.
     */
    public boolean triggerAnimationPulse(EventSignal signal, double now) {
        if (animation == null || animation.playsOnEnter() || animation.playOnEvent() != signal) {
            return false;
        }
        advanceTo(now);
        if (phase != Phase.ACTIVE) {
            return false;
        }
        animPlaying = true;
        animStartTime = now;
        hasFrozenFrame = false;
        frozenAnimFrame = 0.0;
        playTotal++;
        return true;
    }

    /**
     * Immediately terminates the previous hook's prop/animation/fade state and restarts fresh
     * for the newly observed hook at {@code now}.
     */
    public void forceResetForHookSwitch(double now) {
        resetAnimationState();
        conditionActive = true;
        enterActiveFresh(now);
    }

    /** Immediately clears all runtime state (world switch, owner dispose, reload). */
    public void dispose() {
        phase = Phase.ENDED;
        generation++;
        conditionActive = false;
        reentryBaseAlpha = 0.0f;
        fadeStartTime = 0.0;
        fadeStartAlpha = 0.0f;
        resetAnimationState();
    }

    /** Advances phase transitions purely by continuous time {@code now}. Idempotent for same {@code now}. */
    public void advanceTo(double now) {
        if (phase == Phase.ACTIVE && when instanceof EventWhen ew) {
            double endActive = activeStartTime + ew.duration();
            if (now >= endActive) {
                float gAtEnd = computeActiveAlpha(ew.duration());
                if (animation != null && animPlaying) {
                    frozenAnimFrame = evaluateRawAnimFrame(endActive);
                    hasFrozenFrame = true;
                }
                if (ew.fadeOut() <= 0.0f) {
                    phase = Phase.ENDED;
                    fadeStartTime = endActive;
                    fadeStartAlpha = 0.0f;
                    resetAnimationState();
                } else {
                    phase = Phase.FADE_OUT;
                    fadeStartTime = endActive;
                    fadeStartAlpha = gAtEnd;
                }
            }
        }
        if (phase == Phase.FADE_OUT) {
            float fadeOut = when.fadeOut();
            if (fadeOut <= 0.0f || now - fadeStartTime >= fadeOut - 1e-9) {
                phase = Phase.ENDED;
                resetAnimationState();
            }
        }
    }

    /** Evaluates an immutable snapshot at {@code now} without mutating counters or double-firing. */
    public EvalResult evaluate(double now) {
        Phase evalPhase = phase;
        double evalFadeStart = fadeStartTime;
        float evalFadeStartAlpha = fadeStartAlpha;
        boolean evalHasFrozen = hasFrozenFrame;
        double evalFrozenFrame = frozenAnimFrame;

        // Read-only projection past event active/fade boundaries without mutating if caller only previews.
        if (evalPhase == Phase.ACTIVE && when instanceof EventWhen ew) {
            double endActive = activeStartTime + ew.duration();
            if (now >= endActive) {
                evalFadeStart = endActive;
                evalFadeStartAlpha = computeActiveAlpha(ew.duration());
                if (animation != null && animPlaying) {
                    evalFrozenFrame = evaluateRawAnimFrame(endActive);
                    evalHasFrozen = true;
                }
                evalPhase = ew.fadeOut() <= 0.0f ? Phase.ENDED : Phase.FADE_OUT;
            }
        }
        if (evalPhase == Phase.FADE_OUT) {
            if (when.fadeOut() <= 0.0f || now - evalFadeStart >= when.fadeOut() - 1e-9) {
                evalPhase = Phase.ENDED;
            }
        }

        boolean visible = evalPhase == Phase.ACTIVE || evalPhase == Phase.FADE_OUT;
        float alpha;
        float progress = 0.0f;
        float fadeOutProgress = 0.0f;

        if (evalPhase == Phase.ACTIVE) {
            double elapsed = Math.max(0.0, now - activeStartTime);
            alpha = computeActiveAlpha(elapsed);
            if (when instanceof EventWhen ew) {
                progress = clamp01((float) (elapsed / ew.duration()));
            }
        } else if (evalPhase == Phase.FADE_OUT) {
            double fadeElapsed = Math.max(0.0, now - evalFadeStart);
            fadeOutProgress = when.fadeOut() > 0.0f ? clamp01((float) (fadeElapsed / when.fadeOut())) : 1.0f;
            alpha = Math.max(0.0f, evalFadeStartAlpha * (1.0f - fadeOutProgress));
            if (when instanceof EventWhen) {
                progress = 1.0f;
            }
        } else {
            alpha = 0.0f;
            if (evalPhase == Phase.ENDED && generation > 0) {
                if (when instanceof EventWhen) {
                    progress = 1.0f;
                }
                if (when.fadeOut() > 0.0f) {
                    fadeOutProgress = 1.0f;
                }
            }
        }

        Double animFrame = null;
        if (visible && animation != null) {
            if (evalPhase == Phase.FADE_OUT && evalHasFrozen) {
                animFrame = evalFrozenFrame;
            } else if (animPlaying) {
                animFrame = evaluateRawAnimFrame(now);
            } else {
                animFrame = 0.0;
            }
        }

        float morphWeight = (evalPhase == Phase.FADE_OUT) ? lastActiveMorphWeight : currentMorphWeight;
        return new EvalResult(evalPhase, visible, alpha, animFrame, progress, fadeOutProgress, morphWeight,
                generation, playTotal);
    }

    /** Evaluates a {@link ScalarValue} channel using this timeline's current driver values. */
    public float evaluateChannel(ScalarValue scalar, boolean isDissolveThreshold, double now) {
        EvalResult eval = evaluate(now);
        float raw;
        if (scalar instanceof ConstantScalar c) {
            raw = c.value();
        } else if (scalar instanceof CurveScalar curve) {
            raw = switch (curve.by()) {
                case WEIGHT -> curve.evaluate(eval.morphWeight());
                case PROGRESS -> curve.evaluate(eval.progress());
                case FADE_OUT -> curve.evaluate(eval.fadeOutProgress());
            };
        } else {
            throw new IllegalStateException("Unexpected ScalarValue: " + scalar);
        }
        if (isDissolveThreshold) {
            // Per manifest-v1.md §3.3: fade_out dissolve drives threshold directly without envelope multiply
            // so the disappearing end never flashes back.
            if (scalar instanceof CurveScalar curve && curve.by() == CurveDriver.FADE_OUT) {
                return raw;
            }
            return raw * eval.alpha();
        }
        return raw * eval.alpha();
    }

    /** Computes continuous animation frame at {@code now} using the configured playback mode. */
    public double evaluateRawAnimFrame(double now) {
        double raw = Math.max(0.0, now - animStartTime) * VfxLimits.VMD_FPS;
        if (animation == null || animEndFrame <= 0.0) {
            return 0.0;
        }
        return switch (animation.playback()) {
            case ONCE_HOLD -> Math.min(raw, animEndFrame);
            case ONCE_RESET -> raw > animEndFrame ? 0.0 : raw;
            case LOOP -> raw % animEndFrame;
        };
    }

    private void enterActiveFresh(double now) {
        phase = Phase.ACTIVE;
        generation++;
        activeStartTime = now;
        reentryBaseAlpha = 0.0f;
        fadeStartTime = 0.0;
        fadeStartAlpha = 0.0f;
        resetAnimationState();
        if (animation != null && animation.playsOnEnter()) {
            animPlaying = true;
            animStartTime = now;
            playTotal++;
        }
    }

    private void beginFadeOut(double now) {
        if (phase != Phase.ACTIVE) {
            return;
        }
        float gCurrent = computeAlphaAt(now);
        if (animation != null && animPlaying) {
            frozenAnimFrame = evaluateRawAnimFrame(now);
            hasFrozenFrame = true;
        } else if (animation != null) {
            frozenAnimFrame = 0.0;
            hasFrozenFrame = true;
        }
        if (when.fadeOut() <= 0.0f) {
            phase = Phase.ENDED;
            fadeStartTime = now;
            fadeStartAlpha = 0.0f;
            resetAnimationState();
        } else {
            phase = Phase.FADE_OUT;
            fadeStartTime = now;
            fadeStartAlpha = gCurrent;
        }
    }

    private float computeAlphaAt(double now) {
        if (phase == Phase.ACTIVE) {
            return computeActiveAlpha(Math.max(0.0, now - activeStartTime));
        }
        if (phase == Phase.FADE_OUT && when.fadeOut() > 0.0f) {
            float t = clamp01((float) (Math.max(0.0, now - fadeStartTime) / when.fadeOut()));
            return Math.max(0.0f, fadeStartAlpha * (1.0f - t));
        }
        return 0.0f;
    }

    private float computeActiveAlpha(double elapsed) {
        float fadeIn = when.fadeIn();
        if (fadeIn <= 0.0f) {
            return 1.0f;
        }
        return Math.min(1.0f, reentryBaseAlpha + (float) (elapsed / fadeIn));
    }

    private void resetAnimationState() {
        animPlaying = false;
        animStartTime = 0.0;
        frozenAnimFrame = 0.0;
        hasFrozenFrame = false;
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, v));
    }

    public record EvalResult(
            Phase phase,
            boolean visible,
            float alpha,
            Double animFrame,
            float progress,
            float fadeOutProgress,
            float morphWeight,
            long generation,
            int playTotal
    ) { }
}
