package com.shiroha.mmdskin.vfx;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Pure-Java snapshot of a player's observable client state for one logical tick.
 * Contains no Minecraft entity references.
 */
public record VfxStateSnapshot(
        boolean idle,
        boolean sprint,
        boolean useItem,
        boolean inWater,
        String hookIdentity,
        boolean hookBiting,
        long swingCount,
        int hurtTime,
        Map<String, Float> rawMorphWeights,
        Map<String, Float> effectiveMorphWeights
) {
    public VfxStateSnapshot {
        rawMorphWeights = rawMorphWeights == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(rawMorphWeights));
        effectiveMorphWeights = effectiveMorphWeights == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(effectiveMorphWeights));
    }

    public boolean isFishing() {
        return hookIdentity != null && !hookIdentity.isEmpty();
    }

    public Float rawMorphWeightOrNull(VfxManifest.MorphSource source, String morphName) {
        Map<String, Float> map = source == VfxManifest.MorphSource.RAW ? rawMorphWeights : effectiveMorphWeights;
        return map.get(morphName);
    }

    public float morphWeight(VfxManifest.MorphSource source, String morphName) {
        Float value = rawMorphWeightOrNull(source, morphName);
        if (value == null || !Float.isFinite(value)) {
            return 0.0f;
        }
        return Math.max(0.0f, Math.min(1.0f, value));
    }

    public static VfxStateSnapshot idleFishing(String hookIdentity, boolean hookBiting) {
        return new VfxStateSnapshot(true, false, false, false, hookIdentity, hookBiting, 0L, 0,
                Map.of(), Map.of());
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private boolean idle = true;
        private boolean sprint;
        private boolean useItem;
        private boolean inWater;
        private String hookIdentity;
        private boolean hookBiting;
        private long swingCount;
        private int hurtTime;
        private final Map<String, Float> rawMorphs = new LinkedHashMap<>();
        private final Map<String, Float> effectiveMorphs = new LinkedHashMap<>();

        public Builder idle(boolean idle) {
            this.idle = idle;
            return this;
        }

        public Builder sprint(boolean sprint) {
            this.sprint = sprint;
            return this;
        }

        public Builder useItem(boolean useItem) {
            this.useItem = useItem;
            return this;
        }

        public Builder inWater(boolean inWater) {
            this.inWater = inWater;
            return this;
        }

        public Builder hook(String hookIdentity, boolean hookBiting) {
            this.hookIdentity = hookIdentity;
            this.hookBiting = hookBiting;
            return this;
        }

        public Builder swingCount(long swingCount) {
            this.swingCount = swingCount;
            return this;
        }

        public Builder hurtTime(int hurtTime) {
            this.hurtTime = hurtTime;
            return this;
        }

        public Builder rawMorph(String name, float weight) {
            this.rawMorphs.put(name, weight);
            return this;
        }

        public Builder effectiveMorph(String name, float weight) {
            this.effectiveMorphs.put(name, weight);
            return this;
        }

        public VfxStateSnapshot build() {
            return new VfxStateSnapshot(idle, sprint, useItem, inWater, hookIdentity, hookBiting,
                    swingCount, hurtTime, rawMorphs, effectiveMorphs);
        }
    }
}
