package com.shiroha.mmdskin.vfx;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Immutable VFX v1 manifest data model matching {@code vfx-v1.schema.json} and {@code manifest-v1.md}. */
public record VfxManifest(
        int schemaVersion,
        String modelFile,
        String manifestFile,
        Map<String, SocketDef> sockets,
        List<EffectDef> effects
) {
    public VfxManifest {
        sockets = Collections.unmodifiableMap(new LinkedHashMap<>(sockets));
        effects = List.copyOf(effects);
    }

    public enum StateSignal {
        ALWAYS("always"),
        IDLE("idle"),
        SPRINT("sprint"),
        FISHING("fishing"),
        USE_ITEM("use_item"),
        IN_WATER("in_water");

        private final String wire;

        StateSignal(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static StateSignal fromWire(String value) {
            for (StateSignal s : values()) {
                if (s.wire.equals(value)) {
                    return s;
                }
            }
            return null;
        }
    }

    public enum EventSignal {
        FISHING_BITING("fishing_biting"),
        ATTACK("attack"),
        HURT("hurt"),
        FISHING_START("fishing_start"),
        FISHING_END("fishing_end");

        private final String wire;

        EventSignal(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static EventSignal fromWire(String value) {
            for (EventSignal s : values()) {
                if (s.wire.equals(value)) {
                    return s;
                }
            }
            return null;
        }
    }

    public enum MorphSource {
        RAW("raw"),
        EFFECTIVE("effective");

        private final String wire;

        MorphSource(String wire) {
            this.wire = wire;
        }

        public String wire() {
            return wire;
        }

        public static MorphSource fromWire(String value) {
            for (MorphSource s : values()) {
                if (s.wire.equals(value)) {
                    return s;
                }
            }
            return null;
        }
    }

    public enum PropLighting {
        TOON_LIT("toon_lit"),
        UNLIT("unlit");

        private final String wire;

        PropLighting(String wire) {
            this.wire = wire;
        }

        public static PropLighting fromWire(String value) {
            for (PropLighting v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public enum PropBlend {
        SURFACE("surface"),
        ALPHA("alpha"),
        ADDITIVE("additive");

        private final String wire;

        PropBlend(String wire) {
            this.wire = wire;
        }

        public static PropBlend fromWire(String value) {
            for (PropBlend v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public enum PlaybackMode {
        ONCE_HOLD("once_hold"),
        LOOP("loop"),
        ONCE_RESET("once_reset");

        private final String wire;

        PlaybackMode(String wire) {
            this.wire = wire;
        }

        public static PlaybackMode fromWire(String value) {
            for (PlaybackMode v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public enum ParticleSpace {
        WORLD("world"),
        LOCAL("local");

        private final String wire;

        ParticleSpace(String wire) {
            this.wire = wire;
        }

        public static ParticleSpace fromWire(String value) {
            for (ParticleSpace v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public enum BlendMode {
        ALPHA("alpha"),
        ADDITIVE("additive"),
        CUTOUT("cutout");

        private final String wire;

        BlendMode(String wire) {
            this.wire = wire;
        }

        public static BlendMode fromWire(String value) {
            for (BlendMode v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public enum CurveDriver {
        WEIGHT("weight"),
        PROGRESS("progress"),
        FADE_OUT("fade_out");

        private final String wire;

        CurveDriver(String wire) {
            this.wire = wire;
        }

        public static CurveDriver fromWire(String value) {
            for (CurveDriver v : values()) {
                if (v.wire.equals(value)) {
                    return v;
                }
            }
            return null;
        }
    }

    public record Vec3(float x, float y, float z) {
        public static final Vec3 ZERO = new Vec3(0f, 0f, 0f);
    }

    public record Vec2(float x, float y) { }

    public record Rgb(float r, float g, float b) {
        public static final Rgb WHITE = new Rgb(1f, 1f, 1f);
    }

    public record Rgba(float r, float g, float b, float a) { }

    public record SocketDef(String id, String model, String bone, Vec3 offset, Vec3 rotationDeg) { }

    public sealed interface WhenDef permits StateWhen, EventWhen, MorphWhen {
        float fadeIn();
        float fadeOut();
    }

    public record StateWhen(StateSignal state, float fadeIn, float fadeOut) implements WhenDef { }

    public record EventWhen(EventSignal event, float duration, float fadeIn, float fadeOut) implements WhenDef { }

    public record MorphWhen(String morph, MorphSource source, float on, float off, float fadeIn, float fadeOut)
            implements WhenDef { }

    /** {@code playOnEvent} is {@code null} when {@code play_on == "enter"}. */
    public record AnimationDef(String file, EventSignal playOnEvent, PlaybackMode playback) {
        public boolean playsOnEnter() {
            return playOnEvent == null;
        }
    }

    public record MaterialTarget(String model, Integer index, String name) { }

    public sealed interface ScalarValue permits ConstantScalar, CurveScalar { }

    public record ConstantScalar(float value) implements ScalarValue { }

    public record CurveScalar(CurveDriver by, float from, float to) implements ScalarValue {
        public float evaluate(float driverValue) {
            float clamped = Math.max(0f, Math.min(1f, driverValue));
            return from + (to - from) * clamped;
        }
    }

    public record EmissionDef(String mask, Rgb color, ScalarValue intensity) { }

    public record DissolveDef(String texture, ScalarValue threshold, float edgeWidth, Rgb edgeColor) { }

    public record EmitterDef(
            ParticleSpace space,
            BlendMode blend,
            String texture,
            Integer burst,
            Float rate,
            Vec2 lifetime,
            Vec2 speed,
            Vec3 acceleration,
            Vec2 size,
            Rgba colorStart,
            Rgba colorEnd
    ) { }

    public sealed interface EffectDef permits PropEffect, MaterialOverrideEffect, ParticleEmitterEffect, RibbonTrailEffect {
        String id();
        WhenDef when();
        String typeName();
    }

    public record PropEffect(
            String id,
            WhenDef when,
            String socket,
            String asset,
            float scale,
            PropLighting lighting,
            PropBlend blend,
            AnimationDef animation
    ) implements EffectDef {
        @Override
        public String typeName() {
            return "attached_prop";
        }

        public PropEffect withoutAnimation() {
            return new PropEffect(id, when, socket, asset, scale, lighting, blend, null);
        }
    }

    public record MaterialOverrideEffect(
            String id,
            WhenDef when,
            MaterialTarget target,
            EmissionDef emission,
            Vec2 uvScroll,
            DissolveDef dissolve,
            ScalarValue opacity
    ) implements EffectDef {
        @Override
        public String typeName() {
            return "material_override";
        }

        public boolean hasAnyChannel() {
            return emission != null || uvScroll != null || dissolve != null || opacity != null;
        }

        public MaterialOverrideEffect withoutEmission() {
            return new MaterialOverrideEffect(id, when, target, null, uvScroll, dissolve, opacity);
        }

        public MaterialOverrideEffect withoutDissolve() {
            return new MaterialOverrideEffect(id, when, target, emission, uvScroll, null, opacity);
        }
    }

    public record ParticleEmitterEffect(
            String id,
            WhenDef when,
            String socket,
            int maxParticles,
            EmitterDef emitter,
            String bedrockPath
    ) implements EffectDef {
        @Override
        public String typeName() {
            return "particle_emitter";
        }

        public boolean isBedrock() {
            return bedrockPath != null;
        }
    }

    public record RibbonTrailEffect(
            String id,
            WhenDef when,
            String socketStart,
            String socketEnd,
            String texture,
            BlendMode blend,
            float lifetime,
            int maxSegments,
            Rgba colorStart,
            Rgba colorEnd
    ) implements EffectDef {
        @Override
        public String typeName() {
            return "ribbon_trail";
        }
    }

    /** Result of discovering and loading a manifest for a selected PMX model. */
    public sealed interface LoadResult permits LoadResult.Absent, LoadResult.Valid, LoadResult.Rejected {
        record Absent() implements LoadResult { }

        record Valid(VfxManifest manifest, List<VfxDiagnostic> diagnostics, VfxPreparedAssets assets) implements LoadResult {
            public Valid(VfxManifest manifest, List<VfxDiagnostic> diagnostics) {
                this(manifest, diagnostics, null);
            }

            public Valid {
                diagnostics = List.copyOf(diagnostics);
            }
        }

        record Rejected(String manifestFile, List<VfxDiagnostic> diagnostics) implements LoadResult {
            public Rejected {
                diagnostics = List.copyOf(diagnostics);
            }
        }
    }
}
