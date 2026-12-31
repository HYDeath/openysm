package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One bad file in the folders costs only itself: the other models are offered, and the log names the file and the reason once. */
@Timeout(value = 25, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BadModelFilesTest {

    @TempDir
    private Path dir;
    private final List<String> log = new java.util.concurrent.CopyOnWriteArrayList<>();

    private void assertOnlyThisOneIsLeftOut(byte[] bad, String reason) throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        BridgeHarness.installTestModel(dir, "custom/z", "\n\n");
        Path root = dir.resolve("config/yes_steve_model");
        Files.write(root.resolve("custom/evil.ysm"), bad);
        ModelIndex index = new ModelIndex(logger(), root);
        index.reload();
        index.reload();
        assertEquals(List.of("a", "misc/1_alex", "z"), index.serverModels().stream().map(ModelIndex.ServerModelEntry::modelId).sorted().toList(), log.toString());
        List<String> lines = log.stream().filter(line -> line.startsWith("WARNING") && line.contains("evil.ysm")).toList();
        assertEquals(1, lines.size(), log.toString());
        assertTrue(lines.get(0).contains(reason), lines.toString());
    }

    private Logger logger() {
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
        return logger;
    }

    @Test
    void aFileThatWantsADictionary() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.wantsDictionary(), "dictionary");
    }

    @Test
    void aFileThatClaimsTwoGigabytes() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.claimsTwoGigabytes(), "2000000000 bytes");
    }

    @Test
    void aFileThatUnpacksToALot() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.bomb(600), "bytes unpacked");
    }

    @Test
    void oneLargePictureForThousandsOfAuthors() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.largeAvatarForMany(7_645), "pixels together");
    }

    @Test
    void onePictureUsedVeryOften() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.oneAvatarForMany(1_900), "used so often");
    }

    @Test
    void tooManyBones() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.bones(4_100, false), "bones, at most");
    }

    @Test
    void bonesTooDeep() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.bones(600, true), "levels deep");
    }

    @Test
    void bonesInALoop() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.boneLoop(), "above itself");
    }

    @Test
    void aPictureThatIsTooLarge() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.picture(BadModels.png(8_193, 16)), "8193");
    }

    @Test
    void aPictureOfAnUnknownKind() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.picture("GIF89a\u0010\0\u0010\0".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1)), "image format");
    }

    @Test
    void listsInLists() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.deepJson(200_000), "levels");
    }

    @Test
    void aWebpThatLeadsBackToItsBeginning() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.picture(BadModels.endlessWebp()), "damaged");
    }

    @Test
    void aJpegThatDrawsItsPictureTooOften() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.picture(BadModels.jpegDrawnOften(3_000)), "damaged");
    }

    /** The reader takes ; for a comma, and what looks like a quotation mark may be in a comment. */
    @Test
    void valuesThatDoNotLookLikeValues() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.json("//\"\n[" + "1;".repeat(12_100_000) + "1]"), "values in its JSON files");
    }

    @Test
    void theReasonStaysShort() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.json("[" + "'§4\\n',".repeat(50_000) + "1]"), "no object");
        assertTrue(log.stream().allMatch(line -> line.length() < 700), log.toString().substring(0, 500));
    }

    private ModelIndex index;

    private Path newModel() throws Exception {
        BridgeHarness.installTestModel(dir, "custom/cart", "");
        index = new ModelIndex(logger(), dir.resolve("config/yes_steve_model"));
        return dir.resolve("config/yes_steve_model/custom/cart");
    }

    private void reload() {
        index.reload();
    }

    private List<String> log() {
        return log;
    }

    /** What clients are told about the model, with its hashes; empty when it is not offered. */
    private String loaded() {
        return index.serverModels().stream().map(Object::toString).collect(java.util.stream.Collectors.joining());
    }

    // On 2026-12-31 a clean-up moved pictures out of model folders and left links. Six good models were left out, and all that the
    // log said was "java.util.NoSuchElementException".

    /** The model of the tests with something more in its ysm.json. */
    private Path modelWith(String part, String more) throws Exception {
        Path model = newModel();
        Path json = model.resolve("ysm.json");
        com.google.gson.JsonObject all = com.google.gson.JsonParser.parseString(Files.readString(json)).getAsJsonObject();
        all.getAsJsonObject(part).add(more.substring(0, more.indexOf('=')), com.google.gson.JsonParser.parseString(more.substring(more.indexOf('=') + 1)));
        Files.writeString(json, all.toString());
        return model;
    }

    private static final String CART = "vehicles=[{\"match\": [\"minecraft:minecart\"], \"model\": \"models/arm.json\", \"texture\": \"textures/cart.png\"}]";
    private static final String TRIDENT = "projectiles=[{\"match\": [\"minecraft:trident\"], \"model\": \"models/arm.json\", \"texture\": \"textures/cart.png\"}]";
    private static final String AUTHOR = "authors=[{\"name\": \"Ann\", \"avatar\": \"avatar.png\"}]";

    /** A picture as the clean-up left it: older than the newest file of the model, so the folder has the same time and size with and without it. */
    private Path movedAway(Path place) throws Exception {
        Path away = dir.resolve("away.png");
        if (Files.exists(place)) {
            Files.move(place, away);
        } else {
            Files.write(away, BadModels.png(16, 16));
        }
        Files.setLastModifiedTime(away, java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L));
        Files.createSymbolicLink(place, away);
        return away;
    }

    private static void putBack(Path away, Path place) throws Exception {
        Files.delete(place);
        Files.copy(away, place, java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
    }

    private List<String> warnings() {
        return log().stream().filter(line -> line.startsWith("WARNING") && line.contains("custom/cart")).toList();
    }

    private void assertWarned(int times, String... words) {
        assertEquals(times, warnings().size(), log().toString());
        for (String word : words) {
            assertTrue(warnings().get(times - 1).contains(word), warnings().toString());
        }
        assertTrue(warnings().stream().noneMatch(line -> line.contains("Exception")), warnings().toString());
    }

    @Test
    void aVehicleWithoutTexture() throws Exception {
        Path model = modelWith("files", CART);
        reload();
        assertEquals("", loaded());
        assertWarned(1, "the vehicle \"minecraft:minecart\" has no texture");
        reload();
        assertWarned(1); // nothing changed, so it is not read again
        Files.write(model.resolve("textures/cart.png"), BadModels.png(16, 16));
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
    }

    @Test
    void aProjectileWithoutTexture() throws Exception {
        modelWith("files", TRIDENT);
        reload();
        assertEquals("", loaded());
        assertWarned(1, "the projectile \"minecraft:trident\" has no texture");
    }

    @Test
    void aTextureBehindALinkAndBackAgain() throws Exception {
        Path place = modelWith("files", CART).resolve("textures/cart.png");
        Path away = movedAway(place);
        reload();
        assertEquals("", loaded(), "a file outside of the folder was read");
        assertWarned(1, "the vehicle \"minecraft:minecart\" has no texture", "\"textures/cart.png\" is a link that leads out of the model's folder");
        reload();
        assertWarned(2);
        putBack(away, place);
        reload();
        assertTrue(!loaded().isEmpty(), "the repaired folder counts as unchanged: " + log());
        assertWarned(2);
    }

    @Test
    void aVehicleModelBehindALinkAndBackAgain() throws Exception {
        Path model = modelWith("files", CART.replace("models/arm.json", "models/cart.json").replace("textures/cart.png", "textures/gsl.png"));
        Path place = Files.copy(model.resolve("models/arm.json"), model.resolve("models/cart.json"));
        Path away = movedAway(place);
        reload();
        assertEquals("", loaded(), "a file outside of the folder was read");
        assertWarned(1, "the vehicle \"minecraft:minecart\" has no model", "\"models/cart.json\" is a link that leads out of the model's folder");
        putBack(away, place);
        reload();
        assertTrue(!loaded().isEmpty(), "the repaired folder counts as unchanged: " + log());
        assertWarned(1);
    }

    /** Right before and after: a link that stays inside of the folder is as good as the file. */
    @Test
    void aTextureBehindALinkInTheSameFolder() throws Exception {
        Files.createSymbolicLink(modelWith("files", CART).resolve("textures/cart.png"), Path.of("gsl.png"));
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
        assertWarned(0);
    }

    @Test
    void anAvatarBehindALinkCostsOnlyTheAvatar() throws Exception {
        Path place = modelWith("metadata", AUTHOR).resolve("avatar.png");
        Path away = movedAway(place);
        reload();
        String without = loaded();
        assertTrue(!without.isEmpty(), log().toString());
        assertWarned(1, "is used without a part of its files", "\"avatar.png\" is a link that leads out of the model's folder");
        putBack(away, place);
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
        assertNotEquals(without, loaded(), "the avatar is there again, and clients still get the model without it");
        assertWarned(1);
    }

    @Test
    void aBackgroundWithAnotherOneInItsPlace() throws Exception {
        Path model = modelWith("properties", "gui_background=\"ui/bg.png\"");
        Files.createDirectories(model.resolve("ui"));
        movedAway(model.resolve("ui/bg.png"));
        Files.write(Files.createDirectories(model.resolve("background")).resolve("gui_background.png"), BadModels.png(16, 16));
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
        assertWarned(0);
    }

    @Test
    void aFilePutBackWhileTheProxyIsOff() throws Exception {
        Path place = modelWith("metadata", AUTHOR).resolve("avatar.png");
        Path away = movedAway(place);
        reload();
        String without = loaded();
        putBack(away, place);
        index = new ModelIndex(logger(), dir.resolve("config/yes_steve_model"));
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
        assertNotEquals(without, loaded(), "clients still get the model without the avatar");
    }

    @Test
    void theOnlySkinBehindALink() throws Exception {
        Path place = newModel().resolve("textures/gsl.png");
        Path away = movedAway(place);
        reload();
        assertEquals("", loaded(), "a player without a skin");
        assertWarned(1, "the player has no texture", "\"textures/gsl.png\" is a link that leads out of the model's folder");
        putBack(away, place);
        reload();
        assertTrue(!loaded().isEmpty(), log().toString());
    }

    @Test
    void aLinkToNothing() throws Exception {
        Path place = modelWith("files", CART).resolve("textures/cart.png");
        Files.delete(movedAway(place));
        reload();
        assertEquals("", loaded());
        assertWarned(1, "\"textures/cart.png\" is a link to a file that is not there");
    }

    @Test
    void anExceptionWithoutWordsSaysWhereItComesFrom() {
        RuntimeException bare = new java.util.NoSuchElementException();
        bare.setStackTrace(new StackTraceElement[]{new StackTraceElement("java.util.HashMap$HashIterator", "nextNode", "HashMap.java", 1604),
                new StackTraceElement("com.elfmcys.yesstevemodel.resource.YSMBinarySerializer", "serialize", "YSMBinarySerializer.java", 106)});
        assertEquals("java.util.NoSuchElementException at YSMBinarySerializer.java:106", com.elfmcys.yesstevemodel.resource.ModelLimits.reason(bare));
    }
}
