package rip.ysm.velocity;

import org.slf4j.Logger;
import rip.ysm.library.DamagedFile;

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
import java.util.function.Supplier;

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
    /** The file has rows that could not be read, and there is no copy of it yet. */
    private boolean copyNeeded;
    /** The file is there, but it could not be opened at the start. It is tried again until that works, and nothing is saved before. */
    private boolean unread;
    /** It was taken away before it could be read. Whoever did that may bring it back, and then it counts. */
    private boolean missed;
    /** What the file was like after it was written here, once it is missed. */
    private Object written;
    /** So long after its last change a file that is brought back is taken for whole. An upload may write it in place. */
    private static final long SETTLED_MILLIS = 3_000L;
    private volatile boolean closing;
    private volatile Supplier<String> defaultModel = () -> null;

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

    /** What a player gets who has nothing stored. */
    void setDefaultModel(Supplier<String> defaultModel) {
        this.defaultModel = defaultModel;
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

    synchronized void load() {
        if (Files.notExists(file)) {
            missed |= unread;
            unread = false;
            return;
        }
        if (missed) {
            dirty.set(true); // who came meanwhile may not be in it
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
            unread = false;
            missed = false;
        } catch (IOException e) {
            if (!unread) {
                logger.warn("[OpenYSM] {} cannot be read ({}). It is tried again, and nothing is saved until then", file, e.toString());
            }
            unread = true;
            return;
        }
        int loaded = 0;
        int skipped = 0;
        try {
            String text = new String(bytes, StandardCharsets.UTF_8);
            Properties props = new Properties();
            try {
                props.load(new java.io.StringReader(text));
            } catch (IllegalArgumentException e) { // then line by line: one broken row must not take the others down with it
                props.clear();
                for (String line : text.split("\\R")) {
                    try {
                        props.load(new java.io.StringReader(line));
                    } catch (IllegalArgumentException broken) {
                        skipped++;
                    }
                }
            }
            copyNeeded = !java.util.Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8)); // not all of it is text
            for (String key : props.stringPropertyNames()) {
                try {
                    PersistedState state = parse(key, props.getProperty(key));
                    if (state == null) {
                        skipped++;
                        continue;
                    }
                    // who joined before the file could be read: the default model was only put on them, anything else they chose
                    copyNeeded |= state != states.merge(UUID.fromString(key), state,
                            (known, stored) -> known.modelId == null || known.modelId.equals(defaultModel.get()) ? stored : known);
                    loaded++;
                } catch (RuntimeException e) {
                    skipped++;
                }
            }
            logger.info("[OpenYSM] Loaded {} persisted player states{}", loaded, skipped > 0 ? " (" + skipped + " unreadable rows skipped)" : "");
            copyNeeded |= skipped > 0;
        } catch (Exception e) {
            copyNeeded = true;
            logger.warn("[OpenYSM] Failed to load persisted player states: {}", e.toString());
        }
        try {
            keepCopy();
        } catch (IOException e) {
            logger.warn("[OpenYSM] {} is damaged and cannot be copied ({}); nothing is saved until it can be", file, e.toString());
        }
    }

    /** What could not be read is not written again, so it must stay somewhere. */
    private void keepCopy() throws IOException {
        if (copyNeeded) {
            Path copy = DamagedFile.keep(file);
            copyNeeded = false;
            logger.warn("[OpenYSM] {} could not be read completely; it is kept as {}", file.getFileName(), copy.getFileName());
        }
    }

    private static PersistedState parse(String key, String raw) {
        UUID.fromString(key);
        // -1 keeps trailing empty fields (older 2-field rows still parse fine)
        String[] parts = raw.split("\t", -1);
        if (parts.length < 2 || parts[0].isEmpty()) { // an empty texture name is written by save(), too: the clients take the first one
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
        s.clientLocal = parts.length >= 6 && parts[5].equals("local");
        if (parts.length >= 5 && !parts[4].isEmpty()) {
            String expr = new String(Base64.getDecoder().decode(parts[4]), StandardCharsets.UTF_8);
            s.replaceExpressions(java.util.Arrays.asList(expr.split("\n")));
        }
        return s;
    }

    private boolean isBroughtBack() {
        return missed && Files.exists(file) && !lookOfTheFile().equals(written);
    }

    private boolean isStillComing() {
        try {
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(file).toMillis();
            return age >= 0L && age < SETTLED_MILLIS;
        } catch (IOException e) {
            return false;
        }
    }

    private Object lookOfTheFile() {
        try {
            var now = Files.readAttributes(file, java.nio.file.attribute.BasicFileAttributes.class);
            return java.util.Arrays.asList(now.size(), now.lastModifiedTime(), now.fileKey());
        } catch (IOException e) {
            return "";
        }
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
        if (unread || isBroughtBack() && (closing || !isStillComing())) {
            load();
        }
        if (!unread && isBroughtBack() || !dirty.compareAndSet(true, false)) {
            return;
        }
        if (unread) { // else the few players of now would take the place of all
            throw new IOException("the states from before cannot be read yet");
        }
        keepCopy();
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
                    modelId + "\t" + textureId + "\t" + s.modelHashId + "\t" + molangB64 + "\t" + exprB64 + (s.clientLocal ? "\tlocal" : ""));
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
        written = missed ? lookOfTheFile() : null;
        lastWrittenRows = rows;
        writeCount++;
    }

    @Override
    public void close() {
        writer.shutdown();
        closing = true;
        try {
            flushNow();
        } catch (Throwable t) {
            logger.warn("[OpenYSM] Final player state write failed: {}", t.toString());
        }
    }
}
