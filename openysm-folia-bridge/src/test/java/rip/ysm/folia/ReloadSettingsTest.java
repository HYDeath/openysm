package rip.ysm.folia;

import org.bukkit.command.CommandSender;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What /openysm reload takes over, and what the plugin must leave to others. */
class ReloadSettingsTest {

    @TempDir
    private Path dir;
    private PluginHarness harness;
    private PluginHarness.FakePlayer admin;

    private void start(String config) throws Exception {
        harness = new PluginHarness(dir, config);
        harness.installModel("built/misc/1_alex", "");
        harness.loadModels();
        admin = harness.join("Admin");
        admin.op = true;
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private void reload(String config) throws Exception {
        Files.writeString(dir.resolve("config.yml"), config);
        harness.call("handleOpenYsmCommand", new Class<?>[]{CommandSender.class, String.class, String[].class}, admin.player, "openysm", new String[]{"reload"});
    }

    /** The channel is registered at the start: with another one in the settings no packet would be read any more. */
    @Test
    void anotherChannelWaitsForTheRestart() throws Exception {
        start("allow-local-models: false\n");
        reload("allow-local-models: true\nchannel: yes_steve_model:9_9_9\n");
        assertEquals(true, harness.field("allowLocalModels"));
        assertTrue(admin.chat.stream().anyMatch(line -> line.contains("yes_steve_model:9_9_9") && line.contains("重启")), admin.chat.toString());
        harness.wear(admin, "misc/1_alex", "gsl");
        harness.tick(5);
        assertTrue(harness.field("playerModels").toString().contains("misc/1_alex"), "the client is not heard any more");
        admin.chat.clear();
        reload("allow-local-models: true\n");
        assertFalse(admin.chat.stream().anyMatch(line -> line.contains("channel")), admin.chat.toString());
    }

    /** Here a reload tells it to everybody who is online, unlike on the proxy: {@code sendVersionCheck} is a part of each resync. */
    @Test
    void theUploadButtonChangesAtOnce() throws Exception {
        start("allow-upload: false\n");
        PluginHarness.FakePlayer player = harness.join("Somebody");
        harness.tick(400);
        for (String field : List.of("syncSessions", "lastResyncAt")) { // the join is long over; during its download or up to 10 s after it, it comes later
            ((java.util.Map<?, ?>) harness.field(field)).clear();
        }
        int before = player.received.size();
        reload("allow-upload: true\n");
        assertTrue(harness.within(400, () -> player.received.subList(before, player.received.size()).stream().anyMatch(r -> r.packet() == 51 && r.text().equals("upload"))),
                player.received.subList(before, player.received.size()).toString());
    }

    /** The lines of the log about the default model, when the reading of the models has come to its end. */
    private List<String> aboutTheDefaultModel() throws Exception {
        var running = (java.util.concurrent.atomic.AtomicBoolean) harness.field("modelReloadRunning");
        assertTrue(harness.within(2_000, () -> !running.get()), "the reload does not end");
        harness.tick(5);
        return harness.log.stream().filter(line -> line.startsWith("WARNING") && line.contains("config.yml: default-")).toList();
    }

    @Test
    void aDefaultModelThatIsNotThere() throws Exception {
        String wrong = "default-model-id: no/such_model\n";
        harness = new PluginHarness(dir, wrong);
        harness.installModel("built/misc/1_alex", "");
        harness.installModel("custom/foxes/one", "\n");
        harness.call("startModelReload", new Class<?>[]{CommandSender.class, boolean.class}, null, false); // the start of the server
        assertEquals(1, aboutTheDefaultModel().size(), harness.log.toString());
        String line = aboutTheDefaultModel().get(0);
        assertTrue(line.contains("default-model-id=no/such_model") && line.contains("服务器没有这个模型") && line.contains("原版皮肤"), line);
        admin = harness.join("Admin");
        admin.op = true;
        reload(wrong);
        assertEquals(2, aboutTheDefaultModel().size(), harness.log.toString());
        assertEquals(1, admin.chat.stream().filter(said -> said.contains("default-model-id=no/such_model")).count(), admin.chat.toString());
        var read = new java.util.concurrent.atomic.AtomicBoolean();
        harness.call("queueModelReload", new Class<?>[]{Runnable.class}, (Runnable) () -> read.set(true)); // as after an upload that was approved
        assertTrue(harness.within(2_000, read::get));
        assertEquals(2, aboutTheDefaultModel().size(), harness.log.toString());
        for (String good : List.of("default-model-id: foxes/one\n", "default-model-id: foxes/one\ndefault-texture-id: gsl\n", "default-model-id: default\ndefault-texture-id: x\n", "default-model-id: \"\"\n", "")) {
            reload(good);
            assertEquals(2, aboutTheDefaultModel().size(), good + harness.log);
        }
        reload("default-model-id: foxes/one\ndefault-texture-id: red\n");
        assertEquals(3, aboutTheDefaultModel().size(), harness.log.toString());
        assertTrue(aboutTheDefaultModel().get(2).contains("default-texture-id=red"), harness.log.toString());
        Files.writeString(harness.root.resolve("custom/foxes/one/ysm.json"), "{");
        reload("default-model-id: foxes/one\n");
        assertEquals(4, aboutTheDefaultModel().size(), harness.log.toString());
        assertTrue(aboutTheDefaultModel().get(3).contains("文件现在不能用"), harness.log.toString());
    }

    private Set<Long> ticksOfTheTimer(long ticks) throws Exception {
        Set<Long> at = new HashSet<>();
        for (long end = harness.now + ticks; harness.now < end; ) {
            admin.health = 20.0d - harness.now % 17 * 0.5d; // another number each time, so that every run of the timer is seen
            int before = admin.received.size();
            harness.tick(1);
            if (admin.received.subList(before, admin.received.size()).stream().anyMatch(r -> r.packet() == 21 || r.packet() == 19 || r.packet() == 22 || r.packet() == 25)) {
                at.add(harness.now);
            }
        }
        return at;
    }

    @Test
    void theTimerTakesTheNewInterval() throws Exception {
        start("relay-player-state: true\nplayer-state-interval-ticks: 50\n");
        harness.startTimers();
        harness.tick(100);
        int slow = ticksOfTheTimer(400).size();
        reload("relay-player-state: true\nplayer-state-interval-ticks: 5\n");
        harness.tick(100);
        int fast = ticksOfTheTimer(400).size();
        assertTrue(slow <= 9 && fast >= 60, slow + " times, then " + fast);
        reload("relay-player-state: false\n");
        harness.tick(100);
        assertEquals(0, ticksOfTheTimer(400).size());
    }

    /** Everybody may begin a line with this word. */
    @Test
    void aLineOfTheChatStaysOne() throws Exception {
        start("");
        PluginHarness.FakePlayer player = harness.join("Somebody");
        for (PluginHarness.FakePlayer from : List.of(player, admin)) {
            AsyncPlayerChatEvent event = new AsyncPlayerChatEvent(false, from.player, "openysm reload does not work here", new HashSet<>());
            harness.fire(event);
            harness.tick(5);
            assertFalse(event.isCancelled());
        }
        assertEquals(List.of(), player.chat);
    }

    @Test
    void whatAnotherPluginForbadeDidNotHappen() throws Exception {
        start("");
        for (Class<?> event : new Class<?>[]{ProjectileLaunchEvent.class, VehicleEnterEvent.class}) {
            Method handler = Arrays.stream(harness.pluginClass().getMethods()).filter(m -> m.isAnnotationPresent(EventHandler.class) && m.getParameterTypes()[0] == event).findFirst().orElseThrow();
            assertTrue(handler.getAnnotation(EventHandler.class).ignoreCancelled(), event.getSimpleName());
            assertEquals(EventPriority.MONITOR, handler.getAnnotation(EventHandler.class).priority(), event.getSimpleName());
        }
    }

    @Test
    void noSettingThatDoesNothing() throws Exception {
        start("");
        assertFalse(Files.readString(Path.of("src/main/resources/config.yml")).contains("relay-model-sync"));
    }
}
