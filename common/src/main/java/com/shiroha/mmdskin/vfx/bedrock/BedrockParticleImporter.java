package com.shiroha.mmdskin.vfx.bedrock;

import com.shiroha.mmdskin.vfx.StrictJsonParser;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonArray;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonBool;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonNumber;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonObject;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonString;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonValue;
import com.shiroha.mmdskin.vfx.VfxAssetResolver;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest.BlendMode;
import com.shiroha.mmdskin.vfx.VfxManifest.EmitterDef;
import com.shiroha.mmdskin.vfx.VfxManifest.ParticleSpace;
import com.shiroha.mmdskin.vfx.VfxManifest.Rgba;
import com.shiroha.mmdskin.vfx.VfxManifest.Vec2;
import com.shiroha.mmdskin.vfx.VfxManifest.Vec3;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Compiles Bedrock {@code format_version = "1.10.0"} particle JSON files into immutable
 * {@link BedrockParticlePlan} objects. Data-only: never touches GL, Minecraft classes, or native handles.
 *
 * <p>Failure boundaries:
 * <ul>
 *   <li>Invalid path / outside actorRoot / &gt;256 KiB / malformed JSON / bad format_version /
 *       missing texture / missing or invalid critical rate, lifetime or size Molang / illegal
 *       local-space combination → unusable plan (isolate whole emitter).</li>
 *   <li>Collision, unknown decorative components, unknown render material, unknown facing mode,
 *       non-critical Molang errors → explicit fallback with one deduplicated warning per field.</li>
 * </ul>
 */
public final class BedrockParticleImporter {
    private static final String ID = "";

    private BedrockParticleImporter() { }

    /**
     * Import result compatible with async asset preparation. Extends {@link BedrockParticlePlan}
     * so it also exposes texturePath(), maxParticles(), warnings(), newEmitterRuntime(), spawn(),
     * and stepParticle() directly. When unusable, {@link #emitter()} returns null.
     */
    public static final class Result extends BedrockParticlePlan {
        private Result(BedrockParticlePlan base) {
            super(base.usable(), base.relativePath(), base.identifier(), base.emitterDef(),
                    base.texturePath(), base.maxParticles(), base.diagnostics(), base.warnings(),
                    base.lifetimeKind(), base.rateKind(), base.activeTime(), base.sleepTime(),
                    base.activeTimeExpression(), base.emitterEndExpression(),
                    base.instantCountExpression(), base.burstMin(), base.burstMax(),
                    base.steadyRate(), base.steadyRateExpression(),
                    base.space(), base.localPosition(), base.localRotation(),
                    base.localVelocityInheritance(), base.velocityInheritanceFactor(),
                    base.shape(), base.speedExpr, base.speedFallback,
                    base.lifetimeExpr, base.expirationExpr, base.lifetimeFallbackMin, base.lifetimeFallbackMax,
                    base.spinExpr, base.spinRateExpr, base.spinAccelExpr,
                    base.accelXExpr, base.accelYExpr, base.accelZExpr, base.dragExpr,
                    base.accelFallbackX, base.accelFallbackY, base.accelFallbackZ, base.dragFallback,
                    base.baseSizeX, base.baseSizeY, base.sizeXExpr, base.sizeYExpr,
                    base.facingCameraMode, base.atlasUv, base.tint, base.scaleWithEmitter);
        }
    }

    private static Result wrap(BedrockParticlePlan p) {
        return p instanceof Result r ? r : new Result(p);
    }

    /**
     * Validates real-path containment and byte budget, parses with strict JSON, and compiles.
     * Never throws checked exceptions; fatal problems yield {@link BedrockParticlePlan#usable()} == false.
     */
    public static Result importFile(Path actorRoot, String relativePath) {
        VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();
        String safeRel = relativePath == null ? "" : relativePath;
        if (actorRoot == null) {
            diagnostics.add(VfxDiagnostic.error(safeRel, ID, "$", VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "actorRoot is null", "Disable Bedrock particle emitter"));
            return wrap(BedrockParticlePlan.rejected(safeRel, diagnostics.snapshot()));
        }
        VfxAssetResolver.PathValidationError syntaxErr =
                VfxAssetResolver.validateManifestRelativePath(safeRel, null);
        if (syntaxErr != null) {
            diagnostics.add(VfxDiagnostic.error(safeRel, ID, "$", syntaxErr.code(), syntaxErr.reason(),
                    "Disable Bedrock particle emitter"));
            return wrap(BedrockParticlePlan.rejected(safeRel, diagnostics.snapshot()));
        }
        Path realRoot;
        try {
            realRoot = actorRoot.toRealPath();
        } catch (IOException e) {
            diagnostics.add(VfxDiagnostic.error(safeRel, ID, "$", VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT,
                    "Cannot resolve actorRoot: " + e.getMessage(), "Disable Bedrock particle emitter"));
            return wrap(BedrockParticlePlan.rejected(safeRel, diagnostics.snapshot()));
        }
        VfxAssetResolver.AssetResult asset = VfxAssetResolver.resolveAsset(
                realRoot, safeRel, null, VfxLimits.MAX_PARTICLE_FILE_BYTES);
        if (!(asset instanceof VfxAssetResolver.AssetResult.Resolved resolved)) {
            VfxDiagnostic.Code code = asset instanceof VfxAssetResolver.AssetResult.Missing m ? m.code()
                    : asset instanceof VfxAssetResolver.AssetResult.Rejected r ? r.code()
                    : VfxDiagnostic.Code.BAD_SCHEMA;
            String reason = asset instanceof VfxAssetResolver.AssetResult.Missing m ? m.reason()
                    : asset instanceof VfxAssetResolver.AssetResult.Rejected r ? r.reason() : "Asset resolution failed";
            diagnostics.add(VfxDiagnostic.error(safeRel, ID, "$", code, reason, "Disable Bedrock particle emitter"));
            return wrap(BedrockParticlePlan.rejected(safeRel, diagnostics.snapshot()));
        }
        byte[] bytes;
        try {
            bytes = VfxAssetResolver.readBoundedUtf8Bytes(realRoot, resolved.realPath(),
                    VfxLimits.MAX_PARTICLE_FILE_BYTES);
        } catch (IOException e) {
            diagnostics.add(VfxDiagnostic.error(safeRel, ID, "$", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Failed to read particle JSON: " + e.getMessage(), "Disable Bedrock particle emitter"));
            return wrap(BedrockParticlePlan.rejected(safeRel, diagnostics.snapshot()));
        }
        return wrap(compileBytesInternal(bytes, safeRel, realRoot, diagnostics));
    }

    /** Compiles already-read bytes for a package-relative path (useful for async loading / tests). */
    public static Result compileBytes(byte[] utf8Bytes, String relativePath) {
        VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();
        return wrap(compileBytesInternal(utf8Bytes, relativePath == null ? "" : relativePath, null, diagnostics));
    }

    private static BedrockParticlePlan compileBytesInternal(byte[] utf8Bytes, String relativePath,
                                                             Path realRoot, VfxDiagnostic.Collector diagnostics) {
        try {
            return compileBytesChecked(utf8Bytes, relativePath, realRoot, diagnostics);
        } catch (Exception e) {
            return rejectRoot(relativePath, diagnostics, "$",
                    "Invalid Bedrock particle definition: " + e.getMessage());
        }
    }

    private static BedrockParticlePlan compileBytesChecked(byte[] utf8Bytes, String relativePath,
                                                           Path realRoot, VfxDiagnostic.Collector diagnostics) {
        JsonValue rootValue;
        try {
            rootValue = StrictJsonParser.parseUtf8(utf8Bytes, VfxLimits.MAX_PARTICLE_FILE_BYTES,
                    VfxLimits.MAX_JSON_DEPTH);
        } catch (StrictJsonParser.ParseException e) {
            diagnostics.add(VfxDiagnostic.error(relativePath, ID, e.fieldPath(), e.code(),
                    e.getMessage(), "Disable Bedrock particle emitter"));
            return BedrockParticlePlan.rejected(relativePath, diagnostics.snapshot());
        }
        if (!(rootValue instanceof JsonObject root)) {
            return rejectRoot(relativePath, diagnostics, "$", "Particle JSON root must be an object");
        }

        JsonValue fv = root.get("format_version");
        String fvText = fv instanceof JsonString s ? s.value() : fv instanceof JsonNumber n ? n.raw() : null;
        if (fvText == null) {
            return rejectRoot(relativePath, diagnostics, "$.format_version", "format_version is required");
        }
        String[] fvParts = fvText.split("\\.");
        if (!fvParts[0].equals("1") || (fvParts.length > 1 && !isDigits(fvParts[1]))) {
            return rejectRoot(relativePath, diagnostics, "$.format_version",
                    "Unsupported Bedrock format_version '" + fvText + "', expected 1.10.0");
        }
        if (!fvText.equals("1.10.0")) {
            warnOnce(diagnostics, relativePath, "$.format_version", VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                    "format_version '" + fvText + "' treated with 1.10.0 subset rules");
        }

        if (!(root.get("particle_effect") instanceof JsonObject effect)) {
            return rejectRoot(relativePath, diagnostics, "$.particle_effect", "particle_effect object is required");
        }
        String identifier = "";
        JsonObject basicRender = null;
        if (effect.get("description") instanceof JsonObject desc) {
            if (desc.get("identifier") instanceof JsonString idStr) {
                identifier = idStr.value();
            }
            if (desc.get("basic_render_parameters") instanceof JsonObject br) {
                basicRender = br;
            }
        }
        if (basicRender == null) {
            return rejectRoot(relativePath, diagnostics, "$.particle_effect.description.basic_render_parameters",
                    "basic_render_parameters is required (texture identifier)");
        }

        String textureId = basicRender.get("texture") instanceof JsonString ts ? ts.value() : null;
        if (textureId == null || textureId.isBlank()) {
            return rejectRoot(relativePath, diagnostics, "$.particle_effect.description.basic_render_parameters.texture",
                    "Missing texture identifier; disabling emitter");
        }
        String texRel = normalizeTextureRel(textureId);
        VfxAssetResolver.PathValidationError texErr =
                VfxAssetResolver.validateManifestRelativePath(texRel, VfxAssetResolver.PNG_EXTENSION);
        if (texErr != null) {
            return rejectRoot(relativePath, diagnostics,
                    "$.particle_effect.description.basic_render_parameters.texture", texErr.reason());
        }
        if (realRoot != null) {
            Path pngCandidate = realRoot.resolve(texRel).normalize();
            if (java.nio.file.Files.exists(pngCandidate, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                VfxAssetResolver.AssetResult texRes = VfxAssetResolver.resolveBedrockTexture(realRoot, textureId,
                        VfxLimits.MAX_GLOBAL_TEXTURE_BYTES);
                if (texRes instanceof VfxAssetResolver.AssetResult.Rejected r) {
                    return rejectRoot(relativePath, diagnostics,
                            "$.particle_effect.description.basic_render_parameters.texture", r.reason());
                }
            }
        }

        BlendMode blend = mapBlend(basicRender.get("material"), relativePath,
                "$.particle_effect.description.basic_render_parameters.material", diagnostics);

        JsonObject components = effect.get("components") instanceof JsonObject co ? co : null;
        if (components == null) {
            return rejectRoot(relativePath, diagnostics, "$.particle_effect.components", "components object is required");
        }
        return compileComponents(components, relativePath, identifier, texRel, blend, diagnostics);
    }

    private static BedrockParticlePlan compileComponents(
            JsonObject components, String relativePath, String identifier,
            String textureRel, BlendMode blend, VfxDiagnostic.Collector diagnostics) {
        String rateKey = null;
        String lifetimeKey = null;
        String localSpaceKey = null;
        String shapeKey = null;
        String billboardKey = null;
        for (String key : components.members().keySet()) {
            String bare = stripPrefix(key);
            String path = "$.particle_effect.components." + key;
            switch (bare) {
                case "emitter_rate_instant", "emitter_rate_steady" -> {
                    if (rateKey != null) {
                        return rejectRoot(relativePath, diagnostics, path,
                                "emitter_rate_instant and emitter_rate_steady are mutually exclusive");
                    }
                    rateKey = key;
                }
                case "emitter_lifetime_once", "emitter_lifetime_looping", "emitter_lifetime_expression" -> {
                    if (lifetimeKey != null) {
                        return rejectRoot(relativePath, diagnostics, path,
                                "emitter_lifetime_* components are mutually exclusive");
                    }
                    lifetimeKey = key;
                }
                case "emitter_local_space" -> localSpaceKey = key;
                case "emitter_shape_point", "emitter_shape_sphere", "emitter_shape_box", "emitter_shape_disc" -> {
                    if (shapeKey != null) {
                        warnOnce(diagnostics, relativePath, path, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                                "Multiple emitter shapes specified; keeping first shape");
                    } else {
                        shapeKey = key;
                    }
                }
                case "particle_initial_speed", "particle_initial_spin", "particle_motion_dynamic",
                        "particle_lifetime_expression", "particle_appearance_tinting", "particle_appearance_lit" -> { }
                case "particle_appearance_billboard" -> billboardKey = key;
                case "particle_appearance_terrain_particle", "particle_appearance_item_particle" ->
                        // Appearance-only approximation: warn and draw textured billboard instead of world query.
                        warnOnce(diagnostics, relativePath, path, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                                "Terrain/item world-query appearance replaced with billboard texture: " + key);
                default -> {
                    if (bare.startsWith("emitter_rate_") || bare.startsWith("emitter_lifetime_")) {
                        return rejectRoot(relativePath, diagnostics, path,
                                "Unsupported timing-critical emitter component '" + key + "'");
                    }
                    String note = bare.contains("collision")
                            ? "Collision component ignored (non-blocking approximation): " + key
                            : "Unsupported Bedrock component ignored with degradation: " + key;
                    warnOnce(diagnostics, relativePath, path, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT, note);
                }
            }
        }

        BedrockEmitterRuntime.RateKind rateKind;
        Integer burstSummary = null;
        Float rateSummary = null;
        double burstMin = 1, burstMax = 1, steadyRate = 0;
        MolangExpression instantCountExpr = null;
        MolangExpression steadyRateExpr = null;

        if (rateKey == null) {
            rateKind = BedrockEmitterRuntime.RateKind.STEADY;
            steadyRate = 1.0;
            rateSummary = 1f;
            warnOnce(diagnostics, relativePath, "$.particle_effect.components", VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                    "Missing emitter_rate_* component; defaulting to conservative 1 particle/sec in a finite cycle");
        } else {
            String rPath = "$.particle_effect.components." + rateKey;
            JsonValue rVal = components.get(rateKey);
            JsonObject rObj = rVal instanceof JsonObject o ? o : null;
            String bare = stripPrefix(rateKey);
            try {
                if (bare.equals("emitter_rate_instant")) {
                    rateKind = BedrockEmitterRuntime.RateKind.INSTANT;
                    JsonValue numP = rObj != null ? rObj.get("num_particles")
                            : (rVal instanceof JsonNumber || rVal instanceof JsonString ? rVal : null);
                    if (numP == null) {
                        burstMin = 1;
                        burstMax = 1;
                    } else if (numP instanceof JsonArray arr && arr.size() >= 2
                            && !(arr.get(0) instanceof JsonString)) {
                        burstMin = clampRequiredNumber(arr.get(0), rPath + ".num_particles[0]", 0, VfxLimits.MAX_BURST);
                        burstMax = clampRequiredNumber(arr.get(1), rPath + ".num_particles[1]", 0, VfxLimits.MAX_BURST);
                        if (burstMin > burstMax) {
                            return rejectRoot(relativePath, diagnostics, rPath + ".num_particles", "num_particles range min > max");
                        }
                    } else {
                        NumExpr n = compileNumOrExpr(numP, rPath + ".num_particles");
                        double[] est = estimateNumericBounds(n);
                        burstMin = clamp(est[0], 0, VfxLimits.MAX_BURST);
                        burstMax = clamp(est[1], burstMin, VfxLimits.MAX_BURST);
                        instantCountExpr = n.expr;
                    }
                    burstSummary = (int) Math.max(1, Math.min(VfxLimits.MAX_BURST, Math.round(burstMin)));
                } else {
                    rateKind = BedrockEmitterRuntime.RateKind.STEADY;
                    JsonValue spVal = rObj != null ? rObj.get("spawn_rate")
                            : (rVal instanceof JsonNumber || rVal instanceof JsonString ? rVal : null);
                    NumExpr n = spVal == null ? NumExpr.constant(1.0) : compileNumOrExpr(spVal, rPath + ".spawn_rate");
                    double[] est = estimateNumericBounds(n);
                    steadyRate = clamp(est[0], 0.0, VfxLimits.MAX_RATE);
                    if (steadyRate < VfxLimits.MIN_RATE) {
                        warnOnce(diagnostics, relativePath, rPath + ".spawn_rate", VfxDiagnostic.Code.BUDGET_CLAMPED,
                                "spawn_rate clamped to minimum " + VfxLimits.MIN_RATE);
                        steadyRate = VfxLimits.MIN_RATE;
                    }
                    rateSummary = (float) steadyRate;
                    steadyRateExpr = n.expr;
                }
            } catch (IllegalArgumentException e) {
                return rejectRoot(relativePath, diagnostics, rPath, "Invalid emitter rate: " + e.getMessage());
            }
        }

        BedrockEmitterRuntime.LifetimeKind lifetimeKind = BedrockEmitterRuntime.LifetimeKind.ONCE;
        double activeTime = 1.0, sleepTime = 0.0;
        MolangExpression activeTimeExpr = null, emitterEndExpr = null;
        if (lifetimeKey != null) {
            String lPath = "$.particle_effect.components." + lifetimeKey;
            String bare = stripPrefix(lifetimeKey);
            JsonObject lObj = components.get(lifetimeKey) instanceof JsonObject lo ? lo : null;
            try {
                switch (bare) {
                    case "emitter_lifetime_once" -> {
                        lifetimeKind = BedrockEmitterRuntime.LifetimeKind.ONCE;
                        JsonValue at = lObj != null ? lObj.get("active_time") : null;
                        if (at instanceof JsonString || at instanceof JsonArray) {
                            NumExpr n = compileNumOrExpr(at, lPath + ".active_time");
                            activeTime = clamp(estimateNumericBounds(n)[0], 0.05, 30.0);
                            activeTimeExpr = n.expr;
                        } else {
                            activeTime = at == null ? 1.0 : clamp(numVal(at, lPath + ".active_time"), 0.05, 30.0);
                        }
                    }
                    case "emitter_lifetime_looping" -> {
                        lifetimeKind = BedrockEmitterRuntime.LifetimeKind.LOOPING;
                        JsonValue at = lObj != null ? lObj.get("active_time") : null;
                        JsonValue st = lObj != null ? lObj.get("sleep_time") : null;
                        activeTime = at == null ? 1.0 : clamp(numVal(at, lPath + ".active_time"), 0.0, 30.0);
                        sleepTime = st == null ? 0.0 : clamp(numVal(st, lPath + ".sleep_time"), 0.0, 30.0);
                        if (activeTime <= 0.0 && sleepTime <= 0.0) {
                            return rejectRoot(relativePath, diagnostics, lPath,
                                    "Looping emitter with zero active_time and zero sleep_time is invalid");
                        }
                        if (activeTime <= 0.0) {
                            activeTime = 0.05;
                            warnOnce(diagnostics, relativePath, lPath + ".active_time", VfxDiagnostic.Code.BUDGET_CLAMPED,
                                    "active_time clamped to minimum positive slice to prevent busy loop");
                        }
                    }
                    case "emitter_lifetime_expression" -> {
                        lifetimeKind = BedrockEmitterRuntime.LifetimeKind.EXPRESSION;
                        JsonValue at = lObj != null ? lObj.get("active_time") : null;
                        if (at != null) {
                            NumExpr n = compileNumOrExpr(at, lPath + ".active_time");
                            activeTime = clamp(estimateNumericBounds(n)[0], 0.05, 30.0);
                            activeTimeExpr = n.expr;
                        }
                        if (lObj != null && lObj.get("expiration_expression") != null) {
                            emitterEndExpr = compileExpr(lObj.get("expiration_expression"), lPath + ".expiration_expression");
                        }
                    }
                    default -> { }
                }
            } catch (IllegalArgumentException e) {
                return rejectRoot(relativePath, diagnostics, lPath, "Invalid emitter lifetime: " + e.getMessage());
            }
        }

        // Particle lifetime
        String lifeKey = findKey(components, "particle_lifetime_expression");
        JsonObject lifeObj = lifeKey != null && components.get(lifeKey) instanceof JsonObject lo ? lo : null;
        JsonValue maxLifeVal = lifeObj != null ? lifeObj.get("max_lifetime") : null;
        JsonValue expExprVal = lifeObj != null ? lifeObj.get("expiration_expression") : null;
        MolangExpression lifetimeExpr = null;
        MolangExpression expirationExpr = null;
        float lifeMin = 1f, lifeMax = 1f;
        String lBase = "$.particle_effect.components." + (lifeKey != null ? lifeKey : "particle_lifetime_expression");
        if (maxLifeVal != null) {
            try {
                NumExpr n = compileNumOrExpr(maxLifeVal, lBase + ".max_lifetime");
                double[] est = estimateNumericBounds(n);
                lifetimeExpr = n.expr;
                lifeMin = (float) clamp(est[0], VfxLimits.MIN_PARTICLE_LIFETIME_SEC, VfxLimits.MAX_PARTICLE_LIFETIME_SEC);
                lifeMax = (float) clamp(Math.max(est[0], est[1]), lifeMin, VfxLimits.MAX_PARTICLE_LIFETIME_SEC);
            } catch (MolangCompileException e) {
                return rejectRoot(relativePath, diagnostics, e.fieldPath(), e.getMessage());
            }
        } else if (expExprVal != null) {
            lifeMin = 0.01f;
            lifeMax = (float) VfxLimits.MAX_PARTICLE_LIFETIME_SEC;
        } else {
            warnOnce(diagnostics, relativePath, lBase, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                    "Missing particle_lifetime_expression; defaulting particle lifetime to 1.0s");
            lifeMin = lifeMax = 1f;
        }
        if (expExprVal != null) {
            try {
                expirationExpr = compileExpr(expExprVal, lBase + ".expiration_expression");
            } catch (MolangCompileException e) {
                return rejectRoot(relativePath, diagnostics, e.fieldPath(), e.getMessage());
            }
        }

        boolean localPos = false, localRot = false, localVel = false;
        float velFactor = 1f;
        if (localSpaceKey != null) {
            String lsPath = "$.particle_effect.components." + localSpaceKey;
            if (!(components.get(localSpaceKey) instanceof JsonObject ls)) {
                return rejectRoot(relativePath, diagnostics, lsPath, "emitter_local_space must be an object");
            }
            localPos = boolOr(ls.get("position"), false);
            localRot = boolOr(ls.get("rotation"), false);
            localVel = boolOr(ls.get("velocity"), false);
            if (ls.get("velocity_inheritance_factor") != null) {
                velFactor = (float) numVal(ls.get("velocity_inheritance_factor"), lsPath + ".velocity_inheritance_factor");
            }
            if (localRot && !localPos) {
                return rejectRoot(relativePath, diagnostics, lsPath + ".rotation",
                        "emitter_local_space rotation=true requires position=true");
            }
        }
        ParticleSpace space = localPos ? ParticleSpace.LOCAL : ParticleSpace.WORLD;

        ParticleShape shape = compileShape(components, shapeKey, relativePath, diagnostics);

        MolangExpression speedExpr = null;
        float speedFallback = 0f, speedMin = 0f, speedMax = 0f;
        JsonValue speedVal = findValue(components, "particle_initial_speed");
        if (speedVal != null) {
            try {
                NumExpr n = compileNumOrExpr(speedVal, "$.particle_initial_speed");
                double[] est = estimateNumericBounds(n);
                speedExpr = n.expr;
                speedMin = (float) clamp(est[0], 0, VfxLimits.MAX_SPEED);
                speedMax = (float) clamp(Math.max(est[0], est[1]), speedMin, VfxLimits.MAX_SPEED);
                speedFallback = n.expr == null ? speedMin : (float) ((speedMin + speedMax) * 0.5);
            } catch (MolangCompileException e) {
                warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), "Invalid initial_speed: " + e.getMessage());
            }
        }

        MolangExpression spinExpr = null, spinRateExpr = null, spinAccelExpr = null;
        JsonValue spinVal = findValue(components, "particle_initial_spin");
        if (spinVal != null) {
            try {
                spinExpr = compileNumOrExpr(spinVal, "$.particle_initial_spin").expr;
            } catch (MolangCompileException e) {
                warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), "Invalid initial_spin: " + e.getMessage());
            }
        }

        float accelFx = 0f, accelFy = 0f, accelFz = 0f, dragF = 0f;
        MolangExpression accelXExpr = null, accelYExpr = null, accelZExpr = null, dragExpr = null;
        JsonValue motionVal = findValue(components, "particle_motion_dynamic");
        if (motionVal instanceof JsonObject md) {
            Vec3 acc = readVec3Constant(md.get("linear_acceleration"));
            accelFx = acc.x();
            accelFy = acc.y();
            accelFz = acc.z();
            accelXExpr = vecExpr(md.get("linear_acceleration"), 0, relativePath, diagnostics);
            accelYExpr = vecExpr(md.get("linear_acceleration"), 1, relativePath, diagnostics);
            accelZExpr = vecExpr(md.get("linear_acceleration"), 2, relativePath, diagnostics);
            if (md.get("linear_drag_coefficient") != null) {
                try {
                    dragExpr = compileNumOrExpr(md.get("linear_drag_coefficient"), "$.linear_drag_coefficient").expr;
                    dragF = (float) clamp(estimateConstant(md.get("linear_drag_coefficient"), 0), 0, 100);
                } catch (MolangCompileException e) {
                    warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), e.getMessage());
                }
            }
            if (md.get("rotation_acceleration") != null) {
                try {
                    spinAccelExpr = compileNumOrExpr(md.get("rotation_acceleration"), "$.rotation_acceleration").expr;
                } catch (MolangCompileException e) {
                    warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), e.getMessage());
                }
            }
            if (md.get("rotation_rate") != null) {
                try {
                    spinRateExpr = compileNumOrExpr(md.get("rotation_rate"), "$.rotation_rate").expr;
                } catch (MolangCompileException e) {
                    warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), e.getMessage());
                }
            }
        }

        JsonObject bb = billboardKey != null && components.get(billboardKey) instanceof JsonObject bo ? bo : null;
        float baseSizeX = 0.1f, baseSizeY = 0.1f;
        MolangExpression sizeXExpr = null, sizeYExpr = null;
        String facing = "lookat_xyz";
        ParticleAtlasUv atlasUv = null;
        if (bb != null) {
            String bbPath = "$.particle_effect.components." + billboardKey;
            if (bb.get("size") instanceof JsonArray sa && sa.size() >= 2) {
                try {
                    NumExpr nx = compileNumOrExpr(sa.get(0), bbPath + ".size[0]");
                    NumExpr ny = compileNumOrExpr(sa.get(1), bbPath + ".size[1]");
                    baseSizeX = (float) clamp(estimateNumericBounds(nx)[0], 0, VfxLimits.MAX_PARTICLE_SIZE);
                    baseSizeY = (float) clamp(estimateNumericBounds(ny)[0], 0, VfxLimits.MAX_PARTICLE_SIZE);
                    if (baseSizeX <= 0) baseSizeX = 0.01f;
                    if (baseSizeY <= 0) baseSizeY = 0.01f;
                    sizeXExpr = nx.expr;
                    sizeYExpr = ny.expr;
                } catch (MolangCompileException e) {
                    return rejectRoot(relativePath, diagnostics, e.fieldPath(),
                            "Critical billboard size expression invalid: " + e.getMessage());
                }
            }
            if (bb.get("facing_camera_mode") instanceof JsonString fs) {
                String mode = fs.value();
                switch (mode) {
                    case "lookat_xyz", "rotate_xyz" -> facing = mode;
                    default -> {
                        facing = "lookat_xyz";
                        warnOnce(diagnostics, relativePath, bbPath + ".facing_camera_mode",
                                VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                                "facing_camera_mode '" + mode + "' approximated as lookat_xyz");
                    }
                }
            }
            atlasUv = compileAtlasUv(bb.get("uv"), bbPath + ".uv", relativePath, diagnostics);
        }
        if (atlasUv == null) {
            warnOnce(diagnostics, relativePath, "$.particle_effect.components.particle_appearance_billboard.uv",
                    VfxDiagnostic.Code.BUDGET_CLAMPED,
                    "Missing UV or atlas dimensions; using full texture rectangle");
            atlasUv = defaultFullUv();
        }

        ParticleTint tint = compileTint(findValue(components, "particle_appearance_tinting"), relativePath, diagnostics);

        EmitterDef summary = new EmitterDef(
                space, blend, textureRel, burstSummary, rateSummary,
                new Vec2(lifeMin, lifeMax), new Vec2(speedMin, speedMax),
                new Vec3(accelFx, accelFy, accelFz),
                new Vec2(baseSizeX, baseSizeY),
                new Rgba(tint.firstStop().r(), tint.firstStop().g(), tint.firstStop().b(), tint.firstStop().a()),
                new Rgba(tint.lastStop().r(), tint.lastStop().g(), tint.lastStop().b(), tint.lastStop().a()));

        int bedrockMax = 64;
        if (rateKey != null && components.get(rateKey) instanceof JsonObject ro) {
            JsonValue mp = ro.get("max_particles");
            if (mp != null) {
                bedrockMax = Math.max(1, (int) Math.min(VfxLimits.MAX_PARTICLES_PER_OWNER,
                        Math.round(numVal(mp, "$.max_particles"))));
            }
        }
        int maxParticles = Math.min(VfxLimits.MAX_PARTICLES_PER_OWNER, bedrockMax);

        return new BedrockParticlePlan(
                true, relativePath, identifier, summary, textureRel, maxParticles,
                diagnostics.snapshot(), summaryWarnings(diagnostics),
                lifetimeKind, rateKind, activeTime, sleepTime, activeTimeExpr, emitterEndExpr,
                instantCountExpr, burstMin, burstMax, steadyRate, steadyRateExpr,
                space, localPos, localRot, localVel, velFactor,
                shape, speedExpr, speedFallback, lifetimeExpr, expirationExpr, lifeMin, lifeMax,
                spinExpr, spinRateExpr, spinAccelExpr, accelXExpr, accelYExpr, accelZExpr,
                dragExpr,
                accelFx, accelFy, accelFz, dragF,
                baseSizeX, baseSizeY, sizeXExpr, sizeYExpr, facing, atlasUv, tint, 1f);
    }

    private static ParticleShape compileShape(JsonObject components, String shapeKey,
                                              String relativePath, VfxDiagnostic.Collector diagnostics) {
        ParticleShape.Kind kind = ParticleShape.Kind.POINT;
        JsonObject so = new JsonObject(Map.of());
        if (shapeKey != null) {
            kind = switch (stripPrefix(shapeKey)) {
                case "emitter_shape_sphere" -> ParticleShape.Kind.SPHERE;
                case "emitter_shape_box" -> ParticleShape.Kind.BOX;
                case "emitter_shape_disc" -> ParticleShape.Kind.DISC;
                default -> ParticleShape.Kind.POINT;
            };
            if (components.get(shapeKey) instanceof JsonObject obj) {
                so = obj;
            }
        }
        MolangExpression ox = null, oy = null, oz = null;
        float fOx = 0f, fOy = 0f, fOz = 0f;
        JsonValue offVal = so.get("offset");
        if (offVal instanceof JsonArray oa && oa.size() >= 3) {
            fOx = (float) clamp(estimateConstant(oa.get(0), 0), -1024, 1024);
            fOy = (float) clamp(estimateConstant(oa.get(1), 0), -1024, 1024);
            fOz = (float) clamp(estimateConstant(oa.get(2), 0), -1024, 1024);
            ox = vecExpr(offVal, 0, relativePath, diagnostics);
            oy = vecExpr(offVal, 1, relativePath, diagnostics);
            oz = vecExpr(offVal, 2, relativePath, diagnostics);
        } else if (offVal != null) {
            warnOnce(diagnostics, relativePath, "$.shape.offset", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Shape offset must be a 3-element array; using 0");
        }

        boolean hasDir = false;
        MolangExpression dx = null, dy = null, dz = null;
        JsonValue dirVal = so.get("direction");
        if (dirVal instanceof JsonArray da && da.size() >= 3) {
            hasDir = true;
            try {
                dx = compileNumOrExpr(da.get(0), "$.shape.direction[0]").expr;
                dy = compileNumOrExpr(da.get(1), "$.shape.direction[1]").expr;
                dz = compileNumOrExpr(da.get(2), "$.shape.direction[2]").expr;
            } catch (MolangCompileException e) {
                warnOnce(diagnostics, relativePath, e.fieldPath(), e.code(), "Invalid shape direction: " + e.getMessage());
                hasDir = false;
            }
        }

        float radius = 1f, hx = 1f, hy = 1f, hz = 1f, nx = 0f, ny = 1f, nz = 0f;
        boolean surface = false;
        if (kind == ParticleShape.Kind.SPHERE || kind == ParticleShape.Kind.DISC) {
            if (so.get("radius") != null) {
                radius = (float) clamp(estimateConstant(so.get("radius"), 1.0), 0.0, 64.0);
            }
            surface = so.get("surface_only") instanceof JsonBool b && b.value();
        }
        if (kind == ParticleShape.Kind.BOX && so.get("half_dimensions") instanceof JsonArray ha && ha.size() >= 3) {
            hx = (float) clamp(Math.abs(estimateConstant(ha.get(0), 1)), 0.0, 64.0);
            hy = (float) clamp(Math.abs(estimateConstant(ha.get(1), 1)), 0.0, 64.0);
            hz = (float) clamp(Math.abs(estimateConstant(ha.get(2), 1)), 0.0, 64.0);
        }
        if (kind == ParticleShape.Kind.DISC && so.get("normal") instanceof JsonArray na && na.size() >= 3) {
            nx = (float) estimateConstant(na.get(0), 0);
            ny = (float) estimateConstant(na.get(1), 1);
            nz = (float) estimateConstant(na.get(2), 0);
        }
        return new ParticleShape(kind, ox, oy, oz, fOx, fOy, fOz, hasDir, dx, dy, dz,
                radius, hx, hy, hz, nx, ny, nz, surface);
    }

    private static ParticleAtlasUv compileAtlasUv(JsonValue uvVal, String path, String rel,
                                                  VfxDiagnostic.Collector diagnostics) {
        if (!(uvVal instanceof JsonObject uv)) {
            return null;
        }
        if (uv.get("flipbook") instanceof JsonObject fb) {
            float tw = uvOrFallback(fb.get("texture_width"), 0f);
            float th = uvOrFallback(fb.get("texture_height"), 0f);
            if (tw <= 0f || th <= 0f) {
                warnOnce(diagnostics, rel, path + ".flipbook", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Flipbook missing texture_width/texture_height; using full texture");
                return defaultFullUv();
            }
            float w = (float) estimateConstant(fb.get("size_UV") instanceof JsonArray a && a.size() > 0 ? a.get(0) : null, 16);
            float h = (float) estimateConstant(fb.get("size_UV") instanceof JsonArray a && a.size() > 1 ? a.get(1) : null, 16);
            float baseX = (float) estimateConstant(fb.get("base_UV") instanceof JsonArray a && a.size() > 0 ? a.get(0) : null, 0);
            float baseY = (float) estimateConstant(fb.get("base_UV") instanceof JsonArray a && a.size() > 1 ? a.get(1) : null, 0);
            int cols = Math.max(1, Math.round(tw / Math.max(1f, w)));
            int rows = Math.max(1, Math.round(th / Math.max(1f, h)));
            int maxFrames = (int) Math.max(1, Math.min(1024, estimateConstant(fb.get("frame_count"), (double) cols * rows)));

            MolangExpression frameExpr = null;
            if (fb.get("initial_frame_index") != null || fb.get("frame_step") != null) {
                double initIdx = estimateConstant(fb.get("initial_frame_index"), 0);
                double step = estimateConstant(fb.get("frame_step"), 1);
                try {
                    String expr = "(" + initIdx + ")+(" + step + ")*(v.particle_age/max(v.particle_lifetime,0.001))*"
                            + maxFrames;
                    frameExpr = MolangExpression.compile(expr, path + ".flipbook");
                } catch (MolangCompileException e) {
                    frameExpr = null;
                }
            }
            MolangExpression sw = uvMolangExpr(fb.get("size_UV"), 0, path + ".size_UV", rel, diagnostics);
            MolangExpression sh = uvMolangExpr(fb.get("size_UV"), 1, path + ".size_UV", rel, diagnostics);
            return new ParticleAtlasUv(tw, th, constExpr(baseX), constExpr(baseY),
                    constExpr(w), constExpr(h), true, frameExpr,
                    constExpr(baseX), constExpr(baseY),
                    sw != null ? sw : constExpr(w), sh != null ? sh : constExpr(h),
                    null, null, cols, rows, maxFrames);
        }
        float tw = uvOrFallback(uv.get("texture_width"), 0f);
        float th = uvOrFallback(uv.get("texture_height"), 0f);
        if (tw <= 0f || th <= 0f) {
            return null;
        }
        float px = uv.get("uv") instanceof JsonArray a && a.size() > 0 ? (float) estimateConstant(a.get(0), 0) : 0f;
        float py = uv.get("uv") instanceof JsonArray a && a.size() > 1 ? (float) estimateConstant(a.get(1), 0) : 0f;
        float pw = uv.get("uv_size") instanceof JsonArray a && a.size() > 0 ? (float) estimateConstant(a.get(0), tw) : tw;
        float ph = uv.get("uv_size") instanceof JsonArray a && a.size() > 1 ? (float) estimateConstant(a.get(1), th) : th;
        MolangExpression ux = uvMolangExpr(uv.get("uv"), 0, path + ".uv", rel, diagnostics);
        MolangExpression uy = uvMolangExpr(uv.get("uv"), 1, path + ".uv", rel, diagnostics);
        MolangExpression uw = uvMolangExpr(uv.get("uv_size"), 0, path + ".uv_size", rel, diagnostics);
        MolangExpression uh = uvMolangExpr(uv.get("uv_size"), 1, path + ".uv_size", rel, diagnostics);
        return new ParticleAtlasUv(tw, th,
                ux != null ? ux : constExpr(px), uy != null ? uy : constExpr(py),
                uw != null ? uw : constExpr(pw), uh != null ? uh : constExpr(ph));
    }

    private static ParticleTint compileTint(JsonValue tintVal, String rel, VfxDiagnostic.Collector diagnostics) {
        if (tintVal instanceof JsonArray arr) {
            float[] rgba = readRgba(arr);
            if (rgba != null) {
                return new ParticleTint(new ParticleTint.Stop[]{new ParticleTint.Stop(0f, rgba[0], rgba[1], rgba[2], rgba[3])}, null);
            }
        }
        if (tintVal instanceof JsonString s) {
            float[] rgba = parseHexRgba(s.value());
            if (rgba != null) {
                return new ParticleTint(new ParticleTint.Stop[]{new ParticleTint.Stop(0f, rgba[0], rgba[1], rgba[2], rgba[3])}, null);
            }
            warnOnce(diagnostics, rel, "$.particle_appearance_tinting", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Unsupported tint string '" + s.value() + "'; defaulting to white");
            return new ParticleTint(null, null);
        }
        if (tintVal instanceof JsonObject obj) {
            if (obj.get("gradient") instanceof JsonObject gObj) {
                JsonValue interp = gObj.get("interpolant");
                MolangExpression interpExpr = null;
                try {
                    if (interp instanceof JsonString || interp instanceof JsonNumber) {
                        interpExpr = compileExpr(interp, "$.particle_appearance_tinting.gradient.interpolant");
                    }
                } catch (MolangCompileException e) {
                    warnOnce(diagnostics, rel, e.fieldPath(), e.code(), "Invalid tint interpolant: " + e.getMessage());
                }
                List<ParticleTint.Stop> stops = new ArrayList<>();
                if (gObj.get("keyframe_data") instanceof JsonObject kd) {
                    for (var en : kd.members().entrySet()) {
                        float p;
                        try {
                            p = Float.parseFloat(en.getKey());
                        } catch (NumberFormatException e) {
                            continue;
                        }
                        float[] rgba = readRgba(en.getValue());
                        if (rgba != null) {
                            stops.add(new ParticleTint.Stop((float) clamp(p, 0, 1), rgba[0], rgba[1], rgba[2], rgba[3]));
                        }
                    }
                } else if (gObj.get("stops") instanceof JsonArray stopsArr) {
                    for (JsonValue item : stopsArr.items()) {
                        if (item instanceof JsonObject so) {
                            float p = (float) clamp(estimateConstant(so.get("progress"), 0), 0, 1);
                            float[] rgba = readRgba(so.get("color"));
                            if (rgba != null) {
                                stops.add(new ParticleTint.Stop((float) clamp(p, 0, 1), rgba[0], rgba[1], rgba[2], rgba[3]));
                            }
                        }
                    }
                }
                if (!stops.isEmpty()) {
                    while (stops.size() > 16) {
                        stops.remove(stops.size() - 2);
                    }
                    ParticleTint.Stop[] sorted = ParticleTint.sortAndClampStops(stops.toArray(new ParticleTint.Stop[0]));
                    return new ParticleTint(sorted, interpExpr);
                }
            }
            JsonValue rv = obj.get("r"), gv = obj.get("g"), bv = obj.get("b"), av = obj.get("a");
            if (rv != null || gv != null || bv != null || av != null) {
                MolangExpression rE = tintScalarExpr(rv, "$.tint.r", rel, diagnostics);
                MolangExpression gE = tintScalarExpr(gv, "$.tint.g", rel, diagnostics);
                MolangExpression bE = tintScalarExpr(bv, "$.tint.b", rel, diagnostics);
                MolangExpression aE = tintScalarExpr(av, "$.tint.a", rel, diagnostics);
                return ParticleTint.ofExpressions(rE, gE, bE, aE, 1f, 1f, 1f, 1f);
            }
            if (obj.get("color") != null) {
                return compileTint(obj.get("color"), rel, diagnostics);
            }
        }
        if (tintVal != null) {
            warnOnce(diagnostics, rel, "$.particle_appearance_tinting", VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                    "Unsupported tinting structure; defaulting to white");
        }
        return new ParticleTint(null, null);
    }

    private static MolangExpression tintScalarExpr(JsonValue v, String fieldPath, String rel,
                                                   VfxDiagnostic.Collector diagnostics) {
        if (v == null) {
            return null;
        }
        try {
            NumExpr n = compileNumOrExpr(v, fieldPath);
            return n.expr != null ? n.expr : constExpr((float) n.constant);
        } catch (MolangCompileException e) {
            warnOnce(diagnostics, rel, fieldPath, e.code(), "Tint channel expression failed: " + e.getMessage());
            return null;
        }
    }

    private static float[] readRgba(JsonValue v) {
        if (v instanceof JsonString s) {
            return parseHexRgba(s.value());
        }
        if (v instanceof JsonArray a && a.size() >= 3) {
            float r = (float) clamp(estimateConstant(a.get(0), 1), 0, 1);
            float g = (float) clamp(estimateConstant(a.get(1), 1), 0, 1);
            float b = (float) clamp(estimateConstant(a.get(2), 1), 0, 1);
            float alpha = (float) clamp(estimateConstant(a.size() > 3 ? a.get(3) : null, 1), 0, 1);
            return new float[]{r, g, b, alpha};
        }
        return null;
    }

    private static float[] parseHexRgba(String hex) {
        if (hex == null || !hex.startsWith("#")) {
            return null;
        }
        String h = hex.substring(1);
        if (h.length() != 6 && h.length() != 8) {
            return null;
        }
        try {
            float r = Integer.parseInt(h.substring(0, 2), 16) / 255f;
            float g = Integer.parseInt(h.substring(2, 4), 16) / 255f;
            float b = Integer.parseInt(h.substring(4, 6), 16) / 255f;
            float a = h.length() == 8 ? Integer.parseInt(h.substring(6, 8), 16) / 255f : 1f;
            return new float[]{r, g, b, a};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private record NumExpr(double constant, MolangExpression expr) {
        static NumExpr constant(double c) {
            return new NumExpr(c, null);
        }
    }

    private static NumExpr compileNumOrExpr(JsonValue v, String path) throws MolangCompileException {
        if (v instanceof JsonNumber n) {
            if (!Double.isFinite(n.value())) {
                throw new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Non-finite number");
            }
            return NumExpr.constant(n.value());
        }
        if (v instanceof JsonArray arr && arr.size() >= 2
                && arr.get(0) instanceof JsonNumber n0 && arr.get(1) instanceof JsonNumber n1) {
            double lo = Math.min(n0.value(), n1.value());
            double hi = Math.max(n0.value(), n1.value());
            return new NumExpr(lo, MolangExpression.compile("math.random(" + lo + "," + hi + ")", path));
        }
        if (v instanceof JsonString s) {
            String trimmed = s.value().trim();
            try {
                double c = Double.parseDouble(trimmed);
                if (Double.isFinite(c)) {
                    return NumExpr.constant(c);
                }
            } catch (NumberFormatException ignored) { }
            return new NumExpr(0.0, MolangExpression.compile(trimmed, path));
        }
        throw new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                "Expected number, range, or Molang string");
    }

    private static double estimateConstant(JsonValue v, double fallback) {
        if (v instanceof JsonNumber n && Double.isFinite(n.value())) {
            return n.value();
        }
        if (v instanceof JsonString s) {
            try {
                double d = Double.parseDouble(s.value().trim());
                return Double.isFinite(d) ? d : fallback;
            } catch (NumberFormatException e) {
                try {
                    MolangExpression ex = MolangExpression.compile(s.value(), "estimate");
                    double[] r = ex.estimateRange();
                    return r != null ? (r[0] + r[1]) * 0.5 : fallback;
                } catch (MolangCompileException ex) {
                    return fallback;
                }
            }
        }
        return fallback;
    }

    private static double[] estimateNumericBounds(NumExpr n) {
        if (n.expr == null) {
            return new double[]{n.constant, n.constant};
        }
        double[] r = n.expr.estimateRange();
        if (r != null) {
            return r;
        }
        return new double[]{n.constant, n.constant};
    }

    private static MolangExpression compileExpr(JsonValue v, String path) throws MolangCompileException {
        if (v instanceof JsonString s) {
            return MolangExpression.compile(s.value(), path);
        }
        if (v instanceof JsonNumber n) {
            return MolangExpression.compile(Double.toString(n.value()), path);
        }
        if (v instanceof JsonBool b) {
            return MolangExpression.compile(b.value() ? "1" : "0", path);
        }
        throw new MolangCompileException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Expected Molang string or number");
    }

    private static MolangExpression vecExpr(JsonValue arrVal, int index, String rel,
                                            VfxDiagnostic.Collector diagnostics) {
        if (!(arrVal instanceof JsonArray arr) || index >= arr.size()) {
            return null;
        }
        try {
            NumExpr n = compileNumOrExpr(arr.get(index), rel + "[" + index + "]");
            return n.expr;
        } catch (MolangCompileException e) {
            warnOnce(diagnostics, rel, e.fieldPath(), e.code(), "Vector expression fallback: " + e.getMessage());
            return null;
        }
    }

    private static MolangExpression uvMolangExpr(JsonValue v, int index, String path, String rel,
                                                 VfxDiagnostic.Collector diagnostics) {
        JsonValue target = null;
        if (v instanceof JsonArray arr) {
            if (index >= 0 && index < arr.size()) {
                target = arr.get(index);
            }
        } else if (index == 0 && v != null) {
            target = v;
        }
        if (target == null) {
            return null;
        }
        try {
            NumExpr n = compileNumOrExpr(target, path + "[" + index + "]");
            return n.expr;
        } catch (MolangCompileException e) {
            warnOnce(diagnostics, rel, path, e.code(), e.getMessage());
            return null;
        }
    }

    private static MolangExpression constExpr(float v) {
        return MolangExpression.compile(Float.toString(v));
    }

    private static Vec3 readVec3Constant(JsonValue v) {
        if (v instanceof JsonArray arr && arr.size() >= 3) {
            return new Vec3(
                    (float) clamp(estimateConstant(arr.get(0), 0), -128, 128),
                    (float) clamp(estimateConstant(arr.get(1), 0), -128, 128),
                    (float) clamp(estimateConstant(arr.get(2), 0), -128, 128));
        }
        return Vec3.ZERO;
    }

    private static float uvOrFallback(JsonValue v, float fallback) {
        return (float) estimateConstant(v, fallback);
    }

    private static ParticleAtlasUv defaultFullUv() {
        return new ParticleAtlasUv(1f, 1f, constExpr(0f), constExpr(0f), constExpr(1f), constExpr(1f));
    }

    private static double numVal(JsonValue v, String path) {
        if (v instanceof JsonNumber n && Double.isFinite(n.value())) {
            return n.value();
        }
        if (v instanceof JsonString s) {
            try {
                double d = Double.parseDouble(s.value().trim());
                if (Double.isFinite(d)) return d;
            } catch (NumberFormatException ignored) { }
            try {
                MolangExpression e = MolangExpression.compile(s.value(), path);
                double[] r = e.estimateRange();
                if (r != null) return r[0];
            } catch (MolangCompileException ignored) { }
        }
        throw new IllegalArgumentException("Expected finite number at " + path);
    }

    private static double clampRequiredNumber(JsonValue v, String path, double min, double max) {
        double d = numVal(v, path);
        if (d < min || d > max) {
            throw new IllegalArgumentException("Number out of range [" + min + "," + max + "] at " + path + ": " + d);
        }
        return d;
    }

    private static boolean boolOr(JsonValue v, boolean fallback) {
        if (v instanceof JsonBool b) return b.value();
        if (v instanceof JsonString s) {
            return switch (s.value().toLowerCase(Locale.ROOT)) {
                case "true" -> true;
                case "false" -> false;
                default -> fallback;
            };
        }
        return fallback;
    }

    private static BlendMode mapBlend(JsonValue material, String rel, String path, VfxDiagnostic.Collector diagnostics) {
        String m = material instanceof JsonString s ? s.value() : null;
        if (m != null) {
            int colon = m.indexOf(':');
            String bare = colon >= 0 ? m.substring(colon + 1) : m;
            switch (bare) {
                case "particles_alpha" -> {
                    return BlendMode.CUTOUT;
                }
                case "particles_blend" -> {
                    return BlendMode.ALPHA;
                }
                case "particles_add" -> {
                    return BlendMode.ADDITIVE;
                }
                default -> { }
            }
        }
        warnOnce(diagnostics, rel, path, VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                "Unknown render material '" + m + "'; falling back to alpha blend");
        return BlendMode.ALPHA;
    }

    private static String normalizeTextureRel(String raw) {
        String t = raw.trim().replace('\\', '/');
        while (t.startsWith("/")) {
            t = t.substring(1);
        }
        if (t.toLowerCase(Locale.ROOT).startsWith("textures/")) {
            t = "textures/" + t.substring("textures/".length());
        }
        int slash = t.lastIndexOf('/');
        String last = slash >= 0 ? t.substring(slash + 1) : t;
        if (!last.contains(".")) {
            t = t + ".png";
        }
        return t;
    }

    private static String stripPrefix(String key) {
        int idx = key.indexOf(':');
        return idx >= 0 ? key.substring(idx + 1) : key;
    }

    private static String findKey(JsonObject obj, String bare) {
        for (String k : obj.members().keySet()) {
            if (stripPrefix(k).equals(bare)) return k;
        }
        return null;
    }

    private static JsonValue findValue(JsonObject obj, String bare) {
        String k = findKey(obj, bare);
        return k == null ? null : obj.get(k);
    }

    private static boolean isNonZeroVec3(JsonValue v) {
        if (v instanceof JsonArray arr && arr.size() >= 3) {
            return estimateConstant(arr.get(0), 0) != 0 || estimateConstant(arr.get(1), 0) != 0
                    || estimateConstant(arr.get(2), 0) != 0;
        }
        return false;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) return false;
        for (int i = 0; i < s.length(); i++) {
            if (!Character.isDigit(s.charAt(i))) return false;
        }
        return true;
    }

    private static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    private static List<String> summaryWarnings(VfxDiagnostic.Collector collector) {
        Set<String> seen = new HashSet<>();
        List<String> out = new ArrayList<>();
        for (VfxDiagnostic d : collector.snapshot()) {
            if (d.severity() != VfxDiagnostic.Severity.ERROR && seen.add(d.reason())) {
                out.add(d.reason());
            }
        }
        return List.copyOf(out);
    }

    private static void warnOnce(VfxDiagnostic.Collector diagnostics, String rel, String fieldPath,
                                 VfxDiagnostic.Code code, String reason) {
        diagnostics.add(VfxDiagnostic.warn(rel, ID, fieldPath, code, reason, "Continue with explicit fallback"));
    }

    private static BedrockParticlePlan rejectRoot(String rel, VfxDiagnostic.Collector diagnostics,
                                                  String path, String reason) {
        diagnostics.add(VfxDiagnostic.error(rel, ID, path, VfxDiagnostic.Code.BAD_SCHEMA,
                reason, "Isolate and disable entire Bedrock particle emitter"));
        return BedrockParticlePlan.rejected(rel, diagnostics.snapshot());
    }
}
