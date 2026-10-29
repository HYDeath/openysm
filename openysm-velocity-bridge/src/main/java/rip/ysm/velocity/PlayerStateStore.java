package rip.ysm.velocity;

import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds every player's {@link PersistedState} and writes them to {@code player-states.properties}.
 *
 * <p>The file format is unchanged (one line per uuid:
 * {@code <uuid> = <modelId>\t<textureId>\t<modelHashId>\t<molangB64>\t<expressionsB64>}) so an older
 * bridge jar can still read it after a rollback.</p>
 *
 * <p>Writing used to happen synchronously inside the packet handler, rewriting the whole file for
 * every molang or model packet of every player. It is now a dirty flag that a single background
 * thread turns into one atomic write (temp file + move) every couple of seconds, plus a final flush
 * on shutdown.</p>
 */
final class PlayerStateStore implements AutoCloseable {

    private final Path file;
    private final Logger logger;
    private final ConcurrentHashMap<UUID, PersistedState> states = new ConcurrentHashMap<>();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final ScheduledExecutorService writer;
    private volatile long lastFailureLogMillis;
    private volatile int lastWrittenRows;
    private volatile long writeCount;

    PlayerStateStore(Path file, Logger logger, long flushIntervalMillis) {
        this.file = file;
        this.logger = logger;
        this.writer = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "OpenYSM-Velocity-State-Writer");
            t.setDaemon(true);
            return t;
        });
        long interval = Math.max(250L, flushIntervalMillis);
        this.writer.scheduleWithFixedDelay(this::flushQuietly, interval, interval, TimeUnit.MILLISECONDS);
    }

    Map<UUID, PersistedState> states() {
        return states;
    }

    int lastWrittenRows() {
        return lastWrittenRows;
    }

    long writeCount() {
        return writeCount;
    }

    void markDirty() {
        dirty.set(true);
    }

    void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        int loaded = 0;
        int skipped = 0;
        try (var in = Files.newBufferedReader(file)) {
            Properties props = new Properties();
            props.load(in);
            for (String key : props.stringPropertyNames()) {
                try {
                    PersistedState state = parse(key, props.getProperty(key));
                    if (state == null) {
                        skipped++;
                        continue;
                    }
                    states.put(UUID.fromString(key), state);
                    loaded++;
                } catch (RuntimeException e) {
                    // one broken row must not take the rest of the file down with it
                    skipped++;
                }
            }
            logger.info("[OpenYSM] Loaded {} persisted player states{}", loaded, skipped > 0 ? " (" + skipped + " unreadable rows skipped)" : "");
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to load persisted player states: {}", e.getMessage());
        }
    }

    private static PersistedState parse(String key, String raw) {
        UUID.fromString(key);
        // -1 keeps trailing empty fields (older 2-field rows still parse fine)
        String[] parts = raw.split("\t", -1);
        if (parts.length < 2 || parts[0].isEmpty() || parts[1].isEmpty()) {
            return null;
        }
        PersistedState s = new PersistedState();
        s.modelId = parts[0];
        s.textureId = parts[1];
        if (parts.length >= 3) {
            try {
                s.modelHashId = Integer.parseInt(parts[2]);
            } catch (NumberFormatException ignored) {
            }
        }
        if (parts.length >= 4 && !parts[3].isEmpty()) {
            String molang = new String(Base64.getDecoder().decode(parts[3]), StandardCharsets.UTF_8);
            for (String line : molang.split("\n")) {
                int eq = line.lastIndexOf('=');
                if (eq > 0) {
                    try {
                        s.putMolangVar(line.substring(0, eq), Float.parseFloat(line.substring(eq + 1)));
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }
        if (parts.length >= 5 && !parts[4].isEmpty()) {
            String expr = new String(Base64.getDecoder().decode(parts[4]), StandardCharsets.UTF_8);
            s.replaceExpressions(java.util.Arrays.asList(expr.split("\n")));
        }
        return s;
    }

    private void flushQuietly() {
        try {
            flushNow();
        } catch (Throwable t) {
            long now = System.currentTimeMillis();
            if (now - lastFailureLogMillis > 60_000L) {
                lastFailureLogMillis = now;
                logger.warn("[OpenYSM] Failed to write player states: {}", t.toString());
            }
            dirty.set(true);
        }
    }

    /** Writes the file now if anything changed since the last write. Safe to call from any thread. */
    synchronized void flushNow() throws IOException {
        if (!dirty.compareAndSet(true, false)) {
            return;
        }
        Properties props = new Properties();
        int rows = 0;
        for (Map.Entry<UUID, PersistedState> e : states.entrySet()) {
            PersistedState s = e.getValue();
            String modelId = s.modelId;
            String textureId = s.textureId;
            if (modelId == null || textureId == null) {
                continue;
            }
            StringBuilder molang = new StringBuilder();
            for (Map.Entry<String, Float> v : s.molangVars.entrySet()) {
                if (molang.length() > 0) {
                    molang.append('\n');
                }
                molang.append(v.getKey()).append('=').append(v.getValue());
            }
            StringBuilder expr = new StringBuilder();
            for (String x : s.expressionsSnapshot()) {
                if (expr.length() > 0) {
                    expr.append('\n');
                }
                expr.append(x);
            }
            String molangB64 = Base64.getEncoder().encodeToString(molang.toString().getBytes(StandardCharsets.UTF_8));
            String exprB64 = Base64.getEncoder().encodeToString(expr.toString().getBytes(StandardCharsets.UTF_8));
            props.setProperty(e.getKey().toString(),
                    modelId + "\t" + textureId + "\t" + s.modelHashId + "\t" + molangB64 + "\t" + exprB64);
            rows++;
        }
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (var out = Files.newBufferedWriter(tmp)) {
            props.store(out, "OpenYSM player states");
        }
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        lastWrittenRows = rows;
        writeCount++;
    }

    @Override
    public void close() {
        writer.shutdown();
        try {
            flushNow();
        } catch (Throwable t) {
            logger.warn("[OpenYSM] Final player state write failed: {}", t.toString());
        }
    }
}
