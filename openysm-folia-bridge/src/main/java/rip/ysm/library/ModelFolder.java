package rip.ysm.library;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.logging.Logger;

/**
 * The model files below a folder. While it is looked through, somebody may be copying files into it: names that are gone again are
 * passed over, and what could not be seen is said, because a model must not be taken for deleted then.
 */
public final class ModelFolder {

    private static final int TRIES = 3;

    /**
     * @param path     a .ysm file, or the ysm.json in a folder
     * @param modified the last change of the file; of all files in the folder of a ysm.json
     * @param size     of all of them together
     * @param whole    false: something in the folder of a ysm.json could not be looked at, so the two numbers are not those of the model
     */
    public record Found(Path path, long modified, long size, boolean whole) {
    }

    /** @param complete false: something in the folder could not be looked at */
    public record Scan(List<Found> models, boolean complete) {
    }

    private record Seen(Path path, long modified, long size) {
    }

    private record Unseen(Path path, String why) {
    }

    private ModelFolder() {
    }

    /** Sorted by path. A folder that is not there is empty. */
    public static Scan scan(Path base, Logger logger) {
        for (int attempt = 1; ; attempt++) {
            List<Unseen> unseen = new ArrayList<>();
            List<Found> models = Files.isDirectory(base) ? scanOnce(base, unseen) : List.of();
            if (unseen.isEmpty() || attempt == TRIES) {
                if (!unseen.isEmpty()) {
                    logger.warning("Not all of the models in " + base + " could be seen: " + unseen.getFirst().why()
                            + (unseen.size() == 1 ? "" : " and " + (unseen.size() - 1) + " more"));
                }
                return new Scan(models, unseen.isEmpty());
            }
            try {
                Thread.sleep(200L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Scan(models, false);
            }
        }
    }

    /** All folders below this one that can be seen, in the order of their paths. */
    public static List<Path> foldersIn(Path base) {
        List<Path> folders = new ArrayList<>();
        if (Files.isDirectory(base)) {
            try {
                Files.walkFileTree(base, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path folder, BasicFileAttributes attributes) {
                        if (!folder.equals(base)) {
                            folders.add(folder);
                        }
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFileFailed(Path file, IOException e) {
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult postVisitDirectory(Path folder, IOException e) {
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                throw new UncheckedIOException(e); // the visitor passes none on
            }
        }
        folders.sort(null);
        return folders;
    }

    private static List<Found> scanOnce(Path base, List<Unseen> unseen) {
        TreeMap<String, Seen> files = new TreeMap<>();
        try {
            Files.walkFileTree(base, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
                    try {
                        BasicFileAttributes real = attributes.isSymbolicLink() ? Files.readAttributes(file, BasicFileAttributes.class) : attributes;
                        if (real.isRegularFile()) {
                            files.put(base.relativize(file).toString().replace('\\', '/'), new Seen(file, real.lastModifiedTime().toMillis(), real.size()));
                        }
                    } catch (IOException e) {
                        return visitFileFailed(file, e);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    if (!(e instanceof NoSuchFileException)) {
                        unseen.add(new Unseen(file, e.toString()));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult postVisitDirectory(Path folder, IOException e) {
                    return e == null ? FileVisitResult.CONTINUE : visitFileFailed(folder, e);
                }
            });
        } catch (IOException e) {
            unseen.add(new Unseen(base, e.toString()));
        }
        List<Found> models = new ArrayList<>();
        files.forEach((name, file) -> {
            if (name.equals("ysm.json") || name.endsWith("/ysm.json")) {
                String folder = name.substring(0, name.length() - "ysm.json".length());
                long modified = 0L;
                long size = 0L;
                for (Map.Entry<String, Seen> part : files.tailMap(folder, true).entrySet()) {
                    if (!part.getKey().startsWith(folder)) {
                        break;
                    }
                    modified = Math.max(modified, part.getValue().modified());
                    size += part.getValue().size();
                }
                Path of = file.path().getParent();
                models.add(new Found(file.path(), modified, size, unseen.stream().noneMatch(part -> part.path().startsWith(of))));
            } else if (name.endsWith(".ysm")) {
                models.add(new Found(file.path(), file.modified(), file.size(), true));
            }
        });
        return models;
    }
}
