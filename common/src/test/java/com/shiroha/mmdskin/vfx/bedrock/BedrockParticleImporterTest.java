package com.shiroha.mmdskin.vfx.bedrock;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class BedrockParticleImporterTest {
    @Test
    void compilesSteadyEmitterAndEvaluatesMolang() {
        String json = """
                {"format_version":"1.10.0","particle_effect":{"description":{
                  "identifier":"test:stars",
                  "basic_render_parameters":{"material":"particles_blend","texture":"textures/star"}},
                  "components":{
                    "minecraft:emitter_rate_steady":{"spawn_rate":12,"max_particles":32},
                    "minecraft:emitter_lifetime_looping":{"active_time":1,"sleep_time":0},
                    "minecraft:particle_initial_speed":0.2,
                    "minecraft:particle_lifetime_expression":{"max_lifetime":"math.random(0.4,0.8)"},
                    "minecraft:particle_appearance_billboard":{"size":[0.03,0.03],
                      "uv":{"texture_width":16,"texture_height":16,"uv":[0,0],"uv_size":[16,16]}}
                  }}}""";
        BedrockParticleImporter.Result result = BedrockParticleImporter.compileBytes(
                json.getBytes(StandardCharsets.UTF_8), "particles/run_stars.particle.json");
        assertTrue(result.usable(), result.diagnostics().toString());
        assertNotNull(result.emitterDef());
        assertEquals("textures/star.png", result.texturePath());
        BedrockEmitterRuntime runtime = result.newEmitterRuntime(42L);
        assertTrue(runtime.step(0.5, 32) > 0);
    }

    /**
     * A sub-step that ends exactly on a phase boundary must still emit what it earned. Emission is
     * accumulated while advancing, but the phase rollover used to reset the accumulator before the
     * drain ran, silently dropping that chunk's particles.
     */
    @Test
    void emitsSteadyRateWhenSubstepEndsExactlyOnLoopBoundary() {
        BedrockEmitterRuntime runtime = compile(
                "minecraft:emitter_rate_steady", "{\"spawn_rate\":12,\"max_particles\":32}",
                "minecraft:emitter_lifetime_looping", "{\"active_time\":1,\"sleep_time\":0}")
                .newEmitterRuntime(42L);
        // active_time = 1: one full sub-step crosses the cycle boundary.
        assertEquals(12, runtime.step(1.0, 32));
    }

    @Test
    void emitsSteadyRateWhenSubstepEndsOnSleepBoundary() {
        BedrockEmitterRuntime runtime = compile(
                "minecraft:emitter_rate_steady", "{\"spawn_rate\":12,\"max_particles\":32}",
                "minecraft:emitter_lifetime_looping", "{\"active_time\":1,\"sleep_time\":1}")
                .newEmitterRuntime(42L);
        assertEquals(12, runtime.step(1.0, 32));
    }

    @Test
    void emitsOnceLifetimeIntentsOnFinalSubstep() {
        BedrockEmitterRuntime runtime = compile(
                "minecraft:emitter_rate_instant", "{\"num_particles\":8}",
                "minecraft:emitter_lifetime_once", "{\"active_time\":1}")
                .newEmitterRuntime(42L);
        // ONCE stops spawning on the boundary; the burst earned in that chunk must still be granted.
        assertEquals(8, runtime.step(1.0, 32));
        assertFalse(runtime.spawningActive());
    }

    @Test
    void doesNotCarrySteadyBacklogAcrossLoopCycles() {
        BedrockEmitterRuntime runtime = compile(
                "minecraft:emitter_rate_steady", "{\"spawn_rate\":12,\"max_particles\":32}",
                "minecraft:emitter_lifetime_looping", "{\"active_time\":1,\"sleep_time\":0}")
                .newEmitterRuntime(42L);
        assertEquals(12, runtime.step(1.0, 32));
        // Next cycle starts fresh: only the second cycle's own 12 particles, not 24.
        assertEquals(12, runtime.step(1.0, 32));
    }

    private static BedrockParticleImporter.Result compile(String rateKey, String rateJson,
                                                          String lifetimeKey, String lifetimeJson) {
        String json = """
                {"format_version":"1.10.0","particle_effect":{"description":{
                  "identifier":"test:stars",
                  "basic_render_parameters":{"material":"particles_blend","texture":"textures/star"}},
                  "components":{
                    "%s":%s,
                    "%s":%s,
                    "minecraft:particle_appearance_billboard":{"size":[0.03,0.03],
                      "uv":{"texture_width":16,"texture_height":16,"uv":[0,0],"uv_size":[16,16]}}
                  }}}""".formatted(rateKey, rateJson, lifetimeKey, lifetimeJson);
        BedrockParticleImporter.Result result = BedrockParticleImporter.compileBytes(
                json.getBytes(StandardCharsets.UTF_8), "particles/run_stars.particle.json");
        assertTrue(result.usable(), result.diagnostics().toString());
        return result;
    }

    @Test
    void molangUsesDegreesAndShortCircuitsInvalidBranch() {
        MolangContext context = new MolangContext(1L);
        assertEquals(1.0, MolangExpression.compile("math.sin(90)").evaluate(context), 1e-6);
        assertEquals(1.0, MolangExpression.compile("1 || (1 / 0)").evaluate(context), 1e-6);
        assertEquals(0, context.faultCount());
    }

    @Test
    void functionArgumentsMapToTheSlotsEachArityReads() {
        MolangContext context = new MolangContext(1L);
        assertEquals(2.0, MolangExpression.compile("math.min(2, 5)").evaluate(context), 1e-6);
        assertEquals(5.0, MolangExpression.compile("math.max(2, 5)").evaluate(context), 1e-6);
        assertEquals(8.0, MolangExpression.compile("math.pow(2, 3)").evaluate(context), 1e-6);
        assertEquals(3.0, MolangExpression.compile("math.clamp(5, 1, 3)").evaluate(context), 1e-6);
        assertEquals(5.0, MolangExpression.compile("math.lerp(0, 10, 0.5)").evaluate(context), 1e-6);
        assertEquals(0, context.faultCount());
    }
}
