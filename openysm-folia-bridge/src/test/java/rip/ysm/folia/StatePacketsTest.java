package rip.ysm.folia;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P7: who is told what about the others, and how often. */
class StatePacketsTest {

    private static final int MODEL = 4;
    private static final int NUMBERS = 21;
    private PluginHarness server;
    private PluginHarness.FakePlayer near;
    private PluginHarness.FakePlayer seen;
    private PluginHarness.FakePlayer far;

    @BeforeEach
    void start(@TempDir Path dir) throws Exception {
        server = new PluginHarness(dir, "relay-player-state: true\nallow-local-models: true\n");
        server.sees = (viewer, source) -> viewer != far && source != far;
        seen = server.join("Seen");
        near = server.join("Near");
        far = server.join("Far");
        server.wear(seen, "misc/2_steve", "default");
        server.startTimers();
        server.tick(1_500);
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
        assertEquals(List.of(), server.errors);
    }

    private long count(PluginHarness.FakePlayer viewer, PluginHarness.FakePlayer source, int packet, long after) {
        return viewer.received.stream().filter(r -> r.packet() == packet && r.entityId() == source.entityId && r.tick() > after).count();
    }

    @Test
    void nothingIsSentWhileNothingChanges() {
        long start = server.now;
        server.tick(1_000);
        for (PluginHarness.FakePlayer viewer : server.players) {
            for (PluginHarness.FakePlayer source : server.players) {
                assertTrue(count(viewer, source, NUMBERS, start) <= 5, "seldom, for a client that lost them");
                assertTrue(count(viewer, source, MODEL, start) <= 1);
            }
        }
    }

    @Test
    void aChangeReachesThoseWhoSeeIt() {
        long start = server.now;
        seen.health = 7.0d;
        server.tick(20);
        seen.flying = true;
        server.tick(20);
        assertEquals(2, count(near, seen, NUMBERS, start));
        assertEquals(2, count(seen, seen, NUMBERS, start));
        assertEquals(0, count(far, seen, NUMBERS, start));
    }

    @Test
    void whoComesIntoViewIsToldEverything() throws Exception {
        seen.health = 7.0d;
        server.tick(20);
        long start = server.now;
        server.sees = (viewer, source) -> true;
        server.fire(new PlayerTrackEntityEvent(far.player, seen.player));
        server.tick(5);
        assertEquals(1, count(far, seen, NUMBERS, start));
        assertEquals("misc/2_steve", far.received.stream().filter(r -> r.packet() == MODEL && r.entityId() == seen.entityId && r.tick() > start).findFirst().orElseThrow().text());
    }

    @Test
    void aClientThatAnswersIsToldAboutThoseWhoAreThere() throws Exception {
        long start = server.now;
        PluginHarness.FakePlayer late = server.join("Late");
        server.tick(5);
        assertTrue(count(late, seen, MODEL, start) >= 1);
        assertTrue(count(late, seen, NUMBERS, start) >= 1);
        assertEquals(0, count(late, far, NUMBERS, start));
    }

    @Test
    void inAnotherWorldTheOwnClientIsToldAgain() throws Exception {
        long start = server.now;
        server.fire(new PlayerChangedWorldEvent(seen.player, null));
        server.tick(20);
        assertEquals(1, count(seen, seen, NUMBERS, start));
    }

    /** A client that puts another model on a player starts with all numbers at 0. */
    @Test
    void theNumbersFollowEachModel() {
        long start = server.now;
        server.wear(seen, "misc/1_alex", "default");
        server.tick(160);
        for (PluginHarness.FakePlayer viewer : List.of(near, seen)) {
            List<Long> models = viewer.received.stream().filter(r -> r.packet() == MODEL && r.entityId() == seen.entityId && r.tick() > start).map(PluginHarness.Received::tick).toList();
            assertTrue(models.size() >= 3, models.toString());
            for (long model : models) {
                assertTrue(viewer.received.stream().anyMatch(r -> r.packet() == NUMBERS && r.entityId() == seen.entityId && r.tick() >= model && r.tick() <= model + 15), models + ", " + model);
            }
        }
    }

    /** The first time may be too early for a model that has to be read from disk. */
    @Test
    void whoComesIntoViewIsToldTheNumbersOnceMore() throws Exception {
        long start = server.now;
        server.sees = (viewer, source) -> true;
        server.fire(new PlayerTrackEntityEvent(far.player, seen.player));
        server.tick(70);
        assertTrue(far.received.stream().anyMatch(r -> r.packet() == NUMBERS && r.entityId() == seen.entityId && r.tick() >= start + 55 && r.tick() <= start + 65));
    }

    /** With the list the client knows which models it has; it must not see others in the default model until it has got all that are missing. */
    @Test
    void whoStillDownloadsSeesTheModelsThatAreThere() throws Exception {
        server.installModel("custom/a", "\n");
        server.loadModels();
        Path cache = server.root.resolve("cache/server");
        try (var files = java.nio.file.Files.list(cache)) {
            for (Path file : files.toList()) {
                java.nio.file.Files.write(file, new byte[1_000_000]);
            }
        }
        java.util.Map<java.util.UUID, SyncClient> clients = SyncClient.forEverybody(server, true);
        PluginHarness.FakePlayer slow = server.join("Slow");
        slow.bytesPerTick = 1_000L;
        assertTrue(server.within(1_000, () -> clients.containsKey(slow.id) && clients.get(slow.id).step == 3));
        long knowsTheList = server.now;
        server.within(10, () -> false);
        assertEquals(0, clients.get(slow.id).finished);
        assertTrue(count(slow, seen, MODEL, knowsTheList - 1) >= 1);
    }

    /** The timer keeps its pace until the next start. */
    @Test
    void anotherIntervalInTheSettingsBreaksNothing() throws Exception {
        for (long interval : new long[]{0L, 1L, 400L}) {
            server.set("playerStateIntervalTicks", interval); // as /openysm reload does
            long start = server.now;
            server.tick(1_200);
            assertEquals(List.of(), server.errors);
            long told = count(near, seen, NUMBERS, start);
            assertTrue(told >= 5 && told <= 7, told + " times in 1200 ticks with " + interval);
        }
    }
}
