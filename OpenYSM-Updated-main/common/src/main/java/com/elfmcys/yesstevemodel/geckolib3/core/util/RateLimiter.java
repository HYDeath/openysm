package com.elfmcys.yesstevemodel.geckolib3.core.util;

import java.util.concurrent.atomic.AtomicInteger;

public class RateLimiter {

    private static final double GOLDEN_RATIO = 0.6180339887498949;

    private static final AtomicInteger STARTED = new AtomicInteger();

    private float interval = 0.008333334f;

    private float aggregate = 1.0f;

    private float lastRequestTime = 0.0f;

    private boolean started = false;

    /**
     * 设置动画的目标帧率
     * @param limitPerSec 每秒更新的帧数 (例如: 24, 30, 60)
     */
    public void setRefreshRate(int limitPerSec) {
        float next = 1.0f / limitPerSec;
        if (this.started && next != this.interval) {
            this.aggregate *= next / this.interval; // the same share of the interval has passed, so those who were apart stay apart
        }
        this.interval = next;
    }

    /**
     * The first request after a start is always granted. With {@code spread} the second one comes after a share of the
     * interval that is another one for each limiter: players who come into view in the same frame would otherwise all
     * have their animation worked out in the same frame, again and again.
     */
    public boolean request(float time, boolean spread) {
        this.aggregate += time - this.lastRequestTime;
        this.lastRequestTime = time;
        if (this.started && this.aggregate < this.interval) {
            return false;
        }
        if (!this.started && spread) {
            this.aggregate = share(STARTED.getAndIncrement()) * this.interval;
        } else {
            this.aggregate %= this.interval;
        }
        this.started = true;
        return true;
    }

    /** Numbers that follow each other lie far apart between 0 and 1, however many of them there are. */
    static float share(int number) {
        double turns = (number & Integer.MAX_VALUE) * GOLDEN_RATIO;
        return (float) (turns - Math.floor(turns));
    }

    public float getInterval() {
        return this.interval;
    }

    public void reset() {
        this.aggregate = this.interval;
        this.lastRequestTime = 0.0f;
        this.started = false;
    }
}
