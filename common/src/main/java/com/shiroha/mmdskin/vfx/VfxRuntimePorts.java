package com.shiroha.mmdskin.vfx;

import java.util.Map;

/** Pure-Java runtime port interfaces and evaluated frame snapshots. */
public final class VfxRuntimePorts {
    private VfxRuntimePorts() { }

    /** Sink receiving deterministic lifecycle commands emitted by {@link VfxInstance}. */
    @FunctionalInterface
    public interface CommandSink {
        void accept(VfxPropCommand command);
    }

    /** Optional listener invoked when a deduplicated event pulse is accepted by {@link VfxInstance}. */
    @FunctionalInterface
    public interface EventListener {
        void onPulse(VfxEventPulse pulse);
    }

    /** Read-only snapshot of one effect's continuous-time evaluation result at a logical timestamp. */
    public record EffectSnapshot(
            String effectId,
            VfxTimeline.Phase phase,
            boolean visible,
            float alpha,
            Double animFrame,
            float progress,
            float fadeOutProgress,
            float morphWeight,
            long generation,
            int playTotal
    ) { }

    /** Immutable snapshot of an entire owner's evaluated VFX state at a logical timestamp. */
    public record FrameState(
            OwnerKey ownerKey,
            double timeSeconds,
            long biteTotal,
            long playTotal,
            long expiredBurstCount,
            Map<String, EffectSnapshot> effects
    ) {
        public FrameState {
            effects = Map.copyOf(effects);
        }

        public EffectSnapshot effect(String id) {
            return effects.get(id);
        }
    }
}
