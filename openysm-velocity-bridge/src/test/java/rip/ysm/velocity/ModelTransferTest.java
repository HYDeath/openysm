package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Downloading the models: with slow clients around, across a server switch, and with a file missing on the server. */
class ModelTransferTest {

    private static final int MODELS = 8;
    private BridgeHarness harness;
    private Path cache;
    private Map<UUID, SyncClient> clients;
    private boolean released;

    /** A proxy with {@link #MODELS} models. {@code fileSize}: the cache files hold so many random bytes instead; 0 leaves them alone. */
    private void start(Path dir, int fileSize, String config, boolean released) throws Exception {
        BridgeHarness.installTestModel(dir);
        for (int i = 1; i < MODELS; i++) {
            BridgeHarness.installTestModel(dir, "custom/m" + i, "\n".repeat(i));
        }
        Files.writeString(dir.resolve("config.properties"), config);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "lobby", "arena");
        harness.networkThreads = true;
        harness.awaitModels();
        cache = dir.resolve("config/yes_steve_model/cache/server");
        if (fileSize > 0) {
            Random random = new Random(1);
            for (Path file : cacheFiles()) {
                byte[] bytes = new byte[fileSize];
                random.nextBytes(bytes);
                Files.write(file, bytes);
            }
        }
        this.released = released;
        clients = SyncClient.forEverybody(harness, released);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private List<Path> cacheFiles() throws Exception {
        try (var files = Files.list(cache)) {
            return files.filter(file -> file.getFileName().toString().matches("[0-9a-f]{32}")).sorted().toList();
        }
    }

    private SyncClient join(int index) {
        BridgeHarness.FakePlayer player = harness.join(index, "lobby");
        return clients.computeIfAbsent(player.id, id -> {
            SyncClient client = new SyncClient(harness, released);
            client.player = player;
            return client;
        });
    }

    private boolean within(long realMillis, BooleanSupplier reached) throws InterruptedException {
        long end = System.nanoTime() + realMillis * 1_000_000L;
        while (!reached.getAsBoolean()) {
            if (System.nanoTime() > end) {
                return false;
            }
            harness.advance(50L);
            Thread.sleep(10L);
        }
        return true;
    }

    private void assertHasAll(SyncClient client) throws Exception {
        assertEquals(MODELS, client.cache.size(), client.state());
        for (Path file : cacheFiles()) {
            assertArrayEquals(Files.readAllBytes(file), client.cache.get(file.getFileName().toString()));
        }
    }

    private static final String SLOW = "model-sync-player-mib-per-second=1\n";

    @Test
    void slowClientsDoNotKeepOthersWaiting(@TempDir Path dir) throws Exception {
        start(dir, 100_000, "", true);
        List<SyncClient> slow = new ArrayList<>();
        for (int i = 1; i <= 6; i++) {
            SyncClient client = join(i);
            client.beforePiece = () -> client.player.writable = false; // the first piece fills the line
            slow.add(client);
        }
        assertTrue(within(5_000L, () -> slow.stream().allMatch(client -> client.firstPieceAfter > 0L || client.step == 3)));
        SyncClient late = join(7);
        assertTrue(within(5_000L, () -> late.finished > 0), late.state());
        assertHasAll(late);
        for (SyncClient client : slow) {
            client.beforePiece = () -> { };
            client.player.writable = true;
        }
        for (SyncClient client : slow) {
            assertTrue(within(5_000L, () -> client.finished > 0), client.state());
            assertHasAll(client);
        }
    }

    @Test
    void aFileThatCannotBeReadIsMadeAgain(@TempDir Path dir) throws Exception {
        start(dir, 0, "", true);
        Files.setPosixFilePermissions(cacheFiles().get(2), java.util.Set.of());
        SyncClient client = join(1);
        assertTrue(within(10_000L, () -> client.finished > 0), client.state());
        assertHasAll(client);
    }

    /** Neither at the start of it nor in the middle, and it cannot be made again either. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void aFileThatCannotBeReadCostsOnlyItself(boolean released, @TempDir Path dir) throws Exception {
        start(dir, 1_500_000, SLOW, released); // more than goes out at once
        List<Path> files = cacheFiles();
        SyncClient client = join(1);
        assertTrue(within(5_000L, () -> client.firstPieceAfter > 0L));
        for (Path file : files) { // the one that is being sent ends in the middle, the others at the start
            Files.write(file, new byte[0]);
        }
        remove(dir.resolve("config/yes_steve_model/custom"));
        remove(dir.resolve("config/yes_steve_model/built"));
        assertTrue(within(20_000L, () -> client.finished > 0), client.state());
        assertEquals(1, client.rounds);
        assertTrue(client.files.values().stream().allMatch(file -> file.done), client.state());
        SyncClient.Download cut = client.files.values().stream().filter(file -> !file.empty).findFirst().orElseThrow();
        assertTrue(cut.received >= 1_500_000 && cut.parts.cardinality() == 1_500_000, client.state());
        assertEquals(0, cut.data[0], "a released client keeps a file that begins like one, whatever follows");
        assertTrue(harness.counters.warnings.stream().anyMatch(line -> line.contains("could not be read to its end")), harness.counters.warnings.toString());
    }

    private static void remove(Path folder) throws Exception {
        try (var files = Files.walk(folder)) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** P4: looking through its cache takes this client longer than the queue waits with a reload. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void whoOnlyLooksThroughItsCacheHearsOfAReload(boolean released, @TempDir Path dir) throws Exception {
        start(dir, 20_000, "", released);
        SyncClient client = new SyncClient(harness, released);
        for (Path file : cacheFiles()) {
            client.cache.put(file.getFileName().toString(), Files.readAllBytes(file));
        }
        clients.put(BridgeHarness.idOf(1), client);
        client.holdAnswer(2);
        client.player = harness.join(1, "lobby");
        assertTrue(within(8_000L, client::holds), client.state());
        BridgeHarness.installTestModel(dir, "custom/added", "\n".repeat(20));
        harness.call("startReload", true, false, null);
        assertTrue(within(8_000L, () -> {
            try {
                return harness.cacheName("added") != null;
            } catch (Exception notYet) {
                return false;
            }
        }));
        String added = harness.cacheName("added");
        ((ResyncQueue) harness.field("resyncQueue")).remove(client.player.id); // it gave up after 30 s
        client.sendHeld();
        assertTrue(within(10_000L, () -> client.cache.containsKey(added)), client.state());
    }

    @Test
    void whoNeedsNothingDoesNotWaitForDownloads(@TempDir Path dir) throws Exception {
        start(dir, 100_000, "", true);
        for (int i = 1; i <= 6; i++) {
            SyncClient client = join(i);
            client.beforePiece = () -> client.player.writable = false;
        }
        assertTrue(within(5_000L, () -> clients.values().stream().filter(client -> client.step == 3).count() == 6));
        within(500L, () -> false);
        SyncClient cached = join(7);
        for (Path file : cacheFiles()) {
            cached.cache.put(file.getFileName().toString(), Files.readAllBytes(file));
        }
        assertTrue(within(5_000L, () -> cached.finished > 0), cached.state());
        Map<?, ?> synced = (Map<?, ?>) harness.field("syncedGeneration");
        assertTrue(within(2_000L, () -> synced.containsKey(cached.player.id)), "the proxy does not know that this player is done");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theDownloadGoesOnAfterAServerSwitch(boolean released, @TempDir Path dir) throws Exception {
        start(dir, 500_000, SLOW, released);
        SyncClient client = join(1);
        assertTrue(within(5_000L, () -> client.wholeFiles() >= 2), client.state());
        for (String server : List.of("arena", "lobby")) {
            harness.leaveServer(client.player);
            Thread.sleep(300L);
            harness.arrive(client.player, server);
            Thread.sleep(200L);
        }
        assertTrue(client.cache.size() < MODELS, "the switches came too late for this test");
        assertTrue(within(10_000L, () -> client.finished > 0), client.state());
        assertHasAll(client);
        assertTrue(within(12_000L, () -> client.rounds >= 2 && client.step == 1), "the new server gets a sync of its own: " + client.state());
    }

    @Test
    void theSwitchAlsoWorksWithoutAccessToTheConnection(@TempDir Path dir) throws Exception {
        start(dir, 500_000, SLOW, true);
        harness.networkThreads = false;
        SyncClient client = join(1);
        assertTrue(within(5_000L, () -> client.wholeFiles() >= 2), client.state());
        harness.leaveServer(client.player);
        Thread.sleep(300L);
        harness.arrive(client.player, "arena");
        assertTrue(within(10_000L, () -> client.finished > 0), client.state());
        assertHasAll(client);
    }

    /** What a client sends while it is between two servers does not arrive. */
    @ParameterizedTest
    @ValueSource(ints = {1, 2})
    void aLostAnswerIsNotTheEnd(int answer, @TempDir Path dir) throws Exception {
        start(dir, 20_000, "", true);
        harness.set("helloAnswerMillis", 400L);
        harness.set("requestAnswerMillis", 1_200L);
        SyncClient client = new SyncClient(harness, true);
        clients.put(BridgeHarness.idOf(1), client);
        client.loseAnswer(answer);
        join(1);
        assertTrue(within(15_000L, () -> client.finished > 0 && client.cache.size() == MODELS), client.state());
        assertHasAll(client);
    }

    @Test
    void aMissingFileIsWrittenAgain(@TempDir Path dir) throws Exception {
        start(dir, 0, "", true);
        List<Path> files = cacheFiles();
        Files.delete(files.get(0));
        Files.delete(files.get(3));
        SyncClient client = join(1);
        assertTrue(within(5_000L, () -> client.finished > 0), client.state());
        assertHasAll(client);
        assertEquals(files, cacheFiles());
    }

    @Test
    void aFileThatCannotBeWrittenAgainEndsTheWait(@TempDir Path dir) throws Exception {
        List<String> log = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.logging.Logger logger = java.util.logging.Logger.getLogger("OpenYSM");
        java.util.logging.Handler handler = new java.util.logging.Handler() {
            @Override
            public void publish(java.util.logging.LogRecord record) {
                log.add(record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.addHandler(handler);
        try {
            start(dir, 0, "", true);
            Files.delete(dir.resolve("config/yes_steve_model/custom/m3/ysm.json"));
            for (Path file : cacheFiles()) {
                Files.delete(file);
            }
            for (int i = 1; i <= 2; i++) {
                SyncClient client = join(i);
                assertTrue(within(8_000L, () -> client.finished > 0), client.state());
                assertEquals(MODELS - 1, client.cache.size(), client.state());
                assertEquals(1L, client.files.values().stream().filter(file -> file.empty).count());
            }
            assertEquals(1L, log.stream().filter(line -> line.contains("cannot be written again")).count(), log.toString());
            assertTrue(log.stream().anyMatch(line -> line.contains("cannot be written again") && line.contains("custom/m3")), log.toString());
        } finally {
            logger.removeHandler(handler);
        }
    }

    @Test
    void theOwnModelComesFirst(@TempDir Path dir) throws Exception {
        BridgeHarness.writePersistedStates(dir, List.of(BridgeHarness.idOf(1)));
        start(dir, 200_000, SLOW, true);
        SyncClient client = join(1);
        assertTrue(within(5_000L, () -> !client.order.isEmpty()), client.state());
        assertEquals(harness.cacheName("misc/1_alex"), client.order.get(0));
    }

    /** From the lobby straight into a match, while the client still looks which models it has. */
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void theNewServersListDoesNotWaitForALostAnswer(boolean cached, @TempDir Path dir) throws Exception {
        start(dir, 0, "", true);
        SyncClient client = new SyncClient(harness, true);
        clients.put(BridgeHarness.idOf(1), client);
        client.loseAnswer(2);
        if (cached) {
            for (Path file : cacheFiles()) {
                client.cache.put(file.getFileName().toString(), Files.readAllBytes(file));
            }
        } else {
            harness.set("requestAnswerMillis", 4_000L);
            harness.set("helloAnswerMillis", 700L);
        }
        BridgeHarness.FakePlayer player = harness.join(1, "lobby");
        assertTrue(within(5_000L, () -> client.rounds == 1 && client.step != 2), client.state());
        harness.leaveServer(player);
        Thread.sleep(100L);
        harness.arrive(player, "arena");
        assertTrue(within(12_000L, () -> client.rounds >= 2 && client.step == 1), client.state());
        assertHasAll(client);
    }

    /**
     * The client looked through its models for so long that the proxy started again, and its request and the next hello cross. The
     * released client does not take that hello, the new one does, and then it waits for the list of the new round.
     */
    @ParameterizedTest
    @CsvSource({"true,false,1", "false,false,2", "true,true,2", "false,true,2"})
    void aRequestThatComesAfterTheNextHelloCounts(boolean released, boolean cached, int rounds, @TempDir Path dir) throws Exception {
        start(dir, 20_000, "", released);
        harness.set("requestAnswerMillis", 1_000L);
        harness.set("helloAnswerMillis", 4_000L);
        SyncClient client = new SyncClient(harness, released) {
            @Override
            void receive(byte[] data) {
                if (rounds == 1 && lastIndex != null && !sentHeld) {
                    sentHeld = true;
                    sendHeld();
                    if (released && step == 3) {
                        return;
                    }
                }
                super.receive(data);
            }
        };
        if (cached) {
            for (Path file : cacheFiles()) {
                client.cache.put(file.getFileName().toString(), Files.readAllBytes(file));
            }
        }
        clients.put(BridgeHarness.idOf(1), client);
        client.holdAnswer(2);
        join(1);
        Map<?, ?> sessions = (Map<?, ?>) harness.field("syncSessions");
        assertTrue(within(8_000L, () -> client.sentHeld && client.step == 1 && client.rounds == rounds && client.finished > 0 && sessions.isEmpty()), client.state() + ", " + sessions);
        assertTrue(!within(1_500L, () -> client.rounds > rounds), "it has everything already");
        assertHasAll(client);
    }

    /** The released client did not take the hello of the next server, because it was still busy with the list of the last one. */
    @Test
    void theListOfTheNextServerFollowsSoon(@TempDir Path dir) throws Exception {
        start(dir, 20_000, "", true);
        SyncClient client = new SyncClient(harness, true);
        clients.put(BridgeHarness.idOf(1), client);
        client.holdAnswer(2);
        client.player = harness.join(1, "lobby");
        assertTrue(within(8_000L, client::holds), client.state());
        harness.leaveServer(client.player);
        Thread.sleep(100L);
        harness.arrive(client.player, "arena");
        within(1_000L, () -> false);
        client.sendHeld();
        assertTrue(within(5_000L, () -> client.finished > 0), client.state());
        long free = harness.now();
        assertTrue(within(5_000L, () -> client.rounds > 1), client.state());
        assertTrue(harness.now() - free < 9_000L, harness.now() - free + " ms");
    }

    /** The hello of the next server comes in the moment in which the request for the last list is taken. */
    @Test
    void aHelloDoesNotTakeThePlaceOfADownload(@TempDir Path dir) throws Exception {
        start(dir, 100_000, "", true);
        SyncClient client = join(1);
        client.beforePiece = () -> client.player.writable = false;
        assertTrue(within(5_000L, () -> client.firstPieceAfter > 0L));
        Object session = ((Map<?, ?>) harness.field("syncSessions")).get(client.player.id);
        assertEquals(false, harness.call("sendHello", client.player.player, session));
        client.beforePiece = () -> { };
        client.player.writable = true;
        assertTrue(within(5_000L, () -> client.finished > 0), client.state());
        assertHasAll(client);
    }

    /** The proxy took the request for lost and ended the wait with empty files; the released client is at the start again when the files come. */
    @Test
    void whoGotEmptyFilesAsksAgain(@TempDir Path dir) throws Exception {
        start(dir, 20_000, "", true);
        harness.set("requestAnswerMillis", 2_000L);
        harness.set("helloAnswerMillis", 500L);
        SyncClient client = new SyncClient(harness, true);
        clients.put(BridgeHarness.idOf(1), client);
        client.holdAnswer(2);
        client.player = harness.join(1, "lobby");
        assertTrue(within(15_000L, () -> client.finished > 0), client.state());
        assertTrue(client.cache.isEmpty(), client.state());
        client.sendHeld(); // it was only slow
        assertTrue(within(12_000L, () -> client.cache.size() == MODELS), client.state());
    }

    /** The new list of models is put in place while the list for a client is written. */
    @Test
    void aReloadInTheMiddleOfAListIsNotMissed(@TempDir Path dir) throws Exception {
        start(dir, 0, "", true);
        harness.permissions = (player, node) -> false;
        java.util.concurrent.atomic.AtomicInteger looks = new java.util.concurrent.atomic.AtomicInteger();
        harness.permissions = (player, node) -> {
            boolean writing = StackWalker.getInstance().walk(calls -> calls.anyMatch(call -> call.getMethodName().equals("sendModelIndex")));
            if (writing && node.equals("openysm.*") && looks.incrementAndGet() == MODELS) { // the last model of the first look
                try {
                    BridgeHarness.installTestModel(dir, "custom/added", "\n".repeat(20));
                    harness.call("startReload", true, false, null);
                    var running = (java.util.concurrent.atomic.AtomicBoolean) harness.field("reloadRunning");
                    while (running.get()) {
                        Thread.sleep(5L);
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            return false;
        };
        SyncClient client = join(1);
        assertTrue(within(10_000L, () -> client.cache.size() == MODELS + 1), client.state());
        assertTrue(looks.get() >= MODELS);
    }

    /** Everybody waits for the list of a reload, a few a second. Who comes to the next server just then has no list of it at all. */
    @Test
    void theListOfTheNextServerDoesNotWaitBehindARefresh(@TempDir Path dir) throws Exception {
        start(dir, 0, "resync-players-per-second=1\n", true);
        for (int i = 2; i < 22; i++) {
            join(i);
        }
        assertTrue(within(9_000L, () -> clients.values().stream().allMatch(other -> other.finished > 0)));
        SyncClient client = new SyncClient(harness, true);
        clients.put(BridgeHarness.idOf(1), client);
        client.holdAnswer(2);
        client.player = harness.join(1, "lobby");
        assertTrue(within(8_000L, client::holds), client.state());
        BridgeHarness.installTestModel(dir, "custom/added", "\n".repeat(20));
        harness.call("startReload", true, false, null);
        var running = (java.util.concurrent.atomic.AtomicBoolean) harness.field("reloadRunning");
        assertTrue(within(5_000L, () -> !running.get()));
        harness.leaveServer(client.player);
        Thread.sleep(100L);
        harness.arrive(client.player, "arena");
        within(2_500L, () -> false); // the hello for it is out, and the client did not take it
        client.sendHeld();
        assertTrue(within(5_000L, () -> client.finished > 0), client.state());
        assertTrue(within(4_000L, () -> client.rounds > 1), client.state()); // the queue goes by the real time
    }
}
