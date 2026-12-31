package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.Logger;
import org.slf4j.helpers.MessageFormatter;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A mistake in one line of config.properties must not switch off the lines after it. */
class SettingsTest {

    /** Every setting that is a number: the field it goes to, its default there, and what the smallest value is there. */
    private static final Map<String, Object[]> NUMBERS = Map.of(
            "model-sync-mib-per-second", new Object[]{"modelSyncBytesPerSecond", 32L << 20, 1L << 20},
            "model-sync-player-mib-per-second", new Object[]{"modelSyncPlayerBytesPerSecond", 8L << 20, 1L << 20},
            "model-transfer-threads", new Object[]{"transferThreads", 4, 1},
            "resync-players-per-second", new Object[]{"resyncPlayersPerSecond", 3.0, 0.2},
            "join-syncs-per-second", new Object[]{"joinSyncsPerSecond", 20.0, 0.5},
            "reload-ping-watch-seconds", new Object[]{"pingWatchSeconds", 60, 0},
            "companion-wait-millis", new Object[]{"companionWaitMillis", 3000L, 0L});

    @TempDir
    private Path dir;
    private final List<String> warnings = new ArrayList<>();

    private OpenYSMVelocityBridge with(String... lines) throws Exception {
        warnings.clear();
        Logger logger = (Logger) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Logger.class}, (proxy, method, args) -> {
            if (method.getName().equals("warn")) {
                Object[] values = args.length == 2 && args[1] instanceof Object[] many ? many : java.util.Arrays.copyOfRange(args, 1, args.length);
                warnings.add(MessageFormatter.arrayFormat((String) args[0], values).getMessage());
            }
            return null;
        });
        Files.writeString(dir.resolve("config.properties"), String.join("\n", lines) + "\n");
        OpenYSMVelocityBridge bridge = new OpenYSMVelocityBridge(null, logger, dir);
        Method read = OpenYSMVelocityBridge.class.getDeclaredMethod("loadConfig");
        read.setAccessible(true);
        read.invoke(bridge);
        return bridge;
    }

    private static Object get(OpenYSMVelocityBridge bridge, String name) throws Exception {
        var field = OpenYSMVelocityBridge.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(bridge);
    }

    @Test
    void aWrongNumberCostsOnlyItselfAndIsNamed() throws Exception {
        for (String key : NUMBERS.keySet()) {
            for (String wrong : new String[]{"abc", "", "1,5", "32 MiB", "-5", "NaN"}) {
                List<String> lines = new ArrayList<>(List.of("allow-local-models=true", "default-model-id=foxes/two", "unmanaged-servers=lobby", "managed-servers=arena"));
                for (String other : NUMBERS.keySet()) {
                    lines.add(other + "=" + (other.equals(key) ? wrong : other.endsWith("per-second") || other.endsWith("threads") ? "7" : "9"));
                }
                OpenYSMVelocityBridge bridge = with(lines.toArray(String[]::new));
                String what = key + "=" + wrong;
                assertEquals(Set.of("lobby"), get(bridge, "unmanagedServers"), what);
                assertEquals(Set.of("arena"), get(bridge, "managedServers"), what);
                assertEquals("foxes/two", get(bridge, "defaultModelId"), what);
                for (String other : NUMBERS.keySet()) {
                    Object[] number = NUMBERS.get(other);
                    double unit = other.contains("mib") ? 1 << 20 : 1;
                    double expected = other.equals(key) ? ((Number) number[1]).doubleValue() : (other.endsWith("per-second") || other.endsWith("threads") ? 7 : 9) * unit;
                    assertEquals(expected, ((Number) get(bridge, (String) number[0])).doubleValue(), what + ": " + other);
                }
                assertEquals(1, warnings.size(), what + ": " + warnings);
                assertTrue(warnings.get(0).contains(key + " is \"" + wrong + "\""), warnings.get(0));
            }
        }
    }

    @Test
    void aNumberThatIsTooSmallOrTooLargeCountsAsTheNearestOne() throws Exception {
        List<String> lines = new ArrayList<>();
        NUMBERS.keySet().forEach(key -> lines.add(key + "=0"));
        OpenYSMVelocityBridge bridge = with(lines.toArray(String[]::new));
        for (Object[] number : NUMBERS.values()) {
            assertEquals(((Number) number[2]).doubleValue(), ((Number) get(bridge, (String) number[0])).doubleValue(), (String) number[0]);
        }
        assertEquals(5, warnings.size(), warnings.toString()); // 0 is allowed for two of them
        bridge = with("model-transfer-threads=100", "reload-ping-watch-seconds=9999999999999", "model-sync-mib-per-second=99999999999999999999");
        assertEquals(16, get(bridge, "transferThreads"));
        assertEquals(600, get(bridge, "pingWatchSeconds"));
        assertTrue((Long) get(bridge, "modelSyncBytesPerSecond") > 1L << 30);
        assertEquals(3, warnings.size(), warnings.toString());
    }

    @Test
    void aSpaceBehindAValueDoesNotCount() throws Exception {
        OpenYSMVelocityBridge bridge = with("allow-local-models=true\t", "default-model-id=foxes/two ", "default-texture-id=red ",
                "model-sync-mib-per-second=16 ", "companion-wait-millis= 500 ");
        assertEquals("foxes/two", get(bridge, "defaultModelId"));
        assertEquals("red", get(bridge, "defaultTextureId"));
        assertEquals(16L << 20, get(bridge, "modelSyncBytesPerSecond"));
        assertEquals(500L, get(bridge, "companionWaitMillis"));
        assertTrue((Boolean) get(bridge, "allowLocalModels"));
        assertEquals(List.of(), warnings);
    }
}
