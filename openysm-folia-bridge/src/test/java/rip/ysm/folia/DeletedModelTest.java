package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** Admins may wear models of their own computer. A model that was deleted from the server is not one of those. */
class DeletedModelTest {

    private PluginHarness server;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        server = new PluginHarness(dir, "default-model-id: default\ndefault-texture-id: skin\n");
        models("default", "misc/2_steve");
    }

    @AfterEach
    void stop() throws Exception {
        server.close();
        assertEquals(List.of(), server.errors);
    }

    private void models(String... ids) throws Exception {
        Map<String, Object> known = new java.util.HashMap<>();
        for (String id : ids) {
            known.put(id, "not looked at for an admin");
        }
        server.setModelsById(known);
    }

    private PluginHarness.FakePlayer admin() throws Exception {
        PluginHarness.FakePlayer admin = server.join("Admin");
        admin.op = true;
        server.tick(400);
        return admin;
    }

    private String wornAfterRejoin(PluginHarness.FakePlayer admin) throws Exception {
        server.quit(admin);
        server.tick(20);
        server.call("flushPlayerStates", new Class<?>[0]);
        server.call("loadPlayerStates", new Class<?>[0]); // as after a restart
        PluginHarness.FakePlayer again = admin();
        return ((Map<?, ?>) server.field("playerModels")).get(again.id).toString();
    }

    @Test
    void aDeletedModelGivesWayToTheDefaultModel() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "misc/2_steve", "default");
        models("default");
        assertEquals("ModelState[modelId=default, textureId=skin]", wornAfterRejoin(admin));
        assertEquals(1, server.log.stream().filter(line -> line.contains("misc/2_steve")).count(), server.log.toString());
        server.call("flushPlayerStates", new Class<?>[0]);
        assertFalse(Files.readString(dir.resolve("player-states.json")).contains("misc/2_steve"));
    }

    /** Its file is there, only it cannot be used for now: the default model is worn, and their own one comes back later. */
    @Test
    void aModelThatCannotBeReadIsNotForgotten() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "misc/2_steve", "default");
        server.installModel("built/misc/1_alex", "");
        Files.createDirectories(server.root.resolve("built/misc/2_steve"));
        Files.writeString(server.root.resolve("built/misc/2_steve/ysm.json"), "half a file");
        server.loadModels();
        assertEquals("ModelState[modelId=default, textureId=skin]", wornAfterRejoin(admin));
        assertEquals("ModelState[modelId=default, textureId=skin]", wornAfterRejoin(server.players.get(server.players.size() - 1)));
        models("default", "misc/2_steve");
        assertEquals("ModelState[modelId=misc/2_steve, textureId=default]", wornAfterRejoin(server.players.get(server.players.size() - 1)));
    }

    @Test
    void aModelOfTheirOwnComputerStays() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "my/own", "default");
        assertEquals("ModelState[modelId=my/own, textureId=default]", wornAfterRejoin(admin));
        assertEquals("ModelState[modelId=my/own, textureId=default]", wornAfterRejoin(server.players.get(server.players.size() - 1)));
    }

    @Test
    void theModelInsideTheModIsNeverMissing() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "default", "default");
        models("misc/2_steve");
        assertEquals("ModelState[modelId=default, textureId=default]", wornAfterRejoin(admin));
    }

    @Test
    void whileTheListIsNotReadNothingIsTakenAway() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "misc/2_steve", "default");
        models();
        assertEquals("ModelState[modelId=misc/2_steve, textureId=default]", wornAfterRejoin(admin));
    }

    private String worn(PluginHarness.FakePlayer player) throws Exception {
        return ((Map<?, ?>) server.field("playerModels")).get(player.id).toString();
    }

    /** At the end of a sync a client names what it wears, however long that took; it may not know the textures of the model yet. */
    @Test
    void theModelWornForNowIsNoChoice() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.wear(admin, "misc/2_steve", "default");
        server.installModel("built/misc/1_alex", "");
        Files.createDirectories(server.root.resolve("built/misc/2_steve"));
        Files.writeString(server.root.resolve("built/misc/2_steve/ysm.json"), "half a file");
        server.loadModels();
        assertEquals("ModelState[modelId=default, textureId=skin]", wornAfterRejoin(admin));
        PluginHarness.FakePlayer again = server.players.get(server.players.size() - 1);
        for (String texture : List.of("skin", "blue")) {
            ((Map<?, ?>) server.field("restoreUntil")).clear(); // the download took longer than 15 s
            server.wear(again, "default", texture);
            server.tick(400);
            assertEquals("ModelState[modelId=default, textureId=skin]", worn(again));
        }
        models("default", "misc/2_steve");
        assertEquals("ModelState[modelId=misc/2_steve, textureId=default]", wornAfterRejoin(again));
        PluginHarness.FakePlayer last = server.players.get(server.players.size() - 1);
        ((Map<?, ?>) server.field("restoreUntil")).clear();
        server.wear(last, "default", "blue"); // now it is one
        assertEquals("ModelState[modelId=default, textureId=blue]", wornAfterRejoin(last));
    }

    /** A sync of a player ends while the list is being read in which their model is there again. */
    @Test
    void whoAsksInTheMiddleOfAReloadLosesNothing() throws Exception {
        PluginHarness.FakePlayer admin = admin();
        server.installModel("built/misc/1_alex", "");
        server.installModel("custom/mine", "\n");
        server.loadModels();
        server.wear(admin, "mine", "default");
        Path json = server.root.resolve("custom/mine/ysm.json");
        byte[] whole = Files.readAllBytes(json);
        Files.writeString(json, "half a file");
        server.loadModels();
        server.call("replayPersistedState", new Class<?>[]{org.bukkit.entity.Player.class}, admin.player);
        assertEquals("ModelState[modelId=default, textureId=skin]", worn(admin));
        Files.write(json, whole);
        int[] asked = {0};
        server.whenLogged = line -> {
            if (line.startsWith("Model library:")) {
                asked[0]++;
                try {
                    server.call("replayPersistedState", new Class<?>[]{org.bukkit.entity.Player.class}, admin.player);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
        };
        server.loadModels();
        server.whenLogged = line -> { };
        assertEquals(1, asked[0]);
        server.call("replayPersistedState", new Class<?>[]{org.bukkit.entity.Player.class}, admin.player);
        assertEquals("ModelState[modelId=mine, textureId=default]", worn(admin));
    }
}
