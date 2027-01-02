package com.shiroha.mmdskin.render.outline;

import com.shiroha.mmdskin.bridge.runtime.NativeRenderBackendPort;
import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class EdgeScaleBufferHelperTest {

    @FunctionalInterface
    private interface EdgeScaleCopier {
        int copy(long model, ByteBuffer target, int vertexCount);
    }

    private static NativeRenderBackendPort stubBackend(EdgeScaleCopier copier) {
        return (NativeRenderBackendPort) Proxy.newProxyInstance(
                NativeRenderBackendPort.class.getClassLoader(),
                new Class<?>[]{NativeRenderBackendPort.class},
                (proxy, method, args) -> {
                    if ("copyVertexEdgeScalesToBuffer".equals(method.getName())) {
                        return copier.copy((Long) args[0], (ByteBuffer) args[1], (Integer) args[2]);
                    }
                    return 0;
                });
    }

    @Test
    void sanitizesPerVertexEdgeScalesAndFallsBackToUniformOneWhenAllZero() {
        NativeRenderBackendPort mixedBackend = stubBackend((model, target, vertexCount) -> {
            FloatBuffer fb = target.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            fb.put(0, 0.0f);
            fb.put(1, 0.65f);
            fb.put(2, Float.NaN);
            fb.put(3, 9.5f);
            return vertexCount;
        });

        ByteBuffer mixed = EdgeScaleBufferHelper.loadHeapDirect(mixedBackend, 1L, 4);
        FloatBuffer mixedFloats = mixed.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        assertEquals(0.0f, mixedFloats.get(0), 1e-6f);
        assertEquals(0.65f, mixedFloats.get(1), 1e-6f);
        assertEquals(1.0f, mixedFloats.get(2), 1e-6f);
        assertEquals(4.0f, mixedFloats.get(3), 1e-6f);

        NativeRenderBackendPort allZeroBackend = stubBackend((model, target, vertexCount) -> {
            FloatBuffer fb = target.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
            for (int i = 0; i < vertexCount; i++) fb.put(i, 0.0f);
            return vertexCount;
        });

        ByteBuffer zeroFallback = EdgeScaleBufferHelper.loadHeapDirect(allZeroBackend, 1L, 3);
        FloatBuffer zeroFloats = zeroFallback.order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        for (int i = 0; i < 3; i++) {
            assertEquals(1.0f, zeroFloats.get(i), 1e-6f);
        }
    }
}
