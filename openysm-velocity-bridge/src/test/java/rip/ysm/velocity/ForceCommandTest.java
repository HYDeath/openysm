package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /ysmbridge force}: a name with a mistake must not put a player on a model that nobody has. */
class ForceCommandTest {

    @TempDir
    private Path dir;
    private BridgeHarness harness;
    private BridgeHarness.FakePlayer a;
    private String own;

    private void start(String config) throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/foxes/one", "\n");
        BridgeHarness.installTestModel(dir, "custom/foxes/two words", "\n\n");
        Path two = dir.resolve("config/yes_steve_model/custom/foxes/one");
        Files.copy(two.resolve("textures/gsl.png"), two.resolve("textures/red.png"));
        Files.copy(two.resolve("textures/gsl.png"), two.resolve("textures/blue.png"));
        String json = Files.readString(two.resolve("ysm.json"));
        Files.writeString(two.resolve("ysm.json"), json.replace("[\"textures/gsl.png\"]", "[\"textures/gsl.png\", \"textures/red.png\", \"textures/blue.png\"]")
                .replace("\"free\": true", "\"free\": true, \"default_texture\": \"red\""));
        Path broken = dir.resolve("config/yes_steve_model/custom/foxes/broken");
        Files.createDirectories(broken);
        Files.writeString(broken.resolve("ysm.json"), "{\"spec\":");
        Files.writeString(dir.resolve("config.properties"), config);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena", "lobby");
        harness.awaitModels();
        a = harness.join(0, "arena");
        harness.join(1, "arena");
        harness.advance(20_000L);
        own = worn();
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private Map<?, ?> map(String name) throws ReflectiveOperationException {
        Field field = harness.bridge.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return (Map<?, ?>) field.get(harness.bridge);
    }

    /** MODEL@TEXTURE as the plugin tells everybody. */
    private String worn() throws ReflectiveOperationException {
        Object state = map("playerModels").get(a.id);
        StringBuilder text = new StringBuilder();
        for (String name : new String[]{"modelId", "textureId"}) {
            Field field = state.getClass().getDeclaredField(name);
            field.setAccessible(true);
            text.append(text.isEmpty() ? "" : "@").append(field.get(state));
        }
        return text.toString();
    }

    private String force(String words) {
        List<String> answers = harness.command("force " + a.name + " " + words);
        harness.advance(1_000L);
        assertEquals(1, answers.size(), answers.toString());
        return answers.get(0);
    }

    private void assertNothingIsForced() throws ReflectiveOperationException {
        assertEquals(own, worn());
        assertFalse(map("savedBeforeForce").containsKey(a.id));
    }

    @Test
    void aModelThatIsNotThere() throws Exception {
        start("");
        String answer = force("foxes/onne");
        assertNothingIsForced();
        assertTrue(answer.contains("「foxes/onne」") && answer.contains("没有强制") && answer.contains("foxes/one"), answer);
        assertFalse(force("something/quite/different skin").contains("相近"));
        assertNothingIsForced();
        assertTrue(force("foxes/broken").contains("现在不能用"));
        assertNothingIsForced();
    }

    /** Two folders may have a model of the same name, and one of the two may be broken. */
    @Test
    void ofTwoWithTheSameNameTheGoodOneCounts() throws Exception {
        BridgeHarness.installTestModel(dir, "auth/foxes/broken", "\n\n\n");
        start("");
        force("foxes/broken");
        assertEquals("foxes/broken@gsl", worn());
    }

    @Test
    void aTextureThatTheModelDoesNotHave() throws Exception {
        start("");
        String answer = force("foxes/one green");
        assertNothingIsForced();
        assertTrue(answer.contains("「green」") && answer.contains("red、gsl、blue"), answer);
    }

    @Test
    void withoutATextureTheDefaultOneIsNamed() throws Exception {
        start("");
        String answer = force("foxes/one");
        assertEquals("foxes/one@red", worn());
        assertTrue(answer.contains("foxes/one / red") && answer.contains("默认贴图"), answer);
        assertEquals("已强制 " + a.name + " → foxes/one / blue", force("foxes/one blue"));
        assertEquals("foxes/one@blue", worn());
    }

    @Test
    void aNameWithASpace() throws Exception {
        start("");
        force("foxes/two words");
        assertEquals("foxes/two words@gsl", worn());
        force("foxes/two words gsl");
        assertEquals("foxes/two words@gsl", worn());
    }

    @Test
    void whereLocalModelsAreAllowedItIsForcedAndSaid() throws Exception {
        start("allow-local-models=true\n");
        String answer = force("my/own skin");
        assertEquals("my/own@skin", worn());
        assertTrue(answer.contains("服务器没有这个模型"), answer);
        assertTrue(force("foxes/broken").contains("现在不能用"));
    }

    /** A match is not looked over: what it asks for happens as before, and the log says once that the model is not there. */
    @Test
    void theMatchPluginForcesWhatItWants() throws Exception {
        start("");
        BridgeHarness.FakeServer arena = harness.servers.get("arena");
        for (int i = 0; i < 3; i++) {
            harness.companionSays(arena, a, BridgeHarness.force(a, "team/none", "t"));
            harness.advance(1_000L);
            assertEquals("team/none@t", worn());
            harness.companionSays(arena, a, BridgeHarness.clearForce(a));
            harness.advance(1_000L);
            assertEquals(own, worn());
        }
        harness.companionSays(arena, a, BridgeHarness.force(a, "foxes/one", ""));
        harness.advance(1_000L);
        assertEquals("foxes/one@", worn());
        List<String> lines = harness.counters.warnings.stream().filter(line -> line.contains("forces the model")).toList();
        assertEquals(1, lines.size(), lines.toString());
        assertTrue(lines.get(0).contains("team/none"), lines.get(0));
    }

    @Test
    void similarNames() throws Exception {
        start("");
        List<String> ids = List.of("wine_fox/07_jk", "wine_fox/06_hanfu", "misc/3_default_boy", "misc/4_default_controllers", "战双/露西亚", "a");
        assertEquals(List.of("wine_fox/07_jk"), ForceChoice.similar(ids, "wine_fox/jk"));
        assertEquals(List.of("wine_fox/07_jk"), ForceChoice.similar(ids, "WINE_FOX/07_JK"));
        assertEquals(List.of("wine_fox/06_hanfu"), ForceChoice.similar(ids, "wine_fox/06_hanfo"));
        assertEquals(List.of("misc/3_default_boy", "misc/4_default_controllers"), ForceChoice.similar(ids, "default"));
        assertEquals(List.of("战双/露西亚"), ForceChoice.similar(ids, "露西亚"));
        assertEquals(List.of(), ForceChoice.similar(ids, "wine_fox/zzzzzzzz"));
        assertEquals(List.of(), ForceChoice.similar(ids, "x".repeat(5_000)));
    }
}
