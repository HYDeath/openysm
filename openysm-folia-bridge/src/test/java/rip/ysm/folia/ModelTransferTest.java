package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Downloading the models: what waits for a slow client in the server's memory, and a file that is missing on the server. */
class ModelTransferTest {

    private static final int MODELS = 6;
    private PluginHarness harness;
    private Map<UUID, SyncClient> clients;

    /** A server with {@link #MODELS} models. {@code fileSize}: the cache files hold so many random bytes instead; 0 leaves them alone. */
    private void start(Path dir, int fileSize) throws Exception {
        harness = new PluginHarness(dir, "");
        harness.installModel("built/misc/1_alex", "");
        for (int i = 1; i < MODELS; i++) {
            harness.installModel("custom/m" + i, "\n".repeat(i));
        }
        harness.loadModels();
        Random random = new Random(1);
        for (Path file : fileSize > 0 ? cacheFiles() : List.<Path>of()) {
            byte[] bytes = new byte[fileSize];
            random.nextBytes(bytes);
            Files.write(file, bytes);
        }
        clients = SyncClient.forEverybody(harness, true);
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private List<Path> cacheFiles() throws Exception {
        try (var files = Files.list(harness.root.resolve("cache/server"))) {
            return files.filter(file -> file.getFileName().toString().matches("[0-9a-f]{32}")).sorted().toList();
        }
    }

    private SyncClient join(String name, boolean confirms) throws Exception {
        PluginHarness.FakePlayer player = harness.join(name);
        SyncClient client = new SyncClient(harness, true);
        client.player = player;
        client.confirms = confirms;
        clients.put(player.id, client);
        if (confirms) {
            harness.clientSends(player, new byte[]{77, 0});
        }
        return client;
    }

    private void assertHasAll(SyncClient client) throws Exception {
        assertEquals(MODELS, client.cache.size(), client.state());
        for (Path file : cacheFiles()) {
            assertArrayEquals(Files.readAllBytes(file), client.cache.get(file.getFileName().toString()));
        }
    }

    /** All models together are 6 MB here. A few pieces may wait for the client, not all of them. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aSlowClientDoesNotFillTheMemory(boolean confirms, @TempDir Path dir) throws Exception {
        start(dir, 1_000_000);
        SyncClient slow = join("Slow", confirms);
        slow.player.bytesPerTick = 40_000L;
        assertTrue(harness.within(2_000, () -> slow.finished > 0), slow.state());
        assertHasAll(slow);
        assertTrue(slow.player.mostWaiting < 700_000L, slow.player.mostWaiting + " bytes waited");
    }

    @Test
    void whoStopsConfirmingStillGetsTheRestAsItsConnectionAllows(@TempDir Path dir) throws Exception {
        start(dir, 1_000_000);
        SyncClient client = join("Quiet", true);
        client.confirms = false;
        client.player.bytesPerTick = 100_000L;
        assertTrue(harness.within(400, () -> client.firstPieceAfter > 0L), client.state());
        harness.within(50, () -> false);
        assertTrue(client.cache.isEmpty(), "it waits for a confirmation first");
        Object session = ((Map<?, ?>) harness.field("syncSessions")).get(client.player.id);
        var last = session.getClass().getDeclaredField("lastActivityAt");
        last.setAccessible(true);
        last.set(session, System.currentTimeMillis() - 21_000L);
        assertTrue(harness.within(1_000, () -> client.finished > 0), client.state());
        assertHasAll(client);
        assertTrue(client.player.mostWaiting < 700_000L, client.player.mostWaiting + " bytes waited");
    }

    @Test
    void withoutTheConnectionTheSpeedIsFixed(@TempDir Path dir) throws Exception {
        start(dir, 200_000);
        SyncClient client = join("Hidden", false);
        client.player.connectionKnown = false;
        assertTrue(harness.within(2_000, () -> client.finished > 0), client.state());
        assertHasAll(client);
    }

    /** A line so slow that nothing gets through for half a minute: a new hello would be thrown away by the client in the middle of the download. */
    @Test
    void aSlowDownloadIsNotStartedAgain(@TempDir Path dir) throws Exception {
        start(dir, 1_000_000);
        SyncClient slow = join("Slow", false);
        slow.player.bytesPerTick = 0L;
        assertTrue(harness.within(400, () -> slow.firstPieceAfter > 0L), slow.state());
        harness.within(20, () -> false);
        Object session = ((Map<?, ?>) harness.field("syncSessions")).get(slow.player.id);
        var last = session.getClass().getDeclaredField("lastActivityAt");
        last.setAccessible(true);
        last.set(session, System.currentTimeMillis() - 40_000L);
        harness.call("resyncOnlinePlayers", new Class<?>[0]);
        harness.within(120, () -> false);
        assertSame(session, ((Map<?, ?>) harness.field("syncSessions")).get(slow.player.id));
        slow.player.bytesPerTick = Long.MAX_VALUE;
        assertTrue(harness.within(2_000, () -> slow.finished > 0), slow.state());
        assertHasAll(slow);
    }

    /** The new client asks 3 s after it found a wrong file, and that is mostly within 10 s of joining. */
    @Test
    void aRequestRightAfterTheJoinIsAnswered(@TempDir Path dir) throws Exception {
        start(dir, 200_000);
        SyncClient client = join("New", false);
        assertTrue(harness.within(2_000, () -> client.finished > 0), client.state());
        client.cache.clear();
        harness.clientSends(client.player, new byte[]{27});
        assertTrue(harness.within(2_000, () -> client.rounds == 2 && client.cache.size() == MODELS), client.state());
        assertHasAll(client);
    }

    @Test
    void aFileThatCannotBeReadIsMadeAgain(@TempDir Path dir) throws Exception {
        start(dir, 0);
        Files.setPosixFilePermissions(cacheFiles().get(2), java.util.Set.of());
        SyncClient client = join("New", true);
        assertTrue(harness.within(1_000, () -> client.finished > 0), client.state());
        assertHasAll(client);
    }

    @Test
    void aMissingFileIsWrittenAgain(@TempDir Path dir) throws Exception {
        start(dir, 0);
        List<Path> files = cacheFiles();
        Files.delete(files.get(0));
        Files.delete(files.get(3));
        SyncClient client = join("New", true);
        assertTrue(harness.within(1_000, () -> client.finished > 0), client.state());
        assertHasAll(client);
        assertEquals(files, cacheFiles());
    }

    @Test
    void aFileThatCannotBeWrittenAgainEndsTheWait(@TempDir Path dir) throws Exception {
        start(dir, 0);
        Files.delete(harness.root.resolve("custom/m3/ysm.json"));
        for (Path file : cacheFiles()) {
            Files.delete(file);
        }
        for (String name : List.of("First", "Second")) {
            SyncClient client = join(name, true);
            assertTrue(harness.within(1_000, () -> client.finished > 0), client.state());
            assertEquals(MODELS - 1, client.cache.size(), client.state());
        }
        List<String> said = harness.log.stream().filter(line -> line.contains("cannot be written again")).toList();
        assertEquals(1, said.size(), said.toString());
        assertTrue(said.get(0).contains("m3"), said.toString());
    }
}
