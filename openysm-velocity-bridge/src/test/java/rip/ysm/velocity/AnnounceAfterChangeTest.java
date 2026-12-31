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

/**
 * Two seconds after the player's models are there, the others are told what the player wears. When the player changes the server within
 * these two seconds, the others on the new server have to hear it as soon as after any other change.
 */
class AnnounceAfterChangeTest {

    private static final String OWN = "misc/1_alex:tartaric_acid";
    /** From the arrival until the others know: the companion reports the number after a second, the client answers, and half a second. */
    private static final long USUAL_MILLIS = 2_050L;

    private BridgeHarness harness;
    private BridgeHarness.FakePlayer inLobby;
    private BridgeHarness.FakePlayer inArena;
    private BridgeHarness.FakePlayer inThird;
    private BridgeHarness.FakePlayer player;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 4).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(AnnounceAfterChangeTest.class.getClassLoader(), dir, "lobby", "arena", "third");
        harness.awaitModels();
        inLobby = harness.join(1, "lobby");
        inArena = harness.join(2, "arena");
        inThird = harness.join(3, "third");
        player = harness.join(0, "lobby");
        harness.advance(18_000L);
    }

    @AfterEach
    void stop() {
        assertEquals(List.of(), harness.counters.taskErrors);
        harness.shutdown();
    }

    /** The client asks for its models again, so the others are told in two seconds. */
    private void announcePlanned() {
        harness.clientSends(player, new byte[]{27});
        harness.advance(100L);
    }

    /** @return when the player arrived */
    private long hop(String server, int number) {
        player.entityId = number;
        harness.hop(player, server);
        return harness.now();
    }

    private List<BridgeHarness.Received> models(BridgeHarness.FakePlayer viewer, int number) {
        return harness.counters.perPlayer.get(viewer.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == number).toList();
    }

    /** The viewer is told in the usual time and no more often than usual, and the player hears of the viewer by then as well. */
    private void assertSeen(BridgeHarness.FakePlayer viewer, int number, long arrived, String... model) {
        List<BridgeHarness.Received> seen = models(viewer, number);
        assertEquals(List.of(model), seen.stream().map(BridgeHarness.Received::model).toList(), "what " + viewer.name + " is told");
        assertTrue(seen.get(0).atMillis() - arrived <= USUAL_MILLIS, "after " + (seen.get(0).atMillis() - arrived) + " ms");
        assertTrue(models(player, viewer.entityId).stream().anyMatch(r -> r.atMillis() >= arrived && r.atMillis() - arrived <= USUAL_MILLIS), "the player is told what " + viewer.name + " wears");
    }

    @Test
    void whenNothingIsPlanned() {
        long arrived = hop("arena", 5000);
        harness.advance(30_000L);
        assertSeen(inArena, 5000, arrived, OWN);
    }

    @Test
    void afterOneChange() {
        announcePlanned();
        long arrived = hop("arena", 5000);
        harness.advance(30_000L);
        assertSeen(inArena, 5000, arrived, OWN);
    }

    /** The match plugin asks for it on the join. It goes out when it is put on, and once more with the announce right after that. */
    private void assertTeamModelSeen() {
        long arrived = hop("arena", 5000);
        harness.advance(100L);
        harness.companionSays(player.server, player, BridgeHarness.force(player, "misc/3_default_boy", "blue"));
        harness.advance(30_000L);
        assertSeen(inArena, 5000, arrived, "misc/3_default_boy:blue", "misc/3_default_boy:blue");
    }

    @Test
    void theTeamModelWhenNothingIsPlanned() {
        assertTeamModelSeen();
    }

    @Test
    void theTeamModel() {
        announcePlanned();
        assertTeamModelSeen();
    }

    @Test
    void afterTwoChanges() {
        int before = models(inLobby, player.entityId).size();
        int old = player.entityId;
        announcePlanned();
        hop("third", 4000);
        harness.advance(200L);
        long arrived = hop("arena", 5000);
        harness.advance(30_000L);
        assertSeen(inArena, 5000, arrived, OWN);
        assertEquals(List.of(), models(inThird, 4000), "the player was gone again before that");
        assertEquals(before, models(inLobby, old).size(), "the player was gone from the lobby");
        for (int number : new int[]{old, 4000}) {
            assertEquals(List.of(), models(inArena, number), "a number of another server");
        }
    }

    @Test
    void backOnTheFirstServer() {
        announcePlanned();
        hop("arena", 5000);
        harness.advance(200L);
        long arrived = hop("lobby", 6000);
        harness.advance(30_000L);
        assertSeen(inLobby, 6000, arrived, OWN);
        assertEquals(List.of(), models(inArena, 5000));
    }

    @Test
    void afterANewLogin() {
        announcePlanned();
        harness.disconnect(player);
        harness.advance(100L);
        long joined = harness.now();
        player = harness.join(0, "arena");
        harness.advance(30_000L);
        assertSeen(inArena, player.entityId, joined, OWN);
    }

    @Test
    void severalRequestsOnOneServerAreOneAnnounce() {
        int before = models(inLobby, player.entityId).size();
        for (int answers = 0; answers < 3; answers++) { // each answer to the version check asks for one in half a second
            harness.clientSends(player, new byte[]{BridgeProtocol.C2S_VERSION_CHECK});
            harness.advance(100L);
        }
        harness.advance(5_000L);
        assertEquals(before + 1, models(inLobby, player.entityId).size());
        harness.clientSends(player, new byte[]{BridgeProtocol.C2S_VERSION_CHECK});
        harness.advance(5_000L);
        assertEquals(before + 2, models(inLobby, player.entityId).size(), "the next one is not held back");
    }
}
