package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** In a match the backend puts both teams on fixed models. Nobody may see anything else, and afterwards everybody has their own again. */
class MatchModelTest {

    private static final String T = "misc/4_default_controllers";
    private static final String CT = "misc/3_default_boy";
    private static final String OWN = "misc/1_alex:tartaric_acid";
    private static final List<String> SETTINGS = List.of("v.hat=1;", "v.cape=0;", "v.eyes=2;");
    private Path dir;
    private BridgeHarness harness;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        this.dir = dir;
        BridgeHarness.writePersistedStates(dir, IntStream.range(0, 3).mapToObj(BridgeHarness::idOf).toList());
        BridgeHarness.installTestModel(dir);
        startProxy();
    }

    private void startProxy() throws Exception {
        harness = new BridgeHarness(getClass().getClassLoader(), dir, "arena", "lobby");
        harness.clientsDownloadModels = true;
        Thread.sleep(1500L);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private void pass(long virtualMillis) throws InterruptedException {
        for (long t = 0; t < virtualMillis; t += 50L) {
            harness.advance(50L);
            Thread.sleep(3L);
        }
    }

    private BridgeHarness.FakePlayer join(int index) throws InterruptedException {
        BridgeHarness.FakePlayer player = harness.join(index, "arena");
        pass(18_000L);
        return player;
    }

    private void force(BridgeHarness.FakePlayer player, String model) {
        harness.companionSays(player.server, player, BridgeHarness.force(player, model, "blue"));
    }

    private void clear(BridgeHarness.FakePlayer player) {
        harness.companionSays(player.server, player, BridgeHarness.clearForce(player));
    }

    private List<BridgeHarness.Received> modelsSeen(BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer player, long after) {
        return harness.counters.perPlayer.get(viewer.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == player.entityId && r.atMillis() > after).toList();
    }

    private void assertWorn(String expected, BridgeHarness.FakePlayer player, BridgeHarness.FakePlayer... viewers) {
        for (BridgeHarness.FakePlayer viewer : viewers) {
            List<BridgeHarness.Received> seen = modelsSeen(viewer, player, -1L);
            assertEquals(expected, seen.isEmpty() ? null : seen.get(seen.size() - 1).model());
        }
    }

    private void assertOnlyWorn(String expected, long after, BridgeHarness.FakePlayer player, BridgeHarness.FakePlayer... viewers) {
        assertWorn(expected, player, viewers);
        for (BridgeHarness.FakePlayer viewer : viewers) {
            assertTrue(modelsSeen(viewer, player, after).stream().allMatch(r -> r.model().equals(expected)), modelsSeen(viewer, player, after).toString());
        }
    }

    private List<String> settings(BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer player, long after) {
        return harness.scripts(viewer, player).stream().filter(r -> r.atMillis() > after).map(BridgeHarness.Received::script).toList();
    }

    /** What the state file has for that player, after the proxy has stopped. */
    private String stored(int index) throws Exception {
        harness.shutdown();
        Properties file = new Properties();
        try (var in = Files.newBufferedReader(dir.resolve("player-states.properties"))) {
            file.load(in);
        }
        return file.getProperty(BridgeHarness.idOf(index).toString());
    }

    @Test
    void theTeamModelCanComeBeforeThePlayerIsVisible() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer a = harness.join(0, "arena");
        force(a, T);
        pass(18_000L);
        assertOnlyWorn(T + ":blue", -1L, a, a, b);
        clear(a);
        assertWorn(OWN, a, a, b);
    }

    @Test
    void theTeamModelCanComeBeforeThePlayerIsOnTheProxy() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer a = join(0);
        harness.disconnect(a);
        harness.players.remove(a.id);
        harness.companionSays(b.server, b, BridgeHarness.force(a, T, "blue"));
        long left = harness.now();
        a = join(0);
        assertOnlyWorn(T + ":blue", left, a, a, b);
    }

    @Test
    void aSwitchByThePlayerChangesNothing() throws Exception {
        String before = stored(0);
        startProxy();
        BridgeHarness.FakePlayer a = join(0);
        BridgeHarness.FakePlayer b = join(1);
        force(a, T);
        pass(100L);
        long forced = harness.now();
        for (int i = 0; i < 12; i++) {
            harness.clientSends(a, BridgeHarness.switchModel(i % 2 == 0 ? "default" : CT, "default"));
            pass(150L);
        }
        pass(5_000L);
        assertOnlyWorn(T + ":blue", forced, a, a, b);
        clear(a);
        pass(5_000L);
        assertWorn(OWN, a, a, b);
        assertEquals(before, stored(0));
    }

    @Test
    void halfTimeWhileAnOlderSwitchIsHeldBack() throws Exception {
        BridgeHarness.FakePlayer a = join(0);
        BridgeHarness.FakePlayer b = join(1);
        for (int i = 0; i < 6; i++) {
            harness.clientSends(a, BridgeHarness.switchModel(i % 2 == 0 ? "default" : "misc/1_alex", "gsl"));
        }
        long now = harness.now();
        force(a, T);
        pass(200L);
        assertWorn(T + ":blue", a, a, b);
        harness.clientSends(a, BridgeHarness.switchModel("default", "default"));
        force(a, CT);
        pass(5_000L);
        assertWorn(CT + ":blue", a, a, b);
        assertTrue(modelsSeen(b, a, now + 1_000L).stream().allMatch(r -> r.model().equals(CT + ":blue")));
        clear(a);
        pass(5_000L);
        assertWorn("misc/1_alex:gsl", a, a, b);
    }

    @Test
    void whoComesBackDuringTheMatchGetsTheTeamModelAgain() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer a = join(0);
        force(a, T);
        pass(100L);
        harness.disconnect(a);
        pass(3_000L);
        a = harness.join(0, "arena");
        pass(1_500L);
        force(a, T); // the match plugin does this on every join
        pass(18_000L);
        assertWorn(T + ":blue", a, a, b);
        clear(a);
        pass(5_000L);
        assertWorn(OWN, a, a, b);
    }

    @Test
    void afterTheMatchModelAndSettingsAreBackForEverybody() throws Exception {
        BridgeHarness.FakePlayer a = join(0);
        BridgeHarness.FakePlayer b = join(1);
        force(a, T);
        pass(20_000L);
        BridgeHarness.FakePlayer c = join(2);
        assertWorn(T + ":blue", a, a, b, c);
        long end = harness.now();
        pass(50L);
        clear(a);
        pass(20_000L);
        assertWorn(OWN, a, a, b, c);
        for (BridgeHarness.FakePlayer viewer : List.of(a, b, c)) {
            List<String> got = settings(viewer, a, end);
            assertTrue(got.size() >= SETTINGS.size() && got.subList(got.size() - SETTINGS.size(), got.size()).equals(SETTINGS), "settings after the match: " + got);
        }
    }

    @Test
    void theOwnSettingsAreNotUsedOnTheTeamModel() throws Exception {
        BridgeHarness.FakePlayer a = join(0);
        force(a, T);
        pass(20_000L);
        long forced = harness.now();
        BridgeHarness.FakePlayer c = join(2);
        harness.companionSays(a.server, a, BridgeHarness.trackPayload(c.id, a.id));
        pass(18_000L);
        assertWorn(T + ":blue", a, a, c);
        assertEquals(List.of(), settings(c, a, forced));
    }

    @Test
    void settingsOfTheTeamModelAreNotStored() throws Exception {
        String before = stored(0);
        startProxy();
        BridgeHarness.FakePlayer a = join(0);
        force(a, T);
        pass(100L);
        harness.clientSends(a, BridgeHarness.script(a, "v.hat=9;"));
        harness.clientSends(a, BridgeHarness.feedback(a, 4242, "size", 3f));
        pass(5_000L);
        clear(a);
        pass(5_000L);
        assertEquals(before, stored(0));
    }

    @Test
    void theTeamModelStaysBehindWhenThePlayerGoesToAnotherServer() throws Exception {
        BridgeHarness.FakePlayer a = join(0);
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer c = harness.join(2, "lobby");
        pass(18_000L);
        force(a, T);
        pass(1_000L);
        long left = harness.now();
        harness.hop(a, "lobby");
        pass(18_000L);
        assertOnlyWorn(OWN, left, a, c);
        assertWorn(OWN, a, a);
        assertTrue(settings(c, a, left).containsAll(SETTINGS), "settings in the lobby: " + settings(c, a, left));
        harness.clientSends(a, BridgeHarness.switchModel("misc/1_alex", "gsl"));
        pass(1_000L);
        assertWorn("misc/1_alex:gsl", a, a, c);
        harness.hop(a, "arena");
        pass(1_500L);
        force(a, CT); // the match plugin does this on every join
        pass(18_000L);
        assertWorn(CT + ":blue", a, a, b);
        clear(a);
        assertWorn("misc/1_alex:gsl", a, a, b);
    }

    /** Somebody without YSM shows their skin. The team model is for the others to see, and must leave nothing behind. */
    private BridgeHarness.FakePlayer joinWithoutYsm(int index) throws InterruptedException {
        BridgeHarness.FakePlayer player = harness.join(index, "arena");
        player.withoutYsm = true;
        pass(18_000L);
        return player;
    }

    @Test
    void aPlayerWithoutYsmHasTheirSkinAgainAfterTheMatch() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer x = joinWithoutYsm(7);
        assertEquals(List.of(), modelsSeen(b, x, -1L));
        force(x, CT);
        pass(500L);
        assertWorn(CT + ":blue", x, b);
        clear(x);
        pass(2_000L);
        assertWorn(BridgeHarness.SKIN, x, b);
        clear(x); // the match plugin clears more than once, and also players who were in no match
        pass(2_000L);
        assertWorn(BridgeHarness.SKIN, x, b);
        BridgeHarness.FakePlayer c = join(2);
        assertOnlySkin(c, x, -1L);
        assertEquals(null, stored(7));
    }

    @Test
    void aPlayerWithoutYsmWhoWasInNoMatchKeepsTheirSkin() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer x = joinWithoutYsm(7);
        clear(x);
        pass(2_000L);
        assertEquals(List.of(), modelsSeen(b, x, -1L));
        assertEquals(null, stored(7));
    }

    @Test
    void aPlayerWithoutYsmHasTheirSkinOnAnotherServer() throws Exception {
        BridgeHarness.FakePlayer b = join(3);
        BridgeHarness.FakePlayer c = harness.join(2, "lobby");
        BridgeHarness.FakePlayer x = joinWithoutYsm(7);
        force(x, CT);
        pass(500L);
        harness.hop(x, "lobby");
        pass(18_000L);
        BridgeHarness.FakePlayer late = harness.join(1, "lobby");
        pass(18_000L);
        assertOnlySkin(c, x, -1L);
        assertOnlySkin(late, x, -1L);
        assertEquals(List.of(), modelsSeen(b, b, -1L).stream().filter(r -> r.model().equals(BridgeHarness.SKIN)).toList());
        long back = harness.now();
        pass(50L);
        harness.hop(x, "arena");
        pass(18_000L);
        assertWorn(BridgeHarness.SKIN, x, b); // the games there still remember the team model
        assertOnlySkin(b, x, back);
        assertEquals(null, stored(7));
    }

    private void assertOnlySkin(BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer player, long after) {
        assertTrue(modelsSeen(viewer, player, after).stream().allMatch(r -> r.model().equals(BridgeHarness.SKIN)), modelsSeen(viewer, player, after).toString());
    }

    @Test
    void aPlayerWithoutYsmWhoQuitDuringTheMatchComesBackWithTheirSkin() throws Exception {
        BridgeHarness.FakePlayer b = join(1);
        BridgeHarness.FakePlayer x = joinWithoutYsm(7);
        force(x, CT);
        pass(500L);
        assertWorn(CT + ":blue", x, b);
        harness.disconnect(x);
        pass(5_000L);
        x = joinWithoutYsm(7);
        assertWorn(BridgeHarness.SKIN, x, b); // a game keeps the last look of everybody it has seen
        force(x, T);
        pass(500L);
        assertWorn(T + ":blue", x, b);
        assertEquals(null, stored(7));
    }

    @Test
    void theStateFileHasTheOwnModelWhenTheProxyStopsDuringTheMatch() throws Exception {
        String before = stored(0);
        startProxy();
        BridgeHarness.FakePlayer a = join(0);
        BridgeHarness.FakePlayer b = join(1);
        force(a, T);
        force(b, CT);
        harness.clientSends(a, BridgeHarness.switchModel("default", "default"));
        pass(5_000L);
        assertEquals(before, stored(0));
        startProxy();
        a = join(0);
        assertWorn(OWN, a, a);
    }
}
