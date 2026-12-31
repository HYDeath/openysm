package rip.ysm.folia;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A number in config.yml that is none: the default counts, the log names it, and the other settings are as they stand there. */
class SettingsTest {

    /** The setting, its field, its default and the number that the test gives to the others. */
    private static final Map<String, Object[]> NUMBERS = Map.of(
            "max-bytes", new Object[]{"maxBytes", 16 << 20, 50_000},
            "max-pending-per-player", new Object[]{"maxPendingPerPlayer", 3, 7},
            "max-private-per-player", new Object[]{"maxPrivatePerPlayer", 5, 8},
            "max-concurrent", new Object[]{"maxConcurrent", 3, 9},
            "chunk-size", new Object[]{"chunkSize", 30_000, 5_000},
            "chunks-per-tick", new Object[]{"chunksPerTick", 2, 4});

    @TempDir
    private Path dir;

    private static Object get(Object from, String name) throws Exception {
        var field = from.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(from);
    }

    private static List<String> named(PluginHarness harness) {
        return harness.log.stream().filter(line -> line.contains("The setting ")).toList();
    }

    @Test
    void aWrongNumberCostsOnlyItselfAndIsNamed() throws Exception {
        int run = 0;
        for (String key : NUMBERS.keySet()) {
            for (String wrong : new String[]{"abc", "-5", "\"\"", "1,5"}) {
                List<String> lines = new ArrayList<>(List.of("allow-upload: true", "allow-local-models: true", "default-model-id: foxes/two", "player-state-interval-ticks: 20", "upload:"));
                NUMBERS.forEach((other, number) -> lines.add("  " + other + ": " + (other.equals(key) ? wrong : number[2])));
                Path data = Files.createDirectory(dir.resolve("run" + run++));
                try (PluginHarness harness = new PluginHarness(data, String.join("\n", lines) + "\n")) {
                    Object uploads = harness.field("uploads");
                    for (Map.Entry<String, Object[]> number : NUMBERS.entrySet()) {
                        assertEquals(number.getValue()[number.getKey().equals(key) ? 1 : 2], get(uploads, (String) number.getValue()[0]), key + ": " + wrong + ", " + number.getKey());
                    }
                    assertEquals(20L, harness.field("playerStateIntervalTicks"));
                    assertEquals("foxes/two", harness.field("defaultModelId"));
                    assertEquals(1, named(harness).size(), key + ": " + wrong + " " + harness.log);
                    assertTrue(named(harness).get(0).contains("upload." + key), named(harness).get(0));
                }
            }
        }
    }

    @Test
    void aNumberThatIsTooLargeOrInQuotes() throws Exception {
        try (PluginHarness harness = new PluginHarness(dir, "player-state-interval-ticks: abc\nupload:\n  max-bytes: 4294967296\n  chunk-size: \"5000\"\n  max-concurrent: 0\n")) {
            Object uploads = harness.field("uploads");
            assertEquals(64 << 20, get(uploads, "maxBytes"));
            assertEquals(5_000, get(uploads, "chunkSize"));
            assertEquals(1, get(uploads, "maxConcurrent"));
            assertEquals(10L, harness.field("playerStateIntervalTicks"));
            assertEquals(3, named(harness).size(), harness.log.toString());
        }
    }

    @Test
    void aGoodFileSaysNothing() throws Exception {
        try (PluginHarness harness = new PluginHarness(dir, Files.readString(Path.of("src/main/resources/config.yml")))) {
            assertEquals(List.of(), named(harness));
        }
    }
}
