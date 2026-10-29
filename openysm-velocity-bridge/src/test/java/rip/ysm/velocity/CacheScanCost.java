package rip.ysm.velocity;

import rip.ysm.algorithms.CityHash;
import rip.ysm.security.YsmCrypt;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Manual tool: what one model-index sync costs a CLIENT. The client verifies every cached model it holds by reading
 * the whole file and hashing it ({@code YSMClientCache.verifyFileContent}), and copies the whole cache into a new
 * folder when the server's index hash changed. This builds the server caches from a real model directory and runs
 * the same read + hash and copy work, so the numbers are what that costs on this machine (page cache warm).
 *
 * <pre>gradle cacheScan -PmodelsDir=C:\gtmp\ysm-models</pre>
 */
public final class CacheScanCost {

    private CacheScanCost() {
    }

    public static void main(String[] args) throws Exception {
        Path models = Path.of(args[0]);
        Path work = Files.createTempDirectory("cachescan");
        Path root = work.resolve("config").resolve("yes_steve_model");
        for (String dir : new String[]{"built", "custom", "auth"}) {
            if (Files.isDirectory(models.resolve(dir))) {
                copyTree(models.resolve(dir), root.resolve(dir));
            }
        }
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);
        ModelIndex index = new ModelIndex(logger, root);
        long t0 = System.nanoTime();
        index.reload();
        System.out.printf("built caches for %d models in %d ms%n", index.serverModels().size(), (System.nanoTime() - t0) / 1_000_000L);

        List<ModelIndex.ServerModelEntry> all = index.serverModels();
        long auth = all.stream().filter(ModelIndex.ServerModelEntry::auth).count();
        System.out.printf("index entries: %d total, %d private (auth), %d public%n", all.size(), auth, all.size() - auth);

        long iconBytes = 0;
        long textBytes = 0;
        int icons = 0;
        for (ModelIndex.PackEntry pack : index.modelPacks()) {
            if (pack.iconData() != null) {
                icons++;
                iconBytes += pack.iconData().length;
            }
            textBytes += pack.path().length() + pack.name().length() + pack.description().length();
            for (var lang : pack.lang().values()) {
                for (var e : lang.entrySet()) {
                    textBytes += e.getKey().length() + e.getValue().length();
                }
            }
        }
        long entryBytes = 0;
        for (ModelIndex.ServerModelEntry e : all) {
            entryBytes += 16 + e.modelId().getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 4;
        }
        System.out.printf("index payload every sync: %d model entries ~%d KB, %d folder packs (%d with icon) icons %d KB + text %d KB%n",
                all.size(), entryBytes / 1024, index.modelPacks().size(), icons, iconBytes / 1024, textBytes / 1024);

        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.list(index.cacheServerDir())) {
            stream.filter(p -> p.getFileName().toString().matches("[0-9a-f]{32}")).forEach(files::add);
        }
        long total = 0;
        long largest = 0;
        for (Path p : files) {
            long size = Files.size(p);
            total += size;
            largest = Math.max(largest, size);
        }
        System.out.printf("cache: %d files, %d MB, largest %d MB%n", files.size(), total / (1024 * 1024), largest / (1024 * 1024));

        for (int pass = 1; pass <= 3; pass++) {
            long start = System.nanoTime();
            long sink = 0;
            for (Path p : files) {
                byte[] data = Files.readAllBytes(p);
                sink ^= new CityHash().hash64WithSeed(data, 0, data.length - 8, YsmCrypt.SEED_CACHE_VERIFICATION);
            }
            long ms = (System.nanoTime() - start) / 1_000_000L;
            System.out.printf("verify pass %d (read whole file + CityHash, one pass over the cache): %d ms  [%d]%n", pass, ms, sink & 1);
        }

        Path folder = work.resolve("newfolder");
        Files.createDirectories(folder);
        long start = System.nanoTime();
        for (Path p : files) {
            Files.copy(p, folder.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
        }
        System.out.printf("copy whole cache into a new folder: %d ms%n", (System.nanoTime() - start) / 1_000_000L);

        deleteTree(work);
        System.exit(0);
    }

    private static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, to.resolve(from.relativize(file).toString()), StandardCopyOption.COPY_ATTRIBUTES);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    private static void deleteTree(Path root) {
        try (Stream<Path> stream = Files.walk(root)) {
            List<Path> all = new ArrayList<>(stream.toList());
            all.sort((a, b) -> b.getNameCount() - a.getNameCount());
            for (Path p : all) {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            }
        } catch (IOException ignored) {
        }
    }
}
