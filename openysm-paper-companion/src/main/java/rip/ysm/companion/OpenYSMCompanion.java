package rip.ysm.companion;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.vehicle.VehicleEnterEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.projectiles.ProjectileSource;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Backend companion plugin for the OpenYSM Velocity bridge.
 *
 * <p>The Velocity proxy owns the entire YSM client protocol, but it cannot know the numeric entity
 * id a backend server assigned to a player (that id is required to address model / animation / state
 * packets). This tiny plugin reports each player's entity id to the proxy and forwards projectile /
 * vehicle events plus performs real server-side arm swings.</p>
 *
 * <p>Compatible with both Paper 1.21.8 (normal scheduler) and Folia (region scheduler). Folia is
 * detected at runtime; no Folia classes are referenced at compile time.</p>
 */
public final class OpenYSMCompanion extends JavaPlugin implements Listener, PluginMessageListener {

    private static final String CHANNEL = "openysm:bridge";
    private static final int COMPANION_PROTO_VERSION = 1;

    // Backend -> Proxy
    private static final int M2P_HELLO = 1;
    private static final int M2P_ENTITY_ID = 2;
    private static final int M2P_PROJECTILE = 3;
    private static final int M2P_VEHICLE = 4;
    private static final int M2P_SWING = 5;
    private static final int M2P_TRACK = 6;

    // Proxy -> Backend
    private static final int P2M_REQUEST_ENTITY_IDS = 1;
    private static final int P2M_DO_SWING = 2;

    private boolean folia;

    @Override
    public void onEnable() {
        this.folia = detectFolia();
        Bukkit.getMessenger().registerOutgoingPluginChannel(this, CHANNEL);
        Bukkit.getMessenger().registerIncomingPluginChannel(this, CHANNEL, this);
        Bukkit.getPluginManager().registerEvents(this, this);
        getLogger().info("OpenYSM companion enabled (folia=" + folia + ")");
        // Say hello to the proxy via the first available player once someone is online; also report
        // any players that are already connected (e.g. on /reload).
        sayHelloSoon();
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

    @EventHandler
    public void onProjectileLaunch(ProjectileLaunchEvent event) {
        ProjectileSource shooter = event.getEntity().getShooter();
        if (!(shooter instanceof Player player)) {
            return;
        }
        int projectileId = event.getEntity().getEntityId();
        runForPlayer(player, () -> sendProjectile(player, player.getUniqueId(), projectileId));
    }

    @EventHandler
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
        send(carrier, out.toByteArray());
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
