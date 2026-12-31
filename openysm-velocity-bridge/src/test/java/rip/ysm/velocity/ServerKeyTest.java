package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The key file of the cache: with another key all clients load all models again. */
class ServerKeyTest {

    @TempDir
    private Path dir;
    private final List<String> log = new ArrayList<>();

    private Path root() {
        return dir.resolve("config/yes_steve_model");
    }

    private Path file() {
        return root().resolve("cache/server_index");
    }

    private ModelIndex index() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.addHandler(new Handler() {
            @Override
            public void publish(LogRecord record) {
                log.add(record.getLevel() + " " + record.getMessage());
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        });
        return new ModelIndex(logger, root());
    }

    private List<String> aboutTheKey() {
        return log.stream().filter(line -> line.toLowerCase().contains("key")).toList();
    }

    private List<Path> kept() throws Exception {
        try (Stream<Path> files = Files.list(file().getParent())) {
            return files.filter(file -> file.getFileName().toString().startsWith("server_index.damaged-")).toList();
        }
    }

    @Test
    void aDamagedFileIsKeptAndReplaced() throws Exception {
        BridgeHarness.installTestModel(dir);
        Files.createDirectories(file().getParent());
        Files.writeString(file(), "{\"server_key\": \"AAAA");
        ModelIndex index = index();
        index.reload();
        assertEquals(1, kept().size());
        assertEquals("{\"server_key\": \"AAAA", Files.readString(kept().get(0)));
        assertFalse(java.util.Arrays.equals(new byte[56], index.serverKey()));
        assertEquals(1, aboutTheKey().size(), log.toString());
        assertTrue(aboutTheKey().get(0).startsWith("WARNING"), log.toString());
        ModelIndex next = index();
        next.reload();
        assertArrayEquals(index.serverKey(), next.serverKey());
    }

    @Test
    void theKeyInUseOutlivesItsFile() throws Exception {
        BridgeHarness.installTestModel(dir);
        ModelIndex index = index();
        index.reload();
        byte[] key = index.serverKey().clone();
        for (String broken : new String[]{"", "{}", "no json", "{\"server_key\": \"AAAA\"}"}) {
            Files.writeString(file(), broken);
            index.reload();
            assertArrayEquals(key, index.serverKey(), broken);
        }
        Files.delete(file());
        index.reload();
        assertArrayEquals(key, index.serverKey());
        ModelIndex next = index();
        next.reload();
        assertArrayEquals(key, next.serverKey());
    }

    /** A key of nothing but zeros is one that everybody knows. */
    @Test
    void withoutADiskThereIsAKeyAllTheSame() throws Exception {
        BridgeHarness.installTestModel(dir);
        Files.createDirectories(file()); // a folder: it can be neither read nor written
        ModelIndex index = index();
        index.reload();
        byte[] key = index.serverKey().clone();
        assertFalse(java.util.Arrays.equals(new byte[56], key));
        assertEquals(1, aboutTheKey().size(), log.toString());
        index.reload();
        assertArrayEquals(key, index.serverKey());
        assertTrue(Files.isDirectory(file()));
    }
}
