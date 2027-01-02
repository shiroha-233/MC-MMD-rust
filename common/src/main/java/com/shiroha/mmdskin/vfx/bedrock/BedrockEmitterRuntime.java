package com.shiroha.mmdskin.vfx.bedrock;

/**
 * Per-activation emitter state machine for a compiled Bedrock particle plan.
 * Handles instant vs steady rate, looping active/sleep cycles, expression lifetimes,
 * once-per-cycle instant burst emission, steady spawn remainder, and dropped-spawn accounting.
 * Thread-confined to the owner/particle simulation thread.
 */
public final class BedrockEmitterRuntime {
    public enum LifetimeKind { ONCE, LOOPING, EXPRESSION }
    public enum RateKind { INSTANT, STEADY, EXPRESSION }

    private final BedrockParticlePlan plan;
    private final MolangContext context;

    private long initialSeed;
    private double cycleAge;
    private double totalAge;
    private boolean activePhase = true;
    private boolean spawnedInstantThisCycle;
    private boolean spawningStopped;
    private double steadyAccumulator;
    private long pendingInstantIntents;
    private long droppedSpawnCount;
    private long totalSpawnedCount;
    private long cycleIndex;

    BedrockEmitterRuntime(BedrockParticlePlan plan, long seed) {
        this.plan = plan;
        this.context = new MolangContext(seed);
        begin(seed);
    }

    public MolangContext context() {
        return context;
    }

    public void begin(long seed) {
        initialSeed = seed;
        context.seed(seed);
        context.rollEmitterRandoms();
        resetCycleState();
        cycleIndex = 0;
        totalAge = 0;
        droppedSpawnCount = 0;
        totalSpawnedCount = 0;
        spawningStopped = false;
        context.setEmitterState(0.0, currentCycleLifetime());
    }

    private void resetCycleState() {
        cycleAge = 0;
        activePhase = true;
        spawnedInstantThisCycle = false;
        steadyAccumulator = 0;
        pendingInstantIntents = 0;
    }

    /** Stops future emission (parent effect ended); already born particles continue their own lifetime. */
    public void stopSpawning() {
        spawningStopped = true;
    }

    public boolean spawningActive() {
        return !spawningStopped && activePhase;
    }

    public double cycleAge() {
        return cycleAge;
    }

    public double totalAge() {
        return totalAge;
    }

    public long cycleIndex() {
        return cycleIndex;
    }

    public long droppedSpawnCount() {
        return droppedSpawnCount;
    }

    public long totalSpawnedCount() {
        return totalSpawnedCount;
    }

    public double currentCycleLifetime() {
        return activeDuration();
    }

    /**
     * Advances emitter by dtSeconds and returns how many particles the caller should spawn now
     * (bounded by availableCapacity and plan max cap). Excess backlog is dropped and counted.
     * Call plan.spawn(...) exactly the returned number of times in the same step.
     */
    public int step(double dtSeconds, int availableCapacity) {
        if (dtSeconds < 0 || !Double.isFinite(dtSeconds) || spawningStopped || dtSeconds == 0) {
            return 0;
        }
        int totalToSpawn = 0;
        double remaining = dtSeconds;
        int guard = 0;
        while (remaining > 1e-12 && guard++ < 512) {
            double dt = Math.min(remaining, 1.0);
            totalToSpawn += advanceSubstep(dt, availableCapacity - totalToSpawn);
            remaining -= dt;
        }
        if (remaining > 1e-12) {
            droppedSpawnCount += (long) Math.floor(remaining * Math.max(steadyRateForDrop(), 1.0));
        }
        return totalToSpawn;
    }

    private double steadyRateForDrop() {
        return plan.steadyRate() > 0 ? plan.steadyRate() : 1.0;
    }

    private int advanceSubstep(double dt, int availableCapacity) {
        int toSpawn = 0;
        if (!spawningStopped) {
            double t = dt;
            int guard = 0;
            while (t > 1e-12 && guard++ < 16 && !spawningStopped) {
                double phaseEnd = activePhase ? activeDuration() : (activeDuration() + Math.max(0.0, plan.sleepTime()));
                double phaseRemaining = phaseEnd - cycleAge;
                double chunk = Math.min(t, Math.max(0.0, phaseRemaining));
                if (chunk > 0) {
                    advanceWithinPhase(chunk);
                    cycleAge += chunk;
                    t -= chunk;
                }
                // Grant what this chunk earned before any phase rollover clears the accumulators,
                // otherwise a sub-step ending exactly on the boundary silently drops its particles.
                toSpawn += drainIntents(availableCapacity - toSpawn);
                if (cycleAge >= phaseEnd - 1e-9) {
                    if (activePhase) {
                        if (plan.lifetimeKind() == LifetimeKind.LOOPING || plan.lifetimeKind() == LifetimeKind.EXPRESSION) {
                            if (plan.sleepTime() > 1e-6) {
                                activePhase = false;
                                steadyAccumulator = 0;
                            } else {
                                startNextCycle();
                            }
                        } else {
                            activePhase = false;
                            spawningStopped = true;
                            break;
                        }
                    } else {
                        startNextCycle();
                    }
                }
                if (chunk <= 1e-12) {
                    break;
                }
            }
        } else {
            cycleAge += dt;
        }

        toSpawn += drainIntents(availableCapacity - toSpawn);
        totalSpawnedCount += toSpawn;
        totalAge += dt;
        context.setEmitterState(cycleAge, currentCycleLifetime());
        return toSpawn;
    }

    /** Converts accumulated spawn intents into grants bounded by {@code availableCapacity}. */
    private int drainIntents(int availableCapacity) {
        int allowed = Math.max(0, Math.min(availableCapacity, plan.maxParticles()));
        int toSpawn = 0;
        if (pendingInstantIntents > 0) {
            int want = (int) Math.min(Integer.MAX_VALUE, pendingInstantIntents);
            int grant = Math.min(want, allowed);
            toSpawn += grant;
            droppedSpawnCount += (want - grant);
            pendingInstantIntents = 0;
        }
        if (steadyAccumulator >= 1.0 - 1e-9 && !spawningStopped) {
            if (steadyAccumulator < 1.0) {
                steadyAccumulator = 1.0;
            }
            int full = (int) Math.min(Integer.MAX_VALUE, Math.floor(steadyAccumulator + 1e-9));
            int grant = Math.min(full, Math.max(0, allowed - toSpawn));
            toSpawn += grant;
            if (full > grant) {
                droppedSpawnCount += (full - grant);
            }
            steadyAccumulator -= full;
            if (steadyAccumulator < 0 || Math.abs(steadyAccumulator) < 1e-12) {
                steadyAccumulator = 0;
            }
        }
        return toSpawn;
    }

    private void advanceWithinPhase(double dt) {
        context.setEmitterState(cycleAge, activeDuration());
        if (plan.rateKind() == RateKind.INSTANT) {
            if (!spawnedInstantThisCycle) {
                spawnedInstantThisCycle = true;
                long requested;
                if (plan.instantCountExpression() != null) {
                    double v = plan.instantCountExpression().evaluate(context, plan.burstMin());
                    requested = Math.round(v);
                } else {
                    double lo = plan.burstMin();
                    double hi = plan.burstMax();
                    if (hi > lo) {
                        requested = Math.round(Math.floor(lo + Math.floor(context.nextRandomUnit() * (hi - lo + 1.0))));
                    } else {
                        requested = Math.round(lo);
                    }
                }
                requested = Math.max(0L, Math.min(plan.maxParticles(), requested));
                pendingInstantIntents += requested;
            }
        } else {
            MolangExpression rateExpr = plan.steadyRateExpression();
            double rate = rateExpr != null ? rateExpr.evaluate(context, plan.steadyRate()) : plan.steadyRate();
            if (rate > 0 && Double.isFinite(rate)) {
                steadyAccumulator += rate * dt;
            }
        }
        if (plan.lifetimeKind() == LifetimeKind.EXPRESSION && plan.emitterEndExpression() != null) {
            double endVal = plan.emitterEndExpression().evaluate(context, 0.0);
            if (endVal != 0.0) {
                spawningStopped = true;
            }
        }
    }

    private double activeDuration() {
        if (plan.lifetimeKind() == LifetimeKind.LOOPING) {
            return Math.max(0.001, plan.activeTime());
        }
        if (plan.activeTimeExpression() != null) {
            double v = plan.activeTimeExpression().evaluate(context, plan.activeTime());
            return Math.max(0.05, Math.min(30.0, v));
        }
        return Math.max(0.001, plan.activeTime());
    }

    private void startNextCycle() {
        cycleIndex++;
        initialSeed = initialSeed * 6364136223846793005L + 1442695040888963407L;
        resetCycleState();
        context.rollEmitterRandoms();
    }
}
