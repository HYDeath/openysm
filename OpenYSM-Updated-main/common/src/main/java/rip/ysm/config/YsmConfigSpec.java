package rip.ysm.config;

import dev.architectury.platform.Platform;

import java.util.ArrayDeque;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Properties;
import java.util.StringJoiner;

/**
 * Client config persisted to {@code config/yes_steve_model-client.properties}.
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

    private static Path configPath() {
        try {
            return Platform.getConfigFolder().resolve("yes_steve_model-client.properties");
        } catch (Throwable ignored) {
            return Path.of("config", "yes_steve_model-client.properties");
        }
    }

    private static synchronized void loadAll() {
        if (loaded) {
            return;
        }
        loaded = true;
        Path path = configPath();
        if (Files.isRegularFile(path)) {
            try (InputStream in = Files.newInputStream(path)) {
                VALUES.load(in);
            } catch (IOException ignored) {
            }
        }
    }

    public void save() {
        saveAll();
    }

    private static synchronized void saveAll() {
        loadAll();
        for (ConfigValue<?> value : REGISTERED_VALUES) {
            Object object = value.get();
            if (object instanceof Boolean || object instanceof Number || object instanceof String || object instanceof Enum<?>) {
                VALUES.setProperty(value.getPath(), object.toString());
            }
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

    public static class Builder {
        private final Deque<String> path = new ArrayDeque<>();

        public Builder comment(String comment) {
            return this;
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
            return new BooleanValue(key(name), defaultValue);
        }

        public IntValue defineInRange(String name, int defaultValue, int min, int max) {
            return new IntValue(key(name), defaultValue, min, max);
        }

        public DoubleValue defineInRange(String name, double defaultValue, double min, double max) {
            return new DoubleValue(key(name), defaultValue, min, max);
        }

        public <T> ConfigValue<T> define(String name, T defaultValue) {
            return new ConfigValue<>(key(name), defaultValue);
        }

        public <T extends Enum<T>> EnumValue<T> defineEnum(String name, T defaultValue) {
            return new EnumValue<>(key(name), defaultValue);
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

        @SuppressWarnings("unchecked")
        private T load(String path, T defaultValue) {
            String raw = VALUES.getProperty(path);
            if (raw == null || defaultValue == null) {
                return defaultValue;
            }
            try {
                if (defaultValue instanceof Boolean) {
                    return (T) Boolean.valueOf(raw);
                }
                if (defaultValue instanceof Integer) {
                    return (T) Integer.valueOf(raw);
                }
                if (defaultValue instanceof Double) {
                    return (T) Double.valueOf(raw);
                }
                if (defaultValue instanceof String) {
                    return (T) raw;
                }
                if (defaultValue instanceof Enum<?> enumValue) {
                    return (T) Enum.valueOf((Class) enumValue.getDeclaringClass(), raw);
                }
            } catch (Exception ignored) {
            }
            return defaultValue;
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
