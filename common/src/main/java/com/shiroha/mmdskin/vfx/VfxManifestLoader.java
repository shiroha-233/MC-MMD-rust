package com.shiroha.mmdskin.vfx;

import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonArray;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonNumber;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonObject;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonString;
import com.shiroha.mmdskin.vfx.StrictJsonParser.JsonValue;
import com.shiroha.mmdskin.vfx.VfxManifest.*;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Strict VFX v1 manifest loader and validator implementing the whole-manifest vs per-item
 * failure boundaries defined in {@code manifest-v1.md} §1.4–1.6.
 */
public final class VfxManifestLoader {
    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_]{0,47}$");

    private static final Set<String> TOP_LEVEL_KEYS = Set.of("schema_version", "sockets", "effects");
    private static final Set<String> SOCKET_KEYS = Set.of("model", "bone", "offset", "rotation_deg");
    private static final Set<String> PROP_KEYS = Set.of(
            "id", "type", "when", "socket", "asset", "scale", "lighting", "blend", "animation");
    private static final Set<String> ANIMATION_KEYS = Set.of("file", "play_on", "playback");
    private static final Set<String> MATERIAL_KEYS = Set.of(
            "id", "type", "when", "target", "emission", "uv_scroll", "dissolve", "opacity");
    private static final Set<String> TARGET_KEYS = Set.of("model", "index", "name");
    private static final Set<String> EMISSION_KEYS = Set.of("mask", "color", "intensity");
    private static final Set<String> DISSOLVE_KEYS = Set.of("texture", "threshold", "edge_width", "edge_color");
    private static final Set<String> CURVE_KEYS = Set.of("by", "from", "to");
    private static final Set<String> PARTICLE_KEYS = Set.of(
            "id", "type", "when", "socket", "max_particles", "emitter", "bedrock");
    private static final Set<String> EMITTER_KEYS = Set.of(
            "space", "blend", "texture", "burst", "rate", "lifetime", "speed",
            "acceleration", "size", "color_start", "color_end");
    private static final Set<String> TRAIL_KEYS = Set.of(
            "id", "type", "when", "socket_start", "socket_end", "texture", "blend",
            "lifetime", "max_segments", "color_start", "color_end");
    private static final Set<String> STATE_WHEN_KEYS = Set.of("state", "fade_in", "fade_out");
    private static final Set<String> EVENT_WHEN_KEYS = Set.of("event", "duration", "fade_in", "fade_out");
    private static final Set<String> MORPH_WHEN_KEYS = Set.of("morph", "source", "on", "off", "fade_in", "fade_out");

    private VfxManifestLoader() { }

    /** Discovers, safely reads, parses, and validates the manifest for the selected PMX file. */
    public static LoadResult loadForModel(Path packageRoot, String selectedPmxFile) {
        VfxAssetResolver.DiscoveryResult discovery = VfxAssetResolver.discoverManifest(packageRoot, selectedPmxFile);
        if (discovery instanceof VfxAssetResolver.DiscoveryResult.Absent) {
            return new LoadResult.Absent();
        }
        if (discovery instanceof VfxAssetResolver.DiscoveryResult.Rejected rejected) {
            return new LoadResult.Rejected(rejected.manifestFileName(), List.of(rejected.diagnostic()));
        }
        VfxAssetResolver.DiscoveryResult.Found found = (VfxAssetResolver.DiscoveryResult.Found) discovery;
        byte[] bytes;
        try {
            bytes = VfxAssetResolver.readBoundedUtf8Bytes(
                    found.realPackageRoot(), found.realManifestPath(), VfxLimits.MAX_MANIFEST_BYTES);
        } catch (IOException e) {
            return new LoadResult.Rejected(found.manifestFileName(), List.of(
                    VfxDiagnostic.error(selectedPmxFile, "", "$", VfxDiagnostic.Code.BAD_SCHEMA,
                            "Failed to read manifest: " + e.getMessage(),
                            "Ignore manifest; continue loading model")));
        }
        LoadResult result = loadFromBytes(bytes, selectedPmxFile, found.manifestFileName());
        return result instanceof LoadResult.Valid valid
                ? VfxPreparedAssets.prepare(found.realPackageRoot(), valid) : result;
    }

    /** Parses and validates raw UTF-8 manifest bytes (useful for unit tests and preview reload). */
    public static LoadResult loadFromBytes(byte[] utf8Bytes, String modelFile, String manifestFile) {
        VfxDiagnostic.Collector diagnostics = new VfxDiagnostic.Collector();
        String safeModel = modelFile == null ? "" : modelFile;
        String safeManifest = manifestFile == null ? VfxAssetResolver.DEFAULT_MANIFEST_NAME : manifestFile;

        JsonValue rootValue;
        try {
            rootValue = StrictJsonParser.parseUtf8(utf8Bytes, VfxLimits.MAX_MANIFEST_BYTES, VfxLimits.MAX_JSON_DEPTH);
        } catch (StrictJsonParser.ParseException e) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", e.fieldPath(), e.code(),
                    e.getMessage(), "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }

        if (!(rootValue instanceof JsonObject root)) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Manifest root must be a JSON object", "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }

        // Strict top-level validation (whole-manifest rejection).
        for (String key : root.members().keySet()) {
            if (!TOP_LEVEL_KEYS.contains(key)) {
                diagnostics.add(VfxDiagnostic.error(safeModel, "", "$." + key, VfxDiagnostic.Code.BAD_SCHEMA,
                        "Unknown top-level field '" + key + "'", "Reject entire manifest"));
                return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
            }
        }

        JsonValue versionVal = root.get("schema_version");
        if (!(versionVal instanceof JsonNumber versionNum) || !versionNum.fitsInt()
                || versionNum.intValueExact() != VfxLimits.SCHEMA_VERSION) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$.schema_version", VfxDiagnostic.Code.BAD_SCHEMA,
                    "schema_version must be integer " + VfxLimits.SCHEMA_VERSION, "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }

        JsonValue socketsVal = root.get("sockets");
        if (!(socketsVal instanceof JsonObject socketsObj)) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$.sockets", VfxDiagnostic.Code.BAD_SCHEMA,
                    "sockets must be a JSON object", "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }
        if (socketsObj.members().size() > VfxLimits.MAX_SOCKETS) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$.sockets", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Socket count " + socketsObj.members().size() + " exceeds limit " + VfxLimits.MAX_SOCKETS,
                    "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }

        JsonValue effectsVal = root.get("effects");
        if (!(effectsVal instanceof JsonArray effectsArr)) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$.effects", VfxDiagnostic.Code.BAD_SCHEMA,
                    "effects must be a JSON array", "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }
        if (effectsArr.size() < VfxLimits.MIN_EFFECTS || effectsArr.size() > VfxLimits.MAX_EFFECTS) {
            diagnostics.add(VfxDiagnostic.error(safeModel, "", "$.effects", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Effect count " + effectsArr.size() + " outside allowed range ["
                            + VfxLimits.MIN_EFFECTS + ", " + VfxLimits.MAX_EFFECTS + "]",
                    "Reject entire manifest"));
            return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
        }

        // Pre-scan effect IDs for duplicate-ID whole-manifest rejection per manifest-v1.md §1.6.
        Set<String> seenEffectIds = new HashSet<>();
        for (int i = 0; i < effectsArr.size(); i++) {
            if (effectsArr.get(i) instanceof JsonObject obj && obj.get("id") instanceof JsonString idStr) {
                String id = idStr.value();
                if (isValidId(id) && !seenEffectIds.add(id)) {
                    diagnostics.add(VfxDiagnostic.error(safeModel, id, "$.effects[" + i + "].id",
                            VfxDiagnostic.Code.DUPLICATE_ID,
                            "Duplicate effect id '" + id + "'", "Reject entire manifest"));
                    return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
                }
            }
        }

        // Parse sockets with per-item isolation.
        Map<String, SocketDef> sockets = new LinkedHashMap<>();
        for (Map.Entry<String, JsonValue> entry : socketsObj.members().entrySet()) {
            String socketId = entry.getKey();
            String path = "$.sockets." + socketId;
            try {
                if (!isValidId(socketId) || VfxLimits.OWNER_MODEL_ID.equals(socketId)) {
                    throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                            "Invalid or reserved socket id '" + socketId + "'");
                }
                SocketDef def = parseSocket(socketId, entry.getValue(), path);
                sockets.put(socketId, def);
            } catch (ValidationException e) {
                diagnostics.add(VfxDiagnostic.warn(safeModel, socketId, e.fieldPath, e.code,
                        e.getMessage(), "Isolate invalid socket"));
            }
        }

        // Parse effects with per-item isolation.
        List<EffectDef> effects = new ArrayList<>();
        Set<String> morphSubscriptions = new LinkedHashSet<>();
        Set<String> bedrockFiles = new LinkedHashSet<>();
        for (int i = 0; i < effectsArr.size(); i++) {
            String path = "$.effects[" + i + "]";
            JsonValue item = effectsArr.get(i);
            String effectId = (item instanceof JsonObject o && o.get("id") instanceof JsonString s) ? s.value() : "";
            try {
                EffectDef effect = parseEffect(item, path, safeModel, effectId, diagnostics);
                if (effect.when() instanceof MorphWhen mw) {
                    morphSubscriptions.add(mw.source().wire() + '\0' + mw.morph());
                    if (morphSubscriptions.size() > VfxLimits.MAX_MORPH_SUBSCRIPTIONS) {
                        diagnostics.add(VfxDiagnostic.error(safeModel, effect.id(), path + ".when",
                                VfxDiagnostic.Code.BAD_SCHEMA,
                                "Unique morph subscription count exceeds limit " + VfxLimits.MAX_MORPH_SUBSCRIPTIONS,
                                "Reject entire manifest"));
                        return new LoadResult.Rejected(safeManifest, diagnostics.snapshot());
                    }
                }
                if (effect instanceof ParticleEmitterEffect pe && pe.isBedrock()) {
                    if (!bedrockFiles.contains(pe.bedrockPath())
                            && bedrockFiles.size() >= VfxLimits.MAX_EXTERNAL_PARTICLE_FILES) {
                        throw new ValidationException(path + ".bedrock", VfxDiagnostic.Code.BUDGET_CLAMPED,
                                "External particle file count exceeds package limit "
                                        + VfxLimits.MAX_EXTERNAL_PARTICLE_FILES);
                    }
                    bedrockFiles.add(pe.bedrockPath());
                }
                effects.add(effect);
            } catch (ValidationException e) {
                diagnostics.add(VfxDiagnostic.warn(safeModel, effectId, e.fieldPath, e.code,
                        e.getMessage(), "Isolate invalid effect"));
            }
        }

        VfxManifest manifest = new VfxManifest(VfxLimits.SCHEMA_VERSION, safeModel, safeManifest, sockets, effects);
        return new LoadResult.Valid(manifest, diagnostics.snapshot());
    }

    private static SocketDef parseSocket(String socketId, JsonValue value, String path) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, SOCKET_KEYS, path);
        String model = obj.containsKey("model")
                ? requireId(obj.get("model"), path + ".model", true)
                : VfxLimits.OWNER_MODEL_ID;
        String bone = requireName(obj.get("bone"), path + ".bone");
        Vec3 offset = obj.containsKey("offset")
                ? requireVec3(obj.get("offset"), path + ".offset", VfxLimits.MIN_VEC3, VfxLimits.MAX_VEC3)
                : Vec3.ZERO;
        Vec3 rotationDeg = obj.containsKey("rotation_deg")
                ? requireVec3(obj.get("rotation_deg"), path + ".rotation_deg",
                        VfxLimits.MIN_ROT_DEG, VfxLimits.MAX_ROT_DEG)
                : Vec3.ZERO;
        return new SocketDef(socketId, model, bone, offset, rotationDeg);
    }

    private static EffectDef parseEffect(JsonValue value, String path, String modelFile, String effectIdHint,
                                         VfxDiagnostic.Collector diagnostics) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        String id = requireId(obj.get("id"), path + ".id", false);
        String type = requireString(obj.get("type"), path + ".type");
        WhenDef when = parseWhen(obj.get("when"), path + ".when");

        return switch (type) {
            case "attached_prop" -> parsePropEffect(id, when, obj, path, modelFile, effectIdHint, diagnostics);
            case "material_override" -> parseMaterialEffect(id, when, obj, path);
            case "particle_emitter" -> parseParticleEffect(id, when, obj, path);
            case "ribbon_trail" -> parseTrailEffect(id, when, obj, path);
            default -> throw new ValidationException(path + ".type", VfxDiagnostic.Code.UNSUPPORTED_COMPONENT,
                    "Unknown effect primitive type '" + type + "'");
        };
    }

    private static PropEffect parsePropEffect(String id, WhenDef when, JsonObject obj, String path,
                                              String modelFile, String effectIdHint,
                                              VfxDiagnostic.Collector diagnostics) throws ValidationException {
        rejectUnknownKeys(obj, PROP_KEYS, path);
        String socket = requireId(obj.get("socket"), path + ".socket", false);
        String asset = requireAssetPath(obj.get("asset"), path + ".asset", VfxAssetResolver.PMX_EXTENSION);
        float scale = obj.containsKey("scale")
                ? requireFloatInRange(obj.get("scale"), path + ".scale", VfxLimits.MIN_SCALE, VfxLimits.MAX_SCALE)
                : 1.0f;
        PropLighting lighting = PropLighting.TOON_LIT;
        if (obj.containsKey("lighting")) {
            String wire = requireString(obj.get("lighting"), path + ".lighting");
            lighting = PropLighting.fromWire(wire);
            if (lighting == null) {
                throw new ValidationException(path + ".lighting", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Invalid lighting mode '" + wire + "'");
            }
        }
        PropBlend blend = PropBlend.SURFACE;
        if (obj.containsKey("blend")) {
            String wire = requireString(obj.get("blend"), path + ".blend");
            blend = PropBlend.fromWire(wire);
            if (blend == null) {
                throw new ValidationException(path + ".blend", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Invalid prop blend mode '" + wire + "'");
            }
        }
        AnimationDef animation = null;
        if (obj.containsKey("animation")) {
            try {
                animation = parseAnimation(obj.get("animation"), path + ".animation");
            } catch (ValidationException e) {
                // Per manifest-v1.md §1.6: invalid/missing VMD degrades prop to static PMX.
                diagnostics.add(VfxDiagnostic.warn(modelFile, effectIdHint.isEmpty() ? id : effectIdHint,
                        e.fieldPath, e.code, e.getMessage(), "Degrade prop to static PMX without animation"));
            }
        }
        return new PropEffect(id, when, socket, asset, scale, lighting, blend, animation);
    }

    private static AnimationDef parseAnimation(JsonValue value, String path) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, ANIMATION_KEYS, path);
        String file = requireAssetPath(obj.get("file"), path + ".file", VfxAssetResolver.VMD_EXTENSION);
        String playOnWire = requireString(obj.get("play_on"), path + ".play_on");
        EventSignal playOnEvent;
        if ("enter".equals(playOnWire)) {
            playOnEvent = null;
        } else {
            playOnEvent = EventSignal.fromWire(playOnWire);
            if (playOnEvent == null) {
                throw new ValidationException(path + ".play_on", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Invalid play_on value '" + playOnWire + "'");
            }
        }
        String playbackWire = requireString(obj.get("playback"), path + ".playback");
        PlaybackMode playback = PlaybackMode.fromWire(playbackWire);
        if (playback == null) {
            throw new ValidationException(path + ".playback", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Invalid playback mode '" + playbackWire + "'");
        }
        return new AnimationDef(file, playOnEvent, playback);
    }

    private static MaterialOverrideEffect parseMaterialEffect(String id, WhenDef when, JsonObject obj, String path)
            throws ValidationException {
        rejectUnknownKeys(obj, MATERIAL_KEYS, path);
        MaterialTarget target = parseTarget(obj.get("target"), path + ".target");
        EmissionDef emission = obj.containsKey("emission")
                ? parseEmission(obj.get("emission"), path + ".emission", when)
                : null;
        Vec2 uvScroll = obj.containsKey("uv_scroll")
                ? requireVec2(obj.get("uv_scroll"), path + ".uv_scroll",
                        -VfxLimits.MAX_UV_SCROLL, VfxLimits.MAX_UV_SCROLL, false)
                : null;
        DissolveDef dissolve = obj.containsKey("dissolve")
                ? parseDissolve(obj.get("dissolve"), path + ".dissolve", when)
                : null;
        ScalarValue opacity = obj.containsKey("opacity")
                ? parseScalarValue(obj.get("opacity"), path + ".opacity", 0.0, 1.0, when)
                : null;

        if (emission == null && uvScroll == null && dissolve == null && opacity == null) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "material_override must specify at least one of emission, uv_scroll, dissolve, opacity");
        }
        return new MaterialOverrideEffect(id, when, target, emission, uvScroll, dissolve, opacity);
    }

    private static MaterialTarget parseTarget(JsonValue value, String path) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, TARGET_KEYS, path);
        String model = requireId(obj.get("model"), path + ".model", true);
        Integer index = obj.containsKey("index")
                ? requireIntInRange(obj.get("index"), path + ".index", 0, VfxLimits.MAX_MATERIAL_INDEX)
                : null;
        String name = requireName(obj.get("name"), path + ".name");
        return new MaterialTarget(model, index, name);
    }

    private static EmissionDef parseEmission(JsonValue value, String path, WhenDef when) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, EMISSION_KEYS, path);
        String mask = obj.containsKey("mask")
                ? requireAssetPath(obj.get("mask"), path + ".mask", VfxAssetResolver.PNG_EXTENSION)
                : null;
        Rgb color = requireRgb(obj.get("color"), path + ".color");
        ScalarValue intensity = parseScalarValue(
                obj.get("intensity"), path + ".intensity", 0.0, VfxLimits.MAX_EMISSION_INTENSITY, when);
        return new EmissionDef(mask, color, intensity);
    }

    private static DissolveDef parseDissolve(JsonValue value, String path, WhenDef when) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, DISSOLVE_KEYS, path);
        String texture = requireAssetPath(obj.get("texture"), path + ".texture", VfxAssetResolver.PNG_EXTENSION);
        ScalarValue threshold = parseScalarValue(obj.get("threshold"), path + ".threshold", 0.0, 1.0, when);
        float edgeWidth = obj.containsKey("edge_width")
                ? requireFloatInRange(obj.get("edge_width"), path + ".edge_width", 0.0, VfxLimits.MAX_EDGE_WIDTH)
                : 0.0f;
        Rgb edgeColor = obj.containsKey("edge_color")
                ? requireRgb(obj.get("edge_color"), path + ".edge_color")
                : Rgb.WHITE;
        return new DissolveDef(texture, threshold, edgeWidth, edgeColor);
    }

    private static ParticleEmitterEffect parseParticleEffect(String id, WhenDef when, JsonObject obj, String path)
            throws ValidationException {
        rejectUnknownKeys(obj, PARTICLE_KEYS, path);
        String socket = requireId(obj.get("socket"), path + ".socket", false);
        int maxParticles = requireIntInRange(obj.get("max_particles"), path + ".max_particles",
                1, VfxLimits.MAX_PARTICLES_PER_OWNER);
        boolean hasEmitter = obj.containsKey("emitter");
        boolean hasBedrock = obj.containsKey("bedrock");
        if (hasEmitter == hasBedrock) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "particle_emitter must specify exactly one of 'emitter' or 'bedrock'");
        }
        EmitterDef emitter = null;
        String bedrockPath = null;
        if (hasEmitter) {
            emitter = parseEmitter(obj.get("emitter"), path + ".emitter");
        } else {
            bedrockPath = requireAssetPath(obj.get("bedrock"), path + ".bedrock",
                    VfxAssetResolver.PARTICLE_JSON_EXTENSION);
        }
        return new ParticleEmitterEffect(id, when, socket, maxParticles, emitter, bedrockPath);
    }

    private static EmitterDef parseEmitter(JsonValue value, String path) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        rejectUnknownKeys(obj, EMITTER_KEYS, path);
        String spaceWire = requireString(obj.get("space"), path + ".space");
        ParticleSpace space = ParticleSpace.fromWire(spaceWire);
        if (space == null) {
            throw new ValidationException(path + ".space", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Invalid particle space '" + spaceWire + "'");
        }
        String blendWire = requireString(obj.get("blend"), path + ".blend");
        BlendMode blend = BlendMode.fromWire(blendWire);
        if (blend == null) {
            throw new ValidationException(path + ".blend", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Invalid particle blend mode '" + blendWire + "'");
        }
        String texture = requireAssetPath(obj.get("texture"), path + ".texture", VfxAssetResolver.PNG_EXTENSION);

        boolean hasBurst = obj.containsKey("burst");
        boolean hasRate = obj.containsKey("rate");
        if (hasBurst == hasRate) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "emitter must specify exactly one of 'burst' or 'rate'");
        }
        Integer burst = hasBurst
                ? requireIntInRange(obj.get("burst"), path + ".burst", 1, VfxLimits.MAX_BURST)
                : null;
        Float rate = hasRate
                ? requireFloatInRange(obj.get("rate"), path + ".rate", VfxLimits.MIN_RATE, VfxLimits.MAX_RATE)
                : null;

        Vec2 lifetime = requireVec2(obj.get("lifetime"), path + ".lifetime",
                VfxLimits.MIN_PARTICLE_LIFETIME_SEC, VfxLimits.MAX_PARTICLE_LIFETIME_SEC, true);
        Vec2 speed = requireVec2(obj.get("speed"), path + ".speed", 0.0, VfxLimits.MAX_SPEED, true);
        Vec3 acceleration = obj.containsKey("acceleration")
                ? requireVec3(obj.get("acceleration"), path + ".acceleration",
                        -VfxLimits.MAX_ACCELERATION, VfxLimits.MAX_ACCELERATION)
                : Vec3.ZERO;
        // Size allows shrinking from larger start to smaller end.
        Vec2 size = requireVec2(obj.get("size"), path + ".size", 0.0, VfxLimits.MAX_PARTICLE_SIZE, false);
        Rgba colorStart = requireRgba(obj.get("color_start"), path + ".color_start");
        Rgba colorEnd = requireRgba(obj.get("color_end"), path + ".color_end");
        return new EmitterDef(space, blend, texture, burst, rate, lifetime, speed, acceleration,
                size, colorStart, colorEnd);
    }

    private static RibbonTrailEffect parseTrailEffect(String id, WhenDef when, JsonObject obj, String path)
            throws ValidationException {
        rejectUnknownKeys(obj, TRAIL_KEYS, path);
        String socketStart = requireId(obj.get("socket_start"), path + ".socket_start", false);
        String socketEnd = requireId(obj.get("socket_end"), path + ".socket_end", false);
        if (socketStart.equals(socketEnd)) {
            throw new ValidationException(path + ".socket_end", VfxDiagnostic.Code.BAD_SCHEMA,
                    "ribbon_trail socket_start and socket_end must be distinct");
        }
        String texture = requireAssetPath(obj.get("texture"), path + ".texture", VfxAssetResolver.PNG_EXTENSION);
        String blendWire = requireString(obj.get("blend"), path + ".blend");
        BlendMode blend = BlendMode.fromWire(blendWire);
        if (blend == null || blend == BlendMode.CUTOUT) {
            throw new ValidationException(path + ".blend", VfxDiagnostic.Code.BAD_SCHEMA,
                    "ribbon_trail blend must be 'alpha' or 'additive', got '" + blendWire + "'");
        }
        float lifetime = requireFloatInRange(obj.get("lifetime"), path + ".lifetime",
                VfxLimits.MIN_TRAIL_LIFETIME_SEC, VfxLimits.MAX_TRAIL_LIFETIME_SEC);
        int maxSegments = requireIntInRange(obj.get("max_segments"), path + ".max_segments",
                VfxLimits.MIN_TRAIL_SEGMENTS, VfxLimits.MAX_TRAIL_SEGMENTS);
        Rgba colorStart = requireRgba(obj.get("color_start"), path + ".color_start");
        Rgba colorEnd = requireRgba(obj.get("color_end"), path + ".color_end");
        return new RibbonTrailEffect(id, when, socketStart, socketEnd, texture, blend,
                lifetime, maxSegments, colorStart, colorEnd);
    }

    private static WhenDef parseWhen(JsonValue value, String path) throws ValidationException {
        JsonObject obj = requireObject(value, path);
        boolean hasState = obj.containsKey("state");
        boolean hasEvent = obj.containsKey("event");
        boolean hasMorph = obj.containsKey("morph");
        int modes = (hasState ? 1 : 0) + (hasEvent ? 1 : 0) + (hasMorph ? 1 : 0);
        if (modes != 1) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "when must specify exactly one of 'state', 'event', or 'morph'");
        }
        float fadeIn = obj.containsKey("fade_in")
                ? requireFloatInRange(obj.get("fade_in"), path + ".fade_in", 0.0, VfxLimits.MAX_FADE_SEC)
                : 0.0f;
        float fadeOut = obj.containsKey("fade_out")
                ? requireFloatInRange(obj.get("fade_out"), path + ".fade_out", 0.0, VfxLimits.MAX_FADE_SEC)
                : 0.0f;

        if (hasState) {
            rejectUnknownKeys(obj, STATE_WHEN_KEYS, path);
            String wire = requireString(obj.get("state"), path + ".state");
            StateSignal signal = StateSignal.fromWire(wire);
            if (signal == null) {
                throw new ValidationException(path + ".state", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Unknown state signal '" + wire + "'");
            }
            return new StateWhen(signal, fadeIn, fadeOut);
        }
        if (hasEvent) {
            rejectUnknownKeys(obj, EVENT_WHEN_KEYS, path);
            String wire = requireString(obj.get("event"), path + ".event");
            EventSignal signal = EventSignal.fromWire(wire);
            if (signal == null) {
                throw new ValidationException(path + ".event", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Unknown event signal '" + wire + "'");
            }
            float duration = requireFloatInRange(obj.get("duration"), path + ".duration",
                    VfxLimits.MIN_EVENT_DURATION_SEC, VfxLimits.MAX_EVENT_DURATION_SEC);
            if (fadeIn > duration) {
                throw new ValidationException(path + ".fade_in", VfxDiagnostic.Code.BAD_SCHEMA,
                        "fade_in (" + fadeIn + ") must not exceed duration (" + duration + ")");
            }
            return new EventWhen(signal, duration, fadeIn, fadeOut);
        }
        rejectUnknownKeys(obj, MORPH_WHEN_KEYS, path);
        String morph = requireName(obj.get("morph"), path + ".morph");
        String sourceWire = requireString(obj.get("source"), path + ".source");
        MorphSource source = MorphSource.fromWire(sourceWire);
        if (source == null) {
            throw new ValidationException(path + ".source", VfxDiagnostic.Code.BAD_SCHEMA,
                    "Unknown morph source '" + sourceWire + "'");
        }
        float on = obj.containsKey("on")
                ? requireFloatInRange(obj.get("on"), path + ".on", 0.0, 1.0)
                : (float) VfxLimits.DEFAULT_MORPH_ON;
        float off = obj.containsKey("off")
                ? requireFloatInRange(obj.get("off"), path + ".off", 0.0, 1.0)
                : (float) VfxLimits.DEFAULT_MORPH_OFF;
        if (!(0.0f <= off && off < on && on <= 1.0f)) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Morph hysteresis requires 0 <= off < on <= 1 (got off=" + off + ", on=" + on + ")");
        }
        return new MorphWhen(morph, source, on, off, fadeIn, fadeOut);
    }

    private static ScalarValue parseScalarValue(JsonValue value, String path, double min, double max, WhenDef when)
            throws ValidationException {
        if (value instanceof JsonNumber num) {
            float v = checkFloatRange(num, path, min, max);
            return new ConstantScalar(v);
        }
        if (value instanceof JsonObject obj) {
            rejectUnknownKeys(obj, CURVE_KEYS, path);
            String byWire = requireString(obj.get("by"), path + ".by");
            CurveDriver driver = CurveDriver.fromWire(byWire);
            if (driver == null) {
                throw new ValidationException(path + ".by", VfxDiagnostic.Code.BAD_SCHEMA,
                        "Unknown curve driver '" + byWire + "'");
            }
            validateCurveDriverCompatibility(driver, when, path + ".by");
            float from = requireFloatInRange(obj.get("from"), path + ".from", min, max);
            float to = requireFloatInRange(obj.get("to"), path + ".to", min, max);
            return new CurveScalar(driver, from, to);
        }
        throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                "Expected finite number or {by, from, to} curve object");
    }

    private static void validateCurveDriverCompatibility(CurveDriver driver, WhenDef when, String path)
            throws ValidationException {
        switch (driver) {
            case WEIGHT -> {
                if (!(when instanceof MorphWhen)) {
                    throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                            "Curve driver 'weight' is only valid with morph 'when'");
                }
            }
            case PROGRESS -> {
                if (!(when instanceof EventWhen)) {
                    throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                            "Curve driver 'progress' is only valid with event 'when'");
                }
            }
            case FADE_OUT -> {
                if (!(when.fadeOut() > 0.0f)) {
                    throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                            "Curve driver 'fade_out' requires positive when.fade_out");
                }
            }
        }
    }

    private static void rejectUnknownKeys(JsonObject obj, Set<String> allowed, String path)
            throws ValidationException {
        for (String key : obj.members().keySet()) {
            if (!allowed.contains(key)) {
                throw new ValidationException(path + "." + key, VfxDiagnostic.Code.BAD_SCHEMA,
                        "Unknown field '" + key + "'");
            }
        }
    }

    private static JsonObject requireObject(JsonValue value, String path) throws ValidationException {
        if (value instanceof JsonObject obj) {
            return obj;
        }
        throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Expected JSON object");
    }

    private static JsonArray requireArray(JsonValue value, String path, int expectedSize) throws ValidationException {
        if (!(value instanceof JsonArray arr) || arr.size() != expectedSize) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Expected JSON array of length " + expectedSize);
        }
        return arr;
    }

    private static String requireString(JsonValue value, String path) throws ValidationException {
        if (value instanceof JsonString str) {
            return str.value();
        }
        throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Expected JSON string");
    }

    private static String requireId(JsonValue value, String path, boolean allowOwner) throws ValidationException {
        String id = requireString(value, path);
        if (!isValidId(id)) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Invalid id '" + id + "' (must match ^[a-z][a-z0-9_]{0,47}$)");
        }
        if (!allowOwner && VfxLimits.OWNER_MODEL_ID.equals(id)) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Id 'owner' is reserved for the parent character model");
        }
        return id;
    }

    private static String requireName(JsonValue value, String path) throws ValidationException {
        String name = requireString(value, path);
        if (name.isEmpty() || name.length() > VfxLimits.MAX_NAME_LENGTH) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Name length must be within [1, " + VfxLimits.MAX_NAME_LENGTH + "]");
        }
        return name;
    }

    private static String requireAssetPath(JsonValue value, String path, String ext) throws ValidationException {
        String raw = requireString(value, path);
        VfxAssetResolver.PathValidationError err = VfxAssetResolver.validateManifestRelativePath(raw, ext);
        if (err != null) {
            throw new ValidationException(path, err.code(), err.reason());
        }
        return raw;
    }

    private static int requireIntInRange(JsonValue value, String path, int min, int max) throws ValidationException {
        if (!(value instanceof JsonNumber num) || !num.fitsInt()) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Expected exact integer");
        }
        int v = num.intValueExact();
        if (v < min || v > max) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Integer " + v + " outside allowed range [" + min + ", " + max + "]");
        }
        return v;
    }

    private static float requireFloatInRange(JsonValue value, String path, double min, double max)
            throws ValidationException {
        if (!(value instanceof JsonNumber num)) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Expected JSON number");
        }
        return checkFloatRange(num, path, min, max);
    }

    private static float checkFloatRange(JsonNumber num, String path, double min, double max)
            throws ValidationException {
        double d = num.value();
        float f = (float) d;
        if (!Double.isFinite(d) || !Float.isFinite(f)) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA, "Non-finite number");
        }
        if (d < min || d > max) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Number " + num.raw() + " outside allowed range [" + min + ", " + max + "]");
        }
        return f;
    }

    private static Vec2 requireVec2(JsonValue value, String path, double min, double max, boolean requireOrdered)
            throws ValidationException {
        JsonArray arr = requireArray(value, path, 2);
        float a = requireFloatInRange(arr.get(0), path + "[0]", min, max);
        float b = requireFloatInRange(arr.get(1), path + "[1]", min, max);
        if (requireOrdered && a > b) {
            throw new ValidationException(path, VfxDiagnostic.Code.BAD_SCHEMA,
                    "Range lower bound (" + a + ") must not exceed upper bound (" + b + ")");
        }
        return new Vec2(a, b);
    }

    private static Vec3 requireVec3(JsonValue value, String path, double min, double max)
            throws ValidationException {
        JsonArray arr = requireArray(value, path, 3);
        float x = requireFloatInRange(arr.get(0), path + "[0]", min, max);
        float y = requireFloatInRange(arr.get(1), path + "[1]", min, max);
        float z = requireFloatInRange(arr.get(2), path + "[2]", min, max);
        return new Vec3(x, y, z);
    }

    private static Rgb requireRgb(JsonValue value, String path) throws ValidationException {
        JsonArray arr = requireArray(value, path, 3);
        float r = requireFloatInRange(arr.get(0), path + "[0]", 0.0, 1.0);
        float g = requireFloatInRange(arr.get(1), path + "[1]", 0.0, 1.0);
        float b = requireFloatInRange(arr.get(2), path + "[2]", 0.0, 1.0);
        return new Rgb(r, g, b);
    }

    private static Rgba requireRgba(JsonValue value, String path) throws ValidationException {
        JsonArray arr = requireArray(value, path, 4);
        float r = requireFloatInRange(arr.get(0), path + "[0]", 0.0, 1.0);
        float g = requireFloatInRange(arr.get(1), path + "[1]", 0.0, 1.0);
        float b = requireFloatInRange(arr.get(2), path + "[2]", 0.0, 1.0);
        float a = requireFloatInRange(arr.get(3), path + "[3]", 0.0, 1.0);
        return new Rgba(r, g, b, a);
    }

    public static boolean isValidId(String id) {
        return id != null && id.length() <= VfxLimits.MAX_ID_LENGTH && ID_PATTERN.matcher(id).matches();
    }

    private static final class ValidationException extends Exception {
        final String fieldPath;
        final VfxDiagnostic.Code code;

        ValidationException(String fieldPath, VfxDiagnostic.Code code, String message) {
            super(message);
            this.fieldPath = fieldPath;
            this.code = code;
        }
    }
}
