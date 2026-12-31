package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A player leaves a running match for the lobby and picks a model there at once. When the client's model sync ends, the client names what
 * it still wears, the team model. That is no choice: it must not be stored or shown to the lobby, not even for a moment.
 */
class EarlyPickAfterMatchTest {

    private static final String TEAM = "misc/3_default_boy";
    private static final String OWN = "misc/1_alex:tartaric_acid";
    private static final String FIRST = "misc/1_alex:gsl";
    private static final String SECOND = "misc/2_steve:default";

    private BridgeHarness harness;
    private Map<UUID, SyncClient> clients;
    private BridgeHarness.FakePlayer inLobby;
    private BridgeHarness.FakePlayer player;
    private Path states;

    @BeforeEach
    void inAMatch(@TempDir Path dir) throws Exception {
        states = dir.resolve("player-states.properties");
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 2).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(EarlyPickAfterMatchTest.class.getClassLoader(), dir, "arena", "lobby", "third");
        clients = SyncClient.forEverybody(harness, true);
        harness.awaitModels();
        inLobby = harness.join(1, "lobby");
        player = harness.join(0, "arena");
        pass(18_000L);
        waitForSync();
        harness.companionSays(player.server, player, BridgeHarness.force(player, TEAM, "blue"));
        pass(5_000L);
        assertEquals(TEAM + ":blue", worn());
        clients.get(player.id).holdAnswer(4); // the list on the next server: the first two were for the arena, the third says hello there
    }

    @AfterEach
    void stop() {
        assertEquals(List.of(), harness.counters.taskErrors);
        harness.shutdown();
    }

    /** The downloads run in real threads, so the clock must not run away from them. */
    private void pass(long millis) throws Exception {
        for (long t = 0; t < millis; t += 50L) {
            harness.advance(50L);
            Thread.sleep(1L);
        }
    }

    private boolean synced() throws Exception {
        Object place = ((Map<?, ?>) harness.field("places")).get(player.id);
        var generation = place.getClass().getDeclaredMethod("generation");
        generation.setAccessible(true);
        return generation.invoke(place).equals(((Map<?, ?>) harness.field("syncedGeneration")).get(player.id));
    }

    private void waitForSync() throws Exception {
        for (int i = 0; i < 2_000 && !synced(); i++) {
            Thread.sleep(2L);
        }
        assertTrue(synced(), "the sync has ended");
    }

    private void hop(String server, int number) {
        player.entityId = number;
        harness.hop(player, server);
    }

    private void toTheLobby() {
        hop("lobby", 5000);
    }

    private void endTheSync() throws Exception {
        for (int i = 0; i < 2_000 && !clients.get(player.id).holds(); i++) { // the queue of the syncs runs in real time
            harness.advance(10L);
            Thread.sleep(10L);
        }
        assertTrue(clients.get(player.id).holds(), "the client was sent the list");
        clients.get(player.id).sendHeld();
        waitForSync();
    }

    private void names(String model) throws Exception {
        String[] parts = model.split(":");
        harness.clientSends(player, BridgeHarness.switchModel(parts[0], parts[1]));
        assertFalse(worn().startsWith(TEAM) && !forced(), "worn after the client named " + model);
        assertFalse(stored().startsWith(TEAM), "stored after the client named " + model);
    }

    private boolean forced() throws Exception {
        return ((Map<?, ?>) harness.field("savedBeforeForce")).containsKey(player.id);
    }

    private String worn() throws Exception {
        return read("playerModels");
    }

    private String stored() throws Exception {
        return read("persistedStates");
    }

    private String read(String field) throws Exception {
        Object state = ((Map<?, ?>) harness.field(field)).get(player.id);
        var model = state.getClass().getDeclaredField("modelId");
        var texture = state.getClass().getDeclaredField("textureId");
        model.setAccessible(true);
        texture.setAccessible(true);
        return model.get(state) + ":" + texture.get(state);
    }

    /** What the lobby is shown in the end, and what the file says. */
    private void assertEndsWith(String model) throws Exception {
        pass(20_000L);
        List<String> seen = harness.counters.perPlayer.get(inLobby.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == player.entityId).map(BridgeHarness.Received::model).toList();
        assertFalse(seen.stream().anyMatch(shown -> shown.startsWith(TEAM)), "the lobby is shown " + seen);
        assertEquals(model, seen.get(seen.size() - 1), "the lobby is shown " + seen);
        harness.shutdown();
        String line = Files.readAllLines(states).stream().filter(l -> l.startsWith(player.id.toString())).findFirst().orElseThrow();
        assertEquals(model, String.join(":", List.of(line.substring(line.indexOf('=') + 1).split("\\\\t")).subList(0, 2)), "in the file");
    }

    @Test
    void noPick() throws Exception {
        toTheLobby();
        endTheSync();
        names(TEAM + ":blue");
        assertEndsWith(OWN);
    }

    @Test
    void anEarlyPick() throws Exception {
        toTheLobby();
        pass(500L);
        names(FIRST);
        endTheSync();
        names(TEAM + ":blue");
        assertEndsWith(OWN);
    }

    /** The clients since 2026-12-30 send a pick from before the end of the sync once more. */
    @Test
    void anEarlyPickThatIsSentAgain() throws Exception {
        toTheLobby();
        pass(500L);
        names(FIRST);
        endTheSync();
        names(TEAM + ":blue");
        names(FIRST);
        assertEndsWith(FIRST);
    }

    @Test
    void aSyncThatEndsLate() throws Exception {
        toTheLobby();
        pass(500L);
        names(FIRST);
        pass(11_500L);
        Thread.sleep(5_200L); // late names are counted in real time
        endTheSync();
        pass(300L);
        names(TEAM + ":blue");
        assertEndsWith(OWN);
    }

    @Test
    void theSecondPickIsTaken() throws Exception {
        toTheLobby();
        pass(500L);
        names(FIRST);
        pass(700L);
        names(SECOND);
        assertEquals(SECOND, stored());
        endTheSync();
        names(TEAM + ":blue");
        assertEndsWith(SECOND);
    }

    @Test
    void theSecondPickIsTakenAndSentAgain() throws Exception {
        toTheLobby();
        pass(500L);
        names(FIRST);
        pass(700L);
        names(SECOND);
        endTheSync();
        names(TEAM + ":blue");
        names(SECOND);
        assertEndsWith(SECOND);
    }

    /** From the match to one server and at once on to the next: neither has told the client what it wears. */
    @Test
    void twoChanges() throws Exception {
        hop("third", 4000);
        pass(300L);
        toTheLobby();
        pass(500L);
        names(FIRST);
        endTheSync();
        names(TEAM + ":blue");
        assertEndsWith(OWN);
    }

    @Test
    void aPickRightAfterClear() throws Exception {
        harness.companionSays(player.server, player, BridgeHarness.clearForce(player));
        pass(200L);
        names(SECOND);
        assertEquals(SECOND, stored());
        pass(200L);
        names(TEAM + ":blue");
        toTheLobby();
        endTheSync();
        assertEndsWith(SECOND);
    }

    /** The player may want just that model: five seconds after the end of the sync it is a choice, also when the client syncs again. */
    @Test
    void laterItIsAChoice() throws Exception {
        toTheLobby();
        endTheSync();
        names(TEAM + ":blue");
        pass(3_000L); // the announce
        Thread.sleep(5_200L);
        int before = clients.get(player.id).finished;
        harness.clientSends(player, new byte[]{27});
        for (int i = 0; i < 1_000 && clients.get(player.id).finished == before; i++) {
            harness.advance(10L);
            Thread.sleep(10L);
        }
        assertEquals(before + 1, clients.get(player.id).finished, "the client has synced again");
        waitForSync();
        harness.clientSends(player, BridgeHarness.switchModel(TEAM, "blue"));
        assertEquals(TEAM + ":blue", stored());
        assertEquals(TEAM + ":blue", worn());
    }
}
