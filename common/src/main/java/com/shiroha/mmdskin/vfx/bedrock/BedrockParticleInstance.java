package com.shiroha.mmdskin.vfx.bedrock;

/**
 * Reusable per-particle simulation + draw state owned by the particle pool (no per-step allocation).
 * Birth order:
 * <ol>
 *   <li>{@link BedrockParticlePlan#spawn(BedrockEmitterRuntime, BedrockParticleInstance)} (or overload with inherited velocity).</li>
 *   <li>If {@link BedrockParticlePlan#localPosition()} is false, transform initial position/velocity from socket space
 *       to world space and store via {@link #setPosition} / {@link #setVelocity} (or pool owns its own arrays).</li>
 * </ol>
 * Per fixed simulation step call {@link BedrockParticlePlan#stepParticle(BedrockEmitterRuntime, BedrockParticleInstance, double)}.
 * Draw reads cached snapshot fields (size, color, UV, rotation) without re-evaluating Molang.
 */
public final class BedrockParticleInstance {
    final float[] particleRandoms = new float[4];
    final float[] motionRandoms = new float[4];

    double age;
    double lifetime;
    float x, y, z;
    float vx, vy, vz;
    float offsetX, offsetY, offsetZ;
    float baseSizeX, baseSizeY;
    double spinDeg, angularVelocityDeg;
    float accelX, accelY, accelZ;
    float drag;
    float rotationRad;
    boolean alive;
    boolean positionInitializedFromEmitter;
    long birthSerial;

    // Draw snapshot (computed once per simulation tick for all views)
    float sizeX, sizeY;
    float r = 1f, g = 1f, b = 1f, a = 1f;
    float u0, v0 = 0f, u1 = 1f, v1 = 1f;

    public double age() {
        return age;
    }

    public double lifetime() {
        return lifetime;
    }

    public float ageProgress() {
        return lifetime > 1e-6 ? (float) Math.min(1.0, Math.max(0.0, age / lifetime)) : 1f;
    }

    public float x() {
        return x;
    }

    public float y() {
        return y;
    }

    public float z() {
        return z;
    }

    public float vx() {
        return vx;
    }

    public float vy() {
        return vy;
    }

    public float vz() {
        return vz;
    }

    public void setPosition(float x, float y, float z) {
        this.x = x;
        this.y = y;
        this.z = z;
    }

    public void setVelocity(float vx, float vy, float vz) {
        this.vx = vx;
        this.vy = vy;
        this.vz = vz;
    }

    public float particleRandom(int slot1To4) {
        return particleRandoms[slot1To4 - 1];
    }

    public float motionRandom(int slot1To4) {
        return motionRandoms[slot1To4 - 1];
    }

    public float offsetX() {
        return offsetX;
    }

    public float offsetY() {
        return offsetY;
    }

    public float offsetZ() {
        return offsetZ;
    }

    public double spinDeg() {
        return spinDeg;
    }

    public double angularVelocityDeg() {
        return angularVelocityDeg;
    }

    public float drag() {
        return drag;
    }

    public float accelX() {
        return accelX;
    }

    public float accelY() {
        return accelY;
    }

    public float accelZ() {
        return accelZ;
    }

    public float sizeX() {
        return sizeX;
    }

    public float sizeY() {
        return sizeY;
    }

    public float r() {
        return r;
    }

    public float g() {
        return g;
    }

    public float b() {
        return b;
    }

    public float a() {
        return a;
    }

    public float u0() {
        return u0;
    }

    public float v0() {
        return v0;
    }

    public float u1() {
        return u1;
    }

    public float v1() {
        return v1;
    }

    /** Rotation in radians (already converted once from external degrees). */
    public float rotationRad() {
        return rotationRad;
    }

    public boolean isAlive() {
        return alive;
    }

    public void clear() {
        age = 0;
        lifetime = 0;
        alive = false;
        positionInitializedFromEmitter = false;
        x = y = z = vx = vy = vz = 0f;
        r = g = b = a = 1f;
    }

    /** Updates motion state without allocating when pool keeps external world positions. */
    void advanceMotion(double dt, boolean integratePosition) {
        float damp = (float) Math.exp(-drag * dt);
        vx = (vx + (float) (accelX * dt)) * damp;
        vy = (vy + (float) (accelY * dt)) * damp;
        vz = (vz + (float) (accelZ * dt)) * damp;
        if (integratePosition) {
            x += vx * (float) dt;
            y += vy * (float) dt;
            z += vz * (float) dt;
        }
    }
}
