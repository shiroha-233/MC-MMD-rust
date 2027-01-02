package com.shiroha.mmdskin.vfx;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class VfxPlanBinderTest {
    private static VfxManifest parse(String json) {
        var res = VfxManifestLoader.loadFromBytes(json.getBytes(StandardCharsets.UTF_8), "model.pmx", "vfx.json");
        return assertInstanceOf(VfxManifest.LoadResult.Valid.class, res).manifest();
    }

    @Test void rejectsMissingAndDuplicateBonesAndCascadesToDependents() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {
                    "missing": {"bone": "不存在"},
                    "dup": {"bone": "重名骨"},
                    "good": {"bone": "上半身2"},
                    "lid": {"model": "bad_prop", "bone": "ふた"}
                  },
                  "effects": [
                    {"id": "bad_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "missing", "asset": "props/box.pmx"},
                    {"id": "dup_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "dup", "asset": "props/box.pmx"},
                    {"id": "dep_mat", "type": "material_override", "when": {"state": "fishing"}, "target": {"model": "bad_prop", "name": "Shell"}, "opacity": 0.5},
                    {"id": "good_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "good", "asset": "props/box.pmx"}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2", "重名骨", "重名骨"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("bad_prop").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("dup_prop").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("dep_mat").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("good_prop").status());
        assertEquals(0, plan.socket("good").boneIndex());
    }

    @Test void rejectsPropOnPropSelfRefAndCrossModelTrail() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {
                    "owner_s": {"bone": "上半身2"},
                    "self_s": {"model": "self_prop", "bone": "b"},
                    "child_s": {"model": "base_prop", "bone": "lid"}
                  },
                  "effects": [
                    {"id": "self_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "self_s", "asset": "props/a.pmx"},
                    {"id": "base_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "owner_s", "asset": "props/base.pmx"},
                    {"id": "nested_prop", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "child_s", "asset": "props/nested.pmx"},
                    {"id": "bad_trail", "type": "ribbon_trail", "when": {"event": "attack", "duration": 0.3}, "socket_start": "owner_s", "socket_end": "child_s", "texture": "textures/t.png", "blend": "additive", "lifetime": 0.2, "max_segments": 16, "color_start": [1,1,1,1], "color_end": [1,1,1,0]}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("self_prop").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("base_prop").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("nested_prop").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("bad_trail").status());
    }

    @Test void enforcesDissolveConflictAndPerMaterialCaps() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {},
                  "effects": [
                    {"id": "m1", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "dissolve": {"texture": "t/n1.png", "threshold": 0.3}, "emission": {"mask": "t/e1.png", "color": [1,1,1], "intensity": 1}},
                    {"id": "m2", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "dissolve": {"texture": "t/n2.png", "threshold": 0.5}},
                    {"id": "m3", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "emission": {"mask": "t/e2.png", "color": [1,0,0], "intensity": 1}},
                    {"id": "m4", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "emission": {"mask": "t/e3.png", "color": [0,1,0], "intensity": 1}},
                    {"id": "m5", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "opacity": 0.5},
                    {"id": "m6", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "uv_scroll": [0, 0.2]},
                    {"id": "m7", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Body"}, "opacity": 0.2},
                    {"id": "bad_idx", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "index": 0, "name": "Wrong"}, "opacity": 0.2},
                    {"id": "amb_name", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "name": "Dup"}, "opacity": 0.2}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of(), List.of("Body", "Dup", "Dup"), List.of());
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("m1").status());
        // m2 only had dissolve -> conflicting dissolve isolates m2.
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("m2").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("m3").status());
        // m4 had 3rd distinct emission mask -> isolated with BUDGET_CLAMPED.
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("m4").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("m5").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("m6").status());
        // m7 is 5th valid override on Body -> capped at 4.
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("m7").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("bad_idx").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("amb_name").status());
        assertTrue(plan.diagnosticCollector().hasCode(VfxDiagnostic.Code.BUDGET_CLAMPED));
        assertTrue(plan.diagnosticCollector().hasCode(VfxDiagnostic.Code.AMBIGUOUS_MATERIAL));
    }

    @Test void supportsDeferredSubModelBindingAndDeclarationOrderIndependence() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {
                    "lid": {"model": "box", "bone": "ふた"},
                    "chest": {"bone": "上半身2"}
                  },
                  "effects": [
                    {"id": "box_rune", "type": "material_override", "when": {"state": "fishing"}, "target": {"model": "box", "index": 1, "name": "Rune"}, "opacity": 0.8},
                    {"id": "spark", "type": "particle_emitter", "when": {"event": "fishing_biting", "duration": 0.1}, "socket": "lid", "max_particles": 16, "emitter": {"space": "world", "blend": "additive", "texture": "t/s.png", "burst": 8, "lifetime": [0.2, 0.4], "speed": [1, 2], "size": [0.1, 0.01], "color_start": [1,1,1,1], "color_end": [1,1,1,0]}},
                    {"id": "box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/box.pmx"}
                  ]
                }
                """);
        var ownerCatalog = new VfxModelCatalog(List.of("上半身2"), List.of(), List.of());
        var plan = VfxPlanBinder.bind(manifest, ownerCatalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("box").status());
        assertEquals(VfxPlanBinder.BindingStatus.PENDING_SUBMODEL, plan.effect("box_rune").status());
        assertEquals(VfxPlanBinder.BindingStatus.PENDING_SUBMODEL, plan.effect("spark").status());
        assertEquals(VfxPlanBinder.BindingStatus.PENDING_SUBMODEL, plan.socket("lid").status());

        var propCatalog = new VfxModelCatalog(List.of("root", "ふた"), List.of("Shell", "Rune"), List.of());
        plan.bindSubModel("box", propCatalog);

        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.socket("lid").status());
        assertEquals(1, plan.socket("lid").boneIndex());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("box_rune").status());
        assertEquals(1, plan.effect("box_rune").materialTarget().materialIndex());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("spark").status());
    }

    @Test void phase1FeatureGateMarksPhase2To5AsFeaturePending() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}, "tip": {"bone": "右手首"}},
                  "effects": [
                    {"id": "box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/box.pmx"},
                    {"id": "glow_box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/box.pmx", "blend": "additive"},
                    {"id": "mat", "type": "material_override", "when": {"state": "always"}, "target": {"model": "owner", "name": "Skin"}, "opacity": 0.5},
                    {"id": "trail", "type": "ribbon_trail", "when": {"event": "attack", "duration": 0.3}, "socket_start": "chest", "socket_end": "tip", "texture": "t/t.png", "blend": "additive", "lifetime": 0.1, "max_segments": 8, "color_start": [1,1,1,1], "color_end": [1,1,1,0]}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2", "右手首"), List.of("Skin"), List.of());
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.PHASE_1, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("box").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("glow_box").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("mat").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("trail").status());
        long pendingCount = plan.diagnostics().stream()
                .filter(d -> d.code() == VfxDiagnostic.Code.FEATURE_PENDING).count();
        assertEquals(3, pendingCount);
    }

    @Test void phase2FeatureGateEnablesPropsAndMaterialsWhileDeferringParticlesAndTrails() {
        VfxManifest manifest = parse("""
                {
                  "schema_version": 1,
                  "sockets": {"chest": {"bone": "上半身2"}, "tip": {"bone": "右手首"}},
                  "effects": [
                    {"id": "glow_box", "type": "attached_prop", "when": {"state": "fishing"}, "socket": "chest", "asset": "props/box.pmx", "lighting": "unlit", "blend": "additive"},
                    {"id": "mat", "type": "material_override", "when": {"morph": "发光", "source": "effective"}, "target": {"model": "owner", "name": "Skin"}, "opacity": 0.5},
                    {"id": "spark", "type": "particle_emitter", "when": {"event": "attack", "duration": 0.1}, "socket": "tip", "max_particles": 8, "emitter": {"space": "world", "blend": "additive", "texture": "t/s.png", "burst": 4, "lifetime": [0.1, 0.2], "speed": [1, 2], "size": [0.1, 0.01], "color_start": [1,1,1,1], "color_end": [1,1,1,0]}},
                    {"id": "trail", "type": "ribbon_trail", "when": {"event": "attack", "duration": 0.3}, "socket_start": "chest", "socket_end": "tip", "texture": "t/t.png", "blend": "additive", "lifetime": 0.1, "max_segments": 8, "color_start": [1,1,1,1], "color_end": [1,1,1,0]},
                    {"id": "stars", "type": "particle_emitter", "when": {"state": "sprint"}, "socket": "chest", "max_particles": 16, "bedrock": "particles/run_stars.particle.json"}
                  ]
                }
                """);
        var catalog = new VfxModelCatalog(List.of("上半身2", "右手首"), List.of("Skin"), List.of("发光"));
        var plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.PHASE_2, List.of());

        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("glow_box").status());
        assertEquals(VfxPlanBinder.BindingStatus.BOUND, plan.effect("mat").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("spark").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("trail").status());
        assertEquals(VfxPlanBinder.BindingStatus.DISABLED, plan.effect("stars").status());
        assertEquals(3, plan.diagnostics().stream()
                .filter(d -> d.code() == VfxDiagnostic.Code.FEATURE_PENDING).count());
    }
}
