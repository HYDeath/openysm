package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerStateStoreTest {

    private static String row(String model, String texture, int hash, String molang, List<String> expressions) {
        String molangB64 = Base64.getEncoder().encodeToString(molang.getBytes(StandardCharsets.UTF_8));
        String exprB64 = Base64.getEncoder().encodeToString(String.join("\n", expressions).getBytes(StandardCharsets.UTF_8));
        return model + "\t" + texture + "\t" + hash + "\t" + molangB64 + "\t" + exprB64;
    }

    private static void writeProps(Path file, Properties props) throws IOException {
        try (var out = Files.newBufferedWriter(file)) {
            props.store(out, "test");
        }
    }

    @Test
    void loadsTheProductionFormatAndRepairsWhatTheOldBugLeftBehind(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        Properties props = new Properties();
        UUID good = UUID.randomUUID();
        UUID corrupted = UUID.randomUUID();
        UUID legacyTwoFields = UUID.randomUUID();
        UUID brokenBase64 = UUID.randomUUID();
        props.setProperty(good.toString(), row("崩坏3/崩坏3_爱莉希雅", "default", 123, "size=1.5\nshape=2.0", List.of("v.a=1;", "v.b=2;")));
        // 21 expressions (more than the cap) with the literal "null" the old ArrayList race persisted
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 21; i++) {
            many.add(i == 7 ? "null" : "v.e" + i + "=1;");
        }
        props.setProperty(corrupted.toString(), row("misc/1_alex", "tartaric_acid", 0, "", many));
        props.setProperty(legacyTwoFields.toString(), "wine_fox/05_magical\tdefault");
        props.setProperty(brokenBase64.toString(), "misc/1_alex\tdefault\t0\t!!!not-base64!!!\t");
        props.setProperty("not-a-uuid", "misc/1_alex\tdefault");
        writeProps(file, props);

        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            store.load();
            PersistedState g = store.states().get(good);
            assertNotNull(g);
            assertEquals("崩坏3/崩坏3_爱莉希雅", g.modelId);
            assertEquals(123, g.modelHashId);
            assertEquals(1.5f, g.molangVars.get("size"));
            assertEquals(List.of("v.a=1;", "v.b=2;"), g.expressionsSnapshot());

            PersistedState c = store.states().get(corrupted);
            assertNotNull(c);
            List<String> repaired = c.expressionsSnapshot();
            assertEquals(PersistedState.MAX_EXPRESSIONS, repaired.size(), "capped to 16");
            assertFalse(repaired.contains("null"), "the corrupted entry is gone");

            assertNotNull(store.states().get(legacyTwoFields), "old two-field rows still load");
            assertNull(store.states().get(brokenBase64), "a broken row is skipped on its own...");
            assertEquals(3, store.states().size(), "...without losing the rows after it");
        } finally {
            store.close();
        }
    }

    /** The proxy stores such a row itself, so it is not damaged: the clients take the first texture. */
    @Test
    void anEmptyTextureNameIsReadAgain(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        UUID id = UUID.randomUUID();
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        PersistedState state = new PersistedState();
        state.modelId = "wine_fox/07_jk";
        state.textureId = "";
        state.modelHashId = 77;
        state.putMolangVar("v.size", 2.5f);
        state.addExpression("v.hat=1;");
        store.states().put(id, state);
        store.markDirty();
        store.close();

        PlayerStateStore reloaded = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            reloaded.load();
            PersistedState back = reloaded.states().get(id);
            assertNotNull(back);
            assertEquals("wine_fox/07_jk", back.modelId);
            assertEquals("", back.textureId);
            assertEquals(77, back.modelHashId);
            assertEquals(2.5f, back.molangVars.get("v.size"));
            assertEquals(List.of("v.hat=1;"), back.expressionsSnapshot());
        } finally {
            reloaded.close();
        }
        assertEquals(List.of(), copies(dir));
    }

    @Test
    void aRowWithoutAModelIsStillDamaged(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        Properties props = new Properties();
        UUID good = UUID.randomUUID();
        props.setProperty(UUID.randomUUID().toString(), "\tdefault\t0\t\t");
        props.setProperty(good.toString(), "misc/1_alex\tdefault\t0\t\t");
        writeProps(file, props);
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            store.load();
            assertEquals(java.util.Set.of(good), store.states().keySet());
        } finally {
            store.close();
        }
        assertEquals(1, copies(dir).size());
    }

    private static List<String> copies(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.contains("damaged")).toList();
        }
    }

    @Test
    void writesAtomicallyInTheBackgroundAndRoundTrips(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 250L);
        UUID id = UUID.randomUUID();
        try {
            PersistedState state = new PersistedState();
            state.modelId = "其他/Doro";
            state.textureId = "default";
            state.modelHashId = 77;
            state.putMolangVar("v.size", 2.5f);
            state.addExpression("v.hat=1;");
            store.states().put(id, state);
            long before = store.writeCount();
            store.markDirty();
            long deadline = System.currentTimeMillis() + 5_000L;
            while (store.writeCount() == before && System.currentTimeMillis() < deadline) {
                Thread.sleep(50L);
            }
            assertTrue(store.writeCount() > before, "the background writer flushed");
            assertFalse(Files.exists(dir.resolve("player-states.properties.tmp")), "no temp file left behind");
        } finally {
            store.close();
        }

        PlayerStateStore reloaded = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            reloaded.load();
            PersistedState back = reloaded.states().get(id);
            assertNotNull(back);
            assertEquals("其他/Doro", back.modelId);
            assertEquals(77, back.modelHashId);
            assertEquals(2.5f, back.molangVars.get("v.size"));
            assertEquals(List.of("v.hat=1;"), back.expressionsSnapshot());
        } finally {
            reloaded.close();
        }
    }

    @Test
    void manyChangesBecomeFewWrites(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 500L);
        try {
            PersistedState state = new PersistedState();
            state.modelId = "misc/1_alex";
            state.textureId = "default";
            store.states().put(UUID.randomUUID(), state);
            for (int i = 0; i < 5_000; i++) {
                state.addExpression("v.slider=" + i + ";");
                store.markDirty(); // what every dragged slider packet used to turn into a full rewrite of the file
            }
            Thread.sleep(1_500L);
            assertTrue(store.writeCount() >= 1, "it was written");
            assertTrue(store.writeCount() <= 4, "5000 changes were coalesced, got " + store.writeCount() + " writes");
        } finally {
            store.close();
        }
    }

    @Test
    void closeWritesWhatIsStillPending(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        UUID id = UUID.randomUUID();
        PersistedState state = new PersistedState();
        state.modelId = "misc/2_steve";
        state.textureId = "default";
        store.states().put(id, state);
        store.markDirty();
        store.close();
        assertTrue(Files.size(file) > 0);
        Properties props = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            props.load(in);
        }
        assertNotNull(props.getProperty(id.toString()));
    }

    /** No rights, or too many open files, for a moment at the start: the players of that moment must not take the place of all. */
    @Test
    void aFileThatIsOutOfReachAtTheStartIsReadLater(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        Properties props = new Properties();
        for (int i = 0; i < 50; i++) {
            props.setProperty(new UUID(1L, i).toString(), row("some/model" + i, "default", 0, "", List.of()));
        }
        writeProps(file, props);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            store.load();
            store.setDefaultModel(() -> "misc/1_alex");
            for (Map.Entry<UUID, String> joined : Map.of(new UUID(2L, 0L), "misc/1_alex", new UUID(1L, 6L), "misc/1_alex", new UUID(1L, 7L), "chosen/now").entrySet()) {
                PersistedState state = new PersistedState();
                state.modelId = joined.getValue();
                state.textureId = "default";
                store.states().put(joined.getKey(), state);
            }
            store.states().put(new UUID(1L, 5L), new PersistedState()); // only a setting came until now
            store.markDirty();
            try {
                store.flushNow();
            } catch (IOException e) {
                // not yet
            }
            Files.setPosixFilePermissions(file, java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            store.markDirty();
            store.flushNow();
        } finally {
            store.close();
        }
        assertEquals(51, store.states().size());
        Properties now = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            now.load(in);
        }
        assertEquals(51, now.size());
        for (int i : new int[]{5, 6, 8}) {
            assertTrue(now.getProperty(new UUID(1L, i).toString()).startsWith("some/model" + i + "\t"), "the default model was only put on them");
        }
        assertTrue(now.getProperty(new UUID(1L, 7L).toString()).startsWith("chosen/now\t"));
        try (var all = Files.list(dir)) { // what player 7 had is in the copy
            assertTrue(all.anyMatch(path -> path.getFileName().toString().contains(".damaged-")));
        }
    }

    /** Somebody takes the file away that could not be read: then there is nothing left to wait for. */
    @Test
    void aFileThatIsTakenAwayBeforeItCouldBeReadStopsNothing(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        Files.writeString(file, new UUID(1L, 1L) + "=" + row("some/model", "default", 0, "", List.of()) + "\n");
        Files.setPosixFilePermissions(file, java.util.Set.of());
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            store.load();
            Files.move(file, dir.resolve("aside"));
            PersistedState state = new PersistedState();
            state.modelId = "misc/1_alex";
            state.textureId = "default";
            store.states().put(new UUID(2L, 2L), state);
            store.markDirty();
            store.flushNow();
            assertTrue(Files.readString(file).contains(new UUID(2L, 2L).toString()));
        } finally {
            store.close();
        }
    }

    /** It is moved aside to be repaired, and comes back while the proxy has written a file of its own. */
    @Test
    void aFileThatIsBroughtBackCounts(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        Properties props = new Properties();
        for (int i = 0; i < 50; i++) {
            props.setProperty(new UUID(1L, i).toString(), row("some/model" + i, "default", 0, "", List.of()));
        }
        writeProps(file, props);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        try {
            store.load();
            Files.move(file, dir.resolve("aside"));
            for (int i = 0; i < 3; i++) { // several times: its own file is not somebody else's
                PersistedState state = new PersistedState();
                state.modelId = "chosen/now";
                state.textureId = "default";
                store.states().put(new UUID(2L, i), state);
                store.markDirty();
                store.flushNow();
                assertEquals(i + 1, store.lastWrittenRows());
            }
            Files.setPosixFilePermissions(dir.resolve("aside"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            Files.setLastModifiedTime(dir.resolve("aside"), java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5_000L));
            Files.move(dir.resolve("aside"), file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            store.markDirty();
            store.flushNow();
            assertEquals(53, store.states().size());
        } finally {
            store.close();
        }
        Properties now = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            now.load(in);
        }
        assertEquals(53, now.size());
        assertTrue(now.getProperty(new UUID(1L, 7L).toString()).startsWith("some/model7\t"));
    }

    /** 50 players in a file that could not be read and was taken away, and one who came after that. */
    private static PlayerStateStore whileItIsAway(Path dir, Path file) throws Exception {
        Properties props = new Properties();
        for (int i = 0; i < 50; i++) {
            props.setProperty(new UUID(1L, i).toString(), row("some/model" + i, "default", 0, "", List.of()));
        }
        writeProps(file, props);
        Files.setPosixFilePermissions(file, java.util.Set.of());
        PlayerStateStore store = new PlayerStateStore(file, NOPLogger.NOP_LOGGER, 60_000L);
        store.load();
        Files.move(file, dir.resolve("aside"));
        Files.setPosixFilePermissions(dir.resolve("aside"), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        PersistedState state = new PersistedState();
        state.modelId = "chosen/now";
        state.textureId = "default";
        store.states().put(new UUID(2L, 0L), state);
        store.markDirty();
        store.flushNow();
        return store;
    }

    private static int rowsIn(Path file) throws Exception {
        Properties now = new Properties();
        try (var in = Files.newBufferedReader(file)) {
            now.load(in);
        }
        return now.size();
    }

    @Test
    void aFileThatIsBroughtBackJustBeforeTheEndCounts(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        PlayerStateStore store = whileItIsAway(dir, file);
        Files.move(dir.resolve("aside"), file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        store.close();
        assertEquals(51, rowsIn(file));
    }

    /** An upload that writes in place: half of the file is not the file. */
    @Test
    void aFileThatIsStillComingIsLeftAlone(@TempDir Path dir) throws Exception {
        Path file = dir.resolve("player-states.properties");
        PlayerStateStore store = whileItIsAway(dir, file);
        try {
            byte[] all = Files.readAllBytes(dir.resolve("aside"));
            Files.write(file, java.util.Arrays.copyOf(all, all.length / 2));
            store.markDirty();
            store.flushNow();
            assertEquals(all.length / 2, Files.size(file), "nothing is written over it");
            assertEquals(1, store.states().size());
            Files.write(file, all);
            Files.setLastModifiedTime(file, java.nio.file.attribute.FileTime.fromMillis(System.currentTimeMillis() - 5_000L)); // some seconds later
            store.flushNow();
            assertEquals(51, store.states().size());
            store.flushNow();
            assertEquals(51, rowsIn(file));
        } finally {
            store.close();
        }
    }
}
