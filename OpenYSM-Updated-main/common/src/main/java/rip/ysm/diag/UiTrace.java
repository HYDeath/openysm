package rip.ysm.diag;

import com.mojang.blaze3d.systems.RenderSystem;
import dev.architectury.platform.Platform;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * Append-only UI trace that fsyncs every line. A native client death leaves the last event on disk.
 * Disable with {@code -Dysm.trace=false}.
 */
public final class UiTrace {
    private static final boolean ENABLED = !"false".equalsIgnoreCase(System.getProperty("ysm.trace", "true"));
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");
    private static final Object LOCK = new Object();
    private static volatile Path file;

    private UiTrace() {
    }

    public static void startup() {
        String backend = "unknown";
        boolean openGl = true;
        try {
            Object device = RenderSystem.tryGetDevice();
            if (device != null) {
                backend = rip.ysm.compat.mc.McClient.backendName(device);
            }
            openGl = rip.ysm.compat.mc.McClient.isOpenGlBackend();
        } catch (Throwable failure) {
            backend = "error:" + failure.getClass().getSimpleName();
        }
        event("startup backend=" + backend + " openGl=" + openGl + " java=" + System.getProperty("java.version"));
    }

    public static void event(String message) {
        if (!ENABLED || message == null) {
            return;
        }
        String line = LocalDateTime.now().format(TIME) + " " + message + System.lineSeparator();
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        synchronized (LOCK) {
            try {
                Path path = logFile();
                Files.createDirectories(path.getParent());
                try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)) {
                    channel.write(ByteBuffer.wrap(bytes));
                    channel.force(true);
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static Path logFile() {
        Path path = file;
        if (path == null) {
            path = Platform.getGameFolder().resolve("logs").resolve("ysm-ui-trace.log");
            file = path;
        }
        return path;
    }
}
