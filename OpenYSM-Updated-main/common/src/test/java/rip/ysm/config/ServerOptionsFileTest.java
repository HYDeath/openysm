package rip.ysm.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerOptionsFileTest {

    @TempDir
    Path folder;

    private final List<String> told = new ArrayList<>();
    private Consumer<String> before;

    @BeforeEach
    void listen() {
        before = YsmConfigSpec.report;
        YsmConfigSpec.report = told::add;
    }

    @AfterEach
    void stopListening() {
        YsmConfigSpec.report = before;
    }

    @Test
    void theFirstStartWritesTheDefaultsWithALineAboutEach() throws IOException {
        YsmConfigSpec.Builder builder = new YsmConfigSpec.Builder();
        builder.comment("May players change their model");
        YsmConfigSpec.BooleanValue change = builder.define("TestCanSwitch", true);
        builder.push("part");
        builder.comment("How much").comment("in Mbps");
        YsmConfigSpec.IntValue rate = builder.defineInRange("TestRate", 5, 1, 999);
        YsmConfigSpec.IntValue bare = builder.defineInRange("TestBare", 1, 0, 2);
        Path file = folder.resolve("config/options.properties");

        YsmConfigSpec.writeOnce(file, change, rate, bare);

        String text = Files.readString(file);
        assertTrue(text.contains("# May players change their model\nTestCanSwitch=true\n"), text);
        assertTrue(text.contains("# How much\n# in Mbps\npart.TestRate=5\n"), text);
        assertTrue(text.contains("\n\npart.TestBare=1\n"), "the lines about an option do not go on to the next: " + text);
        Properties read = new Properties();
        try (Reader in = Files.newBufferedReader(file)) {
            read.load(in);
        }
        assertEquals("5", read.getProperty("part.TestRate"));
        assertEquals(3, read.size());
    }

    @Test
    void aFileThatIsThereStaysAsItIs() throws IOException {
        Path file = folder.resolve("options.properties");
        Files.writeString(file, "TestCanSwitch=false\n");
        YsmConfigSpec.writeOnce(file, new YsmConfigSpec.Builder().define("TestCanSwitch", true));
        assertEquals("TestCanSwitch=false\n", Files.readString(file));
        assertFalse(Files.exists(folder.resolve("config")));
    }

    @Test
    void aNumberOutsideItsRangeIsBroughtBackAndTold() {
        assertEquals(9, new YsmConfigSpec.IntValue("TestTooLarge", 50, 1, 9).get());
        assertEquals(0.5, new YsmConfigSpec.DoubleValue("TestTooSmall", 0.1, 0.5, 9).get());
        assertEquals(5, new YsmConfigSpec.IntValue("TestInside", 5, 1, 9).get());
        assertEquals(2, told.size(), told::toString);
        assertTrue(told.get(0).contains("TestTooLarge") && told.get(0).contains("\"50\"") && told.get(0).contains("9 is used"), told.get(0));
    }

    @Test
    void onlyTrueAndFalseCountForASwitch() {
        assertFalse(YsmConfigSpec.read("CanSwitchModel", " False ", true));
        assertTrue(YsmConfigSpec.read("CanSwitchModel", "TRUE", false));
        assertEquals(List.of(), told);
        for (String wrong : List.of("ture", "", "yes", "1")) {
            assertTrue(YsmConfigSpec.read("CanSwitchModel", wrong, true), wrong);
            assertFalse(YsmConfigSpec.read("LowBandwidthUsage", wrong, false), wrong);
        }
        assertEquals(8, told.size(), told::toString);
        assertTrue(told.get(0).contains("CanSwitchModel") && told.get(0).contains("\"ture\"") && told.get(0).contains("true is used"), told.get(0));
    }

    @Test
    void whatIsNoNumberAndNoNameKeepsTheDefault() {
        assertEquals(5, YsmConfigSpec.read("BandwidthLimit", "5 Mbps", 5));
        assertEquals(0.5, YsmConfigSpec.read("Volume", "NaN", 0.5));
        assertEquals(Thread.State.NEW, YsmConfigSpec.read("Mode", "nothing", Thread.State.NEW));
        assertEquals(3, told.size(), told::toString);
        assertEquals(12, YsmConfigSpec.read("BandwidthLimit", "12 ", 5));
        assertEquals(Thread.State.BLOCKED, YsmConfigSpec.read("Mode", "blocked", Thread.State.NEW));
        assertEquals(3, told.size(), told::toString);
    }

    @Test
    void aListCanBeWrittenBothWays() {
        List<String> none = List.of();
        List<String> wanted = List.of("default", "misc/3_default_boy", "狐狸 婚纱");
        assertEquals(wanted, YsmConfigSpec.read("Models", "default, misc/3_default_boy,狐狸 婚纱", none));
        assertEquals(wanted, YsmConfigSpec.read("Models", "[\"default\", \"misc/3_default_boy\", \"狐狸 婚纱\"]", none));
        assertEquals(wanted, YsmConfigSpec.read("Models", "['default','misc/3_default_boy' , '狐狸 婚纱',]", none));
        assertEquals(wanted, YsmConfigSpec.read("Models", "[default, misc/3_default_boy, 狐狸 婚纱]", none));
        assertEquals(List.of("a,b", "it's"), YsmConfigSpec.read("Models", "\"a,b\", it's", none));
        for (String empty : List.of("", "[]", "[ ]", " , ,", "[\"\"]")) {
            assertEquals(none, YsmConfigSpec.read("Models", empty, List.of("x")), empty);
        }
        assertEquals(List.of(), told);
    }

    @Test
    void aListThatBecameEmptyLeavesTheFile() {
        Properties values = new Properties();
        YsmConfigSpec.put(values, "Models", List.of("default", "a,b"));
        assertEquals(List.of("default", "a,b"), YsmConfigSpec.read("Models", values.getProperty("Models"), List.<String>of()));
        YsmConfigSpec.put(values, "Models", List.of());
        assertFalse(values.containsKey("Models"));
        YsmConfigSpec.put(values, "Switch", false);
        assertEquals("false", values.getProperty("Switch"));
    }
}
