package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P9 and P10: what one client can cause when it sends more than a real one does, and that a real one loses nothing. */
class FloodTest {

    private static final int PLAYERS = 40;
    private BridgeHarness harness;
    private final List<BridgeHarness.FakePlayer> players = new ArrayList<>();
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        BridgeHarness.installTestModel(dir);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "lobby");
        harness.awaitModels();
        for (int i = 0; i < PLAYERS; i++) {
            players.add(harness.join(i, "lobby"));
        }
        harness.advance(60_000L);
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    @Test
    void handshakesAreNotAnsweredForEver() {
        int before = harness.counters.ysmTotal;
        for (int i = 0; i < 60; i++) {
            harness.clientSends(players.get(0), new byte[]{52});
            harness.advance(1_000L);
        }
        int sent = harness.counters.ysmTotal - before;
        assertTrue(sent < 10 * 2 * PLAYERS, sent + " packets for 60 handshakes");
    }

    @Test
    void scriptsForManyReceiversHaveALimitInBytes() {
        long before = harness.counters.ysmBytes;
        assertTrue(before > 0L);
        for (int i = 0; i < 1_000; i++) {
            harness.clientSends(players.get(0), BridgeHarness.script(players.get(0), "v.x" + i + "=" + "模".repeat(500)));
            harness.advance(10L);
        }
        long sent = harness.counters.ysmBytes - before;
        assertTrue(sent > 1L << 20 && sent < 5L << 20, sent + " bytes in 10 s");
    }

    @Test
    void theLastValueOfAFastSliderArrives() {
        for (int frame = 1; frame <= 720; frame++) { // 240 frames a second
            harness.clientSends(players.get(0), BridgeHarness.script(players.get(0), "v.size=" + frame));
            harness.advance(frame % 6 == 0 ? 5L : 4L);
        }
        harness.advance(1_000L);
        List<BridgeHarness.Received> scripts = harness.scripts(players.get(1), players.get(0));
        assertEquals("v.size=720", scripts.get(scripts.size() - 1).script());
    }

    private int states(BridgeHarness.FakePlayer viewer) {
        return (int) harness.counters.perPlayer.get(viewer.id).stream().filter(packet -> packet.packetId() == BridgeProtocol.S2C_PLAYER_STATE).count();
    }

    /** Clients take 32,767 letters at most, and everybody would get it. */
    @Test
    void anEndlessNameInTheWheelGoesToNobody() throws Exception {
        java.nio.file.Path custom = dir.resolve("config/yes_steve_model/custom");
        java.nio.file.Files.createDirectories(custom);
        java.nio.file.Files.write(custom.resolve("wheel.ysm"), BadModels.changed("ysm.json", json -> BadModels.longNames(json, 40_000, 3)));
        Object index = harness.field("modelIndex");
        var reload = index.getClass().getDeclaredMethod("reload");
        reload.setAccessible(true);
        reload.invoke(index);
        harness.clientSends(players.get(0), BridgeHarness.switchModel("wheel", "default"));
        harness.advance(5_000L);
        for (int entry = 0; entry < 2; entry++) {
            long bytes = harness.counters.ysmBytes;
            int seen = states(players.get(1));
            ByteArrayOutputStream press = new ByteArrayOutputStream();
            press.write(BridgeProtocol.C2S_PLAY_ANIMATION);
            YsmWire.writeVarInt(press, entry);
            YsmWire.writeUtf(press, "");
            YsmWire.writeVarInt(press, -1);
            harness.clientSends(players.get(0), press.toByteArray());
            harness.advance(500L);
            assertEquals(entry, states(players.get(1)) - seen, "entry " + entry + ", " + (harness.counters.ysmBytes - bytes) + " bytes for all");
        }
    }

    /** A model may call ysm.sync for every drawn frame. */
    @Test
    void syncsLeaveTheWheelAlone() {
        for (int i = 0; i < 2_000; i++) {
            harness.clientSends(players.get(0), new byte[]{18, 1, 0, 0, 0, 0});
        }
        harness.advance(1L);
        int before = states(players.get(1));
        harness.clientSends(players.get(0), BridgeHarness.playAnimationByName("wave"));
        harness.advance(500L);
        assertEquals(1, states(players.get(1)) - before, "animations that others see");
    }

    @Test
    void garbageEndsTheSyncAndPrintsNothing() throws Exception {
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        SyncClient client = new SyncClient(harness, true);
        client.loseAnswer(1);
        clients.put(BridgeHarness.idOf(99), client);
        BridgeHarness.FakePlayer player = harness.join(99, "lobby");
        for (int i = 0; i < 2_000 && client.step == 1; i++) {
            harness.advance(50L);
            Thread.sleep(5L); // the queue has a thread of its own
        }
        assertTrue(((Map<?, ?>) harness.field("syncSessions")).containsKey(player.id), client.state() + " " + harness.counters.warnings);
        PrintStream err = System.err;
        PrintStream out = System.out;
        ByteArrayOutputStream printed = new ByteArrayOutputStream();
        System.setErr(new PrintStream(printed, true));
        System.setOut(new PrintStream(printed, true));
        try {
            byte[] garbage = new byte[30_000];
            garbage[0] = 2;
            for (int i = 0; i < 12; i++) {
                harness.clientSends(player, garbage);
                harness.advance(100L);
            }
        } finally {
            System.setErr(err);
            System.setOut(out);
        }
        assertEquals("", printed.toString().lines().limit(2).map(line -> line.substring(0, Math.min(80, line.length()))).reduce("", String::concat));
        assertFalse(((Map<?, ?>) harness.field("syncSessions")).containsKey(player.id));
    }

    /** The editor shows "saving" until it is told what became of it. */
    @Test
    void anNpcSettingThatIsTooLongIsAnswered() {
        int before = harness.counters.perPlayer.get(players.get(0).id).size();
        byte[] request = new byte[20_000];
        request[0] = 29;
        harness.clientSends(players.get(0), request);
        assertTrue(harness.counters.perPlayer.get(players.get(0).id).stream().skip(before).anyMatch(r -> r.packetId() == BridgeProtocol.S2C_NPC_LIST));
    }

    /** An answer to request -1 says whether the player may use the editor: with a no the client closes it, and what is not saved is gone. */
    @Test
    void savingManyNpcsAtOnceDoesNotCloseTheEditor() {
        int before = harness.counters.perPlayer.get(players.get(0).id).size();
        byte[] request = new byte[2_000];
        request[0] = 29;
        for (int i = 0; i < 400; i++) {
            harness.clientSends(players.get(0), request);
        }
        List<BridgeHarness.Received> answers = harness.counters.perPlayer.get(players.get(0).id).stream().skip(before)
                .filter(r -> r.packetId() == BridgeProtocol.S2C_NPC_LIST && r.action().equals("refused")).toList();
        assertFalse(answers.isEmpty());
        assertTrue(answers.stream().noneMatch(r -> r.entityId() == -1), answers.get(0).toString());
    }

    /** With the wrong key a packet is noise that no sum gives away. */
    @Test
    void packetsMadeWithAnotherKeyFillNoLog() throws Exception {
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        SyncClient client = new SyncClient(harness, true);
        client.loseAnswer(1);
        clients.put(BridgeHarness.idOf(98), client);
        BridgeHarness.FakePlayer player = harness.join(98, "lobby");
        for (int i = 0; i < 2_000 && client.step == 1; i++) {
            harness.advance(50L);
            Thread.sleep(5L);
        }
        int before = harness.counters.warnings.size();
        byte[] key = new byte[56];
        for (int i = 0; i < 18; i++) {
            new java.util.Random(i).nextBytes(key);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(2);
            out.writeBytes(rip.ysm.security.YsmCrypt.encrypt(new byte[56], key, false).data());
            harness.clientSends(player, out.toByteArray());
        }
        List<String> lines = harness.counters.warnings.subList(before, harness.counters.warnings.size());
        assertTrue(lines.size() <= 1, lines.toString());
    }
}
