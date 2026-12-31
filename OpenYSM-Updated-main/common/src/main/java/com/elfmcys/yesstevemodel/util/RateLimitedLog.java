package com.elfmcys.yesstevemodel.util;

import com.elfmcys.yesstevemodel.YesSteveModel;

/** Warnings that something from outside can trigger at will: at most one line per gap, with the number of lines left out. */
public final class RateLimitedLog {

    private final long gapNanos;

    private long nextAt = System.nanoTime();

    private int leftOut;

    public RateLimitedLog(long gapSeconds) {
        this.gapNanos = gapSeconds * 1_000_000_000L;
    }

    public synchronized void warn(String message) {
        long now = System.nanoTime();
        if (now - this.nextAt < 0L) {
            this.leftOut++;
            return;
        }
        this.nextAt = now + this.gapNanos;
        YesSteveModel.LOGGER.warn("[YSM] {}{}", message, this.leftOut == 0 ? "" : " (" + this.leftOut + " similar warnings left out)");
        this.leftOut = 0;
    }

    /** The start of a text that came from outside, short enough for a log line. */
    public static String shorten(String text) {
        String line = text.replace('\n', ' ').replace('\r', ' ');
        return line.length() <= 160 ? line : line.substring(0, 160) + "... (" + text.length() + " characters)";
    }
}
