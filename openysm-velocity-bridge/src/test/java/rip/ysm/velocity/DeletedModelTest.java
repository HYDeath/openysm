package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Admins may wear models of their own computer. A model that was deleted from the server is not one of those. */
class DeletedModelTest {

    /** The model and texture everybody sees on the player, who has all permissions, after joining with this line stored. */
    private static String worn(Path dir, String stored, boolean serverHasModels, String pick) throws Exception {
        Files.writeString(dir.resolve("player-states.properties"), BridgeHarness.idOf(0) + "=" + stored.replace("\t", "\\t") + "\n");
        if (serverHasModels) {
            BridgeHarness.installTestModel(dir);
        }
        BridgeHarness harness = new BridgeHarness(DeletedModelTest.class.getClassLoader(), dir, "lobby");
        try {
            Thread.sleep(1500L); // the model list is read
            BridgeHarness.FakePlayer watcher = harness.join(1, "lobby");
            harness.advance(5_000L);
            BridgeHarness.FakePlayer admin = harness.join(0, "lobby");
            harness.advance(8_000L); // long enough for the model named to be a choice, see StartModelTest
            if (pick != null) {
                harness.clientSends(admin, BridgeHarness.switchModel(pick, "default"));
                harness.advance(5_000L);
            }
            List<String> seen = harness.counters.perPlayer.get(watcher.id).stream()
                    .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == admin.entityId).map(BridgeHarness.Received::model).toList();
            assertEquals(List.of(), harness.counters.taskErrors);
            return seen.get(seen.size() - 1);
        } finally {
            harness.shutdown();
        }
    }

    private static String storedModel(Path dir) throws Exception {
        String line = Files.readAllLines(dir.resolve("player-states.properties")).stream().filter(l -> l.startsWith(BridgeHarness.idOf(0).toString())).findFirst().orElseThrow();
        return line.substring(line.indexOf('=') + 1);
    }

    @Test
    void aDeletedModelGivesWayToTheDefaultModel(@TempDir Path dir) throws Exception {
        assertEquals("misc/1_alex:tartaric_acid", worn(dir, "test/gone\tdefault\t0\t\t", true, null));
        assertEquals("misc/1_alex\\ttartaric_acid\\t0\\t\\t", storedModel(dir));
    }

    @Test
    void aModelOfTheirOwnComputerStays(@TempDir Path dir) throws Exception {
        assertEquals("my/own:default", worn(dir, "misc/1_alex\tdefault\t0\t\t", true, "my/own"));
        assertEquals("my/own\\tdefault\\t0\\t\\t\\tlocal", storedModel(dir));
        assertEquals("my/own:default", worn(dir, "my/own\tdefault\t0\t\t\tlocal", true, null));
    }

    @Test
    void theModelInsideTheModIsNeverMissing(@TempDir Path dir) throws Exception {
        assertEquals("default:default", worn(dir, "default\tdefault\t0\t\t", true, null));
    }

    /** Its file is there, only it cannot be used for now: whoever wears it sees the default model, and gets their own one back later. */
    @Test
    void aModelThatCannotBeReadIsNotForgotten(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config/yes_steve_model/custom/test/gone.ysm");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "half a file");
        assertEquals("misc/1_alex:tartaric_acid", worn(dir, "test/gone\tdefault\t0\t\t", true, null));
        assertEquals("test/gone\\tdefault\\t0\\t\\t", storedModel(dir));
    }

    /** At the end of a sync a client names what it wears; it may not know the textures of the model yet. */
    @Test
    void theModelWornForNowIsNoChoice(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config/yes_steve_model/custom/test/gone.ysm");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "half a file");
        assertEquals("misc/1_alex:tartaric_acid", worn(dir, "test/gone\tdefault\t0\t\t", true, "misc/1_alex"));
        assertEquals("test/gone\\tdefault\\t0\\t\\t", storedModel(dir));
    }

    /** It is put on the player once, not again with each sync: that would end what the player is playing. */
    @Test
    void theModelWornForNowEndsNoAnimation(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("config/yes_steve_model/custom/test/gone.ysm");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "half a file");
        BridgeHarness.installTestModel(dir);
        Files.writeString(dir.resolve("player-states.properties"), BridgeHarness.idOf(0) + "=test/gone\\tdefault\\t0\\t\\t\n");
        BridgeHarness harness = new BridgeHarness(DeletedModelTest.class.getClassLoader(), dir, "lobby");
        try {
            harness.awaitModels();
            BridgeHarness.FakePlayer watcher = harness.join(1, "lobby");
            harness.advance(8_000L);
            BridgeHarness.FakePlayer player = harness.join(0, "lobby");
            harness.advance(15_000L);
            harness.clientSends(player, BridgeHarness.playAnimationByName("sit"));
            harness.advance(3_000L);
            long start = harness.now();
            harness.clientSends(player, new byte[]{BridgeProtocol.C2S_REQUEST_MODEL_RESYNC});
            harness.advance(20_000L);
            assertEquals(List.of(), harness.counters.perPlayer.get(watcher.id).stream().filter(r -> r.atMillis() >= start && r.entityId() == player.entityId && r.clearsAction()).toList());
            assertEquals(1, ((java.util.Map<?, ?>) harness.field("playerActions")).size());
        } finally {
            harness.shutdown();
        }
    }

    @Test
    void whileTheListIsEmptyNothingIsTakenAway(@TempDir Path dir) throws Exception {
        assertEquals("test/gone:default", worn(dir, "test/gone\tdefault\t0\t\t", false, null));
    }
}
