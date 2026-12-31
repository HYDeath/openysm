package rip.ysm.folia;

import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a player changed in the settings of their model has to reach those who come later or come back into view, too. */
class SettingsForOthersTest {

    private static final List<String> STORED = List.of("v.hat=1", "v.cape=0");
    private PluginHarness server;
    private PluginHarness.FakePlayer a;

    @BeforeEach
    void aPlayerWhoChangedSettings(@TempDir Path dir) throws Exception {
        server = new PluginHarness(dir, "allow-local-models: true\n");
        a = server.join("A");
        server.finishSync(a);
        server.wear(a, "misc/2_steve", "default");
        STORED.forEach(script -> server.script(a, script));
        server.tick(1000);
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
        assertEquals(List.of(), server.errors);
    }

    private static void assertStored(List<String> got) {
        assertFalse(got.isEmpty(), "nothing came");
        for (int i = 0; i < got.size(); i++) {
            assertEquals(STORED.get(i % STORED.size()), got.get(i), got.toString());
        }
        assertEquals(0, got.size() % STORED.size(), got.toString());
        assertTrue(got.size() <= 4 * STORED.size(), "not more often than needed: " + got.size());
    }

    @Test
    void whoJoinsLaterGetsThemOnceTheirClientHasTheModels() throws Exception {
        PluginHarness.FakePlayer c = server.join("C");
        server.finishSync(c);
        server.tick(1000);
        PluginHarness.FakePlayer b = server.join("B");
        server.tick(200);
        long synced = server.now;
        server.finishSync(b);
        server.tick(1000);
        assertStored(b.scriptsAbout(a, synced));
        long model = b.received.stream().filter(r -> r.packet() == 4 && r.entityId() == a.entityId && r.tick() > synced).findFirst().orElseThrow().tick();
        assertTrue(b.received.stream().anyMatch(r -> r.packet() == 3 && r.tick() >= model + 200), "once more when a slow client has loaded the model");
        assertEquals(List.of(), c.scriptsAbout(a, synced), "the others have them already");
    }

    /** Somebody joins and has the models; what came about this player from then on. */
    private PluginHarness.FakePlayer later(String name) throws Exception {
        PluginHarness.FakePlayer viewer = server.join(name);
        server.finishSync(viewer);
        server.tick(1000);
        return viewer;
    }

    @Test
    void whoJoinsLaterGetsTheVariablesToo() throws Exception {
        PluginHarness.FakePlayer onlyVariables = later("V");
        server.wear(onlyVariables, "misc/2_steve", "default");
        server.variable(onlyVariables, 77, "v.tail", 2.5f);
        server.variable(a, 78, "v.tail", 3.5f);
        server.tick(1000);
        long before = server.now;
        PluginHarness.FakePlayer b = later("B");
        List<String> got = b.variablesAbout(onlyVariables, before);
        assertFalse(got.isEmpty(), "nothing came");
        assertEquals(List.of("77 v.tail=2.5"), got.stream().distinct().toList());
        assertTrue(got.size() <= 4, "not more often than needed: " + got.size());
        assertEquals(List.of(), b.scriptsAbout(onlyVariables, before));
        assertEquals(List.of("78 v.tail=3.5"), b.variablesAbout(a, before).stream().distinct().toList());
        assertStored(b.scriptsAbout(a, before));
    }

    @Test
    void variablesOfNoModelAreNotSent() throws Exception {
        server.variable(a, 0, "v.tail", 2.5f);
        server.tick(1000);
        long before = server.now;
        PluginHarness.FakePlayer b = later("B");
        assertEquals(List.of(), b.variablesAbout(a, before));
        assertStored(b.scriptsAbout(a, before));
    }

    @Test
    void whoGetsThePlayerBackInViewGetsThemAgain() throws Exception {
        PluginHarness.FakePlayer b = server.join("B");
        server.finishSync(b);
        server.tick(1000);
        long seen = server.now;
        server.fire(new PlayerTrackEntityEvent(b.player, a.player));
        server.tick(1000);
        assertStored(b.scriptsAbout(a, seen));
    }

    @Test
    void aNewerChangeIsNeverUndone() throws Exception {
        PluginHarness.FakePlayer b = server.join("B");
        server.finishSync(b);
        for (int i = 100; i < 160; i++) {
            server.script(a, "v.hat=" + i);
            server.tick(i % 7 + 1);
            List<String> hats = b.scriptsAbout(a, 0L).stream().filter(s -> s.startsWith("v.hat=")).toList();
            assertEquals("v.hat=" + i, hats.get(hats.size() - 1));
        }
    }

    @Test
    void draggingASliderKeepsTheOtherSettings() throws Exception {
        for (int i = 0; i < 300; i++) {
            server.script(a, "v.size=" + i);
            Thread.sleep(i % 10 == 0 ? 100L : 0L); // slower than the packet limit
        }
        long synced = server.now;
        PluginHarness.FakePlayer b = server.join("B");
        server.finishSync(b);
        server.tick(1000);
        List<String> got = b.scriptsAbout(a, synced);
        assertTrue(got.contains("v.hat=1"), "the hat is still known");
        assertTrue(got.size() <= 12, got.size() + " scripts");
        assertEquals("v.size=299", got.get(got.size() - 1));
    }
}
