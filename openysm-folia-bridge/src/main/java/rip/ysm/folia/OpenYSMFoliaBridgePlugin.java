package rip.ysm.folia;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.GsonBuilder;
import com.elfmcys.yesstevemodel.resource.YSMBinaryDeserializer;
import com.elfmcys.yesstevemodel.resource.YSMBinarySerializer;
import com.elfmcys.yesstevemodel.resource.YSMFolderDeserializer;
import com.elfmcys.yesstevemodel.resource.pojo.RawYsmModel;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerChatEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.projectiles.ProjectileSource;

import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import rip.ysm.security.YSMByteBuf;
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
    /** An ack-capable client that confirms nothing for this long gets the rest unpaced, as before. */
    private static final long SYNC_ACK_STALL_MILLIS = 20_000L;
    private static final int S2C_VERSION_CHECK = 51;
    private static final int C2S_VERSION_CHECK = 52;
    private static final long JOIN_MODEL_SYNC_DELAY_TICKS = 40L;
    private static final long RELOAD_MODEL_SYNC_DELAY_TICKS = 80L;
    private static final long MANUAL_MODEL_RESYNC_COOLDOWN_MILLIS = 30_000L;
    private static final long MODEL_SYNC_REQUEST_DEBOUNCE_MILLIS = 10_000L;
    private static final long MODEL_SYNC_BYTES_PER_SECOND = 200L * 1024L * 1024L;

    private final Map<UUID, byte[]> lastModelSync = new ConcurrentHashMap<>();
    private final Map<UUID, ModelState> playerModels = new ConcurrentHashMap<>();
    private final Map<UUID, PersistedPlayerState> persistedStates = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastSwingTick = new ConcurrentHashMap<>();
    private final Map<UUID, Long> restoreUntil = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastManualModelResync = new ConcurrentHashMap<>();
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
    private volatile Map<String, AnimationCatalog> animations = Map.of();
    private volatile Map<String, ServerModelEntry> serverModelById = Map.of();
    private volatile List<ServerModelEntry> serverModels = List.of();
    private volatile List<PackEntry> modelPacks = List.of();
    private final ExecutorService modelReloadExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Folia-Model-Reload");
        thread.setDaemon(true);
        return thread;
    });
    private final ExecutorService modelSyncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "OpenYSM-Folia-Model-Sync");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean modelReloadRunning = new AtomicBoolean(false);
    private final Object queuedReloadLock = new Object();
    private boolean queuedReload;
    private final List<Runnable> afterQueuedReload = new ArrayList<>();
    private final ModelUploadService uploads = new ModelUploadService(this);
    private final Object modelSyncBandwidthLock = new Object();
    private long modelSyncWindowStartedAt = System.nanoTime();
    private long modelSyncBytesInWindow;
    private byte[] serverKey = new byte[56];
    private String channel;
    private boolean allowUpload;
    private boolean relayModelSync;
    private boolean relayAnimationExpression;
    private boolean relaySwingArm;
    private boolean relayPlayerState;
    private boolean sendVersionOnJoin;
    private boolean allowLocalModels;
    private String defaultModelId;
    private String defaultTextureId;
    private long playerStateIntervalTicks;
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
        if (relayPlayerState && playerStateIntervalTicks > 0L) {
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> broadcastAllPlayerStates(false), 40L, playerStateIntervalTicks);
        }
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> broadcastAllModelStates(), 100L, 200L);
        Bukkit.getGlobalRegionScheduler().runAtFixedRate(this, task -> checkStalledModelSyncs(), 100L, 100L);
        getLogger().info("OpenYSM Folia bridge enabled on channel " + channel);
    }

    @Override
    public void onDisable() {
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this);
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(this);
        savePlayerStates();
        uploads.shutdown();
        modelReloadExecutor.shutdownNow();
        modelSyncExecutor.shutdownNow();
        lastModelSync.clear();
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
        serverModelById = Map.of();
        serverModels = List.of();
        modelPacks = List.of();
    }

    private void reloadLocalConfig() {
        channel = getConfig().getString("channel", "yes_steve_model:2_6_0");
        allowUpload = getConfig().getBoolean("allow-upload", false);
        relayModelSync = getConfig().getBoolean("relay-model-sync", true);
        relayAnimationExpression = getConfig().getBoolean("relay-animation-expression", true);
        relaySwingArm = getConfig().getBoolean("relay-swing-arm", true);
        relayPlayerState = getConfig().getBoolean("relay-player-state", true);
        sendVersionOnJoin = getConfig().getBoolean("send-version-on-join", true);
        allowLocalModels = getConfig().getBoolean("allow-local-models", false);
        defaultModelId = getConfig().getString("default-model-id", "misc/1_alex");
        defaultTextureId = getConfig().getString("default-texture-id", "tartaric_acid");
        playerStateIntervalTicks = Math.max(0L, getConfig().getLong("player-state-interval-ticks", 10L));
        uploads.reloadConfig(getConfig());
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
        reloadConfig();
        reloadLocalConfig();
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

    @EventHandler
    public void onPlayerChatCommand(AsyncPlayerChatEvent event) {
        String message = event.getMessage().trim();
        String[] parts = message.split("\\s+");
        if (parts.length == 0 || !isOpenYsmCommand(parts[0])) {
            return;
        }
        event.setCancelled(true);
        Player player = event.getPlayer();
        String[] args = Arrays.copyOfRange(parts, 1, parts.length);
        player.getScheduler().run(this, task -> handleOpenYsmCommand(player, "openysm", args), null);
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
        boolean busy = active != null && active.step > 0 && now - active.lastActivityAt < SYNC_SESSION_STALE_MILLIS;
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
            replayKnownModels(player);
            if (relayPlayerState) {
                sendAllPlayerStatesTo(player, true);
            }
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
            replayKnownModels(player);
            if (relayPlayerState) {
                sendAllPlayerStatesTo(player, true);
            }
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
        ModelState model = playerModels.get(player.getUniqueId());
        if (model != null) {
            PersistedPlayerState state = persistedStates.computeIfAbsent(player.getUniqueId(), id -> new PersistedPlayerState());
            state.modelId = model.modelId();
            state.textureId = model.textureId();
            savePlayerStates();
        }
        restoreUntil.remove(player.getUniqueId());
        lastModelSyncRequest.remove(player.getUniqueId());
        ysmClientReadyAt.remove(player.getUniqueId());
        ysmClientLastSeenAt.remove(player.getUniqueId());
        ysmReadyClients.remove(player.getUniqueId());
        ysmNoResponseWarned.remove(player.getUniqueId());
        syncSessions.remove(player.getUniqueId());
        resyncScheduled.remove(player.getUniqueId());
        lastResyncAt.remove(player.getUniqueId());
        syncAckClients.remove(player.getUniqueId());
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
        replayKnownModels(player);
        if (relayPlayerState) {
            sendAllPlayerStatesTo(player, true);
            broadcastAllPlayerStates(true);
        }
    }

    @EventHandler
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

    @EventHandler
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
                    ModelUploadService.C2S_UPLOAD_FINISH, ModelUploadService.C2S_REVIEW -> uploads.handlePacket(sender, packetId, inner);
            default -> {
            }
        }
    }

    private void resyncPlayer(Player player) {
        long now = System.currentTimeMillis();
        Long last = lastManualModelResync.get(player.getUniqueId());
        if (last != null && now - last < MANUAL_MODEL_RESYNC_COOLDOWN_MILLIS) {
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
            scheduleModelSync(player, 1L);
            replayKnownModels(player);
            if (relayPlayerState) {
                sendAllPlayerStatesTo(player, true);
            }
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
        broadcast(sender, wrap(buildJoinAnimationFollowPacket(sender.getEntityId(), following)), true);
    }

    private void relayPlayAnimationByName(Player sender, byte[] inner) {
        int[] offset = {1};
        String animationKey = readUtf(inner, offset);
        if (animationKey == null) {
            return;
        }
        ensureFollowerMuteState(sender);
        broadcast(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), animationKey)), true);
    }

    private void relayExecuteMolang(Player sender, byte[] inner) {
        int[] offset = {1};
        String expression = readUtf(inner, offset);
        int entityId = readVarInt(inner, offset);
        if (expression == null || entityId < 0) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_EXECUTE_MOLANG);
        writeVarInt(out, 1);
        writeVarInt(out, entityId);
        writeUtf(out, expression);
        broadcast(sender, wrap(out.toByteArray()), false);
        PersistedPlayerState state = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState());
        state.expressions.add(expression);
        trimExpressions(state);
        savePlayerStates();
    }

    private void relayCompleteFeedback(Player sender, byte[] inner) {
        int[] offset = {1};
        int modelHashId = readInt(inner, offset);
        int entityId = readVarInt(inner, offset);
        int count = readUnsignedByte(inner, offset);
        if (entityId < 0 || count < 0) {
            return;
        }
        List<MolangValue> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            String key = readUtf(inner, offset);
            float value = readFloat(inner, offset);
            if (key != null && !key.isEmpty()) {
                values.add(new MolangValue(key, value));
            }
        }
        if (values.isEmpty()) {
            return;
        }
        PersistedPlayerState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState());
        persisted.modelHashId = modelHashId;
        for (MolangValue value : values) {
            persisted.molangVars.put(value.key(), value.value());
        }
        savePlayerStates();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_PLAYER_STATE);
        writeVarInt(out, entityId);
        writeShort(out, 4096);
        writeInt(out, modelHashId);
        writeVarInt(out, values.size());
        for (MolangValue value : values) {
            writeUtf(out, value.key());
            writeFloat(out, value.value());
        }
        broadcast(sender, wrap(out.toByteArray()), true);
    }

    private void relayModelSync(Player sender, byte[] inner) {
        byte[] relayed = Arrays.copyOf(inner, inner.length);
        relayed[0] = (byte) S2C_MODEL_SYNC;
        byte[] wrapped = wrap(relayed);
        lastModelSync.put(sender.getUniqueId(), wrapped);
        broadcast(sender, wrapped, false);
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
        if (existing != null && existing.step > 0 && existing.step < 4
                && System.currentTimeMillis() - existing.lastActivityAt < SYNC_SESSION_STALE_MILLIS) {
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
            getLogger().info("Skipped OpenYSM model sync request for " + player.getName() + " due to debounce");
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
                List<String> requested = new ArrayList<>();
                for (int i = 0; i < count; i++) {
                    long hash1 = readVarLong(decrypted, offset);
                    long hash2 = readVarLong(decrypted, offset);
                    requested.add(String.format("%016x%016x", hash1, hash2));
                }
                session.step = 3;
                session.lastActivityAt = System.currentTimeMillis();
                sendRequestedModelChunks(player, session, requested);
            }
        } catch (Exception e) {
            getLogger().warning("YSM model sync error for " + player.getName() + ": " + e.getMessage());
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

        writeVarInt(payload, modelPacks.size());
        for (PackEntry pack : modelPacks) {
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
        YsmCrypto.EncryptedPacket result = YsmCrypto.encrypt(payload.toByteArray(), session.clientNextKey, false);
        sendModelSyncPayload(player, result.data());
    }

    private void sendRequestedModelChunks(Player player, SyncSession session, List<String> requested) {
        session.outgoing = new java.util.ArrayDeque<>(requested);
        session.ackMode = syncAckClients.contains(player.getUniqueId());
        session.lastActivityAt = System.currentTimeMillis();
        modelSyncExecutor.execute(() -> pumpModelChunks(player, session));
    }

    /**
     * Sends model chunks on the shared sync thread. For clients that ack, it stops once
     * {@link #SYNC_ACK_WINDOW_BYTES} are unconfirmed and continues when an ack arrives, so it never waits here
     * and one slow player cannot hold up the others. Old clients get everything at once, as before.
     */
    private void pumpModelChunks(Player player, SyncSession session) {
        if (session.finished || syncSessions.get(player.getUniqueId()) != session) {
            return;
        }
        Path cacheDir = Path.of("config", "yes_steve_model", "cache", "server");
        try {
            while (player.isOnline()) {
                if (session.ackMode && session.sentBytes - session.ackedBytes >= SYNC_ACK_WINDOW_BYTES) {
                    return;
                }
                if (session.fileData == null || session.fileOffset >= session.fileData.length) {
                    String fileName = session.outgoing.poll();
                    if (fileName == null) {
                        break;
                    }
                    session.fileData = null;
                    Path file = cacheDir.resolve(fileName);
                    if (!Files.isRegularFile(file)) {
                        continue;
                    }
                    try {
                        byte[] data = Files.readAllBytes(file);
                        int chunkCount = Math.max(1, (data.length + 30720 - 1) / 30720);
                        session.chunkSize = Math.max(1, (data.length + chunkCount - 1) / chunkCount);
                        session.fileHash1 = Long.parseUnsignedLong(fileName.substring(0, 16), 16);
                        session.fileHash2 = Long.parseUnsignedLong(fileName.substring(16, 32), 16);
                        session.fileName = fileName;
                        session.fileOffset = 0;
                        session.fileData = data;
                    } catch (Exception e) {
                        getLogger().warning("Failed to read YSM cache " + fileName + " for " + player.getName() + ": " + e.getMessage());
                        continue;
                    }
                    if (session.fileData.length == 0) {
                        session.fileData = null;
                        continue;
                    }
                }
                byte[] fileData = session.fileData;
                int offset = session.fileOffset;
                int length = Math.min(session.chunkSize, fileData.length - offset);
                int garbageLen = 16 + session.random.nextInt(48);
                ByteArrayOutputStream payload = new ByteArrayOutputStream();
                writeGarbageHeader(payload, garbageLen, randomBytes(session.random, garbageLen));
                writeVarInt(payload, 5);
                writeVarLong(payload, session.fileHash1);
                writeVarLong(payload, session.fileHash2);
                writeVarInt(payload, fileData.length);
                writeVarInt(payload, offset);
                writeVarInt(payload, length);
                payload.write(fileData, offset, length);
                byte[] encrypted;
                try {
                    encrypted = YsmCrypto.encrypt(payload.toByteArray(), session.key1, false).data();
                } catch (Exception e) {
                    getLogger().warning("Failed to send YSM cache " + session.fileName + " to " + player.getName() + ": " + e.getMessage());
                    session.fileData = null;
                    continue;
                }
                throttleModelSync(encrypted.length);
                sendModelSyncPayload(player, encrypted);
                session.fileOffset = offset + length;
                session.sentBytes += length;
                session.lastActivityAt = System.currentTimeMillis();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        session.finished = true;
        syncSessions.remove(player.getUniqueId(), session);
        player.getScheduler().runDelayed(this, delayed -> replayPersistedState(player), null, 40L);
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
        if (session == null || session.outgoing == null || session.finished) {
            return;
        }
        modelSyncExecutor.execute(() -> {
            long confirmed = Math.min(received, session.sentBytes);
            if (confirmed > session.ackedBytes) {
                session.ackedBytes = confirmed;
                session.lastActivityAt = System.currentTimeMillis();
            }
            pumpModelChunks(player, session);
        });
    }

    /** Ack-capable clients that stopped confirming: send them the rest unpaced, like an old client. */
    private void checkStalledModelSyncs() {
        long now = System.currentTimeMillis();
        for (Map.Entry<UUID, SyncSession> entry : syncSessions.entrySet()) {
            SyncSession session = entry.getValue();
            if (session.ackMode && session.outgoing != null && !session.finished && now - session.lastActivityAt > SYNC_ACK_STALL_MILLIS) {
                Player player = Bukkit.getPlayer(entry.getKey());
                if (player == null) {
                    continue;
                }
                modelSyncExecutor.execute(() -> {
                    if (session.ackMode && !session.finished) {
                        session.ackMode = false;
                        getLogger().warning("No model sync acks from " + player.getName() + " for " + SYNC_ACK_STALL_MILLIS / 1000
                                + " s; sending the rest unpaced");
                        pumpModelChunks(player, session);
                    }
                });
            }
        }
    }

    private void throttleModelSync(int bytes) throws InterruptedException {
        synchronized (modelSyncBandwidthLock) {
            while (true) {
                long now = System.nanoTime();
                long elapsed = now - modelSyncWindowStartedAt;
                if (elapsed >= 1_000_000_000L) {
                    modelSyncWindowStartedAt = now;
                    modelSyncBytesInWindow = 0L;
                }
                if (modelSyncBytesInWindow + bytes <= MODEL_SYNC_BYTES_PER_SECOND) {
                    modelSyncBytesInWindow += bytes;
                    return;
                }
                long sleepMillis = Math.max(1L, (1_000_000_000L - elapsed) / 1_000_000L);
                modelSyncBandwidthLock.wait(sleepMillis);
            }
        }
    }

    private void sendModelSyncPayload(Player player, byte[] encrypted) {
        ByteArrayOutputStream inner = new ByteArrayOutputStream();
        inner.write(C2S_MODEL_SYNC - 1); // S2C_MODEL_SYNC = 1
        inner.writeBytes(encrypted);
        // Model sync only runs for clients that initiated the YSM handshake, so deliver it raw
        // (bypass the ready filter) to avoid any chance of dropping sync chunks mid-transfer.
        sendRaw(player, wrap(inner.toByteArray()));
    }

    private void relayAnimationExpression(Player sender, byte[] inner) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(S2C_ANIMATION_EXPRESSION);
        writeVarInt(out, sender.getEntityId());
        out.writeBytes(Arrays.copyOfRange(inner, 1, inner.length));
        broadcast(sender, wrap(out.toByteArray()), true);
    }

    private void relaySwitchModel(Player sender, byte[] inner) {
        int[] offset = {1};
        String modelId = readUtf(inner, offset);
        String textureId = readUtf(inner, offset);
        if (modelId == null || textureId == null) {
            return;
        }
        PersistedPlayerState saved = persistedStates.get(sender.getUniqueId());
        Long restoring = restoreUntil.get(sender.getUniqueId());
        if (saved != null && saved.modelId != null && restoring != null && System.currentTimeMillis() < restoring && !saved.modelId.equals(modelId)) {
            replayPersistedState(sender);
            return;
        }
        if (!canUseModel(sender, modelId)) {
            replayPersistedState(sender);
            return;
        }
        restoreUntil.remove(sender.getUniqueId());
        playerModels.put(sender.getUniqueId(), new ModelState(modelId, textureId));
        PersistedPlayerState persisted = persistedStates.computeIfAbsent(sender.getUniqueId(), id -> new PersistedPlayerState());
        persisted.modelId = modelId;
        persisted.textureId = textureId;
        savePlayerStates();
        byte[] payload = wrap(buildSetModelPacket(sender.getEntityId(), modelId, textureId, ""));
        broadcast(sender, payload, true);
        scheduleModelStateReplays(sender, modelId, textureId);
    }

    private void scheduleModelStateReplays(Player source, String modelId, String textureId) {
        scheduleModelStateReplay(source, modelId, textureId, 20L);
        scheduleModelStateReplay(source, modelId, textureId, 60L);
        scheduleModelStateReplay(source, modelId, textureId, 140L);
    }

    private void scheduleModelStateReplay(Player source, String modelId, String textureId, long delayTicks) {
        source.getScheduler().runDelayed(this, task -> {
            if (!source.isOnline()) {
                return;
            }
            ModelState current = playerModels.get(source.getUniqueId());
            if (current == null || !current.modelId().equals(modelId) || !current.textureId().equals(textureId)) {
                return;
            }
            broadcast(source, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), modelId, textureId)), true);
        }, null, delayTicks);
    }

    private void relayPlayAnimation(Player sender, byte[] inner) {
        int[] offset = {1};
        int animationIndex = readVarInt(inner, offset);
        String category = readUtf(inner, offset);
        if (animationIndex < 0) {
            broadcast(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), "")), true);
            return;
        }

        ModelState state = playerModels.get(sender.getUniqueId());
        if (state == null) {
            return;
        }
        AnimationCatalog catalog = animations.get(state.modelId());
        if (catalog == null) {
            return;
        }
        String animationKey = catalog.resolve(category, animationIndex);
        if (animationKey == null) {
            return;
        }
        ensureFollowerMuteState(sender);
        broadcast(sender, wrap(buildPlayerAnimationState(sender.getEntityId(), animationKey)), true);
    }

    private void ensureFollowerMuteState(Player sender) {
        if (mutedAnimationFollowers.contains(sender.getUniqueId())) {
            broadcast(sender, wrap(buildJoinAnimationFollowPacket(sender.getEntityId(), true)), true);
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

    private void replayKnownModels(Player target) {
        for (byte[] payload : lastModelSync.values()) {
            send(target, payload);
        }
        for (Player source : Bukkit.getOnlinePlayers()) {
            ModelState state = playerModels.get(source.getUniqueId());
            if (state != null) {
                send(target, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), state.modelId(), state.textureId())));
            }
        }
    }

    private void replayPersistedState(Player player) {
        PersistedPlayerState state = persistedStates.get(player.getUniqueId());
        if (state == null) {
            applyDefaultModel(player);
            return;
        }
        if (state.modelId != null && state.textureId != null && canUseModel(player, state.modelId)) {
            playerModels.put(player.getUniqueId(), new ModelState(state.modelId, state.textureId));
            broadcast(player, wrap(buildSetModelPacket(player.getEntityId(), state.modelId, state.textureId, "")), true);
            scheduleModelStateReplays(player, state.modelId, state.textureId);
        } else {
            applyDefaultModel(player);
        }
        for (String expression : state.expressions) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(S2C_EXECUTE_MOLANG);
            writeVarInt(out, 1);
            writeVarInt(out, player.getEntityId());
            writeUtf(out, expression);
            broadcast(player, wrap(out.toByteArray()), true);
        }
        if (state.modelHashId != 0 && !state.molangVars.isEmpty()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(S2C_PLAYER_STATE);
            writeVarInt(out, player.getEntityId());
            writeShort(out, 4096);
            writeInt(out, state.modelHashId);
            writeVarInt(out, state.molangVars.size());
            for (Map.Entry<String, Float> entry : state.molangVars.entrySet()) {
                writeUtf(out, entry.getKey());
                writeFloat(out, entry.getValue());
            }
            broadcast(player, wrap(out.toByteArray()), true);
        }
    }

    private void applyDefaultModel(Player player) {
        if (defaultModelId == null || defaultModelId.isBlank() || defaultTextureId == null || defaultTextureId.isBlank()) {
            return;
        }
        if (!canUseModel(player, defaultModelId)) {
            return;
        }
        playerModels.put(player.getUniqueId(), new ModelState(defaultModelId, defaultTextureId));
        PersistedPlayerState state = persistedStates.computeIfAbsent(player.getUniqueId(), id -> new PersistedPlayerState());
        state.modelId = defaultModelId;
        state.textureId = defaultTextureId;
        broadcast(player, wrap(buildSetModelPacket(player.getEntityId(), defaultModelId, defaultTextureId, "")), true);
        scheduleModelStateReplays(player, defaultModelId, defaultTextureId);
        savePlayerStates();
    }

    private void loadPlayerStates() {
        persistedStates.clear();
        Path path = playerStatePath();
        if (!Files.isRegularFile(path)) {
            return;
        }
        try {
            JsonObject root = JsonParser.parseString(Files.readString(path, StandardCharsets.UTF_8)).getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : root.entrySet()) {
                UUID uuid = UUID.fromString(entry.getKey());
                JsonObject obj = entry.getValue().getAsJsonObject();
                PersistedPlayerState state = new PersistedPlayerState();
                if (obj.has("modelId")) state.modelId = obj.get("modelId").getAsString();
                if (obj.has("textureId")) state.textureId = obj.get("textureId").getAsString();
                if (obj.has("modelHashId")) state.modelHashId = obj.get("modelHashId").getAsInt();
                if (obj.has("expressions") && obj.get("expressions").isJsonArray()) {
                    for (JsonElement element : obj.getAsJsonArray("expressions")) {
                        state.expressions.add(element.getAsString());
                    }
                }
                if (obj.has("molangVars") && obj.get("molangVars").isJsonObject()) {
                    for (Map.Entry<String, JsonElement> var : obj.getAsJsonObject("molangVars").entrySet()) {
                        state.molangVars.put(var.getKey(), var.getValue().getAsFloat());
                    }
                }
                persistedStates.put(uuid, state);
            }
            getLogger().info("Loaded " + persistedStates.size() + " persisted OpenYSM player states");
        } catch (Exception e) {
            getLogger().warning("Failed to load persisted OpenYSM player states: " + e.getMessage());
        }
    }

    private void savePlayerStates() {
        try {
            Path path = playerStatePath();
            Files.createDirectories(path.getParent());
            JsonObject root = new JsonObject();
            for (Map.Entry<UUID, PersistedPlayerState> entry : persistedStates.entrySet()) {
                PersistedPlayerState state = entry.getValue();
                JsonObject obj = new JsonObject();
                if (state.modelId != null) obj.addProperty("modelId", state.modelId);
                if (state.textureId != null) obj.addProperty("textureId", state.textureId);
                obj.addProperty("modelHashId", state.modelHashId);
                JsonObject vars = new JsonObject();
                for (Map.Entry<String, Float> var : state.molangVars.entrySet()) {
                    vars.addProperty(var.getKey(), var.getValue());
                }
                obj.add("molangVars", vars);
                var expressions = new com.google.gson.JsonArray();
                for (String expression : state.expressions) {
                    expressions.add(expression);
                }
                obj.add("expressions", expressions);
                root.add(entry.getKey().toString(), obj);
            }
            Files.writeString(path, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
        } catch (Exception e) {
            getLogger().warning("Failed to save persisted OpenYSM player states: " + e.getMessage());
        }
    }

    private Path playerStatePath() {
        return getDataFolder().toPath().resolve("player-states.json");
    }

    private static void trimExpressions(PersistedPlayerState state) {
        while (state.expressions.size() > 128) {
            state.expressions.remove(0);
        }
    }

    private void broadcastAllPlayerStates(boolean fullSync) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            byte[] payload = wrap(buildPlayerState(source, fullSync));
            broadcast(source, payload, true);
        }
    }

    private void broadcastAllModelStates() {
        for (Player source : Bukkit.getOnlinePlayers()) {
            ModelState state = playerModels.get(source.getUniqueId());
            if (state != null) {
                broadcast(source, wrap(buildSetModelPacketWithoutAnimation(source.getEntityId(), state.modelId(), state.textureId())), true);
            }
        }
    }

    private void sendAllPlayerStatesTo(Player target, boolean fullSync) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            send(target, wrap(buildPlayerState(source, fullSync)));
        }
    }

    private void sendAllFollowerMuteStatesTo(Player target) {
        for (Player source : Bukkit.getOnlinePlayers()) {
            if (mutedAnimationFollowers.contains(source.getUniqueId())) {
                send(target, wrap(buildJoinAnimationFollowPacket(source.getEntityId(), true)));
            }
        }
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
        out.write(player.isFlying() ? 1 : 0);
        writeVarInt(out, player.getLevel());
        writeVarInt(out, player.getFoodLevel());
        writeVarInt(out, (int) Math.ceil(player.getHealth()));
        writeVarInt(out, (int) Math.ceil(maxHealth(player)));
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

    private void reloadAnimationCatalog() {
        Map<String, AnimationCatalog> loadedAnimations = new HashMap<>();
        List<PackEntry> loadedPacks = new ArrayList<>();
        Path ysmConfig = Path.of("config", "yes_steve_model");
        loadAnimationCatalog(ysmConfig.resolve("built"), loadedAnimations, loadedPacks);
        loadAnimationCatalog(ysmConfig.resolve("custom"), loadedAnimations, loadedPacks);
        loadAnimationCatalog(ysmConfig.resolve("auth"), loadedAnimations, loadedPacks);
        animations = Map.copyOf(loadedAnimations);
        modelPacks = List.copyOf(loadedPacks);
        getLogger().info("Loaded " + animations.size() + " OpenYSM animation catalogs");
    }

    // ------------------------------------------------------------------ used by ModelUploadService

    void sendInner(Player player, byte[] inner) {
        send(player, wrap(inner));
    }

    RawYsmModel readModel(Path path) throws Exception {
        return readRawModel(path);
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
                getLogger().warning("OpenYSM queued model reload failed: " + e.getMessage());
            }
            Bukkit.getGlobalRegionScheduler().run(this, task -> callbacks.forEach(Runnable::run));
        });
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
                player.getScheduler().run(this, task -> applyDefaultModel(player), null);
            }
        }
        if (changed) {
            savePlayerStates();
        }
    }

    private void reloadModelsAndCaches() {
        loadServerKey();
        reloadAnimationCatalog();
        generateServerCaches();
        reloadServerModelIndex();
        getLogger().info("Indexed " + animations.size() + " OpenYSM animation catalogs");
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
                reloadModelsAndCaches();
                if (resyncAfterReload) {
                    Bukkit.getGlobalRegionScheduler().run(this, task -> {
                        resyncOnlinePlayers();
                        if (sender != null) {
                            sender.sendMessage("OpenYSM bridge reloaded. Online clients will resync changed models automatically.");
                        }
                    });
                }
            } catch (Exception e) {
                getLogger().warning("OpenYSM bridge model reload failed: " + e.getMessage());
                if (sender != null) {
                    Bukkit.getGlobalRegionScheduler().run(this, task -> sender.sendMessage("OpenYSM bridge reload failed: " + e.getMessage()));
                }
            } finally {
                modelReloadRunning.set(false);
            }
        });
        return true;
    }

    private void generateServerCaches() {
        Path cacheDir = Path.of("config", "yes_steve_model", "cache", "server");
        Properties manifest = loadServerCacheManifest();
        try {
            Files.createDirectories(cacheDir);
        } catch (IOException e) {
            getLogger().warning("Failed to create YSM server cache directory: " + e.getMessage());
            return;
        }
        int generated = 0;
        generated += generateServerCaches(Path.of("config", "yes_steve_model", "built"), cacheDir, manifest);
        generated += generateServerCaches(Path.of("config", "yes_steve_model", "custom"), cacheDir, manifest);
        generated += generateServerCaches(Path.of("config", "yes_steve_model", "auth"), cacheDir, manifest);
        generated += generateServerCaches(ModelUploadService.REVIEW_DIR, cacheDir, manifest);
        saveServerCacheManifest(manifest);
        if (generated > 0) {
            getLogger().info("Generated/updated " + generated + " OpenYSM server cache files");
        }
    }

    private int generateServerCaches(Path baseDir, Path cacheDir, Properties manifest) {
        if (!Files.isDirectory(baseDir)) {
            return 0;
        }
        int[] count = {0};
        try (Stream<Path> stream = Files.walk(baseDir)) {
            stream.filter(this::isModelSource).sorted(Comparator.comparing(path -> baseDir.relativize(path).toString().replace('\\', '/'))).forEach(path -> {
                try {
                    String key = sourceManifestKey(baseDir, path);
                    long[] cachedHashes = getManifestHashes(manifest, key, path);
                    if (cachedHashes != null) {
                        Path cacheFile = cacheDir.resolve(String.format("%016x%016x", cachedHashes[0], cachedHashes[1]));
                        if (Files.isRegularFile(cacheFile)) {
                            byte[] existing = Files.readAllBytes(cacheFile);
                            if (YsmCrypt.verifyServerCache(existing, cachedHashes[0], cachedHashes[1])) {
                                return;
                            }
                        }
                    }
                    RawYsmModel raw = readRawModel(path);
                    if (raw == null || raw.properties == null || raw.properties.sha256 == null || raw.properties.sha256.isEmpty()) {
                        return;
                    }
                    long[] hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256, serverKey);
                    String cacheName = String.format("%016x%016x", hashes[0], hashes[1]);
                    Path cacheFile = cacheDir.resolve(cacheName);
                    if (Files.isRegularFile(cacheFile)) {
                        byte[] existing = Files.readAllBytes(cacheFile);
                        if (YsmCrypt.verifyServerCache(existing, hashes[0], hashes[1])) {
                            return;
                        }
                    }
                    byte[] encryptedCache;
                    try (YSMByteBuf serialized = YSMBinarySerializer.serialize(raw, 32, true)) {
                        io.netty.buffer.ByteBuf buf = serialized.getRawBuf();
                        if (buf.hasArray()) {
                            encryptedCache = YsmCrypt.encryptServerCache(buf.array(), buf.arrayOffset() + buf.readerIndex(), buf.readableBytes(), serverKey, hashes[0], hashes[1]);
                        } else {
                            encryptedCache = YsmCrypt.encryptServerCache(serialized.toArray(), serverKey, hashes[0], hashes[1]);
                        }
                    }
                    Files.write(cacheFile, encryptedCache);
                    rememberSourceHashes(manifest, key, path, hashes[0], hashes[1]);
                    count[0]++;
                } catch (Exception e) {
                    getLogger().warning("Failed to generate YSM cache for " + path + ": " + e.getMessage());
                }
            });
        } catch (IOException e) {
            getLogger().warning("Failed to scan YSM models in " + baseDir + ": " + e.getMessage());
        }
        return count[0];
    }

    private boolean isModelSource(Path path) {
        String name = path.getFileName().toString();
        if (name.equals("ysm.json")) {
            return true;
        }
        return Files.isRegularFile(path) && name.endsWith(".ysm");
    }

    private RawYsmModel readRawModel(Path path) throws Exception {
        if (path.getFileName().toString().equals("ysm.json")) {
            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(path.getParent())) {
                return deserializer.deserialize();
            }
        }
        byte[] raw = Files.readAllBytes(path);
        int ysmCryptoVersion = ysmCryptoVersion(raw);
        if (ysmCryptoVersion == 1 || ysmCryptoVersion == 2) {
            try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(readLegacyYsmFiles(raw, ysmCryptoVersion))) {
                return deserializer.deserialize();
            }
        }
        if (ysmCryptoVersion == 3) {
            byte[] decrypted = YsmCrypt.decryptYsmFile(raw);
            try (YSMBinaryDeserializer deserializer = new YSMBinaryDeserializer(decrypted)) {
                RawYsmModel model = deserializer.deserializeKeepOpen();
                deserializer.parseYSMFooter(model);
                return model;
            }
        }
        try (YSMFolderDeserializer deserializer = new YSMFolderDeserializer(readZipFiles(raw))) {
            return deserializer.deserialize();
        }
    }

    private int ysmCryptoVersion(byte[] data) {
        if (data.length >= 8 && data[0] == (byte) 0xEF && data[1] == (byte) 0xBB && data[2] == (byte) 0xBF
                && data[3] == 0x59 && data[4] == 0x53 && data[5] == 0x47 && data[6] == 0x50) {
            return 3;
        }
        if (data.length >= 8 && data[0] == 0x59 && data[1] == 0x53 && data[2] == 0x47 && data[3] == 0x50) {
            int version = readBigEndianInt(data, 4);
            if (version == 1 || version == 2) {
                return version;
            }
        }
        return -1;
    }

    private Map<String, byte[]> readLegacyYsmFiles(byte[] data, int version) throws Exception {
        if (data.length < 24) {
            return Map.of();
        }
        byte[] expectedMd5 = Arrays.copyOfRange(data, 8, 24);
        byte[] payload = Arrays.copyOfRange(data, 24, data.length);
        if (!Arrays.equals(expectedMd5, MessageDigest.getInstance("MD5").digest(payload))) {
            return Map.of();
        }
        Map<String, byte[]> files = new HashMap<>();
        int[] offset = {0};
        while (offset[0] < payload.length) {
            LegacyFile file = version == 1 ? readLegacyFileV1(payload, offset) : readLegacyFileV2(payload, offset);
            files.put(file.name().replace('\\', '/'), file.data());
        }
        return files;
    }

    private LegacyFile readLegacyFileV1(byte[] payload, int[] offset) throws Exception {
        String name = readLegacyString(payload, offset);
        int size = readLegacyInt(payload, offset);
        byte[] key = readLegacyBytes(payload, offset, 16);
        byte[] iv = readLegacyBytes(payload, offset, 16);
        byte[] encrypted = readLegacyBytes(payload, offset, size);
        return new LegacyFile(name, inflate(aesDecrypt(new SecretKeySpec(key, "AES"), new IvParameterSpec(iv), encrypted)));
    }

    private LegacyFile readLegacyFileV2(byte[] payload, int[] offset) throws Exception {
        String name = new String(Base64.getDecoder().decode(readLegacyBytes(payload, offset, readLegacyInt(payload, offset))), StandardCharsets.UTF_8);
        int fileSize = readLegacyInt(payload, offset);
        int keySize = readLegacyInt(payload, offset);
        byte[] encryptedKey = readLegacyBytes(payload, offset, keySize);
        byte[] iv = readLegacyBytes(payload, offset, 16);
        byte[] encrypted = readLegacyBytes(payload, offset, fileSize);
        byte[] md5 = MessageDigest.getInstance("MD5").digest(encrypted);
        Random random = new Random(toLong(md5));
        byte[] keyFromMd5 = new byte[16];
        random.nextBytes(keyFromMd5);
        byte[] key = aesDecrypt(new SecretKeySpec(keyFromMd5, "AES"), new IvParameterSpec(iv), encryptedKey);
        return new LegacyFile(name, inflate(aesDecrypt(new SecretKeySpec(key, "AES"), new IvParameterSpec(iv), encrypted)));
    }

    private byte[] aesDecrypt(SecretKey key, IvParameterSpec iv, byte[] encrypted) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/CBC/PKCS5Padding");
        cipher.init(Cipher.DECRYPT_MODE, key, iv);
        return cipher.doFinal(encrypted);
    }

    private byte[] inflate(byte[] input) throws DataFormatException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[1024];
        Inflater inflater = new Inflater();
        inflater.setInput(input);
        while (!inflater.finished()) {
            int read = inflater.inflate(buffer);
            if (read == 0 && inflater.needsInput()) {
                break;
            }
            out.write(buffer, 0, read);
        }
        inflater.end();
        return out.toByteArray();
    }

    private String readLegacyString(byte[] payload, int[] offset) {
        return new String(readLegacyBytes(payload, offset, readLegacyInt(payload, offset)), StandardCharsets.UTF_8);
    }

    private byte[] readLegacyBytes(byte[] payload, int[] offset, int length) {
        byte[] bytes = Arrays.copyOfRange(payload, offset[0], offset[0] + length);
        offset[0] += length;
        return bytes;
    }

    private int readLegacyInt(byte[] payload, int[] offset) {
        int value = readBigEndianInt(payload, offset[0]);
        offset[0] += 4;
        return value;
    }

    private int readBigEndianInt(byte[] data, int offset) {
        return ((data[offset] & 0xFF) << 24) | ((data[offset + 1] & 0xFF) << 16) | ((data[offset + 2] & 0xFF) << 8) | (data[offset + 3] & 0xFF);
    }

    private long toLong(byte[] bytes) {
        long value = 0L;
        for (byte b : bytes) {
            value = (value << 8) + (b & 0xFFL);
        }
        return value;
    }

    private Map<String, byte[]> readZipFiles(byte[] raw) throws IOException {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(raw))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (!entry.isDirectory()) {
                    files.put(entry.getName().replace('\\', '/'), zip.readAllBytes());
                }
                zip.closeEntry();
            }
        }
        return files;
    }

    private void reloadServerModelIndex() {
        loadServerKey();
        List<ServerModelEntry> loadedModels = new ArrayList<>();
        Map<String, ServerModelEntry> loadedModelById = new HashMap<>();
        List<ModelIdEntry> modelIds = new ArrayList<>();
        modelIds.addAll(loadModelIds(Path.of("config", "yes_steve_model", "built"), false));
        modelIds.addAll(loadModelIds(Path.of("config", "yes_steve_model", "custom"), false));
        modelIds.addAll(loadModelIds(Path.of("config", "yes_steve_model", "auth"), true));
        // Uploads waiting for review: ids are "待审核/<file>.ysm", visible to reviewers only.
        List<ModelIdEntry> pendingIds = loadModelIds(ModelUploadService.REVIEW_DIR, true);
        Set<String> pendingIdSet = new java.util.HashSet<>();
        for (ModelIdEntry pendingId : pendingIds) {
            if (pendingId.id().startsWith(ModelUploadService.PENDING_FOLDER + "/")) {
                modelIds.add(pendingId);
                pendingIdSet.add(pendingId.id());
            }
        }
        int missing = 0;
        for (ModelIdEntry modelId : modelIds) {
            if (!modelId.hasCache()) {
                missing++;
                continue;
            }
            long hash1 = modelId.hash1();
            long hash2 = modelId.hash2();
            ServerModelEntry entry = new ServerModelEntry(modelId.id(), hash1, hash2, modelId.id().equals("misc/1_alex") || modelId.id().equals("misc/2_steve"), modelId.auth(),
                    pendingIdSet.contains(modelId.id()));
            loadedModels.add(entry);
            loadedModelById.put(entry.modelId(), entry);
        }
        if (missing > 0) {
            getLogger().warning("Found " + missing + " model definitions without usable server cache hashes. Those models will be hidden until cache generation succeeds.");
        }
        serverModels = List.copyOf(loadedModels);
        serverModelById = Map.copyOf(loadedModelById);
        modelIndexHash = calculateModelIndexHash(serverModels);
        getLogger().info("Indexed " + serverModels.size() + " OpenYSM server model cache entries");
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
        Path index = Path.of("config", "yes_steve_model", "cache", "server_index");
        try {
            JsonObject json = JsonParser.parseString(Files.readString(index, StandardCharsets.UTF_8)).getAsJsonObject();
            byte[] key = Base64.getDecoder().decode(json.get("server_key").getAsString());
            if (key.length == 56) {
                serverKey = key;
                return;
            }
        } catch (Exception e) {
            getLogger().warning("Failed to read YSM server key, generating a stable replacement: " + e.getMessage());
        }
        try {
            byte[] key = new byte[56];
            new SecureRandom().nextBytes(key);
            JsonObject json = new JsonObject();
            json.addProperty("server_key", Base64.getEncoder().encodeToString(key));
            Files.createDirectories(index.getParent());
            Files.writeString(index, new GsonBuilder().setPrettyPrinting().create().toJson(json), StandardCharsets.UTF_8);
            serverKey = key;
        } catch (Exception e) {
            getLogger().warning("Failed to write generated YSM server key: " + e.getMessage());
        }
    }

    private Properties loadServerCacheManifest() {
        Properties properties = new Properties();
        Path path = Path.of("config", "yes_steve_model", "cache", "server_manifest.properties");
        if (!Files.isRegularFile(path)) {
            return properties;
        }
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        } catch (Exception e) {
            getLogger().warning("Failed to read YSM server cache manifest: " + e.getMessage());
        }
        return properties;
    }

    private void saveServerCacheManifest(Properties properties) {
        Path path = Path.of("config", "yes_steve_model", "cache", "server_manifest.properties");
        try {
            Files.createDirectories(path.getParent());
            try (var writer = Files.newBufferedWriter(path, StandardCharsets.UTF_8)) {
                properties.store(writer, "OpenYSM server cache manifest");
            }
        } catch (Exception e) {
            getLogger().warning("Failed to save YSM server cache manifest: " + e.getMessage());
        }
    }

    private static String sourceManifestKey(Path baseDir, Path path) {
        String root = baseDir.getFileName() == null ? "models" : baseDir.getFileName().toString();
        return root + "/" + baseDir.relativize(path).toString().replace('\\', '/');
    }

    private static long[] getManifestHashes(Properties properties, String key, Path path) {
        try {
            String prefix = key + ".";
            String size = properties.getProperty(prefix + "size");
            String modified = properties.getProperty(prefix + "modified");
            String hash1 = properties.getProperty(prefix + "hash1");
            String hash2 = properties.getProperty(prefix + "hash2");
            if (size == null || modified == null || hash1 == null || hash2 == null) {
                return null;
            }
            if (Long.parseLong(size) != Files.size(path) || Long.parseLong(modified) != Files.getLastModifiedTime(path).toMillis()) {
                return null;
            }
            return new long[]{Long.parseUnsignedLong(hash1, 16), Long.parseUnsignedLong(hash2, 16)};
        } catch (Exception e) {
            return null;
        }
    }

    private static void rememberSourceHashes(Properties properties, String key, Path path, long hash1, long hash2) throws IOException {
        String prefix = key + ".";
        properties.setProperty(prefix + "size", Long.toString(Files.size(path)));
        properties.setProperty(prefix + "modified", Long.toString(Files.getLastModifiedTime(path).toMillis()));
        properties.setProperty(prefix + "hash1", Long.toUnsignedString(hash1, 16));
        properties.setProperty(prefix + "hash2", Long.toUnsignedString(hash2, 16));
    }

    private List<ModelIdEntry> loadModelIds(Path baseDir, boolean auth) {
        List<ModelIdEntry> ids = new ArrayList<>();
        if (!Files.isDirectory(baseDir)) {
            return ids;
        }
        Properties manifest = loadServerCacheManifest();
        try (var stream = Files.walk(baseDir)) {
            stream.filter(path -> path.getFileName().toString().equals("ysm.json") || path.getFileName().toString().endsWith(".ysm"))
                    .sorted(Comparator.comparing(path -> baseDir.relativize(path).toString().replace('\\', '/')))
                    .forEach(path -> {
                        String rel = baseDir.relativize(path).toString().replace('\\', '/');
                        String id = path.getFileName().toString().equals("ysm.json") ? rel.substring(0, Math.max(0, rel.length() - "ysm.json".length() - 1)) : rel;
                        try {
                            String key = sourceManifestKey(baseDir, path);
                            long[] manifestHashes = getManifestHashes(manifest, key, path);
                            if (manifestHashes != null) {
                                Path cacheFile = Path.of("config", "yes_steve_model", "cache", "server", String.format("%016x%016x", manifestHashes[0], manifestHashes[1]));
                                if (Files.isRegularFile(cacheFile)) {
                                    ids.add(new ModelIdEntry(id, auth, manifestHashes[0], manifestHashes[1], true));
                                    return;
                                }
                            }
                            RawYsmModel raw = readRawModel(path);
                            if (raw == null || raw.properties == null || raw.properties.sha256 == null || raw.properties.sha256.isEmpty()) {
                                ids.add(new ModelIdEntry(id, auth, 0L, 0L, false));
                                return;
                            }
                            long[] hashes = YsmCrypt.calculateModelHashes(raw.properties.sha256, serverKey);
                            Path cacheFile = Path.of("config", "yes_steve_model", "cache", "server", String.format("%016x%016x", hashes[0], hashes[1]));
                            rememberSourceHashes(manifest, key, path, hashes[0], hashes[1]);
                            ids.add(new ModelIdEntry(id, auth, hashes[0], hashes[1], Files.isRegularFile(cacheFile)));
                        } catch (Exception e) {
                            getLogger().warning("Failed to index YSM model " + path + ": " + e.getMessage());
                            ids.add(new ModelIdEntry(id, auth, 0L, 0L, false));
                        }
                    });
        } catch (IOException e) {
            getLogger().warning("Failed to index YSM model ids in " + baseDir + ": " + e.getMessage());
        }
        saveServerCacheManifest(manifest);
        return ids;
    }

    private List<ServerModelEntry> allowedModels(Player player) {
        return serverModels.stream().filter(model -> canUseModel(player, model.modelId())).toList();
    }

    private boolean canUseModel(Player player, String modelId) {
        if (player.isOp() || player.hasPermission("openysm.*")) {
            return true;
        }
        ServerModelEntry model = serverModelById.get(modelId);
        if (model == null) {
            return allowLocalModels || player.hasPermission("openysm.localmodel");
        }
        if (model.pending()) {
            return ModelUploadService.isReviewer(player);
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
        return folder.equalsIgnoreCase(player.getName()) || folder.equalsIgnoreCase(player.getUniqueId().toString());
    }

    private List<String> preferredCacheOrder(Path cacheDir) {
        List<String> preferred = List.of(
                "70898770b732f71971786d353d41d586", "a3edeb8a959bbb537620e79848d0caad", "cd95836b259b370e8126fb00d9cebd1e", "62227379580c8499840d0e48d4995f3d", "ec31d6b8416cea668d6eb72fa3ad3f4e",
                "b8d17f61ad9377e9859fbe300fc7cd88", "3be1c9315974f3c61b28a6b10da1406e", "b688bcd5aa2a8abd4fe651c8d226d107", "6393463d2d7c955b6eca437f4abe47a0", "7013fa8c3c5fa7955ac251ac9136a7e2",
                "95e3dcfcbeb757710216a9ce3fb0054e", "d933ac02bf5f85c70cc0b80279e2d930", "0eb7902d1c9d68cb8b8977eccc23c7a6", "a4b421f9cbba9480f99378077e991560", "20e1fdfa3d3b00213285b011d8a30a6f",
                "81d3c004f43bee71e2fb95eb16ad720d", "21bc60ef20812ae3ad50753b46d4dd44", "4bc6e169d8e7a90e5b2066b0c5a657ac", "553fc8eb48a06324d5f4a3356c849f70", "5914ebb26021c97893d124cd8550d5f8",
                "ffa520c1f2994787479c5177d42e35b4", "40e942c5a37bb6bae1293ac64af7e899", "6700eb002015d8eaddf40cae5bb9f3c1", "b1ae16af0abd206f132bd83b144530f9", "a5e01fa2ae8bd64e0660daaae1c88047",
                "e0bf3432984236d9b2709e4da43f7828", "e7c960c451a27d2615a78d67badb5582"
        );
        if (!Files.isDirectory(cacheDir)) {
            return List.of();
        }
        List<String> existing = new ArrayList<>();
        try (var stream = Files.list(cacheDir)) {
            List<String> names = stream.filter(Files::isRegularFile).map(path -> path.getFileName().toString()).toList();
            for (String name : preferred) {
                if (names.contains(name)) {
                    existing.add(name);
                }
            }
            if (existing.size() != names.size()) {
                names.stream().sorted().filter(name -> !existing.contains(name)).forEach(existing::add);
            }
        } catch (IOException e) {
            getLogger().warning("Failed to index YSM server cache: " + e.getMessage());
        }
        return existing;
    }

    private void loadAnimationCatalog(Path baseDir, Map<String, AnimationCatalog> loadedAnimations, List<PackEntry> loadedPacks) {
        if (!Files.isDirectory(baseDir)) {
            return;
        }
        try (var stream = Files.walk(baseDir)) {
            loadPackEntries(baseDir, loadedPacks);
            stream.filter(this::isModelSource)
                    .sorted(Comparator.comparing(path -> baseDir.relativize(path).toString().replace('\\', '/')))
                    .forEach(path -> {
                        String rel = baseDir.relativize(path).toString().replace('\\', '/');
                        String id = path.getFileName().toString().equals("ysm.json") ? rel.substring(0, Math.max(0, rel.length() - "ysm.json".length() - 1)) : rel;
                        try {
                            loadAnimationCatalog(id, readRawModel(path), loadedAnimations);
                        } catch (Exception e) {
                            getLogger().warning("Failed to read YSM animation catalog " + path + ": " + e.getMessage());
                        }
                    });
        } catch (IOException e) {
            getLogger().warning("Failed to scan YSM models in " + baseDir + ": " + e.getMessage());
        }
    }

    private void loadPackEntries(Path baseDir, List<PackEntry> loadedPacks) {
        try (var stream = Files.walk(baseDir)) {
            stream.filter(Files::isDirectory).filter(path -> !path.equals(baseDir)).forEach(path -> {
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
                loadedPacks.add(new PackEntry(packPath, iconData, width, height, name, description, lang));
            });
        } catch (IOException ignored) {
        }
    }

    private static int[] pngSize(byte[] data) {
        if (data == null || data.length < 24 || (data[0] & 0xFF) != 0x89 || data[1] != 0x50 || data[2] != 0x4E || data[3] != 0x47) {
            return new int[]{0, 0};
        }
        int width = ((data[16] & 0xFF) << 24) | ((data[17] & 0xFF) << 16) | ((data[18] & 0xFF) << 8) | (data[19] & 0xFF);
        int height = ((data[20] & 0xFF) << 24) | ((data[21] & 0xFF) << 16) | ((data[22] & 0xFF) << 8) | (data[23] & 0xFF);
        return new int[]{width, height};
    }

    private void loadAnimationCatalog(Path baseDir, Path ysmJson) {
        try {
            JsonObject root = JsonParser.parseString(Files.readString(ysmJson, StandardCharsets.UTF_8)).getAsJsonObject();
            JsonObject properties = root.getAsJsonObject("properties");
            if (properties == null) {
                return;
            }
            String modelId = baseDir.relativize(ysmJson.getParent()).toString().replace('\\', '/');
            AnimationCatalog catalog = new AnimationCatalog();
            JsonObject extra = properties.getAsJsonObject("extra_animation");
            if (extra != null) {
                for (Map.Entry<String, JsonElement> entry : extra.entrySet()) {
                    catalog.defaultAnimations.add(entry.getKey());
                }
            }
            JsonElement classifyElement = properties.get("extra_animation_classify");
            if (classifyElement != null && classifyElement.isJsonArray()) {
                for (JsonElement element : classifyElement.getAsJsonArray()) {
                    if (!element.isJsonObject()) {
                        continue;
                    }
                    JsonObject object = element.getAsJsonObject();
                    String key = object.has("key") ? object.get("key").getAsString() : object.has("id") ? object.get("id").getAsString() : null;
                    JsonObject value = object.has("value") && object.get("value").isJsonObject() ? object.getAsJsonObject("value") : object.has("value_map") && object.get("value_map").isJsonObject() ? object.getAsJsonObject("value_map") : null;
                    if (key != null && value != null) {
                        List<String> keys = new ArrayList<>();
                        for (Map.Entry<String, JsonElement> entry : value.entrySet()) {
                            keys.add(entry.getKey());
                        }
                        catalog.classifiedAnimations.put(key, keys);
                    }
                }
            }
            Map<String, AnimationCatalog> copy = new HashMap<>(animations);
            copy.put(modelId, catalog);
            animations = Map.copyOf(copy);
        } catch (Exception e) {
            getLogger().warning("Failed to read YSM model " + ysmJson + ": " + e.getMessage());
        }
    }

    private void loadAnimationCatalog(String modelId, RawYsmModel raw, Map<String, AnimationCatalog> loadedAnimations) {
        if (raw == null || raw.properties == null) {
            return;
        }
        AnimationCatalog catalog = new AnimationCatalog();
        catalog.defaultAnimations.addAll(raw.properties.extraAnimations.keySet());
        if (catalog.defaultAnimations.isEmpty() && raw.mainEntity != null) {
            RawYsmModel.RawAnimationFile extraFile = raw.mainEntity.animationFiles.get("extra");
            if (extraFile != null) {
                catalog.defaultAnimations.addAll(extraFile.animations.keySet());
            }
        }
        if (catalog.defaultAnimations.isEmpty() && raw.mainEntity != null) {
            RawYsmModel.RawAnimationFile mainFile = raw.mainEntity.animationFiles.get("main");
            if (mainFile != null) {
                String[] preferred = {"jump", "sit", "sleep", "swing_hand", "swing_offhand", "use_mainhand", "use_offhand", "sneak", "swim", "death"};
                for (String animationName : preferred) {
                    if (mainFile.animations.containsKey(animationName)) {
                        catalog.defaultAnimations.add(animationName);
                    }
                }
            }
        }
        for (RawYsmModel.ExtraAnimationClassify classify : raw.properties.extraAnimationClassifies) {
            if (classify.id == null || classify.id.isEmpty() || classify.extras == null || classify.extras.isEmpty()) {
                continue;
            }
            catalog.classifiedAnimations.put(classify.id, new ArrayList<>(classify.extras.keySet()));
        }
        if (!catalog.defaultAnimations.isEmpty() || !catalog.classifiedAnimations.isEmpty()) {
            loadedAnimations.put(modelId, catalog);
        }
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

    private static int readUnsignedByte(byte[] data, int[] offset) {
        if (offset[0] >= data.length) {
            return -1;
        }
        return data[offset[0]++] & 0xFF;
    }

    private static int readInt(byte[] data, int[] offset) {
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

    private static float readFloat(byte[] data, int[] offset) {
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

    private record MolangValue(String key, float value) {
    }

    private record ModelIdEntry(String id, boolean auth, long hash1, long hash2, boolean hasCache) {
    }

    private record LegacyFile(String name, byte[] data) {
    }

    private static final class PersistedPlayerState {
        private String modelId;
        private String textureId;
        private int modelHashId;
        private final Map<String, Float> molangVars = new HashMap<>();
        private final List<String> expressions = new ArrayList<>();
    }

    private record ServerModelEntry(String modelId, long hash1, long hash2, boolean customSkin, boolean auth, boolean pending) {
    }

    private record PackEntry(String path, byte[] iconData, int iconWidth, int iconHeight, String name, String description, Map<String, Map<String, String>> lang) {
    }

    private static final class SyncSession {
        private final Random random = new Random();
        private final long startedAt = System.currentTimeMillis();
        private volatile long lastActivityAt = startedAt;
        // Chunk sending (sync thread only, except the volatile counters read by the ack handler).
        private java.util.ArrayDeque<String> outgoing;
        private volatile boolean ackMode;
        private volatile boolean finished;
        private volatile long sentBytes;
        private volatile long ackedBytes;
        private byte[] fileData;
        private String fileName;
        private int fileOffset;
        private int chunkSize;
        private long fileHash1;
        private long fileHash2;
        private final byte[] clientKey = new byte[56];
        private byte[] key1;
        private byte[] clientNextKey;
        private int step;

        private SyncSession() {
            new Random(114514).nextBytes(clientKey);
        }
    }

    private static final class AnimationCatalog {
        private final List<String> defaultAnimations = new ArrayList<>();
        private final Map<String, List<String>> classifiedAnimations = new HashMap<>();

        private String resolve(String category, int index) {
            List<String> list = classifiedAnimations.get(category);
            if (list == null || list.isEmpty()) {
                list = defaultAnimations;
            }
            return index >= 0 && index < list.size() ? list.get(index) : null;
        }
    }
}
