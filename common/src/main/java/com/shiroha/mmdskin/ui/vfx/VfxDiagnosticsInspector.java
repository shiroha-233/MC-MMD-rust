package com.shiroha.mmdskin.ui.vfx;

import com.shiroha.mmdskin.vfx.VfxAssetResolver;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxFeatureGate;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxManifestLoader;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java inspection of the manifest and resources selected for one model folder.
 * Never falls back from a broken specific manifest to the shared {@code vfx.json}.
 */
public final class VfxDiagnosticsInspector {
    private VfxDiagnosticsInspector() { }

    public static VfxModelDiagnostics inspect(Path packageRoot,
                                              String modelName,
                                              String selectedPmxFile,
                                              VfxModelCatalog ownerCatalog,
                                              boolean catalogAvailable,
                                              VfxModelDiagnostics.UserPolicy policy,
                                              boolean modelEnabledForLocal,
                                              boolean modelEnabledForRemote,
                                              VfxFeatureGate featureGate) {
        VfxModelCatalog catalog = ownerCatalog == null ? VfxModelCatalog.empty() : ownerCatalog;
        VfxModelDiagnostics.UserPolicy safePolicy = policy == null
                ? VfxModelDiagnostics.UserPolicy.of(true, true, VfxLimits.MAX_PARTICLES_PER_OWNER,
                        VfxLimits.MAX_TRAILS_PER_OWNER)
                : policy;
        String safeModel = modelName == null ? "" : modelName;
        String safePmx = selectedPmxFile == null ? "" : selectedPmxFile;
        int bones = catalog.bones().size();
        int materials = catalog.materials().size();
        int morphs = catalog.morphs().size();
        String rootText = packageRoot == null ? "" : packageRoot.toString();

        if (packageRoot == null) {
            List<VfxDiagnostic> missingRoot = List.of(VfxDiagnostic.error(safePmx, "", "$",
                    VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, "Model package folder could not be resolved",
                    "VFX disabled for this model"));
            return new VfxModelDiagnostics(safeModel, safePmx, rootText, VfxModelDiagnostics.Status.MISSING_ROOT,
                    "", false, modelEnabledForLocal, modelEnabledForRemote,
                    safePolicy.particleLimit(), safePolicy.trailLimit(), bones, materials, morphs, catalogAvailable,
                    List.of(), List.of(), List.of(), groupDiagnostics(missingRoot), 0);
        }

        VfxManifest.LoadResult loadResult = VfxManifestLoader.loadForModel(packageRoot, safePmx);
        VfxAssetResolver.DiscoveryResult discovery = VfxAssetResolver.discoverManifest(packageRoot, safePmx);
        boolean specific = discovery instanceof VfxAssetResolver.DiscoveryResult.Found found && found.specific();

        if (loadResult instanceof VfxManifest.LoadResult.Absent) {
            return new VfxModelDiagnostics(safeModel, safePmx, rootText, VfxModelDiagnostics.Status.ABSENT,
                    "", false, modelEnabledForLocal, modelEnabledForRemote,
                    safePolicy.particleLimit(), safePolicy.trailLimit(), bones, materials, morphs, catalogAvailable,
                    List.of(), List.of(), List.of(), List.of(), 0);
        }

        if (loadResult instanceof VfxManifest.LoadResult.Rejected rejected) {
            List<VfxDiagnostic> diags = new ArrayList<>(rejected.diagnostics());
            List<VfxModelDiagnostics.DiagnosticEntry> grouped = groupDiagnostics(diags);
            int suppressed = countSuppressed(diags, grouped);
            return new VfxModelDiagnostics(safeModel, safePmx, rootText, VfxModelDiagnostics.Status.REJECTED,
                    rejected.manifestFile(), specific, modelEnabledForLocal, modelEnabledForRemote,
                    safePolicy.particleLimit(), safePolicy.trailLimit(), bones, materials, morphs, catalogAvailable,
                    List.of(), List.of(), List.of(), grouped, suppressed);
        }

        VfxManifest.LoadResult.Valid valid = (VfxManifest.LoadResult.Valid) loadResult;
        VfxManifest manifest = valid.manifest();
        VfxPlanBinder.AssetVerifier verifier = VfxPlanBinder.AssetVerifier.forPackageRoot(packageRoot);
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bind(
                manifest,
                catalog,
                verifier,
                featureGate != null ? featureGate : VfxFeatureGate.PHASE_2,
                valid.diagnostics());
        VfxDiagnostic.Collector extraDiagnostics = new VfxDiagnostic.Collector();
        extraDiagnostics.addAll(plan.diagnostics());
        checkExternalParticleBudget(manifest, extraDiagnostics);

        List<VfxModelDiagnostics.SocketEntry> socketEntries = new ArrayList<>();
        for (Map.Entry<String, VfxPlanBinder.BoundSocket> entry : plan.sockets().entrySet()) {
            VfxPlanBinder.BoundSocket bound = entry.getValue();
            VfxManifest.SocketDef def = bound.def();
            int boneIndex = VfxLimits.OWNER_MODEL_ID.equals(def.model()) ? bound.boneIndex() : -1;
            List<Integer> candidates = VfxLimits.OWNER_MODEL_ID.equals(def.model())
                    ? catalog.findBoneIndices(def.bone()) : List.of();
            socketEntries.add(new VfxModelDiagnostics.SocketEntry(
                    def.id(), def.model(), def.bone(), boneIndex, bound.status().name(), candidates));
        }

        List<VfxModelDiagnostics.EffectEntry> effectEntries = new ArrayList<>();
        List<VfxModelDiagnostics.AssetEntry> assetEntries = new ArrayList<>();
        Set<String> seenAssets = new LinkedHashSet<>();

        for (VfxManifest.EffectDef effect : manifest.effects()) {
            VfxPlanBinder.BoundEffect bound = plan.effect(effect.id());
            String effectiveStatus = bound.status().name();
            String detail = bound.disabledReason() == null ? "" : bound.disabledReason();
            if (bound.status() == VfxPlanBinder.BindingStatus.PENDING_SUBMODEL) {
                detail = appendDetail(detail, "Waiting for referenced prop model");
            }
            if (bound.status() != VfxPlanBinder.BindingStatus.DISABLED) {
                if ((effect instanceof VfxManifest.ParticleEmitterEffect && safePolicy.particleLimit() == 0)
                        || (effect instanceof VfxManifest.RibbonTrailEffect && safePolicy.trailLimit() == 0)) {
                    effectiveStatus = "BUDGET_ZERO";
                    detail = appendDetail(detail, "Disabled by user budget limit (0)");
                    extraDiagnostics.add(VfxDiagnostic.info(manifest.modelFile(), effect.id(),
                            "$.effects." + effect.id(), VfxDiagnostic.Code.BUDGET_CLAMPED,
                            "Effect limited to 0 by user budget", "Skip spawning for this user"));
                } else if (!modelEnabledForLocal && !modelEnabledForRemote) {
                    effectiveStatus = "USER_DISABLED";
                    detail = appendDetail(detail, "Disabled by user VFX settings");
                }
            }

            Integer materialIndex = bound.materialTarget() != null
                    ? Integer.valueOf(bound.materialTarget().materialIndex()) : null;
            String materialName = effect instanceof VfxManifest.MaterialOverrideEffect mo
                    ? mo.target().name() : null;
            effectEntries.add(new VfxModelDiagnostics.EffectEntry(
                    effect.id(), effect.typeName(), describeWhen(effect.when()),
                    bound.status(), effectiveStatus, bound.morphIndex(), materialIndex, materialName, detail));

            collectAssets(effect, packageRoot, assetEntries, seenAssets, extraDiagnostics);
        }

        List<VfxDiagnostic> allDiagnostics = extraDiagnostics.snapshot();
        List<VfxModelDiagnostics.DiagnosticEntry> grouped = groupDiagnostics(allDiagnostics);
        return new VfxModelDiagnostics(safeModel, safePmx, rootText, VfxModelDiagnostics.Status.VALID,
                manifest.manifestFile(), specific, modelEnabledForLocal, modelEnabledForRemote,
                safePolicy.particleLimit(), safePolicy.trailLimit(), bones, materials, morphs, catalogAvailable,
                List.copyOf(socketEntries), List.copyOf(effectEntries), List.copyOf(assetEntries),
                grouped, countSuppressed(allDiagnostics, grouped));
    }

    public static String describeWhen(VfxManifest.WhenDef when) {
        if (when instanceof VfxManifest.StateWhen sw) {
            return "state:" + sw.state().wire();
        }
        if (when instanceof VfxManifest.EventWhen ew) {
            return "event:" + ew.event().wire() + " (" + ew.duration() + "s)";
        }
        if (when instanceof VfxManifest.MorphWhen mw) {
            return "morph:" + mw.morph() + " (" + mw.source().wire() + ", on=" + mw.on() + ")";
        }
        return "unknown";
    }

    private static void collectAssets(VfxManifest.EffectDef effect,
                                      Path packageRoot,
                                      List<VfxModelDiagnostics.AssetEntry> out,
                                      Set<String> seen,
                                      VfxDiagnostic.Collector diagnostics) {
        if (effect instanceof VfxManifest.PropEffect pe) {
            addAsset(effect.id(), "prop_pmx", pe.asset(), packageRoot, VfxAssetResolver.PMX_EXTENSION,
                    VfxLimits.MAX_PMX_BYTES, false, out, seen, diagnostics);
            if (pe.animation() != null) {
                addAsset(effect.id(), "prop_vmd", pe.animation().file(), packageRoot, VfxAssetResolver.VMD_EXTENSION,
                        VfxLimits.MAX_VMD_BYTES, true, out, seen, diagnostics);
            }
        } else if (effect instanceof VfxManifest.MaterialOverrideEffect mo) {
            if (mo.emission() != null && mo.emission().mask() != null && !mo.emission().mask().isEmpty()) {
                addAsset(effect.id(), "emission_mask", mo.emission().mask(), packageRoot, ".png",
                        VfxLimits.MAX_PMX_BYTES, true, out, seen, diagnostics);
            }
            if (mo.dissolve() != null && mo.dissolve().texture() != null && !mo.dissolve().texture().isEmpty()) {
                addAsset(effect.id(), "dissolve_texture", mo.dissolve().texture(), packageRoot, ".png",
                        VfxLimits.MAX_PMX_BYTES, true, out, seen, diagnostics);
            }
        } else if (effect instanceof VfxManifest.ParticleEmitterEffect pe) {
            String texture = pe.isBedrock() ? null : pe.emitter().texture();
            if (texture != null) {
                addAsset(effect.id(), "particle_texture", texture, packageRoot, ".png",
                        VfxLimits.MAX_PMX_BYTES, false, out, seen, diagnostics);
            }
            if (pe.isBedrock()) {
                addAsset(effect.id(), "bedrock_particle", pe.bedrockPath(), packageRoot,
                        VfxAssetResolver.PARTICLE_JSON_EXTENSION, VfxLimits.MAX_PARTICLE_FILE_BYTES, false,
                        out, seen, diagnostics);
            }
        } else if (effect instanceof VfxManifest.RibbonTrailEffect rt) {
            addAsset(effect.id(), "trail_texture", rt.texture(), packageRoot, ".png",
                    VfxLimits.MAX_PMX_BYTES, false, out, seen, diagnostics);
        }
    }

    private static void addAsset(String effectId,
                                 String role,
                                 String relativePath,
                                 Path packageRoot,
                                 String extension,
                                 long maxBytes,
                                 boolean optionalDegradable,
                                 List<VfxModelDiagnostics.AssetEntry> out,
                                 Set<String> seen,
                                 VfxDiagnostic.Collector diagnostics) {
        String key = role + "|" + relativePath;
        if (!seen.add(key)) return;
        VfxAssetResolver.AssetResult result = VfxAssetResolver.resolveAsset(packageRoot, relativePath, extension, maxBytes);
        if (result instanceof VfxAssetResolver.AssetResult.Resolved resolved) {
            out.add(new VfxModelDiagnostics.AssetEntry(effectId, role, resolved.normalizedRelativePath(),
                    VfxModelDiagnostics.AssetEntry.Status.OK, resolved.sizeBytes(), ""));
        } else if (result instanceof VfxAssetResolver.AssetResult.Missing missing) {
            out.add(new VfxModelDiagnostics.AssetEntry(effectId, role, relativePath,
                    VfxModelDiagnostics.AssetEntry.Status.MISSING, 0L, missing.reason()));
            diagnostics.add(VfxDiagnostic.warn("", effectId, "$.assets." + role, missing.code(),
                    missing.reason(), optionalDegradable ? "Optional asset degraded" : "Disable referencing effect"));
        } else if (result instanceof VfxAssetResolver.AssetResult.Rejected rejected) {
            out.add(new VfxModelDiagnostics.AssetEntry(effectId, role, relativePath,
                    VfxModelDiagnostics.AssetEntry.Status.REJECTED, 0L, rejected.reason()));
            diagnostics.add(VfxDiagnostic.warn("", effectId, "$.assets." + role, rejected.code(),
                    rejected.reason(), optionalDegradable ? "Optional asset rejected" : "Disable referencing effect"));
        }
    }

    private static void checkExternalParticleBudget(VfxManifest manifest, VfxDiagnostic.Collector diagnostics) {
        Set<String> paths = new LinkedHashSet<>();
        for (VfxManifest.EffectDef effect : manifest.effects()) {
            if (effect instanceof VfxManifest.ParticleEmitterEffect pe && pe.isBedrock()) {
                paths.add(pe.bedrockPath());
            }
        }
        if (paths.size() > VfxLimits.MAX_EXTERNAL_PARTICLE_FILES) {
            diagnostics.add(VfxDiagnostic.warn(manifest.modelFile(), "", "$.effects",
                    VfxDiagnostic.Code.BUDGET_CLAMPED,
                    "External particle file count " + paths.size() + " exceeds limit "
                            + VfxLimits.MAX_EXTERNAL_PARTICLE_FILES,
                    "Excess emitters rejected by loader or budget"));
        }
    }

    private static List<VfxModelDiagnostics.DiagnosticEntry> groupDiagnostics(List<VfxDiagnostic> diagnostics) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        Map<String, VfxDiagnostic> first = new LinkedHashMap<>();
        for (VfxDiagnostic diagnostic : diagnostics) {
            String key = diagnosticKey(diagnostic);
            first.putIfAbsent(key, diagnostic);
            counts.merge(key, 1, Integer::sum);
        }
        List<VfxModelDiagnostics.DiagnosticEntry> grouped = new ArrayList<>();
        for (Map.Entry<String, VfxDiagnostic> entry : first.entrySet()) {
            grouped.add(new VfxModelDiagnostics.DiagnosticEntry(entry.getValue(), counts.get(entry.getKey())));
        }
        return List.copyOf(grouped);
    }

    private static int countSuppressed(List<VfxDiagnostic> raw, List<VfxModelDiagnostics.DiagnosticEntry> grouped) {
        int shown = 0;
        for (VfxModelDiagnostics.DiagnosticEntry entry : grouped) shown += entry.count();
        return Math.max(0, raw.size() - shown);
    }

    private static String diagnosticKey(VfxDiagnostic d) {
        return d.modelFile() + '\0' + d.effectId() + '\0' + d.fieldPath() + '\0' + d.code().name();
    }

    private static String appendDetail(String existing, String addition) {
        return existing == null || existing.isEmpty() ? addition : existing + "; " + addition;
    }
}
