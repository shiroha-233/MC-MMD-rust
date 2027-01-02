package com.shiroha.mmdskin.vfx.simulation;

/**
 * Pure-Java deterministic SplitMix64 PRNG for VFX simulation.
 * Has no dependency on Minecraft, GL or native code. State can be saved/restored per particle slot
 * so simulation results are identical regardless of pool swap-remove order or render view count.
 */
public final class StableRandom {
    private static final long GAMMA = 0x9E3779B97F4A7C15L;
    private long state;

    public StableRandom(long seed) {
        this.state = seed;
    }

    public void setSeed(long seed) {
        this.state = seed;
    }

    public long getState() {
        return state;
    }

    public void setState(long state) {
        this.state = state;
    }

    public long nextLong() {
        long z = (state += GAMMA);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** Uniform double in [0, 1). */
    public double nextDouble() {
        return (nextLong() >>> 11) * 0x1.0p-53;
    }

    /** Uniform float in [0, 1). */
    public float nextFloat() {
        return (float) ((nextLong() >>> 40) * 0x1.0p-24);
    }

    public double nextDouble(double minInclusive, double maxExclusive) {
        if (maxExclusive <= minInclusive) {
            return minInclusive;
        }
        return minInclusive + nextDouble() * (maxExclusive - minInclusive);
    }

    public float nextFloat(float minInclusive, float maxExclusive) {
        if (maxExclusive <= minInclusive) {
            return minInclusive;
        }
        return minInclusive + nextFloat() * (maxExclusive - minInclusive);
    }

    /** Uniform integer in [0, boundExclusive). Returns 0 when boundExclusive &lt;= 0. */
    public int nextInt(int boundExclusive) {
        if (boundExclusive <= 0) {
            return 0;
        }
        return (int) Math.floor(nextDouble() * boundExclusive);
    }

    /** Writes a uniform direction on the unit sphere into {@code out3[0..2]}. */
    public void nextUnitVector(double[] out3) {
        double z = nextDouble(-1.0, 1.0);
        double angle = nextDouble(0.0, Math.PI * 2.0);
        double radial = Math.sqrt(Math.max(0.0, 1.0 - z * z));
        out3[0] = radial * Math.cos(angle);
        out3[1] = z;
        out3[2] = radial * Math.sin(angle);
    }

    /** Stable FNV-1a 64-bit hash of a string. */
    public static long hashString(String value) {
        if (value == null) {
            return 0L;
        }
        long hash = 0xCBF29CE484222325L;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            hash ^= (c & 0xFF);
            hash *= 0x100000001B3L;
            hash ^= (c >>> 8);
            hash *= 0x100000001B3L;
        }
        return hash;
    }

    /** Combines multiple seed parts (e.g. UUID msb/lsb, effect id hash, activation seq, birth seq). */
    public static long mixSeed(long... parts) {
        long acc = 0xD6E8FEB86659FD93L;
        for (long part : parts) {
            acc ^= part + GAMMA + (acc << 6) + (acc >>> 2);
            acc = mix64(acc);
        }
        return acc;
    }

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
