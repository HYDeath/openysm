package rip.ysm.velocity;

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
import java.util.concurrent.TimeUnit;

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

    /** One YSM packet the bridge sent to a player. */
    record Received(int packetId, int entityId, boolean clearsAction, String action, long atMillis) {
    }

    static final class Counters {
        final Map<Integer, Integer> byPacket = new TreeMap<>();
        final Map<UUID, List<Received>> perPlayer = new HashMap<>();
        int ysmTotal;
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
        final int entityId;
        FakeServer server;
        Player player;
        ServerConnection connection;
        /** True only while {@code ServerConnectedEvent} is being delivered. Velocity has not assigned the connection yet. */
        boolean currentServerHidden;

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

    long now() {
        synchronized (this) {
            return nowMillis;
        }
    }

    private void schedule(Runnable run, long delayMillis) {
        synchronized (this) {
            queue.add(new Task(nowMillis + Math.max(0L, delayMillis), sequence++, run));
        }
    }

    /** Runs everything that comes due within the next {@code millis} of virtual time. */
    void advance(long millis) {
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
    private final Path dataDir;
    private final Class<?> bridgeClass;
    private final Object bridge;
    private final ProxyServer proxy;
    private final Method onPluginMessage;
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
        this.onPluginMessage = bridgeClass.getMethod("onPluginMessage", PluginMessageEvent.class);
        this.onServerConnected = bridgeClass.getMethod("onServerConnected", ServerConnectedEvent.class);
        this.onDisconnect = bridgeClass.getMethod("onDisconnect", com.velocitypowered.api.event.connection.DisconnectEvent.class);
        bridgeClass.getMethod("onInit", ProxyInitializeEvent.class).invoke(bridge, new ProxyInitializeEvent());
    }

    void shutdown() {
        try {
            bridgeClass.getMethod("onShutdown", com.velocitypowered.api.event.proxy.ProxyShutdownEvent.class)
                    .invoke(bridge, new com.velocitypowered.api.event.proxy.ProxyShutdownEvent());
        } catch (Throwable ignored) {
            // older bridge builds have no shutdown hook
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
        FakePlayer fp = new FakePlayer(idOf(index), "Player" + index, nextEntityId++);
        players.put(fp.id, fp);
        fp.player = newPlayer(fp);
        fp.connection = newConnection(fp);
        moveTo(fp, servers.get(serverName), null, companionHello);
        return fp;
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
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        } finally {
            fp.currentServerHidden = false;
        }
        if (!companionHello) {
            return;
        }
        // the backend's companion plugin says hello and reports the entity id about one second after a join
        schedule(() -> {
            if (fp.server == to) {
                companionSays(to, fp, helloPayload());
                companionSays(to, fp, entityIdPayload(fp));
            }
        }, 1000L);
    }

    void disconnect(FakePlayer fp) {
        try {
            fp.server.players.remove(fp);
            onDisconnect.invoke(bridge, new com.velocitypowered.api.event.connection.DisconnectEvent(fp.player,
                    com.velocitypowered.api.event.connection.DisconnectEvent.LoginStatus.SUCCESSFUL_LOGIN));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    /** A message the backend's companion plugin sends through {@code carrier}'s connection. */
    void companionSays(FakeServer server, FakePlayer carrier, byte[] payload) {
        dispatch(carrier.connection, carrier.player, COMPANION_CHANNEL, payload);
    }

    /** A packet the player's YSM client sends. */
    void clientSends(FakePlayer fp, byte[] innerPacket) {
        dispatch(fp.player, fp.connection, YSM_CHANNEL, YsmWire.wrap(innerPacket));
    }

    private void dispatch(Object source, Object target, String channel, byte[] data) {
        try {
            PluginMessageEvent event = new PluginMessageEvent(
                    (com.velocitypowered.api.proxy.messages.ChannelMessageSource) source,
                    (com.velocitypowered.api.proxy.messages.ChannelMessageSink) target,
                    MinecraftChannelIdentifier.from(channel), data);
            onPluginMessage.invoke(bridge, event);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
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

    static byte[] trackPayload(UUID viewer, UUID tracked) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, 6);
        writeUuid(out, viewer);
        writeUuid(out, tracked);
        return out.toByteArray();
    }

    static byte[] playAnimationByName(String name) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.C2S_PLAY_ANIMATION_BY_NAME);
        YsmWire.writeUtf(out, name);
        return out.toByteArray();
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

    private void onSent(FakePlayer fp, ChannelIdentifier channel, byte[] data) {
        if (!YSM_CHANNEL.equals(channel.getId())) {
            return;
        }
        byte[] inner = YsmWire.unwrap(data);
        if (inner == null || inner.length == 0) {
            return;
        }
        int packetId = inner[0] & 0xFF;
        synchronized (counters) {
            counters.ysmTotal++;
            counters.byPacket.merge(packetId, 1, Integer::sum);
            Received received = describe(inner, packetId);
            counters.perPlayer.computeIfAbsent(fp.id, k -> new ArrayList<>()).add(received);
            if (received.clearsAction()) {
                counters.actionClears++;
            }
        }
        if (packetId == BridgeProtocol.S2C_VERSION_CHECK) {
            // a YSM client answers the version check right away
            schedule(() -> clientSends(fp, new byte[]{(byte) BridgeProtocol.C2S_VERSION_CHECK}), 50L);
        }
    }

    private Received describe(byte[] inner, int packetId) {
        int entityId = -1;
        boolean clears = false;
        String action = "";
        try {
            int[] offset = {1};
            if (packetId == BridgeProtocol.S2C_SET_MODEL) {
                entityId = YsmWire.readVarInt(inner, offset);
                YsmWire.readUtf(inner, offset);
                YsmWire.readUtf(inner, offset);
                offset[0]++; // disabled flag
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
            } else if (packetId == BridgeProtocol.S2C_PLAYER_STATE || packetId == BridgeProtocol.S2C_EXECUTE_MOLANG) {
                entityId = YsmWire.readVarInt(inner, offset);
            }
        } catch (RuntimeException ignored) {
            // a packet this parser does not understand is just counted
        }
        return new Received(packetId, entityId, clears, action, now());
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
        return proxyOf(Player.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "player:" + fp.name);
            }
            return switch (method.getName()) {
                case "getUniqueId" -> fp.id;
                case "getUsername" -> fp.name;
                case "isActive" -> true;
                case "getPing" -> 25L;
                case "hasPermission" -> true;
                case "getCurrentServer" -> fp.currentServerHidden ? Optional.empty() : Optional.of(fp.connection);
                case "sendPluginMessage" -> {
                    onSent(fp, (ChannelIdentifier) args[0], (byte[]) args[1]);
                    yield true;
                }
                default -> defaultFor(method);
            };
        });
    }

    private ServerConnection newConnection(FakePlayer fp) {
        return proxyOf(ServerConnection.class, (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, method, args, "connection:" + fp.name);
            }
            return switch (method.getName()) {
                case "getServer" -> fp.server.registered;
                case "getServerInfo" -> fp.server.registered.getServerInfo();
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
