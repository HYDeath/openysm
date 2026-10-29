package rip.ysm.velocity;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TokenBucketTest {

    @Test
    void startsFullAndRefillsWithTime() {
        AtomicLong now = new AtomicLong();
        TokenBucket bucket = new TokenBucket(10.0d, 5.0d, now::get);
        assertTrue(bucket.tryAcquire(5.0d));
        assertFalse(bucket.tryAcquire(1.0d));
        now.addAndGet(100_000_000L); // 0.1 s at 10/s = one token
        assertTrue(bucket.tryAcquire(1.0d));
        assertFalse(bucket.tryAcquire(1.0d));
    }

    @Test
    void neverHoldsMoreThanTheBurst() {
        AtomicLong now = new AtomicLong();
        TokenBucket bucket = new TokenBucket(10.0d, 5.0d, now::get);
        now.addAndGet(60L * 1_000_000_000L); // a minute of idle time
        assertTrue(bucket.tryAcquire(5.0d));
        assertFalse(bucket.tryAcquire(1.0d));
    }

    @Test
    void reservingMoreThanAvailableGoesIntoDebtAndReportsTheWait() {
        AtomicLong now = new AtomicLong();
        TokenBucket bucket = new TokenBucket(100.0d, 100.0d, now::get);
        assertEquals(0L, bucket.reserve(100.0d));
        long wait = bucket.reserve(50.0d); // 50 tokens in debt at 100/s = 0.5 s
        assertEquals(500_000_000L, wait, 1_000_000L);
        // the debt is paid by waiting: after 0.5 s the next small reservation is free again
        now.addAndGet(500_000_000L);
        assertEquals(0L, bucket.reserve(0.0d));
    }

    @Test
    void refundGivesTokensBackButNotBeyondTheBurst() {
        AtomicLong now = new AtomicLong();
        TokenBucket bucket = new TokenBucket(1.0d, 3.0d, now::get);
        assertTrue(bucket.tryAcquire(3.0d));
        bucket.refund(2.0d);
        assertTrue(bucket.tryAcquire(2.0d));
        assertFalse(bucket.tryAcquire(1.0d));
        bucket.refund(100.0d);
        assertTrue(bucket.tryAcquire(3.0d));
        assertFalse(bucket.tryAcquire(1.0d));
    }
}
