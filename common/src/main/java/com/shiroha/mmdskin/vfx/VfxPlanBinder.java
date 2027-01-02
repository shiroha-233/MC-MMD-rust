package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.VfxManifest.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Two-pass VFX plan binder per {@code manifest-v1.md} §1.5–1.6 and §3.3.
 *
 * <p>Pass 1 validates structural dependencies (unique IDs, sockets, assets, prop-on-prop rejection,
 * self-reference/cycle rejection, trail socket locality, and feature gating).</p>
 * <p>Pass 2 binds owner bones, materials, and morphs using {@link VfxModelCatalog}, enforces dissolve
 * conflicts and per-material caps, and leaves prop-dependent bindings deferred until
 * {@link BoundPlan#bindSubModel(String, VfxModelCatalog)} is invoked when the prop finishes loading.</p>
 */
public final class VfxPlanBinder {
    private VfxPlanBinder() { }

    /** Optional asset verification port for Pass 1 (defaults to syntax-only when null). */
    @FunctionalInterface
    public interface AssetVerifier {
        VfxAssetResolver.AssetResult verify(String relativePath, String requiredExtension, long maxBytes);

        static AssetVerifier forPackageRoot(Path packageRoot) {
            return (rel, ext, maxBytes) -> VfxAssetResolver.resolveAsset(packageRoot, rel, ext, maxBytes);
        }
    }

    public enum BindingStatus {
        BOUND,
        PENDING_SUBMODEL,
        DISABLED
    }

    public record BoundSocket(
            SocketDef def,
            BindingStatus status,
            int boneIndex
    ) { }

    public record BoundMaterialTarget(
            MaterialTarget def,
            BindingStatus status,
            int materialIndex
    ) { }

    public record BoundEffect(
            EffectDef def,
            BindingStatus status,
            int morphIndex,
            BoundMaterialTarget materialTarget,
            String disabledReason
    ) {
        public boolean isUsable() {
            return status == BindingStatus.BOUND;
        }
    }

    /** Mutable-only-for-deferred-submodel binding result for a single owner model generation. */
    public static final class BoundPlan {
        private VfxPreparedAssets prepared;
        private final boolean hasPrimitives;
        private final Map<String, List<String>> socketBones = new HashMap<>();

        public VfxPreparedAssets prepared() { return prepared; }
        public boolean hasPrimitives() { return hasPrimitives; }
        public List<String> socketBones(String model) { return socketBones.getOrDefault(model, List.of()); }

        private final VfxManifest manifest;
        private final Map<String, BoundSocket> sockets;
        private final Map<String, BoundEffect> effects;
        private final VfxDiagnostic.Collector diagnostics;
        private final Map<String, List<String>> materialEffectsByOwnerMaterial = new HashMap<>();

        private BoundPlan(VfxManifest manifest,
                          Map<String, BoundSocket> sockets,
                          Map<String, BoundEffect> effects,
                          VfxDiagnostic.Collector diagnostics) {
            this.manifest = manifest;
            this.sockets = sockets;
            this.effects = effects;
            this.diagnostics = diagnostics;
            this.hasPrimitives = effects.values().stream().anyMatch(e -> e.status() != BindingStatus.DISABLED
                    && (e.def() instanceof ParticleEmitterEffect || e.def() instanceof RibbonTrailEffect));
            for (BoundSocket socket : sockets.values()) {
                if (socket.status() == BindingStatus.DISABLED) continue;
                SocketDef def = socket.def();
                List<String> names = socketBones.computeIfAbsent(def.model(), unused -> new ArrayList<>());
                if (!names.contains(def.bone())) names.add(def.bone());
            }
            socketBones.replaceAll((key, names) -> List.copyOf(names));
        }

        public VfxManifest manifest() {
            return manifest;
        }

        public Map<String, BoundSocket> sockets() {
            return Collections.unmodifiableMap(sockets);
        }

        public Map<String, BoundEffect> effects() {
            return Collections.unmodifiableMap(effects);
        }

        public List<VfxDiagnostic> diagnostics() {
            return diagnostics.snapshot();
        }

        public VfxDiagnostic.Collector diagnosticCollector() {
            return diagnostics;
        }

        public BoundSocket socket(String id) {
            return sockets.get(id);
        }

        public BoundEffect effect(String id) {
            return effects.get(id);
        }

        public List<BoundEffect> activeEffects() {
            List<BoundEffect> out = new ArrayList<>();
            for (BoundEffect be : effects.values()) {
                if (be.status() == BindingStatus.BOUND) {
                    out.add(be);
                }
            }
            return List.copyOf(out);
        }

        public List<BoundEffect> usableProps() {
            List<BoundEffect> out = new ArrayList<>();
            for (BoundEffect be : effects.values()) {
                if (be.status() == BindingStatus.BOUND && be.def() instanceof PropEffect) {
                    out.add(be);
                }
            }
            return List.copyOf(out);
        }

        /**
         * Completes Pass 2 binding for all sockets and effects dependent on {@code propEffectId}
         * once that prop PMX model has finished loading.
         */
        public void bindSubModel(String propEffectId, VfxModelCatalog propCatalog) {
            BoundEffect prop = effects.get(propEffectId);
            if (prop == null || !(prop.def() instanceof PropEffect) || prop.status() != BindingStatus.BOUND) {
                return;
            }
            VfxModelCatalog catalog = propCatalog == null ? VfxModelCatalog.empty() : propCatalog;
            String modelFile = manifest.modelFile();

            // 1. Bind sockets owned by this prop.
            for (Map.Entry<String, BoundSocket> entry : new ArrayList<>(sockets.entrySet())) {
                BoundSocket bs = entry.getValue();
                if (bs.status() == BindingStatus.PENDING_SUBMODEL
                        && propEffectId.equals(bs.def().model())) {
                    BoundSocket bound = bindSocketBone(modelFile, bs.def(), catalog, diagnostics);
                    sockets.put(entry.getKey(), bound);
                }
            }

            // 2. Bind material overrides targeting this prop and particles/trails referencing its sockets.
            Map<Integer, List<String>> propMaterialGroups = new LinkedHashMap<>();
            for (Map.Entry<String, BoundEffect> entry : new ArrayList<>(effects.entrySet())) {
                BoundEffect be = entry.getValue();
                if (be.status() != BindingStatus.PENDING_SUBMODEL) {
                    continue;
                }
                EffectDef def = be.def();
                if (def instanceof MaterialOverrideEffect mo && propEffectId.equals(mo.target().model())) {
                    BoundMaterialTarget target = bindMaterialTarget(modelFile, mo.id(), mo.target(), catalog, diagnostics);
                    if (target.status() == BindingStatus.BOUND) {
                        effects.put(mo.id(), new BoundEffect(mo, BindingStatus.BOUND, be.morphIndex(), target, null));
                        propMaterialGroups.computeIfAbsent(target.materialIndex(), k -> new ArrayList<>()).add(mo.id());
                    } else {
                        effects.put(mo.id(), new BoundEffect(mo, BindingStatus.DISABLED, be.morphIndex(), target,
                                "Sub-model material binding failed"));
                    }
                } else if (def instanceof ParticleEmitterEffect pe) {
                    BoundSocket socket = sockets.get(pe.socket());
                    if (socket != null && propEffectId.equals(socket.def().model())) {
                        if (socket.status() == BindingStatus.BOUND) {
                            effects.put(pe.id(), new BoundEffect(pe, BindingStatus.BOUND, be.morphIndex(), null, null));
                        } else {
                            effects.put(pe.id(), disableEffect(pe, "Prop socket '" + pe.socket() + "' unavailable"));
                        }
                    }
                } else if (def instanceof RibbonTrailEffect rt) {
                    BoundSocket start = sockets.get(rt.socketStart());
                    BoundSocket end = sockets.get(rt.socketEnd());
                    if (start != null && end != null
                            && propEffectId.equals(start.def().model())
                            && propEffectId.equals(end.def().model())) {
                        if (start.status() == BindingStatus.BOUND && end.status() == BindingStatus.BOUND) {
                            effects.put(rt.id(), new BoundEffect(rt, BindingStatus.BOUND, be.morphIndex(), null, null));
                        } else {
                            effects.put(rt.id(), disableEffect(rt, "Prop trail sockets unavailable"));
                        }
                    }
                }
            }

            // 3. Enforce dissolve conflict and per-material caps on this prop.
            enforceMaterialCaps(modelFile, propEffectId, propMaterialGroups, effects, diagnostics);
        }

        /** Marks a prop as failed/unavailable and cascades disabling to its dependent sockets & effects. */
        public void markSubModelFailed(String propEffectId, String reason) {
            BoundEffect prop = effects.get(propEffectId);
            if (prop == null || !(prop.def() instanceof PropEffect)) {
                return;
            }
            String safeReason = reason == null ? "Sub-model load failed" : reason;
            effects.put(propEffectId, disableEffect(prop.def(), safeReason));
            cascadeDisableDependents(propEffectId, safeReason, sockets, effects, diagnostics, manifest.modelFile());
        }

        /** Returns the list of bound effect IDs sharing a resolved owner material index. */
        public List<String> ownerMaterialOverrides(int materialIndex) {
            return List.copyOf(materialEffectsByOwnerMaterial.getOrDefault(
                    VfxLimits.OWNER_MODEL_ID + ":" + materialIndex, List.of()));
        }
    }

    public static BoundPlan bindPrepared(VfxManifest.LoadResult.Valid valid, VfxModelCatalog catalog,
                                         Path packageRoot) {
        AssetVerifier verifier = valid.assets();
        if (verifier == null && packageRoot != null) verifier = AssetVerifier.forPackageRoot(packageRoot);
        BoundPlan plan = bind(valid.manifest(), catalog, verifier, VfxFeatureGate.ALL_ENABLED, valid.diagnostics());
        plan.prepared = valid.assets();
        return plan;
    }

    public static BoundPlan bind(VfxManifest manifest,
                                 VfxModelCatalog ownerCatalog,
                                 AssetVerifier assetVerifier,
                                 VfxFeatureGate featureGate,
                                 List<VfxDiagnostic> priorDiagnostics) {
        VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();
        diagnostics.addAll(priorDiagnostics);
        VfxModelCatalog catalog = ownerCatalog == null ? VfxModelCatalog.empty() : ownerCatalog;
        VfxFeatureGate gate = featureGate == null ? VfxFeatureGate.ALL_ENABLED : featureGate;
        String modelFile = manifest.modelFile();

        Map<String, BoundSocket> sockets = new LinkedHashMap<>();
        Map<String, BoundEffect> effects = new LinkedHashMap<>();

        // Index declared props for Pass 1 dependency resolution (declaration-order independent).
        Map<String, PropEffect> declaredProps = new LinkedHashMap<>();
        for (EffectDef def : manifest.effects()) {
            if (def instanceof PropEffect pe) {
                declaredProps.put(pe.id(), pe);
            }
        }

        // ---- PASS 1: structural dependencies, cycles, prop-on-prop, asset verification, feature gate ----
        // 1a. Validate sockets exist and reference either "owner" or a declared attached_prop.
        for (Map.Entry<String, SocketDef> entry : manifest.sockets().entrySet()) {
            SocketDef sd = entry.getValue();
            if (!VfxLimits.OWNER_MODEL_ID.equals(sd.model()) && !declaredProps.containsKey(sd.model())) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, sd.id(), "$.sockets." + sd.id() + ".model",
                        VfxDiagnostic.Code.TARGET_UNVERIFIED,
                        "Socket references unknown model '" + sd.model() + "'",
                        "Disable socket and dependent effects"));
                sockets.put(sd.id(), new BoundSocket(sd, BindingStatus.DISABLED, -1));
            } else {
                sockets.put(sd.id(), new BoundSocket(sd, BindingStatus.PENDING_SUBMODEL, -1));
            }
        }

        // 1b. Validate attached_prop sockets strictly belong to owner (reject prop-on-prop, self-ref, cycles).
        Set<String> disabledProps = new HashSet<>();
        for (PropEffect pe : declaredProps.values()) {
            BoundSocket bs = sockets.get(pe.socket());
            if (bs == null || bs.status() == BindingStatus.DISABLED) {
                String reason = "Prop socket '" + pe.socket() + "' is missing or invalid";
                diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".socket",
                        VfxDiagnostic.Code.MISSING_BONE, reason, "Disable prop and its dependents"));
                effects.put(pe.id(), disableEffect(pe, reason));
                disabledProps.add(pe.id());
                continue;
            }
            if (pe.id().equals(bs.def().model())) {
                String reason = "Prop '" + pe.id() + "' references a socket attached to itself";
                diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".socket",
                        VfxDiagnostic.Code.BAD_SCHEMA, reason, "Disable prop and its dependents"));
                effects.put(pe.id(), disableEffect(pe, reason));
                disabledProps.add(pe.id());
                continue;
            }
            if (!VfxLimits.OWNER_MODEL_ID.equals(bs.def().model())) {
                String reason = "Prop-on-prop or cyclic dependency via socket '" + pe.socket()
                        + "' on model '" + bs.def().model() + "'";
                diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".socket",
                        VfxDiagnostic.Code.BAD_SCHEMA, reason, "Disable prop and its dependents"));
                effects.put(pe.id(), disableEffect(pe, reason));
                disabledProps.add(pe.id());
                continue;
            }
            // Check feature gate.
            String pending = gate.pendingReason(pe);
            if (pending != null) {
                diagnostics.add(VfxDiagnostic.info(modelFile, pe.id(), "$.effects." + pe.id(),
                        VfxDiagnostic.Code.FEATURE_PENDING, pending, "Disable effect until feature phase lands"));
                effects.put(pe.id(), disableEffect(pe, pending));
                disabledProps.add(pe.id());
                continue;
            }
            // Verify PMX asset and optional VMD animation asset.
            if (assetVerifier != null) {
                VfxAssetResolver.AssetResult pmxCheck = assetVerifier.verify(
                        pe.asset(), VfxAssetResolver.PMX_EXTENSION, VfxLimits.MAX_PMX_BYTES);
                if (!(pmxCheck instanceof VfxAssetResolver.AssetResult.Resolved)) {
                    VfxDiagnostic.Code code = resultCode(pmxCheck);
                    String reason = resultReason(pmxCheck);
                    diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".asset",
                            code, reason, "Disable prop and its dependents"));
                    effects.put(pe.id(), disableEffect(pe, reason));
                    disabledProps.add(pe.id());
                    continue;
                }
                if (pe.animation() != null) {
                    VfxAssetResolver.AssetResult vmdCheck = assetVerifier.verify(
                            pe.animation().file(), VfxAssetResolver.VMD_EXTENSION, VfxLimits.MAX_VMD_BYTES);
                    if (!(vmdCheck instanceof VfxAssetResolver.AssetResult.Resolved)) {
                        diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(),
                                "$.effects." + pe.id() + ".animation.file",
                                resultCode(vmdCheck), resultReason(vmdCheck),
                                "Degrade prop to static PMX without animation"));
                        pe = pe.withoutAnimation();
                    }
                }
            }
            effects.put(pe.id(), new BoundEffect(pe, BindingStatus.BOUND, -1, null, null));
        }

        // Disable sockets belonging to disabled props.
        for (String disabledPropId : disabledProps) {
            for (Map.Entry<String, BoundSocket> entry : new ArrayList<>(sockets.entrySet())) {
                BoundSocket bs = entry.getValue();
                if (disabledPropId.equals(bs.def().model()) && bs.status() != BindingStatus.DISABLED) {
                    sockets.put(entry.getKey(), new BoundSocket(bs.def(), BindingStatus.DISABLED, -1));
                }
            }
        }

        // ---- PASS 2: Bind owner bones, owner morphs, owner materials & check remaining effects ----
        for (Map.Entry<String, BoundSocket> entry : new ArrayList<>(sockets.entrySet())) {
            BoundSocket bs = entry.getValue();
            if (bs.status() == BindingStatus.DISABLED) {
                continue;
            }
            if (VfxLimits.OWNER_MODEL_ID.equals(bs.def().model())) {
                sockets.put(entry.getKey(), bindSocketBone(modelFile, bs.def(), catalog, diagnostics));
            }
        }

        // Re-check props whose owner socket failed bone binding.
        for (Map.Entry<String, BoundEffect> entry : new ArrayList<>(effects.entrySet())) {
            BoundEffect be = entry.getValue();
            if (be.def() instanceof PropEffect pe && be.status() == BindingStatus.BOUND) {
                BoundSocket bs = sockets.get(pe.socket());
                if (bs == null || bs.status() != BindingStatus.BOUND) {
                    String reason = "Owner socket '" + pe.socket() + "' bone binding failed";
                    effects.put(pe.id(), disableEffect(pe, reason));
                    cascadeDisableDependents(pe.id(), reason, sockets, effects, diagnostics, modelFile);
                }
            }
        }

        // Bind all non-prop effects and morph conditions for props.
        Map<Integer, List<String>> ownerMaterialGroups = new LinkedHashMap<>();
        for (EffectDef rawDef : manifest.effects()) {
            if (rawDef instanceof PropEffect) {
                BoundEffect current = effects.get(rawDef.id());
                if (current != null && current.status() == BindingStatus.BOUND) {
                    int morphIdx = bindWhenMorph(modelFile, current.def(), catalog, diagnostics);
                    if (current.def().when() instanceof MorphWhen && morphIdx < 0) {
                        String reason = "Morph binding failed";
                        effects.put(rawDef.id(), disableEffect(current.def(), reason));
                        cascadeDisableDependents(rawDef.id(), reason, sockets, effects, diagnostics, modelFile);
                    } else {
                        effects.put(rawDef.id(),
                                new BoundEffect(current.def(), BindingStatus.BOUND, morphIdx, null, null));
                    }
                }
                continue;
            }

            String pending = gate.pendingReason(rawDef);
            if (pending != null) {
                diagnostics.add(VfxDiagnostic.info(modelFile, rawDef.id(), "$.effects." + rawDef.id(),
                        VfxDiagnostic.Code.FEATURE_PENDING, pending, "Disable effect until feature phase lands"));
                effects.put(rawDef.id(), disableEffect(rawDef, pending));
                continue;
            }

            int morphIdx = bindWhenMorph(modelFile, rawDef, catalog, diagnostics);
            if (rawDef.when() instanceof MorphWhen && morphIdx < 0) {
                effects.put(rawDef.id(), disableEffect(rawDef, "Morph binding failed"));
                continue;
            }

            if (rawDef instanceof MaterialOverrideEffect mo) {
                mo = verifyMaterialAssets(modelFile, mo, assetVerifier, diagnostics);
                if (mo == null) {
                    effects.put(rawDef.id(), disableEffect(rawDef, "No valid material channels remain"));
                } else {
                    String targetModel = mo.target().model();
                    if (VfxLimits.OWNER_MODEL_ID.equals(targetModel)) {
                        BoundMaterialTarget target = bindMaterialTarget(
                                modelFile, mo.id(), mo.target(), catalog, diagnostics);
                        if (target.status() == BindingStatus.BOUND) {
                            effects.put(mo.id(), new BoundEffect(mo, BindingStatus.BOUND, morphIdx, target, null));
                            ownerMaterialGroups.computeIfAbsent(target.materialIndex(), k -> new ArrayList<>())
                                    .add(mo.id());
                        } else {
                            effects.put(mo.id(), new BoundEffect(mo, BindingStatus.DISABLED, morphIdx, target,
                                    "Owner material binding failed"));
                        }
                    } else {
                        BoundEffect prop = effects.get(targetModel);
                        if (prop == null || !(prop.def() instanceof PropEffect)
                                || prop.status() != BindingStatus.BOUND) {
                            String reason = "Target prop '" + targetModel + "' is missing or disabled";
                            diagnostics.add(VfxDiagnostic.warn(modelFile, mo.id(),
                                    "$.effects." + mo.id() + ".target.model",
                                    VfxDiagnostic.Code.TARGET_UNVERIFIED, reason, "Disable material override"));
                            effects.put(mo.id(), disableEffect(mo, reason));
                        } else {
                            BoundMaterialTarget deferred = new BoundMaterialTarget(
                                    mo.target(), BindingStatus.PENDING_SUBMODEL, -1);
                            effects.put(mo.id(),
                                    new BoundEffect(mo, BindingStatus.PENDING_SUBMODEL, morphIdx, deferred, null));
                        }
                    }
                }
            } else if (rawDef instanceof ParticleEmitterEffect pe) {
                if (assetVerifier != null && !verifyParticleAssets(modelFile, pe, assetVerifier, diagnostics)) {
                    effects.put(pe.id(), disableEffect(pe, "Particle asset verification failed"));
                } else {
                    BoundSocket socket = sockets.get(pe.socket());
                    if (socket == null || socket.status() == BindingStatus.DISABLED) {
                        String reason = "Particle socket '" + pe.socket() + "' is missing or disabled";
                        diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(),
                                "$.effects." + pe.id() + ".socket",
                                VfxDiagnostic.Code.MISSING_BONE, reason, "Disable particle emitter"));
                        effects.put(pe.id(), disableEffect(pe, reason));
                    } else if (socket.status() == BindingStatus.PENDING_SUBMODEL) {
                        effects.put(pe.id(),
                                new BoundEffect(pe, BindingStatus.PENDING_SUBMODEL, morphIdx, null, null));
                    } else {
                        effects.put(pe.id(), new BoundEffect(pe, BindingStatus.BOUND, morphIdx, null, null));
                    }
                }
            } else if (rawDef instanceof RibbonTrailEffect rt) {
                boolean ribbonAssetOk = true;
                if (assetVerifier != null) {
                    VfxAssetResolver.AssetResult tex = assetVerifier.verify(
                            rt.texture(), VfxAssetResolver.PNG_EXTENSION, VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
                    if (!(tex instanceof VfxAssetResolver.AssetResult.Resolved)) {
                        diagnostics.add(VfxDiagnostic.warn(modelFile, rt.id(),
                                "$.effects." + rt.id() + ".texture",
                                resultCode(tex), resultReason(tex), "Disable ribbon trail"));
                        effects.put(rt.id(), disableEffect(rt, resultReason(tex)));
                        ribbonAssetOk = false;
                    }
                }
                if (ribbonAssetOk) {
                    BoundSocket sStart = sockets.get(rt.socketStart());
                    BoundSocket sEnd = sockets.get(rt.socketEnd());
                    if (sStart == null || sEnd == null
                            || sStart.status() == BindingStatus.DISABLED
                            || sEnd.status() == BindingStatus.DISABLED) {
                        String reason = "Trail sockets are missing or disabled";
                        diagnostics.add(VfxDiagnostic.warn(modelFile, rt.id(),
                                "$.effects." + rt.id() + ".socket_start",
                                VfxDiagnostic.Code.MISSING_BONE, reason, "Disable ribbon trail"));
                        effects.put(rt.id(), disableEffect(rt, reason));
                    } else if (!sStart.def().model().equals(sEnd.def().model())) {
                        String reason = "Trail socket_start ('" + sStart.def().model()
                                + "') and socket_end ('" + sEnd.def().model()
                                + "') must belong to the same model";
                        diagnostics.add(VfxDiagnostic.warn(modelFile, rt.id(),
                                "$.effects." + rt.id() + ".socket_end",
                                VfxDiagnostic.Code.BAD_SCHEMA, reason, "Disable ribbon trail"));
                        effects.put(rt.id(), disableEffect(rt, reason));
                    } else if (sStart.status() == BindingStatus.PENDING_SUBMODEL
                            || sEnd.status() == BindingStatus.PENDING_SUBMODEL) {
                        effects.put(rt.id(),
                                new BoundEffect(rt, BindingStatus.PENDING_SUBMODEL, morphIdx, null, null));
                    } else {
                        effects.put(rt.id(), new BoundEffect(rt, BindingStatus.BOUND, morphIdx, null, null));
                    }
                }
            }
            // PropEffect is handled above.
        }

        enforceMaterialCaps(modelFile, VfxLimits.OWNER_MODEL_ID, ownerMaterialGroups, effects, diagnostics);

        BoundPlan plan = new BoundPlan(manifest, sockets, effects, diagnostics);
        for (Map.Entry<Integer, List<String>> e : ownerMaterialGroups.entrySet()) {
            List<String> surviving = new ArrayList<>();
            for (String id : e.getValue()) {
                BoundEffect be = effects.get(id);
                if (be != null && be.status() == BindingStatus.BOUND) {
                    surviving.add(id);
                }
            }
            if (!surviving.isEmpty()) {
                plan.materialEffectsByOwnerMaterial.put(VfxLimits.OWNER_MODEL_ID + ":" + e.getKey(), surviving);
            }
        }
        return plan;
    }

    private static BoundSocket bindSocketBone(String modelFile, SocketDef def, VfxModelCatalog catalog,
                                              VfxDiagnostic.Collector diagnostics) {
        List<Integer> matches = catalog.findBoneIndices(def.bone());
        if (matches.isEmpty()) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, def.id(), "$.sockets." + def.id() + ".bone",
                    VfxDiagnostic.Code.MISSING_BONE,
                    "Bone '" + def.bone() + "' not found on model '" + def.model() + "'",
                    "Disable socket and dependent effects (no fallback to wrist/origin)"));
            return new BoundSocket(def, BindingStatus.DISABLED, -1);
        }
        if (matches.size() > 1) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, def.id(), "$.sockets." + def.id() + ".bone",
                    VfxDiagnostic.Code.MISSING_BONE,
                    "Bone '" + def.bone() + "' is ambiguous (" + matches.size() + " matches) on model '"
                            + def.model() + "'",
                    "Disable socket and dependent effects"));
            return new BoundSocket(def, BindingStatus.DISABLED, -1);
        }
        return new BoundSocket(def, BindingStatus.BOUND, matches.get(0));
    }

    private static int bindWhenMorph(String modelFile, EffectDef def, VfxModelCatalog catalog,
                                     VfxDiagnostic.Collector diagnostics) {
        if (!(def.when() instanceof MorphWhen mw)) {
            return -1;
        }
        List<Integer> matches = catalog.findMorphIndices(mw.morph());
        if (matches.isEmpty()) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, def.id(), "$.effects." + def.id() + ".when.morph",
                    VfxDiagnostic.Code.MORPH_UNAVAILABLE,
                    "Morph '" + mw.morph() + "' not found on owner model",
                    "Disable effect"));
            return -1;
        }
        if (matches.size() > 1) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, def.id(), "$.effects." + def.id() + ".when.morph",
                    VfxDiagnostic.Code.MORPH_UNAVAILABLE,
                    "Morph '" + mw.morph() + "' is ambiguous (" + matches.size() + " matches) on owner model",
                    "Disable effect"));
            return -1;
        }
        return matches.get(0);
    }

    private static BoundMaterialTarget bindMaterialTarget(String modelFile, String effectId, MaterialTarget target,
                                                          VfxModelCatalog catalog,
                                                          VfxDiagnostic.Collector diagnostics) {
        if (target.index() != null) {
            int idx = target.index();
            if (idx < 0 || idx >= catalog.materials().size()) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, effectId,
                        "$.effects." + effectId + ".target.index",
                        VfxDiagnostic.Code.AMBIGUOUS_MATERIAL,
                        "Material index " + idx + " out of bounds (count=" + catalog.materials().size() + ")",
                        "Disable material override"));
                return new BoundMaterialTarget(target, BindingStatus.DISABLED, -1);
            }
            String actualName = catalog.materials().get(idx);
            if (!target.name().equals(actualName)) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, effectId,
                        "$.effects." + effectId + ".target",
                        VfxDiagnostic.Code.AMBIGUOUS_MATERIAL,
                        "Material index " + idx + " name mismatch: expected '" + target.name()
                                + "', found '" + actualName + "'",
                        "Disable material override"));
                return new BoundMaterialTarget(target, BindingStatus.DISABLED, -1);
            }
            return new BoundMaterialTarget(target, BindingStatus.BOUND, idx);
        }

        List<Integer> matches = catalog.findMaterialIndices(target.name());
        if (matches.size() != 1) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, effectId,
                    "$.effects." + effectId + ".target.name",
                    VfxDiagnostic.Code.AMBIGUOUS_MATERIAL,
                    "Material '" + target.name() + "' has " + matches.size()
                            + " matches (expected exactly 1 when index is omitted)",
                    "Disable material override"));
            return new BoundMaterialTarget(target, BindingStatus.DISABLED, -1);
        }
        return new BoundMaterialTarget(target, BindingStatus.BOUND, matches.get(0));
    }

    private static MaterialOverrideEffect verifyMaterialAssets(String modelFile, MaterialOverrideEffect mo,
                                                               AssetVerifier verifier,
                                                               VfxDiagnostic.Collector diagnostics) {
        if (verifier == null) {
            return mo;
        }
        MaterialOverrideEffect current = mo;
        if (current.emission() != null && current.emission().mask() != null) {
            VfxAssetResolver.AssetResult maskRes = verifier.verify(
                    current.emission().mask(), VfxAssetResolver.PNG_EXTENSION, VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
            if (!(maskRes instanceof VfxAssetResolver.AssetResult.Resolved)) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, mo.id(),
                        "$.effects." + mo.id() + ".emission.mask",
                        resultCode(maskRes), resultReason(maskRes),
                        "Disable emission channel (never light entire surface without mask)"));
                current = current.withoutEmission();
            }
        }
        if (current.dissolve() != null) {
            VfxAssetResolver.AssetResult noiseRes = verifier.verify(
                    current.dissolve().texture(), VfxAssetResolver.PNG_EXTENSION, VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
            if (!(noiseRes instanceof VfxAssetResolver.AssetResult.Resolved)) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, mo.id(),
                        "$.effects." + mo.id() + ".dissolve.texture",
                        resultCode(noiseRes), resultReason(noiseRes),
                        "Disable dissolve channel"));
                current = current.withoutDissolve();
            }
        }
        return current.hasAnyChannel() ? current : null;
    }

    private static boolean verifyParticleAssets(String modelFile, ParticleEmitterEffect pe,
                                                AssetVerifier verifier,
                                                VfxDiagnostic.Collector diagnostics) {
        if (pe.isBedrock()) {
            VfxAssetResolver.AssetResult res = verifier.verify(
                    pe.bedrockPath(), VfxAssetResolver.PARTICLE_JSON_EXTENSION, VfxLimits.MAX_PARTICLE_FILE_BYTES);
            if (!(res instanceof VfxAssetResolver.AssetResult.Resolved)) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".bedrock",
                        resultCode(res), resultReason(res), "Disable particle emitter"));
                return false;
            }
            return true;
        }
        VfxAssetResolver.AssetResult res = verifier.verify(
                pe.emitter().texture(), VfxAssetResolver.PNG_EXTENSION, VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
        if (!(res instanceof VfxAssetResolver.AssetResult.Resolved)) {
            diagnostics.add(VfxDiagnostic.warn(modelFile, pe.id(), "$.effects." + pe.id() + ".emitter.texture",
                    resultCode(res), resultReason(res), "Disable particle emitter"));
            return false;
        }
        return true;
    }

    private static void enforceMaterialCaps(String modelFile, String targetModel,
                                            Map<Integer, List<String>> materialGroups,
                                            Map<String, BoundEffect> effects,
                                            VfxDiagnostic.Collector diagnostics) {
        for (Map.Entry<Integer, List<String>> entry : materialGroups.entrySet()) {
            int materialIndex = entry.getKey();
            int acceptedCount = 0;
            boolean hasDissolve = false;
            Set<String> emissionMasks = new LinkedHashSet<>();

            for (String effectId : entry.getValue()) {
                BoundEffect be = effects.get(effectId);
                if (be == null || be.status() != BindingStatus.BOUND
                        || !(be.def() instanceof MaterialOverrideEffect mo)) {
                    continue;
                }

                // Cap: max 4 material_override effects per material.
                if (acceptedCount >= VfxLimits.MAX_MATERIAL_OVERRIDES_PER_MATERIAL) {
                    String reason = "Material " + targetModel + "[" + materialIndex
                            + "] exceeds cap of " + VfxLimits.MAX_MATERIAL_OVERRIDES_PER_MATERIAL + " overrides";
                    diagnostics.add(VfxDiagnostic.warn(modelFile, effectId, "$.effects." + effectId + ".target",
                            VfxDiagnostic.Code.BUDGET_CLAMPED, reason, "Isolate excess material override"));
                    effects.put(effectId, disableEffect(mo, reason));
                    continue;
                }

                MaterialOverrideEffect adjusted = mo;

                // Dissolve conflict: keep first declared dissolve, drop subsequent dissolve definitions.
                if (adjusted.dissolve() != null) {
                    if (hasDissolve) {
                        diagnostics.add(VfxDiagnostic.warn(modelFile, effectId,
                                "$.effects." + effectId + ".dissolve",
                                VfxDiagnostic.Code.AMBIGUOUS_MATERIAL,
                                "Duplicate dissolve override on material " + targetModel + "[" + materialIndex
                                        + "]; first declared wins",
                                "Disable conflicting dissolve channel"));
                        adjusted = adjusted.withoutDissolve();
                        if (!adjusted.hasAnyChannel()) {
                            effects.put(effectId, disableEffect(mo, "Conflicting dissolve override"));
                            continue;
                        }
                    } else {
                        hasDissolve = true;
                    }
                }

                // Cap: max 2 distinct emission masks per material.
                if (adjusted.emission() != null && adjusted.emission().mask() != null) {
                    String mask = adjusted.emission().mask();
                    if (!emissionMasks.contains(mask)
                            && emissionMasks.size() >= VfxLimits.MAX_DISTINCT_EMISSION_MASKS_PER_MATERIAL) {
                        String reason = "Material " + targetModel + "[" + materialIndex
                                + "] exceeds cap of " + VfxLimits.MAX_DISTINCT_EMISSION_MASKS_PER_MATERIAL
                                + " distinct emission masks";
                        diagnostics.add(VfxDiagnostic.warn(modelFile, effectId,
                                "$.effects." + effectId + ".emission.mask",
                                VfxDiagnostic.Code.BUDGET_CLAMPED, reason,
                                "Disable excess emission channel"));
                        adjusted = adjusted.withoutEmission();
                        if (!adjusted.hasAnyChannel()) {
                            effects.put(effectId, disableEffect(mo, reason));
                            continue;
                        }
                    } else {
                        emissionMasks.add(mask);
                    }
                }

                effects.put(effectId, new BoundEffect(adjusted, BindingStatus.BOUND, be.morphIndex(),
                        be.materialTarget(), null));
                acceptedCount++;
            }
        }
    }

    private static void cascadeDisableDependents(String propId, String reason,
                                                 Map<String, BoundSocket> sockets,
                                                 Map<String, BoundEffect> effects,
                                                 VfxDiagnostic.Collector diagnostics,
                                                 String modelFile) {
        Set<String> disabledSockets = new HashSet<>();
        for (Map.Entry<String, BoundSocket> entry : new ArrayList<>(sockets.entrySet())) {
            BoundSocket bs = entry.getValue();
            if (propId.equals(bs.def().model())) {
                sockets.put(entry.getKey(), new BoundSocket(bs.def(), BindingStatus.DISABLED, -1));
                disabledSockets.add(entry.getKey());
            }
        }
        for (Map.Entry<String, BoundEffect> entry : new ArrayList<>(effects.entrySet())) {
            BoundEffect be = entry.getValue();
            if (be.status() == BindingStatus.DISABLED) {
                continue;
            }
            EffectDef def = be.def();
            boolean dependsOnProp;
            if (def instanceof MaterialOverrideEffect mo) {
                dependsOnProp = propId.equals(mo.target().model());
            } else if (def instanceof ParticleEmitterEffect pe) {
                dependsOnProp = disabledSockets.contains(pe.socket());
            } else if (def instanceof RibbonTrailEffect rt) {
                dependsOnProp = disabledSockets.contains(rt.socketStart()) || disabledSockets.contains(rt.socketEnd());
            } else {
                dependsOnProp = false;
            }
            if (dependsOnProp) {
                diagnostics.add(VfxDiagnostic.warn(modelFile, def.id(), "$.effects." + def.id(),
                        VfxDiagnostic.Code.TARGET_UNVERIFIED,
                        "Dependency prop '" + propId + "' disabled: " + reason,
                        "Disable dependent effect"));
                effects.put(entry.getKey(), disableEffect(def, "Dependency prop disabled"));
            }
        }
    }

    private static BoundEffect disableEffect(EffectDef def, String reason) {
        return new BoundEffect(def, BindingStatus.DISABLED, -1, null, reason);
    }

    private static VfxDiagnostic.Code resultCode(VfxAssetResolver.AssetResult result) {
        if (result instanceof VfxAssetResolver.AssetResult.Missing m) {
            return m.code();
        }
        if (result instanceof VfxAssetResolver.AssetResult.Rejected r) {
            return r.code();
        }
        return VfxDiagnostic.Code.BAD_SCHEMA;
    }

    private static String resultReason(VfxAssetResolver.AssetResult result) {
        if (result instanceof VfxAssetResolver.AssetResult.Missing m) {
            return m.reason();
        }
        if (result instanceof VfxAssetResolver.AssetResult.Rejected r) {
            return r.reason();
        }
        return "";
    }
}
