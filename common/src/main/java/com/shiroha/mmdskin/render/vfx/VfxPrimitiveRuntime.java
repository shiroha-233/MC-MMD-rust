package com.shiroha.mmdskin.render.vfx;

import com.mojang.blaze3d.systems.RenderSystem;
import com.shiroha.mmdskin.config.VfxSettings;
import com.shiroha.mmdskin.player.vfx.PlayerVfxBinding;
import com.shiroha.mmdskin.render.pipeline.RenderFrameClock;
import com.shiroha.mmdskin.vfx.*;
import com.shiroha.mmdskin.vfx.bedrock.BedrockParticleImporter;
import com.shiroha.mmdskin.vfx.simulation.ParticlePool;
import com.shiroha.mmdskin.vfx.simulation.RibbonHistory;
import org.joml.Matrix4d;
import org.joml.Matrix4f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Owner-scoped simulation and geometry submission for particle emitters and ribbon trails.
 * All methods run on the render thread. Simulation timestamps remain idempotent across views.
 */
final class VfxPrimitiveRuntime {
    private static final Map<OwnerKey, OwnerState> OWNERS = new HashMap<>();
    private static final int MAX_PARTICLE_FLOATS = VfxLimits.MAX_PARTICLES_PER_OWNER * ParticlePool.INSTANCE_FLOATS;
    private static final int MAX_RIBBON_FLOATS = VfxLimits.MAX_TRAIL_SEGMENTS * RibbonHistory.SECTION_FLOATS;
    private static final VfxParticleBatch PARTICLE_BATCH = new VfxParticleBatch();
    private static long budgetFrame = Long.MIN_VALUE;
    private static int frameParticles;
    private static int frameTrails;

    private VfxPrimitiveRuntime() {
    }

    static void render(PlayerVfxBinding binding, VfxSocketFrame sockets,
                       VfxRuntimePorts.FrameState frame, float ownerAlpha, Matrix4f previewView) {
        if (binding == null || sockets == null || frame == null || binding.plan() == null) return;
        long frameId = RenderFrameClock.current();
        if (budgetFrame != frameId) {
            budgetFrame = frameId;
            frameParticles = 0;
            frameTrails = 0;
        }
        OwnerState owner = OWNERS.computeIfAbsent(binding.ownerKey(), ignored -> new OwnerState());
        PARTICLE_BATCH.reset();
        Set<String> currentIds = new HashSet<>();
        int particleLimit = Math.max(0, Math.min(VfxSettings.particleLimit(), VfxLimits.MAX_PARTICLES_PER_OWNER));
        int trailLimit = Math.max(0, Math.min(VfxSettings.trailLimit(), VfxLimits.MAX_TRAILS_PER_OWNER));

        for (VfxPlanBinder.BoundEffect bound : binding.plan().effects().values()) {
            if (!bound.isUsable()) continue;
            VfxManifest.EffectDef def = bound.def();
            VfxRuntimePorts.EffectSnapshot snapshot = frame.effect(def.id());
            if (snapshot == null) continue;
            if (def instanceof VfxManifest.ParticleEmitterEffect particle) {
                currentIds.add(particle.id());
                ParticleState state = owner.particles.get(particle.id());
                if (state == null) {
                    state = createParticleState(binding, particle, particleLimit);
                    if (state != null) owner.particles.put(particle.id(), state);
                }
                if (state == null) continue;
                Matrix4d socket = sockets.resolve(particle.socket(), 0, 0, 0);
                if (socket == null) continue;
                float alpha = clamp01(ownerAlpha * snapshot.alpha());
                state.pool.setAlphaMultiplier(alpha);
                boolean active = snapshot.phase() == VfxTimeline.Phase.ACTIVE;
                int free = Math.max(0, Math.min(particleLimit, VfxLimits.MAX_PARTICLES_GLOBAL - frameParticles));
                if (snapshot.visible() && snapshot.generation() != state.generation) {
                    state.generation = snapshot.generation();
                    state.pool.resetEmission();
                    if (particle.emitter() != null && particle.emitter().burst() != null) {
                        state.pool.triggerBurst(socket, binding.instance().activeStartTime(particle.id()),
                                frame.timeSeconds(), particle.emitter().burst(), free);
                    }
                }
                if (snapshot.visible()) state.pool.update(frame.timeSeconds(), socket, active, free);
                if (state.texture == 0) {
                    state.texture = VfxTextureResolver.resolve(binding.ownerKey(), binding.actorRoot(),
                            binding.ownerModelName(), state.texturePath);
                }
                if (state.texture > 0 && state.pool.liveCount() > 0
                        && frameParticles + state.pool.liveCount() <= VfxLimits.MAX_PARTICLES_GLOBAL) {
                    PARTICLE_BATCH.add(state.pool, state.texture, state.blend, 0, 0, 0);
                    frameParticles += state.pool.liveCount();
                }
            } else if (def instanceof VfxManifest.RibbonTrailEffect trail) {
                currentIds.add(trail.id());
                TrailState state = owner.trails.get(trail.id());
                if (state == null) {
                    if (owner.trails.size() >= trailLimit) continue;
                    state = new TrailState(trail);
                    owner.trails.put(trail.id(), state);
                }
                Matrix4d start = sockets.resolve(trail.socketStart(), 0, 0, 0);
                Matrix4d end = sockets.resolve(trail.socketEnd(), 0, 0, 0);
                boolean visible = snapshot.visible() && start != null && end != null;
                state.history.setAlphaMultiplier(clamp01(ownerAlpha * snapshot.alpha()));
                state.history.sample(frame.timeSeconds(), start, end,
                        snapshot.phase() == VfxTimeline.Phase.ACTIVE, visible,
                        sockets.generation(trail.socketStart()));
                state.history.evaluate(frame.timeSeconds());
                if (state.texture == 0) {
                    state.texture = VfxTextureResolver.resolve(binding.ownerKey(), binding.actorRoot(),
                            binding.ownerModelName(), trail.texture());
                }
                int vertices = state.history.vertexCount();
                if (state.texture > 0 && vertices >= 4
                        && frameTrails < VfxLimits.MAX_TRAILS_GLOBAL) {
                    state.history.writeStripVertices(state.data, 0, 0, 0, 0);
                    frameTrails++;
                    state.draw(frameView(previewView), projection(), trail.blend(), state.texture, vertices);
                }
            }
        }
        for (String id : owner.particles.keySet().toArray(String[]::new)) {
            if (!currentIds.contains(id)) owner.particles.remove(id).clear();
        }
        for (String id : owner.trails.keySet().toArray(String[]::new)) {
            if (!currentIds.contains(id)) owner.trails.remove(id).clear();
        }
        Matrix4f view = frameView(previewView);
        Matrix4f projection = projection();
        PARTICLE_BATCH.flush(view, projection, (v, p, texture, blend, data, count) ->
                VfxGeometryRenderer.drawParticles(v, p, texture, blend, data, count));
    }

    private static Matrix4f frameView(Matrix4f previewView) {
        return previewView != null ? new Matrix4f(previewView) : new Matrix4f(RenderSystem.getModelViewMatrix());
    }

    private static Matrix4f projection() {
        return new Matrix4f(RenderSystem.getProjectionMatrix());
    }

    private static ParticleState createParticleState(PlayerVfxBinding binding,
                                                      VfxManifest.ParticleEmitterEffect effect, int limit) {
        if (limit <= 0) return null;
        VfxManifest.EmitterDef emitter = effect.emitter();
        String texture = emitter == null ? "" : emitter.texture();
        if (effect.isBedrock() && binding.plan().prepared() != null) {
            BedrockParticleImporter.Result imported = binding.plan().prepared().particle(effect.bedrockPath());
            if (imported != null && imported.usable() && imported.emitterDef() != null) {
                emitter = imported.emitterDef();
                texture = imported.texturePath();
            }
        }
        if (emitter == null) return null;
        return new ParticleState(new ParticlePool(Math.min(limit, VfxLimits.MAX_PARTICLES_PER_OWNER),
                emitter, com.shiroha.mmdskin.vfx.simulation.StableRandom.mixSeed(
                        binding.ownerKey().hashCode(), effect.id().hashCode())),
                emitter.blend(), texture);
    }

    private static float clamp01(float value) {
        return Float.isFinite(value) ? Math.max(0, Math.min(1, value)) : 0;
    }

    static void release(OwnerKey ownerKey) {
        OwnerState state = OWNERS.remove(ownerKey);
        if (state != null) state.clear();
    }

    static void clear() {
        for (OwnerState state : OWNERS.values()) state.clear();
        OWNERS.clear();
        PARTICLE_BATCH.reset();
        VfxGeometryRenderer.release();
        budgetFrame = Long.MIN_VALUE;
        frameParticles = frameTrails = 0;
    }

    private static final class OwnerState {
        final Map<String, ParticleState> particles = new HashMap<>();
        final Map<String, TrailState> trails = new HashMap<>();
        void clear() {
            for (ParticleState state : particles.values()) state.clear();
            for (TrailState state : trails.values()) state.clear();
            particles.clear(); trails.clear();
        }
    }

    private static final class ParticleState {
        final ParticlePool pool;
        final VfxManifest.BlendMode blend;
        final String texturePath;
        int texture;
        long generation = Long.MIN_VALUE;
        ParticleState(ParticlePool pool, VfxManifest.BlendMode blend, String texturePath) {
            this.pool = pool; this.blend = blend; this.texturePath = texturePath;
        }
        void clear() { pool.clear(); }
    }

    private static final class TrailState {
        final RibbonHistory history;
        final float[] data = new float[MAX_RIBBON_FLOATS];
        int texture;
        TrailState(VfxManifest.RibbonTrailEffect effect) {
            history = new RibbonHistory(effect);
        }
        void draw(Matrix4f view, Matrix4f projection, VfxManifest.BlendMode blend, int texture, int vertices) {
            VfxGeometryRenderer.drawRibbon(view, projection, texture, blend, data, vertices);
        }
        void clear() { history.clear(); }
    }
}
