package rip.ysm.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.DisconnectEvent;
import com.velocitypowered.api.event.connection.PluginMessageEvent;
import com.velocitypowered.api.event.player.ServerConnectedEvent;
import com.velocitypowered.api.event.proxy.ProxyInitializeEvent;
import com.velocitypowered.api.event.proxy.ProxyShutdownEvent;
import com.velocitypowered.api.plugin.Plugin;
import com.velocitypowered.api.plugin.annotation.DataDirectory;
import com.velocitypowered.api.proxy.Player;
import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.ServerConnection;
import com.velocitypowered.api.proxy.messages.ChannelIdentifier;
import com.velocitypowered.api.proxy.messages.MinecraftChannelIdentifier;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import org.slf4j.Logger;
import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

@Plugin(
        id = "openysm-velocity-bridge",
        name = "OpenYSMVelocityBridge",
        version = "1.1.1",
        description = "Velocity proxy bridge for OpenYSM model and action synchronization across backend servers.",
        authors = {"OpenYSM"}
)
public final class OpenYSMVelocityBridge {

    private final ProxyServer proxy;
    private final Logger logger;
    private final Path dataDirectory;

    private ChannelIdentifier ysmChannel;
    private ChannelIdentifier companionChannel;

    private ModelIndex modelIndex;

    // Per-player state
    private final Map<UUID, SyncSession> syncSessions = new ConcurrentHashMap<>();
    private final Map<UUID, Integer> entityIds = new ConcurrentHashMap<>();          // player -> entity id on its current server
    private final Map<UUID, ModelState> playerModels = new ConcurrentHashMap<>();
    /** Persisted model + settings per player; the map lives in {@link #stateStore}, which writes it asynchronously. */
    private Map<UUID, PersistedState> persistedStates = new ConcurrentHashMap<>();
    private PlayerStateStore stateStore;
    /** The action each player is currently playing. Looping ones are re-applied after a backend switch. */
    private final Map<UUID, ActionState> playerActions = new ConcurrentHashMap<>();
    /** Pre-force snapshot; key present means a live overlay is active. Never written to disk. */
    private final Map<UUID, ModelState> savedBeforeForce = new ConcurrentHashMap<>();
    /** FORCE arrived before the player was visible on the proxy. */
    private final Map<UUID, ModelState> pendingForce = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> readyClients = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> mutedFollowers = ConcurrentHashMap.newKeySet();
    /** What the last index sent to each player contained, so a refresh can be skipped when nothing changed for that player. */
    private final Map<UUID, SentIndex> lastSentIndex = new ConcurrentHashMap<>();
    /** Players whose sync could not start because the model index was not built yet; synced as soon as it is. */
    private final Set<UUID> syncDeferred = ConcurrentHashMap.newKeySet();
    /** Per-player limiter for client gameplay packets (molang, animations, feedback). */
    private final Map<UUID, TokenBucket> packetLimiters = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastLimitWarning = new ConcurrentHashMap<>();
    /** Source of unique connection generations (a plain per-player counter could repeat after a reconnect). */
    private final AtomicLong generationCounter = new AtomicLong();
    /** Replaced on every backend switch / disconnect so delayed tasks cannot fire on a stale connection. */
    private final Map<UUID, Long> connectGeneration = new ConcurrentHashMap<>();
    /** Handshake already started for this player's current {@link #connectGeneration} value. */
    private final Map<UUID, Long> handshakeStartedGeneration = new ConcurrentHashMap<>();
    /** Generation in which the client answered the version check (it can process YSM packets). */
    private final Map<UUID, Long> readyGeneration = new ConcurrentHashMap<>();
    /** Generation for which the full announce (own state out, everyone's state in) already ran. */
    private final Map<UUID, Long> announcedGeneration = new ConcurrentHashMap<>();
    private final Set<UUID> announcePending = ConcurrentHashMap.newKeySet();
    /** Owners whose private model is being made visible to others (one delayed re-broadcast each). */
    private final Set<UUID> visibilityRebroadcastPending = ConcurrentHashMap.newKeySet();
    /** When each client last asked for a model resync (a looping client must not become a sync storm). */
    private final Map<UUID, Long> lastClientResync = new ConcurrentHashMap<>();
    /** When each backend last said hello (companion sends one per player join). */
    private final Map<String, Long> lastHelloMillis = new ConcurrentHashMap<>();
    /** Removed model id -> replacement id, from model-aliases.txt. */
    private volatile Map<String, String> modelAliases = Map.of();
    /** Velocity server names (lowercase) that sent a companion packet this proxy lifetime. */
    private final Set<String> detectedManagedServers = ConcurrentHashMap.newKeySet();
    /** Velocity server names (lowercase) that timed out waiting for a companion. */
    private final Set<String> detectedUnmanagedServers = ConcurrentHashMap.newKeySet();
    /**
     * FancyNpcs NPC entity id -> the YSM model it wears, per backend server. An NPC's numeric entity id
     * is only unique within one backend, so the key includes the server name.
     */
    private final Map<String, NpcState> npcStates = new ConcurrentHashMap<>();
    /** Backend servers whose companion speaks a protocol new enough to send NPC packets. */
    private final Set<String> npcCapableServers = ConcurrentHashMap.newKeySet();
    /** Proxy -> companion native NPC setting request: UUID, requestId, npcName, key, value. */
    private static final int P2M_NPC_CONFIGURE = 6;
    private static final int MAX_NPC_SETTINGS = 512;
    private static final long NPC_REQUEST_TIMEOUT_NANOS = java.util.concurrent.TimeUnit.SECONDS.toNanos(15L);
    /** An editor reply belongs to one backend and one player connection generation only. */
    private record PendingNpcRequest(UUID owner, String backend, long generation, long deadlineNanos) { }
    private final Map<Integer, PendingNpcRequest> npcRequestOwners = new ConcurrentHashMap<>();
    private final AtomicInteger nextNpcRequestId = new AtomicInteger();

    // config
    private long modelSyncBytesPerSecond = 200L * 1024L * 1024L;
    private boolean allowUpload = false;
    private boolean allowLocalModels = false;
    private String defaultModelId = "misc/1_alex";
    private String defaultTextureId = "tartaric_acid";
    /** Force-unmanaged Velocity server names (lowercase). Wins over everything else. */
    private Set<String> unmanagedServers = Set.of();
    /** If non-empty, only these Velocity server names (lowercase) are OpenYSM-managed. */
    private Set<String> managedServers = Set.of();
    private long companionWaitMillis = 3000L;
    /** Cap for one player's model download, so a single new client cannot take the whole global budget. */
    private long modelSyncPlayerBytesPerSecond = 8L * 1024L * 1024L;
    /** Model syncs started per second for players who are already online (reload / private-model refreshes). */
    private double resyncPlayersPerSecond = 3.0d;
    /** Model syncs started per second for players who are joining. */
    private double joinSyncsPerSecond = 20.0d;
    private int transferThreads = 4;
    private int pingWatchSeconds = 60;

    /** Global download budget shared by every transfer thread. */
    private TokenBucket globalBytes = new TokenBucket(32.0d * 1024.0d * 1024.0d, 32.0d * 1024.0d * 1024.0d);
    private ResyncQueue resyncQueue;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "OpenYSM-Velocity-Scheduler");
        t.setDaemon(true);
        return t;
    });
    /** Model download threads; each handles one player's requested models at a time. */
    private ExecutorService transferExecutor;
    private final ExecutorService reloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenYSM-Velocity-Reload");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean reloadRunning = new AtomicBoolean(false);

    private static final int MAX_CHUNK_SIZE = 30720;
    /** A sync that has not finished after this long is considered stuck and may be replaced. */
    private static final long SYNC_SESSION_TIMEOUT_MILLIS = 30_000L;
    /** A backend that said hello this recently does not get asked for every player's entity id again. */
    private static final long HELLO_REFRESH_MILLIS = 60_000L;
    /** Actions without loop information are only replayed for this long after they started. */
    private static final long UNKNOWN_LOOP_ACTION_MAX_AGE_MILLIS = 10L * 60L * 1000L;
    private static final int MAX_ANIMATION_NAME_LENGTH = 128;
    private static final int MAX_ANIMATION_EXPRESSION_BYTES = 1024;
    private static final int MAX_FEEDBACK_VARIABLES = 64;
    /** Upper bound for one editor NPC list, so a corrupt or hostile companion cannot blow up the proxy. */
    private static final int MAX_NPC_LIST_ENTRIES = 4096;

    @Inject
    public OpenYSMVelocityBridge(ProxyServer proxy, Logger logger, @DataDirectory Path dataDirectory) {
        this.proxy = proxy;
        this.logger = logger;
        this.dataDirectory = dataDirectory;
    }

    @Subscribe
    public void onInit(ProxyInitializeEvent event) {
        loadConfig();
        AtomicLong transferThreadIds = new AtomicLong();
        transferExecutor = Executors.newFixedThreadPool(Math.max(1, transferThreads), r -> {
            Thread t = new Thread(r, "OpenYSM-Velocity-Model-Sync-" + transferThreadIds.incrementAndGet());
            t.setDaemon(true);
            return t;
        });
        stateStore = new PlayerStateStore(dataDirectory.resolve("player-states.properties"), logger, 2000L);
        persistedStates = stateStore.states();
        stateStore.load();
        resyncQueue = new ResyncQueue(this::startQueuedSync, joinSyncsPerSecond, resyncPlayersPerSecond, scheduler);
        ysmChannel = MinecraftChannelIdentifier.from(getYsmChannelString());
        companionChannel = MinecraftChannelIdentifier.from(BridgeProtocol.COMPANION_CHANNEL);
        proxy.getChannelRegistrar().register(ysmChannel, companionChannel);

        Path ysmRoot = dataDirectory.resolve("config").resolve("yes_steve_model");
        modelIndex = new ModelIndex(java.util.logging.Logger.getLogger("OpenYSM"), ysmRoot);
        startReload(false, false, null);
        registerCommands();
        logger.info("[OpenYSM] Velocity bridge enabled. YSM channel={}, companion channel={}, "
                        + "unmanaged-servers={}, managed-servers={}, companion-wait-millis={}",
                getYsmChannelString(), BridgeProtocol.COMPANION_CHANNEL,
                unmanagedServers, managedServers, companionWaitMillis);
        logger.info("[OpenYSM] Model transfer: {} MiB/s total, {} MiB/s per player, {} threads; "
                        + "resync {} players/s (joining: {} players/s)",
                modelSyncBytesPerSecond / (1024 * 1024), modelSyncPlayerBytesPerSecond / (1024 * 1024), transferThreads,
                resyncPlayersPerSecond, joinSyncsPerSecond);
    }

    @Subscribe
    public void onShutdown(ProxyShutdownEvent event) {
        if (resyncQueue != null) {
            resyncQueue.close();
        }
        if (stateStore != null) {
            stateStore.close();
        }
        scheduler.shutdownNow();
        reloadExecutor.shutdownNow();
        if (transferExecutor != null) {
            transferExecutor.shutdownNow();
        }
    }

    private void registerCommands() {
        com.velocitypowered.api.command.CommandManager cm = proxy.getCommandManager();
        com.velocitypowered.api.command.CommandMeta meta = cm.metaBuilder("ysmbridge")
                .aliases("openysmproxy", "openysm", "oysm")
                .plugin(this)
                .build();
        cm.register(meta, (com.velocitypowered.api.command.SimpleCommand) invocation -> {
            com.velocitypowered.api.command.CommandSource src = invocation.source();
            String[] args = invocation.arguments();
            if (!src.hasPermission("openysm.admin")) {
                src.sendMessage(net.kyori.adventure.text.Component.text("你没有权限执行这个命令。"));
                return;
            }
            if (args.length >= 1 && (args[0].equalsIgnoreCase("status") || args[0].equalsIgnoreCase("状态") || args[0].equalsIgnoreCase("stats") || args[0].equalsIgnoreCase("统计"))) {
                sendStatus(src);
                return;
            }
            if (args.length >= 1 && (args[0].equalsIgnoreCase("reload") || args[0].equalsIgnoreCase("重载"))) {
                boolean force = args.length >= 2 && (args[1].equalsIgnoreCase("force") || args[1].equalsIgnoreCase("强制"));
                if (startReload(true, force, src)) {
                    src.sendMessage(net.kyori.adventure.text.Component.text(
                            "OpenYSM 正在后台重载模型索引（只重新解析有变化的模型）。只有模型列表真的变了，才会分批同步在线玩家"
                                    + (force ? "（已指定 force：无论是否变化都同步）" : "") + "，完成后会在这里和控制台汇报。"));
                } else {
                    src.sendMessage(net.kyori.adventure.text.Component.text("已经有一次重载或清理在运行，请等它结束后再试。"));
                }
                return;
            }
            if (args.length >= 1 && (args[0].equalsIgnoreCase("cleancache") || args[0].equalsIgnoreCase("清理缓存"))) {
                if (!reloadRunning.compareAndSet(false, true)) {
                    src.sendMessage(net.kyori.adventure.text.Component.text("已经有一次重载或清理在运行，请等它结束后再试。"));
                    return;
                }
                src.sendMessage(net.kyori.adventure.text.Component.text("正在后台清理没有被任何模型引用的服务端缓存文件……"));
                reloadExecutor.execute(() -> {
                    try {
                        long[] result = modelIndex.cleanOrphanCaches();
                        String message = "OpenYSM 已清理 " + result[0] + " 个孤儿缓存文件，释放约 " + (result[1] / 1024L) + " MB";
                        logger.info("[OpenYSM] {}", message);
                        src.sendMessage(net.kyori.adventure.text.Component.text(message));
                    } catch (Exception e) {
                        logger.warn("[OpenYSM] Cache cleanup failed: {}", e.toString());
                    } finally {
                        reloadRunning.set(false);
                    }
                });
                return;
            }
            if (args.length >= 3 && (args[0].equalsIgnoreCase("force") || args[0].equalsIgnoreCase("强制"))) {
                Player target = proxy.getPlayer(args[1]).orElse(null);
                if (target == null) {
                    src.sendMessage(net.kyori.adventure.text.Component.text("找不到玩家：" + args[1]));
                    return;
                }
                String texture = args.length >= 4 ? args[3] : "";
                forceModel(target, args[2], texture);
                src.sendMessage(net.kyori.adventure.text.Component.text(
                        "已强制 " + target.getUsername() + " → " + args[2] + (texture.isBlank() ? "" : " / " + texture)));
                return;
            }
            if (args.length >= 2 && (args[0].equalsIgnoreCase("clear") || args[0].equalsIgnoreCase("还原"))) {
                Player target = proxy.getPlayer(args[1]).orElse(null);
                if (target == null) {
                    src.sendMessage(net.kyori.adventure.text.Component.text("找不到玩家：" + args[1]));
                    return;
                }
                clearForcedModel(target.getUniqueId());
                src.sendMessage(net.kyori.adventure.text.Component.text("已还原 " + target.getUsername() + " 的强制模型"));
                return;
            }
            src.sendMessage(net.kyori.adventure.text.Component.text(
                    "用法：/ysmbridge <reload [force]|status|cleancache|force <玩家> <模型> [贴图]|clear <玩家>>"));
        });
    }

    /** Report per-player YSM handshake state + current model — replaces the old /openysm status. */
    private void sendStatus(com.velocitypowered.api.command.CommandSource src) {
        java.util.List<Player> all = new ArrayList<>(proxy.getAllPlayers());
        all.sort(java.util.Comparator.comparing(Player::getUsername, String.CASE_INSENSITIVE_ORDER));
        long ready = all.stream().filter(p -> readyClients.contains(p.getUniqueId())).count();
        src.sendMessage(net.kyori.adventure.text.Component.text("=== OpenYSM 客户端统计 ==="));
        src.sendMessage(net.kyori.adventure.text.Component.text(
                "在线 " + all.size() + " 人，已握手(装了YSM并通讯正常) " + ready + " 人，未握手 " + (all.size() - ready) + " 人"));
        src.sendMessage(net.kyori.adventure.text.Component.text(
                "服务端模型索引: " + (modelIndex == null ? 0 : modelIndex.serverModels().size()) + " 个，动画目录: "
                        + (modelIndex == null ? 0 : modelIndex.modelPacks().size()) + " 个封面包"));
        src.sendMessage(net.kyori.adventure.text.Component.text(
                "OpenYSM 接管: managed=" + detectedManagedServers + " auto-unmanaged=" + detectedUnmanagedServers
                        + " config-unmanaged=" + unmanagedServers + " config-managed=" + managedServers));
        ModelIndex.ReloadReport report = modelIndex == null ? null : modelIndex.lastReport();
        if (report != null) {
            src.sendMessage(net.kyori.adventure.text.Component.text("上次重载: " + report.summary()));
        }
        if (resyncQueue != null) {
            src.sendMessage(net.kyori.adventure.text.Component.text(
                    "同步队列: 等待 " + resyncQueue.size() + " 人，近 60 秒发起 " + resyncQueue.startedLastMinute()
                            + " 次，累计 " + resyncQueue.startedTotal() + " 次（排队超时丢弃 " + resyncQueue.droppedTotal() + "）"));
        }
        if (stateStore != null) {
            src.sendMessage(net.kyori.adventure.text.Component.text(
                    "玩家状态: " + persistedStates.size() + " 条，已写盘 " + stateStore.writeCount() + " 次"));
        }
        if (modelIndex != null && !modelIndex.failureSummaries().isEmpty()) {
            List<String> failures = modelIndex.failureSummaries();
            src.sendMessage(net.kyori.adventure.text.Component.text("无法使用的模型 " + failures.size() + " 个（解析失败，所有人都看不到）："));
            for (int i = 0; i < Math.min(5, failures.size()); i++) {
                src.sendMessage(net.kyori.adventure.text.Component.text("  - " + failures.get(i)));
            }
        }
        for (Player p : all) {
            boolean ok = readyClients.contains(p.getUniqueId());
            ModelState st = playerModels.get(p.getUniqueId());
            boolean forced = savedBeforeForce.containsKey(p.getUniqueId());
            String model = st == null ? "无" : st.modelId + (forced ? " (强制)" : "");
            String backend = p.getCurrentServer()
                    .map(conn -> conn.getServer().getServerInfo().getName() + " (" + ysmMode(conn.getServer()).label + ")")
                    .orElse("无");
            src.sendMessage(net.kyori.adventure.text.Component.text(
                    (ok ? "[√] " : "[×] ") + p.getUsername() + " | 模型: " + model + " | 后端: " + backend));
        }
    }

    private String getYsmChannelString() {
        return BridgeProtocol.YSM_CHANNEL;
    }

    private void loadConfig() {
        try {
            Files.createDirectories(dataDirectory);
            Path cfg = dataDirectory.resolve("config.properties");
            Properties props = new Properties();
            if (Files.isRegularFile(cfg)) {
                try (var in = Files.newBufferedReader(cfg)) {
                    props.load(in);
                }
            } else {
                props.setProperty("allow-upload", "false");
                props.setProperty("allow-local-models", "false");
                props.setProperty("default-model-id", "misc/1_alex");
                props.setProperty("default-texture-id", "tartaric_acid");
                props.setProperty("model-sync-mib-per-second", "32");
                props.setProperty("model-sync-player-mib-per-second", "8");
                props.setProperty("model-transfer-threads", "4");
                props.setProperty("resync-players-per-second", "3");
                props.setProperty("join-syncs-per-second", "20");
                props.setProperty("reload-ping-watch-seconds", "60");
                props.setProperty("unmanaged-servers", "");
                props.setProperty("managed-servers", "");
                props.setProperty("companion-wait-millis", "3000");
                try (var out = Files.newBufferedWriter(cfg)) {
                    props.store(out, "OpenYSM Velocity bridge config");
                }
            }
            boolean wroteNewKeys = false;
            if (!props.containsKey("unmanaged-servers")) {
                props.setProperty("unmanaged-servers", "");
                wroteNewKeys = true;
            }
            if (!props.containsKey("managed-servers")) {
                props.setProperty("managed-servers", "");
                wroteNewKeys = true;
            }
            if (!props.containsKey("companion-wait-millis")) {
                props.setProperty("companion-wait-millis", "3000");
                wroteNewKeys = true;
            }
            // Tunables added in 1.1.0: written out with their defaults so an operator can see and change them.
            for (String[] entry : new String[][]{
                    {"model-sync-player-mib-per-second", "8"},
                    {"model-transfer-threads", "4"},
                    {"resync-players-per-second", "3"},
                    {"join-syncs-per-second", "20"},
                    {"reload-ping-watch-seconds", "60"}}) {
                if (!props.containsKey(entry[0])) {
                    props.setProperty(entry[0], entry[1]);
                    wroteNewKeys = true;
                }
            }
            if (wroteNewKeys) {
                try (var out = Files.newBufferedWriter(cfg)) {
                    props.store(out, "OpenYSM Velocity bridge config");
                }
            }
            allowUpload = Boolean.parseBoolean(props.getProperty("allow-upload", "false"));
            allowLocalModels = Boolean.parseBoolean(props.getProperty("allow-local-models", "false"));
            defaultModelId = props.getProperty("default-model-id", "misc/1_alex");
            defaultTextureId = props.getProperty("default-texture-id", "tartaric_acid");
            long mib = Long.parseLong(props.getProperty("model-sync-mib-per-second", "32"));
            modelSyncBytesPerSecond = Math.max(1L, mib) * 1024L * 1024L;
            long playerMib = parseLongOr(props, "model-sync-player-mib-per-second", 8L);
            modelSyncPlayerBytesPerSecond = Math.max(1L, playerMib) * 1024L * 1024L;
            transferThreads = (int) Math.max(1L, Math.min(16L, parseLongOr(props, "model-transfer-threads", 4L)));
            resyncPlayersPerSecond = Math.max(0.2d, parseDoubleOr(props, "resync-players-per-second", 3.0d));
            joinSyncsPerSecond = Math.max(0.5d, parseDoubleOr(props, "join-syncs-per-second", 20.0d));
            pingWatchSeconds = (int) Math.max(0L, Math.min(600L, parseLongOr(props, "reload-ping-watch-seconds", 60L)));
            globalBytes = new TokenBucket(modelSyncBytesPerSecond, modelSyncBytesPerSecond);
            unmanagedServers = parseServerList(props.getProperty("unmanaged-servers", ""));
            managedServers = parseServerList(props.getProperty("managed-servers", ""));
            companionWaitMillis = Math.max(0L, Long.parseLong(props.getProperty("companion-wait-millis", "3000")));
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to load config: {}", e.getMessage());
        }
    }

    /**
     * Reads {@code model-aliases.txt}: one {@code oldModelId => newModelId} per line (blank lines and lines
     * starting with # are ignored). Lets a model be removed (for example a duplicate) without resetting the
     * players who had selected it: they are moved to the replacement the next time they are announced.
     */
    private void loadAliases() {
        Path file = dataDirectory.resolve("model-aliases.txt");
        if (!Files.isRegularFile(file)) {
            modelAliases = Map.of();
            return;
        }
        try {
            Map<String, String> loaded = new java.util.HashMap<>();
            for (String line : Files.readAllLines(file, java.nio.charset.StandardCharsets.UTF_8)) {
                String trimmed = line.strip();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int arrow = trimmed.indexOf("=>");
                if (arrow <= 0) {
                    continue;
                }
                String from = trimmed.substring(0, arrow).strip();
                String to = trimmed.substring(arrow + 2).strip();
                if (!from.isEmpty() && !to.isEmpty() && !from.equals(to)) {
                    loaded.put(from, to);
                }
            }
            modelAliases = Map.copyOf(loaded);
            logger.info("[OpenYSM] Loaded {} model alias(es) from {}", loaded.size(), file.getFileName());
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to read {}: {}", file.getFileName(), e.toString());
        }
    }

    private static long parseLongOr(Properties props, String key, long fallback) {
        try {
            return Long.parseLong(props.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static double parseDoubleOr(Properties props, String key, double fallback) {
        try {
            return Double.parseDouble(props.getProperty(key, String.valueOf(fallback)).trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static Set<String> parseServerList(String raw) {
        Set<String> out = ConcurrentHashMap.newKeySet();
        if (raw == null || raw.isBlank()) {
            return out;
        }
        for (String part : raw.split("[,\\s]+")) {
            if (!part.isBlank()) {
                out.add(part.trim().toLowerCase(Locale.ROOT));
            }
        }
        return out;
    }

    private enum YsmMode {
        MANAGED("managed"),
        UNMANAGED("unmanaged"),
        UNKNOWN("waiting-companion");

        private final String label;

        YsmMode(String label) {
            this.label = label;
        }
    }

    private static String serverKey(RegisteredServer server) {
        return server.getServerInfo().getName().toLowerCase(Locale.ROOT);
    }

    /** An NPC entity id is only unique inside one backend, so the map key carries the server name. */
    private static String npcKey(RegisteredServer server, int entityId) {
        return serverKey(server) + '#' + entityId;
    }

    /** Drops every NPC mapping remembered for one backend (its entity ids are meaningless after a restart). */
    private void dropNpcStates(RegisteredServer server) {
        String prefix = serverKey(server) + '#';
        npcStates.keySet().removeIf(key -> key.startsWith(prefix));
    }

    /**
     * Pushes one NPC's YSM model to one player. Deliberately separate from {@link #sendFullStateTo}:
     * an NPC has no persisted state, no molang variables and no action history, so it only ever needs
     * the bare set-model packet.
     */
    private void sendNpcModelTo(Player viewer, int entityId, String modelId, String textureId, String actionName) {
        if (modelId == null || modelId.isBlank()) {
            return;
        }
        sendYsm(viewer, YsmWire.wrap(buildSetModelPacketWithoutAnimation(entityId, modelId, textureId)));
        // The action rides in its own player-state packet, sent after the model so the client already has
        // the assembly when it resolves the animation name. An empty key is meaningful: it clears the
        // action, which is how an admin removes an idle animation from an NPC.
        sendYsm(viewer, YsmWire.wrap(buildPlayerAnimationState(entityId, actionName == null ? "" : actionName)));
    }

    /**
     * Re-sends an NPC's appearance to everyone on its backend after an admin edit, so the change is
     * visible immediately rather than only when a viewer happens to re-track the NPC.
     *
     * <p>Only a real change is pushed: the companion re-announces every NPC on start and on each list
     * request, and echoing those to every player would be a packet storm on a busy server.</p>
     */
    private void pushNpcUpdate(RegisteredServer server, NpcState previous, NpcState current) {
        if (current == null) {
            return;
        }
        if (previous != null && previous.sameAppearance(current)) {
            return;
        }
        for (Player viewer : server.getPlayersConnected()) {
            // sendYsm already filters clients that never completed the YSM handshake.
            sendNpcModelTo(viewer, current.entityId, current.modelId, current.textureId, current.actionName);
        }
    }

    private YsmMode ysmMode(RegisteredServer server) {
        String key = serverKey(server);
        if (unmanagedServers.contains(key)) {
            return YsmMode.UNMANAGED;
        }
        if (!managedServers.isEmpty()) {
            return managedServers.contains(key) ? YsmMode.MANAGED : YsmMode.UNMANAGED;
        }
        if (detectedManagedServers.contains(key)) {
            return YsmMode.MANAGED;
        }
        if (detectedUnmanagedServers.contains(key)) {
            return YsmMode.UNMANAGED;
        }
        return YsmMode.UNKNOWN;
    }

    private boolean isManagedBackend(RegisteredServer server) {
        return ysmMode(server) == YsmMode.MANAGED;
    }

    private boolean isPlayerOnManagedBackend(Player player) {
        return player.getCurrentServer().map(conn -> isManagedBackend(conn.getServer())).orElse(false);
    }

    private long bumpGeneration(UUID playerId) {
        long generation = generationCounter.incrementAndGet();
        connectGeneration.put(playerId, generation);
        return generation;
    }

    private long currentGeneration(UUID playerId) {
        Long gen = connectGeneration.get(playerId);
        return gen == null ? 0L : gen;
    }

    private boolean generationMatches(Player player, long expected) {
        return player.isActive() && currentGeneration(player.getUniqueId()) == expected;
    }

    /**
     * Companion hello / entity-id (or any companion packet) means this Velocity backend is
     * OpenYSM-managed. Starts handshake for players still waiting on this server.
     */
    private void markManaged(RegisteredServer server) {
        String key = serverKey(server);
        if (unmanagedServers.contains(key)) {
            return;
        }
        if (!managedServers.isEmpty() && !managedServers.contains(key)) {
            return;
        }
        detectedUnmanagedServers.remove(key);
        if (!detectedManagedServers.add(key)) {
            // Already known as managed. This method runs for every companion packet, so the player list
            // is not walked again here. Players who arrive later are started from ServerConnectedEvent,
            // and a companion hello retries anyone whose handshake never started.
            return;
        }
        logger.info("[OpenYSM] Backend '{}' is OpenYSM-managed (companion present)", server.getServerInfo().getName());
        for (Player player : server.getPlayersConnected()) {
            beginOpenYsmSession(player, 1L);
        }
    }

    private void markUnmanaged(RegisteredServer server, String reason) {
        String key = serverKey(server);
        if (unmanagedServers.contains(key) || detectedManagedServers.contains(key)) {
            return;
        }
        if (!managedServers.isEmpty()) {
            return;
        }
        if (detectedUnmanagedServers.add(key)) {
            logger.info("[OpenYSM] Backend '{}' left unmanaged ({}); OpenYSM will not handshake or push models",
                    server.getServerInfo().getName(), reason);
        }
    }

    /**
     * Start the OpenYSM handshake + model sync for {@code player} on their current managed backend.
     * No-op if this connection generation already started, or the backend is not managed.
     *
     * <p>Velocity fires {@code ServerConnectedEvent} before {@code setConnectedServer}, so
     * {@code getCurrentServer()} is empty for the whole listener. Bailing out on that used to skip
     * every player who joined a backend that was already OpenYSM-managed; the check therefore
     * happens again after {@code delayMillis}, once the connection has been assigned.</p>
     */
    private void beginOpenYsmSession(Player player, long delayMillis) {
        beginOpenYsmSession(player, delayMillis, 0);
    }

    private void beginOpenYsmSession(Player player, long delayMillis, int attempt) {
        UUID id = player.getUniqueId();
        long gen = currentGeneration(id);
        if (gen <= 0L) {
            return;
        }
        // Empty means "still switching". Only a connection we can already see as unmanaged is a hard skip.
        if (player.getCurrentServer().filter(conn -> !isManagedBackend(conn.getServer())).isPresent()) {
            return;
        }
        boolean[] already = {false};
        handshakeStartedGeneration.compute(id, (k, previous) -> {
            if (previous != null && previous == gen) {
                already[0] = true;
                return previous;
            }
            return gen;
        });
        if (already[0]) {
            return;
        }
        proxy.getScheduler().buildTask(this, () -> {
            if (!generationMatches(player, gen)) {
                return;
            }
            if (player.getCurrentServer().isEmpty()) {
                // Still between servers. Drop the claim so this same generation can try again,
                // including a later companion hello if the retries run out.
                handshakeStartedGeneration.remove(id, gen);
                if (attempt < 5) {
                    beginOpenYsmSession(player, 1000L, attempt + 1);
                }
                return;
            }
            if (!isPlayerOnManagedBackend(player)) {
                return;
            }
            String backend = player.getCurrentServer()
                    .map(conn -> conn.getServer().getServerInfo().getName())
                    .orElse("?");
            logger.info("[OpenYSM] Sending version check to {} on {}", player.getUsername(), backend);
            sendVersionCheck(player);
            scheduleModelSync(player);
            // The companion reports a player's entity id by itself right after they join. Only ask for
            // the whole roster when this player's id has not arrived: a "report everyone" request makes
            // the backend answer once per online player.
            if (!entityIds.containsKey(id)) {
                player.getCurrentServer().ifPresent(conn -> requestCompanionEntityIds(conn.getServer()));
            }
        }).delay(Duration.ofMillis(Math.max(1L, delayMillis))).schedule();
    }

    // =====================================================================================
    // Player lifecycle
    // =====================================================================================

    @Subscribe
    public void onServerConnected(ServerConnectedEvent event) {
        Player player = event.getPlayer();
        UUID id = player.getUniqueId();
        long gen = bumpGeneration(id);
        clearNpcRequests(id);
        handshakeStartedGeneration.remove(id);
        // New backend: the client handshakes again and the entity id is stale until the companion reports the new one.
        entityIds.remove(id);
        readyGeneration.remove(id);
        announcedGeneration.remove(id);
        lastSentIndex.remove(id);
        syncSessions.remove(id);
        if (resyncQueue != null) {
            resyncQueue.remove(id);
        }

        RegisteredServer server = event.getServer();
        YsmMode mode = ysmMode(server);
        if (mode == YsmMode.UNMANAGED) {
            logger.info("[OpenYSM] {} joined unmanaged backend '{}'; skipping OpenYSM handshake/sync",
                    player.getUsername(), server.getServerInfo().getName());
            return;
        }
        if (mode == YsmMode.MANAGED) {
            // The new connection is not visible on the player yet. The session waits out that window,
            // then sends the same version check the first managed pass sends to players already online.
            beginOpenYsmSession(player, 1500L);
            return;
        }
        // Unknown: probe for a companion, then either handshake or leave native YSM alone.
        requestCompanionEntityIds(server);
        proxy.getScheduler().buildTask(this, () -> {
            if (!generationMatches(player, gen)) {
                return;
            }
            YsmMode now = ysmMode(server);
            if (now == YsmMode.MANAGED) {
                beginOpenYsmSession(player, 1L);
                return;
            }
            if (now == YsmMode.UNMANAGED) {
                return;
            }
            markUnmanaged(server, "no companion after " + companionWaitMillis + "ms");
        }).delay(java.time.Duration.ofMillis(Math.max(1L, companionWaitMillis))).schedule();
    }

    @Subscribe
    public void onDisconnect(DisconnectEvent event) {
        UUID id = event.getPlayer().getUniqueId();
        // Nothing scheduled for the old connection may match a later one, so just forget the generation.
        connectGeneration.remove(id);
        clearNpcRequests(id);
        handshakeStartedGeneration.remove(id);
        readyGeneration.remove(id);
        announcedGeneration.remove(id);
        announcePending.remove(id);
        syncSessions.remove(id);
        entityIds.remove(id);
        readyClients.remove(id);
        lastSentIndex.remove(id);
        syncDeferred.remove(id);
        packetLimiters.remove(id);
        lastLimitWarning.remove(id);
        lastClientResync.remove(id);
        playerActions.remove(id);
        if (resyncQueue != null) {
            resyncQueue.remove(id);
        }
        savedBeforeForce.remove(id);
        pendingForce.remove(id);
        ModelState model = playerModels.remove(id);
        if (model != null) {
            broadcastToServer(event.getPlayer(), YsmWire.wrap(buildJoinAnimationFollowPacket(model.entityId, false)), false);
        }
        mutedFollowers.remove(id);
    }

    // =====================================================================================
    // Plugin message routing
    // =====================================================================================

    @Subscribe
    public void onPluginMessage(PluginMessageEvent event) {
        ChannelIdentifier id = event.getIdentifier();
        if (id.equals(ysmChannel)) {
            RegisteredServer backend = null;
            Player player = null;
            if (event.getSource() instanceof Player p) {
                player = p;
                backend = p.getCurrentServer().map(ServerConnection::getServer).orElse(null);
            } else if (event.getSource() instanceof ServerConnection conn) {
                backend = conn.getServer();
            }
            // Only consume YSM on OpenYSM-managed backends. Native 1.20.1 YSM (and unknown backends
            // still waiting for a companion) must be forwarded, not eaten by the proxy.
            if (backend == null || !isManagedBackend(backend)) {
                return;
            }
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            if (player != null) {
                handleYsmFromClient(player, event.getData());
            }
            return;
        }
        if (id.equals(companionChannel)) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            if (event.getSource() instanceof ServerConnection conn) {
                handleCompanion(conn.getServer(), event.getData());
            }
        }
    }

    private void handleYsmFromClient(Player player, byte[] data) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        byte[] inner = YsmWire.unwrap(data);
        if (inner == null || inner.length == 0) {
            return;
        }
        int packetId = inner[0] & 0xFF;
        if (isGameplayPacket(packetId) && !allowGameplayPacket(player)) {
            return;
        }
        switch (packetId) {
            case BridgeProtocol.C2S_VERSION_CHECK -> {
                UUID playerId = player.getUniqueId();
                readyClients.add(playerId);
                // The editor command stays hidden unless the proxy explicitly authorizes this connection.
                // This is only a UI affordance; every incoming editor request is checked again below.
                boolean npcAdmin = player.hasPermission("openysm.npc.admin");
                sendNpcEditResult(player, -1, npcAdmin, npcAdmin ? "NPC 编辑权限已确认"
                        : "需要 openysm.npc.admin 权限");
                long generation = currentGeneration(playerId);
                if (generation > 0L) {
                    readyGeneration.put(playerId, generation);
                }
                scheduleModelSync(player);
                // The client can process YSM packets from here on: apply the player's own model and
                // everyone else's models once for this connection. It does not depend on when (or
                // whether) the model sync below starts, so hopping between backends quickly still ends
                // with correct models.
                requestAnnounce(player, 500L, true);
            }
            case BridgeProtocol.C2S_MODEL_SYNC -> handleModelSync(player, Arrays.copyOfRange(inner, 1, inner.length));
            case BridgeProtocol.C2S_SWITCH_MODEL -> relaySwitchModel(player, inner);
            case BridgeProtocol.C2S_PLAY_ANIMATION -> relayPlayAnimation(player, inner);
            case BridgeProtocol.C2S_COMPLETE_FEEDBACK -> relayCompleteFeedback(player, inner);
            case BridgeProtocol.C2S_EXECUTE_MOLANG -> relayExecuteMolang(player, inner);
            case BridgeProtocol.C2S_ANIMATION_EXPRESSION -> relayAnimationExpression(player, inner);
            case BridgeProtocol.C2S_SWING_ARM -> relaySwingArm(player, inner);
            case BridgeProtocol.C2S_JOIN_ANIMATION_FOLLOW -> relayJoinAnimationFollow(player, inner);
            case BridgeProtocol.C2S_PLAY_ANIMATION_BY_NAME -> relayPlayAnimationByName(player, inner);
            case BridgeProtocol.C2S_REQUEST_MODEL_RESYNC -> resyncPlayer(player);
            case BridgeProtocol.C2S_NPC_EDITOR -> relayNpcEditor(player, inner);
            default -> {
            }
        }
    }

    /**
     * Dispatches one admin editor request. The payload's first field after the discriminator is the op,
     * matching {@code C2SNpcEditorPacket}: 0 = request the NPC list, 1 = edit YSM, 2 = configure native settings.
     *
     * <p>All operations need {@code openysm.npc.admin}: the editor can change what every player sees, so a
     * player who merely has the mod installed must not be able to use it.</p>
     */
    private void relayNpcEditor(Player sender, byte[] inner) {
        if (!sender.hasPermission("openysm.npc.admin")) {
            sendNpcEditResult(sender, -1, false, "需要 openysm.npc.admin 权限");
            return;
        }
        Optional<ServerConnection> conn = sender.getCurrentServer();
        if (conn.isEmpty()) {
            return;
        }
        // Editor requests must ride the requester's connection: the companion verifies its carrier UUID.
        RegisteredServer server = conn.get().getServer();
        if (!npcCapableServers.contains(serverKey(server))) {
            sendNpcEditResult(sender, 0, false, "该后端未启用 NPC 支持（companion 版本过旧）");
            return;
        }
        int[] offset = {1};
        int op = YsmWire.readVarInt(inner, offset);
        if (op == 0) {
            int requestId = trackNpcRequest(sender, server);
            conn.get().sendPluginMessage(companionChannel, buildNpcListRequest(sender.getUniqueId(), requestId));
            return;
        }
        if (op != 1 && op != 2) {
            return;
        }
        String npcName = YsmWire.readUtf(inner, offset);
        String modelId = YsmWire.readUtf(inner, offset);
        String textureId = YsmWire.readUtf(inner, offset);
        String actionName = YsmWire.readUtf(inner, offset);
        String clickAction = YsmWire.readUtf(inner, offset);
        if (npcName == null || modelId == null || textureId == null || actionName == null || clickAction == null) {
            return;
        }
        if (op == 2) {
            // CONFIGURE retains the client's six-field layout: modelId = key, textureId = value.
            if (npcName.isBlank() || npcName.length() > 128
                    || modelId.isBlank() || modelId.length() > 128 || textureId.length() > 4096
                    || actionName.length() > 128 || clickAction.length() > 128) {
                return;
            }
            int requestId = trackNpcRequest(sender, server);
            conn.get().sendPluginMessage(companionChannel,
                    buildNpcConfigure(sender.getUniqueId(), requestId, npcName, modelId, textureId));
            return;
        }
        // Cheap sanity limits: an NPC name or a model id longer than this is not a real edit.
        if (npcName.isBlank() || npcName.length() > 128
                || modelId.length() > 256 || textureId.length() > 256
                || actionName.length() > 128 || clickAction.length() > 256) {
            return;
        }
        int requestId = trackNpcRequest(sender, server);
        conn.get().sendPluginMessage(companionChannel, buildNpcEdit(sender.getUniqueId(), requestId, npcName, modelId,
                textureId, actionName, clickAction));
    }

    private void handleCompanion(RegisteredServer server, byte[] data) {
        markManaged(server);
        int[] offset = {0};
        int packetId = YsmWire.readVarInt(data, offset);
        switch (packetId) {
            case BridgeProtocol.M2P_HELLO -> {
                int proto = YsmWire.readVarInt(data, offset);
                String name = YsmWire.readUtf(data, offset);
                if (proto >= BridgeProtocol.COMPANION_PROTO_VERSION) {
                    npcCapableServers.add(serverKey(server));
                } else {
                    npcCapableServers.remove(serverKey(server));
                    // A companion that predates the NPC packets: drop anything we kept for it so stale
                    // entity ids cannot be reused by a later restart of that backend.
                    dropNpcStates(server);
                }
                // The companion says hello for every player that joins. Asking it to report all entity
                // ids each time made the backend answer once per online player (and every answer used to
                // trigger a re-broadcast), so only the first hello in a while gets the full request.
                long now = System.currentTimeMillis();
                Long previous = lastHelloMillis.put(serverKey(server), now);
                if (previous == null || now - previous > HELLO_REFRESH_MILLIS) {
                    logger.info("[OpenYSM] Companion connected from backend '{}' (proto {})", name, proto);
                    sendCompanion(server, buildRequestEntityIds());
                    if (proto >= BridgeProtocol.COMPANION_PROTO_VERSION) {
                        sendCompanion(server, buildRequestNpcs());
                    }
                }
                // Hello also covers a companion process coming back, and anyone markManaged missed
                // because they were not in the player list yet. A generation that already started
                // (or is already in sync) is left alone.
                if (isManagedBackend(server)) {
                    for (Player online : server.getPlayersConnected()) {
                        beginOpenYsmSession(online, 1L);
                    }
                }
            }
            case BridgeProtocol.M2P_ENTITY_ID -> {
                UUID uuid = readUuid(data, offset);
                int entityId = YsmWire.readVarInt(data, offset);
                if (uuid != null && entityId >= 0) {
                    Integer previousId = entityIds.put(uuid, entityId);
                    // Only a new or changed id needs work. A "report everyone" answer repeats the ids we
                    // already know, which must not trigger another announce.
                    if (previousId == null || previousId != entityId) {
                        proxy.getPlayer(uuid).ifPresent(this::onEntityIdResolved);
                    }
                }
            }
            case BridgeProtocol.M2P_PROJECTILE -> {
                UUID uuid = readUuid(data, offset);
                int projectileId = YsmWire.readVarInt(data, offset);
                proxy.getPlayer(uuid).ifPresent(p -> {
                    ModelState state = playerModels.get(uuid);
                    if (state != null) {
                        broadcastToServer(p, YsmWire.wrap(buildOwnedEntityModelPacket(
                                BridgeProtocol.S2C_SYNC_PROJECTILE_MODEL, projectileId, state.modelId)), true);
                    }
                });
            }
            case BridgeProtocol.M2P_VEHICLE -> {
                UUID uuid = readUuid(data, offset);
                int vehicleId = YsmWire.readVarInt(data, offset);
                proxy.getPlayer(uuid).ifPresent(p -> {
                    ModelState state = playerModels.get(uuid);
                    if (state != null) {
                        broadcastToServer(p, YsmWire.wrap(buildOwnedEntityModelPacket(
                                BridgeProtocol.S2C_SYNC_VEHICLE_MODEL, vehicleId, state.modelId)), true);
                    }
                });
            }
            case BridgeProtocol.M2P_TRACK -> {
                UUID viewerId = readUuid(data, offset);
                UUID trackedId = readUuid(data, offset);
                if (viewerId == null || trackedId == null || viewerId.equals(trackedId)) {
                    return;
                }
                Player viewer = proxy.getPlayer(viewerId).orElse(null);
                Player tracked = proxy.getPlayer(trackedId).orElse(null);
                if (viewer == null || tracked == null) {
                    return;
                }
                // The viewer just got the tracked player in view. Push the tracked player's
                // persistent appearance (model + molang size/shape vars) to ONLY this viewer so the
                // YSM model shows instantly instead of vanilla-skin-then-YSM. Live emotes are NOT
                // replayed here (that would restart the emote+sound from the start for the viewer).
                // The viewer already has the model cached, so this is just a tiny set-model packet.
                sendFullStateTo(viewer, tracked);
            }
            case BridgeProtocol.M2P_FORCE_MODEL -> {
                UUID uuid = readUuid(data, offset);
                String modelId = YsmWire.readUtf(data, offset);
                String textureId = YsmWire.readUtf(data, offset);
                if (uuid != null && modelId != null && !modelId.isBlank()) {
                    forceModelFromBackend(uuid, modelId, textureId == null ? "" : textureId);
                }
            }
            case BridgeProtocol.M2P_CLEAR_FORCE -> {
                UUID uuid = readUuid(data, offset);
                if (uuid != null) {
                    clearForcedModel(uuid);
                }
            }
            case BridgeProtocol.M2P_NPC_STATE -> {
                int entityId = YsmWire.readVarInt(data, offset);
                String npcName = YsmWire.readUtf(data, offset);
                String modelId = YsmWire.readUtf(data, offset);
                String textureId = YsmWire.readUtf(data, offset);
                String actionName = YsmWire.readUtf(data, offset);
                if (entityId < 0 || modelId == null || modelId.isBlank()) {
                    return;
                }
                String key = npcKey(server, entityId);
                NpcState previous = npcStates.put(key,
                        new NpcState(entityId, npcName == null ? "" : npcName, modelId,
                                textureId == null ? "" : textureId,
                                actionName == null ? "" : actionName));
                // 管理员刚改过：已经看得见这个 NPC 的玩家必须立刻换装/换动作，否则要等他们
                // 走远再回来才会正确。
                pushNpcUpdate(server, previous, npcStates.get(key));
            }
            case BridgeProtocol.M2P_NPC_CLEAR -> {
                int entityId = YsmWire.readVarInt(data, offset);
                if (entityId >= 0 && npcStates.remove(npcKey(server, entityId)) != null) {
                    // The NPC lost its YSM model (or the entity is gone). Viewers must drop the model now: otherwise they keep
                    // drawing it, and the client's per-UUID state cache even restores it when they re-track the NPC.
                    byte[] clear = YsmWire.wrap(buildNpcModelClearPacket(entityId));
                    for (Player viewer : server.getPlayersConnected()) {
                        sendYsm(viewer, clear);
                    }
                }
            }
            case BridgeProtocol.M2P_NPC_VIEW -> {
                UUID viewerId = readUuid(data, offset);
                int entityId = YsmWire.readVarInt(data, offset);
                String modelId = YsmWire.readUtf(data, offset);
                String textureId = YsmWire.readUtf(data, offset);
                String actionName = YsmWire.readUtf(data, offset);
                if (viewerId == null || entityId < 0 || modelId == null || modelId.isBlank()) {
                    return;
                }
                Player viewer = proxy.getPlayer(viewerId).orElse(null);
                if (viewer == null) {
                    return;
                }
                // The companion states the mapping inline, so a viewer that arrives right after the
                // proxy restarted still gets the model even if the earlier NPC_STATE was missed.
                npcStates.put(npcKey(server, entityId),
                        new NpcState(entityId, "", modelId, textureId == null ? "" : textureId,
                                actionName == null ? "" : actionName));
                sendNpcModelTo(viewer, entityId, modelId, textureId == null ? "" : textureId,
                        actionName == null ? "" : actionName);
            }
            case BridgeProtocol.M2P_NPC_ACTION_ONCE -> {
                UUID viewerId = readUuid(data, offset);
                int entityId = YsmWire.readVarInt(data, offset);
                String actionName = YsmWire.readUtf(data, offset);
                if (viewerId == null || entityId < 0 || actionName == null || actionName.isBlank()) {
                    return;
                }
                Player viewer = proxy.getPlayer(viewerId).orElse(null);
                if (viewer == null) {
                    return;
                }
                // Deliberately not written into npcStates and not broadcast: this is one viewer's click.
                sendYsm(viewer, YsmWire.wrap(buildPlayerAnimationState(entityId, actionName)));
                scheduleNpcIdleRestore(server, viewer, entityId, actionName);
            }
            case BridgeProtocol.M2P_NPC_LIST -> handleNpcList(server, data, offset);
            case BridgeProtocol.M2P_NPC_EDIT_RESULT -> handleNpcEditResult(server, data, offset);
            default -> {
            }
        }
    }

    /** How long an NPC click animation is shown when neither its model nor the built-in default model knows its length. */
    private static final float NPC_CLICK_FALLBACK_SECONDS = 3.0f;

    /** Latest click per viewer and NPC, so an older click's timer cannot cut a newer click short. */
    private final Map<String, Long> npcClickTokens = new ConcurrentHashMap<>();
    private final java.util.concurrent.atomic.AtomicLong npcClickSeq = new java.util.concurrent.atomic.AtomicLong();

    /**
     * A click animation plays once: after its length, put the viewer's copy of the NPC back on the NPC's own standing
     * action. Without this a looping emote kept playing for that viewer until they re-tracked the NPC, and a one-shot emote
     * fell back to the plain idle instead of the configured one. Length: the NPC model's, else the built-in default
     * model's, else {@link #NPC_CLICK_FALLBACK_SECONDS}.
     */
    private void scheduleNpcIdleRestore(RegisteredServer server, Player viewer, int entityId, String actionName) {
        String key = npcKey(server, entityId);
        NpcState npc = npcStates.get(key);
        ModelIndex.AnimationCatalog catalog = npc == null || modelIndex == null ? null : modelIndex.animationCatalog(npc.modelId);
        if (npc == null) {
            return;
        }
        Float seconds = catalog == null ? null : catalog.length(actionName);
        if (seconds == null && modelIndex != null) {
            // Models without their own extraN play the built-in default model's ones on the client.
            ModelIndex.AnimationCatalog builtIn = modelIndex.animationCatalog("default");
            seconds = builtIn == null ? null : builtIn.length(actionName);
        }
        if (seconds == null || seconds <= 0.0f) {
            seconds = NPC_CLICK_FALLBACK_SECONDS;
        }
        long delay = Math.max(250L, Math.min(60_000L, (long) (seconds * 1000.0f)));
        String tokenKey = viewer.getUniqueId() + "|" + key;
        long token = npcClickSeq.incrementAndGet();
        npcClickTokens.put(tokenKey, token);
        scheduler.schedule(() -> {
            if (!npcClickTokens.remove(tokenKey, token) || !viewer.isActive()) {
                return;
            }
            NpcState now = npcStates.get(key);
            if (now != null) {
                // An empty key clears the action, which shows the plain idle.
                sendYsm(viewer, YsmWire.wrap(buildPlayerAnimationState(entityId, now.actionName)));
            }
        }, delay, java.util.concurrent.TimeUnit.MILLISECONDS);
    }

    private int trackNpcRequest(Player owner, RegisteredServer backend) {
        int requestId = nextNpcRequestId.incrementAndGet();
        PendingNpcRequest pending = new PendingNpcRequest(owner.getUniqueId(), serverKey(backend),
                currentGeneration(owner.getUniqueId()), System.nanoTime() + NPC_REQUEST_TIMEOUT_NANOS);
        npcRequestOwners.put(requestId, pending);
        scheduler.schedule(() -> npcRequestOwners.remove(requestId, pending),
                NPC_REQUEST_TIMEOUT_NANOS, java.util.concurrent.TimeUnit.NANOSECONDS);
        return requestId;
    }

    private void clearNpcRequests(UUID owner) {
        npcRequestOwners.entrySet().removeIf(entry -> entry.getValue().owner().equals(owner));
    }

    /** Consume a reply only from its originating backend; stale sessions never receive it. */
    private Player takeNpcRequestOwner(RegisteredServer backend, int requestId) {
        PendingNpcRequest pending = npcRequestOwners.get(requestId);
        if (pending == null || !pending.backend().equals(serverKey(backend))) {
            return null;
        }
        if (!npcRequestOwners.remove(requestId, pending)) {
            return null;
        }
        Player owner = proxy.getPlayer(pending.owner()).orElse(null);
        if (System.nanoTime() - pending.deadlineNanos() >= 0L
                || pending.generation() <= 0L || owner == null
                || !generationMatches(owner, pending.generation())
                || !owner.hasPermission("openysm.npc.admin")) {
            return null;
        }
        return owner.getCurrentServer()
                .filter(conn -> pending.backend().equals(serverKey(conn.getServer())))
                .map(conn -> owner).orElse(null);
    }

    /** Companion answer to an editor list request; relayed to the one player that asked. */
    private void handleNpcList(RegisteredServer backend, byte[] data, int[] offset) {
        int requestId = YsmWire.readVarInt(data, offset);
        Player owner = takeNpcRequestOwner(backend, requestId);
        if (owner == null) {
            return;
        }
        int count = YsmWire.readVarInt(data, offset);
        if (count < 0 || count > MAX_NPC_LIST_ENTRIES) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.S2C_NPC_LIST);
        YsmWire.writeVarInt(out, count);
        for (int i = 0; i < count; i++) {
            String name = YsmWire.readUtf(data, offset);
            String modelId = YsmWire.readUtf(data, offset);
            String textureId = YsmWire.readUtf(data, offset);
            String actionName = YsmWire.readUtf(data, offset);
            String clickAction = YsmWire.readUtf(data, offset);
            int entityId = YsmWire.readVarInt(data, offset);
            if (name == null) {
                return;
            }
            YsmWire.writeUtf(out, name);
            YsmWire.writeUtf(out, modelId == null ? "" : modelId);
            YsmWire.writeUtf(out, textureId == null ? "" : textureId);
            YsmWire.writeUtf(out, actionName == null ? "" : actionName);
            YsmWire.writeUtf(out, clickAction == null ? "" : clickAction);
            YsmWire.writeVarInt(out, entityId);
            int settingCount = YsmWire.readVarInt(data, offset);
            if (settingCount < 0 || settingCount > MAX_NPC_SETTINGS) {
                return;
            }
            YsmWire.writeVarInt(out, settingCount);
            for (int j = 0; j < settingCount; j++) {
                String key = YsmWire.readUtf(data, offset);
                String value = YsmWire.readUtf(data, offset);
                if (key == null || value == null || key.length() > 128 || value.length() > 4096) {
                    return;
                }
                YsmWire.writeUtf(out, key);
                YsmWire.writeUtf(out, value);
            }
        }
        sendYsm(owner, YsmWire.wrap(out.toByteArray()));
    }

    /** Companion answer to an editor change; only the author hears about it. */
    private void handleNpcEditResult(RegisteredServer backend, byte[] data, int[] offset) {
        int requestId = YsmWire.readVarInt(data, offset);
        Player owner = takeNpcRequestOwner(backend, requestId);
        if (owner == null) {
            return;
        }
        int ok = YsmWire.readUnsignedByte(data, offset);
        String message = YsmWire.readUtf(data, offset);
        sendNpcEditResult(owner, requestId, ok != 0, message);
    }

    private void onEntityIdResolved(Player player) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        UUID id = player.getUniqueId();
        Integer entityId = entityIds.get(id);
        if (entityId == null) {
            return;
        }
        ModelState pending = pendingForce.remove(id);
        if (pending != null && pending.modelId != null && !pending.modelId.isBlank()) {
            forceModel(player, pending.modelId, pending.textureId == null ? "" : pending.textureId);
        }
        ModelState state = playerModels.get(id);
        if (state != null) {
            state.entityId = entityId;
        }
        // The entity id is what every model/animation packet is addressed with, so the player's state
        // can go out now (announceNow also waits for the client's handshake).
        requestAnnounce(player, 200L, true);
    }

    // =====================================================================================
    // Announce: who learns about whom, exactly once per connection
    // =====================================================================================

    /**
     * Asks for the "announce" of {@code player}: their own state goes to their own client, every other
     * player's state goes to them, and their state goes to every other player. It runs once the client
     * handshake has completed AND the backend has reported the entity id, whichever happens last.
     *
     * <p>This used to be re-run from five different places (version check, entity id report, end of
     * model sync, resync, backend hello) and each run broadcast to the whole server, so one player
     * joining cost O(players^2) packets and cleared everybody's playing action. At most one announce is
     * pending per player now, and the {@code full} variant (expressions included) runs once per
     * connection.</p>
     */
    private void requestAnnounce(Player player, long delayMillis, boolean full) {
        UUID id = player.getUniqueId();
        long gen = currentGeneration(id);
        if (gen <= 0L || !isPlayerOnManagedBackend(player)) {
            return;
        }
        if (!announcePending.add(id)) {
            return;
        }
        proxy.getScheduler().buildTask(this, () -> {
            announcePending.remove(id);
            try {
                if (!generationMatches(player, gen) || !isPlayerOnManagedBackend(player)) {
                    return;
                }
                Long ready = readyGeneration.get(id);
                if (ready == null || ready != gen || !entityIds.containsKey(id)) {
                    // the missing piece (handshake or entity id) requests the announce again when it arrives
                    return;
                }
                boolean first = !Long.valueOf(gen).equals(announcedGeneration.get(id));
                announcedGeneration.put(id, gen);
                announceNow(player, full || first);
            } catch (RuntimeException e) {
                logger.warn("[OpenYSM] Announce failed for {}: {}", player.getUsername(), e.toString());
            }
        }).delay(Duration.ofMillis(Math.max(1L, delayMillis))).schedule();
    }

    private void announceNow(Player player, boolean full) {
        ensureModelState(player);
        sendOwnState(player, full);
        replayKnownModelsTo(player);
        replayNpcModelsTo(player);
        broadcastFullState(player, full);
    }

    /**
     * Re-sends every NPC model on this player's backend to them.
     *
     * <p>Needed because an NPC's model is normally pushed when the companion reports the NPC as newly
     * visible, and that can happen while this player's YSM handshake is still pending — {@link #sendYsm}
     * drops packets for those clients, so the NPC would stay invisible until the viewer re-tracked it.
     * The announce runs exactly once per connection after the handshake, which is the right moment.</p>
     */
    private void replayNpcModelsTo(Player player) {
        Optional<ServerConnection> conn = player.getCurrentServer();
        if (conn.isEmpty()) {
            return;
        }
        RegisteredServer server = conn.get().getServer();
        String prefix = serverKey(server) + '#';
        for (Map.Entry<String, NpcState> entry : npcStates.entrySet()) {
            if (!entry.getKey().startsWith(prefix)) {
                continue;
            }
            NpcState npc = entry.getValue();
            sendNpcModelTo(player, npc.entityId, npc.modelId, npc.textureId, npc.actionName);
        }
    }

    /**
     * Makes sure {@link #playerModels} holds the model the player should be wearing: the forced overlay
     * while one is active, otherwise their persisted choice if they may still use it, otherwise the
     * default model (which is then persisted). Sends nothing unless the model has to change.
     */
    private void ensureModelState(Player player) {
        UUID id = player.getUniqueId();
        int entityId = entityId(player);
        if (savedBeforeForce.containsKey(id)) {
            ModelState forced = playerModels.get(id);
            if (forced != null && forced.modelId != null && entityId >= 0) {
                applyForcedAppearance(player, forced.modelId, forced.textureId);
            }
            return;
        }
        PersistedState state = persistedStates.get(id);
        String modelId = state == null ? null : state.modelId;
        String textureId = state == null ? null : state.textureId;
        if (modelIndex == null || !modelIndex.isReady() || modelIndex.serverModels().isEmpty()) {
            // Right after a proxy start the model list is still being built, so permissions cannot be judged
            // yet. An index with no model at all means the model folders are missing or unreadable, not that
            // every model was deleted. Never fall back to (and persist) the default model now: keep what the
            // player chose; the announce that follows their model sync checks again.
            if (modelId != null && textureId != null) {
                playerModels.put(id, new ModelState(modelId, textureId, entityId));
            }
            return;
        }
        if (modelId != null && !modelIndex.serverModelById().containsKey(modelId)) {
            // The model file was removed or renamed (for example a duplicate cleanup). If there is a
            // replacement listed in model-aliases.txt, move the player to it instead of resetting them.
            String replacement = modelAliases.get(modelId);
            if (replacement != null && modelIndex.serverModelById().containsKey(replacement)) {
                logger.info("[OpenYSM] {}: model '{}' no longer exists, using '{}' instead", player.getUsername(), modelId, replacement);
                state.modelId = replacement;
                savePersisted();
                modelId = replacement;
            }
        }
        if (modelId == null || textureId == null || !canUseModel(player, modelId)) {
            applyDefaultModel(player);
            return;
        }
        ModelState current = playerModels.get(id);
        if (current == null || !modelId.equals(current.modelId) || !textureId.equals(current.textureId)) {
            playerModels.put(id, new ModelState(modelId, textureId, entityId));
        } else {
            current.entityId = entityId;
        }
    }

    /**
     * Sends the player's own state to their own client: model (with the action they are playing, if it is
     * one that keeps playing), the molang variables and, in the full variant, their saved expressions.
     * It never carries a "clear the action" marker; only an actual model change does.
     */
    private void sendOwnState(Player player, boolean full) {
        UUID id = player.getUniqueId();
        ModelState model = playerModels.get(id);
        int entityId = entityId(player);
        if (model == null || entityId < 0 || model.modelId == null || model.textureId == null) {
            return;
        }
        sendYsm(player, YsmWire.wrap(buildSetModelFor(entityId, model, id)));
        PersistedState state = persistedStates.get(id);
        if (state == null) {
            return;
        }
        if (full) {
            for (String expression : state.expressionsSnapshot()) {
                sendYsm(player, YsmWire.wrap(buildExecuteMolangPacket(entityId, expression)));
            }
        }
        byte[] molang = buildMolangStatePacket(entityId, state);
        if (molang != null) {
            sendYsm(player, YsmWire.wrap(molang));
        }
    }

    /**
     * Sends {@code source}'s full YSM state to every other handshaked player on its backend. The source's
     * own client is served by {@link #sendOwnState}. The full variant also sends the saved expressions
     * (appearance toggles the owner configured).
     */
    private void broadcastFullState(Player source, boolean full) {
        Optional<ServerConnection> conn = source.getCurrentServer();
        if (conn.isEmpty()) {
            return;
        }
        UUID sourceId = source.getUniqueId();
        int entityId = entityId(source);
        PersistedState state = persistedStates.get(sourceId);
        List<String> expressions = full && state != null && entityId >= 0 ? state.expressionsSnapshot() : List.of();
        for (Player target : conn.get().getServer().getPlayersConnected()) {
            if (target.getUniqueId().equals(sourceId)) {
                continue;
            }
            sendFullStateTo(target, source);
            for (String expression : expressions) {
                sendYsm(target, YsmWire.wrap(buildExecuteMolangPacket(entityId, expression)));
            }
        }
    }

    // =====================================================================================
    // Handshake + version
    // =====================================================================================

    private void sendVersionCheck(Player player) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_VERSION_CHECK);
        YsmWire.writeUtf(out, BridgeProtocol.YSM_VERSION);
        YsmWire.writeUtf(out, BridgeProtocol.YSM_BRAND);
        out.write(allowUpload ? 1 : 0);
        sendYsmRaw(player, YsmWire.wrap(out.toByteArray()));
    }

    // =====================================================================================
    // Model sync state machine (packets 01-05)
    // =====================================================================================

    /** A player joining (or switching backend) needs the index before it can see any model. */
    private void scheduleModelSync(Player player) {
        scheduleModelSync(player, ResyncQueue.Reason.JOIN, 500L);
    }

    /**
     * Every request to start a model sync goes through {@link #resyncQueue}: requests for the same player
     * are merged and starts are paced, so a reload or a private-model owner joining can no longer start a
     * full sync for the whole server in the same second.
     */
    private void scheduleModelSync(Player player, ResyncQueue.Reason reason, long delayMillis) {
        if (resyncQueue == null || !isPlayerOnManagedBackend(player)) {
            return;
        }
        resyncQueue.enqueue(player.getUniqueId(), reason, delayMillis);
    }

    /** {@link ResyncQueue.Worker}: runs on the queue's scheduler thread when a player's turn comes. */
    private ResyncQueue.Result startQueuedSync(UUID id, ResyncQueue.Reason reason) {
        Player player = proxy.getPlayer(id).orElse(null);
        if (player == null || !player.isActive() || !isPlayerOnManagedBackend(player)) {
            return ResyncQueue.Result.SKIPPED;
        }
        if (modelIndex == null || !modelIndex.isReady() || modelIndex.serverModels().isEmpty()) {
            // The index is still being built (proxy start). Sync this player as soon as it is ready.
            syncDeferred.add(id);
            return ResyncQueue.Result.SKIPPED;
        }
        SyncSession existing = syncSessions.get(id);
        if (existing != null && existing.isInFlight()) {
            // Let the running sync finish first; the queue retries shortly (and gives up after 30 s).
            return ResyncQueue.Result.RETRY;
        }
        if (reason.skippable() && !indexWouldDiffer(player)) {
            return ResyncQueue.Result.SKIPPED;
        }
        return beginModelSync(player) ? ResyncQueue.Result.STARTED : ResyncQueue.Result.SKIPPED;
    }

    /** True when the index this player would get now is not the one they were last sent. */
    private boolean indexWouldDiffer(Player player) {
        SentIndex sent = lastSentIndex.get(player.getUniqueId());
        if (sent == null) {
            return true;
        }
        return sent.fingerprint != indexFingerprint(allowedModels(player));
    }

    /** Hash of what the player's index contains (visible models + folder covers). */
    private long indexFingerprint(List<ModelIndex.ServerModelEntry> visible) {
        long h = 1125899906842597L;
        for (ModelIndex.ServerModelEntry model : visible) {
            h = 31L * h + model.modelId().hashCode();
            h = 31L * h + model.hash1();
            h = 31L * h + model.hash2();
            h = 31L * h + (model.auth() ? 1 : 0);
            h = 31L * h + (model.customSkin() ? 1 : 0);
        }
        return 31L * h + modelIndex.modelPacksHash();
    }

    /** @return true if a sync was started */
    private boolean beginModelSync(Player player) {
        if (!isPlayerOnManagedBackend(player)) {
            return false;
        }
        if (modelIndex == null || modelIndex.serverModels().isEmpty()) {
            syncDeferred.add(player.getUniqueId());
            logger.warn("[OpenYSM] Model sync requested for {} but the server model index is empty; it will start once the index is ready", player.getUsername());
            return false;
        }
        SyncSession existing = syncSessions.get(player.getUniqueId());
        if (existing != null && existing.isInFlight()) {
            return false;
        }
        SyncSession session = new SyncSession();
        syncSessions.put(player.getUniqueId(), session);
        session.step = 1;
        int garbageLen = 16 + session.random.nextInt(48);
        byte[] garbage = YsmWire.randomBytes(session.random, garbageLen);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        YsmWire.writeGarbageHeader(payload, garbageLen, garbage);
        payload.write(0x01);
        try {
            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(payload.toByteArray(), YsmCrypt.publicKey, true);
            session.key1 = result.nextKey();
            sendModelSyncPayload(player, result.data());
            logger.info("[OpenYSM] Started model sync for {} with {} models", player.getUsername(), modelIndex.serverModels().size());
            return true;
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to start model sync for {}: {}", player.getUsername(), e.getMessage());
            syncSessions.remove(player.getUniqueId(), session);
            return false;
        }
    }

    private void handleModelSync(Player player, byte[] encrypted) {
        SyncSession session = syncSessions.get(player.getUniqueId());
        if (session == null || encrypted.length == 0) {
            return;
        }
        session.touch();
        try {
            if (session.step == 1) {
                byte[] decrypted = YsmCrypt.decrypt(encrypted, session.key1);
                if (decrypted.length < 56) {
                    return;
                }
                session.clientNextKey = Arrays.copyOfRange(decrypted, decrypted.length - 56, decrypted.length);
                byte[] payload = Arrays.copyOf(decrypted, decrypted.length - 56);
                int[] offset = {0};
                YsmWire.skipGarbageHeader(payload, offset);
                if (offset[0] >= payload.length || payload[offset[0]++] != 0x02) {
                    return;
                }
                session.step = 2;
                sendModelIndex(player, session);
            } else if (session.step == 2) {
                byte[] decrypted = YsmCrypt.decrypt(encrypted, session.key1);
                int[] offset = {0};
                YsmWire.skipGarbageHeader(decrypted, offset);
                if (offset[0] >= decrypted.length || decrypted[offset[0]++] != 0x04) {
                    return;
                }
                int count = YsmWire.readVarInt(decrypted, offset);
                List<String> requested = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    long hash1 = YsmWire.readVarLong(decrypted, offset);
                    long hash2 = YsmWire.readVarLong(decrypted, offset);
                    requested.add(String.format("%016x%016x", hash1, hash2));
                }
                session.step = 3;
                sendRequestedModelChunks(player, session, requested);
            }
        } catch (Exception e) {
            logger.warn("[OpenYSM] Model sync error for {}: {}", player.getUsername(), e.getMessage());
        }
    }

    private void sendModelIndex(Player player, SyncSession session) throws Exception {
        int garbageLen = 16 + session.random.nextInt(48);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        YsmWire.writeGarbageHeader(payload, garbageLen, YsmWire.randomBytes(session.random, garbageLen));
        YsmWire.writeVarInt(payload, 3);
        YsmWire.writeVarLong(payload, modelIndex.modelIndexHash());
        payload.writeBytes(modelIndex.serverKey());
        payload.writeBytes(session.clientKey);

        List<ModelIndex.ServerModelEntry> allowed = allowedModels(player);
        lastSentIndex.put(player.getUniqueId(), new SentIndex(indexFingerprint(allowed)));
        YsmWire.writeVarInt(payload, allowed.size());
        for (ModelIndex.ServerModelEntry model : allowed) {
            YsmWire.writeVarLong(payload, model.hash1());
            YsmWire.writeVarLong(payload, model.hash2());
            YsmWire.writeUtf(payload, model.modelId());
            YsmWire.writeVarInt(payload, 0); // auth flag cleared; index already permission-filtered
            YsmWire.writeVarInt(payload, model.customSkin() ? 1 : 0);
            YsmWire.writeVarInt(payload, 32);
        }

        List<ModelIndex.PackEntry> packs = modelIndex.modelPacks();
        YsmWire.writeVarInt(payload, packs.size());
        for (ModelIndex.PackEntry pack : packs) {
            YsmWire.writeUtf(payload, pack.path());
            if (pack.iconData() != null) {
                YsmWire.writeVarInt(payload, 1);
                YsmWire.writeByteArray(payload, pack.iconData());
                YsmWire.writeVarInt(payload, pack.iconWidth());
                YsmWire.writeVarInt(payload, pack.iconHeight());
                YsmWire.writeVarInt(payload, 2);
                YsmWire.writeVarInt(payload, 1);
            } else {
                YsmWire.writeVarInt(payload, 0);
            }
            if (!pack.name().isEmpty() || !pack.description().isEmpty()) {
                YsmWire.writeVarInt(payload, 1);
                YsmWire.writeUtf(payload, pack.name());
                YsmWire.writeUtf(payload, pack.description());
            } else {
                YsmWire.writeVarInt(payload, 0);
            }
            YsmWire.writeVarInt(payload, pack.lang().size());
            for (Map.Entry<String, Map<String, String>> langEntry : pack.lang().entrySet()) {
                YsmWire.writeUtf(payload, langEntry.getKey());
                YsmWire.writeVarInt(payload, langEntry.getValue().size());
                for (Map.Entry<String, String> tr : langEntry.getValue().entrySet()) {
                    YsmWire.writeUtf(payload, tr.getKey());
                    YsmWire.writeUtf(payload, tr.getValue());
                }
            }
        }
        YsmWire.writeVarInt(payload, 0);

        YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(payload.toByteArray(), session.clientNextKey, false);
        sendModelSyncPayload(player, result.data());
        logger.info("[OpenYSM] Sent {}/{} models to {}", allowed.size(), modelIndex.serverModels().size(), player.getUsername());
    }

    private void sendRequestedModelChunks(Player player, SyncSession session, List<String> requested) {
        Path cacheDir = modelIndex.cacheServerDir();
        transferExecutor.execute(() -> {
            // Backpressure: resolve the player's Netty channel so we can wait for the outbound
            // buffer to drain. The bandwidth throttle alone only limits the ENQUEUE rate; if the
            // client downloads slower than that, every queued chunk sits in Netty direct memory.
            // With ~100 models per first join this exhausted -XX:MaxDirectMemorySize (2 GiB) and
            // made the proxy kick every player with OutOfDirectMemoryError.
            io.netty.channel.Channel channel = nettyChannel(player);
            if (channel == null) {
                logger.warn("[OpenYSM] Could not resolve netty channel for {}; using conservative send rate", player.getUsername());
            }
            boolean aborted = false;
            outer:
            for (String fileName : requested) {
                if (!player.isActive() || !isPlayerOnManagedBackend(player)) {
                    aborted = true;
                    break;
                }
                Path file = cacheDir.resolve(fileName);
                if (!Files.isRegularFile(file)) {
                    continue;
                }
                // Read the file one chunk at a time instead of loading it whole: cache files go up to
                // 32 MB, and a whole-file array per request is exactly the kind of allocation that makes
                // the proxy's garbage collector work hard while other players are playing.
                try (FileChannel source = FileChannel.open(file, StandardOpenOption.READ)) {
                    long fileSize = source.size();
                    if (fileSize <= 0L || fileSize > Integer.MAX_VALUE) {
                        continue;
                    }
                    int totalSize = (int) fileSize;
                    int chunkCount = (totalSize + MAX_CHUNK_SIZE - 1) / MAX_CHUNK_SIZE;
                    int chunkSize = (totalSize + chunkCount - 1) / chunkCount;
                    long hash1 = Long.parseUnsignedLong(fileName.substring(0, 16), 16);
                    long hash2 = Long.parseUnsignedLong(fileName.substring(16, 32), 16);
                    for (int offset = 0; offset < totalSize; offset += chunkSize) {
                        int length = Math.min(chunkSize, totalSize - offset);
                        byte[] chunk = readChunk(source, offset, length);
                        int garbageLen = 16 + session.random.nextInt(48);
                        ByteArrayOutputStream payload = new ByteArrayOutputStream(length + 128);
                        YsmWire.writeGarbageHeader(payload, garbageLen, YsmWire.randomBytes(session.random, garbageLen));
                        YsmWire.writeVarInt(payload, 5);
                        YsmWire.writeVarLong(payload, hash1);
                        YsmWire.writeVarLong(payload, hash2);
                        YsmWire.writeVarInt(payload, totalSize);
                        YsmWire.writeVarInt(payload, offset);
                        YsmWire.writeVarInt(payload, length);
                        payload.write(chunk, 0, length);
                        byte[] encrypted = YsmCrypt.encrypt(payload.toByteArray(), session.key1, false).data();
                        if (!awaitWritable(channel, player, session)) {
                            aborted = true;
                            break outer;
                        }
                        throttle(encrypted.length, session);
                        if (channel == null) {
                            // No writability signal available: cap at ~4 MiB/s so the outbound
                            // buffer cannot grow unbounded.
                            Thread.sleep(Math.max(1L, encrypted.length / 4096L));
                        }
                        session.touch();
                        sendModelSyncPayload(player, encrypted);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    aborted = true;
                    break;
                } catch (Exception e) {
                    logger.warn("[OpenYSM] Failed to send cache {} to {}: {}", fileName, player.getUsername(), e.getMessage());
                }
            }
            // only drop the session if it is still ours (a newer sync may have replaced it)
            syncSessions.remove(player.getUniqueId(), session);
            if (aborted) {
                return;
            }
            // A player who joins after others downloads the models but never receives a fresh set-model
            // packet for the players already online once it can actually render them, so it would see
            // them as the default model. Announce again once the download is done.
            requestAnnounce(player, 2000L, false);
        });
    }

    private static byte[] readChunk(FileChannel source, int offset, int length) throws java.io.IOException {
        ByteBuffer buffer = ByteBuffer.allocate(length);
        long position = offset;
        while (buffer.hasRemaining()) {
            int read = source.read(buffer, position);
            if (read < 0) {
                throw new java.io.IOException("cache file ended early while it was being sent");
            }
            position += read;
        }
        return buffer.array();
    }

    /** Paces a chunk against the global download budget and this player's own budget. */
    private void throttle(int bytes, SyncSession session) throws InterruptedException {
        long waitGlobal = globalBytes.reserve(bytes);
        long waitPlayer = session.limiter.reserve(bytes);
        long waitNanos = Math.max(waitGlobal, waitPlayer);
        if (waitNanos > 0L) {
            Thread.sleep(waitNanos / 1_000_000L, (int) (waitNanos % 1_000_000L));
        }
    }

    /**
     * Resolve the player's Netty channel via Velocity internals
     * (ConnectedPlayer#getConnection -> MinecraftConnection#getChannel). Returns null if the
     * internal layout changed; callers must fall back to a conservative send rate.
     */
    private io.netty.channel.Channel nettyChannel(Player player) {
        try {
            Object conn = player.getClass().getMethod("getConnection").invoke(player);
            try {
                return (io.netty.channel.Channel) conn.getClass().getMethod("getChannel").invoke(conn);
            } catch (NoSuchMethodException e) {
                for (java.lang.reflect.Field f : conn.getClass().getDeclaredFields()) {
                    if (io.netty.channel.Channel.class.isAssignableFrom(f.getType())) {
                        f.setAccessible(true);
                        return (io.netty.channel.Channel) f.get(conn);
                    }
                }
                return null;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * Block the sync thread until the channel's outbound buffer is below the high watermark.
     * This is what actually bounds direct-memory usage during model sync: chunks are only
     * enqueued as fast as the client really downloads them. Returns false if the player
     * disconnected, the channel died, or the client stalled for over a minute.
     */
    private boolean awaitWritable(io.netty.channel.Channel channel, Player player, SyncSession session) throws InterruptedException {
        if (channel == null) {
            return player.isActive();
        }
        long deadline = System.currentTimeMillis() + 60_000L;
        while (!channel.isWritable()) {
            if (!player.isActive() || !channel.isActive()) {
                return false;
            }
            // waiting for a slow client is not "stuck": keep the session alive so a second sync (which would
            // use other keys) cannot start while this transfer is still sending
            session.touch();
            if (System.currentTimeMillis() > deadline) {
                logger.warn("[OpenYSM] Model sync to {} stalled for 60s (client not draining); aborting sync", player.getUsername());
                return false;
            }
            Thread.sleep(10L);
        }
        return true;
    }

    private void sendModelSyncPayload(Player player, byte[] encrypted) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        inner.write(BridgeProtocol.S2C_MODEL_SYNC);
        inner.writeBytes(encrypted);
        // Model sync only runs for clients that initiated the handshake; deliver raw so sync chunks
        // are never dropped by the ready filter.
        sendYsmRaw(player, YsmWire.wrap(inner.toByteArray()));
    }

    // =====================================================================================
    // Relays (gameplay packets) — broadcast within the same backend server only
    // =====================================================================================

    private void relaySwitchModel(Player sender, byte[] inner) {
        int[] offset = {1};
        String modelId = YsmWire.readUtf(inner, offset);
        String textureId = YsmWire.readUtf(inner, offset);
        if (modelId == null || textureId == null) {
            return;
        }
        if (savedBeforeForce.containsKey(sender.getUniqueId())) {
            ModelState forced = playerModels.get(sender.getUniqueId());
            if (forced != null && forced.modelId != null) {
                applyForcedAppearance(sender, forced.modelId, forced.textureId);
            }
            return;
        }
        if (!canUseModel(sender, modelId)) {
            replayPersistedState(sender);
            return;
        }
        int entityId = entityId(sender);
        ModelState current = playerModels.get(sender.getUniqueId());
        if (current != null && modelId.equals(current.modelId) && textureId.equals(current.textureId)) {
            // The client states its current model again after every model sync (the handshake after a backend
            // switch, a resync, a reload). Nothing changed: it must not end the action the player is playing,
            // be written to disk or be broadcast. Only the sender's own copy is refreshed (the action stays),
            // which also makes the client load its model now that its cache index is ready.
            if (entityId >= 0) {
                sendYsm(sender, YsmWire.wrap(buildSetModelFor(entityId, current, sender.getUniqueId())));
            }
            return;
        }
        playerModels.put(sender.getUniqueId(), new ModelState(modelId, textureId, entityId));
        PersistedState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedState());
        persisted.modelId = modelId;
        persisted.textureId = textureId;
        savePersisted();
        // a different model (or skin) ends whatever action was playing; this is one of the places that clears it on purpose
        playerActions.remove(sender.getUniqueId());
        broadcastToServer(sender, YsmWire.wrap(buildSetModelPacket(entityId, modelId, textureId, "")), true);
        // If the model is private (auth), other players on this server may not have it cached
        // because their sync index was filtered by their own permission. Push it to them so the
        // owner's private model is visible to everyone.
        ModelIndex.ServerModelEntry entry = modelIndex.serverModelById().get(modelId);
        if (entry != null && entry.auth()) {
            ensureModelVisibleToOthers(sender, modelId, textureId, entityId);
        }
    }

    /**
     * Make {@code ownerModelId} downloadable+visible to every other player on the same backend
     * server: trigger an incremental model sync for them (cached models are not re-downloaded),
     * then re-broadcast the owner's set-model packet once they have had time to fetch it.
     */
    private void ensureModelVisibleToOthers(Player owner, String ownerModelId, String ownerTextureId, int ownerEntityId) {
        Optional<ServerConnection> conn = owner.getCurrentServer();
        if (conn.isEmpty()) {
            return;
        }
        UUID ownerId = owner.getUniqueId();
        for (Player other : conn.get().getServer().getPlayersConnected()) {
            if (other.getUniqueId().equals(ownerId)) {
                continue;
            }
            if (!readyClients.contains(other.getUniqueId())) {
                continue; // not handshaked yet: its own first sync already lists models in use on this server
            }
            // Refresh this viewer's index (their index now includes in-use models, see allowedModels, so the
            // private model becomes downloadable). The queue paces these and drops the ones whose index
            // already contains the model, instead of starting a sync for everyone at once.
            scheduleModelSync(other, ResyncQueue.Reason.VISIBILITY, 0L);
        }
        if (!visibilityRebroadcastPending.add(ownerId)) {
            return; // one delayed re-broadcast per owner is enough
        }
        // Re-broadcast the owner's model after the viewers have had a chance to download it, so clients
        // that fell back to the default model now show the real private model. The refreshes are paced,
        // so wait long enough for the ones still in the queue.
        long queued = resyncQueue == null ? 0L : resyncQueue.size();
        long delayMillis = Math.min(25_000L, 4000L + (long) (queued / Math.max(0.2d, resyncPlayersPerSecond) * 1000.0d));
        proxy.getScheduler().buildTask(this, () -> {
            visibilityRebroadcastPending.remove(ownerId);
            ModelState current = playerModels.get(ownerId);
            int currentEntityId = entityId(owner);
            if (current == null || !ownerModelId.equals(current.modelId) || currentEntityId < 0 || !isPlayerOnManagedBackend(owner)) {
                return;
            }
            broadcastToServer(owner, YsmWire.wrap(buildSetModelFor(currentEntityId, current, ownerId)), false);
        }).delay(Duration.ofMillis(delayMillis)).schedule();
    }

    private void relayPlayAnimation(Player sender, byte[] inner) {
        // Index-based play (packet 7): the client sends an animation category + index into that
        // category. Resolve it to an animation name using the per-model catalog, then broadcast the
        // animation-state packet so the player and everyone on the server sees the emote/action.
        int[] offset = {1};
        int animationIndex = YsmWire.readVarInt(inner, offset);
        String category = YsmWire.readUtf(inner, offset);
        int entityId = entityId(sender);
        if (animationIndex < 0) {
            // Negative index means "stop the current animation" (also what the client sends when the
            // player walks away from an action while the roulette is unlocked, or when it ends).
            playerActions.remove(sender.getUniqueId());
            broadcastToServer(sender, YsmWire.wrap(buildPlayerAnimationState(entityId, "")), true);
            return;
        }
        ModelState state = playerModels.get(sender.getUniqueId());
        if (state == null || modelIndex == null) {
            return;
        }
        ModelIndex.AnimationCatalog catalog = modelIndex.animationCatalog(state.modelId);
        if (catalog == null) {
            return;
        }
        String animationKey = catalog.resolve(category, animationIndex);
        if (animationKey == null) {
            return;
        }
        ensureFollowerMuteState(sender);
        noteAction(sender.getUniqueId(), state.modelId, animationKey);
        broadcastToServer(sender, YsmWire.wrap(buildPlayerAnimationState(entityId, animationKey)), true);
    }

    private void relayPlayAnimationByName(Player sender, byte[] inner) {
        int[] offset = {1};
        String animationKey = YsmWire.readUtf(inner, offset);
        if (animationKey == null || animationKey.length() > MAX_ANIMATION_NAME_LENGTH) {
            return;
        }
        ensureFollowerMuteState(sender);
        ModelState state = playerModels.get(sender.getUniqueId());
        noteAction(sender.getUniqueId(), state == null ? null : state.modelId, animationKey);
        broadcastToServer(sender, YsmWire.wrap(buildPlayerAnimationState(entityId(sender), animationKey)), true);
    }

    /** Remembers what the player is playing so it can be re-applied after a backend switch. */
    private void noteAction(UUID id, String modelId, String animationKey) {
        if (animationKey == null || animationKey.isEmpty() || animationKey.equals("idle")) {
            // "idle" is the standing pose, i.e. no action (the client does not carry it over either)
            playerActions.remove(id);
            return;
        }
        ModelIndex.AnimationCatalog catalog = modelIndex == null || modelId == null ? null : modelIndex.animationCatalog(modelId);
        Boolean looping = catalog == null ? null : catalog.isLooping(animationKey);
        playerActions.put(id, new ActionState(animationKey, System.currentTimeMillis(), looping));
    }

    /**
     * The action to re-apply for {@code id}, or "" if there is none worth re-applying: a one-shot
     * emote has finished by the time anyone asks, and an action of unknown kind is only replayed for a while.
     */
    private String activeAction(UUID id) {
        ActionState action = playerActions.get(id);
        if (action == null) {
            return "";
        }
        if (Boolean.FALSE.equals(action.looping)) {
            return "";
        }
        if (action.looping == null && System.currentTimeMillis() - action.startedAt > UNKNOWN_LOOP_ACTION_MAX_AGE_MILLIS) {
            return "";
        }
        return action.key;
    }

    /** Set-model packet that carries the action the player is playing (if any) instead of clearing it. */
    private byte[] buildSetModelFor(int entityId, ModelState model, UUID owner) {
        String action = activeAction(owner);
        if (action.isEmpty()) {
            return buildSetModelPacketWithoutAnimation(entityId, model.modelId, model.textureId);
        }
        return buildSetModelPacket(entityId, model.modelId, model.textureId, action);
    }

    private void relayExecuteMolang(Player sender, byte[] inner) {
        int[] offset = {1};
        String expression = YsmWire.readUtf(inner, offset);
        int srcEntityId = YsmWire.readVarInt(inner, offset);
        if (expression == null || srcEntityId < 0 || expression.length() > PersistedState.MAX_EXPRESSION_LENGTH) {
            return;
        }
        int entityId = entityId(sender);
        if (entityId >= 0) {
            broadcastToServer(sender, YsmWire.wrap(buildExecuteMolangPacket(entityId, expression)), false);
        }
        PersistedState state = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedState());
        if (state.addExpression(expression)) {
            savePersisted();
        }
    }

    private void relayCompleteFeedback(Player sender, byte[] inner) {
        int[] offset = {1};
        int modelHashId = YsmWire.readInt(inner, offset);
        int packetEntityId = YsmWire.readVarInt(inner, offset);
        int count = YsmWire.readUnsignedByte(inner, offset);
        if (packetEntityId < 0 || count < 0 || count > MAX_FEEDBACK_VARIABLES) {
            return;
        }
        List<String> keys = new ArrayList<>();
        List<Float> values = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String key = YsmWire.readUtf(inner, offset);
            float value = YsmWire.readFloat(inner, offset);
            if (key != null && !key.isEmpty() && key.length() <= PersistedState.MAX_VAR_NAME_LENGTH && Float.isFinite(value)) {
                keys.add(key);
                values.add(value);
            }
        }
        if (keys.isEmpty()) {
            return;
        }
        int entityId = entityId(sender);
        PersistedState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedState());
        persisted.modelHashId = modelHashId;
        for (int i = 0; i < keys.size(); i++) {
            persisted.putMolangVar(keys.get(i), values.get(i));
        }
        savePersisted();
        if (entityId < 0) {
            return; // the settings are stored; there is nobody to address the broadcast to yet
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_PLAYER_STATE);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeShort(out, 4096);
        YsmWire.writeInt(out, modelHashId);
        YsmWire.writeVarInt(out, keys.size());
        for (int i = 0; i < keys.size(); i++) {
            YsmWire.writeUtf(out, keys.get(i));
            YsmWire.writeFloat(out, values.get(i));
        }
        broadcastToServer(sender, YsmWire.wrap(out.toByteArray()), true);
    }

    private void relayAnimationExpression(Player sender, byte[] inner) {
        int entityId = entityId(sender);
        if (entityId < 0 || inner.length > MAX_ANIMATION_EXPRESSION_BYTES) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_ANIMATION_EXPRESSION);
        YsmWire.writeVarInt(out, entityId);
        out.writeBytes(Arrays.copyOfRange(inner, 1, inner.length));
        broadcastToServer(sender, YsmWire.wrap(out.toByteArray()), true);
    }

    private void relaySwingArm(Player sender, byte[] inner) {
        // Real arm swing must be performed server-side; ask the companion to do it.
        int[] offset = {1};
        int hand = YsmWire.readVarInt(inner, offset);
        sender.getCurrentServer().ifPresent(conn ->
                sendCompanion(conn.getServer(), buildDoSwing(sender.getUniqueId(), hand)));
    }

    private void relayJoinAnimationFollow(Player sender, byte[] inner) {
        if (inner.length < 2) {
            return;
        }
        boolean following = inner[1] != 0;
        if (following) {
            mutedFollowers.add(sender.getUniqueId());
        } else {
            mutedFollowers.remove(sender.getUniqueId());
        }
        broadcastToServer(sender, YsmWire.wrap(buildJoinAnimationFollowPacket(entityId(sender), following)), true);
    }

    private void ensureFollowerMuteState(Player sender) {
        if (mutedFollowers.contains(sender.getUniqueId())) {
            broadcastToServer(sender, YsmWire.wrap(buildJoinAnimationFollowPacket(entityId(sender), true)), true);
        }
    }

    private void resyncPlayer(Player player) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastClientResync.put(id, now);
        if (last != null && now - last < 5_000L) {
            return; // a client stuck in a resync loop must not turn into a sync storm
        }
        syncSessions.remove(id);
        scheduleModelSync(player, ResyncQueue.Reason.CLIENT, 50L);
        requestAnnounce(player, 2000L, false);
    }

    // =====================================================================================
    // Replay / persistence
    // =====================================================================================

    /** Sends every OTHER player's state to {@code target}. (The target's own state is {@link #sendOwnState}.) */
    private void replayKnownModelsTo(Player target) {
        if (!isPlayerOnManagedBackend(target)) {
            return;
        }
        Optional<ServerConnection> conn = target.getCurrentServer();
        if (conn.isEmpty()) {
            return;
        }
        UUID targetId = target.getUniqueId();
        RegisteredServer server = conn.get().getServer();
        for (Player source : server.getPlayersConnected()) {
            if (source.getUniqueId().equals(targetId)) {
                continue;
            }
            sendFullStateTo(target, source);
        }
    }

    /**
     * Send {@code source}'s persistent YSM appearance (model + texture + molang feedback vars) to a
     * single {@code target}. Used when a viewer gets the source in view / replays everyone's models.
     *
     * <p>Deliberately does NOT replay {@code state.expressions}. Those are one-shot molang triggers
     * (emotes / actions / sounds). Replaying them when a viewer enters range would restart the emote
     * and its sound from the beginning for that viewer. The model size/shape molang VARS
     * (modelHashId + molangVars) are persistent appearance state and ARE replayed.</p>
     *
     * <p>If the source is in the middle of an action that keeps playing (a looping emote or pose), the
     * packet carries it, so a viewer who arrives later, or who just got the source back in view after a
     * teleport, sees what the source is doing instead of a standing pose. It never carries a "clear the
     * action" marker.</p>
     */
    private void sendFullStateTo(Player target, Player source) {
        UUID sourceId = source.getUniqueId();
        ModelState model = playerModels.get(sourceId);
        Integer eid = entityIds.get(sourceId);
        if (model == null || eid == null || model.modelId == null || model.textureId == null) {
            return;
        }
        sendYsm(target, YsmWire.wrap(buildSetModelFor(eid, model, sourceId)));
        PersistedState state = persistedStates.get(sourceId);
        if (state == null) {
            return;
        }
        byte[] molang = buildMolangStatePacket(eid, state);
        if (molang != null) {
            sendYsm(target, YsmWire.wrap(molang));
        }
    }

    /**
     * Puts the player's own client back on their persisted model: used when a model request was refused
     * and when a forced overlay ends. Like any model change it clears the action. Only the player's own
     * client is addressed; nobody else's picture of them changed.
     */
    private void replayPersistedState(Player player) {
        ensureModelState(player);
        UUID id = player.getUniqueId();
        ModelState model = playerModels.get(id);
        int entityId = entityId(player);
        if (model == null || entityId < 0 || model.modelId == null || model.textureId == null) {
            return;
        }
        playerActions.remove(id);
        sendYsm(player, YsmWire.wrap(buildSetModelPacket(entityId, model.modelId, model.textureId, "")));
        PersistedState state = persistedStates.get(id);
        if (state == null) {
            return;
        }
        byte[] molang = buildMolangStatePacket(entityId, state);
        if (molang != null) {
            sendYsm(player, YsmWire.wrap(molang));
        }
    }

    private void applyDefaultModel(Player player) {
        if (savedBeforeForce.containsKey(player.getUniqueId())) {
            return;
        }
        if (defaultModelId == null || defaultModelId.isBlank() || !canUseModel(player, defaultModelId)) {
            return;
        }
        int entityId = entityId(player);
        playerModels.put(player.getUniqueId(), new ModelState(defaultModelId, defaultTextureId, entityId));
        PersistedState state = persistedStates.computeIfAbsent(player.getUniqueId(), id -> new PersistedState());
        state.modelId = defaultModelId;
        state.textureId = defaultTextureId;
        playerActions.remove(player.getUniqueId());
        if (entityId >= 0) {
            broadcastToServer(player, YsmWire.wrap(buildSetModelPacket(entityId, defaultModelId, defaultTextureId, "")), true);
        }
        savePersisted();
    }

    private void forceModelFromBackend(UUID uuid, String modelId, String textureId) {
        Player player = proxy.getPlayer(uuid).orElse(null);
        if (player == null) {
            pendingForce.put(uuid, new ModelState(modelId, textureId, -1));
            return;
        }
        pendingForce.remove(uuid);
        forceModel(player, modelId, textureId);
    }

    private void forceModel(Player player, String modelId, String textureId) {
        if (player == null || modelId == null || modelId.isBlank()) {
            return;
        }
        String tex = textureId == null ? "" : textureId;
        UUID id = player.getUniqueId();
        if (!savedBeforeForce.containsKey(id)) {
            ModelState current = playerModels.get(id);
            PersistedState persisted = persistedStates.get(id);
            String snapModel = current != null && current.modelId != null
                    ? current.modelId
                    : (persisted != null ? persisted.modelId : defaultModelId);
            String snapTex = current != null && current.textureId != null
                    ? current.textureId
                    : (persisted != null ? persisted.textureId : defaultTextureId);
            savedBeforeForce.put(id, new ModelState(
                    snapModel == null ? defaultModelId : snapModel,
                    snapTex == null ? defaultTextureId : snapTex,
                    entityId(player)));
        }
        applyForcedAppearance(player, modelId, tex);
    }

    private void applyForcedAppearance(Player player, String modelId, String textureId) {
        int eid = entityId(player);
        ModelState previous = playerModels.put(player.getUniqueId(), new ModelState(modelId, textureId, eid));
        if (eid < 0) {
            return;
        }
        // announce re-applies a standing forced overlay on every connection; only an actual change of
        // model ends the action the player is playing (for the clients too: a re-apply carries the action on)
        if (previous == null || !modelId.equals(previous.modelId)) {
            playerActions.remove(player.getUniqueId());
            broadcastToServer(player, YsmWire.wrap(buildSetModelPacket(eid, modelId, textureId, "")), true);
        } else {
            broadcastToServer(player, YsmWire.wrap(buildSetModelFor(eid, new ModelState(modelId, textureId, eid), player.getUniqueId())), true);
        }
        if (modelIndex != null) {
            ModelIndex.ServerModelEntry entry = modelIndex.serverModelById().get(modelId);
            if (entry != null && entry.auth()) {
                ensureModelVisibleToOthers(player, modelId, textureId, eid);
            }
        }
    }

    private void clearForcedModel(UUID uuid) {
        pendingForce.remove(uuid);
        ModelState saved = savedBeforeForce.remove(uuid);
        Player player = proxy.getPlayer(uuid).orElse(null);
        if (player == null) {
            return;
        }
        if (saved == null || saved.modelId == null) {
            replayPersistedState(player);
            return;
        }
        int eid = entityId(player);
        playerModels.put(uuid, new ModelState(saved.modelId, saved.textureId, eid));
        playerActions.remove(uuid);
        if (eid >= 0) {
            broadcastToServer(player, YsmWire.wrap(buildSetModelPacket(eid, saved.modelId, saved.textureId, "")), true);
        }
    }

    // =====================================================================================
    // Packet builders (identical byte format to the Folia bridge)
    // =====================================================================================

    private byte[] buildSetModelPacket(int entityId, String modelId, String textureId, String animationKey) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_SET_MODEL);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        out.write(0);
        writePlayerAnimationState(out, entityId, animationKey, true);
        return out.toByteArray();
    }

    private byte[] buildSetModelPacketWithoutAnimation(int entityId, String modelId, String textureId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_SET_MODEL);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        out.write(0);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeShort(out, 1);
        return out.toByteArray();
    }

    /**
     * A set-model packet with the "disabled" flag: the client stops drawing a YSM model for this entity and falls back to the
     * vanilla skin. The model id only has to be a valid one; the default model is used.
     */
    private byte[] buildNpcModelClearPacket(int entityId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_SET_MODEL);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeUtf(out, defaultModelId);
        YsmWire.writeUtf(out, defaultTextureId);
        out.write(1);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeShort(out, 1);
        return out.toByteArray();
    }

    private byte[] buildPlayerAnimationState(int entityId, String animationKey) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_PLAYER_STATE);
        writePlayerAnimationState(out, entityId, animationKey, false);
        return out.toByteArray();
    }

    private byte[] buildExecuteMolangPacket(int entityId, String expression) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_EXECUTE_MOLANG);
        YsmWire.writeVarInt(out, 1);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeUtf(out, expression);
        return out.toByteArray();
    }

    /** The persisted molang variables (size/shape settings) as a player-state packet, or null if there are none. */
    private byte[] buildMolangStatePacket(int entityId, PersistedState state) {
        if (state.modelHashId == 0 || state.molangVars.isEmpty()) {
            return null;
        }
        // copy first: other threads may still be adding variables while this is written out
        Map<String, Float> variables = new java.util.HashMap<>(state.molangVars);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_PLAYER_STATE);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeShort(out, 4096);
        YsmWire.writeInt(out, state.modelHashId);
        YsmWire.writeVarInt(out, variables.size());
        for (Map.Entry<String, Float> entry : variables.entrySet()) {
            YsmWire.writeUtf(out, entry.getKey());
            YsmWire.writeFloat(out, entry.getValue());
        }
        return out.toByteArray();
    }

    private byte[] buildOwnedEntityModelPacket(int packetId, int entityId, String ownerModelId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(packetId);
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeModelCapabilityNbt(out, ownerModelId);
        return out.toByteArray();
    }

    private byte[] buildJoinAnimationFollowPacket(int entityId, boolean following) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_JOIN_ANIMATION_FOLLOW);
        YsmWire.writeVarInt(out, entityId);
        out.write(following ? 1 : 0);
        return out.toByteArray();
    }

    private void writePlayerAnimationState(ByteArrayOutputStream out, int entityId, String animationKey, boolean fullSync) {
        int flags = 2048;
        if (fullSync) {
            flags |= 1;
        }
        YsmWire.writeVarInt(out, entityId);
        YsmWire.writeShort(out, flags);
        YsmWire.writeUtf(out, animationKey);
    }

    // ---- companion packet builders ----

    private byte[] buildRequestEntityIds() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.P2M_REQUEST_ENTITY_IDS);
        return out.toByteArray();
    }

    private byte[] buildRequestNpcs() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.P2M_REQUEST_NPCS);
        return out.toByteArray();
    }

    private byte[] buildNpcListRequest(UUID player, int requestId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.P2M_NPC_LIST_REQUEST);
        writeUuid(out, player);
        YsmWire.writeVarInt(out, requestId);
        return out.toByteArray();
    }

    private byte[] buildNpcEdit(UUID player, int requestId, String npcName,
                                String modelId, String textureId, String actionName, String clickAction) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.P2M_NPC_EDIT);
        writeUuid(out, player);
        YsmWire.writeVarInt(out, requestId);
        YsmWire.writeUtf(out, npcName);
        YsmWire.writeUtf(out, modelId);
        YsmWire.writeUtf(out, textureId);
        YsmWire.writeUtf(out, actionName);
        YsmWire.writeUtf(out, clickAction);
        return out.toByteArray();
    }

    private byte[] buildNpcConfigure(UUID player, int requestId, String npcName, String key, String value) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, P2M_NPC_CONFIGURE);
        writeUuid(out, player);
        YsmWire.writeVarInt(out, requestId);
        YsmWire.writeUtf(out, npcName);
        YsmWire.writeUtf(out, key);
        YsmWire.writeUtf(out, value);
        return out.toByteArray();
    }

    /** Tells the editor whether its change was applied. {@code requestId} 0 means "not tied to a request". */
    private void sendNpcEditResult(Player player, int requestId, boolean ok, String message) {
        if (player == null) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.S2C_NPC_LIST);
        // A dedicated result shape would need another packet id; the editor distinguishes them by the
        // leading count being negative, which a real list never produces.
        YsmWire.writeVarInt(out, -1);
        YsmWire.writeVarInt(out, requestId);
        out.write(ok ? 1 : 0);
        YsmWire.writeUtf(out, message == null ? "" : message);
        sendYsm(player, YsmWire.wrap(out.toByteArray()));
    }

    private byte[] buildDoSwing(UUID uuid, int hand) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        YsmWire.writeVarInt(out, BridgeProtocol.P2M_DO_SWING);
        writeUuid(out, uuid);
        YsmWire.writeVarInt(out, hand);
        return out.toByteArray();
    }

    // =====================================================================================
    // Send helpers
    // =====================================================================================

    private void sendYsm(Player player, byte[] payload) {
        // Only deliver YSM payloads to clients that completed the handshake. Players without the
        // mod would otherwise receive a large unknown custom_payload and disconnect with a
        // DecoderException.
        if (!readyClients.contains(player.getUniqueId())) {
            return;
        }
        sendYsmRaw(player, payload);
    }

    /** Send a YSM payload regardless of handshake state (used for the version-check handshake). */
    private void sendYsmRaw(Player player, byte[] payload) {
        player.getCurrentServer().ifPresent(conn -> {
            if (!isManagedBackend(conn.getServer())) {
                return;
            }
            player.sendPluginMessage(ysmChannel, payload);
        });
    }

    /** Broadcast a YSM payload to every handshaked player on the same backend server as {@code source}. */
    private void broadcastToServer(Player source, byte[] payload, boolean includeSelf) {
        Optional<ServerConnection> conn = source.getCurrentServer();
        if (conn.isEmpty() || !isManagedBackend(conn.get().getServer())) {
            return;
        }
        RegisteredServer server = conn.get().getServer();
        for (Player target : server.getPlayersConnected()) {
            if (!includeSelf && target.getUniqueId().equals(source.getUniqueId())) {
                continue;
            }
            sendYsm(target, payload);
        }
    }

    private void sendCompanion(RegisteredServer server, byte[] payload) {
        server.sendPluginMessage(companionChannel, payload);
    }

    private void requestCompanionEntityIds(RegisteredServer server) {
        if (ysmMode(server) == YsmMode.UNMANAGED) {
            return;
        }
        sendCompanion(server, buildRequestEntityIds());
    }

    // =====================================================================================
    // Permissions / model filtering
    // =====================================================================================

    /**
     * The set of models a player should receive in its sync index. This is the union of:
     * <ul>
     *   <li>models the player is permitted to select/switch to ({@link #canUseModel}), and</li>
     *   <li>models currently in use by other players on the same backend server — even private
     *       (auth) ones — so everyone can SEE a player's private model even if they cannot select
     *       it themselves.</li>
     * </ul>
     */
    private List<ModelIndex.ServerModelEntry> allowedModels(Player player) {
        java.util.LinkedHashMap<String, ModelIndex.ServerModelEntry> out = new java.util.LinkedHashMap<>();
        for (ModelIndex.ServerModelEntry model : modelIndex.serverModels()) {
            if (canUseModel(player, model.modelId())) {
                out.put(model.modelId(), model);
            }
        }
        // Add models in active use on the same server so private models are visible to everyone.
        for (String inUse : modelsInUseOnSameServer(player)) {
            if (out.containsKey(inUse)) {
                continue;
            }
            ModelIndex.ServerModelEntry model = modelIndex.serverModelById().get(inUse);
            if (model != null) {
                out.put(model.modelId(), model);
            }
        }
        return new ArrayList<>(out.values());
    }

    /** Model ids currently in use by players on the same backend server as {@code viewer}. */
    private java.util.Set<String> modelsInUseOnSameServer(Player viewer) {
        java.util.Set<String> ids = new java.util.HashSet<>();
        Optional<ServerConnection> conn = viewer.getCurrentServer();
        if (conn.isEmpty()) {
            return ids;
        }
        for (Player p : conn.get().getServer().getPlayersConnected()) {
            ModelState state = playerModels.get(p.getUniqueId());
            if (state != null && state.modelId != null) {
                ids.add(state.modelId);
            }
        }
        return ids;
    }

    private boolean canUseModel(Player player, String modelId) {
        if (player.hasPermission("openysm.*")) {
            return true;
        }
        ModelIndex.ServerModelEntry model = modelIndex.serverModelById().get(modelId);
        if (model == null) {
            return allowLocalModels || player.hasPermission("openysm.localmodel");
        }
        if (!model.auth()) {
            return true;
        }
        String modelNode = permissionNode(modelId);
        String folderNode = authFolderPermissionNode(modelId);
        return player.hasPermission("openysm.auth.*")
                || player.hasPermission("openysm.auth." + modelNode)
                || player.hasPermission("openysm.auth.folder." + folderNode)
                || player.hasPermission("openysm.auth.folder." + folderNode + ".*")
                || isPlayerAuthFolder(player, modelId);
    }

    private static String permissionNode(String modelId) {
        return modelId.toLowerCase().replaceAll("[^a-z0-9_.-]", "_");
    }

    private static String authFolderPermissionNode(String modelId) {
        int slash = modelId.indexOf('/');
        return permissionNode(slash >= 0 ? modelId.substring(0, slash) : modelId);
    }

    private static boolean isPlayerAuthFolder(Player player, String modelId) {
        int slash = modelId.indexOf('/');
        if (slash <= 0) {
            return false;
        }
        String folder = modelId.substring(0, slash);
        return folder.equalsIgnoreCase(player.getUsername()) || folder.equalsIgnoreCase(player.getUniqueId().toString());
    }

    // =====================================================================================
    // Reload
    // =====================================================================================

    /**
     * Reloads the model index on the reload thread.
     *
     * <p>The reload itself is incremental (see {@link ModelIndex}). Afterwards online players are only
     * queued for a model sync if the model list (or the folder covers) actually changed, or if the
     * operator asked for {@code force}; the queue then releases them a few per second. There is no
     * {@code sendVersionCheck} any more: it made every client restart its handshake, which in turn
     * re-announced every player to every other player.</p>
     *
     * @param resync   refresh the model sync of online players afterwards
     * @param force    refresh them even if nothing changed
     * @param requester whoever typed the command (receives the result), or null
     * @return false if a reload or cache cleanup is already running
     */
    boolean startReload(boolean resync, boolean force, com.velocitypowered.api.command.CommandSource requester) {
        if (!reloadRunning.compareAndSet(false, true)) {
            return false;
        }
        reloadExecutor.execute(() -> {
            try {
                PingSnapshot baseline = resync && pingWatchSeconds > 0 ? samplePings() : null;
                loadAliases();
                ModelIndex.ReloadReport report = modelIndex.reload();
                tell(requester, "OpenYSM 重载完成：" + report.summary());
                int queued = 0;
                // players whose sync could not start because the index was not built yet (proxy start)
                for (UUID id : new ArrayList<>(syncDeferred)) {
                    syncDeferred.remove(id);
                    resyncQueue.enqueue(id, ResyncQueue.Reason.JOIN, 0L);
                    queued++;
                }
                if (resync) {
                    boolean changed = report.indexChanged() || report.packsChanged();
                    if (changed || force) {
                        ResyncQueue.Reason reason = force ? ResyncQueue.Reason.FORCED : ResyncQueue.Reason.RELOAD;
                        for (Player player : proxy.getAllPlayers()) {
                            if (isPlayerOnManagedBackend(player)) {
                                resyncQueue.enqueue(player.getUniqueId(), reason, 0L);
                                queued++;
                            }
                        }
                        String message = "已把 " + queued + " 位在线玩家排入同步队列（每秒最多 " + resyncPlayersPerSecond
                                + " 位；索引对他没变化的会自动跳过）";
                        logger.info("[OpenYSM] {}", message);
                        tell(requester, message);
                        startPingWatch(baseline);
                    } else {
                        String message = "模型列表和文件夹封面都没有变化，没有任何客户端需要同步。";
                        logger.info("[OpenYSM] {}", message);
                        tell(requester, message);
                    }
                }
            } catch (Exception e) {
                logger.warn("[OpenYSM] Reload failed: {}", e.toString());
                tell(requester, "OpenYSM 重载失败：" + e);
            } finally {
                reloadRunning.set(false);
            }
        });
        return true;
    }

    private static void tell(com.velocitypowered.api.command.CommandSource source, String message) {
        if (source != null) {
            source.sendMessage(net.kyori.adventure.text.Component.text(message));
        }
    }

    private record PingSnapshot(int players, long average, long p95, long max) {
    }

    /** Latency of every online player as the proxy measures it (keep-alive round trip). */
    private PingSnapshot samplePings() {
        List<Long> pings = new ArrayList<>();
        for (Player player : proxy.getAllPlayers()) {
            long ping = player.getPing();
            if (ping >= 0L) {
                pings.add(ping);
            }
        }
        if (pings.isEmpty()) {
            return new PingSnapshot(0, 0L, 0L, 0L);
        }
        java.util.Collections.sort(pings);
        long sum = 0L;
        for (long ping : pings) {
            sum += ping;
        }
        int p95Index = Math.min(pings.size() - 1, (int) Math.ceil(pings.size() * 0.95d) - 1);
        return new PingSnapshot(pings.size(), sum / pings.size(), pings.get(Math.max(0, p95Index)), pings.get(pings.size() - 1));
    }

    /**
     * For the first minute after a reload, records the worst latency the proxy sees so an operator can
     * tell from one log line whether the reload disturbed players, instead of guessing.
     */
    private void startPingWatch(PingSnapshot baseline) {
        if (pingWatchSeconds <= 0 || baseline == null) {
            return;
        }
        long[] worst = new long[3]; // average, p95, max
        int[] ticks = {0};
        java.util.concurrent.ScheduledFuture<?>[] holder = new java.util.concurrent.ScheduledFuture<?>[1];
        holder[0] = scheduler.scheduleAtFixedRate(() -> {
            try {
                PingSnapshot now = samplePings();
                worst[0] = Math.max(worst[0], now.average());
                worst[1] = Math.max(worst[1], now.p95());
                worst[2] = Math.max(worst[2], now.max());
                if (++ticks[0] >= pingWatchSeconds) {
                    holder[0].cancel(false);
                    logger.info("[OpenYSM] Ping watch, {}s after reload: before avg={}ms p95={}ms max={}ms ({} players); "
                                    + "worst second avg={}ms p95={}ms max={}ms; model syncs started in the last minute: {}",
                            pingWatchSeconds, baseline.average(), baseline.p95(), baseline.max(), baseline.players(),
                            worst[0], worst[1], worst[2], resyncQueue.startedLastMinute());
                }
            } catch (RuntimeException e) {
                holder[0].cancel(false);
            }
        }, 1L, 1L, java.util.concurrent.TimeUnit.SECONDS);
    }

    // =====================================================================================
    // State persistence
    // =====================================================================================

    /**
     * Marks the persisted player state as changed. {@link PlayerStateStore} writes the file from a
     * background thread (at most every couple of seconds, atomically), so a molang slider being dragged
     * no longer rewrites the whole file on the packet thread for every single packet.
     */
    private void savePersisted() {
        if (stateStore != null) {
            stateStore.markDirty();
        }
    }

    /** Client packets that cause relays / state changes; the handshake and the sync protocol are not counted. */
    private static boolean isGameplayPacket(int packetId) {
        return switch (packetId) {
            case BridgeProtocol.C2S_SWITCH_MODEL,
                 BridgeProtocol.C2S_PLAY_ANIMATION,
                 BridgeProtocol.C2S_COMPLETE_FEEDBACK,
                 BridgeProtocol.C2S_EXECUTE_MOLANG,
                 BridgeProtocol.C2S_ANIMATION_EXPRESSION,
                 BridgeProtocol.C2S_SWING_ARM,
                 BridgeProtocol.C2S_JOIN_ANIMATION_FOLLOW,
                 BridgeProtocol.C2S_PLAY_ANIMATION_BY_NAME,
                 // 编辑器请求也算「会导致变更的包」：限流同样适用于管理员，防止一个改过的客户端
                 // 用编辑器通道刷爆代理与后端。
                 BridgeProtocol.C2S_NPC_EDITOR -> true;
            default -> false;
        };
    }

    /**
     * Per-player limit on gameplay packets: 100 per second sustained, bursts of 200. A slider being dragged
     * sends far fewer; a modified client flooding the proxy is cut off instead of being relayed to everyone
     * (and persisted).
     */
    private boolean allowGameplayPacket(Player player) {
        UUID id = player.getUniqueId();
        TokenBucket bucket = packetLimiters.computeIfAbsent(id, k -> new TokenBucket(100.0d, 200.0d));
        if (bucket.tryAcquire(1.0d)) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long last = lastLimitWarning.get(id);
        if (last == null || now - last > 30_000L) {
            lastLimitWarning.put(id, now);
            logger.warn("[OpenYSM] {} is sending YSM gameplay packets faster than {}/s; dropping the excess", player.getUsername(), 100);
        }
        return false;
    }

    // =====================================================================================
    // Helpers
    // =====================================================================================

    private int entityId(Player player) {
        Integer id = entityIds.get(player.getUniqueId());
        return id == null ? -1 : id;
    }

    private static UUID readUuid(byte[] data, int[] offset) {
        if (data.length - offset[0] < 16) {
            return null;
        }
        long msb = 0;
        long lsb = 0;
        for (int i = 0; i < 8; i++) {
            msb = (msb << 8) | (data[offset[0]++] & 0xFF);
        }
        for (int i = 0; i < 8; i++) {
            lsb = (lsb << 8) | (data[offset[0]++] & 0xFF);
        }
        return new UUID(msb, lsb);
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

    /**
     * One model sync with one player. Fields are volatile because the event thread, the scheduler and the
     * transfer threads all touch it.
     */
    private final class SyncSession {
        private final Random random = new Random();
        private final byte[] clientKey = new byte[56];
        private volatile byte[] key1;
        private volatile byte[] clientNextKey;
        private volatile int step;
        private volatile long lastActivityMillis = System.currentTimeMillis();
        /** This player's own download budget, so one new client cannot use the whole global one. */
        private final TokenBucket limiter = new TokenBucket(modelSyncPlayerBytesPerSecond, modelSyncPlayerBytesPerSecond);

        private SyncSession() {
            new Random(114514).nextBytes(clientKey);
        }

        private void touch() {
            lastActivityMillis = System.currentTimeMillis();
        }

        /** Started, not finished, and seen alive recently. A stuck session must not block later syncs forever. */
        private boolean isInFlight() {
            int s = step;
            return s > 0 && s < 4 && System.currentTimeMillis() - lastActivityMillis < SYNC_SESSION_TIMEOUT_MILLIS;
        }
    }

    /**
     * A FancyNpcs NPC that wears a YSM model. Unlike {@link ModelState} there is no owner UUID and no
     * persisted state: an NPC is identified only by the numeric entity id its backend assigned to it,
     * and that id changes whenever the NPC is recreated, which is why the companion re-announces it.
     */
    private static final class NpcState {
        private final int entityId;
        private final String name;
        private final String modelId;
        private final String textureId;
        private final String actionName;

        private NpcState(int entityId, String name, String modelId, String textureId, String actionName) {
            this.entityId = entityId;
            this.name = name;
            this.modelId = modelId;
            this.textureId = textureId;
            this.actionName = actionName;
        }

        /** Whether re-sending this NPC would actually change what a viewer sees. */
        private boolean sameAppearance(NpcState other) {
            return other != null
                    && java.util.Objects.equals(modelId, other.modelId)
                    && java.util.Objects.equals(textureId, other.textureId)
                    && java.util.Objects.equals(actionName, other.actionName);
        }
    }

    private static final class ModelState {
        private final String modelId;
        private final String textureId;
        private volatile int entityId;

        private ModelState(String modelId, String textureId, int entityId) {
            this.modelId = modelId;
            this.textureId = textureId;
            this.entityId = entityId;
        }
    }

    /** What a player is playing right now; {@code looping} is null when the model's animation data does not say. */
    private static final class ActionState {
        private final String key;
        private final long startedAt;
        private final Boolean looping;

        private ActionState(String key, long startedAt, Boolean looping) {
            this.key = key;
            this.startedAt = startedAt;
            this.looping = looping;
        }
    }

    /** Fingerprint of the index last sent to a player (visible models + folder covers). */
    private static final class SentIndex {
        private final long fingerprint;

        private SentIndex(long fingerprint) {
            this.fingerprint = fingerprint;
        }
    }
}
