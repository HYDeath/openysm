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
 * Manual tool: times {@code ModelIndex.reload()} on a copy of a real model directory.
 *
 * <pre>gradle reloadTiming -PmodelsDir=C:\gtmp\ysm-models [-PoldJar=&lt;previous bridge jar&gt;]</pre>
 *
 * The directory holds {@code built}, {@code custom} and (optionally) {@code auth}. Nothing in it is modified: every
 * measurement works on a private copy. The scenarios are what an operator does to a live proxy:
 * first start, /ysmbridge reload with nothing changed, a proxy restart, one new model, one removed model.
 */
public final class ReloadTiming {

    private ReloadTiming() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: ReloadTiming <dir with built/custom/auth>");
            System.exit(2);
        }
        Path models = Path.of(args[0]);
        String oldJar = System.getProperty("oldJar");
        if (oldJar != null && !oldJar.isBlank()) {
            try {
                measure("OLD", BridgeHarness.childFirstLoader(Path.of(oldJar)), models);
            } catch (Throwable t) {
                System.out.println("OLD  could not be measured: " + t);
            }
        }
        measure("NEW", ReloadTiming.class.getClassLoader(), models);
        System.exit(0);
    }

    private static void measure(String label, ClassLoader loader, Path models) throws Exception {
        Path work = Files.createTempDirectory("reload-" + label.toLowerCase());
        Path root = work.resolve("config").resolve("yes_steve_model");
        for (String dir : new String[]{"built", "custom", "auth"}) {
            if (Files.isDirectory(models.resolve(dir))) {
                copyTree(models.resolve(dir), root.resolve(dir));
            }
        }
        long files = countFiles(root);
        System.out.printf("%s  working copy: %d files%n", label, files);

        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);

        Class<?> type = Class.forName("rip.ysm.velocity.ModelIndex", true, loader);
        Constructor<?> constructor = type.getDeclaredConstructor(Logger.class, Path.class);
        constructor.setAccessible(true);
        Method reload = type.getDeclaredMethod("reload");
        reload.setAccessible(true);
        Method lastReport = null;
        try {
            lastReport = type.getDeclaredMethod("lastReport");
            lastReport.setAccessible(true);
        } catch (NoSuchMethodException ignored) {
        }
        Method serverModels = type.getDeclaredMethod("serverModels");
        serverModels.setAccessible(true);

        Object index = constructor.newInstance(logger, root);
        step(label, "first start (nothing cached)", index, reload, lastReport, serverModels);
        step(label, "reload, nothing changed", index, reload, lastReport, serverModels);
        index = constructor.newInstance(logger, root);
        step(label, "proxy restart (caches on disk)", index, reload, lastReport, serverModels);

        Path sample = firstModel(root);
        if (sample != null) {
            Path copy = root.resolve("custom").resolve("_timing_copy.ysm");
            Files.createDirectories(copy.getParent());
            Files.copy(sample, copy, StandardCopyOption.REPLACE_EXISTING);
            step(label, "one model added", index, reload, lastReport, serverModels);
            Files.delete(copy);
            step(label, "one model removed", index, reload, lastReport, serverModels);
        }
        deleteTree(work);
    }

    private static void step(String label, String what, Object index, Method reload, Method lastReport, Method serverModels) throws Exception {
        long t0 = System.nanoTime();
        reload.invoke(index);
        long ms = (System.nanoTime() - t0) / 1_000_000L;
        int models = ((List<?>) serverModels.invoke(index)).size();
        String detail = "";
        if (lastReport != null) {
            Object report = lastReport.invoke(index);
            if (report != null) {
                detail = "   " + report;
            }
        }
        System.out.printf("%s  %-34s %7d ms   (%d models)%s%n", label, what, ms, models, detail);
    }

    private static Path firstModel(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root.resolve("custom"))) {
            return stream.filter(p -> p.getFileName().toString().endsWith(".ysm") && Files.isRegularFile(p))
                    .filter(p -> {
                        try {
                            return Files.size(p) < 3_000_000L;
                        } catch (IOException e) {
                            return false;
                        }
                    })
                    .findFirst().orElse(null);
        }
    }

    private static long countFiles(Path root) throws IOException {
        try (Stream<Path> stream = Files.walk(root)) {
            return stream.filter(Files::isRegularFile).count();
        }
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
