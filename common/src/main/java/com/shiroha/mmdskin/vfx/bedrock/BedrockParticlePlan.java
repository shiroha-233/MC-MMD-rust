package com.shiroha.mmdskin.vfx.bedrock;

import com.shiroha.mmdskin.vfx.VfxDiagnostic;
import com.shiroha.mmdskin.vfx.VfxManifest;
import com.shiroha.mmdskin.vfx.VfxManifest.BlendMode;
import com.shiroha.mmdskin.vfx.VfxManifest.EmitterDef;
import com.shiroha.mmdskin.vfx.VfxManifest.ParticleSpace;
import com.shiroha.mmdskin.vfx.VfxManifest.Rgba;
import com.shiroha.mmdskin.vfx.VfxManifest.Vec2;
import com.shiroha.mmdskin.vfx.VfxManifest.Vec3;

import java.util.List;

/**
 * Immutable compiled Bedrock particle effect (format_version 1.10.0 subset).
 * Produced only by {@link BedrockParticleImporter}. When {@link #usable()} is false,
 * the emitter must be disabled and {@link #diagnostics()} consulted.
 *
 * <p>Coordinate contract: positions and velocities produced by {@link #spawn} are in the
 * emitter/socket local frame in blocks. If {@link #localPosition()} is false, transform spawn
 * position + initial velocity by the socket's global matrix (stripping PMX length scale for
 * position units per runtime convention) and store world-space coordinates. Local-space
 * particles move with the socket.
 */
public class BedrockParticlePlan {
    private final boolean usable;
    private final String relativePath;
    private final String identifier;
    private final EmitterDef emitterDef;
    private final String texturePath;
    private final int maxParticles;
    private final List<VfxDiagnostic> diagnostics;
    private final List<String> warnings;

    final BedrockEmitterRuntime.LifetimeKind lifetimeKind;
    final BedrockEmitterRuntime.RateKind rateKind;
    final double activeTime;
    final double sleepTime;
    final MolangExpression activeTimeExpression;
    final MolangExpression emitterEndExpression;
    final MolangExpression instantCountExpression;
    final double burstMin, burstMax;
    final double steadyRate;
    final MolangExpression steadyRateExpression;

    final ParticleSpace space;
    final boolean localPosition;
    final boolean localRotation;
    final boolean localVelocityInheritance;
    final float velocityInheritanceFactor;

    final ParticleShape shape;
    final MolangExpression speedExpr;
    final float speedFallback;
    final MolangExpression lifetimeExpr;
    final MolangExpression expirationExpr;
    final float lifetimeFallbackMin, lifetimeFallbackMax;
    final MolangExpression spinExpr, spinRateExpr, spinAccelExpr;
    final MolangExpression accelXExpr, accelYExpr, accelZExpr, dragExpr;
    final float accelFallbackX, accelFallbackY, accelFallbackZ, dragFallback;

    final float baseSizeX, baseSizeY;
    final MolangExpression sizeXExpr, sizeYExpr;
    final String facingCameraMode;
    final ParticleAtlasUv atlasUv;
    final ParticleTint tint;
    final float scaleWithEmitter;

    BedrockParticlePlan(
            boolean usable, String relativePath, String identifier,
            EmitterDef emitterDef, String texturePath, int maxParticles,
            List<VfxDiagnostic> diagnostics, List<String> warnings,
            BedrockEmitterRuntime.LifetimeKind lifetimeKind,
            BedrockEmitterRuntime.RateKind rateKind,
            double activeTime, double sleepTime,
            MolangExpression activeTimeExpression, MolangExpression emitterEndExpression,
            MolangExpression instantCountExpression, double burstMin, double burstMax,
            double steadyRate, MolangExpression steadyRateExpression,
            ParticleSpace space, boolean localPosition, boolean localRotation,
            boolean localVelocityInheritance, float velocityInheritanceFactor,
            ParticleShape shape, MolangExpression speedExpr, float speedFallback,
            MolangExpression lifetimeExpr, MolangExpression expirationExpr,
            float lifetimeFallbackMin, float lifetimeFallbackMax,
            MolangExpression spinExpr, MolangExpression spinRateExpr, MolangExpression spinAccelExpr,
            MolangExpression accelXExpr, MolangExpression accelYExpr, MolangExpression accelZExpr,
            MolangExpression dragExpr,
            float accelFallbackX, float accelFallbackY, float accelFallbackZ, float dragFallback,
            float baseSizeX, float baseSizeY, MolangExpression sizeXExpr, MolangExpression sizeYExpr,
            String facingCameraMode, ParticleAtlasUv atlasUv, ParticleTint tint, float scaleWithEmitter) {
        this.usable = usable;
        this.relativePath = relativePath;
        this.identifier = identifier == null ? "" : identifier;
        this.emitterDef = emitterDef;
        this.texturePath = texturePath == null ? "" : texturePath;
        this.maxParticles = maxParticles;
        this.diagnostics = List.copyOf(diagnostics);
        this.warnings = List.copyOf(warnings);
        this.lifetimeKind = lifetimeKind;
        this.rateKind = rateKind;
        this.activeTime = activeTime;
        this.sleepTime = sleepTime;
        this.activeTimeExpression = activeTimeExpression;
        this.emitterEndExpression = emitterEndExpression;
        this.instantCountExpression = instantCountExpression;
        this.burstMin = burstMin;
        this.burstMax = burstMax;
        this.steadyRate = steadyRate;
        this.steadyRateExpression = steadyRateExpression;
        this.space = space;
        this.localPosition = localPosition;
        this.localRotation = localRotation;
        this.localVelocityInheritance = localVelocityInheritance;
        this.velocityInheritanceFactor = velocityInheritanceFactor;
        this.shape = shape;
        this.speedExpr = speedExpr;
        this.speedFallback = speedFallback;
        this.lifetimeExpr = lifetimeExpr;
        this.expirationExpr = expirationExpr;
        this.lifetimeFallbackMin = lifetimeFallbackMin;
        this.lifetimeFallbackMax = lifetimeFallbackMax;
        this.spinExpr = spinExpr;
        this.spinRateExpr = spinRateExpr;
        this.spinAccelExpr = spinAccelExpr;
        this.accelXExpr = accelXExpr;
        this.accelYExpr = accelYExpr;
        this.accelZExpr = accelZExpr;
        this.accelFallbackX = accelFallbackX;
        this.accelFallbackY = accelFallbackY;
        this.accelFallbackZ = accelFallbackZ;
        this.dragFallback = dragFallback;
        this.dragExpr = dragExpr;
        this.baseSizeX = baseSizeX;
        this.baseSizeY = baseSizeY;
        this.sizeXExpr = sizeXExpr;
        this.sizeYExpr = sizeYExpr;
        this.facingCameraMode = facingCameraMode;
        this.atlasUv = atlasUv;
        this.tint = tint;
        this.scaleWithEmitter = scaleWithEmitter;
    }

    static BedrockParticlePlan rejected(String relativePath, List<VfxDiagnostic> diagnostics) {
        EmitterDef placeholder = new EmitterDef(ParticleSpace.WORLD, BlendMode.ALPHA, "",
                1, null, new Vec2(1f, 1f), new Vec2(0f, 0f), Vec3.ZERO,
                new Vec2(0.1f, 0.1f), new Rgba(1, 1, 1, 1), new Rgba(1, 1, 1, 0));
        return new BedrockParticlePlan(false, relativePath, "", placeholder, "", 0, diagnostics,
                diagnostics.stream().map(VfxDiagnostic::reason).toList(),
                BedrockEmitterRuntime.LifetimeKind.ONCE, BedrockEmitterRuntime.RateKind.INSTANT,
                1.0, 0.0, null, null, null, 1, 1, 0, null,
                ParticleSpace.WORLD, false, false, false, 1f,
                null, null, 0f, null, null, 1f, 1f,
                null, null, null, null, null, null, null, 0f, 0f, 0f, 0f,
                0.1f, 0.1f, null, null, "lookat_xyz", null, null, 1f);
    }

    public boolean usable() {
        return usable;
    }

    public String relativePath() {
        return relativePath;
    }

    public String identifier() {
        return identifier;
    }

    public EmitterDef emitterDef() {
        return emitterDef;
    }

    /** Returns EmitterDef when usable, or null when the emitter must be disabled. */
    public EmitterDef emitter() {
        return usable ? emitterDef : null;
    }

    /** Package-relative texture path ending in .png (ready for VfxTextureResolver). */
    public String texturePath() {
        return texturePath;
    }

    /** Alias of texturePath() for render integration convenience. */
    public String texture() {
        return texturePath;
    }

    public int maxParticles() {
        return maxParticles;
    }

    public List<VfxDiagnostic> diagnostics() {
        return diagnostics;
    }

    /** Human-readable warnings (deduplicated, one per unsupported/degraded field). */
    public List<String> warnings() {
        return warnings;
    }

    public ParticleSpace space() {
        return space;
    }

    public boolean localPosition() {
        return localPosition;
    }

    public boolean localRotation() {
        return localRotation;
    }

    public boolean localVelocityInheritance() {
        return localVelocityInheritance;
    }

    public float velocityInheritanceFactor() {
        return velocityInheritanceFactor;
    }

    public ParticleShape shape() {
        return shape;
    }

    public String facingCameraMode() {
        return facingCameraMode;
    }

    public ParticleAtlasUv atlasUv() {
        return atlasUv;
    }

    public BedrockEmitterRuntime.LifetimeKind lifetimeKind() {
        return lifetimeKind;
    }

    public BedrockEmitterRuntime.RateKind rateKind() {
        return rateKind;
    }

    public double activeTime() {
        return activeTime;
    }

    public double sleepTime() {
        return sleepTime;
    }

    MolangExpression activeTimeExpression() {
        return activeTimeExpression;
    }

    MolangExpression emitterEndExpression() {
        return emitterEndExpression;
    }

    MolangExpression instantCountExpression() {
        return instantCountExpression;
    }

    double burstMin() {
        return burstMin;
    }

    double burstMax() {
        return burstMax;
    }

    double burstFallback() {
        return burstMin;
    }

    double steadyRate() {
        return steadyRate;
    }

    MolangExpression steadyRateExpression() {
        return steadyRateExpression;
    }

    public BedrockEmitterRuntime newEmitterRuntime(long seed) {
        if (!usable) {
            throw new IllegalStateException("Cannot create emitter runtime for unusable Bedrock plan");
        }
        return new BedrockEmitterRuntime(this, seed);
    }

    public BedrockParticleInstance newParticle() {
        return new BedrockParticleInstance();
    }

    /**
     * Initializes a particle at birth using the emitter's Molang context and random stream.
     * Position and velocity are written in socket-local blocks. Birth-time expressions run once.
     */
    public void spawn(BedrockEmitterRuntime runtime, BedrockParticleInstance particle) {
        spawn(runtime, particle, 0f, 0f, 0f);
    }

    /**
     * Same as {@link #spawn(BedrockEmitterRuntime, BedrockParticleInstance)}, additionally inheriting
     * a fraction of the emitter/socket velocity at birth only (in socket-local blocks/sec).
     */
    public void spawn(BedrockEmitterRuntime runtime, BedrockParticleInstance particle,
                      float inheritVx, float inheritVy, float inheritVz) {
        if (!usable || runtime == null || particle == null) {
            throw new IllegalArgumentException("Particle spawn requires a usable plan, runtime, and particle");
        }
        MolangContext ctx = runtime.context();
        for (int i = 0; i < 4; i++) {
            particle.particleRandoms[i] = (float) ctx.random().nextDouble();
        }
        for (int i = 0; i < 4; i++) {
            ctx.setParticleRandom(i + 1, particle.particleRandoms[i]);
        }
        ctx.setParticleState(0.0, 1.0);

        float[] off = new float[3];
        float[] dir = new float[3];
        shape.sampleOffset(ctx, off);
        shape.sampleDirection(ctx, dir);
        float speed = speedExpr != null ? (float) speedExpr.evaluate(ctx, speedFallback) : speedFallback;
        if (!Float.isFinite(speed)) {
            speed = speedFallback;
        }
        speed = Math.max(0f, Math.min((float) com.shiroha.mmdskin.vfx.VfxLimits.MAX_SPEED, speed));
        float life = lifetimeExpr != null
                ? (float) lifetimeExpr.evaluate(ctx, 0.5 * (lifetimeFallbackMin + lifetimeFallbackMax))
                : lifetimeFallbackMin;
        if (!Float.isFinite(life)) {
            life = lifetimeFallbackMin;
        }
        life = Math.max(lifetimeFallbackMin, Math.min(lifetimeFallbackMax, life));
        life = Math.max(0.01f, Math.min(10.0f, life));

        particle.age = 0.0;
        particle.lifetime = life;
        particle.offsetX = off[0];
        particle.offsetY = off[1];
        particle.offsetZ = off[2];
        particle.x = off[0];
        particle.y = off[1];
        particle.z = off[2];
        float inheritScale = localVelocityInheritance ? velocityInheritanceFactor : 0f;
        particle.vx = dir[0] * speed + inheritVx * inheritScale;
        particle.vy = dir[1] * speed + inheritVy * inheritScale;
        particle.vz = dir[2] * speed + inheritVz * inheritScale;
        particle.spinDeg = spinExpr != null ? spinExpr.evaluate(ctx, 0.0) : 0.0;
        particle.angularVelocityDeg = spinRateExpr != null ? spinRateExpr.evaluate(ctx, 0.0) : 0.0;
        particle.drag = dragExpr != null ? (float) Math.max(0.0, dragExpr.evaluate(ctx, dragFallback)) : dragFallback;
        particle.accelX = accelXExpr != null ? (float) accelXExpr.evaluate(ctx, accelFallbackX) : accelFallbackX;
        particle.accelY = accelYExpr != null ? (float) accelYExpr.evaluate(ctx, accelFallbackY) : accelFallbackY;
        particle.accelZ = accelZExpr != null ? (float) accelZExpr.evaluate(ctx, accelFallbackZ) : accelFallbackZ;
        particle.rotationRad = (float) Math.toRadians(particle.spinDeg);
        particle.birthSerial++;
        particle.alive = true;
        updateAppearance(ctx, particle);
    }

    /**
     * Fixed simulation step for a particle. Updates age, motion and appearance snapshot.
     * Returns true while alive; once expired sets alive=false and returns false.
     */
    public boolean stepParticle(BedrockEmitterRuntime runtime, BedrockParticleInstance particle, double dtSeconds) {
        if (!particle.alive || dtSeconds < 0) {
            return false;
        }
        MolangContext ctx = runtime.context();
        ctx.setParticleState(particle.age, particle.lifetime);
        for (int i = 0; i < 4; i++) {
            ctx.setParticleRandom(i + 1, particle.particleRandoms[i]);
        }
        double newAge = particle.age + dtSeconds;
        boolean expired = newAge >= particle.lifetime - 1e-12;
        if (!expired && expirationExpr != null) {
            ctx.setParticleAge(newAge);
            double exp = expirationExpr.evaluate(ctx, 0.0);
            expired = exp != 0.0;
        }
        particle.age = newAge;
        if (expired) {
            particle.alive = false;
            return false;
        }
        // Continuous acceleration / spin rate / drag evaluated at fixed step frequency.
        particle.accelX = accelXExpr != null ? (float) accelXExpr.evaluate(ctx, accelFallbackX) : accelFallbackX;
        particle.accelY = accelYExpr != null ? (float) accelYExpr.evaluate(ctx, accelFallbackY) : accelFallbackY;
        particle.accelZ = accelZExpr != null ? (float) accelZExpr.evaluate(ctx, accelFallbackZ) : accelFallbackZ;
        particle.drag = dragExpr != null ? (float) Math.max(0.0, dragExpr.evaluate(ctx, particle.drag)) : particle.drag;
        if (spinAccelExpr != null) {
            particle.angularVelocityDeg += spinAccelExpr.evaluate(ctx, 0.0) * dtSeconds;
        }
        particle.angularVelocityDeg = spinRateExpr != null
                ? spinRateExpr.evaluate(ctx, particle.angularVelocityDeg) : particle.angularVelocityDeg;
        particle.spinDeg += particle.angularVelocityDeg * dtSeconds;
        particle.rotationRad = (float) Math.toRadians(particle.spinDeg);
        particle.advanceMotion(dtSeconds, true);
        ctx.setParticleAge(particle.age);
        updateAppearance(ctx, particle);
        return true;
    }

    /** Recomputes cached size/color/UV snapshot once per simulation tick (shared by all views). */
    public void updateAppearance(MolangContext ctx, BedrockParticleInstance particle) {
        for (int i = 0; i < 4; i++) {
            ctx.setParticleRandom(i + 1, particle.particleRandoms[i]);
        }
        ctx.setParticleState(particle.age, particle.lifetime);
        float sx = sizeXExpr != null ? (float) sizeXExpr.evaluate(ctx, baseSizeX) : baseSizeX;
        float sy = sizeYExpr != null ? (float) sizeYExpr.evaluate(ctx, baseSizeY) : baseSizeY;
        particle.sizeX = Math.max(0f, Math.min(8f, Float.isFinite(sx) ? sx : baseSizeX)) * scaleWithEmitter;
        particle.sizeY = Math.max(0f, Math.min(8f, Float.isFinite(sy) ? sy : baseSizeY)) * scaleWithEmitter;
        float[] rgba = new float[4];
        tint.evaluate(ctx, particle.age, particle.lifetime, rgba);
        particle.r = clamp01(rgba[0]);
        particle.g = clamp01(rgba[1]);
        particle.b = clamp01(rgba[2]);
        particle.a = clamp01(rgba[3]);
        if (atlasUv != null) {
            float[] uv = new float[4];
            atlasUv.evaluate(ctx, particle.age, particle.lifetime, uv);
            particle.u0 = uv[0];
            particle.v0 = uv[1];
            particle.u1 = uv[2];
            particle.v1 = uv[3];
        }
    }

    /** Sample base lifetime range used by the native EmitterDef summary. */
    public Vec2 lifetimeSummary() {
        return emitterDef.lifetime();
    }

    private static float clamp01(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, v));
    }
}
