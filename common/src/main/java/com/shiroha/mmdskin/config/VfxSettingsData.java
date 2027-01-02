package com.shiroha.mmdskin.config;

import java.util.LinkedHashMap;
import java.util.Map;

/** Persistent user-owned VFX preferences. Model packages can never raise these limits. */
public final class VfxSettingsData {
    public int version = 1;
    public boolean enabled = true;
    public boolean localEnabled = true;
    public boolean remoteEnabled = true;
    public int particleLimit = VfxSettings.MAX_PARTICLES_PER_OWNER;
    public int trailLimit = VfxSettings.MAX_TRAILS_PER_OWNER;
    /** Explicit per-model switch; absent or null follows the global switch. */
    public Map<String, Boolean> modelEnabled = new LinkedHashMap<>();

    public VfxSettingsData copy() {
        VfxSettingsData copy = new VfxSettingsData();
        copy.version = version;
        copy.enabled = enabled;
        copy.localEnabled = localEnabled;
        copy.remoteEnabled = remoteEnabled;
        copy.particleLimit = particleLimit;
        copy.trailLimit = trailLimit;
        copy.modelEnabled = modelEnabled == null ? new LinkedHashMap<>() : new LinkedHashMap<>(modelEnabled);
        return copy;
    }

    public VfxSettingsData normalizeInPlace() {
        version = 1;
        particleLimit = clamp(particleLimit, 0, VfxSettings.MAX_PARTICLES_PER_OWNER);
        trailLimit = clamp(trailLimit, 0, VfxSettings.MAX_TRAILS_PER_OWNER);
        Map<String, Boolean> normalized = new LinkedHashMap<>();
        if (modelEnabled != null) {
            for (Map.Entry<String, Boolean> entry : modelEnabled.entrySet()) {
                String key = normalizeModelKey(entry.getKey());
                if (key != null && entry.getValue() != null) {
                    normalized.put(key, entry.getValue());
                }
            }
        }
        modelEnabled = normalized;
        return this;
    }

    static String normalizeModelKey(String modelName) {
        if (modelName == null) return null;
        String trimmed = modelName.trim();
        if (trimmed.isEmpty() || trimmed.length() > 256
                || trimmed.equals(UIConstants.DEFAULT_MODEL_NAME)
                || trimmed.chars().anyMatch(Character::isISOControl)) {
            return null;
        }
        return trimmed;
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
