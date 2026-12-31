package rip.ysm.velocity;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ResyncQueueTest {

    private static final class Fixture {
        final AtomicLong now = new AtomicLong(1_000_000_000L);
        final List<UUID> started = new ArrayList<>();
        final List<ResyncQueue.Reason> reasons = new ArrayList<>();
        ResyncQueue.Result nextResult = ResyncQueue.Result.STARTED;
        ResyncQueue queue;

        Fixture(double urgentPerSecond, double refreshPerSecond) {
            queue = new ResyncQueue((id, reason) -> {
                started.add(id);
                reasons.add(reason);
                return nextResult;
            }, urgentPerSecond, refreshPerSecond, null, now::get);
        }

        void advanceMillis(long millis) {
            now.addAndGet(TimeUnit.MILLISECONDS.toNanos(millis));
        }
    }

    @Test
    void aPlayerQueuedSeveralTimesIsStartedOnce() {
        Fixture f = new Fixture(20, 3);
        UUID player = UUID.randomUUID();
        f.queue.enqueue(player, ResyncQueue.Reason.RELOAD, 0L);
        f.queue.enqueue(player, ResyncQueue.Reason.VISIBILITY, 0L);
        f.queue.enqueue(player, ResyncQueue.Reason.RELOAD, 0L);
        assertEquals(1, f.queue.size());
        f.queue.tick();
        f.queue.tick();
        assertEquals(1, f.started.size());
        assertEquals(0, f.queue.size());
    }

    @Test
    void refreshesAreReleasedAtTheConfiguredRateNotAllAtOnce() {
        Fixture f = new Fixture(20, 3);
        for (int i = 0; i < 30; i++) {
            f.queue.enqueue(UUID.randomUUID(), ResyncQueue.Reason.RELOAD, 0L);
        }
        f.queue.tick();
        assertEquals(3, f.started.size(), "first tick may use the burst only");
        f.queue.tick();
        assertEquals(3, f.started.size(), "no new budget without time passing");
        f.advanceMillis(1000);
        f.queue.tick();
        assertEquals(6, f.started.size(), "one more second, three more players");
        for (int second = 0; second < 20; second++) {
            f.advanceMillis(1000);
            f.queue.tick();
        }
        assertEquals(30, f.started.size());
    }

    @Test
    void joiningPlayersAreServedBeforeRefreshesAndAreNotHeldBackByThem() {
        Fixture f = new Fixture(20, 1);
        for (int i = 0; i < 10; i++) {
            f.queue.enqueue(UUID.randomUUID(), ResyncQueue.Reason.RELOAD, 0L);
        }
        UUID joiner = UUID.randomUUID();
        f.queue.enqueue(joiner, ResyncQueue.Reason.JOIN, 0L);
        f.queue.tick();
        assertEquals(joiner, f.started.get(0), "JOIN goes first");
        assertEquals(ResyncQueue.Reason.JOIN, f.reasons.get(0));
        assertTrue(f.started.size() >= 2, "a refresh still gets its own budget in the same tick");
    }

    @Test
    void skippedPlayersDoNotUseUpTheBudget() {
        Fixture f = new Fixture(20, 3);
        f.nextResult = ResyncQueue.Result.SKIPPED;
        for (int i = 0; i < 12; i++) {
            f.queue.enqueue(UUID.randomUUID(), ResyncQueue.Reason.RELOAD, 0L);
        }
        for (int i = 0; i < 6; i++) {
            f.queue.tick();
        }
        assertEquals(12, f.started.size(), "players whose index did not change drain without waiting for time to pass");
        assertEquals(0, f.queue.size());
        assertEquals(0L, f.queue.startedTotal(), "and none of them counts as a started sync");
    }

    @Test
    void aBusyPlayerIsRetriedLaterAndGivenUpAfterThirtySeconds() {
        Fixture f = new Fixture(20, 3);
        UUID busy = UUID.randomUUID();
        f.nextResult = ResyncQueue.Result.RETRY;
        f.queue.enqueue(busy, ResyncQueue.Reason.JOIN, 0L);
        f.queue.tick();
        assertEquals(1, f.started.size());
        assertEquals(1, f.queue.size(), "put back for a retry");
        f.queue.tick();
        assertEquals(1, f.started.size(), "not before the retry delay");
        f.advanceMillis(600);
        f.queue.tick();
        assertEquals(2, f.started.size());
        f.advanceMillis(31_000);
        f.queue.tick();
        assertEquals(0, f.queue.size());
        assertEquals(1L, f.queue.droppedTotal());
    }

    @Test
    void everybodyHearsOfAReloadHoweverManyThereAre() {
        Fixture f = new Fixture(20, 3);
        for (int i = 0; i < 300; i++) {
            f.queue.enqueue(new UUID(0L, i), ResyncQueue.Reason.RELOAD, 0L);
        }
        for (int i = 0; i < 1_100; i++) { // 110 s, at 3 players a second
            f.advanceMillis(100);
            f.queue.tick();
        }
        assertEquals(300, f.started.stream().distinct().count());
        assertEquals(0L, f.queue.droppedTotal());
    }

    @Test
    void theTimeSpentWaitingForOnesTurnDoesNotCountAsBusy() {
        Fixture f = new Fixture(20, 1);
        for (int i = 0; i < 45; i++) {
            f.queue.enqueue(new UUID(0L, i), ResyncQueue.Reason.RELOAD, 0L);
        }
        for (int i = 0; i < 40; i++) {
            f.advanceMillis(1_000);
            f.queue.tick();
        }
        f.nextResult = ResyncQueue.Result.RETRY; // the last ones are busy when it is their turn
        f.advanceMillis(1_000);
        f.queue.tick();
        int left = f.queue.size();
        f.advanceMillis(1_000);
        f.queue.tick();
        assertEquals(left, f.queue.size(), "dropped at the first try");
        f.nextResult = ResyncQueue.Result.STARTED;
        for (int i = 0; i < 20; i++) {
            f.advanceMillis(1_000);
            f.queue.tick();
        }
        assertEquals(45, f.started.stream().distinct().count());
        assertEquals(0L, f.queue.droppedTotal());
    }

    @Test
    void anOperatorForceIsNotDowngradedByAnEarlierReloadRequest() {
        Fixture f = new Fixture(20, 3);
        UUID player = UUID.randomUUID();
        f.queue.enqueue(player, ResyncQueue.Reason.RELOAD, 0L);
        f.queue.enqueue(player, ResyncQueue.Reason.FORCED, 0L);
        f.queue.tick();
        assertEquals(ResyncQueue.Reason.FORCED, f.reasons.get(0));
    }

    @Test
    void aDelayedRequestWaitsForItsTime() {
        Fixture f = new Fixture(20, 3);
        f.queue.enqueue(UUID.randomUUID(), ResyncQueue.Reason.JOIN, 500L);
        f.queue.tick();
        assertEquals(0, f.started.size());
        f.advanceMillis(500);
        f.queue.tick();
        assertEquals(1, f.started.size());
    }

    /** A private model is offered to those who lack it, a new list goes to everybody whose list changed: one must not be taken for the other. */
    @Test
    void aReloadTakesThePlaceOfAnOffer() {
        Fixture f = new Fixture(20, 3);
        UUID player = UUID.randomUUID();
        f.queue.enqueue(player, ResyncQueue.Reason.VISIBILITY, 0L);
        f.queue.enqueue(player, ResyncQueue.Reason.RELOAD, 0L);
        f.queue.enqueue(player, ResyncQueue.Reason.VISIBILITY, 0L);
        f.queue.tick();
        assertEquals(java.util.List.of(ResyncQueue.Reason.RELOAD), f.reasons);
    }
}
