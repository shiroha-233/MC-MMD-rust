package com.shiroha.mmdskin.vfx.simulation;

import com.shiroha.mmdskin.vfx.VfxLimits;
import com.shiroha.mmdskin.vfx.VfxManifest;
import org.joml.Matrix4d;
import org.joml.Matrix4dc;

import java.util.Arrays;

/**
 * Fixed-capacity pure-Java particle simulation pool for a single emitter. No MC/GL/Bedrock dependencies.
 *
 * <ul>
 *   <li>Structure-of-arrays storage, dense active prefix [0, liveCount), O(1) swap-remove, zero per-particle allocation
 *       (the callback {@link StableRandom} and {@link Context} are reused; callbacks must not reenter this pool).</li>
 *   <li>Fixed 1/60s simulation sub-steps, strictly at most {@link #MAX_SUB_STEPS} (4) {@link ParticleSampler#onStep}
 *       invocations per particle per {@link #update}. For longer stalls, un-emitted rate backlog is discarded (counted in
 *       {@link #backlogDroppedCount()}) and existing particles are fast-forwarded once in O(1) via
 *       {@link ParticleSampler#onFastForward} (default: closed-form motion + age advance), never by looping fixed steps.</li>
 *   <li>{@link VfxManifest.ParticleSpace#WORLD} particles store world-space position/velocity and only sample the socket
 *       pose at birth. {@link VfxManifest.ParticleSpace#LOCAL} particles store socket-local position/velocity and follow
 *       the socket pose (position + orientation; caller passes a scale-stripped socket matrix).</li>
 *   <li>Bursts are emitted explicitly via {@link #triggerBurst} (never implicitly on {@link #update}, so repeated views
 *       never duplicate bursts). Continuous emission uses manifest {@code rate} or runtime {@link #setRate(float)} and
 *       runs inside fixed steps only when {@code emitting} is true. {@link #resetEmission()} clears only the fractional
 *       birth remainder for re-triggering.</li>
 *   <li>Appearance is cached and refreshed once per simulation update (and immediately when {@link #setAlphaMultiplier}
 *       changes, even if the clock has not advanced). Output stride is 14 floats: cameraRelativeX, Y, Z, fullWidth,
 *       fullHeight, rotationRad, linearR, linearG, linearB, linearA, u0, v0, u1, v1.</li>
 *   <li>Custom particle behavior (e.g. Bedrock bridge) is injected via {@link #setSampler(ParticleSampler)} without
 *       coupling this class to the Bedrock package.</li>
 * </ul>
 */
public final class ParticlePool {
    public static final float FIXED_STEP_SECONDS = 1.0f / 60.0f;
    public static final int MAX_SUB_STEPS = 4;
    public static final int INSTANCE_FLOATS = 14;
    public static final int CUSTOM_STATE_SLOTS = 4;

    private static final double EPSILON = 1e-6;

    /**
     * Pluggable particle lifecycle hooks. Callbacks receive a reusable {@link Context}; do not retain the Context
     * or its random instance after the callback returns, and do not spawn into the same pool from a callback.
     */
    public interface ParticleSampler {
        /** Called after native/EmitterDef defaults initialize a new slot; override position/velocity/lifetime/etc. here. */
        default void onSpawn(Context ctx) {
        }

        /**
         * Called once per fixed 1/60s step (at most 4 times per particle per {@link #update}) after age has been
         * advanced by dt. Default integrates motion and returns whether the particle survives. Returning false retires
         * the particle immediately. Particles whose age reaches their lifetime always expire.
         */
        default boolean onStep(Context ctx) {
            ctx.integrateMotion(FIXED_STEP_SECONDS);
            return ctx.age() < ctx.lifetime() - EPSILON;
        }

        /**
         * Called at most once per {@link #update} for long-stall skips and deferred-burst catch-up. Must advance age
         * and any desired state in O(1) without looping per fixed step. Default uses closed-form motion integration.
         */
        default boolean onFastForward(Context ctx, double skippedSeconds) {
            ctx.advanceClosedForm(skippedSeconds);
            return ctx.age() < ctx.lifetime() - EPSILON;
        }

        /**
         * Evaluates size, rotation, linear RGBA and UV into the slot's cached appearance. Default calls
         * {@link Context#applyDefaultAppearance()}. Pool-level {@link #setAlphaMultiplier(float)} is applied by the
         * pool after this callback returns, so custom samplers do not need to multiply it themselves.
         */
        default void onAppearance(Context ctx) {
            ctx.applyDefaultAppearance();
        }
    }

    /** Functional initializer for {@link #spawnOne}. */
    @FunctionalInterface
    public interface SpawnInitializer {
        void initialize(Context ctx);
    }

    /** Reusable view over one particle slot, passed to {@link ParticleSampler} and {@link SpawnInitializer}. */
    public static final class Context {
        private final ParticlePool pool;
        private int slot;
        private Matrix4dc callbackSocket;
        private StableRandom random;

        private Context(ParticlePool pool) {
            this.pool = pool;
        }

        /** Slot index in [0, capacity). Valid only during the current callback (swap-remove compacts slots). */
        public int index() {
            return slot;
        }

        /** Per-particle deterministic PRNG stream (state persists across callbacks for this particle). */
        public StableRandom random() {
            return random;
        }

        /** Socket pose relevant to this callback (spawn-time pose in onSpawn, current pose in step/appearance). */
        public Matrix4dc socketMatrix() {
            return callbackSocket;
        }

        public double age() {
            return pool.age[slot];
        }

        public float lifetime() {
            return pool.lifetime[slot];
        }

        public void setLifetime(float seconds) {
            float clamped = Float.isFinite(seconds)
                    ? Math.max(1e-4f, Math.min((float) VfxLimits.MAX_PARTICLE_LIFETIME_SEC, seconds))
                    : (float) VfxLimits.MAX_PARTICLE_LIFETIME_SEC;
            pool.lifetime[slot] = clamped;
        }

        /** Position in simulation space (world blocks for WORLD, socket-local blocks for LOCAL). */
        public double posX() {
            return pool.px[slot];
        }

        public double posY() {
            return pool.py[slot];
        }

        public double posZ() {
            return pool.pz[slot];
        }

        public void setPosition(double x, double y, double z) {
            pool.px[slot] = x;
            pool.py[slot] = y;
            pool.pz[slot] = z;
        }

        public double velX() {
            return pool.vx[slot];
        }

        public double velY() {
            return pool.vy[slot];
        }

        public double velZ() {
            return pool.vz[slot];
        }

        public void setVelocity(double x, double y, double z) {
            pool.vx[slot] = x;
            pool.vy[slot] = y;
            pool.vz[slot] = z;
        }

        public void addVelocity(double x, double y, double z) {
            pool.vx[slot] += x;
            pool.vy[slot] += y;
            pool.vz[slot] += z;
        }

        public double accX() {
            return pool.ax[slot];
        }

        public double accY() {
            return pool.ay[slot];
        }

        public double accZ() {
            return pool.az[slot];
        }

        public void setAcceleration(double x, double y, double z) {
            pool.ax[slot] = x;
            pool.ay[slot] = y;
            pool.az[slot] = z;
        }

        public double drag() {
            return pool.drag[slot];
        }

        /** Exponential velocity damping per second (velocity multiplied by exp(-drag * dt)). */
        public void setDrag(double dragPerSecond) {
            pool.drag[slot] = Double.isFinite(dragPerSecond) ? Math.max(0.0, dragPerSecond) : 0.0;
        }

        public float rotation() {
            return pool.rotation[slot];
        }

        public void setRotation(float radians) {
            pool.rotation[slot] = radians;
        }

        public float angularVelocity() {
            return pool.angularVelocity[slot];
        }

        public void setAngularVelocity(float radiansPerSecond) {
            pool.angularVelocity[slot] = radiansPerSecond;
        }

        /** Sets constant full width/height (start == end size curve endpoints). */
        public void setSize(float width, float height) {
            pool.sizeStartW[slot] = width;
            pool.sizeStartH[slot] = height;
            pool.sizeEndW[slot] = width;
            pool.sizeEndH[slot] = height;
        }

        /** Sets start/end full width/height curve for {@link #applyDefaultAppearance()}. */
        public void setSizeCurve(float startW, float startH, float endW, float endH) {
            pool.sizeStartW[slot] = startW;
            pool.sizeStartH[slot] = startH;
            pool.sizeEndW[slot] = endW;
            pool.sizeEndH[slot] = endH;
        }

        /** Sets constant base linear RGBA used by {@link #applyDefaultAppearance()}. */
        public void setBaseLinearColor(float r, float g, float b, float a) {
            setBaseColorCurveLinear(r, g, b, a, r, g, b, a);
        }

        public void setBaseColorCurveLinear(float sr, float sg, float sb, float sa,
                                            float er, float eg, float eb, float ea) {
            pool.colorStartR[slot] = sr;
            pool.colorStartG[slot] = sg;
            pool.colorStartB[slot] = sb;
            pool.colorStartA[slot] = sa;
            pool.colorEndR[slot] = er;
            pool.colorEndG[slot] = eg;
            pool.colorEndB[slot] = eb;
            pool.colorEndA[slot] = ea;
        }

        public void setUv(float u0, float v0, float u1, float v1) {
            pool.u0[slot] = u0;
            pool.v0[slot] = v0;
            pool.u1[slot] = u1;
            pool.v1[slot] = v1;
        }

        public double getCustomState(int stateSlot) {
            return pool.customState[slot * CUSTOM_STATE_SLOTS + stateSlot];
        }

        public void setCustomState(int stateSlot, double value) {
            pool.customState[slot * CUSTOM_STATE_SLOTS + stateSlot] = value;
        }

        /** Semi-implicit Euler motion step over {@code dtSeconds} using current acceleration and drag. */
        public void integrateMotion(float dtSeconds) {
            if (dtSeconds <= 0f) {
                return;
            }
            double dt = dtSeconds;
            double damp = pool.drag[slot] > 0.0 ? Math.exp(-pool.drag[slot] * dt) : 1.0;
            pool.px[slot] += pool.vx[slot] * dt + 0.5 * pool.ax[slot] * dt * dt;
            pool.py[slot] += pool.vy[slot] * dt + 0.5 * pool.ay[slot] * dt * dt;
            pool.pz[slot] += pool.vz[slot] * dt + 0.5 * pool.az[slot] * dt * dt;
            pool.vx[slot] = (pool.vx[slot] + pool.ax[slot] * dt) * damp;
            pool.vy[slot] = (pool.vy[slot] + pool.ay[slot] * dt) * damp;
            pool.vz[slot] = (pool.vz[slot] + pool.az[slot] * dt) * damp;
            pool.rotation[slot] += pool.angularVelocity[slot] * dtSeconds;
        }

        /**
         * O(1) closed-form constant-acceleration + exponential-drag advance over {@code dtSeconds}, adding
         * {@code dtSeconds} to particle age. With zero drag it reduces to exact {@code p += v*t + 0.5*a*t^2}, {@code v += a*t}.
         */
        public void advanceClosedForm(double dtSeconds) {
            if (!(dtSeconds > 0.0) || !Double.isFinite(dtSeconds)) {
                return;
            }
            double v0x = pool.vx[slot], v0y = pool.vy[slot], v0z = pool.vz[slot];
            double ax0 = pool.ax[slot], ay0 = pool.ay[slot], az0 = pool.az[slot];
            double d = pool.drag[slot];
            if (d <= 1e-9) {
                pool.px[slot] += v0x * dtSeconds + 0.5 * ax0 * dtSeconds * dtSeconds;
                pool.py[slot] += v0y * dtSeconds + 0.5 * ay0 * dtSeconds * dtSeconds;
                pool.pz[slot] += v0z * dtSeconds + 0.5 * az0 * dtSeconds * dtSeconds;
                pool.vx[slot] = v0x + ax0 * dtSeconds;
                pool.vy[slot] = v0y + ay0 * dtSeconds;
                pool.vz[slot] = v0z + az0 * dtSeconds;
            } else {
                double decay = Math.exp(-d * dtSeconds);
                double oneMinusDecayOverD = (1.0 - decay) / d;
                double eqx = ax0 / d, eqy = ay0 / d, eqz = az0 / d;
                pool.px[slot] += eqx * dtSeconds + (v0x - eqx) * oneMinusDecayOverD;
                pool.py[slot] += eqy * dtSeconds + (v0y - eqy) * oneMinusDecayOverD;
                pool.pz[slot] += eqz * dtSeconds + (v0z - eqz) * oneMinusDecayOverD;
                pool.vx[slot] = eqx + (v0x - eqx) * decay;
                pool.vy[slot] = eqy + (v0y - eqy) * decay;
                pool.vz[slot] = eqz + (v0z - eqz) * decay;
            }
            pool.rotation[slot] += pool.angularVelocity[slot] * (float) dtSeconds;
            pool.age[slot] += dtSeconds;
        }

        /** Writes cached output fields using current size/color curves and age/lifetime progress (without pool fade). */
        public void applyDefaultAppearance() {
            float life = Math.max(1e-4f, pool.lifetime[slot]);
            float t = VfxSimColor.clamp01((float) (pool.age[slot] / life));
            pool.outW[slot] = VfxSimColor.lerp(pool.sizeStartW[slot], pool.sizeEndW[slot], t);
            pool.outH[slot] = VfxSimColor.lerp(pool.sizeStartH[slot], pool.sizeEndH[slot], t);
            pool.outRot[slot] = pool.rotation[slot];
            pool.outR[slot] = VfxSimColor.lerp(pool.colorStartR[slot], pool.colorEndR[slot], t);
            pool.outG[slot] = VfxSimColor.lerp(pool.colorStartG[slot], pool.colorEndG[slot], t);
            pool.outB[slot] = VfxSimColor.lerp(pool.colorStartB[slot], pool.colorEndB[slot], t);
            pool.outA[slot] = VfxSimColor.lerp(pool.colorStartA[slot], pool.colorEndA[slot], t);
        }

        public void setOutputSize(float width, float height) {
            pool.outW[slot] = width;
            pool.outH[slot] = height;
        }

        public void setOutputRotation(float radians) {
            pool.outRot[slot] = radians;
        }

        public void setOutputColor(float linearR, float linearG, float linearB, float alpha) {
            pool.outR[slot] = linearR;
            pool.outG[slot] = linearG;
            pool.outB[slot] = linearB;
            pool.outA[slot] = alpha;
        }

        public void setOutputAlpha(float alpha) {
            pool.outA[slot] = alpha;
        }

        public void setOutputUv(float u0, float v0, float u1, float v1) {
            pool.u0[slot] = u0;
            pool.v0[slot] = v0;
            pool.u1[slot] = u1;
            pool.v1[slot] = v1;
        }

        public void setOutput(float width, float height, float rotationRad,
                              float linearR, float linearG, float linearB, float alpha,
                              float u0, float v0, float u1, float v1) {
            setOutputSize(width, height);
            setOutputRotation(rotationRad);
            setOutputColor(linearR, linearG, linearB, alpha);
            setOutputUv(u0, v0, u1, v1);
        }
    }

    private final int capacity;
    private final VfxManifest.EmitterDef emitter;
    private final VfxManifest.ParticleSpace space;
    private final long baseSeed;
    private final Matrix4d lastSocketPose = new Matrix4d();
    private boolean hasSocketPose;

    private final double[] px, py, pz, vx, vy, vz, ax, ay, az, drag;
    private final float[] age, lifetime, rotation, angularVelocity;
    private final long[] rngState;
    private final double[] customState;

    private final float[] sizeStartW, sizeStartH, sizeEndW, sizeEndH;
    private final float[] colorStartR, colorStartG, colorStartB, colorStartA;
    private final float[] colorEndR, colorEndG, colorEndB, colorEndA;

    private final float[] outW, outH, outRot, outR, outG, outB, outA;
    private final float[] u0, v0, u1, v1;

    private final ParticleSampler defaultSampler = new ParticleSampler() { };
    private ParticleSampler sampler = defaultSampler;
    private final Context context = new Context(this);
    private final StableRandom callbackRandom = new StableRandom(0L);
    private final StableRandom spawnRandom;
    private final double[] unitDir = new double[3];

    private int size;
    private float rateAccumulator;
    private float rateOverride;
    private boolean hasRateOverride;
    private double fixedStepAccumulator;
    private double lastUpdateSeconds;
    private boolean hasLastUpdate;
    private long nextBirthSequence;
    private float alphaMultiplier = 1.0f;

    private long droppedSpawnCount;
    private long backlogDroppedCount;
    private long expiredParticleCount;
    private long simulationStepCount;

    public ParticlePool(int capacity, VfxManifest.EmitterDef emitter, long seed) {
        this(capacity, emitter != null ? emitter.space() : VfxManifest.ParticleSpace.WORLD, emitter, seed);
    }

    public ParticlePool(int capacity, VfxManifest.ParticleSpace space, VfxManifest.EmitterDef emitter, long seed) {
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be > 0: " + capacity);
        }
        this.capacity = Math.min(capacity, VfxLimits.MAX_PARTICLES_PER_OWNER);
        this.emitter = emitter != null ? emitter : defaultEmitter();
        this.space = space != null ? space : VfxManifest.ParticleSpace.WORLD;
        this.baseSeed = seed;
        this.spawnRandom = new StableRandom(seed);

        int n = this.capacity;
        px = new double[n];
        py = new double[n];
        pz = new double[n];
        vx = new double[n];
        vy = new double[n];
        vz = new double[n];
        ax = new double[n];
        ay = new double[n];
        az = new double[n];
        drag = new double[n];
        age = new float[n];
        lifetime = new float[n];
        rotation = new float[n];
        angularVelocity = new float[n];
        rngState = new long[n];
        customState = new double[n * CUSTOM_STATE_SLOTS];

        sizeStartW = new float[n];
        sizeStartH = new float[n];
        sizeEndW = new float[n];
        sizeEndH = new float[n];
        colorStartR = new float[n];
        colorStartG = new float[n];
        colorStartB = new float[n];
        colorStartA = new float[n];
        colorEndR = new float[n];
        colorEndG = new float[n];
        colorEndB = new float[n];
        colorEndA = new float[n];

        outW = new float[n];
        outH = new float[n];
        outRot = new float[n];
        outR = new float[n];
        outG = new float[n];
        outB = new float[n];
        outA = new float[n];
        u0 = new float[n];
        v0 = new float[n];
        u1 = new float[n];
        v1 = new float[n];
    }

    public ParticlePool(VfxManifest.ParticleEmitterEffect effect, long seed) {
        this(effect != null ? effect.maxParticles() : 1,
                effect != null ? effect.emitter() : null, seed);
    }

    private static VfxManifest.EmitterDef defaultEmitter() {
        return new VfxManifest.EmitterDef(
                VfxManifest.ParticleSpace.WORLD, VfxManifest.BlendMode.ALPHA, null,
                null, 1.0f, new VfxManifest.Vec2(1f, 1f), new VfxManifest.Vec2(1f, 1f),
                VfxManifest.Vec3.ZERO, new VfxManifest.Vec2(0.1f, 0.1f),
                new VfxManifest.Rgba(1f, 1f, 1f, 1f), new VfxManifest.Rgba(1f, 1f, 1f, 0f));
    }

    public int capacity() {
        return capacity;
    }

    public int liveCount() {
        return size;
    }

    public VfxManifest.ParticleSpace space() {
        return space;
    }

    public VfxManifest.EmitterDef emitter() {
        return emitter;
    }

    public long droppedSpawnCount() {
        return droppedSpawnCount;
    }

    public long backlogDroppedCount() {
        return backlogDroppedCount;
    }

    public long expiredParticleCount() {
        return expiredParticleCount;
    }

    public long simulationStepCount() {
        return simulationStepCount;
    }

    public double lastUpdateSeconds() {
        return lastUpdateSeconds;
    }

    public boolean hasSocketPose() {
        return hasSocketPose;
    }

    /** Copies the last known socket pose into {@code dest}; returns false if none was recorded. */
    public boolean copyLastSocketPose(Matrix4d dest) {
        if (!hasSocketPose) {
            return false;
        }
        dest.set(lastSocketPose);
        return true;
    }

    public void setSampler(ParticleSampler sampler) {
        this.sampler = sampler != null ? sampler : defaultSampler;
    }

    public ParticleSampler sampler() {
        return sampler;
    }

    /** Overrides continuous emission rate (particles/second). Negative/non-finite values clamp to 0. */
    public void setRate(float rate) {
        float clamped = Float.isFinite(rate) ? Math.max(0f, rate) : 0f;
        rateOverride = clamped;
        hasRateOverride = true;
        if (rateAccumulator > 1.0f - EPSILON) {
            rateAccumulator = (float) (1.0 - 2 * EPSILON);
        }
    }

    /** Clears runtime rate override and restores manifest {@code emitter.rate()} (if any). */
    public void clearRateOverride() {
        rateOverride = 0f;
        hasRateOverride = false;
    }

    public float currentRate() {
        float rate = hasRateOverride ? rateOverride
                : (emitter.rate() != null ? emitter.rate() : 0f);
        return Math.max(0f, rate);
    }

    /** Clears only the un-emitted fractional birth remainder (used on re-trigger); live particles are untouched. */
    public void resetEmission() {
        rateAccumulator = 0f;
    }

    /**
     * Sets output alpha multiplier (e.g. effect fade-out envelope) and refreshes cached appearance immediately,
     * even when called at the same simulation timestamp. Subsequent {@link #writeInstances} calls see the new alpha.
     */
    public void setAlphaMultiplier(float alphaMultiplier) {
        float clamped = Float.isFinite(alphaMultiplier) ? VfxSimColor.clamp01(alphaMultiplier) : 1.0f;
        this.alphaMultiplier = clamped;
        for (int i = 0; i < size; i++) {
            evaluateAppearanceForSlot(i, lastSocketPose);
        }
    }

    public float alphaMultiplier() {
        return alphaMultiplier;
    }

    /** Immediately clears all live particles and pending emission backlog; keeps capacity and counters. */
    public void clear() {
        size = 0;
        rateAccumulator = 0f;
        fixedStepAccumulator = 0.0;
    }

    /** Resets all statistics and seed sequence as well as clearing live particles and rate override. */
    public void reset() {
        clear();
        rateOverride = 0f;
        hasRateOverride = false;
        hasLastUpdate = false;
        lastUpdateSeconds = 0.0;
        hasSocketPose = false;
        nextBirthSequence = 0L;
        droppedSpawnCount = 0L;
        backlogDroppedCount = 0L;
        expiredParticleCount = 0L;
        simulationStepCount = 0L;
    }

    /** Emits the manifest {@code burst} count immediately at {@code nowSeconds}. Returns surviving spawned count. */
    public int triggerBurst(Matrix4dc socketPose, double nowSeconds, int remainingBudget) {
        int count = emitter.burst() != null ? emitter.burst() : 1;
        return triggerBurst(socketPose, nowSeconds, count, remainingBudget);
    }

    /** Emits {@code count} particles immediately at {@code nowSeconds}, capped by remainingBudget and capacity. */
    public int triggerBurst(Matrix4dc socketPose, double nowSeconds, int count, int remainingBudget) {
        return triggerBurst(socketPose, nowSeconds, nowSeconds, count, remainingBudget);
    }

    /**
     * Deferred burst variant for sockets that became ready after the event fired: particles are initialized using
     * {@code socketPose} and then fast-forwarded once by {@code (nowSeconds - eventTimeSeconds)} in O(1) (no per-step
     * {@code onStep} loop), expiring immediately if their sampled lifetime has already elapsed. Callers invoke at
     * most once per burst event. Returns number of particles that remain alive after deferred aging.
     */
    public int triggerBurst(Matrix4dc socketPose, double eventTimeSeconds, double nowSeconds,
                            int count, int remainingBudget) {
        if (!isFinitePose(socketPose) || !Double.isFinite(nowSeconds) || count <= 0) {
            return 0;
        }
        recordSocketPose(socketPose);
        syncClockBaseline(nowSeconds);
        double birthAge = Math.max(0.0, nowSeconds - eventTimeSeconds);
        int spawned = 0;
        int effectiveLimit = Math.max(0, Math.min(capacity, remainingBudget));
        for (int i = 0; i < count; i++) {
            if (size >= effectiveLimit) {
                droppedSpawnCount += (count - i);
                break;
            }
            int slot = spawnDefault(socketPose);
            if (birthAge > 0.0) {
                fastForwardSlot(slot, socketPose, birthAge);
            }
            if (slot < size && age[slot] < lifetime[slot] - EPSILON) {
                evaluateAppearanceForSlot(slot, socketPose);
                spawned++;
            }
        }
        return spawned;
    }

    /** Spawns one custom particle initialized by {@code initializer} after default field initialization. */
    public int spawnOne(Matrix4dc socketPose, double nowSeconds, int remainingBudget, SpawnInitializer initializer) {
        if (!isFinitePose(socketPose) || !Double.isFinite(nowSeconds)) {
            return 0;
        }
        recordSocketPose(socketPose);
        syncClockBaseline(nowSeconds);
        if (size >= Math.max(0, Math.min(capacity, remainingBudget))) {
            droppedSpawnCount++;
            return 0;
        }
        int slot = spawnDefault(socketPose);
        context.slot = slot;
        context.callbackSocket = socketPose;
        callbackRandom.setState(rngState[slot]);
        context.random = callbackRandom;
        if (initializer != null) {
            initializer.initialize(context);
        }
        rngState[slot] = callbackRandom.getState();
        if (age[slot] >= lifetime[slot] - EPSILON || lifetime[slot] <= 0f) {
            removeAt(slot);
            expiredParticleCount++;
            return 0;
        }
        evaluateAppearanceForSlot(slot, socketPose);
        return 1;
    }

    /**
     * Advances simulation to logical time {@code nowSeconds} (seconds, monotonic while unpaused).
     * Repeated calls at the same or earlier timestamp are no-ops for simulation and never duplicate emissions.
     * Each update executes at most {@link #MAX_SUB_STEPS} (4) fixed 1/60s steps. Longer elapsed intervals discard
     * rate backlog and fast-forward existing particles once in O(1) without calling per-step callbacks.
     *
     * @param emitting        whether continuous rate emission is active (false = only age existing particles)
     * @param remainingBudget remaining spawn budget available to this pool (new spawns capped by
     *                        min(capacity, remainingBudget); already live particles always age naturally)
     * @return current live particle count
     */
    public int update(double nowSeconds, Matrix4dc socketPose, boolean emitting, int remainingBudget) {
        if (!Double.isFinite(nowSeconds)) {
            return size;
        }
        if (isFinitePose(socketPose)) {
            recordSocketPose(socketPose);
        }
        Matrix4dc effectiveSocket = isFinitePose(socketPose) ? socketPose : lastSocketPose;
        if (!hasLastUpdate) {
            lastUpdateSeconds = nowSeconds;
            hasLastUpdate = true;
            refreshAppearances(effectiveSocket);
            return size;
        }
        double elapsed = nowSeconds - lastUpdateSeconds;
        if (elapsed <= 0.0) {
            return size;
        }
        lastUpdateSeconds = nowSeconds;
        float rate = currentRate();
        double maxWindow = FIXED_STEP_SECONDS * MAX_SUB_STEPS;
        if (elapsed > maxWindow + EPSILON) {
            double skippedSeconds = elapsed - maxWindow;
            long skippedBacklog = (long) Math.floor(rate * skippedSeconds + rateAccumulator);
            backlogDroppedCount += skippedBacklog;
            rateAccumulator = 0f;
            fixedStepAccumulator = 0.0;
            fastForwardExisting(effectiveSocket, skippedSeconds);
            for (int i = 0; i < MAX_SUB_STEPS; i++) {
                stepFixed(effectiveSocket, emitting, rate, remainingBudget);
            }
        } else {
            fixedStepAccumulator += elapsed;
            int steps = 0;
            while (fixedStepAccumulator >= FIXED_STEP_SECONDS - EPSILON && steps < MAX_SUB_STEPS) {
                stepFixed(effectiveSocket, emitting, rate, remainingBudget);
                fixedStepAccumulator -= FIXED_STEP_SECONDS;
                if (fixedStepAccumulator < 0.0) {
                    fixedStepAccumulator = 0.0;
                }
                steps++;
            }
        }
        refreshAppearances(effectiveSocket);
        return size;
    }

    private void fastForwardExisting(Matrix4dc socketPose, double skippedSeconds) {
        if (skippedSeconds <= 0.0) {
            return;
        }
        for (int i = size - 1; i >= 0; i--) {
            if (!fastForwardSlot(i, socketPose, skippedSeconds)) {
                expiredParticleCount++;
            }
        }
    }

    private boolean fastForwardSlot(int slot, Matrix4dc socketPose, double seconds) {
        context.slot = slot;
        context.callbackSocket = socketPose;
        callbackRandom.setState(rngState[slot]);
        context.random = callbackRandom;
        boolean keep = sampler.onFastForward(context, seconds);
        rngState[slot] = callbackRandom.getState();
        if (!keep || age[slot] >= lifetime[slot] - EPSILON) {
            removeAt(slot);
            return false;
        }
        return true;
    }

    private void stepFixed(Matrix4dc socketPose, boolean emitting, float rate, int remainingBudget) {
        simulationStepCount++;
        for (int i = size - 1; i >= 0; i--) {
            age[i] += FIXED_STEP_SECONDS;
            context.slot = i;
            context.callbackSocket = socketPose;
            callbackRandom.setState(rngState[i]);
            context.random = callbackRandom;
            boolean keep = sampler.onStep(context);
            rngState[i] = callbackRandom.getState();
            if (!keep || age[i] >= lifetime[i] - EPSILON) {
                removeAt(i);
                expiredParticleCount++;
            }
        }
        if (!emitting || rate <= 0f) {
            return;
        }
        rateAccumulator += rate * FIXED_STEP_SECONDS;
        int effectiveLimit = Math.max(0, Math.min(capacity, remainingBudget));
        boolean denied = false;
        while (rateAccumulator >= 1.0f - EPSILON) {
            if (size >= effectiveLimit) {
                denied = true;
                break;
            }
            spawnDefault(socketPose);
            rateAccumulator -= 1.0f;
            if (rateAccumulator < 0f) {
                rateAccumulator = 0f;
            }
        }
        if (denied) {
            // Discard accumulated whole-particle backlog when budget-limited, keep fractional phase.
            backlogDroppedCount += (long) Math.floor(rateAccumulator);
            rateAccumulator = rateAccumulator % 1.0f;
        }
    }

    private int spawnDefault(Matrix4dc socketPose) {
        int slot = size++;
        long particleSeed = StableRandom.mixSeed(baseSeed, nextBirthSequence++);
        spawnRandom.setState(particleSeed);

        age[slot] = 0f;
        double life = spawnRandom.nextDouble(emitter.lifetime().x(), emitter.lifetime().y());
        lifetime[slot] = (float) Math.max(1e-4, Math.min(VfxLimits.MAX_PARTICLE_LIFETIME_SEC, life));

        double tx = socketPose.m30();
        double ty = socketPose.m31();
        double tz = socketPose.m32();
        if (space == VfxManifest.ParticleSpace.LOCAL) {
            px[slot] = 0.0;
            py[slot] = 0.0;
            pz[slot] = 0.0;
        } else {
            px[slot] = tx;
            py[slot] = ty;
            pz[slot] = tz;
        }

        spawnRandom.nextUnitVector(unitDir);
        double speed = spawnRandom.nextDouble(emitter.speed().x(), emitter.speed().y());
        vx[slot] = unitDir[0] * speed;
        vy[slot] = unitDir[1] * speed;
        vz[slot] = unitDir[2] * speed;

        VfxManifest.Vec3 acc = emitter.acceleration() != null ? emitter.acceleration() : VfxManifest.Vec3.ZERO;
        ax[slot] = acc.x();
        ay[slot] = acc.y();
        az[slot] = acc.z();
        drag[slot] = 0.0;
        rotation[slot] = 0f;
        angularVelocity[slot] = 0f;
        rngState[slot] = spawnRandom.getState();

        VfxManifest.Vec2 sizeCurve = emitter.size();
        sizeStartW[slot] = sizeCurve != null ? sizeCurve.x() : 0.1f;
        sizeEndW[slot] = sizeCurve != null ? sizeCurve.y() : 0.1f;
        sizeStartH[slot] = sizeCurve != null ? sizeCurve.x() : 0.1f;
        sizeEndH[slot] = sizeCurve != null ? sizeCurve.y() : 0.1f;

        VfxManifest.Rgba cs = emitter.colorStart();
        VfxManifest.Rgba ce = emitter.colorEnd();
        colorStartR[slot] = cs != null ? VfxSimColor.srgbToLinear(cs.r()) : 1f;
        colorStartG[slot] = cs != null ? VfxSimColor.srgbToLinear(cs.g()) : 1f;
        colorStartB[slot] = cs != null ? VfxSimColor.srgbToLinear(cs.b()) : 1f;
        colorStartA[slot] = cs != null ? cs.a() : 1f;
        colorEndR[slot] = ce != null ? VfxSimColor.srgbToLinear(ce.r()) : 1f;
        colorEndG[slot] = ce != null ? VfxSimColor.srgbToLinear(ce.g()) : 1f;
        colorEndB[slot] = ce != null ? VfxSimColor.srgbToLinear(ce.b()) : 1f;
        colorEndA[slot] = ce != null ? ce.a() : 0f;

        u0[slot] = 0f;
        v0[slot] = 0f;
        u1[slot] = 1f;
        v1[slot] = 1f;
        Arrays.fill(customState, slot * CUSTOM_STATE_SLOTS,
                (slot + 1) * CUSTOM_STATE_SLOTS, 0.0);

        context.slot = slot;
        context.callbackSocket = socketPose;
        callbackRandom.setState(rngState[slot]);
        context.random = callbackRandom;
        sampler.onSpawn(context);
        rngState[slot] = callbackRandom.getState();
        lifetime[slot] = Math.max(1e-4f, lifetime[slot]);
        return slot;
    }

    private void removeAt(int index) {
        int last = --size;
        if (index == last) {
            return;
        }
        px[index] = px[last];
        py[index] = py[last];
        pz[index] = pz[last];
        vx[index] = vx[last];
        vy[index] = vy[last];
        vz[index] = vz[last];
        ax[index] = ax[last];
        ay[index] = ay[last];
        az[index] = az[last];
        drag[index] = drag[last];
        age[index] = age[last];
        lifetime[index] = lifetime[last];
        rotation[index] = rotation[last];
        angularVelocity[index] = angularVelocity[last];
        rngState[index] = rngState[last];

        sizeStartW[index] = sizeStartW[last];
        sizeStartH[index] = sizeStartH[last];
        sizeEndW[index] = sizeEndW[last];
        sizeEndH[index] = sizeEndH[last];
        colorStartR[index] = colorStartR[last];
        colorStartG[index] = colorStartG[last];
        colorStartB[index] = colorStartB[last];
        colorStartA[index] = colorStartA[last];
        colorEndR[index] = colorEndR[last];
        colorEndG[index] = colorEndG[last];
        colorEndB[index] = colorEndB[last];
        colorEndA[index] = colorEndA[last];

        outW[index] = outW[last];
        outH[index] = outH[last];
        outRot[index] = outRot[last];
        outR[index] = outR[last];
        outG[index] = outG[last];
        outB[index] = outB[last];
        outA[index] = outA[last];
        u0[index] = u0[last];
        v0[index] = v0[last];
        u1[index] = u1[last];
        v1[index] = v1[last];
        System.arraycopy(customState, last * CUSTOM_STATE_SLOTS,
                customState, index * CUSTOM_STATE_SLOTS, CUSTOM_STATE_SLOTS);
    }

    private void refreshAppearances(Matrix4dc socketPose) {
        for (int i = 0; i < size; i++) {
            evaluateAppearanceForSlot(i, socketPose);
        }
    }

    private void evaluateAppearanceForSlot(int slot, Matrix4dc socketPose) {
        context.slot = slot;
        context.callbackSocket = socketPose;
        callbackRandom.setState(rngState[slot]);
        context.random = callbackRandom;
        sampler.onAppearance(context);
        rngState[slot] = callbackRandom.getState();
        outA[slot] *= alphaMultiplier;
    }

    private void recordSocketPose(Matrix4dc socketPose) {
        lastSocketPose.set(socketPose);
        hasSocketPose = true;
    }

    private void syncClockBaseline(double nowSeconds) {
        if (!hasLastUpdate || nowSeconds > lastUpdateSeconds) {
            lastUpdateSeconds = nowSeconds;
            hasLastUpdate = true;
        }
    }

    private static boolean isFinitePose(Matrix4dc m) {
        return m != null && Double.isFinite(m.m30()) && Double.isFinite(m.m31()) && Double.isFinite(m.m32());
    }

    /**
     * Writes live particles into {@code out} starting at {@code offset} as consecutive 14-float instances.
     * Pure read-only operation (safe to call for multiple views / eyes at the same simulation state).
     * Camera-relative coordinates are computed in double precision before narrowing to float.
     *
     * @return number of particles actually written (bounded by {@code out} remaining capacity)
     */
    public int writeInstances(float[] out, int offset, double camX, double camY, double camZ) {
        if (out == null || offset < 0 || offset >= out.length || size == 0) {
            return 0;
        }
        int count = Math.min(size, (out.length - offset) / INSTANCE_FLOATS);
        boolean local = space == VfxManifest.ParticleSpace.LOCAL;
        Matrix4dc socket = lastSocketPose;
        for (int i = 0; i < count; i++) {
            double wx = px[i];
            double wy = py[i];
            double wz = pz[i];
            if (local && hasSocketPose) {
                // Local particle coordinates and velocities are in blocks: apply socket orientation only,
                // stripping any residual scale on the basis columns so PMX/root scale never changes block distances.
                double e00 = socket.m00(), e01 = socket.m01(), e02 = socket.m02();
                double e10 = socket.m10(), e11 = socket.m11(), e12 = socket.m12();
                double e20 = socket.m20(), e21 = socket.m21(), e22 = socket.m22();
                double lenX = Math.sqrt(e00 * e00 + e01 * e01 + e02 * e02);
                double lenY = Math.sqrt(e10 * e10 + e11 * e11 + e12 * e12);
                double lenZ = Math.sqrt(e20 * e20 + e21 * e21 + e22 * e22);
                if (lenX > 1e-12) {
                    e00 /= lenX;
                    e01 /= lenX;
                    e02 /= lenX;
                }
                if (lenY > 1e-12) {
                    e10 /= lenY;
                    e11 /= lenY;
                    e12 /= lenY;
                }
                if (lenZ > 1e-12) {
                    e20 /= lenZ;
                    e21 /= lenZ;
                    e22 /= lenZ;
                }
                wx = e00 * px[i] + e10 * py[i] + e20 * pz[i] + socket.m30();
                wy = e01 * px[i] + e11 * py[i] + e21 * pz[i] + socket.m31();
                wz = e02 * px[i] + e12 * py[i] + e22 * pz[i] + socket.m32();
            }
            int base = offset + i * INSTANCE_FLOATS;
            out[base] = (float) (wx - camX);
            out[base + 1] = (float) (wy - camY);
            out[base + 2] = (float) (wz - camZ);
            out[base + 3] = outW[i];
            out[base + 4] = outH[i];
            out[base + 5] = outRot[i];
            out[base + 6] = outR[i];
            out[base + 7] = outG[i];
            out[base + 8] = outB[i];
            out[base + 9] = outA[i];
            out[base + 10] = u0[i];
            out[base + 11] = v0[i];
            out[base + 12] = u1[i];
            out[base + 13] = v1[i];
        }
        return count;
    }

    public int writeInstances(float[] out, double camX, double camY, double camZ) {
        return writeInstances(out, 0, camX, camY, camZ);
    }

    public static int instanceFloatCount(int particleCount) {
        return Math.max(0, particleCount) * INSTANCE_FLOATS;
    }
}
