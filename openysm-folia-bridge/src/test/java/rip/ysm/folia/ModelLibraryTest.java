package rip.ysm.folia;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rip.ysm.security.YsmCrypt;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The models in the folders and the files made from them. */
class ModelLibraryTest {

    private PluginHarness harness;
    private Path cache;
    @TempDir
    private Path dir;

    @BeforeEach
    void start() throws Exception {
        harness = new PluginHarness(dir, "");
        harness.installModel("built/misc/1_alex", "");
        harness.installModel("custom/a", "\n");
        harness.installModel("custom/b", "\n\n");
        harness.loadModels();
        cache = harness.root.resolve("cache/server");
    }

    @AfterEach
    void stop() throws Exception {
        harness.close();
        assertEquals(List.of(), harness.errors);
    }

    private Set<String> cacheFiles() throws Exception {
        try (var files = Files.list(cache)) {
            return files.map(file -> file.getFileName().toString()).filter(name -> !name.equals("server_index")).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    private void remove(String place) throws Exception {
        try (var files = Files.walk(harness.root.resolve(place))) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    private SyncClient download(String name) throws Exception {
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        PluginHarness.FakePlayer player = harness.join(name);
        assertTrue(harness.within(1_000, () -> clients.containsKey(player.id) && clients.get(player.id).finished > 0), harness.log.toString());
        return clients.get(player.id);
    }

    /** P14 */
    @Test
    void theFileOfADeletedModelGoesAwayAndNothingElse() throws Exception {
        Set<String> before = cacheFiles();
        assertEquals(3, before.size());
        Files.writeString(cache.resolve("notes.txt"), "of the owner");
        Files.writeString(cache.resolve("0123456789abcdef0123456789abcdef.7.tmp"), "is just being written");
        Files.writeString(cache.resolve("1123456789abcdef0123456789abcdef.7.tmp"), "left by a crash");
        Files.setLastModifiedTime(cache.resolve("1123456789abcdef0123456789abcdef.7.tmp"), FileTime.fromMillis(System.currentTimeMillis() - 7_200_000L));
        remove("custom/a");
        harness.loadModels();
        Set<String> after = cacheFiles();
        assertTrue(after.remove("notes.txt") && after.remove("0123456789abcdef0123456789abcdef.7.tmp"), after.toString());
        assertEquals(2, after.size(), after.toString());
        assertTrue(before.containsAll(after), after.toString());
        assertEquals(2, download("Reader").cache.size());
    }

    /** P14: whoever was offered the model still gets it. */
    @Test
    void aFileOnItsWayToAPlayerStaysUntilTheNextTime() throws Exception {
        for (String name : cacheFiles()) {
            Files.write(cache.resolve(name), new byte[1_000_000]);
        }
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        PluginHarness.FakePlayer slow = harness.join("Slow");
        slow.bytesPerTick = 40_000L;
        assertTrue(harness.within(1_000, () -> clients.containsKey(slow.id) && clients.get(slow.id).firstPieceAfter > 0L));
        remove("custom/a");
        remove("custom/b");
        harness.loadModels();
        assertTrue(harness.within(3_000, () -> clients.get(slow.id).finished > 0), clients.get(slow.id).state());
        assertEquals(3, clients.get(slow.id).cache.size(), clients.get(slow.id).state());
        harness.loadModels();
        assertEquals(1, cacheFiles().size(), cacheFiles().toString());
    }

    /** P14: a folder that cannot be seen for a moment must not cost the files of its models. */
    @Test
    void anEmptyLibraryRemovesNothing() throws Exception {
        Set<String> before = cacheFiles();
        for (String folder : List.of("built", "custom")) {
            Files.move(harness.root.resolve(folder), harness.root.resolve(folder + "-away"));
        }
        harness.loadModels();
        assertEquals(before, cacheFiles());
    }

    /** P18 */
    @Test
    void theIndexSaysWhatIsInTheFilesThatAreSent() throws Exception {
        SyncClient client = download("Reader");
        Map<String, byte[]> sums = client.contentSums();
        assertEquals(cacheFiles(), new TreeSet<>(sums.keySet()));
        byte[] key = (byte[]) harness.field("serverKey");
        for (Map.Entry<String, byte[]> file : client.cache.entrySet()) {
            byte[] content = YsmCrypt.read(file.getValue(), key);
            assertArrayEquals(MessageDigest.getInstance("SHA-256").digest(content), sums.get(file.getKey()));
        }
    }

    /** P18: also when the files are there already, from this or an older plugin, and the list is read for the first time. */
    @Test
    void afterARestartTheSumsAreThoseOfTheOldFiles() throws Exception {
        Map<String, byte[]> sums = download("Reader").contentSums();
        Path manifest = harness.root.resolve("cache/server_manifest.properties");
        for (boolean noted : new boolean[]{true, false}) {
            Map<String, FileTime> written = times();
            harness.close();
            if (!noted) {
                Files.writeString(manifest, Files.readString(manifest).replaceAll("(?m)^.*\\.(sum|cache)=.*$", ""));
            }
            harness = new PluginHarness(dir, "");
            harness.loadModels();
            assertEquals(written, times(), "no file is written again");
            Map<String, byte[]> again = download("Again").contentSums();
            assertEquals(sums.keySet(), again.keySet());
            sums.forEach((name, sum) -> assertArrayEquals(sum, again.get(name)));
        }
    }

    private Map<String, FileTime> times() throws Exception {
        Map<String, FileTime> times = new java.util.TreeMap<>();
        for (String name : cacheFiles()) {
            times.put(name, Files.getLastModifiedTime(cache.resolve(name)));
        }
        return times;
    }

    /** P15 */
    @Test
    void whatDidNotChangeIsNotReadAgain() throws Exception {
        harness.installModel("custom/c", "\n\n\n");
        harness.loadModels();
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("4 models, 1 read, 1 cache files written")), harness.log.toString());
        Files.writeString(harness.root.resolve("custom/a/models/main.json"), "\n", java.nio.file.StandardOpenOption.APPEND);
        harness.loadModels();
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("4 models, 1 read, ")), harness.log.toString());
        harness.loadModels();
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("4 models, 0 read, 0 cache files written")), harness.log.toString());
    }

    private List<String> models() throws Exception {
        return ((List<?>) harness.field("serverModels")).stream().map(model -> model.toString().replaceAll(".*modelId=([^,\\]]*).*", "$1")).sorted().toList();
    }

    /** What is left of a model in the memory after it was read. */
    private long lettersKept(Object of, java.util.Set<Object> seen) throws Exception {
        if (of == null || !seen.add(of)) {
            return 0L;
        }
        if (of instanceof String text) {
            return text.length();
        }
        long letters = 0L;
        if (of instanceof java.util.Collection<?> all) {
            for (Object one : all) {
                letters += lettersKept(one, seen);
            }
        } else if (of instanceof Map<?, ?> map) {
            letters += lettersKept(map.keySet(), seen) + lettersKept(map.values(), seen);
        } else if (of.getClass().getName().startsWith("rip.ysm.") && !of.getClass().isEnum()) {
            for (var field : of.getClass().getDeclaredFields()) {
                if (!java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                    field.setAccessible(true);
                    letters += lettersKept(field.get(of), seen);
                }
            }
        }
        return letters;
    }

    @Test
    void longNamesAreNotKept() throws Exception {
        Files.write(harness.root.resolve("custom/long.ysm"), BadModels.changed("ysm.json", json -> BadModels.longNames(json, 3_000_000, 20_000)));
        harness.loadModels();
        assertTrue(models().contains("long.ysm"), models().toString());
        long letters = lettersKept(harness.field("models"), java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>()));
        assertTrue(letters < 200_000L, letters + " letters");
    }

    private static void readable(Path path, boolean readable) throws Exception {
        Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString(readable ? "rwxr-xr-x" : "---------"));
    }

    /** A folder that cannot be looked into for a moment costs no model, neither the ones in it nor the ones beside it. */
    @Test
    void aFolderThatCannotBeSeenCostsNothing() throws Exception {
        harness.installModel("custom/m/new", "\n\n\n");
        harness.loadModels();
        assertEquals(List.of("a", "b", "m/new", "misc/1_alex"), models());
        readable(harness.root.resolve("custom/m"), false);
        try {
            harness.loadModels();
        } finally {
            readable(harness.root.resolve("custom/m"), true);
        }
        assertEquals(List.of("a", "b", "m/new", "misc/1_alex"), models(), harness.log.toString());
        assertEquals(4, cacheFiles().size());
        remove("custom/m");
        harness.loadModels();
        assertEquals(List.of("a", "b", "misc/1_alex"), models());
    }

    /** What went wrong had nothing to do with what is in the file. */
    @Test
    void aFileThatCouldNotBeReadIsTriedAgain() throws Exception {
        Path file = harness.root.resolve("custom/c.ysm");
        Files.write(file, BadModels.good(1));
        readable(file, false);
        harness.loadModels();
        assertEquals(3, models().size());
        readable(file, true);
        harness.loadModels();
        assertEquals(4, models().size(), harness.log.toString());
    }

    /** The hash in a file is only a claim. */
    @Test
    void aFileDoesNotTakeThePlaceOfTheOneItSaysItIs() throws Exception {
        byte[] evil = BadModels.sameHash(harness.root.resolve("custom/a"));
        Path place = harness.root.resolve("custom/z.ysm");
        Map<String, byte[]> sums = download("Zero").contentSums();
        Files.write(place, evil);
        harness.loadModels();
        assertEquals(List.of("a", "b", "misc/1_alex", "z.ysm"), models(), harness.log.toString());
        assertTrue(harness.log.stream().anyMatch(line -> line.contains("custom/z.ysm") && line.contains("the same as a,")), harness.log.toString());
        SyncClient both = download("One");
        assertEquals(4, both.contentSums().size());
        sums.forEach((name, sum) -> assertArrayEquals(sum, both.contentSums().get(name)));
        for (String name : both.cache.keySet()) {
            Files.delete(cache.resolve(name)); // each of them can be made again
        }
        assertEquals(both.cache.keySet(), download("Again").cache.keySet());
        Files.move(harness.root.resolve("custom/a"), dir.resolve("away"));
        harness.loadModels(); // alone it is a model like others
        assertEquals(List.of("b", "misc/1_alex", "z.ysm"), models(), harness.log.toString());
        Files.delete(place);
        Files.move(dir.resolve("away"), harness.root.resolve("custom/a"));
        harness.loadModels();
        assertEquals(List.of("a", "b", "misc/1_alex"), models(), harness.log.toString());
        SyncClient again = download("Two");
        sums.forEach((name, sum) -> assertArrayEquals(sum, again.contentSums().get(name)));
        for (Map.Entry<String, byte[]> file : again.cache.entrySet()) {
            assertArrayEquals(sums.get(file.getKey()), MessageDigest.getInstance("SHA-256").digest(YsmCrypt.read(file.getValue(), (byte[]) harness.field("serverKey"))));
        }
    }

    /** The folder of a private model says whose it is. */
    @Test
    void onlyWhoGetsAPrivateModelSeesItsFolder() throws Exception {
        harness.installModel("auth/Owner/mine", "\n\n\n");
        Files.writeString(harness.root.resolve("auth/Owner/ysm-pack.json"), "{\"name\":\"TheSecretFolder\"}");
        Files.writeString(harness.root.resolve("custom/ysm-pack.json"), "{}");
        Files.createDirectories(harness.root.resolve("custom/open"));
        Files.writeString(harness.root.resolve("custom/open/ysm-pack.json"), "{\"name\":\"OpenFolder\"}");
        harness.loadModels();
        Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
        PluginHarness.FakePlayer other = harness.join("Stranger");
        assertTrue(harness.within(1_000, () -> clients.containsKey(other.id) && clients.get(other.id).finished > 0), harness.log.toString());
        String index = new String(clients.get(other.id).lastIndex, java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(index.contains("OpenFolder"));
        assertTrue(!index.contains("TheSecretFolder"));
    }

    /** Whether the files of a model can be read has nothing to do with what is in them, and a model without its picture is another one. */
    @Test
    void aFolderWhoseFilesCouldNotBeReadIsTriedAgain() throws Exception {
        for (String closed : List.of("ysm.json", "textures", "models/main.json")) {
            Path file = harness.root.resolve("custom/c/" + closed);
            harness.installModel("custom/c", "\n\n\n");
            List<Path> files;
            try (var all = Files.walk(file)) {
                files = all.filter(Files::isRegularFile).toList();
            }
            for (Path one : files) {
                readable(one, false);
            }
            harness.loadModels();
            assertEquals(List.of("a", "b", "misc/1_alex"), models(), closed);
            for (Path one : files) {
                readable(one, true);
            }
            harness.loadModels();
            assertEquals(List.of("a", "b", "c", "misc/1_alex"), models(), closed);
            remove("custom/c");
            harness.loadModels();
        }
    }

    /** A part of a model that is known cannot be seen for a moment. */
    @Test
    void aPartOfAModelThatCannotBeSeenCostsNothing() throws Exception {
        harness.installModel("custom/c", "\n\n\n");
        harness.loadModels();
        assertEquals(List.of("a", "b", "c", "misc/1_alex"), models());
        java.util.Set<String> before = cacheFiles();
        Path part = harness.root.resolve("custom/c/textures");
        readable(part, false);
        try {
            harness.loadModels();
        } finally {
            readable(part, true);
        }
        assertEquals(List.of("a", "b", "c", "misc/1_alex"), models());
        assertEquals(before, cacheFiles());
    }

    /** A released client that has a file under this name takes it for the real model later, whatever is in it. */
    @Test
    void aPrivateModelNeverGetsTheNameItClaims() throws Exception {
        java.util.Set<String> before = cacheFiles();
        byte[] evil = BadModels.sameHash(harness.root.resolve("custom/a"));
        Files.move(harness.root.resolve("custom/a"), dir.resolve("later"));
        Files.createDirectories(harness.root.resolve("auth/someone"));
        Files.write(harness.root.resolve("auth/someone/z.ysm"), evil);
        harness.loadModels();
        java.util.Set<String> without = cacheFiles();
        assertEquals(before.size(), without.size());
        without.removeAll(before);
        assertEquals(1, without.size(), "the private one has a name of its own");
        harness.loadModels();
        assertTrue(cacheFiles().containsAll(without));
        Files.move(dir.resolve("later"), harness.root.resolve("custom/a"));
        harness.loadModels();
        java.util.Set<String> both = cacheFiles();
        assertTrue(both.containsAll(before) && both.containsAll(without), both.toString());
    }
}
