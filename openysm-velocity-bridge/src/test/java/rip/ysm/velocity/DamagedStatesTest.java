package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.helpers.NOPLogger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** P11: a damaged file must not cost everybody their model with the next save. */
class DamagedStatesTest {

    private static final int PLAYERS = 20;
    @TempDir
    private Path dir;

    private PlayerStateStore store() {
        PlayerStateStore store = new PlayerStateStore(dir.resolve("player-states.properties"), NOPLogger.NOP_LOGGER, 3_600_000L);
        store.load();
        return store;
    }

    private byte[] written() throws IOException {
        try (PlayerStateStore store = store()) {
            for (int i = 0; i < PLAYERS; i++) {
                PersistedState state = new PersistedState();
                state.modelId = "游戏/模型" + i;
                state.textureId = "t";
                state.addExpression("v.a=1");
                store.states().put(new UUID(0L, i), state);
            }
            store.markDirty();
        }
        return Files.readAllBytes(dir.resolve("player-states.properties"));
    }

    private List<Path> copies() throws IOException {
        try (var files = Files.list(dir)) {
            return files.filter(file -> file.getFileName().toString().contains(".damaged-")).toList();
        }
    }

    private void assertNothingIsLost(byte[] damaged, int readable) throws IOException {
        Files.write(dir.resolve("player-states.properties"), damaged);
        try (PlayerStateStore store = store()) {
            assertEquals(readable, store.states().size());
            store.markDirty();
        }
        assertEquals(1, copies().size());
        assertArrayEquals(damaged, Files.readAllBytes(copies().get(0)));
        try (PlayerStateStore again = store()) {
            assertEquals(readable, again.states().size());
        }
        assertEquals(1, copies().size(), "the new file is good");
    }

    @Test
    void aBrokenEscapeInOneRow() throws IOException {
        String text = new String(written(), StandardCharsets.UTF_8);
        int row = text.indexOf("模型7\\t");
        assertNothingIsLost((text.substring(0, row) + "\\uZZZZ" + text.substring(row)).getBytes(StandardCharsets.UTF_8), PLAYERS - 1);
    }

    @Test
    void bytesThatAreNoText() throws IOException {
        byte[] bytes = written();
        int middle = bytes.length / 2;
        bytes[middle] = (byte) 0xFF;
        bytes[middle + 1] = (byte) 0xC3;
        Files.write(dir.resolve("player-states.properties"), bytes);
        try (PlayerStateStore store = store()) {
            assertEquals(true, store.states().size() >= PLAYERS - 2, store.states().size() + " left");
        }
        assertEquals(1, copies().size());
        assertArrayEquals(bytes, Files.readAllBytes(copies().get(0)));
    }

    @Test
    void aGoodFileIsNotCopied() throws IOException {
        written();
        try (PlayerStateStore store = store()) {
            assertNotNull(store.states().get(new UUID(0L, 3)));
            store.markDirty();
        }
        assertEquals(List.of(), copies());
    }
}
