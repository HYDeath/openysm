package rip.ysm.velocity;

import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PacketLaneTest {

    private final ArrayDeque<Runnable> started = new ArrayDeque<>();
    private final List<Throwable> errors = new ArrayList<>();
    private final PacketLane lane = new PacketLane(1L, started::add, errors::add);
    private final List<Integer> done = new ArrayList<>();

    @Test
    void takesNoMoreThanItsLimitAndGoesOnAfterwards() {
        for (int i = 0; i < PacketLane.MAX_WAITING; i++) {
            int n = i;
            assertTrue(lane.add(() -> done.add(n)));
        }
        assertFalse(lane.add(() -> done.add(-1)));
        assertTrue(lane.add(() -> done.add(PacketLane.MAX_WAITING), true), "what the bridge itself decided is never dropped");
        assertEquals(1, started.size(), "one worker, however much waits");
        started.poll().run();
        assertEquals(IntStream.rangeClosed(0, PacketLane.MAX_WAITING).boxed().toList(), done);
        assertTrue(lane.add(() -> done.add(-2)));
        started.poll().run();
        assertEquals(-2, done.get(done.size() - 1));
    }

    @Test
    void anErrorDoesNotStopTheRest() {
        lane.add(() -> {
            throw new IllegalStateException("bad packet");
        });
        lane.add(() -> done.add(1));
        started.poll().run();
        assertEquals(1, errors.size());
        assertEquals(List.of(1), done);
    }

    @Test
    void aClosedLaneForgetsWhatWaitedAndTakesNothingMore() {
        lane.add(() -> done.add(1));
        lane.close();
        started.poll().run();
        assertFalse(lane.add(() -> done.add(2)));
        assertEquals(List.of(), done);
    }

    @Test
    void manyThreadsWorkOneAfterAnother() throws Exception {
        ExecutorService pool = Executors.newCachedThreadPool();
        try {
            PacketLane real = new PacketLane(1L, pool, errors::add);
            CountDownLatch all = new CountDownLatch(20_000);
            for (int i = 0; i < 20_000; i++) {
                int n = i;
                while (!real.add(() -> {
                    done.add(n); // a plain list: it would break if two ran at once
                    all.countDown();
                })) {
                    Thread.onSpinWait();
                }
            }
            assertTrue(all.await(10L, TimeUnit.SECONDS));
            assertEquals(IntStream.range(0, 20_000).boxed().toList(), done);
            assertEquals(List.of(), errors);
        } finally {
            pool.shutdownNow();
        }
    }
}
