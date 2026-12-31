package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JoinStormTest {

    @Test
    void aJoinCostsPacketsInProportionToThePlayersOnlineNotTheirSquare(@TempDir Path dir) throws Exception {
        JoinStormScenario.Report report = JoinStormScenario.run(getClass().getClassLoader(), dir, 24);
        System.out.println(report.line("NEW"));
        assertEquals(0, report.taskErrors(), "no scheduled task threw");
        assertEquals(0, report.warnings(), "no warnings: " + report.problems());
        assertEquals(0, report.actionClears(), "joining must never tell a client to clear its action");
        assertTrue(report.companionRequests() <= 3, "the backend is asked for every entity id only now and then, was " + report.companionRequests());
        for (int k = 1; k < report.perJoin().length; k++) {
            // every player here has 3 stored settings, and the others are sent them twice, see scheduleSettings
            assertTrue(report.perJoin()[k] <= 11 * k + 20,
                    "join #" + k + " sent " + report.perJoin()[k] + " packets, more than the linear bound " + (11 * k + 20));
        }
    }

    @Test
    void lateJoinAndServerSwitchOnManagedBackendGetVersionCheckWithoutAnotherHello(@TempDir Path dir) throws Exception {
        BridgeHarness harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby", "survival");
        try {
            harness.join(0, "survival");
            harness.advance(5_000L);

            long joinedAt = harness.now();
            BridgeHarness.FakePlayer late = harness.join(1, "survival", false);
            harness.advance(3_000L);
            assertTrue(versionChecksSince(harness, late.id, joinedAt) == 1,
                    "a player joining an already-managed backend must get exactly one version check, got "
                            + harness.counters.perPlayer.get(late.id));

            BridgeHarness.FakePlayer switched = harness.join(2, "lobby", false);
            harness.advance(5_000L);
            long hoppedAt = harness.now();
            harness.hop(switched, "survival", false);
            harness.advance(3_000L);
            assertTrue(versionChecksSince(harness, switched.id, hoppedAt) == 1,
                    "switching onto an already-managed backend must get exactly one version check, got "
                            + harness.counters.perPlayer.get(switched.id));
        } finally {
            harness.shutdown();
        }
    }

    private static int versionChecksSince(BridgeHarness harness, java.util.UUID id, long atMillis) {
        java.util.List<BridgeHarness.Received> sent = harness.counters.perPlayer.get(id);
        if (sent == null) {
            return 0;
        }
        int count = 0;
        for (BridgeHarness.Received received : sent) {
            if (received.packetId() == BridgeProtocol.S2C_VERSION_CHECK && received.atMillis() >= atMillis) {
                count++;
            }
        }
        return count;
    }

    @Test
    void aBackendThatKeepsSayingHelloDoesNotCauseABroadcast(@TempDir Path dir) throws Exception {
        List<UUID> ids = IntStream.range(0, 12).mapToObj(BridgeHarness::idOf).toList();
        BridgeHarness.writePersistedStates(dir, ids);
        BridgeHarness harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby");
        try {
            Thread.sleep(1500L);
            for (int k = 0; k < 12; k++) {
                harness.join(k, "lobby");
                harness.advance(8000L);
            }
            int packetsBefore = harness.counters.ysmTotal;
            int requestsBefore = harness.counters.companionRequests;
            // every join makes the real companion say hello and report the joining player's id; replay that
            // for players that are already known: nothing about them changed, so nothing may be sent
            for (BridgeHarness.FakePlayer fp : harness.players.values()) {
                harness.companionSays(fp.server, fp, BridgeHarness.helloPayload());
                harness.companionSays(fp.server, fp, BridgeHarness.entityIdPayload(fp));
            }
            harness.advance(10_000L);
            assertEquals(requestsBefore, harness.counters.companionRequests, "no new 'report every entity id' request");
            assertEquals(packetsBefore, harness.counters.ysmTotal, "known entity ids must not trigger any re-broadcast");
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void anActionThatKeepsPlayingSurvivesAHopAndIsVisibleToNewViewers(@TempDir Path dir) throws Exception {
        List<UUID> ids = IntStream.range(0, 3).mapToObj(BridgeHarness::idOf).toList();
        BridgeHarness.writePersistedStates(dir, ids);
        BridgeHarness harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby", "survival");
        try {
            Thread.sleep(1500L);
            BridgeHarness.FakePlayer a = harness.join(0, "lobby");
            harness.advance(8000L);
            BridgeHarness.FakePlayer b = harness.join(1, "lobby");
            harness.advance(8000L);

            harness.clientSends(a, BridgeHarness.playAnimationByName("dance"));
            harness.advance(1000L);

            long hopTime = harness.now();
            harness.hop(a, "survival");
            harness.advance(8000L);

            List<BridgeHarness.Received> afterHop = harness.counters.perPlayer.get(a.id).stream()
                    .filter(r -> r.atMillis() >= hopTime).toList();
            assertTrue(afterHop.stream().anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && "dance".equals(r.action())),
                    "after the hop the player's own client is told to keep playing the action: " + afterHop);
            assertFalse(afterHop.stream().anyMatch(BridgeHarness.Received::clearsAction),
                    "and is never told to clear it: " + afterHop);

            // somebody who arrives on the new backend later sees the player in the middle of the action
            BridgeHarness.FakePlayer c = harness.join(2, "survival");
            harness.advance(8000L);
            long trackTime = harness.now();
            harness.companionSays(c.server, c, BridgeHarness.trackPayload(c.id, a.id));
            harness.advance(1000L);
            List<BridgeHarness.Received> seenByC = harness.counters.perPlayer.get(c.id).stream()
                    .filter(r -> r.atMillis() >= trackTime).toList();
            assertTrue(seenByC.stream().anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && "dance".equals(r.action())),
                    "a viewer that gets the player in view is shown the action: " + seenByC);

            // once the client reports the action ended, nothing is replayed any more
            harness.clientSends(a, BridgeHarness.stopAnimation());
            harness.advance(500L);
            long afterStop = harness.now();
            harness.hop(a, "lobby");
            harness.advance(8000L);
            assertFalse(harness.counters.perPlayer.get(a.id).stream()
                            .filter(r -> r.atMillis() >= afterStop)
                            .anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && !r.action().isEmpty()),
                    "a stopped action is not replayed");
            assertEquals(0, harness.counters.taskErrors.size());
            assertEquals(0, harness.counters.warnings.size(), harness.counters.warnings.toString());
        } finally {
            harness.shutdown();
        }
    }

    /**
     * The real client states its current model again after EVERY model sync
     * ({@code ClientModelManager.syncLocalPlayerModelSelection}, i.e. after each backend switch and each reload
     * resync). If the bridge treated that as "the player picked a model" it would end the action it just kept.
     */
    @Test
    void theClientsOwnModelRequestAfterASyncDoesNotEndTheActionButARealChangeDoes(@TempDir Path dir) throws Exception {
        List<UUID> ids = IntStream.range(0, 3).mapToObj(BridgeHarness::idOf).toList();
        BridgeHarness.writePersistedStates(dir, ids);
        BridgeHarness harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby", "survival");
        try {
            Thread.sleep(1500L);
            BridgeHarness.FakePlayer a = harness.join(0, "lobby");
            harness.advance(8000L);
            BridgeHarness.FakePlayer b = harness.join(1, "lobby");
            harness.advance(8000L);
            harness.clientSends(a, BridgeHarness.playAnimationByName("dance"));
            harness.advance(1000L);
            harness.hop(a, "survival");
            harness.advance(8000L);
            BridgeHarness.FakePlayer c = harness.join(2, "survival");
            harness.advance(8000L);

            // same model and skin as the persisted one: the client just re-states what it already wears
            long sameModel = harness.now();
            harness.clientSends(a, BridgeHarness.switchModel("misc/1_alex", "tartaric_acid"));
            harness.advance(1000L);
            for (var entry : harness.counters.perPlayer.entrySet()) {
                assertFalse(entry.getValue().stream().filter(r -> r.atMillis() >= sameModel).anyMatch(BridgeHarness.Received::clearsAction),
                        "nobody is told to clear the action because the client re-stated its model: " + entry.getValue());
            }
            assertTrue(harness.counters.perPlayer.get(a.id).stream().filter(r -> r.atMillis() >= sameModel)
                            .anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && "dance".equals(r.action())),
                    "the sender's own copy is refreshed and still carries the action");
            assertTrue(harness.counters.perPlayer.get(c.id).stream().filter(r -> r.atMillis() >= sameModel).toList().isEmpty(),
                    "nothing is broadcast to the others: " + harness.counters.perPlayer.get(c.id));
            assertTrue(harness.counters.perPlayer.get(b.id).stream().filter(r -> r.atMillis() >= sameModel).toList().isEmpty(),
                    "nothing is sent to a player on another backend either");

            // a viewer who gets the player in view afterwards still sees the action
            long track = harness.now();
            harness.companionSays(c.server, c, BridgeHarness.trackPayload(c.id, a.id));
            harness.advance(500L);
            assertTrue(harness.counters.perPlayer.get(c.id).stream().filter(r -> r.atMillis() >= track)
                            .anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && "dance".equals(r.action())),
                    "the action is still known to the proxy");

            // picking another model is a real change: it ends the action, for everyone on the backend
            long realChange = harness.now();
            harness.clientSends(a, BridgeHarness.switchModel("misc/2_steve", "tartaric_acid"));
            harness.advance(1000L);
            assertTrue(harness.counters.perPlayer.get(c.id).stream().filter(r -> r.atMillis() >= realChange)
                            .anyMatch(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.clearsAction()),
                    "a real model change is broadcast and clears the action");
            long afterChange = harness.now();
            harness.companionSays(c.server, c, BridgeHarness.trackPayload(c.id, a.id));
            harness.advance(500L);
            assertFalse(harness.counters.perPlayer.get(c.id).stream().filter(r -> r.atMillis() >= afterChange)
                            .anyMatch(r -> !r.action().isEmpty()),
                    "and the old action is gone for later viewers");
            assertEquals(0, harness.counters.taskErrors.size());
            assertEquals(0, harness.counters.warnings.size(), harness.counters.warnings.toString());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void aSingleJoinAnnouncesEveryoneExactlyOnce(@TempDir Path dir) throws Exception {
        List<UUID> ids = IntStream.range(0, 2).mapToObj(BridgeHarness::idOf).toList();
        BridgeHarness.writePersistedStates(dir, ids);
        BridgeHarness harness = new BridgeHarness(getClass().getClassLoader(), dir, "lobby");
        try {
            Thread.sleep(1500L);
            BridgeHarness.FakePlayer first = harness.join(0, "lobby");
            harness.advance(8000L);
            BridgeHarness.FakePlayer second = harness.join(1, "lobby");
            harness.advance(8000L);
            long setModelsForSecond = harness.counters.perPlayer.get(second.id).stream()
                    .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL).count();
            // once for itself and once for the first player, not once per code path that wants to refresh it
            assertEquals(2L, setModelsForSecond, harness.counters.perPlayer.get(second.id).toString());
            long setModelsForFirst = harness.counters.perPlayer.get(first.id).stream()
                    .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == second.entityId).count();
            assertEquals(1L, setModelsForFirst, "the first player learns about the second exactly once");
        } finally {
            harness.shutdown();
        }
    }
}
