package com.shiroha.mmdskin.bridge.runtime;

import java.nio.ByteBuffer;

/** 文件职责：集中定义模型查询与调试读取相关的 native 能力。 */
public interface NativeModelQueryPort {

    NativeModelQueryPort NOOP = new NativeModelQueryPort() {
        @Override
        public int getMaterialCount(long modelHandle) {
            return 0;
        }

        @Override
        public int getBoneCount(long modelHandle) {
            return 0;
        }

        @Override
        public long getVertexCount(long modelHandle) {
            return 0L;
        }

        @Override
        public long getIndexCount(long modelHandle) {
            return 0L;
        }

        @Override
        public String getBoneNames(long modelHandle) {
            return "[]";
        }

        @Override
        public int copyBonePositionsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
            return 0;
        }

        @Override
        public int copyRealtimeUvsToBuffer(long modelHandle, ByteBuffer targetBuffer) {
            return 0;
        }

        @Override
        public int getVertexMorphCount(long modelHandle) {
            return 0;
        }

        @Override
        public int getUvMorphCount(long modelHandle) {
            return 0;
        }

        @Override
        public long getGpuMorphOffsetsSize(long modelHandle) {
            return 0L;
        }

        @Override
        public long getGpuUvMorphOffsetsSize(long modelHandle) {
            return 0L;
        }

        @Override
        public int getMorphCount(long modelHandle) {
            return 0;
        }

        @Override
        public String getMorphName(long modelHandle, int morphIndex) {
            return "";
        }

        @Override
        public String getMaterialName(long modelHandle, int materialIndex) {
            return "";
        }

        @Override
        public boolean isMaterialVisible(long modelHandle, int materialIndex) {
            return false;
        }
    };

    static NativeModelQueryPort noop() {
        return NOOP;
    }

    int getMaterialCount(long modelHandle);

    int getBoneCount(long modelHandle);

    long getVertexCount(long modelHandle);

    long getIndexCount(long modelHandle);

    String getBoneNames(long modelHandle);

    int copyBonePositionsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int copyRealtimeUvsToBuffer(long modelHandle, ByteBuffer targetBuffer);

    int getVertexMorphCount(long modelHandle);

    int getUvMorphCount(long modelHandle);

    long getGpuMorphOffsetsSize(long modelHandle);

    long getGpuUvMorphOffsetsSize(long modelHandle);

    int getMorphCount(long modelHandle);

    String getMorphName(long modelHandle, int morphIndex);

    String getMaterialName(long modelHandle, int materialIndex);

    boolean isMaterialVisible(long modelHandle, int materialIndex);

    default int getLodLevelCount(long modelHandle) {
        return 1;
    }

    default int getLodIndexCount(long modelHandle, int lodLevel) {
        return lodLevel == 0 ? (int) getIndexCount(modelHandle) : 0;
    }

    default int getLodActiveVertexCount(long modelHandle, int lodLevel) {
        return lodLevel == 0 ? (int) getVertexCount(modelHandle) : 0;
    }

    /** True only when the loaded native library advertises {@code CopyVfxPose} capability bit {@code 0x10}. */
    default boolean supportsVfxPoseBatch() {
        return false;
    }

    /**
     * Atomically reads bone globals (64B each) + raw morph weights (4B each) + effective morph weights (4B each).
     * Never silently falls back from effective to raw when unsupported.
     */
    default int copyVfxPose(long model, int[] boneIndices, int[] rawMorphIndices,
                            int[] effectiveMorphIndices, ByteBuffer out, int byteLength) {
        return -7;
    }
}
