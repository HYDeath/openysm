package rip.ysm.library;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Predicate;
import java.util.logging.Logger;
import java.util.stream.Stream;

/** The folder {@code cache/server} with what clients download: one file per model. */
public final class CacheFolder {

    private CacheFolder() {
    }

    public static String fileName(long hash1, long hash2) {
        return String.format("%016x%016x", hash1, hash2);
    }

    /** A crash in the middle of a write must never leave a file that is cut off. */
    public static void write(Path target, byte[] data) throws IOException {
        Files.createDirectories(target.getParent());
        Path written = target.resolveSibling(target.getFileName() + "." + Thread.currentThread().threadId() + ".tmp");
        try {
            Files.write(written, data);
            try {
                Files.move(written, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException e) {
                Files.move(written, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(written);
        }
    }

    /**
     * Deletes the cache files that nobody needs, and what an interrupted write left there an hour ago or more. Other files in the
     * folder are not touched.
     *
     * @return how many files, and their bytes
     */
    public static long[] clean(Path folder, Predicate<String> needed, Logger logger) {
        long count = 0L;
        long bytes = 0L;
        if (!Files.isDirectory(folder)) {
            return new long[2];
        }
        try (Stream<Path> files = Files.list(folder)) {
            for (Path file : (Iterable<Path>) files::iterator) {
                String name = file.getFileName().toString();
                boolean cache = name.matches("[0-9a-f]{32}");
                if (!Files.isRegularFile(file) || (cache ? needed.test(name) : !name.matches("[0-9a-f]{32}(\\.\\d+)?\\.tmp"))) {
                    continue;
                }
                try {
                    if (!cache && System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis() < 3_600_000L) {
                        continue;
                    }
                    long size = Files.size(file);
                    Files.delete(file);
                    count++;
                    bytes += size;
                } catch (IOException e) {
                    logger.warning("Could not delete the cache file " + name + ": " + e.getMessage());
                }
            }
        } catch (IOException | java.io.UncheckedIOException e) {
            logger.warning("Could not list " + folder + ": " + e.getMessage());
        }
        return new long[]{count, bytes};
    }
}
