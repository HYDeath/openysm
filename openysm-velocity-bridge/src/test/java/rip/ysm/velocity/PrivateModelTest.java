package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Others may see a private model while its owner wears it, however the owner came to wear it. */
class PrivateModelTest {

    private static final String MINE = "Player1/mine";
    private BridgeHarness harness;
    private Map<UUID, SyncClient> clients;
    private String file;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "auth/" + MINE, "\n");
        BridgeHarness.installTestModel(dir, "auth/Player3/other", "\n\n");
        Properties states = new Properties();
        String setting = java.util.Base64.getEncoder().encodeToString("v.hat=1".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        states.setProperty(BridgeHarness.idOf(1).toString(), MINE + "\ttartaric_acid\t0\t\t" + setting);
        states.setProperty(BridgeHarness.idOf(3).toString(), "Player3/other\ttartaric_acid\t0\t\t");
        try (var out = Files.newBufferedWriter(dir.resolve("player-states.properties"))) {
            states.store(out, "test");
        }
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena");
        harness.permissions = (player, node) -> false;
        harness.awaitModels();
        file = harness.cacheName(MINE);
        clients = SyncClient.forEverybody(harness, true);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private boolean within(long realMillis, BooleanSupplier reached) throws InterruptedException {
        long end = System.nanoTime() + realMillis * 1_000_000L;
        while (!reached.getAsBoolean()) {
            if (System.nanoTime() > end) {
                return false;
            }
            harness.advance(100L);
            Thread.sleep(10L);
        }
        return true;
    }

    private SyncClient join(int index) throws InterruptedException {
        BridgeHarness.FakePlayer player = harness.join(index, "arena");
        assertTrue(within(5_000L, () -> clients.containsKey(player.id) && clients.get(player.id).finished > 0));
        within(400L, () -> false);
        return clients.get(player.id);
    }

    @Test
    void whoIsThereAlreadyGetsItWhenTheOwnerJoins() throws Exception {
        SyncClient viewer = join(2);
        assertFalse(viewer.cache.containsKey(file));
        join(1);
        assertTrue(within(6_000L, () -> viewer.cache.containsKey(file)), viewer.state());
    }

    @Test
    void whoCameDuringTheMatchGetsItAfterwards() throws Exception {
        SyncClient owner = join(1);
        harness.companionSays(owner.player.server, owner.player, BridgeHarness.force(owner.player, "misc/1_alex", "tartaric_acid"));
        SyncClient viewer = join(2);
        assertFalse(viewer.cache.containsKey(file));
        harness.companionSays(owner.player.server, owner.player, BridgeHarness.clearForce(owner.player));
        assertTrue(within(6_000L, () -> viewer.cache.containsKey(file)), viewer.state());
    }

    @Test
    void nobodyGetsItWhileNobodyWearsIt() throws Exception {
        SyncClient viewer = join(2);
        within(1_000L, () -> false);
        assertFalse(viewer.cache.containsKey(file));
    }

    /** Putting on a model that has just arrived, the client starts it without the settings. */
    @Test
    void whoGetsTheModelLaterGetsTheSettingsWithIt() throws Exception {
        harness.networkThreads = true;
        SyncClient viewer = join(2);
        viewer.player.writable = false; // the list waits, the rest does not
        SyncClient owner = join(1);
        within(500L, () -> false);
        assertFalse(viewer.cache.containsKey(file));
        viewer.player.writable = true;
        assertTrue(within(6_000L, () -> viewer.cache.containsKey(file)), viewer.state());
        long arrived = harness.now();
        within(1_000L, () -> false);
        assertTrue(harness.scripts(viewer.player, owner.player).stream().anyMatch(r -> r.atMillis() > arrived && r.script().equals("v.hat=1")));
    }

    @Test
    void nobodyGetsANewListBecauseAnOwnerLeft() throws Exception {
        SyncClient viewer = join(2);
        SyncClient first = join(1);
        SyncClient second = join(3);
        String other = harness.cacheName("Player3/other");
        assertTrue(within(8_000L, () -> viewer.cache.containsKey(file) && viewer.cache.containsKey(other)), viewer.state());
        within(1_000L, () -> false);
        int rounds = viewer.rounds;
        harness.disconnect(first.player);
        harness.companionSays(second.player.server, second.player, BridgeHarness.force(second.player, "misc/1_alex", "tartaric_acid"));
        within(300L, () -> false);
        harness.companionSays(second.player.server, second.player, BridgeHarness.clearForce(second.player));
        within(2_000L, () -> false);
        assertEquals(rounds, viewer.rounds);
    }

    /** The team model takes the private ones off while somebody still looks through a full cache. */
    @Test
    void aMatchDoesNotCostThePrivateModels() throws Exception {
        SyncClient owner = join(1);
        SyncClient viewer = new SyncClient(harness, true);
        viewer.cache.putAll(owner.cache);
        clients.put(BridgeHarness.idOf(2), viewer);
        viewer.holdAnswer(2);
        viewer.player = harness.join(2, "arena");
        assertTrue(within(5_000L, viewer::holds), viewer.state());
        harness.companionSays(harness.servers.get("arena"), owner.player, BridgeHarness.force(owner.player, "misc/1_alex", "tartaric_acid"));
        within(300L, () -> false);
        viewer.sendHeld();
        within(1_500L, () -> false);
        assertEquals(1, viewer.rounds, viewer.state());
        assertTrue(viewer.contentSums().containsKey(file), "the client forgets what is not in its list");
        harness.companionSays(harness.servers.get("arena"), owner.player, BridgeHarness.clearForce(owner.player));
        within(1_500L, () -> false);
        assertEquals(1, viewer.rounds, viewer.state());
    }
}
