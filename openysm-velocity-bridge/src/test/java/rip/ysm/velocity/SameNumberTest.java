package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Packets name a player, an arrow or an NPC by its entity number, and every backend counts its own. A number may therefore only go to
 * players on the server it is from: on another one it is somebody else, who then wears the wrong model until the next one is sent for them.
 */
class SameNumberTest {

    private static final int SHARED = 37;
    private static final String OWN = "misc/1_alex:gsl";

    private BridgeHarness harness;
    private BridgeHarness.FakePlayer traveller;
    private BridgeHarness.FakePlayer inArena;
    private BridgeHarness.FakePlayer inLobby;
    private BridgeHarness.FakeServer arena;
    private BridgeHarness.FakeServer lobby;

    /** The traveller is number 37 in the lobby. Somebody else, or something, is number 37 in the arena. */
    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        Files.writeString(dir.resolve("player-states.properties"), BridgeHarness.idOf(0) + "=misc/1_alex\\tgsl\\t0\\t\\t\n");
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(SameNumberTest.class.getClassLoader(), dir, "lobby", "arena");
        harness.awaitModels();
        arena = harness.servers.get("arena");
        lobby = harness.servers.get("lobby");
        inArena = harness.join(1, "arena");
        inLobby = harness.join(2, "lobby");
        harness.advance(8_000L);
        traveller = harness.connect(0);
        traveller.entityId = SHARED;
        harness.players.put(traveller.id, traveller);
        harness.hop(traveller, "lobby");
        harness.advance(8_000L);
        assertEquals(List.of(OWN), models(inLobby, SHARED).stream().distinct().toList(), "the lobby sees the traveller");
        int toSelf = harness.scripts(traveller, traveller).size();
        harness.clientSends(traveller, BridgeHarness.script(traveller, "v.hat=1"));
        harness.clientSends(traveller, BridgeHarness.feedback(traveller, 5, "v.size", 2.0f));
        assertEquals(1, harness.scripts(inLobby, traveller).size(), "the lobby gets the setting");
        assertEquals(toSelf, harness.scripts(traveller, traveller).size(), "the traveller's client has it already");
        assertEquals(List.of(), about(inArena, SHARED), "the arena knows nothing yet");
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private List<BridgeHarness.Received> about(BridgeHarness.FakePlayer viewer, int number) {
        synchronized (harness.counters) {
            return harness.counters.perPlayer.getOrDefault(viewer.id, List.of()).stream().filter(r -> r.entityId() == number).toList();
        }
    }

    private List<String> models(BridgeHarness.FakePlayer viewer, int number) {
        return about(viewer, number).stream().filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL).map(BridgeHarness.Received::model).toList();
    }

    /**
     * The arena shows the traveller to its players before the proxy has heard that the traveller is there. That report comes only once,
     * so the announce has to bring the model.
     */
    @Test
    void seenOnTheNewServerBeforeTheProxyKnows() {
        harness.companionSays(arena, inArena, BridgeHarness.trackPayload(inArena.id, traveller.id));
        traveller.entityId = 51;
        harness.hop(traveller, "arena");
        harness.advance(8_000L);
        assertEquals(List.of(), about(inArena, SHARED), "number 37 is somebody else in the arena");
        assertEquals(List.of(OWN), models(inArena, 51).stream().distinct().toList(), "the traveller has the model there");
        assertTrue(about(inArena, 51).stream().anyMatch(r -> r.packetId() == BridgeProtocol.S2C_PLAYER_STATE), "and the size");
        assertTrue(harness.scripts(inArena, traveller).stream().anyMatch(r -> r.script().contains("v.hat")), "and the setting");
    }

    /** The other way round: the viewer has left, and the report about what they saw comes after that. */
    @Test
    void seenOnTheOldServerAfterTheViewerLeft() {
        harness.hop(inLobby, "arena");
        int before = about(inLobby, SHARED).size();
        harness.companionSays(lobby, traveller, BridgeHarness.trackPayload(inLobby.id, traveller.id));
        harness.advance(8_000L);
        assertEquals(before, about(inLobby, SHARED).size(), "the viewer is in the arena by now");
    }

    @Test
    void anArrowOrAVehicleOfTheServerBefore() {
        for (int packet : new int[]{BridgeProtocol.M2P_PROJECTILE, BridgeProtocol.M2P_VEHICLE}) {
            harness.companionSays(lobby, traveller, BridgeHarness.owns(packet, traveller, 900 + packet));
            assertEquals(1, about(inLobby, 900 + packet).size(), "in the lobby it has the look of the model");
        }
        traveller.entityId = 51;
        harness.hop(traveller, "arena");
        harness.advance(8_000L);
        for (int packet : new int[]{BridgeProtocol.M2P_PROJECTILE, BridgeProtocol.M2P_VEHICLE}) {
            harness.companionSays(lobby, inLobby, BridgeHarness.owns(packet, traveller, 910 + packet));
            assertEquals(List.of(), about(inArena, 910 + packet), "that number is something else in the arena");
            assertEquals(List.of(), about(inLobby, 910 + packet), "what the player wears now may be the model of a team in the arena");
            harness.companionSays(arena, traveller, BridgeHarness.owns(packet, traveller, 920 + packet));
            assertEquals(1, about(inArena, 920 + packet).size(), "one from the arena is shown there");
            assertEquals(List.of(), about(inLobby, 920 + packet), "and not in the lobby");
        }
    }

    @Test
    void anNpcOfTheServerBefore() {
        harness.companionSays(lobby, inLobby, BridgeHarness.npcView(inLobby, 700, "misc/1_alex", "gsl"));
        assertEquals(List.of(OWN), models(inLobby, 700));
        harness.companionSays(lobby, inLobby, BridgeHarness.npcActionOnce(inLobby, 700, "extra1"));
        int shown = about(inLobby, 700).size();
        harness.hop(inLobby, "arena");
        harness.companionSays(lobby, traveller, BridgeHarness.npcView(inLobby, 700, "misc/1_alex", "gsl"));
        harness.companionSays(lobby, traveller, BridgeHarness.npcActionOnce(inLobby, 700, "extra1"));
        harness.advance(8_000L);
        assertEquals(shown, about(inLobby, 700).size(), "number 700 is somebody else in the arena");
        harness.companionSays(arena, inLobby, BridgeHarness.npcView(inLobby, 701, "misc/1_alex", "gsl"));
        assertEquals(List.of(OWN), models(inLobby, 701), "an NPC of the arena is shown");
    }

    /** A click ends after the length of its animation, and the viewer may be on another server by then. The bridge measures that in real time. */
    @Test
    void theEndOfAClickOnAnNpcOfTheServerBefore() throws Exception {
        harness.companionSays(lobby, inLobby, BridgeHarness.npcView(inLobby, 700, "misc/1_alex", "gsl"));
        harness.companionSays(lobby, inLobby, BridgeHarness.npcActionOnce(inLobby, 700, "extra1"));
        int shown = about(inLobby, 700).size();
        harness.hop(inLobby, "arena");
        harness.advance(8_000L);
        Thread.sleep(4_000L);
        assertEquals(shown, about(inLobby, 700).size(), "number 700 is somebody else in the arena");
    }

    /** The match plugin may ask for the team model before Velocity has finished the change of the server. */
    @Test
    void aTeamModelWhileThePlayerIsBetweenTwoServers() {
        BridgeHarness.FakePlayer plain = harness.connect(3);
        plain.withoutYsm = true;
        plain.entityId = 60;
        harness.players.put(plain.id, plain);
        harness.hop(plain, "lobby");
        harness.advance(8_000L);
        harness.companionSays(arena, inArena, BridgeHarness.trackPayload(inArena.id, plain.id)); // too early, and does not come again
        plain.entityId = 61;
        harness.beforeTheChangeEnds = () -> harness.companionSays(arena, inArena, BridgeHarness.force(plain, "misc/1_alex", "gsl"));
        harness.hop(plain, "arena");
        harness.beforeTheChangeEnds = null;
        harness.advance(8_000L);
        assertEquals(List.of(), about(inLobby, 61), "the lobby has somebody else with that number");
        assertEquals(List.of(OWN), models(inArena, 61).stream().distinct().toList(), "the arena sees the team model");
    }
}
