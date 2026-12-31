package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Every client starts with the model "default" and names its current model once when its model sync ends. When that is before the client
 * was told what the player wears, the model it names is not a choice of the player.
 */
class StartModelTest {

    private static final String START_MODEL = "default";

    /** What the other player sees at the end, and what is stored then. Each step waits a while and sends a model choice. */
    private static String joinAndSend(Path dir, String stored, Object... waitsAndModels) throws Exception {
        if (stored != null) {
            Files.writeString(dir.resolve("player-states.properties"), BridgeHarness.idOf(0) + "=" + stored.replace("\t", "\\t") + "\n");
        }
        BridgeHarness.installTestModel(dir);
        BridgeHarness harness = new BridgeHarness(StartModelTest.class.getClassLoader(), dir, "lobby");
        try {
            Thread.sleep(1500L); // the model list is read
            BridgeHarness.FakePlayer watcher = harness.join(1, "lobby");
            harness.advance(8_000L);
            BridgeHarness.FakePlayer player = harness.join(0, "lobby");
            while (harness.counters.perPlayer.getOrDefault(player.id, List.of()).stream().noneMatch(r -> r.packetId() == BridgeProtocol.S2C_VERSION_CHECK)) {
                harness.advance(10L);
            }
            for (int i = 0; i < waitsAndModels.length; i += 2) {
                harness.advance((Integer) waitsAndModels[i]);
                harness.clientSends(player, BridgeHarness.switchModel((String) waitsAndModels[i + 1], "default"));
            }
            harness.advance(8_000L);
            assertEquals(List.of(), harness.counters.taskErrors);
            String own = lastModel(harness, player, player);
            assertEquals(own, lastModel(harness, watcher, player), "the player and the other player see the same");
            harness.shutdown();
            String line = Files.readAllLines(dir.resolve("player-states.properties")).stream().filter(l -> l.startsWith(BridgeHarness.idOf(0).toString())).findFirst().orElseThrow();
            assertEquals(own, String.join(":", List.of(line.substring(line.indexOf('=') + 1).split("\\\\t")).subList(0, 2)), "stored");
            return own;
        } finally {
            harness.shutdown();
        }
    }

    private static String lastModel(BridgeHarness harness, BridgeHarness.FakePlayer viewer, BridgeHarness.FakePlayer player) {
        List<String> seen = harness.counters.perPlayer.get(viewer.id).stream()
                .filter(r -> r.packetId() == BridgeProtocol.S2C_SET_MODEL && r.entityId() == player.entityId).map(BridgeHarness.Received::model).toList();
        return seen.isEmpty() ? null : seen.get(seen.size() - 1);
    }

    @Test
    void namedBeforeThePlayersModelIsSent(@TempDir Path dir) throws Exception {
        assertEquals("misc/1_alex:gsl", joinAndSend(dir, "misc/1_alex\tgsl\t0\t\t", 100, START_MODEL));
    }

    @Test
    void namedWhileThePlayersModelIsOnItsWay(@TempDir Path dir) throws Exception {
        assertEquals("misc/1_alex:gsl", joinAndSend(dir, "misc/1_alex\tgsl\t0\t\t", 700, START_MODEL));
    }

    @Test
    void aNewPlayerGetsTheDefaultModelOfTheServer(@TempDir Path dir) throws Exception {
        assertEquals("misc/1_alex:tartaric_acid", joinAndSend(dir, null, 100, START_MODEL));
    }

    @Test
    void theNextOneIsAChoice(@TempDir Path dir) throws Exception {
        assertEquals("my/own:default", joinAndSend(dir, "misc/1_alex\tgsl\t0\t\t", 100, START_MODEL, 600, "my/own"));
        assertEquals("default:default", joinAndSend(dir, "misc/1_alex\tgsl\t0\t\t", 100, START_MODEL, 600, START_MODEL));
    }

    @Test
    void afterThatTheFirstOneIsAChoiceToo(@TempDir Path dir) throws Exception {
        assertEquals("default:default", joinAndSend(dir, "misc/1_alex\tgsl\t0\t\t", 4_500, START_MODEL));
    }
}
