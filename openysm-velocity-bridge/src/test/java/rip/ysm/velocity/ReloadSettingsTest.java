package rip.ysm.velocity;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code /ysmbridge}: what a reload takes over, and that every command is answered. */
class ReloadSettingsTest {

    @TempDir
    private Path dir;
    private BridgeHarness harness;

    private void start(String config) throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/foxes/two words", "\n");
        BridgeHarness.installTestModel(dir, "custom/foxes/one", "\n\n");
        Files.writeString(dir.resolve("config.properties"), config);
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena", "lobby");
        harness.awaitModels();
    }

    @AfterEach
    void stop() {
        harness.shutdown();
        assertEquals(List.of(), harness.counters.taskErrors);
    }

    private boolean soon(BooleanSupplier reached) throws InterruptedException {
        for (int i = 0; i < 1_000 && !reached.getAsBoolean(); i++) {
            Thread.sleep(5L);
        }
        return reached.getAsBoolean();
    }

    /** The answers of a reload, to its end. */
    private List<String> reload() throws Exception {
        List<String> first = harness.command("reload");
        for (int i = 0; i < 500 && first.stream().anyMatch(line -> line.contains("请等它结束")); i++) { // the first reading of the models is still tidying up
            Thread.sleep(10L);
            first = harness.command("reload");
        }
        List<String> answers = first;
        assertTrue(soon(() -> answers.stream().anyMatch(line -> line.contains("没有任何客户端需要同步") || line.contains("排入同步队列"))), answers.toString());
        return answers;
    }

    @Test
    void whatCanBeTakenOverIsAndTheRestIsNamed() throws Exception {
        start("allow-local-models=false\ndefault-model-id=misc/1_alex\nmodel-transfer-threads=4\nunmanaged-servers=\n");
        List<String> answers = reload();
        assertFalse(answers.stream().anyMatch(line -> line.contains("已生效") || line.contains("重启代理")), answers.toString());
        Files.writeString(dir.resolve("config.properties"), "allow-local-models=true\ndefault-model-id=foxes/one\nreload-ping-watch-seconds=0\n"
                + "model-sync-player-mib-per-second=2\nmodel-transfer-threads=8\nunmanaged-servers=lobby\n");
        answers = reload();
        assertEquals(true, harness.field("allowLocalModels"));
        assertEquals("foxes/one", harness.field("defaultModelId"));
        assertEquals(2L << 20, harness.field("modelSyncPlayerBytesPerSecond"));
        String now = answers.stream().filter(line -> line.contains("已生效")).findFirst().orElse("");
        assertTrue(now.contains("allow-local-models=true") && now.contains("default-model-id=foxes/one") && !now.contains("threads"), answers.toString());
        String later = answers.stream().filter(line -> line.contains("重启代理")).findFirst().orElse("");
        assertTrue(later.contains("model-transfer-threads=8") && later.contains("unmanaged-servers=lobby") && !later.contains("allow-local"), answers.toString());
        assertEquals(4, harness.field("transferThreads"));
        answers = reload(); // still not in force, so it is said again
        assertTrue(answers.stream().anyMatch(line -> line.contains("重启代理")) && answers.stream().noneMatch(line -> line.contains("已生效")), answers.toString());
    }

    @Test
    void aWrongNumberIsSaidToWhoReloads() throws Exception {
        start("");
        Files.writeString(dir.resolve("config.properties"), "companion-wait-millis=abc\n");
        List<String> answers = reload();
        assertTrue(answers.stream().anyMatch(line -> line.contains("companion-wait-millis is \"abc\"")), answers.toString());
        assertEquals(3000L, harness.field("companionWaitMillis"));
    }

    @Test
    void whatIsWrongForTheNextStartAndWhatNobodyReads() throws Exception {
        start("");
        Files.writeString(dir.resolve("config.properties"), "model-transfer-threads=abc\nallow-uploads=true\n");
        List<String> answers = reload();
        assertTrue(answers.stream().anyMatch(line -> line.contains("model-transfer-threads is \"abc\"")), answers.toString());
        assertTrue(answers.stream().anyMatch(line -> line.contains("不认识的设置") && line.contains("allow-uploads")), answers.toString());
        assertTrue(answers.stream().noneMatch(line -> line.contains("已生效") && line.contains("allow-uploads")), answers.toString());
        assertEquals(4, harness.field("transferThreads"));
    }

    /** The warnings with this word, when the reading of the models has come to its end. */
    private List<String> warnings(String word) throws Exception {
        assertTrue(soon(() -> {
            try {
                return !((java.util.concurrent.atomic.AtomicBoolean) harness.field("reloadRunning")).get();
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }), "the reload does not end");
        synchronized (harness.counters) {
            return harness.counters.warnings.stream().filter(line -> line.contains(word)).toList();
        }
    }

    /** What the client was told about uploads when this player came; with "upload" it shows a button. */
    private List<String> toldAboutUploads(int player) {
        BridgeHarness.FakePlayer joined = harness.join(player, "arena");
        harness.advance(5_000L);
        return harness.counters.perPlayer.get(joined.id).stream().filter(r -> r.packetId() == BridgeProtocol.S2C_VERSION_CHECK).map(BridgeHarness.Received::script).distinct().toList();
    }

    /** Nobody here takes an upload: no button, whatever the file says, and one line about it at the start and after each reload. */
    @Test
    void theProxyTakesNoUploads() throws Exception {
        start("allow-upload=true \n");
        assertEquals(List.of("no upload"), toldAboutUploads(1));
        assertEquals(1, warnings("allow-upload 不起作用").size(), harness.counters.warnings.toString());
        Files.writeString(dir.resolve("config.properties"), "allow-upload=true\nallow-local-models=true\n");
        List<String> answers = reload();
        assertTrue(answers.stream().anyMatch(line -> line.contains("已生效") && line.contains("allow-local-models")), answers.toString());
        assertTrue(answers.stream().noneMatch(line -> line.contains("allow-upload")), answers.toString()); // neither in force nor unknown
        assertEquals(2, warnings("allow-upload 不起作用").size(), harness.counters.warnings.toString());
        assertEquals(List.of("no upload"), toldAboutUploads(2));
        Files.writeString(dir.resolve("config.properties"), "allow-upload=false\nallow-local-models=true\n");
        answers = reload();
        assertTrue(answers.stream().noneMatch(line -> line.contains("allow-upload")), answers.toString());
        assertEquals(2, warnings("allow-upload").size(), harness.counters.warnings.toString());
    }

    @Test
    void aNewFileSaysThatTheProxyTakesNoUploads() throws Exception {
        harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "arena");
        List<String> lines = Files.readAllLines(dir.resolve("config.properties"));
        assertTrue(lines.contains("allow-upload=false"), lines.toString());
        assertTrue(lines.stream().anyMatch(line -> line.startsWith("#") && line.contains("allow-upload does nothing here")), lines.toString());
        assertEquals(List.of(), warnings("config.properties"));
    }

    @Test
    void aDefaultModelThatIsNotThere() throws Exception {
        start("default-model-id=no/such_model\n");
        assertEquals(1, warnings("default-").size(), harness.counters.warnings.toString());
        String line = warnings("default-").get(0);
        assertTrue(line.contains("default-model-id=no/such_model") && line.contains("服务器没有这个模型") && line.contains("原版皮肤"), line);
        reload();
        assertEquals(2, warnings("default-").size(), harness.counters.warnings.toString());
        for (String good : List.of("default-model-id=foxes/two words\n", "default-model-id=foxes/one\ndefault-texture-id=gsl\n", "default-model-id=default\ndefault-texture-id=x\n", "default-model-id=\n", "")) {
            Files.writeString(dir.resolve("config.properties"), good);
            reload();
            assertEquals(2, warnings("default-").size(), good + harness.counters.warnings);
        }
    }

    @Test
    void aDefaultModelWithAFileThatIsBroken() throws Exception {
        BridgeHarness.installTestModel(dir, "custom/foxes/broken", "");
        Files.writeString(dir.resolve("config/yes_steve_model/custom/foxes/broken/ysm.json"), "{");
        start("default-model-id=foxes/broken\n");
        assertEquals(1, warnings("default-model-id=foxes/broken").size(), harness.counters.warnings.toString());
        assertTrue(warnings("default-model-id=foxes/broken").get(0).contains("文件现在不能用"), harness.counters.warnings.toString());
    }

    @Test
    void aDefaultTextureThatTheModelDoesNotHave() throws Exception {
        start("default-model-id=foxes/one\ndefault-texture-id=red\n");
        List<String> lines = warnings("default-");
        assertEquals(1, lines.size(), harness.counters.warnings.toString());
        assertTrue(lines.get(0).contains("default-texture-id=red") && lines.get(0).contains("foxes/one"), lines.toString());
    }

    @Test
    void aFileThatIsGoneChangesNothing() throws Exception {
        start("allow-local-models=true\n");
        Files.delete(dir.resolve("config.properties"));
        assertTrue(reload().stream().anyMatch(line -> line.contains("不见了")));
        assertEquals(true, harness.field("allowLocalModels"));
        assertFalse(Files.exists(dir.resolve("config.properties")));
    }

    @Test
    void aWordThatIsNoneReloadsNothing() throws Exception {
        start("");
        List<String> answers = harness.command("reload xyz");
        assertEquals(1, answers.size(), answers.toString());
        assertTrue(answers.get(0).contains("「xyz」") && answers.get(0).contains("没有重载"), answers.get(0));
    }

    @Test
    void aCleaningThatFailsIsAnswered() throws Exception {
        start("");
        var field = harness.bridge.getClass().getDeclaredField("modelIndex");
        field.setAccessible(true);
        Object index = field.get(harness.bridge);
        field.set(harness.bridge, null);
        List<String> answers = harness.command("cleancache");
        assertTrue(soon(() -> answers.stream().anyMatch(line -> line.contains("失败"))), answers.toString());
        field.set(harness.bridge, index);
    }

    @Test
    void aForceThatNobodySees() throws Exception {
        start("unmanaged-servers=lobby\n");
        BridgeHarness.FakePlayer there = harness.join(1, "lobby");
        BridgeHarness.FakePlayer here = harness.join(2, "arena");
        harness.advance(10_000L);
        assertTrue(harness.command("force " + there.name + " foxes/one").get(0).contains("没有人看得到"));
        assertFalse(harness.command("force " + here.name + " foxes/one").get(0).contains("看得到"));
    }

    @Test
    void theTabKey() throws Exception {
        start("");
        harness.join(1, "arena");
        harness.join(2, "arena");
        harness.advance(10_000L);
        assertEquals(List.of("cleancache", "clear", "force", "reload", "status"), harness.tab(""));
        assertEquals(List.of("cleancache", "clear"), harness.tab("cl"));
        assertEquals(List.of("force"), harness.tab("reload "));
        assertEquals(List.of("Player1", "Player2"), harness.tab("force pl"));
        assertEquals(List.of("foxes/one", "foxes/two words"), harness.tab("force Player1 fox"));
        assertEquals(List.of("words"), harness.tab("force Player1 foxes/two w"));
        assertEquals(List.of("gsl"), harness.tab("force Player1 foxes/two words "));
        assertEquals(List.of(), harness.tab("clear "));
        harness.command("force Player1 foxes/one");
        harness.advance(1_000L);
        assertEquals(List.of("Player1"), harness.tab("clear "));
        harness.commandAllowed = false;
        assertEquals(List.of(), harness.tab(""));
        assertEquals(List.of(), harness.tab("force "));
    }
}
