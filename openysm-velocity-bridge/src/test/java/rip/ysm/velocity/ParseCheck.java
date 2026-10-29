package rip.ysm.velocity;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.stream.Stream;

/**
 * Manual tool: tries to read every .ysm in a directory the way the bridge does ({@code ModelIndex.readRawModel}).
 *
 * <pre>gradle parseCheck -PcheckDir=C:\gtmp\failing-models [-PextraClasses=&lt;dir of newer core classes&gt;]</pre>
 *
 * With {@code extraClasses} the given classes are put in front of the vendored core jar, which shows whether a newer
 * core can read the models the vendored one cannot.
 */
public final class ParseCheck {

    private ParseCheck() {
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        Logger logger = Logger.getAnonymousLogger();
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.OFF);

        Path root = Files.createTempDirectory("parsecheck").resolve("yes_steve_model");
        Class<?> type = Class.forName("rip.ysm.velocity.ModelIndex");
        Constructor<?> constructor = type.getDeclaredConstructor(Logger.class, Path.class);
        constructor.setAccessible(true);
        Object index = constructor.newInstance(logger, root);
        Method read = type.getDeclaredMethod("readRawModel", Path.class);
        read.setAccessible(true);

        Class<?> rawType = Class.forName("com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel");
        System.out.println("core: " + rawType.getProtectionDomain().getCodeSource().getLocation());

        List<Path> files;
        try (Stream<Path> stream = Files.list(dir)) {
            files = stream.filter(p -> p.getFileName().toString().endsWith(".ysm")).sorted().toList();
        }
        int ok = 0;
        for (Path file : files) {
            String name = file.getFileName().toString();
            long t0 = System.nanoTime();
            try {
                Object raw = read.invoke(index, file);
                long ms = (System.nanoTime() - t0) / 1_000_000L;
                if (raw == null) {
                    System.out.printf("NULL %-40s (%d ms)%n", name, ms);
                    continue;
                }
                Object properties = rawType.getField("properties").get(raw);
                String sha = properties == null ? null : String.valueOf(properties.getClass().getField("sha256").get(properties));
                Object format = rawType.getField("formatVersion").get(raw);
                System.out.printf("OK   %-40s format=%s sha256=%s (%d ms)%n", name, format,
                        sha == null ? "?" : sha.substring(0, Math.min(12, sha.length())), ms);
                ok++;
            } catch (InvocationTargetException e) {
                Throwable cause = e.getCause() == null ? e : e.getCause();
                System.out.printf("FAIL %-40s %s: %s%n", name, cause.getClass().getSimpleName(), cause.getMessage());
                StackTraceElement[] frames = cause.getStackTrace();
                for (int i = 0; i < Math.min(8, frames.length); i++) {
                    System.out.println("       at " + frames[i]);
                }
            }
        }
        System.out.printf("%d of %d readable%n", ok, files.size());
        System.exit(0);
    }
}
