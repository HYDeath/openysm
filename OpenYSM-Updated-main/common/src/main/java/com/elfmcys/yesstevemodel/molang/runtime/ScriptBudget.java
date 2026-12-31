package com.elfmcys.yesstevemodel.molang.runtime;

import com.elfmcys.yesstevemodel.util.RateLimitedLog;
import com.google.common.collect.MapMaker;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * How much repeated work scripts may still do. A step is one round of any loop, one call of a user function, one rolled die, one particle,
 * one sound, one deferred call or 16 copied fields of a struct; loops inside loops and the functions they call all take from the same
 * number. A script that runs out is stopped where it is.
 *
 * <p>Without this, three nested {@code loop(1024, ...)} are a thousand million rounds, and any player could send that to everybody else.</p>
 *
 * <p>Shared by an evaluator and its children, which all run on one thread. An evaluator lives for one animation step of one entity.</p>
 */
final class ScriptBudget {

    /** For one script. None of the models checked on 2026-12-25 has a loop in it; one full loop is 1024. */
    static final int MAX_STEPS = 4096;

    /** For all scripts of one entity in one animation step. */
    static final int MAX_STEPS_PER_FRAME = 16 * MAX_STEPS;

    /**
     * A script of another player has no time limit until it took this many steps. The scripts of the menus take none; without loops, a
     * script is as long as its text, and that is limited.
     */
    static final int UNTIMED_STEPS = 16;

    private static final RateLimitedLog LOG = new RateLimitedLog(30L);

    /** Scripts that were already reported, by identity. */
    private static final Map<Object, Boolean> REPORTED = new MapMaker().weakKeys().makeMap();

    private int depth;

    private int left = MAX_STEPS;

    private int leftInFrame = MAX_STEPS_PER_FRAME;

    private boolean stopped;

    private @Nullable Object script;

    private @Nullable RemoteAllowance remote;

    private boolean timed;

    private long startedAt;

    private long endsAt;

    /**
     * Called around every evaluation; only the outermost one starts a new script. Returns what {@link #exit} needs: the depth is put back
     * instead of counted down, so that it is right again even after a stack overflow somewhere inside.
     */
    int enter(Object script) {
        int outer = this.depth;
        this.depth = outer + 1;
        if (outer == 0) {
            this.left = MAX_STEPS;
            this.stopped = false;
            this.script = script;
        }
        return outer;
    }

    void exit(int outer) {
        this.depth = outer;
        if (outer == 0 && this.timed) {
            this.timed = false;
            if (this.remote != null) {
                this.remote.end(this.startedAt, System.nanoTime());
            }
        }
    }

    void setRemote(@Nullable RemoteAllowance remote) {
        this.remote = remote;
    }

    boolean isStopped() {
        return this.stopped;
    }

    /** Asked before every function call: false once the script is stopped, which a timed script also is when its time is up. */
    boolean mayCall() {
        if (this.timed && !this.stopped && System.nanoTime() - this.endsAt > 0L) {
            stop();
        }
        return !this.stopped;
    }

    /** Takes up to {@code wanted} steps and returns how many there were; fewer than wanted stops the script. */
    int take(int wanted) {
        if (wanted <= 0 || !mayCall()) {
            return 0;
        }
        int granted = Math.min(wanted, Math.min(this.left, this.leftInFrame));
        if (this.remote != null) {
            long now = System.nanoTime();
            granted = this.remote.take(granted, now);
            if (!this.timed && MAX_STEPS - this.left + granted > UNTIMED_STEPS) {
                this.timed = true;
                this.startedAt = now;
                this.endsAt = this.remote.begin(now);
            }
        }
        this.left -= granted;
        this.leftInFrame -= granted;
        if (granted < wanted) {
            stop();
        }
        return granted;
    }

    private void stop() {
        this.stopped = true;
        Object key = this.script;
        if (key == null || REPORTED.putIfAbsent(key, Boolean.TRUE) != null) {
            return;
        }
        LOG.warn(this.remote == null
                ? "A molang script of a model repeats too much work (more than " + MAX_STEPS + " loop rounds and function calls) and was stopped"
                : "A molang script that another player sent repeats too much work and was stopped");
    }
}
