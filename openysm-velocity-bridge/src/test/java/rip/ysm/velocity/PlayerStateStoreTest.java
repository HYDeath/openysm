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
}
