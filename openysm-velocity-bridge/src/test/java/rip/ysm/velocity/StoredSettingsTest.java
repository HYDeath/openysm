package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A client forgets the settings of a model whenever it loads that model, so what is stored must reach it after that. */
class StoredSettingsTest {

    private static final List<String> STORED = List.of("v.hat=1;", "v.cape=0;", "v.eyes=2;");
    private BridgeHarness harness;

    @BeforeEach
    void aProxyThatStartsWithStoredStates(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 2).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby");
        harness.clientsDownloadModels = true;
        Thread.sleep(1500L);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    /** Lets virtual and real time pass together: the model sync has real threads. */
    private void pass(long virtualMillis) throws InterruptedException {
        for (long t = 0; t < virtualMillis; t += 50L) {
            harness.advance(50L);
            Thread.sleep(5L);
        }
    }

    private BridgeHarness.FakePlayer joinAndSync(int index) throws InterruptedException {
        BridgeHarness.FakePlayer player = harness.join(index, "lobby");
        pass(20_000L);
        assertTrue(player.syncedAt >= 0L, "the fake client finished its model sync");
        return player;
    }

    private List<String> after(long millis, BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer source) {
        return harness.scripts(viewer, source).stream().filter(r -> r.atMillis() > millis).map(BridgeHarness.Received::script).toList();
    }

    /** The stored settings, complete and in order, one or more times. */
    private static void assertStored(List<String> got) {
        assertFalse(got.isEmpty(), "nothing came");
        assertEquals(0, got.size() % STORED.size(), got.toString());
        for (int i = 0; i < got.size(); i++) {
            assertEquals(STORED.get(i % STORED.size()), got.get(i), got.toString());
        }
        assertTrue(got.size() <= 4 * STORED.size(), "not more often than needed: " + got.size());
    }

    @Test
    void theOwnClientGetsThemOnceItHasItsModels() throws Exception {
        BridgeHarness.FakePlayer a = joinAndSync(0);
        assertStored(after(a.syncedAt, a, a));
    }

    @Test
    void aViewerWhoJoinsLaterGetsThemOnceItHasItsModels() throws Exception {
        BridgeHarness.FakePlayer a = joinAndSync(0);
        BridgeHarness.FakePlayer b = joinAndSync(1);
        assertStored(after(b.syncedAt, b, a));
    }

    @Test
    void aViewerWhoWasThereFirstHasTimeToLoadTheModel() throws Exception {
        BridgeHarness.FakePlayer b = joinAndSync(1);
        BridgeHarness.FakePlayer a = joinAndSync(0);
        long told = harness.counters.perPlayer.get(b.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == a.entityId).findFirst().orElseThrow().atMillis();
        assertStored(after(told + 1000L, b, a));
    }

    @Test
    void aViewerWhoGetsThePlayerBackInViewGetsThemAgain() throws Exception {
        BridgeHarness.FakePlayer a = joinAndSync(0);
        BridgeHarness.FakePlayer b = joinAndSync(1);
        long seen = harness.now();
        harness.advance(1L);
        harness.companionSays(a.server, a, BridgeHarness.trackPayload(b.id, a.id));
        pass(20_000L);
        assertStored(after(seen, b, a));
    }

    @Test
    void aNewerChangeIsNeverUndone() throws Exception {
        BridgeHarness.FakePlayer a = joinAndSync(0);
        BridgeHarness.FakePlayer b = harness.join(1, "lobby");
        for (int i = 0; i < 300; i++) {
            pass(50L);
            if (i % 10 == 0) {
                harness.clientSends(a, BridgeHarness.script(a, "v.hat=" + (i + 100)));
            }
            List<String> hats = after(-1L, b, a).stream().filter(s -> s.startsWith("v.hat=")).toList();
            if (b.syncedAt >= 0L && i % 10 == 5) {
                assertEquals("v.hat=" + (i - 5 + 100), hats.get(hats.size() - 1), "after " + i);
            }
        }
    }
}
