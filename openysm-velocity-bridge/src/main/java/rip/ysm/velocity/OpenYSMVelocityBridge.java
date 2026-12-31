package rip.ysm.velocity;

import com.google.inject.Inject;
import com.velocitypowered.api.event.EventTask;
import com.velocitypowered.api.event.PostOrder;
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
import rip.ysm.library.ContentSums;
import rip.ysm.library.AuthNodes;
import rip.ysm.library.NumberSetting;
import rip.ysm.security.YsmCrypt;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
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
import java.util.function.IntFunction;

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
    /**
     * The connection that everything below belongs to. Velocity reports the end of a connection that never got in as well (somebody
     * with the same account who is refused, because the player is online already), and it may report the end of a player's old
     * connection after the start of the new one. Neither may take anything away from the player who is here.
     */
    private final Map<UUID, Player> connections = new ConcurrentHashMap<>();
    private final Object connectionLock = new Object();
    private final Map<UUID, SyncSession> syncSessions = new ConcurrentHashMap<>();
    private final Map<UUID, Entity> entityIds = new ConcurrentHashMap<>();           // player -> entity id on its current server
    private final Map<UUID, ModelState> playerModels = new ConcurrentHashMap<>();
    /** Persisted model + settings per player; the map lives in {@link #stateStore}, which writes it asynchronously. */
    private Map<UUID, PersistedState> persistedStates = new ConcurrentHashMap<>();
    private PlayerStateStore stateStore;
    /** The action each player is currently playing. Looping ones are re-applied after a backend switch. */
    private final Map<UUID, ActionState> playerActions = new ConcurrentHashMap<>();
    /** Pre-force snapshot; key present means a live overlay is active. Never written to disk. */
    private final Map<UUID, ModelState> savedBeforeForce = new ConcurrentHashMap<>();
    /** FORCE arrived before the player was visible on the proxy. */
    private final Map<UUID, PendingForce> pendingForce = new ConcurrentHashMap<>();
    private final java.util.Set<UUID> readyClients = ConcurrentHashMap.newKeySet();
    /**
     * Players whose game has no YSM and who have worn a forced model since this proxy started. Every game keeps the last
     * look of everybody it has seen, so whenever one of them turns up again it has to be told to show the skin.
     */
    private final java.util.Set<UUID> skinOnly = ConcurrentHashMap.newKeySet();
    private final java.util.Set<UUID> mutedFollowers = ConcurrentHashMap.newKeySet();
    /** What the last index sent to each player contained, so a refresh can be skipped when nothing changed for that player. */
    private final Map<UUID, SentIndex> lastSentIndex = new ConcurrentHashMap<>();
    private final Map<UUID, EndedForce> endedForces = new ConcurrentHashMap<>();
    /** Players whose sync could not start because the model index was not built yet; synced as soon as it is. */
    private final Set<UUID> syncDeferred = ConcurrentHashMap.newKeySet();
    /** Per-player limiter for client gameplay packets (molang, animations, feedback). */
    private final Map<UUID, ClientBudget> budgets = new ConcurrentHashMap<>();

    /** How many handshakes a connection to one server has sent. */
    private record Handshakes(long generation, int count) {
    }

    private final Map<UUID, Handshakes> handshakesOf = new ConcurrentHashMap<>();
    private static final int MAX_HANDSHAKES = 5;
    private final Map<UUID, ModelSwitchPacer> modelSwitches = new ConcurrentHashMap<>();
    /** What each player's client sent and what has to stay in order with it. Replaced on every server switch. */
    private final Map<UUID, PacketLane> lanes = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastLimitWarning = new ConcurrentHashMap<>();
    /** Source of unique connection generations (a plain per-player counter could repeat after a reconnect). */
    private final AtomicLong generationCounter = new AtomicLong();
    /** Replaced on every backend switch / disconnect so delayed tasks cannot fire on a stale connection. */
    private final Map<UUID, Place> places = new ConcurrentHashMap<>();
    /** Handshake already started for this player's current {@link #places} value. */
    private final Map<UUID, Long> handshakeStartedGeneration = new ConcurrentHashMap<>();
    /** Generation in which the client answered the version check (it can process YSM packets). */
    private final Map<UUID, Long> readyGeneration = new ConcurrentHashMap<>();
    /** Generation for which the full announce (own state out, everyone's state in) already ran. */
    private final Map<UUID, Long> announcedGeneration = new ConcurrentHashMap<>();
    /** Generations with an announce on its way. One for the server before does nothing any more and must not stand in the way of the next. */
    private final Set<Long> announcePending = ConcurrentHashMap.newKeySet();
    /** Generation in which a model sync reached its end: the client has the files of all models now. */
    private final Map<UUID, Long> syncedGeneration = new ConcurrentHashMap<>();
    /** Generation for which the client was sent everybody's settings after that. */
    private final Map<UUID, Long> settingsGeneration = new ConcurrentHashMap<>();
    /** Generation in which a model the client names is a choice of the player, see {@link #isStartModel}. */
    private final Map<UUID, Long> choosingGeneration = new ConcurrentHashMap<>();
    /** The newest {@link #scheduleSettings} per viewer and player; an older one stops when a newer one starts. */
    private final Map<SettingsPair, SettingsRun> settingsRuns = new ConcurrentHashMap<>();
    /** Owners whose private model is being made visible to others (one delayed re-broadcast each). */
    private final Set<UUID> visibilityRebroadcastPending = ConcurrentHashMap.newKeySet();
    /** When each client last asked for a model resync (a looping client must not become a sync storm). */
    private final Map<UUID, Long> lastClientResync = new ConcurrentHashMap<>();
    /** When each backend last said hello (companion sends one per player join). */
    private final Map<String, Long> lastHelloMillis = new ConcurrentHashMap<>();
    /** Models that a backend forced and that are not in the list, so that each is reported once. */
    private final Set<String> unknownForces = ConcurrentHashMap.newKeySet();
    /** Permissions that fit several private models, so that each is reported once. */
    private final Set<String> unclearPermissions = ConcurrentHashMap.newKeySet();
    private volatile AuthNodes authNodes = new AuthNodes(null, List.of(), List.of(), true, unclearPermissions);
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
    /** Backend -> the start its companion named last. */
    private final Map<String, UUID> companionStarts = new ConcurrentHashMap<>();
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
    private volatile boolean allowLocalModels = false;
    private volatile String defaultModelId = "misc/1_alex";
    private volatile String defaultTextureId = "tartaric_acid";
    /** Force-unmanaged Velocity server names (lowercase). Wins over everything else. */
    private Set<String> unmanagedServers = Set.of();
    /** If non-empty, only these Velocity server names (lowercase) are OpenYSM-managed. */
    private Set<String> managedServers = Set.of();
    private volatile long companionWaitMillis = 3000L;
    /** Cap for one player's model download, so a single new client cannot take the whole global budget. */
    private volatile long modelSyncPlayerBytesPerSecond = 8L * 1024L * 1024L;
    /** Model syncs started per second for players who are already online (reload / private-model refreshes). */
    private double resyncPlayersPerSecond = 3.0d;
    /** Model syncs started per second for players who are joining. */
    private double joinSyncsPerSecond = 20.0d;
    private int transferThreads = 4;
    private volatile int pingWatchSeconds = 60;

    /** Global download budget shared by every transfer thread. */
    private TokenBucket globalBytes = new TokenBucket(32.0d * 1024.0d * 1024.0d, 32.0d * 1024.0d * 1024.0d);
    private ResyncQueue resyncQueue;
    private final ScheduledExecutorService scheduler = Executors.newScheduledThreadPool(2, r -> {
        Thread t = new Thread(r, "OpenYSM-Velocity-Scheduler");
        t.setDaemon(true);
        return t;
    });
    /** Model download threads; they take turns with everybody's downloads, see {@link ModelTransfers}. */
    private ExecutorService transferExecutor;
    private ModelTransfers transfers;
    private final java.util.concurrent.atomic.AtomicBoolean sumsLeftOutReported = new java.util.concurrent.atomic.AtomicBoolean();
    private final ExecutorService reloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenYSM-Velocity-Reload");
        t.setDaemon(true);
        return t;
    });
    private final AtomicBoolean reloadRunning = new AtomicBoolean(false);
    /** The words behind the Tab key: for a texture it reads the whole model file, and the downloads and joins do not wait for that. */
    private final ExecutorService tabExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "OpenYSM-Velocity-Tab");
        t.setDaemon(true);
        return t;
    });

    /** A sync that has not finished after this long is considered stuck and may be replaced. */
    private static final long SYNC_SESSION_TIMEOUT_MILLIS = 30_000L;
    private static final long SYNC_WATCH_MILLIS = 250L;
    /**
     * When a sync is started again because the client did not answer. The hello comes again soon: a client that is still busy with the
     * models of the last sync does not take one, and one that lost a packet between two servers takes the second.
     */
    private long helloAnswerMillis = 5_000L;
    /** Before it asks for models, the client looks through its cache; with many models on a slow disk that takes a while. */
    private long requestAnswerMillis = 45_000L;
    private static final int MAX_SYNC_ATTEMPTS = 12;
    /** Without access to a player's connection nobody knows how much is on its way: send this much per second at most. */
    private static final double BLIND_BYTES_PER_SECOND = 4.0d * 1024.0d * 1024.0d;
    /** A backend that said hello this recently does not get asked for every player's entity id again. */
    private static final long HELLO_REFRESH_MILLIS = 60_000L;
    /** Actions without loop information are only replayed for this long after they started. */
    private static final long UNKNOWN_LOOP_ACTION_MAX_AGE_MILLIS = 10L * 60L * 1000L;
    static final int MAX_ANIMATION_NAME_LENGTH = 128;
    /**
     * When stored settings follow the set-model packet. A client forgets the settings of a model when it loads that model, and does not
     * tell when it is done. The first time is right for a model that is in memory already, the second for one that has to be read from
     * disk; a client that just joined reads many models one after another, so it gets them a third time.
     */
    private static final long[] SETTINGS_DELAYS_MILLIS = {0L, 3_000L};
    private static final long[] SETTINGS_DELAYS_AFTER_SYNC_MILLIS = {0L, 3_000L, 12_000L};
    /** How long after the announce a client may still name the model it started with: it was on its way, or the client was busy. */
    private static final long START_MODEL_MILLIS = 3_000L;
    /** {@code ysm.sync} takes at most this many numbers. */
    private static final int MAX_SYNC_ARGUMENTS = 16;
    private static final int MAX_FEEDBACK_VARIABLES = 64;
    /** So many packets that no key fits, and the sync is over. A few are normal: answers that crossed a new hello. */
    private static final int MAX_UNREADABLE_PACKETS = 8;
    /** So long after CLEAR, or after its model sync and the announce on the next server, the client may still name a forced model as its own, see {@link #relaySwitchModel}. */
    private static final long LATE_NAME_MILLIS = 5_000L;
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
        stateStore.setDefaultModel(() -> defaultModelId);
        persistedStates = stateStore.states();
        stateStore.load();
        resyncQueue = new ResyncQueue(this::startQueuedSync, joinSyncsPerSecond, resyncPlayersPerSecond, scheduler);
        ysmChannel = MinecraftChannelIdentifier.from(getYsmChannelString());
        companionChannel = MinecraftChannelIdentifier.from(BridgeProtocol.COMPANION_CHANNEL);
        proxy.getChannelRegistrar().register(ysmChannel, companionChannel);

        Path ysmRoot = dataDirectory.resolve("config").resolve("yes_steve_model");
        modelIndex = new ModelIndex(java.util.logging.Logger.getLogger("OpenYSM"), ysmRoot);
        transfers = new ModelTransfers(transferExecutor, scheduler, globalBytes, new ModelTransfers.Library() {
            @Override
            public Path file(String name) {
                return modelIndex.cacheServerDir().resolve(name);
            }

            @Override
            public boolean restore(String name) {
                return modelIndex.restoreCache(name);
            }
        }, 4, message -> logger.warn("[OpenYSM] {}", message));
        modelIndex.setInUse(transfers::isWanted);
        scheduler.scheduleWithFixedDelay(this::watchSyncs, 1_000L, SYNC_WATCH_MILLIS, java.util.concurrent.TimeUnit.MILLISECONDS);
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
        tabExecutor.shutdownNow();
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
        cm.register(meta, new com.velocitypowered.api.command.SimpleCommand() {
            @Override
            public void execute(Invocation invocation) {
                runCommand(invocation.source(), invocation.arguments());
            }

            @Override
            public java.util.concurrent.CompletableFuture<List<String>> suggestAsync(Invocation invocation) {
                if (!invocation.source().hasPermission("openysm.admin")) {
                    return java.util.concurrent.CompletableFuture.completedFuture(List.of());
                }
                return java.util.concurrent.CompletableFuture.supplyAsync(() -> commandWords(invocation.arguments()), tabExecutor);
            }
        });
    }

    private List<String> commandWords(String[] typed) {
        List<String> players = new ArrayList<>();
        List<String> forced = new ArrayList<>();
        for (Player player : proxy.getAllPlayers()) {
            players.add(player.getUsername());
            if (savedBeforeForce.containsKey(player.getUniqueId()) || pendingForce.containsKey(player.getUniqueId())) {
                forced.add(player.getUsername());
            }
        }
        return CommandWords.after(typed, players, forced, modelIndex.listed().byId().keySet(), modelIndex::texturesOf);
    }

    private void runCommand(com.velocitypowered.api.command.CommandSource src, String[] args) {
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
            if (args.length > (force ? 2 : 1)) {
                src.sendMessage(net.kyori.adventure.text.Component.text("看不懂「" + args[force ? 2 : 1] + "」，没有重载。用法：/ysmbridge reload [force]"));
                return;
            }
            if (startReload(true, force, src)) {
                src.sendMessage(net.kyori.adventure.text.Component.text(
                        "OpenYSM 正在后台重载设置和模型索引（只重新解析有变化的模型）。只有模型列表真的变了，才会分批同步在线玩家"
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
                    src.sendMessage(net.kyori.adventure.text.Component.text("OpenYSM 清理缓存失败：" + e));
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
            ForceChoice choice = ForceChoice.of(modelIndex, allowLocalModels, List.of(args).subList(2, args.length));
            if (choice.modelId() != null) {
                changeForce(target.getUniqueId(), null, new ModelState(choice.modelId(), choice.textureId()));
            }
            src.sendMessage(net.kyori.adventure.text.Component.text(
                    choice.modelId() == null ? choice.text() : "已强制 " + target.getUsername() + " → " + choice.text() + whoSeesIt(target)));
            return;
        }
        if (args.length >= 2 && (args[0].equalsIgnoreCase("clear") || args[0].equalsIgnoreCase("还原"))) {
            Player target = proxy.getPlayer(args[1]).orElse(null);
            if (target == null) {
                src.sendMessage(net.kyori.adventure.text.Component.text("找不到玩家：" + args[1]));
                return;
            }
            changeForce(target.getUniqueId(), null, null);
            src.sendMessage(net.kyori.adventure.text.Component.text("已还原 " + target.getUsername() + " 的强制模型"));
            return;
        }
        src.sendMessage(net.kyori.adventure.text.Component.text(
                "用法：/ysmbridge <reload [force]|status|cleancache|force <玩家> <模型> [贴图]|clear <玩家>>"));
    }

    /** Nothing, unless nobody sees the forced model for now. */
    private String whoSeesIt(Player player) {
        RegisteredServer server = player.getCurrentServer().map(ServerConnection::getServer).orElse(null);
        if (server == null) {
            return "。他还没有进任何服务器，进去以后才看得到";
        }
        String name = "。注意：他在的服务器 " + server.getServerInfo().getName();
        return switch (ysmMode(server)) {
            case MANAGED -> "";
            case UNMANAGED -> name + " 不归代理插件管，没有人看得到；他换服以后强制就取消了，要到那边再强制一次";
            case UNKNOWN -> name + " 还没有伴随插件的消息，现在没有人看得到";
        };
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
            for (int i = 0; i < Math.min(50, failures.size()); i++) {
                src.sendMessage(net.kyori.adventure.text.Component.text("  - " + failures.get(i)));
            }
            if (failures.size() > 50) {
                src.sendMessage(net.kyori.adventure.text.Component.text("  … 还有 " + (failures.size() - 50) + " 个，原因在代理启动时的日志里"));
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

    /** These are looked at each time they are needed, so that a reload takes them over. */
    private static final List<String> SETTINGS_AT_ONCE = List.of("allow-local-models", "default-model-id", "default-texture-id",
            "model-sync-player-mib-per-second", "reload-ping-watch-seconds", "companion-wait-millis");
    /** These are read once, when the threads, the queue and the servers are set up. */
    private static final List<String> SETTINGS_OF_THE_START = List.of("model-sync-mib-per-second", "model-transfer-threads",
            "resync-players-per-second", "join-syncs-per-second", "unmanaged-servers", "managed-servers");

    /** The proxy has nobody who takes an upload. The setting stays in the file, so that older files have no unknown one. */
    private static final String NO_UPLOADS = "allow-upload";
    /** In English: {@link Properties} writes other letters here as numbers. */
    private static final String ABOUT_THE_FILE = "OpenYSM Velocity bridge config\n"
            + "allow-upload does nothing here, the proxy plugin takes no uploads: switch it on in the standalone Folia plugin.";

    private Properties settingsAtStart = new Properties();
    private Properties settings = new Properties();

    private void loadConfig() {
        try {
            Properties props = readConfig();
            settingsAtStart = props;
            transferThreads = (int) numberOfTheStart(props, "model-transfer-threads", this::warnAboutSetting);
            resyncPlayersPerSecond = numberOfTheStart(props, "resync-players-per-second", this::warnAboutSetting);
            joinSyncsPerSecond = numberOfTheStart(props, "join-syncs-per-second", this::warnAboutSetting);
            modelSyncBytesPerSecond = (long) (numberOfTheStart(props, "model-sync-mib-per-second", this::warnAboutSetting) * 1024 * 1024);
            globalBytes = new TokenBucket(modelSyncBytesPerSecond, modelSyncBytesPerSecond);
            unmanagedServers = parseServerList(props.getProperty("unmanaged-servers", ""));
            managedServers = parseServerList(props.getProperty("managed-servers", ""));
            takeOver(props, this::warnAboutSetting);
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to load config: {}", e.getMessage());
        }
    }

    private static double numberOfTheStart(Properties props, String key, java.util.function.Consumer<String> warning) {
        return switch (key) {
            case "model-transfer-threads" -> number(props, key, 4, 1, 16, warning);
            case "resync-players-per-second" -> number(props, key, 3, 0.2, 1000, warning);
            case "join-syncs-per-second" -> number(props, key, 20, 0.5, 1000, warning);
            case "model-sync-mib-per-second" -> number(props, key, 32, 1, 100_000, warning);
            default -> 0; // a list of servers
        };
    }

    /** @return what is to be said about it; empty: nothing was changed */
    private List<String> reloadConfig() {
        Properties props;
        try {
            if (!Files.isRegularFile(dataDirectory.resolve("config.properties"))) {
                return List.of("config.properties 不见了，设置保持原样。");
            }
            props = readConfig();
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to load config: {}", e.getMessage());
            return List.of("config.properties 读不了，设置保持原样：" + e.getMessage());
        }
        List<String> now = new ArrayList<>();
        List<String> later = new ArrayList<>();
        List<String> unknown = new ArrayList<>();
        List<String> said = new ArrayList<>();
        java.util.function.Consumer<String> wrong = warning -> {
            warnAboutSetting(warning);
            said.add("config.properties: " + warning);
        };
        Set<String> keys = new java.util.TreeSet<>(props.stringPropertyNames());
        keys.addAll(settings.stringPropertyNames());
        keys.remove(NO_UPLOADS); // see sayWhatDoesNothing
        for (String key : keys) {
            String value = props.getProperty(key);
            boolean ofTheStart = SETTINGS_OF_THE_START.contains(key);
            if (java.util.Objects.equals(value, (ofTheStart ? settingsAtStart : settings).getProperty(key))) {
                continue;
            }
            if (ofTheStart || SETTINGS_AT_ONCE.contains(key)) {
                (ofTheStart ? later : now).add(key + (value == null ? "（删掉了，用默认值）" : "=" + value));
            } else if (value != null) {
                unknown.add(key);
            }
            if (ofTheStart) {
                numberOfTheStart(props, key, wrong); // only to say it now and not at the next start
            }
        }
        takeOver(props, wrong);
        if (!unknown.isEmpty()) {
            said.add("不认识的设置，没有作用：" + String.join("，", unknown));
        }
        if (!now.isEmpty()) {
            said.add("设置已生效：" + String.join("，", now));
        }
        if (!later.isEmpty()) {
            said.add("这些设置改了，要重启代理才生效：" + String.join("，", later));
        }
        return said;
    }

    private void takeOver(Properties props, java.util.function.Consumer<String> warning) {
        settings = props;
        allowLocalModels = Boolean.parseBoolean(props.getProperty("allow-local-models", "false"));
        defaultModelId = props.getProperty("default-model-id", "misc/1_alex");
        defaultTextureId = props.getProperty("default-texture-id", "tartaric_acid");
        modelSyncPlayerBytesPerSecond = (long) (number(props, "model-sync-player-mib-per-second", 8, 1, 100_000, warning) * 1024 * 1024);
        pingWatchSeconds = (int) number(props, "reload-ping-watch-seconds", 60, 0, 600, warning);
        companionWaitMillis = (long) number(props, "companion-wait-millis", 3000, 0, 3_600_000, warning);
    }

    private Properties readConfig() throws IOException {
        Files.createDirectories(dataDirectory);
        Path cfg = dataDirectory.resolve("config.properties");
        Properties props = new Properties();
        if (Files.isRegularFile(cfg)) {
            try (var in = Files.newBufferedReader(cfg)) {
                props.load(in);
            }
        } else {
            props.setProperty(NO_UPLOADS, "false");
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
                props.store(out, ABOUT_THE_FILE);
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
                props.store(out, ABOUT_THE_FILE);
            }
        }
        props.replaceAll((key, value) -> value.toString().strip()); // a space behind a value stays in it otherwise
        return props;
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

    /** Settings that do nothing as they are: once after each reading of the models, for before that none is in the list. */
    private void sayWhatDoesNothing(com.velocitypowered.api.command.CommandSource requester) {
        List<String> said = new ArrayList<>();
        if (Boolean.parseBoolean(settings.getProperty(NO_UPLOADS))) {
            said.add("代理插件没有上传功能，allow-upload 不起作用；上传要在单独使用的 Folia 插件里打开。");
        }
        String model = defaultModelId;
        ModelIndex.Listed listed = modelIndex.listed();
        String problem = rip.ysm.library.DefaultModel.problem(model, defaultTextureId, listed.has(model), listed.isMissingForNow(model), () -> modelIndex.texturesOf(model));
        if (problem != null) {
            said.add(problem);
        }
        for (String line : said) {
            warnAboutSetting(line);
            if (requester instanceof Player) { // the console sees the log
                tell(requester, "config.properties: " + line);
            }
        }
    }

    private void warnAboutSetting(String warning) {
        logger.warn("[OpenYSM] config.properties: {}", warning);
    }

    private static double number(Properties props, String key, double normal, double min, double max, java.util.function.Consumer<String> warning) {
        return NumberSetting.read(key, props.getProperty(key), normal, min, max, warning);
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

    /**
     * Every backend counts its own entity ids, so an id means nothing without the server it is from: on another one it is somebody else.
     * All that names an entity goes out through {@link #sendAbout} and {@link #broadcastAbout}, which only reach players on that server.
     */
    private record Entity(RegisteredServer server, int id) {
        private boolean isSame(Entity other) {
            return other != null && id == other.id && serverKey(server).equals(serverKey(other.server));
        }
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
    private void sendNpcModelTo(Player viewer, Entity npc, String modelId, String textureId, String actionName) {
        if (modelId == null || modelId.isBlank()) {
            return;
        }
        sendAbout(npc, viewer, YsmWire.wrap(buildSetModelPacketWithoutAnimation(npc.id, modelId, textureId)));
        // The action rides in its own player-state packet, sent after the model so the client already has
        // the assembly when it resolves the animation name. An empty key is meaningful: it clears the
        // action, which is how an admin removes an idle animation from an NPC.
        sendAbout(npc, viewer, YsmWire.wrap(buildPlayerAnimationState(npc.id, actionName == null ? "" : actionName)));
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
            sendNpcModelTo(viewer, new Entity(server, current.entityId), current.modelId, current.textureId, current.actionName);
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

    /** @param server see {@link #serverKey}; every arrival on a server has a generation of its own */
    private record Place(long generation, String server) {
    }

    private long bumpGeneration(UUID playerId, RegisteredServer server) {
        long generation = generationCounter.incrementAndGet();
        places.put(playerId, new Place(generation, serverKey(server)));
        return generation;
    }

    private long currentGeneration(UUID playerId) {
        Place place = places.get(playerId);
        return place == null ? 0L : place.generation();
    }

    /** @param server null: any */
    private boolean isOn(UUID playerId, String server) {
        Place place = places.get(playerId);
        return place != null && (server == null || server.equals(place.server()));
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
        synchronized (connectionLock) {
            Player before = connections.put(id, player);
            if (before != null && before != player) {
                forget(before); // its end was not reported yet
            }
        }
        final long gen;
        synchronized (connectionLock) { // from here on nothing that the server before said about the player's model counts
            gen = bumpGeneration(id, event.getServer());
            // The client goes on wearing a forced model until it is told something else here, also when nothing on the server before told it.
            endedForces.computeIfPresent(id, (key, late) -> late.counts() ? new EndedForce(late.modelIds(), gen, Long.MAX_VALUE) : null);
            if (event.getPreviousServer().isPresent()) {
                // A forced model belongs to the backend that asked for it, and that one can no longer clear it.
                // It asks again if the player comes back during the match.
                ModelState own = savedBeforeForce.remove(id);
                if (own != null) {
                    ModelState forced = playerModels.get(id);
                    if (forced != null && forced.modelId != null) {
                        endedForces.merge(id, new EndedForce(Set.of(forced.modelId), gen, Long.MAX_VALUE), EndedForce::and);
                    }
                    if (readyClients.contains(id)) {
                        playerModels.put(id, new ModelState(own.modelId, own.textureId));
                    } else {
                        playerModels.remove(id); // a game without YSM: the player has no model of their own
                        skinOnly.add(id);
                    }
                    playerActions.remove(id);
                }
            }
            pendingForce.computeIfPresent(id, (key, waiting) -> isOn(id, waiting.server()) ? waiting : null);
        }
        closeLane(id, gen); // what the new server says may be waiting in a new one already
        modelSwitches.remove(id); // an answer that waited went with the lane, and the next one would wait for it
        clearNpcRequests(id);
        handshakeStartedGeneration.remove(id);
        // New backend: the client handshakes again and the entity id is stale until the companion reports the new one.
        entityIds.remove(id);
        ClientBudget budget = budgets.get(id);
        if (budget != null) {
            budget.forgetWaiting(); // after the entity, see relaySetting
        }
        readyGeneration.remove(id);
        announcedGeneration.remove(id);
        syncedGeneration.remove(id);
        settingsGeneration.remove(id);
        choosingGeneration.remove(id);
        lastSentIndex.remove(id);
        // A sync that is under way goes on after the switch: a released client waits for the rest of it and takes no new one before.
        SyncSession running = syncSessions.get(id);
        if (running != null) {
            if (running.isInFlight()) {
                running.generation = gen;
                running.carriedOver = true;
            } else {
                syncSessions.remove(id, running);
            }
        }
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
        Player player = event.getPlayer();
        synchronized (connectionLock) {
            Player here = connections.get(player.getUniqueId());
            if (here != null && here != player) {
                return;
            }
            connections.remove(player.getUniqueId());
            forget(player);
        }
    }

    /** This connection is over. */
    private void forget(Player player) {
        UUID id = player.getUniqueId();
        // Nothing scheduled for the old connection may match a later one, so just forget the generation.
        places.remove(id);
        closeLane(id, 0L);
        clearNpcRequests(id);
        handshakeStartedGeneration.remove(id);
        readyGeneration.remove(id);
        announcedGeneration.remove(id);
        syncedGeneration.remove(id);
        settingsGeneration.remove(id);
        choosingGeneration.remove(id);
        syncSessions.remove(id);
        Entity entity = entityIds.remove(id);
        boolean withYsm = readyClients.remove(id);
        lastSentIndex.remove(id);
        syncDeferred.remove(id);
        budgets.remove(id);
        handshakesOf.remove(id);
        modelSwitches.remove(id);
        lastLimitWarning.remove(id);
        lastClientResync.remove(id);
        playerActions.remove(id);
        if (resyncQueue != null) {
            resyncQueue.remove(id);
        }
        if (savedBeforeForce.remove(id) != null && !withYsm) {
            skinOnly.add(id);
        }
        pendingForce.remove(id);
        endedForces.remove(id);
        if (playerModels.remove(id) != null && entity != null) {
            broadcastAbout(entity, id, YsmWire.wrap(buildJoinAnimationFollowPacket(entity.id, false)));
        }
        mutedFollowers.remove(id);
    }

    // =====================================================================================
    // Plugin message routing
    // =====================================================================================

    /**
     * Has to be the first handler and must not be marked async: Velocity otherwise moves every event to a thread of its own, and two
     * packets that follow each other closely (a slider being dragged) can then overtake each other. So this starts on the connection's
     * network thread, where it only puts the packet into the player's {@link PacketLane}. The returned task moves the rest to another
     * thread, as Velocity would have done: our own companion messages and the handlers of other plugins. Only which model a backend
     * forces on a player goes into that player's lane too, see {@link #receiveForce}.
     */
    @Subscribe(order = PostOrder.FIRST, async = false)
    public EventTask onPluginMessage(PluginMessageEvent event) {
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
                return EventTask.async(() -> { });
            }
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            if (player != null) {
                receiveYsmFromClient(player, event.getData());
            }
        }
        if (id.equals(companionChannel)) {
            event.setResult(PluginMessageEvent.ForwardResult.handled());
            if (event.getSource() instanceof ServerConnection conn) {
                receiveForce(conn.getServer(), event.getData());
                return EventTask.async(() -> handleCompanion(conn.getServer(), event.getData()));
            }
        }
        return EventTask.async(() -> { });
    }

    /** On the network thread: nothing here may take long. */
    private void receiveYsmFromClient(Player player, byte[] data) {
        byte[] inner = YsmWire.unwrap(data);
        if (inner == null || inner.length == 0) {
            return;
        }
        if (!budgetOf(player).allows(inner[0] & 0xFF, inner.length)) {
            warnLimited(player, "is sending more YSM packets than a client does; dropping the excess");
            if ((inner[0] & 0xFF) == ClientBudget.NPC_EDITOR) { // the editor waits for an answer
                // 0: for no request in particular. With -1 the editor closes, because that answers whether the player may use it.
                sendNpcEditResult(player, 0, false, inner.length > 8 * 1024 ? "内容太长，没有保存" : "操作太快，这一次没有生效，请稍后再试");
            }
            return;
        }
        inOrder(player, false, () -> handleYsmFromClient(player, inner));
    }

    /**
     * On the network thread: puts a FORCE or CLEAR into the lane of the player it is about, so that it cannot overtake the one before,
     * nor the player's own choice. What comes from a server that the player is not on (any more) does not count.
     */
    private void receiveForce(RegisteredServer server, byte[] data) {
        int[] offset = {0};
        UUID id;
        ModelState model = null;
        try {
            int packetId = YsmWire.readVarInt(data, offset);
            if (packetId != BridgeProtocol.M2P_FORCE_MODEL && packetId != BridgeProtocol.M2P_CLEAR_FORCE) {
                return;
            }
            id = readUuid(data, offset);
            if (packetId == BridgeProtocol.M2P_FORCE_MODEL) {
                String modelId = YsmWire.readUtf(data, offset);
                String textureId = YsmWire.readUtf(data, offset);
                if (modelId == null || modelId.isBlank()) {
                    return;
                }
                model = new ModelState(modelId, textureId == null ? "" : textureId);
            }
        } catch (RuntimeException e) {
            logger.warn("[OpenYSM] Unreadable message about a forced model from '{}'", server.getServerInfo().getName());
            return;
        }
        if (id != null) {
            if (model != null && !isOnServer(model.modelId) && unknownForces.size() < 100 && unknownForces.add(model.modelId)) {
                logger.warn("[OpenYSM] '{}' forces the model {}, which this proxy does not have; players will not see it",
                        server.getServerInfo().getName(), model.modelId);
            }
            changeForce(id, serverKey(server), model);
        }
    }

    /**
     * @param server the backend that asks; null: the command
     * @param model  null: the player's own again
     */
    private void changeForce(UUID id, String server, ModelState model) {
        Player player = connections.get(id);
        if (player == null) { // on no server yet
            if (model == null) {
                pendingForce.computeIfPresent(id, (key, waiting) -> server == null || server.equals(waiting.server()) ? null : waiting);
            } else {
                pendingForce.put(id, new PendingForce(server, model));
            }
        } else if (isOn(id, server)) {
            inOrder(player, true, () -> {
                if (model == null) {
                    clearForcedModel(player, server);
                } else {
                    forceModel(player, server, model.modelId, model.textureId);
                }
            });
        }
    }

    /**
     * Runs the task after everything this player's client sent so far. It is dropped when the player leaves or changes server before
     * its turn, and a packet of the client also when too much is waiting already.
     */
    private void inOrder(Player player, boolean ownTask, Runnable task) {
        UUID id = player.getUniqueId();
        long generation = currentGeneration(id);
        if (generation <= 0L) {
            return; // not connected (any more)
        }
        PacketLane lane = lanes.compute(id, (key, old) -> {
            if (currentGeneration(id) != generation || old != null && old.generation == generation) {
                return old;
            }
            if (old != null) {
                old.close();
            }
            return new PacketLane(generation, run -> proxy.getScheduler().buildTask(this, run).schedule(),
                    e -> logger.warn("[OpenYSM] Failed to handle a packet of {}: {}", player.getUsername(), e.toString()));
        });
        if (lane != null && !lane.add(() -> {
            if (generationMatches(player, generation)) {
                task.run();
            }
        }, ownTask) && !ownTask && currentGeneration(id) == generation) {
            warnLimited(player, "has " + PacketLane.MAX_WAITING + " YSM packets waiting; dropping what comes on top");
        }
    }

    /** @param current the lane of this connection stays */
    private void closeLane(UUID playerId, long current) {
        lanes.computeIfPresent(playerId, (id, lane) -> {
            if (lane.generation == current) {
                return lane;
            }
            lane.close();
            return null;
        });
    }

    private void handleYsmFromClient(Player player, byte[] inner) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        int packetId = inner[0] & 0xFF;
        switch (packetId) {
            case BridgeProtocol.C2S_VERSION_CHECK -> {
                UUID playerId = player.getUniqueId();
                // A client answers each of our questions once. We ask a few times, and an answer may still be for the last server,
                // so more than one counts, but not any number: each one has everybody's state sent.
                Handshakes handshakes = handshakesOf.compute(playerId, (key, old) -> old != null && old.generation() == currentGeneration(playerId)
                        ? new Handshakes(old.generation(), old.count() + 1) : new Handshakes(currentGeneration(playerId), 1));
                if (handshakes.count() > MAX_HANDSHAKES) {
                    return;
                }
                readyClients.add(playerId);
                skinOnly.remove(playerId);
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
                // Companions since 2026-12-29 say which start of the backend this is. After another start the entity ids that the
                // NPCs had belong to somebody else.
                UUID startId = readUuid(data, offset);
                UUID lastStart = startId == null ? null : companionStarts.put(serverKey(server), startId);
                boolean restarted = lastStart != null && !lastStart.equals(startId);
                if (restarted) {
                    dropNpcStates(server);
                }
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
                if (restarted || previous == null || now - previous > HELLO_REFRESH_MILLIS) {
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
                if (uuid != null && entityId >= 0 && isOn(uuid, serverKey(server))) { // else it is the id on the server before
                    Entity entity = new Entity(server, entityId);
                    // Only a new or changed id needs work. A "report everyone" answer repeats the ids we
                    // already know, which must not trigger another announce.
                    if (!entity.isSame(entityIds.put(uuid, entity))) {
                        proxy.getPlayer(uuid).ifPresent(this::onEntityIdResolved);
                    }
                }
            }
            case BridgeProtocol.M2P_PROJECTILE -> {
                UUID uuid = readUuid(data, offset);
                int projectileId = YsmWire.readVarInt(data, offset);
                ModelState state = uuid == null ? null : playerModels.get(uuid);
                if (state != null && isOn(uuid, serverKey(server))) {
                    broadcastAbout(new Entity(server, projectileId), null, YsmWire.wrap(buildOwnedEntityModelPacket(
                            BridgeProtocol.S2C_SYNC_PROJECTILE_MODEL, projectileId, state.modelId)));
                }
            }
            case BridgeProtocol.M2P_VEHICLE -> {
                UUID uuid = readUuid(data, offset);
                int vehicleId = YsmWire.readVarInt(data, offset);
                ModelState state = uuid == null ? null : playerModels.get(uuid);
                if (state != null && isOn(uuid, serverKey(server))) {
                    broadcastAbout(new Entity(server, vehicleId), null, YsmWire.wrap(buildOwnedEntityModelPacket(
                            BridgeProtocol.S2C_SYNC_VEHICLE_MODEL, vehicleId, state.modelId)));
                }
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
                inOrder(tracked, true, () -> sendFullStateTo(viewer, tracked)); // a FORCE or CLEAR at this moment comes before or after it
                // The viewer's client made a new entity for the player, which knows none of their settings.
                scheduleSettings(viewer, tracked, SETTINGS_DELAYS_MILLIS);
            }
            case BridgeProtocol.M2P_FORCE_MODEL, BridgeProtocol.M2P_CLEAR_FORCE -> {
                // see receiveForce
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
                    broadcastAbout(new Entity(server, entityId), null, YsmWire.wrap(buildNpcModelClearPacket(entityId)));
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
                sendNpcModelTo(viewer, new Entity(server, entityId), modelId, textureId == null ? "" : textureId,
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
                sendAbout(new Entity(server, entityId), viewer, YsmWire.wrap(buildPlayerAnimationState(entityId, actionName)));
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
                sendAbout(new Entity(server, entityId), viewer, YsmWire.wrap(buildPlayerAnimationState(entityId, now.actionName)));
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
        inOrder(player, true, () -> {
            applyPendingForce(player);
            if (!readyClients.contains(id) && (playerModels.containsKey(id) || skinOnly.contains(id))) {
                broadcastFullState(player); // a game without YSM has no announce: a forced model, or the skin, goes out now
            }
        });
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
     * pending per arrival now, and the {@code full} variant (for everybody else, too) runs once per
     * connection.</p>
     */
    private void requestAnnounce(Player player, long delayMillis, boolean full) {
        UUID id = player.getUniqueId();
        long gen = currentGeneration(id);
        if (gen <= 0L || !isPlayerOnManagedBackend(player)) {
            return;
        }
        if (!announcePending.add(gen)) {
            return;
        }
        proxy.getScheduler().buildTask(this, () -> {
            announcePending.remove(gen);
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
                inOrder(player, true, () -> announceNow(player, full || first));
                if (first) {
                    proxy.getScheduler().buildTask(this, () -> {
                        if (generationMatches(player, gen)) {
                            choosingGeneration.put(id, gen);
                        }
                    }).delay(Duration.ofMillis(START_MODEL_MILLIS)).schedule();
                }
            } catch (RuntimeException e) {
                logger.warn("[OpenYSM] Announce failed for {}: {}", player.getUsername(), e.toString());
            }
        }).delay(Duration.ofMillis(Math.max(1L, delayMillis))).schedule();
    }

    private void announceNow(Player player, boolean full) {
        UUID id = player.getUniqueId();
        long gen = currentGeneration(id);
        applyPendingForce(player);
        ensureModelState(player);
        sendOwnState(player);
        lateNamesRunOut(id, gen);
        replayKnownModelsTo(player);
        replayNpcModelsTo(player);
        broadcastFullState(player);
        offerPrivateModel(player);
        boolean firstAfterSync = Long.valueOf(gen).equals(syncedGeneration.get(id)) && !Long.valueOf(gen).equals(settingsGeneration.put(id, gen));
        if (firstAfterSync) {
            scheduleSettings(player, player, SETTINGS_DELAYS_AFTER_SYNC_MILLIS);
        } else if (full) {
            scheduleSettings(player, player, SETTINGS_DELAYS_MILLIS);
        }
        if (firstAfterSync || full) {
            for (Player other : player.getCurrentServer().map(conn -> conn.getServer().getPlayersConnected()).orElse(List.of())) {
                if (other.getUniqueId().equals(id)) {
                    continue;
                }
                if (firstAfterSync) {
                    scheduleSettings(player, other, SETTINGS_DELAYS_AFTER_SYNC_MILLIS);
                }
                if (full) {
                    scheduleSettings(other, player, SETTINGS_DELAYS_MILLIS);
                }
            }
        }
    }

    private record SettingsPair(UUID viewer, UUID source) { }

    /** Compared by identity: every run is one of its own. */
    private static final class SettingsRun {
        private final long lastAtMillis;

        private SettingsRun(long lastAtMillis) {
            this.lastAtMillis = lastAtMillis;
        }
    }

    /**
     * Sends the viewer the stored settings of a player (the scripts their model settings ran), at each of the delays. Each time it is
     * what is stored by then, in order with the player's own packets, so a newer change is never undone. Takes the place of what was
     * planned for the two before, except that its last time is kept if that is later.
     */
    private void scheduleSettings(Player viewer, Player source, long[] delaysMillis) {
        PersistedState state = persistedStates.get(source.getUniqueId());
        if (state == null || state.expressionsSnapshot().isEmpty()) {
            return;
        }
        SettingsPair pair = new SettingsPair(viewer.getUniqueId(), source.getUniqueId());
        long now = System.currentTimeMillis();
        long lastDelay = delaysMillis[delaysMillis.length - 1];
        SettingsRun run = settingsRuns.compute(pair, (key, old) ->
                new SettingsRun(Math.max(now + lastDelay, old == null ? 0L : old.lastAtMillis)));
        for (long delay : delaysMillis) {
            sendSettingsLater(viewer, source, pair, run, delay);
        }
        long rest = run.lastAtMillis - now;
        if (rest > lastDelay) {
            sendSettingsLater(viewer, source, pair, run, rest);
        }
        proxy.getScheduler().buildTask(this, () -> settingsRuns.remove(pair, run)).delay(Duration.ofMillis(rest + 1_000L)).schedule();
    }

    private void sendSettingsLater(Player viewer, Player source, SettingsPair pair, SettingsRun run, long delayMillis) {
        Runnable send = () -> {
            if (settingsRuns.get(pair) == run) {
                inOrder(source, true, () -> sendSettings(viewer, source));
            }
        };
        if (delayMillis <= 0L) {
            send.run();
        } else {
            proxy.getScheduler().buildTask(this, send).delay(Duration.ofMillis(delayMillis)).schedule();
        }
    }

    private void sendSettings(Player viewer, Player source) {
        PersistedState state = persistedStates.get(source.getUniqueId());
        Entity entity = entityIds.get(source.getUniqueId());
        if (state == null || entity == null || !viewer.isActive()) {
            return;
        }
        if (savedBeforeForce.containsKey(source.getUniqueId())) {
            return; // they are for the player's own model; clearForcedModel sends them when the player has it again
        }
        for (String expression : state.expressionsSnapshot()) {
            sendAbout(entity, viewer, YsmWire.wrap(buildExecuteMolangPacket(entity.id, expression)));
        }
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
            sendNpcModelTo(player, new Entity(server, npc.entityId), npc.modelId, npc.textureId, npc.actionName);
        }
    }

    /**
     * Makes sure {@link #playerModels} holds the model the player should be wearing: the forced overlay
     * while one is active, otherwise their persisted choice if they may still use it, otherwise the
     * default model (which is then persisted). Sends nothing unless the model has to change.
     */
    private void ensureModelState(Player player) {
        UUID id = player.getUniqueId();
        if (savedBeforeForce.containsKey(id)) {
            ModelState forced = playerModels.get(id);
            if (forced != null && forced.modelId != null && entityIds.containsKey(id)) {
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
                playerModels.put(id, new ModelState(modelId, textureId));
            }
            return;
        }
        ModelIndex.Listed listed = modelIndex.listed();
        if (modelId != null && !listed.byId().containsKey(modelId)) {
            // The model file was removed or renamed (for example a duplicate cleanup). If there is a
            // replacement listed in model-aliases.txt, move the player to it instead of resetting them.
            String replacement = modelAliases.get(modelId);
            if (replacement != null && listed.byId().containsKey(replacement)) {
                logger.info("[OpenYSM] {}: model '{}' no longer exists, using '{}' instead", player.getUsername(), modelId, replacement);
                state.modelId = replacement;
                savePersisted();
                modelId = replacement;
            }
        }
        boolean deleted = modelId != null && !state.clientLocal && !listed.has(modelId);
        if (deleted && !modelId.equals(defaultModelId) && !listed.isMissingForNow(modelId)) {
            logger.info("[OpenYSM] {} wore '{}', which this server does not have any more; back to the default model", player.getUsername(), modelId);
        }
        if (modelId == null || textureId == null || deleted || !mayWear(listed, player, modelId, textureId)) {
            // Neither a file that cannot be read now nor a permission that somebody has to make exact costs the choice of the player.
            boolean forNow = modelId != null && (deleted ? listed.isMissingForNow(modelId) : authNodes(listed).isUnclear(modelId, player::hasPermission));
            applyDefaultModel(player, !forNow);
            return;
        }
        ModelState current = playerModels.get(id);
        if (current == null || !modelId.equals(current.modelId) || !textureId.equals(current.textureId)) {
            playerModels.put(id, new ModelState(modelId, textureId));
        }
    }

    /**
     * Sends the player's own state to their own client: model (with the action they are playing, if it is
     * one that keeps playing) and the molang variables. It never carries a "clear the action" marker; only an
     * actual model change does. The settings follow later, see {@link #scheduleSettings}.
     */
    private void sendOwnState(Player player) {
        UUID id = player.getUniqueId();
        ModelState model = playerModels.get(id);
        Entity entity = entityIds.get(id);
        if (model == null || entity == null || model.modelId == null || model.textureId == null) {
            return;
        }
        sendAbout(entity, player, YsmWire.wrap(buildSetModelFor(entity.id, model, id)));
        PersistedState state = persistedStates.get(id);
        if (state == null) {
            return;
        }
        byte[] molang = buildMolangStatePacket(entity.id, state);
        if (molang != null) {
            sendAbout(entity, player, YsmWire.wrap(molang));
        }
    }

    /**
     * Sends {@code source}'s full YSM state to every other handshaked player on its backend. The source's
     * own client is served by {@link #sendOwnState}. The settings follow later, see {@link #scheduleSettings}.
     */
    private void broadcastFullState(Player source) {
        UUID sourceId = source.getUniqueId();
        Entity entity = entityIds.get(sourceId);
        if (entity == null) {
            return;
        }
        for (Player target : entity.server.getPlayersConnected()) {
            if (target.getUniqueId().equals(sourceId)) {
                continue;
            }
            sendFullStateTo(target, source);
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
        out.write(0); // no uploads, whatever the settings say: with a 1 the client shows a button that does nothing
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
            if (reason == ResyncQueue.Reason.JOIN && existing.carriedOver && existing.step == 2) {
                // The client got the list of the last server. Its answer may be lost, then it is ready for the new one now. If it is
                // still looking for its models, it does not take this, and its answer to the old list still counts.
                return sendHello(player, existing) ? ResyncQueue.Result.STARTED : ResyncQueue.Result.RETRY;
            }
            // Let the running sync finish first; the queue retries shortly (and gives up after 30 s).
            return ResyncQueue.Result.RETRY;
        }
        if (reason.skippable() && !(reason == ResyncQueue.Reason.VISIBILITY ? lacksWornModel(player) : indexWouldDiffer(player))) {
            return ResyncQueue.Result.SKIPPED;
        }
        return beginModelSync(player) ? ResyncQueue.Result.STARTED : ResyncQueue.Result.SKIPPED;
    }

    /**
     * True when the client should get another index than the one it was last sent. Not so because a private model in it is not worn any
     * more: a client forgets what is not in its index, and would have to load it again when the owner puts it on after a match.
     */
    private boolean indexWouldDiffer(Player player) {
        SentIndex sent = lastSentIndex.get(player.getUniqueId());
        if (sent == null) {
            return true;
        }
        return sent.fingerprint != indexFingerprint(permittedModels(player)) || lacksWornModel(player);
    }

    /** True when somebody on the player's server wears a model that was not in the last index, or is another one now. That others are not worn any more does not matter. */
    private boolean lacksWornModel(Player player) {
        SentIndex sent = lastSentIndex.get(player.getUniqueId());
        if (sent == null) {
            return true;
        }
        for (String modelId : modelsInUseOnSameServer(player)) {
            ModelIndex.ServerModelEntry model = modelIndex.serverModelById().get(modelId);
            if (model != null && !ModelIndex.cacheName(model.hash1(), model.hash2()).equals(sent.files.get(modelId))) {
                return true;
            }
        }
        return false;
    }

    /** Hash of these models and the folder covers. */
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
        return sendHello(player, null);
    }

    /** @param unanswered the sync that this one replaces because the client did not answer; an answer to it still counts */
    private boolean sendHello(Player player, SyncSession unanswered) {
        SyncSession session = new SyncSession(player, currentGeneration(player.getUniqueId()), unanswered);
        if (unanswered == null) {
            syncSessions.put(player.getUniqueId(), session);
        } else {
            synchronized (unanswered) { // its request may be read at this moment, see takeRequest
                if (unanswered.step >= 3 || !syncSessions.replace(player.getUniqueId(), unanswered, session)) {
                    return false;
                }
            }
        }
        session.step = 1;
        int garbageLen = 16 + session.random.nextInt(48);
        byte[] garbage = YsmWire.randomBytes(session.random, garbageLen);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        YsmWire.writeGarbageHeader(payload, garbageLen, garbage);
        payload.write(0x01);
        try {
            YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(payload.toByteArray(), YsmCrypt.publicKey, true);
            session.key1 = result.nextKey();
            sendSync(session, result.data());
            if (unanswered == null) {
                logger.info("[OpenYSM] Started model sync for {} with {} models", player.getUsername(), modelIndex.serverModels().size());
            }
            return true;
        } catch (Exception e) {
            logger.warn("[OpenYSM] Failed to start model sync for {}: {}", player.getUsername(), e.getMessage());
            syncSessions.remove(player.getUniqueId(), session);
            return false;
        }
    }

    private void handleModelSync(Player player, byte[] encrypted) {
        SyncSession current = syncSessions.get(player.getUniqueId());
        if (current == null || encrypted.length == 0) {
            return;
        }
        SyncSession session = current;
        byte[] decrypted;
        try {
            decrypted = session.read(encrypted);
            while (decrypted == null && session.unanswered != null) {
                session = session.unanswered;
                if (session.step == 2) { // a request that took long: the client does not know of the hellos after the list it is for
                    decrypted = session.read(encrypted);
                }
            }
            if (decrypted == null && current.newer != null) { // the request and the hello crossed, and now the client goes on with the hello
                session = current.newer;
                decrypted = session.read(encrypted);
            }
        } catch (Exception e) {
            if (++current.unreadable >= MAX_UNREADABLE_PACKETS && syncSessions.remove(player.getUniqueId(), current)) {
                logger.warn("[OpenYSM] Model sync with {} stopped: {} packets that cannot be read", player.getUsername(), current.unreadable);
            }
            return;
        }
        if (decrypted == null) {
            return; // whole, but for no sync that is known here: a released client also answers what it only takes for a hello
        }
        if (session != current) {
            if (!syncSessions.replace(player.getUniqueId(), current, session)) {
                return;
            }
            if (session != current.newer) {
                session.newer = current; // the client may have its hello by now
            }
        }
        session.generation = current.generation;
        session.touch();
        try {
            if (session.step == 1) {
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
                int[] offset = {0};
                YsmWire.skipGarbageHeader(decrypted, offset);
                if (offset[0] >= decrypted.length || decrypted[offset[0]++] != 0x04) {
                    return;
                }
                int count = YsmWire.readVarInt(decrypted, offset);
                if (count < 0 || count > session.indexedFiles.size()) {
                    warnLimited(player, "asked for " + count + " models with " + session.indexedFiles.size() + " in its index; ignored");
                    return;
                }
                List<String> requested = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    long hash1 = YsmWire.readVarLong(decrypted, offset);
                    long hash2 = YsmWire.readVarLong(decrypted, offset);
                    requested.add(String.format("%016x%016x", hash1, hash2));
                }
                if (!takeRequest(player.getUniqueId(), session)) {
                    return;
                }
                sendRequestedModelChunks(player, session, orderRequestedModels(player, session, requested));
            }
        } catch (Exception e) {
            warnLimited(player, "has a model sync error: " + e);
        }
    }

    /** From here on nothing takes the place of this sync. A hello that did so while its request was being read is remembered. */
    private boolean takeRequest(UUID id, SyncSession session) {
        synchronized (session) {
            for (SyncSession now; (now = syncSessions.get(id)) != session; ) {
                if (now == null || !now.follows(session)) {
                    return false;
                }
                if (syncSessions.replace(id, now, session)) {
                    session.newer = now;
                }
            }
            session.step = 3;
            return true;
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

        List<ModelIndex.ServerModelEntry> permitted = permittedModels(player); // one look: a reload may end at any moment
        long fingerprint = indexFingerprint(permitted);
        List<ModelIndex.ServerModelEntry> allowed = allowedModels(player, permitted);
        lastSentIndex.compute(player.getUniqueId(), (id, before) -> new SentIndex(fingerprint, allowed, before));
        Set<String> indexedFiles = new java.util.HashSet<>();
        for (ModelIndex.ServerModelEntry model : allowed) {
            indexedFiles.add(String.format("%016x%016x", model.hash1(), model.hash2()));
        }
        session.indexedFiles = indexedFiles;
        YsmWire.writeVarInt(payload, allowed.size());
        for (ModelIndex.ServerModelEntry model : allowed) {
            YsmWire.writeVarLong(payload, model.hash1());
            YsmWire.writeVarLong(payload, model.hash2());
            YsmWire.writeUtf(payload, model.modelId());
            YsmWire.writeVarInt(payload, 0); // auth flag cleared; index already permission-filtered
            YsmWire.writeVarInt(payload, model.customSkin() ? 1 : 0);
            YsmWire.writeVarInt(payload, 32);
        }

        List<ModelIndex.PackEntry> packs = modelIndex.modelPacks().stream().filter(pack -> pack.isFor(allowed)).toList();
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
        List<byte[]> sums = java.util.Arrays.asList(allowed.stream().map(modelIndex::contentSum).toArray(byte[][]::new));
        if (!ContentSums.append(payload, sums) && !sumsLeftOutReported.getAndSet(true)) {
            logger.info("[OpenYSM] The model list with all icons is {} KB; the sums of the models do not fit into the packet and are left out", payload.size() / 1024);
        }

        YsmCrypt.EncryptedPacket result = YsmCrypt.encrypt(payload.toByteArray(), session.clientNextKey, false);
        sendSync(session, result.data());
        logger.info("[OpenYSM] Sent {}/{} models to {}", allowed.size(), modelIndex.serverModels().size(), player.getUsername());
    }

    /**
     * The models this client asked for, limited to the index it was sent (a client cannot fetch a model it was not
     * offered by guessing its hash) and without repeats, ordered so that what the player will see first arrives
     * first: its own model, then models worn on its backend, then the rest in the client's order.
     */
    private List<String> orderRequestedModels(Player player, SyncSession session, List<String> requested) {
        Set<String> wanted = new java.util.LinkedHashSet<>();
        int dropped = 0;
        for (String fileName : requested) {
            if (session.indexedFiles.contains(fileName)) {
                wanted.add(fileName);
            } else {
                dropped++;
            }
        }
        if (dropped > 0) {
            logger.warn("[OpenYSM] Dropped {} model requests from {} that were not in its index", dropped, player.getUsername());
        }
        List<String> ordered = new ArrayList<>(wanted.size());
        // On a first join the proxy has not recorded what the player wears yet: use the saved model, else the default one.
        ModelState own = playerModels.get(player.getUniqueId());
        PersistedState saved = persistedStates.get(player.getUniqueId());
        String ownModel = own != null && own.modelId != null ? own.modelId
                : saved != null && saved.modelId != null ? saved.modelId : defaultModelId;
        if (!modelIndex.serverModelById().containsKey(ownModel)) {
            ownModel = defaultModelId; // a saved model that was removed from the server: the player will wear the default
        }
        addWornModel(ownModel, wanted, ordered);
        for (String modelId : modelsInUseOnSameServer(player)) {
            addWornModel(modelId, wanted, ordered);
        }
        int worn = ordered.size();
        ordered.addAll(wanted);
        if (worn > 0) {
            logger.info("[OpenYSM] Sending {} worn models first to {} ({} requested)", worn, player.getUsername(), ordered.size());
        }
        return ordered;
    }

    private void addWornModel(String modelId, Set<String> wanted, List<String> ordered) {
        if (modelId == null) {
            return;
        }
        ModelIndex.ServerModelEntry entry = modelIndex.serverModelById().get(modelId);
        if (entry == null) {
            return;
        }
        String fileName = String.format("%016x%016x", entry.hash1(), entry.hash2());
        if (wanted.remove(fileName)) {
            ordered.add(fileName);
        }
    }

    private void sendRequestedModelChunks(Player player, SyncSession session, List<String> requested) {
        ModelTransfers.Line line = lineOf(session);
        // Without a channel only the speed limit keeps chunks from piling up in the proxy's memory.
        double bytesPerSecond = session.channel == null ? Math.min(BLIND_BYTES_PER_SECOND, modelSyncPlayerBytesPerSecond) : modelSyncPlayerBytesPerSecond;
        session.download = transfers.start(player.getUsername(), requested, line,
                (hash1, hash2, fileSize, offset, piece) -> pieceOf(session, hash1, hash2, fileSize, offset, piece), bytesPerSecond, complete -> {
                    // only drop the session if it is still ours (a newer sync may have replaced it)
                    SyncSession newer = complete ? session.newer : null;
                    if (newer != null) {
                        newer.generation = session.generation;
                        newer.touch();
                        newer.leftOver = !session.filesEnded; // else the client gave up its files before they came, and has to ask again
                    }
                    if (!(newer == null ? syncSessions.remove(player.getUniqueId(), session) : syncSessions.replace(player.getUniqueId(), session, newer)) || !complete) {
                        return;
                    }
                    if (generationMatches(player, session.generation)) {
                        syncedGeneration.put(player.getUniqueId(), session.generation);
                        lateNamesRunOut(player.getUniqueId(), session.generation);
                    }
                    // A player who joins after others downloads the models but never receives a fresh set-model
                    // packet for the players already online once it can actually render them, so it would see
                    // them as the default model. Announce again once the download is done.
                    requestAnnounce(player, 2000L, false);
                    scheduleSettingsOfNewModels(player, session.generation);
                    if (indexWouldDiffer(player)) {
                        // The list changed, or the player changed server, while the client looked for its models or loaded them. Looking
                        // alone can take longer than the queue waits with a reload.
                        scheduleModelSync(player, lastSentIndex.containsKey(player.getUniqueId()) ? ResyncQueue.Reason.RELOAD : ResyncQueue.Reason.NEXT_SERVER, 1_000L);
                    }
                });
    }

    /**
     * A private model may come long after its owner was announced. The client puts it on without the settings, which it has run on the
     * default model by then, so they are sent again.
     */
    private void scheduleSettingsOfNewModels(Player viewer, long generation) {
        SentIndex sent = lastSentIndex.get(viewer.getUniqueId());
        Set<String> added = sent == null ? Set.of() : sent.takeNew();
        if (added.isEmpty()) {
            return;
        }
        proxy.getScheduler().buildTask(this, () -> {
            if (!generationMatches(viewer, generation)) {
                return;
            }
            for (Player source : viewer.getCurrentServer().map(conn -> conn.getServer().getPlayersConnected()).orElse(List.of())) {
                ModelState worn = playerModels.get(source.getUniqueId());
                if (worn != null && worn.modelId != null && added.contains(worn.modelId)) {
                    scheduleSettings(viewer, source, SETTINGS_DELAYS_AFTER_SYNC_MILLIS);
                }
            }
        }).delay(Duration.ofMillis(2_100L)).schedule(); // after the announce
    }

    private static byte[] pieceOf(SyncSession session, long hash1, long hash2, int fileSize, int offset, byte[] piece) throws Exception {
        int garbageLen = 16 + session.random.nextInt(48);
        ByteArrayOutputStream payload = new ByteArrayOutputStream(piece.length + 128);
        YsmWire.writeGarbageHeader(payload, garbageLen, YsmWire.randomBytes(session.random, garbageLen));
        YsmWire.writeVarInt(payload, 5);
        YsmWire.writeVarLong(payload, hash1);
        YsmWire.writeVarLong(payload, hash2);
        YsmWire.writeVarInt(payload, fileSize);
        YsmWire.writeVarInt(payload, offset);
        YsmWire.writeVarInt(payload, piece.length);
        payload.writeBytes(piece);
        return syncPacket(YsmCrypt.encrypt(payload.toByteArray(), session.key1, false).data());
    }

    private static byte[] syncPacket(byte[] encrypted) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream(encrypted.length + 1);
        inner.write(BridgeProtocol.S2C_MODEL_SYNC);
        inner.writeBytes(encrypted);
        return YsmWire.wrap(inner.toByteArray());
    }

    /**
     * Where the packets of a sync go out. They are written on the network thread of the player's connection, together with the look
     * whether the player is on a server: Velocity takes the server away on that thread before it tells the client to change over. So a
     * packet has either gone out while the client could read it, and then arrives, or it is known to be left.
     */
    private ModelTransfers.Line lineOf(SyncSession session) {
        Player player = session.player;
        return (packets, result) -> {
            io.netty.channel.Channel channel = session.channel;
            Runnable write = () -> {
                int sent = 0;
                ModelTransfers.LineState state = lineState(session);
                while (state == ModelTransfers.LineState.READY && sent < packets.size()) {
                    player.sendPluginMessage(ysmChannel, packets.get(sent++));
                    state = lineState(session);
                }
                session.touch();
                result.done(sent, state);
            };
            if (channel == null) {
                write.run();
                return;
            }
            try {
                channel.eventLoop().execute(write);
            } catch (java.util.concurrent.RejectedExecutionException e) {
                result.done(0, ModelTransfers.LineState.GONE);
            }
        };
    }

    private ModelTransfers.LineState lineState(SyncSession session) {
        if (!session.player.isActive() || syncSessions.get(session.player.getUniqueId()) != session) {
            return ModelTransfers.LineState.GONE;
        }
        if (!isPlayerOnManagedBackend(session.player)) {
            return ModelTransfers.LineState.AWAY;
        }
        // Chunks go out only as fast as the client really takes them. With ~100 models per first join everything
        // else ended in Netty's direct memory: -XX:MaxDirectMemorySize ran out and the proxy kicked every player.
        return session.channel == null || session.channel.isWritable() ? ModelTransfers.LineState.READY : ModelTransfers.LineState.FULL;
    }

    /** A hello or an index: once the player is on a server and the line is free. */
    private void sendSync(SyncSession session, byte[] encrypted) {
        sendWhenPossible(session, List.of(syncPacket(encrypted)));
    }

    private void sendWhenPossible(SyncSession session, List<byte[]> packets) {
        lineOf(session).send(packets, (sent, state) -> {
            if (sent < packets.size() && state != ModelTransfers.LineState.GONE && !scheduler.isShutdown()) {
                scheduler.schedule(() -> sendWhenPossible(session, packets.subList(sent, packets.size())), 50L, java.util.concurrent.TimeUnit.MILLISECONDS);
            }
        });
    }

    /**
     * Starts syncs again whose client does not answer. What a client sends while it is between two servers gets lost, and a released
     * client takes a hello only when it waits for nothing else, so without this it would never get another list or model.
     */
    private void watchSyncs() {
        for (Map.Entry<UUID, SyncSession> entry : syncSessions.entrySet()) {
            try {
                watchSync(entry.getKey(), entry.getValue());
            } catch (RuntimeException e) {
                logger.warn("[OpenYSM] Model sync error for {}: {}", entry.getValue().player.getUsername(), e.toString());
            }
        }
    }

    private void watchSync(UUID id, SyncSession session) {
        if (session.step >= 3 || !readyClients.contains(id)) {
            return;
        }
        if (!isPlayerOnManagedBackend(session.player)) {
            session.touch();
            return;
        }
        long patience = session.step == 2 ? requestAnswerMillis : helloAnswerMillis * Math.min(6, 1 + session.attempt / 2) + session.extraPatienceMillis;
        if (System.currentTimeMillis() - session.lastActivityMillis < patience) {
            return;
        }
        if (session.leftOver && session.step == 1) { // the client did not take that hello, and it has its list
            syncSessions.remove(id, session);
            return;
        }
        if (session.attempt >= MAX_SYNC_ATTEMPTS) {
            if (syncSessions.remove(id, session)) {
                lastSentIndex.remove(id);
                logger.warn("[OpenYSM] {} did not answer {} model sync attempts", session.player.getUsername(), session.attempt);
            }
            return;
        }
        if (!sendHello(session.player, session) || session.step == 2) {
            return;
        }
        SyncSession next = syncSessions.get(id);
        SyncSession lost = session.unanswered;
        while (lost != null && lost.step != 2) {
            lost = lost.unanswered;
        }
        // not while the client may still be looking for its models: it would take the empty files for the answer to its request
        if (next != null && lost != null && session.unanswered != lost && !lost.filesEnded
                && System.currentTimeMillis() - lost.lastActivityMillis >= requestAnswerMillis) {
            lost.filesEnded = true;
            endLostRequest(next, lost);
        }
    }

    /**
     * The client got a list and at least two hellos after it, and answered nothing: what it asked for got lost, and a released client waits for
     * those files for good. A file of no bytes ends the wait for each of them; with the next hello the client asks for them again.
     */
    private void endLostRequest(SyncSession next, SyncSession lost) {
        List<byte[]> packets = new ArrayList<>();
        try {
            for (String name : lost.indexedFiles) {
                packets.add(pieceOf(lost, Long.parseUnsignedLong(name.substring(0, 16), 16), Long.parseUnsignedLong(name.substring(16), 16), 0, 0, new byte[0]));
            }
        } catch (Exception e) {
            logger.warn("[OpenYSM] Model sync error for {}: {}", next.player.getUsername(), e.toString());
            return;
        }
        // the client takes about 60 ms for each of them, and is back at the start each time the last one is through
        next.extraPatienceMillis = packets.size() * 70L;
        sendWhenPossible(next, packets);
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
        UUID id = sender.getUniqueId();
        boolean startModel = isStartModel(id, modelId, textureId);
        if (savedBeforeForce.containsKey(id)) {
            answerModelSwitch(sender, 0);
            return;
        }
        if (startModel || !mayWear(sender, modelId, textureId)) {
            answerModelSwitch(sender, ModelSwitchPacer.REFUSED);
            return;
        }
        ModelState current = playerModels.get(id);
        if (current != null && modelId.equals(current.modelId) && textureId.equals(current.textureId)) {
            // The client states its current model again after every model sync (the handshake after a backend
            // switch, a resync, a reload). Nothing changed: it must not end the action the player is playing,
            // be written to disk or be broadcast.
            answerModelSwitch(sender, 0);
            return;
        }
        PersistedState stored = persistedStates.get(id);
        if (current != null && modelId.equals(current.modelId) && stored != null && stored.modelId != null && !stored.modelId.equals(modelId)) {
            // This model was only put on the player until their own can be used again, so it is no choice. A client that has not loaded
            // the model does not know its textures and may name another one.
            answerModelSwitch(sender, ModelSwitchPacer.REFUSED);
            return;
        }
        EndedForce ended = endedForces.get(id);
        if (ended != null && ended.modelIds().contains(modelId) && ended.counts()) {
            // At the end of each model sync a client names the model it wears. When that was still the forced one, the packet comes
            // after the end of the match and is no choice. It may name another texture, so only the model counts. Another model that
            // the player picked before that changes nothing: the packet may be on its way already.
            answerModelSwitch(sender, ModelSwitchPacer.REFUSED);
            return;
        }
        playerModels.put(id, new ModelState(modelId, textureId));
        PersistedState persisted = persistedStates.computeIfAbsent(id, key -> new PersistedState());
        persisted.modelId = modelId;
        persisted.textureId = textureId;
        persisted.clientLocal = !isOnServer(modelId);
        savePersisted();
        // a different model (or skin) ends whatever action was playing; this is one of the places that clears it on purpose
        playerActions.remove(id);
        answerModelSwitch(sender, ModelSwitchPacer.CHANGED);
    }

    /**
     * Every client starts a connection with the model "default" and names its current model once when its model sync ends. With
     * few models, all of them cached, that is about when the announce tells it what the player wears. When the client is
     * first, the model it names was not chosen by the player and must not replace the stored one.
     */
    private boolean isStartModel(UUID id, String modelId, String textureId) {
        long generation = currentGeneration(id);
        if (Long.valueOf(generation).equals(choosingGeneration.put(id, generation))) {
            return false;
        }
        PersistedState state = persistedStates.get(id);
        boolean stored = state != null && state.modelId != null && state.textureId != null;
        String wornModel = stored ? state.modelId : defaultModelId;
        return wornModel != null && !wornModel.isBlank()
                && !(modelId.equals(wornModel) && textureId.equals(stored ? state.textureId : defaultTextureId));
    }

    /** From the end of the first model sync here and the first announce on, whichever is later. Each of them sets its mark first, so one sees both. */
    private void lateNamesRunOut(UUID id, long gen) {
        if (Long.valueOf(gen).equals(syncedGeneration.get(id)) && Long.valueOf(gen).equals(announcedGeneration.get(id))) {
            endedForces.computeIfPresent(id, (key, ended) -> ended.generation() != gen || ended.until() != Long.MAX_VALUE
                    ? ended : new EndedForce(ended.modelIds(), gen, System.currentTimeMillis() + LATE_NAME_MILLIS));
        }
    }

    /** Tells the clients about a model switch, now or, when the player switches too quickly, once for all switches until then. */
    private void answerModelSwitch(Player sender, int reason) {
        UUID id = sender.getUniqueId();
        ModelSwitchPacer pacer = modelSwitches.computeIfAbsent(id, key -> new ModelSwitchPacer());
        long delayMillis = pacer.request(reason);
        if (delayMillis == 0L) {
            sendModelSwitch(sender, pacer.take());
        } else if (delayMillis > 0L) {
            proxy.getScheduler().buildTask(this, () -> inOrder(sender, true, () -> {
                int reasons = pacer.take();
                if (modelSwitches.get(id) == pacer && isPlayerOnManagedBackend(sender)) {
                    sendModelSwitch(sender, reasons);
                }
            })).delay(Duration.ofMillis(delayMillis)).schedule();
        }
    }

    private void sendModelSwitch(Player sender, int reasons) {
        UUID id = sender.getUniqueId();
        ModelState state = playerModels.get(id);
        if (savedBeforeForce.containsKey(id)) {
            if (state != null && state.modelId != null) {
                applyForcedAppearance(sender, state.modelId, state.textureId);
            }
            return;
        }
        boolean changed = (reasons & ModelSwitchPacer.CHANGED) != 0;
        if (state == null || !changed && (reasons & ModelSwitchPacer.REFUSED) != 0) {
            replayPersistedState(sender);
            return;
        }
        Entity entity = entityIds.get(id);
        if (entity != null && !changed) {
            // Only the sender's own copy is refreshed (the action stays), which also makes the client load
            // its model now that its cache index is ready.
            sendAbout(entity, sender, YsmWire.wrap(buildSetModelFor(entity.id, state, id)));
        }
        if (!changed) {
            return;
        }
        if (entity != null) {
            broadcastAbout(entity, null, YsmWire.wrap(buildSetModelPacket(entity.id, state.modelId, state.textureId, "")));
        }
        offerPrivateModel(sender);
    }

    /**
     * If the player wears a private (auth) model, the others on this server may not have it: their list was filtered by their own
     * permissions. Offer it to them, so that everybody sees it.
     */
    private void offerPrivateModel(Player owner) {
        ModelState state = playerModels.get(owner.getUniqueId());
        ModelIndex.ServerModelEntry entry = state == null || state.modelId == null ? null : modelIndex.serverModelById().get(state.modelId);
        if (entry != null && entry.auth()) {
            ensureModelVisibleToOthers(owner);
        }
    }

    /**
     * Make the model that {@code owner} wears downloadable+visible to every other player on the same backend
     * server: trigger an incremental model sync for them (cached models are not re-downloaded),
     * then re-broadcast the owner's set-model packet once they have had time to fetch it.
     */
    private void ensureModelVisibleToOthers(Player owner) {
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
            inOrder(owner, true, () -> repeatModelForOthers(owner));
        }).delay(Duration.ofMillis(delayMillis)).schedule();
    }

    private void repeatModelForOthers(Player owner) {
        ModelState current = playerModels.get(owner.getUniqueId());
        Entity entity = entityIds.get(owner.getUniqueId());
        if (current == null || entity == null) { // whatever the owner wears by now
            return;
        }
        broadcastAbout(entity, owner.getUniqueId(), YsmWire.wrap(buildSetModelFor(entity.id, current, owner.getUniqueId())));
    }

    private void relayPlayAnimation(Player sender, byte[] inner) {
        // Index-based play (packet 7): the client sends an animation category + index into that
        // category. Resolve it to an animation name using the per-model catalog, then broadcast the
        // animation-state packet so the player and everyone on the server sees the emote/action.
        int[] offset = {1};
        int animationIndex = YsmWire.readVarInt(inner, offset);
        String category = YsmWire.readUtf(inner, offset);
        if (animationIndex < 0) {
            // Negative index means "stop the current animation" (also what the client sends when the
            // player walks away from an action while the roulette is unlocked, or when it ends).
            playerActions.remove(sender.getUniqueId());
            relay(sender, entityId -> buildPlayerAnimationState(entityId, ""));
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
        relay(sender, entityId -> buildPlayerAnimationState(entityId, animationKey));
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
        relay(sender, entityId -> buildPlayerAnimationState(entityId, animationKey));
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
        Entity entity = entityIds.get(sender.getUniqueId());
        if (entity != null) {
            relaySetting(sender, entity, ClientBudget.settingOf(expression), YsmWire.wrap(buildExecuteMolangPacket(entity.id, expression)), false);
        }
        if (savedBeforeForce.containsKey(sender.getUniqueId())) {
            return; // a setting of the forced model, not of the player's own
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
        Entity entity = entityIds.get(sender.getUniqueId());
        if (!savedBeforeForce.containsKey(sender.getUniqueId())) { // else they are settings of the forced model
            PersistedState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedState());
            persisted.modelHashId = modelHashId;
            for (int i = 0; i < keys.size(); i++) {
                persisted.putMolangVar(keys.get(i), values.get(i));
            }
            savePersisted();
        }
        if (entity == null) {
            return; // the settings are stored; there is nobody to address the broadcast to yet
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_PLAYER_STATE);
        YsmWire.writeVarInt(out, entity.id);
        YsmWire.writeShort(out, 4096);
        YsmWire.writeInt(out, modelHashId);
        YsmWire.writeVarInt(out, keys.size());
        for (int i = 0; i < keys.size(); i++) {
            YsmWire.writeUtf(out, keys.get(i));
            YsmWire.writeFloat(out, values.get(i));
        }
        relaySetting(sender, entity, modelHashId + " " + keys, YsmWire.wrap(out.toByteArray()), true);
    }

    private void relayAnimationExpression(Player sender, byte[] inner) {
        Entity entity = entityIds.get(sender.getUniqueId());
        // One count byte and that many floats. The clients make room for as many numbers as the count says, so a wrong one
        // (a negative one ends their connection) must not reach them.
        if (entity == null || inner.length < 2 || inner[1] < 0 || inner[1] > MAX_SYNC_ARGUMENTS || inner.length != 2 + inner[1] * 4) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(BridgeProtocol.S2C_ANIMATION_EXPRESSION);
        YsmWire.writeVarInt(out, entity.id);
        out.writeBytes(Arrays.copyOfRange(inner, 1, inner.length));
        byte[] payload = YsmWire.wrap(out.toByteArray());
        relay(sender, entity, payload, budgetOf(sender).allowsSyncRelay(payload.length, receivers(sender)));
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
        relay(sender, entityId -> buildJoinAnimationFollowPacket(entityId, following));
    }

    private void ensureFollowerMuteState(Player sender) {
        if (mutedFollowers.contains(sender.getUniqueId())) {
            relay(sender, entityId -> buildJoinAnimationFollowPacket(entityId, true));
        }
    }

    private void resyncPlayer(Player player) {
        if (!isPlayerOnManagedBackend(player)) {
            return;
        }
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long last = lastClientResync.get(id);
        if (last != null && now - last < 5_000L) {
            return; // a client stuck in a resync loop must not turn into a sync storm
        }
        lastClientResync.put(id, now);
        syncSessions.remove(id);
        settingsGeneration.remove(id); // the client loads its models again
        syncedGeneration.remove(id);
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
            inOrder(source, true, () -> sendFullStateTo(target, source));
        }
    }

    /**
     * Send {@code source}'s persistent YSM appearance (model + texture + molang feedback vars) to a
     * single {@code target}. Used when a viewer gets the source in view / replays everyone's models.
     *
     * <p>Carries the model size/shape molang VARS (modelHashId + molangVars). The scripts of the model
     * settings ({@code state.expressions}) go out separately, see {@link #scheduleSettings}.</p>
     *
     * <p>If the source is in the middle of an action that keeps playing (a looping emote or pose), the
     * packet carries it, so a viewer who arrives later, or who just got the source back in view after a
     * teleport, sees what the source is doing instead of a standing pose. It never carries a "clear the
     * action" marker.</p>
     */
    private void sendFullStateTo(Player target, Player source) {
        UUID sourceId = source.getUniqueId();
        ModelState model = playerModels.get(sourceId);
        Entity entity = entityIds.get(sourceId);
        if (model == null && entity != null && skinOnly.contains(sourceId)) {
            sendAbout(entity, target, YsmWire.wrap(buildNpcModelClearPacket(entity.id)));
            return;
        }
        if (model == null || entity == null || model.modelId == null || model.textureId == null) {
            return;
        }
        sendAbout(entity, target, YsmWire.wrap(buildSetModelFor(entity.id, model, sourceId)));
        PersistedState state = persistedStates.get(sourceId);
        if (state == null) {
            return;
        }
        byte[] molang = buildMolangStatePacket(entity.id, state);
        if (molang != null) {
            sendAbout(entity, target, YsmWire.wrap(molang));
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
        Entity entity = entityIds.get(id);
        if (model == null || entity == null || model.modelId == null || model.textureId == null) {
            return;
        }
        playerActions.remove(id);
        sendAbout(entity, player, YsmWire.wrap(buildSetModelPacket(entity.id, model.modelId, model.textureId, "")));
        PersistedState state = persistedStates.get(id);
        if (state == null) {
            return;
        }
        byte[] molang = buildMolangStatePacket(entity.id, state);
        if (molang != null) {
            sendAbout(entity, player, YsmWire.wrap(molang));
        }
    }

    /** @param forGood also when the player comes back; false while their own model cannot be used for now */
    private void applyDefaultModel(Player player, boolean forGood) {
        if (savedBeforeForce.containsKey(player.getUniqueId())) {
            return;
        }
        if (defaultModelId == null || defaultModelId.isBlank() || !canUseModel(player, defaultModelId)) {
            return;
        }
        ModelState worn = playerModels.get(player.getUniqueId());
        if (!forGood && worn != null && defaultModelId.equals(worn.modelId) && defaultTextureId.equals(worn.textureId)) {
            return; // since the last time; telling everybody again would end what the player is playing
        }
        playerModels.put(player.getUniqueId(), new ModelState(defaultModelId, defaultTextureId));
        playerActions.remove(player.getUniqueId());
        Entity entity = entityIds.get(player.getUniqueId());
        if (entity != null) {
            broadcastAbout(entity, null, YsmWire.wrap(buildSetModelPacket(entity.id, defaultModelId, defaultTextureId, "")));
        }
        if (forGood) {
            PersistedState state = persistedStates.computeIfAbsent(player.getUniqueId(), id -> new PersistedState());
            state.modelId = defaultModelId;
            state.textureId = defaultTextureId;
            state.clientLocal = false;
            savePersisted();
        }
    }

    /** A FORCE that came before the player was on that server. */
    private record PendingForce(String server, ModelState model) {
    }

    private void applyPendingForce(Player player) {
        PendingForce pending = pendingForce.remove(player.getUniqueId());
        if (pending != null) {
            forceModel(player, pending.server(), pending.model().modelId, pending.model().textureId);
        }
    }

    /** Only in the player's lane, like everything that changes or sends a forced model. */
    private void forceModel(Player player, String server, String modelId, String textureId) {
        UUID id = player.getUniqueId();
        synchronized (connectionLock) { // the player may be changing the server or leaving right now
            if (!isOn(id, server)) {
                return;
            }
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
                        snapTex == null ? defaultTextureId : snapTex));
            }
        }
        applyForcedAppearance(player, modelId, textureId);
    }

    private void applyForcedAppearance(Player player, String modelId, String textureId) {
        UUID id = player.getUniqueId();
        Entity entity = entityIds.get(id);
        ModelState previous;
        synchronized (connectionLock) {
            if (!savedBeforeForce.containsKey(id)) {
                return; // just left the server
            }
            previous = playerModels.put(id, new ModelState(modelId, textureId));
        }
        if (entity == null) {
            return;
        }
        // announce re-applies a standing forced overlay on every connection; only an actual change of
        // model ends the action the player is playing (for the clients too: a re-apply carries the action on)
        if (previous == null || !modelId.equals(previous.modelId)) {
            playerActions.remove(id);
            broadcastAbout(entity, null, YsmWire.wrap(buildSetModelPacket(entity.id, modelId, textureId, "")));
        } else {
            broadcastAbout(entity, null, YsmWire.wrap(buildSetModelFor(entity.id, new ModelState(modelId, textureId), id)));
        }
        if (modelIndex != null) {
            offerPrivateModel(player);
        }
    }

    private void clearForcedModel(Player player, String server) {
        UUID uuid = player.getUniqueId();
        Entity entity = entityIds.get(uuid);
        boolean ready = readyClients.contains(uuid);
        ModelState saved;
        ModelState forced;
        synchronized (connectionLock) {
            if (!isOn(uuid, server)) {
                return;
            }
            pendingForce.remove(uuid);
            saved = savedBeforeForce.remove(uuid);
            forced = playerModels.get(uuid);
            if (saved != null && forced != null && forced.modelId != null) {
                endedForces.merge(uuid, new EndedForce(Set.of(forced.modelId), currentGeneration(uuid), System.currentTimeMillis() + LATE_NAME_MILLIS), EndedForce::and);
            }
            if (saved != null && !ready) {
                skinOnly.add(uuid);
                playerModels.remove(uuid);
                playerActions.remove(uuid);
            } else if (saved != null && saved.modelId != null) {
                playerModels.put(uuid, new ModelState(saved.modelId, saved.textureId));
                playerActions.remove(uuid);
            }
        }
        if (!ready) {
            // The player's game has no YSM (or has not answered yet; then the announce brings the own model).
            // The others have to see the skin again, not the default model, and nothing is stored.
            if (saved != null && entity != null) {
                broadcastAbout(entity, null, YsmWire.wrap(buildNpcModelClearPacket(entity.id)));
            }
            return;
        }
        if (saved == null || saved.modelId == null) {
            replayPersistedState(player);
            return;
        }
        if (entity != null) {
            broadcastAbout(entity, null, YsmWire.wrap(buildSetModelPacket(entity.id, saved.modelId, saved.textureId, "")));
            // every client starts the player's own model anew, without the settings
            for (Player viewer : entity.server.getPlayersConnected()) {
                scheduleSettings(viewer, player, SETTINGS_DELAYS_MILLIS);
            }
            offerPrivateModel(player);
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

    /** Sends a packet that names this entity to the viewer, if the viewer is on its server. */
    private void sendAbout(Entity entity, Player viewer, byte[] payload) {
        if (viewer.getCurrentServer().filter(conn -> serverKey(conn.getServer()).equals(serverKey(entity.server))).isPresent()) {
            sendYsm(viewer, payload);
        }
    }

    /** @param except this player does not get it; null: everybody on the entity's server does */
    private void broadcastAbout(Entity entity, UUID except, byte[] payload) {
        for (Player target : entity.server.getPlayersConnected()) {
            if (!target.getUniqueId().equals(except)) {
                sendAbout(entity, target, payload);
            }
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
    private List<ModelIndex.ServerModelEntry> allowedModels(Player player, List<ModelIndex.ServerModelEntry> permitted) {
        java.util.LinkedHashMap<String, ModelIndex.ServerModelEntry> out = new java.util.LinkedHashMap<>();
        for (ModelIndex.ServerModelEntry model : permitted) {
            out.put(model.modelId(), model);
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

    /** The models that the player may wear. */
    private List<ModelIndex.ServerModelEntry> permittedModels(Player player) {
        return modelIndex.serverModels().stream().filter(model -> canUseModel(player, model.modelId())).toList();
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

    /** The names come from a client: they must be of a sensible length (an id the proxy itself lists may be longer) and the model allowed. */
    /** True as well while the list is empty (it is not read yet, or the folders cannot be read), and for the model that is part of the mod. */
    private boolean isOnServer(String modelId) {
        return modelIndex.listed().has(modelId);
    }

    private boolean mayWear(Player player, String modelId, String textureId) {
        return mayWear(modelIndex.listed(), player, modelId, textureId);
    }

    private boolean mayWear(ModelIndex.Listed listed, Player player, String modelId, String textureId) {
        boolean usableNames = textureId.length() <= ModelSwitchPacer.MAX_NAME_LENGTH
                && (modelId.length() <= ModelSwitchPacer.MAX_NAME_LENGTH || listed.byId().containsKey(modelId));
        return usableNames && canUseModel(listed, player, modelId);
    }

    private boolean canUseModel(Player player, String modelId) {
        return canUseModel(modelIndex.listed(), player, modelId);
    }

    private boolean canUseModel(ModelIndex.Listed listed, Player player, String modelId) {
        if (player.hasPermission("openysm.*")) {
            return true;
        }
        ModelIndex.ServerModelEntry model = listed.byId().get(modelId);
        if (model == null) {
            return allowLocalModels || player.hasPermission("openysm.localmodel");
        }
        if (!model.auth()) {
            return true;
        }
        return isPlayerAuthFolder(player, modelId)
                || authNodes(listed).allow(modelId, player::hasPermission, warning -> logger.warn("[OpenYSM] {}", warning));
    }

    private AuthNodes authNodes(ModelIndex.Listed listed) {
        AuthNodes nodes = authNodes;
        if (!nodes.isFor(listed)) {
            nodes = new AuthNodes(listed, listed.byId().values().stream().filter(ModelIndex.ServerModelEntry::auth)
                    .map(ModelIndex.ServerModelEntry::modelId).toList(), listed.missingPrivate(), listed.privateComplete(), unclearPermissions);
            authNodes = nodes;
        }
        return nodes;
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
                if (resync) { // not at the start, when they were just read
                    for (String line : reloadConfig()) {
                        logger.info("[OpenYSM] {}", line);
                        tell(requester, line);
                    }
                }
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
                sayWhatDoesNothing(requester);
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

    private ClientBudget budgetOf(Player player) {
        return budgets.computeIfAbsent(player.getUniqueId(), id -> new ClientBudget());
    }

    /** For what a client caused; not for its settings, see {@link #relaySetting}. */
    /** @param packet makes the packet from the sender's entity id */
    private void relay(Player sender, IntFunction<byte[]> packet) {
        Entity entity = entityIds.get(sender.getUniqueId());
        if (entity != null) {
            byte[] payload = YsmWire.wrap(packet.apply(entity.id));
            relay(sender, entity, payload, budgetOf(sender).allowsRelay(payload.length, receivers(sender)));
        }
    }

    private void relay(Player sender, Entity entity, byte[] payload, boolean allowed) {
        if (allowed) {
            broadcastAbout(entity, null, payload);
        } else {
            warnLimited(sender, "is causing more YSM packets to others than a client does; dropping the excess");
        }
    }

    /** @param name a newer packet with the same name takes the place of one that still waits */
    private void relaySetting(Player sender, Entity entity, String name, byte[] payload, boolean includeSelf) {
        ClientBudget budget = budgetOf(sender);
        boolean later = budget.setting(name, payload, receivers(sender), includeSelf, relayAbout(entity, sender));
        if (!entity.isSame(entityIds.get(sender.getUniqueId()))) {
            budget.forgetWaiting(); // the player changed the server meanwhile, and what waits goes out with the entity of then
        } else if (later) {
            relayWaitingSettings(sender);
        }
    }

    private void relayWaitingSettings(Player sender) {
        ClientBudget budget = budgetOf(sender);
        proxy.getScheduler().buildTask(this, () -> inOrder(sender, true, () -> {
            Entity entity = entityIds.get(sender.getUniqueId());
            if (entity != null && budget.sendWaiting(relayAbout(entity, sender))) {
                relayWaitingSettings(sender);
            }
        })).delay(Duration.ofMillis(ClientBudget.LATER_MILLIS)).schedule();
    }

    private ClientBudget.Relay relayAbout(Entity entity, Player sender) {
        return (payload, toSelf) -> broadcastAbout(entity, toSelf ? null : sender.getUniqueId(), payload);
    }

    private static int receivers(Player sender) {
        return sender.getCurrentServer().map(conn -> conn.getServer().getPlayersConnected().size()).orElse(0);
    }

    /** At most one such warning per player every 30 seconds. */
    private void warnLimited(Player player, String what) {
        long now = System.currentTimeMillis();
        Long last = lastLimitWarning.get(player.getUniqueId());
        if (last == null || now - last > 30_000L) {
            lastLimitWarning.put(player.getUniqueId(), now);
            logger.warn("[OpenYSM] {} {}", player.getUsername(), what);
        }
    }

    // =====================================================================================
    // Helpers
    // =====================================================================================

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
        private final Player player;
        /** Null if Velocity's internals changed. */
        private final io.netty.channel.Channel channel;
        /** The connection to a server that this sync is for; the one after a switch takes it over. */
        private volatile long generation;
        private final Random random = new Random();
        private final byte[] clientKey = new byte[56];
        private volatile byte[] key1;
        private volatile byte[] clientNextKey;
        private volatile int step;
        /** Cache file names of the models in the index this session sent; the only ones it may request. */
        private volatile Set<String> indexedFiles = Set.of();
        private volatile long lastActivityMillis = System.currentTimeMillis();
        private volatile ModelTransfers.Download download;
        /** The sync before this one if its client did not answer. */
        private final SyncSession unanswered;
        /** The hello that this sync took the place back from, when its request came after all. */
        private volatile SyncSession newer;
        /** The sync that this one was to repeat is complete. Only an answer that is under way already still counts, and nothing waits for it. */
        private volatile boolean leftOver;
        private final int attempt;
        private volatile long extraPatienceMillis;
        /** Begun on the server before. */
        private volatile boolean carriedOver;
        /** See {@link #endLostRequest}. */
        private volatile boolean filesEnded;
        /** Only used in the player's {@link PacketLane}. */
        private int unreadable;

        private SyncSession(Player player, long generation, SyncSession unanswered) {
            this.player = player;
            this.channel = unanswered != null ? unanswered.channel : nettyChannel(player);
            this.generation = generation;
            this.unanswered = unanswered;
            this.attempt = unanswered == null ? 0 : unanswered.attempt + 1;
            new Random(114514).nextBytes(clientKey);
        }

        private void touch() {
            lastActivityMillis = System.currentTimeMillis();
        }

        /**
         * The packet in clear, or null if it is not what this sync waits for. The sum in a packet says nothing about the key: with
         * the wrong one the text is noise, which only its head tells.
         *
         * @throws Exception the packet is damaged
         */
        private byte[] read(byte[] encrypted) throws Exception {
            byte[] text = YsmCrypt.decrypt(encrypted, key1 == null ? YsmCrypt.publicKey : key1);
            int type = text.length < 2 ? 0 : 2 + (text[0] & 0x7F);
            return key1 != null && text.length > type && (text[0] & 0x80) != 0 && text[1] == 0
                    && (step == 1 && text[type] == 2 || step == 2 && text[type] == 4) ? text : null;
        }

        private boolean follows(SyncSession other) {
            SyncSession before = unanswered;
            while (before != null && before != other) {
                before = before.unanswered;
            }
            return before != null;
        }

        /** Started, not finished, and seen alive recently. A stuck session must not block later syncs forever. */
        private boolean isInFlight() {
            if (leftOver && step == 1) {
                return false;
            }
            ModelTransfers.Download running = download;
            if (running != null) {
                return !running.ended();
            }
            long patience = step == 2 && readyClients.contains(player.getUniqueId()) ? requestAnswerMillis : SYNC_SESSION_TIMEOUT_MILLIS;
            return step > 0 && System.currentTimeMillis() - lastActivityMillis < patience;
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

        private ModelState(String modelId, String textureId) {
            this.modelId = modelId;
            this.textureId = textureId;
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

    /** The index last sent to a player on this connection. */
    private static final class SentIndex {
        /** Of the models that the player may use and the folder covers. */
        private final long fingerprint;
        /** The names of the cache files by model id. */
        private final Map<String, String> files = new java.util.HashMap<>();
        /** Models that were not in the first index, until a sync with them has ended. */
        private final Set<String> added = new java.util.HashSet<>();

        private SentIndex(long fingerprint, List<ModelIndex.ServerModelEntry> models, SentIndex before) {
            this.fingerprint = fingerprint;
            for (ModelIndex.ServerModelEntry model : models) {
                files.put(model.modelId(), ModelIndex.cacheName(model.hash1(), model.hash2()));
            }
            if (before != null) {
                synchronized (before.added) {
                    added.addAll(before.added);
                }
                files.forEach((id, file) -> {
                    if (!file.equals(before.files.get(id))) {
                        added.add(id);
                    }
                });
            }
        }

        private Set<String> takeNew() {
            synchronized (added) {
                Set<String> taken = Set.copyOf(added);
                added.clear();
                return taken;
            }
        }
    }

    /**
     * The models that were forced on the player until CLEAR or a change of the server. The client may still wear any of them.
     *
     * @param generation of the arrival on the server where it ended or, after a change, on the next one
     * @param until      when the client names one before that, it is no choice; MAX_VALUE until {@link #lateNamesRunOut}
     */
    private record EndedForce(Set<String> modelIds, long generation, long until) {
        boolean counts() {
            return System.currentTimeMillis() < until;
        }

        EndedForce and(EndedForce next) {
            Set<String> all = new java.util.HashSet<>(next.modelIds);
            if (counts()) {
                all.addAll(modelIds);
            }
            return new EndedForce(all, next.generation, Math.max(until, next.until));
        }
    }
}
