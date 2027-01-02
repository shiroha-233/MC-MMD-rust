package com.shiroha.mmdskin.vfx;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Structured, deduplicable diagnostic record produced during VFX loading, binding, or runtime. */
public record VfxDiagnostic(
        String modelFile,
        String effectId,
        String fieldPath,
        Code code,
        Severity severity,
        String reason,
        String degradationAction
) {
    public VfxDiagnostic {
        modelFile = modelFile == null ? "" : modelFile;
        effectId = effectId == null ? "" : effectId;
        fieldPath = fieldPath == null ? "$" : fieldPath;
        code = Objects.requireNonNull(code, "code");
        severity = Objects.requireNonNull(severity, "severity");
        reason = reason == null ? "" : reason;
        degradationAction = degradationAction == null ? "" : degradationAction;
    }

    /** Fixed diagnostic codes defined by {@code manifest-v1.md} plus Phase 0 gating. */
    public enum Code {
        BAD_SCHEMA,
        ASSET_OUTSIDE_ROOT,
        DUPLICATE_ID,
        MISSING_BONE,
        AMBIGUOUS_MATERIAL,
        MORPH_UNAVAILABLE,
        BUDGET_CLAMPED,
        TARGET_UNVERIFIED,
        UNSUPPORTED_COMPONENT,
        FEATURE_PENDING
    }

    public enum Severity {
        ERROR,
        WARN,
        INFO
    }

    public static VfxDiagnostic error(String modelFile, String effectId, String fieldPath,
                                      Code code, String reason, String degradationAction) {
        return new VfxDiagnostic(modelFile, effectId, fieldPath, code, Severity.ERROR, reason, degradationAction);
    }

    public static VfxDiagnostic warn(String modelFile, String effectId, String fieldPath,
                                     Code code, String reason, String degradationAction) {
        return new VfxDiagnostic(modelFile, effectId, fieldPath, code, Severity.WARN, reason, degradationAction);
    }

    public static VfxDiagnostic info(String modelFile, String effectId, String fieldPath,
                                     Code code, String reason, String degradationAction) {
        return new VfxDiagnostic(modelFile, effectId, fieldPath, code, Severity.INFO, reason, degradationAction);
    }

    private String dedupKey() {
        return modelFile + '\0' + effectId + '\0' + fieldPath + '\0' + code.name();
    }

    /** Per-generation collector that deduplicates identical diagnostics to prevent log spam. */
    public static final class Collector {
        private final Set<String> seenKeys = new LinkedHashSet<>();
        private final List<VfxDiagnostic> entries = new ArrayList<>();
        private int suppressedCount;

        public boolean add(VfxDiagnostic diagnostic) {
            if (diagnostic == null) {
                return false;
            }
            if (!seenKeys.add(diagnostic.dedupKey())) {
                suppressedCount++;
                return false;
            }
            entries.add(diagnostic);
            return true;
        }

        public void addAll(Iterable<VfxDiagnostic> diagnostics) {
            if (diagnostics == null) {
                return;
            }
            for (VfxDiagnostic diagnostic : diagnostics) {
                add(diagnostic);
            }
        }

        public List<VfxDiagnostic> snapshot() {
            return List.copyOf(entries);
        }

        public int size() {
            return entries.size();
        }

        public int suppressedCount() {
            return suppressedCount;
        }

        public boolean isEmpty() {
            return entries.isEmpty();
        }

        public boolean hasCode(Code code) {
            for (VfxDiagnostic d : entries) {
                if (d.code() == code) {
                    return true;
                }
            }
            return false;
        }
    }
}
