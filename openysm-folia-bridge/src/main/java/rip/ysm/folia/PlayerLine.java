package rip.ysm.folia;

import org.bukkit.entity.Player;

import java.lang.reflect.Method;

/** The network connection of a player, as far as it tells whether the client takes what it is sent. The Bukkit API does not have that. */
final class PlayerLine {

    private final Object channel;
    private final Method isWritable;

    private PlayerLine(Object channel, Method isWritable) {
        this.channel = channel;
        this.isWritable = isWritable;
    }

    /** Null when this server is built differently. */
    static PlayerLine of(Player player) {
        try {
            Object handle = player.getClass().getMethod("getHandle").invoke(player);
            Object listener = field(handle, "connection");
            Object channel = field(field(listener, "connection"), "channel");
            // through the interface: the class of the channel itself may not be public
            Class<?> type = Class.forName("io.netty.channel.Channel", false, channel.getClass().getClassLoader());
            return new PlayerLine(channel, type.getMethod("isWritable"));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        return owner.getClass().getField(name).get(owner);
    }

    /** False while more is waiting for this client than its connection should hold. */
    boolean isWritable() {
        try {
            return (boolean) isWritable.invoke(channel);
        } catch (ReflectiveOperationException e) {
            return true;
        }
    }
}
