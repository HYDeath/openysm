package com.elfmcys.yesstevemodel.model;

import com.elfmcys.yesstevemodel.YesSteveModel;
import com.elfmcys.yesstevemodel.model.format.ServerModelData;
import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.Property;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * On 2026-12-31 a clean-up moved pictures out of model folders and left links in their place. Six good models were left out, and all
 * that the log said was "java.util.NoSuchElementException". Here with two of the built-in models, one of them damaged.
 */
class LeftOutModelsTest {

    private static final String DAMAGED = "wine_fox/01_taisho_maid";
    private static final String OTHER = "misc/1_alex";

    @TempDir
    Path dir;
    private Path models;
    private final List<String> log = Collections.synchronizedList(new ArrayList<>());
    private final AbstractAppender appender = new AbstractAppender("left-out-models-test", null, null, true, Property.EMPTY_ARRAY) {
        @Override
        public void append(LogEvent event) {
            if (event.getLevel().isMoreSpecificThan(Level.WARN)) {
                log.add(event.getLevel() + " " + event.getMessage().getFormattedMessage() + (event.getThrown() == null ? "" : " | " + event.getThrown()));
            }
        }
    };

    @BeforeEach
    void twoModels() throws Exception {
        Path base = Path.of(LeftOutModelsTest.class.getResource("/assets/yes_steve_model/builtin/" + DAMAGED + "/ysm.json").toURI()).getParent().getParent().getParent();
        models = dir.resolve("custom");
        for (String name : List.of(DAMAGED, OTHER)) {
            try (Stream<Path> files = Files.walk(base.resolve(name))) {
                for (Path file : (Iterable<Path>) files::iterator) {
                    Path to = models.resolve(name).resolve(base.resolve(name).relativize(file).toString());
                    if (Files.isDirectory(file)) {
                        Files.createDirectories(to);
                    } else {
                        Files.copy(file, to);
                    }
                }
            }
        }
        ServerModelManager.serverKey = new byte[56];
        appender.start();
        ((Logger) LogManager.getLogger(YesSteveModel.LOGGER.getName())).addAppender(appender);
    }

    @AfterEach
    void noAppender() {
        ((Logger) LogManager.getLogger(YesSteveModel.LOGGER.getName())).removeAppender(appender);
        appender.stop();
    }

    /** As at the start of a world and at "/ysm model reload": everything is read from the folders. */
    private Set<String> load() {
        Map<String, ServerModelData> loaded = new LinkedHashMap<>();
        ServerModelManager.scanDirectoryModels(models, dir.resolve("cache"), loaded, new HashSet<>(), new HashSet<>(), false);
        return loaded.keySet();
    }

    private Path vehicleTexture() throws Exception {
        try (Stream<Path> files = Files.walk(models.resolve(DAMAGED))) {
            return files.filter(file -> file.getFileName().toString().equals("minecart.png")).findFirst().orElseThrow();
        }
    }

    private String named(Path file) {
        return "\"" + models.resolve(DAMAGED).relativize(file).toString().replace('\\', '/') + "\"";
    }

    private void toldOnce(String... words) {
        assertEquals(1, log.size(), log.toString());
        for (String word : words) {
            assertTrue(log.get(0).contains(word), word + " is not in: " + log.get(0));
        }
        assertFalse(log.get(0).contains("Exception"), log.get(0));
    }

    @Test
    void bothAreGood() {
        assertEquals(Set.of(DAMAGED, OTHER), load());
        assertEquals(List.of(), log);
    }

    @Test
    void aTextureBehindALinkAndBackAgain() throws Exception {
        Path place = vehicleTexture();
        Path away = Files.move(place, dir.resolve("away.png"));
        Files.createSymbolicLink(place, away);
        assertEquals(Set.of(OTHER), load(), "it costs only this model");
        toldOnce("Left out the model " + DAMAGED + ": the vehicle \"minecraft:minecart\" has no texture", named(place) + " is a link that leads out of the model's folder");
        assertEquals(Set.of(OTHER), load());
        assertEquals(Set.of(OTHER), load());
        assertEquals(1, log.size(), "told again: " + log);
        Files.delete(place);
        Files.move(away, place);
        assertEquals(Set.of(DAMAGED, OTHER), load(), "the file is there again");
        assertEquals(1, log.size(), log.toString());
        Files.delete(place);
        assertEquals(Set.of(OTHER), load());
        assertEquals(2, log.size(), "damaged anew, but not told: " + log);
    }

    /** As the clean-up left it: six links, five of them authors and other vehicles. */
    @Test
    void manyLinksAndTheOneThatMattersFirst() throws Exception {
        Path place = vehicleTexture();
        List<Path> moved = new ArrayList<>(List.of(place));
        try (Stream<Path> files = Files.walk(models.resolve(DAMAGED).resolve("avatar"))) {
            files.filter(Files::isRegularFile).limit(5).forEach(moved::add);
        }
        assertEquals(6, moved.size());
        for (Path file : moved) {
            Files.createSymbolicLink(file, Files.move(file, dir.resolve("away-" + file.getFileName())));
        }
        assertEquals(Set.of(OTHER), load());
        toldOnce("has no texture; " + named(place) + " is a link", "; and 3 more files");
    }

    @Test
    void aTextureThatIsNotThere() throws Exception {
        Path place = vehicleTexture();
        Files.delete(place);
        assertEquals(Set.of(OTHER), load());
        toldOnce("the vehicle \"minecraft:minecart\" has no texture", named(place) + " is not there");
    }

    @Test
    void aLinkToNothing() throws Exception {
        Path place = vehicleTexture();
        Files.delete(place);
        Files.createSymbolicLink(place, dir.resolve("nothing.png"));
        assertEquals(Set.of(OTHER), load());
        toldOnce(named(place) + " is a link to a file that is not there");
    }

    @Test
    void aLinkInsideOfTheFolderIsAsGoodAsTheFile() throws Exception {
        Path place = vehicleTexture();
        Path away = Files.move(place, place.resolveSibling("moved.png"));
        Files.createSymbolicLink(place, away.getFileName());
        assertEquals(Set.of(DAMAGED, OTHER), load());
        assertEquals(List.of(), log);
    }

    @Test
    void aProjectileWithoutItsModel() throws Exception {
        Path json = models.resolve(DAMAGED).resolve("ysm.json");
        com.google.gson.JsonObject all = com.google.gson.JsonParser.parseString(Files.readString(json)).getAsJsonObject();
        all.getAsJsonObject("files").add("projectiles", com.google.gson.JsonParser.parseString(
                "[{\"match\": [\"minecraft:trident\"], \"model\": \"models/no\\nne.json\", \"texture\": \"" + named(vehicleTexture()).replace("\"", "") + "\"}]"));
        Files.writeString(json, all.toString());
        assertEquals(Set.of(OTHER), load());
        toldOnce("the projectile \"minecraft:trident\" has no model", "\"models/no?ne.json\" is not there");
    }

    /**
     * A model that the client takes from its own files is not written for anybody: it is shown, only without the vehicle and the
     * projectile that have no texture. With the two steps that make of it what the game draws.
     */
    @Test
    void aModelOfTheClientItselfIsStillShown() throws Exception {
        Path json = models.resolve(DAMAGED).resolve("ysm.json");
        com.google.gson.JsonObject all = com.google.gson.JsonParser.parseString(Files.readString(json)).getAsJsonObject();
        all.getAsJsonObject("files").getAsJsonObject("vehicles").remove("#minecraft:boat"); // a tag needs a running game
        Files.writeString(json, all.toString());
        assertEquals(Set.of("minecraft:horse", "minecraft:mule", "minecraft:minecart"), drawn("buildVehicleModels"));
        assertEquals(Set.of("minecraft:arrow", "minecraft:trident"), drawn("buildProjectileModels"));

        Files.delete(vehicleTexture());
        Files.delete(models.resolve(DAMAGED).resolve("textures/trident.png"));
        var shown = read().getMainModelData();
        assertEquals(2, shown.getModels().size());
        assertEquals(2, shown.getTextureMap().size());
        assertEquals(Set.of("minecraft:horse", "minecraft:mule"), drawn("buildVehicleModels"));
        assertEquals(Set.of("minecraft:arrow"), drawn("buildProjectileModels"));
    }

    /** As the client does it with its own model, see ClientModelManager; without animations, their language needs a running game. */
    private com.elfmcys.yesstevemodel.client.ClientModelInfo read() throws Exception {
        try (var reader = new com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer(models.resolve(DAMAGED))) {
            var raw = reader.deserialize();
            raw.functionFiles.clear();
            raw.mainEntity.animationFiles.clear();
            raw.mainEntity.animationControllerFiles.clear();
            Stream.concat(raw.vehicles.values().stream(), raw.projectiles.values().stream()).forEach(sub -> {
                sub.animationFiles.clear();
                sub.animationControllerFiles.clear();
            });
            return com.elfmcys.yesstevemodel.resource.YSMClientMapper.buildParsedBundle(raw, "own");
        }
    }

    /** The entities that one step of ModelAssemblyFactory.buildAssembly gives a model to; the player's own step needs a running game. */
    private Set<String> drawn(String step) throws Exception {
        var model = read();
        Set<String> names = new HashSet<>();
        ((Map<?, ?>) assemble(step, model, assemble("buildResourceBundle", model), false, new ArrayList<>())).keySet().forEach(name -> names.add(name.toString()));
        return names;
    }

    private static Object assemble(String step, Object... with) throws Exception {
        for (var method : com.elfmcys.yesstevemodel.client.model.ModelAssemblyFactory.class.getDeclaredMethods()) {
            if (method.getName().equals(step)) {
                method.setAccessible(true);
                return method.invoke(null, with);
            }
        }
        throw new NoSuchMethodException(step);
    }

    /** What is worn without: an avatar costs nothing but itself. */
    @Test
    void anotherPictureBehindALinkCostsNoModel() throws Exception {
        Path place = models.resolve(DAMAGED).resolve("avatar/maks.jpg");
        Path away = Files.move(place, dir.resolve("away.jpg"));
        Files.createSymbolicLink(place, away);
        assertEquals(Set.of(DAMAGED, OTHER), load());
        assertEquals(List.of(), log);
    }
}
