package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.render.scene.RenderScene;
import com.shiroha.mmdskin.util.AssetsUtil;
import com.shiroha.mmdskin.vfx.OwnerKey;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxFeatureGate;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxModelCatalog;
import com.shiroha.mmdskin.vfx.VfxPlanBinder;
import com.shiroha.mmdskin.vfx.VfxRuntimePorts;
import com.shiroha.mmdskin.vfx.VfxTimeline;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class VfxMaterialPhase2Test {
    private static final float EPS = 1.0e-4f;

    @Test
    void renderSceneAdditivePropHasNoOutlineAndWorldType() {
        assertEquals(RenderScene.SceneType.WORLD, RenderScene.VFX_PROP_NO_OUTLINE.sceneType());
        assertTrue(RenderScene.VFX_PROP_NO_OUTLINE.isWorldScene());
        assertTrue(RenderScene.VFX_PROP_NO_OUTLINE.isVfxProp());
        assertFalse(RenderScene.VFX_PROP_NO_OUTLINE.appliesModelRootTransform());
        assertFalse(RenderScene.VFX_PROP_NO_OUTLINE.allowsPhysics());
        assertFalse(RenderScene.VFX_PROP_NO_OUTLINE.allowsOutline());
        assertTrue(RenderScene.VFX_PROP_NO_OUTLINE.allowsDraw());
    }

    @Test
    void d3OpacityOnlyKeepsBatchingAndStacksWithEnvelope() {
        VfxManifest manifest = new VfxManifest(
                1, "actor.pmx", "vfx.json", Map.of(),
                List.of(new VfxManifest.MaterialOverrideEffect(
                        "fade_mat",
                        new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.0f),
                        new VfxManifest.MaterialTarget("owner", 0, "Dress"),
                        null, null, null,
                        new VfxManifest.ConstantScalar(0.5f))));
        VfxModelCatalog catalog = new VfxModelCatalog(List.of(), List.of("Dress"), List.of());
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        VfxRuntimePorts.FrameState frame = frameState("fade_mat", 1.0f, 0.0f, 0.0f, 0.0f);
        VfxMaterialSnapshot snap = VfxMaterialEvaluator.evaluate(
                "owner", plan, frame, 0.0, false, VfxManifest.PropBlend.SURFACE, true, p -> 1, new VfxDiagnostic.Collector());

        assertFalse(snap.isEmpty());
        assertFalse(snap.hasNonOpacityOverride(), "Pure opacity override must stay batched");
        VfxMaterialSnapshot.MaterialOverride ov = snap.resolve(0);
        assertNotNull(ov);
        assertEquals(0.5f, ov.opacityMultiplier(), EPS);
        // Combined with baseAlpha=0.8 and owner globalAlpha=0.5 -> 0.8 * 0.5 * 0.5 = 0.2
        assertEquals(0.2f, 0.8f * 0.5f * ov.opacityMultiplier(), EPS);

        // With envelope g=0.4 -> mix(1.0, 0.5, 0.4) = 0.8
        VfxRuntimePorts.FrameState fading = frameState("fade_mat", 0.4f, 0.0f, 0.0f, 0.0f);
        VfxMaterialSnapshot fadingSnap = VfxMaterialEvaluator.evaluate(
                "owner", plan, fading, 0.0, false, VfxManifest.PropBlend.SURFACE, true, p -> 1, new VfxDiagnostic.Collector());
        assertEquals(0.8f, fadingSnap.resolve(0).opacityMultiplier(), EPS);
    }

    @Test
    void d4UvScrollWrapsUnitAndSplitsBatch() {
        VfxManifest manifest = new VfxManifest(
                1, "actor.pmx", "vfx.json", Map.of(),
                List.of(new VfxManifest.MaterialOverrideEffect(
                        "scroll",
                        new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.0f),
                        new VfxManifest.MaterialTarget("owner", 0, "Ribbon"),
                        null,
                        new VfxManifest.Vec2(-0.25f, 0.35f),
                        null,
                        null)));
        VfxModelCatalog catalog = new VfxModelCatalog(List.of(), List.of("Ribbon"), List.of());
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        VfxMaterialSnapshot snap = VfxMaterialEvaluator.evaluate(
                "owner", plan, frameState("scroll", 1.0f, 0.0f, 0.0f, 0.0f), 2.0,
                false, VfxManifest.PropBlend.SURFACE, true, p -> 1, new VfxDiagnostic.Collector());
        assertTrue(snap.hasNonOpacityOverride());
        assertEquals(0.5f, snap.resolve(0).uvOffsetX(), EPS);
        assertEquals(0.7f, snap.resolve(0).uvOffsetY(), EPS);
    }

    @Test
    void d1EmissionConvertsSrgbLinearClampsAt8AndDisablesMissingMask() {
        VfxManifest manifest = new VfxManifest(
                1, "actor.pmx", "vfx.json", Map.of(),
                List.of(
                        new VfxManifest.MaterialOverrideEffect(
                                "e1",
                                new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.0f),
                                new VfxManifest.MaterialTarget("owner", 0, "Rune"),
                                new VfxManifest.EmissionDef(null, VfxManifest.Rgb.WHITE, new VfxManifest.ConstantScalar(6.0f)),
                                null, null, null),
                        new VfxManifest.MaterialOverrideEffect(
                                "e2",
                                new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.0f),
                                new VfxManifest.MaterialTarget("owner", 0, "Rune"),
                                new VfxManifest.EmissionDef(null, VfxManifest.Rgb.WHITE, new VfxManifest.ConstantScalar(6.0f)),
                                null, null, null),
                        new VfxManifest.MaterialOverrideEffect(
                                "missing_mask",
                                new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.0f),
                                new VfxManifest.MaterialTarget("owner", 0, "Rune"),
                                new VfxManifest.EmissionDef("textures/missing.png", VfxManifest.Rgb.WHITE, new VfxManifest.ConstantScalar(4.0f)),
                                null, null, null)));
        VfxModelCatalog catalog = new VfxModelCatalog(List.of(), List.of("Rune"), List.of());
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());
        VfxDiagnostic.Collector diags = new VfxDiagnostic.Collector();

        VfxRuntimePorts.FrameState frame = new VfxRuntimePorts.FrameState(
                new OwnerKey(1L, UUID.randomUUID(), 1L), 0.0, 0L, 0L, 0L,
                Map.of(
                        "e1", snap("e1", 1.0f, 0.0f, 0.0f, 0.0f),
                        "e2", snap("e2", 1.0f, 0.0f, 0.0f, 0.0f),
                        "missing_mask", snap("missing_mask", 1.0f, 0.0f, 0.0f, 0.0f)));
        VfxMaterialSnapshot evaluated = VfxMaterialEvaluator.evaluate(
                "owner", plan, frame, 0.0, false, VfxManifest.PropBlend.SURFACE, true, p -> 0, diags);

        VfxMaterialSnapshot.MaterialOverride ov = evaluated.resolve(0);
        // 6 + 6 = 12 clamped to 8.0
        assertEquals(8.0f, ov.baseEmissionR(), EPS);
        assertEquals(8.0f, ov.baseEmissionG(), EPS);
        assertEquals(8.0f, ov.baseEmissionB(), EPS);
        assertNull(ov.mask0(), "Missing mask must NOT fall back to unmasked emission");
        assertTrue(diags.hasCode(VfxDiagnostic.Code.TARGET_UNVERIFIED));
    }

    @Test
    void d2DissolveFadeOutDoesNotFlashBackAndCapabilityGateDisablesOnlyDissolve() {
        VfxManifest manifest = new VfxManifest(
                1, "actor.pmx", "vfx.json", Map.of(),
                List.of(
                        new VfxManifest.MaterialOverrideEffect(
                                "mat_fade",
                                new VfxManifest.StateWhen(VfxManifest.StateSignal.ALWAYS, 0.0f, 0.5f),
                                new VfxManifest.MaterialTarget("owner", 0, "Box"),
                                new VfxManifest.EmissionDef(null, VfxManifest.Rgb.WHITE, new VfxManifest.ConstantScalar(2.0f)),
                                null,
                                new VfxManifest.DissolveDef(
                                        "textures/noise.png",
                                        new VfxManifest.CurveScalar(VfxManifest.CurveDriver.FADE_OUT, 0.0f, 1.0f),
                                        0.08f,
                                        VfxManifest.Rgb.WHITE),
                                null)));
        VfxModelCatalog catalog = new VfxModelCatalog(List.of(), List.of("Box"), List.of());
        VfxPlanBinder.BoundPlan plan = VfxPlanBinder.bind(manifest, catalog, null, VfxFeatureGate.ALL_ENABLED, List.of());

        // Near end of fade_out: g=0.05, fadeOutProgress=0.95 -> threshold MUST stay 0.95 (NOT 0.95 * 0.05 = 0.0475!)
        VfxRuntimePorts.FrameState frame = frameState("mat_fade", 0.05f, 1.0f, 0.95f, 0.0f);
        VfxMaterialSnapshot supported = VfxMaterialEvaluator.evaluate(
                "owner", plan, frame, 0.0, false, VfxManifest.PropBlend.SURFACE, true, p -> 9, new VfxDiagnostic.Collector());
        assertTrue(supported.resolve(0).dissolveEnabled());
        assertEquals(0.95f, supported.resolve(0).dissolveThreshold(), EPS);

        // When dissolve capability is unverified, disable ONLY dissolve while preserving emission!
        VfxDiagnostic.Collector diags = new VfxDiagnostic.Collector();
        VfxMaterialSnapshot gated = VfxMaterialEvaluator.evaluate(
                "owner", plan, frame, 0.0, false, VfxManifest.PropBlend.SURFACE, false, p -> 9, diags);
        assertFalse(gated.resolve(0).dissolveEnabled());
        assertTrue(gated.resolve(0).hasEmission());
        assertTrue(diags.hasCode(VfxDiagnostic.Code.TARGET_UNVERIFIED));
    }

    @Test
    void e4GlStateGuardRestoresOnExceptionAndIsIdempotent() {
        VfxGlStateGuard.Snapshot initial = new VfxGlStateGuard.Snapshot(
                3, 4, new int[]{0x8CE0}, new int[]{0, 0, 1280, 720},
                11, 22, 33, 44, 0x84C0, new int[]{5, 6}, new int[]{7, 8},
                9, new VfxGlStateGuard.SsboRange[]{new VfxGlStateGuard.SsboRange(10, 16, 256)},
                new VfxGlStateGuard.BlendSlot[]{new VfxGlStateGuard.BlendSlot(true, 1, 1, 2, 3, 4, 5, true, true, true, true)},
                true, 0x0203, true, true, 0x0405, false, new int[]{0, 0, 100, 100});
        AtomicReference<VfxGlStateGuard.Snapshot> restored = new AtomicReference<>();
        int[] restoreCalls = {0};
        VfxGlStateGuard.GlOps ops = new VfxGlStateGuard.GlOps() {
            @Override public VfxGlStateGuard.Snapshot capture(int t, int s, int b) { return initial; }
            @Override public void restore(VfxGlStateGuard.Snapshot snapshot) {
                restoreCalls[0]++;
                restored.set(snapshot);
            }
        };

        VfxGlStateGuard guard = VfxGlStateGuard.pushWith(ops, 2, 1, 1);
        assertThrows(IllegalStateException.class, () -> {
            try (VfxGlStateGuard g = guard) {
                throw new IllegalStateException("simulated mid-draw failure");
            }
        });
        guard.close(); // idempotent
        assertEquals(1, restoreCalls[0]);
        assertSame(initial, restored.get());
    }

    @Test
    void shaderContractsPreserveVfxEnabledZeroAndEarlyDissolveParity() {
        String vfxGlsl = AssetsUtil.getAssetsAsString("shader/vfx_surface.glsl");
        String mainFrag = AssetsUtil.getAssetsAsString("shader/toon_main_body.frag.glsl");
        String outlineFrag = AssetsUtil.getAssetsAsString("shader/toon_outline_body.frag.glsl");
        assertNotNull(vfxGlsl);
        assertNotNull(mainFrag);
        assertNotNull(outlineFrag);

        assertTrue(vfxGlsl.contains("if (t >= 1.0)"));
        assertTrue(vfxGlsl.contains("if (t <= 0.0)"));
        assertTrue(vfxGlsl.contains("VfxEnabled == 0"));
        assertTrue(mainFrag.contains("/* VFX_SURFACE */"));
        assertTrue(outlineFrag.contains("/* VFX_SURFACE */"));

        // Dissolve in main frag MUST execute before AlphaPass, ToonTransparencyMode, and SkinGlowCapture.
        int mainDissolve = mainFrag.indexOf("vfxTestDissolve(");
        assertTrue(mainDissolve > 0);
        assertTrue(mainDissolve < mainFrag.indexOf("if (AlphaPass == 1"));
        assertTrue(mainDissolve < mainFrag.indexOf("if (ToonTransparencyMode != 0)"));
        assertTrue(mainDissolve < mainFrag.indexOf("if (SkinGlowCapture != 0)"));

        // Dissolve in outline frag MUST execute before BODY_MASK and OcclusionPass.
        int outlineDissolve = outlineFrag.indexOf("vfxTestDissolve(");
        assertTrue(outlineDissolve > 0);
        assertTrue(outlineDissolve < outlineFrag.indexOf("if (OutlineRegion == 1)"));
        assertTrue(outlineDissolve < outlineFrag.indexOf("if (OcclusionPass)"));
    }

    @Test
    void materialScopeRestoresPreviousOnException() {
        assertNull(VfxMaterialScope.current());
        VfxMaterialSnapshot owner = new VfxMaterialSnapshot(Map.of(), false, VfxManifest.PropBlend.ALPHA, false, false);
        VfxMaterialSnapshot prop = new VfxMaterialSnapshot(Map.of(), true, VfxManifest.PropBlend.ADDITIVE, true, false);
        try (VfxMaterialScope s1 = VfxMaterialScope.open(owner)) {
            assertSame(owner, VfxMaterialScope.current());
            assertThrows(RuntimeException.class, () -> {
                try (VfxMaterialScope s2 = VfxMaterialScope.open(prop)) {
                    assertSame(prop, VfxMaterialScope.current());
                    throw new RuntimeException("boom");
                }
            });
            assertSame(owner, VfxMaterialScope.current());
        }
        assertNull(VfxMaterialScope.current());
    }

    @Test
    void poseReaderBatchCachesByCompletedEvalRevisionAndFallsBackOnOldDll() {
        AtomicInteger batchCalls = new AtomicInteger();
        Matrix4f expectedBone = new Matrix4f().translation(2.0f, 3.0f, 4.0f);
        NativeModelQueryPort batchPort = new TestQueryPort(true, "[\"Root\"]", List.of("Glow", "Group")) {
            @Override
            public int copyVfxPose(long model, int[] bones, int[] raw, int[] eff, ByteBuffer out, int byteLength) {
                batchCalls.incrementAndGet();
                out.order(ByteOrder.LITTLE_ENDIAN);
                expectedBone.get(0, out);
                out.putFloat(64, 0.2f); // raw Glow
                out.putFloat(68, 0.5f); // effective Glow
                return 72;
            }
        };
        VfxPoseReader reader = new VfxPoseReader(dummyMatrixPort(expectedBone), batchPort);
        Object modelId = new Object();
        VfxPoseReader.BatchPoseResult r1 = reader.readBatchPose(
                10L, modelId, 1L, "actor.pmx", List.of("Root"), List.of("Glow"), List.of("Glow"));
        VfxPoseReader.BatchPoseResult r2 = reader.readBatchPose(
                10L, modelId, 1L, "actor.pmx", List.of("Root"), List.of("Glow"), List.of("Glow"));
        assertTrue(r1.valid() && r1.morphsAvailable());
        assertEquals(1, batchCalls.get(), "Same completedEvaluationRevision must reuse cached batch");
        assertEquals(0.2f, r1.rawMorphs().get("Glow"), EPS);
        assertEquals(0.5f, r1.effectiveMorphs().get("Glow"), EPS);
        assertEquals(r1, r2);
        assertEquals(2.0f, r1.bones().get("Root").m30(), EPS);

        // Old DLL fallback: bones work via getPropBonePose; morphs report MORPH_UNAVAILABLE (never raw fallback).
        VfxPoseReader oldReader = new VfxPoseReader(
                dummyMatrixPort(expectedBone),
                new TestQueryPort(false, "[\"Root\"]", List.of("Glow")));
        VfxPoseReader.BatchPoseResult fallback = oldReader.readBatchPose(
                10L, new Object(), 1L, "actor.pmx", List.of("Root"), List.of("Glow"), List.of("Glow"));
        assertTrue(fallback.valid());
        assertFalse(fallback.morphsAvailable());
        assertEquals(2.0f, fallback.bones().get("Root").m30(), EPS);
        assertTrue(fallback.rawMorphs().isEmpty());
        assertTrue(fallback.effectiveMorphs().isEmpty());
        assertTrue(oldReader.diagnostics().hasCode(VfxDiagnostic.Code.MORPH_UNAVAILABLE));

        // Negative return code discards entire packet atomically.
        VfxPoseReader failReader = new VfxPoseReader(
                dummyMatrixPort(expectedBone),
                new TestQueryPort(true, "[\"Root\"]", List.of("Glow")) {
                    @Override
                    public int copyVfxPose(long model, int[] bones, int[] raw, int[] eff, ByteBuffer out, int byteLength) {
                        return -6;
                    }
                });
        VfxPoseReader.BatchPoseResult failed = failReader.readBatchPose(
                10L, new Object(), 1L, "actor.pmx", List.of("Root"), List.of("Glow"), List.of());
        assertFalse(failed.valid());
        assertTrue(failed.bones().isEmpty());
        assertTrue(failed.rawMorphs().isEmpty());
    }

    private static NativeMatrixPort dummyMatrixPort(Matrix4f mat) {
        return new NativeMatrixPort() {
            @Override public long createMatrix() { return 0; }
            @Override public void deleteMatrix(long matrixHandle) { }
            @Override public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) { }
            @Override public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) { return false; }
            @Override public boolean getPropBonePose(long model, int index, ByteBuffer matrices) {
                matrices.order(ByteOrder.LITTLE_ENDIAN);
                mat.get(0, matrices);
                return true;
            }
        };
    }

    private static class TestQueryPort implements NativeModelQueryPort {
        private final boolean batch;
        private final String boneJson;
        private final List<String> morphs;
        TestQueryPort(boolean batch, String boneJson, List<String> morphs) {
            this.batch = batch; this.boneJson = boneJson; this.morphs = morphs;
        }
        @Override public boolean supportsVfxPoseBatch() { return batch; }
        @Override public int getMaterialCount(long modelHandle) { return 0; }
        @Override public int getBoneCount(long modelHandle) { return 0; }
        @Override public long getVertexCount(long modelHandle) { return 0; }
        @Override public long getIndexCount(long modelHandle) { return 0; }
        @Override public String getBoneNames(long modelHandle) { return boneJson; }
        @Override public int copyBonePositionsToBuffer(long modelHandle, ByteBuffer targetBuffer) { return 0; }
        @Override public int copyRealtimeUvsToBuffer(long modelHandle, ByteBuffer targetBuffer) { return 0; }
        @Override public int getVertexMorphCount(long modelHandle) { return 0; }
        @Override public int getUvMorphCount(long modelHandle) { return 0; }
        @Override public long getGpuMorphOffsetsSize(long modelHandle) { return 0; }
        @Override public long getGpuUvMorphOffsetsSize(long modelHandle) { return 0; }
        @Override public int getMorphCount(long modelHandle) { return morphs.size(); }
        @Override public String getMorphName(long modelHandle, int morphIndex) { return morphs.get(morphIndex); }
        @Override public String getMaterialName(long modelHandle, int materialIndex) { return ""; }
        @Override public boolean isMaterialVisible(long modelHandle, int materialIndex) { return false; }
    }

    private static VfxRuntimePorts.FrameState frameState(String id, float alpha, float progress, float fadeOut, float morphW) {
        return new VfxRuntimePorts.FrameState(
                new OwnerKey(1L, UUID.randomUUID(), 1L), 0.0, 0L, 0L, 0L,
                Map.of(id, snap(id, alpha, progress, fadeOut, morphW)));
    }

    private static VfxRuntimePorts.EffectSnapshot snap(String id, float alpha, float progress, float fadeOut, float morphW) {
        return new VfxRuntimePorts.EffectSnapshot(id, VfxTimeline.Phase.ACTIVE, true, alpha, null, progress, fadeOut, morphW, 1L, 0);
    }
}
