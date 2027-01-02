package com.shiroha.mmdskin.vfx.bedrock;

/**
 * Reusable mutable node-visit budget for Molang evaluation. Pass an instance to
 * {@link MolangContext#setSharedBudget(MolangBudget)} to enforce per-particle-step
 * (256 visits) or per-owner-step (65536 visits) caps across many expressions.
 */
public final class MolangBudget {
    private int remaining;
    private boolean exhausted;

    private MolangBudget(int visits) {
        reset(visits);
    }

    public static MolangBudget of(int visits) {
        return new MolangBudget(Math.max(0, visits));
    }

    public void reset(int visits) {
        this.remaining = Math.max(0, visits);
        this.exhausted = this.remaining <= 0;
    }

    public int remaining() {
        return remaining;
    }

    public boolean exhausted() {
        return exhausted;
    }

    /** Consumes one node visit; returns false once the budget is exhausted. */
    public boolean consume() {
        if (remaining <= 0) {
            exhausted = true;
            remaining = 0;
            return false;
        }
        remaining--;
        if (remaining == 0) {
            exhausted = true;
        }
        return true;
    }
}
