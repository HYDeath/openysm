package rip.ysm.velocity;

import java.util.function.LongSupplier;

/**
 * Small thread-safe token bucket used for two things: pacing model downloads (tokens are bytes) and
 * rate limiting client packets / resync starts (tokens are events).
 *
 * <p>Tokens refill continuously at {@code ratePerSecond} up to {@code burst}. {@link #acquire} may
 * take more tokens than the bucket holds (the bucket then goes into debt and the caller sleeps until
 * the debt is paid), so a single large request is paced instead of being rejected.</p>
 */
final class TokenBucket {

    private final double ratePerSecond;
    private final double burst;
    private final LongSupplier nanoClock;
    private double tokens;
    private long lastNanos;

    TokenBucket(double ratePerSecond, double burst) {
        this(ratePerSecond, burst, System::nanoTime);
    }

    TokenBucket(double ratePerSecond, double burst, LongSupplier nanoClock) {
        if (ratePerSecond <= 0.0d) {
            throw new IllegalArgumentException("ratePerSecond must be positive");
        }
        this.ratePerSecond = ratePerSecond;
        this.burst = Math.max(1.0d, burst);
        this.nanoClock = nanoClock;
        this.tokens = this.burst;
        this.lastNanos = nanoClock.getAsLong();
    }

    double ratePerSecond() {
        return ratePerSecond;
    }

    private void refill() {
        long now = nanoClock.getAsLong();
        long elapsed = now - lastNanos;
        if (elapsed > 0L) {
            tokens = Math.min(burst, tokens + elapsed * ratePerSecond / 1_000_000_000.0d);
            lastNanos = now;
        }
    }

    /** Takes {@code n} tokens if they are available right now. */
    synchronized boolean tryAcquire(double n) {
        refill();
        if (tokens >= n) {
            tokens -= n;
            return true;
        }
        return false;
    }

    /** Gives back tokens that were taken for work that turned out not to be needed. */
    synchronized void refund(double n) {
        tokens = Math.min(burst, tokens + n);
    }

    /** Takes {@code n} tokens (possibly going into debt) and returns how long the caller must wait, in nanoseconds. */
    synchronized long reserve(double n) {
        refill();
        tokens -= n;
        if (tokens >= 0.0d) {
            return 0L;
        }
        return (long) (-tokens * 1_000_000_000.0d / ratePerSecond);
    }

    /** Blocking variant of {@link #reserve}: sleeps until the reservation is paid for. */
    void acquire(double n) throws InterruptedException {
        long waitNanos = reserve(n);
        if (waitNanos > 0L) {
            Thread.sleep(waitNanos / 1_000_000L, (int) (waitNanos % 1_000_000L));
        }
    }
}
