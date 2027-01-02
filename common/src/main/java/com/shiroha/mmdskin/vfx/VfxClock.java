package com.shiroha.mmdskin.vfx;

/**
 * Controllable monotonic logical simulation clock (20 ticks/sec) decoupled from render frame counts.
 * When paused, logical time freezes completely so unpausing never produces a burst catch-up.
 */
public final class VfxClock {
    private double logicalSeconds;
    private long lastTick = Long.MIN_VALUE;
    private double lastPartialTick;
    private boolean paused;
    private boolean tickInitialized;
    private boolean secondsInitialized;

    public VfxClock() {
        this(0.0);
    }

    public VfxClock(double initialSeconds) {
        if (!Double.isFinite(initialSeconds) || initialSeconds < 0.0) {
            throw new IllegalArgumentException("initialSeconds must be finite and >= 0");
        }
        this.logicalSeconds = initialSeconds;
        this.secondsInitialized = initialSeconds > 0.0;
    }

    public double nowSeconds() {
        return logicalSeconds;
    }

    public boolean isPaused() {
        return paused;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public long currentTick() {
        return tickInitialized ? lastTick : 0L;
    }

    /** Advances clock to exact tick (partialTick = 0). Frozen while paused. */
    public double advanceToTick(long tick) {
        return advanceToTick(tick, 0.0);
    }

    /**
     * Advances logical time monotonically from a game tick + interpolation factor.
     * Repeated calls at the same (tick, partialTick) do not advance logical time.
     * Calls while paused sync the tick baseline without advancing logical time so unpausing
     * never produces a catch-up burst.
     */
    public double advanceToTick(long tick, double partialTick) {
        double clampedPartial = Double.isFinite(partialTick)
                ? Math.max(0.0, Math.min(1.0, partialTick))
                : 0.0;
        if (paused) {
            tickInitialized = true;
            lastTick = tick;
            lastPartialTick = clampedPartial;
            return logicalSeconds;
        }
        if (!tickInitialized) {
            tickInitialized = true;
            lastTick = tick;
            lastPartialTick = clampedPartial;
            if (!secondsInitialized) {
                secondsInitialized = true;
                logicalSeconds = tick / VfxLimits.TICKS_PER_SECOND + clampedPartial / VfxLimits.TICKS_PER_SECOND;
            }
            return logicalSeconds;
        }
        double deltaTicks = (tick - lastTick) + (clampedPartial - lastPartialTick);
        if (deltaTicks > 0.0) {
            secondsInitialized = true;
            logicalSeconds += deltaTicks / VfxLimits.TICKS_PER_SECOND;
            lastTick = tick;
            lastPartialTick = clampedPartial;
        }
        return logicalSeconds;
    }

    /** Directly advances logical time by {@code deltaSeconds} (ignored when paused or <= 0). */
    public double advanceBySeconds(double deltaSeconds) {
        if (paused || !Double.isFinite(deltaSeconds) || deltaSeconds <= 0.0) {
            return logicalSeconds;
        }
        secondsInitialized = true;
        logicalSeconds += deltaSeconds;
        return logicalSeconds;
    }

    public static double ticksToSeconds(double ticks) {
        return ticks / VfxLimits.TICKS_PER_SECOND;
    }
}
