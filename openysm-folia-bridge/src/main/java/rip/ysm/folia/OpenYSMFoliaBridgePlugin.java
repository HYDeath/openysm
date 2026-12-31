package rip.ysm.folia;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.GsonBuilder;
import io.papermc.paper.event.player.PlayerTrackEntityEvent;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.projectiles.ProjectileSource;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import rip.ysm.library.AuthNodes;
import rip.ysm.library.CacheFolder;
import rip.ysm.library.ContentSums;
import rip.ysm.library.DamagedFile;
import rip.ysm.library.ModelFolder;
import rip.ysm.library.NumberSetting;
import rip.ysm.library.ServerKey;
import rip.ysm.security.YsmCrypt;

public final class OpenYSMFoliaBridgePlugin extends JavaPlugin implements PluginMessageListener, Listener {
    private static final String YSM_VERSION = "2.6.0";
    private static final int S2C_MODEL_SYNC = 1;
    private static final int C2S_MODEL_SYNC = 2;
    private static final int S2C_SET_MODEL = 4;
    private static final int C2S_SWITCH_MODEL = 5;
    private static final int C2S_PLAY_ANIMATION = 7;
    private static final int C2S_COMPLETE_FEEDBACK = 15;
    private static final int S2C_SYNC_PROJECTILE_MODEL = 16;
    private static final int C2S_EXECUTE_MOLANG = 17;
    private static final int C2S_ANIMATION_EXPRESSION = 18;
    private static final int S2C_EXECUTE_MOLANG = 3;
    private static final int S2C_ANIMATION_EXPRESSION = 19;
    private static final int S2C_PLAYER_STATE = 21;
    private static final int S2C_SYNC_VEHICLE_MODEL = 22;
    private static final int C2S_SWING_ARM = 23;
    private static final int C2S_JOIN_ANIMATION_FOLLOW = 24;
    private static final int S2C_JOIN_ANIMATION_FOLLOW = 25;
    private static final int C2S_PLAY_ANIMATION_BY_NAME = 26;
    private static final int C2S_REQUEST_MODEL_RESYNC = 27;
    /** Updated OpenYSM clients: kind 0 = "I ack model chunks", kind 1 + varlong = chunk data bytes received this sync. */
    private static final int C2S_MODEL_SYNC_ACK = 77;
    /** Unacknowledged model data allowed in flight per ack-capable player, so a slow link never queues keep-alives for long. */
    private static final int SYNC_ACK_WINDOW_BYTES = 128 * 1024;
    /** An ack-capable client that confirms nothing for this long is sent as much as its connection takes, like one that never confirms. */
    private static final long SYNC_ACK_STALL_MILLIS = 20_000L;
    private static final int S2C_VERSION_CHECK = 51;
    private static final int C2S_VERSION_CHECK = 52;
    private static final long JOIN_MODEL_SYNC_DELAY_TICKS = 40L;
    private static final long RELOAD_MODEL_SYNC_DELAY_TICKS = 80L;
    /** After so many the sync is over until the client asks for a new one: an answer to an older hello is one or two of them. */
    private static final int MAX_UNREADABLE_PACKETS = 8;
    private static final long MODEL_REPEAT_TICKS = 1200L;
    /** The server is not told when a client is done with loading a model, after which the numbers are gone there. */
    private static final long NUMBERS_REPEAT_TICKS = 200L;
    /** Clients that ask again by themselves for a file that turned out wrong do so every 35 s. */
    private static final long MANUAL_MODEL_RESYNC_COOLDOWN_MILLIS = 10_000L;
    private static final long MODEL_SYNC_REQUEST_DEBOUNCE_MILLIS = 10_000L;
    private static final double MODEL_SYNC_BYTES_PER_SECOND = 200.0d * 1024.0d * 1024.0d;
    /** For one player when their connection cannot be looked at. It must not be more than a usual line takes. */
    private static final double BLIND_BYTES_PER_SECOND = 4.0d * 1024.0d * 1024.0d;
    /** Pieces of 30 KB that one player gets per tick at most. */
    private static final int MODEL_PIECES_PER_TURN = 16;

    /** Where the models are; tests put it elsewhere. */
    static Path ysmRoot = Path.of("config", "yes_steve_model");

    private final Map<UUID, ModelState> playerModels = new ConcurrentHashMap<>();
    private final Map<UUID, PersistedPlayerState> persistedStates = new ConcurrentHashMap<>();
    private final Object stateFileLock = new Object();
    private final AtomicBoolean statesChanged = new AtomicBoolean();
    private long lastSaveFailureLog;
    private final Map<UUID, ClientBudget> budgets = new ConcurrentHashMap<>();
    private final Map<UUID, Told> toldNumbers = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRefusedWarning = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSwingTick = new ConcurrentHashMap<>();
    private final Map<UUID, Long> restoreUntil = new ConcurrentHashMap<>();
    private final Map<UUID, ModelSwitchPacer> modelSwitches = new ConcurrentHashMap<>();
    /** The repeats of a player's model that are still to come; there is only ever one set of them. */
    private final Map<UUID, List<ScheduledTask>> modelReplays = new ConcurrentHashMap<>();
    /** The texture names over the length limit that models on this server really have; those can still be picked. */
    private volatile Map<String, Set<String>> longTextureNames = Map.of();
    private static final long[] MODEL_REPLAY_TICKS = {20L, 60L, 140L};
    /**
     * When stored settings follow the player's model. A client forgets the settings of a model when it loads that model, and does not
     * tell when it is done. The first time is right for a model that is in memory already, the second for one that has to be read from
     * disk; a client that just joined reads many models one after another, so it gets them a third time.
     */
    private static final long[] SETTINGS_TICKS = {1L, 60L};
    private static final long[] SETTINGS_TICKS_AFTER_SYNC = {1L, 60L, 240L};
    /** The newest {@link #scheduleSettings} per viewer and player; an older one stops when a newer one starts. */
    private final Map<SettingsPair, SettingsRun> settingsRuns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastManualModelResync = new ConcurrentHashMap<>();
    /** The resync after which a player was told to wait. */
    private final Map<UUID, Long> resyncRefusedAfter = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastModelSyncRequest = new ConcurrentHashMap<>();
    private final Map<UUID, Long> ysmClientReadyAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> ysmClientLastSeenAt = new ConcurrentHashMap<>();
    private final Map<UUID, SyncSession> syncSessions = new ConcurrentHashMap<>();
    private final Set<UUID> ysmReadyClients = ConcurrentHashMap.newKeySet();
    private final Set<UUID> syncAckClients = ConcurrentHashMap.newKeySet();
    /** Players with one delayed resync already scheduled (later requests merge into it). */
    private final Set<UUID> resyncScheduled = ConcurrentHashMap.newKeySet();
    /** When each player's last resync was requested or its last sync session started. */
    private final Map<UUID, Long> lastResyncAt = new ConcurrentHashMap<>();
    private static final long SYNC_SESSION_STALE_MILLIS = 30_000L;
    /**
     * Minimum gap between two syncs of one player. A client that is still loading the models of the last
     * sync ignores a new handshake, which leaves that session hanging; the old 10 s debounce kept them apart.
     */
    private static final long RESYNC_SPACING_MILLIS = 10_000L;
    private final Set<UUID> ysmNoResponseWarned = ConcurrentHashMap.newKeySet();
    private final Set<UUID> mutedAnimationFollowers = ConcurrentHashMap.newKeySet();
    private volatile Map<String, ModelLibrary.AnimationCatalog> animations = Map.of();
    private volatile List<ServerModelEntry> serverModels = List.of();
    private volatile Listed listed = new Listed(Map.of(), ModelLibrary.Gaps.NONE);
    private volatile List<PackEntry> modelPacks = List.of();
    private final ModelSimilarityIndex similarityIndex = new ModelSimilarityIndex();
    private record MovedModel(String oldId, String newId) { }
    /** The model files that have moved, in this order, each until the reload after it is through. */
    private final List<MovedModel> movedModels = new ArrayList<>();
    private final ExecutorService modelReloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Folia-Model-Reload");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService modelSyncExecutor = Executors.newFixedThreadPool(3, r -> {
        Thread thread = new Thread(r, "OpenYSM-Folia-Model-Sync");
        thread.setDaemon(true);
        return thread;
    });
    private final ScheduledExecutorService modelSyncTimer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Folia-Model-Sync-Timer");
        thread.setDaemon(true);
        return thread;
    });
    private final ModelLibrary models = new ModelLibrary(ysmRoot, getLogger(), name -> this.transfers.isWanted(name));
    private final ModelTransfers transfers = new ModelTransfers(modelSyncExecutor, modelSyncTimer,
            new TokenBucket(MODEL_SYNC_BYTES_PER_SECOND, MODEL_SYNC_BYTES_PER_SECOND), new ModelTransfers.Library() {
                @Override
                public Path file(String name) {
                    return models.cacheFolder().resolve(name);
                }

                @Override
                public boolean restore(String name) {
                    return models.restore(name, serverKey);
                }
            }, MODEL_PIECES_PER_TURN, message -> getLogger().warning(message));
    private final AtomicBoolean blindLineReported = new AtomicBoolean();
    private final AtomicBoolean sumsLeftOutReported = new AtomicBoolean();
    private final AtomicBoolean modelReloadRunning = new AtomicBoolean(false);
    private final Object queuedReloadLock = new Object();
    private boolean queuedReload;
    private final List<Runnable> afterQueuedReload = new ArrayList<>();
    private final ModelUploadService uploads = new ModelUploadService(this);
    private volatile byte[] serverKey = new byte[56];
    private boolean hasServerKey;
    /** Permissions that fit several private models, so that each is reported once. */
    private final Set<String> unclearPermissions = ConcurrentHashMap.newKeySet();
    private volatile AuthNodes authNodes = new AuthNodes(null, List.of(), List.of(), true, unclearPermissions);
    private static final String DEFAULT_CHANNEL = "yes_steve_model:2_6_0";
    private String channel;
    private volatile boolean allowUpload;
    private volatile boolean relayAnimationExpression;
    private volatile boolean relaySwingArm;
    private volatile boolean relayPlayerState;
    private volatile boolean sendVersionOnJoin;
    private volatile boolean allowLocalModels;
    private volatile String defaultModelId;
    private volatile String defaultTextureId;
    private volatile long playerStateIntervalTicks;
    private volatile int quietRuns;
    private ScheduledTask numbersTimer;
    private long modelIndexHash;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        reloadLocalConfig();
        loadPlayerStates();
        uploads.start();
        startModelReload(null, false);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, channel, this);
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, channel);
        Bukkit.getPluginManager().registerEvents(this, this);
        startTimers();
        Bukkit.getAsyncScheduler().runAtFixedRate(this, task -> flushPlayerStates(), 2L, 2L, TimeUnit.SECONDS);
        getLogger().info("OpenYSM Folia bridge enabled on channel " + channel);
    }

    private void startTimers() {
        startNumbersTimer();
        forEachPlayerAtFixedRate(this::repeatModel, 100L, MODEL_REPEAT_TICKS);
    }

    private void startNumbersTimer() {
        if (numbersTimer != null) {
            numbersTimer.cancel();
            numbersTimer = null;
        }
        long interval = numbersInterval();
        if (interval > 0L) {
            quietRuns = (int) (NUMBERS_REPEAT_TICKS / interval) - 1;
            numbersTimer = forEachPlayerAtFixedRate(this::tellChangedNumbers, 40L, interval);
        }
    }

    /** 0: the numbers are not passed on. */
    private long numbersInterval() {
        return relayPlayerState ? playerStateIntervalTicks : 0L;
    }

    /** Every player on the thread that owns them; only there it is known who sees them. */
    private ScheduledTask forEachPlayerAtFixedRate(java.util.function.Consumer<Player> action, long delayTicks, long periodTicks) {
        return Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> {
            for (Player player : Bukkit.getOnlinePlayers()) {
                player.getScheduler().run(this, own -> {
                    if (player.isOnline()) {
                        action.accept(player);
                    }
                }, null);
            }
        }, delayTicks, periodTicks);
    }

    @Override
    public void onDisable() {
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(this);
        closing = true;
        synchronized (movedModels) { // their files have moved already, only the reload has not come to its end
            movedModels.forEach(move -> renameWornModel(move.oldId(), move.newId()));
            movedModels.clear();
        }
        flushPlayerStates();
        uploads.shutdown();
        modelReloadExecutor.shutdownNow();
        modelSyncTimer.shutdownNow();
        modelSyncExecutor.shutdownNow();
        lastManualModelResync.clear();
        lastModelSyncRequest.clear();
        ysmClientReadyAt.clear();
        ysmClientLastSeenAt.clear();
        ysmReadyClients.clear();
        ysmNoResponseWarned.clear();
        playerModels.clear();
        syncSessions.clear();
        mutedAnimationFollowers.clear();
        animations = Map.of();
        listed = new Listed(Map.of(), ModelLibrary.Gaps.NONE);
        serverModels = List.of();
        modelPacks = List.of();
    }

    /** All settings count at once, except the channel: it is registered at the start, and with another one no client would be heard. */
    private synchronized void reloadSettings(CommandSender sender) {
        long interval = numbersInterval();
        reloadConfig();
        reloadLocalConfig();
        if (interval != numbersInterval()) {
            startNumbersTimer();
        }
        String wanted = getConfig().getString("channel", DEFAULT_CHANNEL);
        if (!wanted.equals(channel)) {
            sender.sendMessage("config.yml 的 channel 改成了 " + wanted + "，要重启服务器才生效；现在仍用 " + channel + "。其他设置已生效。");
        }
    }

    private void reloadLocalConfig() {
        if (channel == null) {
            channel = getConfig().getString("channel", DEFAULT_CHANNEL);
        }
        allowUpload = getConfig().getBoolean("allow-upload", false);
        relayAnimationExpression = getConfig().getBoolean("relay-animation-expression", true);
        relaySwingArm = getConfig().getBoolean("relay-swing-arm", true);
        relayPlayerState = getConfig().getBoolean("relay-player-state", true);
        sendVersionOnJoin = getConfig().getBoolean("send-version-on-join", true);
        allowLocalModels = getConfig().getBoolean("allow-local-models", false);
        defaultModelId = getConfig().getString("default-model-id", "misc/1_alex");
        defaultTextureId = getConfig().getString("default-texture-id", "tartaric_acid");
        playerStateIntervalTicks = number("player-state-interval-ticks", 10, 0, 72_000);
        uploads.reloadConfig(getConfig());
    }

    /** A number of config.yml. */
    int number(String key, int normal, int min, int max) {
        Object value = getConfig().get(key);
        return (int) NumberSetting.read(key, value == null ? null : value.toString(), normal, min, max, warning -> getLogger().warning("config.yml: " + warning));
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("openysm")) {
            return false;
        }
        return handleOpenYsmCommand(sender, label, args);
    }

    private boolean handleOpenYsmCommand(CommandSender sender, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage("用法：/" + label + " <reload|status|review|move>。客户端如遇 openysm 冲突，请用 /ysmbridge status。");
            return true;
        }
        if (args[0].equalsIgnoreCase("review") || args[0].equals("审核")) {
            uploads.handleReviewCommand(sender, args);
            return true;
        }
        if (!sender.hasPermission("openysm.admin")) {
            sender.sendMessage("你没有权限执行这个命令。");
            return true;
        }
        if (args[0].equalsIgnoreCase("move") || args[0].equals("移动")) {
            uploads.handleMoveCommand(sender, args);
            return true;
        }
        if (args[0].equalsIgnoreCase("status") || args[0].equalsIgnoreCase("clients") || args[0].equalsIgnoreCase("状态")) {
            sendYsmClientStatus(sender);
            return true;
        }
        if (!args[0].equalsIgnoreCase("reload") && !args[0].equalsIgnoreCase("重载")) {
            sender.sendMessage("用法：/" + label + " <reload|status|review|move>。客户端如遇 openysm 冲突，请用 /ysmbridge status。");
            return true;
        }
        reloadSettings(sender);
        loadPlayerStates();
        if (!startModelReload(sender, true)) {
            sender.sendMessage("OpenYSM bridge 正在重载中，请稍后再试。");
        }
        return true;
    }

    @EventHandler
    public void onPlayerCommandPreprocess(PlayerCommandPreprocessEvent event) {
        String message = event.getMessage();
        if (!message.regionMatches(true, 0, "/openysm", 0, "/openysm".length())) {
            return;
        }
        String[] parts = message.substring(1).trim().split("\\s+");
        if (!isOpenYsmCommand(parts[0])) {
            return;
        }
        event.setCancelled(true);
        handleOpenYsmCommand(event.getPlayer(), "openysm", Arrays.copyOfRange(parts, 1, parts.length));
    }

    private boolean isOpenYsmCommand(String command) {
        int namespaceIndex = command.indexOf(':');
        String normalized = namespaceIndex >= 0 ? command.substring(namespaceIndex + 1) : command;
        return normalized.equalsIgnoreCase("openysm");
    }

    private void sendYsmClientStatus(CommandSender sender) {
        List<Player> onlinePlayers = new ArrayList<>(Bukkit.getOnlinePlayers());
        onlinePlayers.sort(Comparator.comparing(Player::getName, String.CASE_INSENSITIVE_ORDER));
        long now = System.currentTimeMillis();
        List<Player> readyPlayers = onlinePlayers.stream().filter(player -> ysmReadyClients.contains(player.getUniqueId())).toList();
        List<Player> partialPlayers = onlinePlayers.stream()
                .filter(player -> !ysmReadyClients.contains(player.getUniqueId()) && ysmClientLastSeenAt.containsKey(player.getUniqueId()))
                .toList();
        List<Player> missingPlayers = onlinePlayers.stream()
                .filter(player -> !ysmReadyClients.contains(player.getUniqueId()) && !ysmClientLastSeenAt.containsKey(player.getUniqueId()))
                .toList();
        sender.sendMessage(Component.text("OpenYSM 客户端状态", NamedTextColor.AQUA));
        sender.sendMessage(Component.text("在线 ", NamedTextColor.GRAY)
                .append(Component.text(onlinePlayers.size(), NamedTextColor.WHITE))
                .append(Component.text(" 人，正常通讯 ", NamedTextColor.GRAY))
                .append(Component.text(readyPlayers.size(), NamedTextColor.GREEN))
                .append(Component.text(" 人，未正常通讯 ", NamedTextColor.GRAY))
                .append(Component.text(partialPlayers.size() + missingPlayers.size(), NamedTextColor.RED))
                .append(Component.text(" 人", NamedTextColor.GRAY)));
        if (onlinePlayers.isEmpty()) {
            sender.sendMessage(Component.text("当前没有在线玩家。", NamedTextColor.YELLOW));
            return;
        }
        sender.sendMessage(Component.text("正常通讯：", NamedTextColor.GREEN));
        sendYsmClientStatusGroup(sender, readyPlayers, now, "正常", NamedTextColor.GREEN);
        sender.sendMessage(Component.text("未完成握手：", NamedTextColor.YELLOW));
        sendYsmClientStatusGroup(sender, partialPlayers, now, "仅收到通道包", NamedTextColor.YELLOW);
        sender.sendMessage(Component.text("未响应：", NamedTextColor.RED));
        sendYsmClientStatusGroup(sender, missingPlayers, now, "可能未安装或版本不匹配", NamedTextColor.RED);
    }

    private void sendYsmClientStatusGroup(CommandSender sender, List<Player> players, long now, String status, NamedTextColor color) {
        if (players.isEmpty()) {
            sender.sendMessage(Component.text("- 无", NamedTextColor.DARK_GRAY));
            return;
        }
        for (Player player : players) {
            UUID playerId = player.getUniqueId();
            Long readyAt = ysmClientReadyAt.get(playerId);
            Long lastSeenAt = ysmClientLastSeenAt.get(playerId);
            String readyAge = readyAt == null ? "从未" : formatDuration(now - readyAt) + "前";
            String lastSeenAge = lastSeenAt == null ? "从未" : formatDuration(now - lastSeenAt) + "前";
            ModelState model = playerModels.get(playerId);
            String modelInfo = model == null ? "暂无模型状态" : model.modelId() + ":" + model.textureId();
            sender.sendMessage(Component.text("- ", NamedTextColor.GRAY)
                    .append(Component.text(player.getName(), NamedTextColor.WHITE))
                    .append(Component.text(" | ", NamedTextColor.DARK_GRAY))
                    .append(Component.text(status, color))
                    .append(Component.text(" | 握手：" + readyAge, NamedTextColor.GRAY))
                    .append(Component.text(" | 最后通讯：" + lastSeenAge, NamedTextColor.GRAY))
                    .append(Component.text(" | 模型：" + modelInfo, NamedTextColor.GRAY)));
        }
    }

    private String formatDuration(long millis) {
        long seconds = Math.max(0L, millis / 1000L);
        if (seconds < 60L) {
            return seconds + "秒";
        }
        long minutes = seconds / 60L;
        seconds %= 60L;
        if (minutes < 60L) {
            return minutes + "分" + seconds + "秒";
        }
        long hours = minutes / 60L;
        minutes %= 60L;
        return hours + "小时" + minutes + "分";
    }

    private void markYsmClientReady(Player player) {
        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        ysmClientReadyAt.putIfAbsent(playerId, now);
        ysmClientLastSeenAt.put(playerId, now);
        if (ysmReadyClients.add(playerId)) {
            getLogger().info("OpenYSM client ready: " + player.getName() + " (" + playerId + ")");
            // those who came into view before that were not told to it
            player.getScheduler().runDelayed(this, task -> {
                tellAboutAllInView(player);
                sendAllFollowerMuteStatesTo(player);
            }, null, 1L);
        }
        ysmNoResponseWarned.remove(playerId);
    }

    private void resyncOnlinePlayers() {
        resyncPlayers(player -> true);
    }

    /** Re-runs the model sync handshake for matching players; clients only download caches they lack. */
    void resyncPlayers(Predicate<Player> filter) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (filter.test(player)) {
                requestResync(player);
            }
        }
    }

    /**
     * Resyncs one player now, or, if a sync is running or the last one was less than
     * {@link #RESYNC_SPACING_MILLIS} ago, once later. The index is built when the client asks for it, so
     * one later sync covers every change made in between.
     */
    private void requestResync(Player player) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        SyncSession active = syncSessions.get(id);
        boolean busy = active != null && active.isRunning(now);
        long since = now - lastResyncAt.getOrDefault(id, 0L);
        if (busy || since < RESYNC_SPACING_MILLIS) {
            if (resyncScheduled.add(id)) {
                long waitMillis = busy ? RESYNC_SPACING_MILLIS : RESYNC_SPACING_MILLIS - since;
                player.getScheduler().runDelayed(this, task -> {
                    resyncScheduled.remove(id);
                    if (player.isOnline()) {
                        requestResync(player);
                    }
                }, null, Math.max(20L, waitMillis / 50L));
            }
            return;
        }
        lastResyncAt.put(id, now);
        syncSessions.remove(id);
        // The index changed, so this sync must not be swallowed by the join debounce.
        lastModelSyncRequest.remove(id);
        player.getScheduler().runDelayed(this, task -> {
            sendVersionCheck(player);
            scheduleModelSync(player, RELOAD_MODEL_SYNC_DELAY_TICKS);
            tellAboutAllInView(player);
            replayPersistedState(player);
        }, null, 20L);
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        player.getScheduler().runDelayed(this, task -> {
            if (sendVersionOnJoin) {
                sendVersionCheckIfNeeded(player);
            }
            tellAboutAllInView(player);
            sendAllFollowerMuteStatesTo(player);
        }, null, 20L);
        if (sendVersionOnJoin) {
            player.getScheduler().runDelayed(this, task -> sendVersionCheckIfNeeded(player), null, 60L);
            player.getScheduler().runDelayed(this, task -> sendVersionCheckIfNeeded(player), null, 120L);
            player.getScheduler().runDelayed(this, task -> warnIfYsmHandshakeMissing(player), null, 200L);
        }
        player.getScheduler().runDelayed(this, task -> replayPersistedState(player), null, 120L);
        uploads.onJoin(player);
    }

    @EventHandler
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        // what they wear is stored when they choose it: now it may be the default model in place of one that cannot be used for now
        restoreUntil.remove(player.getUniqueId());
        modelSwitches.remove(player.getUniqueId());
        cancelAll(modelReplays.remove(player.getUniqueId()));
        lastModelSyncRequest.remove(player.getUniqueId());
        ysmClientReadyAt.remove(player.getUniqueId());
        ysmClientLastSeenAt.remove(player.getUniqueId());
        ysmReadyClients.remove(player.getUniqueId());
        ysmNoResponseWarned.remove(player.getUniqueId());
        syncSessions.remove(player.getUniqueId());
        resyncScheduled.remove(player.getUniqueId());
        lastResyncAt.remove(player.getUniqueId());
        syncAckClients.remove(player.getUniqueId());
        budgets.remove(player.getUniqueId());
        toldNumbers.remove(player.getUniqueId());
        resyncRefusedAfter.remove(player.getUniqueId());
        lastRefusedWarning.remove(player.getUniqueId());
        uploads.onQuit(player);
        if (mutedAnimationFollowers.remove(player.getUniqueId())) {
            broadcast(player, wrap(buildJoinAnimationFollowPacket(player.getEntityId(), false)), false);
        }
    }

    @EventHandler
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        player.getScheduler().runDelayed(this, task -> resyncPlayerEntityModels(player), null, 20L);
        player.getScheduler().runDelayed(this, task -> resyncPlayerEntityModels(player), null, 60L);
    }

    /** The viewer's client makes a new entity for the player, which knows nothing about them. What is sent before it is there waits for it. */
    @EventHandler
    public void onPlayerTrackEntity(PlayerTrackEntityEvent event) {
        if (event.getEntity() instanceof Player source && !source.getUniqueId().equals(event.getPlayer().getUniqueId())
                && ysmReadyClients.contains(event.getPlayer().getUniqueId())) {
            tellAbout(source, event.getPlayer(), false);
            scheduleSettings(event.getPlayer(), source, SETTINGS_TICKS);
        }
    }

    private void resyncPlayerEntityModels(Player player) {
        if (!player.isOnline()) {
            return;
        }
        ModelState state = playerModels.get(player.getUniqueId());
        if (state == null) {
            replayPersistedState(player);
            state = playerModels.get(player.getUniqueId());
        }
        if (state != null) {
            broadcast(player, wrap(buildSetModelPacket(player.getEntityId(), state.modelId(), state.textureId(), "")), true);
        }
        tellAboutAllInView(player);
        toldNumbers.remove(player.getUniqueId()); // everybody's client has a new entity for the player
    }

    @EventHandler
    public void onPlayerChangedWorld(PlayerChangedWorldEvent event) {
        toldNumbers.remove(event.getPlayer().getUniqueId()); // the player's own client has a new one, too
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        ProjectileSource shooter = event.getEntity().getShooter();
        if (!(shooter instanceof Player player)) {
            return;
        }
        ModelState state = playerModels.get(player.getUniqueId());
        if (state == null) {
            return;
        }
        event.getEntity().getScheduler().runDelayed(this, task -> {
            byte[] payload = wrap(buildOwnedEntityModelPacket(S2C_SYNC_PROJECTILE_MODEL, event.getEntity().getEntityId(), state.modelId()));
            broadcast(player, payload, true);
        }, null, 1L);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (!(event.getEntered() instanceof Player player)) {
            return;
        }
        ModelState state = playerModels.get(player.getUniqueId());
        if (state == null) {
            return;
        }
        byte[] payload = wrap(buildOwnedEntityModelPacket(S2C_SYNC_VEHICLE_MODEL, event.getVehicle().getEntityId(), state.modelId()));
        broadcast(player, payload, true);
    }

    @Override
    public void onPluginMessageReceived(String channelName, Player sender, byte[] data) {
        if (!channel.equals(channelName)) {
            return;
        }
        byte[] inner = unwrap(data);
        if (inner == null || inner.length == 0) {
            return;
        }
        ysmClientLastSeenAt.put(sender.getUniqueId(), System.currentTimeMillis());
        int packetId = inner[0] & 0xFF;
        if (!budgetOf(sender).allows(packetId, inner.length)) {
            warnRefused(sender, "more packets than a client does");
            return;
        }
        switch (packetId) {
            case C2S_VERSION_CHECK -> {
                markYsmClientReady(sender);
                scheduleModelSync(sender, JOIN_MODEL_SYNC_DELAY_TICKS);
            }
            case C2S_MODEL_SYNC -> {
                handleModelSync(sender, Arrays.copyOfRange(inner, 1, inner.length));
            }
            case C2S_SWITCH_MODEL -> relaySwitchModel(sender, inner);
            case C2S_PLAY_ANIMATION -> relayPlayAnimation(sender, inner);
            case C2S_COMPLETE_FEEDBACK -> relayCompleteFeedback(sender, inner);
            case C2S_EXECUTE_MOLANG -> relayExecuteMolang(sender, inner);
            case C2S_ANIMATION_EXPRESSION -> {
                if (relayAnimationExpression) {
                    relayAnimationExpression(sender, inner);
                }
            }
            case C2S_SWING_ARM -> {
                if (relaySwingArm) {
                    relaySwingArm(sender, inner);
                }
            }
            case C2S_JOIN_ANIMATION_FOLLOW -> relayJoinAnimationFollow(sender, inner);
            case C2S_PLAY_ANIMATION_BY_NAME -> relayPlayAnimationByName(sender, inner);
            case C2S_REQUEST_MODEL_RESYNC -> resyncPlayer(sender);
            case C2S_MODEL_SYNC_ACK -> handleModelSyncAck(sender, inner);
            case ModelUploadService.C2S_UPLOAD_START, ModelUploadService.C2S_UPLOAD_CHUNK,
                    ModelUploadService.C2S_UPLOAD_FINISH, ModelUploadService.C2S_REVIEW -> {
                if (!uploads.handlePacket(sender, packetId, inner)) {
                    warnRefused(sender, "uploads faster than they can be taken");
                }
            }
            default -> {
            }
        }
    }

    private void resyncPlayer(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastManualModelResync.get(player.getUniqueId());
        if (last != null && now - last < MANUAL_MODEL_RESYNC_COOLDOWN_MILLIS) {
            if (last.equals(resyncRefusedAfter.put(player.getUniqueId(), last))) {
                return; // it was told already
            }
            long waitSeconds = Math.max(1L, (MANUAL_MODEL_RESYNC_COOLDOWN_MILLIS - (now - last) + 999L) / 1000L);
            player.sendMessage(Component.text("YSM ", NamedTextColor.AQUA)
                    .append(Component.text("模型同步正在冷却，请等待 ", NamedTextColor.YELLOW))
                    .append(Component.text(waitSeconds + " 秒", NamedTextColor.RED))
                    .append(Component.text(" 后再试。", NamedTextColor.YELLOW)));
            getLogger().info("Ignored manual OpenYSM resync from " + player.getName() + " during cooldown (" + waitSeconds + "s left)");
            return;
        }
        lastManualModelResync.put(player.getUniqueId(), now);
        getLogger().info("Manual OpenYSM model resync requested by " + player.getName());
        syncSessions.remove(player.getUniqueId());
        player.getScheduler().runDelayed(this, task -> {
            lastModelSyncRequest.remove(player.getUniqueId()); // the sync of the join may be a moment ago, and this one is not the same
            scheduleModelSync(player, 1L);
            tellAboutAllInView(player);
            replayPersistedState(player);
        }, null, 1L);
    }

    private void relayJoinAnimationFollow(Player sender, byte[] inner) {
        if (inner.length < 2) {
            return;
        }
        boolean following = inner[1] != 0;
        if (following) {
            mutedAnimationFollowers.add(sender.getUniqueId());
        } else {
            mutedAnimationFollowers.remove(sender.getUniqueId());
        }
        relay(sender, wrap(buildJoinAnimationFollowPacket(sender.getEntityId(), following)));
    }

    private void relayPlayAnimationByName(Player sender, byte[] inner) {
        String animationKey = ClientPackets.animationName(inner);
        if (animationKey == null) {
            return;
        }
        ensureFollowerMuteState(sender);
        relay(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), animationKey)));
    }

    private void relayExecuteMolang(Player sender, byte[] inner) {
        String expression = ClientPackets.executeMolang(inner, sender.getEntityId());
        if (expression == null) {
            warnRefused(sender, "a molang script that is too long or not for the own player");
            return;
        }
        relaySetting(sender, ClientBudget.settingOf(expression), wrap(buildExecuteMolangPacket(sender.getEntityId(), expression)), false);
        persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState()).addExpression(expression);
        savePlayerStates();
    }

    private void relayCompleteFeedback(Player sender, byte[] inner) {
        ClientPackets.Feedback feedback = ClientPackets.completeFeedback(inner, sender.getEntityId());
        if (feedback == null) {
            warnRefused(sender, "model settings that are empty, too many or not for the own player");
            return;
        }
        PersistedPlayerState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState());
        persisted.modelHashId = feedback.modelHashId();
        feedback.values().forEach(persisted::putMolangVar);
        savePlayerStates();
        relaySetting(sender, feedback.modelHashId() + " " + feedback.values().keySet(), wrap(buildMolangVarsPacket(sender.getEntityId(), feedback.modelHashId(), feedback.values())), true);
    }

    private static byte[] buildExecuteMolangPacket(int entityId, String expression) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_EXECUTE_MOLANG);
        writeVarInt(out, 1);
        writeVarInt(out, entityId);
        writeUtf(out, expression);
        return out.toByteArray();
    }

    private static byte[] buildMolangVarsPacket(int entityId, int modelHashId, Map<String, Float> values) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_PLAYER_STATE);
        writeVarInt(out, entityId);
        writeShort(out, 4096);
        writeInt(out, modelHashId);
        writeVarInt(out, values.size());
        for (Map.Entry<String, Float> entry : values.entrySet()) {
            writeUtf(out, entry.getKey());
            writeFloat(out, entry.getValue());
        }
        return out.toByteArray();
    }

    private ClientBudget budgetOf(Player player) {
        return budgets.computeIfAbsent(player.getUniqueId(), id -> new ClientBudget());
    }

    /** For what a client caused; not for its settings, see {@link #relaySetting}. */
    private void relay(Player sender, byte[] payload) {
        relay(sender, payload, budgetOf(sender).allowsRelay(payload.length, Bukkit.getOnlinePlayers().size()));
    }

    private void relay(Player sender, byte[] payload, boolean allowed) {
        if (allowed) {
            broadcast(sender, payload, true);
        } else {
            warnRefused(sender, "what causes more packets to others than a client does");
        }
    }

    /** @param name a newer packet with the same name takes the place of one that still waits */
    private void relaySetting(Player sender, String name, byte[] payload, boolean includeSelf) {
        if (budgetOf(sender).setting(name, payload, Bukkit.getOnlinePlayers().size(), includeSelf, (data, toSelf) -> broadcast(sender, data, toSelf))) {
            relayWaitingSettings(sender);
        }
    }

    private void relayWaitingSettings(Player sender) {
        ClientBudget budget = budgetOf(sender);
        sender.getScheduler().runDelayed(this, task -> {
            if (budget.sendWaiting((data, toSelf) -> broadcast(sender, data, toSelf))) {
                relayWaitingSettings(sender);
            }
        }, null, ClientBudget.LATER_MILLIS / 50L);
    }

    /** At most one line per player and half minute, whatever a client sends. */
    private void warnRefused(Player sender, String what) {
        long now = System.currentTimeMillis();
        Long last = lastRefusedWarning.get(sender.getUniqueId());
        if (last == null || now - last > 30_000L) {
            lastRefusedWarning.put(sender.getUniqueId(), now);
            getLogger().warning(sender.getName() + " sent " + what + "; not passed on");
        }
    }

    private void beginModelSync(Player player) {
        if (serverModels.isEmpty()) {
            getLogger().warning("OpenYSM model sync requested for " + player.getName() + " but server model index is empty");
            return;
        }
        if (persistedStates.containsKey(player.getUniqueId())) {
            restoreUntil.put(player.getUniqueId(), System.currentTimeMillis() + 15000L);
        }
        SyncSession existing = syncSessions.get(player.getUniqueId());
        if (existing != null && existing.isRunning(System.currentTimeMillis())) {
            getLogger().info("Skipped OpenYSM model sync for " + player.getName() + " because a session is already active at step " + existing.step);
            return;
        }
        SyncSession session = new SyncSession();
        syncSessions.put(player.getUniqueId(), session);
        lastResyncAt.put(player.getUniqueId(), System.currentTimeMillis());
        session.step = 1;
        int garbageLen = 16 + session.random.nextInt(48);
        byte[] garbage = randomBytes(session.random, garbageLen);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        writeGarbageHeader(payload, garbageLen, garbage);
        payload.write(0x01);
        try {
            YsmCrypto.EncryptedPacket result = YsmCrypto.encrypt(payload.toByteArray(), YsmCrypto.PUBLIC_KEY, true);
            session.key1 = result.nextKey();
            sendModelSyncPayload(player, result.data());
            getLogger().info("Started YSM model sync for " + player.getName() + " with " + serverModels.size() + " models");
        } catch (Exception e) {
            getLogger().warning("Failed to start YSM model sync for " + player.getName() + ": " + e.getMessage());
        }
    }

    private void scheduleModelSync(Player player, long delayTicks) {
        long now = System.currentTimeMillis();
        Long last = lastModelSyncRequest.get(player.getUniqueId());
        if (last != null && now - last < MODEL_SYNC_REQUEST_DEBOUNCE_MILLIS) {
            return;
        }
        lastModelSyncRequest.put(player.getUniqueId(), now);
        player.getScheduler().runDelayed(this, task -> beginModelSync(player), null, delayTicks);
    }

    private void sendVersionCheckIfNeeded(Player player) {
        if (!player.isOnline() || ysmReadyClients.contains(player.getUniqueId())) {
            return;
        }
        sendVersionCheck(player);
    }

    private void warnIfYsmHandshakeMissing(Player player) {
        if (!player.isOnline() || ysmReadyClients.contains(player.getUniqueId()) || !ysmNoResponseWarned.add(player.getUniqueId())) {
            return;
        }
        player.sendMessage(Component.text("YSM ", NamedTextColor.AQUA)
                .append(Component.text("未收到客户端通讯。请确认客户端已安装最新 YSM，或查看客户端 latest.log。", NamedTextColor.YELLOW)));
        getLogger().warning("No OpenYSM client response from " + player.getName() + " after version probes. The player may not have the mod, may have an old jar, or the client channel was not registered.");
    }

    private void handleModelSync(Player player, byte[] encrypted) {
        SyncSession session = syncSessions.get(player.getUniqueId());
        if (session == null || encrypted.length == 0) {
            return;
        }
        try {
            if (session.step == 1) {
                byte[] decrypted = YsmCrypto.decrypt(encrypted, session.key1);
                if (decrypted.length < 56) {
                    return;
                }
                session.clientNextKey = Arrays.copyOfRange(decrypted, decrypted.length - 56, decrypted.length);
                byte[] payload = Arrays.copyOf(decrypted, decrypted.length - 56);
                int[] offset = {0};
                skipGarbageHeader(payload, offset);
                if (offset[0] >= payload.length || payload[offset[0]++] != 0x02) {
                    return;
                }
                session.step = 2;
                session.lastActivityAt = System.currentTimeMillis();
                sendModelIndex(player, session);
            } else if (session.step == 2) {
                byte[] decrypted = YsmCrypto.decrypt(encrypted, session.key1);
                int[] offset = {0};
                skipGarbageHeader(decrypted, offset);
                if (offset[0] >= decrypted.length || decrypted[offset[0]++] != 0x04) {
                    return;
                }
                int count = readVarInt(decrypted, offset);
                if (count < 0 || count > session.indexedFiles.size()) {
                    warnRefused(player, "a request for " + count + " models with " + session.indexedFiles.size() + " in its index");
                    return;
                }
                List<String> requested = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    long hash1 = readVarLong(decrypted, offset);
                    long hash2 = readVarLong(decrypted, offset);
                    requested.add(CacheFolder.fileName(hash1, hash2));
                }
                session.step = 3;
                session.lastActivityAt = System.currentTimeMillis();
                if (!requested.isEmpty()) {
                    // the client knows the list now, and shows the models that it has: it does not have to wait for the others
                    tellAboutAllInView(player);
                    scheduleSettingsOfAll(player);
                }
                sendRequestedModelChunks(player, session, orderRequestedModels(player, session, requested));
            }
        } catch (Exception e) {
            if (++session.unreadable >= MAX_UNREADABLE_PACKETS && syncSessions.remove(player.getUniqueId(), session)) {
                getLogger().warning("YSM model sync with " + player.getName() + " stopped: " + session.unreadable + " packets that cannot be read, the last one: " + e.getMessage());
            }
        }
    }

    private void sendModelIndex(Player player, SyncSession session) throws Exception {
        int garbageLen = 16 + session.random.nextInt(48);
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        writeGarbageHeader(payload, garbageLen, randomBytes(session.random, garbageLen));
        writeVarInt(payload, 3);
        writeVarLong(payload, modelIndexHash);
        payload.writeBytes(serverKey);
        payload.writeBytes(session.clientKey);
        List<ServerModelEntry> allowedModels = allowedModels(player);
        long totalAuth = serverModels.stream().filter(ServerModelEntry::auth).count();
        long allowedAuth = allowedModels.stream().filter(ServerModelEntry::auth).count();
        getLogger().info("Sending " + allowedModels.size() + "/" + serverModels.size() + " OpenYSM models to " + player.getName()
                + " (op=" + player.isOp()
                + ", openysm.*=" + player.hasPermission("openysm.*")
                + ", openysm.auth.*=" + player.hasPermission("openysm.auth.*")
                + ", auth=" + allowedAuth + "/" + totalAuth + ")");
        writeVarInt(payload, allowedModels.size());
        Set<String> indexedFiles = new HashSet<>();
        for (ServerModelEntry model : allowedModels) {
            indexedFiles.add(CacheFolder.fileName(model.hash1(), model.hash2()));
        }
        session.indexedFiles = indexedFiles;
        for (ServerModelEntry model : allowedModels) {
            writeVarLong(payload, model.hash1());
            writeVarLong(payload, model.hash2());
            writeUtf(payload, model.modelId());
            // The index is already permission-filtered per player. Sending auth=1 would make
            // the Fabric client apply its Forge auth capability check, which Folia cannot sync.
            writeVarInt(payload, 0);
            writeVarInt(payload, model.customSkin() ? 1 : 0);
            writeVarInt(payload, 32);
        }

        List<PackEntry> packs = modelPacks.stream().filter(pack -> pack.isFor(allowedModels)).toList();
        writeVarInt(payload, packs.size());
        for (PackEntry pack : packs) {
            writeUtf(payload, pack.path());
            if (pack.iconData() != null) {
                writeVarInt(payload, 1);
                writeByteArray(payload, pack.iconData());
                writeVarInt(payload, pack.iconWidth());
                writeVarInt(payload, pack.iconHeight());
                writeVarInt(payload, 2);
                writeVarInt(payload, 1);
            } else {
                writeVarInt(payload, 0);
            }
            if (!pack.name().isEmpty() || !pack.description().isEmpty()) {
                writeVarInt(payload, 1);
                writeUtf(payload, pack.name());
                writeUtf(payload, pack.description());
            } else {
                writeVarInt(payload, 0);
            }
            writeVarInt(payload, pack.lang().size());
            for (Map.Entry<String, Map<String, String>> langEntry : pack.lang().entrySet()) {
                writeUtf(payload, langEntry.getKey());
                writeVarInt(payload, langEntry.getValue().size());
                for (Map.Entry<String, String> translation : langEntry.getValue().entrySet()) {
                    writeUtf(payload, translation.getKey());
                    writeUtf(payload, translation.getValue());
                }
            }
        }
        writeVarInt(payload, 0);
        if (!ContentSums.append(payload, allowedModels.stream().map(ServerModelEntry::sum).toList()) && !sumsLeftOutReported.getAndSet(true)) {
            getLogger().info("The model list with all icons is " + payload.size() / 1024 + " KB; the sums of the models do not fit into the packet and are left out");
        }
        YsmCrypto.EncryptedPacket result = YsmCrypto.encrypt(payload.toByteArray(), session.clientNextKey, false);
        sendModelSyncPayload(player, result.data());
    }

    /**
     * The models this client asked for, limited to the index it was sent (a client cannot fetch a private or
     * pending model by guessing its hash) and without repeats, ordered so that what the player will see first
     * arrives first: its own model, then models other online players wear, then the rest in the client's order.
     */
    private List<String> orderRequestedModels(Player player, SyncSession session, List<String> requested) {
        Set<String> wanted = new LinkedHashSet<>();
        int dropped = 0;
        for (String fileName : requested) {
            if (session.indexedFiles.contains(fileName)) {
                wanted.add(fileName);
            } else {
                dropped++;
            }
        }
        if (dropped > 0) {
            getLogger().warning("Dropped " + dropped + " OpenYSM model requests from " + player.getName() + " that were not in its index");
        }
        List<String> ordered = new ArrayList<>(wanted.size());
        // On a first join the bridge has not recorded what the player wears yet: use the saved model, else the default one.
        ModelState own = playerModels.get(player.getUniqueId());
        PersistedPlayerState saved = persistedStates.get(player.getUniqueId());
        String ownModel = own != null && own.modelId() != null ? own.modelId()
                : saved != null && saved.modelId != null ? saved.modelId : defaultModelId;
        if (!listed.byId().containsKey(ownModel)) {
            ownModel = defaultModelId; // a saved model that was removed from the server: the player will wear the default
        }
        addWornModel(new ModelState(ownModel, null), wanted, ordered);
        for (Player other : Bukkit.getOnlinePlayers()) {
            if (!other.getUniqueId().equals(player.getUniqueId())) {
                addWornModel(playerModels.get(other.getUniqueId()), wanted, ordered);
            }
        }
        int worn = ordered.size();
        ordered.addAll(wanted);
        if (worn > 0) {
            getLogger().info("Sending " + worn + " worn models first to " + player.getName() + " (" + ordered.size() + " requested)");
        }
        return ordered;
    }

    private void addWornModel(ModelState state, Set<String> wanted, List<String> ordered) {
        if (state == null || state.modelId() == null) {
            return;
        }
        ServerModelEntry entry = listed.byId().get(state.modelId());
        if (entry == null) {
            return;
        }
        String fileName = CacheFolder.fileName(entry.hash1(), entry.hash2());
        if (wanted.remove(fileName)) {
            ordered.add(fileName);
        }
    }

    private void sendRequestedModelChunks(Player player, SyncSession session, List<String> requested) {
        session.ackMode = syncAckClients.contains(player.getUniqueId());
        session.lastActivityAt = System.currentTimeMillis();
        PlayerLine connection = PlayerLine.of(player);
        if (connection == null && !blindLineReported.getAndSet(true)) {
            getLogger().warning("The connection of a player cannot be looked at on this server version; models are sent at a fixed speed instead");
        }
        session.download = transfers.start(player.getName(), requested, lineOf(player, session, connection), (hash1, hash2, fileSize, offset, piece) -> {
            session.pieceSizes.add(piece.length);
            return modelPiece(session, hash1, hash2, fileSize, offset, piece);
        }, connection == null ? BLIND_BYTES_PER_SECOND : MODEL_SYNC_BYTES_PER_SECOND, complete -> modelsSent(player, session, complete));
    }

    /**
     * What waits for a player is what their connection holds back and one turn of pieces, never all the models. A client that confirms
     * the pieces gets no more than {@link #SYNC_ACK_WINDOW_BYTES} ahead, so that keep-alives never wait long on a slow link.
     */
    private ModelTransfers.Line lineOf(Player player, SyncSession session, PlayerLine connection) {
        return (packets, result) -> {
            Runnable gone = () -> result.done(0, ModelTransfers.LineState.GONE);
            ScheduledTask planned = player.getScheduler().run(this, task -> {
                int sent = 0;
                ModelTransfers.LineState state = ModelTransfers.LineState.READY;
                try {
                    for (byte[] packet : packets) {
                        state = lineState(player, session, connection);
                        if (state != ModelTransfers.LineState.READY) {
                            break;
                        }
                        player.sendPluginMessage(this, channel, packet);
                        sent++;
                        session.sentBytes += session.pieceSizes.remove();
                    }
                } catch (RuntimeException e) {
                    getLogger().warning("Sending models to " + player.getName() + " failed: " + e);
                    state = ModelTransfers.LineState.GONE;
                }
                result.done(sent, state);
            }, gone);
            if (planned == null) {
                gone.run();
            }
        };
    }

    private ModelTransfers.LineState lineState(Player player, SyncSession session, PlayerLine connection) {
        if (!player.isOnline() || syncSessions.get(player.getUniqueId()) != session) {
            return ModelTransfers.LineState.GONE;
        }
        if (session.ackMode && session.sentBytes - session.ackedBytes >= SYNC_ACK_WINDOW_BYTES) {
            if (System.currentTimeMillis() - session.lastActivityAt <= SYNC_ACK_STALL_MILLIS) {
                return ModelTransfers.LineState.FULL;
            }
            session.ackMode = false;
            getLogger().warning("No model sync acks from " + player.getName() + " for " + SYNC_ACK_STALL_MILLIS / 1000 + " s; going by its connection alone");
        }
        return connection == null || connection.isWritable() ? ModelTransfers.LineState.READY : ModelTransfers.LineState.FULL;
    }

    private static byte[] modelPiece(SyncSession session, long hash1, long hash2, int fileSize, int offset, byte[] piece) throws Exception {
        int garbageLen = 16 + session.random.nextInt(48);
        ByteArrayOutputStream payload = new ByteArrayOutputStream(piece.length + 128);
        writeGarbageHeader(payload, garbageLen, randomBytes(session.random, garbageLen));
        writeVarInt(payload, 5);
        writeVarLong(payload, hash1);
        writeVarLong(payload, hash2);
        writeVarInt(payload, fileSize);
        writeVarInt(payload, offset);
        writeVarInt(payload, piece.length);
        payload.writeBytes(piece);
        return modelSyncPacket(YsmCrypto.encrypt(payload.toByteArray(), session.key1, false).data());
    }

    private void modelsSent(Player player, SyncSession session, boolean complete) {
        if (!syncSessions.remove(player.getUniqueId(), session) || !complete) {
            return;
        }
        player.getScheduler().runDelayed(this, delayed -> {
            replayPersistedState(player);
            tellAboutAllInView(player);
            scheduleSettingsOfAll(player);
        }, null, 40L);
    }

    private void scheduleSettingsOfAll(Player viewer) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            scheduleSettings(viewer, source, SETTINGS_TICKS_AFTER_SYNC);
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
     * what is stored by then, sent by the player's own scheduler like every change they make, so a newer change is never undone. Takes
     * the place of what was planned for the two before, except that its last time is kept if that is later.
     */
    private void scheduleSettings(Player viewer, Player source, long[] delaysTicks) {
        PersistedPlayerState state = persistedStates.get(source.getUniqueId());
        if (!relayPlayerState && (state == null || state.expressions().isEmpty() && state.molangVars().isEmpty())) {
            return;
        }
        SettingsPair pair = new SettingsPair(viewer.getUniqueId(), source.getUniqueId());
        long now = System.currentTimeMillis();
        long lastDelay = delaysTicks[delaysTicks.length - 1];
        SettingsRun run = settingsRuns.compute(pair, (key, old) ->
                new SettingsRun(Math.max(now + lastDelay * 50L, old == null ? 0L : old.lastAtMillis)));
        for (long delay : delaysTicks) {
            sendSettingsLater(viewer, source, pair, run, delay);
        }
        long rest = (run.lastAtMillis - now + 49L) / 50L;
        if (rest > lastDelay) {
            sendSettingsLater(viewer, source, pair, run, rest);
        }
        Runnable forget = () -> settingsRuns.remove(pair, run);
        if (source.getScheduler().runDelayed(this, task -> forget.run(), forget, rest + 20L) == null) {
            forget.run();
        }
    }

    private void sendSettingsLater(Player viewer, Player source, SettingsPair pair, SettingsRun run, long delayTicks) {
        source.getScheduler().runDelayed(this, task -> {
            if (settingsRuns.get(pair) != run || !viewer.isOnline()) {
                return;
            }
            PersistedPlayerState state = persistedStates.get(source.getUniqueId());
            for (String expression : state == null ? List.<String>of() : state.expressions()) {
                send(viewer, wrap(buildExecuteMolangPacket(source.getEntityId(), expression)));
            }
            Map<String, Float> molangVars = state == null ? Map.of() : state.molangVars();
            if (!molangVars.isEmpty() && state.modelHashId != 0) {
                send(viewer, wrap(buildMolangVarsPacket(source.getEntityId(), state.modelHashId, molangVars)));
            }
            // at once they come from tellAbout
            if (relayPlayerState && delayTicks > 1L && (source.getUniqueId().equals(viewer.getUniqueId()) || source.isTrackedBy(viewer))) {
                send(viewer, wrap(buildPlayerState(source, true)));
            }
        }, null, delayTicks);
    }

    private void handleModelSyncAck(Player player, byte[] inner) {
        int[] offset = {1};
        int kind = readUnsignedByte(inner, offset);
        if (kind == 0) {
            syncAckClients.add(player.getUniqueId());
            return;
        }
        long received = readVarLong(inner, offset);
        SyncSession session = syncSessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }
        long confirmed = Math.min(received, session.sentBytes);
        if (confirmed > session.ackedBytes) {
            session.ackedBytes = confirmed;
            session.lastActivityAt = System.currentTimeMillis();
        }
    }

    private void sendModelSyncPayload(Player player, byte[] encrypted) {
        // Model sync only runs for clients that initiated the YSM handshake, so deliver it raw
        // (bypass the ready filter) to avoid any chance of dropping sync chunks mid-transfer.
        sendRaw(player, modelSyncPacket(encrypted));
    }

    private static byte[] modelSyncPacket(byte[] encrypted) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream(encrypted.length + 1);
        inner.write(S2C_MODEL_SYNC);
        inner.writeBytes(encrypted);
        return wrap(inner.toByteArray());
    }

    private void relayAnimationExpression(Player sender, byte[] inner) {
        byte[] numbers = ClientPackets.animationExpression(inner);
        if (numbers == null) {
            warnRefused(sender, "an animation expression with a wrong length");
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_ANIMATION_EXPRESSION);
        writeVarInt(out, sender.getEntityId());
        out.writeBytes(numbers);
        byte[] payload = wrap(out.toByteArray());
        relay(sender, payload, budgetOf(sender).allowsSyncRelay(payload.length, Bukkit.getOnlinePlayers().size()));
    }

    private void relaySwitchModel(Player sender, byte[] inner) {
        int[] offset = {1};
        String modelId = readUtf(inner, offset);
        String textureId = readUtf(inner, offset);
        if (modelId == null || textureId == null) {
            return;
        }
        if (!isUsableModelName(listed, modelId, textureId)) {
            warnRefused(sender, "a model or texture name longer than " + ModelSwitchPacer.MAX_NAME_LENGTH + " characters");
        }
        PersistedPlayerState saved = persistedStates.get(sender.getUniqueId());
        Long restoring = restoreUntil.get(sender.getUniqueId());
        boolean keepsSaved = saved != null && saved.modelId != null && restoring != null && System.currentTimeMillis() < restoring && !saved.modelId.equals(modelId);
        if (keepsSaved || !mayWear(sender, modelId, textureId)) {
            answerModelSwitch(sender, ModelSwitchPacer.REFUSED);
            return;
        }
        ModelState worn = playerModels.get(sender.getUniqueId());
        if (worn != null && worn.modelId().equals(modelId) && saved != null && saved.modelId != null && !saved.modelId.equals(modelId)) {
            // Clients name what they wear at the end of each sync. This model was only put on the player until their own can be used
            // again, so it is no choice. The texture may be another one: a client that has not loaded the model does not know its textures.
            answerModelSwitch(sender, ModelSwitchPacer.REFUSED);
            return;
        }
        restoreUntil.remove(sender.getUniqueId());
        playerModels.put(sender.getUniqueId(), new ModelState(modelId, textureId));
        PersistedPlayerState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState());
        persisted.modelId = modelId;
        persisted.textureId = textureId;
        persisted.clientLocal = !isOnServer(modelId);
        savePlayerStates();
        answerModelSwitch(sender, ModelSwitchPacer.CHANGED);
    }

    /** Tells the clients about a model switch, now or, when the player switches too quickly, once for all switches until then. */
    private void answerModelSwitch(Player sender, int reason) {
        ModelSwitchPacer pacer = modelSwitches.computeIfAbsent(sender.getUniqueId(), id -> new ModelSwitchPacer());
        long delayMillis = pacer.request(reason);
        if (delayMillis == 0L) {
            sendModelSwitch(sender, pacer.take());
        } else if (delayMillis > 0L) {
            sender.getScheduler().runDelayed(this, task -> {
                int reasons = pacer.take();
                if (sender.isOnline()) {
                    sendModelSwitch(sender, reasons);
                }
            }, pacer::take, (delayMillis + 49L) / 50L);
        }
    }

    private void sendModelSwitch(Player sender, int reasons) {
        ModelState state = playerModels.get(sender.getUniqueId());
        if ((reasons & ModelSwitchPacer.CHANGED) == 0 || state == null) {
            replayPersistedState(sender, false);
            return;
        }
        broadcast(sender, wrap(buildSetModelPacket(sender.getEntityId(), state.modelId(), state.textureId(), "")), true);
        scheduleModelStateReplays(sender);
        tellNumbersAgain(sender);
    }

    /** Repeats the player's model a few times for clients that were not ready for it. Repeats still to come from an earlier call are dropped. */
    private void scheduleModelStateReplays(Player source) {
        List<ScheduledTask> replays = new ArrayList<>(MODEL_REPLAY_TICKS.length);
        for (long delayTicks : MODEL_REPLAY_TICKS) {
            ScheduledTask replay = source.getScheduler().runDelayed(this, task -> replayModelState(source), null, delayTicks);
            if (replay != null) {
                replays.add(replay);
            }
        }
        cancelAll(modelReplays.put(source.getUniqueId(), replays));
    }

    private static void cancelAll(List<ScheduledTask> tasks) {
        if (tasks != null) {
            tasks.forEach(ScheduledTask::cancel);
        }
    }

    private void replayModelState(Player source) {
        ModelState state = playerModels.get(source.getUniqueId());
        if (source.isOnline() && state != null) {
            broadcast(source, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), state.modelId(), state.textureId())), true);
            tellNumbersAgain(source);
        }
    }

    private void relayPlayAnimation(Player sender, byte[] inner) {
        int[] offset = {1};
        int animationIndex = readVarInt(inner, offset);
        String category = readUtf(inner, offset);
        if (animationIndex < 0) {
            relay(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), "")));
            return;
        }

        ModelState state = playerModels.get(sender.getUniqueId());
        if (state == null) {
            return;
        }
        ModelLibrary.AnimationCatalog catalog = animations.get(state.modelId());
        if (catalog == null) {
            return;
        }
        String animationKey = catalog.resolve(category, animationIndex);
        if (animationKey == null) {
            return;
        }
        ensureFollowerMuteState(sender);
        relay(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), animationKey)));
    }

    private void ensureFollowerMuteState(Player sender) {
        if (mutedAnimationFollowers.contains(sender.getUniqueId())) {
            relay(sender, wrap(buildJoinAnimationFollowPacket(sender.getEntityId(), true)));
        }
    }

    private void relaySwingArm(Player sender, byte[] inner) {
        int[] offset = {1};
        int hand = readVarInt(inner, offset);
        long now = sender.getWorld().getGameTime();
        Long previous = lastSwingTick.put(sender.getUniqueId(), now);
        if (previous != null && now - previous < 3L) {
            return;
        }
        sender.getScheduler().run(this, task -> {
            if (!sender.isOnline()) {
                return;
            }
            if (hand == 1) {
                sender.swingOffHand();
            } else {
                sender.swingMainHand();
            }
        }, null);
    }

    /** What everybody in the viewer's sight, and the viewer, look like now. Who comes into view later is told about then. */
    private void tellAboutAllInView(Player viewer) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            tellAbout(source, viewer, true);
        }
    }

    /** @param onlyInView not when the viewer does not see the player */
    private void tellAbout(Player source, Player viewer, boolean onlyInView) {
        source.getScheduler().run(this, task -> {
            if (!source.isOnline() || onlyInView && !source.getUniqueId().equals(viewer.getUniqueId()) && !source.isTrackedBy(viewer)) {
                return;
            }
            ModelState state = playerModels.get(source.getUniqueId());
            if (state != null) {
                send(viewer, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), state.modelId(), state.textureId())));
            }
            if (relayPlayerState) {
                send(viewer, wrap(buildPlayerState(source, true)));
            }
        }, null);
    }

    private void replayPersistedState(Player player) {
        replayPersistedState(player, true);
    }

    /** @param scriptsToAll false when only the player's own client has to be put back: up to 128 scripts, which the others have already run */
    private void replayPersistedState(Player player, boolean scriptsToAll) {
        PersistedPlayerState state = persistedStates.get(player.getUniqueId());
        if (state == null) {
            applyDefaultModel(player, true);
            return;
        }
        Listed now = listed;
        boolean deleted = state.modelId != null && !state.clientLocal && !now.has(state.modelId);
        boolean forNow = deleted && now.isMissingForNow(state.modelId);
        if (deleted && !forNow && !state.modelId.equals(defaultModelId)) {
            getLogger().info(player.getName() + " wore '" + state.modelId + "', which this server does not have any more; back to the default model");
        }
        if (state.modelId != null && state.textureId != null && !deleted && mayWear(now, player, state.modelId, state.textureId)) {
            playerModels.put(player.getUniqueId(), new ModelState(state.modelId, state.textureId));
            broadcast(player, wrap(buildSetModelPacket(player.getEntityId(), state.modelId, state.textureId, "")), true);
            scheduleModelStateReplays(player);
            tellNumbersAgain(player);
        } else {
            // An empty list says nothing, and the next one may be there by now. A permission that somebody has to make exact costs no choice either.
            applyDefaultModel(player, !forNow && !now.byId().isEmpty() && (deleted || !authNodes(now).isUnclear(state.modelId, player::hasPermission)));
        }
        for (String expression : state.expressions()) {
            byte[] payload = wrap(buildExecuteMolangPacket(player.getEntityId(), expression));
            if (scriptsToAll) {
                broadcast(player, payload, true);
            } else {
                send(player, payload);
            }
        }
        Map<String, Float> molangVars = state.molangVars();
        if (state.modelHashId != 0 && !molangVars.isEmpty()) {
            broadcast(player, wrap(buildMolangVarsPacket(player.getEntityId(), state.modelHashId, molangVars)), true);
        }
    }

    /** @param forGood also when the player comes back; false while their own model cannot be used for now */
    private void applyDefaultModel(Player player, boolean forGood) {
        if (defaultModelId == null || defaultModelId.isBlank() || defaultTextureId == null || defaultTextureId.isBlank()) {
            return;
        }
        if (!canUseModel(player, defaultModelId)) {
            return;
        }
        playerModels.put(player.getUniqueId(), new ModelState(defaultModelId, defaultTextureId));
        broadcast(player, wrap(buildSetModelPacket(player.getEntityId(), defaultModelId, defaultTextureId, "")), true);
        scheduleModelStateReplays(player);
        tellNumbersAgain(player);
        if (forGood) {
            PersistedPlayerState state = persistedStates.computeIfAbsent(player.getUniqueId(), id -> new PersistedPlayerState());
            state.modelId = defaultModelId;
            state.textureId = defaultTextureId;
            state.clientLocal = false;
            savePlayerStates();
        }
    }

    /** The file has parts that could not be read, and there is no copy of it yet. */
    private boolean stateCopyNeeded;
    /** The file is there, but it could not be opened. It is tried again until that works, and nothing is saved before. */
    private boolean statesUnread;
    /** It was taken away before it could be read. Whoever did that may bring it back, and then it counts. */
    private boolean statesMissed;
    /** What the file was like after it was written here, once it is missed. */
    private Object statesWritten;
    /** So long after its last change a file that is brought back is taken for whole. An upload may write it in place. */
    private static final long STATES_SETTLED_MILLIS = 3_000L;
    private volatile boolean closing;

    private void loadPlayerStates() {
        synchronized (stateFileLock) {
            flushPlayerStates();
            if (!statesChanged.get() && !statesAreBroughtBack()) { // else the file is older than what is known, because it could not be written, or not whole yet
                readPlayerStates(true);
            }
        }
    }

    /** @param instead what the file says counts more than what is known; else it only adds the players who are not known */
    private void readPlayerStates(boolean instead) {
        Path path = playerStatePath();
        if (Files.notExists(path)) {
            statesMissed |= statesUnread;
            statesUnread = false;
            if (instead) {
                persistedStates.clear();
            }
            return;
        }
        boolean own = statesMissed && !statesAreBroughtBack(); // written here: the one from before may still come
        if (statesMissed && !own) {
            statesChanged.set(true); // who came meanwhile may not be in it
        }
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(path);
            statesUnread = false;
            statesMissed = own;
        } catch (IOException e) {
            if (!statesUnread) {
                getLogger().warning(path + " cannot be read (" + e + "). It is tried again, and nothing is saved until then");
            }
            statesUnread = true;
            return;
        }
        // the states stay in place while the file is read: a player who joins meanwhile must not get the default model
        Set<UUID> before = new HashSet<>(persistedStates.keySet());
        Map<UUID, PersistedPlayerState> loaded = new HashMap<>();
        int dropped = 0;
        int unreadable = 0;
        try {
            String text = new String(bytes, StandardCharsets.UTF_8);
            unreadable += Arrays.equals(bytes, text.getBytes(StandardCharsets.UTF_8)) ? 0 : 1; // not all of it is text
            // entry by entry, so that what comes before a broken part is not lost with it
            var json = new com.google.gson.stream.JsonReader(new java.io.StringReader(text));
            json.beginObject();
            while (json.hasNext()) {
                String id = json.nextName();
                JsonElement value = JsonParser.parseReader(json);
                try {
                    PersistedPlayerState state = new PersistedPlayerState();
                    dropped += readPlayerState(value.getAsJsonObject(), state);
                    loaded.put(UUID.fromString(id), state);
                } catch (RuntimeException e) {
                    unreadable++;
                }
            }
            json.endObject();
        } catch (Exception e) {
            unreadable++;
            getLogger().warning("Failed to load persisted OpenYSM player states: " + e.getMessage());
        }
        boolean others = false;
        for (Map.Entry<UUID, PersistedPlayerState> entry : loaded.entrySet()) {
            // who joined before the file could be read: the default model was only put on them, anything else they chose
            others |= entry.getValue() != persistedStates.merge(entry.getKey(), entry.getValue(),
                    (known, stored) -> instead || known.modelId == null || known.modelId.equals(defaultModelId) ? stored : known);
        }
        if (instead && unreadable == 0) {
            before.removeAll(loaded.keySet());
            persistedStates.keySet().removeAll(before);
        }
        getLogger().info("Loaded " + loaded.size() + " persisted OpenYSM player states");
        if (dropped > 0) {
            getLogger().warning("Left out " + dropped + " stored molang scripts that are empty or longer than " + ClientPackets.MAX_EXPRESSION_LENGTH + " characters");
        }
        stateCopyNeeded = unreadable > 0 || others;
        try {
            keepDamagedStates();
        } catch (IOException e) {
            getLogger().warning(path + " is damaged and cannot be copied (" + e + "); nothing is saved until it can be");
        }
    }

    /** Returns how many scripts were left out. */
    private static int readPlayerState(JsonObject obj, PersistedPlayerState state) {
        int dropped = 0;
        if (obj.has("modelId")) state.modelId = obj.get("modelId").getAsString();
        if (obj.has("textureId")) state.textureId = obj.get("textureId").getAsString();
        if (obj.has("clientLocal")) state.clientLocal = obj.get("clientLocal").getAsBoolean();
        if (obj.has("modelHashId")) state.modelHashId = obj.get("modelHashId").getAsInt();
        if (obj.has("expressions") && obj.get("expressions").isJsonArray()) {
            for (JsonElement element : obj.getAsJsonArray("expressions")) {
                if (!state.addExpression(element.getAsString())) {
                    dropped++;
                }
            }
        }
        if (obj.has("molangVars") && obj.get("molangVars").isJsonObject()) {
            for (Map.Entry<String, JsonElement> var : obj.getAsJsonObject("molangVars").entrySet()) {
                state.putMolangVar(var.getKey(), var.getValue().getAsFloat());
            }
        }
        return dropped;
    }

    /** What could not be read is not written again, so it must stay somewhere. */
    private void keepDamagedStates() throws IOException {
        if (stateCopyNeeded) {
            Path copy = DamagedFile.keep(playerStatePath());
            stateCopyNeeded = false;
            getLogger().warning("player-states.json could not be read completely; it is kept as " + copy.getFileName());
        }
    }

    /** The states changed. They are written by {@link #flushPlayerStates} a little later, once for everything that changed until then. */
    private void savePlayerStates() {
        statesChanged.set(true);
    }

    private void flushPlayerStates() {
        synchronized (stateFileLock) {
            if (statesUnread || statesAreBroughtBack() && (closing || !statesAreStillComing())) {
                readPlayerStates(false);
            }
            if (!statesUnread && !statesAreBroughtBack() && statesChanged.getAndSet(false)) { // else the few players of now would take the place of all
                writePlayerStates();
            }
        }
    }

    private void writePlayerStates() {
        try {
            keepDamagedStates();
            Path path = playerStatePath();
            Files.createDirectories(path.getParent());
            JsonObject root = new JsonObject();
            for (Map.Entry<UUID, PersistedPlayerState> entry : persistedStates.entrySet()) {
                PersistedPlayerState state = entry.getValue();
                JsonObject obj = new JsonObject();
                if (state.modelId != null) obj.addProperty("modelId", state.modelId);
                if (state.textureId != null) obj.addProperty("textureId", state.textureId);
                if (state.clientLocal) obj.addProperty("clientLocal", true);
                obj.addProperty("modelHashId", state.modelHashId);
                JsonObject vars = new JsonObject();
                for (Map.Entry<String, Float> var : state.molangVars().entrySet()) {
                    vars.addProperty(var.getKey(), var.getValue());
                }
                obj.add("molangVars", vars);
                var expressions = new com.google.gson.JsonArray();
                for (String expression : state.expressions()) {
                    expressions.add(expression);
                }
                obj.add("expressions", expressions);
                root.add(entry.getKey().toString(), obj);
            }
            Path written = path.resolveSibling(path.getFileName() + ".tmp");
            Files.writeString(written, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
            Files.move(written, path, StandardCopyOption.REPLACE_EXISTING);
            statesWritten = statesMissed ? lookOfTheStateFile() : null;
        } catch (Exception e) {
            statesChanged.set(true); // tried again two seconds later
            long now = System.currentTimeMillis();
            if (now - lastSaveFailureLog > 60_000L) {
                lastSaveFailureLog = now;
                getLogger().warning("Failed to save persisted OpenYSM player states: " + e);
            }
        }
    }

    private boolean statesAreBroughtBack() {
        return statesMissed && Files.exists(playerStatePath()) && !lookOfTheStateFile().equals(statesWritten);
    }

    private boolean statesAreStillComing() {
        try {
            long age = System.currentTimeMillis() - Files.getLastModifiedTime(playerStatePath()).toMillis();
            return age >= 0L && age < STATES_SETTLED_MILLIS;
        } catch (IOException e) {
            return false;
        }
    }

    private Object lookOfTheStateFile() {
        try {
            var now = Files.readAttributes(playerStatePath(), java.nio.file.attribute.BasicFileAttributes.class);
            return Arrays.asList(now.size(), now.lastModifiedTime(), now.fileKey());
        } catch (IOException e) {
            return "";
        }
    }

    private Path playerStatePath() {
        return getDataFolder().toPath().resolve("player-states.json");
    }

    /** Flying, level, food and health of a player, as the clients of the others need them for animations. */
    private record Numbers(boolean flying, int level, int food, int health, int maxHealth) {
    }

    /** @param runsLeft so often the same numbers are not sent again */
    private record Told(Numbers numbers, int runsLeft) {
    }

    /** Tells those who see the player, and the player, when one of the numbers is not what they were told last. */
    private void tellChangedNumbers(Player source) {
        Numbers numbers = numbersOf(source);
        Told told = toldNumbers.get(source.getUniqueId());
        if (told != null && told.numbers.equals(numbers) && told.runsLeft > 0) {
            toldNumbers.replace(source.getUniqueId(), told, new Told(numbers, told.runsLeft - 1));
            return;
        }
        toldNumbers.put(source.getUniqueId(), new Told(numbers, quietRuns));
        sendToViewers(source, wrap(buildPlayerState(source, false)));
    }

    /** A client that puts a model on the player starts with all numbers at 0. */
    private void tellNumbersAgain(Player source) {
        toldNumbers.remove(source.getUniqueId());
    }

    /** For a client that lost what it was told; seldom, because nothing is known that would need it. */
    private void repeatModel(Player source) {
        ModelState state = playerModels.get(source.getUniqueId());
        if (state != null) {
            sendToViewers(source, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), state.modelId(), state.textureId())));
        }
    }

    private void sendToViewers(Player source, byte[] payload) {
        send(source, payload);
        for (Player viewer : source.getTrackedBy()) {
            send(viewer, payload);
        }
    }

    private void sendAllFollowerMuteStatesTo(Player target) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            if (mutedAnimationFollowers.contains(source.getUniqueId())) {
                send(target, wrap(buildJoinAnimationFollowPacket(source.getEntityId(), true)));
            }
        }
    }

    private Numbers numbersOf(Player player) {
        return new Numbers(player.isFlying(), player.getLevel(), player.getFoodLevel(), (int) Math.ceil(player.getHealth()), (int) Math.ceil(maxHealth(player)));
    }

    private byte[] buildPlayerState(Player player, boolean fullSync) {
        int flags = 2 | 8 | 16 | 32 | 64;
        if (fullSync) {
            flags |= 1;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_PLAYER_STATE);
        writeVarInt(out, player.getEntityId());
        writeShort(out, flags);
        Numbers numbers = numbersOf(player);
        out.write(numbers.flying() ? 1 : 0);
        writeVarInt(out, numbers.level());
        writeVarInt(out, numbers.food());
        writeVarInt(out, numbers.health());
        writeVarInt(out, numbers.maxHealth());
        return out.toByteArray();
    }

    private byte[] buildSetModelPacket(int entityId, String modelId, String textureId, String animationKey) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_SET_MODEL);
        writeVarInt(out, entityId);
        writeUtf(out, modelId);
        writeUtf(out, textureId);
        out.write(0);
        writePlayerAnimationState(out, entityId, animationKey, true);
        return out.toByteArray();
    }

    private byte[] buildSetModelPacketWithoutAnimation(int entityId, String modelId, String textureId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_SET_MODEL);
        writeVarInt(out, entityId);
        writeUtf(out, modelId);
        writeUtf(out, textureId);
        out.write(0);
        writeVarInt(out, entityId);
        writeShort(out, 1);
        return out.toByteArray();
    }

    private byte[] buildPlayerAnimationState(int entityId, String animationKey) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_PLAYER_STATE);
        writePlayerAnimationState(out, entityId, animationKey, false);
        return out.toByteArray();
    }

    private byte[] buildOwnedEntityModelPacket(int packetId, int entityId, String ownerModelId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(packetId);
        writeVarInt(out, entityId);
        writeModelCapabilityNbt(out, ownerModelId);
        return out.toByteArray();
    }

    private byte[] buildJoinAnimationFollowPacket(int entityId, boolean following) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_JOIN_ANIMATION_FOLLOW);
        writeVarInt(out, entityId);
        out.write(following ? 1 : 0);
        return out.toByteArray();
    }

    private static void writeModelCapabilityNbt(ByteArrayOutputStream out, String ownerModelId) {
        try {
            DataOutputStream data = new DataOutputStream(out);
            data.writeByte(10); // root compound
            data.writeByte(8);
            data.writeUTF("owner_model_id");
            data.writeUTF(ownerModelId);
            data.writeByte(1);
            data.writeUTF("initialized");
            data.writeByte(1);
            data.writeByte(10);
            data.writeUTF("molang_vars_server_bound");
            data.writeByte(0);
            data.writeByte(0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private void writePlayerAnimationState(ByteArrayOutputStream out, int entityId, String animationKey, boolean fullSync) {
        int flags = 2048;
        if (fullSync) {
            flags |= 1;
        }
        writeVarInt(out, entityId);
        writeShort(out, flags);
        writeUtf(out, animationKey);
    }

    private double maxHealth(Player player) {
        AttributeInstance attribute = player.getAttribute(Attribute.MAX_HEALTH);
        return attribute == null ? 20.0D : attribute.getValue();
    }

    private void sendVersionCheck(Player player) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_VERSION_CHECK);
        writeUtf(out, YSM_VERSION);
        writeUtf(out, "open_ysm:v1");
        out.write(allowUpload ? 1 : 0);
        sendRaw(player, wrap(out.toByteArray()));
    }

    private void broadcast(Player source, byte[] payload, boolean includeSelf) {
        for (Player target : Bukkit.getOnlinePlayers()) {
            if (!includeSelf && target.getUniqueId().equals(source.getUniqueId())) {
                continue;
            }
            send(target, payload);
        }
    }

    private void send(Player player, byte[] payload) {
        // Only deliver YSM payloads to clients that have completed the YSM handshake. Players
        // without the mod (or with a mod that intercepts the channel) would otherwise receive a
        // large unknown custom_payload and disconnect with a DecoderException.
        if (!ysmReadyClients.contains(player.getUniqueId())) {
            return;
        }
        sendRaw(player, payload);
    }

    /** Send a payload regardless of handshake state (used for the version-check handshake itself). */
    private void sendRaw(Player player, byte[] payload) {
        player.getScheduler().run(this, task -> {
            if (player.isOnline()) {
                player.sendPluginMessage(this, channel, payload);
            }
        }, null);
    }

    // ------------------------------------------------------------------ used by ModelUploadService

    void sendInner(Player player, byte[] inner) {
        send(player, wrap(inner));
    }

    byte[] serverKey() {
        return serverKey;
    }

    ModelSimilarityIndex similarityIndex() {
        return similarityIndex;
    }

    /**
     * Where a public model shows up in the model screen, as players see it: its folder (the pack's display
     * name when the folder has a ysm-pack.json) and the model's own name. Never a server path.
     */
    String uiLocation(ModelSimilarityIndex.Fingerprint model) {
        String id = model.modelId();
        int slash = id.lastIndexOf('/');
        if (slash <= 0) {
            return "「" + model.displayName() + "」";
        }
        String folder = id.substring(0, slash);
        List<String> parts = new ArrayList<>();
        String prefix = "";
        for (String segment : folder.split("/")) {
            prefix = prefix + segment + "/";
            parts.add(packDisplayName(prefix, segment));
        }
        return "「" + String.join(" › ", parts) + " › " + model.displayName() + "」";
    }

    private String packDisplayName(String packPath, String fallback) {
        for (PackEntry pack : modelPacks) {
            if (pack.path().equals(packPath)) {
                // Same rule as the client's ModelMetadataPresenter.getLocalizedString(pack, "name", pack.getName()),
                // for a zh_cn client: the locale's "name" key, else en_us's, else the raw name.
                Map<String, String> strings = pack.lang().get("zh_cn");
                if (strings == null) {
                    strings = pack.lang().get("en_us");
                }
                String name = strings == null ? pack.name() : strings.getOrDefault("name", pack.name());
                return name == null || name.isBlank() ? fallback : name;
            }
        }
        return fallback;
    }

    /** The id of an indexed model whose content has this sha256, or null. */
    String findModelIdBySha(String sha256) {
        long[] hashes = YsmCrypt.calculateModelHashes(sha256, serverKey);
        for (ServerModelEntry entry : serverModels) {
            if (entry.hash1() == hashes[0] && entry.hash2() == hashes[1]) {
                return entry.modelId();
            }
        }
        return null;
    }

    /**
     * Reloads models in the background after any reload already running, then runs {@code after} on the
     * global region thread. Several requests made while one is queued share a single reload.
     */
    void queueModelReload(Runnable after) {
        synchronized (queuedReloadLock) {
            queuedReload = true;
            if (after != null) {
                afterQueuedReload.add(after);
            }
        }
        modelReloadExecutor.execute(() -> {
            List<Runnable> callbacks;
            synchronized (queuedReloadLock) {
                if (!queuedReload) {
                    return;
                }
                queuedReload = false;
                callbacks = new ArrayList<>(afterQueuedReload);
                afterQueuedReload.clear();
            }
            try {
                reloadModelsAndCaches();
            } catch (Exception e) {
                if (!closing) { // stopped in the middle, as it has to be
                    getLogger().warning("OpenYSM queued model reload failed: " + e.getMessage());
                }
            }
            runGlobally(() -> callbacks.forEach(Runnable::run));
        });
    }

    /** As {@link #queueModelReload(Runnable)}, for a model file that has moved. If the server stops before the reload is through, {@link #onDisable} does the renaming. */
    void queueModelReload(String oldModelId, String newModelId, Runnable after) {
        MovedModel move = new MovedModel(oldModelId, newModelId);
        synchronized (movedModels) {
            movedModels.add(move);
        }
        queueModelReload(() -> {
            renameWornModel(oldModelId, newModelId);
            synchronized (movedModels) {
                movedModels.removeIf(one -> one == move); // only this one: the same model may have moved again
            }
            after.run();
        });
    }

    /** On the global region thread. While the plugin is being switched off there is no such thread any more, and nothing left to say to anybody. */
    private void runGlobally(Runnable run) {
        try {
            Bukkit.getGlobalRegionScheduler().run(this, task -> run.run());
        } catch (org.bukkit.plugin.IllegalPluginAccessException e) {
            if (isEnabled()) {
                throw e;
            }
        }
    }

    /** After a model file moved, keeps players who wear it on the same model under its new id. */
    void renameWornModel(String oldModelId, String newModelId) {
        boolean changed = false;
        for (Map.Entry<UUID, PersistedPlayerState> entry : persistedStates.entrySet()) {
            if (oldModelId.equals(entry.getValue().modelId)) {
                entry.getValue().modelId = newModelId;
                changed = true;
            }
        }
        for (Map.Entry<UUID, ModelState> entry : playerModels.entrySet()) {
            if (oldModelId.equals(entry.getValue().modelId())) {
                entry.setValue(new ModelState(newModelId, entry.getValue().textureId()));
                changed = true;
            }
        }
        if (changed) {
            savePlayerStates();
        }
    }

    /**
     * A model was deleted (e.g. a rejected upload someone was trying on): everyone wearing it, online or saved,
     * goes back to the default model. Without this an admin keeps the missing id (admins may use local models),
     * so they see the default model under the old name.
     */
    void resetWornModel(String modelId) {
        boolean changed = false;
        for (PersistedPlayerState state : persistedStates.values()) {
            if (modelId.equals(state.modelId)) {
                state.modelId = defaultModelId;
                state.textureId = defaultTextureId;
                changed = true;
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            ModelState worn = playerModels.get(player.getUniqueId());
            if (worn != null && modelId.equals(worn.modelId())) {
                player.getScheduler().run(this, task -> applyDefaultModel(player, true), null);
            }
        }
        if (changed) {
            savePlayerStates();
        }
    }

    private void reloadModelsAndCaches() {
        loadServerKey();
        List<PackEntry> packs = new ArrayList<>();
        for (String folder : List.of("built", "custom", "auth")) {
            loadPackEntries(ysmRoot.resolve(folder), folder.equals("auth"), packs);
        }
        List<ModelLibrary.Model> loaded = models.reload(serverKey);
        Map<String, ModelLibrary.AnimationCatalog> loadedAnimations = new HashMap<>();
        Map<String, Set<String>> loadedNames = new HashMap<>();
        Map<String, ServerModelEntry> byId = new HashMap<>();
        List<ServerModelEntry> entries = new ArrayList<>();
        for (ModelLibrary.Model model : loaded) {
            ServerModelEntry entry = new ServerModelEntry(model.id(), model.hash1(), model.hash2(), model.sum(), model.id().equals("misc/1_alex") || model.id().equals("misc/2_steve"),
                    model.kind() != ModelLibrary.Kind.PUBLIC, model.kind() == ModelLibrary.Kind.PENDING);
            entries.add(entry);
            byId.put(entry.modelId(), entry);
            if (model.animations() != null) {
                loadedAnimations.put(model.id(), model.animations());
            }
            if (!model.longTextureNames().isEmpty()) {
                loadedNames.put(model.id(), model.longTextureNames());
            }
        }
        modelPacks = List.copyOf(packs);
        animations = Map.copyOf(loadedAnimations);
        longTextureNames = Map.copyOf(loadedNames);
        serverModels = List.copyOf(entries);
        listed = new Listed(Map.copyOf(byId), models.gaps());
        modelIndexHash = calculateModelIndexHash(serverModels);
        similarityIndex.set(loaded.stream().map(ModelLibrary.Model::fingerprint).toList());
    }

    /** Once after each reading of the models that the start or an administrator asked for, not after every upload. */
    private String problemOfTheDefaultModel() {
        String model = defaultModelId;
        Listed now = listed;
        return rip.ysm.library.DefaultModel.problem(model, defaultTextureId, now.has(model), now.isMissingForNow(model), () -> models.texturesOf(model));
    }

    private boolean startModelReload(CommandSender sender, boolean resyncAfterReload) {
        if (!modelReloadRunning.compareAndSet(false, true)) {
            return false;
        }
        if (sender != null) {
            sender.sendMessage("OpenYSM bridge model reload started in background.");
        }
        modelReloadExecutor.execute(() -> {
            try {
                // Whoever joined while there was no list yet got none, and their client does not ask again.
                boolean resync = resyncAfterReload || serverModels.isEmpty();
                reloadModelsAndCaches();
                String problem = problemOfTheDefaultModel();
                if (problem != null) {
                    getLogger().warning("config.yml: " + problem);
                }
                if (resync) {
                    runGlobally(() -> {
                        resyncOnlinePlayers();
                        if (sender != null) {
                            sender.sendMessage("OpenYSM bridge reloaded. Online clients will resync changed models automatically.");
                        }
                        if (problem != null && sender instanceof Player) { // the console sees the log
                            sender.sendMessage("config.yml: " + problem);
                        }
                    });
                }
            } catch (Exception e) {
                if (!closing) {
                    getLogger().warning("OpenYSM bridge model reload failed: " + e.getMessage());
                }
                if (sender != null) {
                    runGlobally(() -> sender.sendMessage("OpenYSM bridge reload failed: " + e.getMessage()));
                }
            } finally {
                modelReloadRunning.set(false);
            }
        });
        return true;
    }

    private long calculateModelIndexHash(List<ServerModelEntry> entries) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(serverKey);
            for (ServerModelEntry entry : entries) {
                digest.update(entry.modelId().getBytes(StandardCharsets.UTF_8));
                ByteBuffer buf = ByteBuffer.allocate(17).order(ByteOrder.LITTLE_ENDIAN);
                buf.putLong(entry.hash1());
                buf.putLong(entry.hash2());
                buf.put((byte) (entry.auth() ? 1 : 0));
                digest.update(buf.array());
            }
            byte[] hash = digest.digest();
            long value = ByteBuffer.wrap(hash, 0, 8).order(ByteOrder.LITTLE_ENDIAN).getLong();
            return value == 0L ? 1L : value;
        } catch (Exception e) {
            return System.currentTimeMillis();
        }
    }

    private void loadServerKey() {
        serverKey = ServerKey.load(ysmRoot.resolve("cache").resolve("server_index"), hasServerKey ? serverKey : null, getLogger());
        hasServerKey = true;
    }

    private List<ServerModelEntry> allowedModels(Player player) {
        return serverModels.stream().filter(model -> canUseModel(player, model.modelId())).toList();
    }

    /**
     * The models of the last reload, and what was wrong with it. Whoever asks for both must look at the same one: in between, a model
     * that comes back would be neither in the list nor missing, and would be forgotten.
     */
    private record Listed(Map<String, ServerModelEntry> byId, ModelLibrary.Gaps gaps) {
        /** True as well while the list is empty (it is not read yet, or the folders cannot be read), and for the model that is part of the mod. */
        boolean has(String modelId) {
            return byId.isEmpty() || byId.containsKey(modelId) || modelId.equals("default");
        }

        boolean isMissingForNow(String modelId) {
            return !byId.containsKey(modelId) && gaps.isMissingForNow(modelId);
        }
    }

    private boolean isOnServer(String modelId) {
        return listed.has(modelId);
    }

    private boolean mayWear(Player player, String modelId, String textureId) {
        return mayWear(listed, player, modelId, textureId);
    }

    private boolean mayWear(Listed now, Player player, String modelId, String textureId) {
        return isUsableModelName(now, modelId, textureId) && canUseModel(now, player, modelId);
    }

    private boolean isUsableModelName(Listed now, String modelId, String textureId) {
        return (modelId.length() <= ModelSwitchPacer.MAX_NAME_LENGTH || now.byId().containsKey(modelId))
                && (textureId.length() <= ModelSwitchPacer.MAX_NAME_LENGTH || longTextureNames.getOrDefault(modelId, Set.of()).contains(textureId));
    }

    private boolean canUseModel(Player player, String modelId) {
        return canUseModel(listed, player, modelId);
    }

    private boolean canUseModel(Listed now, Player player, String modelId) {
        if (player.isOp() || player.hasPermission("openysm.*")) {
            return true;
        }
        ServerModelEntry model = now.byId().get(modelId);
        if (model == null) {
            return allowLocalModels || player.hasPermission("openysm.localmodel");
        }
        if (model.pending()) {
            return ModelUploadService.isReviewer(player);
        }
        if (!model.auth()) {
            return true;
        }
        return isPlayerAuthFolder(player, modelId) || authNodes(now).allow(modelId, player::hasPermission, getLogger()::warning);
    }

    private AuthNodes authNodes(Listed now) {
        AuthNodes nodes = authNodes;
        if (!nodes.isFor(now)) {
            nodes = new AuthNodes(now, now.byId().values().stream().filter(model -> model.auth() && !model.pending())
                    .map(ServerModelEntry::modelId).toList(), now.gaps().missingPrivate(), now.gaps().privateComplete(), unclearPermissions);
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
        return folder.equalsIgnoreCase(player.getName()) || folder.equalsIgnoreCase(player.getUniqueId().toString());
    }

    private void loadPackEntries(Path baseDir, boolean auth, List<PackEntry> loadedPacks) {
        ModelFolder.foldersIn(baseDir).forEach(path -> {
            Path icon = path.resolve("ysm-pack.png");
            Path json = path.resolve("ysm-pack.json");
            if (!Files.isRegularFile(icon) && !Files.isRegularFile(json)) {
                return;
            }
            String packPath = baseDir.relativize(path).toString().replace('\\', '/') + "/";
            byte[] iconData = null;
            int width = 0;
            int height = 0;
            String name = "";
            String description = "";
            Map<String, Map<String, String>> lang = new HashMap<>();
            try {
                if (Files.isRegularFile(json)) {
                    JsonObject root = JsonParser.parseString(Files.readString(json, StandardCharsets.UTF_8)).getAsJsonObject();
                    if (root.has("name")) name = root.get("name").getAsString();
                    if (root.has("description")) description = root.get("description").getAsString();
                    JsonObject langRoot = root.getAsJsonObject("lang");
                    if (langRoot != null) {
                        for (Map.Entry<String, JsonElement> langEntry : langRoot.entrySet()) {
                            if (!langEntry.getValue().isJsonObject()) continue;
                            Map<String, String> translations = new HashMap<>();
                            for (Map.Entry<String, JsonElement> translation : langEntry.getValue().getAsJsonObject().entrySet()) {
                                translations.put(translation.getKey(), translation.getValue().getAsString());
                            }
                            lang.put(langEntry.getKey(), translations);
                        }
                    }
                }
                if (Files.isRegularFile(icon)) {
                    iconData = Files.readAllBytes(icon);
                    int[] size = pngSize(iconData);
                    width = size[0];
                    height = size[1];
                }
            } catch (Exception ignored) {
            }
            loadedPacks.add(new PackEntry(packPath, iconData, width, height, name, description, lang, auth));
        });
    }

    private static int[] pngSize(byte[] data) {
        if (data == null || data.length < 24 || (data[0] & 0xFF) != 0x89 || data[1] != 0x50 || data[2] != 0x4E || data[3] != 0x47) {
            return new int[]{0, 0};
        }
        int width = ((data[16] & 0xFF) << 24) | ((data[17] & 0xFF) << 16) | ((data[18] & 0xFF) << 8) | (data[19] & 0xFF);
        int height = ((data[20] & 0xFF) << 24) | ((data[21] & 0xFF) << 16) | ((data[22] & 0xFF) << 8) | (data[23] & 0xFF);
        return new int[]{width, height};
    }

    static byte[] wrap(byte[] inner) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, inner.length);
        out.writeBytes(inner);
        return out.toByteArray();
    }

    private static byte[] unwrap(byte[] data) {
        int[] offset = {0};
        int length = readVarInt(data, offset);
        if (length < 0 || data.length - offset[0] < length) {
            return null;
        }
        return Arrays.copyOfRange(data, offset[0], offset[0] + length);
    }

    static int readVarInt(byte[] data, int[] offset) {
        int value = 0;
        int shift = 0;
        for (int i = 0; i < 5 && offset[0] < data.length; i++) {
            int b = data[offset[0]++] & 0xFF;
            value |= (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        return -1;
    }

    static long readVarLong(byte[] data, int[] offset) {
        long value = 0L;
        int shift = 0;
        for (int i = 0; i < 10 && offset[0] < data.length; i++) {
            int b = data[offset[0]++] & 0xFF;
            value |= (long) (b & 0x7F) << shift;
            if ((b & 0x80) == 0) {
                return value;
            }
            shift += 7;
        }
        return -1L;
    }

    private static void skipGarbageHeader(byte[] data, int[] offset) {
        int garbageLen = data[offset[0]++] & 0x7F;
        offset[0]++;
        offset[0] += garbageLen;
    }

    static String readUtf(byte[] data, int[] offset) {
        int length = readVarInt(data, offset);
        if (length < 0 || data.length - offset[0] < length) {
            return null;
        }
        String value = new String(data, offset[0], length, StandardCharsets.UTF_8);
        offset[0] += length;
        return value;
    }

    static int readUnsignedByte(byte[] data, int[] offset) {
        if (offset[0] >= data.length) {
            return -1;
        }
        return data[offset[0]++] & 0xFF;
    }

    static int readInt(byte[] data, int[] offset) {
        if (data.length - offset[0] < 4) {
            return 0;
        }
        int value = ((data[offset[0]] & 0xFF) << 24)
                | ((data[offset[0] + 1] & 0xFF) << 16)
                | ((data[offset[0] + 2] & 0xFF) << 8)
                | (data[offset[0] + 3] & 0xFF);
        offset[0] += 4;
        return value;
    }

    static float readFloat(byte[] data, int[] offset) {
        return Float.intBitsToFloat(readInt(data, offset));
    }

    static void writeUtf(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    private static void writeByteArray(ByteArrayOutputStream out, byte[] data) {
        if (data == null || data.length == 0) {
            writeVarInt(out, 0);
            return;
        }
        writeVarInt(out, data.length);
        out.writeBytes(data);
    }

    private static void writeShort(ByteArrayOutputStream out, int value) {
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeInt(ByteArrayOutputStream out, int value) {
        out.write((value >>> 24) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write(value & 0xFF);
    }

    private static void writeFloat(ByteArrayOutputStream out, float value) {
        writeInt(out, Float.floatToIntBits(value));
    }

    static void writeVarLong(ByteArrayOutputStream out, long value) {
        while ((value & -128L) != 0L) {
            out.write((int) (value & 127L) | 128);
            value >>>= 7;
        }
        out.write((int) value);
    }

    private static void writeGarbageHeader(ByteArrayOutputStream out, int garbageLen, byte[] garbageData) {
        out.write(garbageLen | 0x80);
        out.write(0);
        out.writeBytes(garbageData);
    }

    private static byte[] randomBytes(Random random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & -128) != 0) {
            out.write(value & 127 | 128);
            value >>>= 7;
        }
        out.write(value);
    }

    private record ModelState(String modelId, String textureId) {
    }

    private record ServerModelEntry(String modelId, long hash1, long hash2, byte[] sum, boolean customSkin, boolean auth, boolean pending) {
    }

    private record PackEntry(String path, byte[] iconData, int iconWidth, int iconHeight, String name, String description, Map<String, Map<String, String>> lang, boolean auth) {
        /** A folder of private models is nobody's business who gets none of them: its name and its cover say whose they are. */
        boolean isFor(List<ServerModelEntry> allowed) {
            return !auth || allowed.stream().anyMatch(model -> model.modelId().startsWith(path));
        }
    }

    private static final class SyncSession {
        private final Random random = new Random();
        private final long startedAt = System.currentTimeMillis();
        private volatile long lastActivityAt = startedAt;
        private volatile ModelTransfers.Download download;
        /** How much of a file is in each piece that is ready to go out. The steps of a download follow each other. */
        private final java.util.Queue<Integer> pieceSizes = new java.util.concurrent.ConcurrentLinkedQueue<>();
        private volatile boolean ackMode;
        private volatile long sentBytes;
        private volatile long ackedBytes;
        private final byte[] clientKey = new byte[56];
        /** Cache file names of the models in the index this session sent; the only ones it may request. */
        private volatile Set<String> indexedFiles = Set.of();
        private byte[] key1;
        private byte[] clientNextKey;
        private int step;
        private int unreadable;

        private SyncSession() {
            new Random(114514).nextBytes(clientKey);
        }

        /** The client is busy with it: until its answers stay out for too long, and always while it gets models. */
        private boolean isRunning(long now) {
            ModelTransfers.Download running = download;
            return running != null ? !running.ended() : step > 0 && now - lastActivityAt < SYNC_SESSION_STALE_MILLIS;
        }
    }
}
