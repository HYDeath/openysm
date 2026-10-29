package rip.ysm.velocity;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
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
 * Manual tool: does the new ModelIndex produce the same model index hash, the same entries in the same order and
 * the same cache file names as the previous bridge for the same model directory? The index hash is the name of
 * the cache folder a client creates, so a different hash means every client starts a new folder (old mods download
 * everything again) the first time it syncs with the new bridge, even if no model changed.
 *
 * <pre>gradle indexHash -PmodelsDir=C:\gtmp\ysm-models -PoldJar=C:\gtmp\old-bridge.jar</pre>
 *
 * Both ModelIndex instances start from the same key file so the hashes are comparable.
 */
public final class IndexHashCompare {

    private IndexHashCompare() {
    }

    public static void main(String[] args) throws Exception {
        Path models = Path.of(args[0]);
        String oldJar = System.getProperty("oldJar");
        Path work = Files.createTempDirectory("indexhash");
        Path rootOld = prepare(models, work.resolve("old"));
        Path rootNew = prepare(models, work.resolve("new"));
        // same server key for both, otherwise every hash differs
        Path keyFile = rootOld.resolve("cache").resolve("server_index");
        Files.createDirectories(keyFile.getParent());
        byte[] key = new byte[56];
        new java.util.Random(7).nextBytes(key);
        String json = "{\"server_key\":\"" + java.util.Base64.getEncoder().encodeToString(key) + "\"}";
        Files.writeString(keyFile, json);
        Files.createDirectories(rootNew.resolve("cache"));
        Files.writeString(rootNew.resolve("cache").resolve("server_index"), json);

        Result oldResult = run(BridgeHarness.childFirstLoader(Path.of(oldJar)), rootOld);
        Result newResult = run(IndexHashCompare.class.getClassLoader(), rootNew);
        System.out.printf("OLD: %d models, index hash %016x%n", oldResult.entries.size(), oldResult.hash);
        System.out.printf("NEW: %d models, index hash %016x%n", newResult.entries.size(), newResult.hash);
        System.out.println(oldResult.hash == newResult.hash ? "SAME index hash" : "DIFFERENT index hash");
        int differences = 0;
        int limit = Math.min(oldResult.entries.size(), newResult.entries.size());
        for (int i = 0; i < limit; i++) {
            if (!oldResult.entries.get(i).equals(newResult.entries.get(i))) {
                if (differences++ < 8) {
                    System.out.println("  position " + i + ": old=" + oldResult.entries.get(i) + "  new=" + newResult.entries.get(i));
                }
            }
        }
        System.out.println("entries that differ by position: " + differences);
        java.util.Set<String> a = new java.util.TreeSet<>(oldResult.entries);
        java.util.Set<String> b = new java.util.TreeSet<>(newResult.entries);
        System.out.println("same set of entries (ignoring order): " + a.equals(b));
        System.exit(0);
    }

    private record Result(long hash, List<String> entries) {
    }

    private static Result run(ClassLoader loader, Path root) throws Exception {
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);
        Class<?> type = Class.forName("rip.ysm.velocity.ModelIndex", true, loader);
        Constructor<?> constructor = type.getDeclaredConstructor(Logger.class, Path.class);
        constructor.setAccessible(true);
        Object index = constructor.newInstance(logger, root);
        Method reload = type.getDeclaredMethod("reload");
        reload.setAccessible(true);
        reload.invoke(index);
        Method hash = type.getDeclaredMethod("modelIndexHash");
        hash.setAccessible(true);
        Method list = type.getDeclaredMethod("serverModels");
        list.setAccessible(true);
        List<String> entries = new ArrayList<>();
        for (Object entry : (List<?>) list.invoke(index)) {
            Class<?> t = entry.getClass();
            entries.add(accessor(t, entry, "modelId") + " " + Long.toHexString((Long) accessor(t, entry, "hash1")) + " "
                    + Long.toHexString((Long) accessor(t, entry, "hash2")) + " auth=" + accessor(t, entry, "auth")
                    + " custom=" + accessor(t, entry, "customSkin"));
        }
        return new Result((Long) hash.invoke(index), entries);
    }

    private static Object accessor(Class<?> type, Object target, String name) throws Exception {
        Method m = type.getDeclaredMethod(name);
        m.setAccessible(true);
        return m.invoke(target);
    }

    private static Path prepare(Path models, Path work) throws IOException {
        Path root = work.resolve("config").resolve("yes_steve_model");
        for (String dir : new String[]{"built", "custom", "auth"}) {
            if (Files.isDirectory(models.resolve(dir))) {
                copyTree(models.resolve(dir), root.resolve(dir));
            }
        }
        return root;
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
}
