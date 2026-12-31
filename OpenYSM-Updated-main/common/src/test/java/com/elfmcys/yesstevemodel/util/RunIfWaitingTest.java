package com.elfmcys.yesstevemodel.util;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** C17: a job that no worker has begun with is done by who needs it; one that is being done is never done twice. */
class RunIfWaitingTest {

    @Test
    void waitingJobsRunHereRunningOnesDoNot() throws Exception {
        CountDownLatch go = new CountDownLatch(1);
        CountDownLatch begun = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        Future<?> running = YSMThreadPool.submit(() -> {
            runs.incrementAndGet();
            begun.countDown();
            await(go);
        });
        begun.await();
        List<Future<?>> others = new ArrayList<>();
        for (int i = 0; i < 64; i++) others.add(YSMThreadPool.submit(() -> await(go))); // every worker is busy now
        AtomicInteger done = new AtomicInteger();
        Thread[] by = new Thread[1];
        Future<Integer> waiting = YSMThreadPool.submitCallable(() -> {
            by[0] = Thread.currentThread();
            return done.incrementAndGet();
        });

        YSMThreadPool.runIfWaiting(waiting);
        assertTrue(waiting.isDone());
        assertSame(Thread.currentThread(), by[0]);

        YSMThreadPool.runIfWaiting(running); // returns at once
        assertFalse(running.isDone());

        go.countDown();
        for (Future<?> other : others) other.get(5, TimeUnit.SECONDS);
        running.get(5, TimeUnit.SECONDS);
        assertEquals(1, waiting.get());
        assertEquals(1, done.get());
        assertEquals(1, runs.get());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }
}
