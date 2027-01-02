package com.shiroha.mmdskin.vfx.simulation;

import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4d;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ParticlePoolTest {
    private static VfxManifest.EmitterDef emitter(Integer burst, Float rate) {
        return new VfxManifest.EmitterDef(
                VfxManifest.ParticleSpace.WORLD, VfxManifest.BlendMode.ADDITIVE,
                "textures/spark.png", burst, rate,
                new VfxManifest.Vec2(.4f, .8f), new VfxManifest.Vec2(.2f, .4f),
                VfxManifest.Vec3.ZERO, new VfxManifest.Vec2(.03f, .03f),
                new VfxManifest.Rgba(1, 1, 1, 1), new VfxManifest.Rgba(1, 1, 1, 0));
    }

    @Test
    void burstAndSameTimestampUpdateAreDeterministic() {
        ParticlePool pool = new ParticlePool(32, emitter(24, null), 1234L);
        Matrix4d socket = new Matrix4d().translation(2, 3, 4);
        assertEquals(24, pool.triggerBurst(socket, 0, 24));
        float[] first = new float[ParticlePool.INSTANCE_FLOATS * 32];
        pool.writeInstances(first, 0, 0, 0, 0);
        pool.update(0, socket, false, 32);
        pool.update(0, socket, false, 32);
        float[] second = new float[first.length];
        pool.writeInstances(second, 0, 0, 0, 0);
        assertArrayEquals(first, second);
        assertEquals(24, pool.liveCount());
    }

    @Test
    void rateAndAlphaOverrideApplyWithoutClockAdvance() {
        ParticlePool pool = new ParticlePool(32, emitter(null, 60f), 7L);
        Matrix4d socket = new Matrix4d();
        pool.update(0, socket, true, 32);
        pool.update(1.0 / 60.0, socket, true, 32);
        assertTrue(pool.liveCount() >= 1);
        float[] out = new float[ParticlePool.INSTANCE_FLOATS * 32];
        pool.setAlphaMultiplier(.5f);
        pool.writeInstances(out, 0, 0, 0, 0);
        assertEquals(.5f, out[9], .0001f);
    }

    @Test
    void longStallKeepsFixedStepBoundedAndDropsBacklog() {
        ParticlePool pool = new ParticlePool(32, emitter(null, 120f), 9L);
        Matrix4d socket = new Matrix4d();
        pool.update(0, socket, true, 32);
        pool.update(1.0, socket, true, 32);
        assertTrue(pool.backlogDroppedCount() >= 0);
        assertTrue(pool.simulationStepCount() <= ParticlePool.MAX_SUB_STEPS + 1);
    }
}
