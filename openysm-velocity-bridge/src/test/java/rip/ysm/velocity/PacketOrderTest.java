package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Velocity hands events to a pool of threads: packets that follow each other closely must still take effect in the order they came. */
class PacketOrderTest {

    private final ExecutorService pool = Executors.newCachedThreadPool();
    private BridgeHarness harness;
    private BridgeHarness.FakePlayer a;
    private BridgeHarness.FakePlayer b;
    private BridgeHarness.FakePlayer c;

    @BeforeEach
    void threePlayers(@TempDir Path dir) throws Exception {
        harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby", "survival");
        Thread.sleep(300L);
        a = harness.join(0, "lobby");
        b = harness.join(1, "lobby");
        c = harness.join(2, "lobby");
        harness.advance(20_000L);
        harness.velocityThreads = pool;
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        pool.shutdownNow();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private List<String> seenByB(BridgeHarness.FakePlayer source) {
        return harness.scripts(b, source).stream().map(BridgeHarness.Received::script).toList();
    }

    private static boolean within(long millis, BooleanSupplier done) throws InterruptedException {
        for (long end = System.nanoTime() + millis * 1_000_000L; System.nanoTime() < end; Thread.sleep(2L)) {
            if (done.getAsBoolean()) {
                return true;
            }
        }
        return done.getAsBoolean();
    }

    /** The first packet of a is slow to handle until {@code release} is opened. */
    private CountDownLatch holdFirst(String script) {
        CountDownLatch release = new CountDownLatch(1);
        harness.beforeReceive = (viewer, packet) -> {
            if (viewer == b && packet.script().equals(script)) {
                try {
                    release.await(5L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        return release;
    }

    @Test
    void aLaterPacketWaitsForAnEarlierOneOfTheSamePlayer() throws Exception {
        CountDownLatch release = holdFirst("v.x=1");
        harness.clientSends(a, BridgeHarness.script(a, "v.x=1"));
        harness.clientSends(a, BridgeHarness.script(a, "v.x=2"));
        within(300L, () -> !seenByB(a).isEmpty());
        release.countDown();
        assertTrue(within(2000L, () -> seenByB(a).size() == 2));
        assertEquals(List.of("v.x=1", "v.x=2"), seenByB(a));
    }

    @Test
    void otherPlayersDoNotWait() throws Exception {
        CountDownLatch release = holdFirst("v.x=1");
        harness.clientSends(a, BridgeHarness.script(a, "v.x=1"));
        harness.clientSends(c, BridgeHarness.script(c, "v.y=1"));
        assertTrue(within(2000L, () -> seenByB(c).equals(List.of("v.y=1"))), "c got through while a was held");
        assertEquals(List.of(), seenByB(a));
        release.countDown();
        assertTrue(within(2000L, () -> seenByB(a).equals(List.of("v.x=1"))));
    }

    /** Our own handler comes first on the network thread; whatever follows it (other plugins) must not end up there too. */
    @Test
    void whatFollowsOurHandlerRunsOnTheThreadPoolAgain() throws Exception {
        for (var method : harness.pluginMessageHandlers()) {
            assertEquals(com.velocitypowered.api.event.EventTask.class, method.getReturnType());
        }
        for (String channel : new String[]{"yes_steve_model:2_6_0", "openysm:bridge", "minecraft:brand"}) {
            assertTrue(harness.firstTask(a, channel, new byte[]{1, 2}).requiresAsync(), channel);
        }
    }

    @Test
    void whatWaitedForAnOldConnectionIsDropped() throws Exception {
        for (boolean disconnect : new boolean[]{false, true}) {
            CountDownLatch release = holdFirst("v.x=1");
            int before = seenByB(a).size();
            harness.clientSends(a, BridgeHarness.script(a, "v.x=1"));
            harness.clientSends(a, BridgeHarness.script(a, "v.x=old"));
            Thread.sleep(100L);
            if (disconnect) {
                harness.disconnect(a);
            } else {
                harness.hop(a, "survival");
            }
            release.countDown();
            assertTrue(within(2000L, () -> seenByB(a).size() > before));
            Thread.sleep(200L);
            assertTrue(seenByB(a).stream().noneMatch("v.x=old"::equals), seenByB(a).toString());
            if (!disconnect) {
                harness.hop(a, "lobby");
                harness.advance(5_000L);
                Thread.sleep(100L);
            }
        }
    }

    @Test
    void everyDragEndsOnItsLastValueForTheOthersAndInTheFile(@TempDir Path dir) throws Exception {
        for (int drag = 0; drag < 10; drag++) {
            for (int value = 0; value < 18; value++) {
                harness.clientSends(a, BridgeHarness.script(a, "v.x=" + (drag * 100 + value)));
            }
            int sent = (drag + 1) * 18;
            assertTrue(within(2000L, () -> seenByB(a).size() == sent), "all arrive");
        }
        assertEquals(IntStream.range(0, 180).mapToObj(i -> "v.x=" + (i / 18 * 100 + i % 18)).toList(), seenByB(a));
        harness.velocityThreads = null;
        harness.hop(a, "survival");
        harness.hop(b, "survival");
        harness.advance(20_000L);
        List<String> kept = harness.scripts(b, a).stream().filter(r -> r.atMillis() > 20_000L).map(BridgeHarness.Received::script).toList();
        assertEquals("v.x=917", kept.get(kept.size() - 1), "what is kept ends on the last value too");
    }
}
