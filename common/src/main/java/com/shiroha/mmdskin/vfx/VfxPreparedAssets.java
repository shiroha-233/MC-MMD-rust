package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.VfxAssetResolver.AssetResult;
import com.shiroha.mmdskin.vfx.VfxManifest.*;
import com.shiroha.mmdskin.vfx.bedrock.BedrockParticleImporter;

import java.nio.file.Path;
import java.util.*;

import static com.shiroha.mmdskin.vfx.VfxAssetResolver.*;
import static com.shiroha.mmdskin.vfx.VfxLimits.*;

/** Immutable after publication. All external JSON parsing and first-pass asset checks run on the model loader. */
public final class VfxPreparedAssets implements VfxPlanBinder.AssetVerifier {
    private record Request(String path, String extension, long maxBytes) { }
    private final Map<Request, AssetResult> checked = new HashMap<>();
    private final Map<String, BedrockParticleImporter.Result> particles = new HashMap<>();

    private VfxPreparedAssets() { }

    static LoadResult.Valid prepare(Path root, LoadResult.Valid valid) {
        var assets = new VfxPreparedAssets();
        var diagnostics = new ArrayList<>(valid.diagnostics());
        for (EffectDef def : valid.manifest().effects()) {
            if (def instanceof PropEffect prop) {
                assets.check(root, prop.asset(), PMX_EXTENSION, MAX_PMX_BYTES);
                if (prop.animation() != null) assets.check(root, prop.animation().file(), VMD_EXTENSION, MAX_VMD_BYTES);
            } else if (def instanceof MaterialOverrideEffect material) {
                if (material.emission() != null) assets.texture(root, material.emission().mask());
                if (material.dissolve() != null) assets.texture(root, material.dissolve().texture());
            } else if (def instanceof RibbonTrailEffect ribbon) {
                assets.texture(root, ribbon.texture());
            } else if (def instanceof ParticleEmitterEffect emitter) {
                if (!emitter.isBedrock()) assets.texture(root, emitter.emitter().texture());
                else assets.compile(root, emitter, valid.manifest().modelFile(), diagnostics);
            }
        }
        return new LoadResult.Valid(valid.manifest(), diagnostics, assets);
    }

    private AssetResult check(Path root, String path, String extension, long maxBytes) {
        return checked.computeIfAbsent(new Request(path, extension, maxBytes),
                key -> resolveAsset(root, path, extension, maxBytes));
    }

    private AssetResult texture(Path root, String name) {
        return check(root, name, PNG_EXTENSION, MAX_GLOBAL_TEXTURE_BYTES);
    }

    private void compile(Path root, ParticleEmitterEffect effect, String model, List<VfxDiagnostic> diagnostics) {
        String path = effect.bedrockPath();
        if (!(check(root, path, PARTICLE_JSON_EXTENSION, MAX_PARTICLE_FILE_BYTES) instanceof AssetResult.Resolved)) return;
        try {
            var result = particles.computeIfAbsent(path, name -> BedrockParticleImporter.importFile(root, name));
            for (var d : result.diagnostics()) {
                diagnostics.add(new VfxDiagnostic(model, effect.id(), path + " " + d.fieldPath(), d.code(),
                        d.severity(), d.reason(), d.degradationAction()));
            }
            if (result.emitter() != null && texture(root, result.emitter().texture()) instanceof AssetResult.Resolved) return;
        } catch (RuntimeException invalid) {
            diagnostics.add(VfxDiagnostic.warn(model, effect.id(), path, VfxDiagnostic.Code.BAD_SCHEMA,
                    invalid.toString(), "Disable particle emitter"));
        }
        checked.put(new Request(path, PARTICLE_JSON_EXTENSION, MAX_PARTICLE_FILE_BYTES),
                new AssetResult.Rejected(path, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT, "Invalid particle definition or texture"));
    }

    public BedrockParticleImporter.Result particle(String path) { return particles.get(path); }

    @Override public AssetResult verify(String relativePath, String extension, long maxBytes) {
        var result = checked.get(new Request(relativePath, extension, maxBytes));
        return result != null ? result : new AssetResult.Rejected(relativePath,
                VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT, "Asset not declared in this generation");
    }
}
