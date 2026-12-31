package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The server stops while the list of the models is still to be read again after a model has moved. */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class StopDuringReloadTest {

    @TempDir
    private Path dir;
    private PluginHarness server;
    private PluginHarness.FakePlayer admin;
    private final CountDownLatch reloads = new CountDownLatch(1);
    private final List<Throwable> thrown = new CopyOnWriteArrayList<>();
    private Thread.UncaughtExceptionHandler handlerBefore;

    @BeforeEach
    void somebodyWearsAModelThatCanMove() throws Exception {
        handlerBefore = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, e) -> thrown.add(e));
        server = new PluginHarness(dir, "");
        server.installModel("custom/foxes/one", "\n");
        server.loadModels();
        admin = server.join("Admin");
        admin.op = true;
        server.finishSync(admin);
        server.wear(admin, "foxes/one", "default");
        server.call("flushPlayerStates", new Class<?>[0]);
        assertTrue(stored().contains("\"foxes/one\""), stored());
        reloadThread().execute(() -> { // the reloads wait behind this
            try {
                reloads.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    @AfterEach
    void stop() throws Exception {
        reloads.countDown();
        server.close();
        Thread.setDefaultUncaughtExceptionHandler(handlerBefore);
        assertEquals(List.of(), server.errors);
        assertEquals(List.of(), thrown);
    }

    private ExecutorService reloadThread() throws Exception {
        return (ExecutorService) server.field("modelReloadExecutor");
    }

    private String stored() throws Exception {
        return Files.readString(dir.resolve("player-states.json"));
    }

    private void move(String model, String game) throws Exception {
        admin.chat.clear();
        server.call("handleOpenYsmCommand", new Class<?>[]{org.bukkit.command.CommandSender.class, String.class, String[].class}, admin.player, "openysm",
                ("move " + model + " " + game).split(" "));
        assertTrue(server.within(500, () -> admin.chat.stream().anyMatch(line -> line.contains("已移动"))), admin.chat.toString());
    }

    @Test
    void whatIsStoredGoesWithTheModel() throws Exception {
        move("foxes/one", "birds");
        server.switchOff();
        assertTrue(Files.isRegularFile(server.root.resolve("custom/birds/one/ysm.json")));
        assertTrue(stored().contains("\"birds/one\""), stored());
        assertFalse(stored().contains("foxes/one"), stored());
    }

    @Test
    void thereAndBackAndThereAgain() throws Exception {
        move("foxes/one", "birds");
        move("birds/one", "foxes");
        move("foxes/one", "birds");
        server.switchOff();
        assertTrue(stored().contains("\"birds/one\""), stored());
    }

    /** Another model has taken the old name and moves, too: that is not the one that is worn. */
    @Test
    void theSameNameMovesTwice() throws Exception {
        move("foxes/one", "birds");
        server.installModel("custom/foxes/one", "\n\n");
        move("foxes/one", "cats");
        server.switchOff();
        assertTrue(stored().contains("\"birds/one\""), stored());
        assertFalse(stored().contains("cats/one"), stored());
    }

    /** What the reload has done already is not done a second time: the name may belong to another model by then. */
    @Test
    void aMoveThatIsThroughIsNotRepeated() throws Exception {
        move("foxes/one", "birds");
        reloads.countDown();
        assertTrue(server.within(2_000, () -> worn().contains("birds/one")), worn());
        server.wear(admin, "foxes/one", "default"); // somebody has put another one there
        server.switchOff();
        assertTrue(stored().contains("\"foxes/one\""), stored());
    }

    private String worn() {
        try {
            return String.valueOf(((java.util.Map<?, ?>) server.field("playerModels")).get(admin.id));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** The reload comes to its end in the moment in which no task can be registered any more. */
    @Test
    void nothingIsThrownWhenTheServerIsGone() throws Exception {
        move("foxes/one", "birds");
        server.switchedOff = true;
        reloads.countDown();
        ExecutorService thread = reloadThread();
        thread.shutdown();
        assertTrue(thread.awaitTermination(20, TimeUnit.SECONDS));
        server.switchOff();
        assertTrue(stored().contains("\"birds/one\""), stored());
        assertFalse(server.log.stream().anyMatch(line -> line.contains("reload failed")), server.log.toString());
    }
}
