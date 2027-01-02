package com.shiroha.mmdskin.vfx.bedrock;

import java.util.Random;

/**
 * Mutable per-evaluation variable environment and deterministic RNG for restricted Molang.
 * One context may be reused by an emitter runtime; particle random slots are fixed at birth
 * and must be restored from particle storage before step/draw evaluation.
 */
public final class MolangContext {
    public static final int MAX_NODE_VISITS_PER_EXPRESSION = 128;

    private double particleAge;
    private double particleLifetime;
    private double emitterAge;
    private double emitterLifetime;
    private final double[] particleRandom = new double[4];
    private final double[] emitterRandom = new double[4];
    private final Random random = new Random();

    private final MolangBudget expressionBudget = MolangBudget.of(MAX_NODE_VISITS_PER_EXPRESSION);
    private MolangBudget sharedBudget;
    private int faultCount;
    private int totalFaultCount;
    private String lastFault;
    private String currentFault;

    public MolangContext() {
        this(0L);
    }

    public MolangContext(long seed) {
        seed(seed);
        resetSlotsToMidpoint();
    }

    public void seed(long seed) {
        random.setSeed(seed);
        faultCount = 0;
        totalFaultCount = 0;
        lastFault = null;
        currentFault = null;
        sharedBudget = null;
    }

    public Random random() {
        return random;
    }

    public double nextRandomUnit() {
        return random.nextDouble();
    }

    public void resetSlotsToMidpoint() {
        for (int i = 0; i < 4; i++) {
            particleRandom[i] = 0.5;
            emitterRandom[i] = 0.5;
        }
    }

    /** Rolls emitter_random_1..4 once at the start of an emitter active cycle. */
    public void rollEmitterRandoms() {
        for (int i = 0; i < 4; i++) {
            emitterRandom[i] = random.nextDouble();
        }
    }

    /** Rolls particle_random_1..4 once at particle birth. */
    public void rollParticleRandoms() {
        for (int i = 0; i < 4; i++) {
            particleRandom[i] = random.nextDouble();
        }
    }

    public double particleAge() {
        return particleAge;
    }

    public void setParticleAge(double particleAge) {
        this.particleAge = particleAge;
    }

    public double particleLifetime() {
        return particleLifetime;
    }

    public void setParticleLifetime(double particleLifetime) {
        this.particleLifetime = particleLifetime;
    }

    public void setParticleState(double age, double lifetime) {
        this.particleAge = age;
        this.particleLifetime = lifetime;
    }

    public double emitterAge() {
        return emitterAge;
    }

    public void setEmitterAge(double emitterAge) {
        this.emitterAge = emitterAge;
    }

    public double emitterLifetime() {
        return emitterLifetime;
    }

    public void setEmitterLifetime(double emitterLifetime) {
        this.emitterLifetime = emitterLifetime;
    }

    public void setEmitterState(double age, double lifetime) {
        this.emitterAge = age;
        this.emitterLifetime = lifetime;
    }

    public double particleRandom(int slot1To4) {
        return particleRandom[checkSlot(slot1To4)];
    }

    public double emitterRandom(int slot1To4) {
        return emitterRandom[checkSlot(slot1To4)];
    }

    public void setParticleRandom(int slot1To4, double value) {
        particleRandom[checkSlot(slot1To4)] = value;
    }

    public void setEmitterRandom(int slot1To4, double value) {
        emitterRandom[checkSlot(slot1To4)] = value;
    }

    public void setParticleRandoms(double r1, double r2, double r3, double r4) {
        particleRandom[0] = r1;
        particleRandom[1] = r2;
        particleRandom[2] = r3;
        particleRandom[3] = r4;
    }

    public void setEmitterRandoms(double r1, double r2, double r3, double r4) {
        emitterRandom[0] = r1;
        emitterRandom[1] = r2;
        emitterRandom[2] = r3;
        emitterRandom[3] = r4;
    }

    /** Optional shared budget (e.g. 256 per particle step or 65536 per owner step). */
    public MolangBudget sharedBudget() {
        return sharedBudget;
    }

    public void setSharedBudget(MolangBudget sharedBudget) {
        this.sharedBudget = sharedBudget;
    }

    public int faultCount() {
        return faultCount;
    }

    public int totalFaultCount() {
        return totalFaultCount;
    }

    public boolean hasFault() {
        return currentFault != null;
    }

    public String lastFault() {
        return lastFault;
    }

    void beginEvaluation() {
        expressionBudget.reset(MAX_NODE_VISITS_PER_EXPRESSION);
        currentFault = null;
        faultCount = 0;
    }

    void consumeNode() {
        if (!expressionBudget.consume()) {
            throw EvalAbort.BUDGET;
        }
        if (sharedBudget != null && !sharedBudget.consume()) {
            throw EvalAbort.BUDGET;
        }
    }

    double fault(String reason) {
        if (currentFault == null) {
            currentFault = reason;
            lastFault = reason;
            faultCount++;
            totalFaultCount++;
        }
        throw EvalAbort.FAULT;
    }

    private static int checkSlot(int slot) {
        if (slot < 1 || slot > 4) {
            throw new IllegalArgumentException("Random slot must be 1..4: " + slot);
        }
        return slot - 1;
    }

    /** Stackless control signal for immediate bounded unwind on budget or domain faults. */
    static final class EvalAbort extends RuntimeException {
        static final EvalAbort BUDGET = new EvalAbort("Molang evaluation node budget exceeded");
        static final EvalAbort FAULT = new EvalAbort("Molang runtime domain/non-finite fault");

        private EvalAbort(String message) {
            super(message, null, false, false);
        }
    }
}
