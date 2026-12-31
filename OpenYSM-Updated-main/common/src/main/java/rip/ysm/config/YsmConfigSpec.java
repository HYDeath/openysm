package rip.ysm.config;

import dev.architectury.platform.Platform;
import net.fabricmc.api.EnvType;
import org.apache.logging.log4j.LogManager;

import java.util.ArrayDeque;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.StringJoiner;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Options persisted to {@code config/yes_steve_model-client.properties}, or on a dedicated server to
 * {@code config/yes_steve_model-server.properties}, which is written with the defaults at the first start.
 *
 * This used to live in {@code net.minecraftforge.common.ForgeConfigSpec}. Modpacks that also
 * ship Forge Config API Port load that mod's real class first, and its {@code set()} throws
 * when no Config object was assigned (OpenYSM's registration is a no-op). Keeping the shim in
 * our own package means the pack's Forge Config API Port can no longer shadow it.
 */
public class YsmConfigSpec {

    private static final Properties VALUES = new Properties();
    private static final List<ConfigValue<?>> REGISTERED_VALUES = new ArrayList<>();
    private static boolean loaded;
    private static final Pattern LIST_ENTRY = Pattern.compile("\\s*(?:\"([^\"]*)\"|'([^']*)'|([^,]*))\\s*(?:,|$)");
    /** Where a value of the file that is not used as it stands is told. */
    static Consumer<String> report = LogManager.getLogger("yes_steve_model")::warn;

    private static Path configPath() {
        try {
            return Platform.getConfigFolder().resolve(Platform.getEnv() == EnvType.SERVER ? "yes_steve_model-server.properties" : "yes_steve_model-client.properties");
        } catch (Throwable ignored) {
            return Path.of("config", "yes_steve_model-client.properties");
        }
    }

    /** A dedicated server has no page for its options: put them into a file with a line about each. A file that is there stays as it is. */
    public static void writeServerFile(ConfigValue<?>... values) {
        writeOnce(configPath(), values);
    }

    static void writeOnce(Path path, ConfigValue<?>... values) {
        if (Files.exists(path)) {
            return;
        }
        StringBuilder text = new StringBuilder("# Yes Steve Model, options of this server. Restart the server after a change.\n");
        for (ConfigValue<?> value : values) {
            text.append('\n');
            for (String line : value.comments) {
                text.append("# ").append(line).append('\n');
            }
            text.append(value.getPath()).append('=').append(value.get()).append('\n');
        }
        try {
            Files.createDirectories(path.toAbsolutePath().getParent());
            Files.writeString(path, text);
        } catch (IOException ignored) { // the defaults hold without a file as well
        }
    }

    private static synchronized void loadAll() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path path = configPath();
        if (!Files.exists(path)) { // a server that was given its options in the file of the client keeps them
            path = path.resolveSibling("yes_steve_model-client.properties");
        }
        if (Files.isRegularFile(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                VALUES.load(new InputStreamReader(in, StandardCharsets.UTF_8)); // names of models typed by hand
            } catch (IOException | IllegalArgumentException ignored) {
            }
        }
    }

    public void save() {
        saveAll();
    }

    private static synchronized void saveAll() {
        loadAll();
        for (ConfigValue<?> value : REGISTERED_VALUES) {
            put(VALUES, value.getPath(), value.get());
        }
        try {
            Path path = configPath();
            Files.createDirectories(path.getParent());
            try (OutputStream out = Files.newOutputStream(path)) {
                VALUES.store(out, "Yes Steve Model client config");
            }
        } catch (IOException ignored) {
        }
    }

    static void put(Properties values, String path, Object object) {
        if (object instanceof Boolean || object instanceof Number || object instanceof String || object instanceof Enum<?>) {
            values.setProperty(path, object.toString());
        } else if (object instanceof List<?> list) {
            if (list.isEmpty()) {
                values.remove(path);
            } else {
                values.setProperty(path, String.join(",", list.stream().map(String::valueOf).map(entry -> entry.contains(",") ? '"' + entry + '"' : entry).toList()));
            }
        }
    }

    /** The text of the file as a value of the kind of the default; the default itself when the text is none. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    static <T> T read(String path, String text, T defaultValue) {
        String raw = text.trim();
        try {
            if (defaultValue instanceof Boolean) {
                if (raw.equalsIgnoreCase("true") || raw.equalsIgnoreCase("false")) {
                    return (T) Boolean.valueOf(raw);
                }
            } else if (defaultValue instanceof Integer) {
                return (T) Integer.valueOf(raw);
            } else if (defaultValue instanceof Double) {
                Double number = Double.valueOf(raw);
                if (!number.isNaN()) {
                    return (T) number;
                }
            } else if (defaultValue instanceof String) {
                return (T) raw;
            } else if (defaultValue instanceof List<?>) {
                return (T) readList(raw);
            } else if (defaultValue instanceof Enum<?> enumValue) {
                return (T) Enum.valueOf((Class) enumValue.getDeclaringClass(), raw.toUpperCase(Locale.ROOT));
            }
        } catch (IllegalArgumentException ignored) {
        }
        tell(path, raw, defaultValue);
        return defaultValue;
    }

    /** Both ways of writing: a, b and ["a", "b"]. */
    private static List<String> readList(String raw) {
        if (raw.startsWith("[") && raw.endsWith("]")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        List<String> entries = new ArrayList<>();
        Matcher matcher = LIST_ENTRY.matcher(raw);
        while (matcher.lookingAt()) {
            String entry = matcher.group(1) != null ? matcher.group(1) : matcher.group(2) != null ? matcher.group(2) : matcher.group(3);
            if (!entry.isBlank()) {
                entries.add(entry.trim());
            }
            if (matcher.end() == raw.length()) {
                break;
            }
            matcher.region(matcher.end(), raw.length());
        }
        return List.copyOf(entries);
    }

    private static void tell(String path, Object text, Object used) {
        report.accept("[YSM] option " + path + ": \"" + text + "\" in the file cannot be used, " + used + " is used instead");
    }

    public static class Builder {
        private final Deque<String> path = new ArrayDeque<>();
        private final List<String> comments = new ArrayList<>();

        /** Belongs to the option defined next. */
        public Builder comment(String comment) {
            comments.add(comment);
            return this;
        }

        private <V extends ConfigValue<?>> V commented(V value) {
            ((ConfigValue<?>) value).comments = List.copyOf(comments);
            comments.clear();
            return value;
        }

        public Builder push(String name) {
            path.addLast(name);
            return this;
        }

        public Builder pop() {
            if (!path.isEmpty()) {
                path.removeLast();
            }
            return this;
        }

        public BooleanValue define(String name, boolean defaultValue) {
            return commented(new BooleanValue(key(name), defaultValue));
        }

        public IntValue defineInRange(String name, int defaultValue, int min, int max) {
            return commented(new IntValue(key(name), defaultValue, min, max));
        }

        public DoubleValue defineInRange(String name, double defaultValue, double min, double max) {
            return commented(new DoubleValue(key(name), defaultValue, min, max));
        }

        public <T> ConfigValue<T> define(String name, T defaultValue) {
            return commented(new ConfigValue<>(key(name), defaultValue));
        }

        public <T extends Enum<T>> EnumValue<T> defineEnum(String name, T defaultValue) {
            return commented(new EnumValue<>(key(name), defaultValue));
        }

        public YsmConfigSpec build() {
            return new YsmConfigSpec();
        }

        private String key(String name) {
            if (path.isEmpty()) {
                return name;
            }
            StringJoiner joiner = new StringJoiner(".");
            for (String part : path) {
                joiner.add(part);
            }
            joiner.add(name);
            return joiner.toString();
        }
    }

    public static class ConfigValue<T> {
        private final String path;
        private T value;
        private List<String> comments = List.of();

        public ConfigValue(String path, T defaultValue) {
            this.path = path;
            loadAll();
            this.value = load(path, defaultValue);
            synchronized (REGISTERED_VALUES) {
                REGISTERED_VALUES.add(this);
            }
        }

        public T get() {
            return value;
        }

        public void set(T value) {
            this.value = value;
            // Persist immediately so option screens that only call set() (without an explicit save())
            // don't silently lose the change on the next restart.
            saveAll();
        }

        public String getPath() {
            return path;
        }

        public void save() {
            saveAll();
        }

        private T load(String path, T defaultValue) {
            String raw = VALUES.getProperty(path);
            return raw == null || defaultValue == null ? defaultValue : read(path, raw, defaultValue);
        }

        /** What came out of the file can be outside the range. */
        void bringBack(T inRange) {
            if (!value.equals(inRange)) {
                tell(path, value, inRange);
                value = inRange;
            }
        }
    }

    public static class BooleanValue extends ConfigValue<Boolean> {
        public BooleanValue(String path, boolean defaultValue) {
            super(path, defaultValue);
        }
    }

    public static class IntValue extends ConfigValue<Integer> {
        private final int min;
        private final int max;

        public IntValue(String path, int defaultValue, int min, int max) {
            super(path, defaultValue);
            this.min = min;
            this.max = max;
            bringBack(Math.max(min, Math.min(max, get())));
        }

        @Override
        public void set(Integer value) {
            super.set(Math.max(min, Math.min(max, value)));
        }
    }

    public static class DoubleValue extends ConfigValue<Double> {
        private final double min;
        private final double max;

        public DoubleValue(String path, double defaultValue, double min, double max) {
            super(path, defaultValue);
            this.min = min;
            this.max = max;
            bringBack(Math.max(min, Math.min(max, get())));
        }

        @Override
        public void set(Double value) {
            super.set(Math.max(min, Math.min(max, value)));
        }
    }

    public static class EnumValue<T extends Enum<T>> extends ConfigValue<T> {
        public EnumValue(String path, T defaultValue) {
            super(path, defaultValue);
        }
    }
}
