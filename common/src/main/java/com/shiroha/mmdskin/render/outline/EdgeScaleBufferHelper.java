package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import org.lwjgl.system.MemoryUtil;

/** 加载并规范化 PMX 每顶点描边倍率（edge_scale）缓冲；全零模型自动回退至均匀 1.0。 */
public final class EdgeScaleBufferHelper {
    private EdgeScaleBufferHelper() { }

    public static ByteBuffer loadDirect(NativeRenderBackendPort backend, long model, int vertexCount) {
        int count = Math.max(1, vertexCount);
        ByteBuffer buffer = MemoryUtil.memAlloc(count * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        try {
            fill(backend, model, vertexCount, buffer);
            return buffer;
        } catch (RuntimeException | Error failure) {
            MemoryUtil.memFree(buffer);
            throw failure;
        }
    }

    public static ByteBuffer loadHeapDirect(NativeRenderBackendPort backend, long model, int vertexCount) {
        int count = Math.max(1, vertexCount);
        ByteBuffer buffer = ByteBuffer.allocateDirect(count * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        fill(backend, model, vertexCount, buffer);
        return buffer;
    }

    static void fill(NativeRenderBackendPort backend, long model, int vertexCount, ByteBuffer buffer) {
        if (vertexCount <= 0 || backend == null) {
            buffer.putFloat(0, 1.0f);
            buffer.position(0).limit(buffer.capacity());
            return;
        }
        buffer.clear().limit(vertexCount * Float.BYTES);
        int copied = backend.copyVertexEdgeScalesToBuffer(model, buffer, vertexCount);
        FloatBuffer floats = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        boolean anyPositive = false;
        if (copied == vertexCount) {
            for (int i = 0; i < vertexCount; i++) {
                float v = floats.get(i);
                float clean = Float.isFinite(v) ? Math.max(0.0f, Math.min(4.0f, v)) : 1.0f;
                if (clean != v) floats.put(i, clean);
                if (clean > 0.0001f) anyPositive = true;
            }
        }
        if (!anyPositive) {
            for (int i = 0; i < vertexCount; i++) {
                floats.put(i, 1.0f);
            }
        }
        buffer.position(0).limit(vertexCount * Float.BYTES);
    }
}
