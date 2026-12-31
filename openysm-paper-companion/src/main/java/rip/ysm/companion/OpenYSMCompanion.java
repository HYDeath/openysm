package rip.ysm.companion;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.projectiles.ProjectileSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Backend companion plugin for the OpenYSM Velocity bridge.
 *
 * <p>The Velocity proxy owns the entire YSM client protocol, but it cannot know the numeric entity
 * id a backend server assigned to a player (that id is required to address model / animation / state
 * packets). This tiny plugin reports each player's entity id to the proxy and forwards projectile /
 * vehicle events plus performs real server-side arm swings.</p>
 *
 * <p>It also carries the FancyNpcs integration: {@link NpcBridge} reads each NPC's {@code ysm_model}
 * attribute and this plugin relays the resulting "NPC entity id → YSM model" mapping to the proxy,
 * together with per-viewer spawn notifications, because a FancyNpcs NPC never enters the world and
 * therefore never fires Paper's own entity-tracking events.</p>
 *
 * <p>Compatible with both Paper 1.21.8 (normal scheduler) and Folia (region scheduler). Folia is
 * detected at runtime; no Folia classes are referenced at compile time.</p>
 */
public final class OpenYSMCompanion extends JavaPlugin implements Listener, PluginMessageListener {

    private static final String CHANNEL = "openysm:bridge";
    /** Bumped when the companion protocol gains packets: the proxy disables NPC support for older peers. */
    private static final int COMPANION_PROTO_VERSION = 3;

    // Backend -> Proxy
    private static final int M2P_HELLO = 1;
    private static final int M2P_ENTITY_ID = 2;
    private static final int M2P_PROJECTILE = 3;
    private static final int M2P_VEHICLE = 4;
    private static final int M2P_SWING = 5;
    private static final int M2P_TRACK = 6;
    private static final int M2P_NPC_STATE = 9;
    private static final int M2P_NPC_CLEAR = 10;
    private static final int M2P_NPC_VIEW = 11;
    /** 一次性的点击动作：只对该次交互的玩家播一次。payload: uuid(16B) entityId(varint) utf actionName. */
    private static final int M2P_NPC_ACTION_ONCE = 14;

    // Proxy -> Backend
    private static final int P2M_REQUEST_ENTITY_IDS = 1;
    private static final int P2M_DO_SWING = 2;
    private static final int P2M_REQUEST_NPCS = 3;
    private static final int P2M_NPC_LIST_REQUEST = 4;
    private static final int P2M_NPC_EDIT = 5;
    private static final int P2M_NPC_CONFIGURE = 6;
    private static final int M2P_NPC_LIST = 12;
    private static final int M2P_NPC_EDIT_RESULT = 13;

    /** Cap for one UTF field read off the wire. Model ids are short; this only stops a corrupt frame. */
    private static final int MAX_UTF_BYTES = 16384;
    /** Above this many NPCs the shared option lists are sent once, not per NPC (see sendNpcList). */
    private static final int SHARE_OPTIONS_ABOVE = 200;
    private static final java.util.Set<String> SHARED_OPTION_KEYS = java.util.Set.of(
            "typeOptions", "glowingColorOptions", "visibilityOptions", "actionTypes", "actionTriggers", "capabilities");

    /** Another one after every start: all entity ids from before are void then. */
    private final UUID startId = UUID.randomUUID();
    /** NPCs that lost their model while nobody was online to carry the message. */
    private final java.util.Set<Integer> clearsToSend = ConcurrentHashMap.newKeySet();

    private boolean folia;
    private NpcBridge npcBridge;

    /** NPC entity id -> the model currently assigned to it. Mirrors what the proxy knows. */
    private final Map<Integer, NpcBridge.NpcModel> npcModels = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        saveDefaultConfig();
        this.folia = detectFolia();
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        this.npcBridge = new NpcBridge(this, getLogger());
        getLogger().info("OpenYSM companion enabled (folia=" + folia + ")");
        deployChineseLanguage();
        // FancyNpcs loads its NPCs ~5s after enable, so the attribute has to be registered in time for
        // npcs.yml to be read back with it. Retry a few times before giving up for this start.
        tryInitNpcBridge(0);
        // Say hello to the proxy via the first available player once someone is online; also report
        // any players that are already connected (e.g. on /reload).
        sayHelloSoon();
    }

    private void tryInitNpcBridge(int attempt) {
        if (npcBridge.init()) {
            getLogger().info("[OpenYSM] NPC integration ready");
            return;
        }
        if (attempt >= 10) {
            return;
        }
        Runnable retry = () -> tryInitNpcBridge(attempt + 1);
        if (folia) {
            Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> retry.run(), 20L);
        } else {
            Bukkit.getScheduler().runTaskLater(this, retry, 20L);
        }
    }

    /**
     * 把简体中文语言交给 FancyNpcs。它自己的语言加载器从不释放非 default 的 jar 资源，所以这份文件
     * 只能由外部放进去。配置 {@code chinese-language: false} 可关掉，不改 FancyNpcs 的任何文件。
     */
    private void deployChineseLanguage() {
        if (!getConfig().getBoolean("chinese-language", true)) {
            return;
        }
        org.bukkit.plugin.Plugin fancyNpcs = Bukkit.getPluginManager().getPlugin("FancyNpcs");
        if (fancyNpcs == null) {
            return;
        }
        FancyNpcsLanguage.deploy(fancyNpcs.getDataFolder(), new java.io.File(getDataFolder(), "zh_cn.yml.sha256"), true, getLogger());
    }

    @Override
    public void onDisable() {
        Bukkit.getMessenger().unregisterOutgoingPluginChannel(this);
        Bukkit.getMessenger().unregisterIncomingPluginChannel(this);
    }

    private boolean detectFolia() {
        try {
            Class.forName("io.papermc.paper.threadedregions.RegionizedServer");
            return true;
        } catch (ClassNotFoundException e) {
            return false;
        }
    }

    // ---- run a task for a specific player, Folia-safe ----
    private void runForPlayer(Player player, Runnable task) {
        if (folia) {
            player.getScheduler().run(this, t -> task.run(), null);
        } else {
            Bukkit.getScheduler().runTask(this, task);
        }
    }

    private void runForEntity(org.bukkit.entity.Entity entity, Runnable task, long delayTicks) {
        if (folia) {
            entity.getScheduler().runDelayed(this, t -> task.run(), null, Math.max(1L, delayTicks));
        } else {
            Bukkit.getScheduler().runTaskLater(this, task, Math.max(1L, delayTicks));
        }
    }

    private void sayHelloSoon() {
        Runnable hello = () -> {
            Player any = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
            if (any != null) {
                sendHello(any);
                for (Player p : Bukkit.getOnlinePlayers()) {
                    reportEntityId(p);
                }
            }
        };
        if (folia) {
            Bukkit.getGlobalRegionScheduler().runDelayed(this, t -> hello.run(), 40L);
        } else {
            Bukkit.getScheduler().runTaskLater(this, hello, 40L);
        }
    }

    // =====================================================================================
    // Events
    // =====================================================================================

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        // Entity id is stable once the player exists; report after a short delay to be safe.
        runForEntity(player, () -> {
            sendHello(player);
            reportEntityId(player);
        }, 20L);
    }

    // =====================================================================================
    // FancyNpcs integration
    // =====================================================================================

    /**
     * Called by {@link NpcBridge} whenever an NPC's {@code ysm_model} attribute is applied (i.e. inside
     * FancyNpcs' own {@code Npc.update()}). Records the mapping and tells the proxy; the proxy is the
     * one that pushes it to viewers, because only it knows who has completed the YSM handshake.
     */
    void onNpcModelChanged(int entityId, String name, String modelId, String textureId,
                           String actionName, String clickAction) {
        if (entityId < 0) {
            return;
        }
        if (modelId == null || modelId.isBlank()) {
            removeNpcModel(entityId);
            return;
        }
        NpcBridge.NpcModel model = new NpcBridge.NpcModel(entityId, name, modelId, textureId, actionName, clickAction);
        npcModels.put(entityId, model);
        Player carrier = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
        send(carrier, buildNpcState(model));
    }

    void removeNpcModel(int entityId) {
        if (npcModels.remove(entityId) == null) {
            return;
        }
        Player carrier = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
        if (carrier == null) {
            clearsToSend.add(entityId);
            return;
        }
        send(carrier, buildNpcClear(entityId));
    }

    /**
     * A viewer is about to receive this NPC. FancyNpcs spawns NPCs per viewer, and the NPC never enters
     * the world, so this is the only reliable "viewer entered range" signal. The model value is stated
     * inline so a viewer is served even if this NPC's earlier state packet was missed.
     */
    void onNpcShownTo(Player viewer, NpcBridge.NpcModel model) {
        if (model == null || model.entityId() < 0 || viewer == null || !viewer.isOnline()) {
            return;
        }
        // Remember it, so a later state rebuild can answer for this NPC too.
        npcModels.put(model.entityId(), model);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_VIEW);
        writeUuid(out, viewer.getUniqueId());
        writeVarInt(out, model.entityId());
        writeUtf(out, model.modelId());
        writeUtf(out, model.textureId() == null ? "" : model.textureId());
        writeUtf(out, model.actionName() == null ? "" : model.actionName());
        send(viewer, out.toByteArray());
    }

    /**
     * A click action fires once for the player who clicked. It is deliberately NOT stored in
     * {@link #npcModels}: it must not become the NPC's standing action, and other viewers must not see it.
     */
    void onNpcActionOnce(Player viewer, int entityId, String actionName) {
        if (viewer == null || !viewer.isOnline() || entityId < 0
                || actionName == null || actionName.isBlank()) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_ACTION_ONCE);
        writeUuid(out, viewer.getUniqueId());
        writeVarInt(out, entityId);
        writeUtf(out, actionName);
        send(viewer, out.toByteArray());
    }

    /** Full re-announcement, used when the proxy (re)connects and its in-memory state is empty. */
    private void reportAllNpcModels() {        if (npcBridge == null || !npcBridge.isPresent()) {
            return;
        }
        for (NpcBridge.NpcModel model : npcBridge.collectAll()) {
            if (!model.usesYsm()) {
                continue;
            }
            npcModels.put(model.entityId(), model);
            Player carrier = Bukkit.getOnlinePlayers().stream().findFirst().orElse(null);
            send(carrier, buildNpcState(model));
        }
    }

    private byte[] buildNpcState(NpcBridge.NpcModel model) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_STATE);
        writeVarInt(out, model.entityId());
        writeUtf(out, model.name() == null ? "" : model.name());
        writeUtf(out, model.modelId());
        writeUtf(out, model.textureId() == null ? "" : model.textureId());
        writeUtf(out, model.actionName() == null ? "" : model.actionName());
        return out.toByteArray();
    }

    /** Answers the editor's list request with every NPC FancyNpcs knows about. */
    private void sendNpcList(UUID requester, int requestId) {
        if (requester == null || requestId < 0) {
            return;
        }
        Player carrier = Bukkit.getPlayer(requester);
        if (carrier == null) return;
        if (!carrier.hasPermission("openysm.npc.admin")) {
            sendNpcEditorResult(carrier, requestId, "需要 openysm.npc.admin 权限");
            return;
        }
        List<NpcBridge.NpcModel> npcs = npcBridge == null || !npcBridge.isPresent()
                ? List.of() : npcBridge.collectAll();
        if (npcs.size() > 4096) {
            sendNpcEditorResult(carrier, requestId, "NPC 数量超过编辑器上限 4096");
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_LIST);
        writeVarInt(out, requestId);
        writeVarInt(out, npcs.size());
        // Option lists that are identical for every NPC (all entity types, colours, action types…) are a few hundred bytes to
        // several KB per entry; with ~500 NPCs they pushed the list past the 1 MiB plugin-message limit and the editor could not
        // open. Large lists carry them only in the first entry; the client (2.6.6.18 from 2026-12) fills the rest in.
        boolean shareOptions = npcs.size() > SHARE_OPTIONS_ABOVE;
        boolean first = true;
        for (NpcBridge.NpcModel model : npcs) {
            writeUtf(out, model.name() == null ? "" : model.name());
            writeUtf(out, model.modelId() == null ? "" : model.modelId());
            writeUtf(out, model.textureId() == null ? "" : model.textureId());
            writeUtf(out, model.actionName() == null ? "" : model.actionName());
            writeUtf(out, model.clickAction() == null ? "" : model.clickAction());
            writeVarInt(out, model.entityId());
            Map<String, String> settings = npcBridge.nativeSettings(model.name());
            if (shareOptions && !first) {
                settings = new java.util.LinkedHashMap<>(settings);
                settings.keySet().removeAll(SHARED_OPTION_KEYS);
            }
            first = false;
            writeVarInt(out, settings.size());
            settings.forEach((key, value) -> { writeUtf(out, key); writeUtf(out, value); });
            if (out.size() > org.bukkit.plugin.messaging.Messenger.MAX_MESSAGE_SIZE) {
                sendNpcEditorResult(carrier, requestId, "NPC 列表超过 1MiB，请减少 NPC 动作或属性内容后重试");
                return;
            }
        }
        send(carrier, out.toByteArray());
    }

    private void configureNpc(UUID requester, int requestId, String npcName, String key, String value) {
        if (requester == null || requestId < 0) return;
        Player player = Bukkit.getPlayer(requester);
        if (player == null) return;
        String error = !player.hasPermission("openysm.npc.admin") ? "需要 openysm.npc.admin 权限"
                : npcBridge == null || !npcBridge.isPresent() ? "NPC 集成未就绪"
                : npcBridge.configure(player, npcName, key, value);
        sendNpcEditorResult(player, requestId, error);
    }

    private void sendNpcEditorResult(Player player, int requestId, String error) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_EDIT_RESULT);
        writeVarInt(out, requestId);
        out.write(error == null ? 1 : 0);
        writeUtf(out, error == null ? "已保存" : error);
        send(player, out.toByteArray());
    }

    /** Applies one editor change and answers with the outcome. */
    private void applyNpcEdit(UUID requester, int requestId, String npcName,
                              String modelId, String textureId, String actionName, String clickAction) {
        if (requester == null || requestId < 0) {
            return;
        }
        Player carrier = Bukkit.getPlayer(requester);
        String error;
        if (carrier == null) return;
        if (!carrier.hasPermission("openysm.npc.admin")) {
            error = "需要 openysm.npc.admin 权限";
        } else if (npcBridge == null || !npcBridge.isPresent()) {
            error = "NPC 集成未就绪";
        } else if (npcName == null || npcName.isBlank()) {
            error = "缺少 NPC 名称";
        } else {
            error = npcBridge.applyEdit(npcName, modelId == null ? "" : modelId,
                    textureId == null ? "" : textureId, actionName == null ? "" : actionName,
                    clickAction == null ? "" : clickAction);
        }
        if (carrier == null) {
            return;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_EDIT_RESULT);
        writeVarInt(out, requestId);
        out.write(error == null ? 1 : 0);
        writeUtf(out, error == null ? "已保存" : error);
        send(carrier, out.toByteArray());
    }

    private byte[] buildNpcClear(int entityId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_NPC_CLEAR);
        writeVarInt(out, entityId);
        return out.toByteArray();
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        ProjectileSource shooter = event.getEntity().getShooter();
        if (!(shooter instanceof Player player)) {
            return;
        }
        int projectileId = event.getEntity().getEntityId();
        runForPlayer(player, () -> sendProjectile(player, player.getUniqueId(), projectileId));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onVehicleEnter(VehicleEnterEvent event) {
        if (!(event.getEntered() instanceof Player player)) {
            return;
        }
        int vehicleId = event.getVehicle().getEntityId();
        runForPlayer(player, () -> sendVehicle(player, player.getUniqueId(), vehicleId));
    }

    /**
     * Fires when a viewer starts tracking (sees) an entity. We only care about a player seeing
     * another player — that's the moment the proxy should push the tracked player's YSM model to the
     * viewer so there's no vanilla-skin-then-YSM flicker after a teleport / entering view.
     *
     * <p>Kept extremely cheap for 100+ players on screen: we filter to Player→Player only and send a
     * tiny 33-byte message; the proxy does the (debounced) model push.</p>
     */
    @EventHandler
    public void onTrack(io.papermc.paper.event.player.PlayerTrackEntityEvent event) {
        if (!(event.getEntity() instanceof Player tracked)) {
            return;
        }
        Player viewer = event.getPlayer();
        if (viewer.getUniqueId().equals(tracked.getUniqueId())) {
            return;
        }
        sendTrack(viewer, viewer.getUniqueId(), tracked.getUniqueId());
    }

    // =====================================================================================
    // Proxy -> backend
    // =====================================================================================

    @Override
    public void onPluginMessageReceived(String channel, Player carrier, byte[] message) {
        if (!CHANNEL.equals(channel)) {
            return;
        }
        int[] offset = {0};
        int packetId = readVarInt(message, offset);
        switch (packetId) {
            case P2M_REQUEST_ENTITY_IDS -> {
                for (Player p : Bukkit.getOnlinePlayers()) {
                    reportEntityId(p);
                }
            }
            case P2M_REQUEST_NPCS -> reportAllNpcModels();
            case P2M_NPC_LIST_REQUEST -> {
                UUID requester = readUuid(message, offset);
                int requestId = readVarInt(message, offset);
                if (carrier.getUniqueId().equals(requester))
                    runForPlayer(carrier, () -> sendNpcList(requester, requestId));
            }
            case P2M_NPC_EDIT -> {
                UUID requester = readUuid(message, offset);
                int requestId = readVarInt(message, offset);
                String npcName = readUtf(message, offset);
                String modelId = readUtf(message, offset);
                String textureId = readUtf(message, offset);
                String actionName = readUtf(message, offset);
                String clickAction = readUtf(message, offset);
                if (carrier.getUniqueId().equals(requester))
                    runForPlayer(carrier, () -> applyNpcEdit(requester, requestId, npcName, modelId, textureId, actionName, clickAction));
            }
            case P2M_NPC_CONFIGURE -> {
                UUID requester = readUuid(message, offset);
                int requestId = readVarInt(message, offset);
                String npcName = readUtf(message, offset);
                String key = readUtf(message, offset);
                String value = readUtf(message, offset);
                if (carrier.getUniqueId().equals(requester))
                    runForPlayer(carrier, () -> configureNpc(requester, requestId, npcName, key, value));
            }
            case P2M_DO_SWING -> {
                UUID uuid = readUuid(message, offset);
                int hand = readVarInt(message, offset);
                if (uuid == null) {
                    return;
                }
                Player target = Bukkit.getPlayer(uuid);
                if (target != null) {
                    runForPlayer(target, () -> {
                        if (hand == 1) {
                            target.swingOffHand();
                        } else {
                            target.swingMainHand();
                        }
                    });
                }
            }
            default -> {
            }
        }
    }

    // =====================================================================================
    // Backend -> proxy senders
    // =====================================================================================

    private void sendHello(Player carrier) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_HELLO);
        writeVarInt(out, COMPANION_PROTO_VERSION);
        writeUtf(out, Bukkit.getServer().getName());
        writeUuid(out, startId); // older proxies do not read on here
        send(carrier, out.toByteArray());
        for (Integer entityId : clearsToSend) {
            if (clearsToSend.remove(entityId) && !npcModels.containsKey(entityId)) {
                send(carrier, buildNpcClear(entityId));
            }
        }
    }

    private void reportEntityId(Player player) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_ENTITY_ID);
        writeUuid(out, player.getUniqueId());
        writeVarInt(out, player.getEntityId());
        send(player, out.toByteArray());
    }

    private void sendProjectile(Player carrier, UUID uuid, int projectileId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_PROJECTILE);
        writeUuid(out, uuid);
        writeVarInt(out, projectileId);
        send(carrier, out.toByteArray());
    }

    private void sendVehicle(Player carrier, UUID uuid, int vehicleId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_VEHICLE);
        writeUuid(out, uuid);
        writeVarInt(out, vehicleId);
        send(carrier, out.toByteArray());
    }

    private void sendTrack(Player carrier, UUID viewer, UUID tracked) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeVarInt(out, M2P_TRACK);
        writeUuid(out, viewer);
        writeUuid(out, tracked);
        send(carrier, out.toByteArray());
    }

    private void send(Player carrier, byte[] payload) {
        if (carrier != null && carrier.isOnline()) {
            carrier.sendPluginMessage(this, CHANNEL, payload);
        }
    }

    // =====================================================================================
    // Wire helpers
    // =====================================================================================

    private static int readVarInt(byte[] data, int[] offset) {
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

    private static void writeVarInt(ByteArrayOutputStream out, int value) {
        while ((value & -128) != 0) {
            out.write(value & 127 | 128);
            value >>>= 7;
        }
        out.write(value);
    }

    private static void writeUtf(ByteArrayOutputStream out, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        writeVarInt(out, bytes.length);
        out.writeBytes(bytes);
    }

    /** Reads a varint-length-prefixed UTF-8 string; returns null when the buffer is too short. */
    private static String readUtf(byte[] data, int[] offset) {
        int length = readVarInt(data, offset);
        if (length < 0 || length > MAX_UTF_BYTES || data.length - offset[0] < length) {
            return null;
        }
        String value = new String(data, offset[0], length, StandardCharsets.UTF_8);
        offset[0] += length;
        return value;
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
}
