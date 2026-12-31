package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** One bad file in the folders costs only itself: the other models are offered, and the log names the file and the reason once. */
@Timeout(value = 25, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BadModelFilesTest {

    private PluginHarness harness;
    @TempDir
    private Path dir;

    @AfterEach
    void stop() throws Exception {
        if (harness != null) {
            harness.close();
        }
    }

    private void assertOnlyThisOneIsLeftOut(byte[] bad, String reason) throws Exception {
        harness = new PluginHarness(dir, "");
        harness.installModel("built/misc/1_alex", "");
        harness.installModel("custom/a", "\n");
        harness.installModel("custom/z", "\n\n");
        Files.write(harness.root.resolve("custom/evil.ysm"), bad);
        try {
            harness.loadModels();
            harness.loadModels();
        } catch (Throwable e) {
            harness.log.add("the reload died: " + e);
        }
        List<?> models = (List<?>) harness.field("serverModels");
        assertEquals(3, models.size(), harness.log.toString());
        for (String good : List.of("misc/1_alex", "a", "z")) {
            assertTrue(models.stream().anyMatch(model -> model.toString().contains("modelId=" + good + ",")), models.toString());
        }
        List<String> lines = harness.log.stream().filter(line -> line.startsWith("WARNING") && line.contains("evil.ysm")).toList();
        assertEquals(1, lines.size(), harness.log.toString());
        assertTrue(lines.get(0).contains(reason), lines.toString());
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
    void onePictureUsedVeryOften() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.oneAvatarForMany(1_900), "used so often");
    }

    @Test
    void bonesInALoop() throws Exception {
        assertOnlyThisOneIsLeftOut(BadModels.boneLoop(), "above itself");
    }

    private Path newModel() throws Exception {
        harness = new PluginHarness(dir, "");
        harness.installModel("custom/cart", "");
        return harness.root.resolve("custom/cart");
    }

    private void reload() throws Exception {
        harness.loadModels();
    }

    private List<String> log() {
        return harness.log;
    }

    /** What clients are told about the model, with its hashes; empty when it is not offered. */
    private String loaded() throws Exception {
        return ((List<?>) harness.field("serverModels")).stream().map(Object::toString).collect(java.util.stream.Collectors.joining());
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

    /** What clients compare their download with has to be made of the same files as the download. */
    @Test
    void theSumAfterARestartIsThatOfTheFiles() throws Exception {
        Path place = Files.write(modelWith("metadata", AUTHOR).resolve("avatar.png"), BadModels.png(16, 16));
        Files.setLastModifiedTime(place, java.nio.file.attribute.FileTime.fromMillis(1_700_000_000_000L));
        assertSumOfANewStart();
        Path away = movedAway(place);
        assertSumOfANewStart();
        putBack(away, place);
        assertSumOfANewStart();
    }

    private void assertSumOfANewStart() throws Exception {
        byte[] key = new byte[56];
        ModelLibrary library = new ModelLibrary(harness.root, java.util.logging.Logger.getAnonymousLogger(), name -> false);
        List<ModelLibrary.Model> models = library.reload(key);
        assertEquals(1, models.size());
        ModelLibrary.Model model = models.get(0);
        byte[] file = Files.readAllBytes(library.cacheFolder().resolve(model.cacheName()));
        org.junit.jupiter.api.Assertions.assertArrayEquals(rip.ysm.library.ModelFiles.openCache(file, key, model.hash1(), model.hash2(),
                com.elfmcys.yesstevemodel.resource.ModelLimits.Limits.OWN).sum(), model.sum());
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
