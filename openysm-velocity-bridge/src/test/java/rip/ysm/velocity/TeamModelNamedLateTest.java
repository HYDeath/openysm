package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The client names a team model late: its game was busy, or it comes from two matches in a row, or the match ended before the client was
 * told its own model. It still wears that team model, so it is no choice. The packets come in the order in which a real client can send them.
 */
class TeamModelNamedLateTest {

    private static final String TEAM = "misc/3_default_boy";
    private static final String OWN = "misc/1_alex:tartaric_acid";
    private static final String OTHER_TEAM = "misc/4_default_controllers";
    private static final String FIRST = "misc/1_alex:gsl";
    private static final String SECOND = "misc/2_steve:default";

    private BridgeHarness harness;
    private Map<UUID, SyncClient> clients;
    private BridgeHarness.FakePlayer player;
    private int inMatchOne;
    private volatile boolean busy;
    private final List<Object> inbox = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void inAMatch(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 2).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(TeamModelNamedLateTest.class.getClassLoader(), dir, "arena", "lobby", "third");
        clients = SyncClient.forEverybody(harness, true);
        harness.awaitModels();
        harness.join(1, "lobby");
        player = harness.join(0, "arena");
        pass(18_000L);
        waitForSync();
        harness.companionSays(player.server, player, BridgeHarness.force(player, TEAM, "blue"));
        pass(5_000L);
        assertEquals(TEAM + ":blue", worn());
        inMatchOne = player.entityId;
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

    /** What the client was told last about its own player: that is what it wears and names. */
    private String told() {
        List<String> told = harness.counters.perPlayer.get(player.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && (r.entityId() == inMatchOne || r.entityId() == 4000 || r.entityId() == 5000))
                .map(BridgeHarness.Received::model).toList();
        return told.get(told.size() - 1);
    }

    private void names(String model) {
        String[] parts = model.split(":");
        harness.clientSends(player, BridgeHarness.switchModel(parts[0], parts[1]));
    }

    private void force(String model) {
        String[] parts = model.split(":");
        harness.companionSays(player.server, player, BridgeHarness.force(player, parts[0], parts[1]));
    }

    private void assertTeamModelIsNotTaken() throws Exception {
        String wears = told();
        assertTrue(wears.startsWith(TEAM), "the client still wears " + wears);
        names(wears);
        assertFalse(stored().startsWith(TEAM), "stored " + stored());
        assertFalse(worn().startsWith(TEAM), "worn " + worn());
    }

    /** So the proxy knows that server already, and the number of who comes is there after a second, not at once. */
    private void toTheSecondMatch() throws Exception {
        harness.join(3, "third");
        pass(3_000L);
        hop("third", 4000);
        pass(100L);
    }

    /** The game takes every packet of the mod in one thread. While that one is busy they wait. */
    private void watchTheClient() {
        var receive = harness.modelSync;
        harness.modelSync = (fp, data) -> {
            if (busy && fp.id.equals(player.id)) {
                inbox.add(data);
            } else {
                receive.accept(fp, data);
            }
        };
        harness.beforeReceive = (fp, packet) -> {
            if (busy && fp.id.equals(player.id) && packet.packetId() == BridgeProtocol.S2C_VERSION_CHECK) {
                inbox.add("version check");
            }
        };
    }

    /** Then the client answers the version check and syncs, in the order in which the packets came. */
    private void theGameIsBusyFor(long realMillis) throws Exception {
        busy = true;
        player.withoutYsm = true;
        pass(3_000L);
        Thread.sleep(realMillis); // late names are counted in real time
        pass(1_000L);
        List<Object> waiting = List.copyOf(inbox);
        assertEquals("version check", waiting.get(0));
        busy = false;
        player.withoutYsm = false;
        harness.clientSends(player, new byte[]{BridgeProtocol.C2S_VERSION_CHECK});
        for (Object packet : waiting) {
            if (packet instanceof byte[] data) {
                harness.modelSync.accept(player, data);
            }
        }
        waitForSync();
        pass(200L); // the way there and back
    }

    /** A sync that began in the match ends just after the arrival in the lobby, and then the game is busy. */
    private void aSyncFromTheMatchAndABusyGame() throws Exception {
        watchTheClient();
        clients.get(player.id).holdAnswer(4);
        harness.clientSends(player, new byte[]{27});
        for (int i = 0; i < 2_000 && !clients.get(player.id).holds(); i++) {
            harness.advance(10L);
            Thread.sleep(10L);
        }
        hop("lobby", 5000);
        pass(100L);
        clients.get(player.id).sendHeld();
        waitForSync();
        assertTeamModelIsNotTaken();
        theGameIsBusyFor(5_200L);
    }

    @Test
    void theGameIsBusyForLongerThanTheTime() throws Exception {
        aSyncFromTheMatchAndABusyGame();
        assertTeamModelIsNotTaken();
    }

    @Test
    void namedWhileTheOwnModelIsOnItsWay() throws Exception {
        aSyncFromTheMatchAndABusyGame();
        String wears = told();
        for (int i = 0; i < 100 && told().equals(wears); i++) {
            harness.advance(10L);
        }
        assertEquals(OWN, told());
        names(wears);
        assertEquals(OWN, stored());
        assertEquals(OWN, worn());
    }

    @Test
    void twoMatchesWithDifferentTeamModels() throws Exception {
        watchTheClient();
        toTheSecondMatch();
        force(OTHER_TEAM + ":red");
        pass(200L);
        hop("lobby", 5000);
        pass(500L);
        names(FIRST);
        theGameIsBusyFor(1_000L);
        assertTeamModelIsNotTaken();
    }

    private void forceAndClearBeforeTheClientHearsOfIt(String model, long busyMillis) throws Exception {
        watchTheClient();
        toTheSecondMatch();
        if (model != null) {
            force(model);
            pass(100L);
            harness.companionSays(player.server, player, BridgeHarness.clearForce(player));
            pass(100L);
        }
        names(FIRST);
        theGameIsBusyFor(busyMillis);
        assertTeamModelIsNotTaken();
    }

    @Test
    void clearOfAnotherTeamModel() throws Exception {
        forceAndClearBeforeTheClientHearsOfIt(OTHER_TEAM + ":red", 1_000L);
    }

    @Test
    void clearDuringTheFirstSync() throws Exception {
        forceAndClearBeforeTheClientHearsOfIt(TEAM + ":blue", 5_200L);
    }

    @Test
    void theSameWithoutForceAndClear() throws Exception {
        forceAndClearBeforeTheClientHearsOfIt(null, 5_200L);
    }

    /** The change of the server comes in another thread, after the own model was noted and before the forced one is worn. */
    @Test
    @SuppressWarnings("unchecked")
    void leavingInTheMiddleOfAForce() throws Exception {
        toTheSecondMatch();
        AtomicBoolean left = new AtomicBoolean();
        harness.set("entityIds", new ConcurrentHashMap<>((Map<UUID, Object>) harness.field("entityIds")) {
            @Override
            public Object get(Object key) {
                try {
                    if (key.equals(player.id) && forced() && !worn().startsWith(OTHER_TEAM) && left.compareAndSet(false, true)) {
                        Thread other = new Thread(() -> hop("lobby", 5000));
                        other.start();
                        other.join();
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return super.get(key);
            }
        });
        force(OTHER_TEAM + ":red");
        for (int i = 0; i < 100 && !left.get(); i++) {
            pass(50L);
        }
        assertTrue(left.get());
        names(FIRST);
        assertTeamModelIsNotTaken();
    }

    /** Only team models have to wait. */
    @Test
    void anotherModelIsTakenLongBeforeTheAnnounce() throws Exception {
        player.withoutYsm = true; // the version check is not answered, so nothing is announced
        hop("lobby", 5000);
        pass(500L);
        names(FIRST); // the first name on a server is not taken, as ever
        assertEquals(OWN, stored());
        names(SECOND);
        assertEquals(SECOND, stored());
        pass(20_000L);
        assertTeamModelIsNotTaken();
        assertEquals(SECOND, stored());
        names(FIRST);
        assertEquals(FIRST, stored());
        assertEquals(FIRST, worn());
        assertFalse(((Map<?, ?>) harness.field("announcedGeneration")).containsKey(player.id), "nothing was announced yet");
    }
}
