package rip.ysm.folia;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The key file of the cache, see the test of the same name of the proxy plugin. */
class ServerKeyTest {

    @TempDir
    private Path dir;

    private static byte[] key(PluginHarness harness) throws Exception {
        return ((byte[]) harness.field("serverKey")).clone();
    }

    private static List<String> aboutTheKey(PluginHarness harness) {
        return harness.log.stream().filter(line -> line.toLowerCase().contains(" key")).toList();
    }

    @Test
    void aDamagedFileIsKeptAndTheKeyInUseStays() throws Exception {
        try (PluginHarness harness = new PluginHarness(dir, "")) {
            harness.installModel("built/misc/1_alex", "");
            Path file = harness.root.resolve("cache/server_index");
            Files.createDirectories(file.getParent());
            Files.writeString(file, "{\"server_key\": \"AAAA");
            harness.loadModels();
            byte[] key = key(harness);
            assertFalse(Arrays.equals(new byte[56], key));
            try (Stream<Path> files = Files.list(file.getParent())) {
                assertEquals(1, files.filter(kept -> kept.getFileName().toString().startsWith("server_index.damaged-")).count());
            }
            assertEquals(1, aboutTheKey(harness).size(), harness.log.toString());
            Files.writeString(file, "{}");
            harness.loadModels();
            assertArrayEquals(key, key(harness));
        }
    }

    @Test
    void withoutADiskThereIsAKeyAllTheSame() throws Exception {
        try (PluginHarness harness = new PluginHarness(dir, "")) {
            harness.installModel("built/misc/1_alex", "");
            Files.createDirectories(harness.root.resolve("cache/server_index"));
            harness.loadModels();
            byte[] key = key(harness);
            assertFalse(Arrays.equals(new byte[56], key));
            harness.loadModels();
            assertArrayEquals(key, key(harness));
            assertTrue(aboutTheKey(harness).size() >= 1, harness.log.toString());
        }
    }
}
