package rip.ysm.folia;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** P11: a damaged file must not cost everybody their model with the next save. */
class DamagedStatesTest {

    @TempDir
    private Path dir;

    private static String states(int count) {
        StringBuilder out = new StringBuilder("{");
        for (int i = 0; i < count; i++) {
            out.append(i > 0 ? ",\n" : "\n").append("\"").append(new java.util.UUID(0L, i)).append("\": {\"modelId\": \"游戏/模型").append(i)
                    .append("\", \"textureId\": \"t\", \"modelHashId\": 5, \"molangVars\": {}, \"expressions\": [\"v.a=1\"]}");
        }
        return out.append("\n}").toString();
    }

    private void assertNothingIsLost(byte[] damaged, int readable) throws Exception {
        Path file = dir.resolve("player-states.json");
        Files.write(file, damaged);
        try (PluginHarness server = new PluginHarness(dir, "")) {
            assertEquals(readable, ((Map<?, ?>) server.field("persistedStates")).size(), server.log.toString());
            server.call("savePlayerStates", new Class<?>[0]);
            server.call("flushPlayerStates", new Class<?>[0]);
            assertEquals(1, copies().size(), server.log.toString());
            assertArrayEquals(damaged, Files.readAllBytes(copies().get(0)));
            server.call("loadPlayerStates", new Class<?>[0]);
            assertEquals(readable, ((Map<?, ?>) server.field("persistedStates")).size());
            assertEquals(1, copies().size(), "the new file is good");
        }
    }

    private List<Path> copies() throws Exception {
        try (var files = Files.list(dir)) {
            return files.filter(file -> file.getFileName().toString().contains(".damaged-")).toList();
        }
    }

    @Test
    void oneBadEntryInTheMiddle() throws Exception {
        assertNothingIsLost(states(20).replace("\"" + new java.util.UUID(0L, 7) + "\"", "\"nobody\"").getBytes(StandardCharsets.UTF_8), 19);
    }

    @Test
    void theEndIsMissing() throws Exception {
        byte[] all = states(20).getBytes(StandardCharsets.UTF_8);
        assertNothingIsLost(java.util.Arrays.copyOf(all, all.length / 2), 10);
    }

    @Test
    void oneCopyHoweverOftenTheServerStarts() throws Exception {
        String all = states(20);
        Files.writeString(dir.resolve("player-states.json"), all.substring(0, all.length() / 2));
        for (int i = 0; i < 3; i++) {
            new PluginHarness(dir, "").close();
        }
        assertEquals(1, copies().size(), copies().toString());
    }

    @Test
    void anEmptyFile() throws Exception {
        assertNothingIsLost(new byte[64], 0);
    }

    /** No rights, or too many open files, for a moment at the start: the players of that moment must not take the place of all. */
    @Test
    void aFileThatIsOutOfReachAtTheStartIsReadLater() throws Exception {
        Path file = dir.resolve("player-states.json");
        java.util.UUID pat = java.util.UUID.nameUUIDFromBytes("Pat".getBytes(StandardCharsets.UTF_8));
        String all = states(20).replace(new java.util.UUID(0L, 7).toString(), pat.toString());
        Files.writeString(file, all);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        try (PluginHarness server = new PluginHarness(dir, "default-model-id: default\ndefault-texture-id: skin\nallow-local-models: true\n")) {
            Map<?, ?> known = (Map<?, ?>) server.field("persistedStates");
            assertEquals(0, known.size());
            server.join("New");
            assertEquals(pat, server.join("Pat").id);
            server.tick(400);
            server.call("flushPlayerStates", new Class<?>[0]);
            Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            assertEquals(all, Files.readString(file), "nothing is written before it was read");
            server.call("savePlayerStates", new Class<?>[0]);
            server.call("flushPlayerStates", new Class<?>[0]);
            assertEquals(21, known.size(), server.log.toString());
            assertEquals("游戏/模型7", com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject().getAsJsonObject(pat.toString()).get("modelId").getAsString());
            assertEquals(21, com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject().size());
        }
    }

    /** It is moved aside to be repaired, and comes back while the server has written a file of its own. */
    @Test
    void aFileThatIsBroughtBackCounts() throws Exception {
        Path file = dir.resolve("player-states.json");
        String all = states(20);
        Files.writeString(file, all);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        try (PluginHarness server = new PluginHarness(dir, "default-model-id: default\ndefault-texture-id: skin\nallow-local-models: true\n")) {
            Map<?, ?> known = (Map<?, ?>) server.field("persistedStates");
            Files.move(file, dir.resolve("aside"));
            for (String name : List.of("One", "Two")) { // twice: its own file is not somebody else's
                server.join(name);
                server.tick(400);
                server.call("savePlayerStates", new Class<?>[0]);
                server.call("flushPlayerStates", new Class<?>[0]);
            }
            assertEquals(2, com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject().size());
            assertEquals(2, known.size());
            Files.setPosixFilePermissions(dir.resolve("aside"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            Files.setLastModifiedTime(dir.resolve("aside"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5_000L));
            Files.move(dir.resolve("aside"), file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            server.call("savePlayerStates", new Class<?>[0]);
            server.call("flushPlayerStates", new Class<?>[0]);
            assertEquals(22, known.size(), server.log.toString());
            assertEquals(22, com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject().size());
        }
    }

    private static final String OPEN = "default-model-id: default\ndefault-texture-id: skin\nallow-local-models: true\n";

    private static void save(PluginHarness server) throws Exception {
        server.call("savePlayerStates", new Class<?>[0]);
        server.call("flushPlayerStates", new Class<?>[0]);
    }

    private static int entriesIn(Path file) throws Exception {
        return com.google.gson.JsonParser.parseString(Files.readString(file)).getAsJsonObject().size();
    }

    /** /openysm reload reads the file that the plugin wrote itself; the one from before may still come back. */
    @Test
    void aReloadDoesNotEndTheWait() throws Exception {
        Path file = dir.resolve("player-states.json");
        Files.writeString(file, states(20));
        Files.setPosixFilePermissions(file, java.util.Set.of());
        try (PluginHarness server = new PluginHarness(dir, OPEN)) {
            Files.move(file, dir.resolve("aside"));
            Files.setPosixFilePermissions(dir.resolve("aside"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            server.join("One");
            server.tick(400);
            save(server);
            server.call("loadPlayerStates", new Class<?>[0]);
            Files.setLastModifiedTime(dir.resolve("aside"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5_000L));
            Files.move(dir.resolve("aside"), file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            server.call("loadPlayerStates", new Class<?>[0]);
            server.join("Two");
            server.tick(400);
            save(server);
            assertEquals(22, entriesIn(file), server.log.toString());
        }
    }

    /** An upload that writes in place: half of the file is not the file, also when somebody reloads meanwhile. */
    @Test
    void aFileThatIsStillComingIsLeftAlone() throws Exception {
        Path file = dir.resolve("player-states.json");
        String all = states(20);
        Files.writeString(file, all);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        try (PluginHarness server = new PluginHarness(dir, OPEN)) {
            Map<?, ?> known = (Map<?, ?>) server.field("persistedStates");
            Files.move(file, dir.resolve("aside"));
            server.join("One");
            server.tick(400);
            save(server);
            Files.writeString(file, all.substring(0, all.length() / 2));
            save(server);
            server.call("loadPlayerStates", new Class<?>[0]);
            assertEquals(all.substring(0, all.length() / 2), Files.readString(file), "nothing is written over it");
            assertEquals(1, known.size());
            Files.writeString(file, all);
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5_000L)); // some seconds later
            save(server);
            assertEquals(21, known.size(), server.log.toString());
            assertEquals(21, entriesIn(file));
        }
    }
}
