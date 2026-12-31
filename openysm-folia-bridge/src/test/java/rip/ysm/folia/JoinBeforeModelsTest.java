package rip.ysm.folia;

import org.bukkit.command.CommandSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Players who are on the server before it has read the models for the first time. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class JoinBeforeModelsTest {

    @TempDir
    private Path dir;
    private PluginHarness server;
    private Map<UUID, SyncClient> clients;
    private final CountDownLatch reading = new CountDownLatch(1);

    @BeforeEach
    void theModelsAreStillBeingRead() throws Exception {
        server = new PluginHarness(dir, "");
        server.installModel("built/misc/1_alex", "");
        server.installModel("custom/one", "\n");
        clients = SyncClient.forEverybody(server, false);
        ((ExecutorService) server.field("modelReloadExecutor")).execute(() -> { // the reading waits behind this
            try {
                reading.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.call("startModelReload", new Class<?>[]{CommandSender.class, boolean.class}, null, false); // as onEnable does
    }

    @AfterEach
    void stop() throws Exception {
        reading.countDown();
        server.close();
        assertEquals(List.of(), server.errors);
    }

    private int lists(PluginHarness.FakePlayer player) {
        SyncClient client = clients.get(player.id);
        return client == null ? 0 : client.finished;
    }

    @Test
    void whoCameTooEarlyGetsTheModelsOnceTheyAreRead() throws Exception {
        PluginHarness.FakePlayer anna = server.join("Anna");
        server.tick(200);
        assertEquals(0, lists(anna));
        reading.countDown();
        assertTrue(server.within(2000, () -> lists(anna) > 0), "Anna never gets the models");
        assertEquals(2, clients.get(anna.id).cache.size(), clients.get(anna.id).state());
    }

    @Test
    void whoComesAfterwardsGetsThemOnce() throws Exception {
        reading.countDown();
        assertTrue(server.within(2000, () -> !((List<?>) quietly("serverModels")).isEmpty()));
        server.within(100, () -> false);
        PluginHarness.FakePlayer ben = server.join("Ben");
        assertTrue(server.within(2000, () -> lists(ben) > 0));
        server.within(600, () -> false);
        assertEquals(1, lists(ben));
    }

    private Object quietly(String field) {
        try {
            return server.field(field);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }
}
