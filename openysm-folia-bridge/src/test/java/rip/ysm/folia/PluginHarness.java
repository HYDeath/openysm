package rip.ysm.folia;

import io.papermc.paper.plugin.configuration.PluginMeta;
import io.papermc.paper.plugin.provider.classloader.ConfiguredPluginClassLoader;
import io.papermc.paper.plugin.provider.classloader.PluginClassLoaderGroup;
import io.papermc.paper.threadedregions.scheduler.EntityScheduler;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.Server;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.plugin.PluginDescriptionFile;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;

import java.io.ByteArrayOutputStream;
import java.io.StringReader;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/** The real plugin class on a pretended server: players, their schedulers and a clock that only moves with {@link #tick}. */
final class PluginHarness implements AutoCloseable {

    static final String CHANNEL = "yes_steve_model:2_6_0";
    private static volatile PluginHarness current;

    /** One YSM packet that a player's client got. {@code text}: the script, or the model id. */
    record Received(long tick, int packet, int entityId, String text) { }

    final class FakePlayer {
        final UUID id;
        final String name;
        final int entityId = ++lastEntityId;
        final Player player;
        volatile boolean online = true;
        volatile boolean op;
        volatile boolean flying;
        volatile double health = 20.0d;
        /** What the connection holds back and the client has not taken; it takes {@link #bytesPerTick} of it in a tick. */
        volatile long waiting;
        volatile long mostWaiting;
        volatile long bytesPerTick = Long.MAX_VALUE;
        final List<String> chat = new CopyOnWriteArrayList<>();
        final java.util.Set<String> permissions = java.util.concurrent.ConcurrentHashMap.newKeySet();
        /** A permission plugin with rules of its own. */
        volatile java.util.function.Predicate<String> rights = node -> false;
        /** Like in a server, where the API does not show the connection. */
        volatile boolean connectionKnown = true;
        private final Handle handle = new Handle(new Listener(new Connection(fake(io.netty.channel.Channel.class, (method, args) -> switch (method.getName()) {
            case "isWritable" -> waiting < 65_536L;
            default -> throw new UnsupportedOperationException(method.toString());
        }))));
        final List<Received> received = new CopyOnWriteArrayList<>();
        /** The packets about uploads and reviews, whole. */
        final List<byte[]> uploadPackets = new CopyOnWriteArrayList<>();
        final java.util.concurrent.atomic.AtomicLong bytes = new java.util.concurrent.atomic.AtomicLong();

        private FakePlayer(String name) {
            this.name = name;
            this.id = UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
            EntityScheduler scheduler = fake(EntityScheduler.class, (method, args) -> switch (method.getName()) {
                case "run" -> schedule((Consumer<ScheduledTask>) args[1], 1L);
                case "runDelayed" -> schedule((Consumer<ScheduledTask>) args[1], (long) args[3]);
                default -> throw new UnsupportedOperationException(method.toString());
            });
            this.player = fake(CraftPlayer.class, (method, args) -> switch (method.getName()) {
                case "getHandle" -> connectionKnown ? handle : null;
                case "getUniqueId" -> id;
                case "getName" -> name;
                case "getEntityId" -> entityId;
                case "isOnline" -> online;
                case "isOp" -> op;
                case "hasPermission" -> op || permissions.contains(args[0]) || args[0] instanceof String node && rights.test(node);
                case "getTrackedBy" -> players.stream().filter(viewer -> viewer != this && viewer.online && sees.test(viewer, this)).map(viewer -> viewer.player).collect(java.util.stream.Collectors.toSet());
                case "isTrackedBy" -> players.stream().anyMatch(viewer -> viewer != this && viewer.online && viewer.player == args[0] && sees.test(viewer, this));
                case "isFlying" -> flying;
                case "getHealth" -> health;
                case "sendMessage" -> chat.add(String.valueOf(args[0]));
                case "getScheduler" -> scheduler;
                case "sendPluginMessage" -> {
                    byte[] data = (byte[]) args[2];
                    waiting += data.length;
                    bytes.addAndGet(data.length);
                    mostWaiting = Math.max(mostWaiting, waiting);
                    receive(data);
                    yield null;
                }
                default -> null;
            });
        }

        private void receive(byte[] data) throws Exception {
            byte[] inner = (byte[]) call("unwrap", new Class<?>[]{byte[].class}, (Object) data);
            int[] at = {1};
            int packet = inner[0] & 0xFF;
            int entity = -1;
            String text = "";
            if (packet == 3) {
                varInt(inner, at);
                entity = varInt(inner, at);
                text = utf(inner, at);
            } else if (packet == 4) {
                entity = varInt(inner, at);
                text = utf(inner, at);
            } else if (packet == 1) {
                modelSync.accept(this, java.util.Arrays.copyOfRange(inner, 1, inner.length));
            } else if (packet == 21 || packet == 25) {
                entity = varInt(inner, at);
                if (packet == 21 && inner[at[0]] == 16 && inner[at[0] + 1] == 0) { // 4096: the variables of a model
                    java.nio.ByteBuffer rest = java.nio.ByteBuffer.wrap(inner);
                    StringBuilder all = new StringBuilder().append(rest.getInt(at[0] + 2));
                    at[0] += 6;
                    for (int left = varInt(inner, at); left > 0; left--) {
                        all.append(' ').append(utf(inner, at)).append('=').append(rest.getFloat(at[0]));
                        at[0] += 4;
                    }
                    text = all.toString();
                }
            } else if (packet == 51) {
                text = inner[inner.length - 1] == 1 ? "upload" : "no upload";
            }
            received.add(new Received(now, packet, entity, text));
            if (packet >= 70) {
                uploadPackets.add(inner);
            }
        }

        List<String> scriptsAbout(FakePlayer source, long afterTick) {
            return received.stream().filter(r -> r.packet() == 3 && r.entityId() == source.entityId && r.tick() > afterTick).map(Received::text).toList();
        }

        /** The model hash and the variables, as in "77 v.tail=2.5". */
        List<String> variablesAbout(FakePlayer source, long afterTick) {
            return received.stream().filter(r -> r.packet() == 21 && r.entityId() == source.entityId && r.tick() > afterTick && !r.text().isEmpty()).map(Received::text).toList();
        }
    }

    public interface CraftPlayer extends Player {
        Object getHandle();
    }

    public static final class Handle {
        public final Listener connection;

        Handle(Listener connection) {
            this.connection = connection;
        }
    }

    public static final class Listener {
        public final Connection connection;

        Listener(Connection connection) {
            this.connection = connection;
        }
    }

    public static final class Connection {
        public final io.netty.channel.Channel channel;

        Connection(io.netty.channel.Channel channel) {
            this.channel = channel;
        }
    }

    interface Answer {
        Object to(Method method, Object[] args) throws Exception;
    }

    private record Task(long at, long order, Consumer<ScheduledTask> run, boolean[] cancelled, ScheduledTask handle) { }

    private final PriorityQueue<Task> tasks = new PriorityQueue<>((x, y) -> x.at() != y.at() ? Long.compare(x.at(), y.at()) : Long.compare(x.order(), y.order()));
    final List<FakePlayer> players = new CopyOnWriteArrayList<>();
    final List<String> log = new CopyOnWriteArrayList<>();
    final List<Throwable> errors = new CopyOnWriteArrayList<>();
    final Path data;
    /** The folder with the models. */
    final Path root;
    /** Runs with each line of the log, in the thread that writes it. */
    volatile Consumer<String> whenLogged = line -> { };
    /** What the clients do with the packets of the model sync. */
    volatile java.util.function.BiConsumer<FakePlayer, byte[]> modelSync = (player, packet) -> { };
    /** Whether the first one has the second one in view. */
    volatile java.util.function.BiPredicate<FakePlayer, FakePlayer> sees = (viewer, source) -> true;
    private final PluginLoader loader;
    private final JavaPlugin plugin;
    volatile long now;
    private long order;
    /** Like in a server that is stopping: no task can be registered any more. */
    volatile boolean switchedOff;
    private int lastEntityId;

    PluginHarness(Path data, String config) throws Exception {
        this.data = data;
        Files.writeString(data.resolve("config.yml"), (config.contains("relay-player-state") ? "" : "relay-player-state: false\n") + config);
        synchronized (PluginHarness.class) {
            current = this;
            if (Bukkit.getServer() == null) {
                org.bukkit.UnsafeValues unsafe = fake(org.bukkit.UnsafeValues.class, (method, args) -> null);
                var field = Bukkit.class.getDeclaredField("server"); // setServer() wants the build information of a real server
                field.setAccessible(true);
                field.set(null, fake(Server.class, (method, args) -> switch (method.getName()) {
                    case "getOnlinePlayers" -> current.players.stream().filter(p -> p.online).map(p -> p.player).toList();
                    case "getPlayer" -> current.players.stream().filter(p -> p.online && (p.id.equals(args[0]) || p.name.equals(args[0]))).map(p -> p.player).findFirst().orElse(null);
                    case "getGlobalRegionScheduler" -> fake(io.papermc.paper.threadedregions.scheduler.GlobalRegionScheduler.class, (m, a) -> switch (m.getName()) {
                        case "run" -> {
                            if (current.switchedOff) {
                                throw new org.bukkit.plugin.IllegalPluginAccessException("Plugin attempted to register task while disabled");
                            }
                            yield current.schedule((Consumer<ScheduledTask>) a[1], 1L);
                        }
                        case "execute" -> current.schedule(task -> ((Runnable) a[1]).run(), 1L);
                        case "runDelayed" -> current.schedule((Consumer<ScheduledTask>) a[1], (long) a[2]);
                        case "runAtFixedRate" -> current.repeat((Consumer<ScheduledTask>) a[1], (long) a[2], (long) a[3]);
                        default -> throw new UnsupportedOperationException(m.toString());
                    });
                    case "getUnsafe" -> unsafe;
                    case "getMessenger" -> fake(org.bukkit.plugin.messaging.Messenger.class, (m, a) -> null);
                    case "getLogger" -> Logger.getLogger("fake-server");
                    case "getName", "getVersion", "getBukkitVersion", "getMinecraftVersion" -> "fake";
                    default -> null;
                }));
            }
        }
        String oldJar = System.getProperty("oldJar"); // to see that a test fails before a fix
        loader = new PluginLoader(oldJar != null ? new URL[]{Path.of(oldJar).toUri().toURL()}
                : new URL[]{Path.of("build/classes/java/main").toUri().toURL(), Path.of("build/resources/main").toUri().toURL()});
        root = data.resolve("config/yes_steve_model");
        Files.createDirectories(root);
        if (oldJar == null) {
            var field = loader.loadClass("rip.ysm.folia.OpenYSMFoliaBridgePlugin").getDeclaredField("ysmRoot");
            field.setAccessible(true);
            field.set(null, root);
        } else { // it always looks in the working directory, which is one of its own then
            Path link = Path.of("config/yes_steve_model").toAbsolutePath();
            Files.createDirectories(link.getParent());
            Files.deleteIfExists(link);
            Files.createSymbolicLink(link, root.toAbsolutePath());
        }
        plugin = (JavaPlugin) loader.loadClass("rip.ysm.folia.OpenYSMFoliaBridgePlugin").getConstructor().newInstance();
        call("reloadLocalConfig", new Class<?>[0]);
        call("loadPlayerStates", new Class<?>[0]);
    }

    /** What a server does with the plugin when it stops. */
    void switchOff() {
        switchedOff = true;
        plugin.onDisable();
    }

    @Override
    public void close() throws Exception {
        List<java.util.concurrent.ExecutorService> threads = new java.util.ArrayList<>();
        for (Object owner : new Object[]{plugin, field("uploads")}) {
            for (var field : owner.getClass().getDeclaredFields()) {
                if (java.util.concurrent.ExecutorService.class.isAssignableFrom(field.getType())) {
                    field.setAccessible(true);
                    threads.add((java.util.concurrent.ExecutorService) field.get(owner));
                }
            }
        }
        threads.forEach(java.util.concurrent.ExecutorService::shutdownNow);
        for (var thread : threads) { // none may still write when the folder is deleted
            thread.awaitTermination(10L, java.util.concurrent.TimeUnit.SECONDS);
        }
        loader.close();
    }

    FakePlayer join(String name) throws Exception {
        FakePlayer player = new FakePlayer(name);
        players.add(player);
        fire(new org.bukkit.event.player.PlayerJoinEvent(player.player, (net.kyori.adventure.text.Component) null));
        tick(20);
        clientSends(player, 52); // the client answers the version check
        return player;
    }

    void quit(FakePlayer player) throws Exception {
        fire(new org.bukkit.event.player.PlayerQuitEvent(player.player, (net.kyori.adventure.text.Component) null));
        player.online = false;
    }

    /** The model sync of this player reaches its end: the client asked for no model, or got the last one. */
    void finishSync(FakePlayer player) throws Exception {
        Class<?> type = loader.loadClass("rip.ysm.folia.OpenYSMFoliaBridgePlugin$SyncSession");
        var constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        Object session = constructor.newInstance();
        ((Map<UUID, Object>) field("syncSessions")).put(player.id, session);
        call("sendRequestedModelChunks", new Class<?>[]{Player.class, type, List.class}, player.player, session, List.of());
        for (int i = 0; i < 500 && ((Map<UUID, Object>) field("syncSessions")).containsKey(player.id); i++) {
            Thread.sleep(2L);
        }
        Thread.sleep(20L); // the sync thread plans what comes next right after that
    }

    void script(FakePlayer player, String expression) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(17);
        writeUtf(out, expression);
        writeVarInt(out, player.entityId);
        send(player, out.toByteArray());
    }

    /** The client changed one variable of its model (packet 15). */
    void variable(FakePlayer player, int modelHash, String name, float value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(15);
        out.writeBytes(java.nio.ByteBuffer.allocate(4).putInt(modelHash).array());
        writeVarInt(out, player.entityId);
        out.write(1);
        writeUtf(out, name);
        out.writeBytes(java.nio.ByteBuffer.allocate(4).putFloat(value).array());
        send(player, out.toByteArray());
    }

    void wear(FakePlayer player, String model, String texture) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(5);
        writeUtf(out, model);
        writeUtf(out, texture);
        send(player, out.toByteArray());
    }

    void clientSends(FakePlayer player, int packet) {
        send(player, new byte[]{(byte) packet});
    }

    void clientSends(FakePlayer player, byte[] inner) {
        send(player, inner);
    }

    /** What the plugin does again and again on a server. */
    void startTimers() throws Exception {
        try {
            call("startTimers", new Class<?>[0]);
        } catch (NoSuchMethodException e) { // before 2026-12-29
            repeat(task -> callQuietly("broadcastAllPlayerStates", new Class<?>[]{boolean.class}, false), 40L, 10L);
            repeat(task -> callQuietly("broadcastAllModelStates", new Class<?>[0]), 100L, 200L);
        }
    }

    private void callQuietly(String name, Class<?>[] types, Object... args) {
        try {
            call(name, types, args);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** As if a reload had found these models; what it could not use stays as it is. */
    void setModelsById(Map<String, ?> models) throws Exception {
        try {
            set("serverModelById", models); // before 2026-12-29
        } catch (NoSuchFieldException e) {
            Object gaps = access(field("models"), "gaps");
            var made = plugin.getClass().getDeclaredField("listed").getType().getDeclaredConstructors()[0];
            made.setAccessible(true);
            set("listed", made.newInstance(models, gaps));
        }
    }

    private static Object access(Object of, String method) throws Exception {
        Method getter = of.getClass().getDeclaredMethod(method);
        getter.setAccessible(true);
        return getter.invoke(of);
    }

    /** Reads the folder with the models, like at the start of the server. */
    void loadModels() throws Exception {
        call("reloadModelsAndCaches", new Class<?>[0]);
    }

    /** A copy of a small real model. {@code added} makes it another one. */
    void installModel(String place, String added) throws Exception {
        Path from = Path.of(PluginHarness.class.getResource("/model/ysm.json").toURI()).getParent();
        Path model = root.resolve(place);
        try (var files = Files.walk(from)) {
            for (Path file : files.toList()) {
                Path target = model.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) {
                    Files.createDirectories(target);
                } else {
                    Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        if (!added.isEmpty()) {
            Files.writeString(model.resolve("models/main.json"), added, java.nio.file.StandardOpenOption.APPEND);
        }
    }

    /** Ticks go by, with a little real time for the other threads in each, until it is so. False: it did not come to it. */
    boolean within(int ticks, java.util.function.BooleanSupplier reached) throws InterruptedException {
        for (int i = 0; i < ticks; i++) {
            if (reached.getAsBoolean()) {
                return true;
            }
            tick(1);
            Thread.sleep(3L);
        }
        return reached.getAsBoolean();
    }

    private void send(FakePlayer player, byte[] inner) {
        try {
            byte[] data = (byte[]) call("wrap", new Class<?>[]{byte[].class}, (Object) inner);
            ((PluginMessageListener) plugin).onPluginMessageReceived(CHANNEL, player.player, data);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Calls the plugin's handlers for exactly this event; none is fine. */
    void fire(Event event) throws Exception {
        for (Method method : plugin.getClass().getMethods()) {
            if (method.isAnnotationPresent(EventHandler.class) && method.getParameterTypes()[0] == event.getClass()) {
                method.invoke(plugin, event);
            }
        }
    }

    void tick(long ticks) {
        long until = now + ticks;
        while (true) {
            Task next;
            synchronized (tasks) {
                next = tasks.peek() != null && tasks.peek().at() <= until ? tasks.poll() : null;
            }
            if (next == null) {
                now = until;
                for (FakePlayer player : players) {
                    player.waiting = player.bytesPerTick == Long.MAX_VALUE ? 0L : Math.max(0L, player.waiting - ticks * player.bytesPerTick);
                }
                return;
            }
            now = Math.max(now, next.at());
            if (!next.cancelled()[0]) {
                try {
                    next.run().accept(next.handle());
                } catch (Throwable e) {
                    errors.add(e);
                }
            }
        }
    }

    private ScheduledTask schedule(Consumer<ScheduledTask> run, long ticks) {
        if (ticks < 1L) {
            throw new IllegalArgumentException("Delay ticks may not be <= 0");
        }
        boolean[] cancelled = {false};
        ScheduledTask handle = fake(ScheduledTask.class, (method, args) -> {
            if (method.getName().equals("cancel")) {
                cancelled[0] = true;
            }
            return method.getName().equals("isCancelled") ? cancelled[0] : null;
        });
        synchronized (tasks) {
            tasks.add(new Task(now + ticks, order++, run, cancelled, handle));
        }
        return handle;
    }

    private ScheduledTask repeat(Consumer<ScheduledTask> run, long delay, long period) {
        ScheduledTask[] all = new ScheduledTask[1]; // the one that the plugin has: cancelled, it does not run again
        all[0] = schedule(task -> again(all, run, period), delay);
        return all[0];
    }

    private void again(ScheduledTask[] all, Consumer<ScheduledTask> run, long period) {
        if (all[0].isCancelled()) {
            return;
        }
        run.accept(all[0]);
        schedule(task -> again(all, run, period), period);
    }

    Class<?> pluginClass() {
        return plugin.getClass();
    }

    Object field(String name) throws Exception {
        var field = plugin.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(plugin);
    }

    void set(String name, Object value) throws Exception {
        var field = plugin.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(plugin, value);
    }

    Object call(String name, Class<?>[] types, Object... args) throws Exception {
        Method method = plugin.getClass().getDeclaredMethod(name, types);
        method.setAccessible(true);
        try {
            return method.invoke(plugin, args);
        } catch (InvocationTargetException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }

    private static <T> T fake(Class<T> type, Answer answer) {
        InvocationHandler handler = (proxy, method, args) -> {
            switch (method.getName()) {
                case "hashCode": return System.identityHashCode(proxy);
                case "equals": return proxy == args[0];
                case "toString": return type.getSimpleName();
                default:
            }
            Object result = answer.to(method, args);
            Class<?> wanted = method.getReturnType();
            if (result != null || !wanted.isPrimitive() || wanted == void.class) {
                return result;
            }
            return wanted == boolean.class ? (Object) false : wanted == float.class ? (Object) 0f : wanted == double.class ? (Object) 0d
                    : wanted == long.class ? (Object) 0L : (Object) 0;
        };
        return type.cast(Proxy.newProxyInstance(PluginHarness.class.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static int varInt(byte[] data, int[] at) {
        int value = 0;
        for (int shift = 0; ; shift += 7) {
            int next = data[at[0]++];
            value |= (next & 127) << shift;
            if (next >= 0) {
                return value;
            }
        }
    }

    private static String utf(byte[] data, int[] at) {
        int length = varInt(data, at);
        at[0] += length;
        return new String(data, at[0] - length, length, StandardCharsets.UTF_8);
    }

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        for (; (value & ~127) != 0; value >>>= 7) {
            out.write(value & 127 | 128);
        }
        out.write(value);
    }

    private static void writeUtf(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    /** Plugins can only be created by a loader of this kind. It has its own copy of the plugin's classes. */
    private final class PluginLoader extends URLClassLoader implements ConfiguredPluginClassLoader {
        private final PluginDescriptionFile description = new PluginDescriptionFile(new StringReader(
                "name: OpenYSMFoliaBridge\nversion: test\nmain: rip.ysm.folia.OpenYSMFoliaBridgePlugin\napi-version: '1.21'\n"));

        private PluginLoader(URL[] urls) throws Exception {
            super(urls, PluginHarness.class.getClassLoader());
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            synchronized (getClassLoadingLock(name)) {
                Class<?> loaded = findLoadedClass(name);
                return loaded != null ? loaded : name.startsWith("rip.ysm.folia.") ? findClass(name) : super.loadClass(name, resolve);
            }
        }

        @Override
        public Class<?> loadClass(String name, boolean resolve, boolean global, boolean libraries) throws ClassNotFoundException {
            return loadClass(name, resolve);
        }

        @Override
        public PluginMeta getConfiguration() {
            return description;
        }

        @Override
        public void init(JavaPlugin created) {
            Logger logger = Logger.getAnonymousLogger();
            logger.setUseParentHandlers(false);
            logger.addHandler(new Handler() {
                @Override
                public void publish(LogRecord record) {
                    log.add(record.getLevel() + " " + record.getMessage());
                    whenLogged.accept(record.getMessage());
                }

                @Override
                public void flush() {
                }

                @Override
                public void close() {
                }
            });
            // JavaPlugin.init() needs parts of a real server
            Map<String, Object> values = Map.of("server", Bukkit.getServer(), "description", description, "pluginMeta", description, "logger", logger,
                    "dataFolder", data.toFile(), "file", data.resolve("plugin.jar").toFile(), "classLoader", this, "configFile", data.resolve("config.yml").toFile());
            values.forEach((name, value) -> {
                try {
                    var field = JavaPlugin.class.getDeclaredField(name);
                    field.setAccessible(true);
                    field.set(created, value);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
        }

        @Override
        public JavaPlugin getPlugin() {
            return plugin;
        }

        @Override
        public PluginClassLoaderGroup getGroup() {
            return null;
        }
    }
}
