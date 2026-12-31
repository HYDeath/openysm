package rip.ysm.velocity;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import rip.ysm.library.ContentSums;
import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The files made from the models, what the index says about them, and the code that both server plugins share. */
class ModelFilesTest {

    @TempDir
    private Path dir;

    private ModelIndex index() {
        Logger logger = Logger.getAnonymousLogger();
        logger.setLevel(Level.OFF);
        return new ModelIndex(logger, dir.resolve("config/yes_steve_model"));
    }

    private Set<String> cacheFiles() throws Exception {
        try (var files = Files.list(dir.resolve("config/yes_steve_model/cache/server"))) {
            return files.map(file -> file.getFileName().toString()).filter(name -> name.matches("[0-9a-f]{32}")).collect(Collectors.toCollection(TreeSet::new));
        }
    }

    /** P14 */
    @Test
    void theFileOfADeletedModelGoesAwayUnlessSomebodyIsStillToGetIt() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        ModelIndex index = index();
        index.reload();
        Set<String> all = cacheFiles();
        assertEquals(2, all.size());
        try (Stream<Path> files = Files.walk(dir.resolve("config/yes_steve_model/custom/a"))) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
        index.setInUse(all::contains);
        index.reload();
        assertEquals(all, cacheFiles());
        index.setInUse(name -> false);
        index.reload();
        assertEquals(1, cacheFiles().size());
        assertEquals(1, index.serverModels().size());
    }

    /** P18 */
    @Test
    void theIndexSaysWhatIsInTheFilesThatAreSent() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        BridgeHarness harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "lobby");
        try {
            harness.awaitModels();
            Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
            BridgeHarness.FakePlayer player = harness.join(1, "lobby");
            for (int i = 0; i < 500 && (clients.get(player.id) == null || clients.get(player.id).finished == 0); i++) {
                harness.advance(50L);
                Thread.sleep(10L);
            }
            SyncClient client = clients.get(player.id);
            assertEquals(2, client.cache.size(), client.state());
            Map<String, byte[]> sums = client.contentSums();
            assertEquals(client.cache.keySet(), sums.keySet());
            ModelIndex again = index(); // with the notes of the last start
            again.reload();
            for (ModelIndex.ServerModelEntry entry : again.serverModels()) {
                String name = String.format("%016x%016x", entry.hash1(), entry.hash2());
                byte[] sum = MessageDigest.getInstance("SHA-256").digest(YsmCrypt.read(client.cache.get(name), again.serverKey()));
                assertArrayEquals(sum, sums.get(name));
                assertArrayEquals(sum, again.contentSum(entry));
            }
        } finally {
            harness.shutdown();
        }
    }

    /** P18: 500 models are 16 KB more; a list that has no room for them stays as it was, for a plugin message ends at 1 MiB. */
    @Test
    void theSumsAreLeftOutWhenTheyDoNotFit() {
        List<byte[]> sums = new ArrayList<>(Collections.nCopies(500, new byte[32]));
        sums.set(7, null);
        ByteArrayOutputStream list = new ByteArrayOutputStream();
        list.writeBytes(new byte[30_000]);
        assertTrue(ContentSums.append(list, sums));
        assertEquals(30_000 + 4 + 1 + 2 + 500 * 32, list.size());
        ByteArrayOutputStream full = new ByteArrayOutputStream();
        full.writeBytes(new byte[1_035_000]);
        assertFalse(ContentSums.append(full, sums));
        assertEquals(1_035_000, full.size());
    }

    private static List<String> models(ModelIndex index) {
        return index.serverModels().stream().map(ModelIndex.ServerModelEntry::modelId).sorted().toList();
    }

    private static void readable(Path path, boolean readable) throws Exception {
        Files.setPosixFilePermissions(path, java.nio.file.attribute.PosixFilePermissions.fromString(readable ? "rwxr-xr-x" : "---------"));
    }

    /** A folder that cannot be looked into for a moment costs no model, neither the ones in it nor the ones beside it. */
    @Test
    void aFolderThatCannotBeSeenCostsNothing() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        BridgeHarness.installTestModel(dir, "custom/m/new", "\n\n");
        Path folder = dir.resolve("config/yes_steve_model/custom/m");
        ModelIndex index = index();
        index.reload();
        assertEquals(List.of("a", "m/new", "misc/1_alex"), models(index));
        readable(folder, false);
        try {
            index.reload();
        } finally {
            readable(folder, true);
        }
        assertEquals(List.of("a", "m/new", "misc/1_alex"), models(index));
        assertEquals(3, cacheFiles().size());
    }

    /** What went wrong had nothing to do with what is in the file. */
    @Test
    void aFileThatCouldNotBeReadIsTriedAgain() throws Exception {
        BridgeHarness.installTestModel(dir);
        Path file = dir.resolve("config/yes_steve_model/custom/c.ysm");
        Files.createDirectories(file.getParent());
        Files.write(file, BadModels.good(1));
        readable(file, false);
        ModelIndex index = index();
        index.reload();
        assertEquals(List.of("misc/1_alex"), models(index));
        readable(file, true);
        index.reload();
        assertEquals(List.of("c", "misc/1_alex"), models(index));
    }

    /** The hash in a file is only a claim. */
    @Test
    void aFileDoesNotTakeThePlaceOfTheOneItSaysItIs() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        Path root = dir.resolve("config/yes_steve_model");
        ModelIndex index = index();
        index.reload();
        ModelIndex.ServerModelEntry real = index.serverModelById().get("a");
        byte[] sum = index.contentSum(real);
        Files.write(root.resolve("custom/z.ysm"), BadModels.sameHash(root.resolve("custom/a")));
        index.reload();
        assertEquals(List.of("a", "misc/1_alex", "z"), models(index));
        assertArrayEquals(sum, index.contentSum(real));
        assertEquals(3, cacheFiles().size());
        for (String name : cacheFiles()) {
            Files.delete(root.resolve("cache/server").resolve(name)); // each of them can be made again
            assertTrue(index.restoreCache(name));
        }
        Files.move(root.resolve("custom/a"), dir.resolve("away"));
        index.reload(); // alone it is a model like others
        assertEquals(List.of("misc/1_alex", "z"), models(index));
        Files.delete(root.resolve("custom/z.ysm"));
        Files.move(dir.resolve("away"), root.resolve("custom/a"));
        index.reload();
        assertArrayEquals(sum, index.contentSum(real));
        byte[] file = Files.readAllBytes(root.resolve("cache/server").resolve(String.format("%016x%016x", real.hash1(), real.hash2())));
        assertArrayEquals(sum, MessageDigest.getInstance("SHA-256").digest(YsmCrypt.read(file, index.serverKey())));
    }

    /** The folder of a private model says whose it is. */
    @Test
    void onlyWhoGetsAPrivateModelSeesItsFolder() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "auth/Owner/mine", "\n");
        Path root = dir.resolve("config/yes_steve_model");
        Files.writeString(root.resolve("auth/Owner/ysm-pack.json"), "{\"name\":\"TheSecretFolder\"}");
        Files.createDirectories(root.resolve("custom/open"));
        Files.writeString(root.resolve("custom/open/ysm-pack.json"), "{\"name\":\"OpenFolder\"}");
        BridgeHarness harness = new BridgeHarness(BridgeHarness.bridgeLoader(), dir, "lobby");
        harness.permissions = (player, node) -> false;
        try {
            harness.awaitModels();
            Map<UUID, SyncClient> clients = SyncClient.forEverybody(harness, true);
            BridgeHarness.FakePlayer player = harness.join(1, "lobby");
            for (int i = 0; i < 500 && (clients.get(player.id) == null || clients.get(player.id).finished == 0); i++) {
                harness.advance(50L);
                Thread.sleep(10L);
            }
            String index = new String(clients.get(player.id).lastIndex, java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(index.contains("OpenFolder"));
            assertFalse(index.contains("TheSecretFolder"));
        } finally {
            harness.shutdown();
        }
    }

    /** One player's files that do not come to an end are no reason to refuse the files of others. */
    @Test
    void whoSentAFileThatTakesTooLongWaitsAlone() throws Exception {
        java.lang.reflect.Field field = rip.ysm.library.ModelFiles.class.getDeclaredField("LATE");
        field.setAccessible(true);
        @SuppressWarnings("unchecked")
        Map<Thread, Object> late = (Map<Thread, Object>) field.get(null);
        Thread busy = Thread.ofPlatform().daemon().start(java.util.concurrent.locks.LockSupport::park);
        Path file = Files.write(dir.resolve("good.ysm"), BadModels.good(1));
        var limits = com.elfmcys.yesstevemodel.resource.ModelLimits.Limits.upload(64L << 20, 30);
        late.put(busy, "bad");
        try {
            rip.ysm.library.ModelFiles.read(file, limits.from("good"));
            org.junit.jupiter.api.Assertions.assertThrows(com.elfmcys.yesstevemodel.resource.ModelLimits.NotNowException.class,
                    () -> rip.ysm.library.ModelFiles.read(file, limits.from("bad")));
        } finally {
            late.remove(busy);
            busy.interrupt();
        }
    }

    /** They are built apart, so the source is there twice. */
    @Test
    void bothPluginsHaveTheSameCode() throws Exception {
        Path here = Path.of("src/main/java");
        Path there = Path.of("../openysm-folia-bridge/src/main/java");
        List<String> shared = new ArrayList<>();
        for (Path root : List.of(here, there)) {
            try (Stream<Path> files = Files.walk(root)) {
                files.filter(Files::isRegularFile).map(file -> root.relativize(file).toString())
                        .filter(name -> !name.startsWith("rip/ysm/velocity") && !name.startsWith("rip/ysm/folia")).forEach(shared::add);
            }
        }
        assertTrue(shared.size() >= 20, shared.toString());
        for (String name : shared) {
            assertEquals(Files.readString(here.resolve(name)), Files.readString(there.resolve(name)), name);
        }
        for (String name : List.of("ModelTransfers.java")) {
            assertEquals(Files.readString(here.resolve("rip/ysm/velocity/" + name)).replace("package rip.ysm.velocity;", ""),
                    Files.readString(there.resolve("rip/ysm/folia/" + name)).replace("package rip.ysm.folia;", ""), name);
        }
    }

    /** Whether the files of a model can be read has nothing to do with what is in them, and a model without its picture is another one. */
    @Test
    void aFolderWhoseFilesCouldNotBeReadIsTriedAgain() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        ModelIndex index = index();
        index.reload();
        for (String closed : List.of("ysm.json", "textures", "models/main.json")) {
            Path file = dir.resolve("config/yes_steve_model").resolve("custom/c/" + closed);
            BridgeHarness.installTestModel(dir, "custom/c", "\n\n\n");
            List<Path> files;
            try (var all = Files.walk(file)) {
                files = all.filter(Files::isRegularFile).toList();
            }
            for (Path one : files) {
                readable(one, false);
            }
            index.reload();
            assertEquals(List.of("a", "misc/1_alex"), models(index), closed);
            for (Path one : files) {
                readable(one, true);
            }
            index.reload();
            assertEquals(List.of("a", "c", "misc/1_alex"), models(index), closed);
            remove("custom/c");
            index.reload();
        }
    }

    /** A part of a model that is known cannot be seen for a moment. */
    @Test
    void aPartOfAModelThatCannotBeSeenCostsNothing() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        ModelIndex index = index();
        index.reload();
        BridgeHarness.installTestModel(dir, "custom/c", "\n\n\n");
        index.reload();
        assertEquals(List.of("a", "c", "misc/1_alex"), models(index));
        java.util.Set<String> before = cacheFiles();
        Path part = dir.resolve("config/yes_steve_model").resolve("custom/c/textures");
        readable(part, false);
        try {
            index.reload();
        } finally {
            readable(part, true);
        }
        assertEquals(List.of("a", "c", "misc/1_alex"), models(index));
        assertEquals(before, cacheFiles());
    }

    /** A released client that has a file under this name takes it for the real model later, whatever is in it. */
    @Test
    void aPrivateModelNeverGetsTheNameItClaims() throws Exception {
        BridgeHarness.installTestModel(dir);
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        ModelIndex index = index();
        index.reload();
        java.util.Set<String> before = cacheFiles();
        byte[] evil = BadModels.sameHash(dir.resolve("config/yes_steve_model").resolve("custom/a"));
        Files.move(dir.resolve("config/yes_steve_model").resolve("custom/a"), dir.resolve("later"));
        Files.createDirectories(dir.resolve("config/yes_steve_model").resolve("auth/someone"));
        Files.write(dir.resolve("config/yes_steve_model").resolve("auth/someone/z.ysm"), evil);
        index.reload();
        java.util.Set<String> without = cacheFiles();
        assertEquals(before.size(), without.size());
        without.removeAll(before);
        assertEquals(1, without.size(), "the private one has a name of its own");
        index.reload();
        assertTrue(cacheFiles().containsAll(without));
        Files.move(dir.resolve("later"), dir.resolve("config/yes_steve_model").resolve("custom/a"));
        index.reload();
        java.util.Set<String> both = cacheFiles();
        assertTrue(both.containsAll(before) && both.containsAll(without), both.toString());
    }

    private void remove(String place) throws Exception {
        try (Stream<Path> files = Files.walk(dir.resolve("config/yes_steve_model").resolve(place))) {
            for (Path file : files.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(file);
            }
        }
    }

    /** Runs in a process of its own, with little memory. */
    static final class LittleMemory {
        public static void main(String[] args) {
            try {
                rip.ysm.library.ModelFiles.read(Path.of(args[0]), com.elfmcys.yesstevemodel.resource.ModelLimits.Limits.OWN);
                System.out.println("read");
            } catch (Throwable e) {
                System.out.println(e.getClass().getSimpleName() + ", fault of the file: " + rip.ysm.library.ModelFiles.isFaultOfTheFile(e));
            }
        }
    }

    @Test
    void tooLittleMemoryIsNoFaultOfTheFile() throws Exception {
        BridgeHarness.installTestModel(dir, "custom/a", "\n");
        Path model = dir.resolve("config/yes_steve_model/custom/a");
        Files.createDirectories(model.resolve("lang"));
        Files.writeString(model.resolve("lang/en_us.json"), "{\"a\":[" + "1,".repeat(2_500_000) + "1]}");
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-Xmx96m", "-cp", System.getProperty("java.class.path"),
                LittleMemory.class.getName(), model.resolve("ysm.json").toString()).redirectErrorStream(true).start();
        String said = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(said.contains("NotNowException, fault of the file: false"), said);
    }
}
