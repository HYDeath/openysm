package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rate itself is tested in the Folia bridge, whose ModelSwitchPacer is the same file. */
class ModelSwitchTest {

    private BridgeHarness harness;
    private BridgeHarness.FakePlayer a;
    private BridgeHarness.FakePlayer b;

    @BeforeEach
    void twoPlayers(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 2).mapToObj(BridgeHarness::idOf).toList());
        harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby", "survival");
        Thread.sleep(1500L);
        a = harness.join(0, "lobby");
        harness.advance(8000L);
        b = harness.join(1, "lobby");
        harness.advance(8000L);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    /** The models of player a that this player's client was told since then. */
    private List<String> told(BridgeHarness.FakePlayer viewer, long since) {
        return harness.counters.perPlayer.get(viewer.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == a.entityId && r.atMillis() >= since)
                .map(BridgeHarness.Received::model).toList();
    }

    private long now() {
        harness.advance(1L);
        return harness.now();
    }

    @Test
    void aHundredSwitchesReachTheOthersAsAHandfulAndEndOnTheLastOne() {
        long start = now();
        for (int i = 0; i < 100; i++) {
            harness.clientSends(a, BridgeHarness.switchModel(i % 2 == 0 ? "pack/one" : "pack/two", "skin" + i));
        }
        harness.advance(3000L);
        for (BridgeHarness.FakePlayer viewer : List.of(a, b)) {
            List<String> told = told(viewer, start);
            assertTrue(told.size() <= 5, "told " + told);
            assertEquals("pack/two:skin99", told.get(told.size() - 1));
        }
        long hop = now();
        harness.hop(a, "survival");
        harness.advance(8000L);
        harness.hop(b, "survival");
        harness.advance(8000L);
        assertTrue(told(b, hop).stream().allMatch("pack/two:skin99"::equals), "what is kept is the last one too: " + told(b, hop));
    }

    @Test
    void namesThatAreTooLongAreRefusedAndNotKept() {
        harness.clientSends(a, BridgeHarness.switchModel("pack/one", "red"));
        harness.advance(1000L);
        long start = now();
        harness.clientSends(a, BridgeHarness.switchModel("pack/two", "t".repeat(32_000)));
        harness.clientSends(a, BridgeHarness.switchModel("m".repeat(129), "red"));
        for (int i = 0; i < 90; i++) {
            harness.clientSends(a, BridgeHarness.switchModel("pack/two", "t".repeat(129)));
        }
        harness.advance(3000L);
        assertEquals(List.of(), told(b, start), "nobody else hears of it");
        List<String> back = told(a, start);
        assertTrue(!back.isEmpty() && back.size() <= 5 && back.stream().allMatch("pack/one:red"::equals), "the own client is put back: " + back);
        harness.clientSends(a, BridgeHarness.switchModel("m".repeat(128), "t".repeat(128)));
        harness.advance(3000L);
        assertEquals("m".repeat(128) + ":" + "t".repeat(128), told(b, start).get(0), "128 characters are fine");
    }

    @Test
    void anAcceptedPickIsNotLostWhenARefusedOneFollows() {
        long start = now();
        for (int i = 0; i < 10; i++) {
            harness.clientSends(a, BridgeHarness.switchModel("pack/one", "skin" + i));
        }
        harness.clientSends(a, BridgeHarness.switchModel("pack/two", "t".repeat(200)));
        harness.advance(3000L);
        List<String> told = told(b, start);
        assertEquals("pack/one:skin9", told.get(told.size() - 1));
        told = told(a, start);
        assertEquals("pack/one:skin9", told.get(told.size() - 1));
    }
}
