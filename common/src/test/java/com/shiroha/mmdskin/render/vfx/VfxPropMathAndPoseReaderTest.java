package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.bridge.runtime.NativeMatrixPort;
import com.shiroha.mmdskin.bridge.runtime.NativeModelQueryPort;
import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class VfxPropMathAndPoseReaderTest {
    private static final float EPS = 1.0e-5f;

    @Test
    void c1OffsetAndRootScaleProduceExpectedWorldPositionWithoutHeldItemMultiplier() {
        Matrix4f ownerRootA = new Matrix4f().scale(0.09f);
        Matrix4f boneGlobalB = new Matrix4f().translation(1.0f, 2.0f, 3.0f);
        VfxManifest.Vec3 offset = new VfxManifest.Vec3(0.0f, 1.0f, 0.0f);
        VfxManifest.Vec3 rotDeg = VfxManifest.Vec3.ZERO;

        Matrix4f desired = VfxPropMath.computeDesiredPropPose(
                ownerRootA, boneGlobalB, offset, rotDeg, 1.0f, new Matrix4f());

        Vector3f origin = desired.transformPosition(new Vector3f(0.0f, 0.0f, 0.0f));
        assertEquals(0.09f, origin.x, EPS);
        assertEquals(0.27f, origin.y, EPS);
        assertEquals(0.27f, origin.z, EPS);

        // A unit vertex at (1, 0, 0) in prop PMX space must advance by 0.09 (scale 1.0 * root 0.09), NOT 0.9 (no 10x multiplier).
        Vector3f unitX = desired.transformPosition(new Vector3f(1.0f, 0.0f, 0.0f));
        assertEquals(0.18f, unitX.x, EPS);
        assertEquals(0.27f, unitX.y, EPS);
        assertEquals(0.27f, unitX.z, EPS);
    }

    @Test
    void c1RotationOrderIsXyzDegreesToRadiansOnceAndScaleAppliesIndependently() {
        Matrix4f local = VfxPropMath.computeLocalOffset(
                new VfxManifest.Vec3(0.0f, 0.0f, 0.0f),
                new VfxManifest.Vec3(0.0f, 90.0f, 0.0f),
                new Matrix4f());

        // +Z rotated +90 deg around Y goes to +X.
        Vector3f v = local.transformDirection(new Vector3f(0.0f, 0.0f, 1.0f));
        assertEquals(1.0f, v.x, EPS);
        assertEquals(0.0f, v.y, EPS);
        assertEquals(0.0f, v.z, EPS);

        Matrix4f desired = VfxPropMath.computeDesiredPropPose(
                new Matrix4f().scale(0.09f),
                new Matrix4f().translation(1.0f, 2.0f, 3.0f),
                new VfxManifest.Vec3(0.0f, 1.0f, 0.0f),
                new VfxManifest.Vec3(0.0f, 90.0f, 0.0f),
                2.5f,
                new Matrix4f());

        Vector3f origin = desired.transformPosition(new Vector3f());
        assertEquals(0.09f, origin.x, EPS);
        assertEquals(0.27f, origin.y, EPS);
        assertEquals(0.27f, origin.z, EPS);

        Vector3f edge = desired.transformPosition(new Vector3f(0.0f, 0.0f, 1.0f));
        assertEquals(0.09f + 0.09f * 2.5f, edge.x, EPS);
        assertEquals(0.27f, edge.y, EPS);
        assertEquals(0.27f, edge.z, EPS);
    }

    @Test
    void c2DecodesFirst64BytesColumnMajorWithoutTranspose() {
        Matrix4f expectedGlobal = new Matrix4f()
                .translation(3.0f, -4.0f, 5.5f)
                .rotateY((float) Math.toRadians(35.0));
        Matrix4f decoyLocal = new Matrix4f().translation(99.0f, 99.0f, 99.0f);
        Matrix4f decoyRest = new Matrix4f().translation(-55.0f, -55.0f, -55.0f);

        ByteBuffer packet = ByteBuffer.allocateDirect(192).order(ByteOrder.LITTLE_ENDIAN);
        expectedGlobal.get(0, packet);
        decoyLocal.get(64, packet);
        decoyRest.get(128, packet);

        Matrix4f decoded = VfxPoseReader.decodeGlobalMatrix(packet, new Matrix4f());
        assertEquals(0.0f, maxAbsDiff(expectedGlobal, decoded), 1.0e-6f);
    }

    @Test
    void c2MissingBoneReturnsFalseWithoutFallbackAndDeduplicatesDiagnostic() {
        AtomicInteger poseCalls = new AtomicInteger();
        NativeMatrixPort matrixPort = new StubMatrixPort() {
            @Override
            public boolean getPropBonePose(long model, int index, ByteBuffer matrices) {
                poseCalls.incrementAndGet();
                return false;
            }
        };
        NativeModelQueryPort queryPort = new StubQueryPort("[\"上半身2\",\"右手首\"]");
        VfxPoseReader reader = new VfxPoseReader(matrixPort, queryPort);

        Matrix4f sentinel = new Matrix4f().translation(7.0f, 8.0f, 9.0f);
        assertFalse(reader.readGlobalBoneMatrix(10L, new Object(), "model.pmx", "box", "chest", "不存在", sentinel));
        assertFalse(reader.readGlobalBoneMatrix(10L, new Object(), "model.pmx", "box", "chest", "不存在", sentinel));

        // Sentinel untouched — never fell back to right hand or origin.
        assertEquals(7.0f, sentinel.m30(), EPS);
        assertEquals(8.0f, sentinel.m31(), EPS);
        assertEquals(9.0f, sentinel.m32(), EPS);
        assertEquals(0, poseCalls.get());
        assertEquals(1, reader.diagnostics().size());
        assertTrue(reader.diagnostics().hasCode(VfxDiagnostic.Code.MISSING_BONE));
    }

    @Test
    void c2BoneCatalogCacheIsolatesReusedNativeHandleByIdentity() {
        AtomicInteger queryCount = new AtomicInteger();
        NativeModelQueryPort queryPort = new StubQueryPort("[\"A\",\"B\"]") {
            @Override
            public String getBoneNames(long modelHandle) {
                return queryCount.incrementAndGet() == 1 ? "[\"A\",\"B\"]" : "[\"B\",\"A\"]";
            }
        };
        VfxPoseReader reader = new VfxPoseReader(new StubMatrixPort(), queryPort);

        Object gen1 = new Object();
        Object gen2 = new Object();
        assertEquals(0, reader.boneIndex(42L, gen1, "A"));
        assertEquals(0, reader.boneIndex(42L, gen1, "A")); // cached hit
        assertEquals(1, reader.boneIndex(42L, gen2, "A")); // same handle, new model identity -> re-queried
        assertEquals(2, queryCount.get());
    }

    private static float maxAbsDiff(Matrix4f a, Matrix4f b) {
        float[] fa = new float[16];
        float[] fb = new float[16];
        a.get(fa);
        b.get(fb);
        float max = 0.0f;
        for (int i = 0; i < 16; i++) {
            max = Math.max(max, Math.abs(fa[i] - fb[i]));
        }
        return max;
    }

    private static class StubMatrixPort implements NativeMatrixPort {
        @Override public long createMatrix() { return 0; }
        @Override public void deleteMatrix(long matrixHandle) { }
        @Override public void populateHandMatrix(long modelHandle, long handMatrixHandle, boolean mainHand) { }
        @Override public boolean copyMatrixToBuffer(long matrixHandle, ByteBuffer targetBuffer) { return false; }
    }

    private static class StubQueryPort implements NativeModelQueryPort {
        private final String boneJson;
        StubQueryPort(String boneJson) { this.boneJson = boneJson; }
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
        @Override public int getMorphCount(long modelHandle) { return 0; }
        @Override public String getMorphName(long modelHandle, int morphIndex) { return ""; }
        @Override public String getMaterialName(long modelHandle, int materialIndex) { return ""; }
        @Override public boolean isMaterialVisible(long modelHandle, int materialIndex) { return false; }
    }
}
