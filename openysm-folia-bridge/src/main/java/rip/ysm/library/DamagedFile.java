package rip.ysm.library;

import java.io.IOException;
import java.nio.file.DirectoryIteratorException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/** A file that could not be read completely is kept under another name before it is written anew. */
public final class DamagedFile {

    private DamagedFile() {
    }

    /** @return the copy, beside the file; one from before when it is the same, else there would be one more at every start */
    public static Path keep(Path file) throws IOException {
        String prefix = file.getFileName() + ".damaged-";
        try (DirectoryStream<Path> copies = Files.newDirectoryStream(file.toAbsolutePath().getParent(), path -> path.getFileName().toString().startsWith(prefix))) {
            for (Path copy : copies) {
                if (Files.isRegularFile(copy) && isSame(file, copy)) {
                    return copy;
                }
            }
        } catch (DirectoryIteratorException e) {
            throw e.getCause();
        }
        String name = prefix + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"));
        Path copy = file.resolveSibling(name);
        for (int i = 2; Files.exists(copy); i++) {
            copy = file.resolveSibling(name + "-" + i);
        }
        return Files.copy(file, copy);
    }

    private static boolean isSame(Path file, Path copy) {
        try {
            return Files.mismatch(file, copy) == -1L;
        } catch (IOException e) {
            return false; // it cannot be read, so it is of no use
        }
    }
}
