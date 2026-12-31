package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P16: which model a match forces on a player, whatever else happens at that moment. */
class ForceOrderTest {

    private static final int ROUNDS = 300;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private BridgeHarness harness;
    private BridgeHarness.FakeServer arena;
    private BridgeHarness.FakePlayer a;
    private BridgeHarness.FakePlayer viewer;
    private String own;

    @BeforeEach
    void twoPlayers(@TempDir Path dir) throws Exception {
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena", "lobby");
        harness.awaitModels();
        arena = harness.servers.get("arena");
        a = harness.join(0, "arena");
        viewer = harness.join(1, "arena");
        harness.advance(20_000L);
        own = worn();
        harness.velocityThreads = pool;
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        pool.shutdownNow();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private Map<?, ?> map(String name) throws ReflectiveOperationException {
        Field field = harness.bridge.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Map<?, ?>) field.get(harness.bridge);
    }

    private static String modelOf(Object state) throws ReflectiveOperationException {
        if (state == null) {
            return null;
        }
        Field field = state.getClass().getDeclaredField("modelId");
        field.setAccessible(true);
        return (String) field.get(state);
    }

    private String worn() throws ReflectiveOperationException {
        return modelOf(map("playerModels").get(a.id));
    }

    private boolean forced() throws ReflectiveOperationException {
        return map("savedBeforeForce").containsKey(a.id);
    }

    /** What the other player's client was told last. */
    private String seen() {
        List<BridgeHarness.Received> got = harness.counters.perPlayer.getOrDefault(viewer.id, List.of());
        synchronized (got) {
            for (int i = got.size() - 1; i >= 0; i--) {
                if (got.get(i).packetId() == BridgeProtocol.S2C_SET_MODEL && got.get(i).entityId() == a.entityId) {
                    return got.get(i).model().split(":")[0];
                }
            }
        }
        return null;
    }

    private interface Check {
        boolean get() throws ReflectiveOperationException;
    }

    private static boolean within(long millis, Check done) throws Exception {
        for (long end = System.nanoTime() + millis * 1_000_000L; System.nanoTime() < end; Thread.sleep(1L)) {
            if (done.get()) {
                return true;
            }
        }
        return done.get();
    }

    private void force(String model) {
        harness.companionSays(arena, a, BridgeHarness.force(a, model, "t"));
    }

    private void clear() {
        harness.companionSays(arena, a, BridgeHarness.clearForce(a));
    }

    @Test
    void theLastWordOfTheMatchCounts() throws Exception {
        int wrong = 0;
        for (int i = 0; i < ROUNDS; i++) {
            force("team/T");
            force("team/CT");
            Thread.sleep(3L);
            wrong += within(500L, () -> forced() && "team/CT".equals(worn()) && "team/CT".equals(seen()) && own.equals(modelOf(map("savedBeforeForce").get(a.id)))) ? 0 : 1;
            clear();
            force("team/T");
            Thread.sleep(3L);
            wrong += within(500L, () -> forced() && "team/T".equals(worn()) && "team/T".equals(seen())) ? 0 : 1;
            clear();
            Thread.sleep(2L);
            wrong += within(500L, () -> !forced() && own.equals(worn())) ? 0 : 1;
            if (wrong > 5) {
                break;
            }
        }
        assertEquals(0, wrong);
    }

    @Test
    void whatThePlayerChoosesAtThatMomentDoesNotReplaceIt() throws Exception {
        int wrong = 0;
        for (int i = 0; i < ROUNDS && wrong <= 5; i++) {
            harness.clientSends(a, BridgeHarness.switchModel(i % 2 == 0 ? "nobody/has_this" : own, "x" + i));
            force("team/T");
            Thread.sleep(3L);
            wrong += within(500L, () -> forced() && "team/T".equals(worn()) && "team/T".equals(seen())) ? 0 : 1;
            clear();
            Thread.sleep(2L);
        }
        assertEquals(0, wrong);
    }

    @Test
    void aServerThePlayerHasLeftHasNoSay() throws Exception {
        harness.velocityThreads = null;
        harness.hop(a, "lobby");
        harness.advance(10_000L);
        force("team/T"); // was still on its way
        harness.advance(5_000L);
        assertFalse(forced());
        assertEquals(own, worn());
        harness.companionSays(harness.servers.get("lobby"), a, BridgeHarness.force(a, "team/CT", "t"));
        harness.advance(1_000L);
        clear();
        harness.advance(1_000L);
        assertTrue(forced());
        assertEquals("team/CT", worn());
    }

    @Test
    void whoLeavesAtThatMomentTakesNothingAlong() throws Exception {
        int wrong = 0;
        BridgeHarness.FakeServer lobby = harness.servers.get("lobby");
        for (int i = 0; i < ROUNDS && wrong <= 5; i++) {
            CyclicBarrier together = new CyclicBarrier(2);
            var match = pool.submit(() -> {
                together.await();
                force("team/T");
                return null;
            });
            together.await();
            harness.hop(a, "lobby", false);
            match.get(5L, TimeUnit.SECONDS);
            Thread.sleep(3L);
            wrong += within(200L, () -> !forced() && own.equals(worn())) ? 0 : 1;
            harness.companionSays(lobby, a, BridgeHarness.clearForce(a));
            harness.hop(a, "arena", false);
        }
        assertEquals(0, wrong);
    }

    @Test
    void aClientThatSendsTooMuchCannotKeepItAway() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        harness.beforeReceive = (to, packet) -> {
            if (to == viewer && packet.script().equals("v.x=0")) {
                try {
                    release.await(10L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        for (int round = 0; round < 8; round++) { // as fast as the limits allow
            for (int i = 0; i < 100; i++) {
                harness.clientSends(a, BridgeHarness.script(a, "v.x=" + (round * 100 + i)));
            }
            Thread.sleep(400L);
        }
        force("team/T");
        release.countDown();
        assertTrue(within(5_000L, () -> forced() && "team/T".equals(worn())));
    }

    /** At the end of a model sync the client names what it wears; that may still be the team model when the match is over. */
    @Test
    void theTeamModelNamedRightAfterTheMatchIsNoChoice() throws Exception {
        harness.velocityThreads = null;
        force("team/T");
        harness.advance(1_000L);
        clear();
        harness.clientSends(a, BridgeHarness.switchModel("team/T", "another"));
        harness.advance(2_000L);
        assertEquals(own, worn());
        assertEquals(own, modelOf(map("persistedStates").get(a.id)));
        assertEquals(own, seen());
        harness.clientSends(a, BridgeHarness.switchModel("my/choice", "x"));
        harness.clientSends(a, BridgeHarness.switchModel("team/T", "x"));
        harness.advance(2_000L);
        assertEquals("my/choice", worn(), "the choice may have been sent before the client heard that the match is over");
    }

    /** What is told about a player to one who gets them into view is as much in order with the match as the rest. */
    @Test
    void whoComesIntoViewAtThatMomentDoesNotKeepTheOldModel() throws Exception {
        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        harness.beforeReceive = (to, packet) -> {
            if (to == viewer && packet.packetId() == BridgeProtocol.S2C_SET_MODEL && packet.entityId() == a.entityId && packet.model().startsWith(own) && reading.getCount() > 0) {
                reading.countDown();
                try {
                    release.await(10L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        harness.companionSays(arena, viewer, BridgeHarness.trackPayload(viewer.id, a.id));
        assertTrue(reading.await(5L, TimeUnit.SECONDS));
        force("team/T");
        within(300L, () -> "team/T".equals(seen()));
        release.countDown();
        within(300L, () -> false);
        assertEquals("team/T", seen());
    }

    /** The answer that waits is lost with the server; the next one must not wait for it. */
    @Test
    void afterAServerChangeModelSwitchesAreAnswered() throws Exception {
        CountDownLatch blocked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        harness.beforeReceive = (to, packet) -> {
            if (to == viewer && packet.script().equals("v.block=1")) {
                blocked.countDown();
                try {
                    release.await(10L, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        };
        for (int i = 0; i < 8; i++) {
            harness.clientSends(a, BridgeHarness.switchModel("pack/quick", "x" + i));
        }
        harness.clientSends(a, BridgeHarness.script(a, "v.block=1"));
        assertTrue(blocked.await(5L, TimeUnit.SECONDS));
        harness.advance(1_000L); // the answer that waited has its turn after the script
        Thread.sleep(50L);
        harness.hop(a, "lobby");
        release.countDown();
        Thread.sleep(50L);
        harness.velocityThreads = null;
        harness.advance(20_000L);
        harness.clientSends(a, BridgeHarness.switchModel("pack/late", "x"));
        harness.advance(2_000L);
        assertTrue(harness.counters.perPlayer.get(a.id).stream().anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.model().equals("pack/late:x")));
    }

    /** Their game never answers, so nothing but the entity id says when the others can be told. */
    @Test
    void whoHasNoYsmIsSeenInTheTeamModelEvenWhenTheMatchIsQuicker() {
        harness.velocityThreads = null;
        BridgeHarness.FakePlayer guest = harness.join(2, "arena", false);
        guest.withoutYsm = true;
        harness.companionSays(arena, guest, BridgeHarness.force(guest, "team/T", "t"));
        harness.advance(500L);
        harness.companionSays(arena, guest, BridgeHarness.entityIdPayload(guest));
        harness.advance(5_000L);
        List<String> told = harness.counters.perPlayer.get(viewer.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == guest.entityId).map(BridgeHarness.Received::model).toList();
        assertEquals("team/T:t", told.isEmpty() ? null : told.get(told.size() - 1));
    }
}
