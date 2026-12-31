package com.elfmcys.yesstevemodel.molang.runtime;

/**
 * What all scripts that other clients sent for one entity may take together. {@link ScriptBudget} stops a single script; this stops a
 * stream of scripts that each stay inside that budget, and calls that are slow for their size.
 *
 * <p>Steps are refilled at {@link #PER_SECOND}. Time is refilled at 20 ms a second and saved up to 40 ms. Only scripts that repeat work are
 * timed, see {@link ScriptBudget#UNTIMED_STEPS}: a pause of the whole game would otherwise use up the time of scripts that did nothing
 * wrong, and what they should have set is not sent again.</p>
 */
public final class RemoteAllowance {

    public static final int PER_SECOND = ScriptBudget.MAX_STEPS;

    private static final double NANOS_PER_SECOND = 20_000_000.0d;

    private static final double MOST_NANOS = 40_000_000.0d;

    private static final double LEAST_NANOS = 200_000.0d;

    private double steps = PER_SECOND;

    private double nanos = MOST_NANOS;

    private long refilledAt = System.nanoTime();

    /** The time of a script starts; returns when it has to be over, in {@link System#nanoTime()}. */
    long begin(long now) {
        refill(now);
        return now + (long) Math.max(LEAST_NANOS, this.nanos);
    }

    void end(long started, long now) {
        this.nanos = Math.max(0.0d, this.nanos - (now - started));
    }

    int take(int wanted, long now) {
        refill(now);
        int granted = Math.min(wanted, (int) this.steps);
        this.steps -= granted;
        return granted;
    }

    private void refill(long now) {
        double seconds = (now - this.refilledAt) * 1.0e-9d;
        this.steps = Math.min(PER_SECOND, this.steps + seconds * PER_SECOND);
        this.nanos = Math.min(MOST_NANOS, this.nanos + seconds * NANOS_PER_SECOND);
        this.refilledAt = now;
    }
}
