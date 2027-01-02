package com.shiroha.mmdskin.vfx;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class VfxManifestLoaderTest {
    private static Path resolveRepoFile(String relative) {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path candidate = cwd.resolve(relative);
        if (Files.exists(candidate)) {
            return candidate;
        }
        Path parent = cwd.getParent();
        if (parent != null && Files.exists(parent.resolve(relative))) {
            return parent.resolve(relative);
        }
        throw new IllegalStateException("Cannot locate fixture file: " + relative + " from " + cwd);
    }

    @Test void loadsFishingExampleManifestCleanly() throws IOException {
        byte[] bytes = Files.readAllBytes(resolveRepoFile("plans/model-vfx/examples/fishing/vfx.json"));
        var result = VfxManifestLoader.loadFromBytes(bytes, "model.pmx", "vfx.json");
        var valid = assertInstanceOf(VfxManifest.LoadResult.Valid.class, result);
        assertTrue(valid.diagnostics().isEmpty(), () -> "Unexpected diagnostics: " + valid.diagnostics());
        assertEquals(1, valid.manifest().schemaVersion());
        assertEquals(1, valid.manifest().sockets().size());
        assertEquals(1, valid.manifest().effects().size());
        var prop = assertInstanceOf(VfxManifest.PropEffect.class, valid.manifest().effects().get(0));
        assertEquals("box", prop.id());
        assertEquals("props/gacha_box.pmx", prop.asset());
        assertEquals(VfxManifest.EventSignal.FISHING_BITING, prop.animation().playOnEvent());
        assertEquals(VfxManifest.PlaybackMode.ONCE_HOLD, prop.animation().playback());
    }

    @Test void loadsCompleteExampleManifestWithAllFourPrimitives() throws IOException {
        byte[] bytes = Files.readAllBytes(resolveRepoFile("plans/model-vfx/examples/complete/vfx.json"));
        var result = VfxManifestLoader.loadFromBytes(bytes, "model.pmx", "vfx.json");
        var valid = assertInstanceOf(VfxManifest.LoadResult.Valid.class, result);
        assertTrue(valid.diagnostics().isEmpty(), () -> "Unexpected diagnostics: " + valid.diagnostics());
        assertEquals(4, valid.manifest().sockets().size());
        assertEquals(7, valid.manifest().effects().size());

        long propCount = valid.manifest().effects().stream()
                .filter(VfxManifest.PropEffect.class::isInstance).count();
        long matCount = valid.manifest().effects().stream()
                .filter(VfxManifest.MaterialOverrideEffect.class::isInstance).count();
        long particleCount = valid.manifest().effects().stream()
                .filter(VfxManifest.ParticleEmitterEffect.class::isInstance).count();
        long trailCount = valid.manifest().effects().stream()
                .filter(VfxManifest.RibbonTrailEffect.class::isInstance).count();
        assertEquals(1, propCount);
        assertEquals(3, matCount);
        assertEquals(2, particleCount);
        assertEquals(1, trailCount);
    }

    @Test void rejectsWholeManifestForMalformedJsonDuplicateKeysVersionAndLimits() {
        // Truncated JSON
        assertRejected("{\"schema_version\": 1", VfxDiagnostic.Code.BAD_SCHEMA);
        // Comment
        assertRejected("/* hi */ {\"schema_version\": 1, \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Trailing comma
        assertRejected("{\"schema_version\": 1, \"sockets\": {}, \"effects\": [],}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Duplicate object key
        assertRejected("{\"schema_version\": 1, \"schema_version\": 1, \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.DUPLICATE_ID);
        // Wrong version / float version / string version
        assertRejected("{\"schema_version\": 2, \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        assertRejected("{\"schema_version\": 1.0, \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        assertRejected("{\"schema_version\": \"1\", \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Unknown top-level key
        assertRejected("{\"schema_version\": 1, \"sockets\": {}, \"effects\": [], \"extra\": true}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Non-finite / float32 overflow
        assertRejected("{\"schema_version\": 1, \"sockets\": {\"a\": {\"bone\": \"b\", \"offset\": [1e40, 0, 0]}}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // NaN literal
        assertRejected("{\"schema_version\": 1, \"sockets\": {\"a\": {\"bone\": \"b\", \"offset\": [NaN, 0, 0]}}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Empty effects
        assertRejected("{\"schema_version\": 1, \"sockets\": {}, \"effects\": []}",
                VfxDiagnostic.Code.BAD_SCHEMA);
        // Duplicate effect ID
        String dupIds = """
                {
                  "schema_version": 1,
                  "sockets": {"c": {"bone": "b"}},
                  "effects": [
                    {"id": "dup", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "c", "asset": "a.pmx"},
                    {"id": "dup", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "c", "asset": "b.pmx"}
                  ]
                }
                """;
        assertRejected(dupIds, VfxDiagnostic.Code.DUPLICATE_ID);

        // Deep nesting (> 24)
        String deep = "[".repeat(30) + "]".repeat(30);
        assertRejected(deep, VfxDiagnostic.Code.BAD_SCHEMA);

        // Byte budget (> 256 KiB)
        byte[] oversized = new byte[VfxLimits.MAX_MANIFEST_BYTES + 1];
        java.util.Arrays.fill(oversized, (byte) ' ');
        var bigResult = VfxManifestLoader.loadFromBytes(oversized, "model.pmx", "vfx.json");
        assertInstanceOf(VfxManifest.LoadResult.Rejected.class, bigResult);

        // Invalid UTF-8
        byte[] invalidUtf8 = new byte[]{(byte) 0xFF, (byte) 0xFE, (byte) 0x80};
        assertInstanceOf(VfxManifest.LoadResult.Rejected.class,
                VfxManifestLoader.loadFromBytes(invalidUtf8, "model.pmx", "vfx.json"));

        // UTF-8 BOM
        byte[] bom = "\uFEFF{\"schema_version\":1,\"sockets\":{},\"effects\":[]}".getBytes(StandardCharsets.UTF_8);
        assertInstanceOf(VfxManifest.LoadResult.Rejected.class,
                VfxManifestLoader.loadFromBytes(bom, "model.pmx", "vfx.json"));
    }

    @Test void isolatesInvalidIndividualEffectsWhileKeepingValidOnes() {
        String json = """
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}},
                  "effects": [
                    {"id": "good_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/ok.pmx"},
                    {"id": "unknown_kind", "type": "laser_beam", "when": {"state": "always"}},
                    {"id": "bad_fade", "type": "attached_prop", "when": {"event": "attack", "duration": 0.2, "fade_in": 0.5}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "bad_hyst", "type": "material_override", "when": {"morph": "m", "source": "raw", "on": 0.2, "off": 0.2}, "target": {"model": "owner", "name": "M"}, "opacity": 0.5},
                    {"id": "bad_curve", "type": "material_override", "when": {"state": "fishing"}, "target": {"model": "owner", "name": "M"}, "opacity": {"by": "weight", "from": 0, "to": 1}},
                    {"id": "bad_fade_curve", "type": "material_override", "when": {"state": "fishing"}, "target": {"model": "owner", "name": "M"}, "opacity": {"by": "fade_out", "from": 0, "to": 1}},
                    {"id": "str_num", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/a.pmx", "scale": "1.5"},
                    {"id": "owner", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/a.pmx"},
                    {"id": "bad_vmd", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/static.pmx", "animation": {"file": "../bad.vmd", "play_on": "enter", "playback": "loop"}}
                  ]
                }
                """;

        var result = VfxManifestLoader.loadFromBytes(json.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        var valid = assertInstanceOf(VfxManifest.LoadResult.Valid.class, result);
        // good_prop and bad_vmd (degraded to static PMX) survive; all others are isolated.
        assertEquals(2, valid.manifest().effects().size());
        var staticProp = assertInstanceOf(VfxManifest.PropEffect.class, valid.manifest().effects().get(1));
        assertEquals("bad_vmd", staticProp.id());
        assertNull(staticProp.animation());
        assertTrue(valid.diagnostics().stream().anyMatch(d -> d.code() == VfxDiagnostic.Code.UNSUPPORTED_COMPONENT));
        assertTrue(valid.diagnostics().stream().anyMatch(d -> d.code() == VfxDiagnostic.Code.ASSET_OUTSIDE_ROOT));
    }

    @Test void diagnosticCollectorDeduplicatesPerGeneration() {
        var collector = new VfxDiagnostic.Collector();
        var d1 = VfxDiagnostic.warn("m.pmx", "box", "$.sockets.chest.bone",
                VfxDiagnostic.Code.MISSING_BONE, "missing", "disable");
        var d2 = VfxDiagnostic.warn("m.pmx", "box", "$.sockets.chest.bone",
                VfxDiagnostic.Code.MISSING_BONE, "missing", "disable");
        assertTrue(collector.add(d1));
        assertFalse(collector.add(d2));
        assertEquals(1, collector.size());
        assertEquals(1, collector.suppressedCount());
    }

    private static void assertRejected(String json, VfxDiagnostic.Code expectedCode) {
        var result = VfxManifestLoader.loadFromBytes(json.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        var rejected = assertInstanceOf(VfxManifest.LoadResult.Rejected.class, result, "Expected rejection for: " + json);
        assertTrue(rejected.diagnostics().stream().anyMatch(d -> d.code() == expectedCode),
                () -> "Expected code " + expectedCode + ", got " + rejected.diagnostics());
    }
}
