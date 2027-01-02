package com.shiroha.mmdskin.render.vfx;

import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest.BlendMode;
import com.shiroha.mmdskin.vfx.simulation.ParticlePool;
import org.joml.Matrix4f;

import static com.shiroha.mmdskin.vfx.simulation.ParticlePool.INSTANCE_FLOATS;

/** Bounded scratch for one view and render target. Transparent runs only merge after depth ordering. */
final class VfxParticleBatch {
    @FunctionalInterface interface Sink {
        void draw(Matrix4f view, Matrix4f projection, int texture, BlendMode blend, float[] instances, int count);
    }

    private static final int LIMIT = VfxLimits.MAX_PARTICLES_PER_OWNER;
    private final float[] data = new float[LIMIT * INSTANCE_FLOATS];
    private final float[] run = new float[LIMIT * INSTANCE_FLOATS];
    private final int[] textures = new int[LIMIT];
    private final BlendMode[] modes = new BlendMode[LIMIT];
    private final float[] depth = new float[LIMIT];
    private final int[] order = new int[LIMIT];
    private int count;

    void reset() { count = 0; }

    void add(ParticlePool pool, int texture, BlendMode mode, double x, double y, double z) {
        if (texture <= 0) return;
        int n = pool.writeInstances(data, count * INSTANCE_FLOATS, x, y, z);
        for (int i = 0; i < n; i++) {
            modes[count] = mode;
            textures[count++] = texture;
        }
    }

    int flush(Matrix4f view, Matrix4f projection, Sink sink) {
        for (int i = 0; i < count; i++) {
            int base = i * INSTANCE_FLOATS;
            depth[i] = view.m02() * data[base] + view.m12() * data[base + 1] + view.m22() * data[base + 2];
            int at = i;
            while (at > 0 && precedes(i, order[at - 1])) {
                order[at] = order[at - 1];
                at--;
            }
            order[at] = i;
        }
        int calls = 0;
        for (int start = 0; start < count;) {
            int first = order[start];
            int end = start;
            while (end < count && modes[order[end]] == modes[first] && textures[order[end]] == textures[first]) {
                System.arraycopy(data, order[end] * INSTANCE_FLOATS, run, (end - start) * INSTANCE_FLOATS, INSTANCE_FLOATS);
                end++;
            }
            sink.draw(view, projection, textures[first], modes[first], run, end - start);
            calls++;
            start = end;
        }
        count = 0;
        return calls;
    }

    private boolean precedes(int a, int b) {
        if (modes[a] == BlendMode.CUTOUT || modes[b] == BlendMode.CUTOUT) {
            if (modes[a] != modes[b]) return modes[a] == BlendMode.CUTOUT;
            return textures[a] < textures[b];
        }
        // View-space Z is more negative farther from the camera.
        return depth[a] < depth[b];
    }
}
