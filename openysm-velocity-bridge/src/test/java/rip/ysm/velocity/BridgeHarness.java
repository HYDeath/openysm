package rip.ysm.velocity;

import com.velocitypowered.api.event.Continuation;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.proxy.server.ServerInfo;
import com.velocitypowered.api.scheduler.ScheduledTask;
import com.velocitypowered.api.scheduler.Scheduler;
import com.velocitypowered.api.scheduler.TaskStatus;
import org.slf4j.Logger;
import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.net.InetSocketAddress;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Drives a real {@code OpenYSMVelocityBridge} with a fake Velocity (players, backends, scheduler on a
 * virtual clock) and counts every YSM packet it sends, so the behaviour of whole join / hop / hello
 * sequences can be measured and compared between two builds of the bridge.
 *
 * <p>The bridge is loaded reflectively from a given class loader. {@link #childFirstLoader} loads an older
 * bridge jar next to the current classes, which is how the "before" numbers in the fix report were taken
 * with exactly the same scenario.</p>
 */
final class BridgeHarness {

    static final String YSM_CHANNEL = "yes_steve_model:2_6_0";
    static final String COMPANION_CHANNEL = "openysm:bridge";
    static final String SKIN = "skin";

    /** One YSM packet the bridge sent to a player. */
    record Received(int packetId, int entityId, boolean clearsAction, String action, long atMillis, String model, String script) {
    }

    static final class Counters {
        final Map<Integer, Integer> byPacket = new TreeMap<>();
        final Map<UUID, List<Received>> perPlayer = new HashMap<>();
        int ysmTotal;
        long ysmBytes;
        /** set-model packets that tell the receiving client to clear the action it is playing */
        int actionClears;
        /** "report every entity id" requests the proxy sent to a backend */
        int companionRequests;
        final List<String> warnings = new ArrayList<>();
        final List<String> taskErrors = new ArrayList<>();

        int count(int packetId) {
            return byPacket.getOrDefault(packetId, 0);
        }
    }

    static final class FakePlayer {
        final UUID id;
        final String name;
        /** On the server the player is on. A backend counts its own numbers, so another server may give the same one to somebody else. */
        volatile int entityId;
        FakeServer server;
        Player player;
        ServerConnection connection;
        /** Virtual time at which this client had all models, see {@link BridgeHarness#clientsDownloadModels}; -1 before. */
        volatile long syncedAt = -1L;
        /** This player's game has no YSM: it never answers, but the companion reports the player like any other. */
        volatile boolean withoutYsm;
        private byte[] syncKey;
        private byte[] indexKey;
        /** Between two servers, and while {@code ServerConnectedEvent} is being delivered: Velocity has no connection assigned. */
        volatile boolean currentServerHidden;
        /** YSM packets that were sent while the client was between two servers: it never gets them. */
        final java.util.concurrent.atomic.AtomicInteger lost = new java.util.concurrent.atomic.AtomicInteger();
        volatile boolean online = true;
        /** False: what is sent to this client waits in the proxy, because its line is full. */
        volatile boolean writable = true;
        /** The thread of this player's network connection, see {@link BridgeHarness#networkThreads}. */
        io.netty.channel.EventLoop network;

        FakePlayer(UUID id, String name, int entityId) {
            this.id = id;
            this.name = name;
            this.entityId = entityId;
        }
    }

    static final class FakeServer {
        final String name;
        final List<FakePlayer> players = new CopyOnWriteArrayList<>();
        RegisteredServer registered;

        FakeServer(String name) {
            this.name = name;
        }
    }

    // ---- virtual clock + scheduler ----

    private static final class Task {
        final long due;
        final long seq;
        final Runnable run;

        Task(long due, long seq, Runnable run) {
            this.due = due;
            this.seq = seq;
            this.run = run;
        }
    }

    private final PriorityQueue<Task> queue = new PriorityQueue<>(Comparator.<Task>comparingLong(t -> t.due).thenComparingLong(t -> t.seq));
    private long nowMillis;
    private long sequence;
    private boolean advancing;

    long now() {
        synchronized (this) {
            return nowMillis;
        }
    }

    /** With a pool, events and tasks without a delay run on real threads, as in Velocity. Without one everything runs on the test's thread. */
    volatile ExecutorService velocityThreads;
    /** Called on the sending thread before a player receives a packet; may block. */
    volatile BiConsumer<FakePlayer, Received> beforeReceive = (player, packet) -> { };
    /** The fake clients take part in the model sync, as if they had every model in their cache already. */
    volatile boolean clientsDownloadModels;
    /** Takes the model sync packets instead (without the packet id). */
    volatile BiConsumer<FakePlayer, byte[]> modelSync;
    /** Players get a network thread each, as in Velocity; a player who joins without one is reached directly. */
    volatile boolean networkThreads;
    volatile java.util.function.BiPredicate<FakePlayer, String> permissions = (player, node) -> true;

    /** Runs what is due now, unless {@link #advance} is already doing that. */
    private void runDue() {
        if (!advancing) {
            advance(0L);
        }
    }

    private void schedule(Runnable run, long delayMillis) {
        ExecutorService pool = velocityThreads;
        if (pool != null && delayMillis <= 0L) {
            pool.execute(run);
            return;
        }
        synchronized (this) {
            queue.add(new Task(nowMillis + Math.max(0L, delayMillis), sequence++, run));
        }
    }

    /** Runs everything that comes due within the next {@code millis} of virtual time. */
    void advance(long millis) {
        boolean outer = !advancing;
        advancing = true;
        try {
            advanceTo(millis);
        } finally {
            advancing = !outer;
        }
    }

    private void advanceTo(long millis) {
        long target;
        synchronized (this) {
            target = nowMillis + millis;
        }
        while (true) {
            Task task;
            synchronized (this) {
                task = queue.peek();
                if (task == null || task.due > target) {
                    break;
                }
                queue.poll();
                nowMillis = Math.max(nowMillis, task.due);
            }
            try {
                task.run.run();
            } catch (Throwable e) {
                counters.taskErrors.add(e.toString());
            }
        }
        synchronized (this) {
            nowMillis = target;
        }
    }

    // ---- state ----

    final Counters counters = new Counters();
    final Map<String, FakeServer> servers = new LinkedHashMap<>();
    final Map<UUID, FakePlayer> players = new LinkedHashMap<>();
    /** Runs when the bridge has heard of a change of the server, but Velocity has not assigned the new connection yet. */
    Runnable beforeTheChangeEnds;
    private final Path dataDir;
    private final Class<?> bridgeClass;
    final Object bridge;
    private final ProxyServer proxy;
    private final List<Method> onPluginMessage = new ArrayList<>();
    private final Method onServerConnected;
    private final Method onDisconnect;
    private final MinecraftChannelIdentifier ysmChannel = MinecraftChannelIdentifier.from(YSM_CHANNEL);
    private final MinecraftChannelIdentifier companionChannel = MinecraftChannelIdentifier.from(COMPANION_CHANNEL);
    private int nextEntityId = 1000;

    /**
     * @param loader   class loader that provides {@code rip.ysm.velocity.OpenYSMVelocityBridge}
     * @param dataDir  the bridge's data directory (may already contain a player-states.properties)
     * @param serverNames Velocity server names, all treated as backends with the OpenYSM companion
     */
    BridgeHarness(ClassLoader loader, Path dataDir, String... serverNames) throws Exception {
        this.dataDir = dataDir;
        for (String name : serverNames) {
            servers.put(name, newServer(name));
        }
        this.proxy = newProxy();
        this.bridgeClass = loader.loadClass("rip.ysm.velocity.OpenYSMVelocityBridge");
        this.bridge = bridgeClass.getConstructor(ProxyServer.class, Logger.class, Path.class).newInstance(proxy, newLogger(), dataDir);
        for (Method method : bridgeClass.getMethods()) {
            if (method.isAnnotationPresent(Subscribe.class) && method.getParameterTypes()[0] == PluginMessageEvent.class) {
                onPluginMessage.add(method);
            }
        }
        onPluginMessage.sort(Comparator.comparingInt(method -> method.getAnnotation(Subscribe.class).order().ordinal()));
        this.onServerConnected = bridgeClass.getMethod("onServerConnected", ServerConnectedEvent.class);
        this.onDisconnect = bridgeClass.getMethod("onDisconnect", com.velocitypowered.api.event.connection.DisconnectEvent.class);
        bridgeClass.getMethod("onInit", ProxyInitializeEvent.class).invoke(bridge, new ProxyInitializeEvent());
    }

    /** The bridge under test: this one, or with {@code -DoldJar=...} an older jar, to see what a test says about it. */
    static ClassLoader bridgeLoader() throws Exception {
        String old = System.getProperty("oldJar");
        return old == null ? BridgeHarness.class.getClassLoader() : childFirstLoader(Path.of(old));
    }

    /** Waits until the bridge has read its model folders. */
    void awaitModels() throws Exception {
        Object index = field("modelIndex");
        Method ready = index.getClass().getDeclaredMethod("isReady");
        ready.setAccessible(true);
        for (int i = 0; i < 3000 && !(Boolean) ready.invoke(index); i++) {
            Thread.sleep(10L);
        }
        if (!(Boolean) ready.invoke(index)) {
            throw new IllegalStateException("the model folders were not read");
        }
        // The reload goes on for a moment after that, and until its end the bridge refuses another one and a cleaning.
        for (int i = 0; i < 3000 && reloads(); i++) {
            Thread.sleep(10L);
        }
        if (reloads()) {
            throw new IllegalStateException("the first reload does not end");
        }
    }

    private boolean reloads() throws ReflectiveOperationException {
        try {
            return ((java.util.concurrent.atomic.AtomicBoolean) field("reloadRunning")).get();
        } catch (NoSuchFieldException e) {
            return false; // an older bridge
        }
    }

    Object field(String name) throws ReflectiveOperationException {
        var field = bridgeClass.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(bridge);
    }

    /** Older bridges may not have the field. */
    void set(String name, Object value) throws ReflectiveOperationException {
        for (var field : bridgeClass.getDeclaredFields()) {
            if (field.getName().equals(name)) {
                field.setAccessible(true);
                field.set(bridge, value);
            }
        }
    }

    Object call(String name, Object... args) throws ReflectiveOperationException {
        for (Method method : bridgeClass.getDeclaredMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == args.length) {
                method.setAccessible(true);
                return method.invoke(bridge, args);
            }
        }
        throw new NoSuchMethodException(name);
    }

    /** The name of the cache file of a model. */
    String cacheName(String modelId) throws ReflectiveOperationException {
        Object index = field("modelIndex");
        Method byId = index.getClass().getDeclaredMethod("serverModelById");
        byId.setAccessible(true);
        Object entry = ((Map<?, ?>) byId.invoke(index)).get(modelId);
        long[] hashes = new long[2];
        for (int i = 0; i < 2; i++) {
            Method hash = entry.getClass().getDeclaredMethod("hash" + (i + 1));
            hash.setAccessible(true);
            hashes[i] = (Long) hash.invoke(entry);
        }
        return String.format("%016x%016x", hashes[0], hashes[1]);
    }

    void shutdown() {
        try {
            bridgeClass.getMethod("onShutdown", com.velocitypowered.api.event.proxy.ProxyShutdownEvent.class)
                    .invoke(bridge, new com.velocitypowered.api.event.proxy.ProxyShutdownEvent());
        } catch (Throwable ignored) {
            // older bridge builds have no shutdown hook
        }
        for (var field : bridgeClass.getDeclaredFields()) { // none of its threads may still write when the folder is deleted
            if (java.util.concurrent.ExecutorService.class.isAssignableFrom(field.getType())) {
                try {
                    field.setAccessible(true);
                    if (field.get(bridge) instanceof java.util.concurrent.ExecutorService threads && threads.isShutdown()) {
                        threads.awaitTermination(10L, java.util.concurrent.TimeUnit.SECONDS);
                    }
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }

    /** Loads classes from {@code jar} first and everything else (Velocity API, slf4j, ...) from this test's loader. */
    static ClassLoader childFirstLoader(Path jar) throws Exception {
        ClassLoader parent = BridgeHarness.class.getClassLoader();
        return new URLClassLoader(new URL[]{jar.toUri().toURL()}, parent) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (name.startsWith("rip.ysm.") || name.startsWith("com.elfmcys.")) {
                    synchronized (getClassLoadingLock(name)) {
                        Class<?> loaded = findLoadedClass(name);
                        if (loaded == null) {
                            loaded = findClass(name);
                        }
                        if (resolve) {
                            resolveClass(loaded);
                        }
                        return loaded;
                    }
                }
                return super.loadClass(name, resolve);
            }
        };
    }

    // ---- scenario operations ----

    private com.velocitypowered.api.command.SimpleCommand command;

    /** An administrator types {@code /ysmbridge} and these words; what the plugin answers at once. */
    List<String> command(String words) {
        List<String> answers = new java.util.concurrent.CopyOnWriteArrayList<>();
        command.execute(typed(words.split(" "), answers));
        return answers;
    }

    /** What the Tab key offers behind these words. */
    List<String> tab(String words) throws Exception {
        String[] typed = words.isEmpty() ? new String[0] : words.split(" ", -1);
        return command.suggestAsync(typed(typed, new ArrayList<>())).get(10L, java.util.concurrent.TimeUnit.SECONDS);
    }

    /** Whether who types has the permission. */
    volatile boolean commandAllowed = true;

    private com.velocitypowered.api.command.SimpleCommand.Invocation typed(String[] words, List<String> answers) {
        var source = proxyOf(com.velocitypowered.api.command.CommandSource.class, (proxy, method, args) -> {
            if (method.getName().equals("sendMessage") && args[0] instanceof net.kyori.adventure.text.TextComponent text) {
                answers.add(text.content());
            }
            return method.getName().equals("hasPermission") ? (Object) commandAllowed : defaultFor(method);
        });
        return proxyOf(com.velocitypowered.api.command.SimpleCommand.Invocation.class, (proxy, method, args) -> switch (method.getName()) {
            case "source" -> source;
            case "arguments" -> words;
            default -> defaultFor(method);
        });
    }

    /** Puts the model {@code misc/1_alex} of the test resources into the model folder. */
    static void installTestModel(Path dir) throws Exception {
        installTestModel(dir, "built/misc/1_alex", "");
    }

    /** The same model in another place; with something added to its file it is another one for the bridge. */
    static void installTestModel(Path dir, String place, String added) throws Exception {
        Path model = dir.resolve("config/yes_steve_model").resolve(place);
        Path source = Path.of(BridgeHarness.class.getResource("/model/ysm.json").toURI()).getParent();
        try (var files = Files.walk(source)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                Path target = model.resolve(source.relativize(file).toString());
                Files.createDirectories(target.getParent());
                Files.copy(file, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
        if (!added.isEmpty()) {
            Files.writeString(model.resolve("models/main.json"), added, java.nio.file.StandardOpenOption.APPEND);
        }
    }

    /** Gives every player of the scenario a persisted model + a few expressions, as a long-time player has. */
    static void writePersistedStates(Path dataDir, List<UUID> ids) throws Exception {
        Files.createDirectories(dataDir);
        java.util.Properties props = new java.util.Properties();
        for (UUID id : ids) {
            String molang = Base64.getEncoder().encodeToString("v.size=1.5".getBytes(StandardCharsets.UTF_8));
            String expr = Base64.getEncoder().encodeToString("v.hat=1;\nv.cape=0;\nv.eyes=2;".getBytes(StandardCharsets.UTF_8));
            props.setProperty(id.toString(), "misc/1_alex\ttartaric_acid\t77\t" + molang + "\t" + expr);
        }
        try (var out = Files.newBufferedWriter(dataDir.resolve("player-states.properties"))) {
            props.store(out, "test");
        }
    }

    static UUID idOf(int index) {
        return UUID.nameUUIDFromBytes(("harness-player-" + index).getBytes(StandardCharsets.UTF_8));
    }

    FakePlayer join(int index, String serverName) {
        return join(index, serverName, true);
    }

    /**
     * @param companionHello when false, the backend does not say hello for this join. Used to prove the
     *                       proxy itself starts the handshake on an already-managed server.
     */
    FakePlayer join(int index, String serverName, boolean companionHello) {
        FakePlayer fp = connect(index);
        players.put(fp.id, fp);
        moveTo(fp, servers.get(serverName), null, companionHello);
        return fp;
    }

    /** A connection with this player's id that is on no server, and that the proxy does not list. */
    FakePlayer connect(int index) {
        FakePlayer fp = new FakePlayer(idOf(index), "Player" + index, nextEntityId++);
        fp.network = networkThreads ? new io.netty.channel.DefaultEventLoop() : null;
        fp.player = newPlayer(fp);
        fp.connection = newConnection(fp);
        return fp;
    }

    /** Takes the player off its server the way Velocity does it: on its network thread. Nothing reaches the client until {@link #arrive}. */
    void leaveServer(FakePlayer fp) throws Exception {
        onNetwork(fp, () -> {
            fp.currentServerHidden = true;
            fp.server.players.remove(fp);
        });
    }

    void arrive(FakePlayer fp, String serverName) throws Exception {
        FakeServer from = fp.server;
        FakeServer to = servers.get(serverName);
        onServerConnected.invoke(bridge, new ServerConnectedEvent(fp.player, to.registered, from.registered));
        onNetwork(fp, () -> {
            fp.server = to;
            to.players.add(fp);
            fp.currentServerHidden = false;
        });
        companionAfterJoin(fp, to);
    }

    private static void onNetwork(FakePlayer fp, Runnable run) throws Exception {
        if (fp.network == null) {
            run.run();
        } else {
            fp.network.submit(run).get();
        }
    }

    /** Switches a player to another backend, the way Velocity reports it. */
    void hop(FakePlayer fp, String serverName) {
        hop(fp, serverName, true);
    }

    void hop(FakePlayer fp, String serverName, boolean companionHello) {
        FakeServer from = fp.server;
        moveTo(fp, servers.get(serverName), from, companionHello);
    }

    private void moveTo(FakePlayer fp, FakeServer to, FakeServer from, boolean companionHello) {
        if (from != null) {
            from.players.remove(fp);
        }
        fp.server = to;
        to.players.add(fp);
        fp.currentServerHidden = true;
        try {
            onServerConnected.invoke(bridge, new ServerConnectedEvent(fp.player, to.registered, from == null ? null : from.registered));
            if (beforeTheChangeEnds != null) {
                beforeTheChangeEnds.run();
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        } finally {
            fp.currentServerHidden = false;
        }
        if (!companionHello) {
            return;
        }
        companionAfterJoin(fp, to);
    }

    private void companionAfterJoin(FakePlayer fp, FakeServer to) {
        // the backend's companion plugin says hello and reports the entity id about one second after a join
        schedule(() -> {
            if (fp.server == to) {
                companionSays(to, fp, helloPayload());
                companionSays(to, fp, entityIdPayload(fp));
            }
        }, 1000L);
    }

    void disconnect(FakePlayer fp) {
        disconnect(fp, com.velocitypowered.api.event.connection.DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN);
    }

    void disconnect(FakePlayer fp, com.velocitypowered.api.event.connection.DisconnectEvent.LoginStatus status) {
        try {
            if (fp.server != null) {
                fp.server.players.remove(fp);
            }
            fp.online = false;
            onDisconnect.invoke(bridge, new com.velocitypowered.api.event.connection.DisconnectEvent(fp.player, status));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A message the backend's companion plugin sends through {@code carrier}'s connection. */
    void companionSays(FakeServer server, FakePlayer carrier, byte[] payload) {
        dispatch(newConnection(carrier, () -> server), carrier.player, COMPANION_CHANNEL, payload);
    }

    /** A packet the player's YSM client sends. */
    void clientSends(FakePlayer fp, byte[] innerPacket) {
        dispatch(fp.player, fp.connection, YSM_CHANNEL, YsmWire.wrap(innerPacket));
    }

    private void dispatch(Object source, Object target, String channel, byte[] data) {
        deliver(new PluginMessageEvent(
                (com.velocitypowered.api.proxy.messages.ChannelMessageSource) source,
                (com.velocitypowered.api.proxy.messages.ChannelMessageSink) target,
                MinecraftChannelIdentifier.from(channel), data));
        if (velocityThreads == null) {
            runDue();
        }
    }

    /**
     * What Velocity 4.3 does with an event: when the first handler is marked async, the whole chain runs on a thread of the plugin's
     * pool, without waiting for earlier events. Otherwise it starts where the packet was read and stays there until a handler returns
     * a task that has to be async; that task and the rest of the chain then run on the pool.
     */
    private void deliver(PluginMessageEvent event) {
        if (velocityThreads != null && onPluginMessage.get(0).getAnnotation(Subscribe.class).async()) {
            velocityThreads.execute(() -> deliver(event, 0, true));
        } else {
            deliver(event, 0, false);
        }
    }

    List<Method> pluginMessageHandlers() {
        return onPluginMessage;
    }

    /** What the first handler returns to Velocity for a message of this player's client. */
    EventTask firstTask(FakePlayer fp, String channel, byte[] data) throws ReflectiveOperationException {
        return (EventTask) onPluginMessage.get(0).invoke(bridge, new PluginMessageEvent(
                (com.velocitypowered.api.proxy.messages.ChannelMessageSource) fp.player,
                (com.velocitypowered.api.proxy.messages.ChannelMessageSink) fp.connection,
                MinecraftChannelIdentifier.from(channel), data));
    }

    private void deliver(PluginMessageEvent event, int from, boolean onPool) {
        for (int i = from; i < onPluginMessage.size(); i++) {
            try {
                if (onPluginMessage.get(i).invoke(bridge, event) instanceof EventTask task) {
                    int next = i + 1;
                    Runnable run = () -> task.execute(new Continuation() {
                        @Override
                        public void resume() {
                            deliver(event, next, true);
                        }

                        @Override
                        public void resumeWithException(Throwable exception) {
                            counters.taskErrors.add(exception.toString());
                            resume();
                        }
                    });
                    if (velocityThreads != null && !onPool && task.requiresAsync()) {
                        velocityThreads.execute(run);
                    } else {
                        run.run();
                    }
                    return;
                }
            } catch (ReflectiveOperationException e) {
                counters.taskErrors.add(e.getCause() == null ? e.toString() : e.getCause().toString());
            }
        }
    }

    static byte[] helloPayload() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, 1);
        YsmWire.writeVarInt(out, 1);
        YsmWire.writeUtf(out, "Paper");
        return out.toByteArray();
    }

    static byte[] entityIdPayload(FakePlayer fp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, 2);
        writeUuid(out, fp.id);
        YsmWire.writeVarInt(out, fp.entityId);
        return out.toByteArray();
    }

    /** The player shot something, or got into something, that has this number on their server. */
    static byte[] owns(int packetId, FakePlayer fp, int ownedId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, packetId);
        writeUuid(out, fp.id);
        YsmWire.writeVarInt(out, ownedId);
        return out.toByteArray();
    }

    /** The viewer sees an NPC. */
    static byte[] npcView(FakePlayer viewer, int npcId, String modelId, String textureId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_NPC_VIEW);
        writeUuid(out, viewer.id);
        YsmWire.writeVarInt(out, npcId);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        YsmWire.writeUtf(out, "");
        return out.toByteArray();
    }

    /** The viewer clicked an NPC, which plays this once for them. */
    static byte[] npcActionOnce(FakePlayer viewer, int npcId, String action) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_NPC_ACTION_ONCE);
        writeUuid(out, viewer.id);
        YsmWire.writeVarInt(out, npcId);
        YsmWire.writeUtf(out, action);
        return out.toByteArray();
    }

    static byte[] trackPayload(UUID viewer, UUID tracked) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, 6);
        writeUuid(out, viewer);
        writeUuid(out, tracked);
        return out.toByteArray();
    }

    /** The match plugin puts a player on a team model. */
    static byte[] force(FakePlayer fp, String modelId, String textureId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_FORCE_MODEL);
        writeUuid(out, fp.id);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        return out.toByteArray();
    }

    static byte[] clearForce(FakePlayer fp) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.M2P_CLEAR_FORCE);
        writeUuid(out, fp.id);
        return out.toByteArray();
    }

    /** Settings the client reports for the model with this hash: C2S_COMPLETE_FEEDBACK. */
    static byte[] feedback(FakePlayer fp, int modelHash, String name, float value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_COMPLETE_FEEDBACK);
        YsmWire.writeInt(out, modelHash);
        YsmWire.writeVarInt(out, fp.entityId);
        out.write(1);
        YsmWire.writeUtf(out, name);
        YsmWire.writeFloat(out, value);
        return out.toByteArray();
    }

    static byte[] playAnimationByName(String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_PLAY_ANIMATION_BY_NAME);
        YsmWire.writeUtf(out, name);
        return out.toByteArray();
    }

    /** What a setting in the model screen sends. */
    static byte[] script(FakePlayer fp, String expression) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_EXECUTE_MOLANG);
        YsmWire.writeUtf(out, expression);
        YsmWire.writeVarInt(out, fp.entityId);
        return out.toByteArray();
    }

    /** The scripts about {@code source} that this viewer's client got, in order. */
    List<Received> scripts(FakePlayer viewer, FakePlayer source) {
        synchronized (counters) {
            return counters.perPlayer.getOrDefault(viewer.id, List.of()).stream()
                    .filter(r -> r.packetId() == BridgeProtocol.S2C_EXECUTE_MOLANG && r.entityId() == source.entityId).toList();
        }
    }

    /** What the client sends to pick a model, and also on its own after every model sync (its current model again). */
    static byte[] switchModel(String modelId, String textureId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_SWITCH_MODEL);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        return out.toByteArray();
    }

    /** What the client sends when the player walks away from an action (index -1 means "stop"). */
    static byte[] stopAnimation() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_PLAY_ANIMATION);
        YsmWire.writeVarInt(out, -1);
        YsmWire.writeUtf(out, "");
        return out.toByteArray();
    }

    private static void writeUuid(ByteArrayOutputStream out, UUID uuid) {
        long msb = uuid.getMostSignificantBits();
        long lsb = uuid.getLeastSignificantBits();
        for (int i = 7; i >= 0; i--) {
            out.write((int) ((msb >>> (i * 8)) & 0xFF));
        }
        for (int i = 7; i >= 0; i--) {
            out.write((int) ((lsb >>> (i * 8)) & 0xFF));
        }
    }

    // ---- what the bridge sent ----

    private void send(FakePlayer fp, ChannelIdentifier channel, byte[] data) {
        if (fp.currentServerHidden && fp.network != null) {
            fp.lost.incrementAndGet(); // the client is in the configuration phase and does not know this channel there
        } else if (fp.online) {
            onSent(fp, channel, data);
        }
    }

    private void onSent(FakePlayer fp, ChannelIdentifier channel, byte[] data) {
        if (!YSM_CHANNEL.equals(channel.getId())) {
            return;
        }
        byte[] inner = YsmWire.unwrap(data);
        if (inner == null || inner.length == 0) {
            return;
        }
        int packetId = inner[0] & 0xFF;
        Received received = describe(inner, packetId);
        beforeReceive.accept(fp, received);
        synchronized (counters) {
            counters.ysmTotal++;
            counters.ysmBytes += data.length;
            counters.byPacket.merge(packetId, 1, Integer::sum);
            counters.perPlayer.computeIfAbsent(fp.id, k -> new ArrayList<>()).add(received);
            if (received.clearsAction()) {
                counters.actionClears++;
            }
        }
        if (packetId == BridgeProtocol.S2C_MODEL_SYNC && modelSync != null) {
            modelSync.accept(fp, Arrays.copyOfRange(inner, 1, inner.length));
        } else if (packetId == BridgeProtocol.S2C_MODEL_SYNC && clientsDownloadModels) {
            clientSync(fp, Arrays.copyOfRange(inner, 1, inner.length));
        }
        if (packetId == BridgeProtocol.S2C_VERSION_CHECK && !fp.withoutYsm) {
            // a YSM client answers the version check right away
            schedule(() -> clientSends(fp, new byte[]{(byte) BridgeProtocol.C2S_VERSION_CHECK}), 50L);
        }
    }

    /** The client's part of the model sync: exchange keys, read the index, ask for no model because all are cached. */
    private void clientSync(FakePlayer fp, byte[] data) {
        try {
            byte[] answer;
            if (fp.syncKey == null) {
                byte[] hello = YsmCrypt.decrypt(data, YsmCrypt.publicKey);
                fp.syncKey = Arrays.copyOfRange(hello, hello.length - 56, hello.length);
                YsmCrypt.EncryptedPacket packet = YsmCrypt.encrypt(syncPayload(2), fp.syncKey, true);
                fp.indexKey = packet.nextKey();
                answer = packet.data();
            } else if (fp.indexKey != null) {
                YsmCrypt.decrypt(data, fp.indexKey);
                fp.indexKey = null;
                answer = YsmCrypt.encrypt(syncPayload(4), fp.syncKey, false).data();
                fp.syncedAt = now();
            } else {
                return;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(BridgeProtocol.C2S_MODEL_SYNC);
            out.writeBytes(answer);
            schedule(() -> clientSends(fp, out.toByteArray()), 50L);
        } catch (Exception e) {
            counters.taskErrors.add("client sync: " + e);
        }
    }

    private static byte[] syncPayload(int type) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeGarbageHeader(out, 16, new byte[16]);
        out.write(type);
        out.write(0);
        return out.toByteArray();
    }

    private Received describe(byte[] inner, int packetId) {
        int entityId = -1;
        boolean clears = false;
        String action = "";
        String model = "";
        String script = "";
        try {
            int[] offset = {1};
            if (packetId == BridgeProtocol.S2C_SET_MODEL) {
                entityId = YsmWire.readVarInt(inner, offset);
                model = YsmWire.readUtf(inner, offset) + ":" + YsmWire.readUtf(inner, offset);
                if (inner[offset[0]++] != 0) {
                    model = SKIN; // the client draws no model, but the player's skin
                }
                YsmWire.readVarInt(inner, offset); // entity id inside the embedded state
                int flags = ((inner[offset[0]] & 0xFF) << 8) | (inner[offset[0] + 1] & 0xFF);
                offset[0] += 2;
                if ((flags & 2048) != 0) {
                    action = YsmWire.readUtf(inner, offset);
                    clears = action == null || action.isEmpty();
                    if (action == null) {
                        action = "";
                    }
                }
            } else if (packetId == BridgeProtocol.S2C_NPC_LIST) {
                if (YsmWire.readVarInt(inner, offset) == -1) { // the answer to a request
                    entityId = YsmWire.readVarInt(inner, offset);
                    action = inner[offset[0]] == 0 ? "refused" : "done";
                }
            } else if (packetId == BridgeProtocol.S2C_VERSION_CHECK) {
                script = inner[inner.length - 1] == 0 ? "no upload" : "upload";
            } else if (packetId == BridgeProtocol.S2C_SYNC_PROJECTILE_MODEL || packetId == BridgeProtocol.S2C_SYNC_VEHICLE_MODEL) {
                entityId = YsmWire.readVarInt(inner, offset);
            } else if (packetId == BridgeProtocol.S2C_PLAYER_STATE || packetId == BridgeProtocol.S2C_EXECUTE_MOLANG) {
                entityId = YsmWire.readVarInt(inner, offset);
                if (packetId == BridgeProtocol.S2C_EXECUTE_MOLANG) { // a list of entity ids: how many, then the ids
                    entityId = YsmWire.readVarInt(inner, offset);
                    script = YsmWire.readUtf(inner, offset);
                }
            }
        } catch (RuntimeException ignored) {
            // a packet this parser does not understand is just counted
        }
        return new Received(packetId, entityId, clears, action, now(), model, script);
    }

    private void onCompanionRequest(FakeServer server, byte[] data) {
        int[] offset = {0};
        int packetId = YsmWire.readVarInt(data, offset);
        if (packetId != BridgeProtocol.P2M_REQUEST_ENTITY_IDS) {
            return;
        }
        synchronized (counters) {
            counters.companionRequests++;
        }
        // the companion answers with one report per online player
        for (FakePlayer online : new ArrayList<>(server.players)) {
            schedule(() -> {
                if (online.server == server) {
                    companionSays(server, online, entityIdPayload(online));
                }
            }, 5L);
        }
    }

    // ---- fake Velocity ----

    private static <T> T proxyOf(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    /** What the bridge finds behind a player of the real Velocity: {@code getConnection().getChannel()}. */
    public interface ConnectedPlayer extends Player {
        Connection getConnection();
    }

    public record Connection(io.netty.channel.Channel getChannel) {
    }

    private static Object defaultFor(Method method) {
        Class<?> type = method.getReturnType();
        if (type == boolean.class) {
            return false;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == double.class) {
            return 0.0d;
        }
        if (type == float.class) {
            return 0.0f;
        }
        if (type == Optional.class) {
            return Optional.empty();
        }
        if (type == List.class || type == Collection.class) {
            return List.of();
        }
        return null;
    }

    private static Object objectMethod(Object proxy, Method method, Object[] args, String name) {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> name;
        };
    }

    private FakeServer newServer(String name) {
        FakeServer server = new FakeServer(name);
        ServerInfo info = new ServerInfo(name, new InetSocketAddress("127.0.0.1", 25565));
        server.registered = proxyOf(RegisteredServer.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "server:" + name);
            }
            return switch (method.getName()) {
                case "getServerInfo" -> info;
                case "getPlayersConnected" -> {
                    List<Player> list = new ArrayList<>();
                    for (FakePlayer fp : server.players) {
                        list.add(fp.player);
                    }
                    yield list;
                }
                case "sendPluginMessage" -> {
                    onCompanionRequest(server, (byte[]) args[1]);
                    yield true;
                }
                default -> defaultFor(method);
            };
        });
        return server;
    }

    private Player newPlayer(FakePlayer fp) {
        Connection connection = fp.network == null ? null : new Connection(proxyOf(io.netty.channel.Channel.class, (proxy, method, args) ->
                switch (method.getName()) {
                    case "eventLoop" -> fp.network;
                    case "isActive", "isOpen", "isRegistered" -> fp.online;
                    case "isWritable" -> fp.writable;
                    default -> method.getDeclaringClass() == Object.class ? objectMethod(proxy, method, args, "channel:" + fp.name) : defaultFor(method);
                }));
        Class<? extends Player> type = connection == null ? Player.class : ConnectedPlayer.class;
        return proxyOf(type, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "player:" + fp.name);
            }
            return switch (method.getName()) {
                case "getUniqueId" -> fp.id;
                case "getUsername" -> fp.name;
                case "isActive" -> fp.online;
                case "getPing" -> 25L;
                case "hasPermission" -> permissions.test(fp, (String) args[0]);
                case "getConnection" -> connection;
                case "getCurrentServer" -> fp.currentServerHidden || fp.server == null ? Optional.empty() : Optional.of(fp.connection);
                case "sendPluginMessage" -> {
                    if (fp.network == null || fp.network.inEventLoop()) {
                        send(fp, (ChannelIdentifier) args[0], (byte[]) args[1]);
                    } else {
                        fp.network.execute(() -> send(fp, (ChannelIdentifier) args[0], (byte[]) args[1]));
                    }
                    yield true;
                }
                default -> defaultFor(method);
            };
        });
    }

    private ServerConnection newConnection(FakePlayer fp) {
        return newConnection(fp, () -> fp.server);
    }

    private ServerConnection newConnection(FakePlayer fp, java.util.function.Supplier<FakeServer> server) {
        return proxyOf(ServerConnection.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "connection:" + fp.name);
            }
            return switch (method.getName()) {
                case "getServer" -> server.get().registered;
                case "getServerInfo" -> server.get().registered.getServerInfo();
                case "getPlayer" -> fp.player;
                default -> defaultFor(method);
            };
        });
    }

    private ProxyServer newProxy() {
        Scheduler scheduler = proxyOf(Scheduler.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "scheduler");
            }
            if (method.getName().equals("buildTask")) {
                Runnable runnable = (Runnable) args[1];
                long[] delay = {0L};
                Scheduler.TaskBuilder[] self = new Scheduler.TaskBuilder[1];
                self[0] = proxyOf(Scheduler.TaskBuilder.class, (p2, m2, a2) -> {
                    if (m2.getDeclaringClass() == Object.class) {
                        return objectMethod(p2, m2, a2, "taskBuilder");
                    }
                    switch (m2.getName()) {
                        case "delay":
                            if (a2[0] instanceof Duration d) {
                                delay[0] = d.toMillis();
                            } else {
                                delay[0] = ((TimeUnit) a2[1]).toMillis((Long) a2[0]);
                            }
                            return self[0];
                        case "schedule":
                            BridgeHarness.this.schedule(runnable, delay[0]);
                            return proxyOf(ScheduledTask.class, (p3, m3, a3) -> {
                                if (m3.getDeclaringClass() == Object.class) {
                                    return objectMethod(p3, m3, a3, "task");
                                }
                                return m3.getName().equals("status") ? TaskStatus.SCHEDULED : defaultFor(m3);
                            });
                        default:
                            return m2.getReturnType().isInstance(self[0]) ? self[0] : defaultFor(m2);
                    }
                });
                return self[0];
            }
            return defaultFor(method);
        });
        Object commandManager = proxyOf(com.velocitypowered.api.command.CommandManager.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "commands");
            }
            if (method.getName().equals("metaBuilder")) {
                com.velocitypowered.api.command.CommandMeta.Builder[] builder = new com.velocitypowered.api.command.CommandMeta.Builder[1];
                builder[0] = proxyOf(com.velocitypowered.api.command.CommandMeta.Builder.class, (p2, m2, a2) -> {
                    if (m2.getDeclaringClass() == Object.class) {
                        return objectMethod(p2, m2, a2, "metaBuilder");
                    }
                    if (m2.getName().equals("build")) {
                        return proxyOf(com.velocitypowered.api.command.CommandMeta.class, (p3, m3, a3) -> defaultFor(m3));
                    }
                    return m2.getReturnType().isInstance(builder[0]) ? builder[0] : defaultFor(m2);
                });
                return builder[0];
            }
            if (method.getName().equals("register") && args.length == 2 && args[1] instanceof com.velocitypowered.api.command.SimpleCommand simple) {
                command = simple;
            }
            return defaultFor(method);
        });
        Object registrar = proxyOf(com.velocitypowered.api.proxy.messages.ChannelRegistrar.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "registrar");
            }
            return defaultFor(method);
        });
        return proxyOf(ProxyServer.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "proxy");
            }
            return switch (method.getName()) {
                case "getScheduler" -> scheduler;
                case "getCommandManager" -> commandManager;
                case "getChannelRegistrar" -> registrar;
                case "getAllPlayers" -> {
                    List<Player> list = new ArrayList<>();
                    for (FakePlayer fp : new ArrayList<>(players.values())) {
                        list.add(fp.player);
                    }
                    yield list;
                }
                case "getPlayer" -> {
                    if (args[0] instanceof UUID id) {
                        FakePlayer fp = players.get(id);
                        yield fp == null ? Optional.empty() : Optional.of(fp.player);
                    }
                    String name = String.valueOf(args[0]);
                    for (FakePlayer fp : players.values()) {
                        if (fp.name.equalsIgnoreCase(name)) {
                            yield Optional.of(fp.player);
                        }
                    }
                    yield Optional.empty();
                }
                default -> defaultFor(method);
            };
        });
    }

    private Logger newLogger() {
        return proxyOf(Logger.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "logger");
            }
            String name = method.getName();
            if ((name.equals("warn") || name.equals("error")) && args != null && args.length > 0 && args[0] instanceof String message) {
                StringBuilder text = new StringBuilder(message);
                for (int i = 1; i < args.length; i++) {
                    text.append(" | ").append(args[i]);
                }
                synchronized (counters) {
                    counters.warnings.add(text.toString());
                }
            }
            return defaultFor(method);
        });
    }

    Path dataDir() {
        return dataDir;
    }
}
