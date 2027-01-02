package com.shiroha.mmdskin.ui.vfx;

import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;

import java.util.List;

/** Immutable, pure-Java snapshot rendered by the model VFX settings and diagnostics page. */
public record VfxModelDiagnostics(
        String modelName,
        String selectedPmxFile,
        String packageRoot,
        Status status,
        String manifestFile,
        boolean specificManifest,
        boolean modelEnabledForLocal,
        boolean modelEnabledForRemote,
        int particleLimit,
        int trailLimit,
        int boneCount,
        int materialCount,
        int morphCount,
        boolean catalogAvailable,
        List<SocketEntry> sockets,
        List<EffectEntry> effects,
        List<AssetEntry> assets,
        List<DiagnosticEntry> diagnostics,
        int suppressedDiagnosticCount
) {
    public enum Status {
        ABSENT,
        VALID,
        REJECTED,
        MISSING_ROOT
    }

    public record SocketEntry(
            String id,
            String model,
            String bone,
            int boneIndex,
            String status,
            List<Integer> candidateBoneIndices
    ) { }

    public record EffectEntry(
            String id,
            String typeName,
            String whenSummary,
            VfxPlanBinder.BindingStatus bindingStatus,
            String effectiveStatus,
            int morphIndex,
            Integer materialIndex,
            String materialName,
            String detail
    ) { }

    public record AssetEntry(
            String ownerId,
            String role,
            String relativePath,
            Status status,
            long sizeBytes,
            String message
    ) {
        public enum Status { OK, MISSING, REJECTED }
    }

    public record DiagnosticEntry(VfxDiagnostic diagnostic, int count) {
        public VfxDiagnostic diagnostic() {
            return diagnostic;
        }
    }

    public record UserPolicy(boolean localEnabled, boolean remoteEnabled, int particleLimit, int trailLimit) {
        public static UserPolicy of(boolean localEnabled, boolean remoteEnabled, int particleLimit, int trailLimit) {
            return new UserPolicy(localEnabled, remoteEnabled,
                    Math.max(0, Math.min(256, particleLimit)), Math.max(0, Math.min(4, trailLimit)));
        }
    }

    public static VfxModelDiagnostics absent(String modelName, String pmxFile, String root,
                                             UserPolicy policy,
                                             boolean catalogAvailable, int bones, int materials, int morphs) {
        return new VfxModelDiagnostics(modelName, pmxFile, root, Status.ABSENT, "", false,
                policy.localEnabled(), policy.remoteEnabled(), policy.particleLimit(), policy.trailLimit(),
                bones, materials, morphs, catalogAvailable, List.of(), List.of(), List.of(), List.of(), 0);
    }
}
