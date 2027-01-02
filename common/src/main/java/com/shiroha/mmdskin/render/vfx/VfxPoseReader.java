package com.shiroha.mmdskin.render.vfx;

import com.google.gson.Gson;
import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.joml.Matrix4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Reads final column-major global bone matrices and (on Phase 2+ native libraries) batched raw and
 * effective morph weights in a single JNI call.
 * <p>
 * Bone/morph index catalogs are cached per {@code (modelHandle, modelIdentity)}.
 * Batch pose packets are cached per {@code (modelHandle, modelIdentity, completedEvaluationRevision)}
 * — never {@code NativePoseInputs.revision}. On older DLLs where {@link NativeModelQueryPort#supportsVfxPoseBatch()}
 * is {@code false}, bone reads fall back to {@link NativeMatrixPort#getPropBonePose} and morph queries
 * emit a deduplicated {@code MORPH_UNAVAILABLE} diagnostic (never downgrading {@code effective} to {@code raw}).
 */
public final class VfxPoseReader {
    public static final int PACKET_BYTES = 192;
    public static final int MATRIX_BYTES = 64;
    public static final int MAX_BATCH_BONES = 32;
    public static final int MAX_BATCH_MORPHS = 64;
    private static final int MAX_BATCH_BYTES = MAX_BATCH_BONES * MATRIX_BYTES + MAX_BATCH_MORPHS * Float.BYTES;

    private static final Logger LOGGER = LogManager.getLogger();
    private static final Gson GSON = new Gson();
    private static final int[] EMPTY_INTS = new int[0];

    private final NativeMatrixPort matrixPort;
    private final NativeModelQueryPort queryPort;
    private final ByteBuffer packetBuffer = ByteBuffer.allocateDirect(PACKET_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    private final ByteBuffer batchBuffer = ByteBuffer.allocateDirect(MAX_BATCH_BYTES).order(ByteOrder.LITTLE_ENDIAN);
    private final Map<ModelKey, ModelCatalogs> catalogsByModel = new HashMap<>();
    private final Map<ModelKey, CachedBatch> batchCache = new HashMap<>();
    private VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();

    private record ModelKey(long modelHandle, Object modelIdentity) { }

    private record ModelCatalogs(Map<String, Integer> bones, Map<String, Integer> morphs) { }

    /** Immutable result of one batched pose + morph query for a completed evaluation revision. */
    public record BatchPoseResult(
            boolean valid,
            boolean morphsAvailable,
            Map<String, Matrix4f> bones,
            Map<String, Float> rawMorphs,
            Map<String, Float> effectiveMorphs
    ) {
        public static final BatchPoseResult EMPTY =
                new BatchPoseResult(true, true, Map.of(), Map.of(), Map.of());
        public static final BatchPoseResult MORPH_UNAVAILABLE =
                new BatchPoseResult(false, false, Map.of(), Map.of(), Map.of());
    }

    private record CachedBatch(
            long completedEvaluationRevision,
            List<String> boneNames,
            List<String> rawMorphNames,
            List<String> effectiveMorphNames,
            BatchPoseResult result
    ) { }

    public VfxPoseReader(NativeMatrixPort matrixPort, NativeModelQueryPort queryPort) {
        this.matrixPort = Objects.requireNonNull(matrixPort, "matrixPort");
        this.queryPort = Objects.requireNonNull(queryPort, "queryPort");
    }

    /**
     * Reads subscribed bones + raw morph weights + effective morph weights in one {@code copyVfxPose}
     * JNI call, cached per {@code (modelHandle, modelIdentity, completedEvaluationRevision)}.
     */
    public BatchPoseResult readBatchPose(long modelHandle,
                                         Object modelIdentity,
                                         long completedEvaluationRevision,
                                         String modelFile,
                                         List<String> boneNames,
                                         List<String> rawMorphNames,
                                         List<String> effectiveMorphNames) {
        List<String> reqBones = boneNames == null ? List.of() : boneNames;
        List<String> reqRaw = rawMorphNames == null ? List.of() : rawMorphNames;
        List<String> reqEff = effectiveMorphNames == null ? List.of() : effectiveMorphNames;
        if (modelHandle == 0L || (reqBones.isEmpty() && reqRaw.isEmpty() && reqEff.isEmpty())) {
            return BatchPoseResult.EMPTY;
        }

        ModelKey key = new ModelKey(modelHandle, modelIdentity);
        CachedBatch cached = batchCache.get(key);
        if (cached != null
                && cached.completedEvaluationRevision == completedEvaluationRevision
                && cached.boneNames.equals(reqBones)
                && cached.rawMorphNames.equals(reqRaw)
                && cached.effectiveMorphNames.equals(reqEff)) {
            return cached.result;
        }

        if (!queryPort.supportsVfxPoseBatch()) {
            if (!reqRaw.isEmpty() || !reqEff.isEmpty()) {
                recordMorphUnavailable(modelFile, "Native library does not support CopyVfxPose (VFX_POSE_V1)");
            }
            // Fall back to Phase 1 single-bone queries; never downgrade effective morphs to raw.
            Map<String, Matrix4f> fallbackBones = new LinkedHashMap<>();
            for (String b : reqBones) {
                Matrix4f m = new Matrix4f();
                if (readGlobalBoneMatrix(modelHandle, modelIdentity, modelFile, "", b, b, m)) {
                    fallbackBones.put(b, m);
                }
            }
            BatchPoseResult result = new BatchPoseResult(
                    !fallbackBones.isEmpty() || reqBones.isEmpty(),
                    false,
                    Map.copyOf(fallbackBones),
                    Map.of(),
                    Map.of());
            batchCache.put(key, new CachedBatch(completedEvaluationRevision, List.copyOf(reqBones),
                    List.copyOf(reqRaw), List.copyOf(reqEff), result));
            return result;
        }

        ModelCatalogs catalogs = catalogsFor(modelHandle, modelIdentity);
        if (reqBones.size() > MAX_BATCH_BONES || (reqRaw.size() + reqEff.size()) > MAX_BATCH_MORPHS) {
            recordMorphUnavailable(modelFile, "Batch VFX pose request exceeds hard limits (B<=32, R+E<=64)");
            return BatchPoseResult.MORPH_UNAVAILABLE;
        }

        int[] boneIndices = resolveIndices(catalogs.bones, reqBones, modelFile, true);
        int[] rawIndices = resolveIndices(catalogs.morphs, reqRaw, modelFile, false);
        int[] effIndices = resolveIndices(catalogs.morphs, reqEff, modelFile, false);
        int bCount = boneIndices.length;
        int rCount = rawIndices.length;
        int eCount = effIndices.length;
        if (bCount == 0 && rCount == 0 && eCount == 0) {
            BatchPoseResult empty = new BatchPoseResult(true, true, Map.of(), Map.of(), Map.of());
            batchCache.put(key, new CachedBatch(completedEvaluationRevision, List.copyOf(reqBones),
                    List.copyOf(reqRaw), List.copyOf(reqEff), empty));
            return empty;
        }

        int expectedBytes = bCount * MATRIX_BYTES + rCount * Float.BYTES + eCount * Float.BYTES;
        batchBuffer.clear();
        batchBuffer.limit(expectedBytes);
        int written;
        try {
            written = queryPort.copyVfxPose(modelHandle, boneIndices, rawIndices, effIndices, batchBuffer, expectedBytes);
        } catch (RuntimeException failure) {
            recordMorphUnavailable(modelFile, "copyVfxPose failed: " + failure.getMessage());
            return BatchPoseResult.MORPH_UNAVAILABLE;
        }
        if (written != expectedBytes) {
            // Whole-packet discard: never consume partial bytes.
            recordMorphUnavailable(modelFile, "copyVfxPose returned " + written + " (expected " + expectedBytes + ")");
            return BatchPoseResult.MORPH_UNAVAILABLE;
        }

        // Decode atomic LE packet: bones (64*B) -> raw morphs (4*R) -> effective morphs (4*E).
        Map<String, Matrix4f> bones = new LinkedHashMap<>();
        int offset = 0;
        for (int i = 0; i < bCount; i++) {
            String name = resolvedBoneNameAt(catalogs.bones, reqBones, i);
            Matrix4f m = decodeMatrixAt(batchBuffer, offset, new Matrix4f());
            offset += MATRIX_BYTES;
            if (name != null && VfxPropMath.isFinite(m)) {
                bones.put(name, m);
            }
        }
        Map<String, Float> rawMorphs = new LinkedHashMap<>();
        for (int i = 0; i < rCount; i++) {
            String name = resolvedNameAt(catalogs.morphs, reqRaw, i);
            float w = batchBuffer.getFloat(offset);
            offset += Float.BYTES;
            if (name != null && Float.isFinite(w)) {
                rawMorphs.put(name, w);
            }
        }
        Map<String, Float> effMorphs = new LinkedHashMap<>();
        for (int i = 0; i < eCount; i++) {
            String name = resolvedNameAt(catalogs.morphs, reqEff, i);
            float w = batchBuffer.getFloat(offset);
            offset += Float.BYTES;
            if (name != null && Float.isFinite(w)) {
                effMorphs.put(name, w);
            }
        }

        BatchPoseResult result = new BatchPoseResult(
                true, true, Map.copyOf(bones), Map.copyOf(rawMorphs), Map.copyOf(effMorphs));
        batchCache.put(key, new CachedBatch(completedEvaluationRevision, List.copyOf(reqBones),
                List.copyOf(reqRaw), List.copyOf(reqEff), result));
        return result;
    }

    /**
     * Reads the global bone matrix {@code B} (first 64 bytes, column-major, no transpose) into {@code dest}.
     * Returns {@code true} on success; returns {@code false} without modifying {@code dest} when the
     * bone is missing, the native call fails, or the matrix contains non-finite values.
     */
    public boolean readGlobalBoneMatrix(long modelHandle,
                                        Object modelIdentity,
                                        String modelFile,
                                        String effectId,
                                        String socketId,
                                        String boneName,
                                        Matrix4f dest) {
        Objects.requireNonNull(dest, "dest");
        if (modelHandle == 0L || boneName == null || boneName.isEmpty()) {
            return false;
        }
        Map<String, Integer> catalog = catalogsFor(modelHandle, modelIdentity).bones;
        Integer boneIndex = catalog.get(boneName);
        if (boneIndex == null) {
            recordMissingBone(modelFile, effectId, socketId, boneName, "Bone not found in model");
            return false;
        }

        packetBuffer.clear();
        boolean ok;
        try {
            ok = matrixPort.getPropBonePose(modelHandle, boneIndex, packetBuffer);
        } catch (RuntimeException failure) {
            recordMissingBone(modelFile, effectId, socketId, boneName,
                    "Failed to query bone pose: " + failure.getMessage());
            return false;
        }
        if (!ok) {
            recordMissingBone(modelFile, effectId, socketId, boneName, "Native bone pose unavailable");
            return false;
        }

        decodeGlobalMatrix(packetBuffer, dest);
        if (!VfxPropMath.isFinite(dest)) {
            recordMissingBone(modelFile, effectId, socketId, boneName, "Non-finite global bone matrix");
            return false;
        }
        return true;
    }

    /** Decodes the first 64 bytes of a 192-byte little-endian DirectByteBuffer into column-major {@link Matrix4f}. */
    public static Matrix4f decodeGlobalMatrix(ByteBuffer packet192, Matrix4f dest) {
        Objects.requireNonNull(packet192, "packet192");
        if (packet192.capacity() < PACKET_BYTES) {
            throw new IllegalArgumentException("Expected at least " + PACKET_BYTES + " bytes, got " + packet192.capacity());
        }
        return decodeMatrixAt(packet192, 0, dest);
    }

    private static Matrix4f decodeMatrixAt(ByteBuffer buffer, int offset, Matrix4f dest) {
        Matrix4f out = dest != null ? dest : new Matrix4f();
        ByteBuffer slice = buffer.duplicate();
        slice.position(offset);
        slice.limit(offset + MATRIX_BYTES);
        out.set(slice.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer());
        return out;
    }

    /** Looks up a bone index in the per-generation catalog, or {@code -1} if absent. */
    public int boneIndex(long modelHandle, Object modelIdentity, String boneName) {
        if (modelHandle == 0L || boneName == null || boneName.isEmpty()) {
            return -1;
        }
        Integer idx = catalogsFor(modelHandle, modelIdentity).bones.get(boneName);
        return idx == null ? -1 : idx;
    }

    public VfxDiagnostic.Collector diagnostics() {
        return diagnostics;
    }

    public void evict(long modelHandle, Object modelIdentity) {
        ModelKey key = new ModelKey(modelHandle, modelIdentity);
        catalogsByModel.remove(key);
        batchCache.remove(key);
    }

    public void clear() {
        catalogsByModel.clear();
        batchCache.clear();
        diagnostics = new VfxDiagnostic.Collector();
    }

    private int[] resolveIndices(Map<String, Integer> catalog, List<String> names, String modelFile, boolean isBone) {
        if (names.isEmpty()) {
            return EMPTY_INTS;
        }
        int[] tmp = new int[names.size()];
        int count = 0;
        for (String n : names) {
            Integer idx = n == null ? null : catalog.get(n);
            if (idx != null) {
                tmp[count++] = idx;
            } else if (isBone) {
                recordMissingBone(modelFile, "", n, n, "Bone not found in model");
            } else {
                recordMorphUnavailable(modelFile, "Morph not found in model: " + n);
            }
        }
        if (count == 0) return EMPTY_INTS;
        if (count == tmp.length) return tmp;
        int[] exact = new int[count];
        System.arraycopy(tmp, 0, exact, 0, count);
        return exact;
    }

    private static String resolvedBoneNameAt(Map<String, Integer> catalog, List<String> requested, int resolvedIndex) {
        return resolvedNameAt(catalog, requested, resolvedIndex);
    }

    private static String resolvedNameAt(Map<String, Integer> catalog, List<String> requested, int resolvedIndex) {
        int seen = 0;
        for (String n : requested) {
            if (n != null && catalog.containsKey(n)) {
                if (seen == resolvedIndex) {
                    return n;
                }
                seen++;
            }
        }
        return null;
    }

    private ModelCatalogs catalogsFor(long modelHandle, Object modelIdentity) {
        ModelKey key = new ModelKey(modelHandle, modelIdentity);
        ModelCatalogs existing = catalogsByModel.get(key);
        if (existing != null) {
            return existing;
        }
        String rawJson = queryPort.getBoneNames(modelHandle);
        Map<String, Integer> bones = new LinkedHashMap<>();
        if (rawJson != null && !rawJson.isBlank()) {
            String[] names;
            try {
                names = GSON.fromJson(rawJson, String[].class);
            } catch (RuntimeException ignored) {
                names = null;
            }
            if (names != null) {
                for (int i = 0; i < names.length; i++) {
                    String n = names[i];
                    if (n != null && !n.isEmpty()) {
                        bones.putIfAbsent(n, i);
                    }
                }
            }
        }
        Map<String, Integer> morphs = new LinkedHashMap<>();
        int morphCount = Math.max(0, queryPort.getMorphCount(modelHandle));
        for (int i = 0; i < morphCount; i++) {
            String name = queryPort.getMorphName(modelHandle, i);
            if (name != null && !name.isEmpty()) {
                morphs.putIfAbsent(name, i);
            }
        }
        ModelCatalogs created = new ModelCatalogs(Map.copyOf(bones), Map.copyOf(morphs));
        catalogsByModel.put(key, created);
        return created;
    }

    private void recordMissingBone(String modelFile, String effectId, String socketId, String boneName, String reason) {
        VfxDiagnostic diag = VfxDiagnostic.warn(
                modelFile,
                effectId,
                "$.sockets." + (socketId == null ? "" : socketId) + ".bone",
                VfxDiagnostic.Code.MISSING_BONE,
                reason + ": " + boneName,
                "skip_prop_draw");
        if (diagnostics.add(diag)) {
            LOGGER.warn("[MMD VFX] {} (model={}, effect={}, socket={}, bone={})",
                    reason, modelFile, effectId, socketId, boneName);
        }
    }

    private void recordMorphUnavailable(String modelFile, String reason) {
        VfxDiagnostic diag = VfxDiagnostic.warn(
                modelFile,
                "",
                "$.morphs",
                VfxDiagnostic.Code.MORPH_UNAVAILABLE,
                reason,
                "disable_morph_effects");
        if (diagnostics.add(diag)) {
            LOGGER.warn("[MMD VFX] {} (model={})", reason, modelFile);
        }
    }
}
