package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P9 and P10: what one client can cause when it sends more than a real one does, and that a real one loses nothing. */
class FloodTest {

    private static final int PLAYERS = 40;
    private PluginHarness harness;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        harness = new PluginHarness(dir, "allow-upload: true\n");
        harness.installModel("built/misc/1_alex", "");
        harness.loadModels();
        for (int i = 0; i < PLAYERS; i++) {
            harness.join("P" + i);
        }
        harness.tick(400);
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private long bytes() {
        return harness.players.stream().mapToLong(player -> player.bytes.get()).sum();
    }

    @Test
    void scriptsForManyReceiversHaveALimitInBytes() {
        long before = bytes();
        long start = System.nanoTime();
        for (int i = 0; i < 400; i++) {
            harness.script(harness.players.get(0), "v.x" + i + "=" + "模".repeat(500));
        }
        harness.tick(2);
        long allowed = (3L << 20) + (long) ((System.nanoTime() - start) / 1e9 * 768 * 1024) + (1 << 20);
        assertTrue(bytes() - before < allowed, bytes() - before + " bytes, allowed " + allowed);
    }

    @Test
    void theLastValueOfAFastSliderArrives() throws Exception {
        PluginHarness.FakePlayer source = harness.players.get(0);
        for (int frame = 1; frame <= 600; frame++) {
            harness.script(source, "v.size=" + frame);
        }
        harness.tick(2);
        for (int i = 0; i < 20; i++) {
            Thread.sleep(20L);
            harness.tick(2);
        }
        List<String> scripts = harness.players.get(1).scriptsAbout(source, 0L);
        assertEquals("v.size=600", scripts.get(scripts.size() - 1));
    }

    private void press(PluginHarness.FakePlayer player, int entry) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(7);
        YsmWire.writeVarInt(out, entry);
        YsmWire.writeUtf(out, "");
        YsmWire.writeVarInt(out, -1);
        harness.clientSends(player, out.toByteArray());
        harness.tick(3);
    }

    /** Clients take 32,767 letters at most, and everybody would get it. */
    @Test
    void anEndlessNameInTheWheelGoesToNobody() throws Exception {
        java.nio.file.Files.createDirectories(harness.root.resolve("custom"));
        java.nio.file.Files.write(harness.root.resolve("custom/wheel.ysm"), BadModels.changed("ysm.json", json -> BadModels.longNames(json, 40_000, 3)));
        harness.loadModels();
        PluginHarness.FakePlayer source = harness.players.get(0);
        harness.wear(source, "wheel.ysm", "default");
        harness.tick(300);
        long before = harness.players.get(1).bytes.get();
        press(source, 0);
        assertEquals(0L, harness.players.get(1).bytes.get() - before, "bytes to a bystander");
        press(source, 1);
        long sent = harness.players.get(1).bytes.get() - before;
        assertTrue(sent > 5L && sent < 100L, "the next entry: " + sent + " bytes");
    }

    /** A model may call ysm.sync for every drawn frame. */
    @Test
    void syncsLeaveTheWheelAlone() {
        PluginHarness.FakePlayer source = harness.players.get(0);
        for (int i = 0; i < 2_000; i++) {
            harness.clientSends(source, new byte[]{18, 1, 0, 0, 0, 0});
        }
        harness.tick(3);
        int before = harness.players.get(1).received.size();
        ByteArrayOutputStream wave = new ByteArrayOutputStream();
        wave.write(26);
        YsmWire.writeUtf(wave, "wave");
        for (int i = 0; i < 100; i++) { // more than come back into a budget in the meantime
            harness.clientSends(source, wave.toByteArray());
        }
        harness.tick(3);
        assertEquals(100, harness.players.get(1).received.size() - before, "animations that others see");
    }

    @Test
    void askingForTheReviewListHasALimit() throws Exception {
        PluginHarness.FakePlayer source = harness.players.get(0);
        source.uploadPackets.clear();
        for (int i = 0; i < 1_000; i++) {
            harness.clientSends(source, new byte[]{75, 0, 0, 0, 0});
        }
        harness.within(300, () -> false);
        assertTrue(source.uploadPackets.size() < 60, source.uploadPackets.size() + " answers");
        assertFalse(source.uploadPackets.isEmpty());
    }

    @Test
    void whatWaitsForTheUploadThreadHasALimit() throws Exception {
        Object uploads = harness.field("uploads");
        var field = uploads.getClass().getDeclaredField("io");
        field.setAccessible(true);
        CountDownLatch busy = new CountDownLatch(1);
        ((ExecutorService) field.get(uploads)).execute(() -> {
            try {
                busy.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        long before = used();
        byte[] piece = new byte[30_000];
        piece[0] = 72;
        for (int i = 0; i < 4_000; i++) {
            harness.clientSends(harness.players.get(0), piece);
        }
        long kept = used() - before;
        busy.countDown();
        assertTrue(kept < 20L << 20, kept / 1024 / 1024 + " MB wait");
    }

    private static long used() throws InterruptedException {
        System.gc();
        Thread.sleep(50L);
        System.gc();
        return Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    }

    @Test
    void garbageEndsTheSyncAndPrintsNothing() throws Exception {
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        PluginHarness.FakePlayer player = harness.join("Garbage");
        SyncClient client = new SyncClient(harness, true);
        client.player = player;
        client.loseAnswer(1);
        clients.put(player.id, client);
        harness.within(300, () -> client.step == 2);
        assertTrue(((Map<?, ?>) harness.field("syncSessions")).containsKey(player.id));
        PrintStream err = System.err;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setErr(new PrintStream(printed, true));
        try {
            byte[] garbage = new byte[30_000];
            garbage[0] = 2;
            for (int i = 0; i < 12; i++) {
                harness.clientSends(player, garbage);
            }
        } finally {
            System.setErr(err);
        }
        assertEquals(0, printed.size(), "printed");
        assertFalse(((Map<?, ?>) harness.field("syncSessions")).containsKey(player.id));
    }

    @Test
    void namesAreCleaned() {
        assertEquals("", ModelUploadService.sanitizeName("_".repeat(32_000)));
        assertEquals("a_b-c", ModelUploadService.sanitizeName("__-a b-c.ysm"));
        assertEquals(40, ModelUploadService.sanitizeName("-_" + "模".repeat(100)).length());
    }
}
